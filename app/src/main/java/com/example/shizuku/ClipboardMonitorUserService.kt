package com.example.shizuku

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.DeadObjectException
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteException
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.annotation.Keep
import androidx.annotation.VisibleForTesting
import com.example.util.ClipboardMediaStorage
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * Privileged Shizuku UserService executed inside the Shizuku server process (shell/root UID).
 *
 * Listens for system clipboard changes purely via event-driven callbacks (no polling),
 * extracts plain text, suppresses consecutive duplicates, and forwards the text to the
 * app process over [IClipboardMonitorCallback].
 *
 * Never writes to the system clipboard and never logs clipboard content.
 */
@Keep
class ClipboardMonitorUserService : IClipboardMonitor.Stub {

    private val serviceContext: Context?
    private val stateLock = Any()

    private var callback: IClipboardMonitorCallback? = null
    private var lastEmittedText: String? = null
    private var lastEmittedImageKey: String? = null
    private var isListenerRegistered: Boolean = false
    private var clipEventSeq: Int = 0

    // Direct shell-UID IClipboard binder reflection state
    private var systemIClipboard: Any? = null
    private var systemClipboardBinder: IBinder? = null
    private var systemDeathRecipient: IBinder.DeathRecipient? = null
    private var systemListenerProxy: Any? = null
    private var systemCallingPackage: String = SHELL_PACKAGE_NAME
    private var systemUserId: Int = 0

    // Fallback Context ClipboardManager state (when running in environments where ClipboardManager works)
    private var fallbackClipboardManager: ClipboardManager? = null
    private var fallbackListener: ClipboardManager.OnPrimaryClipChangedListener? = null

    // Cached shell-identity Context for ContentResolver getType/query/openFileDescriptor calls
    private var cachedShellContext: Context? = null
    private var cachedShellContextPackage: String? = null

    constructor(context: Context) : super() {
        this.serviceContext = context
    }

    constructor() : super() {
        this.serviceContext = null
    }

    override fun startMonitoring(callback: IClipboardMonitorCallback?) {
        val shouldCompensatoryRead: Boolean
        synchronized(stateLock) {
            if (callback == null) {
                stopMonitoringInternal()
                return
            }
            this.callback = callback
            if (isListenerRegistered && isAttachedListenerAliveLocked()) {
                Log.d(TAG, "UserService clipboard listener already active; refreshing callback")
                emitTraceLocked("us.listen already_active uid=${Process.myUid()}")
                shouldCompensatoryRead = true
            } else {
                if (isListenerRegistered) {
                    detachSystemIClipboardListener()
                    detachFallbackClipboardManagerListener()
                    isListenerRegistered = false
                }
                if (attachSystemIClipboardListener() || attachFallbackClipboardManagerListener()) {
                    isListenerRegistered = true
                    shouldCompensatoryRead = true
                    Log.d(TAG, "UserService clipboard listener registered")
                } else {
                    shouldCompensatoryRead = false
                    Log.w(TAG, "UserService could not attach clipboard listener")
                    emitTraceLocked("us.listen attach_failed uid=${Process.myUid()}")
                }
            }
        }
        if (shouldCompensatoryRead) {
            performCompensatoryRead()
        }
    }

    override fun stopMonitoring() {
        synchronized(stateLock) {
            stopMonitoringInternal()
        }
    }

    /**
     * Invoked by Shizuku UserService runtime on service teardown (daemon=false / unbind remove=true).
     */
    @Keep
    fun destroy() {
        stopMonitoring()
    }

    private fun stopMonitoringInternal() {
        detachSystemIClipboardListener()
        detachFallbackClipboardManagerListener()
        callback = null
        lastEmittedText = null
        lastEmittedImageKey = null
        isListenerRegistered = false
        Log.d(TAG, "UserService clipboard listener stopped and released")
    }

    private fun isAttachedListenerAliveLocked(): Boolean {
        if (systemIClipboard != null) {
            val binder = systemClipboardBinder ?: return false
            return runCatching { binder.isBinderAlive && binder.pingBinder() }.getOrDefault(false)
        }
        return fallbackClipboardManager != null && fallbackListener != null
    }

    private fun reattachListenerAfterSystemDeath() {
        val shouldRead: Boolean
        synchronized(stateLock) {
            if (callback == null) {
                isListenerRegistered = false
                return
            }
            detachSystemIClipboardListener()
            detachFallbackClipboardManagerListener()
            isListenerRegistered = attachSystemIClipboardListener() || attachFallbackClipboardManagerListener()
            shouldRead = isListenerRegistered
        }
        if (shouldRead) {
            performCompensatoryRead()
        }
    }

    private fun performCompensatoryRead() {
        try {
            val (clipData, sourcePkg) = readCurrentPrimaryClip()
            if (clipData != null && clipData.itemCount > 0) {
                dispatchClipData(clipData, sourcePkg, traceOrigin = "comp")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Compensatory clipboard read failed (${t.javaClass.simpleName})")
            emitTrace("us.comp fail exc=${t.javaClass.simpleName}")
        }
    }

    private fun readCurrentPrimaryClip(): Pair<ClipData?, String?> {
        primaryClipOverrideForTesting?.let { return it.invoke() }
        val sysClipboard: Any?
        val fallbackMgr: ClipboardManager?
        synchronized(stateLock) {
            if (callback == null) return null to null
            sysClipboard = systemIClipboard
            fallbackMgr = fallbackClipboardManager
        }
        if (sysClipboard != null) {
            val clip = readPrimaryClipFromSystemIClipboard()
            val src = readPrimaryClipSourceFromSystemIClipboard()
            return clip to src
        }
        if (fallbackMgr != null) {
            val clip = runCatching { fallbackMgr.primaryClip }.getOrNull()
            return clip to null
        }
        return null to null
    }

    @VisibleForTesting
    internal var rejectedImageCount: Int = 0
        private set

    @VisibleForTesting
    internal var retryAttemptCount: Int = 0
        private set

    @VisibleForTesting
    internal val isListenerActiveForTesting: Boolean
        get() = synchronized(stateLock) { isListenerRegistered && callback != null }

    @VisibleForTesting
    internal var contentResolverForTesting: ContentResolver? = null

    @VisibleForTesting
    internal var resolverFactoryForTesting: ((Context?, String) -> ContentResolver?)? = null

    @VisibleForTesting
    internal var packageContextFactoryForTesting: ((Context, String, Int) -> Context?)? = null
        set(value) {
            field = value
            synchronized(stateLock) {
                cachedShellContext = null
                cachedShellContextPackage = null
            }
        }

    @VisibleForTesting
    internal var lastResolverCallingPackageForTesting: String? = null
        private set

    @VisibleForTesting
    internal var maxImageBytesForTesting: Long = ClipboardMediaStorage.MAX_IMAGE_BYTES

    @VisibleForTesting
    internal var retryDelaysMsForTesting: List<Long> = DEFAULT_RETRY_DELAYS_MS

    @VisibleForTesting
    internal var sleepForTesting: ((Long) -> Unit)? = null

    @VisibleForTesting
    internal var primaryClipOverrideForTesting: (() -> Pair<ClipData?, String?>)? = null

    @VisibleForTesting
    internal var screenshotUriForTesting: Uri? = null

    @VisibleForTesting
    internal var screenshotDirsForTesting: List<File>? = null

    @VisibleForTesting
    internal var allowedFileIoRootsForTesting: List<File>? = null

    private fun handleClipChangedFromSystemIClipboard() {
        try {
            val clipData = readPrimaryClipFromSystemIClipboard()
            val sourcePkg = readPrimaryClipSourceFromSystemIClipboard()
            dispatchClipData(clipData, sourcePkg, traceOrigin = "event")
        } catch (t: Throwable) {
            Log.w(TAG, "System IClipboard dispatch error (${t.javaClass.simpleName})")
            emitTrace("us.event fail exc=${t.javaClass.simpleName}")
        }
    }

    private fun resolveShellIdentityContext(baseContext: Context?, callingPackage: String): Context? {
        if (baseContext == null) return null
        val currentPkg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { baseContext.opPackageName }.getOrNull()
        } else {
            runCatching { baseContext.packageName }.getOrNull()
        }
        if (currentPkg == callingPackage) {
            return baseContext
        }
        val customFactory = packageContextFactoryForTesting
        if (customFactory != null) {
            return runCatching {
                customFactory(baseContext, callingPackage, Context.CONTEXT_IGNORE_SECURITY)
            }.getOrNull() ?: baseContext
        }
        return runCatching {
            baseContext.createPackageContext(callingPackage, Context.CONTEXT_IGNORE_SECURITY)
        }.getOrElse { t ->
            Log.d(
                TAG,
                "createPackageContext($callingPackage) unavailable (${t.javaClass.simpleName}); falling back to serviceContext"
            )
            baseContext
        }
    }

    private fun resolveEffectiveContentResolver(): ContentResolver? {
        val targetCallingPackage = synchronized(stateLock) {
            if (systemIClipboard != null) systemCallingPackage else SHELL_PACKAGE_NAME
        }
        lastResolverCallingPackageForTesting = targetCallingPackage
        contentResolverForTesting?.let { return it }
        resolverFactoryForTesting?.let { factory ->
            return factory(serviceContext, targetCallingPackage)
        }
        val base = serviceContext ?: return null
        val resolvedContext = synchronized(stateLock) {
            val cached = cachedShellContext
            if (cached != null && cachedShellContextPackage == targetCallingPackage) {
                cached
            } else {
                resolveShellIdentityContext(base, targetCallingPackage).also { ctx ->
                    cachedShellContext = ctx
                    cachedShellContextPackage = targetCallingPackage
                }
            }
        }
        return resolvedContext?.contentResolver
    }

    private fun sanitizeAuthority(authority: String?): String {
        val trimmed = authority?.trim().orEmpty()
        return if (trimmed.isEmpty() || trimmed.contains('/') || trimmed.contains('\\')) {
            "none"
        } else {
            trimmed
        }
    }

    private fun emitTrace(line: String) {
        val targetCallback = synchronized(stateLock) { callback } ?: return
        runCatching { targetCallback.onTraceEvent(line) }
    }

    private fun emitTraceLocked(line: String) {
        val targetCallback = callback ?: return
        runCatching { targetCallback.onTraceEvent(line) }
    }

    private fun summarizeMimeTypes(clipData: ClipData): String {
        val description = clipData.description ?: return ""
        val count = description.mimeTypeCount.coerceAtMost(8)
        return buildList {
            for (i in 0 until count) {
                val raw = description.getMimeType(i)?.trim()?.lowercase().orEmpty()
                if (raw.isNotEmpty() && raw.all { it.isLetterOrDigit() || it == '/' || it == '+' || it == '-' || it == '.' || it == '*' }) {
                    add(raw)
                }
            }
        }.joinToString(",")
    }

    private fun logImageRejection(
        reasonCode: String,
        exceptionClass: String = "none",
        sourceAuthority: String? = null,
        mimeSource: String = ClipboardMonitorPolicy.MIME_SOURCE_NONE
    ) {
        rejectedImageCount++
        val safeAuthority = sanitizeAuthority(sourceAuthority)
        val safeException = exceptionClass.trim().ifEmpty { "none" }
        val safeMimeSource = mimeSource.trim().ifEmpty { ClipboardMonitorPolicy.MIME_SOURCE_NONE }
        val message =
            "رد تصویر کلیپ‌بورد: code=$reasonCode, exc=$safeException, authority=$safeAuthority, mimeSource=$safeMimeSource, count=$rejectedImageCount"
        Log.w(TAG, message)
        val targetCallback = synchronized(stateLock) { callback }
        if (targetCallback != null) {
            runCatching {
                targetCallback.onDiagnosticEvent(
                    reasonCode,
                    safeException,
                    safeAuthority,
                    safeMimeSource
                )
            }
        }
    }

    override fun scanScreenshots(sinceMillis: Long): Int {
        val targetCallback = synchronized(stateLock) { callback } ?: return 0
        val dirs = resolveScreenshotDirectories()
        val sinceSeconds = if (sinceMillis > 0L) sinceMillis / 1000L else 0L
        val maxBytes = maxImageBytesForTesting

        var totalRows = 0
        var matchedRows = 0
        var emittedCount = 0
        try {
            val candidates = mutableListOf<File>()
            for (dir in dirs) {
                val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
                for (child in children) {
                    totalRows++
                    if (!child.isFile) continue
                    val fileModSec = child.lastModified() / 1000L
                    if (fileModSec <= sinceSeconds) continue
                    if (inferImageMimeFromFileName(child.name) == null) continue
                    candidates.add(child)
                }
            }
            candidates.sortBy { it.lastModified() }
            matchedRows = candidates.size

            for (file in candidates) {
                synchronized(stateLock) {
                    if (callback !== targetCallback) return emittedCount
                }
                val fileMime = inferImageMimeFromFileName(file.name) ?: "image/*"
                val fileSize = runCatching { file.length() }.getOrDefault(-1L)
                if (fileSize > maxBytes) {
                    logImageRejection(
                        reasonCode = REASON_OVERSIZE,
                        exceptionClass = "none",
                        sourceAuthority = "fileio",
                        mimeSource = ClipboardMonitorPolicy.MIME_SOURCE_EXTENSION
                    )
                    continue
                }
                if (fileSize <= 0L) {
                    continue
                }
                var pfd: ParcelFileDescriptor? = null
                try {
                    pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    val statSize = runCatching { pfd.statSize }.getOrDefault(-1L)
                    if (statSize > maxBytes) {
                        logImageRejection(
                            reasonCode = REASON_OVERSIZE,
                            exceptionClass = "none",
                            sourceAuthority = "fileio",
                            mimeSource = ClipboardMonitorPolicy.MIME_SOURCE_EXTENSION
                        )
                        continue
                    }
                    targetCallback.onClipboardImageReceived(
                        pfd,
                        fileMime,
                        -1L,
                        SCREENSHOT_SOURCE_PACKAGE
                    )
                    emittedCount++
                    emitTrace("us.scan.fileio ok dir=${file.parentFile?.name.orEmpty()} statBytes=$statSize mimeSrc=extension")
                } catch (e: DeadObjectException) {
                    Log.w(TAG, "Screenshot callback binder dead (${e.javaClass.simpleName}); stopping UserService listener")
                    stopMonitoring()
                    return emittedCount
                } catch (e: SecurityException) {
                    logImageRejection(
                        reasonCode = REASON_OPEN_SECURITY,
                        exceptionClass = e.javaClass.simpleName,
                        sourceAuthority = "fileio",
                        mimeSource = ClipboardMonitorPolicy.MIME_SOURCE_EXTENSION
                    )
                    emitTrace("us.scan.fileio fail exc=${e.javaClass.simpleName}")
                } catch (e: FileNotFoundException) {
                    logImageRejection(
                        reasonCode = REASON_OPEN_IO,
                        exceptionClass = e.javaClass.simpleName,
                        sourceAuthority = "fileio",
                        mimeSource = ClipboardMonitorPolicy.MIME_SOURCE_EXTENSION
                    )
                    emitTrace("us.scan.fileio fail exc=${e.javaClass.simpleName}")
                } catch (e: IOException) {
                    logImageRejection(
                        reasonCode = REASON_OPEN_IO,
                        exceptionClass = e.javaClass.simpleName,
                        sourceAuthority = "fileio",
                        mimeSource = ClipboardMonitorPolicy.MIME_SOURCE_EXTENSION
                    )
                    emitTrace("us.scan.fileio fail exc=${e.javaClass.simpleName}")
                } catch (t: Throwable) {
                    logImageRejection(
                        reasonCode = REASON_IMPORT_FAIL,
                        exceptionClass = t.javaClass.simpleName.ifBlank { "Throwable" },
                        sourceAuthority = "fileio",
                        mimeSource = ClipboardMonitorPolicy.MIME_SOURCE_EXTENSION
                    )
                    emitTrace("us.scan.fileio fail exc=${t.javaClass.simpleName.ifBlank { "Throwable" }}")
                } finally {
                    runCatching { pfd?.close() }
                }
            }
        } catch (t: Throwable) {
            logImageRejection(
                reasonCode = REASON_IMPORT_FAIL,
                exceptionClass = t.javaClass.simpleName.ifBlank { "Throwable" },
                sourceAuthority = "fileio",
                mimeSource = ClipboardMonitorPolicy.MIME_SOURCE_NONE
            )
        } finally {
            emitTrace("us.scan.dir sinceMs=$sinceMillis dirs=${dirs.size} rows=$totalRows matched=$matchedRows emitted=$emittedCount")
        }
        return emittedCount
    }

    private fun resolveScreenshotDirectories(): List<File> {
        screenshotDirsForTesting?.let { testDirs ->
            return testDirs.filter { it.exists() && it.isDirectory }
        }
        val seenCanonical = linkedSetOf<String>()
        val result = mutableListOf<File>()
        fun addIfValid(dir: File) {
            if (!dir.exists() || !dir.isDirectory) return
            val canonical = runCatching { dir.canonicalPath }.getOrNull() ?: return
            if (seenCanonical.add(canonical)) {
                result.add(dir)
            }
        }
        val baseRoots = listOf(File("/storage/emulated/0"), File("/sdcard"))
        val relativeParents = listOf("DCIM", "Pictures")
        for (root in baseRoots) {
            for (parentName in relativeParents) {
                val parent = File(root, parentName)
                addIfValid(File(parent, "Screenshots"))
                val extra = runCatching { parent.listFiles() }.getOrNull().orEmpty()
                for (sub in extra) {
                    if (sub.isDirectory && sub.name.contains("Screenshots", ignoreCase = true)) {
                        addIfValid(sub)
                    }
                }
            }
        }
        return result
    }

    private fun inferImageMimeFromFileName(fileName: String?): String? {
        val ext = fileName
            ?.substringAfterLast('.', missingDelimiterValue = "")
            ?.lowercase()
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val mapped = runCatching { MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) }
            .getOrNull()
            ?.lowercase()
        if (mapped != null && ClipboardMonitorPolicy.isConcreteImageMime(mapped)) {
            return mapped
        }
        return when (ext) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            "gif" -> "image/gif"
            "bmp" -> "image/bmp"
            else -> null
        }
    }

    private fun resolveDataFilePath(resolver: ContentResolver, uri: Uri): String? {
        val col = MediaStore.MediaColumns.DATA
        return runCatching {
            resolver.query(uri, arrayOf(col), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(col)
                    if (idx >= 0 && !cursor.isNull(idx)) {
                        cursor.getString(idx)?.trim()?.takeIf { it.isNotEmpty() }
                    } else {
                        null
                    }
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    private fun resolveReadableAllowedLocalFile(rawPath: String?): File? {
        val path = rawPath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val candidate = File(path)
        if (!candidate.exists() || !candidate.isFile || !candidate.canRead()) return null
        val canonical = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
        if (!canonical.isFile || !canonical.canRead()) return null
        val canonicalPath = canonical.path
        val testRoots = allowedFileIoRootsForTesting
        val isAllowed = if (testRoots != null) {
            testRoots.any { root ->
                val rootPath = runCatching { root.canonicalPath }.getOrNull() ?: return@any false
                canonicalPath == rootPath || canonicalPath.startsWith("$rootPath/")
            }
        } else {
            canonicalPath.startsWith("/storage/") ||
                canonicalPath.startsWith("/sdcard/") ||
                canonicalPath.startsWith("/mnt/user/")
        }
        return if (isAllowed) canonical else null
    }

    @VisibleForTesting
    internal fun dispatchClipData(
        clipData: ClipData?,
        sourcePackageOverride: String? = null,
        traceOrigin: String = "direct"
    ) {
        if (clipData == null || clipData.itemCount <= 0) return

        val targetCallback: IClipboardMonitorCallback
        val eventSeq: Int
        synchronized(stateLock) {
            targetCallback = callback ?: return
            clipEventSeq++
            eventSeq = clipEventSeq
        }

        val imageItemIndex = ClipboardMonitorPolicy.chooseImageItemIndex(clipData)
        val candidateItem = if (imageItemIndex >= 0 && imageItemIndex < clipData.itemCount) {
            clipData.getItemAt(imageItemIndex)
        } else {
            null
        }
        val uri = candidateItem?.uri
        val mimesSummary = summarizeMimeTypes(clipData)
        if (uri != null) {
            val resolver = resolveEffectiveContentResolver()
            val mimeResolution = ClipboardMonitorPolicy.resolveImageOrClipMimeTypeWithSource(
                clipData = clipData,
                itemIndex = imageItemIndex
            ) { targetUri ->
                resolver?.getType(targetUri)
            }
            val resolvedMime = mimeResolution.mimeType
            emitTrace(
                "us.clip #$eventSeq origin=$traceOrigin items=${clipData.itemCount} mimes=[$mimesSummary] chosen=$imageItemIndex hasUri=true auth=${sanitizeAuthority(uri.authority)} mimeSrc=${mimeResolution.source}"
            )

            if (ClipboardMonitorPolicy.isSupportedImageMime(resolvedMime)) {
                val sourcePackage = sourcePackageOverride
                    ?.takeIf { it.isNotBlank() }
                    ?: ClipboardMonitorPolicy.extractSourcePackage(clipData)
                dispatchImageUri(
                    clipData = clipData,
                    targetCallback = targetCallback,
                    resolver = resolver,
                    uri = uri,
                    mimeType = resolvedMime!!.trim().lowercase(),
                    mimeSource = mimeResolution.source,
                    sourcePackage = sourcePackage
                )
                return
            }

            // If a URI has no text representation (e.g., application/pdf), reject quietly with diagnostic count.
            if (ClipboardMonitorPolicy.extractPlainText(clipData) == null) {
                logImageRejection(
                    reasonCode = REASON_MIME_UNRESOLVED,
                    exceptionClass = "none",
                    sourceAuthority = uri.authority,
                    mimeSource = mimeResolution.source
                )
                return
            }
        } else {
            emitTrace(
                "us.clip #$eventSeq origin=$traceOrigin items=${clipData.itemCount} mimes=[$mimesSummary] chosen=$imageItemIndex hasUri=false auth=none mimeSrc=none"
            )
            if (
                ClipboardMonitorPolicy.isSupportedImageMime(
                    ClipboardMonitorPolicy.extractMimeTypeFromDescription(clipData)
                ) && ClipboardMonitorPolicy.extractPlainText(clipData) == null
            ) {
                logImageRejection(
                    reasonCode = REASON_NO_IMAGE_ITEM,
                    exceptionClass = "none",
                    sourceAuthority = null,
                    mimeSource = ClipboardMonitorPolicy.MIME_SOURCE_DESCRIPTION
                )
                return
            }
        }

        val textToEmit: String
        synchronized(stateLock) {
            val currentCallback = callback ?: return
            if (currentCallback !== targetCallback) return
            val extracted = ClipboardMonitorPolicy.extractPlainText(clipData) ?: return
            if (!ClipboardMonitorPolicy.shouldEmit(extracted, lastEmittedText)) {
                return
            }
            lastEmittedText = extracted
            lastEmittedImageKey = null
            textToEmit = extracted
        }

        try {
            targetCallback.onClipboardTextChanged(textToEmit)
        } catch (e: DeadObjectException) {
            Log.w(TAG, "Text callback binder dead (${e.javaClass.simpleName}); stopping UserService listener")
            stopMonitoring()
        } catch (e: RemoteException) {
            Log.w(TAG, "Text callback IPC failed (${e.javaClass.simpleName}); keeping listener alive")
        } catch (t: Throwable) {
            Log.w(TAG, "Text callback failed (${t.javaClass.simpleName}); keeping listener alive")
        }
    }

    private fun dispatchImageUri(
        clipData: ClipData,
        targetCallback: IClipboardMonitorCallback,
        resolver: ContentResolver?,
        uri: Uri,
        mimeType: String,
        mimeSource: String,
        sourcePackage: String
    ) {
        if (resolver == null) {
            logImageRejection(
                reasonCode = REASON_OPEN_IO,
                exceptionClass = "NullResolver",
                sourceAuthority = uri.authority,
                mimeSource = mimeSource
            )
            emitTrace("us.open fail attempt=0 exc=NullResolver auth=${sanitizeAuthority(uri.authority)} mimeSrc=$mimeSource")
            return
        }
        val maxBytes = maxImageBytesForTesting

        // Pre-check OpenableColumns.SIZE before opening any PFD to avoid wasted I/O / IPC.
        var reportedSizeBytes = -1L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (idx >= 0 && !cursor.isNull(idx)) {
                        reportedSizeBytes = cursor.getLong(idx)
                    }
                }
            }
        }
        if (reportedSizeBytes > maxBytes) {
            logImageRejection(
                reasonCode = REASON_OVERSIZE,
                exceptionClass = "none",
                sourceAuthority = uri.authority,
                mimeSource = mimeSource
            )
            emitTrace("us.open skip code=oversize reportedBytes=$reportedSizeBytes auth=${sanitizeAuthority(uri.authority)} mimeSrc=$mimeSource")
            return
        }

        val dedupeKey = ClipboardMonitorPolicy.buildImageClipDedupeKey(
            clipData = clipData,
            uri = uri,
            mimeType = mimeType,
            reportedSizeBytes = reportedSizeBytes
        )
        synchronized(stateLock) {
            val currentCallback = callback ?: return
            if (currentCallback !== targetCallback) return
            if (dedupeKey == lastEmittedImageKey) {
                return
            }
        }

        val delays = retryDelaysMsForTesting
        val maxAttempts = delays.size + 1

        for (attempt in 0 until maxAttempts) {
            synchronized(stateLock) {
                if (callback !== targetCallback) return
            }

            var transferPfd: ParcelFileDescriptor? = null
            var shouldRetry = false
            var failureReasonCode = REASON_OPEN_IO
            var failureExceptionClass = "unknown"

            try {
                transferPfd = resolver.openFileDescriptor(uri, "r")
                if (transferPfd == null) {
                    failureReasonCode = REASON_OPEN_IO
                    failureExceptionClass = "NullPfd"
                    shouldRetry = true
                } else {
                    val statSize = runCatching { transferPfd.statSize }.getOrDefault(-1L)
                    if (statSize > maxBytes) {
                        logImageRejection(
                            reasonCode = REASON_OVERSIZE,
                            exceptionClass = "none",
                            sourceAuthority = uri.authority,
                            mimeSource = mimeSource
                        )
                        emitTrace("us.open skip code=oversize statBytes=$statSize auth=${sanitizeAuthority(uri.authority)} mimeSrc=$mimeSource")
                        return
                    }
                    emitTrace("us.open ok attempt=${attempt + 1} auth=${sanitizeAuthority(uri.authority)} statBytes=$statSize reportedBytes=$reportedSizeBytes mimeSrc=$mimeSource")
                    val transferSizeBytes = if (reportedSizeBytes >= 0L) reportedSizeBytes else -1L
                    try {
                        targetCallback.onClipboardImageReceived(
                            transferPfd,
                            mimeType,
                            transferSizeBytes,
                            sourcePackage
                        )
                        synchronized(stateLock) {
                            if (callback === targetCallback) {
                                lastEmittedImageKey = dedupeKey
                                lastEmittedText = null
                            }
                        }
                        return
                    } catch (e: DeadObjectException) {
                        Log.w(
                            TAG,
                            "Image callback binder dead (${e.javaClass.simpleName}); stopping UserService listener"
                        )
                        emitTrace("us.open cb_dead exc=${e.javaClass.simpleName}")
                        stopMonitoring()
                        return
                    } catch (t: Throwable) {
                        logImageRejection(
                            reasonCode = REASON_IMPORT_FAIL,
                            exceptionClass = t.javaClass.simpleName.ifBlank { "Throwable" },
                            sourceAuthority = uri.authority,
                            mimeSource = mimeSource
                        )
                        emitTrace("us.open cb_fail exc=${t.javaClass.simpleName.ifBlank { "Throwable" }} auth=${sanitizeAuthority(uri.authority)}")
                        return
                    }
                }
            } catch (e: SecurityException) {
                failureReasonCode = REASON_OPEN_SECURITY
                failureExceptionClass = e.javaClass.simpleName
                shouldRetry = true
            } catch (e: FileNotFoundException) {
                failureReasonCode = REASON_OPEN_IO
                failureExceptionClass = e.javaClass.simpleName
                shouldRetry = true
            } catch (e: IOException) {
                failureReasonCode = REASON_OPEN_IO
                failureExceptionClass = e.javaClass.simpleName
                shouldRetry = true
            } catch (t: Throwable) {
                logImageRejection(
                    reasonCode = REASON_IMPORT_FAIL,
                    exceptionClass = t.javaClass.simpleName.ifBlank { "Throwable" },
                    sourceAuthority = uri.authority,
                    mimeSource = mimeSource
                )
                return
            } finally {
                runCatching { transferPfd?.close() }
            }

            if (shouldRetry) {
                emitTrace("us.open fail attempt=${attempt + 1}/$maxAttempts code=$failureReasonCode exc=$failureExceptionClass auth=${sanitizeAuthority(uri.authority)} mimeSrc=$mimeSource")
                if (attempt < delays.size) {
                    retryAttemptCount++
                    val delayMs = delays[attempt]
                    Log.d(
                        TAG,
                        "Retrying clipboard image open (attempt=${attempt + 2}/$maxAttempts, delayMs=$delayMs, code=$failureReasonCode, exc=$failureExceptionClass)"
                    )
                    try {
                        sleepForTesting?.invoke(delayMs) ?: Thread.sleep(delayMs)
                    } catch (_: InterruptedException) {
                        return
                    }
                } else {
                    if (failureReasonCode == REASON_OPEN_SECURITY) {
                        val dataPath = resolveDataFilePath(resolver, uri)
                        val localFile = resolveReadableAllowedLocalFile(dataPath)
                        if (localFile != null) {
                            var filePfd: ParcelFileDescriptor? = null
                            try {
                                filePfd = ParcelFileDescriptor.open(localFile, ParcelFileDescriptor.MODE_READ_ONLY)
                                val statSize = runCatching { filePfd.statSize }.getOrDefault(-1L)
                                if (statSize > maxBytes) {
                                    logImageRejection(
                                        reasonCode = REASON_OVERSIZE,
                                        exceptionClass = "none",
                                        sourceAuthority = uri.authority,
                                        mimeSource = mimeSource
                                    )
                                    emitTrace("us.open fileio skip code=oversize statBytes=$statSize auth=${sanitizeAuthority(uri.authority)}")
                                    return
                                }
                                emitTrace("us.open fileio ok auth=${sanitizeAuthority(uri.authority)} statBytes=$statSize mimeSrc=$mimeSource")
                                val transferSizeBytes = if (reportedSizeBytes >= 0L) reportedSizeBytes else -1L
                                targetCallback.onClipboardImageReceived(
                                    filePfd,
                                    mimeType,
                                    transferSizeBytes,
                                    sourcePackage
                                )
                                synchronized(stateLock) {
                                    if (callback === targetCallback) {
                                        lastEmittedImageKey = dedupeKey
                                        lastEmittedText = null
                                    }
                                }
                                return
                            } catch (e: DeadObjectException) {
                                Log.w(TAG, "Image callback binder dead (${e.javaClass.simpleName}); stopping UserService listener")
                                emitTrace("us.open cb_dead exc=${e.javaClass.simpleName}")
                                stopMonitoring()
                                return
                            } catch (t: Throwable) {
                                emitTrace("us.open fileio fail exc=${t.javaClass.simpleName.ifBlank { "Throwable" }} auth=${sanitizeAuthority(uri.authority)}")
                            } finally {
                                runCatching { filePfd?.close() }
                            }
                        } else {
                            emitTrace("us.open fileio fail exc=NoDataFile auth=${sanitizeAuthority(uri.authority)}")
                        }
                        runCatching {
                            targetCallback.onImageClipPending(uri.toString(), mimeType)
                            emitTrace("us.pending sent auth=${sanitizeAuthority(uri.authority)} mimeSrc=$mimeSource")
                        }.onFailure { t ->
                            if (t is DeadObjectException) {
                                stopMonitoring()
                                return
                            }
                            emitTrace("us.pending fail exc=${t.javaClass.simpleName.ifBlank { "Throwable" }}")
                        }
                    }
                    logImageRejection(
                        reasonCode = failureReasonCode,
                        exceptionClass = failureExceptionClass,
                        sourceAuthority = uri.authority,
                        mimeSource = mimeSource
                    )
                    return
                }
            }
        }
    }

    private fun attachSystemIClipboardListener(): Boolean {
        return try {
            val serviceManagerClass = Class.forName("android.os.ServiceManager")
            val getServiceMethod = serviceManagerClass.getMethod("getService", String::class.java)
            val clipboardBinder = getServiceMethod.invoke(null, Context.CLIPBOARD_SERVICE) as? IBinder
                ?: run {
                    emitTraceLocked("us.listen sys_unavail reason=no_binder uid=${Process.myUid()}")
                    return false
                }

            val stubClass = Class.forName("android.content.IClipboard\$Stub")
            val asInterfaceMethod = stubClass.getMethod("asInterface", IBinder::class.java)
            val iClipboard = asInterfaceMethod.invoke(null, clipboardBinder) ?: run {
                emitTraceLocked("us.listen sys_unavail reason=no_interface uid=${Process.myUid()}")
                return false
            }

            val listenerInterface = Class.forName("android.content.IOnPrimaryClipChangedListener")
            var proxyRef: Any? = null
            val listenerBinder = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    return when (code) {
                        INTERFACE_TRANSACTION -> {
                            reply?.writeString(CLIP_LISTENER_DESCRIPTOR)
                            true
                        }
                        FIRST_CALL_TRANSACTION -> {
                            data.enforceInterface(CLIP_LISTENER_DESCRIPTOR)
                            handleClipChangedFromSystemIClipboard()
                            true
                        }
                        else -> super.onTransact(code, data, reply, flags)
                    }
                }
            }

            val proxy = Proxy.newProxyInstance(
                listenerInterface.classLoader,
                arrayOf(listenerInterface)
            ) { _, method, _ ->
                when (method.name) {
                    "asBinder" -> listenerBinder
                    "dispatchPrimaryClipChanged" -> {
                        handleClipChangedFromSystemIClipboard()
                        Unit
                    }
                    "equals" -> false
                    "hashCode" -> System.identityHashCode(proxyRef)
                    "toString" -> "CartinoClipChangedListenerProxy"
                    else -> null
                }
            }
            proxyRef = proxy
            (proxy as? IInterface)?.let {
                listenerBinder.attachInterface(it, CLIP_LISTENER_DESCRIPTOR)
            }

            val callingPkg = resolveShellCallingPackage()
            val userId = resolveUserId()

            val addMethod = findBestIClipboardMethod(
                iClipboard.javaClass,
                "addPrimaryClipChangedListener",
                listenerInterface
            ) ?: run {
                emitTraceLocked("us.listen sys_unavail reason=no_method uid=${Process.myUid()}")
                return false
            }

            val args = buildMethodArgs(
                parameterTypes = addMethod.parameterTypes,
                listenerProxy = proxy,
                listenerInterface = listenerInterface,
                callingPackage = callingPkg,
                userId = userId
            )
            addMethod.invoke(iClipboard, *args)

            val deathRecipient = IBinder.DeathRecipient {
                Log.w(TAG, "System IClipboard binder died; re-attaching listener")
                emitTrace("us.listen binder_died reattach")
                reattachListenerAfterSystemDeath()
            }
            runCatching { clipboardBinder.linkToDeath(deathRecipient, 0) }

            systemIClipboard = iClipboard
            systemClipboardBinder = clipboardBinder
            systemDeathRecipient = deathRecipient
            systemListenerProxy = proxy
            systemCallingPackage = callingPkg
            systemUserId = userId
            val sig = addMethod.parameterTypes.joinToString(",") { it.simpleName }
            emitTraceLocked("us.listen ok method=${addMethod.name}($sig) callingPkg=$callingPkg uid=${Process.myUid()} userId=$userId")
            true
        } catch (e: Throwable) {
            Log.d(TAG, "Direct IClipboard attach unavailable (${e.javaClass.simpleName}); checking fallback")
            emitTraceLocked("us.listen sys_fail exc=${e.javaClass.simpleName} uid=${Process.myUid()}")
            systemIClipboard = null
            systemClipboardBinder = null
            systemDeathRecipient = null
            systemListenerProxy = null
            false
        }
    }

    private fun detachSystemIClipboardListener() {
        val iClipboard = systemIClipboard
        val proxy = systemListenerProxy
        val binder = systemClipboardBinder
        val recipient = systemDeathRecipient
        systemIClipboard = null
        systemClipboardBinder = null
        systemDeathRecipient = null
        systemListenerProxy = null
        if (binder != null && recipient != null) {
            runCatching { binder.unlinkToDeath(recipient, 0) }
        }
        if (iClipboard == null || proxy == null) return

        runCatching {
            val listenerInterface = Class.forName("android.content.IOnPrimaryClipChangedListener")
            val removeMethod = findBestIClipboardMethod(
                iClipboard.javaClass,
                "removePrimaryClipChangedListener",
                listenerInterface
            ) ?: return@runCatching
            val args = buildMethodArgs(
                parameterTypes = removeMethod.parameterTypes,
                listenerProxy = proxy,
                listenerInterface = listenerInterface,
                callingPackage = systemCallingPackage,
                userId = systemUserId
            )
            removeMethod.invoke(iClipboard, *args)
        }
    }

    private fun readPrimaryClipFromSystemIClipboard(): ClipData? {
        val iClipboard = systemIClipboard ?: return null
        return try {
            val getMethod = findBestIClipboardMethod(
                iClipboard.javaClass,
                "getPrimaryClip",
                listenerInterface = null
            ) ?: return null
            val args = buildMethodArgs(
                parameterTypes = getMethod.parameterTypes,
                listenerProxy = null,
                listenerInterface = null,
                callingPackage = systemCallingPackage,
                userId = systemUserId
            )
            getMethod.invoke(iClipboard, *args) as? ClipData
        } catch (_: Throwable) {
            null
        }
    }

    private fun readPrimaryClipSourceFromSystemIClipboard(): String? {
        val iClipboard = systemIClipboard ?: return null
        return try {
            val getMethod = findBestIClipboardMethod(
                iClipboard.javaClass,
                "getPrimaryClipSource",
                listenerInterface = null
            ) ?: return null
            val args = buildMethodArgs(
                parameterTypes = getMethod.parameterTypes,
                listenerProxy = null,
                listenerInterface = null,
                callingPackage = systemCallingPackage,
                userId = systemUserId
            )
            getMethod.invoke(iClipboard, *args) as? String
        } catch (_: Throwable) {
            null
        }
    }

    private fun attachFallbackClipboardManagerListener(): Boolean {
        val context = serviceContext ?: return false
        return try {
            val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return false
            val listener = ClipboardManager.OnPrimaryClipChangedListener {
                try {
                    val clip = runCatching { manager.primaryClip }.getOrNull()
                    dispatchClipData(clip, traceOrigin = "fallback")
                } catch (t: Throwable) {
                    Log.w(TAG, "Fallback listener dispatch error (${t.javaClass.simpleName})")
                    emitTrace("us.fallback fail exc=${t.javaClass.simpleName}")
                }
            }
            manager.addPrimaryClipChangedListener(listener)
            fallbackClipboardManager = manager
            fallbackListener = listener
            emitTraceLocked("us.listen fallback_ok callingPkg=$SHELL_PACKAGE_NAME uid=${Process.myUid()}")
            true
        } catch (t: Throwable) {
            emitTraceLocked("us.listen fallback_fail exc=${t.javaClass.simpleName} uid=${Process.myUid()}")
            fallbackClipboardManager = null
            fallbackListener = null
            false
        }
    }

    private fun detachFallbackClipboardManagerListener() {
        val manager = fallbackClipboardManager
        val listener = fallbackListener
        fallbackClipboardManager = null
        fallbackListener = null
        if (manager != null && listener != null) {
            runCatching { manager.removePrimaryClipChangedListener(listener) }
        }
    }

    private fun resolveShellCallingPackage(): String {
        return when (Process.myUid()) {
            Process.SHELL_UID -> SHELL_PACKAGE_NAME
            0 -> ROOT_CALLING_PACKAGE
            else -> SHELL_PACKAGE_NAME
        }
    }

    private fun resolveUserId(): Int {
        return Process.myUid() / PER_USER_RANGE
    }

    private fun findBestIClipboardMethod(
        clazz: Class<*>,
        name: String,
        listenerInterface: Class<*>?
    ): Method? {
        val candidates = clazz.methods.filter { method ->
            if (method.name != name) return@filter false
            val params = method.parameterTypes
            if (listenerInterface != null) {
                params.isNotEmpty() &&
                    params[0].isAssignableFrom(listenerInterface) &&
                    params.drop(1).all { it == String::class.java || it == Int::class.javaPrimitiveType }
            } else {
                params.all { it == String::class.java || it == Int::class.javaPrimitiveType }
            }
        }
        return candidates.maxByOrNull { it.parameterTypes.size }
    }

    private fun buildMethodArgs(
        parameterTypes: Array<Class<*>>,
        listenerProxy: Any?,
        listenerInterface: Class<*>?,
        callingPackage: String,
        userId: Int
    ): Array<Any?> {
        var stringIndex = 0
        var intIndex = 0
        return Array(parameterTypes.size) { index ->
            val type = parameterTypes[index]
            when {
                listenerInterface != null && index == 0 && type.isAssignableFrom(listenerInterface) -> {
                    listenerProxy
                }
                type == String::class.java -> {
                    val value = if (stringIndex == 0) callingPackage else null
                    stringIndex++
                    value
                }
                type == Int::class.javaPrimitiveType -> {
                    val value = if (intIndex == 0) userId else DEFAULT_DEVICE_ID
                    intIndex++
                    value
                }
                else -> null
            }
        }
    }

    companion object {
        private const val TAG = "CLIPBOARD_MONITOR"
        private const val CLIP_LISTENER_DESCRIPTOR = "android.content.IOnPrimaryClipChangedListener"
        internal const val SHELL_PACKAGE_NAME = "com.android.shell"
        private const val ROOT_CALLING_PACKAGE = "android"
        private const val PER_USER_RANGE = 100_000
        private const val DEFAULT_DEVICE_ID = 0
        private val DEFAULT_RETRY_DELAYS_MS = listOf(250L, 750L)

        internal const val REASON_NO_IMAGE_ITEM = "no_image_item"
        internal const val REASON_MIME_UNRESOLVED = "mime_unresolved"
        internal const val REASON_OPEN_SECURITY = "open_security"
        internal const val REASON_OPEN_IO = "open_io"
        internal const val REASON_OVERSIZE = "oversize"
        internal const val REASON_IMPORT_FAIL = "import_fail"
        internal const val SCREENSHOT_SOURCE_PACKAGE = "screenshot"

        internal fun isScreenshotMediaRow(
            relativePath: String?,
            dataPath: String?,
            displayName: String?
        ): Boolean {
            if (relativePath?.contains("Screenshots", ignoreCase = true) == true) return true
            if (dataPath?.contains("/Screenshots/", ignoreCase = true) == true) return true
            if (displayName?.trim()?.startsWith("Screenshot", ignoreCase = true) == true) return true
            return false
        }
    }
}

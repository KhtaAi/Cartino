package com.example.util

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.model.ClipboardItem
import com.example.shizuku.ClipboardMonitorPolicy
import com.example.shizuku.ClipboardMonitorUserService
import com.example.shizuku.IClipboardMonitor
import com.example.shizuku.IClipboardMonitorCallback
import rikka.shizuku.Shizuku
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Persistent foreground service for continuous system clipboard monitoring via a privileged
 * Shizuku [ClipboardMonitorUserService] over AIDL.
 *
 * Stage 2 scope:
 * - Maintains the LOW-importance silent persistent notification and START_STICKY pref guard.
 * - Binds [ClipboardMonitorUserService] with daemon=false when enabled and Shizuku is ready.
 * - Receives plain-text clipboard changes via [IClipboardMonitorCallback] and persists them
 *   via [ClipboardVaultManager.recordCopyAsync] with respectInAppCapturePref=false.
 * - Attempts at most one rebind on unexpected disconnection/binder death if Shizuku remains
 *   ready; otherwise stops foreground and stops self cleanly.
 * - Never writes to the system clipboard, never calls ClipboardAutoClearManager, and never
 *   logs clipboard content.
 */
class ClipboardMonitorService : Service() {

    internal interface MonitorBridge {
        fun bindAndStart(
            callback: IClipboardMonitorCallback,
            onDisconnected: () -> Unit
        ): Boolean

        fun scanScreenshots(sinceMillis: Long): Int = 0

        fun setOnConnectedListener(onConnected: (() -> Unit)?) {}

        fun stopAndUnbind(remove: Boolean = true)
    }

    private class RealShizukuMonitorBridge(
        context: Context
    ) : MonitorBridge {

        private val userServiceArgs: Shizuku.UserServiceArgs = ShizukuHelper.buildUserServiceArgs(
            context = context.applicationContext,
            serviceClass = ClipboardMonitorUserService::class.java,
            processNameSuffix = USER_SERVICE_PROCESS_SUFFIX
        )

        private var remoteMonitor: IClipboardMonitor? = null
        private var activeCallback: IClipboardMonitorCallback? = null
        private var disconnectCallback: (() -> Unit)? = null
        private var connectedCallback: (() -> Unit)? = null
        private var isBound: Boolean = false

        private val serviceConnection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (service == null || !service.pingBinder()) {
                    disconnectCallback?.invoke()
                    return
                }
                val monitor = IClipboardMonitor.Stub.asInterface(service)
                remoteMonitor = monitor
                val callback = activeCallback ?: return
                try {
                    monitor.startMonitoring(callback)
                    SyncLogger.log(SYNC_LOG_TAG, "سرویس رصد کلیپ‌بورد متصل شد")
                    connectedCallback?.invoke()
                } catch (_: Throwable) {
                    remoteMonitor = null
                    disconnectCallback?.invoke()
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                remoteMonitor = null
                disconnectCallback?.invoke()
            }

            override fun onBindingDied(name: ComponentName?) {
                remoteMonitor = null
                disconnectCallback?.invoke()
            }

            override fun onNullBinding(name: ComponentName?) {
                remoteMonitor = null
                disconnectCallback?.invoke()
            }
        }

        override fun setOnConnectedListener(onConnected: (() -> Unit)?) {
            connectedCallback = onConnected
        }

        override fun bindAndStart(
            callback: IClipboardMonitorCallback,
            onDisconnected: () -> Unit
        ): Boolean {
            activeCallback = callback
            disconnectCallback = onDisconnected
            isBound = true
            val bound = ShizukuHelper.bindUserService(userServiceArgs, serviceConnection)
            if (!bound) {
                isBound = false
                activeCallback = null
                disconnectCallback = null
            }
            return bound
        }

        override fun scanScreenshots(sinceMillis: Long): Int {
            val monitor = remoteMonitor ?: return -1
            return runCatching { monitor.scanScreenshots(sinceMillis) }.getOrDefault(-1)
        }

        override fun stopAndUnbind(remove: Boolean) {
            activeCallback = null
            disconnectCallback = null
            connectedCallback = null
            val monitor = remoteMonitor
            remoteMonitor = null
            if (monitor != null) {
                runCatching { monitor.stopMonitoring() }
            }
            if (isBound) {
                isBound = false
                ShizukuHelper.unbindUserService(userServiceArgs, serviceConnection, remove)
            }
        }
    }

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private var activeBridge: MonitorBridge? = null
    private var isBinderDeadListenerRegistered: Boolean = false
    private var isScreenshotPrefListenerRegistered: Boolean = false
    private var screenshotObserver: ContentObserver? = null
    private val screenshotScanInFlight = AtomicBoolean(false)
    private val pendingScreenshotRescan = AtomicBoolean(false)
    private var isStopping: Boolean = false
    private var hasAttemptedRebind: Boolean = false

    @VisibleForTesting
    internal var isClipListenerRegistered: Boolean = false
        private set

    @VisibleForTesting
    internal var isScreenshotObserverRegistered: Boolean = false
        private set

    @VisibleForTesting
    internal var screenshotObserverForTesting: ContentObserver?
        get() = screenshotObserver
        set(value) {
            screenshotObserver = value
        }

    @VisibleForTesting
    internal var screenshotContentUriForTesting: Uri? = null

    @VisibleForTesting
    internal var clockMillisForTesting: (() -> Long)? = null

    @VisibleForTesting
    internal var clipChangedEventCount: Int = 0
        private set

    @VisibleForTesting
    internal var imageReceivedEventCount: Int = 0
        private set

    @VisibleForTesting
    internal var imageRejectedEventCount: Int = 0
        private set

    private var imageCallbackEventCount: Int = 0

    @VisibleForTesting
    internal var onImageReceivedPreHookForTesting: (() -> Unit)? = null

    private fun sanitizeImageRejectionReason(t: Throwable): String {
        return when (t) {
            is ClipboardMediaTooLargeException -> "حجم_بیش_از_سقف"
            is SecurityException -> "عدم_دسترسی"
            is java.io.FileNotFoundException -> "فایل_یافت_نشد"
            is java.io.IOException -> "خطای_ورودی_خروجی"
            else -> t.javaClass.simpleName.ifBlank { "خطای_داخلی" }
        }
    }

    private fun mapImageRejectionCode(t: Throwable): String {
        return when (t) {
            is ClipboardMediaTooLargeException -> REASON_OVERSIZE
            is SecurityException -> REASON_OPEN_SECURITY
            is java.io.FileNotFoundException, is java.io.IOException -> REASON_OPEN_IO
            else -> REASON_IMPORT_FAIL
        }
    }

    private fun logImageRejection(
        persianReason: String,
        reasonCode: String,
        exceptionClass: String = "none"
    ) {
        imageRejectedEventCount++
        SyncLogger.log(
            SYNC_LOG_TAG,
            "رد تصویر کلیپ‌بورد: دلیل=$persianReason، code=$reasonCode، exc=$exceptionClass، authority=none، mimeSource=ipc، شمارنده=$imageRejectedEventCount"
        )
        ClipboardMonitorTrace.record("app.img.reject #$imageRejectedEventCount code=$reasonCode exc=$exceptionClass")
    }

    private val monitorCallback = object : IClipboardMonitorCallback.Stub() {
        override fun onClipboardTextChanged(text: String?) {
            try {
                if (isStopping || !isMonitorEnabled(this@ClipboardMonitorService)) {
                    mainHandler.post { stopForegroundAndSelf() }
                    return
                }
                val plainText = ClipboardMonitorPolicy.normalizePlainText(text) ?: return
                clipChangedEventCount++
                // Diagnostic log only; strictly never log clipboard text content.
                SyncLogger.log(SYNC_LOG_TAG, "تغییر کلیپ‌بورد دریافت شد (شمارنده=$clipChangedEventCount)")
                ClipboardMonitorTrace.record("app.text #$clipChangedEventCount")
                Log.d(TAG, "Clipboard event forwarded to vault (count=$clipChangedEventCount)")
                ClipboardVaultManager.recordCopyAsync(
                    context = this@ClipboardMonitorService,
                    content = plainText,
                    name = "",
                    direction = ClipboardItem.DIRECTION_AUTO,
                    isSensitive = false,
                    respectInAppCapturePref = false
                )
            } catch (t: Throwable) {
                Log.w(TAG, "Clipboard text callback error isolated (${t.javaClass.simpleName})")
            }
        }

        override fun onClipboardImageReceived(
            pfd: ParcelFileDescriptor?,
            mimeType: String?,
            sizeBytes: Long,
            sourcePackage: String?
        ) {
            var pfdOwnedByAsync = false
            try {
                imageCallbackEventCount++
                val recvSeq = imageCallbackEventCount
                val safeRecvMime = sanitizeDiagnosticToken(mimeType?.replace('/', '_'))
                val safeRecvSrc = sanitizeDiagnosticToken(sourcePackage)
                ClipboardMonitorTrace.record("app.img.recv #$recvSeq mime=$safeRecvMime sizeHint=$sizeBytes src=$safeRecvSrc")
                if (pfd == null) {
                    logImageRejection(
                        persianReason = "نبود_توصیفگر_فایل",
                        reasonCode = REASON_OPEN_IO,
                        exceptionClass = "NullPfd"
                    )
                    return
                }
                if (isStopping || !isMonitorEnabled(this@ClipboardMonitorService)) {
                    mainHandler.post { stopForegroundAndSelf() }
                    return
                }
                val cleanMime = mimeType?.trim().orEmpty()
                if (!ClipboardMonitorPolicy.isSupportedImageMime(cleanMime)) {
                    logImageRejection(
                        persianReason = "نوع_نامعتبر",
                        reasonCode = REASON_MIME_UNRESOLVED
                    )
                    return
                }
                if (sizeBytes > ClipboardMediaStorage.MAX_IMAGE_BYTES) {
                    logImageRejection(
                        persianReason = "حجم_بیش_از_سقف",
                        reasonCode = REASON_OVERSIZE
                    )
                    return
                }

                onImageReceivedPreHookForTesting?.invoke()

                pfdOwnedByAsync = true
                ClipboardVaultManager.launchTrackedMonitorIo {
                    var stream: FileInputStream? = null
                    try {
                        if (isStopping || !isMonitorEnabled(this@ClipboardMonitorService)) {
                            logImageRejection(
                                persianReason = "غیرفعال_بودن_رصد",
                                reasonCode = REASON_IMPORT_FAIL
                            )
                            return@launchTrackedMonitorIo
                        }
                        stream = FileInputStream(pfd.fileDescriptor)
                        val imported = ClipboardMediaStorage.importFromStream(
                            context = this@ClipboardMonitorService,
                            inputStream = stream,
                            mimeType = cleanMime,
                            sizeBytes = sizeBytes,
                            maxImageBytes = ClipboardMediaStorage.MAX_IMAGE_BYTES
                        )
                        if (imported.sizeBytes <= 0L) {
                            runCatching { ClipboardMediaStorage.delete(this@ClipboardMonitorService, imported.storageName) }
                            logImageRejection(
                                persianReason = "فایل_خالی",
                                reasonCode = REASON_IMPORT_FAIL
                            )
                            return@launchTrackedMonitorIo
                        }
                        val resolvedMime = ClipboardVaultManager.resolveImageMimeType(cleanMime)
                        var recorded: ClipboardItem? = null
                        ClipboardVaultManager.recordImageCopyAsync(
                            context = this@ClipboardMonitorService,
                            storageName = imported.storageName,
                            mimeType = resolvedMime,
                            sizeBytes = imported.sizeBytes,
                            sha256 = imported.sha256,
                            name = "",
                            isSensitive = false,
                            respectInAppCapturePref = false
                        ) { result ->
                            recorded = result
                        }?.join()

                        if (recorded != null) {
                            imageReceivedEventCount++
                            val shortSha = imported.sha256.take(8)
                            SyncLogger.log(
                                SYNC_LOG_TAG,
                                "ثبت تصویر کلیپ‌بورد: sha256=$shortSha…، sizeBytes=${imported.sizeBytes}، mimeType=$resolvedMime، شمارنده=$imageReceivedEventCount"
                            )
                            ClipboardMonitorTrace.record("app.img.import ok #$imageReceivedEventCount bytes=${imported.sizeBytes} mime=$resolvedMime sha=$shortSha")
                            Log.d(TAG, "Clipboard image recorded (count=$imageReceivedEventCount, bytes=${imported.sizeBytes})")
                        } else {
                            runCatching { ClipboardMediaStorage.delete(this@ClipboardMonitorService, imported.storageName) }
                            logImageRejection(
                                persianReason = "ثبت_ناموفق",
                                reasonCode = REASON_IMPORT_FAIL
                            )
                        }
                    } catch (t: Throwable) {
                        val reason = sanitizeImageRejectionReason(t)
                        val code = mapImageRejectionCode(t)
                        logImageRejection(
                            persianReason = reason,
                            reasonCode = code,
                            exceptionClass = t.javaClass.simpleName.ifBlank { "Throwable" }
                        )
                        Log.w(TAG, "Clipboard image rejected: $reason (code=$code, count=$imageRejectedEventCount)")
                    } finally {
                        runCatching { stream?.close() }
                        runCatching { pfd.close() }
                    }
                }
            } catch (t: Throwable) {
                pfdOwnedByAsync = false
                val reason = sanitizeImageRejectionReason(t)
                val code = mapImageRejectionCode(t)
                runCatching {
                    logImageRejection(
                        persianReason = reason,
                        reasonCode = code,
                        exceptionClass = t.javaClass.simpleName.ifBlank { "Throwable" }
                    )
                }
                Log.w(TAG, "Clipboard image callback error isolated: $reason (code=$code, count=$imageRejectedEventCount)")
            } finally {
                if (!pfdOwnedByAsync) {
                    runCatching { pfd?.close() }
                }
            }
        }

        override fun onDiagnosticEvent(
            code: String?,
            exceptionClass: String?,
            authority: String?,
            mimeSource: String?
        ) {
            try {
                val safeCode = sanitizeDiagnosticToken(code)
                val safeExc = sanitizeDiagnosticToken(exceptionClass)
                val safeAuthority = sanitizeDiagnosticAuthority(authority)
                val safeMimeSource = sanitizeDiagnosticToken(mimeSource)
                SyncLogger.log(
                    SYNC_LOG_TAG,
                    "تشخیص رد تصویر کلیپ‌بورد: code=$safeCode، exc=$safeExc، authority=$safeAuthority، mimeSource=$safeMimeSource"
                )
                ClipboardMonitorTrace.record("app.diag code=$safeCode exc=$safeExc auth=$safeAuthority mimeSrc=$safeMimeSource")
            } catch (t: Throwable) {
                Log.w(TAG, "Diagnostic event callback error isolated (${t.javaClass.simpleName})")
            }
        }

        override fun onTraceEvent(line: String?) {
            try {
                ClipboardMonitorTrace.record(line)
            } catch (t: Throwable) {
                Log.w(TAG, "Trace event callback error isolated (${t.javaClass.simpleName})")
            }
        }

        override fun onImageClipPending(uriString: String?, mimeType: String?) {
            try {
                val cleanUri = uriString?.trim().orEmpty()
                if (cleanUri.isEmpty()) return
                val parsed = runCatching { Uri.parse(cleanUri) }.getOrNull() ?: return
                val scheme = parsed.scheme?.lowercase().orEmpty()
                if (scheme != "content" && scheme != "file") return
                val cleanMime = mimeType?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "image/*"
                setPendingImageClip(this@ClipboardMonitorService, cleanUri, cleanMime)
                val safeAuth = sanitizeDiagnosticAuthority(parsed.authority)
                val safeMime = sanitizeDiagnosticToken(cleanMime.replace('/', '_'))
                ClipboardMonitorTrace.record("app.pending.recv auth=$safeAuth mime=$safeMime")
                SyncLogger.log(
                    SYNC_LOG_TAG,
                    "تصویر در انتظار بازیابی در پیش‌زمینه ثبت شد: authority=$safeAuth، mime=$cleanMime"
                )
            } catch (t: Throwable) {
                Log.w(TAG, "Pending image callback error isolated (${t.javaClass.simpleName})")
            }
        }
    }

    private fun sanitizeDiagnosticToken(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return "none"
        return if (trimmed.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }) {
            trimmed
        } else {
            "none"
        }
    }

    private fun sanitizeDiagnosticAuthority(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.contains('/') || trimmed.contains('\\') || trimmed.contains('\n')) {
            return "none"
        }
        return trimmed
    }

    private val screenshotPrefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == PREF_CLIPBOARD_MONITOR_SCREENSHOTS_ENABLED) {
            mainHandler.post {
                if (isStopping || !isMonitorEnabled(this) || !ShizukuHelper.isFullyReady(this)) {
                    unregisterScreenshotObserver()
                } else if (isScreenshotWatchEnabled(this)) {
                    registerScreenshotObserverIfNeeded()
                    triggerScreenshotScan()
                } else {
                    unregisterScreenshotObserver()
                }
            }
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        Log.w(TAG, "Shizuku binder disconnected; handling disconnect")
        mainHandler.post {
            handleBridgeDisconnected()
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_MONITOR) {
            Log.d(TAG, "Received ACTION_STOP_MONITOR; stopping service")
            SyncLogger.log(SYNC_LOG_TAG, "توقف رصد کلیپ‌بورد توسط کاربر")
            setMonitorEnabled(this, false)
            stopForegroundAndSelf()
            return START_NOT_STICKY
        }

        // START_STICKY guard: avoid running unexpectedly (e.g. after reboot or sticky restart)
        // when the monitor toggle is disabled or Shizuku is no longer available/permitted.
        if (!isMonitorEnabled(this) || !ShizukuHelper.isFullyReady(this)) {
            Log.d(
                TAG,
                "Monitor guard failed (enabled=${isMonitorEnabled(this)}, ready=${ShizukuHelper.isFullyReady(this)}); stopping self"
            )
            stopForegroundAndSelf()
            return START_NOT_STICKY
        }

        isStopping = false
        hasAttemptedRebind = false

        startMonitorForeground()
        registerBinderDeadListenerIfNeeded()
        registerScreenshotPrefListenerIfNeeded()

        if (!bindBridgeIfNeeded()) {
            handleBridgeDisconnected()
            if (isStopping) {
                return START_NOT_STICKY
            }
        } else {
            registerScreenshotObserverIfNeeded()
            triggerScreenshotScan()
        }

        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        isStopping = true
        unregisterScreenshotPrefListenerIfNeeded()
        cleanupBridgeAndListeners()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startMonitorForeground() {
        createNotificationChannel(this)
        val notification = buildNotification(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun bindBridgeIfNeeded(): Boolean {
        if (isClipListenerRegistered) return true
        val bridge = activeBridge ?: (bridgeFactoryForTesting?.invoke(this) ?: RealShizukuMonitorBridge(this))
            .also { activeBridge = it }

        bridge.setOnConnectedListener {
            mainHandler.post {
                if (!isStopping) {
                    registerScreenshotObserverIfNeeded()
                    triggerScreenshotScan()
                }
            }
        }

        val started = runCatching {
            bridge.bindAndStart(monitorCallback) {
                mainHandler.post { handleBridgeDisconnected() }
            }
        }.getOrDefault(false)

        return if (started) {
            isClipListenerRegistered = true
            SyncLogger.log(SYNC_LOG_TAG, "پل رصد کلیپ‌بورد متصل شد")
            Log.d(TAG, "Bound UserService clipboard monitor bridge")
            true
        } else {
            activeBridge = null
            isClipListenerRegistered = false
            false
        }
    }

    private fun handleBridgeDisconnected() {
        if (isStopping) return
        if (!isMonitorEnabled(this)) {
            stopForegroundAndSelf()
            return
        }

        unregisterScreenshotObserver()
        activeBridge?.stopAndUnbind(remove = true)
        activeBridge = null
        isClipListenerRegistered = false

        if (!hasAttemptedRebind && ShizukuHelper.isFullyReady(this)) {
            hasAttemptedRebind = true
            Log.w(TAG, "Clipboard monitor bridge disconnected; attempting one rebind")
            SyncLogger.log(SYNC_LOG_TAG, "تلاش مجدد برای اتصال به سرویس رصد کلیپ‌بورد")
            if (bindBridgeIfNeeded()) {
                registerScreenshotObserverIfNeeded()
                triggerScreenshotScan()
                return
            }
        }

        Log.w(TAG, "Shizuku or bridge unavailable; stopping monitor service")
        SyncLogger.log(SYNC_LOG_TAG, "عدم دسترسی به Shizuku؛ توقف سرویس رصد کلیپ‌بورد")
        stopForegroundAndSelf()
    }

    private fun registerBinderDeadListenerIfNeeded() {
        if (isBinderDeadListenerRegistered) return
        if (ShizukuHelper.addBinderDeadListener(binderDeadListener)) {
            isBinderDeadListenerRegistered = true
        }
    }

    private fun unregisterBinderDeadListenerIfNeeded() {
        if (!isBinderDeadListenerRegistered) return
        ShizukuHelper.removeBinderDeadListener(binderDeadListener)
        isBinderDeadListenerRegistered = false
    }

    private fun registerScreenshotPrefListenerIfNeeded() {
        if (isScreenshotPrefListenerRegistered) return
        applicationContext
            .getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(screenshotPrefListener)
        isScreenshotPrefListenerRegistered = true
    }

    private fun unregisterScreenshotPrefListenerIfNeeded() {
        if (!isScreenshotPrefListenerRegistered) return
        runCatching {
            applicationContext
                .getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
                .unregisterOnSharedPreferenceChangeListener(screenshotPrefListener)
        }
        isScreenshotPrefListenerRegistered = false
    }

    private fun registerScreenshotObserverIfNeeded() {
        if (isStopping) return
        if (!isMonitorEnabled(this) || !isScreenshotWatchEnabled(this) || !ShizukuHelper.isFullyReady(this)) {
            unregisterScreenshotObserver()
            return
        }
        if (isScreenshotObserverRegistered && screenshotObserver != null) return
        val observer = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                onChange(selfChange, null)
            }

            override fun onChange(selfChange: Boolean, uri: Uri?) {
                ClipboardMonitorTrace.record("app.obs fired hasUri=${uri != null}")
                triggerScreenshotScan()
            }
        }
        val targetUri = screenshotContentUriForTesting ?: MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val registered = runCatching {
            contentResolver.registerContentObserver(targetUri, true, observer)
            true
        }.getOrDefault(false)
        if (registered) {
            screenshotObserver = observer
            isScreenshotObserverRegistered = true
        }
    }

    private fun unregisterScreenshotObserver() {
        val observer = screenshotObserver
        screenshotObserver = null
        isScreenshotObserverRegistered = false
        if (observer != null) {
            runCatching { contentResolver.unregisterContentObserver(observer) }
        }
    }

    @VisibleForTesting
    internal fun triggerScreenshotScan() {
        if (isStopping) return
        if (!isMonitorEnabled(this) || !isScreenshotWatchEnabled(this) || !ShizukuHelper.isFullyReady(this)) {
            return
        }
        val bridge = activeBridge ?: return
        if (!screenshotScanInFlight.compareAndSet(false, true)) {
            pendingScreenshotRescan.set(true)
            return
        }
        ClipboardVaultManager.launchTrackedMonitorIo {
            try {
                do {
                    pendingScreenshotRescan.set(false)
                    if (isStopping || !isMonitorEnabled(this@ClipboardMonitorService) || !isScreenshotWatchEnabled(this@ClipboardMonitorService)) {
                        break
                    }
                    val currentBridge = activeBridge ?: break
                    val scanStartedMillis = clockMillisForTesting?.invoke() ?: System.currentTimeMillis()
                    val sinceMillis = getLastScreenshotScanMillis(this@ClipboardMonitorService, scanStartedMillis)
                    ClipboardMonitorTrace.record("app.scan start sinceMs=$sinceMillis")
                    val scannedCount = runCatching { currentBridge.scanScreenshots(sinceMillis) }.getOrDefault(-1)
                    ClipboardMonitorTrace.record("app.scan done sinceMs=$sinceMillis returned=$scannedCount")
                    if (scannedCount >= 0) {
                        val nextSinceMillis = maxOf(sinceMillis, scanStartedMillis)
                        setLastScreenshotScanMillis(
                            this@ClipboardMonitorService,
                            nextSinceMillis
                        )
                        ClipboardMonitorTrace.record("app.scan advance newSinceMs=$nextSinceMillis")
                        if (scannedCount > 0) {
                            SyncLogger.log(
                                SYNC_LOG_TAG,
                                "اسکن اسکرین‌شات‌ها انجام شد (تعداد=$scannedCount)"
                            )
                        }
                    }
                } while (pendingScreenshotRescan.get() && !isStopping)
            } finally {
                screenshotScanInFlight.set(false)
            }
        }
    }

    @VisibleForTesting
    internal fun triggerBinderDeadForTesting() {
        binderDeadListener.onBinderDead()
    }

    private fun cleanupBridgeAndListeners() {
        unregisterScreenshotObserver()
        activeBridge?.stopAndUnbind(remove = true)
        activeBridge = null
        isClipListenerRegistered = false
        unregisterBinderDeadListenerIfNeeded()
    }

    private fun stopForegroundAndSelf() {
        if (isStopping) return
        isStopping = true
        cleanupBridgeAndListeners()
        runCatching {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        stopSelf()
    }

    companion object {
        @Volatile
        var isRunning: Boolean = false
            private set

        const val TAG = "CLIP_MONITOR"
        const val SYNC_LOG_TAG = "CLIPBOARD_MONITOR"
        const val CHANNEL_ID = "clipboard_monitor_channel"
        const val CHANNEL_NAME = "رصد کلیپ‌بورد"
        const val NOTIFICATION_ID = 4202
        private const val USER_SERVICE_PROCESS_SUFFIX = "clipboard_monitor"

        const val ACTION_START_MONITOR = "com.example.util.action.START_CLIPBOARD_MONITOR"
        const val ACTION_STOP_MONITOR = "com.example.util.action.STOP_CLIPBOARD_MONITOR"

        const val NOTIFICATION_TITLE = "کارتینو در حال رصد کلیپ‌بورد"
        const val NOTIFICATION_TEXT = "کپی‌های شما به‌صورت امن در کپی‌های اخیر ثبت می‌شوند"
        const val NOTIFICATION_ACTION_STOP_LABEL = "توقف"
        const val NOTIFICATION_COLOR_GREEN = 0xFF10B981.toInt()

        const val PREF_CLIPBOARD_MONITOR_ENABLED = "clipboard_monitor_enabled"
        const val DEFAULT_CLIPBOARD_MONITOR_ENABLED = false
        const val PREF_CLIPBOARD_MONITOR_SCREENSHOTS_ENABLED = "clipboard_monitor_screenshots_enabled"
        const val DEFAULT_CLIPBOARD_MONITOR_SCREENSHOTS_ENABLED = true
        const val PREF_LAST_SCREENSHOT_SCAN_MILLIS = "clipboard_monitor_last_screenshot_scan_ms"
        const val PREF_PENDING_IMAGE_URI = "clipboard_monitor_pending_image_uri"
        const val PREF_PENDING_IMAGE_MIME = "clipboard_monitor_pending_image_mime"

        data class PendingImageClip(
            val uriString: String,
            val mimeType: String
        )

        private const val REASON_MIME_UNRESOLVED = "mime_unresolved"
        private const val REASON_OPEN_SECURITY = "open_security"
        private const val REASON_OPEN_IO = "open_io"
        private const val REASON_OVERSIZE = "oversize"
        private const val REASON_IMPORT_FAIL = "import_fail"

        private const val REQUEST_CODE_STOP = 4203
        private const val REQUEST_CODE_OPEN_APP = 4204

        @VisibleForTesting
        internal var bridgeFactoryForTesting: ((Context) -> MonitorBridge)? = null

        @VisibleForTesting
        internal fun resetBridgeFactoryForTesting() {
            bridgeFactoryForTesting = null
        }

        fun isMonitorEnabled(context: Context): Boolean {
            return context.applicationContext
                .getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(PREF_CLIPBOARD_MONITOR_ENABLED, DEFAULT_CLIPBOARD_MONITOR_ENABLED)
        }

        fun setMonitorEnabled(context: Context, enabled: Boolean) {
            context.applicationContext
                .getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(PREF_CLIPBOARD_MONITOR_ENABLED, enabled)
                .apply()
        }

        fun isScreenshotWatchEnabled(context: Context): Boolean {
            return context.applicationContext
                .getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(
                    PREF_CLIPBOARD_MONITOR_SCREENSHOTS_ENABLED,
                    DEFAULT_CLIPBOARD_MONITOR_SCREENSHOTS_ENABLED
                )
        }

        fun setScreenshotWatchEnabled(context: Context, enabled: Boolean) {
            context.applicationContext
                .getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(PREF_CLIPBOARD_MONITOR_SCREENSHOTS_ENABLED, enabled)
                .apply()
        }

        fun getLastScreenshotScanMillis(
            context: Context,
            fallbackNowMillis: Long = System.currentTimeMillis()
        ): Long {
            val prefs = context.applicationContext
                .getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
            if (!prefs.contains(PREF_LAST_SCREENSHOT_SCAN_MILLIS)) {
                prefs.edit().putLong(PREF_LAST_SCREENSHOT_SCAN_MILLIS, fallbackNowMillis).apply()
                return fallbackNowMillis
            }
            return prefs.getLong(PREF_LAST_SCREENSHOT_SCAN_MILLIS, fallbackNowMillis)
        }

        fun setLastScreenshotScanMillis(context: Context, millis: Long) {
            context.applicationContext
                .getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(PREF_LAST_SCREENSHOT_SCAN_MILLIS, millis)
                .apply()
        }

        fun setPendingImageClip(context: Context, uriString: String, mimeType: String) {
            context.applicationContext
                .getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(PREF_PENDING_IMAGE_URI, uriString)
                .putString(PREF_PENDING_IMAGE_MIME, mimeType)
                .apply()
        }

        fun getPendingImageClip(context: Context): PendingImageClip? {
            val prefs = context.applicationContext
                .getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
            val uriString = prefs.getString(PREF_PENDING_IMAGE_URI, null)?.trim()?.takeIf { it.isNotEmpty() }
                ?: return null
            val mimeType = prefs.getString(PREF_PENDING_IMAGE_MIME, null)?.trim()?.takeIf { it.isNotEmpty() }
                ?: "image/*"
            return PendingImageClip(uriString = uriString, mimeType = mimeType)
        }

        fun clearPendingImageClip(context: Context) {
            context.applicationContext
                .getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(PREF_PENDING_IMAGE_URI)
                .remove(PREF_PENDING_IMAGE_MIME)
                .apply()
        }

        /**
         * Idempotent self-heal helper: starts [ClipboardMonitorService] in foreground only when
         * user monitoring is enabled, Shizuku is available and permitted, and the service is not
         * already running. Safe no-op when Shizuku is absent or unavailable.
         */
        fun ensureRunningIfEnabled(context: Context): Boolean {
            val appContext = context.applicationContext
            if (!isMonitorEnabled(appContext)) return false
            if (!ShizukuHelper.isFullyReady(appContext)) return false
            if (isRunning) return false

            return runCatching {
                val startIntent = Intent(appContext, ClipboardMonitorService::class.java).apply {
                    action = ACTION_START_MONITOR
                }
                ContextCompat.startForegroundService(appContext, startIntent)
                SyncLogger.log(SYNC_LOG_TAG, "راه‌اندازی مجدد سرویس رصد کلیپ‌بورد")
                Log.d(TAG, "Self-heal started ClipboardMonitorService")
                true
            }.getOrDefault(false)
        }

        fun createNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    ?: return
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "اعلان پایدار برای رصد پیوسته کلیپ‌بورد"
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }

        fun buildStopPendingIntent(context: Context): PendingIntent {
            val stopIntent = Intent(context, ClipboardMonitorService::class.java).apply {
                action = ACTION_STOP_MONITOR
            }
            return PendingIntent.getService(
                context,
                REQUEST_CODE_STOP,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        fun buildNotification(context: Context): Notification {
            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val openAppPendingIntent = PendingIntent.getActivity(
                context,
                REQUEST_CODE_OPEN_APP,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_clipboard_monitor)
                .setColor(NOTIFICATION_COLOR_GREEN)
                .setContentTitle(NOTIFICATION_TITLE)
                .setContentText(NOTIFICATION_TEXT)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setShowWhen(false)
                .setContentIntent(openAppPendingIntent)
                .addAction(0, NOTIFICATION_ACTION_STOP_LABEL, buildStopPendingIntent(context))
                .build()
        }
    }
}

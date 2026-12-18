package com.example.util

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.room.withTransaction
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.example.data.local.CartinoDatabase
import com.example.data.local.ClipboardDao
import com.example.data.model.ClipboardGroup
import com.example.data.model.ClipboardItem
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class ClipboardBackupFormatException(
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

class ClipboardBackupLimitException(
    message: String
) : IllegalArgumentException(message)

class ClipboardBackupNotFoundException(
    message: String
) : IllegalStateException(message)

enum class ClipboardMergeStrategy {
    SKIP,
    REPLACE,
    RENAME,
    ASK_USER
}

data class ClipboardConflictInfo(
    val incomingItem: ClipboardBackupItem,
    val existingItem: ClipboardItem,
    val targetGroupId: String?,
    val totalConflicts: Int = 1
)

data class ClipboardRestoreReport(
    val newGroups: Int = 0,
    val reusedGroups: Int = 0,
    val newItems: Int = 0,
    val skippedItems: Int = 0,
    val replacedItems: Int = 0,
    val renamedItems: Int = 0,
    val recentRestored: Int = 0
)

/**
 * Self-contained password-only encrypted `.cclip` backup format manager for Clipboard Manager.
 *
 * Binary layout:
 *  - Magic (12 bytes, ASCII): "CARTINO_CLIP"
 *  - Version (4 bytes, big-endian Int): 1
 *  - Salt (16 bytes, random)
 *  - IV (12 bytes, random)
 *  - AES-256-GCM (`AES/GCM/NoPadding`, 128-bit tag) stream containing GZIP-compressed UTF-8 JSON
 *    [ClipboardBackupPayload] + trailing 16-byte GCM authentication tag.
 *
 * KDF: Argon2id (`iterations=3`, `memory=65536 KB`, `parallelism=4`), strictly password-derived
 * with no device-key dependency and no TOTP fields/gates.
 */
object ClipboardBackupManager {

    const val MAGIC_HEADER = "CARTINO_CLIP"
    const val MAGIC_LENGTH_BYTES = 12
    const val FORMAT_VERSION = ClipboardBackupPayload.CURRENT_VERSION
    const val SALT_LENGTH_BYTES = 16
    const val IV_LENGTH_BYTES = 12
    const val GCM_TAG_LENGTH_BITS = 128

    // Argon2id parameters matching SecurityManager (.enc)
    const val ARGON2_ITERATIONS = 3
    const val ARGON2_MEMORY_KB = 65536
    const val ARGON2_PARALLELISM = 4
    const val DERIVED_KEY_LENGTH_BYTES = 32

    const val MIN_PASSWORD_LENGTH = 12
    const val MAX_ITEMS = 5000
    const val MAX_JSON_BYTES = 2 * 1024 * 1024
    const val WEBDAV_CLIPBOARD_FILENAME = "cartino_clipboard.cclip"

    private const val STREAM_BUFFER_BYTES = 16 * 1024
    private val MAGIC_BYTES = MAGIC_HEADER.toByteArray(Charsets.US_ASCII)

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val moshi: Moshi = Moshi.Builder()
        .add(KotlinJsonAdapterFactory())
        .build()

    internal val payloadAdapter = moshi.adapter(ClipboardBackupPayload::class.java)

    @Volatile
    private var testMasterPasswordProvider: (() -> String)? = null

    internal fun setTestMasterPasswordProviderForTesting(provider: (() -> String)?) {
        testMasterPasswordProvider = provider
    }

    // ==========================================
    // Password Resolution & Validation
    // ==========================================

    fun resolveEffectivePassword(
        context: Context,
        explicitPassword: String = "",
        masterPasswordFallback: String? = null
    ): String {
        if (explicitPassword.isNotBlank()) return explicitPassword
        if (!masterPasswordFallback.isNullOrBlank()) return masterPasswordFallback
        return readMasterBackupPassword(context)
    }

    fun readMasterBackupPassword(context: Context): String {
        testMasterPasswordProvider?.let { return it() }
        return try {
            val appContext = context.applicationContext
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            val prefs = EncryptedSharedPreferences.create(
                appContext,
                "cartino_encrypted_prefs",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            prefs.getString("master_sync_password", "") ?: ""
        } catch (_: Throwable) {
            ""
        }
    }

    fun validateExportPassword(password: CharArray) {
        if (password.isEmpty() || password.all { it.isWhitespace() }) {
            throw IllegalArgumentException("لطفاً کلمه عبور رمزنگاری پشتیبان‌گیری را وارد کنید یا در تنظیمات ثبت کنید")
        }
        if (password.size < MIN_PASSWORD_LENGTH) {
            throw IllegalArgumentException(
                "کلمه عبور پشتیبان‌گیری کلیپ‌بورد باید حداقل \u2068$MIN_PASSWORD_LENGTH\u2069 کاراکتر باشد"
            )
        }
    }

    fun validateExportPassword(password: String) {
        validateExportPassword(password.toCharArray())
    }

    // ==========================================
    // Detection (Strict Magic Check)
    // ==========================================

    fun isClipboardBackupBytes(bytes: ByteArray): Boolean {
        if (bytes.size < MAGIC_LENGTH_BYTES) return false
        for (i in 0 until MAGIC_LENGTH_BYTES) {
            if (bytes[i] != MAGIC_BYTES[i]) return false
        }
        return true
    }

    fun isClipboardBackupStream(inputStream: InputStream): Boolean {
        return try {
            val header = readExactBytesOrNull(inputStream, MAGIC_LENGTH_BYTES) ?: return false
            header.contentEquals(MAGIC_BYTES)
        } catch (_: Throwable) {
            false
        }
    }

    fun isClipboardBackupUri(context: Context, uri: Uri): Boolean {
        return try {
            context.applicationContext.contentResolver.openInputStream(uri)?.use { stream ->
                isClipboardBackupStream(stream)
            } ?: false
        } catch (_: Throwable) {
            false
        }
    }

    fun isClipboardBackupFile(file: File): Boolean {
        return try {
            if (!file.exists() || !file.isFile) return false
            file.inputStream().use { stream -> isClipboardBackupStream(stream) }
        } catch (_: Throwable) {
            false
        }
    }

    // ==========================================
    // WebDAV Remote Sync (.cclip Only)
    // ==========================================

    fun validateWebDavConfig(config: WebDavConfig) {
        val serverUrlClean = config.serverUrl.trim()
        val usernameClean = config.username.trim()
        val passwordClean = config.password.trim()
        if (serverUrlClean.isBlank() || usernameClean.isBlank() || passwordClean.isBlank()) {
            throw IllegalArgumentException(
                "اطلاعات اتصال WebDAV کامل نیست؛ لطفاً در بخش تنظیمات WebDAV آدرس سرور، نام کاربری و کلمه عبور را وارد کنید"
            )
        }
        val parsed = serverUrlClean.toHttpUrlOrNull()
        if (parsed == null || (parsed.scheme != "http" && parsed.scheme != "https")) {
            throw IllegalArgumentException(
                "آدرس سرور WebDAV معتبر نیست؛ لطفاً در بخش تنظیمات WebDAV نشانی صحیح را ثبت کنید"
            )
        }
    }

    fun resolveRemoteClipboardPath(remotePath: String): String {
        val clean = remotePath.trim().removePrefix("/")
        val lastSlash = clean.lastIndexOf('/')
        val parentDir = if (lastSlash >= 0) clean.substring(0, lastSlash + 1) else ""
        return "$parentDir$WEBDAV_CLIPBOARD_FILENAME"
    }

    fun resolveWebDavTargetUrl(config: WebDavConfig): String {
        validateWebDavConfig(config)
        val serverUrlClean = config.serverUrl.trim()
        val baseUrl = if (serverUrlClean.endsWith("/")) serverUrlClean else "$serverUrlClean/"
        val relativePath = resolveRemoteClipboardPath(config.remotePath)
        return "$baseUrl$relativePath"
    }

    suspend fun uploadClipboardBackupToWebDav(
        context: Context,
        config: WebDavConfig,
        password: CharArray,
        includeRecent: Boolean = true,
        nowMillis: Long = System.currentTimeMillis()
    ): ClipboardBackupPayload = withContext(Dispatchers.IO) {
        validateWebDavConfig(config)
        validateExportPassword(password)

        val appContext = context.applicationContext
        val targetUrl = resolveWebDavTargetUrl(config)
        val serverHost = targetUrl.toHttpUrlOrNull()?.host ?: "unknown"
        val tempFile = File.createTempFile("clipboard_upload_", ".cclip", appContext.cacheDir)

        try {
            SyncLogger.log(
                "CLIPBOARD_BACKUP",
                "شروع آپلود پشتیبان کلیپ‌بورد به سرور WebDAV ($serverHost / $WEBDAV_CLIPBOARD_FILENAME)"
            )
            val payload = buildPayload(
                context = appContext,
                includeRecent = includeRecent,
                nowMillis = nowMillis
            )
            val jsonBytes = serializeAndValidateJsonBytes(payload)
            tempFile.outputStream().use { out ->
                writeValidatedJsonToStream(jsonBytes = jsonBytes, outputStream = out, password = password)
            }

            val credential = Credentials.basic(
                config.username.trim(),
                config.password.trim(),
                Charsets.UTF_8
            )
            val requestBody = tempFile.asRequestBody("application/octet-stream".toMediaType())
            val request = Request.Builder()
                .url(targetUrl)
                .header("Authorization", credential)
                .header("User-Agent", "Cartino-Android-WebDAV/1.0")
                .header("Accept", "*/*")
                .put(requestBody)
                .build()

            httpClient.newCall(request).execute().use { response ->
                val code = response.code
                if (!response.isSuccessful) {
                    val errorMsg = when (code) {
                        401 -> "خطای احراز هویت سرور WebDAV (کد \u2068401\u2069): نام کاربری یا توکن اشتباه است"
                        403 -> "خطا در دسترسی سرور WebDAV (کد \u2068403\u2069): عدم مجوز نوشتن در پوشه"
                        404 -> "مسیر پوشه در سرور WebDAV یافت نشد (کد \u2068404\u2069)؛ مسیر تنظیمات WebDAV را بررسی کنید"
                        else -> "خطا در آپلود پشتیبان کلیپ‌بورد به سرور WebDAV (کد \u2068$code\u2069)"
                    }
                    SyncLogger.log("CLIPBOARD_BACKUP", "خطا در آپلود WebDAV: کد HTTP \u2068$code\u2069")
                    throw IllegalStateException(errorMsg)
                }
            }

            SyncLogger.log(
                "CLIPBOARD_BACKUP",
                "آپلود WebDAV کلیپ‌بورد موفق بود: \u2068${payload.groups.size}\u2069 لیست و \u2068${payload.items.size}\u2069 آیتم"
            )
            payload
        } catch (e: IOException) {
            SyncLogger.log("CLIPBOARD_BACKUP", "خطای شبکه در آپلود WebDAV کلیپ‌بورد: ${e.localizedMessage ?: "IO"}")
            throw e
        } finally {
            tempFile.delete()
        }
    }

    suspend fun downloadClipboardBackupToTempFile(
        context: Context,
        config: WebDavConfig
    ): File = withContext(Dispatchers.IO) {
        validateWebDavConfig(config)

        val appContext = context.applicationContext
        val targetUrl = resolveWebDavTargetUrl(config)
        val serverHost = targetUrl.toHttpUrlOrNull()?.host ?: "unknown"
        SyncLogger.log(
            "CLIPBOARD_BACKUP",
            "شروع دریافت پشتیبان کلیپ‌بورد از سرور WebDAV ($serverHost / $WEBDAV_CLIPBOARD_FILENAME)"
        )

        val credential = Credentials.basic(
            config.username.trim(),
            config.password.trim(),
            Charsets.UTF_8
        )
        val request = Request.Builder()
            .url(targetUrl)
            .header("Authorization", credential)
            .header("User-Agent", "Cartino-Android-WebDAV/1.0")
            .header("Accept", "*/*")
            .get()
            .build()

        val tempFile = File.createTempFile("clipboard_download_", ".cclip", appContext.cacheDir)
        try {
            httpClient.newCall(request).execute().use { response ->
                val code = response.code
                if (!response.isSuccessful) {
                    tempFile.delete()
                    when (code) {
                        401 -> {
                            SyncLogger.log("CLIPBOARD_BACKUP", "خطای احراز هویت WebDAV در دانلود (کد \u2068401\u2069)")
                            throw IllegalStateException(
                                "خطای احراز هویت سرور WebDAV (کد \u2068401\u2069): نام کاربری یا توکن اشتباه است"
                            )
                        }
                        404 -> {
                            SyncLogger.log("CLIPBOARD_BACKUP", "فایل پشتیبان کلیپ‌بورد روی سرور یافت نشد (کد \u2068404\u2069)")
                            throw ClipboardBackupNotFoundException("فایل پشتیبان کلیپ‌بورد روی سرور یافت نشد")
                        }
                        else -> {
                            SyncLogger.log("CLIPBOARD_BACKUP", "خطا در دانلود WebDAV کلیپ‌بورد (کد \u2068$code\u2069)")
                            throw IllegalStateException(
                                "خطا در دریافت پشتیبان کلیپ‌بورد از سرور WebDAV (کد \u2068$code\u2069)"
                            )
                        }
                    }
                }

                val bodyStream = response.body?.byteStream()
                if (bodyStream == null) {
                    tempFile.delete()
                    throw ClipboardBackupFormatException("پاسخ دریافتی از سرور خالی است")
                }

                bodyStream.use { input ->
                    tempFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
            }

            if (tempFile.length() == 0L) {
                tempFile.delete()
                throw ClipboardBackupFormatException("فایل دریافتی از سرور خالی است")
            }

            if (!isClipboardBackupFile(tempFile)) {
                val isVault = runCatching {
                    BackupSyncManager.isVaultArchiveUri(appContext, Uri.fromFile(tempFile))
                }.getOrDefault(false)
                tempFile.delete()
                val msg = if (isVault) {
                    "فایل دریافت‌شده از سرور آرشیو صندوق (\u2068.cvault\u2069) است، نه پشتیبان کلیپ‌بورد (\u2068.cclip\u2069)"
                } else {
                    "فایل دریافت‌شده از سرور با فرمت پشتیبان کلیپ‌بورد (\u2068.cclip\u2069) مطابقت ندارد (فایل‌های \u2068.enc\u2069 یا سایر فرمت‌ها پشتیبانی نمی‌شوند)"
                }
                SyncLogger.log("CLIPBOARD_BACKUP", "رد فایل دریافتی WebDAV به دلیل نامعتبر بودن magic")
                throw ClipboardBackupFormatException(msg)
            }

            SyncLogger.log(
                "CLIPBOARD_BACKUP",
                "دریافت فایل پشتیبان کلیپ‌بورد از WebDAV انجام شد (\u2068${tempFile.length()}\u2069 بایت)"
            )
            tempFile
        } catch (t: Throwable) {
            if (tempFile.exists()) {
                tempFile.delete()
            }
            if (t is IOException && t !is ClipboardBackupFormatException) {
                SyncLogger.log("CLIPBOARD_BACKUP", "خطای شبکه در دانلود WebDAV کلیپ‌بورد: ${t.localizedMessage ?: "IO"}")
            }
            throw t
        }
    }

    // ==========================================
    // Payload Construction & Guard Validation
    // ==========================================

    suspend fun buildPayload(
        context: Context,
        includeRecent: Boolean = true,
        nowMillis: Long = System.currentTimeMillis()
    ): ClipboardBackupPayload = buildPayload(
        dao = CartinoDatabase.getDatabase(context.applicationContext).clipboardDao(),
        includeRecent = includeRecent,
        nowMillis = nowMillis
    )

    suspend fun buildPayload(
        dao: ClipboardDao,
        includeRecent: Boolean = true,
        nowMillis: Long = System.currentTimeMillis()
    ): ClipboardBackupPayload = withContext(Dispatchers.IO) {
        val groups = dao.getAllGroupsList()
            .sortedWith(compareBy<ClipboardGroup> { it.createdAt }.thenBy { it.id })
            .map { ClipboardBackupGroup.fromEntity(it) }

        val permanentItems = dao.getAllPermanentItemsList()
        val recentItems = if (includeRecent) dao.getRecentItemsList() else emptyList()
        val selectedItems = (permanentItems + recentItems)
            .filter { !it.isImage && it.storageName.isNullOrBlank() }
            .sortedWith(compareBy<ClipboardItem> { it.createdAt }.thenBy { it.id })

        if (selectedItems.size > MAX_ITEMS) {
            throw ClipboardBackupLimitException(
                "تعداد آیتم‌های کلیپ‌بورد (\u2068${selectedItems.size}\u2069) از سقف مجاز (\u2068$MAX_ITEMS\u2069) بیشتر است"
            )
        }

        val backupItems = selectedItems.map { entity ->
            val rawContent = entity.content
            val plainContent = SecurityManager.decryptField(rawContent)
            if (rawContent.startsWith("ENC:") && plainContent == rawContent) {
                throw IllegalStateException(
                    "امکان رمزگشایی محتوای آیتم کلیپ‌بورد با کلید امنیتی دستگاه وجود ندارد"
                )
            }
            ClipboardBackupItem.fromDecryptedContent(entity, plainContent)
        }

        ClipboardBackupPayload(
            kind = ClipboardBackupPayload.KIND_CLIPBOARD_BACKUP,
            version = FORMAT_VERSION,
            timestamp = nowMillis,
            includeRecent = includeRecent,
            groups = groups,
            items = backupItems
        )
    }

    internal fun serializeAndValidateJsonBytes(payload: ClipboardBackupPayload): ByteArray {
        if (payload.kind != ClipboardBackupPayload.KIND_CLIPBOARD_BACKUP) {
            throw ClipboardBackupFormatException("نوع داده پشتیبان کلیپ‌بورد نامعتبر است")
        }
        if (payload.version != FORMAT_VERSION) {
            throw ClipboardBackupFormatException(
                "نسخه فایل پشتیبان کلیپ‌بورد (\u2068${payload.version}\u2069) پشتیبانی نمی‌شود"
            )
        }
        if (payload.items.size > MAX_ITEMS) {
            throw ClipboardBackupLimitException(
                "تعداد آیتم‌های کلیپ‌بورد (\u2068${payload.items.size}\u2069) از سقف مجاز (\u2068$MAX_ITEMS\u2069) بیشتر است"
            )
        }
        val jsonBytes = payloadAdapter.toJson(payload).toByteArray(Charsets.UTF_8)
        if (jsonBytes.size > MAX_JSON_BYTES) {
            throw ClipboardBackupLimitException(
                "حجم داده‌های پشتیبان کلیپ‌بورد از سقف مجاز (\u20682\u2069 مگابایت) بیشتر است"
            )
        }
        return jsonBytes
    }

    // ==========================================
    // Encrypted Write (Stream & Uri)
    // ==========================================

    suspend fun createBackupToStream(
        context: Context,
        outputStream: OutputStream,
        password: CharArray,
        includeRecent: Boolean = true,
        nowMillis: Long = System.currentTimeMillis()
    ): ClipboardBackupPayload = withContext(Dispatchers.IO) {
        validateExportPassword(password)
        val payload = buildPayload(context = context, includeRecent = includeRecent, nowMillis = nowMillis)
        writePayloadToStream(payload = payload, outputStream = outputStream, password = password)
        payload
    }

    suspend fun createBackupToStream(
        dao: ClipboardDao,
        outputStream: OutputStream,
        password: CharArray,
        includeRecent: Boolean = true,
        nowMillis: Long = System.currentTimeMillis()
    ): ClipboardBackupPayload = withContext(Dispatchers.IO) {
        validateExportPassword(password)
        val payload = buildPayload(dao = dao, includeRecent = includeRecent, nowMillis = nowMillis)
        writePayloadToStream(payload = payload, outputStream = outputStream, password = password)
        payload
    }

    suspend fun createBackupToUri(
        context: Context,
        targetUri: Uri,
        password: CharArray,
        includeRecent: Boolean = true,
        nowMillis: Long = System.currentTimeMillis()
    ): ClipboardBackupPayload = withContext(Dispatchers.IO) {
        validateExportPassword(password)
        val appContext = context.applicationContext
        val payload = buildPayload(context = appContext, includeRecent = includeRecent, nowMillis = nowMillis)
        writePayloadToUri(context = appContext, payload = payload, targetUri = targetUri, password = password)
        payload
    }

    suspend fun writePayloadToUri(
        context: Context,
        payload: ClipboardBackupPayload,
        targetUri: Uri,
        password: CharArray
    ) = withContext(Dispatchers.IO) {
        validateExportPassword(password)
        val jsonBytes = serializeAndValidateJsonBytes(payload)

        val appContext = context.applicationContext
        val resolver = appContext.contentResolver
        var wroteToTarget = false

        try {
            val rawOut = try {
                resolver.openOutputStream(targetUri, "w")
            } catch (_: Throwable) {
                resolver.openOutputStream(targetUri)
            } ?: throw IOException("امکان باز کردن مسیر خروجی برای ذخیره پشتیبان کلیپ‌بورد وجود ندارد")

            wroteToTarget = true
            rawOut.use { stream ->
                writeValidatedJsonToStream(jsonBytes = jsonBytes, outputStream = stream, password = password)
            }
        } catch (t: Throwable) {
            if (wroteToTarget) {
                cleanupIncompleteTarget(appContext, targetUri)
            }
            throw t
        }
    }

    suspend fun writePayloadToStream(
        payload: ClipboardBackupPayload,
        outputStream: OutputStream,
        password: CharArray
    ) = withContext(Dispatchers.IO) {
        validateExportPassword(password)
        val jsonBytes = serializeAndValidateJsonBytes(payload)
        writeValidatedJsonToStream(jsonBytes = jsonBytes, outputStream = outputStream, password = password)
    }

    private fun writeValidatedJsonToStream(
        jsonBytes: ByteArray,
        outputStream: OutputStream,
        password: CharArray
    ) {
        val random = SecureRandom()
        val salt = ByteArray(SALT_LENGTH_BYTES).also { random.nextBytes(it) }
        val iv = ByteArray(IV_LENGTH_BYTES).also { random.nextBytes(it) }
        val derivedKey = deriveBackupKey(password = password, salt = salt)

        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val secretKeySpec = SecretKeySpec(derivedKey, "AES")
            cipher.init(Cipher.ENCRYPT_MODE, secretKeySpec, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))

            val bufferedOut = BufferedOutputStream(NonClosingOutputStream(outputStream), STREAM_BUFFER_BYTES)

            // Unencrypted header: magic (12B) + version (4B BE) + salt (16B) + iv (12B)
            bufferedOut.write(MAGIC_BYTES)
            writeIntBigEndian(bufferedOut, FORMAT_VERSION)
            bufferedOut.write(salt)
            bufferedOut.write(iv)
            bufferedOut.flush()

            // Encrypted GZIP stream + 16-byte GCM tag appended on CipherOutputStream.close()
            CipherOutputStream(bufferedOut, cipher).use { cipherOut ->
                GZIPOutputStream(cipherOut, STREAM_BUFFER_BYTES).use { gzOut ->
                    var offset = 0
                    while (offset < jsonBytes.size) {
                        val chunk = minOf(STREAM_BUFFER_BYTES, jsonBytes.size - offset)
                        gzOut.write(jsonBytes, offset, chunk)
                        offset += chunk
                    }
                    gzOut.finish()
                }
                cipherOut.flush()
            }
        } finally {
            derivedKey.fill(0)
        }
    }

    // ==========================================
    // Encrypted Read & Verification (Stream & Uri)
    // ==========================================

    suspend fun readBackupFromUri(
        context: Context,
        sourceUri: Uri,
        password: CharArray
    ): ClipboardBackupPayload = withContext(Dispatchers.IO) {
        if (password.isEmpty()) {
            throw IllegalArgumentException("کلمه عبور برای رمزگشایی فایل پشتیبان کلیپ‌بورد نمی‌تواند خالی باشد")
        }
        val rawIn = context.applicationContext.contentResolver.openInputStream(sourceUri)
            ?: throw IOException("امکان باز کردن فایل پشتیبان کلیپ‌بورد انتخاب‌شده وجود ندارد")

        rawIn.use { stream ->
            readBackupFromStream(inputStream = stream, password = password)
        }
    }

    suspend fun readBackupFromStream(
        inputStream: InputStream,
        password: CharArray
    ): ClipboardBackupPayload = withContext(Dispatchers.IO) {
        if (password.isEmpty()) {
            throw IllegalArgumentException("کلمه عبور برای رمزگشایی فایل پشتیبان کلیپ‌بورد نمی‌تواند خالی باشد")
        }

        val bufferedIn = BufferedInputStream(inputStream, STREAM_BUFFER_BYTES)

        val magicBytes = readExactBytesOrNull(bufferedIn, MAGIC_LENGTH_BYTES)
            ?: throw ClipboardBackupFormatException("فرمت فایل پشتیبان کلیپ‌بورد معتبر نیست")
        if (!magicBytes.contentEquals(MAGIC_BYTES)) {
            throw ClipboardBackupFormatException("فرمت فایل پشتیبان کلیپ‌بورد معتبر نیست")
        }

        val version = readIntBigEndianOrNull(bufferedIn)
            ?: throw ClipboardBackupFormatException("فایل پشتیبان کلیپ‌بورد ناقص است")
        if (version != FORMAT_VERSION) {
            throw ClipboardBackupFormatException(
                "نسخه فایل پشتیبان کلیپ‌بورد (\u2068$version\u2069) پشتیبانی نمی‌شود"
            )
        }

        val salt = readExactBytesOrNull(bufferedIn, SALT_LENGTH_BYTES)
            ?: throw ClipboardBackupFormatException("فایل پشتیبان کلیپ‌بورد ناقص است")
        val iv = readExactBytesOrNull(bufferedIn, IV_LENGTH_BYTES)
            ?: throw ClipboardBackupFormatException("فایل پشتیبان کلیپ‌بورد ناقص است")

        val derivedKey = deriveBackupKey(password = password, salt = salt)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val secretKeySpec = SecretKeySpec(derivedKey, "AES")
            cipher.init(Cipher.DECRYPT_MODE, secretKeySpec, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))

            val cipherIn = CipherInputStream(bufferedIn, cipher)

            fun drainToVerifyGcmTag() {
                val drainBuf = ByteArray(8192)
                while (cipherIn.read(drainBuf) != -1) {
                    // Exhaust stream so CipherInputStream runs cipher.doFinal() and checks GCM tag
                }
            }

            val jsonBytes = try {
                val out = ByteArrayOutputStream()
                GZIPInputStream(cipherIn, STREAM_BUFFER_BYTES).use { gzIn ->
                    val buffer = ByteArray(STREAM_BUFFER_BYTES)
                    var totalDecompressed = 0
                    while (true) {
                        val read = gzIn.read(buffer)
                        if (read == -1) break
                        totalDecompressed += read
                        if (totalDecompressed > MAX_JSON_BYTES) {
                            drainToVerifyGcmTag()
                            throw ClipboardBackupLimitException(
                                "حجم داده‌های پشتیبان کلیپ‌بورد از سقف مجاز (\u20682\u2069 مگابایت) بیشتر است"
                            )
                        }
                        out.write(buffer, 0, read)
                    }
                }
                // Explicitly exhaust remaining bytes so cipher.doFinal() strictly verifies GCM tag
                drainToVerifyGcmTag()
                out.toByteArray()
            } catch (t: Throwable) {
                runCatching { cipherIn.close() }
                if (t is ClipboardBackupLimitException) throw t
                if (hasThrowableCause<AEADBadTagException>(t)) {
                    throw AEADBadTagException(
                        "رمز عبور اشتباه است یا یکپارچگی فایل پشتیبان کلیپ‌بورد تأیید نشد"
                    ).apply { initCause(t) }
                }
                val drainResult = runCatching { drainToVerifyGcmTag() }
                val drainEx = drainResult.exceptionOrNull()
                if (drainEx != null && hasThrowableCause<AEADBadTagException>(drainEx)) {
                    throw AEADBadTagException(
                        "رمز عبور اشتباه است یا یکپارچگی فایل پشتیبان کلیپ‌بورد تأیید نشد"
                    ).apply { initCause(drainEx) }
                }
                throw ClipboardBackupFormatException(
                    "فایل پشتیبان کلیپ‌بورد ناقص یا آسیب‌دیده است",
                    t
                )
            } finally {
                runCatching { cipherIn.close() }
            }

            if (jsonBytes.isEmpty()) {
                throw ClipboardBackupFormatException("محتوای فایل پشتیبان کلیپ‌بورد خالی است")
            }

            val jsonText = jsonBytes.toString(Charsets.UTF_8)
            val payload = try {
                payloadAdapter.fromJson(jsonText)
            } catch (t: Throwable) {
                throw ClipboardBackupFormatException("ساختار JSON فایل پشتیبان کلیپ‌بورد معتبر نیست", t)
            } ?: throw ClipboardBackupFormatException("ساختار JSON فایل پشتیبان کلیپ‌بورد معتبر نیست")

            if (payload.kind != ClipboardBackupPayload.KIND_CLIPBOARD_BACKUP) {
                throw ClipboardBackupFormatException("نوع داده فایل پشتیبان کلیپ‌بورد معتبر نیست")
            }
            if (payload.version != FORMAT_VERSION) {
                throw ClipboardBackupFormatException(
                    "نسخه فایل پشتیبان کلیپ‌بورد (\u2068${payload.version}\u2069) پشتیبانی نمی‌شود"
                )
            }
            if (payload.items.size > MAX_ITEMS) {
                throw ClipboardBackupLimitException(
                    "تعداد آیتم‌های فایل پشتیبان (\u2068${payload.items.size}\u2069) از سقف مجاز (\u2068$MAX_ITEMS\u2069) بیشتر است"
                )
            }

            payload
        } finally {
            derivedKey.fill(0)
        }
    }

    // ==========================================
    // Atomic Restore & Merge Logic
    // ==========================================

    suspend fun restoreClipboardBackup(
        context: Context,
        sourceUri: Uri,
        password: CharArray,
        strategy: ClipboardMergeStrategy = ClipboardMergeStrategy.SKIP,
        nowMillis: Long = System.currentTimeMillis(),
        onConflict: (suspend (ClipboardConflictInfo) -> ClipboardMergeStrategy)? = null
    ): ClipboardRestoreReport = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val payload = readBackupFromUri(
            context = appContext,
            sourceUri = sourceUri,
            password = password
        )
        restoreFromPayload(
            db = CartinoDatabase.getDatabase(appContext),
            payload = payload,
            strategy = strategy,
            maxRecentCount = ClipboardVaultManager.getRecentMaxCount(appContext),
            nowMillis = nowMillis,
            onConflict = onConflict
        )
    }

    suspend fun restoreClipboardBackup(
        context: Context,
        inputStream: InputStream,
        password: CharArray,
        strategy: ClipboardMergeStrategy = ClipboardMergeStrategy.SKIP,
        nowMillis: Long = System.currentTimeMillis(),
        onConflict: (suspend (ClipboardConflictInfo) -> ClipboardMergeStrategy)? = null
    ): ClipboardRestoreReport = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val payload = readBackupFromStream(
            inputStream = inputStream,
            password = password
        )
        restoreFromPayload(
            db = CartinoDatabase.getDatabase(appContext),
            payload = payload,
            strategy = strategy,
            maxRecentCount = ClipboardVaultManager.getRecentMaxCount(appContext),
            nowMillis = nowMillis,
            onConflict = onConflict
        )
    }

    internal suspend fun restoreFromPayload(
        db: CartinoDatabase,
        payload: ClipboardBackupPayload,
        strategy: ClipboardMergeStrategy = ClipboardMergeStrategy.SKIP,
        maxRecentCount: Int = ClipboardVaultManager.DEFAULT_RECENT_MAX_COUNT,
        nowMillis: Long = System.currentTimeMillis(),
        onConflict: (suspend (ClipboardConflictInfo) -> ClipboardMergeStrategy)? = null
    ): ClipboardRestoreReport = withContext(Dispatchers.IO) {
        // Validate payload integrity & limits completely in memory before touching Room DB
        serializeAndValidateJsonBytes(payload)

        val orderedGroups = sortBackupGroupsParentFirst(payload.groups)
        val dao = db.clipboardDao()

        // Resolve ASK_USER decisions before opening the Room write transaction
        val askDecisionsByItemIndex: Map<Int, ClipboardMergeStrategy> =
            if (strategy == ClipboardMergeStrategy.ASK_USER) {
                resolveAskUserConflicts(
                    dao = dao,
                    orderedGroups = orderedGroups,
                    payload = payload,
                    onConflict = onConflict
                )
            } else {
                emptyMap()
            }

        db.withTransaction {
            var newGroupsCount = 0
            var reusedGroupsCount = 0
            var newItemsCount = 0
            var skippedItemsCount = 0
            var replacedItemsCount = 0
            var renamedItemsCount = 0
            var recentRestoredCount = 0

            val groupIdMap = mutableMapOf<String, String>()

            // 1. Merge / create groups in parent-before-child topological order (cycle/orphan-safe)
            for ((grp, promoteToRoot) in orderedGroups) {
                val cleanName = grp.name.trim().ifBlank { "لیست بی‌نام" }
                val mappedParentId = if (promoteToRoot) {
                    null
                } else {
                    grp.parentGroupId?.let { groupIdMap[it] }
                }
                val existingGroup = dao.findGroupByNameAndParent(cleanName, mappedParentId)
                if (existingGroup != null) {
                    groupIdMap[grp.id] = existingGroup.id
                    reusedGroupsCount++
                } else {
                    val newGroup = ClipboardGroup(
                        id = UUID.randomUUID().toString(),
                        name = cleanName,
                        parentGroupId = mappedParentId,
                        isFavorite = grp.isFavorite,
                        createdAt = grp.createdAt
                    )
                    dao.insertGroup(newGroup)
                    groupIdMap[grp.id] = newGroup.id
                    newGroupsCount++
                }
            }

            // 2. Load existing permanent & recent items once inside transaction
            val permanentByGroup = dao.getAllPermanentItemsList()
                .groupBy { it.groupId }
                .mapValues { (_, list) -> list.toMutableList() }
                .toMutableMap()

            val existingRecentByHash = linkedMapOf<String, ClipboardItem>()
            for (existingRecent in dao.getRecentItemsList()) {
                val hash = resolveStoredContentHash(existingRecent)
                existingRecentByHash.putIfAbsent(hash, existingRecent)
            }

            // 3. Merge items
            payload.items.forEachIndexed { idx, incoming ->
                if (incoming.isRecent) {
                    if (!payload.includeRecent) {
                        return@forEachIndexed
                    }
                    val plainContent = incoming.content
                    if (plainContent.isBlank()) {
                        return@forEachIndexed
                    }
                    val resolvedHash = ClipboardItem.computeContentHash(plainContent)
                    val encryptedContent = SecurityManager.encryptField(plainContent)
                    val safeDirection = sanitizeDirection(incoming.direction)

                    val existingRecent = existingRecentByHash[resolvedHash]
                    if (existingRecent != null) {
                        val updatedRecent = existingRecent.copy(
                            groupId = null,
                            name = if (incoming.name.isNotBlank()) incoming.name.trim() else existingRecent.name,
                            content = encryptedContent,
                            direction = if (safeDirection != ClipboardItem.DIRECTION_AUTO) {
                                safeDirection
                            } else {
                                existingRecent.direction
                            },
                            isSensitive = existingRecent.isSensitive || incoming.isSensitive,
                            isRecent = true,
                            contentHash = resolvedHash,
                            updatedAt = nowMillis
                        )
                        dao.updateItem(updatedRecent)
                        existingRecentByHash[resolvedHash] = updatedRecent
                    } else {
                        val insertedRecent = ClipboardItem(
                            id = UUID.randomUUID().toString(),
                            groupId = null,
                            name = incoming.name.trim(),
                            content = encryptedContent,
                            direction = safeDirection,
                            isSensitive = incoming.isSensitive,
                            isRecent = true,
                            contentHash = resolvedHash,
                            createdAt = nowMillis,
                            updatedAt = nowMillis
                        )
                        dao.insertItem(insertedRecent)
                        existingRecentByHash[resolvedHash] = insertedRecent
                    }
                    recentRestoredCount++
                } else {
                    val plainContent = incoming.content
                    if (plainContent.isBlank()) {
                        skippedItemsCount++
                        return@forEachIndexed
                    }
                    val mappedGroupId = incoming.groupId?.let { groupIdMap[it] }
                    val resolvedHash = ClipboardItem.computeContentHash(plainContent)
                    val safeDirection = sanitizeDirection(incoming.direction)

                    val groupList = permanentByGroup.getOrPut(mappedGroupId) { mutableListOf() }
                    val existingMatch = groupList.firstOrNull { existing ->
                        resolveStoredContentHash(existing) == resolvedHash
                    }

                    if (existingMatch == null) {
                        val encryptedContent = SecurityManager.encryptField(plainContent)
                        val newItem = ClipboardItem(
                            id = UUID.randomUUID().toString(),
                            groupId = mappedGroupId,
                            name = incoming.name.trim(),
                            content = encryptedContent,
                            direction = safeDirection,
                            isSensitive = incoming.isSensitive,
                            isRecent = false,
                            contentHash = resolvedHash,
                            createdAt = incoming.createdAt,
                            updatedAt = incoming.updatedAt
                        )
                        dao.insertItem(newItem)
                        groupList.add(newItem)
                        newItemsCount++
                    } else {
                        val resolvedAction = when (strategy) {
                            ClipboardMergeStrategy.ASK_USER -> {
                                val decision = askDecisionsByItemIndex[idx] ?: ClipboardMergeStrategy.SKIP
                                if (decision == ClipboardMergeStrategy.ASK_USER) ClipboardMergeStrategy.SKIP else decision
                            }
                            else -> strategy
                        }

                        when (resolvedAction) {
                            ClipboardMergeStrategy.SKIP, ClipboardMergeStrategy.ASK_USER -> {
                                skippedItemsCount++
                            }
                            ClipboardMergeStrategy.REPLACE -> {
                                val encryptedContent = SecurityManager.encryptField(plainContent)
                                val replaced = existingMatch.copy(
                                    groupId = mappedGroupId,
                                    name = incoming.name.trim(),
                                    content = encryptedContent,
                                    direction = safeDirection,
                                    isSensitive = incoming.isSensitive,
                                    isRecent = false,
                                    contentHash = resolvedHash,
                                    updatedAt = nowMillis
                                )
                                dao.updateItem(replaced)
                                val existingIdx = groupList.indexOf(existingMatch)
                                if (existingIdx >= 0) {
                                    groupList[existingIdx] = replaced
                                }
                                replacedItemsCount++
                            }
                            ClipboardMergeStrategy.RENAME -> {
                                val uniqueName = resolveUniqueItemName(
                                    desiredName = incoming.name,
                                    existingItems = groupList
                                )
                                val encryptedContent = SecurityManager.encryptField(plainContent)
                                val renamed = ClipboardItem(
                                    id = UUID.randomUUID().toString(),
                                    groupId = mappedGroupId,
                                    name = uniqueName,
                                    content = encryptedContent,
                                    direction = safeDirection,
                                    isSensitive = incoming.isSensitive,
                                    isRecent = false,
                                    contentHash = resolvedHash,
                                    createdAt = incoming.createdAt,
                                    updatedAt = incoming.updatedAt
                                )
                                dao.insertItem(renamed)
                                groupList.add(renamed)
                                renamedItemsCount++
                            }
                        }
                    }
                }
            }

            // 4. Trim recent items to current cap, WITHOUT running TTL sweep (TTL anchor was refreshed)
            if (recentRestoredCount > 0) {
                dao.trimRecentItemsToLimit(maxRecentCount.coerceAtLeast(1))
            }

            ClipboardRestoreReport(
                newGroups = newGroupsCount,
                reusedGroups = reusedGroupsCount,
                newItems = newItemsCount,
                skippedItems = skippedItemsCount,
                replacedItems = replacedItemsCount,
                renamedItems = renamedItemsCount,
                recentRestored = recentRestoredCount
            )
        }
    }

    private suspend fun resolveAskUserConflicts(
        dao: ClipboardDao,
        orderedGroups: List<Pair<ClipboardBackupGroup, Boolean>>,
        payload: ClipboardBackupPayload,
        onConflict: (suspend (ClipboardConflictInfo) -> ClipboardMergeStrategy)?
    ): Map<Int, ClipboardMergeStrategy> {
        if (onConflict == null) {
            return emptyMap()
        }

        val simulatedGroupTokenMap = mutableMapOf<String, String>()
        val simulatedNewGroupsByKey = mutableMapOf<Pair<String, String?>, String>()
        for ((grp, promoteToRoot) in orderedGroups) {
            val cleanName = grp.name.trim().ifBlank { "لیست بی‌نام" }
            val parentToken = if (promoteToRoot) null else grp.parentGroupId?.let { simulatedGroupTokenMap[it] }
            val key = cleanName.lowercase(Locale.ROOT) to parentToken
            val existingToken = if (parentToken != null && parentToken.startsWith("__new_group__:")) {
                simulatedNewGroupsByKey[key]
            } else {
                dao.findGroupByNameAndParent(cleanName, parentToken)?.id ?: simulatedNewGroupsByKey[key]
            }
            if (existingToken != null) {
                simulatedGroupTokenMap[grp.id] = existingToken
            } else {
                val newToken = "__new_group__:${grp.id}"
                simulatedGroupTokenMap[grp.id] = newToken
                simulatedNewGroupsByKey[key] = newToken
            }
        }

        val simulatedPermanentByToken = dao.getAllPermanentItemsList()
            .groupBy { it.groupId }
            .mapValues { (_, list) -> list.toMutableList() }
            .toMutableMap()

        data class DetectedConflict(
            val index: Int,
            val incoming: ClipboardBackupItem,
            val existing: ClipboardItem,
            val targetGroupId: String?
        )

        val detectedConflicts = mutableListOf<DetectedConflict>()
        payload.items.forEachIndexed { idx, incoming ->
            if (incoming.isRecent || incoming.content.isBlank()) return@forEachIndexed
            val token = incoming.groupId?.let { simulatedGroupTokenMap[it] }
            val targetGroupIdForUi = if (token != null && token.startsWith("__new_group__:")) null else token
            val groupList = simulatedPermanentByToken.getOrPut(token) { mutableListOf() }
            val resolvedHash = ClipboardItem.computeContentHash(incoming.content)
            val existingMatch = groupList.firstOrNull { resolveStoredContentHash(it) == resolvedHash }
            if (existingMatch != null) {
                detectedConflicts.add(
                    DetectedConflict(
                        index = idx,
                        incoming = incoming,
                        existing = existingMatch,
                        targetGroupId = targetGroupIdForUi
                    )
                )
            } else {
                groupList.add(
                    ClipboardItem(
                        id = incoming.id,
                        groupId = targetGroupIdForUi,
                        name = incoming.name.trim(),
                        content = incoming.content,
                        direction = sanitizeDirection(incoming.direction),
                        isSensitive = incoming.isSensitive,
                        isRecent = false,
                        contentHash = resolvedHash,
                        createdAt = incoming.createdAt,
                        updatedAt = incoming.updatedAt
                    )
                )
            }
        }

        if (detectedConflicts.isEmpty()) return emptyMap()

        val decisions = mutableMapOf<Int, ClipboardMergeStrategy>()
        val total = detectedConflicts.size
        for (conflict in detectedConflicts) {
            val choice = onConflict(
                ClipboardConflictInfo(
                    incomingItem = conflict.incoming,
                    existingItem = conflict.existing.decrypted(),
                    targetGroupId = conflict.targetGroupId,
                    totalConflicts = total
                )
            )
            decisions[conflict.index] =
                if (choice == ClipboardMergeStrategy.ASK_USER) ClipboardMergeStrategy.SKIP else choice
        }
        return decisions
    }

    /**
     * Sorts groups in topological parent-before-child order.
     * - Missing/dangling parent references are marked `promoteToRoot = true` (`parentGroupId = null`).
     * - Cyclic group chains are safely broken by promoting a remaining cycle node to root (`promoteToRoot = true`).
     */
    internal fun sortBackupGroupsParentFirst(
        groups: List<ClipboardBackupGroup>
    ): List<Pair<ClipboardBackupGroup, Boolean>> {
        if (groups.isEmpty()) return emptyList()

        val deduped = mutableListOf<ClipboardBackupGroup>()
        val seenIds = mutableSetOf<String>()
        for (grp in groups) {
            if (grp.id.isNotBlank() && seenIds.add(grp.id)) {
                deduped.add(grp)
            }
        }

        val payloadGroupIds = deduped.map { it.id }.toSet()
        val remaining = deduped.sortedWith(
            compareBy<ClipboardBackupGroup> { it.createdAt }.thenBy { it.name.lowercase(Locale.ROOT) }
        ).toMutableList()
        val resolvedIds = mutableSetOf<String>()
        val ordered = mutableListOf<Pair<ClipboardBackupGroup, Boolean>>()

        while (remaining.isNotEmpty()) {
            val iter = remaining.iterator()
            var progressed = false
            while (iter.hasNext()) {
                val grp = iter.next()
                val parentId = grp.parentGroupId
                when {
                    parentId == null -> {
                        ordered.add(grp to false)
                        resolvedIds.add(grp.id)
                        iter.remove()
                        progressed = true
                    }
                    parentId !in payloadGroupIds -> {
                        // Missing/dangling parent reference -> promote safely to root
                        ordered.add(grp to true)
                        resolvedIds.add(grp.id)
                        iter.remove()
                        progressed = true
                    }
                    parentId in resolvedIds -> {
                        ordered.add(grp to false)
                        resolvedIds.add(grp.id)
                        iter.remove()
                        progressed = true
                    }
                }
            }
            if (!progressed && remaining.isNotEmpty()) {
                // Cycle guard: break cycle cleanly by promoting earliest remaining node to root
                val cycleRoot = remaining.removeAt(0)
                ordered.add(cycleRoot to true)
                resolvedIds.add(cycleRoot.id)
            }
        }
        return ordered
    }

    private fun resolveUniqueItemName(
        desiredName: String,
        existingItems: List<ClipboardItem>
    ): String {
        val usedLower = existingItems.map { it.name.trim().lowercase(Locale.ROOT) }.toSet()
        val base = desiredName.trim().ifBlank { "آیتم کلیپ‌بورد" }
        var counter = 1
        while (true) {
            val candidate = "$base ($counter)"
            if (!usedLower.contains(candidate.lowercase(Locale.ROOT))) {
                return candidate
            }
            counter++
        }
    }

    private fun resolveStoredContentHash(item: ClipboardItem): String {
        if (item.contentHash.isNotBlank()) return item.contentHash
        return ClipboardItem.computeContentHash(SecurityManager.decryptField(item.content))
    }

    private fun sanitizeDirection(direction: Int): Int {
        return when (direction) {
            ClipboardItem.DIRECTION_RTL -> ClipboardItem.DIRECTION_RTL
            ClipboardItem.DIRECTION_LTR -> ClipboardItem.DIRECTION_LTR
            else -> ClipboardItem.DIRECTION_AUTO
        }
    }

    // ==========================================
    // KDF & Stream Helpers
    // ==========================================

    internal fun deriveBackupKey(
        password: CharArray,
        salt: ByteArray
    ): ByteArray {
        val passwordCopy = password.copyOf()
        val charBuffer = CharBuffer.wrap(passwordCopy)
        val byteBuffer = Charsets.UTF_8.encode(charBuffer)
        val keyInputBytes = ByteArray(byteBuffer.remaining()).also { byteBuffer.get(it) }

        return try {
            val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withIterations(ARGON2_ITERATIONS)
                .withMemoryAsKB(ARGON2_MEMORY_KB)
                .withParallelism(ARGON2_PARALLELISM)
                .withSalt(salt)
                .build()

            val generator = Argon2BytesGenerator()
            generator.init(params)
            val derived = ByteArray(DERIVED_KEY_LENGTH_BYTES)
            generator.generateBytes(keyInputBytes, derived, 0, derived.size)
            derived
        } finally {
            passwordCopy.fill('\u0000')
            if (byteBuffer.hasArray()) {
                byteBuffer.array().fill(0)
            }
            keyInputBytes.fill(0)
        }
    }

    private fun cleanupIncompleteTarget(context: Context, targetUri: Uri) {
        runCatching {
            when (targetUri.scheme) {
                "file" -> {
                    val file = targetUri.path?.let { File(it) }
                    if (file != null && file.exists()) {
                        file.delete()
                    }
                }
                "content" -> {
                    val deletedViaDoc = runCatching {
                        DocumentsContract.deleteDocument(context.contentResolver, targetUri)
                    }.getOrDefault(false)
                    if (!deletedViaDoc) {
                        runCatching { context.contentResolver.delete(targetUri, null, null) }
                    }
                }
                else -> Unit
            }
        }
    }

    private class NonClosingOutputStream(out: OutputStream) : FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
        }

        override fun close() {
            out.flush()
        }
    }

    private fun writeIntBigEndian(out: OutputStream, value: Int) {
        val bytes = ByteBuffer.allocate(4).putInt(value).array()
        out.write(bytes)
    }

    private fun readExactBytesOrNull(input: InputStream, count: Int): ByteArray? {
        val buf = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buf, offset, count - offset)
            if (read == -1) return null
            offset += read
        }
        return buf
    }

    private fun readIntBigEndianOrNull(input: InputStream): Int? {
        val bytes = readExactBytesOrNull(input, 4) ?: return null
        return ByteBuffer.wrap(bytes).int
    }

    private inline fun <reified T : Throwable> hasThrowableCause(throwable: Throwable): Boolean {
        return generateSequence<Throwable>(throwable) { it.cause }.any { it is T }
    }
}

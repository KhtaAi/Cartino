package com.example.util

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.annotation.VisibleForTesting
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.CipherOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class ClipboardMediaImportResult(
    val storageName: String,
    val sizeBytes: Long,
    val sha256: String,
    val mimeType: String = ""
)

data class ClipboardMediaCleanupResult(
    val deletedCount: Int,
    val freedBytes: Long
)

class ClipboardMediaTooLargeException(message: String) : IOException(message)

/**
 * Manages streaming AES-256-GCM encrypted binary storage for Clipboard image items inside the
 * app's private internal storage directory (`filesDir/clipboard_media`).
 *
 * Completely independent from `VaultStorageManager`:
 * - Uses its own private directory (`clipboard_media`)
 * - Uses its own AndroidKeyStore key alias (`cartino_clipboard_media_key`)
 * - Key is NOT bound to biometric or user authentication so background capture, previews, and
 *   future biometric enrollments never break decryption.
 *
 * Disk format:
 *   [12-byte random GCM IV][AES/GCM/NoPadding ciphertext + 16-byte GCM authentication tag]
 */
object ClipboardMediaStorage {

    const val MEDIA_DIR_NAME = "clipboard_media"
    const val KEY_ALIAS = "cartino_clipboard_media_key"
    const val MAX_IMAGE_BYTES = 25L * 1024L * 1024L

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_IV_LENGTH_BYTES = 12
    private const val GCM_TAG_LENGTH_BITS = 128
    private const val STREAM_BUFFER_BYTES = 64 * 1024
    private const val TEMP_FILE_PREFIX = "tmp_"
    private const val TEMP_FILE_SUFFIX = ".part"
    private const val MEDIA_FILE_SUFFIX = ".cmedia"
    private const val MIN_FREE_SPACE_MARGIN_BYTES = 64L * 1024L

    @Volatile
    private var cachedSecretKey: SecretKey? = null

    @Volatile
    private var testKeyProvider: (() -> SecretKey)? = null

    @Volatile
    private var testAvailableSpaceProvider: ((Context) -> Long)? = null

    internal fun setTestKeyProviderForTesting(provider: (() -> SecretKey)?) {
        testKeyProvider = provider
        cachedSecretKey = null
    }

    internal fun setTestAvailableSpaceProviderForTesting(provider: ((Context) -> Long)?) {
        testAvailableSpaceProvider = provider
    }

    @VisibleForTesting
    internal fun buildKeyGenParameterSpec(): KeyGenParameterSpec {
        // Do NOT bind to user authentication or biometrics so clipboard media can always be
        // decrypted without biometric prompts and survives new biometric enrollments.
        return KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(false)
            .build()
    }

    private fun getOrCreateMediaKey(): SecretKey {
        testKeyProvider?.let { return it.invoke() }

        cachedSecretKey?.let { return it }
        return synchronized(this) {
            cachedSecretKey?.let { return it }
            try {
                val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                if (keyStore.containsAlias(KEY_ALIAS)) {
                    val entry = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
                    if (entry != null) {
                        cachedSecretKey = entry.secretKey
                        return entry.secretKey
                    }
                }

                val keyGenerator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES,
                    ANDROID_KEYSTORE
                )
                keyGenerator.init(buildKeyGenParameterSpec())
                val generatedKey = keyGenerator.generateKey()
                cachedSecretKey = generatedKey
                generatedKey
            } catch (t: Throwable) {
                throw IllegalStateException(
                    "کلید امنیتی رسانه کلیپ‌بورد در Android Keystore در دسترس نیست: ${t.localizedMessage}",
                    t
                )
            }
        }
    }

    fun getMediaDirectory(context: Context): File {
        val dir = File(context.applicationContext.filesDir, MEDIA_DIR_NAME)
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) {
            throw IOException("امکان ایجاد پوشه خصوصی رسانه کلیپ‌بورد وجود ندارد")
        }
        return dir
    }

    fun getAvailableSpaceBytes(context: Context): Long {
        testAvailableSpaceProvider?.let { return it.invoke(context) }
        return runCatching { getMediaDirectory(context).usableSpace }.getOrDefault(0L)
    }

    fun importFromUri(
        context: Context,
        uri: Uri,
        maxImageBytes: Long = MAX_IMAGE_BYTES
    ): ClipboardMediaImportResult {
        val appContext = context.applicationContext
        val resolver = appContext.contentResolver
        getMediaDirectory(appContext)

        var reportedSizeBytes = -1L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        reportedSizeBytes = cursor.getLong(sizeIdx)
                    }
                }
            }
        }

        val mimeType = resolver.getType(uri)?.takeIf { it.isNotBlank() } ?: ""
        if (reportedSizeBytes > maxImageBytes) {
            throw ClipboardMediaTooLargeException(formatSizeLimitExceededMessage(maxImageBytes))
        }

        val inputStream = resolver.openInputStream(uri)
            ?: throw IOException("امکان باز کردن تصویر انتخاب‌شده وجود ندارد")

        return encryptStreamToStorage(
            context = appContext,
            sourceStream = inputStream,
            expectedSizeBytes = reportedSizeBytes,
            mimeType = mimeType,
            maxImageBytes = maxImageBytes
        )
    }

    fun importFromBytes(
        context: Context,
        bytes: ByteArray,
        mimeType: String = "image/png",
        maxImageBytes: Long = MAX_IMAGE_BYTES
    ): ClipboardMediaImportResult {
        val appContext = context.applicationContext
        getMediaDirectory(appContext)

        if (bytes.size.toLong() > maxImageBytes) {
            throw ClipboardMediaTooLargeException(formatSizeLimitExceededMessage(maxImageBytes))
        }

        return encryptStreamToStorage(
            context = appContext,
            sourceStream = ByteArrayInputStream(bytes),
            expectedSizeBytes = bytes.size.toLong(),
            mimeType = mimeType,
            maxImageBytes = maxImageBytes
        )
    }

    fun importFromStream(
        context: Context,
        inputStream: InputStream,
        mimeType: String = "image/png",
        sizeBytes: Long = -1L,
        maxImageBytes: Long = MAX_IMAGE_BYTES
    ): ClipboardMediaImportResult {
        val appContext = context.applicationContext
        getMediaDirectory(appContext)

        if (sizeBytes > maxImageBytes) {
            runCatching { inputStream.close() }
            throw ClipboardMediaTooLargeException(formatSizeLimitExceededMessage(maxImageBytes))
        }

        return encryptStreamToStorage(
            context = appContext,
            sourceStream = inputStream,
            expectedSizeBytes = sizeBytes,
            mimeType = mimeType,
            maxImageBytes = maxImageBytes
        )
    }

    private fun encryptStreamToStorage(
        context: Context,
        sourceStream: InputStream,
        expectedSizeBytes: Long,
        mimeType: String,
        maxImageBytes: Long
    ): ClipboardMediaImportResult {
        val mediaDir = getMediaDirectory(context)

        if (expectedSizeBytes > maxImageBytes) {
            runCatching { sourceStream.close() }
            throw ClipboardMediaTooLargeException(formatSizeLimitExceededMessage(maxImageBytes))
        }

        val availableSpace = getAvailableSpaceBytes(context)
        val requiredMinimum = if (expectedSizeBytes > 0L) {
            expectedSizeBytes + MIN_FREE_SPACE_MARGIN_BYTES
        } else {
            MIN_FREE_SPACE_MARGIN_BYTES
        }
        if (availableSpace < requiredMinimum) {
            runCatching { sourceStream.close() }
            throw IOException("فضای خالی حافظه دستگاه برای ذخیره تصویر کافی نیست")
        }

        val storageName = "${UUID.randomUUID()}$MEDIA_FILE_SUFFIX"
        val tempFile = File(mediaDir, "$TEMP_FILE_PREFIX${UUID.randomUUID()}$TEMP_FILE_SUFFIX")
        val finalFile = File(mediaDir, storageName)

        val secretKey = getOrCreateMediaKey()
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        if (iv == null || iv.size != GCM_IV_LENGTH_BYTES) {
            runCatching { sourceStream.close() }
            throw IllegalStateException("طول IV تولیدشده برای رمزنگاری تصویر معتبر نیست")
        }

        val digest = MessageDigest.getInstance("SHA-256")
        var totalBytesRead = 0L

        try {
            sourceStream.use { source ->
                FileOutputStream(tempFile).use { fileOut ->
                    fileOut.write(iv)
                    CipherOutputStream(fileOut, cipher).use { cipherOut ->
                        val buffer = ByteArray(STREAM_BUFFER_BYTES)
                        while (true) {
                            val read = source.read(buffer)
                            if (read == -1) break
                            totalBytesRead += read
                            if (totalBytesRead > maxImageBytes) {
                                throw ClipboardMediaTooLargeException(
                                    formatSizeLimitExceededMessage(maxImageBytes)
                                )
                            }
                            digest.update(buffer, 0, read)
                            cipherOut.write(buffer, 0, read)
                        }
                    }
                }
            }

            if (!tempFile.exists() || !tempFile.renameTo(finalFile)) {
                throw IOException("خطا در نهایی‌سازی فایل رمزنگاری‌شده تصویر")
            }

            val sha256Hex = digest.digest().joinToString("") { "%02x".format(it) }
            return ClipboardMediaImportResult(
                storageName = storageName,
                sizeBytes = totalBytesRead,
                sha256 = sha256Hex,
                mimeType = mimeType
            )
        } catch (t: Throwable) {
            runCatching { if (tempFile.exists()) tempFile.delete() }
            runCatching { if (finalFile.exists()) finalFile.delete() }
            throw t
        }
    }

    /**
     * Opens a streaming decrypted [InputStream] for [storageName].
     *
     * AES-GCM verifies its 128-bit authentication tag at EOF via `cipher.doFinal()`.
     * Any byte tampering or truncation causes an [IOException] (fail-loud) rather than
     * returning corrupted plaintext.
     */
    fun openDecryptedInputStream(context: Context, storageName: String): InputStream {
        val targetFile = resolveSafeMediaFile(context, storageName)
            ?: throw IllegalArgumentException("نام فایل رسانه نامعتبر است")
        if (!targetFile.exists() || !targetFile.isFile) {
            throw IOException("فایل تصویر رمزنگاری‌شده یافت نشد")
        }

        val secretKey = getOrCreateMediaKey()
        val fileIn = FileInputStream(targetFile)
        try {
            val iv = ByteArray(GCM_IV_LENGTH_BYTES)
            var ivOffset = 0
            while (ivOffset < GCM_IV_LENGTH_BYTES) {
                val read = fileIn.read(iv, ivOffset, GCM_IV_LENGTH_BYTES - ivOffset)
                if (read == -1) {
                    throw IOException("ساختار فایل تصویر رمزنگاری‌شده معتبر نیست")
                }
                ivOffset += read
            }

            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))

            return GcmStreamingDecryptInputStream(fileIn, cipher)
        } catch (t: Throwable) {
            runCatching { fileIn.close() }
            throw t
        }
    }

    fun delete(context: Context, storageName: String): Boolean {
        val targetFile = resolveSafeMediaFile(context, storageName) ?: return false
        if (!targetFile.exists()) return false
        return targetFile.delete()
    }

    fun exists(context: Context, storageName: String): Boolean {
        val targetFile = resolveSafeMediaFile(context, storageName) ?: return false
        return targetFile.exists() && targetFile.isFile
    }

    fun size(context: Context, storageName: String): Long {
        val targetFile = resolveSafeMediaFile(context, storageName) ?: return 0L
        return if (targetFile.exists() && targetFile.isFile) targetFile.length() else 0L
    }

    fun getTotalStorageSizeBytes(context: Context): Long {
        val mediaDir = getMediaDirectory(context)
        val entries = mediaDir.listFiles() ?: return 0L
        return entries.filter { it.isFile }.sumOf { it.length() }
    }

    /**
     * Removes any file inside `filesDir/clipboard_media` whose filename is not in
     * [validStorageNames], as well as any leftover `.part` temporary files.
     */
    fun cleanupOrphanFiles(
        context: Context,
        validStorageNames: Set<String>
    ): ClipboardMediaCleanupResult {
        val mediaDir = getMediaDirectory(context)
        val entries = mediaDir.listFiles() ?: return ClipboardMediaCleanupResult(0, 0L)

        var deletedCount = 0
        var freedBytes = 0L

        for (file in entries) {
            if (!file.isFile) continue
            val isTempPart = file.name.endsWith(TEMP_FILE_SUFFIX)
            if (isTempPart || file.name !in validStorageNames) {
                val fileSize = file.length()
                if (file.delete()) {
                    deletedCount++
                    freedBytes += fileSize
                }
            }
        }

        return ClipboardMediaCleanupResult(deletedCount = deletedCount, freedBytes = freedBytes)
    }

    private fun resolveSafeMediaFile(context: Context, storageName: String): File? {
        if (storageName.isBlank() ||
            storageName.contains('/') ||
            storageName.contains('\\') ||
            storageName.contains("..")
        ) {
            return null
        }
        val mediaDir = getMediaDirectory(context)
        val candidate = File(mediaDir, storageName)
        return if (candidate.parentFile?.canonicalPath == mediaDir.canonicalPath) candidate else null
    }

    private fun formatSizeLimitExceededMessage(maxBytes: Long): String {
        val mb = maxBytes / (1024L * 1024L)
        return if (mb >= 1L && maxBytes % (1024L * 1024L) == 0L) {
            "حجم تصویر بیشتر از سقف مجاز ($mb مگابایت) است"
        } else {
            "حجم تصویر بیشتر از سقف مجاز ($maxBytes بایت) است"
        }
    }

    private class GcmStreamingDecryptInputStream(
        private val rawInput: InputStream,
        private val cipher: Cipher
    ) : InputStream() {

        private val readBuffer = ByteArray(STREAM_BUFFER_BYTES)
        private var outBuffer: ByteArray = ByteArray(0)
        private var outPos: Int = 0
        private var finished: Boolean = false
        private val singleByte = ByteArray(1)

        override fun read(): Int {
            val n = read(singleByte, 0, 1)
            return if (n == -1) -1 else (singleByte[0].toInt() and 0xFF)
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (off < 0 || len < 0 || off + len > b.size) {
                throw IndexOutOfBoundsException()
            }

            while (outPos >= outBuffer.size) {
                if (finished) return -1
                if (!fillOutBuffer()) return -1
            }

            val available = outBuffer.size - outPos
            val toCopy = minOf(len, available)
            System.arraycopy(outBuffer, outPos, b, off, toCopy)
            outPos += toCopy
            return toCopy
        }

        private fun fillOutBuffer(): Boolean {
            while (!finished) {
                val read = rawInput.read(readBuffer)
                if (read == -1) {
                    finished = true
                    val finalBytes = try {
                        cipher.doFinal() ?: ByteArray(0)
                    } catch (t: Throwable) {
                        throw IOException("خطا در تأیید یکپارچگی فایل تصویر رمزنگاری‌شده", t)
                    }
                    outBuffer = finalBytes
                    outPos = 0
                    return outBuffer.isNotEmpty()
                } else if (read > 0) {
                    val decryptedChunk = cipher.update(readBuffer, 0, read)
                    if (decryptedChunk != null && decryptedChunk.isNotEmpty()) {
                        outBuffer = decryptedChunk
                        outPos = 0
                        return true
                    }
                }
            }
            return false
        }

        override fun close() {
            rawInput.close()
        }
    }
}

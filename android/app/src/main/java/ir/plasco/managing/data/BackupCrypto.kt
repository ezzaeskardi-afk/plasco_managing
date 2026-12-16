package ir.plasco.managing.data

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** A readable failure from the password envelope; [code] matches the web codes. */
class BackupCryptoException(val code: String) : Exception("BackupCrypto:$code")

/**
 * Optional password protection for a backup archive, byte-compatible with
 * `src/db/backupCrypto.ts`.
 *
 * Layout (all integers big-endian):
 *   magic 8 = "PLSCENC1"
 *   salt 16, iterations 4 (150,000), chunk size 4 (1 MiB), plain length 8
 *   then ceil(plainLen / chunkSize) AES-256-GCM chunks, each followed by its
 *   16-byte tag. Nonce = salt[0..4) || chunk index (uint64). AAD = the 40-byte
 *   header || chunk index, so reordering, duplication or truncation fails.
 */
object BackupCrypto {

    const val MAGIC = "PLSCENC1"
    const val HEADER_BYTES = 40
    const val ITERATIONS = 150_000
    const val CHUNK_SIZE = 1024 * 1024

    private const val SALT_BYTES = 16
    private const val TAG_BYTES = 16
    private const val MAX_PLAIN_BYTES = 1024L * 1024L * 1024L
    private val MAGIC_BYTES = MAGIC.toByteArray(Charsets.US_ASCII)

    /** Sniffs only the first bytes; ordinary ZIP files start with "PK". */
    fun isEncrypted(file: File): Boolean {
        if (file.length() < HEADER_BYTES) return false
        return FileInputStream(file).use { input ->
            val head = ByteArray(MAGIC_BYTES.size)
            if (readFully(input, head, allowEnd = true) != head.size) return false
            head.contentEquals(MAGIC_BYTES)
        }
    }

    /**
     * Encrypts exactly [plainLength] bytes from [input]. The ZIP is first
     * written to a temp file on the phone, so its length is known before this
     * header is emitted and neither side ever holds the whole archive in RAM.
     */
    fun encrypt(input: InputStream, output: OutputStream, password: String, plainLength: Long) {
        if (password.isEmpty()) throw BackupCryptoException("password-required")
        if (plainLength < 0 || plainLength > MAX_PLAIN_BYTES) throw BackupCryptoException("backup-too-large")
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val header = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.BIG_ENDIAN).apply {
            put(MAGIC_BYTES)
            put(salt)
            putInt(ITERATIONS)
            putInt(CHUNK_SIZE)
            putLong(plainLength)
        }.array()

        val out = BufferedOutputStream(output, 64 * 1024)
        out.write(header)
        val key = deriveKey(password, salt, ITERATIONS)
        val chunks = chunkCount(plainLength)
        val plain = ByteArray(CHUNK_SIZE)
        for (index in 0 until chunks) {
            val wanted = minOf(CHUNK_SIZE.toLong(), plainLength - index.toLong() * CHUNK_SIZE).toInt()
            if (readFully(input, plain, wanted, allowEnd = false) != wanted) {
                throw BackupCryptoException("read-failed")
            }
            val cipher = cipher(Cipher.ENCRYPT_MODE, key, salt, header, index)
            val encrypted = cipher.doFinal(plain, 0, wanted)
            out.write(encrypted)
        }
        out.flush()
    }

    /**
     * Authenticates and decrypts the envelope into [output]. The caller must
     * enforce the overall backup cap; this checks the declared plain length and
     * every GCM tag, including a final "no trailing bytes" check.
     */
    fun decrypt(input: InputStream, output: OutputStream, password: String) {
        if (password.isEmpty()) throw BackupCryptoException("password-required")
        val counted = CountingInputStream(BufferedInputStream(input, 64 * 1024))
        val header = ByteArray(HEADER_BYTES)
        try {
            if (readFully(counted, header, allowEnd = false) != HEADER_BYTES) {
                throw BackupCryptoException("encrypted-truncated")
            }
        } catch (error: EOFException) {
            throw BackupCryptoException("encrypted-truncated")
        }
        if (!header.copyOfRange(0, MAGIC_BYTES.size).contentEquals(MAGIC_BYTES)) {
            throw BackupCryptoException("not-encrypted")
        }
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
        val iterations = buffer.getInt(24)
        val chunkSize = buffer.getInt(28)
        val plainLen = buffer.getLong(32)
        if (
            iterations < 10_000 ||
            iterations > 2_000_000 ||
            chunkSize < 4096 ||
            chunkSize > 16 * 1024 * 1024 ||
            plainLen < 0 ||
            plainLen > MAX_PLAIN_BYTES
        ) {
            throw BackupCryptoException("encrypted-header-invalid")
        }
        val chunks = chunkCount(plainLen, chunkSize)
        val expected = HEADER_BYTES + plainLen + chunks.toLong() * TAG_BYTES
        val salt = header.copyOfRange(8, 8 + SALT_BYTES)
        val key = deriveKey(password, salt, iterations)
        val out = BufferedOutputStream(output, 64 * 1024)
        // The read buffer holds ciphertext, which is TAG_BYTES longer than the
        // plaintext chunk. A plain `chunkSize` array overflowed on full chunks.
        val chunk = ByteArray(chunkSize + TAG_BYTES)
        try {
            for (index in 0 until chunks) {
                val plainSize = minOf(chunkSize.toLong(), plainLen - index.toLong() * chunkSize).toInt()
                val encryptedSize = plainSize + TAG_BYTES
                if (readFully(counted, chunk, encryptedSize, allowEnd = false) != encryptedSize) {
                    throw BackupCryptoException("encrypted-truncated")
                }
                val cipher = cipher(Cipher.DECRYPT_MODE, key, salt, header, index)
                val decrypted = try {
                    cipher.doFinal(chunk, 0, encryptedSize)
                } catch (error: AEADBadTagException) {
                    // GCM cannot tell a wrong password from tampering; both are fatal.
                    throw BackupCryptoException("password-wrong")
                }
                if (decrypted.size != plainSize) throw BackupCryptoException("password-wrong")
                out.write(decrypted)
            }
            // The web compares blob.size exactly; a trailing byte means the file
            // was concatenated or damaged and must not be half-restored.
            if (counted.count != expected || counted.read() != -1) {
                throw BackupCryptoException("encrypted-truncated")
            }
        } catch (error: EOFException) {
            throw BackupCryptoException("encrypted-truncated")
        }
        out.flush()
    }

    private fun chunkCount(plainLength: Long, chunkSize: Int = CHUNK_SIZE): Int =
        if (plainLength == 0L) 0 else ((plainLength + chunkSize - 1) / chunkSize).toInt()

    private fun deriveKey(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
        val encoded = factory.generateSecret(spec).encoded
        return SecretKeySpec(encoded, "AES")
    }

    private fun cipher(
        mode: Int,
        key: SecretKeySpec,
        salt: ByteArray,
        header: ByteArray,
        index: Int,
    ): Cipher {
        val nonce = ByteArray(12)
        System.arraycopy(salt, 0, nonce, 0, 4)
        ByteBuffer.wrap(nonce, 4, 8).order(ByteOrder.BIG_ENDIAN).putLong(index.toLong())
        val aad = ByteArray(header.size + 8)
        System.arraycopy(header, 0, aad, 0, header.size)
        ByteBuffer.wrap(aad, header.size, 8).order(ByteOrder.BIG_ENDIAN).putLong(index.toLong())
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(128, nonce))
            updateAAD(aad)
        }
    }

    /**
     * Reads exactly [wanted] bytes. With [allowEnd], a short stream is returned
     * as-is (used for sniffing); otherwise EOF is an error.
     */
    private fun readFully(input: InputStream, buffer: ByteArray, wanted: Int = buffer.size, allowEnd: Boolean): Int {
        var offset = 0
        while (offset < wanted) {
            val read = input.read(buffer, offset, wanted - offset)
            if (read < 0) {
                if (allowEnd) return offset
                throw EOFException()
            }
            offset += read
        }
        return offset
    }

    private class CountingInputStream(private val delegate: InputStream) : InputStream() {
        var count = 0L
            private set

        override fun read(): Int {
            val value = delegate.read()
            if (value >= 0) count += 1
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val read = delegate.read(buffer, offset, length)
            if (read > 0) count += read
            return read
        }
    }
}

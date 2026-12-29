package ir.plasco.managing.domain

import java.io.File
import java.io.FileInputStream
import java.net.URI
import java.security.MessageDigest

/**
 * The static manifest published next to the PWA on gh-pages
 * (`android-update.json`): versionCode, versionName, APK URL, SHA-256 and
 * Persian notes. A static file avoids GitHub API's 60 req/h/IP rate limit and
 * needs no token in the app.
 */
data class UpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long?,
    val notes: List<String>,
) {
    companion object {
        /** Hard ceiling for the downloaded APK; a manifest above it is rejected. */
        const val MAX_APK_BYTES = 100L * 1024L * 1024L

        private const val TRUSTED_HOST = "github.com"
        private const val TRUSTED_PATH_PREFIX = "/ezzaeskardi-afk/plasco_managing/releases/download/"
        private const val MAX_NOTES = 20
        private const val MAX_NOTE_LENGTH = 500

        /**
         * Parses and validates the manifest; returns null for anything the app
         * must not offer (missing or mistyped fields, non-HTTPS or foreign APK
         * URL, bad hash). Unknown extra keys are ignored so the file can grow.
         */
        fun parse(text: String): UpdateManifest? {
            val root = try {
                Json.parse(text)
            } catch (_: Json.ParseException) {
                return null
            } as? Map<*, *> ?: return null
            val versionCode = (root["versionCode"] as? Long)
                ?.takeIf { it in 1..Int.MAX_VALUE }?.toInt() ?: return null
            val versionName = (root["versionName"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (versionName.length > 40) return null
            val apkUrl = (root["apkUrl"] as? String)?.trim()?.takeIf { isTrustedApkUrl(it) } ?: return null
            val sha256 = (root["sha256"] as? String)?.trim()?.lowercase()?.takeIf { isSha256Hex(it) } ?: return null
            val notes: List<String> = when (val rawNotes = root["notes"]) {
                null -> emptyList()
                is String -> rawNotes.split('\n')
                is List<*> -> rawNotes.map { it as? String ?: return null }
                else -> return null
            }
            val cleanNotes = notes
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .take(MAX_NOTES)
                .map { if (it.length > MAX_NOTE_LENGTH) it.take(MAX_NOTE_LENGTH) + "…" else it }
            val sizeBytes = if (root.containsKey("sizeBytes")) {
                (root["sizeBytes"] as? Long)?.takeIf { it in 1..MAX_APK_BYTES } ?: return null
            } else {
                null
            }
            return UpdateManifest(versionCode, versionName, apkUrl, sha256, sizeBytes, cleanNotes)
        }

        /**
         * Only the shop's own GitHub release assets are trusted: HTTPS,
         * github.com, the project's release path, no credentials/query/fragment.
         * The app then verifies the download against the manifest's SHA-256.
         */
        fun isTrustedApkUrl(url: String): Boolean {
            val uri = runCatching { URI(url) }.getOrNull() ?: return false
            if (!"https".equals(uri.scheme, ignoreCase = true)) return false
            if (!TRUSTED_HOST.equals(uri.host, ignoreCase = true)) return false
            if (!TRUSTED_HOST.equals(uri.rawAuthority, ignoreCase = true)) return false
            if (uri.port != -1 || uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return false
            val rawPath = uri.rawPath ?: return false
            if (rawPath.contains('%') || rawPath.contains("..")) return false
            if (!rawPath.startsWith(TRUSTED_PATH_PREFIX)) return false
            val parts = rawPath.removePrefix(TRUSTED_PATH_PREFIX).split('/')
            if (parts.size != 2) return false
            val (tag, fileName) = parts
            if (!tag.matches(Regex("v[0-9A-Za-z][0-9A-Za-z._-]*"))) return false
            return fileName.matches(Regex("plasco-managing-[0-9A-Za-z][0-9A-Za-z._-]*\\.apk"))
        }

        fun isSha256Hex(value: String): Boolean =
            value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

        fun isNewer(remoteVersionCode: Int, currentVersionCode: Int): Boolean =
            remoteVersionCode > currentVersionCode

        fun sha256Hex(bytes: ByteArray): String =
            hex(MessageDigest.getInstance("SHA-256").digest(bytes))

        fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return hex(digest.digest())
        }

        private fun hex(digest: ByteArray): String {
            val alphabet = "0123456789abcdef"
            return buildString(digest.size * 2) {
                for (byte in digest) {
                    val value = byte.toInt() and 0xFF
                    append(alphabet[value ushr 4])
                    append(alphabet[value and 0x0F])
                }
            }
        }
    }
}

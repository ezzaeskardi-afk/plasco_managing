package ir.plasco.managing.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class UpdateManifestTest {

    private val hash = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    private val apkUrl =
        "https://github.com/ezzaeskardi-afk/plasco_managing/releases/download/v2.1.12/plasco-managing-2.1.12.apk"

    private fun json(
        versionCode: String = "34",
        versionName: String = "\"2.1.12\"",
        apkUrlField: String = "\"${this.apkUrl}\"",
        sha: String = "\"$hash\"",
        sizeBytes: String? = "12129648",
        notes: String? = "[\"نصب داخل برنامه\", \"رفع ایرادها\"]",
    ): String {
        val fields = mutableListOf(
            "\"versionCode\": $versionCode",
            "\"versionName\": $versionName",
            "\"apkUrl\": $apkUrlField",
            "\"sha256\": $sha",
        )
        if (sizeBytes != null) fields.add("\"sizeBytes\": $sizeBytes")
        if (notes != null) fields.add("\"notes\": $notes")
        return "{${fields.joinToString(",")}}"
    }

    @Test
    fun `parses a complete manifest`() {
        val manifest = UpdateManifest.parse(json())
        assertNotNull(manifest)
        manifest!!
        assertEquals(34, manifest.versionCode)
        assertEquals("2.1.12", manifest.versionName)
        assertEquals(apkUrl, manifest.apkUrl)
        assertEquals(hash, manifest.sha256)
        assertEquals(12_129_648L, manifest.sizeBytes)
        assertEquals(listOf("نصب داخل برنامه", "رفع ایرادها"), manifest.notes)
    }

    @Test
    fun `uppercase hash is normalized and optional fields are tolerated`() {
        val manifest = UpdateManifest.parse(json(sha = "\"${hash.uppercase()}\"", sizeBytes = null, notes = null))
        assertNotNull(manifest)
        assertEquals(hash, manifest!!.sha256)
        assertNull(manifest.sizeBytes)
        assertEquals(emptyList<String>(), manifest.notes)
    }

    @Test
    fun `notes may be a newline separated string or null`() {
        val text = UpdateManifest.parse(json(notes = "\" خط اول \\n\\n خط دوم \""))
        assertEquals(listOf("خط اول", "خط دوم"), text!!.notes)
        val none = UpdateManifest.parse(json(notes = "null"))
        assertEquals(emptyList<String>(), none!!.notes)
    }

    @Test
    fun `rejects malformed or incomplete manifests`() {
        assertNull(UpdateManifest.parse(""))
        assertNull(UpdateManifest.parse("not json"))
        assertNull(UpdateManifest.parse("[]"))
        assertNull(UpdateManifest.parse(json().dropLast(1)))
        assertNull(UpdateManifest.parse("{\"versionCode\": 34}"))
        assertNull(UpdateManifest.parse(json(versionCode = "\"34\"")))
        assertNull(UpdateManifest.parse(json(versionCode = "34.5")))
        assertNull(UpdateManifest.parse(json(versionCode = "0")))
        assertNull(UpdateManifest.parse(json(versionCode = "-1")))
        assertNull(UpdateManifest.parse(json(versionCode = "2147483648")))
        assertNull(UpdateManifest.parse(json(versionName = "\"  \"")))
        assertNull(UpdateManifest.parse(json(versionName = "34")))
        assertNull(UpdateManifest.parse(json(versionName = "\"${"9".repeat(41)}\"")))
        assertNull(UpdateManifest.parse(json(sha = "\"abc\"")))
        assertNull(UpdateManifest.parse(json(sha = "\"" + "z".repeat(64) + "\"")))
        assertNull(UpdateManifest.parse(json(sizeBytes = "0")))
        assertNull(UpdateManifest.parse(json(sizeBytes = "-5")))
        assertNull(UpdateManifest.parse(json(sizeBytes = "\"100\"")))
        assertNull(UpdateManifest.parse(json(sizeBytes = (UpdateManifest.MAX_APK_BYTES + 1).toString())))
        assertNull(UpdateManifest.parse(json(notes = "[1, 2]")))
        assertNull(UpdateManifest.parse(json(notes = "{}")))
        assertNull(UpdateManifest.parse(json(notes = "[\"ok\", 5]")))
    }

    @Test
    fun `unknown extra keys are ignored for forward compatibility`() {
        val withExtra = json().dropLast(1) + ",\"channel\":\"stable\",\"minSdk\":26}"
        val manifest = UpdateManifest.parse(withExtra)
        assertNotNull(manifest)
        assertEquals(34, manifest!!.versionCode)
    }

    @Test
    fun `only the shops github release asset urls are trusted`() {
        assertTrue(UpdateManifest.isTrustedApkUrl(apkUrl))
        assertTrue(
            UpdateManifest.isTrustedApkUrl(
                "https://GitHub.com/ezzaeskardi-afk/plasco_managing/releases/download/v2.1.13/plasco-managing-2.1.13.apk",
            ),
        )
        assertFalse(UpdateManifest.isTrustedApkUrl(apkUrl.replace("https://", "http://")))
        assertFalse(UpdateManifest.isTrustedApkUrl(apkUrl.replace("github.com", "evil.example")))
        assertFalse(UpdateManifest.isTrustedApkUrl(apkUrl.replace("ezzaeskardi-afk", "someone-else")))
        assertFalse(UpdateManifest.isTrustedApkUrl(apkUrl.replace("plasco_managing", "other_repo")))
        assertFalse(UpdateManifest.isTrustedApkUrl(apkUrl.replace("github.com", "user@github.com")))
        assertFalse(UpdateManifest.isTrustedApkUrl(apkUrl.replace("github.com", "github.com:443")))
        assertFalse(UpdateManifest.isTrustedApkUrl("$apkUrl?download=1"))
        assertFalse(UpdateManifest.isTrustedApkUrl("$apkUrl#frag"))
        assertFalse(
            UpdateManifest.isTrustedApkUrl(apkUrl.replace("plasco-managing-2.1.12.apk", "plasco-managing-2.1.12.apk.exe")),
        )
        assertFalse(
            UpdateManifest.isTrustedApkUrl(apkUrl.replace("plasco-managing-2.1.12.apk", "..%2fplasco.apk")),
        )
        assertFalse(UpdateManifest.isTrustedApkUrl(apkUrl.replace("releases/download/", "releases/download/../../")))
        assertFalse(
            UpdateManifest.isTrustedApkUrl(
                "https://github.com/ezzaeskardi-afk/plasco_managing/releases/download/v2.1.12/extra/plasco-managing-2.1.12.apk",
            ),
        )
        assertFalse(
            UpdateManifest.isTrustedApkUrl(
                "https://github.com/ezzaeskardi-afk/plasco_managing/releases/download/v2.1.12/",
            ),
        )
        assertFalse(
            UpdateManifest.isTrustedApkUrl(
                "https://github.com/ezzaeskardi-afk/plasco_managing/releases/download/v2.1.12/not-an-apk.txt",
            ),
        )
        assertFalse(
            UpdateManifest.isTrustedApkUrl(
                "https://ezzaeskardi-afk.github.io/plasco_managing/plasco-managing-2.1.12.apk",
            ),
        )
        assertFalse(UpdateManifest.isTrustedApkUrl(""))
        assertFalse(UpdateManifest.isTrustedApkUrl("not a url"))
    }

    @Test
    fun `manifest parse rejects an untrusted url`() {
        assertNull(UpdateManifest.parse(json(apkUrlField = "\"http://evil.example/plasco-managing-2.1.12.apk\"")))
        assertNull(UpdateManifest.parse(json(apkUrlField = "\"$apkUrl?x=1\"")))
    }

    @Test
    fun `version code comparison is strictly greater`() {
        assertTrue(UpdateManifest.isNewer(34, 33))
        assertTrue(UpdateManifest.isNewer(2, 1))
        assertFalse(UpdateManifest.isNewer(34, 34))
        assertFalse(UpdateManifest.isNewer(33, 34))
        assertFalse(UpdateManifest.isNewer(0, 0))
    }

    @Test
    fun `sha256 matches known vectors for bytes and files`() {
        val empty = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        val abc = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertEquals(empty, UpdateManifest.sha256Hex(ByteArray(0)))
        assertEquals(abc, UpdateManifest.sha256Hex("abc".toByteArray(Charsets.UTF_8)))
        val file = Files.createTempFile("plasco-update-sha", ".bin").toFile()
        try {
            // Bigger than the 64 KiB read buffer so the streaming path loops.
            val payload = ByteArray(200_000) { index -> (index % 251).toByte() }
            file.writeBytes(payload)
            assertEquals(UpdateManifest.sha256Hex(payload), UpdateManifest.sha256Hex(file))
            assertFalse(UpdateManifest.sha256Hex(file) == UpdateManifest.sha256Hex(file.readBytes().also { it[0] = (it[0] + 1).toByte() }))
        } finally {
            file.delete()
        }
    }

    @Test
    fun `notes are capped in count and length`() {
        val many = (1..25).joinToString(",", "[", "]") { "\"note-$it\"" }
        val manifest = UpdateManifest.parse(json(notes = many))!!
        assertEquals(20, manifest.notes.size)
        assertEquals("note-1", manifest.notes.first())
        assertEquals("note-20", manifest.notes.last())
        val long = UpdateManifest.parse(json(notes = "[\"" + "x".repeat(600) + "\"]"))!!
        assertEquals(501, long.notes.single().length)
        assertTrue(long.notes.single().endsWith("…"))
    }
}

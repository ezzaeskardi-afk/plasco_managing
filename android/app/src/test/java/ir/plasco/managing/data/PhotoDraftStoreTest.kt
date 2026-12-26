package ir.plasco.managing.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PhotoDraftStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun store() = PhotoDraftStore(File(temp.root, "product-photo-drafts"))

    @Test
    fun `pending photo survives write, is replaced by the newest bytes and cleared on demand`() = runBlocking {
        val store = store()
        assertNull(store.readSync("new"))

        store.write("new", byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), store.readSync("new"))
        store.write("new", byteArrayOf(4, 5))
        assertArrayEquals(byteArrayOf(4, 5), store.readSync("new"))

        store.clear("new")
        assertNull(store.readSync("new"))
    }

    @Test
    fun `active draft replaces stale drafts from abandoned forms`() = runBlocking {
        val store = store()
        store.write("product-a", byteArrayOf(1))
        store.write("product-b", byteArrayOf(2))

        store.write("product-b", byteArrayOf(3))
        store.clearOthers("product-b")

        assertNull(store.readSync("product-a"))
        assertArrayEquals(byteArrayOf(3), store.readSync("product-b"))
        val leftovers = File(temp.root, "product-photo-drafts").listFiles()?.map { it.name }.orEmpty()
        assertTrue(leftovers.none { it.endsWith(".tmp") })
    }

    @Test
    fun `clearAll drops every draft and leftover temp file after restore or reset`() = runBlocking {
        val store = store()
        store.write("new", byteArrayOf(1))
        store.write("product-a", byteArrayOf(2))
        val dir = File(temp.root, "product-photo-drafts")
        dir.resolve("draft-product-b.bin.tmp").writeBytes(byteArrayOf(3))

        store.clearAll()

        assertNull(store.readSync("new"))
        assertNull(store.readSync("product-a"))
        assertTrue(dir.listFiles()?.map { it.name }.orEmpty().isEmpty())
        // No drafts directory at all (fresh install / reset cache) is not an error.
        PhotoDraftStore(File(temp.root, "missing")).clearAll()
    }

    @Test
    fun `unsafe keys stay inside the cache directory`() = runBlocking {
        val store = store()
        store.write("../escape", byteArrayOf(7))

        assertArrayEquals(byteArrayOf(7), store.readSync("../escape"))
        assertFalse(File(temp.root, "escape").exists())
        val dir = File(temp.root, "product-photo-drafts")
        assertTrue(dir.listFiles()?.all { it.parentFile == dir } == true)
    }
}

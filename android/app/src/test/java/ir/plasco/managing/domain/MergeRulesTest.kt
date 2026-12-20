package ir.plasco.managing.domain

import ir.plasco.managing.model.Product
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MergeRulesTest {

    @Test
    fun `newer updatedAt wins and older loses`() {
        val existing = mapOf("id" to "a", "updatedAt" to 10L, "name" to "قدیمی")
        val newer = mapOf("id" to "a", "updatedAt" to 11L, "name" to "تازه")
        val older = mapOf("id" to "a", "updatedAt" to 9L, "name" to "کهنه")
        assertTrue(MergeRules.incomingWins(existing, newer))
        assertFalse(MergeRules.incomingWins(existing, older))
        assertFalse(MergeRules.incomingWins(existing, existing))
    }

    @Test
    fun `equal timestamps use the canonical JSON tie break`() {
        val left = mapOf("id" to "a", "updatedAt" to 10L, "name" to "الف")
        val right = mapOf("id" to "a", "updatedAt" to 10L, "name" to "ب")
        assertTrue(MergeRules.incomingWins(left, right))
        assertFalse(MergeRules.incomingWins(right, left))
    }

    @Test
    fun `canonical JSON sorts keys and has no fake decimals`() {
        val one = linkedMapOf<String, Any?>("b" to 2, "a" to 1L, "n" to null)
        val two = linkedMapOf<String, Any?>("a" to 1L, "n" to null, "b" to 2)
        assertEquals("""{"a":1,"b":2,"n":null}""", MergeRules.canonical(one))
        assertEquals(MergeRules.canonical(one), MergeRules.canonical(two))
        assertEquals("""{"x":1}""", MergeRules.canonical(mapOf("x" to 1.0)))
    }

    @Test
    fun `rows without updatedAt still resolve deterministically`() {
        val a = mapOf("id" to "x", "oldValue" to 1, "newValue" to 2)
        val b = mapOf("id" to "x", "oldValue" to 1, "newValue" to 3)
        assertTrue(MergeRules.incomingWins(a, b))
        assertFalse(MergeRules.incomingWins(b, a))
    }

    @Test
    fun `barcode conflict goes to the smallest product id`() {
        val first = product("b", listOf("111"), updatedAt = 10)
        val second = product("a", listOf("111"), updatedAt = 10)
        val resolution = resolveBarcodeConflicts(listOf(first, second))
        // Only rows that had to change appear; the owner keeps its row and
        // timestamp untouched, exactly like the web's `updates` map.
        assertFalse(resolution.barcodes.containsKey("a"))
        assertEquals(emptyList<String>(), resolution.barcodes["b"])
        assertEquals(11L, resolution.updatedAt["b"])
        assertEquals(1, resolution.conflicts)
    }

    @Test
    fun `a barcode repeated inside one product is deduped and counted`() {
        val resolution = resolveBarcodeConflicts(
            listOf(product("a", listOf("111", "111", "222"), updatedAt = 7)),
        )
        assertEquals(listOf("111", "222"), resolution.barcodes["a"])
        // Intra-row cleanup does not need a timestamp bump; the web leaves it too.
        assertEquals(7L, resolution.updatedAt["a"])
        assertEquals(1, resolution.conflicts)
    }

    @Test
    fun `conflict timestamps use original stamps regardless of barcode order`() {
        // a owns X, b loses X and Y, c loses Y. c must be bumped above b's
        // ORIGINAL 1 (to 3), not b's new 1001. Web follows the same rule.
        val a = product("aaa", listOf("X"), updatedAt = 1_000)
        val b = product("bbb", listOf("X", "Y"), updatedAt = 1)
        val c = product("ccc", listOf("Y"), updatedAt = 2)
        val resolution = resolveBarcodeConflicts(listOf(c, b, a))
        assertEquals(listOf("Y"), resolution.barcodes["bbb"])
        assertEquals(emptyList<String>(), resolution.barcodes["ccc"])
        assertEquals(1_001L, resolution.updatedAt["bbb"])
        assertEquals(3L, resolution.updatedAt["ccc"])
    }

    @Test
    fun `deleted products do not own or lose barcodes`() {
        val deleted = product("a", listOf("111"), deletedAt = 5)
        val live = product("b", listOf("111"))
        val resolution = resolveBarcodeConflicts(listOf(deleted, live))
        assertTrue(resolution.barcodes.isEmpty())
        assertEquals(0, resolution.conflicts)
    }

    private fun product(
        id: String,
        barcodes: List<String>,
        updatedAt: Long = 10,
        deletedAt: Long? = null,
    ) = Product(
        id = id,
        code = "P-$id",
        name = id,
        nameN = id,
        barcodes = barcodes,
        createdAt = 1,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
    )
}

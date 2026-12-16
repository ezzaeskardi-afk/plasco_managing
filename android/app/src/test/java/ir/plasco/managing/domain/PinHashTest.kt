package ir.plasco.managing.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinHashTest {

    @Test
    fun `sha256 matches the web envelope byte for byte`() {
        assertEquals(
            "7eb88c5dbd6e2abd283d0591bf2b424853fd4da254f857121dc937e49a2fd417",
            PinHash.sha256("1234"),
        )
        assertEquals(
            "d67ec998e0853417bda1df2b19947c5d036577011f06ffb84a1bfecaa6cb734d",
            PinHash.sha256(""),
        )
    }

    @Test
    fun `legacy djb2 hash matches the browser fallback`() {
        assertEquals("fallback-d95ebfdf", PinHash.fallback("1234"))
    }

    @Test
    fun `verify accepts both stored shapes and rejects a wrong pin`() {
        assertTrue(PinHash.verify("1234", PinHash.sha256("1234")))
        assertTrue(PinHash.verify("1234", PinHash.fallback("1234")))
        assertFalse(PinHash.verify("1235", PinHash.sha256("1234")))
        assertFalse(PinHash.verify("1234", null))
        assertFalse(PinHash.verify("1234", ""))
    }
}

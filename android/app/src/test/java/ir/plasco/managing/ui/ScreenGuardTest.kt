package ir.plasco.managing.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenGuardTest {

    @Test
    fun `dirty screen blocks exit and discard runs its cleanup once`() {
        val guard = ScreenGuard()
        val owner = Any()
        var cleanups = 0
        guard.bind(
            owner = owner,
            dirty = true,
            busy = false,
            title = "title",
            body = "body",
            confirmLabel = "discard",
            dismissLabel = "keep",
            onDiscard = { cleanups += 1 },
        )
        assertTrue(guard.blocked)
        assertEquals("title", guard.title)
        assertEquals("body", guard.body)
        assertEquals("discard", guard.confirmLabel)
        assertEquals("keep", guard.dismissLabel)

        guard.discard()
        assertFalse(guard.blocked)
        assertEquals(1, cleanups)
        // A second discard after the dialog must not clear newer edits again.
        guard.discard()
        assertEquals(1, cleanups)
    }

    @Test
    fun `dirty false clears the discard hook and busy still blocks`() {
        val guard = ScreenGuard()
        val owner = Any()
        var cleanups = 0
        guard.bind(owner, dirty = true, busy = false, onDiscard = { cleanups += 1 })
        guard.bind(owner, dirty = false, busy = true)
        assertTrue(guard.blocked)
        guard.discard()
        assertEquals(0, cleanups)
        // Busy stays in force after discard; only the finishing screen clears it.
        assertTrue(guard.blocked)
        guard.bind(owner, dirty = false, busy = false)
        assertFalse(guard.blocked)
    }

    @Test
    fun `only the current owner can unbind and replace the hook`() {
        val guard = ScreenGuard()
        val oldScreen = Any()
        val newScreen = Any()
        var oldCleanups = 0
        var newCleanups = 0
        guard.bind(oldScreen, dirty = true, busy = false, onDiscard = { oldCleanups += 1 })
        // The outgoing screen's disposal during the transition must not wipe the
        // newly bound screen's guard.
        guard.bind(newScreen, dirty = true, busy = false, onDiscard = { newCleanups += 1 })
        guard.unbind(oldScreen)
        assertTrue(guard.blocked)
        guard.discard()
        assertEquals(0, oldCleanups)
        assertEquals(1, newCleanups)

        guard.bind(newScreen, dirty = true, busy = true, onDiscard = { newCleanups += 1 })
        guard.unbind(newScreen)
        assertFalse(guard.blocked)
        guard.discard()
        assertEquals(1, newCleanups)
    }
}

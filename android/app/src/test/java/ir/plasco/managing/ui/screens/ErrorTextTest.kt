package ir.plasco.managing.ui.screens

import ir.plasco.managing.data.FileUnreadableException
import ir.plasco.managing.data.StockOverflowException
import ir.plasco.managing.ui.Fa
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class ErrorTextTest {

    @Test
    fun `a full disk maps every import and undo step to the Persian space message`() {
        val full = IOException("write failed: ENOSPC (No space left on device)")
        assertEquals(Fa.backup.noSpace, importErrorText(full, Fa.errors.failed))
        assertEquals(Fa.backup.noSpace, importErrorText(full, Fa.importexport.badFile))
        assertEquals(Fa.backup.noSpace, undoErrorText(full))
        val wrapped = IOException("copy failed", RuntimeException("database or disk is full (code 13 SQLITE_FULL)"))
        assertEquals(Fa.backup.noSpace, importErrorText(wrapped, Fa.errors.failed))
    }

    @Test
    fun `known import failures get their own sentence instead of a raw exception name`() {
        assertEquals(Fa.importexport.badFile, importErrorText(FileUnreadableException(), Fa.importexport.badFile))
        assertEquals(Fa.movements.stockOverflow, importErrorText(StockOverflowException(), Fa.errors.failed))
        assertEquals(
            Fa.errors.codeExhausted,
            importErrorText(IllegalStateException("ProductCodeExhausted"), Fa.errors.failed),
        )
        assertEquals(
            Fa.errors.noProduct,
            importErrorText(IllegalStateException("ProductNotFound"), Fa.errors.failed),
        )
    }

    @Test
    fun `technical SQLite and IO errors use the fallback rather than English system text`() {
        assertEquals(
            Fa.errors.failed,
            importErrorText(RuntimeException("SQLITE_BUSY: database is locked"), Fa.errors.failed),
        )
        assertEquals(Fa.errors.failed, importErrorText(IOException("read failed"), Fa.errors.failed))
        assertEquals(Fa.importexport.badFile, importErrorText(SecurityException("denied"), Fa.importexport.badFile))
        assertEquals("boom", importErrorText(IllegalStateException("boom"), Fa.errors.failed))
        assertEquals(Fa.errors.failed, importErrorText(IllegalStateException(), Fa.errors.failed))
    }

    @Test
    fun `restore space math reserves a safe margin and a second copy for encrypted files`() {
        val margin = 8L * 1024L * 1024L
        assertEquals(1_000L + margin, restoreSpaceNeeded(1_000L, encrypted = false))
        assertEquals(2_000L + margin, restoreSpaceNeeded(1_000L, encrypted = true))
    }
}

package ir.plasco.managing.ui.screens

import ir.plasco.managing.data.BackupInvalidException
import ir.plasco.managing.data.InsufficientStockException
import ir.plasco.managing.data.LocationHasDraftException
import ir.plasco.managing.data.LocationHasStockException
import ir.plasco.managing.data.LocationHasStockTakeException
import ir.plasco.managing.domain.formatNumber
import ir.plasco.managing.ui.Fa
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class MessageForTest {

    @Test
    fun `location removal errors map to their own message`() {
        // LocationHasStockTake contains LocationHasStock as a substring; the
        // check order must not turn an open stock-take into a stock message.
        assertEquals(Fa.more.locationHasStockTake, messageFor(LocationHasStockTakeException()))
        assertEquals(Fa.more.locationHasDraft, messageFor(LocationHasDraftException()))
        assertEquals(
            Fa.more.locationHasStock.replace("{qty}", formatNumber(7L)),
            messageFor(LocationHasStockException(7L)),
        )
    }

    @Test
    fun `insufficient stock includes the available quantity`() {
        val error = InsufficientStockException("p", "loc", available = 3, requested = 5)
        val expected = Fa.movements.insufficient + " " +
            Fa.movements.insufficientHint.replace("{available}", formatNumber(3))
        assertEquals(expected, messageFor(error))
    }

    @Test
    fun `unknown errors keep their message and blank errors get the fallback`() {
        assertEquals("boom", messageFor(IllegalStateException("boom")))
        assertEquals(Fa.errors.failed, messageFor(IllegalStateException()))
    }

    @Test
    fun `backup errors map a full disk to the Persian space message`() {
        assertEquals(
            Fa.backup.noSpace,
            restoreErrorText(IOException("write failed: ENOSPC (No space left on device)")),
        )
        assertEquals(
            Fa.backup.noSpace,
            restoreErrorText(IOException("copy failed", IOException("No space left on device"))),
        )
        assertEquals(Fa.errors.failed, restoreErrorText(IOException("boom")))
        assertEquals(Fa.backup.invalid, restoreErrorText(BackupInvalidException("x")))
        assertEquals(
            Fa.errors.failed,
            restoreErrorText(IllegalStateException("database disk image is malformed (code 11 SQLITE_CORRUPT)")),
        )
        assertEquals(
            Fa.errors.failed,
            restoreErrorText(SecurityException("Permission Denial: opening provider")),
        )
        assertEquals(Fa.backup.fileFailed, restoreErrorText(IllegalStateException(Fa.backup.fileFailed)))
    }
}

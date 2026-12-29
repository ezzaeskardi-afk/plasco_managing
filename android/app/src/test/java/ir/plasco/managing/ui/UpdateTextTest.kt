package ir.plasco.managing.ui

import ir.plasco.managing.data.UpdateFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateTextTest {

    @Test
    fun `update size uses persian digits and one decimal of a megabyte`() {
        assertEquals("۰ کیلوبایت", formatUpdateSize(0))
        assertEquals("۲ کیلوبایت", formatUpdateSize(1536))
        assertEquals("۱ مگابایت", formatUpdateSize(1024L * 1024L))
        assertEquals("۱۱٫۶ مگابایت", formatUpdateSize(12_129_648))
    }

    @Test
    fun `every failure has its own persian message`() {
        val download = UpdateFailure.entries.map { updateFailureMessage(it) }
        val checks = UpdateFailure.entries.map { checkFailureMessage(it) }
        assertTrue(download.all { it.isNotBlank() })
        assertTrue(checks.all { it.isNotBlank() })
        assertEquals(UpdateFailure.entries.size, download.toSet().size)
        assertEquals("نسخهٔ ۲٫۱٫۱۲ را داری؛ نسخهٔ تازه‌تری نیست.", Fa.update.upToDate.replace("{version}", "۲٫۱٫۱۲"))
    }
}

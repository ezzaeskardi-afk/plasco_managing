package ir.plasco.managing.ui.screens

import android.annotation.SuppressLint
import ir.plasco.managing.data.FileUnreadableException
import ir.plasco.managing.data.StockOverflowException
import ir.plasco.managing.ui.Fa
import java.io.File
import java.io.IOException

/**
 * فضای آزاد واقعی یک پوشه (cache). پیشنهاد lint یعنی StorageManager#getAllocatableBytes
 * دستگاه‌محور است و فضای قابل پاک‌شدن را هم حساب می‌کند؛ این‌جا باید بدانیم فایل
 * موقت کنار دیتابیس جا می‌شود یا نه.
 */
@SuppressLint("UsableSpace")
internal fun usableBytes(dir: File): Long = dir.usableSpace

/** فضای امنی که بازیابی برای WAL، JSON و عکس‌ها کنار می‌گذارد. */
internal const val RESTORE_SPACE_MARGIN_BYTES = 8L * 1024L * 1024L

/**
 * فضای آزاد لازمِ cache بعد از کپی فایل انتخاب‌شده: ZIP ساده فقط دیتابیس را
 * بزرگ می‌کند؛ پاکت رمزدار موقع باز کردن یک فایل موقت دوم هم می‌سازد.
 */
internal fun restoreSpaceNeeded(bytes: Long, encrypted: Boolean): Long =
    bytes * (if (encrypted) 2L else 1L) + RESTORE_SPACE_MARGIN_BYTES

/**
 * پر بودن حافظهٔ گوشی/کش؛ اندروید آن را به شکل IOException («ENOSPC»،
 * «No space left on device») یا SQLiteFullException («database or disk is
 * full (code 13 SQLITE_FULL)») می‌دهد، گاهی داخل یک خطای دیگر پیچیده.
 */
internal fun isNoSpaceError(error: Throwable): Boolean {
    var current: Throwable? = error
    var depth = 0
    while (current != null && depth < 4) {
        val message = current.message?.lowercase().orEmpty()
        if (
            message.contains("enospc") ||
            message.contains("no space left") ||
            message.contains("sqlite_full") ||
            message.contains("database or disk is full") ||
            message.contains("disk is full") ||
            message.contains("not enough space")
        ) {
            return true
        }
        current = current.cause
        depth += 1
    }
    return false
}

/** خطای خام SQLite هرگز نباید به دست مشتری برسد. */
internal fun isDatabaseError(error: Throwable): Boolean {
    var current: Throwable? = error
    var depth = 0
    while (current != null && depth < 4) {
        val message = current.message.orEmpty()
        if (message.contains("SQLITE_", ignoreCase = true) || message.startsWith("sqlite:", ignoreCase = true)) {
            return true
        }
        current = current.cause
        depth += 1
    }
    return false
}

/**
 * متن فارسی برای خطای ورود/واگرد/خروجی فایل. حافظهٔ پر همیشه پیام مشترک
 * «حافظه پر شد» را می‌گیرد و خطای فنی SQLite/IO خام نشان داده نمی‌شود.
 */
internal fun importErrorText(error: Throwable, fallback: String): String = when {
    isNoSpaceError(error) -> Fa.backup.noSpace
    error is FileUnreadableException -> Fa.importexport.badFile
    error is StockOverflowException ||
        error.message?.contains("StockOverflow") == true -> Fa.movements.stockOverflow
    error.message?.contains("ProductCodeExhausted") == true -> Fa.errors.codeExhausted
    error.message?.contains("ProductNotFound") == true -> Fa.errors.noProduct
    isDatabaseError(error) -> fallback
    error is IOException || error is SecurityException -> fallback
    else -> error.message?.takeIf { it.isNotBlank() } ?: fallback
}

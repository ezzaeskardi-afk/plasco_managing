package ir.plasco.managing.ui

import ir.plasco.managing.data.UpdateFailure
import ir.plasco.managing.domain.formatNumber
import ir.plasco.managing.domain.toPersianDigits

/** متن فارسی خطاهای دانلود/نصب نسخهٔ تازه. */
internal fun updateFailureMessage(failure: UpdateFailure): String = when (failure) {
    UpdateFailure.Network -> Fa.update.failedNetwork
    UpdateFailure.Server -> Fa.update.failedServer
    UpdateFailure.Manifest -> Fa.update.failedManifest
    UpdateFailure.Checksum -> Fa.update.failedChecksum
    UpdateFailure.Storage -> Fa.update.failedStorage
    UpdateFailure.NoInstaller -> Fa.update.failedNoInstaller
    UpdateFailure.MissingFile -> Fa.update.failedMissingFile
}

/** متن فارسی خطای دکمهٔ «بررسی به‌روزرسانی» (پیام کوتاه پایین صفحه). */
internal fun checkFailureMessage(failure: UpdateFailure): String = when (failure) {
    UpdateFailure.Network -> Fa.update.checkFailedNetwork
    UpdateFailure.Server -> Fa.update.checkFailedServer
    UpdateFailure.Manifest -> Fa.update.checkFailedManifest
    else -> Fa.update.checkFailedOther
}

/** «۱۲٫۱ مگابایت» / «۸۲۴ کیلوبایت» با رقم‌های فارسی و یک رقم اعشار. */
internal fun formatUpdateSize(bytes: Long): String {
    if (bytes <= 0L) return Fa.update.sizeKb.replace("{size}", formatNumber(0))
    if (bytes < 1024L * 1024L) {
        return Fa.update.sizeKb.replace("{size}", formatNumber((bytes + 1023L) / 1024L))
    }
    // همان گردکردنِ (bytes * 10 + 512 KiB) / 1 MiB ولی بدون ضربِ bytes در ۱۰،
    // تا حتی عددهای بزرگ (مثلاً هدر Content-Length خراب) سرریز Long ندهند.
    val unit = 1024L * 1024L
    val tenths = (bytes / unit) * 10L + ((bytes % unit) * 10L + 512L * 1024L) / unit
    val whole = formatNumber(tenths / 10L)
    val fraction = (tenths % 10L).toInt()
    val text = if (fraction == 0) whole else whole + "٫" + toPersianDigits(fraction.toString())
    return Fa.update.sizeMb.replace("{size}", text)
}

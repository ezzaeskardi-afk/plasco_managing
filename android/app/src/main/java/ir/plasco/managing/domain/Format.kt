package ir.plasco.managing.domain

import ir.plasco.managing.ui.Fa

/**
 * نمایش اعداد — ذخیره‌سازی همیشه عدد صحیح خام است (AGENTS.md بخش ۶).
 * جداکنندهٔ هزارگان فارسی «٬» و رقم‌ها فارسی‌اند.
 */
private const val THOUSANDS_SEPARATOR = '\u066C' // ٬
private const val DECIMAL_SEPARATOR = '\u066B' // ٫

/** نام خالی مجاز است (AGENTS.md بخش ۲۵)؛ فهرست‌ها جای خالی را «بدون نام» نشان می‌دهند. */
fun displayProductName(name: String): String = name.trim().ifEmpty { Fa.products.unnamed }

fun formatNumber(value: Long): String {
    val negative = value < 0
    // Long.MIN_VALUE cannot be negated in Long; drop the sign character instead.
    val text = value.toString()
    val digits = if (negative) text.substring(1) else text
    val out = StringBuilder(digits.length + digits.length / 3 + 1)
    if (negative) out.append('-')
    digits.forEachIndexed { index, ch ->
        if (index > 0 && (digits.length - index) % 3 == 0) out.append(THOUSANDS_SEPARATOR)
        out.append(ch)
    }
    return toPersianDigits(out.toString())
}

fun formatNumber(value: Int): String = formatNumber(value.toLong())

fun formatQty(value: Int): String = formatNumber(value)

/** پول در واحد دلخواه کاربر (پیش‌فرض تومان). پول Long است؛ نوع Int فقط راحتیِ فراخوانی است. */
fun formatMoney(value: Long, currencyLabel: String = Fa.common.currency): String {
    val text = formatNumber(value)
    return if (currencyLabel.isBlank()) text else "$text $currencyLabel"
}

fun formatMoney(value: Int, currencyLabel: String = Fa.common.currency): String = formatMoney(value.toLong(), currencyLabel)

private val COMPACT_UNITS: List<Pair<Long, String>> = listOf(
    1_000_000_000L to "میلیارد",
    1_000_000L to "میلیون",
    1_000L to "هزار",
)

/**
 * عدد جمع‌وجور فارسی: ۱۲٫۴ هزار / ۳ میلیون / ۱٫۱ میلیارد.
 * یک رقم اعشار، صفر انتهایی حذف می‌شود. زیر هزار عدد ساده برمی‌گردد.
 */
fun compactParts(value: Long): Pair<String, String> {
    val sign = if (value < 0) "-" else ""
    // Take the magnitude from the decimal text so Long.MIN_VALUE does not overflow.
    val magnitude = if (value < 0) value.toString().substring(1) else value.toString()
    val abs = magnitude.toDouble()
    for ((scale, label) in COMPACT_UNITS) {
        if (abs >= scale) {
            val rounded = Math.round(abs / scale * 10) / 10.0
            // مثل نسخهٔ وب: ۹۹۹٫۹ هزار که به «۱۰۰۰ هزار» گِرد شود، یک پله بالاتر می‌رود.
            if (rounded >= 1000 && scale < 1_000_000_000L) {
                val next = COMPACT_UNITS.firstOrNull { it.first == scale * 1000 }
                if (next != null) {
                    val promoted = Math.round(abs / next.first * 10) / 10.0
                    return sign + decimalText(promoted) to next.second
                }
            }
            return sign + decimalText(rounded) to label
        }
    }
    return sign + toPersianDigits(magnitude) to ""
}

fun formatCompact(value: Long, withSuffix: Boolean = true): String {
    val (text, suffix) = compactParts(value)
    return if (!withSuffix || suffix.isEmpty()) text else "$text $suffix"
}

fun formatCompact(value: Int): String = formatCompact(value.toLong())

/** ۱۲٫۵ → «۱۲٫۵» و ۱۲٫۰ → «۱۲» */
private fun decimalText(value: Double): String {
    val rounded = Math.round(value * 10) / 10.0
    // PlainString keeps very large Long magnitudes out of scientific notation.
    val text = java.math.BigDecimal.valueOf(rounded).stripTrailingZeros().toPlainString()
    return toPersianDigits(text.replace('.', DECIMAL_SEPARATOR))
}

/** کد کالا: شمارهٔ صفر-پرشده با رقم لاتین (P-00001). */
fun padStartOrPlain(value: Int, width: Int): String = value.toString().padStart(width, '0')

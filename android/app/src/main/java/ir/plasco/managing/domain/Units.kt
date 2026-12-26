package ir.plasco.managing.domain

/** بسته و عدد — ذخیره‌سازی همیشه «عدد» است (AGENTS.md بخش ۶). */
data class PacksAndPieces(val packs: Int, val pieces: Int)

/** سقف تعداد در کل برنامه (هم‌تراز با `clampInt` نسخهٔ وب). */
const val MAX_QTY = 9_999_999

/** packs × packSize + pieces؛ مثل وب با سقف MAX_QTY و بدون سرریز Int. */
fun piecesFrom(packs: Int, pieces: Int, packSize: Int): Int {
    val size = if (packSize >= 1) packSize else 1
    return (packs.toLong() * size.toLong() + pieces.toLong())
        .coerceIn(Int.MIN_VALUE.toLong(), MAX_QTY.toLong())
        .toInt()
}

/** کارتن × تعداد در کارتن + عدد. هر سه ورودی منفی به صفر بسته می‌شوند. */
fun cartonPieces(cartons: Int, perCarton: Int, pieces: Int): Int {
    val c = if (cartons > 0) cartons else 0
    val s = if (perCarton > 0) perCarton else 0
    val p = if (pieces > 0) pieces else 0
    // Int×Int می‌تواند سرریز شود و تعداد را منفی نشان دهد؛ با Long حساب و
    // به سقف کسب‌وکار بسته می‌شود.
    return (c.toLong() * s + p).coerceAtMost(MAX_QTY.toLong()).toInt()
}

/** اینکه فیلد موجودی اولیه برای مکان انتخاب‌شده چه چیزی می‌پرسد. */
enum class OpeningPlace { Shop, Warehouse, Other }

/**
 * مغازه و انبار با شناسه یا نام شناخته می‌شوند تا دادهٔ بازیابی‌شده هم درست
 * رفتار کند؛ مغازه «کارتن + قفسه» می‌پرسد، انبار فقط «کارتن» و بقیهٔ مکان‌ها
 * فقط «عدد».
 */
fun openingPlaceOf(id: String, name: String): OpeningPlace = when {
    id == "loc-shop" || normalizeFa(name) == "مغازه" -> OpeningPlace.Shop
    id == "loc-warehouse" || normalizeFa(name) == "انبار" -> OpeningPlace.Warehouse
    else -> OpeningPlace.Other
}

/** تعداد کل موجودی اولیه بر اساس مکان انتخاب‌شده. */
fun openingPiecesFor(place: OpeningPlace, cartons: Int, pieces: Int, packSize: Int): Int = when (place) {
    OpeningPlace.Warehouse -> cartonPieces(cartons, packSize, 0)
    OpeningPlace.Shop -> cartonPieces(cartons, packSize, pieces)
    OpeningPlace.Other -> cartonPieces(0, packSize, pieces)
}

/** آیا در این مکان ورودی «کارتن» فعال است؟ انبار همیشه؛ مغازه فقط با کلید کارتن. */
fun entryUsesCartons(place: OpeningPlace, shopHasCartons: Boolean): Boolean =
    place == OpeningPlace.Warehouse || (place == OpeningPlace.Shop && shopHasCartons)

/**
 * تعداد کل ورودی فرم حرکت بر اساس مکان مبدأ: انبار کارتن × تعداد در کارتن،
 * مغازه «قفسه» و فقط با کلید کارتن «کارتن × تعداد در کارتن + قفسه»، بقیه فقط عدد.
 */
fun movementEntryPieces(
    place: OpeningPlace,
    shopHasCartons: Boolean,
    cartons: Int,
    pieces: Int,
    perCarton: Int,
): Int = openingPiecesFor(
    place,
    if (entryUsesCartons(place, shopHasCartons)) cartons else 0,
    pieces,
    perCarton,
)

/**
 * استپرهای ± روی ورودی حرکت. در انبار واحد ورود «کارتن» است و فیلد عدد ندارد،
 * پس خود کارتن جلو/عقب می‌رود؛ در بقیهٔ مکان‌ها تعداد کل عوض می‌شود و اگر
 * کارتن فعال و «تعداد در کارتن» معتبر باشد به کارتن + عدد باز می‌شکند.
 * نتیجه: packs = کارتن (صفر برای پاک‌کردن فیلد) و pieces = عدد.
 */
fun bumpMovementEntry(
    place: OpeningPlace,
    shopHasCartons: Boolean,
    cartons: Int,
    pieces: Int,
    perCarton: Int,
    delta: Int,
): PacksAndPieces {
    if (place == OpeningPlace.Warehouse) {
        val next = (cartons.toLong() + delta.toLong()).coerceIn(0L, MAX_QTY.toLong()).toInt()
        return PacksAndPieces(next, 0)
    }
    val cartonsActive = entryUsesCartons(place, shopHasCartons)
    val total = movementEntryPieces(place, shopHasCartons, cartons, pieces, perCarton)
    val next = (total.toLong() + delta.toLong()).coerceIn(0L, MAX_QTY.toLong()).toInt()
    if (cartonsActive && perCarton >= 2) {
        val count = next / perCarton
        return PacksAndPieces(count, next - count * perCarton)
    }
    // کارتن غیرفعال است؛ صفر یعنی صفحه نباید فیلد کارتن را نشان/تغییر دهد.
    return PacksAndPieces(0, next)
}

/** یک تعداد کل را به بسته + عدد می‌شکند. packSize = ۱ فقط عدد می‌دهد. */
fun splitPieces(total: Int, packSize: Int): PacksAndPieces {
    val size = if (packSize >= 1) packSize else 1
    if (size <= 1) return PacksAndPieces(0, total)
    // Work in Long so negating Int.MIN_VALUE does not overflow back to itself.
    val value = total.toLong()
    val sign = if (value < 0) -1 else 1
    val abs = if (value < 0) -value else value
    val packSizeLong = size.toLong()
    return PacksAndPieces(
        (sign * (abs / packSizeLong)).toInt(),
        (sign * (abs % packSizeLong)).toInt(),
    )
}

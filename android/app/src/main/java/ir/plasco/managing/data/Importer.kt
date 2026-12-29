package ir.plasco.managing.data

import ir.plasco.managing.domain.MAX_QTY
import ir.plasco.managing.domain.barcodeKeys
import ir.plasco.managing.domain.normalizeFa
import ir.plasco.managing.domain.parseIntegerInput
import ir.plasco.managing.model.Brand
import ir.plasco.managing.model.ID
import ir.plasco.managing.model.Location
import ir.plasco.managing.model.Product

/**
 * قواعد واردکردن اکسل — مو‌به‌مو همان `src/features/importexport/importer.ts` نسخهٔ وب.
 * این فایل خالص است (بدون Android/SQLite) تا با تست واحد کامل آزموده شود.
 */
object ImportFields {
    const val NAME = "name"
    const val BRAND = "brand"
    const val CODE = "code"
    const val BARCODE = "barcode"
    const val BUY = "buy"
    const val RETAIL = "retail"
    const val WHOLESALE = "wholesale"
    const val PACK_SIZE = "packSize"
    const val PACK_LABEL = "packLabel"
    const val QUANTITY = "quantity"
    const val LOCATION = "location"

    val ALL = listOf(NAME, BRAND, CODE, BARCODE, BUY, RETAIL, WHOLESALE, PACK_SIZE, PACK_LABEL, QUANTITY, LOCATION)

    val LABELS: Map<String, String> = mapOf(
        NAME to "نام کالا",
        BRAND to "برند",
        CODE to "کد",
        BARCODE to "بارکد",
        BUY to "قیمت خرید از کارخانه",
        RETAIL to "قیمت فروش به مشتری",
        WHOLESALE to "قیمت فروش عمده",
        PACK_SIZE to "تعداد در کارتن",
        PACK_LABEL to "واحد بسته",
        QUANTITY to "موجودی",
        LOCATION to "مکان",
    )

    /** برچسب کوتاه فیلد برای فرم نگاشت ستون‌ها. */
    val SHORT_LABELS: Map<String, String> = LABELS.toMutableMap().apply {
        put(NAME, "نام کالا")
        put(BUY, "قیمت خرید")
        put(RETAIL, "قیمت فروش مشتری")
        put(WHOLESALE, "قیمت فروش عمده")
        put(PACK_SIZE, "تعداد در کارتن")
        put(PACK_LABEL, "واحد بسته")
    }
}

enum class ImportMode(val wire: String) {
    Full("full"),
    Prices("prices");

    companion object {
        fun fromWire(wire: String?): ImportMode = entries.firstOrNull { it.wire == wire } ?: Full
    }
}

private val GUESSES: Map<String, List<String>> = mapOf(
    ImportFields.NAME to listOf("name", "نام", "کالا", "شرح"),
    ImportFields.BRAND to listOf("brand", "برند", "شرکت"),
    ImportFields.CODE to listOf("code", "کد"),
    ImportFields.BARCODE to listOf("barcode", "بارکد"),
    ImportFields.BUY to listOf("buy", "خرید", "کارخانه"),
    ImportFields.RETAIL to listOf("retail", "خرده", "مشتری", "فروش"),
    ImportFields.WHOLESALE to listOf("wholesale", "عمده"),
    ImportFields.PACK_SIZE to listOf("pack", "بسته", "کارتن"),
    ImportFields.PACK_LABEL to listOf("packlabel", "واحد"),
    ImportFields.QUANTITY to listOf("quantity", "qty", "موجودی", "تعداد"),
    ImportFields.LOCATION to listOf("location", "مکان", "انبار"),
)

/** ترتیب اهمیت: فیلدهای خاص‌تر اول سرصفحه را برمی‌دارند (Barcode قبل از Code، عمده قبل از فروش). */
private val GUESS_PRIORITY = listOf(
    ImportFields.BARCODE,
    ImportFields.CODE,
    ImportFields.BUY,
    ImportFields.WHOLESALE,
    ImportFields.RETAIL,
    ImportFields.PACK_SIZE,
    ImportFields.PACK_LABEL,
    ImportFields.QUANTITY,
    ImportFields.LOCATION,
    ImportFields.BRAND,
    ImportFields.NAME,
)

fun guessImportMap(headers: List<String>): Map<String, String> {
    val map = LinkedHashMap<String, String>()
    val claimed = HashSet<String>()
    for (field in GUESS_PRIORITY) {
        val keys = GUESSES.getValue(field).map { normalizeFa(it) }
        // بهترین سرصفحه برنده است، نه اولین: در خروجی خود برنامه «حداقل موجودی» قبل
        // از «موجودی کل» است (هر دو «موجودی» دارند) و «ارزش خرید» هم «خرید» دارد.
        // اول تعداد کلیدواژه‌های پیداشده بیشتر، بعد متن اضافه کمتر، بعد ترتیب فایل.
        var best: String? = null
        var bestHits = 0
        var bestExcess = Int.MAX_VALUE
        for (header in headers) {
            if (header in claimed) continue
            val normalized = normalizeFa(header)
            val matched = keys.filter { normalized.contains(it) }
            if (matched.isEmpty()) continue
            val excess = normalized.length - matched.maxOf { it.length }
            if (matched.size > bestHits || (matched.size == bestHits && excess < bestExcess)) {
                bestHits = matched.size
                bestExcess = excess
                best = header
            }
        }
        if (best != null) {
            map[field] = best
            claimed += best
        }
    }
    return map
}

/** امضای مستقل از ترتیبِ سرصفحه‌ها برای یادآوری نگاشت. */
fun importSignature(headers: List<String>): String =
    headers.map { normalizeFa(it) }.filter { it.isNotEmpty() }.sorted().joinToString("\u0000")

/** نگاشت ذخیره‌شده را به املاهای همین فایل می‌چسباند؛ ستون ناپدیدشده حذف می‌شود. */
fun reconcileColumnMap(saved: Map<String, String>, headers: List<String>): Map<String, String> {
    val byNormalized = headers.associateBy { normalizeFa(it) }
    val next = LinkedHashMap<String, String>()
    for (field in ImportFields.ALL) {
        val savedHeader = saved[field] ?: continue
        val current = byNormalized[normalizeFa(savedHeader)]
        if (current != null) next[field] = current
    }
    return next
}

data class ImportContext(
    val products: List<Product>,
    val brands: List<Brand>,
    val locations: List<Location>,
    val defaultLocationId: ID? = null,
)

enum class RowAction { New, Update, Missing, Error }

/**
 * فقط فیلدهایی که فایل واقعاً دارد در `present` می‌آیند تا به‌روزرسانی هیچ
 * داده‌ای را که ستونش در فایل نیست پاک نکند.
 */
data class ImportDraft(
    val present: Set<String> = emptySet(),
    val name: String = "",
    val brandId: ID? = null,
    val code: String = "",
    val barcodes: List<String> = emptyList(),
    val packLabel: String = "",
    val packSize: Int? = null,
    val buyPrice: Int? = null,
    val retailPrice: Int? = null,
    val wholesalePrice: Int? = null,
) {
    fun has(field: String): Boolean = field in present
}

data class PreparedRow(
    val rowNumber: Int,
    val action: RowAction,
    val reason: String? = null,
    val name: String? = null,
    val productId: ID? = null,
    val draft: ImportDraft? = null,
    val newBrandName: String? = null,
    val quantity: Int? = null,
    val locationId: ID? = null,
    val quantitySkipped: Boolean = false,
)

fun readCell(row: Map<String, String>, column: String?): String {
    if (column == null) return ""
    return (row[column] ?: "").trim()
}

private data class OptionalAmount(val value: Int? = null, val error: String? = null)

/** خانهٔ خالی یعنی «این ستون در فایل نیست»؛ هر چیز دیگر باید عدد صحیح نامنفی باشد. */
private fun parseOptionalAmount(raw: String, label: String): OptionalAmount {
    if (raw.isEmpty()) return OptionalAmount()
    val value = parseIntegerInput(raw) ?: return OptionalAmount(error = "$label عدد نیست.")
    if (value < 0) return OptionalAmount(error = "$label نمی‌تواند منفی باشد.")
    return OptionalAmount(value = value)
}

/**
 * ایندکس جست‌وجوی کالا برای تطبیق ردیف‌های ورودی. جست‌وجوی خطی برای هر ردیف روی
 * ۵٬۰۰۰ کالا یعنی ۲۵ میلیون مقایسه و ساخت مکرر کلیدهای بارکد؛ روی امولیتور همین
 * باعث شد ورود خروجی خود برنامه چند دقیقه CPU بسوزاند و UI قفل شود. قاعدهٔ اولویت
 * همان قبلی است: بارکد > کد > نام یکسان‌شده + برند؛ در برخورد، اولین کالای لیست برنده است.
 */
private class ProductMatchIndex(products: List<Product>) {
    private val products = products
    private val barcodeKeyToIndex = HashMap<String, Int>()
    private val codeToIndex = HashMap<String, Int>()
    private val nameBrandToIndex = HashMap<String, Int>()

    init {
        products.forEachIndexed { index, product ->
            for (value in product.barcodes) {
                for (key in barcodeKeys(value)) {
                    if (key !in barcodeKeyToIndex) barcodeKeyToIndex[key] = index
                }
            }
            if (product.code.isNotEmpty() && product.code !in codeToIndex) codeToIndex[product.code] = index
            val nameKey = nameBrandKey(product.nameN, product.brandId)
            if (nameKey !in nameBrandToIndex) nameBrandToIndex[nameKey] = index
        }
    }

    fun match(barcode: String, code: String, nameN: String, brandId: ID?): Product? {
        if (barcode.isNotEmpty()) {
            var best = -1
            for (key in barcodeKeys(barcode)) {
                val index = barcodeKeyToIndex[key] ?: continue
                if (best < 0 || index < best) best = index
            }
            if (best >= 0) return products[best]
        }
        if (code.isNotEmpty()) {
            codeToIndex[code.trim()]?.let { return products[it] }
        }
        if (nameN.isNotEmpty()) {
            nameBrandToIndex[nameBrandKey(nameN, brandId)]?.let { return products[it] }
        }
        return null
    }

    private fun nameBrandKey(nameN: String, brandId: ID?): String =
        nameN + "\u0000" + (brandId ?: "\u0001")
}

/** ترتیب پیدا کردن کالا: بارکد > کد > نام یکسان‌شده + برند. */
fun matchImportProduct(
    context: ImportContext,
    barcode: String,
    code: String,
    nameN: String,
    brandId: ID?,
): Product? = ProductMatchIndex(context.products).match(barcode, code, nameN, brandId)

private val BARCODE_SPLIT = Regex("""[\s,،;]+""")
private val BARCODE_CELL_SPLIT = Regex("""[\s,،]+""")

/** کلید یکتاسازی بارکد: یک بارکد در هر شکل و با هر جداکننده‌ای یک ردیف است. */
internal fun barcodeDedupeKey(raw: String): String {
    val keys = sortedSetOf<String>()
    for (token in raw.split(BARCODE_SPLIT).filter { it.isNotEmpty() }) {
        keys += barcodeKeys(token)
    }
    return keys.joinToString("\u0000")
}

/** اجرای خشک: برای هر ردیف تصمیم می‌گیرد چه می‌شود، بدون نوشتن چیزی. */
fun prepareImportRows(
    rows: List<Map<String, String>>,
    map: Map<String, String>,
    context: ImportContext,
    mode: ImportMode = ImportMode.Full,
): List<PreparedRow> {
    val brandByName = HashMap<String, ID>()
    for (brand in context.brands) brandByName[brand.nameN] = brand.id
    val locationByName = HashMap<String, ID>()
    for (location in context.locations) locationByName[normalizeFa(location.name)] = location.id
    val productIndex = ProductMatchIndex(context.products)
    val seen = HashSet<String>()

    return rows.mapIndexed { index, row ->
        val rowNumber = index + 2 // سرصفحه ردیف اول است
        val name = readCell(row, map[ImportFields.NAME])
        val barcode = readCell(row, map[ImportFields.BARCODE])
        val code = readCell(row, map[ImportFields.CODE])
        val identified = if (mode == ImportMode.Prices) {
            name.isNotEmpty() || barcode.isNotEmpty() || code.isNotEmpty()
        } else {
            name.isNotEmpty()
        }
        if (!identified) {
            return@mapIndexed PreparedRow(
                rowNumber = rowNumber,
                action = RowAction.Error,
                reason = if (mode == ImportMode.Prices) "این ردیف نه کد دارد نه نام." else "نام کالا خالی است.",
            )
        }

        val buy = parseOptionalAmount(readCell(row, map[ImportFields.BUY]), ImportFields.LABELS.getValue(ImportFields.BUY))
        val retail = parseOptionalAmount(readCell(row, map[ImportFields.RETAIL]), ImportFields.LABELS.getValue(ImportFields.RETAIL))
        val wholesale = parseOptionalAmount(
            readCell(row, map[ImportFields.WHOLESALE]),
            ImportFields.LABELS.getValue(ImportFields.WHOLESALE),
        )
        val amountError = buy.error ?: retail.error ?: wholesale.error
        if (amountError != null) return@mapIndexed PreparedRow(rowNumber, RowAction.Error, reason = amountError)

        val brandName = readCell(row, map[ImportFields.BRAND])
        val brandN = if (brandName.isNotEmpty()) normalizeFa(brandName) else ""
        val brandId = if (brandN.isNotEmpty()) brandByName[brandN] else null
        val nameN = if (name.isNotEmpty()) normalizeFa(name) else ""

        val existing = productIndex.match(barcode, code, nameN, brandId)

        var quantity: Int? = null
        if (mode == ImportMode.Full) {
            val quantityRaw = readCell(row, map[ImportFields.QUANTITY])
            if (quantityRaw.isNotEmpty()) {
                val parsed = parseOptionalAmount(quantityRaw, ImportFields.LABELS.getValue(ImportFields.QUANTITY))
                if (parsed.error != null) return@mapIndexed PreparedRow(rowNumber, RowAction.Error, reason = parsed.error)
                if (parsed.value != null && parsed.value > MAX_QTY) {
                    return@mapIndexed PreparedRow(
                        rowNumber,
                        RowAction.Error,
                        reason = "موجودی بیشتر از ۹٬۹۹۹٬۹۹۹ عدد نمی‌شود.",
                    )
                }
                quantity = parsed.value
            }
        }

        val barcodeKey = if (barcode.isNotEmpty()) barcodeDedupeKey(barcode) else ""
        val dedupeKey = barcodeKey.ifEmpty { code }.ifEmpty { "$nameN\u0000${brandId ?: ""}" }
        if (dedupeKey in seen) {
            return@mapIndexed PreparedRow(rowNumber, RowAction.Error, reason = "این ردیف تکراری است.")
        }
        seen += dedupeKey

        if (mode == ImportMode.Prices) {
            if (existing == null) {
                return@mapIndexed PreparedRow(
                    rowNumber = rowNumber,
                    action = RowAction.Missing,
                    name = name.ifEmpty { null },
                    reason = "در لیست کالاهای مغازه پیدا نشد.",
                )
            }
            if (buy.value == null && retail.value == null && wholesale.value == null) {
                return@mapIndexed PreparedRow(rowNumber, RowAction.Error, reason = "این ردیف قیمتی ندارد.")
            }
            val present = linkedSetOf<String>()
            if (buy.value != null) present += ImportFields.BUY
            if (retail.value != null) present += ImportFields.RETAIL
            if (wholesale.value != null) present += ImportFields.WHOLESALE
            return@mapIndexed PreparedRow(
                rowNumber = rowNumber,
                action = RowAction.Update,
                name = name.ifEmpty { existing.name },
                productId = existing.id,
                draft = ImportDraft(
                    present = present,
                    buyPrice = buy.value,
                    retailPrice = retail.value,
                    wholesalePrice = wholesale.value,
                ),
            )
        }

        val present = linkedSetOf(ImportFields.NAME)
        if (brandId != null) present += ImportFields.BRAND
        if (code.isNotEmpty()) present += ImportFields.CODE
        val barcodes = if (barcode.isNotEmpty()) barcode.split(BARCODE_CELL_SPLIT).filter { it.isNotEmpty() } else emptyList()
        if (barcode.isNotEmpty()) present += ImportFields.BARCODE
        val packLabel = readCell(row, map[ImportFields.PACK_LABEL])
        if (packLabel.isNotEmpty()) present += ImportFields.PACK_LABEL
        val packSize = parseIntegerInput(readCell(row, map[ImportFields.PACK_SIZE]))
        if (packSize != null) present += ImportFields.PACK_SIZE
        if (buy.value != null) present += ImportFields.BUY
        if (retail.value != null) present += ImportFields.RETAIL
        if (wholesale.value != null) present += ImportFields.WHOLESALE

        val locationName = readCell(row, map[ImportFields.LOCATION])
        val locationId = if (locationName.isNotEmpty()) {
            locationByName[normalizeFa(locationName)]
        } else {
            context.defaultLocationId
        }

        PreparedRow(
            rowNumber = rowNumber,
            action = if (existing != null) RowAction.Update else RowAction.New,
            name = name,
            productId = existing?.id,
            draft = ImportDraft(
                present = present,
                name = name,
                brandId = brandId,
                code = code,
                barcodes = barcodes,
                packLabel = packLabel,
                packSize = packSize?.let { maxOf(1, it) },
                buyPrice = buy.value,
                retailPrice = retail.value,
                wholesalePrice = wholesale.value,
            ),
            newBrandName = if (brandId == null && brandName.isNotEmpty()) brandName else null,
            quantity = quantity,
            locationId = locationId,
            quantitySkipped = quantity != null && locationId == null,
        )
    }
}

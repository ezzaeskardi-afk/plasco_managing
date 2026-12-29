package ir.plasco.managing.data

import android.database.sqlite.SQLiteDatabase
import ir.plasco.managing.domain.formatJalali
import ir.plasco.managing.domain.persianCollator
import ir.plasco.managing.model.ID
import ir.plasco.managing.model.Product
import ir.plasco.managing.model.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class ExportKind(val extension: String, val mime: String) {
    Xlsx("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    Csv("csv", "text/csv");

    companion object {
        fun fromExtension(name: String?): ExportKind? = when {
            name == null -> null
            name.endsWith(".csv", ignoreCase = true) -> Csv
            else -> Xlsx
        }
    }
}

data class ExportPayload(val bytes: ByteArray, val fileName: String, val mime: String)

/**
 * خروجی اکسل/CSV کالاها — مو‌به‌مو ستون‌ها، ترتیب، برگه‌ها و قاعدهٔ قفل قیمت
 * نسخهٔ وب (`DataPage.tsx` exportData). با قفل قیمت روشن، دو ستون قیمت خرید و
 * ارزش خرید کلاً (با سرصفحه‌شان) نمی‌آیند تا فایل دست کارمند نیفتد.
 */
class ExportRepo(private val helper: PlascoDb) {

    suspend fun build(kind: ExportKind, costVisible: Boolean): ExportPayload = withContext(Dispatchers.IO) {
        val db = helper.readableDatabase
        val settings = readSettings(db)
        val brands = HashMap<ID, String>()
        db.rawQuery("SELECT id, name FROM brands", null).use { c ->
            while (c.moveToNext()) brands[c.getString(0)] = c.getString(1)
        }
        val categories = HashMap<ID, String>()
        db.rawQuery("SELECT id, name FROM categories", null).use { c ->
            while (c.moveToNext()) categories[c.getString(0)] = c.getString(1)
        }
        val locations = LinkedHashMap<ID, Pair<String, Int>>()
        db.rawQuery("SELECT id, name, sort FROM locations", null).use { c ->
            while (c.moveToNext()) locations[c.getString(0)] = c.getString(1) to c.getInt(2)
        }
        val levels = ArrayList<Triple<ID, ID, Pair<Int, String?>>>()
        db.rawQuery("SELECT productId, locationId, qty, bin FROM stockLevels", null).use { c ->
            while (c.moveToNext()) {
                levels += Triple(c.getString(0), c.getString(1), c.getInt(2) to (if (c.isNull(3)) null else c.getString(3)))
            }
        }
        val totals = HashMap<ID, Int>()
        for ((productId, _, qtyAndBin) in levels) {
            totals[productId] = (totals[productId] ?: 0) + qtyAndBin.first
        }
        val live = readProducts(db, deleted = false)
        val deleted = readProducts(db, deleted = true)
        val cursor = persianCollator()
        fun byNameN(a: Product, b: Product): Int = cursor.compare(a.nameN, b.nameN)
        val liveSorted = live.sortedWith(::byNameN)
        val deletedSorted = deleted.sortedWith(::byNameN)

        val columns = FaExportColumns
        val productHeader = buildList {
            add(columns.code)
            add(columns.name)
            add(columns.variant)
            add(columns.brand)
            add(columns.category)
            add(columns.barcodes)
            add(columns.packSize)
            if (costVisible) add(columns.buyPrice)
            add(columns.retailPrice)
            add(columns.wholesalePrice)
            add(columns.minStock)
            add(columns.totalQty)
            if (costVisible) add(columns.stockValue)
        }
        val productRows: List<List<Any>> = liveSorted.map { product ->
            val total = totals[product.id] ?: 0
            buildList {
                add(product.code)
                add(product.name)
                add(product.variant ?: "")
                add(product.brandId?.let { brands[it] } ?: "")
                add(product.categoryId?.let { categories[it] } ?: "")
                add(product.barcodes.joinToString(" "))
                add(product.packSize)
                if (costVisible) add(product.buyPrice)
                add(product.retailPrice)
                add(product.wholesalePrice ?: "")
                add(product.minStock ?: "")
                add(total)
                if (costVisible) add(total.toLong() * product.buyPrice.toLong())
            }
        }

        val productById = HashMap<ID, Product>()
        for (product in liveSorted) productById[product.id] = product
        for (product in deletedSorted) productById[product.id] = product

        val levelHeader = listOf(
            columns.levelCode,
            columns.levelName,
            columns.location,
            columns.bin,
            columns.qty,
        )
        val levelData = levels
            .filter { it.third.first != 0 }
            .map { (productId, locationId, qtyBin) ->
                LevelRow(
                    code = productById[productId]?.code ?: "",
                    name = productById[productId]?.name ?: "",
                    location = locations[locationId]?.first ?: "",
                    locationSort = locations[locationId]?.second ?: Int.MAX_VALUE,
                    bin = qtyBin.second ?: "",
                    qty = qtyBin.first,
                )
            }
            .sortedWith(
                Comparator { a, b ->
                    val byCode = compareNatural(a.code, b.code)
                    if (byCode != 0) return@Comparator byCode
                    val byLocation = a.locationSort.compareTo(b.locationSort)
                    if (byLocation != 0) return@Comparator byLocation
                    cursor.compare(a.bin, b.bin)
                },
            )
        val levelRows: List<List<Any>> = levelData.map { listOf(it.code, it.name, it.location, it.bin, it.qty) }

        val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())
        val fileName = "plasco-products-$stamp.${kind.extension}"
        val bytes = if (kind == ExportKind.Xlsx) {
            val now = System.currentTimeMillis()
            val shop = settings.shopName.trim().ifEmpty { "پلاسکو منیجینگ" }
            val date = formatJalali(now)
            val sheetTitle = { name: String -> "$name — $shop — $date" }
            buildXlsxBytes(
                listOf(
                    SheetSpec(
                        name = "کالاها",
                        title = sheetTitle("کالاها"),
                        header = productHeader,
                        rows = productRows,
                    ),
                    SheetSpec(
                        name = "موجودی",
                        title = sheetTitle("موجودی"),
                        header = levelHeader,
                        rows = levelRows,
                    ),
                ),
            )
        } else {
            buildCsv(productHeader, productRows)
        }
        ExportPayload(bytes, fileName, kind.mime)
    }

    private class LevelRow(
        val code: String,
        val name: String,
        val location: String,
        val locationSort: Int,
        val bin: String,
        val qty: Int,
    )

    private fun readSettings(db: SQLiteDatabase): Settings =
        db.rawQuery("SELECT * FROM settings WHERE id = 1", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.toSettings() else Settings()
        }

    private fun readProducts(db: SQLiteDatabase, deleted: Boolean): List<Product> {
        val where = if (deleted) "deletedAt IS NOT NULL" else "deletedAt IS NULL"
        return db.rawQuery("SELECT * FROM products WHERE $where", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.toProduct()) }
        }
    }
}

/** سرستون‌های خروجی؛ همان واژه‌های `fa.importexport.exportColumns` نسخهٔ وب. */
internal object FaExportColumns {
    const val code = "کد"
    const val name = "نام"
    const val variant = "نسخه"
    const val brand = "برند"
    const val category = "دسته"
    const val barcodes = "بارکد"
    const val packSize = "تعداد در کارتن"
    const val buyPrice = "قیمت خرید از کارخانه"
    const val retailPrice = "قیمت فروش به مشتری"
    const val wholesalePrice = "قیمت فروش عمده"
    const val minStock = "حداقل موجودی"
    const val totalQty = "موجودی کل"
    const val stockValue = "ارزش خرید"
    const val levelCode = "کد کالا"
    const val levelName = "نام کالا"
    const val location = "مکان"
    const val bin = "قفسه"
    const val qty = "موجودی"
}

/**
 * مقایسهٔ «عددی» کدها مثل `localeCompare('en', { numeric: true })` وب:
 * P-2 قبل از P-10 می‌آید. قطعه‌های رقمی به‌صورت عدد (بدون سرصفر) و بقیه
 * نویسه‌به‌نویسه مقایسه می‌شوند.
 */
internal fun compareNatural(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val ca = a[i]
        val cb = b[j]
        val da = ca in '0'..'9'
        val db = cb in '0'..'9'
        if (da && db) {
            var ie = i
            while (ie < a.length && a[ie] in '0'..'9') ie += 1
            var je = j
            while (je < b.length && b[je] in '0'..'9') je += 1
            val sa = a.substring(i, ie).trimStart('0')
            val sb = b.substring(j, je).trimStart('0')
            if (sa.length != sb.length) return sa.length.compareTo(sb.length)
            val byDigits = sa.compareTo(sb)
            if (byDigits != 0) return byDigits
            // عدد مساوی (مثلاً 02 و 2): طول قطعهٔ اصلی تعیین‌کننده است تا ترتیب پایدار بماند.
            val byRawLength = (ie - i).compareTo(je - j)
            if (byRawLength != 0) return byRawLength
            i = ie
            j = je
        } else {
            if (ca != cb) return ca.compareTo(cb)
            i += 1
            j += 1
        }
    }
    return (a.length - i).compareTo(b.length - j)
}

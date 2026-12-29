package ir.plasco.managing.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import ir.plasco.managing.domain.MergeRules
import ir.plasco.managing.domain.resolveBarcodeConflicts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * بکاپ و بازیابی به‌شکل نسخهٔ وب: یک فایل ZIP که داخلش `data.json` است با
 * `{ schemaVersion, exportedAt, tables }` و عکس‌ها به‌شکل `photos/<productId>-thumb.jpg`
 * و `-full.jpg`. پس فایل این نسخه و نسخهٔ وب در هر دو جهت روی هم می‌نشینند.
 *
 * دو حالت بازیابی:
 * - **جایگزینی**: همه‌چیز پاک و بکاپ بارگذاری می‌شود (اسم دستگاه حفظ می‌شود).
 * - **ادغام**: هر ردیف بر اساس `updatedAt` تازه‌تر باشد جایگزین می‌شود؛ کد کالا
 *   اگر با کالای دیگری تداخل داشته باشد، شمارهٔ تازه می‌گیرد.
 *
 * در پایان هر دو حالت، موجودی‌ها از روی حرکات بازسازی می‌شوند.
 */
class BackupInvalidException(val detail: String? = null) : Exception("BackupInvalid:${detail ?: ""}")

enum class RestoreMode { Replace, Merge }

data class BackupSummary(val products: Int, val movements: Int, val photos: Int, val bytes: Int)

data class RestoreSummary(
    val mode: RestoreMode,
    val products: Int,
    val movements: Int,
    val photos: Int,
    val renumbered: Int,
    val barcodeConflicts: Int = 0,
)

/** همان چیزی که `parseBackup` از فایل درمی‌آورد. */
private data class ParsedBackup(val tables: JSONObject, val exportedAt: Long)

/** شمارهٔ قالب بکاپ؛ همان نسخهٔ اسکیمای نسخهٔ وب است، نه نسخهٔ جدول‌های اندروید. */
const val BACKUP_SCHEMA_VERSION = 2

// سقف‌ها فقط برای جلوگیری از فایل مخرب/زیپ‌بمب‌اند، نه محدودکردن بکاپ واقعی:
// چند هزار کالا و عکس در این محدوده جا می‌شوند. اعداد عیناً همان سقف‌های وب‌اند
// تا فایلی که این گوشی می‌سازد همیشه در نسخهٔ وب هم قابل بازیابی باشد.
internal const val MAX_BACKUP_FILE_BYTES = 1024L * 1024L * 1024L
private const val MAX_DATA_JSON_BYTES = 64L * 1024L * 1024L

private enum class Kind { Text, Int, OptionalText, OptionalInt, Bool, Barcodes }

private data class Column(val key: String, val kind: Kind)

private data class TableSpec(val name: String, val columns: List<Column>, val idColumn: String = "id")

private data class DataCounts(val products: Int, val movements: Int)

private data class ExportResult(val products: Int, val movements: Int, val photos: Int, val bytes: Long)

private fun baseColumns(): List<Column> = listOf(
    Column("id", Kind.Text),
    Column("createdAt", Kind.Int),
    Column("updatedAt", Kind.Int),
    Column("deletedAt", Kind.OptionalInt),
)

private val TABLES: List<TableSpec> = listOf(
    TableSpec(
        "brands",
        baseColumns() + listOf(
            Column("name", Kind.Text),
            Column("nameN", Kind.Text),
            Column("phone", Kind.OptionalText),
            Column("repName", Kind.OptionalText),
            Column("note", Kind.OptionalText),
        ),
    ),
    TableSpec(
        "categories",
        baseColumns() + listOf(
            Column("name", Kind.Text),
            Column("nameN", Kind.Text),
            Column("sort", Kind.Int),
        ),
    ),
    TableSpec(
        "locations",
        baseColumns() + listOf(Column("name", Kind.Text), Column("sort", Kind.Int)),
    ),
    TableSpec(
        "products",
        baseColumns() + listOf(
            Column("code", Kind.Text),
            Column("name", Kind.Text),
            Column("variant", Kind.OptionalText),
            Column("family", Kind.OptionalText),
            Column("nameN", Kind.Text),
            Column("brandId", Kind.OptionalText),
            Column("categoryId", Kind.OptionalText),
            Column("barcodes", Kind.Barcodes),
            Column("packLabel", Kind.Text),
            Column("packSize", Kind.Int),
            Column("buyPrice", Kind.Int),
            Column("retailPrice", Kind.Int),
            Column("wholesalePrice", Kind.OptionalInt),
            Column("minStock", Kind.OptionalInt),
            Column("note", Kind.OptionalText),
            Column("active", Kind.Bool),
        ),
    ),
    TableSpec(
        "stockLevels",
        listOf(
            Column("productId", Kind.Text),
            Column("locationId", Kind.Text),
            Column("qty", Kind.Int),
            Column("bin", Kind.OptionalText),
            Column("updatedAt", Kind.Int),
        ),
        idColumn = "productId",
    ),
    TableSpec(
        "movements",
        listOf(
            // برخلاف بقیهٔ جدول‌ها، حرکات ستون deletedAt ندارند (جدول SQLite هم
            // ندارد)؛ اگر فایلِ وب این کلید را داشته باشد اصلاً خوانده نمی‌شود،
            // وگرنه درج با ستون ناموجود، کل بازیابی را می‌شکست.
            Column("id", Kind.Text),
            Column("createdAt", Kind.Int),
            Column("updatedAt", Kind.Int),
            Column("productId", Kind.Text),
            Column("locationId", Kind.Text),
            Column("type", Kind.Text),
            Column("qty", Kind.Int),
            Column("unitCost", Kind.OptionalInt),
            Column("unitPrice", Kind.OptionalInt),
            Column("refId", Kind.OptionalText),
            Column("undoOf", Kind.OptionalText),
            Column("note", Kind.OptionalText),
            Column("at", Kind.Int),
        ),
    ),
    TableSpec(
        "priceChanges",
        listOf(
            Column("id", Kind.Text),
            Column("productId", Kind.Text),
            Column("field", Kind.Text),
            Column("oldValue", Kind.Int),
            Column("newValue", Kind.Int),
            Column("at", Kind.Int),
            Column("reason", Kind.OptionalText),
        ),
    ),
    TableSpec(
        "stockTakes",
        baseColumns() + listOf(
            Column("locationId", Kind.Text),
            Column("status", Kind.Text),
            Column("appliedAt", Kind.OptionalInt),
            Column("note", Kind.OptionalText),
        ),
    ),
    TableSpec(
        "stockTakeItems",
        listOf(
            Column("id", Kind.Text),
            Column("stockTakeId", Kind.Text),
            Column("productId", Kind.Text),
            Column("counted", Kind.Int),
            Column("systemQtyAtCount", Kind.Int),
            Column("at", Kind.Int),
        ),
    ),
)

/** Barcode list uses a newline separator inside one column. */
private const val BARCODE_SEPARATOR = "\n"

class BackupRepo(
    private val helper: PlascoDb,
    private val hub: DataHub,
    private val stock: StockRepo,
) {

    /**
     * ZIP سازگار با نسخهٔ وب را مستقیم روی خروجی SAF می‌نویسد. `lastBackupAt`
     * این‌جا ست نمی‌شود: تنها بعد از بسته‌شدن موفق فایل، خود صفحهٔ داده آن را
     * علامت می‌زند — بکاپِ نیمه‌کاره نباید «آخرین بکاپ» را تازه نشان دهد.
     *
     * The ZIP is first written to a cache temp file even without a password:
     * its length is needed for the encryption header, and a cap failure must not
     * leave a half-written SAF document reported as success.
     */
    suspend fun writeBackup(out: OutputStream, password: String? = null): BackupSummary =
        withContext(Dispatchers.IO) {
            val db = helper.readableDatabase
            BackupPhotos.preflight(db)
            val temp = helper.cacheFile("plasco-backup-", ".zip")
            try {
                val exported = FileOutputStream(temp).use { writeZip(db, it) }
                if (temp.length() > MAX_BACKUP_FILE_BYTES) {
                    throw BackupInvalidException("backup-too-large")
                }
                val counted = CountingOutputStream(out)
                if (password.isNullOrEmpty()) {
                    FileInputStream(temp).use { input -> input.copyTo(counted, 64 * 1024) }
                } else {
                    FileInputStream(temp).use { input ->
                        BackupCrypto.encrypt(input, counted, password, temp.length())
                    }
                }
                counted.flush()
                // The password envelope adds a header and one tag per MiB, so
                // the encrypted file may legitimately be a little larger than
                // the raw cap. Both this app and the web allow the same 1 MiB
                // envelope allowance on restore, never an unbounded file.
                if (counted.count > MAX_BACKUP_FILE_BYTES + 1024 * 1024) {
                    throw BackupInvalidException("backup-too-large")
                }
                BackupSummary(
                    products = exported.products,
                    movements = exported.movements,
                    photos = exported.photos,
                    bytes = counted.count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                )
            } finally {
                temp.delete()
            }
        }

    /**
     * بازیابی. قبل از هر کاری همهٔ ساختار فایل بررسی می‌شود؛ اگر ناقص باشد
     * هیچ چیزی عوض نمی‌شود (خطای BackupInvalidException با علت خوانا).
     */
    suspend fun restore(
        file: File,
        mode: RestoreMode,
        password: String? = null,
    ): RestoreSummary = withContext(Dispatchers.IO) {
        val summary = withArchive(file, password) { archive ->
            val parsed = FileInputStream(archive).use { parseBackup(it) }
            val data = parsed.tables
            var products = 0
            var movements = 0
            var photos = 0
            var renumbered = 0
            var barcodeConflicts = 0

            val db = helper.writableDatabase
            db.beginTransaction()
            try {
                if (mode == RestoreMode.Replace) clearAll(db)
                // دفترچهٔ واگردِ واردکردن مالِ دادهٔ قبلی بود؛ ردیف‌هایش به کالاها و
                // حرکت‌هایی اشاره می‌کنند که بازیابی (جایگزینی یا ادغام) عوضشان
                // می‌کند. بعد از بازیابی دیگر نباید فایل قدیمی را واگرد کرد.
                clearImportJournal(db)
                var nextCode = nextProductNo(db)

                for (spec in TABLES) {
                    val rows = data.optJSONArray(spec.name) ?: JSONArray()
                    for (index in 0 until rows.length()) {
                        val row = rows.optJSONObject(index) ?: throw BackupInvalidException("${spec.name}:${index}")
                        // اول تصمیم «نوشته می‌شود یا نه»، بعد شمارهٔ تازه: ردیفی که
                        // نسخهٔ موجودش تازه‌تر است اصلاً دست نمی‌خورد و نباید کد
                        // تداخل‌دارش را عوض کند یا شمارندهٔ renumbered را بالا ببرد.
                        if (shouldSkip(db, spec, row, mode)) continue
                        if (spec.name == "products") {
                            val code = row.optString("code").trim()
                            // A blank code would make two products collide on the
                            // unique index; give every such row a fresh code too.
                            if (code.isEmpty() || codeTakenByOther(db, code, row.optString("id"))) {
                                var newCode = "P-" + nextCode.toString().padStart(5, '0')
                                while (codeTakenByOther(db, newCode, row.optString("id"))) {
                                    nextCode += 1
                                    newCode = "P-" + nextCode.toString().padStart(5, '0')
                                }
                                nextCode += 1
                                row.put("code", newCode)
                                renumbered += 1
                            }
                        }
                        val written = writeRow(db, spec, row, mode)
                        if (!written) continue
                        if (spec.name == "products") products += 1
                        if (spec.name == "movements") movements += 1
                    }
                }
                writeSettings(db, data.optJSONArray("settings"), mode)
                // One barcode belongs to one live product on every device; the
                // deterministic owner rule runs for replace too, because a file
                // can itself contain two products claiming the same code.
                barcodeConflicts = resolveBarcodes(db)
                Maintenance.prunePriceHistory(db)
                // عکس‌ها هم داخل همان تراکنش می‌نشینند: یا همه می‌آیند یا هیچ‌کدام.
                // پاس دوم روی همان فایل (نه روی حافظه) تا بکاپ چند صد مگابایتی هم جا شود.
                photos = FileInputStream(archive).use {
                    BackupPhotos.restore(it, parsed.exportedAt, mode, db)
                }
                // موجودی‌ها همیشه از روی حرکات بازسازی می‌شوند (قفسه‌ها حفظ).
                stock.rebuildLevelsInTransaction(db)
                if (renumbered > 0) {
                    // writeSettings may already have raised the counter from the
                    // file; renumbering must never lower it back to the local value.
                    val desired = maxOf(nextCode, nextProductNo(db))
                    db.update("settings", ContentValues().apply { put("nextProductNo", desired) }, "id = 1", null)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            RestoreSummary(mode, products, movements, photos, renumbered, barcodeConflicts)
        }
        // Reload after the archive helper released its temp file and the restore
        // transaction committed; a suspend call cannot run inside `withArchive`.
        hub.reloadAll()
        summary
    }

    /** فایل را می‌خواند و فقط ساختار را بررسی می‌کند (برای پیش‌نمایش). */
    suspend fun inspect(file: File, password: String? = null): RestoreSummary =
        withContext(Dispatchers.IO) {
            withArchive(file, password) { archive ->
                val data = FileInputStream(archive).use { parseBackup(it) }.tables
                RestoreSummary(
                    mode = RestoreMode.Merge,
                    products = data.optJSONArray("products")?.length() ?: 0,
                    movements = data.optJSONArray("movements")?.length() ?: 0,
                    photos = FileInputStream(archive).use { BackupPhotos.count(it) },
                    renumbered = 0,
                )
            }
        }

    // --- خواندن و نوشتن ---

    /**
     * Opens the archive at [file], decrypting it to a cache temp when it carries
     * the PLSCENC1 envelope. The temp is always deleted; restore never keeps a
     * second full copy in RAM.
     */
    private fun <T> withArchive(file: File, password: String?, block: (File) -> T): T {
        if (!BackupCrypto.isEncrypted(file)) {
            if (file.length() > MAX_BACKUP_FILE_BYTES) throw BackupInvalidException("backup-too-large")
            return block(file)
        }
        if (password.isNullOrEmpty()) throw BackupCryptoException("password-required")
        if (file.length() > MAX_BACKUP_FILE_BYTES + 1024 * 1024) {
            throw BackupInvalidException("backup-too-large")
        }
        val temp = helper.cacheFile("plasco-decrypt-", ".zip")
        try {
            FileInputStream(file).use { input ->
                FileOutputStream(temp).use { output ->
                    BackupCrypto.decrypt(input, output, password)
                }
            }
            if (temp.length() > MAX_BACKUP_FILE_BYTES) throw BackupInvalidException("backup-too-large")
            return block(temp)
        } finally {
            temp.delete()
        }
    }

    private fun parseBackup(input: InputStream): ParsedBackup {
        val json = readDataJson(input)
        val parsed = try {
            JSONObject(json)
        } catch (error: Throwable) {
            throw BackupInvalidException("bad-json")
        }
        if (!parsed.has("tables")) throw BackupInvalidException("tables-missing")
        val version = parsed.optInt("schemaVersion", -1)
        // صفر هم مثل «ندارد» رد می‌شود؛ قالب بکاپ از نسل ۱ شروع می‌شود.
        if (version <= 0) throw BackupInvalidException("schema-missing")
        if (version > BACKUP_SCHEMA_VERSION) throw BackupInvalidException("schema-newer:$version")
        val tables = parsed.optJSONObject("tables") ?: throw BackupInvalidException("tables-missing")
        validateTables(tables)
        return ParsedBackup(tables, parsed.optLong("exportedAt", 0L))
    }

    /**
     * هر جدول باید صریحاً در فایل باشد. پیش‌تر نبودِ یک آرایه «جدول خالی» تفسیر
     * می‌شد و بازیابی جایگزینی، دیتابیس را با فایل ناقص خالی می‌کرد.
     */
    private fun validateTables(tables: JSONObject) {
        for (spec in TABLES) {
            val rows = tables.opt(spec.name)
            if (rows !is JSONArray) throw BackupInvalidException("table-missing:${spec.name}")
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index)
                    ?: throw BackupInvalidException("${spec.name}:$index:row")
                if (rowKey(spec, row) == null) {
                    throw BackupInvalidException("${spec.name}:$index:key")
                }
            }
        }
        if (tables.opt("settings") !is JSONArray) {
            throw BackupInvalidException("table-missing:settings")
        }
    }

    private fun readDataJson(input: InputStream): String {
        val buffered = if (input is BufferedInputStream) input else BufferedInputStream(input)
        // اگر خودِ فایل JSON خالص بود (مثل خروجی دستی) هم قبول می‌کنیم.
        buffered.mark(1)
        val first = buffered.read()
        buffered.reset()
        if (first == '{'.code) {
            return readLimited(buffered, MAX_DATA_JSON_BYTES, "data-json-too-large")
                .toString(Charsets.UTF_8)
        }
        try {
            ZipInputStream(buffered).use { zip ->
                var entry: ZipEntry? = zip.nextEntry
                while (entry != null) {
                    if (entry.name == "data.json") {
                        if (entry.size > MAX_DATA_JSON_BYTES) {
                            throw BackupInvalidException("data-json-too-large")
                        }
                        return readLimited(zip, MAX_DATA_JSON_BYTES, "data-json-too-large")
                            .toString(Charsets.UTF_8)
                    }
                    entry = zip.nextEntry
                }
            }
        } catch (error: BackupInvalidException) {
            throw error
        } catch (error: Throwable) {
            throw BackupInvalidException("unzip-failed")
        }
        throw BackupInvalidException("data-json-missing")
    }

    private fun readLimited(input: InputStream, limit: Long, detail: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) throw BackupInvalidException(detail)
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    /**
     * Writes the ZIP in one pass. `data.json` streams row by row (a 5,000-SKU
     * shop must not build one giant JSON string in RAM), and both the JSON and
     * the archive itself stop at the same caps the restore path enforces.
     */
    private fun writeZip(db: SQLiteDatabase, out: OutputStream): ExportResult {
        val capped = CappedOutputStream(out, MAX_BACKUP_FILE_BYTES, "backup-too-large")
        val counted = CountingOutputStream(capped)
        var data = DataCounts(0, 0)
        var photos = 0
        // The buffered stream flushes only when `use` closes, so the final byte
        // count is read after the block, not inside it.
        ZipOutputStream(BufferedOutputStream(counted, 64 * 1024)).use { zip ->
            data = writeDataEntry(zip, db)
            photos = BackupPhotos.write(zip, db)
        }
        return ExportResult(data.products, data.movements, photos, counted.count)
    }

    private fun writeDataEntry(zip: ZipOutputStream, db: SQLiteDatabase): DataCounts {
        zip.putNextEntry(ZipEntry("data.json"))
        val limited = CappedOutputStream(zip, MAX_DATA_JSON_BYTES, "data-json-too-large")
        val writer = BufferedWriter(OutputStreamWriter(limited, Charsets.UTF_8), 32 * 1024)
        var products = 0
        var movements = 0
        writer.write("{\"schemaVersion\":")
        writer.write(BACKUP_SCHEMA_VERSION.toString())
        writer.write(",\"exportedAt\":")
        writer.write(System.currentTimeMillis().toString())
        writer.write(",\"tables\":{")
        TABLES.forEachIndexed { index, spec ->
            if (index > 0) writer.write(",")
            writer.write("\"")
            writer.write(spec.name)
            writer.write("\":[")
            db.rawQuery("SELECT * FROM ${spec.name}", null).use { cursor ->
                var first = true
                while (cursor.moveToNext()) {
                    if (!first) writer.write(",")
                    first = false
                    writer.write(readRow(cursor, spec).toString())
                    if (spec.name == "products") products += 1
                    if (spec.name == "movements") movements += 1
                }
            }
            writer.write("]")
        }
        writer.write(",\"settings\":")
        writer.write(exportSettings(db).toString())
        writer.write("}}")
        writer.flush()
        zip.closeEntry()
        return DataCounts(products, movements)
    }

    /** یک ردیف JSON با ستون‌های همین اسکیمای اندروید؛ nullها نوشته نمی‌شوند. */
    private fun readRow(cursor: Cursor, spec: TableSpec): JSONObject {
        val row = JSONObject()
        for (column in spec.columns) {
            val index = cursor.getColumnIndex(column.key)
            if (index < 0) continue
            if (cursor.isNull(index)) continue // کلیدهای خالی اصلاً نوشته نمی‌شوند
            when (column.kind) {
                Kind.Text, Kind.OptionalText -> row.put(column.key, cursor.getString(index))
                // getInt مهرهای زمانی میلی‌ثانیه‌ای را به ۳۲ بیت می‌بُرید
                // (createdAt/updatedAt/deletedAt/at/appliedAt هرکدام > 2^31)؛
                // همهٔ اعداد با getLong خوانده می‌شوند — اعداد کوچک هم مشکلی ندارند.
                Kind.Int, Kind.OptionalInt -> row.put(column.key, cursor.getLong(index))
                Kind.Bool -> row.put(column.key, cursor.getInt(index) != 0)
                Kind.Barcodes -> {
                    val list = JSONArray()
                    cursor.getString(index)
                        .split(BARCODE_SEPARATOR)
                        .filter { it.isNotBlank() }
                        .forEach { list.put(it) }
                    row.put(column.key, list)
                }
            }
        }
        return row
    }

    private fun exportSettings(db: SQLiteDatabase): JSONArray {
        val rows = JSONArray()
        db.rawQuery("SELECT * FROM settings WHERE id = 1", null).use { cursor ->
            if (!cursor.moveToFirst()) return rows
            val pairs = listOf<Pair<String, Any>>(
                "shopName" to cursor.getString(cursor.getColumnIndexOrThrow("shopName")),
                "currencyLabel" to cursor.getString(cursor.getColumnIndexOrThrow("currencyLabel")),
                "textScale" to cursor.getFloat(cursor.getColumnIndexOrThrow("textScale")),
                "theme" to cursor.getString(cursor.getColumnIndexOrThrow("theme")),
                "nextProductNo" to cursor.getInt(cursor.getColumnIndexOrThrow("nextProductNo")),
                "costLockEnabled" to (cursor.getInt(cursor.getColumnIndexOrThrow("costLockEnabled")) != 0),
                "deviceName" to cursor.getString(cursor.getColumnIndexOrThrow("deviceName")),
                "devicePrefix" to cursor.getString(cursor.getColumnIndexOrThrow("devicePrefix")),
            )
            for ((key, value) in pairs) {
                rows.put(JSONObject().put("key", key).put("value", value))
            }
            val lastBackup = cursor.getColumnIndexOrThrow("lastBackupAt")
            if (!cursor.isNull(lastBackup)) {
                rows.put(JSONObject().put("key", "lastBackupAt").put("value", cursor.getLong(lastBackup)))
            }
            // The web carries this key so a restored file keeps the same lock.
            // It used to be dropped because Android could not verify a PIN.
            val pinHash = cursor.getColumnIndex("costLockPinHash")
            if (pinHash >= 0 && !cursor.isNull(pinHash)) {
                rows.put(JSONObject().put("key", "costLockPinHash").put("value", cursor.getString(pinHash)))
            }
        }
        return rows
    }

    private fun rowMap(row: JSONObject): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        val keys = row.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            map[key] = plain(row.opt(key))
        }
        return map
    }

    private fun plain(value: Any?): Any? = when (value) {
        null, JSONObject.NULL -> null
        is JSONObject -> rowMap(value)
        is JSONArray -> List(value.length()) { index -> plain(value.opt(index)) }
        else -> value
    }

    /**
     * در حالت ادغام، ردیفی که نسخهٔ موجودش تازه‌تر است (یا هم‌سن و در ترتیب
     * پایدار بزرگ‌تر) اصلاً نوشته نمی‌شود. جدا از [writeRow] است تا پیش از هر
     * تغییری (مثل شمارهٔ تازهٔ کد تداخل‌دار) معلوم باشد ردیف واقعاً می‌نشیند یا نه.
     */
    private fun shouldSkip(db: SQLiteDatabase, spec: TableSpec, row: JSONObject, mode: RestoreMode): Boolean {
        if (mode != RestoreMode.Merge) return false
        val key = rowKey(spec, row) ?: return false
        val existing = db.query(spec.name, null, key.first, key.second, null, null, null).use { cursor ->
            if (!cursor.moveToFirst()) null else readRow(cursor, spec)
        } ?: return false
        if (spec.name == "stockLevels") {
            // A shelf position is not derivable from movements. Only a non-empty
            // incoming bin can add information; a newer local bin still wins.
            val incomingBin = row.optString("bin")
            if (incomingBin.isEmpty()) return true
            val existingBin = existing.optString("bin")
            if (existingBin.isNotEmpty() && existing.optLong("updatedAt", 0L) >= row.optLong("updatedAt", 0L)) {
                return true
            }
            return false
        }
        return !MergeRules.incomingWins(rowMap(existing), rowMap(row))
    }

    /** کلید ردیف برای پرس‌وجوی «وجود دارد یا نه» — stockLevels کلید ترکیبی دارد. */
    private fun rowKey(spec: TableSpec, row: JSONObject): Pair<String, Array<String>>? {
        if (spec.name == "stockLevels") {
            val productId = row.optString("productId").takeIf { it.isNotEmpty() } ?: return null
            val locationId = row.optString("locationId").takeIf { it.isNotEmpty() } ?: return null
            return "productId = ? AND locationId = ?" to arrayOf(productId, locationId)
        }
        val id = row.optString(spec.idColumn).takeIf { it.isNotEmpty() } ?: return null
        return "${spec.idColumn} = ?" to arrayOf(id)
    }

    /** یک ردیف را می‌نویسد. false یعنی کلید ردیف خالی بود و دور ریخته شد. */
    private fun writeRow(db: SQLiteDatabase, spec: TableSpec, row: JSONObject, mode: RestoreMode): Boolean {
        // ردیف‌هایی که کلید اصلی‌شان خالی است دور ریخته می‌شوند.
        val key = rowKey(spec, row) ?: return false
        val values = ContentValues()
        for (column in spec.columns) {
            if (!row.has(column.key)) continue
            when (column.kind) {
                Kind.Text, Kind.OptionalText -> values.put(column.key, row.getString(column.key))
                // optInt همین‌جا مهرهای زمانی فایل را می‌بُرید و با ۲^۳۲ جمع می‌شد
                // (تاریخ‌های ۲۰۰۱)؛ optLong همان چیزی را برمی‌گرداند که ذخیره شده.
                Kind.Int, Kind.OptionalInt -> values.put(column.key, row.optLong(column.key))
                Kind.Bool -> values.put(column.key, if (row.optBoolean(column.key)) 1 else 0)
                Kind.Barcodes -> {
                    val list = row.optJSONArray(column.key)
                    val text = buildString {
                        for (index in 0 until (list?.length() ?: 0)) {
                            if (isNotEmpty()) append(BARCODE_SEPARATOR)
                            append(list?.optString(index).orEmpty())
                        }
                    }
                    values.put(column.key, text)
                }
            }
        }
        // جدول‌هایی مثل priceChanges ستون updatedAt ندارند؛ آن‌ها همیشه می‌نشینند.
        // (ردیفِ «تازه‌تر نبود» را shouldSkip قبل از رسیدن به اینجا گرفته است.)
        if (mode == RestoreMode.Merge) {
            val exists = db.query(spec.name, arrayOf("rowid"), key.first, key.second, null, null, null)
                .use { it.moveToFirst() }
            if (exists) {
                if (spec.name == "stockLevels") {
                    // Web parity (`backup.ts` merge): a level row only carries a
                    // shelf position. The quantity is local and rebuilt from
                    // movements anyway; the timestamp only moves forward. A naive
                    // whole-row update used to write an older qty/updatedAt from
                    // the other device.
                    db.query(
                        "stockLevels",
                        arrayOf("qty", "updatedAt"),
                        key.first,
                        key.second,
                        null,
                        null,
                        null,
                    ).use { cursor ->
                        if (cursor.moveToFirst()) {
                            values.put("qty", cursor.getLong(0))
                            values.put(
                                "updatedAt",
                                maxOf(cursor.getLong(1), row.optLong("updatedAt", 0L)),
                            )
                        }
                    }
                } else {
                    // The incoming row wins as a whole; absent optional columns
                    // must clear the local value (not keep a stale deletedAt/brandId).
                    for (column in spec.columns) {
                        if (row.has(column.key)) continue
                        if (column.kind == Kind.OptionalText || column.kind == Kind.OptionalInt) {
                            values.putNull(column.key)
                        }
                    }
                }
                db.update(spec.name, values, key.first, key.second)
                return true
            }
        }
        db.insertWithOnConflict(spec.name, null, values, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    /**
     * تنظیمات بکاپ.
     *
     * در «جایگزینی» تنظیمات فایل می‌نشیند — به‌جز اسم و پیشوند دستگاه که هویت هر گوشی
     * مال خودش است. کلیدهای غایب از فایل پاک می‌شوند (هش رمز کهنه نباید بعد از
     * بازیابی یک دیتاست تازه زنده بماند). در «ادغام» هیچ تنظیم نمایشی‌ای از فایل
     * دیگری گرفته نمی‌شود (همان کاری که نسخهٔ وب می‌کند): فقط `nextProductNo` و
     * آن هم تنها اگر بزرگ‌تر باشد بالا می‌رود تا کد تازه تداخل نکند.
     */
    private fun writeSettings(db: SQLiteDatabase, rows: JSONArray?, mode: RestoreMode) {
        if (rows == null) return
        val map = HashMap<String, Any>()
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            val key = row.optString("key")
            if (key.isEmpty()) continue
            map[key] = row.opt("value") ?: continue
        }
        if (mode == RestoreMode.Merge) {
            val incoming = (map["nextProductNo"] as? Number)?.toInt() ?: return
            if (incoming > nextProductNo(db)) {
                db.update("settings", ContentValues().apply { put("nextProductNo", incoming) }, "id = 1", null)
            }
            return
        }
        val values = ContentValues().apply {
            put("shopName", map["shopName"]?.toString() ?: PlascoDb.DEFAULT_SHOP_NAME)
            put("currencyLabel", map["currencyLabel"]?.toString() ?: PlascoDb.DEFAULT_CURRENCY_LABEL)
            put("theme", map["theme"]?.toString() ?: "system")
            put("textScale", (map["textScale"] as? Number)?.toFloat() ?: 1f)
            put("nextProductNo", ((map["nextProductNo"] as? Number)?.toInt() ?: 1).coerceAtLeast(1))
            put("costLockEnabled", if (map["costLockEnabled"] == true) 1 else 0)
            if (map.containsKey("lastBackupAt")) {
                put("lastBackupAt", (map["lastBackupAt"] as? Number)?.toLong())
            } else {
                putNull("lastBackupAt")
            }
            val pin = (map["costLockPinHash"] as? String)?.takeIf { it.isNotBlank() }
            if (pin != null) put("costLockPinHash", pin) else putNull("costLockPinHash")
        }
        db.update("settings", values, "id = 1", null)
    }

    /**
     * Applies the deterministic barcode ownership rule to the live products and
     * returns the number of claims removed. Runs inside the restore transaction.
     */
    private fun resolveBarcodes(db: SQLiteDatabase): Int {
        val products = db.rawQuery("SELECT * FROM products WHERE deletedAt IS NULL", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.toProduct()) }
        }
        val resolution = resolveBarcodeConflicts(products)
        for ((id, barcodes) in resolution.barcodes) {
            db.update(
                "products",
                ContentValues().apply {
                    put("barcodes", barcodes.joinToString(BARCODE_SEPARATOR))
                    put("updatedAt", resolution.updatedAt.getValue(id))
                },
                "id = ?",
                arrayOf(id),
            )
        }
        return resolution.conflicts
    }

    private fun clearAll(db: SQLiteDatabase) {
        for (spec in TABLES) db.delete(spec.name, null, null)
    }

    private fun nextProductNo(db: SQLiteDatabase): Int =
        db.rawQuery("SELECT nextProductNo FROM settings WHERE id = 1", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 1
        }

    private fun codeTakenByOther(db: SQLiteDatabase, code: String, id: String): Boolean =
        db.rawQuery("SELECT id FROM products WHERE code = ? AND id <> ? LIMIT 1", arrayOf(code, id)).use {
            it.moveToFirst()
        }

}

/** شمارش بایت‌های نوشته‌شده برای خلاصهٔ بکاپ، بدون نگه‌داشتن فایل در حافظه. */
private class CountingOutputStream(delegate: OutputStream) : FilterOutputStream(delegate) {
    var count = 0L
        private set

    override fun write(b: Int) {
        out.write(b)
        count += 1
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        out.write(b, off, len)
        count += len
    }

    override fun flush() {
        super.flush()
    }
}

/** Stops a stream the moment it crosses a cap, with the same readable code. */
private class CappedOutputStream(
    delegate: OutputStream,
    private val limit: Long,
    private val detail: String,
) : FilterOutputStream(delegate) {
    private var count = 0L

    override fun write(b: Int) {
        if (count + 1 > limit) throw BackupInvalidException(detail)
        out.write(b)
        count += 1
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (count + len > limit) throw BackupInvalidException(detail)
        out.write(b, off, len)
        count += len
    }
}

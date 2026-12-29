package ir.plasco.managing.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import ir.plasco.managing.domain.normalizeFa
import ir.plasco.managing.domain.padStartOrPlain
import ir.plasco.managing.domain.persianCollator
import ir.plasco.managing.model.Brand
import ir.plasco.managing.model.ID
import ir.plasco.managing.model.ImportBatch
import ir.plasco.managing.model.ImportEntry
import ir.plasco.managing.model.ImportEntryKind
import ir.plasco.managing.model.ImportedProductFields
import ir.plasco.managing.model.Movement
import ir.plasco.managing.model.MovementType
import ir.plasco.managing.model.Product
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * دفترچهٔ واردکردن اکسل — همان مدل `src/db/imports.ts` و `commitRows` نسخهٔ وب.
 * هر فایل در تراکنش‌های حداکثر ۵۰۰ ردیفی نوشته می‌شود و دفترچهٔ واگرد همراه
 * خود داده‌ها در همان تراکنش می‌نشیند؛ فایل اشتباه یک‌جا (یا هر چه بشود) برمی‌گردد.
 */

const val IMPORT_HISTORY_LIMIT = 20
const val IMPORT_UNDO_REASON = "undo-import"
const val IMPORT_REASON = "import"

class ImportBatchNotFoundException(id: ID) : Exception("ImportBatchNotFound:$id")
class ImportAlreadyUndoneException(id: ID) : Exception("ImportAlreadyUndone:$id")
class ImportNothingToUndoException(id: ID) : Exception("ImportNothingToUndo:$id")
class ImportUndoBlockedException(val rows: List<ImportUndoBlockedRow>) :
    Exception("ImportUndoBlocked:${rows.size}")
class ProductCodeExhaustedException : Exception("ProductCodeExhausted")

/** دلیل ماندن یک ردیف در دفترچه. */
object ImportUndoReason {
    const val STOCK_USED = "stock-used"
    const val HOLDS_STOCK = "holds-stock"
    const val IN_USE = "in-use"
    const val CODE_TAKEN = "code-taken"
}

data class ImportUndoBlockedRow(
    val entryId: ID,
    val kind: ImportEntryKind,
    /** کالایی که ردیف به آن تعلق دارد؛ برای برند، شناسهٔ برند. */
    val targetId: ID,
    val name: String? = null,
    val locationId: ID? = null,
    val locationName: String? = null,
    val reason: String,
    val qty: Int = 0,
)

data class ImportUndoPlannedRow(
    val entryId: ID,
    val kind: ImportEntryKind,
    val name: String? = null,
    val locationName: String? = null,
    val qty: Int = 0,
)

data class ImportUndoPreview(
    val batch: ImportBatch,
    val entries: Int,
    val created: Int,
    val updated: Int,
    val movements: Int,
    val brands: Int,
    val undoableRows: Int,
    val plannedRows: List<ImportUndoPlannedRow>,
    val blockedRows: List<ImportUndoBlockedRow>,
)

data class ImportUndoRemainder(val batch: ImportBatch, val rows: Int)

data class UndoImportResult(
    val batchId: ID,
    val partial: Boolean,
    val movementsUndone: Int,
    val productsDeleted: Int,
    val productsRestored: Int,
    val brandsDeleted: Int,
    val rowsLeft: Int,
    val blocked: List<ImportUndoBlockedRow>,
)

data class CommitResult(
    val created: Int,
    val updated: Int,
    val skipped: Int,
    val failed: Int,
    val batchId: ID?,
)

private const val CHUNK_SIZE = 500
private const val MAX_PRODUCT_NO = 9_999_999
private const val DEFAULT_PACK_LABEL = "کارتن"

/** پاک‌کردن دفترچهٔ واگرد هنگام بازیابی بکاپ (باید داخل تراکنش بازیابی صدا زده شود). */
internal fun clearImportJournal(db: SQLiteDatabase) {
    db.delete("importEntries", null, null)
    db.delete("imports", null, null)
}

private val BEFORE_FIELDS = setOf(
    ImportFields.NAME,
    ImportFields.BRAND,
    ImportFields.CODE,
    ImportFields.BARCODE,
    ImportFields.PACK_LABEL,
    ImportFields.PACK_SIZE,
    ImportFields.BUY,
    ImportFields.RETAIL,
    ImportFields.WHOLESALE,
)

class ImportRepo(
    private val helper: PlascoDb,
    private val hub: DataHub,
    private val stock: StockRepo,
) {

    // ------------------------------------------------------------------ نوشتن

    suspend fun commit(
        rows: List<PreparedRow>,
        updateExistingStock: Boolean = false,
        fileName: String? = null,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): CommitResult = withContext(Dispatchers.IO) {
        val db = helper.writableDatabase
        val usable = rows.filter { it.action == RowAction.New || it.action == RowAction.Update }
        val batchId = newId()
        var created = 0
        var updated = 0
        var skipped = 0
        var failed = 0
        var movementsWritten = 0
        val createdBrands = HashMap<String, ID>()
        val journaledUpdates = HashMap<ID, JournaledUpdate>()

        fun recordBatch(): Unit {
            recordImportBatch(db, batchId, fileName, created, updated, movementsWritten)
        }

        try {
            var offset = 0
            while (offset < usable.size) {
                val chunk = usable.subList(offset, minOf(offset + CHUNK_SIZE, usable.size))
                val counts = ChunkCounts()
                db.beginTransaction()
                try {
                    val journal = ArrayList<ImportEntry>()
                    for (row in chunk) {
                        val draft = row.draft
                        if (draft == null) {
                            counts.skipped += 1
                            continue
                        }
                        val code = if (draft.has(ImportFields.CODE)) draft.code.trim() else ""
                        if (code.isNotEmpty() && codeTakenByOther(db, code, row.productId)) {
                            counts.failed += 1
                            continue
                        }

                        var partial = draft
                        var partialPresent = draft.present
                        if (partial.brandId == null && row.newBrandName != null) {
                            val brandKey = normalizeFa(row.newBrandName)
                            var brandId = createdBrands[brandKey]
                            if (brandId == null) {
                                val stored = findLiveBrandByNameN(db, brandKey)
                                if (stored != null) {
                                    brandId = stored
                                } else {
                                    val now = System.currentTimeMillis()
                                    val newBrandId = newId()
                                    db.insertOrThrow(
                                        "brands",
                                        null,
                                        ContentValues().apply {
                                            put("id", newBrandId)
                                            put("name", row.newBrandName.trim())
                                            put("nameN", brandKey)
                                            put("phone", null as String?)
                                            put("repName", null as String?)
                                            put("note", null as String?)
                                            put("createdAt", now)
                                            put("updatedAt", now)
                                            put("deletedAt", null as Long?)
                                        },
                                    )
                                    journal += ImportEntry(
                                        id = newId(),
                                        batchId = batchId,
                                        kind = ImportEntryKind.BrandCreated,
                                        brandId = newBrandId,
                                    )
                                    brandId = newBrandId
                                }
                                createdBrands[brandKey] = brandId
                            }
                            partial = partial.copy(brandId = brandId)
                            partialPresent = partialPresent + ImportFields.BRAND
                            partial = partial.copy(present = partialPresent)
                        }

                        val isNew = row.action == RowAction.New
                        val productId: ID
                        if (isNew) {
                            val now = System.currentTimeMillis()
                            // کمبود کد خودکار فقط همین ردیف را رد می‌کند، نه کل فایل (مثل وب).
                            val productCode = try {
                                if (code.isNotEmpty()) code else nextCode(db)
                            } catch (exhausted: ProductCodeExhaustedException) {
                                counts.failed += 1
                                continue
                            }
                            val product = Product(
                                id = newId(),
                                code = productCode,
                                name = partial.name.trim(),
                                nameN = normalizeFa(partial.name),
                                brandId = partial.brandId,
                                categoryId = null,
                                barcodes = partial.barcodes.map { it.trim() }.filter { it.isNotEmpty() },
                                packLabel = partial.packLabel.trim().ifEmpty { DEFAULT_PACK_LABEL },
                                packSize = maxOf(1, partial.packSize ?: 1),
                                buyPrice = maxOf(0, partial.buyPrice ?: 0),
                                retailPrice = maxOf(0, partial.retailPrice ?: 0),
                                wholesalePrice = partial.wholesalePrice?.let { maxOf(0, it) },
                                minStock = null,
                                note = null,
                                active = true,
                                createdAt = now,
                                updatedAt = now,
                            )
                            db.insertOrThrow("products", null, product.toValues())
                            productId = product.id
                            counts.created += 1
                            journal += ImportEntry(
                                id = newId(),
                                batchId = batchId,
                                kind = ImportEntryKind.ProductCreated,
                                productId = productId,
                            )
                        } else if (row.productId != null) {
                            productId = row.productId
                            val existing = productById(db, productId)
                                ?: throw IllegalStateException("ProductNotFound")
                            val merged = applyImportDraft(existing, partial, System.currentTimeMillis())
                            db.update("products", merged.toUpdateValues(), "id = ?", arrayOf(productId))
                            logPriceChanges(db, productId, existing, merged, merged.updatedAt, IMPORT_REASON)
                            counts.updated += 1
                            val before = beforeValues(existing, partial)
                            val tracked = journaledUpdates[productId]
                            if (tracked == null) {
                                val entryId = newId()
                                val entry = JournaledUpdate(entryId, before)
                                journaledUpdates[productId] = entry
                                insertEntry(db, entryId, batchId, ImportEntryKind.ProductUpdated, productId = productId, before = before)
                            } else {
                                val mergedBefore = mergeBeforeValues(tracked.before, before)
                                if (mergedBefore !== tracked.before) {
                                    tracked.before = mergedBefore
                                    updateEntryBefore(db, tracked.entryId, mergedBefore)
                                }
                            }
                        } else {
                            counts.skipped += 1
                            continue
                        }

                        val quantity = row.quantity
                        val locationId = row.locationId
                        if (quantity != null && locationId != null && (isNew || updateExistingStock)) {
                            val current = levelQty(db, productId, locationId)
                            val delta = quantity.toLong() - current.toLong()
                            if (delta != 0L) {
                                if (delta > Int.MAX_VALUE || delta < Int.MIN_VALUE) {
                                    throw StockOverflowException()
                                }
                                val movement = stock.writeMovementInTransaction(
                                    db,
                                    MovementInput(
                                        productId = productId,
                                        locationId = locationId,
                                        type = if (isNew) MovementType.Initial else MovementType.Adjust,
                                        qty = delta.toInt(),
                                        unitCost = if (partial.has(ImportFields.BUY)) partial.buyPrice else null,
                                        note = IMPORT_REASON,
                                    ),
                                )
                                counts.movements += 1
                                journal += ImportEntry(
                                    id = newId(),
                                    batchId = batchId,
                                    kind = ImportEntryKind.Movement,
                                    movementId = movement.id,
                                    productId = productId,
                                )
                            }
                        }
                    }
                    for (entry in journal) insertEntry(db, entry)
                    Maintenance.prunePriceHistory(db)
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                created += counts.created
                updated += counts.updated
                skipped += counts.skipped
                failed += counts.failed
                movementsWritten += counts.movements
                offset += CHUNK_SIZE
                onProgress(minOf(offset, usable.size), usable.size)
            }
        } catch (error: Throwable) {
            // تراکنش‌های قبلی نشسته‌اند و دفترچه‌شان سالم است؛ همان‌ها را واگردپذیر نگه دار.
            if (created + updated > 0) {
                db.beginTransaction()
                try {
                    recordBatch()
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            hub.reloadAll()
            throw error
        }

        var resultBatchId: ID? = null
        if (created + updated > 0) {
            db.beginTransaction()
            try {
                recordBatch()
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            resultBatchId = batchId
        }
        hub.reloadAll()
        CommitResult(created, updated, skipped, failed, resultBatchId)
    }

    // ------------------------------------------------------------------ تاریخچه و واگرد

    suspend fun listBatches(limit: Int = IMPORT_HISTORY_LIMIT): List<ImportBatch> = withContext(Dispatchers.IO) {
        readBatches(helper.readableDatabase, limit)
    }

    suspend fun previewUndo(batchId: ID): ImportUndoPreview = withContext(Dispatchers.IO) {
        val db = helper.readableDatabase
        val batch = readBatch(db, batchId) ?: throw ImportBatchNotFoundException(batchId)
        val entries = readEntries(db, batchId)
        val plan = planUndo(db, entries)
        ImportUndoPreview(
            batch = batch,
            entries = entries.size,
            created = plan.productDeletes.size,
            updated = plan.restores.size,
            movements = plan.pending.size,
            brands = plan.brandDeletes.size,
            undoableRows = revertibleRows(plan),
            plannedRows = plan.planned,
            blockedRows = plan.blocked,
        )
    }

    suspend fun revertibleRemainders(): List<ImportUndoRemainder> = withContext(Dispatchers.IO) {
        val db = helper.readableDatabase
        val ready = ArrayList<ImportUndoRemainder>()
        for (batch in readBatches(db, IMPORT_HISTORY_LIMIT)) {
            if (batch.undoneAt != null || batch.partialUndoAt == null) continue
            val entries = readEntries(db, batch.id)
            if (entries.isEmpty()) continue
            val plan = planUndo(db, entries)
            // فقط باقی‌مانده‌ای که کامل برمی‌گردد؛ نصفه‌نیمه دفترچه را بی‌دلیل نچرخاند.
            if (plan.blocked.isNotEmpty()) continue
            val rows = revertibleRows(plan)
            if (rows > 0) ready += ImportUndoRemainder(batch, rows)
        }
        ready
    }

    suspend fun undoBatch(batchId: ID): UndoImportResult {
        val result = withContext(Dispatchers.IO) {
            val db = helper.writableDatabase
            db.beginTransaction()
            try {
                val outcome = undoInside(db, batchId)
                db.setTransactionSuccessful()
                outcome
            } finally {
                db.endTransaction()
            }
        }
        hub.reloadAll()
        return result
    }

    private fun undoInside(db: SQLiteDatabase, batchId: ID): UndoImportResult {
        val batch = readBatch(db, batchId) ?: throw ImportBatchNotFoundException(batchId)
        if (batch.undoneAt != null) throw ImportAlreadyUndoneException(batchId)
        val entries = readEntries(db, batchId)
        if (entries.isEmpty()) throw ImportNothingToUndoException(batchId)

        val plan = planUndo(db, entries)
        val at = System.currentTimeMillis()

        // همهٔ ردیف‌ها دستی برگشته‌اند (موجودی از فهرست حرکات برگشته، کالا دستی حذف شده):
        // به‌جای «هیچ‌چیز برای برگرداندن نیست» دسته را ببند.
        if (revertibleRows(plan) == 0) {
            if (plan.blocked.isEmpty()) {
                deleteEntries(db, plan.resolved)
                db.update(
                    "imports",
                    ContentValues().apply {
                        put("undoneAt", at)
                        put("updatedAt", at)
                    },
                    "id = ?",
                    arrayOf(batchId),
                )
                return UndoImportResult(batchId, false, 0, 0, 0, 0, 0, emptyList())
            }
            throw ImportUndoBlockedException(plan.blocked)
        }

        for (row in plan.pending) {
            val original = movementById(db, row.movementId) ?: continue
            stock.writeMovementInTransaction(
                db,
                MovementInput(
                    productId = original.productId,
                    locationId = original.locationId,
                    type = when (original.type) {
                        MovementType.TransferIn -> MovementType.TransferOut
                        MovementType.TransferOut -> MovementType.TransferIn
                        else -> original.type
                    },
                    qty = -original.qty,
                    refId = original.refId,
                    undoOf = original.id,
                    note = original.note,
                ),
            )
        }

        var productsRestored = 0
        for (row in plan.restores) {
            val existing = productById(db, row.productId) ?: continue
            val restored = applyBefore(existing, row.before, at)
            db.update("products", restored.toUpdateValues(), "id = ?", arrayOf(row.productId))
            logPriceChanges(db, row.productId, existing, restored, at, IMPORT_UNDO_REASON)
            productsRestored += 1
        }

        var productsDeleted = 0
        for (row in plan.productDeletes) {
            db.update(
                "products",
                ContentValues().apply {
                    put("deletedAt", at)
                    put("updatedAt", at)
                },
                "id = ?",
                arrayOf(row.productId),
            )
            productsDeleted += 1
        }

        var brandsDeleted = 0
        for (row in plan.brandDeletes) {
            db.update(
                "brands",
                ContentValues().apply {
                    put("deletedAt", at)
                    put("updatedAt", at)
                },
                "id = ?",
                arrayOf(row.brandId),
            )
            brandsDeleted += 1
        }

        val cleared = plan.pending.map { it.entryId } +
            plan.restores.map { it.entryId } +
            plan.productDeletes.map { it.entryId } +
            plan.brandDeletes.map { it.entryId } +
            plan.resolved
        deleteEntries(db, cleared)

        if (plan.blocked.isEmpty()) {
            db.update(
                "imports",
                ContentValues().apply {
                    put("undoneAt", at)
                    put("updatedAt", at)
                },
                "id = ?",
                arrayOf(batchId),
            )
        } else {
            db.update(
                "imports",
                ContentValues().apply {
                    put("partialUndoAt", at)
                    put("partialRows", plan.blocked.size)
                    put("updatedAt", at)
                },
                "id = ?",
                arrayOf(batchId),
            )
        }
        Maintenance.prunePriceHistory(db)

        return UndoImportResult(
            batchId = batchId,
            partial = plan.blocked.isNotEmpty(),
            movementsUndone = plan.pending.size,
            productsDeleted = productsDeleted,
            productsRestored = productsRestored,
            brandsDeleted = brandsDeleted,
            rowsLeft = plan.blocked.size,
            blocked = plan.blocked,
        )
    }

    // ------------------------------------------------------------------ نقشهٔ واگرد (فقط خواندنی)

    private class PendingMovement(
        val entryId: ID,
        val movementId: ID,
        val productId: ID,
        val locationId: ID,
        val qty: Int,
        val at: Long,
    )

    private class PlannedRestore(
        val entryId: ID,
        val productId: ID,
        val before: ImportedProductFields,
    )

    private class PlannedDelete(val entryId: ID, val productId: ID)

    private class PlannedBrandDelete(val entryId: ID, val brandId: ID)

    private class UndoPlan {
        val pending = ArrayList<PendingMovement>()
        val restores = ArrayList<PlannedRestore>()
        val productDeletes = ArrayList<PlannedDelete>()
        val brandDeletes = ArrayList<PlannedBrandDelete>()
        val resolved = ArrayList<ID>()
        val planned = ArrayList<ImportUndoPlannedRow>()
        val blocked = ArrayList<ImportUndoBlockedRow>()
    }

    private fun revertibleRows(plan: UndoPlan): Int =
        plan.pending.size + plan.restores.size + plan.productDeletes.size + plan.brandDeletes.size

    private fun planUndo(db: SQLiteDatabase, entries: List<ImportEntry>): UndoPlan {
        val plan = UndoPlan()
        val locationNames = HashMap<ID, String>()
        db.rawQuery("SELECT id, name FROM locations", null).use { cursor ->
            while (cursor.moveToNext()) locationNames[cursor.getString(0)] = cursor.getString(1)
        }

        val products = HashMap<ID, Product>()
        val brands = HashMap<ID, Brand>()
        for (entry in entries) {
            when (entry.kind) {
                ImportEntryKind.BrandCreated -> {
                    val brandId = entry.brandId ?: continue
                    if (!brands.containsKey(brandId)) brandById(db, brandId)?.let { brands[brandId] = it }
                }
                else -> {
                    val productId = entry.productId ?: continue
                    if (!products.containsKey(productId)) productById(db, productId)?.let { products[productId] = it }
                }
            }
        }

        val movementEntries = entries.filter { it.kind == ImportEntryKind.Movement }
        val compensated = HashSet<ID>()
        if (movementEntries.isNotEmpty()) {
            db.rawQuery("SELECT undoOf FROM movements WHERE undoOf IS NOT NULL", null).use { cursor ->
                while (cursor.moveToNext()) compensated += cursor.getString(0)
            }
        }

        val candidates = ArrayList<PendingMovement>()
        for (entry in movementEntries) {
            val movementId = entry.movementId ?: continue
            val movement = movementById(db, movementId)
            if (movement == null || movement.undoOf != null || movementId in compensated) {
                plan.resolved += entry.id
                continue
            }
            val productId = entry.productId ?: movement.productId
            candidates += PendingMovement(entry.id, movementId, productId, movement.locationId, movement.qty, movement.at)
        }
        // ردیف‌هایی که موجودی برمی‌گردانند همیشه جا می‌شوند؛ بقیه بزرگ‌ترین کسر اول.
        candidates.sortWith(
            compareBy<PendingMovement>({ if (it.qty <= 0) 0 else 1 }, { if (it.qty <= 0) 0 else -it.qty }, { it.at }),
        )

        val levels = HashMap<String, Int>()
        for (row in candidates) {
            val key = shelfKey(row.productId, row.locationId)
            val level = levels.getOrPut(key) { levelQty(db, row.productId, row.locationId) }
            if (level.toLong() - row.qty.toLong() < 0L) {
                plan.blocked += ImportUndoBlockedRow(
                    entryId = row.entryId,
                    kind = ImportEntryKind.Movement,
                    targetId = row.productId,
                    name = products[row.productId]?.name,
                    locationId = row.locationId,
                    locationName = locationNames[row.locationId],
                    reason = ImportUndoReason.STOCK_USED,
                    qty = (row.qty.toLong() - level.toLong()).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt(),
                )
                continue
            }
            levels[key] = (level.toLong() - row.qty.toLong()).toInt()
            plan.pending += row
        }

        val plannedDelta = HashMap<ID, Long>()
        for (row in plan.pending) plannedDelta[row.productId] = (plannedDelta[row.productId] ?: 0L) + row.qty.toLong()
        val heldByMovement = plan.blocked
            .filter { it.kind == ImportEntryKind.Movement }
            .map { it.targetId }
            .toSet()

        for (entry in entries) {
            if (entry.kind != ImportEntryKind.ProductCreated) continue
            val productId = entry.productId ?: continue
            val product = products[productId]
            if (product == null || product.deletedAt != null) {
                plan.resolved += entry.id
                continue
            }
            val qty = remainingQty(db, productId, plannedDelta[productId] ?: 0L)
            if (qty != 0L || productId in heldByMovement) {
                plan.blocked += ImportUndoBlockedRow(
                    entryId = entry.id,
                    kind = ImportEntryKind.ProductCreated,
                    targetId = productId,
                    name = product.name,
                    reason = ImportUndoReason.HOLDS_STOCK,
                    qty = qty.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt(),
                )
                continue
            }
            plan.productDeletes += PlannedDelete(entry.id, productId)
        }

        for (entry in entries) {
            if (entry.kind != ImportEntryKind.ProductUpdated) continue
            val before = entry.before ?: continue
            val productId = entry.productId ?: continue
            if (before.has(ImportFields.CODE) && !before.code.isNullOrEmpty()) {
                val holder = productIdByCode(db, before.code)
                if (holder != null && holder != productId) {
                    plan.blocked += ImportUndoBlockedRow(
                        entryId = entry.id,
                        kind = ImportEntryKind.ProductUpdated,
                        targetId = productId,
                        name = products[productId]?.name,
                        reason = ImportUndoReason.CODE_TAKEN,
                        qty = 0,
                    )
                    continue
                }
            }
            plan.restores += PlannedRestore(entry.id, productId, before)
        }

        val deletedProducts = plan.productDeletes.map { it.productId }.toSet()
        for (entry in entries) {
            if (entry.kind != ImportEntryKind.BrandCreated) continue
            val brandId = entry.brandId ?: continue
            val brand = brands[brandId]
            if (brand == null || brand.deletedAt != null) {
                plan.resolved += entry.id
                continue
            }
            val users = brandProductIds(db, brandId)
            if (users.any { it !in deletedProducts }) {
                plan.blocked += ImportUndoBlockedRow(
                    entryId = entry.id,
                    kind = ImportEntryKind.BrandCreated,
                    targetId = brandId,
                    name = brand.name,
                    reason = ImportUndoReason.IN_USE,
                    qty = 0,
                )
                continue
            }
            plan.brandDeletes += PlannedBrandDelete(entry.id, brandId)
        }

        for (row in plan.pending) {
            plan.planned += ImportUndoPlannedRow(
                entryId = row.entryId,
                kind = ImportEntryKind.Movement,
                name = products[row.productId]?.name,
                locationName = locationNames[row.locationId],
                qty = row.qty,
            )
        }
        for (row in plan.productDeletes) {
            plan.planned += ImportUndoPlannedRow(
                entryId = row.entryId,
                kind = ImportEntryKind.ProductCreated,
                name = products[row.productId]?.name,
            )
        }
        for (row in plan.restores) {
            plan.planned += ImportUndoPlannedRow(
                entryId = row.entryId,
                kind = ImportEntryKind.ProductUpdated,
                name = products[row.productId]?.name,
            )
        }
        for (row in plan.brandDeletes) {
            plan.planned += ImportUndoPlannedRow(
                entryId = row.entryId,
                kind = ImportEntryKind.BrandCreated,
                name = brands[row.brandId]?.name,
            )
        }
        val collator = persianCollator()
        plan.planned.sortWith(
            Comparator { a, b ->
                val byName = collator.compare(a.name ?: "", b.name ?: "")
                if (byName != 0) return@Comparator byName
                val byKind = a.kind.wire.compareTo(b.kind.wire)
                if (byKind != 0) return@Comparator byKind
                a.entryId.compareTo(b.entryId)
            },
        )
        return plan
    }

    private fun remainingQty(db: SQLiteDatabase, productId: ID, plannedDelta: Long): Long {
        var sum = 0L
        db.rawQuery("SELECT qty FROM stockLevels WHERE productId = ?", arrayOf(productId)).use { cursor ->
            while (cursor.moveToNext()) sum += cursor.getInt(0)
        }
        return sum - plannedDelta
    }

    // ------------------------------------------------------------------ کمکی‌های SQL

    private class ChunkCounts {
        var created = 0
        var updated = 0
        var skipped = 0
        var failed = 0
        var movements = 0
    }

    private class JournaledUpdate(val entryId: ID, var before: ImportedProductFields)

    private fun recordImportBatch(
        db: SQLiteDatabase,
        id: ID,
        fileName: String?,
        created: Int,
        updated: Int,
        movements: Int,
    ) {
        val at = System.currentTimeMillis()
        db.insertOrThrow(
            "imports",
            null,
            ContentValues().apply {
                put("id", id)
                put("fileName", fileName)
                put("created", created)
                put("updated", updated)
                put("movements", movements)
                put("createdAt", at)
                put("updatedAt", at)
                put("undoneAt", null as Long?)
                put("partialUndoAt", null as Long?)
                put("partialRows", null as Int?)
            },
        )
        val stale = ArrayList<ID>()
        db.rawQuery(
            "SELECT id FROM imports ORDER BY createdAt DESC, rowid DESC LIMIT -1 OFFSET ?",
            arrayOf(IMPORT_HISTORY_LIMIT.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) stale += cursor.getString(0)
        }
        for (old in stale) {
            db.delete("importEntries", "batchId = ?", arrayOf(old))
            db.delete("imports", "id = ?", arrayOf(old))
        }
    }

    private fun insertEntry(db: SQLiteDatabase, entry: ImportEntry) {
        insertEntry(
            db = db,
            id = entry.id,
            batchId = entry.batchId,
            kind = entry.kind,
            productId = entry.productId,
            movementId = entry.movementId,
            brandId = entry.brandId,
            before = entry.before,
        )
    }

    private fun insertEntry(
        db: SQLiteDatabase,
        id: ID,
        batchId: ID,
        kind: ImportEntryKind,
        productId: ID? = null,
        movementId: ID? = null,
        brandId: ID? = null,
        before: ImportedProductFields? = null,
    ) {
        db.insertOrThrow(
            "importEntries",
            null,
            ContentValues().apply {
                put("id", id)
                put("batchId", batchId)
                put("kind", kind.wire)
                put("productId", productId)
                put("movementId", movementId)
                put("brandId", brandId)
                put("beforeJson", before?.let(::fieldsToJson))
            },
        )
    }

    private fun updateEntryBefore(db: SQLiteDatabase, entryId: ID, before: ImportedProductFields) {
        db.update(
            "importEntries",
            ContentValues().apply { put("beforeJson", fieldsToJson(before)) },
            "id = ?",
            arrayOf(entryId),
        )
    }

    private fun deleteEntries(db: SQLiteDatabase, ids: List<ID>) {
        if (ids.isEmpty()) return
        val placeholders = ids.joinToString(",") { "?" }
        db.execSQL("DELETE FROM importEntries WHERE id IN ($placeholders)", ids.toTypedArray())
    }

    private fun readBatches(db: SQLiteDatabase, limit: Int): List<ImportBatch> =
        db.rawQuery(
            "SELECT * FROM imports ORDER BY createdAt DESC, rowid DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.toImportBatch()) } }

    private fun readBatch(db: SQLiteDatabase, id: ID): ImportBatch? =
        db.rawQuery("SELECT * FROM imports WHERE id = ?", arrayOf(id)).use { cursor ->
            if (cursor.moveToFirst()) cursor.toImportBatch() else null
        }

    private fun readEntries(db: SQLiteDatabase, batchId: ID): List<ImportEntry> =
        db.rawQuery("SELECT * FROM importEntries WHERE batchId = ?", arrayOf(batchId)).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val kind = ImportEntryKind.fromWire(cursor.text("kind")) ?: continue
                    add(
                        ImportEntry(
                            id = cursor.text("id"),
                            batchId = cursor.text("batchId"),
                            kind = kind,
                            productId = cursor.optText("productId"),
                            movementId = cursor.optText("movementId"),
                            brandId = cursor.optText("brandId"),
                            before = cursor.optText("beforeJson")?.let(::fieldsFromJson),
                        ),
                    )
                }
            }
        }

    private fun productById(db: SQLiteDatabase, id: ID): Product? =
        db.rawQuery("SELECT * FROM products WHERE id = ?", arrayOf(id)).use { cursor ->
            if (cursor.moveToFirst()) cursor.toProduct() else null
        }

    private fun brandById(db: SQLiteDatabase, id: ID): Brand? =
        db.rawQuery("SELECT * FROM brands WHERE id = ?", arrayOf(id)).use { cursor ->
            if (cursor.moveToFirst()) cursor.toBrand() else null
        }

    private fun findLiveBrandByNameN(db: SQLiteDatabase, nameN: String): ID? =
        db.rawQuery(
            "SELECT id FROM brands WHERE nameN = ? AND deletedAt IS NULL LIMIT 1",
            arrayOf(nameN),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

    private fun movementById(db: SQLiteDatabase, id: ID): Movement? =
        db.rawQuery("SELECT * FROM movements WHERE id = ?", arrayOf(id)).use { cursor ->
            if (cursor.moveToFirst()) cursor.toMovement() else null
        }

    private fun productIdByCode(db: SQLiteDatabase, code: String): ID? =
        db.rawQuery("SELECT id FROM products WHERE code = ? LIMIT 1", arrayOf(code)).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }

    private fun codeTakenByOther(db: SQLiteDatabase, code: String, productId: ID?): Boolean =
        if (productId == null) {
            productIdByCode(db, code) != null
        } else {
            db.rawQuery(
                "SELECT 1 FROM products WHERE code = ? AND id <> ? LIMIT 1",
                arrayOf(code, productId),
            ).use { it.moveToFirst() }
        }

    private fun levelQty(db: SQLiteDatabase, productId: ID, locationId: ID): Int =
        db.rawQuery(
            "SELECT qty FROM stockLevels WHERE productId = ? AND locationId = ?",
            arrayOf(productId, locationId),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }

    private fun brandProductIds(db: SQLiteDatabase, brandId: ID): List<ID> =
        db.rawQuery(
            "SELECT id FROM products WHERE brandId = ? AND deletedAt IS NULL",
            arrayOf(brandId),
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    private fun nextCode(db: SQLiteDatabase): String {
        var no = db.rawQuery("SELECT nextProductNo FROM settings WHERE id = 1", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 1
        }
        while (true) {
            if (no > MAX_PRODUCT_NO) throw ProductCodeExhaustedException()
            val code = "P-" + padStartOrPlain(no, 5)
            if (productIdByCode(db, code) == null) {
                db.update("settings", ContentValues().apply { put("nextProductNo", no + 1) }, "id = 1", null)
                return code
            }
            no += 1
        }
    }

    private fun logPriceChanges(
        db: SQLiteDatabase,
        productId: ID,
        before: Product,
        after: Product,
        at: Long,
        reason: String?,
    ) {
        for ((field, oldValue, newValue) in diffPrices(before, after)) {
            db.insertOrThrow(
                "priceChanges",
                null,
                ContentValues().apply {
                    put("id", newId())
                    put("productId", productId)
                    put("field", field.wire)
                    put("oldValue", oldValue)
                    put("newValue", newValue)
                    put("at", at)
                    put("reason", reason)
                },
            )
        }
    }

    private fun shelfKey(productId: ID, locationId: ID): String = "$productId\u0000$locationId"
}

// ---------------------------------------------------------------------- تبدیل‌های خالص

private fun applyImportDraft(existing: Product, draft: ImportDraft, now: Long): Product {
    val name = if (draft.has(ImportFields.NAME)) draft.name.trim() else existing.name
    val brandId = if (draft.has(ImportFields.BRAND)) draft.brandId else existing.brandId
    val rawCode = if (draft.has(ImportFields.CODE)) draft.code.trim() else existing.code
    val barcodes = if (draft.has(ImportFields.BARCODE)) {
        draft.barcodes.map { it.trim() }.filter { it.isNotEmpty() }
    } else {
        existing.barcodes
    }
    val packLabel = if (draft.has(ImportFields.PACK_LABEL)) {
        draft.packLabel.trim().ifEmpty { DEFAULT_PACK_LABEL }
    } else {
        existing.packLabel
    }
    val packSize = if (draft.has(ImportFields.PACK_SIZE)) {
        maxOf(1, draft.packSize ?: existing.packSize)
    } else {
        existing.packSize
    }
    val buyPrice = if (draft.has(ImportFields.BUY)) {
        maxOf(0, draft.buyPrice ?: existing.buyPrice)
    } else {
        existing.buyPrice
    }
    val retailPrice = if (draft.has(ImportFields.RETAIL)) {
        maxOf(0, draft.retailPrice ?: existing.retailPrice)
    } else {
        existing.retailPrice
    }
    val wholesalePrice = if (draft.has(ImportFields.WHOLESALE)) {
        draft.wholesalePrice?.let { maxOf(0, it) }
    } else {
        existing.wholesalePrice
    }
    return existing.copy(
        code = if (rawCode.isNotEmpty()) rawCode else existing.code,
        name = name,
        brandId = brandId,
        barcodes = barcodes,
        packLabel = packLabel,
        packSize = packSize,
        buyPrice = buyPrice,
        retailPrice = retailPrice,
        wholesalePrice = wholesalePrice,
        nameN = normalizeFa(
            listOfNotNull(name, existing.variant, existing.family).filter { it.isNotBlank() }.joinToString(" "),
        ),
        updatedAt = now,
    )
}

private fun applyBefore(existing: Product, before: ImportedProductFields, now: Long): Product {
    val name = if (before.has(ImportFields.NAME)) (before.name ?: "").trim() else existing.name
    val brandId = if (before.has(ImportFields.BRAND)) before.brandId else existing.brandId
    val rawCode = if (before.has(ImportFields.CODE)) (before.code ?: "").trim() else existing.code
    val barcodes = if (before.has(ImportFields.BARCODE)) {
        (before.barcodes ?: emptyList()).map { it.trim() }.filter { it.isNotEmpty() }
    } else {
        existing.barcodes
    }
    val packLabel = if (before.has(ImportFields.PACK_LABEL)) {
        (before.packLabel ?: "").trim().ifEmpty { DEFAULT_PACK_LABEL }
    } else {
        existing.packLabel
    }
    val packSize = if (before.has(ImportFields.PACK_SIZE)) {
        maxOf(1, before.packSize ?: existing.packSize)
    } else {
        existing.packSize
    }
    val buyPrice = if (before.has(ImportFields.BUY)) {
        maxOf(0, before.buyPrice ?: existing.buyPrice)
    } else {
        existing.buyPrice
    }
    val retailPrice = if (before.has(ImportFields.RETAIL)) {
        maxOf(0, before.retailPrice ?: existing.retailPrice)
    } else {
        existing.retailPrice
    }
    val wholesalePrice = if (before.has(ImportFields.WHOLESALE)) {
        before.wholesalePrice?.let { maxOf(0, it) }
    } else {
        existing.wholesalePrice
    }
    return existing.copy(
        code = if (rawCode.isNotEmpty()) rawCode else existing.code,
        name = name,
        brandId = brandId,
        barcodes = barcodes,
        packLabel = packLabel,
        packSize = packSize,
        buyPrice = buyPrice,
        retailPrice = retailPrice,
        wholesalePrice = wholesalePrice,
        nameN = normalizeFa(
            listOfNotNull(name, existing.variant, existing.family).filter { it.isNotBlank() }.joinToString(" "),
        ),
        updatedAt = now,
    )
}

private fun beforeValues(existing: Product, draft: ImportDraft): ImportedProductFields {
    val present = draft.present.filter { it in BEFORE_FIELDS }.toSet()
    return ImportedProductFields(
        name = if (ImportFields.NAME in present) existing.name else null,
        brandId = if (ImportFields.BRAND in present) existing.brandId else null,
        code = if (ImportFields.CODE in present) existing.code else null,
        barcodes = if (ImportFields.BARCODE in present) existing.barcodes else null,
        packLabel = if (ImportFields.PACK_LABEL in present) existing.packLabel else null,
        packSize = if (ImportFields.PACK_SIZE in present) existing.packSize else null,
        buyPrice = if (ImportFields.BUY in present) existing.buyPrice else null,
        retailPrice = if (ImportFields.RETAIL in present) existing.retailPrice else null,
        wholesalePrice = if (ImportFields.WHOLESALE in present) existing.wholesalePrice else null,
        present = present,
    )
}

/** اولین مقدار اصلی هر فیلد نگه داشته می‌شود؛ فیلد تازه از ردیف‌های بعدی اضافه می‌شود. */
private fun mergeBeforeValues(
    target: ImportedProductFields,
    source: ImportedProductFields,
): ImportedProductFields {
    val added = source.present - target.present
    if (added.isEmpty()) return target
    return ImportedProductFields(
        name = if (ImportFields.NAME in added) source.name else target.name,
        brandId = if (ImportFields.BRAND in added) source.brandId else target.brandId,
        code = if (ImportFields.CODE in added) source.code else target.code,
        barcodes = if (ImportFields.BARCODE in added) source.barcodes else target.barcodes,
        packLabel = if (ImportFields.PACK_LABEL in added) source.packLabel else target.packLabel,
        packSize = if (ImportFields.PACK_SIZE in added) source.packSize else target.packSize,
        buyPrice = if (ImportFields.BUY in added) source.buyPrice else target.buyPrice,
        retailPrice = if (ImportFields.RETAIL in added) source.retailPrice else target.retailPrice,
        wholesalePrice = if (ImportFields.WHOLESALE in added) source.wholesalePrice else target.wholesalePrice,
        present = target.present + added,
    )
}

private fun fieldsToJson(before: ImportedProductFields): String {
    val json = JSONObject()
    val present = JSONArray()
    before.present.sorted().forEach { present.put(it) }
    json.put("present", present)
    if (before.has(ImportFields.NAME)) json.put("name", before.name ?: JSONObject.NULL)
    if (before.has(ImportFields.BRAND)) json.put("brandId", before.brandId ?: JSONObject.NULL)
    if (before.has(ImportFields.CODE)) json.put("code", before.code ?: JSONObject.NULL)
    if (before.has(ImportFields.BARCODE)) {
        json.put("barcodes", JSONArray(before.barcodes ?: emptyList<String>()))
    }
    if (before.has(ImportFields.PACK_LABEL)) json.put("packLabel", before.packLabel ?: JSONObject.NULL)
    if (before.has(ImportFields.PACK_SIZE)) json.put("packSize", before.packSize ?: JSONObject.NULL)
    if (before.has(ImportFields.BUY)) json.put("buyPrice", before.buyPrice ?: JSONObject.NULL)
    if (before.has(ImportFields.RETAIL)) json.put("retailPrice", before.retailPrice ?: JSONObject.NULL)
    if (before.has(ImportFields.WHOLESALE)) json.put("wholesalePrice", before.wholesalePrice ?: JSONObject.NULL)
    return json.toString()
}

private fun fieldsFromJson(raw: String): ImportedProductFields? = try {
    val json = JSONObject(raw)
    val presentArr = json.optJSONArray("present") ?: JSONArray()
    val present = HashSet<String>()
    for (i in 0 until presentArr.length()) present += presentArr.optString(i)
    fun optStringOrNull(key: String): String? =
        if (!json.has(key) || json.isNull(key)) null else json.optString(key)
    fun optIntOrNull(key: String): Int? =
        if (!json.has(key) || json.isNull(key)) null else json.optInt(key)
    val barcodes = if (present.contains(ImportFields.BARCODE)) {
        val arr = json.optJSONArray("barcodes") ?: JSONArray()
        buildList<String> { for (i in 0 until arr.length()) add(arr.optString(i)) }
    } else {
        null
    }
    ImportedProductFields(
        name = if (present.contains(ImportFields.NAME)) optStringOrNull("name") else null,
        brandId = if (present.contains(ImportFields.BRAND)) optStringOrNull("brandId") else null,
        code = if (present.contains(ImportFields.CODE)) optStringOrNull("code") else null,
        barcodes = barcodes,
        packLabel = if (present.contains(ImportFields.PACK_LABEL)) optStringOrNull("packLabel") else null,
        packSize = if (present.contains(ImportFields.PACK_SIZE)) optIntOrNull("packSize") else null,
        buyPrice = if (present.contains(ImportFields.BUY)) optIntOrNull("buyPrice") else null,
        retailPrice = if (present.contains(ImportFields.RETAIL)) optIntOrNull("retailPrice") else null,
        wholesalePrice = if (present.contains(ImportFields.WHOLESALE)) optIntOrNull("wholesalePrice") else null,
        present = present,
    )
} catch (error: Throwable) {
    null
}

internal fun android.database.Cursor.toImportBatch(): ImportBatch = ImportBatch(
    id = text("id"),
    fileName = optText("fileName"),
    created = getInt(getColumnIndexOrThrow("created")),
    updated = getInt(getColumnIndexOrThrow("updated")),
    movements = getInt(getColumnIndexOrThrow("movements")),
    createdAt = getLong(getColumnIndexOrThrow("createdAt")),
    updatedAt = getLong(getColumnIndexOrThrow("updatedAt")),
    undoneAt = if (isNull(getColumnIndexOrThrow("undoneAt"))) null else getLong(getColumnIndexOrThrow("undoneAt")),
    partialUndoAt = if (isNull(getColumnIndexOrThrow("partialUndoAt"))) null else getLong(getColumnIndexOrThrow("partialUndoAt")),
    partialRows = if (isNull(getColumnIndexOrThrow("partialRows"))) null else getInt(getColumnIndexOrThrow("partialRows")),
)

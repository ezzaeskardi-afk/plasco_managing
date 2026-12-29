package ir.plasco.managing.model

/** نگاشت ستون‌های یک فایل که قبلاً دیده شده؛ دفعهٔ بعد خودکار انتخاب می‌شود. */
data class SavedImportMapping(
    val signature: String,
    val headers: List<String>,
    val map: Map<String, String>,
    val mode: String,
    val label: String? = null,
    val usedAt: Long,
)

/** یک فایل واردشده که هنوز (کامل یا قسمتی) قابل واگرد است. */
data class ImportBatch(
    val id: ID,
    val fileName: String? = null,
    val created: Int,
    val updated: Int,
    val movements: Int,
    val createdAt: Long,
    val updatedAt: Long,
    val undoneAt: Long? = null,
    val partialUndoAt: Long? = null,
    val partialRows: Int? = null,
)

/**
 * مقدارهای قبلیِ فیلدهایی که یک واردکردن روی کالای موجود نوشته؛ فقط فیلدهای
 * موجود در `present` در واگرد برگردانده می‌شوند (حتی اگر مقدارشان null باشد).
 */
data class ImportedProductFields(
    val name: String? = null,
    val brandId: ID? = null,
    val code: String? = null,
    val barcodes: List<String>? = null,
    val packLabel: String? = null,
    val packSize: Int? = null,
    val buyPrice: Int? = null,
    val retailPrice: Int? = null,
    val wholesalePrice: Int? = null,
    val present: Set<String> = emptySet(),
) {
    fun has(field: String): Boolean = field in present
}

enum class ImportEntryKind(val wire: String) {
    ProductCreated("product-created"),
    ProductUpdated("product-updated"),
    Movement("movement"),
    BrandCreated("brand-created");

    companion object {
        fun fromWire(wire: String): ImportEntryKind? = entries.firstOrNull { it.wire == wire }
    }
}

data class ImportEntry(
    val id: ID,
    val batchId: ID,
    val kind: ImportEntryKind,
    val productId: ID? = null,
    val movementId: ID? = null,
    val brandId: ID? = null,
    val before: ImportedProductFields? = null,
)

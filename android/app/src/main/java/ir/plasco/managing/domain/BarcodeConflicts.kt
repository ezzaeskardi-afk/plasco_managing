package ir.plasco.managing.domain

import ir.plasco.managing.model.ID
import ir.plasco.managing.model.Product

/**
 * One barcode may only point at one live product. Two devices can each assign
 * the same code to a different product; if both keep it, scanning is a coin
 * toss. The rule matches the web exactly: the smallest product id owns the
 * barcode, every other claimant loses it and gets `max(updatedAt) + 1`, so both
 * devices converge even when they merge each other's files.
 */
data class BarcodeResolution(
    /** Product id -> its new barcode list. Only products that changed appear. */
    val barcodes: Map<ID, List<String>>,
    /** Product id -> the raised timestamp, for every product in [barcodes]. */
    val updatedAt: Map<ID, Long>,
    /** Duplicates removed, including a barcode repeated inside one product. */
    val conflicts: Int,
)

fun resolveBarcodeConflicts(products: List<Product>): BarcodeResolution {
    val live = products.filter { it.deletedAt == null }.sortedBy { it.id }
    val barcodes = live.associate { it.id to it.barcodes.toMutableList() }.toMutableMap()
    val original = live.associate { it.id to it.updatedAt }
    val stamps = live.associate { it.id to it.updatedAt }.toMutableMap()
    val changed = HashSet<ID>()
    var conflicts = 0

    // Duplicates inside one row are not a cross-device conflict, but the web
    // removes them in the same pass and counts them.
    for (product in live) {
        val row = barcodes.getValue(product.id)
        val unique = row.distinct()
        if (unique.size != row.size) {
            conflicts += row.size - unique.size
            row.clear()
            row.addAll(unique)
            changed += product.id
        }
    }

    val claims = LinkedHashMap<String, MutableList<ID>>()
    for (product in live) {
        for (barcode in barcodes.getValue(product.id)) {
            claims.getOrPut(barcode) { ArrayList() }.add(product.id)
        }
    }

    for ((barcode, claimants) in claims) {
        if (claimants.size < 2) continue
        // Snapshot timestamps before any loser is bumped so the result does not
        // depend on barcode iteration order; the web follows the same rule.
        val maxAt = claimants.maxOf { original.getValue(it) }
        // `live` is id-sorted, and claims preserve that order, so the first
        // claimant is always the smallest id.
        for (loser in claimants.drop(1)) {
            val row = barcodes.getValue(loser)
            if (row.remove(barcode)) {
                conflicts += 1
                stamps[loser] = maxOf(stamps.getValue(loser), maxAt + 1)
                changed += loser
            }
        }
    }

    return BarcodeResolution(
        barcodes = changed.associateWith { barcodes.getValue(it).toList() },
        updatedAt = changed.associateWith { stamps.getValue(it) },
        conflicts = conflicts,
    )
}

package ir.plasco.managing.data

import android.database.sqlite.SQLiteDatabase

/**
 * The web caps its price history at the same 50,000 rows
 * (`src/db/maintenance.ts`). Without this, a shop that edits prices every day
 * would grow the backup forever; the oldest rows are the ones that matter
 * least, and a change is still logged for every edit.
 */
object Maintenance {

    const val PRICE_HISTORY_LIMIT = 50_000

    fun prunePriceHistory(db: SQLiteDatabase, keep: Int = PRICE_HISTORY_LIMIT): Int {
        if (keep < 0) return 0
        val count = db.rawQuery("SELECT COUNT(*) FROM priceChanges", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else 0L
        }
        if (count <= keep) return 0
        val excess = count - keep
        // Keep the newest `keep` rows; ties broken by rowid so a burst of edits
        // in the same millisecond still prunes a predictable number.
        db.execSQL(
            "DELETE FROM priceChanges WHERE id IN (" +
                "SELECT id FROM priceChanges ORDER BY at DESC, rowid DESC LIMIT ? OFFSET ?)",
            arrayOf<Any>(excess, keep),
        )
        return excess.toInt()
    }
}

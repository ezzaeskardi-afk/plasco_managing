package ir.plasco.managing.data

import android.annotation.SuppressLint
import android.content.Context
import org.json.JSONObject

/** Counts typed into a stock-take but not applied yet. */
data class StockTakeDraft(
    val locationId: String,
    val resumeId: String?,
    val counts: Map<String, String>,
)

/**
 * In-progress stock-take counts used to live only in Compose state, so a
 * process kill or a low-memory restart silently threw away an afternoon of
 * counting. They are saved as one JSON string in SharedPreferences (not in the
 * database or a backup): this is device-local scratch work, and writing it per
 * keystroke would be noisy. The screen debounces saves and clears the draft
 * when counts are applied or explicitly discarded.
 */
class StockTakeDrafts(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("plasco-stocktake-draft", Context.MODE_PRIVATE)

    fun read(): StockTakeDraft? = runCatching {
        val raw = prefs.getString(KEY, null) ?: return null
        val json = JSONObject(raw)
        val locationId = json.optString("locationId")
        if (locationId.isEmpty()) return null
        val countsJson = json.optJSONObject("counts") ?: JSONObject()
        val counts = LinkedHashMap<String, String>()
        val keys = countsJson.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = countsJson.optString(key)
            if (value.isNotEmpty()) counts[key] = value
        }
        StockTakeDraft(
            locationId = locationId,
            resumeId = json.optString("resumeId").takeIf { it.isNotEmpty() },
            counts = counts,
        )
    }.getOrNull()

    @SuppressLint("UseKtx")
    fun write(draft: StockTakeDraft) {
        val counts = JSONObject()
        for ((productId, text) in draft.counts) {
            if (text.isNotBlank()) counts.put(productId, text)
        }
        val json = JSONObject()
            .put("locationId", draft.locationId)
            .put("resumeId", draft.resumeId ?: "")
            .put("counts", counts)
        prefs.edit().putString(KEY, json.toString()).apply()
    }

    @SuppressLint("UseKtx")
    fun clear() {
        prefs.edit().remove(KEY).apply()
    }

    /**
     * مثل [clear] ولی منتظر می‌ماند تا حذف روی دیسک هم نوشته شود. مسیر بازیابی
     * بکاپ و بازنشانی داده از این استفاده می‌کند تا اگر پردازه بلافاصله بعد از
     * ثبت دادهٔ تازه بسته شد، پیش‌نویس قدیمی دوباره زنده نشود.
     */
    // commit به‌جای apply عمدی است: مسیر بازیابی/بازنشانی باید پیش از ادامه
    // مطمئن باشد حذف روی دیسک هم نشسته، نه فقط در حافظهٔ همین پردازه.
    @SuppressLint("UseKtx", "ApplySharedPref")
    fun clearSync() {
        prefs.edit().remove(KEY).commit()
    }

    private companion object {
        const val KEY = "draft"
    }
}

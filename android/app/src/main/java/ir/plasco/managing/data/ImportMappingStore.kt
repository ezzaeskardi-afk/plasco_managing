package ir.plasco.managing.data

import android.content.Context
import ir.plasco.managing.model.SavedImportMapping
import org.json.JSONArray
import org.json.JSONObject

/**
 * حافظهٔ نگاشت ستون‌ها — همان `mappingMemory.ts` نسخهٔ وب: بیست نگاشت آخر
 * (امضای سرصفحه‌ها، ستون‌های هر فیلد و حالت) در SharedPreferences می‌مانند تا
 * فهرست بعدی همان شرکت با ستون‌های از قبل انتخاب‌شده باز شود.
 */
class ImportMappingStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("plasco-import-mappings", Context.MODE_PRIVATE)

    fun findSaved(headers: List<String>): SavedImportMapping? {
        val signature = importSignature(headers)
        if (signature.isEmpty()) return null
        return read().firstOrNull { it.signature == signature }
    }

    fun remember(headers: List<String>, map: Map<String, String>, mode: ImportMode, label: String?) {
        val signature = importSignature(headers)
        if (signature.isEmpty()) return
        val cleanMap = LinkedHashMap<String, String>()
        for (field in ImportFields.ALL) {
            val header = map[field]
            if (!header.isNullOrEmpty()) cleanMap[field] = header
        }
        val entry = SavedImportMapping(
            signature = signature,
            headers = headers,
            map = cleanMap,
            mode = mode.wire,
            label = label,
            usedAt = System.currentTimeMillis(),
        )
        val next = (listOf(entry) + read().filter { it.signature != signature }).take(MAX_MAPPINGS)
        write(next)
    }

    private fun read(): List<SavedImportMapping> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val sig = obj.optString("signature")
                    if (sig.isEmpty()) continue
                    val headersArr = obj.optJSONArray("headers") ?: JSONArray()
                    val headers = buildList {
                        for (h in 0 until headersArr.length()) add(headersArr.optString(h))
                    }
                    val mapObj = obj.optJSONObject("map") ?: JSONObject()
                    val map = LinkedHashMap<String, String>()
                    for (field in ImportFields.ALL) {
                        val header = mapObj.optString(field)
                        if (header.isNotEmpty()) map[field] = header
                    }
                    add(
                        SavedImportMapping(
                            signature = sig,
                            headers = headers,
                            map = map,
                            mode = ImportMode.fromWire(obj.optString("mode")).wire,
                            label = if (obj.has("label") && !obj.isNull("label")) obj.optString("label") else null,
                            usedAt = obj.optLong("usedAt", 0L),
                        ),
                    )
                }
            }
        } catch (error: Throwable) {
            emptyList()
        }
    }

    private fun write(entries: List<SavedImportMapping>) {
        val array = JSONArray()
        for (entry in entries) {
            val obj = JSONObject()
            obj.put("signature", entry.signature)
            obj.put("headers", JSONArray(entry.headers))
            val mapObj = JSONObject()
            for ((field, header) in entry.map) mapObj.put(field, header)
            obj.put("map", mapObj)
            obj.put("mode", entry.mode)
            obj.put("label", entry.label ?: JSONObject.NULL)
            obj.put("usedAt", entry.usedAt)
            array.put(obj)
        }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    private companion object {
        const val KEY = "mappings"
        const val MAX_MAPPINGS = 20
    }
}

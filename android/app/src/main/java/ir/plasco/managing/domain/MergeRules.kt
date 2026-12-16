package ir.plasco.managing.domain

/**
 * Deterministic merge rules shared with the web (`src/db/backup.ts`).
 *
 * Newer `updatedAt` wins. Equal timestamps used to leave whichever row happened
 * to be local, so two phones merging each other's files could end up with
 * different data. A canonical JSON comparison makes the larger row win on every
 * device. Rows without `updatedAt` (price changes, stock-take items) use the
 * same comparison alone.
 */
object MergeRules {

    fun incomingWins(existing: Map<String, Any?>, incoming: Map<String, Any?>): Boolean {
        val before = (existing["updatedAt"] as? Number)?.toLong() ?: 0L
        val after = (incoming["updatedAt"] as? Number)?.toLong() ?: 0L
        if (before != after) return after > before
        return canonical(incoming) > canonical(existing)
    }

    /** Stable JSON: object keys sorted, numbers without a fake decimal part. */
    fun canonical(value: Any?): String = when (value) {
        null -> "null"
        is String -> quote(value)
        is Boolean -> value.toString()
        is Number -> number(value)
        is Map<*, *> -> value.entries
            .filter { it.key != null && it.value !== Unit }
            .map { it.key.toString() to it.value }
            .sortedBy { it.first }
            .joinToString(prefix = "{", separator = ",", postfix = "}") { (key, item) ->
                quote(key) + ":" + canonical(item)
            }
        is Iterable<*> -> value.joinToString(prefix = "[", separator = ",", postfix = "]") { canonical(it) }
        is Array<*> -> value.joinToString(prefix = "[", separator = ",", postfix = "]") { canonical(it) }
        else -> quote(value.toString())
    }

    private fun number(value: Number): String {
        val asDouble = value.toDouble()
        val asLong = value.toLong()
        // JSON.stringify(1.0) is "1", not Kotlin's "1.0".
        return if (asDouble == asLong.toDouble()) asLong.toString() else value.toString()
    }

    private fun quote(text: String): String = buildString(text.length + 2) {
        append('"')
        for (char in text) {
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char < ' ') append("\\u%04x".format(char.code)) else append(char)
            }
        }
        append('"')
    }
}

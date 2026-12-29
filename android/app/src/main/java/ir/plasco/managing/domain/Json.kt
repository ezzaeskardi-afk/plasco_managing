package ir.plasco.managing.domain

/**
 * A small, strict JSON reader for the tiny manifest fetched from the update
 * site. The app writes JSON with `org.json` at runtime, but that class is only
 * a throwing stub in local JVM tests; keeping the update manifest parser pure
 * Kotlin lets the validation rules be unit-tested for real without adding a
 * dependency. Supports what the manifest schema needs: objects, arrays,
 * strings, numbers, booleans and null.
 */
object Json {

    class ParseException(message: String) : Exception(message)

    private const val MAX_DEPTH = 32

    fun parse(text: String): Any? {
        // یک BOM ابتدای فایل (که ویرایشگرهای ویندوز گاهی اضافه می‌کنند) نباید
        // خواندن مانیفست را خراب کند؛ بقیهٔ متن همچنان سخت‌گیرانه خوانده می‌شود.
        val source = if (text.isNotEmpty() && text[0] == '\uFEFF') text.substring(1) else text
        return Reader(source).document()
    }

    private class Reader(private val text: String) {
        private var pos = 0

        fun document(): Any? {
            skipWhitespace()
            val value = value(0)
            skipWhitespace()
            if (pos != text.length) fail("Unexpected trailing characters")
            return value
        }

        private fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH) fail("JSON is nested too deeply")
            skipWhitespace()
            if (pos >= text.length) fail("Unexpected end of input")
            return when (text[pos]) {
                '{' -> obj(depth)
                '[' -> array(depth)
                '"' -> string()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                '-', in '0'..'9' -> number()
                else -> fail("Unexpected character '${text[pos]}'")
            }
        }

        private fun obj(depth: Int): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') fail("Expected a string key")
                val key = string()
                skipWhitespace()
                if (peek() != ':') fail("Expected ':'")
                pos++
                map[key] = value(depth + 1)
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> fail("Expected ',' or '}'")
                }
            }
        }

        private fun array(depth: Int): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(value(depth + 1))
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> fail("Expected ',' or ']'")
                }
            }
        }

        private fun string(): String {
            if (peek() != '"') fail("Expected a string")
            pos++
            val out = StringBuilder()
            while (true) {
                if (pos >= text.length) fail("Unterminated string")
                val c = text[pos++]
                when {
                    c == '"' -> return out.toString()
                    c == '\\' -> {
                        if (pos >= text.length) fail("Unterminated escape")
                        when (val escaped = text[pos++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (pos + 4 > text.length) fail("Short unicode escape")
                                val hex = text.substring(pos, pos + 4)
                                if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                                    fail("Bad unicode escape")
                                }
                                out.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> fail("Bad escape '\\$escaped'")
                        }
                    }
                    c < ' ' -> fail("Control character in string")
                    else -> out.append(c)
                }
            }
        }

        private fun number(): Any {
            val start = pos
            if (peek() == '-') pos++
            if (pos >= text.length) fail("Invalid number")
            when (text[pos]) {
                '0' -> {
                    pos++
                    if (peek() in '0'..'9') fail("Leading zeros are not allowed")
                }
                in '1'..'9' -> while (peek() in '0'..'9') pos++
                else -> fail("Invalid number")
            }
            var isInteger = true
            if (peek() == '.') {
                isInteger = false
                pos++
                if (peek() !in '0'..'9') fail("Invalid fraction")
                while (peek() in '0'..'9') pos++
            }
            if (peek() == 'e' || peek() == 'E') {
                isInteger = false
                pos++
                if (peek() == '+' || peek() == '-') pos++
                if (peek() !in '0'..'9') fail("Invalid exponent")
                while (peek() in '0'..'9') pos++
            }
            val raw = text.substring(start, pos)
            if (isInteger) {
                raw.toLongOrNull()?.let { return it }
            }
            val number = raw.toDoubleOrNull() ?: fail("Invalid number")
            if (!number.isFinite()) fail("Number out of range")
            return number
        }

        private fun literal(word: String, value: Any?): Any? {
            if (!text.startsWith(word, pos)) fail("Unexpected token")
            pos += word.length
            return value
        }

        private fun skipWhitespace() {
            while (pos < text.length) {
                when (text[pos]) {
                    ' ', '\t', '\n', '\r' -> pos++
                    else -> return
                }
            }
        }

        private fun peek(): Char = if (pos < text.length) text[pos] else '\u0000'

        private fun fail(message: String): Nothing = throw ParseException("$message at offset $pos")
    }
}

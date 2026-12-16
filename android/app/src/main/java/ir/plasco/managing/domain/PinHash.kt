package ir.plasco.managing.domain

import java.security.MessageDigest

/**
 * The same casual PIN hash the web app stores (`settings-context.ts`).
 *
 * A secure browser writes `sha256("plasco-pin:" + pin)` as lowercase hex; a
 * browser opened over plain HTTP (no `crypto.subtle`) writes the DJB2 fallback
 * `fallback-<hex>`. Android must accept both, because a backup may have been
 * made on either origin, and it must write the same shapes back so the web can
 * still unlock the same PIN.
 */
object PinHash {

    fun sha256(pin: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("plasco-pin:$pin".toByteArray(Charsets.UTF_8))
        // Hand-rolled hex: `%x`.format is locale-sensitive on some devices and
        // the web stores plain lowercase ASCII.
        val hex = "0123456789abcdef"
        return buildString(digest.size * 2) {
            for (byte in digest) {
                val value = byte.toInt() and 0xFF
                append(hex[value ushr 4])
                append(hex[value and 0x0F])
            }
        }
    }

    fun fallback(pin: String): String {
        val input = "plasco-pin:$pin"
        var hash = 5381
        for (char in input) {
            // JS numbers are 32-bit signed after `| 0`; Kotlin Int overflows the
            // same way, so the stored unsigned hex matches byte for byte.
            hash = (hash shl 5) + hash + char.code
        }
        return "fallback-" + hash.toUInt().toString(16)
    }

    /** Both shapes are checked so a PIN saved on either origin keeps working. */
    fun verify(pin: String, stored: String?): Boolean {
        if (stored.isNullOrEmpty()) return false
        return fallback(pin) == stored || sha256(pin) == stored
    }
}

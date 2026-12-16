package ir.plasco.managing.data

import ir.plasco.managing.domain.PinHash
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Session state for the cost lock. The PIN hash lives in settings (and travels
 * in backups); "unlocked" is deliberately memory-only and is dropped when the
 * app leaves the foreground, so a helper who picks the phone up again sees the
 * hidden costs. This is UI privacy, not cryptographic security.
 */
class CostLock {

    private val _unlocked = MutableStateFlow(false)
    val unlocked: StateFlow<Boolean> = _unlocked.asStateFlow()

    fun unlock(pin: String, storedHash: String?): Boolean {
        val ok = PinHash.verify(pin, storedHash)
        if (ok) _unlocked.value = true
        return ok
    }

    fun lock() {
        _unlocked.value = false
    }
}

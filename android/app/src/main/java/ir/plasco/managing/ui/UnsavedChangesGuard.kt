package ir.plasco.managing.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Blocks a bottom-bar tab switch while the open screen has unsaved edits.
 * The screen that owns the edits activates the guard; the shell asks before
 * leaving (the web blocks navigation the same way for the product form).
 */
class UnsavedChangesGuard {
    var active by mutableStateOf(false)
        private set
    var title by mutableStateOf("")
        private set
    var body by mutableStateOf("")
        private set
    var confirmLabel by mutableStateOf("")
        private set
    var dismissLabel by mutableStateOf("")
        private set

    fun activate(title: String, body: String, confirmLabel: String, dismissLabel: String) {
        this.title = title
        this.body = body
        this.confirmLabel = confirmLabel
        this.dismissLabel = dismissLabel
        active = true
    }

    fun deactivate() {
        active = false
    }
}

val LocalUnsavedChangesGuard = staticCompositionLocalOf<UnsavedChangesGuard?> { null }

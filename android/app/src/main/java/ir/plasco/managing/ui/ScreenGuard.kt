package ir.plasco.managing.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * قرارداد مشترک «خروج امن» برای صفحه‌ها: هم تغییر ذخیره‌نشده و هم کار در حال
 * انجام. نوار پایین (AppRoot) و دکمه/بکِ خود صفحه هر دو از همین حالت می‌پرسند:
 * تا وقتی مشغول است هیچ خروجی مجاز نیست، و وقتی تغییر ذخیره‌نشده هست اول پرسش
 * «دور بریزم؟» می‌آید (همان رفتار `useBlocker` + `beforeunload` نسخهٔ وب).
 */
class ScreenGuard {
    var dirty by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var title by mutableStateOf("")
        private set
    var body by mutableStateOf("")
        private set
    var confirmLabel by mutableStateOf("")
        private set
    var dismissLabel by mutableStateOf("")
        private set

    /** صاحب فعلی؛ صفحهٔ در حال خروجِ انیمیشن نباید وضعیت صفحهٔ تازه را پاک کند. */
    private var owner: Any? = null
    private var onDiscard: (() -> Unit)? = null

    val blocked: Boolean get() = dirty || busy

    fun bind(
        owner: Any,
        dirty: Boolean,
        busy: Boolean,
        title: String = "",
        body: String = "",
        confirmLabel: String = "",
        dismissLabel: String = "",
        onDiscard: (() -> Unit)? = null,
    ) {
        this.owner = owner
        this.busy = busy
        if (dirty) {
            this.title = title
            this.body = body
            this.confirmLabel = confirmLabel
            this.dismissLabel = dismissLabel
            this.onDiscard = onDiscard
        } else {
            this.onDiscard = null
        }
        this.dirty = dirty
    }

    fun unbind(owner: Any) {
        if (this.owner !== owner) return
        this.owner = null
        dirty = false
        busy = false
        onDiscard = null
    }

    /** فقط بعد از تأیید «دور بریز و برو» صدا زده می‌شود؛ سپس مقصد می‌آید. */
    fun discard() {
        val hook = onDiscard
        dirty = false
        onDiscard = null
        hook?.invoke()
    }

    fun clear() {
        val current = owner
        if (current != null) unbind(current) else {
            dirty = false
            busy = false
            onDiscard = null
        }
    }
}

/**
 * صفحه وضعیت خود را با guard پوسته یکی می‌کند. `onDiscard` وقتی اجرا می‌شود که
 * کاربر خروج از نوار پایین را با «دور بریز و برو» تأیید کند تا صفحه هم دادهٔ
 * نیمه‌کارهٔ خود (مثل شمارش‌ها یا فایل عکس موقت) را پاک کند.
 *
 * `SideEffect` فقط مقادیر را تازه نگه می‌دارد؛ `DisposableEffect` با کلید ثابت
 * (guard و owner) فقط وقتی صفحه واقعاً از ترکیب بیرون می‌رود unbind می‌کند تا
 * تغییر dirty/busy وسط کار باعث نبند/بازبستن بی‌مورد نشود.
 */
@Composable
fun BindScreenGuard(
    guard: ScreenGuard?,
    dirty: Boolean = false,
    busy: Boolean = false,
    dirtyTitle: String = "",
    dirtyBody: String = "",
    discardLabel: String = "",
    keepLabel: String = "",
    onDiscard: (() -> Unit)? = null,
) {
    val owner = remember { Any() }
    val latestDiscard = rememberUpdatedState(onDiscard)
    SideEffect {
        guard?.bind(
            owner = owner,
            dirty = dirty,
            busy = busy,
            title = dirtyTitle,
            body = dirtyBody,
            confirmLabel = discardLabel,
            dismissLabel = keepLabel,
            onDiscard = { latestDiscard.value?.invoke() },
        )
    }
    DisposableEffect(guard, owner) {
        onDispose { guard?.unbind(owner) }
    }
}

val LocalScreenGuard = staticCompositionLocalOf<ScreenGuard?> { null }

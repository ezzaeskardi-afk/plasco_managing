package ir.plasco.managing.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * وضعیت کارهای صفحهٔ «داده‌ها» (بکاپ، بازیابی، دیالوگ‌های تأیید) بیرون از
 * ترکیب صفحه نگه داشته می‌شود: کارها با scope برنامه انجام می‌شوند، پس اگر
 * صفحه وسط کار بچرخد یا بازسازی شود نباید صفحهٔ تازه خود را «بی‌کار» ببیند،
 * دکمه‌ها را باز کند، یا فایل موقتِ عملیات جاری را بازمانده حساب کند.
 */
data class DataOpsState(
    val busy: Boolean = false,
    val pendingPath: String? = null,
    val pendingProducts: Int = 0,
    val pendingPhotos: Int = 0,
    val pendingMovements: Int = 0,
    val pendingPassword: String? = null,
    val lockedPath: String? = null,
    val passwordError: String? = null,
    val lastResult: String? = null,
)

class DataOps {
    private val _state = MutableStateFlow(DataOpsState())
    val state: StateFlow<DataOpsState> = _state.asStateFlow()

    /**
     * فایل‌های موقتِ عملیات در جریان. فقط روی ترد اصلی (scope برنامه و رویدادهای
     * صفحه) دست می‌خورند؛ پاک‌کردن بازمانده‌ها این‌ها را نگه می‌دارد.
     */
    val activeTempPaths = mutableSetOf<String>()

    fun update(transform: (DataOpsState) -> DataOpsState) {
        _state.update(transform)
    }
}

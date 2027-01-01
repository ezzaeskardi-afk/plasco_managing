package ir.plasco.managing.data

import ir.plasco.managing.model.SavedImportMapping
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ImportStep { Map, Review, Done }

/**
 * جلسهٔ واردکردن فایل اکسل (از انتخاب فایل تا گزارش پایان). مثل دیالوگ‌های
 * بازیابی در `DataOps` بیرون از ترکیب صفحه نگه داشته می‌شود تا چرخش گوشی یا
 * بازسازی صفحه، نقشهٔ ستون‌ها، نگاه اول و نتیجه را از دست ندهد.
 */
data class ImportSession(
    val fileName: String,
    val headers: List<String>,
    val rows: List<Map<String, String>>,
    val map: Map<String, String>,
    val mode: ImportMode,
    val context: ImportContext,
    val defaultLocationId: String?,
    val restored: SavedImportMapping?,
    val prepared: List<PreparedRow>,
    val step: ImportStep,
    val updateExistingStock: Boolean = false,
    val progress: Int = 0,
    val result: CommitResult? = null,
)

/**
 * وضعیت کارهای صفحهٔ «داده‌ها» (بکاپ، بازیابی، اکسل، دیالوگ‌های تأیید) بیرون از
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
    /** رمز بکاپِ در حال گرفتن؛ فقط در حافظه می‌ماند و در SavedState ذخیره نمی‌شود. */
    val exportPassword: String? = null,
    val lockedPath: String? = null,
    val passwordError: String? = null,
    val lastResult: String? = null,
    val importSession: ImportSession? = null,
    val undoDialog: ImportUndoPreview? = null,
    /** با هر واردکردن/واگرد عوض می‌شود تا فهرست تاریخچه دوباره خوانده شود. */
    val historyVersion: Int = 0,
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

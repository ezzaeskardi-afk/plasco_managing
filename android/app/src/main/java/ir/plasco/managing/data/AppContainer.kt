package ir.plasco.managing.data

import android.content.Context
import android.database.sqlite.SQLiteException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import java.io.File

/**
 * همهٔ سرویس‌های برنامه در یک جا. عمداً بدون کتابخانهٔ تزریق وابستگی:
 * برنامهٔ یک‌نفره، ساختار ساده‌تر بهتر است.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val db: PlascoDb = PlascoDb(appContext)
    val hub: DataHub = DataHub(db)
    val stock: StockRepo = StockRepo(db, hub)
    val products: ProductRepo = ProductRepo(db, hub, stock)
    val photos: PhotoStore = PhotoStore(db, hub)
    val drafts: StockTakeDrafts = StockTakeDrafts(appContext)
    val photoDrafts: PhotoDraftStore = PhotoDraftStore(File(appContext.cacheDir, "product-photo-drafts"))
    val labels: LabelRepo = LabelRepo(db, hub) { id -> drafts.read()?.locationId == id }
    val settings: SettingsRepo = SettingsRepo(db, hub)
    val backup: BackupRepo = BackupRepo(db, hub, stock)
    val importRepo: ImportRepo = ImportRepo(db, hub, stock)
    val exportRepo: ExportRepo = ExportRepo(db)
    val importMappings: ImportMappingStore = ImportMappingStore(appContext)
    val dataOps: DataOps = DataOps()
    val costLock: CostLock = CostLock()

    /**
     * کارهای نوشتنیِ مهم (ثبت حرکت، ذخیرهٔ کالا، بکاپ/بازیابی، ثبت شمارش)
     * نباید با ترک صفحه یا از بین رفتن scope ترکیب وسط کار لغو شوند. این scope
     * تا پایان عمر برنامه زنده است و روی ترد اصلی state را برمی‌گرداند؛ خود
     * مخزن‌ها نوشتن دیسک را روی IO انجام می‌دهند.
     */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** بررسی نسخهٔ تازه از فایل ثابت سایت و دانلود/نصب APK (گزینهٔ یک). */
    val updater: UpdateManager = UpdateManager(appContext, appScope)

    /** یک بار در شروع برنامه؛ جدول‌ها ساخته و همه‌چیز خوانده می‌شود. */
    suspend fun boot() {
        // Old installs may carry an unbounded history written before the cap;
        // prune on the first open, then writes keep it bounded.
        withContext(Dispatchers.IO) { Maintenance.prunePriceHistory(db.writableDatabase) }
        hub.reloadAll()
    }

    /**
     * Only a database that cannot be opened safely (a newer schema, corruption)
     * offers a reset. A transient boot error must not wipe the shop.
     */
    fun canResetAfterBootFailure(error: Throwable): Boolean =
        error is DatabaseDowngradeException || error is SQLiteException

    /**
     * Device-local drafts outlive the database file: after a replace/merge
     * restore or a factory reset a stock-take count or a pending product photo
     * from the old data could otherwise come back and land on the new data.
     * Only persisted drafts are cleared; callers run this outside those screens.
     */
    suspend fun clearDeviceDrafts() {
        withContext(Dispatchers.IO) { drafts.clearSync() }
        photoDrafts.clearAll()
    }

    /**
     * Guarded factory reset for the boot error screen. The caller confirms that
     * a backup exists; after deletion the next open seeds the default locations
     * and settings, and `boot()` repopulates the in-memory hub.
     */
    suspend fun resetDatabaseAndBoot() {
        withContext(Dispatchers.IO) { db.resetDatabase() }
        clearDeviceDrafts()
        costLock.lock()
        boot()
    }
}

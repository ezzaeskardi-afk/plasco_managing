package ir.plasco.managing.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * عکس انتخاب‌شده ولی ذخیره‌نشدهٔ فرم کالا در فایل کش نگه داشته می‌شود تا از
 * kill شدن پردازه جان سالم به در ببرد؛ ByteArray مستقیم در rememberSaveable
 * نمی‌رود چون یک JPEG ۸۰۰ پیکسلی می‌تواند از سقف Binder حالت ذخیره‌شده بگذرد.
 * هر عملیات دیسکی با Mutex پشت سر هم انجام می‌شود تا «نوشتن» و «پاک‌کردن»
 * پشت‌سرهمِ کاربر هرگز برعکس هم اجرا نشوند.
 */
class PhotoDraftStore(private val dir: File) {
    private val mutex = Mutex()

    private fun fileFor(key: String): File = File(dir, "draft-${safeKey(key)}.bin")

    private fun safeKey(key: String): String = buildString {
        key.forEach { ch ->
            append(if (ch.isLetterOrDigit() || ch == '-' || ch == '_') ch else '_')
        }
    }.ifEmpty { "draft" }

    /** خواندن همگام فقط هنگام ورود به فرم؛ فایل کوچک کش است. */
    fun readSync(key: String): ByteArray? = runCatching {
        val file = fileFor(key)
        if (file.isFile) file.readBytes() else null
    }.getOrNull()

    suspend fun write(key: String, bytes: ByteArray) = mutex.withLock {
        withContext(Dispatchers.IO) {
            dir.mkdirs()
            val target = fileFor(key)
            val temp = File(dir, target.name + ".tmp")
            temp.outputStream().use { out ->
                out.write(bytes)
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (!temp.renameTo(target)) {
                target.delete()
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
            }
        }
    }

    suspend fun clear(key: String) = mutex.withLock {
        withContext(Dispatchers.IO) { deleteDraft(key) }
    }

    /**
     * پاک‌کردن همهٔ پیش‌نویس‌های عکس. بعد از بازیابی بکاپ یا بازنشانی داده‌ها
     * لازم است: عکسِ ذخیره‌نشده متعلق به دادهٔ قبلی است و نباید روی دادهٔ تازه
     * بنشیند. (clearOthers با کلید خالی کار نمی‌کند چون کلید خالی به «draft»
     * نگاشت می‌شود و فایل draft-<key>.bin را نگه می‌دارد.)
     */
    suspend fun clearAll(): Unit = mutex.withLock {
        withContext(Dispatchers.IO) {
            for (file in dir.listFiles().orEmpty()) file.delete()
        }
    }

    /** با شروع فرم برای یک کالا، پیش‌نویس‌های رهاشدهٔ کالاهای قبلی پاک می‌شوند. */
    suspend fun clearOthers(keepKey: String) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val keep = fileFor(keepKey).name
            val keepTmp = "$keep.tmp"
            dir.listFiles()?.forEach { file ->
                if (file.name != keep && file.name != keepTmp) file.delete()
            }
        }
    }

    private fun deleteDraft(key: String) {
        val file = fileFor(key)
        file.delete()
        File(dir, file.name + ".tmp").delete()
    }
}

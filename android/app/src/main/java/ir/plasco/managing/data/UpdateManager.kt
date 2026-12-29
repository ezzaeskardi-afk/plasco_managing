package ir.plasco.managing.data

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import ir.plasco.managing.APP_VERSION
import ir.plasco.managing.domain.UpdateManifest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** نتیجهٔ بررسی نسخه (خودکار یا دکمهٔ «بررسی به‌روزرسانی»). */
sealed interface CheckOutcome {
    data object UpdateFound : CheckOutcome
    data object UpToDate : CheckOutcome
    data object Busy : CheckOutcome
    data class Failed(val failure: UpdateFailure) : CheckOutcome
}

/** دلیل‌های خطا؛ متن فارسی‌شان در لایهٔ رابط (`UpdateDialog.kt`) است. */
enum class UpdateFailure { Network, Server, Manifest, Checksum, Storage, NoInstaller, MissingFile }

sealed interface DownloadState {
    data class Downloading(val downloaded: Long, val total: Long) : DownloadState
    data object Verifying : DownloadState
    data class Ready(val file: File, val permissionGranted: Boolean) : DownloadState
    data class Failed(val failure: UpdateFailure, val canRetry: Boolean) : DownloadState
}

data class UpdateState(
    val autoCheck: Boolean = true,
    val checking: Boolean = false,
    val manifest: UpdateManifest? = null,
    val dialogVisible: Boolean = false,
    val download: DownloadState? = null,
)

/**
 * بررسی و نصب نسخهٔ تازه از داخل خود برنامه (گزینهٔ یک: فایل ثابت
 * `android-update.json` روی همان سایت gh-pages). وضعیت بیرون از ترکیب
 * صفحه نگه داشته می‌شود تا چرخش گوشی یا رفتن به تنظیمات اندروید وسط دانلود و
 * نصب آن را از دست ندهد.
 */
class UpdateManager(
    context: Context,
    private val scope: CoroutineScope,
    private val manifestUrl: String = UPDATE_MANIFEST_URL,
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("plasco", Context.MODE_PRIVATE)
    private val updatesDir: File get() = File(appContext.cacheDir, "updates")

    private val _state = MutableStateFlow(
        UpdateState(autoCheck = prefs.getBoolean(KEY_AUTO_CHECK, true)),
    )
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private var autoCheckStarted = false

    // روی رشتهٔ اصلی بالا/پایین می‌رود ولی رشتهٔ IO هم آن را می‌خواند (پیشرفت و
    // بررسی نسل)، پس باید volatile باشد تا لغو فوراً برای رشتهٔ IO دیده شود.
    @Volatile
    private var downloadGeneration = 0
    private var downloadJob: Job? = null
    private val downloadMutex = Mutex()

    // اتصال دانلود جاری تا «لغو» بتواند read مسدود را همان لحظه بشکند؛ وگرنه
    // دانلود لغوشده تا پایان read timeout (۳۰ ثانیه) قفل Mutex را نگه می‌داشت و
    // شروع دوبارهٔ دانلود پشت آن معطل می‌ماند.
    @Volatile
    private var activeDownloadConnection: HttpURLConnection? = null

    // Cache files from a previous process (killed download, superseded offer)
    // are never trusted. Cleared off the main thread once at boot; downloads
    // and offer cleanups wait for this job first.
    private val cleanupJob = scope.launch(Dispatchers.IO) { clearUpdatesDir() }

    /** یک بار در هر اجرای برنامه، اگر کاربر بررسی خودکار را خاموش نکرده باشد. */
    fun autoCheckIfNeeded() {
        if (autoCheckStarted) return
        autoCheckStarted = true
        if (!_state.value.autoCheck) return
        scope.launch { checkNow() }
    }

    @SuppressLint("UseKtx")
    fun setAutoCheck(enabled: Boolean) {
        if (_state.value.autoCheck == enabled) return
        prefs.edit().putBoolean(KEY_AUTO_CHECK, enabled).apply()
        _state.update { it.copy(autoCheck = enabled) }
        // روشن‌کردن دوباره یعنی همین حالا هم یک بررسی بگذار انجام شود.
        if (enabled) scope.launch { checkNow() }
    }

    /**
     * فایل ثابت نسخه را می‌خواند. اگر نسخهٔ تازه‌تر بود، دیالوگ پیشنهاد باز
     * می‌شود؛ خطای بررسی خودکار بی‌صدا می‌ماند و دکمهٔ دستی پیامش را نشان می‌دهد.
     */
    suspend fun checkNow(): CheckOutcome {
        // مقایسه و نشان‌کردن «در حال بررسی» باید یک‌تکه باشد تا دو فراخوان هم‌زمان
        // (مثلاً بررسی خودکار و دکمهٔ دستی) هر دو شروع به گرفتن مانیفست نکنند.
        while (true) {
            val current = _state.value
            if (current.checking) return CheckOutcome.Busy
            if (_state.compareAndSet(current, current.copy(checking = true))) break
        }
        return try {
            when (val fetched = withContext(Dispatchers.IO) { fetchManifest() }) {
                is Fetched.Ok -> applyFetched(fetched.manifest)
                is Fetched.Failed -> CheckOutcome.Failed(fetched.failure)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // بررسی خودکار در شروع برنامه اجرا می‌شود؛ هیچ خطای پیش‌بینی‌نشده‌ای
            // (مثلاً از disconnect یا URL) نباید برنامه را ببندد.
            CheckOutcome.Failed(UpdateFailure.Network)
        } finally {
            _state.update { it.copy(checking = false) }
        }
    }

    private fun applyFetched(manifest: UpdateManifest): CheckOutcome {
        if (UpdateManifest.isNewer(manifest.versionCode, currentVersionCode())) {
            val current = _state.value
            if (current.manifest == manifest) {
                refreshPermission()
                _state.update { it.copy(dialogVisible = true) }
            } else {
                // پیشنهاد تازه (یا عوض‌شده): دانلود قبلی دور ریخته می‌شود تا
                // فایل روی حافظه همیشه با همین مانیفست بخواند.
                abortDownload()
                _state.update {
                    it.copy(manifest = manifest, dialogVisible = true, download = null)
                }
            }
            return CheckOutcome.UpdateFound
        }
        // نسخهٔ سایت تازه‌تر نیست (به‌روزیم یا سایت عقب رفته): پیشنهاد قبلی برداشته
        // می‌شود، مگر دانلودی همین حالا در جریان باشد.
        val download = _state.value.download
        if (download is DownloadState.Downloading || download is DownloadState.Verifying) {
            return CheckOutcome.UpToDate
        }
        _state.update { it.copy(manifest = null, dialogVisible = false, download = null) }
        return CheckOutcome.UpToDate
    }

    /** دانلود فایل APK با نمایش پیشرفت؛ پس از پایان، SHA-256 بررسی می‌شود. */
    fun startDownload() {
        val current = _state.value
        val manifest = current.manifest ?: return
        val download = current.download
        if (download is DownloadState.Downloading || download is DownloadState.Verifying) return
        val generation = ++downloadGeneration
        downloadJob?.cancel()
        downloadJob = scope.launch {
            _state.update { state ->
                if (generation != downloadGeneration) state
                else state.copy(download = DownloadState.Downloading(0, manifest.sizeBytes ?: -1L))
            }
            try {
                cleanupJob.join()
                val result = downloadMutex.withLock {
                    withContext(Dispatchers.IO) { downloadAndVerify(manifest, generation) }
                }
                if (generation != downloadGeneration) return@launch
                when (result) {
                    is DownloadResult.Ready -> _state.update {
                        if (generation != downloadGeneration) it
                        else it.copy(download = DownloadState.Ready(result.file, canInstall()))
                    }
                    is DownloadResult.Failed -> _state.update {
                        if (generation != downloadGeneration) it
                        else it.copy(download = DownloadState.Failed(result.failure, result.canRetry))
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // خطای پیش‌بینی‌نشده نباید دیالوگ را برای همیشه در «در حال دانلود»
                // نگه دارد یا برنامه را ببندد؛ مثل خطای شبکه قابل تلاش دوباره است.
                if (generation == downloadGeneration) {
                    _state.update { it.copy(download = DownloadState.Failed(UpdateFailure.Network, canRetry = true)) }
                }
            }
        }
    }

    fun cancelDownload() {
        val download = _state.value.download
        if (download !is DownloadState.Downloading && download !is DownloadState.Verifying) return
        abortDownload()
        _state.update { it.copy(download = null) }
        // کارِ لغوشده در finally خودش فایل نیمه‌کاره را پاک می‌کند و شمارندهٔ
        // generation نمی‌گذارد نتیجهٔ دیررسش به حالت تازه دست بزند.
    }

    /**
     * دانلود جاری را متوقف می‌کند: اول شمارندهٔ generation بالا می‌رود (پس هیچ
     * نتیجه یا پیشرفتی دیگر به حالت نمی‌رسد)، بعد job لغو و اتصال بسته می‌شود
     * تا read مسدود زودتر برگردد و Mutex آزاد شود.
     */
    private fun abortDownload() {
        downloadGeneration++
        downloadJob?.cancel()
        downloadJob = null
        val connection = activeDownloadConnection
        activeDownloadConnection = null
        if (connection != null) runCatching { connection.disconnect() }
    }

    fun dismissOffer() {
        val download = _state.value.download
        if (download is DownloadState.Downloading || download is DownloadState.Verifying) return
        _state.update {
            it.copy(dialogVisible = false, download = if (download is DownloadState.Failed) null else it.download)
        }
    }

    fun reopenDialog() {
        if (_state.value.manifest == null) return
        refreshPermission()
        _state.update { it.copy(dialogVisible = true) }
    }

    /** پس از برگشت از صفحهٔ تنظیمات/نصب دوباره اجازهٔ نصب را می‌سنجد. */
    fun onResume() {
        refreshPermission()
    }

    fun refreshPermission() {
        val ready = _state.value.download as? DownloadState.Ready ?: return
        val granted = canInstall()
        if (granted == ready.permissionGranted) return
        _state.update { state ->
            val current = state.download as? DownloadState.Ready ?: return@update state
            if (current.permissionGranted == granted) state
            else state.copy(download = current.copy(permissionGranted = granted))
        }
    }

    /** «نصب برنامه‌های ناشناس» مخصوص همین برنامه را باز می‌کند. */
    @SuppressLint("UseKtx")
    fun openInstallSettings() {
        val packageUri = Uri.parse("package:${appContext.packageName}")
        val primary = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, packageUri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = runCatching { appContext.startActivity(primary) }.isSuccess
        if (!opened) {
            val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { appContext.startActivity(fallback) }
        }
    }

    /**
     * صفحهٔ نصب اندروید را با FileProvider باز می‌کند؛ نصب روی نسخهٔ قبلی
     * (in-place) انجام می‌شود و داده‌ها دست نمی‌خورند. خروجی false یعنی اجازه
     * نیست یا خطایی رخ داد و حالت برای نمایش پیام تازه شده است.
     */
    fun launchInstaller(activityContext: Context): Boolean {
        val ready = _state.value.download as? DownloadState.Ready ?: return false
        if (!canInstall()) {
            markPermissionDenied()
            return false
        }
        val file = ready.file
        if (!file.isFile) {
            _state.update { it.copy(download = DownloadState.Failed(UpdateFailure.MissingFile, canRetry = true)) }
            return false
        }
        return try {
            val uri = FileProvider.getUriForFile(activityContext, "${activityContext.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, APK_MIME)
                clipData = ClipData.newRawUri("apk", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activityContext.startActivity(intent)
            _state.update { it.copy(dialogVisible = false) }
            true
        } catch (error: ActivityNotFoundException) {
            _state.update { it.copy(download = DownloadState.Failed(UpdateFailure.NoInstaller, canRetry = false)) }
            false
        } catch (error: SecurityException) {
            markPermissionDenied()
            false
        } catch (error: IllegalArgumentException) {
            _state.update { it.copy(download = DownloadState.Failed(UpdateFailure.MissingFile, canRetry = true)) }
            false
        }
    }

    private fun markPermissionDenied() {
        _state.update { state ->
            val current = state.download as? DownloadState.Ready ?: return@update state
            state.copy(download = current.copy(permissionGranted = false))
        }
    }

    private fun canInstall(): Boolean =
        runCatching { appContext.packageManager.canRequestPackageInstalls() }.getOrDefault(false)

    /**
     * نسخهٔ واقعاً نصب‌شده روی گوشی از خود PackageManager خوانده می‌شود (نه
     * ثابتِ داخل کد) تا مقایسه همیشه با همان چیزی باشد که صفحهٔ نصب اندروید
     * می‌سنجد.
     */
    @Suppress("DEPRECATION")
    private fun currentVersionCode(): Int = runCatching {
        val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode.toInt()
        else info.versionCode
    }.getOrDefault(0)

    private fun clearUpdatesDir() {
        updatesDir.listFiles()?.forEach { it.delete() }
    }

    private sealed interface Fetched {
        data class Ok(val manifest: UpdateManifest) : Fetched
        data class Failed(val failure: UpdateFailure) : Fetched
    }

    private fun fetchManifest(): Fetched {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(manifestUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 15_000
                requestMethod = "GET"
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("User-Agent", "PlascoManaging/$APP_VERSION")
            }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                return Fetched.Failed(UpdateFailure.Server)
            }
            val bytes = connection.inputStream.use { readAtMost(it, MAX_MANIFEST_BYTES) }
                ?: return Fetched.Failed(UpdateFailure.Manifest)
            val manifest = UpdateManifest.parse(bytes.toString(Charsets.UTF_8))
                ?: return Fetched.Failed(UpdateFailure.Manifest)
            Fetched.Ok(manifest)
        } catch (error: IOException) {
            Fetched.Failed(UpdateFailure.Network)
        } catch (error: SecurityException) {
            Fetched.Failed(UpdateFailure.Network)
        } finally {
            connection?.disconnect()
        }
    }

    private sealed interface DownloadResult {
        data class Ready(val file: File) : DownloadResult
        data class Failed(val failure: UpdateFailure, val canRetry: Boolean) : DownloadResult
    }

    private suspend fun downloadAndVerify(manifest: UpdateManifest, generation: Int): DownloadResult {
        clearUpdatesDir()
        if (!updatesDir.exists() && !updatesDir.mkdirs()) {
            return DownloadResult.Failed(UpdateFailure.Storage, canRetry = true)
        }
        val temp = File(updatesDir, "update.apk.part")
        val target = File(updatesDir, "update.apk")
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(manifest.apkUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                requestMethod = "GET"
                instanceFollowRedirects = true
                setRequestProperty("Accept", "$APK_MIME, application/octet-stream")
                setRequestProperty("User-Agent", "PlascoManaging/$APP_VERSION")
            }
            // اول اتصال را ثبت می‌کنیم تا اگر همین حالا «لغو» شد، disconnect آن را
            // ببندد؛ بعد نسل را می‌سنجیم تا دانلودِ لغوشده دیگر شروع نشود.
            activeDownloadConnection = connection
            if (generation != downloadGeneration) return DownloadResult.Failed(UpdateFailure.Network, canRetry = true)
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                return DownloadResult.Failed(UpdateFailure.Server, canRetry = true)
            }
            // GitHub's asset response carries Content-Length; the manifest size is
            // only a hint for the first frame (and for proxies that omit it).
            // A Content-Length above the APK ceiling is bogus, so it is ignored
            // instead of being shown as the total.
            val headerLength = connection.contentLengthLong
            val total = when {
                headerLength in 1..UpdateManifest.MAX_APK_BYTES -> headerLength
                manifest.sizeBytes != null -> manifest.sizeBytes
                else -> -1L
            }
            reportProgress(generation, 0L, total)
            var downloaded = 0L
            var lastPercent = -1
            var lastReported = 0L
            val buffer = ByteArray(64 * 1024)
            connection.inputStream.use { input ->
                val output = try {
                    FileOutputStream(temp)
                } catch (error: IOException) {
                    return DownloadResult.Failed(UpdateFailure.Storage, canRetry = true)
                }
                output.use { out ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = try {
                            input.read(buffer)
                        } catch (error: IOException) {
                            return DownloadResult.Failed(UpdateFailure.Network, canRetry = true)
                        }
                        if (read < 0) break
                        downloaded += read
                        if (downloaded > UpdateManifest.MAX_APK_BYTES) {
                            return DownloadResult.Failed(UpdateFailure.Storage, canRetry = true)
                        }
                        try {
                            out.write(buffer, 0, read)
                        } catch (error: IOException) {
                            return DownloadResult.Failed(UpdateFailure.Storage, canRetry = true)
                        }
                        val percent = if (total > 0) ((downloaded * 100L) / total).toInt() else -1
                        if (percent != lastPercent || downloaded - lastReported >= 256L * 1024L) {
                            lastPercent = percent
                            lastReported = downloaded
                            reportProgress(generation, downloaded, total)
                        }
                    }
                    try {
                        out.fd.sync()
                    } catch (error: IOException) {
                        return DownloadResult.Failed(UpdateFailure.Storage, canRetry = true)
                    }
                }
            }
            if (downloaded <= 0L) {
                return DownloadResult.Failed(UpdateFailure.Server, canRetry = true)
            }
            markVerifying(generation)
            val actual = try {
                UpdateManifest.sha256Hex(temp)
            } catch (error: IOException) {
                return DownloadResult.Failed(UpdateFailure.Storage, canRetry = true)
            }
            if (actual != manifest.sha256) {
                return DownloadResult.Failed(UpdateFailure.Checksum, canRetry = true)
            }
            if (target.exists() && !target.delete()) {
                return DownloadResult.Failed(UpdateFailure.Storage, canRetry = true)
            }
            if (!temp.renameTo(target)) {
                return DownloadResult.Failed(UpdateFailure.Storage, canRetry = true)
            }
            return DownloadResult.Ready(target)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: IOException) {
            return DownloadResult.Failed(UpdateFailure.Network, canRetry = true)
        } finally {
            if (activeDownloadConnection === connection) activeDownloadConnection = null
            connection?.disconnect()
            if (temp.exists()) temp.delete()
        }
    }

    private fun reportProgress(generation: Int, downloaded: Long, total: Long) {
        if (generation != downloadGeneration) return
        _state.update { state ->
            if (generation != downloadGeneration) state
            else if (state.download is DownloadState.Downloading) {
                state.copy(download = DownloadState.Downloading(downloaded, total))
            } else {
                state
            }
        }
    }

    private fun markVerifying(generation: Int) {
        if (generation != downloadGeneration) return
        _state.update { state ->
            if (generation != downloadGeneration) state
            else if (state.download is DownloadState.Downloading) {
                state.copy(download = DownloadState.Verifying)
            } else {
                state
            }
        }
    }

    private fun readAtMost(input: InputStream, limit: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (out.size() + read > limit) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    companion object {
        const val UPDATE_MANIFEST_URL =
            "https://ezzaeskardi-afk.github.io/plasco_managing/android-update.json"
        const val APK_MIME = "application/vnd.android.package-archive"
        private const val KEY_AUTO_CHECK = "autoUpdateCheck"
        private const val MAX_MANIFEST_BYTES = 64 * 1024
    }
}

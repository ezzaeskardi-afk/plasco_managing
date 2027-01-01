package ir.plasco.managing.ui.screens

import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.plasco.managing.data.BackupCrypto
import ir.plasco.managing.data.BackupCryptoException
import ir.plasco.managing.data.BackupInvalidException
import ir.plasco.managing.data.MAX_BACKUP_FILE_BYTES
import ir.plasco.managing.data.RestoreMode
import ir.plasco.managing.domain.formatJalali
import ir.plasco.managing.domain.formatNumber
import ir.plasco.managing.ui.BindScreenGuard
import ir.plasco.managing.ui.Fa
import ir.plasco.managing.ui.LocalAppContainer
import ir.plasco.managing.ui.LocalScreenGuard
import ir.plasco.managing.ui.LocalShowMessage
import ir.plasco.managing.ui.components.Panel
import ir.plasco.managing.ui.components.ScreenHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class PendingFile(
    val file: File,
    val products: Int,
    val photos: Int,
    val movements: Int,
)

@Composable
fun DataScreen(onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val showMessage = LocalShowMessage.current
    val leaveGuard = LocalScreenGuard.current
    val settings by container.hub.settings.collectAsStateWithLifecycle()
    val products by container.hub.products.collectAsStateWithLifecycle()
    val movementCount by container.hub.movementCount.collectAsStateWithLifecycle()
    val photoStamps by container.hub.photoStamps.collectAsStateWithLifecycle()
    val ops by container.dataOps.state.collectAsStateWithLifecycle()
    val busy = ops.busy
    val costUnlocked by container.costLock.unlocked.collectAsStateWithLifecycle()
    val costVisible = !settings.costLockEnabled || costUnlocked

    // ورودی‌های متنیِ دیالوگ‌ها مال همین ترکیب‌اند؛ وضعیت کارها و دیالوگ‌های
    // بازیابی در `DataOps` بیرون از ترکیب است تا چرخش/بازسازی صفحه وسط عملیات
    // آن را از دست ندهد. فایل انتخاب‌شده هم در cacheDir می‌ماند.
    // رمزها در SavedState ذخیره نمی‌شوند (مثل PIN قفل قیمت)؛ فقط این پرچم
    // غیرحساس می‌ماند تا اگر پردازه وسط انتخاب مقصد از بین رفت، خروجیِ
    // رمزدار بی‌صدا به بکاپ بی‌رمز تبدیل نشود.
    var backupPassword by remember { mutableStateOf("") }
    var restorePassword by remember { mutableStateOf("") }
    var encryptedExportPending by rememberSaveable { mutableStateOf(false) }

    fun clearPending(deleteFile: Boolean = true) {
        if (deleteFile) {
            container.dataOps.state.value.pendingPath?.let { path -> runCatching { File(path).delete() } }
        }
        container.dataOps.update {
            it.copy(
                pendingPath = null,
                pendingPassword = null,
                pendingProducts = 0,
                pendingPhotos = 0,
                pendingMovements = 0,
            )
        }
    }

    fun clearLocked(deleteFile: Boolean = true) {
        if (deleteFile) {
            container.dataOps.state.value.lockedPath?.let { path -> runCatching { File(path).delete() } }
        }
        container.dataOps.update { it.copy(lockedPath = null, passwordError = null) }
        restorePassword = ""
    }

    // Orphaned restore copies from a killed process (or an abandoned dialog)
    // used to pile up in cacheDir forever. Keep only the files the pending/locked
    // dialogs still point at and files an in-flight operation is using, then
    // drop dangling references. The directory is listed first, then the live set
    // is read, so a temp file created by a new operation after the listing is
    // never a deletion candidate.
    LaunchedEffect(Unit) {
        val candidates = withContext(Dispatchers.IO) {
            context.cacheDir.listFiles { file ->
                file.isFile && (
                    (file.name.startsWith("plasco-restore-") && file.name.endsWith(".zip")) ||
                        (file.name.startsWith("plasco-import-") && file.name.endsWith(".tmp"))
                    )
            }?.toList().orEmpty()
        }
        val stateNow = container.dataOps.state.value
        val keep = buildSet {
            stateNow.pendingPath?.let(::add)
            stateNow.lockedPath?.let(::add)
            addAll(container.dataOps.activeTempPaths)
        }
        val stale = candidates.filter { it.absolutePath !in keep }
        if (stale.isNotEmpty()) {
            withContext(Dispatchers.IO) { stale.forEach { file -> file.delete() } }
        }
        val pending = stateNow.pendingPath
        if (pending != null && !File(pending).isFile) clearPending(deleteFile = false)
        val locked = stateNow.lockedPath
        if (locked != null && !File(locked).isFile) clearLocked(deleteFile = false)
    }

    val setBusy: (Boolean) -> Unit = { value -> container.dataOps.update { it.copy(busy = value) } }

    suspend fun inspect(file: File, password: String?, keepOnError: Boolean) {
        setBusy(true)
        try {
            // پاکت رمزدار برای باز شدن به یک فایل موقت دوم در cache نیاز دارد؛
            // اگر جا نیست همان اول پیام فارسی بده، نه IOException خام.
            val needsRoom = withContext(Dispatchers.IO) {
                BackupCrypto.isEncrypted(file) && usableBytes(context.cacheDir) < restoreSpaceNeeded(file.length(), encrypted = true)
            }
            if (needsRoom) throw IOException("No space left on device")
            val info = container.backup.inspect(file, password)
            container.dataOps.update {
                it.copy(
                    pendingPath = file.absolutePath,
                    pendingProducts = info.products,
                    pendingPhotos = info.photos,
                    pendingMovements = info.movements,
                    pendingPassword = password,
                    lockedPath = null,
                    passwordError = null,
                )
            }
            restorePassword = ""
        } catch (error: Throwable) {
            val text = restoreErrorText(error)
            if (keepOnError) {
                // Keep the picked file; the user can retype the password.
                container.dataOps.update { it.copy(passwordError = text) }
            } else {
                runCatching { file.delete() }
                showMessage(text)
            }
        } finally {
            // Either it became pendingPath/lockedPath (kept through those) or
            // it was deleted; it is no longer an in-flight temp in any case.
            container.dataOps.activeTempPaths.remove(file.absolutePath)
            setBusy(false)
        }
    }

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        val password = container.dataOps.state.value.exportPassword?.takeIf { it.isNotBlank() }
        val expectedEncrypted = encryptedExportPending
        container.dataOps.update { it.copy(exportPassword = null) }
        encryptedExportPending = false
        if (uri == null) return@rememberLauncherForActivityResult
        if (expectedEncrypted && password == null) {
            // پردازه وسط انتخاب مقصد از بین رفته و رمز در حافظه نمانده؛
            // بی‌صدا بکاپ بی‌رمز نباید ساخته شود.
            showMessage(Fa.backup.passwordLost)
            return@rememberLauncherForActivityResult
        }
        setBusy(true)
        // App scope: once the user confirmed the destination, leaving or
        // recreating the screen must not cancel the export mid-write and leave
        // a half-written document behind.
        container.appScope.launch {
            try {
                val summary = withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException(Fa.backup.fileFailed)
                    stream.use { container.backup.writeBackup(it, password) }
                }
                // فقط وقتی فایل واقعاً بسته شد، تاریخ بکاپ تازه می‌شود.
                container.settings.update { it.copy(lastBackupAt = System.currentTimeMillis()) }
                val resultText = "${Fa.backup.created} — " + Fa.backup.createdSummary
                    .replace("{products}", formatNumber(summary.products))
                    .replace("{photos}", formatNumber(summary.photos))
                    .replace("{movements}", formatNumber(summary.movements))
                    .replace("{kb}", formatNumber(summary.bytes / 1024)) +
                    if (password != null) " · ${Fa.backup.encryptedSummary}" else ""
                container.dataOps.update { it.copy(lastResult = resultText) }
                showMessage(Fa.backup.created)
            } catch (error: Throwable) {
                // A half-written document must not look like a usable backup.
                withContext(Dispatchers.IO) {
                    runCatching { context.contentResolver.delete(uri, null, null) }
                }
                showMessage(restoreErrorText(error))
            } finally {
                setBusy(false)
            }
        }
    }

    val openLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        setBusy(true)
        container.appScope.launch {
            var temp: File? = null
            try {
                // SAF تنها یک‌بار قابل خواندن است؛ برای دو پاس (JSON و عکس‌ها)
                // یک کپی موقت در حافظهٔ کش می‌سازیم، نه در RAM.
                val copied = withContext(Dispatchers.IO) {
                    File.createTempFile("plasco-restore-", ".zip", context.cacheDir)
                }
                temp = copied
                container.dataOps.activeTempPaths.add(copied.absolutePath)
                withContext(Dispatchers.IO) {
                    // اندازهٔ اعلام‌شده را همان اول رد می‌کنیم؛ اگر نامعلوم بود،
                    // حین کپی هم سقف را نگه می‌داریم تا فایل غول‌آسا کش را پر نکند.
                    // An encrypted envelope is a few tags larger than the ZIP,
                    // the same 1 MiB allowance the web uses.
                    val maxFile = MAX_BACKUP_FILE_BYTES + 1024 * 1024
                    val declared = context.contentResolver.query(
                        uri,
                        arrayOf(OpenableColumns.SIZE),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getLong(0) else null
                    }
                    if (declared != null && declared > maxFile) {
                        throw BackupInvalidException("file-too-large")
                    }
                    if (declared != null && declared > 0 &&
                        usableBytes(context.cacheDir) < declared + RESTORE_SPACE_MARGIN_BYTES
                    ) {
                        throw IOException("No space left on device")
                    }
                    val stream = context.contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException(Fa.backup.fileFailed)
                    stream.use { input ->
                        copied.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                total += read
                                if (total > maxFile) {
                                    throw BackupInvalidException("file-too-large")
                                }
                                output.write(buffer, 0, read)
                            }
                        }
                    }
                }
                val encrypted = withContext(Dispatchers.IO) { BackupCrypto.isEncrypted(copied) }
                val roomForWork = withContext(Dispatchers.IO) {
                    !encrypted ||
                        usableBytes(context.cacheDir) >= restoreSpaceNeeded(copied.length(), encrypted = true)
                }
                if (!roomForWork) throw IOException("No space left on device")
                if (encrypted) {
                    container.dataOps.update {
                        it.copy(lockedPath = copied.absolutePath, passwordError = null)
                    }
                    container.dataOps.activeTempPaths.remove(copied.absolutePath)
                    restorePassword = ""
                } else {
                    inspect(copied, null, keepOnError = false)
                }
            } catch (error: Throwable) {
                temp?.let { file ->
                    withContext(Dispatchers.IO) { file.delete() }
                    container.dataOps.activeTempPaths.remove(file.absolutePath)
                }
                showMessage(restoreErrorText(error))
            } finally {
                temp?.let { file -> container.dataOps.activeTempPaths.remove(file.absolutePath) }
                setBusy(false)
            }
        }
    }

    val doRestore: (RestoreMode) -> Unit = { mode ->
        val stateNow = container.dataOps.state.value
        val path = stateNow.pendingPath
        if (path != null) {
            val file = File(path)
            val password = stateNow.pendingPassword
            // Dialog closes right away; the file is deleted only in `finally`
            // after the restore has finished reading it. While the work runs the
            // path stays in `activeTempPaths` so rotation/orphan cleanup skips it.
            container.dataOps.activeTempPaths.add(path)
            container.dataOps.update {
                it.copy(
                    busy = true,
                    pendingPath = null,
                    pendingPassword = null,
                    pendingProducts = 0,
                    pendingPhotos = 0,
                    pendingMovements = 0,
                )
            }
            container.appScope.launch {
                try {
                    val hasRoom = withContext(Dispatchers.IO) {
                        val encrypted = BackupCrypto.isEncrypted(file)
                        usableBytes(context.cacheDir) >= restoreSpaceNeeded(file.length(), encrypted)
                    }
                    if (!hasRoom) throw IOException("No space left on device")
                    val result = container.backup.restore(file, mode, password)
                    // Persisted drafts (stock-take counts, pending product photo)
                    // were typed against the old data; both replace and merge can
                    // change the shelves/products they belong to, so drop them.
                    container.clearDeviceDrafts()
                    // A restored file can carry a different PIN (replace) or the
                    // same one (merge); never keep a session unlocked across it.
                    container.costLock.lock()
                    val base = if (mode == RestoreMode.Replace) Fa.backup.restored else Fa.backup.restoredMerge
                    val resultText = "$base — " + Fa.backup.restoredSummary
                        .replace("{products}", formatNumber(result.products))
                        .replace("{photos}", formatNumber(result.photos))
                        .replace("{movements}", formatNumber(result.movements)) +
                        if (result.renumbered > 0) {
                            " · " + Fa.backup.renumbered.replace("{count}", formatNumber(result.renumbered))
                        } else {
                            ""
                        } +
                        if (result.barcodeConflicts > 0) {
                            " · " + Fa.backup.barcodeConflicts
                                .replace("{count}", formatNumber(result.barcodeConflicts))
                        } else {
                            ""
                        }
                    // وضعیت جادوگر واردکردن و دیالوگ واگرد به داده‌های قبل از
                    // بازیابی تعلق داشتند؛ همان‌جا بسته می‌شوند تا واکشی تازهٔ
                    // تاریخچه هم دوباره انجام شود.
                    container.dataOps.update {
                        it.copy(
                            lastResult = resultText,
                            importSession = null,
                            undoDialog = null,
                            historyVersion = it.historyVersion + 1,
                        )
                    }
                    showMessage(base)
                } catch (error: Throwable) {
                    showMessage(restoreErrorText(error))
                } finally {
                    withContext(Dispatchers.IO) { file.delete() }
                    container.dataOps.activeTempPaths.remove(path)
                    setBusy(false)
                }
            }
        }
    }

    val requestUndo: (String) -> Unit = { batchId ->
        requestImportUndo(container, batchId, setBusy, showMessage)
    }

    // A backup/restore/import must not be cancelled by leaving the screen or by
    // system back; the buttons are disabled and the shell guard blocks tabs.
    BackHandler(enabled = busy) { }
    BindScreenGuard(guard = leaveGuard, busy = busy)

    // ستون معمولی (نه LazyColumn): پنل‌های خروجی/واردکردن انتخابگر فایل SAF دارند و
    // اگر آیتم از دید خارج شود و از ترکیب بیرون برود، نتیجهٔ انتخابگر (مثلاً بعد از
    // چرخش گوشی روی صفحهٔ انتخاب فایل) گم می‌شود. محتوای این صفحه کوچک است.
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader(title = Fa.backup.title, onBack = { if (!busy) onBack() })

        Panel(modifier = Modifier.padding(horizontal = 12.dp)) {
                Text(Fa.backup.hint, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                Text(
                    "${Fa.more.lastBackup}: " + (settings.lastBackupAt?.let { formatJalali(it) } ?: Fa.more.never),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    Fa.backup.localStats
                        .replace("{products}", formatNumber(products.size))
                        .replace("{photos}", formatNumber(photoStamps.size))
                        .replace("{movements}", formatNumber(movementCount)),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = backupPassword,
                    onValueChange = { backupPassword = it },
                    label = { Text(Fa.backup.passwordLabel) },
                    supportingText = { Text(Fa.backup.passwordHint) },
                    enabled = !busy,
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    enabled = !busy,
                    onClick = {
                        val password = backupPassword.trim().ifEmpty { null }
                        container.dataOps.update { it.copy(exportPassword = password) }
                        encryptedExportPending = password != null
                        saveLauncher.launch(suggestedFileName())
                    },
                ) { Text(Fa.backup.create) }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    enabled = !busy,
                    onClick = { openLauncher.launch(arrayOf("application/zip", "application/json", "application/octet-stream")) },
                ) { Text(Fa.backup.restore) }
                if (busy) {
                    Spacer(Modifier.height(8.dp))
                    Text(Fa.backup.working, style = MaterialTheme.typography.labelMedium)
                }
                ops.lastResult?.let { text ->
                    Spacer(Modifier.height(8.dp))
                    Text(text, style = MaterialTheme.typography.labelMedium)
                }
        }

        Spacer(Modifier.height(12.dp))

        ExportPanel(container = container, busy = busy, setBusy = setBusy, costVisible = costVisible)

        Spacer(Modifier.height(12.dp))

        ImportPanel(container = container, busy = busy, setBusy = setBusy)

        Spacer(Modifier.height(12.dp))

        ImportHistoryPanel(container = container, busy = busy, requestUndo = requestUndo)

        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                Fa.backup.storageNote,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    val pending = ops.pendingPath?.let { path ->
        PendingFile(File(path), ops.pendingProducts, ops.pendingPhotos, ops.pendingMovements)
    }
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { clearPending() },
            title = { Text(Fa.backup.restoreTitle) },
            text = {
                Text(
                    Fa.backup.contents
                        .replace("{products}", formatNumber(pending.products))
                        .replace("{photos}", formatNumber(pending.photos))
                        .replace("{movements}", formatNumber(pending.movements)) +
                        "\n\n" + Fa.backup.restoreBody,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = { doRestore(RestoreMode.Replace) },
                ) { Text(Fa.backup.replace) }
            },
            dismissButton = {
                TextButton(
                    enabled = !busy,
                    onClick = { doRestore(RestoreMode.Merge) },
                ) { Text(Fa.backup.merge) }
            },
        )
    }

    val locked = ops.lockedPath?.let(::File)
    if (locked != null) {
        AlertDialog(
            onDismissRequest = { if (!busy) clearLocked() },
            title = { Text(Fa.backup.restorePassword) },
            text = {
                Column {
                    OutlinedTextField(
                        value = restorePassword,
                        onValueChange = {
                            if (!busy) {
                                restorePassword = it
                                container.dataOps.update { state -> state.copy(passwordError = null) }
                            }
                        },
                        label = { Text(Fa.backup.restorePassword) },
                        enabled = !busy,
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                    ops.passwordError?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && restorePassword.isNotEmpty(),
                    onClick = {
                        if (container.dataOps.state.value.busy) return@TextButton
                        val entered = restorePassword
                        val target = File(container.dataOps.state.value.lockedPath ?: return@TextButton)
                        container.appScope.launch { inspect(target, entered, keepOnError = true) }
                    },
                ) { Text(Fa.common.save) }
            },
            dismissButton = {
                TextButton(
                    enabled = !busy,
                    onClick = { clearLocked() },
                ) { Text(Fa.common.cancel) }
            },
        )
    }

    val undoPreview = ops.undoDialog
    if (undoPreview != null) {
        fun dismissUndo() {
            if (!busy) container.dataOps.update { it.copy(undoDialog = null) }
        }
        AlertDialog(
            onDismissRequest = { dismissUndo() },
            title = { Text(Fa.importexport.undoConfirmTitle) },
            text = { Text(importUndoDialogBody(undoPreview)) },
            confirmButton = {
                TextButton(
                    enabled = !busy && undoPreview.undoableRows > 0,
                    onClick = {
                        if (container.dataOps.state.value.busy) return@TextButton
                        setBusy(true)
                        container.appScope.launch {
                            try {
                                performImportUndo(container, undoPreview.batch.id, showMessage)
                            } finally {
                                setBusy(false)
                            }
                        }
                    },
                ) { Text(Fa.importexport.undoImport) }
            },
            dismissButton = {
                TextButton(
                    enabled = !busy,
                    onClick = { dismissUndo() },
                ) { Text(Fa.common.cancel) }
            },
        )
    }
}

/** نام پیشنهادی فایل، مثل نسخهٔ وب: plasco-backup-2026-10-14.zip */
private fun suggestedFileName(): String {
    val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    return "plasco-backup-$stamp.zip"
}

/**
 * پیام خطای بازیابی: «BackupInvalidException» علت را داخل detail دارد؛
 * فایل جدیدتر باید پیام خودش را بدهد (مثل backupNewer نسخهٔ وب) و خطای
 * خواندن فایل هم دیگر قاطی «فایل بکاپ نیست» نمی‌شود.
 */
internal fun restoreErrorText(error: Throwable): String = when {
    error is BackupCryptoException -> when (error.code) {
        "password-required" -> Fa.backup.passwordRequired
        "password-wrong", "not-encrypted" -> Fa.backup.passwordWrong
        "encrypted-truncated", "encrypted-header-invalid" -> Fa.backup.passwordDamaged
        else -> Fa.backup.invalid
    }
    error is BackupInvalidException ->
        when {
            error.detail?.startsWith("schema-newer:") == true ->
                Fa.backup.newerFile.replace("{version}", error.detail.substringAfter("schema-newer:"))
            error.detail == "backup-too-large" ||
                error.detail == "file-too-large" ||
                error.detail == "data-json-too-large" -> Fa.backup.tooLarge
            error.detail?.startsWith("photo-too-large") == true -> Fa.backup.photoTooLarge
            error.detail == "photos-too-large" || error.detail == "photos-too-many" ->
                Fa.backup.photosTooLarge
            else -> Fa.backup.invalid
        }
    isNoSpaceError(error) -> Fa.backup.noSpace
    isDatabaseError(error) || error is IOException || error is SecurityException -> Fa.errors.failed
    else -> error.message?.takeIf { it.isNotBlank() } ?: Fa.errors.failed
}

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import ir.plasco.managing.data.RestoreSummary
import ir.plasco.managing.domain.formatJalali
import ir.plasco.managing.domain.formatNumber
import ir.plasco.managing.ui.Fa
import ir.plasco.managing.ui.LocalAppContainer
import ir.plasco.managing.ui.LocalShowMessage
import ir.plasco.managing.ui.components.Panel
import ir.plasco.managing.ui.components.ScreenHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class PendingRestore(val file: File, val info: RestoreSummary, val password: String?)

@Composable
fun DataScreen(onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val showMessage = LocalShowMessage.current
    val settings by container.hub.settings.collectAsStateWithLifecycle()
    val products by container.hub.products.collectAsStateWithLifecycle()
    val movementCount by container.hub.movementCount.collectAsStateWithLifecycle()
    val photoStamps by container.hub.photoStamps.collectAsStateWithLifecycle()

    var backupPassword by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<PendingRestore?>(null) }
    // Encrypted file waiting for its password. It stays on disk until the user
    // either restores or cancels, so a typo does not force re-picking the file.
    var lockedFile by remember { mutableStateOf<File?>(null) }
    var restorePassword by remember { mutableStateOf("") }
    var passwordError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var lastResult by remember { mutableStateOf<String?>(null) }

    suspend fun inspect(file: File, password: String?) {
        busy = true
        try {
            val info = container.backup.inspect(file, password)
            pending = PendingRestore(file, info, password)
            lockedFile = null
            restorePassword = ""
            passwordError = null
        } catch (error: Throwable) {
            val text = restoreErrorText(error)
            if (lockedFile != null) {
                // Keep the picked file; the user can retype the password.
                passwordError = text
            } else {
                file.delete()
                showMessage(text)
            }
        } finally {
            busy = false
        }
    }

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            try {
                val password = backupPassword.trim().ifEmpty { null }
                val summary = withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException(Fa.backup.fileFailed)
                    stream.use { container.backup.writeBackup(it, password) }
                }
                // فقط وقتی فایل واقعاً بسته شد، تاریخ بکاپ تازه می‌شود.
                container.settings.update { it.copy(lastBackupAt = System.currentTimeMillis()) }
                lastResult = "${Fa.backup.created} — ${formatNumber(summary.products)} کالا، " +
                    "${formatNumber(summary.photos)} عکس، ${formatNumber(summary.movements)} حرکت، " +
                    "${formatNumber(summary.bytes / 1024)} کیلوبایت" +
                    if (password != null) " · ${Fa.backup.encryptedSummary}" else ""
                showMessage(Fa.backup.created)
            } catch (error: Throwable) {
                // A half-written document must not look like a usable backup.
                runCatching { context.contentResolver.delete(uri, null, null) }
                showMessage(restoreErrorText(error))
            } finally {
                busy = false
            }
        }
    }

    val openLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            var temp: File? = null
            try {
                // SAF تنها یک‌بار قابل خواندن است؛ برای دو پاس (JSON و عکس‌ها)
                // یک کپی موقت در حافظهٔ کش می‌سازیم، نه در RAM.
                temp = withContext(Dispatchers.IO) {
                    val file = File.createTempFile("plasco-restore-", ".zip", context.cacheDir)
                    try {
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
                        val stream = context.contentResolver.openInputStream(uri)
                            ?: throw IllegalStateException(Fa.backup.fileFailed)
                        stream.use { input ->
                            file.outputStream().use { output ->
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
                        file
                    } catch (error: Throwable) {
                        file.delete()
                        throw error
                    }
                }
                val copied = temp
                if (BackupCrypto.isEncrypted(copied)) {
                    lockedFile = copied
                    restorePassword = ""
                    passwordError = null
                } else {
                    inspect(copied, null)
                }
            } catch (error: Throwable) {
                temp?.delete()
                showMessage(restoreErrorText(error))
            } finally {
                busy = false
            }
        }
    }

    val doRestore: (RestoreMode) -> Unit = { mode ->
        val file = pending
        pending = null
        if (file != null) {
            busy = true
            scope.launch {
                try {
                    val result = container.backup.restore(file.file, mode, file.password)
                    // A restored file can carry a different PIN (replace) or the
                    // same one (merge); never keep a session unlocked across it.
                    container.costLock.lock()
                    val base = if (mode == RestoreMode.Replace) Fa.backup.restored else Fa.backup.restoredMerge
                    lastResult = "$base — ${formatNumber(result.products)} کالا، " +
                        "${formatNumber(result.photos)} عکس، ${formatNumber(result.movements)} حرکت" +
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
                    showMessage(base)
                } catch (error: Throwable) {
                    showMessage(restoreErrorText(error))
                } finally {
                    file.file.delete()
                    busy = false
                }
            }
        }
    }

    // A backup/restore/import runs in this screen's coroutine scope; leaving
    // the screen cancels it and can drop an in-flight export. Block both back
    // paths until the operation finishes (the buttons are already disabled).
    BackHandler(enabled = busy) { }

    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item { ScreenHeader(title = Fa.backup.title, onBack = { if (!busy) onBack() }) }

        item {
            Panel(modifier = Modifier.padding(horizontal = 12.dp)) {
                Text(Fa.backup.hint, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                Text(
                    "${Fa.more.lastBackup}: " + (settings.lastBackupAt?.let { formatJalali(it) } ?: Fa.more.never),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "${formatNumber(products.size)} کالا · ${formatNumber(photoStamps.size)} عکس · " +
                        "${formatNumber(movementCount)} حرکت",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = backupPassword,
                    onValueChange = { backupPassword = it },
                    label = { Text(Fa.backup.passwordLabel) },
                    supportingText = { Text(Fa.backup.passwordHint) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    enabled = !busy,
                    onClick = { saveLauncher.launch(suggestedFileName()) },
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
                lastResult?.let { text ->
                    Spacer(Modifier.height(8.dp))
                    Text(text, style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        item {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    Fa.backup.storageNote,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    val file = pending
    if (file != null) {
        AlertDialog(
            onDismissRequest = {
                pending?.file?.delete()
                pending = null
            },
            title = { Text(Fa.backup.restoreTitle) },
            text = {
                Text(
                    Fa.backup.contents
                        .replace("{products}", formatNumber(file.info.products))
                        .replace("{photos}", formatNumber(file.info.photos))
                        .replace("{movements}", formatNumber(file.info.movements)) +
                        "\n\n" + Fa.backup.restoreBody,
                )
            },
            confirmButton = {
                TextButton(onClick = { doRestore(RestoreMode.Replace) }) { Text(Fa.backup.replace) }
            },
            dismissButton = {
                TextButton(onClick = { doRestore(RestoreMode.Merge) }) { Text(Fa.backup.merge) }
            },
        )
    }

    val locked = lockedFile
    if (locked != null) {
        AlertDialog(
            onDismissRequest = {
                lockedFile?.delete()
                lockedFile = null
                restorePassword = ""
                passwordError = null
            },
            title = { Text(Fa.backup.restorePassword) },
            text = {
                Column {
                    OutlinedTextField(
                        value = restorePassword,
                        onValueChange = {
                            restorePassword = it
                            passwordError = null
                        },
                        label = { Text(Fa.backup.restorePassword) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                    passwordError?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && restorePassword.isNotEmpty(),
                    onClick = { scope.launch { inspect(locked, restorePassword) } },
                ) { Text(Fa.common.save) }
            },
            dismissButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        lockedFile?.delete()
                        lockedFile = null
                        restorePassword = ""
                        passwordError = null
                    },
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
    else -> error.message ?: Fa.errors.failed
}

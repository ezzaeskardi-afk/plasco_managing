package ir.plasco.managing.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.plasco.managing.APP_VERSION
import ir.plasco.managing.data.DownloadState
import ir.plasco.managing.data.UpdateFailure
import ir.plasco.managing.data.UpdateManager
import ir.plasco.managing.domain.UpdateManifest
import ir.plasco.managing.domain.formatNumber

/**
 * دیالوگ سراسری به‌روزرسانی: پیشنهاد نسخهٔ تازه، پیشرفت دانلود، بررسی SHA-256،
 * اجازهٔ نصب و باز کردن صفحهٔ نصب. همهٔ حالت در [UpdateManager] است تا چرخش
 * گوشی یا برگشت از تنظیمات اندروید آن را از دست ندهد.
 */
@Composable
fun UpdateDialog(updater: UpdateManager) {
    val state by updater.state.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) updater.onResume()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val manifest = state.manifest
    if (!state.dialogVisible || manifest == null) return
    val context = LocalContext.current
    when (val download = state.download) {
        null -> OfferDialog(
            manifest = manifest,
            onDownload = { updater.startDownload() },
            onDismiss = { updater.dismissOffer() },
        )
        is DownloadState.Downloading -> DownloadingDialog(
            version = manifest.versionName,
            downloading = download,
            onCancel = { updater.cancelDownload() },
        )
        is DownloadState.Verifying -> VerifyingDialog()
        is DownloadState.Failed -> FailedDialog(
            failure = download.failure,
            canRetry = download.canRetry,
            onRetry = { updater.startDownload() },
            onDismiss = { updater.dismissOffer() },
        )
        is DownloadState.Ready -> if (download.permissionGranted) {
            ReadyDialog(
                version = manifest.versionName,
                onInstall = { updater.launchInstaller(context) },
                onDismiss = { updater.dismissOffer() },
            )
        } else {
            PermissionDialog(
                onOpenSettings = { updater.openInstallSettings() },
                onDismiss = { updater.dismissOffer() },
            )
        }
    }
}

@Composable
private fun OfferDialog(manifest: UpdateManifest, onDownload: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Fa.update.offerTitle.replace("{version}", manifest.versionName)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    Fa.update.currentVersion.replace("{version}", APP_VERSION),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (manifest.sizeBytes != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        Fa.update.sizeLine.replace("{size}", formatUpdateSize(manifest.sizeBytes)),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (manifest.notes.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    manifest.notes.forEachIndexed { index, note ->
                        if (index > 0) Spacer(Modifier.height(6.dp))
                        Row {
                            Text(
                                "•",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(note, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    Fa.update.dataKept,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDownload) { Text(Fa.update.downloadAndInstall) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(Fa.update.later) } },
    )
}

@Composable
private fun DownloadingDialog(version: String, downloading: DownloadState.Downloading, onCancel: () -> Unit) {
    val total = downloading.total
    val percent = if (total > 0L) ((downloading.downloaded * 100L) / total).toInt().coerceIn(0, 100) else null
    AlertDialog(
        onDismissRequest = {},
        title = { Text(Fa.update.downloadingTitle.replace("{version}", version)) },
        text = {
            Column {
                if (percent != null) {
                    LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(10.dp))
                    Text(
                        Fa.update.downloadPercent.replace("{percent}", formatNumber(percent)) + " · " +
                            Fa.update.downloadBytes
                                .replace("{done}", formatUpdateSize(downloading.downloaded))
                                .replace("{total}", formatUpdateSize(total)),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(10.dp))
                    Text(
                        Fa.update.downloadedSoFar.replace("{done}", formatUpdateSize(downloading.downloaded)),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onCancel) { Text(Fa.common.cancel) } },
    )
}

@Composable
private fun VerifyingDialog() {
    AlertDialog(
        onDismissRequest = {},
        title = { Text(Fa.update.verifyingTitle) },
        text = {
            Column {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(10.dp))
                Text(Fa.update.verifyingBody, style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {},
    )
}

@Composable
private fun FailedDialog(failure: UpdateFailure, canRetry: Boolean, onRetry: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Fa.update.failedTitle) },
        text = { Text(updateFailureMessage(failure), style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            if (canRetry) TextButton(onClick = onRetry) { Text(Fa.update.retry) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(if (canRetry) Fa.update.later else Fa.common.ok) }
        },
    )
}

@Composable
private fun PermissionDialog(onOpenSettings: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Fa.update.permissionTitle) },
        text = { Text(Fa.update.permissionBody, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = { TextButton(onClick = onOpenSettings) { Text(Fa.update.openSettings) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(Fa.update.later) } },
    )
}

@Composable
private fun ReadyDialog(version: String, onInstall: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Fa.update.readyTitle.replace("{version}", version)) },
        text = { Text(Fa.update.readyBody, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = { TextButton(onClick = onInstall) { Text(Fa.update.installNow) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(Fa.update.later) } },
    )
}



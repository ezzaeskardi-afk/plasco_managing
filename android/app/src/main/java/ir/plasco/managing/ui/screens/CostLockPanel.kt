package ir.plasco.managing.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.plasco.managing.domain.PinHash
import ir.plasco.managing.model.Settings
import ir.plasco.managing.ui.Fa
import ir.plasco.managing.ui.LocalAppContainer
import ir.plasco.managing.ui.LocalShowMessage
import kotlinx.coroutines.launch

/**
 * The cost lock mirrors the web (`SettingsPage` + `providers.tsx`):
 * the switch only turns on when a PIN exists, setting a PIN enables the lock
 * and unlocks this session, and disabling it forgets the PIN. A restored file
 * can carry `costLockEnabled` without a hash; instead of leaving the shop
 * permanently hidden, this panel shows the set-PIN form in that case.
 */
@Composable
internal fun CostLockPanel(settings: Settings) {
    val container = LocalAppContainer.current
    val showMessage = LocalShowMessage.current
    val unlocked by container.costLock.unlocked.collectAsStateWithLifecycle()

    // رمزها عمداً در `remember` می‌مانند، نه `rememberSaveable`: وضعیت ذخیره‌شده
    // ممکن است در Bundle/دیسک سیستم بنشیند و رمز نباید از پردازه بیرون برود؛
    // کاربر با چرخش صفحه فقط همان فیلد رمز را دوباره تایپ می‌کند.
    var pinDraft by remember { mutableStateOf("") }
    var pinConfirm by remember { mutableStateOf("") }
    var unlockPin by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }

    val hasPin = !settings.costLockPinHash.isNullOrEmpty()
    // Only offer the unlock box when the lock is really on and a hash can be
    // checked; otherwise the user could be stuck behind a box that never opens.
    val needsPin = settings.costLockEnabled && !hasPin
    val showSetPin = !settings.costLockEnabled || needsPin
    val pinReady = pinDraft.length >= 4 && pinDraft == pinConfirm

    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(Fa.more.costLock, style = MaterialTheme.typography.bodyMedium)
                Text(
                    Fa.more.costLockHint,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = settings.costLockEnabled,
                onCheckedChange = { value ->
                    message = null
                    // scope برنامه: ترک «بیشتر» وسط ذخیره نباید تغییر قفل قیمت را لغو کند.
                    container.appScope.launch {
                        if (!value) {
                            container.settings.update { current ->
                                current.copy(costLockEnabled = false, costLockPinHash = null)
                            }
                            container.costLock.lock()
                            pinDraft = ""
                            pinConfirm = ""
                            unlockPin = ""
                        } else if (hasPin) {
                            container.settings.update { current -> current.copy(costLockEnabled = true) }
                        } else {
                            message = Fa.more.pinFirst
                        }
                    }
                },
            )
        }

        if (showSetPin) {
            if (needsPin) {
                Spacer(Modifier.height(8.dp))
                Text(
                    Fa.more.noPin,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(8.dp))
            PinField(Fa.more.pinSet, pinDraft) {
                pinDraft = it
                message = null
            }
            Spacer(Modifier.height(8.dp))
            PinField(Fa.more.pinChange, pinConfirm) {
                pinConfirm = it
                message = null
            }
            Spacer(Modifier.height(8.dp))
            Button(
                enabled = pinReady,
                onClick = {
                    val hash = PinHash.sha256(pinDraft)
                    // scope برنامه: ذخیرهٔ رمز و باز کردن قفل با ترک صفحه لغو نشود.
                    container.appScope.launch {
                        container.settings.update { current ->
                            current.copy(costLockPinHash = hash, costLockEnabled = true)
                        }
                        container.costLock.unlock(pinDraft, hash)
                        pinDraft = ""
                        pinConfirm = ""
                        message = null
                        showMessage(Fa.more.pinSaved)
                    }
                },
            ) { Text(Fa.more.pinSet) }
        } else if (unlocked) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    container.costLock.lock()
                    message = null
                    unlockPin = ""
                },
            ) { Text(Fa.more.lock) }
        } else {
            Spacer(Modifier.height(8.dp))
            PinField(Fa.more.pinEnter, unlockPin) {
                unlockPin = it
                message = null
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    if (container.costLock.unlock(unlockPin, settings.costLockPinHash)) {
                        unlockPin = ""
                        message = null
                    } else {
                        message = Fa.more.pinWrong
                    }
                },
            ) { Text(Fa.more.unlock) }
        }

        message?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun PinField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        textStyle = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth(),
    )
}

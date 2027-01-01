package ir.plasco.managing.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.plasco.managing.APP_VERSION
import ir.plasco.managing.data.CheckOutcome
import ir.plasco.managing.data.DownloadState
import ir.plasco.managing.domain.formatJalali
import ir.plasco.managing.model.ID
import ir.plasco.managing.model.StockState
import ir.plasco.managing.model.ThemeMode
import ir.plasco.managing.ui.Fa
import ir.plasco.managing.ui.LocalAppContainer
import ir.plasco.managing.ui.LocalShowMessage
import ir.plasco.managing.ui.components.ChipRow
import ir.plasco.managing.ui.components.Panel
import ir.plasco.managing.ui.components.ScreenHeader
import ir.plasco.managing.ui.components.SectionTitle
import ir.plasco.managing.ui.checkFailureMessage
import ir.plasco.managing.ui.components.TextField
import ir.plasco.managing.ui.theme.toneColor
import kotlinx.coroutines.launch

private data class LabelRow(val id: ID, val name: String)

/** حذف برچسب باید پرسش داشته باشد؛ نوعش تعیین می‌کند کدام مخزن صدا زده شود. */
private enum class LabelKind { Brand, Category, Location }

private data class PendingRemove(val kind: LabelKind, val id: ID, val name: String)

@Composable
fun MoreScreen(onOpenStockTake: () -> Unit, onOpenData: () -> Unit) {
    val container = LocalAppContainer.current
    val showMessage = LocalShowMessage.current
    val settings by container.hub.settings.collectAsStateWithLifecycle()
    val brands by container.hub.brands.collectAsStateWithLifecycle()
    val categories by container.hub.categories.collectAsStateWithLifecycle()
    val locations by container.hub.locations.collectAsStateWithLifecycle()
    val updateState by container.updater.state.collectAsStateWithLifecycle()

    // اسم فروشگاه و واحد پول مثل نسخهٔ وب با هر تغییر خودکار ذخیره می‌شوند؛
    // دکمهٔ «ذخیره»ی جدا فقط همین دو فیلد داشت و حالا لازم نیست. ترتیب
    // نوشتن‌ها را خود `SettingsRepo` با صف نگه می‌دارد؛ این شمارنده فقط می‌گوید
    // نوشتنی از همین صفحه در راه است تا پاسخ دیررس دیتابیس وسط تایپ چیزی را
    // که کاربر نوشته برنگرداند.
    var shopName by remember { mutableStateOf(settings.shopName) }
    var currency by remember { mutableStateOf(settings.currencyLabel) }
    @Suppress("AutoboxingStateCreation")
    var pendingShopWrites by remember { mutableStateOf(0) }
    // مقدار تازهٔ بازیابی/تغییر بیرونی وقتی نوشتنی در راه نیست در فرم می‌آید؛
    // وسط تایپ، پاسخ دیررسِ دیتابیس نباید چیزی را که کاربر نوشته برگرداند.
    // کلید افکت فقط خودِ مقدارهای ذخیره‌شده است، نه شمارندهٔ نوشتن‌ها: با صفر
    // شدن شمارنده، مقدار قدیمیِ هنوز جمع‌نشده نباید یک فریم متن تایپ‌شده را
    // برگرداند؛ وقتی مقدار تازه برسد، همین افکت با آن اجرا می‌شود.
    LaunchedEffect(settings.shopName, settings.currencyLabel) {
        if (pendingShopWrites == 0) {
            if (settings.shopName != shopName) shopName = settings.shopName
            if (settings.currencyLabel != currency) currency = settings.currencyLabel
        }
    }
    fun persistShop(name: String, label: String) {
        pendingShopWrites += 1
        container.appScope.launch {
            try {
                container.settings.update { current ->
                    current.copy(shopName = name, currencyLabel = label)
                }
            } catch (error: Throwable) {
                showMessage(messageFor(error))
            } finally {
                pendingShopWrites -= 1
            }
        }
    }

    // تایپ نیمه‌کارهٔ برچسب تازه هم با از بین رفتن ترکیب می‌ماند.
    var newBrand by rememberSaveable { mutableStateOf("") }
    var newCategory by rememberSaveable { mutableStateOf("") }
    var newLocation by rememberSaveable { mutableStateOf("") }
    var pendingRemove by remember { mutableStateOf<PendingRemove?>(null) }
    // جلوی دو بار زدن سریع که دو برند/دسته/مکان تکراری می‌سازد را می‌گیرد.
    var addingLabel by remember { mutableStateOf<LabelKind?>(null) }

    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item { ScreenHeader(title = Fa.more.title, subtitle = "${Fa.common.appName} $APP_VERSION") }

        item { SectionTitle(Fa.more.settings, Modifier.padding(horizontal = 12.dp)) }
        item {
            Panel(modifier = Modifier.padding(horizontal = 12.dp)) {
                TextField(
                    Fa.more.shopName,
                    shopName,
                    {
                        shopName = it
                        persistShop(it, currency)
                    },
                )
                Spacer(Modifier.height(8.dp))
                TextField(
                    Fa.more.currencyLabel,
                    currency,
                    {
                        currency = it
                        persistShop(shopName, it)
                    },
                )
                Spacer(Modifier.height(8.dp))
                Text(Fa.more.theme, style = MaterialTheme.typography.labelMedium)
                ChipRow(
                    options = listOf(
                        ThemeMode.System.wire to Fa.more.themeSystem,
                        ThemeMode.Light.wire to Fa.more.themeLight,
                        ThemeMode.Dark.wire to Fa.more.themeDark,
                    ),
                    selected = settings.theme.wire,
                    onSelect = { wire ->
                        container.appScope.launch {
                            try {
                                container.settings.update { current ->
                                    current.copy(theme = ThemeMode.entries.first { it.wire == wire })
                                }
                            } catch (error: Throwable) {
                                showMessage(messageFor(error))
                            }
                        }
                    },
                )
                Spacer(Modifier.height(8.dp))
                Text(Fa.more.textScale, style = MaterialTheme.typography.labelMedium)
                ChipRow(
                    options = listOf("1.0" to Fa.more.scaleNormal, "1.15" to Fa.more.scaleLarge, "1.3" to Fa.more.scaleHuge),
                    selected = settings.textScale.toString(),
                    onSelect = { value ->
                        container.appScope.launch {
                            try {
                                container.settings.update { current -> current.copy(textScale = value.toFloat()) }
                            } catch (error: Throwable) {
                                showMessage(messageFor(error))
                            }
                        }
                    },
                )
                Spacer(Modifier.height(12.dp))
                // قفل قیمت خرید مثل نسخهٔ وب: عددهای پولی خانه «•••» می‌شوند و
                // فیلد «قیمت خرید» در ویرایش کالا پنهان می‌ماند. فوری ذخیره می‌شود
                // (مثل رنگ و اندازهٔ متن).
                CostLockPanel(settings)
                Spacer(Modifier.height(12.dp))
            }
        }

        item { SectionTitle(Fa.more.labels, Modifier.padding(horizontal = 12.dp)) }

        item {
            LabelEditor(
                title = Fa.more.brands,
                rows = brands.map { LabelRow(it.id, it.name) },
                value = newBrand,
                onValueChange = { newBrand = it },
                onAdd = {
                    val name = newBrand.trim()
                    if (name.isEmpty() || addingLabel != null) return@LabelEditor
                    addingLabel = LabelKind.Brand
                    container.appScope.launch {
                        try {
                            container.labels.addBrand(name)
                            newBrand = ""
                        } catch (error: Throwable) {
                            showMessage(messageFor(error))
                        } finally {
                            addingLabel = null
                        }
                    }
                },
                onRemove = { row -> pendingRemove = PendingRemove(LabelKind.Brand, row.id, row.name) },
                addLabel = Fa.more.newBrand,
                adding = addingLabel == LabelKind.Brand,
            )
        }

        item {
            LabelEditor(
                title = Fa.more.categories,
                rows = categories.map { LabelRow(it.id, it.name) },
                value = newCategory,
                onValueChange = { newCategory = it },
                onAdd = {
                    val name = newCategory.trim()
                    if (name.isEmpty() || addingLabel != null) return@LabelEditor
                    addingLabel = LabelKind.Category
                    container.appScope.launch {
                        try {
                            container.labels.addCategory(name)
                            newCategory = ""
                        } catch (error: Throwable) {
                            showMessage(messageFor(error))
                        } finally {
                            addingLabel = null
                        }
                    }
                },
                onRemove = { row -> pendingRemove = PendingRemove(LabelKind.Category, row.id, row.name) },
                addLabel = Fa.more.newCategory,
                adding = addingLabel == LabelKind.Category,
            )
        }

        item {
            LabelEditor(
                title = Fa.more.locations,
                rows = locations.map { LabelRow(it.id, it.name) },
                value = newLocation,
                onValueChange = { newLocation = it },
                onAdd = {
                    val name = newLocation.trim()
                    if (name.isEmpty() || addingLabel != null) return@LabelEditor
                    addingLabel = LabelKind.Location
                    container.appScope.launch {
                        try {
                            container.labels.addLocation(name)
                            newLocation = ""
                        } catch (error: Throwable) {
                            showMessage(messageFor(error))
                        } finally {
                            addingLabel = null
                        }
                    }
                },
                onRemove = { row -> pendingRemove = PendingRemove(LabelKind.Location, row.id, row.name) },
                addLabel = Fa.more.newLocation,
                adding = addingLabel == LabelKind.Location,
            )
        }

        item { SectionTitle(Fa.more.data, Modifier.padding(horizontal = 12.dp)) }
        item {
            Panel(modifier = Modifier.padding(horizontal = 12.dp)) {
                Text(
                    "${Fa.more.lastBackup}: " + (settings.lastBackupAt?.let { formatJalali(it) } ?: Fa.more.never),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    Fa.more.dataHint,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Button(onClick = onOpenData) { Text(Fa.backup.title) }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onOpenStockTake) { Text(Fa.stocktake.title) }
            }
        }

        item { SectionTitle(Fa.more.about, Modifier.padding(horizontal = 12.dp)) }
        item {
            Panel(modifier = Modifier.padding(horizontal = 12.dp)) {
                Text(Fa.more.aboutBody, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "${Fa.common.appName} $APP_VERSION · ${Fa.more.dataOnDevice}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(Fa.update.autoCheck, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            Fa.update.autoCheckHint,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = updateState.autoCheck,
                        onCheckedChange = { container.updater.setAutoCheck(it) },
                    )
                }
                val offered = updateState.manifest
                if (offered != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        Fa.update.foundShort.replace("{version}", offered.versionName),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(4.dp))
                    Button(onClick = { container.updater.reopenDialog() }) {
                        Text(
                            if (updateState.download is DownloadState.Ready) {
                                Fa.update.installVersion.replace("{version}", offered.versionName)
                            } else {
                                Fa.update.downloadVersion.replace("{version}", offered.versionName)
                            },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    enabled = !updateState.checking,
                    onClick = {
                        container.appScope.launch {
                            when (val outcome = container.updater.checkNow()) {
                                CheckOutcome.UpdateFound, CheckOutcome.Busy -> Unit
                                CheckOutcome.UpToDate ->
                                    showMessage(Fa.update.upToDate.replace("{version}", APP_VERSION))
                                is CheckOutcome.Failed -> showMessage(checkFailureMessage(outcome.failure))
                            }
                        }
                    },
                ) { Text(if (updateState.checking) Fa.update.checking else Fa.update.checkNow) }
            }
        }
    }

    // حذف برچسب پرسش دارد (نسخهٔ وب با «واگرد» در توست جبران می‌کند)؛ یک بار اشتباهی
    // لمس‌شدن دکمه نباید برند/دسته/مکان را پنهان کند.
    val pending = pendingRemove
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { pendingRemove = null },
            title = { Text(Fa.common.confirm) },
            text = { Text(Fa.more.removeConfirm.replace("{name}", pending.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRemove = null
                        container.appScope.launch {
                            try {
                                when (pending.kind) {
                                    LabelKind.Brand -> container.labels.removeBrand(pending.id)
                                    LabelKind.Category -> container.labels.removeCategory(pending.id)
                                    LabelKind.Location -> container.labels.removeLocation(pending.id)
                                }
                                showMessage(Fa.more.removed)
                            } catch (error: Throwable) {
                                // مکانِ دارای موجودی/شمارش باز/پیش‌نویس حذف نمی‌شود؛
                                // دلیلش همین‌جا گفته می‌شود (مثل توست نسخهٔ وب).
                                showMessage(messageFor(error))
                            }
                        }
                    },
                ) { Text(Fa.common.delete, color = toneColor(StockState.Out)) }
            },
            dismissButton = { TextButton(onClick = { pendingRemove = null }) { Text(Fa.common.cancel) } },
        )
    }
}

@Composable
private fun LabelEditor(
    title: String,
    rows: List<LabelRow>,
    value: String,
    onValueChange: (String) -> Unit,
    onAdd: () -> Unit,
    onRemove: (LabelRow) -> Unit,
    addLabel: String,
    adding: Boolean = false,
) {
    Panel(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
        SectionTitle(title)
        rows.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(row.name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = { onRemove(row) }) { Text(Fa.common.delete) }
            }
        }
        Spacer(Modifier.height(4.dp))
        TextField(addLabel, value, onValueChange, enabled = !adding)
        Spacer(Modifier.height(8.dp))
        Button(onClick = onAdd, enabled = !adding) { Text(addLabel) }
    }
}

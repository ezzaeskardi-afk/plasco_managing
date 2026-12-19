package ir.plasco.managing.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.plasco.managing.data.LocationMemory
import ir.plasco.managing.data.StockTakeDraft
import ir.plasco.managing.domain.displayProductName
import ir.plasco.managing.domain.findProductByBarcode
import ir.plasco.managing.domain.formatJalali
import ir.plasco.managing.domain.formatNumber
import ir.plasco.managing.domain.parseIntegerInput
import ir.plasco.managing.model.ID
import ir.plasco.managing.model.Product
import ir.plasco.managing.model.StockTake
import ir.plasco.managing.model.StockTakeStatus
import ir.plasco.managing.ui.BindScreenGuard
import ir.plasco.managing.ui.Fa
import ir.plasco.managing.ui.LocalAppContainer
import ir.plasco.managing.ui.LocalScreenGuard
import ir.plasco.managing.ui.LocalShowMessage
import ir.plasco.managing.ui.components.ChipRow
import ir.plasco.managing.ui.components.EmptyState
import ir.plasco.managing.ui.components.NumberField
import ir.plasco.managing.ui.components.Panel
import ir.plasco.managing.ui.components.ScreenHeader
import ir.plasco.managing.ui.components.SectionTitle
import ir.plasco.managing.ui.scan.BarcodeScannerDialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@Composable
fun StockTakeScreen(onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val showMessage = LocalShowMessage.current
    val context = LocalContext.current
    val products by container.hub.products.collectAsStateWithLifecycle()
    val levels by container.hub.levels.collectAsStateWithLifecycle()
    val locations by container.hub.locations.collectAsStateWithLifecycle()
    val stockTakes by container.hub.stockTakes.collectAsStateWithLifecycle()

    var locationId by remember { mutableStateOf("") }
    val counts = remember { mutableStateMapOf<ID, String>() }
    var busy by remember { mutableStateOf(false) }
    var scanOpen by remember { mutableStateOf(false) }
    var historyOpen by remember { mutableStateOf(false) }
    var scanTarget by remember { mutableStateOf<Product?>(null) }
    var scanCount by remember { mutableStateOf("") }
    var confirmApply by remember { mutableStateOf(false) }
    var revertId by remember { mutableStateOf<ID?>(null) }
    var resumeId by remember { mutableStateOf<ID?>(null) }
    // The persisted draft is read once; the debounced writer must not overwrite
    // it with the initial empty screen before the restore effect has run.
    var draftRestored by remember { mutableStateOf(false) }
    // Backing out or switching the location used to throw away the typed counts
    // without a word. Both now go through one discard dialog when real text is
    // pending (blank map entries are just cleared fields, not work).
    var discardBack by remember { mutableStateOf(false) }
    var discardLocation by remember { mutableStateOf<String?>(null) }
    var discardResume by remember { mutableStateOf<ID?>(null) }

    val active = remember(products) { products.filter { it.active } }
    // کالاهای زنده (حذف‌نشده)؛ همان قاعدهٔ `listProducts` نسخهٔ وب. کالایی که
    // وسط شمارش حذف شده، شمارشش در تاریخچه می‌ماند ولی در شمارندهٔ تغییرات
    // و حرکت `count` حساب نمی‌شود.
    val liveIds = remember(products) { products.mapTo(HashSet()) { it.id } }
    val atLocation = remember(levels, locationId) {
        levels.filter { it.locationId == locationId }.associate { it.productId to it.qty }
    }

    // همان مکان آخر «ثبت ورود/خروج»؛ اگر آن مکان حذف شده باشد، شمارش‌های
    // نیمه‌کاره هم به مکان تازه منتقل نمی‌شوند. (حذف مکانِ دارای شمارش باز یا
    // پیش‌نویس در LabelRepo رد می‌شود؛ این مسیر فقط برای حذف بیرونی/بازیابی است
    // و دیگر بی‌صدا نیست.)
    LaunchedEffect(locations) {
        // تا فهرست واقعی مکان‌ها نرسیده، انتخاب پیش‌فرض/پاک‌کردن زودهنگام نکن.
        if (locations.isEmpty()) return@LaunchedEffect
        if (locations.none { it.id == locationId }) {
            val hadPending = counts.values.any { it.isNotBlank() }
            val remembered = LocationMemory.read(context)
            locationId = locations.firstOrNull { it.id == remembered }?.id
                ?: locations.firstOrNull()?.id.orEmpty()
            counts.clear()
            resumeId = null
            if (hadPending) {
                container.drafts.clear()
                showMessage(Fa.stocktake.locationRemoved)
            }
        }
    }

    // Counts typed before a process kill / low-memory restart come back. They
    // live in SharedPreferences (device-local scratch, never in a backup), and
    // an applied session is not resumed even if the draft outlived it.
    LaunchedEffect(locations) {
        // Wait for the first real location list. On a cold start (and after
        // process death Android may restore this screen directly) `locations`
        // is empty for a moment; reading the draft then used to look like "the
        // location was deleted" and deleted a whole afternoon of counts.
        if (draftRestored || locations.isEmpty()) return@LaunchedEffect
        val draft = container.drafts.read()
        if (draft != null && locations.any { it.id == draft.locationId }) {
            locationId = draft.locationId
            counts.clear()
            draft.counts.forEach { (productId, text) ->
                if (text.isNotBlank()) counts[productId] = text
            }
            resumeId = draft.resumeId?.takeIf { candidate ->
                stockTakes.any { it.id == candidate && it.status == StockTakeStatus.Open }
            }
            if (counts.isNotEmpty()) showMessage(Fa.stocktake.draftRestored)
        } else if (draft != null) {
            container.drafts.clear()
        }
        draftRestored = true
    }

    // Save after a short pause instead of once per keystroke; leaving this
    // screen is handled explicitly below, because cancelling this effect on
    // disposal would otherwise leave a stale draft behind.
    LaunchedEffect(Unit) {
        snapshotFlow { Triple(locationId, resumeId, counts.toMap()) }
            .collectLatest { (location, resume, map) ->
                delay(400)
                if (!draftRestored) return@collectLatest
                val pending = map.filterValues { it.isNotBlank() }
                if (location.isEmpty() || pending.isEmpty()) {
                    container.drafts.clear()
                } else {
                    container.drafts.write(StockTakeDraft(location, resume, pending))
                }
            }
    }

    // Leaving the tab within the 400 ms debounce window (or clearing the last
    // count and backing out) used to keep the previous draft: a deleted count
    // came back, or the last few keystrokes vanished. Flush the latest state
    // synchronously on disposal; explicit apply/discard already cleared counts.
    DisposableEffect(Unit) {
        onDispose {
            if (draftRestored) {
                val pending = counts.filterValues { it.isNotBlank() }
                if (locationId.isEmpty() || pending.isEmpty()) {
                    container.drafts.clear()
                } else {
                    container.drafts.write(StockTakeDraft(locationId, resumeId, pending))
                }
            }
        }
    }

    // فقط متن‌های عددی معتبر شمرده می‌شوند؛ «اعمال» هم از همین نقشه تغذیه می‌شود
    // تا جلسهٔ خالی ثبت نشود (همان محافظی که نسخهٔ وب دارد). منفی هم مثل نامعتبر
    // دور ریخته می‌شود تا شمارندهٔ تغییرات ردیف قرمز را نشمارد (وب اجازهٔ ثبتش نمی‌دهد).
    // derivedStateOf: با هر کلید، کل نقشه کپی نمی‌شود؛ فقط هنگام خواندن یک بار
    // محاسبه می‌شود و تا تغییر بعدی همان مقدار می‌ماند.
    val counted by remember(counts) {
        derivedStateOf {
            counts.mapNotNull { (productId, text) ->
                parseIntegerInput(text)?.takeIf { it >= 0 }?.let { productId to it }
            }.toMap()
        }
    }

    // تعداد کالاهایی که واقعاً عوض می‌شوند — همان هشداری که نسخهٔ وب می‌دهد.
    val changes = remember(counted, atLocation, liveIds) {
        counted.count { (productId, count) ->
            productId in liveIds && (atLocation[productId] ?: 0) != count
        }
    }

    // ثبت شمارش همان کالایی که همین حالا خوانده شد؛ «و بارکد بعدی» دوربین را بازمی‌گرداند.
    // خالی = بی‌صدا پاک می‌شود، نامعتبر یا منفی = خطا و دیالوگ می‌ماند (مثل وب)،
    // و پیام موفقیت فقط وقتی می‌آید که واقعاً عددی ذخیره شده باشد.
    fun saveScan(next: Boolean) {
        if (busy) return
        val target = scanTarget ?: return
        val text = scanCount.trim()
        if (text.isEmpty()) {
            counts.remove(target.id)
            scanTarget = null
            if (next) scanOpen = true
            return
        }
        val parsed = parseIntegerInput(text)
        if (parsed == null || parsed < 0) {
            showMessage(Fa.stocktake.enterQty)
            return
        }
        counts[target.id] = text
        scanTarget = null
        showMessage(Fa.stocktake.scanned)
        if (next) scanOpen = true
    }

    // اعمال و بازگردانی مثل نسخهٔ وب اول پرسش «مطمئنی؟» دارند؛ اعمال تعداد کالاهای
    // متغیر را می‌گوید و بازگردانی هم توضیح می‌دهد که جلسه دوباره «باز» می‌شود.
    fun applyCounts() {
        if (busy) return
        if (locations.none { it.id == locationId }) {
            showMessage(Fa.stocktake.pickLocation)
            return
        }
        // شمارش منفی معنی ندارد؛ نسخهٔ وب هم همان‌جا ردش می‌کند.
        if (counted.values.any { it < 0 }) {
            showMessage(Fa.stocktake.enterQty)
            return
        }
        busy = true
        // scope برنامه: ثبت شمارش حتی اگر صفحه به هر دلیلی از ترکیب بیرون برود
        // نباید وسط تراکنش لغو شود.
        container.appScope.launch {
            try {
                container.stock.applyStockTake(locationId, counted, stockTakeId = resumeId)
                LocationMemory.write(context, locationId)
                showMessage(Fa.stocktake.applied)
                counts.clear()
                resumeId = null
                container.drafts.clear()
            } catch (error: Throwable) {
                showMessage(messageFor(error))
            } finally {
                busy = false
            }
        }
    }

    val hasPendingCounts = counts.values.any { it.isNotBlank() }

    fun requestBack() {
        if (busy) return
        if (hasPendingCounts) {
            discardBack = true
        } else {
            container.drafts.clear()
            onBack()
        }
    }

    fun requestLocation(id: String) {
        if (busy || id == locationId) return
        if (hasPendingCounts) {
            discardLocation = id
        } else {
            locationId = id
            counts.clear()
            resumeId = null
            container.drafts.clear()
        }
    }

    // Continuing a saved session is a switch of working set just like changing
    // the location; pending counts must not be replaced without the dialog.
    fun resumeTake(id: ID) {
        if (busy) return
        busy = true
        container.appScope.launch {
            try {
                val saved = container.stock.itemsOf(id)
                val take = stockTakes.firstOrNull { it.id == id && it.status == StockTakeStatus.Open }
                    ?: return@launch
                locationId = take.locationId
                counts.clear()
                // همهٔ شمارش‌های جلسه برمی‌گردند — حتی کالایی که از آن موقع
                // غیرفعال شده؛ وب هم آیتم‌ها را بی‌فیلتر برمی‌گرداند.
                saved.forEach { counts[it.productId] = it.counted.toString() }
                resumeId = take.id
            } catch (error: Throwable) {
                showMessage(messageFor(error))
            } finally {
                busy = false
            }
        }
    }

    fun requestResume(take: StockTake) {
        if (busy) return
        // Re-tapping «ادامهٔ شمارش» on the session already open here must not
        // overwrite what is being typed; if all fields are blank it reloads.
        if (resumeId == take.id && hasPendingCounts) return
        if (hasPendingCounts) {
            discardResume = take.id
        } else {
            resumeTake(take.id)
        }
    }

    // System/gesture back must not slip past the guard either.
    BackHandler(enabled = busy || hasPendingCounts) {
        if (!busy && hasPendingCounts) discardBack = true
    }

    fun revertTake(id: ID) {
        if (busy) return
        busy = true
        // برگرداندن هم نوشتن مهم است؛ نباید با ترک صفحه لغو شود.
        container.appScope.launch {
            try {
                container.stock.revertStockTake(id)
                showMessage(Fa.stocktake.reverted)
                // شمارش‌های روی صفحه مالِ جلسهٔ برگردانده‌شده بود؛ پاک می‌شوند تا
                // ثبت دوباره جلسهٔ تازه نسازد (ادامه از خود ردیف تاریخچه شروع می‌شود).
                counts.clear()
                resumeId = null
                container.drafts.clear()
            } catch (error: Throwable) {
                showMessage(messageFor(error))
            } finally {
                busy = false
            }
        }
    }

    // نوار پایین و دکمهٔ برگشتِ سرصفحه هم از همین قرارداد مشترک می‌پرسند:
    // تا کار در جریان است خروج نیست، و با شمارش ذخیره‌نشده اول «دور بیندازم؟».
    val leaveGuard = LocalScreenGuard.current
    BindScreenGuard(
        guard = leaveGuard,
        dirty = hasPendingCounts,
        busy = busy,
        dirtyTitle = Fa.stocktake.discardTitle,
        dirtyBody = Fa.stocktake.discardBody,
        discardLabel = Fa.stocktake.discard,
        keepLabel = Fa.stocktake.keepCounting,
        onDiscard = {
            counts.clear()
            resumeId = null
            container.drafts.clear()
        },
    )

    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(modifier = Modifier.weight(1f)) {
            item {
                ScreenHeader(
                    title = Fa.stocktake.title,
                    subtitle = if (resumeId != null) Fa.stocktake.resume else Fa.stocktake.applyHint,
                    onBack = { requestBack() },
                    action = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            OutlinedButton(
                                onClick = { if (!busy) scanOpen = true },
                                enabled = !busy,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) { Text(Fa.scan.button) }
                            OutlinedButton(
                                onClick = { if (!busy) historyOpen = true },
                                enabled = !busy,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) { Text(Fa.stocktake.historyShort) }
                        }
                    },
                )
            }

            item { SectionTitle(Fa.stocktake.location, Modifier.padding(horizontal = 12.dp)) }
            item {
                ChipRow(
                    options = locations.map { it.id to it.name },
                    selected = locationId,
                    onSelect = { requestLocation(it) },
                    modifier = Modifier.padding(horizontal = 12.dp),
                    enabled = !busy,
                )
            }

            if (active.isEmpty()) {
                item { EmptyState(Fa.stocktake.empty) }
            }

            items(active, key = { it.id }) { product ->
                val systemQty = atLocation[product.id] ?: 0
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(displayProductName(product.name), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                        Text(
                            "${product.code} · ${Fa.movements.pieces}: ${formatNumber(systemQty)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    // مقدار منفی معنادار نیست؛ همان‌جا کادر قرمز می‌شود (وب هم در
                    // «ذخیره» ردش می‌کند) — تا فقط در لحظهٔ «ثبت شمارش» معلوم نشود.
                    val text = counts[product.id].orEmpty()
                    val parsed = parseIntegerInput(text)
                    OutlinedTextField(
                        value = text,
                        onValueChange = { counts[product.id] = it },
                        label = { Text(Fa.stocktake.counted) },
                        isError = text.isNotBlank() && (parsed == null || parsed < 0),
                        enabled = !busy,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        textStyle = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.width(120.dp),
                    )
                }
            }
        }
        // ثبت شمارش همیشه در دسترس است؛ قبلاً ته فهرست ۵٬۰۰۰ کالایی بود و
        // عملاً پیدا نمی‌شد. هر وقت شمارشی هست، نوار بالای ناوبری می‌ماند.
        if (counted.isNotEmpty() || busy) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 3.dp,
                shadowElevation = 6.dp,
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(
                        Fa.stocktake.deltaCount.replace("{count}", formatNumber(changes)),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(
                        enabled = !busy && counted.isNotEmpty(),
                        onClick = { confirmApply = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(Fa.stocktake.applying)
                        } else {
                            Text(Fa.stocktake.apply)
                        }
                    }
                }
            }
        }
    }

    if (scanOpen) {
        BarcodeScannerDialog(
            onResult = { code ->
                scanOpen = false
                // مثل نسخهٔ وب در میان همهٔ کالاهای زنده می‌گردد؛ بارکد کالای
                // غیرفعال هم باید پیدا شود، وگرنه «پیدا نشد» دروغ است.
                val found = findProductByBarcode(products, code)
                if (found == null) {
                    showMessage(Fa.scan.notFound + " " + code)
                } else {
                    scanTarget = found
                    scanCount = counts[found.id].orEmpty()
                }
            },
            onDismiss = { scanOpen = false },
            hint = Fa.stocktake.scanHint,
        )
    }

    val target = scanTarget
    if (target != null) {
        AlertDialog(
            onDismissRequest = { scanTarget = null },
            title = { Text(displayProductName(target.name)) },
            text = {
                Column {
                    Text(
                        "${target.code} · ${Fa.movements.pieces} ${Fa.stocktake.atLocation}: ${formatNumber(atLocation[target.id] ?: 0)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val before = counts[target.id]
                    if (!before.isNullOrBlank()) {
                        Text(
                            Fa.stocktake.countedBefore.replace("{count}", before),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    // همان راهنمای دیالوگ وب: «با دوربین بارکد کالا را بخوان…»
                    Text(
                        Fa.stocktake.scanHint,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    NumberField(
                        Fa.stocktake.counted,
                        scanCount,
                        { if (!busy) scanCount = it },
                        enabled = !busy,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row {
                        OutlinedButton(
                            enabled = !busy,
                            onClick = { scanCount = maxOf(0, (parseIntegerInput(scanCount) ?: 0) - 1).toString() },
                        ) { Text(Fa.common.minusOne) }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(
                            enabled = !busy,
                            onClick = { scanCount = ((parseIntegerInput(scanCount) ?: 0) + 1).toString() },
                        ) { Text(Fa.common.plusOne) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { saveScan(next = false) }) { Text(Fa.common.save) } },
            dismissButton = { TextButton(onClick = { saveScan(next = true) }) { Text(Fa.stocktake.scanNext) } },
        )
    }

    if (confirmApply) {
        AlertDialog(
            onDismissRequest = { confirmApply = false },
            title = { Text(Fa.common.confirm) },
            text = {
                Text(
                    if (changes == 0) {
                        Fa.stocktake.applyEmptyConfirm
                    } else {
                        Fa.stocktake.applyConfirm.replace("{count}", formatNumber(changes))
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmApply = false
                        applyCounts()
                    },
                ) { Text(Fa.stocktake.apply) }
            },
            dismissButton = { TextButton(onClick = { confirmApply = false }) { Text(Fa.common.cancel) } },
        )
    }

    val targetLocation = discardLocation
    val targetResume = discardResume
    if (discardBack || targetLocation != null || targetResume != null) {
        AlertDialog(
            onDismissRequest = {
                discardBack = false
                discardLocation = null
                discardResume = null
            },
            title = { Text(Fa.stocktake.discardTitle) },
            text = { Text(Fa.stocktake.discardBody) },
            confirmButton = {
                TextButton(
                    onClick = {
                        discardBack = false
                        discardLocation = null
                        discardResume = null
                        counts.clear()
                        resumeId = null
                        container.drafts.clear()
                        when {
                            targetResume != null -> resumeTake(targetResume)
                            targetLocation != null -> locationId = targetLocation
                            else -> onBack()
                        }
                    },
                ) { Text(Fa.stocktake.discard) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        discardBack = false
                        discardLocation = null
                        discardResume = null
                    },
                ) { Text(Fa.stocktake.keepCounting) }
            },
        )
    }

    val pendingRevert = revertId
    if (pendingRevert != null) {
        AlertDialog(
            onDismissRequest = { revertId = null },
            title = { Text(Fa.common.confirm) },
            text = { Text(Fa.stocktake.revertConfirm) },
            confirmButton = {
                TextButton(
                    onClick = {
                        revertId = null
                        revertTake(pendingRevert)
                    },
                ) { Text(Fa.stocktake.revert) }
            },
            dismissButton = { TextButton(onClick = { revertId = null }) { Text(Fa.common.cancel) } },
        )
    }

    // تاریخچه زیر فهرست ۵٬۰۰۰ کالایی عملاً دست‌نیافتنی بود؛ حالا از سرصفحه
    // باز می‌شود و همان‌جا می‌شود برگرداند یا جلسهٔ نیمه‌کاره را ادامه داد.
    if (historyOpen) {
        AlertDialog(
            onDismissRequest = { historyOpen = false },
            title = { Text(Fa.stocktake.history) },
            text = {
                if (stockTakes.isEmpty()) {
                    Text(Fa.stocktake.historyEmpty)
                } else {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        stockTakes.forEach { take ->
                            Panel(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                Column {
                                    Text(
                                        locations.firstOrNull { it.id == take.locationId }?.name ?: Fa.common.unknown,
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                    Text(
                                        formatJalali(take.appliedAt ?: take.updatedAt) + " · " + when (take.status) {
                                            StockTakeStatus.Applied -> Fa.stocktake.statusApplied
                                            StockTakeStatus.Open -> Fa.stocktake.statusOpen
                                            StockTakeStatus.Cancelled -> Fa.stocktake.statusCancelled
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    when (take.status) {
                                        StockTakeStatus.Applied -> OutlinedButton(
                                            enabled = !busy,
                                            onClick = {
                                                historyOpen = false
                                                revertId = take.id
                                            },
                                        ) { Text(Fa.stocktake.revert) }
                                        // جلسهٔ نیمه‌کاره (برگردانده‌شده) را همین‌جا می‌شود ادامه داد:
                                        // مکان و شمارش‌های قبلی‌اش برمی‌گردند و دوباره ثبت می‌شود.
                                        StockTakeStatus.Open -> OutlinedButton(
                                            enabled = !busy,
                                            onClick = {
                                                historyOpen = false
                                                requestResume(take)
                                            },
                                        ) { Text(Fa.stocktake.resume) }
                                        StockTakeStatus.Cancelled -> Unit
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { historyOpen = false }) { Text(Fa.common.ok) }
            },
        )
    }
}

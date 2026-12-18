package ir.plasco.managing.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.plasco.managing.data.InsufficientStockException
import ir.plasco.managing.data.LocationHasStockException
import ir.plasco.managing.data.NewProduct
import ir.plasco.managing.domain.OpeningPlace
import ir.plasco.managing.domain.findProductByBarcode
import ir.plasco.managing.domain.openingPiecesFor
import ir.plasco.managing.domain.openingPlaceOf
import ir.plasco.managing.domain.displayProductName
import ir.plasco.managing.domain.formatNumber
import ir.plasco.managing.domain.normalizeBarcode
import ir.plasco.managing.domain.parseBarcodeList
import ir.plasco.managing.domain.parseIntegerInput
import ir.plasco.managing.model.ID
import ir.plasco.managing.ui.Fa
import ir.plasco.managing.ui.LocalAppContainer
import ir.plasco.managing.ui.LocalShowMessage
import ir.plasco.managing.ui.LocalUnsavedChangesGuard
import ir.plasco.managing.ui.components.ChipRow
import ir.plasco.managing.ui.components.EmptyState
import ir.plasco.managing.ui.components.NumberField
import ir.plasco.managing.ui.components.Panel
import ir.plasco.managing.ui.components.PhotoSection
import ir.plasco.managing.ui.components.ScreenHeader
import ir.plasco.managing.ui.components.SectionTitle
import ir.plasco.managing.ui.components.TextField
import ir.plasco.managing.ui.scan.BarcodeScannerDialog
import ir.plasco.managing.ui.theme.toneColor
import ir.plasco.managing.model.StockState
import kotlinx.coroutines.launch

@Composable
fun ProductFormScreen(productId: ID?, onDone: () -> Unit) {
    val container = LocalAppContainer.current
    val showMessage = LocalShowMessage.current
    val scope = rememberCoroutineScope()
    val products by container.hub.products.collectAsStateWithLifecycle()
    val brands by container.hub.brands.collectAsStateWithLifecycle()
    val categories by container.hub.categories.collectAsStateWithLifecycle()
    val locations by container.hub.locations.collectAsStateWithLifecycle()
    val settings by container.hub.settings.collectAsStateWithLifecycle()
    val costUnlocked by container.costLock.unlocked.collectAsStateWithLifecycle()
    val costVisible = !settings.costLockEnabled || costUnlocked
    val currency = settings.currencyLabel.ifBlank { "تومان" }

    val existing = remember(productId, products) { products.firstOrNull { it.id == productId } }
    val key = existing?.id ?: "new"

    // Typed values survive a process kill / low-memory restart, not only a
    // rotation. The photo bytes deliberately stay in `remember`: a 800 px JPEG
    // can approach the Binder state limit, and losing an unsaved photo is less
    // bad than a crash while saving the whole form.
    var name by rememberSaveable(key) { mutableStateOf(existing?.name.orEmpty()) }
    var code by rememberSaveable(key) { mutableStateOf(existing?.code.orEmpty()) }
    var buyPrice by rememberSaveable(key) { mutableStateOf(existing?.buyPrice?.let { formatNumber(it) }.orEmpty()) }
    var retailPrice by rememberSaveable(key) { mutableStateOf(existing?.retailPrice?.let { formatNumber(it) }.orEmpty()) }
    var wholesale by rememberSaveable(key) {
        mutableStateOf(existing?.wholesalePrice?.let { formatNumber(it) }.orEmpty())
    }
    var packSize by rememberSaveable(key) { mutableStateOf(existing?.packSize?.toString() ?: "1") }
    var note by rememberSaveable(key) { mutableStateOf(existing?.note.orEmpty()) }
    var barcodes by rememberSaveable(key) { mutableStateOf(existing?.barcodes?.joinToString("\n").orEmpty()) }
    var scanOpen by remember { mutableStateOf(false) }
    var brandId by rememberSaveable(key) { mutableStateOf(existing?.brandId.orEmpty()) }
    var categoryId by rememberSaveable(key) { mutableStateOf(existing?.categoryId.orEmpty()) }
    var newCategory by rememberSaveable(key) { mutableStateOf("") }
    var categoryBusy by remember { mutableStateOf(false) }
    var photoPending by remember(key) { mutableStateOf<ByteArray?>(null) }
    var photoCleared by rememberSaveable(key) { mutableStateOf(false) }
    var cartonsIn by rememberSaveable(key) { mutableStateOf("") }
    var piecesIn by rememberSaveable(key) { mutableStateOf("") }
    var shopHasCartons by rememberSaveable(key) { mutableStateOf(false) }
    var locationId by rememberSaveable(key) { mutableStateOf(locations.firstOrNull()?.id.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }

    // A shelf deleted while this form was open must not receive the initial
    // stock (the repo would reject it); fall back to the first live location.
    LaunchedEffect(locations) {
        if (locations.isNotEmpty() && locations.none { it.id == locationId }) {
            locationId = locations.first().id
        }
    }

    // ساخت دسته همان‌جا در فرم؛ قبلاً فقط در «بیشتر» بود و اگر دسته‌ای نبود
    // فرم هیچ راهی برای ساختنش نشان نمی‌داد.
    fun addCategory() {
        val name = newCategory.trim()
        if (name.isEmpty() || categoryBusy) return
        categoryBusy = true
        scope.launch {
            try {
                val created = container.labels.addCategory(name)
                categoryId = created.id
                newCategory = ""
                showMessage(Fa.products.categoryAdded)
            } catch (error: Throwable) {
                showMessage(messageFor(error))
            } finally {
                categoryBusy = false
            }
        }
    }

    val selectedLocation = locations.firstOrNull { it.id == locationId } ?: locations.firstOrNull()
    val openingPlace = selectedLocation?.let { openingPlaceOf(it.id, it.name) } ?: OpeningPlace.Other
    val openingIsWarehouse = openingPlace == OpeningPlace.Warehouse
    val openingIsShop = openingPlace == OpeningPlace.Shop
    val openingLabel = when {
        openingIsWarehouse -> Fa.products.openingWarehouse
        openingIsShop -> Fa.products.openingShelf
        selectedLocation != null -> Fa.products.openingAtLocation.replace("{location}", selectedLocation.name)
        else -> Fa.products.openingStock
    }
    val entrySize = (parseIntegerInput(packSize) ?: 1).coerceAtLeast(1)
    // شمارش اول کار تابع مکان است: مغازه «عدد قفسه» و فقط اگر کلید «کارتن هم در
    // مغازه داریم» روشن باشد «کارتن × تعداد در کارتن» هم اضافه می‌شود؛ انبار فقط
    // «کارتن × تعداد در کارتن» و بقیهٔ مکان‌ها فقط «عدد».
    val entryPieces = openingPiecesFor(
        openingPlace,
        if (openingIsShop && !shopHasCartons) 0 else parseIntegerInput(cartonsIn) ?: 0,
        parseIntegerInput(piecesIn) ?: 0,
        entrySize,
    )

    // همان محافظ نسخهٔ وب (`ProductFormPage`): خروج از فرمِ دارای تغییرِ
    // ذخیره‌نشده بی‌صدا نیست — نه با فلش/بک سیستم، نه با تپ نوار پایین.
    val base = remember(key) {
        if (existing == null) {
            FormBase()
        } else {
            FormBase(
                name = existing.name,
                code = existing.code,
                buyPrice = formatNumber(existing.buyPrice),
                retailPrice = formatNumber(existing.retailPrice),
                wholesale = existing.wholesalePrice?.let { formatNumber(it) }.orEmpty(),
                packSize = existing.packSize.toString(),
                note = existing.note.orEmpty(),
                barcodes = existing.barcodes.joinToString("\n"),
                brandId = existing.brandId.orEmpty(),
                categoryId = existing.categoryId.orEmpty(),
            )
        }
    }
    val dirty = name != base.name ||
        code != base.code ||
        buyPrice != base.buyPrice ||
        retailPrice != base.retailPrice ||
        wholesale != base.wholesale ||
        packSize != base.packSize ||
        note != base.note ||
        barcodes != base.barcodes ||
        brandId != base.brandId ||
        categoryId != base.categoryId ||
        newCategory.isNotBlank() ||
        photoPending != null ||
        photoCleared ||
        (existing == null && entryPieces > 0)

    fun requestLeave() {
        if (busy) return
        if (dirty) confirmDiscard = true else onDone()
    }

    fun save() {
        // هیچ فیلدی اجباری نیست (AGENTS.md بخش ۲۵): نام خالی هم ذخیره می‌شود و
        // فهرست‌ها «بدون نام» نشان می‌دهند؛ فقط عیب واقعی جلوی ذخیره را می‌گیرد.
        // پول مثل وب اعتبارسنجی می‌شود: متن نامعتبر یا منفی با پیام خودش برمی‌گردد
        // و بی‌صدا صفر نمی‌شود.
        val parsedBuy = if (buyPrice.isBlank()) 0 else parseIntegerInput(buyPrice)
        val parsedRetail = if (retailPrice.isBlank()) 0 else parseIntegerInput(retailPrice)
        val parsedWholesale = if (wholesale.isBlank()) null else parseIntegerInput(wholesale)
        if (parsedBuy == null || parsedBuy < 0) {
            showMessage(Fa.products.buyPriceInvalid)
            return
        }
        if (parsedRetail == null || parsedRetail < 0) {
            showMessage(Fa.products.retailPriceInvalid)
            return
        }
        if (wholesale.isNotBlank() && (parsedWholesale == null || parsedWholesale < 0)) {
            showMessage(Fa.products.wholesalePriceInvalid)
            return
        }
        val size = (parseIntegerInput(packSize) ?: 1).coerceAtLeast(1)
        val initial = openingPiecesFor(
            openingPlace,
            if (openingIsShop && !shopHasCartons) 0 else parseIntegerInput(cartonsIn) ?: 0,
            parseIntegerInput(piecesIn) ?: 0,
            size,
        )
        busy = true
        scope.launch {
            // عکس مثل بقیهٔ فیلدها با همین ذخیره می‌نشیند: انتخاب‌شده را می‌نویسد و
            // «حذف عکس» را هم همان‌جا اعمال می‌کند (رفتار نسخهٔ وب).
            var savedId: ID? = existing?.id
            var photoNote: String? = null
            try {
                if (existing == null) {
                    val created = container.products.create(
                        NewProduct(
                            name = name.trim(),
                            code = code.trim().ifEmpty { null },
                            brandId = brandId.ifEmpty { null },
                            categoryId = categoryId.ifEmpty { null },
                            barcodes = parseBarcodeList(barcodes),
                            packSize = size,
                            buyPrice = parsedBuy,
                            retailPrice = parsedRetail,
                            wholesalePrice = parsedWholesale,
                            note = note.ifBlank { null },
                            initialQty = initial,
                            locationId = selectedLocation?.id,
                        ),
                    )
                    savedId = created.id
                } else {
                    container.products.update(
                        existing.copy(
                            name = name.trim(),
                            code = code.trim().ifEmpty { existing.code },
                            brandId = brandId.ifEmpty { null },
                            categoryId = categoryId.ifEmpty { null },
                            barcodes = parseBarcodeList(barcodes),
                            packSize = size,
                            buyPrice = parsedBuy,
                            retailPrice = parsedRetail,
                            wholesalePrice = parsedWholesale,
                            note = note.ifBlank { null },
                        ),
                    )
                }
                val pendingBytes = photoPending
                if (pendingBytes != null && savedId != null) {
                    photoNote = runCatching { container.photos.setPhoto(savedId, pendingBytes) }
                        .fold({ Fa.photos.saved }, { Fa.photos.failed })
                } else if (photoCleared && savedId != null) {
                    container.photos.deletePhoto(savedId)
                    photoNote = Fa.photos.deleted
                }
                val base = if (existing == null) Fa.products.saved else Fa.products.updated
                showMessage(base + (photoNote?.let { " · $it" } ?: ""))
                onDone()
            } catch (error: Throwable) {
                showMessage(messageFor(error))
            } finally {
                busy = false
            }
        }
    }

    // شناسهٔ ناموجود (کالای حذف‌شده یا مسیرِ کهنه) نباید فرمِ خالیِ «کالای تازه»
    // نشان بدهد که با ذخیره، کالای تکراری بسازد. «کالاها که لود شدند» شرط است تا
    // در شروع سرد یا بازیابی مسیر، فرم سالم فلش نزند.
    if (productId != null && existing == null && products.isNotEmpty()) {
        Column(modifier = Modifier.fillMaxSize()) {
            ScreenHeader(title = Fa.products.editTitle, onBack = onDone)
            EmptyState(Fa.errors.noProduct, Fa.common.back, onDone)
        }
        return
    }

    val leaveGuard = LocalUnsavedChangesGuard.current
    DisposableEffect(leaveGuard, dirty) {
        if (dirty) {
            leaveGuard?.activate(
                title = Fa.products.discardTitle,
                body = Fa.products.discardBody,
                confirmLabel = Fa.products.discardLeave,
                dismissLabel = Fa.products.keepEditing,
            )
        } else {
            leaveGuard?.deactivate()
        }
        onDispose {
            if (dirty) leaveGuard?.deactivate()
        }
    }
    BackHandler(enabled = busy || dirty) {
        if (!busy && dirty) confirmDiscard = true
    }

    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item {
            ScreenHeader(
                title = if (existing == null) Fa.products.newProduct else Fa.products.editTitle,
                subtitle = existing?.code,
                onBack = { requestLeave() },
            )
        }

        // فرم یک تکه است و آکاردئونی ندارد: هر گروه تیتر خودش را دارد و کل
        // فهرست در یک اسکرول میآید؛ نام خالی مجاز است (AGENTS.md بخش ۲۵).
        item { SectionTitle(Fa.products.sectionInfo, Modifier.padding(horizontal = 12.dp)) }
        item {
            Panel(modifier = Modifier.padding(horizontal = 12.dp)) {
                TextField(Fa.products.name, name, { name = it }, supporting = Fa.products.nameHint)
                Spacer(Modifier.height(8.dp))
                TextField(Fa.products.code, code, { code = it }, supporting = Fa.products.codeHint)
            }
        }

        item { SectionTitle(Fa.products.sectionPrices, Modifier.padding(horizontal = 12.dp)) }
        item {
            Panel(modifier = Modifier.padding(horizontal = 12.dp)) {
                // قفل قیمت (مثل نسخهٔ وب): فقط در ویرایشِ کالای موجود پنهان میشود؛
                // مقدار قبلی در همان state میماند و بی‌تغییر دوباره فرستاده میشود.
                // «کالای جدید» از خالی شروع می‌شود، پس فیلدش می‌ماند.
                if (existing == null || costVisible) {
                    NumberField(
                        Fa.products.buyPrice,
                        buyPrice,
                        { buyPrice = it },
                        groupThousands = true,
                        suffix = currency,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                NumberField(
                    Fa.products.retailPrice,
                    retailPrice,
                    { retailPrice = it },
                    groupThousands = true,
                    suffix = currency,
                )
                Spacer(Modifier.height(8.dp))
                NumberField(
                    Fa.products.wholesalePrice,
                    wholesale,
                    { wholesale = it },
                    groupThousands = true,
                    suffix = currency,
                )
            }
        }

        if (brands.isNotEmpty()) {
            item { SectionTitle(Fa.products.brand, Modifier.padding(horizontal = 12.dp)) }
            item {
                ChipRow(
                    options = listOf("" to Fa.products.noBrand) + brands.map { it.id to it.name },
                    selected = brandId,
                    onSelect = { brandId = it },
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
        }

        // دسته همیشه دیده می‌شود و همان‌جا ساخته می‌شود؛ «بدون دسته» هم یک
        // انتخاب روشن است، نه فهرست خالیِ «همه».
        item { SectionTitle(Fa.products.category, Modifier.padding(horizontal = 12.dp)) }
        item {
            Panel(modifier = Modifier.padding(horizontal = 12.dp)) {
                ChipRow(
                    options = listOf("" to Fa.products.noCategory) + categories.map { it.id to it.name },
                    selected = categoryId,
                    onSelect = { categoryId = it },
                )
                Spacer(Modifier.height(8.dp))
                TextField(Fa.products.newCategory, newCategory, { newCategory = it })
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { addCategory() },
                    enabled = !categoryBusy && newCategory.isNotBlank(),
                ) { Text(Fa.products.addCategory) }
            }
        }

        // پنل «موجودی»: اول «محل موجودی»، زیرش فیلدهای همان مکان — مغازه فقط
        // «تعداد موجودی در قفسه مغازه» و اگر کلید «کارتن هم در مغازه داریم» روشن
        // شود «تعداد در کارتن» و «تعداد کارتن» هم می‌آید؛ انبار «تعداد در کارتن»
        // و «تعداد موجودی کارتن در انبار»؛ بقیه «تعداد در کارتن» و «تعداد موجودی
        // در {نام مکان}».
        item { SectionTitle(Fa.products.sectionPack, Modifier.padding(horizontal = 12.dp)) }
        item {
            Panel(modifier = Modifier.padding(horizontal = 12.dp)) {
                if (existing == null) {
                    if (locations.isNotEmpty()) {
                        Text(Fa.products.initialLocation, style = MaterialTheme.typography.labelMedium)
                        ChipRow(
                            options = locations.map { it.id to it.name },
                            selected = selectedLocation?.id.orEmpty(),
                            onSelect = { locationId = it },
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    if (openingIsShop) {
                        NumberField(openingLabel, piecesIn, { piecesIn = it })
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(Fa.products.shopHasCartons, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    Fa.products.shopHasCartonsHint,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Switch(checked = shopHasCartons, onCheckedChange = { shopHasCartons = it })
                        }
                        if (shopHasCartons) {
                            Spacer(Modifier.height(8.dp))
                            NumberField(Fa.products.packSize, packSize, { packSize = it })
                            Spacer(Modifier.height(8.dp))
                            NumberField(Fa.movements.cartons, cartonsIn, { cartonsIn = it })
                        }
                    } else {
                        NumberField(Fa.products.packSize, packSize, { packSize = it })
                        Spacer(Modifier.height(8.dp))
                        if (openingIsWarehouse) {
                            NumberField(Fa.products.openingWarehouse, cartonsIn, { cartonsIn = it })
                        } else {
                            NumberField(openingLabel, piecesIn, { piecesIn = it })
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "${Fa.movements.liveTotal}: ${formatNumber(entryPieces)} ${Fa.movements.pieces}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    NumberField(Fa.products.packSize, packSize, { packSize = it })
                }
            }
        }

        item { SectionTitle(Fa.products.sectionMedia, Modifier.padding(horizontal = 12.dp)) }
        item {
            Panel(modifier = Modifier.padding(horizontal = 12.dp)) {
                PhotoSection(
                    productId = existing?.id,
                    pending = photoPending,
                    onPending = { bytes ->
                        photoPending = bytes
                        if (bytes != null) photoCleared = false
                    },
                    cleared = photoCleared,
                    onCleared = {
                        photoPending = null
                        photoCleared = true
                    },
                    onMessage = showMessage,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = barcodes,
                    onValueChange = { barcodes = it },
                    label = { Text(Fa.scan.codes) },
                    supportingText = { Text(Fa.scan.codesHint) },
                    minLines = 2,
                    textStyle = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { scanOpen = true }) { Text(Fa.scan.addWithCamera) }
                Spacer(Modifier.height(8.dp))
                TextField(Fa.products.note, note, { note = it })
            }
        }

        item {
            Column(modifier = Modifier.padding(12.dp)) {
                Button(onClick = { save() }, enabled = !busy) {
                    // برچسب دکمه فعل است؛ «کالا ذخیره شد» پیام بعد از ذخیره‌است، نه دستور.
                    Text(Fa.common.save)
                }
                Spacer(Modifier.height(8.dp))
                if (existing != null) {
                    // حذف بی‌واگرد است؛ مثل تأییدهای نسخهٔ وب یک پرسش می‌آید.
                    OutlinedButton(
                        onClick = { confirmDelete = true },
                    ) {
                        Text(Fa.common.delete, color = toneColor(StockState.Out))
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                container.products.setActive(existing.id, !existing.active)
                                showMessage(Fa.products.updated)
                            }
                        },
                    ) {
                        Text(if (existing.active) Fa.products.deactivate else Fa.products.activate)
                    }
                }
            }
        }
    }

    // بارکد خوانده‌شده به همین فهرست اضافه می‌شود و با ذخیرهٔ فرم می‌ماند.
    if (scanOpen) {
        BarcodeScannerDialog(
            onResult = { raw ->
                scanOpen = false
                val code = normalizeBarcode(raw)
                val owner = if (code.isEmpty()) {
                    null
                } else {
                    findProductByBarcode(products.filter { it.id != existing?.id }, code)
                }
                when {
                    code.isEmpty() -> showMessage(Fa.scan.notFound)
                    owner != null -> showMessage(Fa.scan.otherProduct.replace("{name}", displayProductName(owner.name)))
                    else -> {
                        barcodes = (parseBarcodeList(barcodes) + code).distinct().joinToString("\n")
                        showMessage(Fa.scan.added)
                    }
                }
            },
            onDismiss = { scanOpen = false },
        )
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(Fa.products.discardTitle) },
            text = { Text(Fa.products.discardBody) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDiscard = false
                        onDone()
                    },
                ) { Text(Fa.products.discardLeave, color = toneColor(StockState.Out)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text(Fa.products.keepEditing) }
            },
        )
    }

    if (confirmDelete && existing != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(Fa.common.confirm) },
            text = { Text(Fa.products.deleteConfirm.replace("{name}", displayProductName(existing.name))) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        scope.launch {
                            container.products.softDelete(existing.id)
                            showMessage(Fa.products.deleted)
                            onDone()
                        }
                    },
                ) { Text(Fa.common.delete, color = toneColor(StockState.Out)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(Fa.common.cancel) }
            },
        )
    }
}

/** مقادیر اولیهٔ فرم برای تشخیص «تغییر ذخیره‌نشده». */
private data class FormBase(
    val name: String = "",
    val code: String = "",
    val buyPrice: String = "",
    val retailPrice: String = "",
    val wholesale: String = "",
    val packSize: String = "1",
    val note: String = "",
    val barcodes: String = "",
    val brandId: String = "",
    val categoryId: String = "",
)

/** خطاها را به جملهٔ فارسی تبدیل می‌کند. */
internal fun messageFor(error: Throwable): String = when {
    error.message?.contains("DuplicateProductCode") == true -> Fa.errors.duplicateCode
    error.message?.contains("ProductCodeExhausted") == true -> Fa.errors.codeExhausted
    // مثل نسخهٔ وب: فقط «موجودی کافی نیست» نه؛ می‌گوید همین حالا چند عدد هست.
    error.message?.contains("InsufficientStock") == true -> {
        val available = (error as? InsufficientStockException)?.available
        val hint = available?.let {
            Fa.movements.insufficientHint.replace("{available}", formatNumber(it))
        }
        if (hint == null) Fa.movements.insufficient else "${Fa.movements.insufficient} $hint"
    }
    error.message?.contains("MovementQtyMustBeNonZero") == true -> Fa.movements.enterQty
    error.message?.contains("AlreadyUndone") == true -> Fa.errors.alreadyUndone
    error.message?.contains("TransferSameLocation") == true -> Fa.movements.transferSame
    error.message?.contains("StockTakeEmpty") == true -> Fa.stocktake.nothingCounted
    error.message?.contains("LocationHasStock") == true -> {
        val qty = (error as? LocationHasStockException)?.qty ?: 0L
        Fa.more.locationHasStock.replace("{qty}", formatNumber(qty))
    }
    else -> error.message ?: Fa.errors.failed
}

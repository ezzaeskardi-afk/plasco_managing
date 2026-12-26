package ir.plasco.managing.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.plasco.managing.data.LocationMemory
import ir.plasco.managing.data.MovementInput
import ir.plasco.managing.domain.OpeningPlace
import ir.plasco.managing.domain.bumpMovementEntry
import ir.plasco.managing.domain.entryUsesCartons
import ir.plasco.managing.domain.findProductByBarcode
import ir.plasco.managing.domain.displayProductName
import ir.plasco.managing.domain.formatNumber
import ir.plasco.managing.domain.movementEntryPieces
import ir.plasco.managing.domain.openingPlaceOf
import ir.plasco.managing.domain.parseIntegerInput
import ir.plasco.managing.domain.parseQtyInput
import ir.plasco.managing.model.MovementType
import ir.plasco.managing.model.Product
import ir.plasco.managing.ui.BindScreenGuard
import ir.plasco.managing.ui.Fa
import ir.plasco.managing.ui.LocalAppContainer
import ir.plasco.managing.ui.LocalScreenGuard
import ir.plasco.managing.ui.LocalShowMessage
import ir.plasco.managing.ui.components.ChipRow
import ir.plasco.managing.ui.components.NumberField
import ir.plasco.managing.ui.components.Panel
import ir.plasco.managing.ui.components.ProductRow
import ir.plasco.managing.ui.components.ScreenHeader
import ir.plasco.managing.ui.components.SectionTitle
import ir.plasco.managing.ui.components.TextField
import ir.plasco.managing.ui.scan.BarcodeScannerDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** کارهایی که کاربر از این صفحه می‌خواهد؛ انتقال دو ساق دارد. */
private enum class Action(val label: String, val type: MovementType?, val outgoing: Boolean) {
    Receive(Fa.movements.receive, MovementType.Receive, false),
    Sale(Fa.movements.sale, MovementType.Sale, true),
    Adjust(Fa.movements.adjust, MovementType.Adjust, false),
    Damage(Fa.movements.damage, MovementType.Damage, true),
    ReturnIn(Fa.movements.returnIn, MovementType.ReturnIn, false),
    ReturnOut(Fa.movements.returnOut, MovementType.ReturnOut, true),
    Transfer(Fa.movements.transfer, null, false),
}

private const val PICKER_LIMIT = 20

/** «تعداد در کارتن» پیش‌فرضِ خود کالا؛ فقط وقتی بسته‌بندی کارتنی دارد. */
private fun packSizeText(product: Product?): String =
    (product?.packSize ?: 0).let { if (it > 1) it.toString() else "" }

@Composable
fun MovementScreen(initialProductId: String, initialType: String, onDone: () -> Unit) {
    val container = LocalAppContainer.current
    val showMessage = LocalShowMessage.current
    val context = LocalContext.current
    val leaveGuard = LocalScreenGuard.current
    val products by container.hub.products.collectAsStateWithLifecycle()
    val levels by container.hub.levels.collectAsStateWithLifecycle()
    val totals by container.hub.totals.collectAsStateWithLifecycle()
    val locations by container.hub.locations.collectAsStateWithLifecycle()
    val brands by container.hub.brands.collectAsStateWithLifecycle()
    val index by container.hub.searchIndex.collectAsStateWithLifecycle()

    val initialAction = remember(initialType) {
        // «انتقال» تایپ تک‌حرکتی ندارد (دو ساق transfer_out/transfer_in دارد)؛
        // برای همین جداگانه تطبیق داده می‌شود.
        if (initialType == "transfer") {
            Action.Transfer
        } else {
            Action.entries.firstOrNull { it.type?.wire == initialType } ?: Action.Receive
        }
    }
    val initialProduct = products.firstOrNull { it.id == initialProductId }
    val initialAutoPerCarton = packSizeText(initialProduct)
    // پیش‌نویس فرم در برابر kill شدن پردازه هم می‌ماند (همان قرارداد fallback نسخهٔ وب
    // در SessionStorage، ولی اینجا با rememberSaveable). مقصد/مکانِ خودکار در
    // پایهٔ همان لحظه ثبت می‌شود تا انتخابِ پیش‌فرض «تغییر کاربر» حساب نشود.
    var action by rememberSaveable { mutableStateOf(initialAction) }
    var productId by rememberSaveable { mutableStateOf(initialProductId) }
    var locationId by rememberSaveable { mutableStateOf("") }
    var baseLocationId by rememberSaveable { mutableStateOf("") }
    var toLocationId by rememberSaveable { mutableStateOf("") }
    var baseToLocationId by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var cartons by rememberSaveable { mutableStateOf("") }
    // فرم تازه با «تعداد در کارتن» همان کالا شروع می‌شود تا مقدار خالی/تغییرکرده
    // فرم را بی‌دلیل «کثیف» نکند؛ پیش‌نویسِ ذخیره‌شده مقدار خودش را برمی‌گرداند.
    var perCarton by rememberSaveable { mutableStateOf(initialAutoPerCarton) }
    // کلید «کارتن هم در مغازه داریم» — همان رفتار فرم کالا برای ورود مقدار در مغازه.
    var shopHasCartons by rememberSaveable { mutableStateOf(false) }
    var pieces by rememberSaveable { mutableStateOf("") }
    var targetQty by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var completed by remember { mutableStateOf(false) }
    var scanOpen by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }

    val selected = products.firstOrNull { it.id == productId }
    val brandNames = remember(brands) { brands.associate { it.id to it.name } }
    // انتخاب‌گر: ۱۰۰ms پس از آخرین کلید، روی ترد پس‌زمینه و فقط ۲۰ نتیجه.
    var settledQuery by remember { mutableStateOf(query) }
    LaunchedEffect(query) {
        if (query == settledQuery) return@LaunchedEffect
        delay(100)
        settledQuery = query
    }
    var results by remember { mutableStateOf(emptyList<Product>()) }
    LaunchedEffect(index, settledQuery) {
        results = withContext(Dispatchers.Default) {
            if (settledQuery.isBlank()) {
                emptyList()
            } else {
                index.search(settledQuery, PICKER_LIMIT).map { it.product }
            }
        }
    }
    val qtyAtLocation = remember(levels, productId, locationId) {
        levels.firstOrNull { it.productId == productId && it.locationId == locationId }?.qty ?: 0
    }
    val cartonsEntered = parseIntegerInput(cartons) ?: 0
    val perCartonEntered = parseIntegerInput(perCarton) ?: 0
    val piecesEntered = parseIntegerInput(pieces) ?: 0
    // ورودی مقدار تابع مکان مبدأ است (برای انتقال، مقداری که از مبدأ می‌رود)؛
    // همان قاعدهٔ فرم کالا: مغازه «قفسه» و فقط با کلید کارتن، کارتن هم اضافه
    // می‌شود؛ انبار فقط کارتن × تعداد در کارتن؛ بقیهٔ مکان‌ها فقط عدد.
    val selectedLocation = locations.firstOrNull { it.id == locationId }
    val place = selectedLocation?.let { openingPlaceOf(it.id, it.name) } ?: OpeningPlace.Other
    val cartonsActive = entryUsesCartons(place, shopHasCartons)
    val piecesActive = place != OpeningPlace.Warehouse
    val qty = movementEntryPieces(place, shopHasCartons, cartonsEntered, piecesEntered, perCartonEntered)
    val perCartonMissing = cartonsActive &&
        (place == OpeningPlace.Warehouse || cartonsEntered > 0) &&
        perCartonEntered < 2
    val autoPerCarton = packSizeText(selected)
    val otherQtyLabel = selectedLocation
        ?.let { Fa.movements.atLocation.replace("{location}", it.name) }
        ?: Fa.movements.pieces
    // در انبار تا «تعداد در کارتن» معتبر نباشد استپرها کاری برای انجام ندارند.
    val steppersEnabled = !busy && (place != OpeningPlace.Warehouse || perCartonEntered >= 2)

    // استپرهای ±۱/±۱۰: در مغازه/سایر جاها عدد کل را عوض می‌کنند و اگر کارتن
    // فعال و «تعداد در کارتن» معتبر باشد به کارتن + عدد باز می‌شکنند؛ در انبار
    // که فقط کارتن دارد خود کارتن جلو/عقب می‌رود (منطق مشترک در domain/Units.kt).
    fun bump(delta: Int) {
        if (busy) return
        val next = bumpMovementEntry(place, shopHasCartons, cartonsEntered, piecesEntered, perCartonEntered, delta)
        if (place == OpeningPlace.Warehouse) {
            cartons = if (next.packs == 0) "" else next.packs.toString()
            return
        }
        // کارتنِ مخفیِ مغازه (کلید خاموش) دست‌نخورده می‌ماند.
        if (cartonsActive) cartons = if (next.packs == 0) "" else next.packs.toString()
        pieces = if (next.pieces == 0) "" else next.pieces.toString()
    }

    // «تعداد در کارتن» از خود کالا می‌آید؛ با عوض شدن کالا عددهای فرم صفر می‌شوند
    // تا تعداد یک کالا روی کالای بعدی ننشیند (به‌جای چسبیدن به کالای قبلی).
    // اولین ترکیب (و بازیابی پیش‌نویس بعد از kill) نباید مقادیر ذخیره‌شده را پاک کند.
    var lastProductKey by rememberSaveable { mutableStateOf<String?>(selected?.id) }
    LaunchedEffect(selected?.id) {
        val key = selected?.id
        if (lastProductKey == key) return@LaunchedEffect
        lastProductKey = key
        cartons = ""
        pieces = ""
        targetQty = ""
        val size = selected?.packSize ?: 0
        perCarton = if (size > 1) size.toString() else ""
    }

    // مکان آخر مثل نسخهٔ وب یاد می‌ماند؛ اگر آن مکان حذف شده باشد، اولین مکان
    // زنده جایگزین می‌شود. انتخاب کاربر هم روی هر به‌روزرسانی live از دست نمی‌رود.
    LaunchedEffect(locations) {
        if (locations.none { it.id == locationId }) {
            val remembered = LocationMemory.read(context)
            val next = locations.firstOrNull { it.id == remembered }?.id
                ?: locations.firstOrNull()?.id.orEmpty()
            locationId = next
            baseLocationId = next
        }
    }
    // مقصد انتقال باید همیشه متمایز و زنده باشد؛ با عوض شدن مبدأ ریست می‌شود.
    LaunchedEffect(locationId, locations) {
        if (toLocationId == locationId || locations.none { it.id == toLocationId }) {
            val next = locations.firstOrNull { it.id != locationId }?.id.orEmpty()
            toLocationId = next
            baseToLocationId = next
        }
    }

    // فیلدهای پنهان (کارتن وقتی کلید مغازه خاموش است یا «عدد» در انبار) فرم را
    // بی‌دلیل کثیف نمی‌کنند؛ فقط ورودیِ فعالِ همین مکان/حالت حساب است.
    val qtyDirty = if (action == Action.Adjust) {
        targetQty.isNotBlank()
    } else {
        (cartonsActive && cartons.isNotBlank()) ||
            (piecesActive && pieces.isNotBlank()) ||
            (cartonsActive && perCarton != autoPerCarton)
    }
    val dirty = !completed && (
        action != initialAction ||
            productId != initialProductId ||
            locationId != baseLocationId ||
            // مقصد فقط در «انتقال» معنی دارد؛ تغییرش زیر حالت دیگر نباید فرم را
            // برای همیشه کثیف نگه دارد.
            (action == Action.Transfer && toLocationId != baseToLocationId) ||
            qtyDirty ||
            note.isNotBlank() ||
            query.isNotBlank()
        )

    // «دور بریز» یعنی برگرداندن فرم به حالت تمیز، تا guard هم واقعاً باز شود.
    fun discardDraft() {
        productId = initialProductId
        action = initialAction
        locationId = baseLocationId
        toLocationId = baseToLocationId
        query = ""
        settledQuery = ""
        cartons = ""
        pieces = ""
        perCarton = initialAutoPerCarton
        shopHasCartons = false
        targetQty = ""
        note = ""
    }

    fun requestLeave() {
        if (busy) return
        if (dirty) confirmDiscard = true else onDone()
    }

    fun submit() {
        if (busy) return
        val product = selected
        if (product == null) {
            showMessage(Fa.movements.pickProduct)
            return
        }
        if (locations.none { it.id == locationId }) {
            showMessage(Fa.movements.pickLocation)
            return
        }
        // «اصلاح» تعدادِ «درست» می‌گیرد نه تعداد حرکت: تفاوتش با موجودی همین
        // مکان همین‌جا حساب می‌شود (همان «تعداد درست» نسخهٔ وب).
        if (action == Action.Adjust) {
            val target = parseQtyInput(targetQty)
            if (target == null) {
                showMessage(Fa.movements.enterQty)
                return
            }
            val delta = target - qtyAtLocation
            if (delta == 0) {
                showMessage(Fa.movements.zeroQty)
                return
            }
            busy = true
            // scope برنامه، نه scope صفحه: ترک/چرخش صفحه نباید ثبت را وسط کار لغو کند.
            container.appScope.launch {
                try {
                    container.stock.apply(
                        MovementInput(
                            productId = product.id,
                            locationId = locationId,
                            type = MovementType.Adjust,
                            qty = delta,
                            note = note.ifBlank { null },
                        ),
                    )
                    showMessage(Fa.movements.saved)
                    LocationMemory.write(context, locationId)
                    // در انیمیشن خروج هم دیگر کثیف/مشغول نیست.
                    completed = true
                    onDone()
                } catch (error: Throwable) {
                    showMessage(messageFor(error))
                } finally {
                    busy = false
                }
            }
            return
        }
        // کارتنِ واردشده بدون «تعداد در کارتن» معتبر نباید بی‌صدا نادیده گرفته
        // شود (در مغازه فقط بخشی از جمع کم می‌شد و در انبار جمع صفر می‌ماند).
        if (cartonsActive && cartonsEntered > 0 && perCartonEntered < 2) {
            showMessage(Fa.movements.perCartonNeeded)
            return
        }
        if (qty == 0) {
            showMessage(Fa.movements.enterQty)
            return
        }
        // انتقال بدون مقصد (یا با مقصدِ خودِ مبدأ) نباید حرکت بسازد.
        if (action == Action.Transfer && (
                toLocationId.isBlank() ||
                    locationId == toLocationId ||
                    locations.none { it.id == toLocationId }
                )
        ) {
            showMessage(Fa.movements.transferSame)
            return
        }
        busy = true
        container.appScope.launch {
            try {
                if (action == Action.Transfer) {
                    container.stock.transfer(product.id, locationId, toLocationId, qty, note.ifBlank { null })
                } else {
                    val signed = if (action.outgoing) -qty else qty
                    container.stock.apply(
                        MovementInput(
                            productId = product.id,
                            locationId = locationId,
                            type = action.type ?: MovementType.Adjust,
                            qty = signed,
                            note = note.ifBlank { null },
                        ),
                    )
                }
                // «تعداد در کارتن» تایپ‌شده روی سر خود کالا می‌نشیند تا دفعهٔ بعد
                // پیش‌پر باشد؛ فقط تنظیمات کالاست، نه بخشی از خود حرکت — و فقط
                // وقتی این فیلد برای مکان فعلی واقعاً فعال بوده تا مقدار مخفی
                // (مثلاً مغازه با کلید خاموش) بی‌دلیل packSize را عوض نکند.
                val perCartonSize = parseIntegerInput(perCarton) ?: 0
                if (cartonsActive && perCartonSize >= 2 && perCartonSize != product.packSize) {
                    runCatching {
                        container.products.update(
                            product.copy(
                                packSize = perCartonSize,
                                packLabel = if (product.packLabel == "عدد") "کارتن" else product.packLabel,
                            ),
                        )
                    }
                }
                showMessage(Fa.movements.saved)
                LocationMemory.write(context, locationId)
                completed = true
                onDone()
            } catch (error: Throwable) {
                showMessage(messageFor(error))
            } finally {
                busy = false
            }
        }
    }

    // خروج با فلش/بک سیستم هم از همین قرارداد رد می‌شود؛ تا وقتی مشغول است
    // مصرف می‌شود و با تغییر ذخیره‌نشده پرسش «دور بریزم؟» می‌آید.
    BackHandler(enabled = busy || dirty) {
        if (!busy && dirty) confirmDiscard = true
    }
    BindScreenGuard(
        guard = leaveGuard,
        dirty = dirty,
        busy = busy,
        dirtyTitle = Fa.products.discardTitle,
        dirtyBody = Fa.products.discardBody,
        discardLabel = Fa.products.discardLeave,
        keepLabel = Fa.products.keepEditing,
        onDiscard = { discardDraft() },
    )

    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item {
            ScreenHeader(
                title = Fa.movements.newMovement,
                subtitle = action.label,
                onBack = { requestLeave() },
                action = {
                    OutlinedButton(onClick = { if (!busy) scanOpen = true }, enabled = !busy) {
                        Text(Fa.scan.button)
                    }
                },
            )
        }

        item {
            ChipRow(
                options = Action.entries.map { it.name to it.label },
                selected = action.name,
                onSelect = { name -> if (!busy) action = Action.valueOf(name) },
                modifier = Modifier.padding(horizontal = 12.dp),
                enabled = !busy,
            )
        }

        if (selected == null) {
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { if (!busy) query = it },
                    label = { Text(Fa.movements.pickProduct) },
                    enabled = !busy,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                )
            }
            items(results, key = { it.id }) { product ->
                ProductRow(
                    product = product,
                    total = totals[product.id] ?: 0,
                    brandName = brandNames[product.brandId],
                    onClick = { if (!busy) productId = product.id },
                )
            }
        } else {
            item {
                Panel(modifier = Modifier.padding(horizontal = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(displayProductName(selected.name), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "${selected.code} · ${Fa.movements.pieces}: ${formatNumber(totals[selected.id] ?: 0)}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(
                            enabled = !busy,
                            onClick = {
                                if (busy) return@OutlinedButton
                                productId = ""
                                query = ""
                                settledQuery = ""
                            },
                        ) { Text(Fa.movements.changeProduct) }
                    }
                }
            }
        }

        item {
            SectionTitle(
                // انتقال دو سر دارد: «از مکان» و «به مکان» — مثل نسخهٔ وب.
                if (action == Action.Transfer) Fa.movements.fromLocation else Fa.movements.location,
                Modifier.padding(horizontal = 12.dp),
            )
        }
        item {
            ChipRow(
                options = locations.map { it.id to it.name },
                selected = locationId,
                onSelect = { if (!busy) locationId = it },
                modifier = Modifier.padding(horizontal = 12.dp),
                enabled = !busy,
            )
        }
        // مثل نسخهٔ وب، برای انتقال موجودی مبدأ نشان داده نمی‌شود.
        if (selected != null && action != Action.Transfer) {
            item {
                Text(
                    "${Fa.movements.currentQty} ${formatNumber(qtyAtLocation)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        }

        if (action == Action.Transfer) {
            item { SectionTitle(Fa.movements.toLocation, Modifier.padding(horizontal = 12.dp)) }
            item {
                ChipRow(
                    options = locations.filter { it.id != locationId }.map { it.id to it.name },
                    selected = toLocationId,
                    onSelect = { if (!busy) toLocationId = it },
                    modifier = Modifier.padding(horizontal = 12.dp),
                    enabled = !busy,
                )
            }
        }

        item {
            Panel(modifier = Modifier.padding(12.dp)) {
                if (action == Action.Adjust) {
                    // «اصلاح» تعداد حرکت نمی‌گیرد؛ تعداد «درست» را می‌گیرد و
                    // تفاوتش را خودش حساب می‌کند — عیناً مثل نسخهٔ وب.
                    NumberField(
                        Fa.movements.adjustTarget,
                        targetQty,
                        { if (!busy) targetQty = it },
                        supporting = Fa.movements.adjustHelp,
                        enabled = !busy,
                    )
                } else {
                    // چیدمان و برچسب‌ها مثل بخش «موجودی» فرم کالاست، فقط بدون
                    // واژهٔ «موجودی» چون اینجا مقدار خودِ حرکت را می‌پرسیم.
                    when (place) {
                        OpeningPlace.Shop -> {
                            NumberField(
                                Fa.movements.shopShelf,
                                pieces,
                                { if (!busy) pieces = it },
                                enabled = !busy,
                            )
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
                                Switch(
                                    checked = shopHasCartons,
                                    onCheckedChange = { if (!busy) shopHasCartons = it },
                                    enabled = !busy,
                                )
                            }
                            if (shopHasCartons) {
                                Spacer(Modifier.height(8.dp))
                                NumberField(
                                    Fa.movements.perCarton,
                                    perCarton,
                                    { if (!busy) perCarton = it },
                                    supporting = if (perCartonMissing) Fa.movements.perCartonNeeded else null,
                                    enabled = !busy,
                                )
                                Spacer(Modifier.height(8.dp))
                                NumberField(
                                    Fa.movements.cartons,
                                    cartons,
                                    { if (!busy) cartons = it },
                                    enabled = !busy,
                                )
                            }
                        }
                        OpeningPlace.Warehouse -> {
                            NumberField(
                                Fa.movements.perCarton,
                                perCarton,
                                { if (!busy) perCarton = it },
                                supporting = if (perCartonMissing) Fa.movements.perCartonNeeded else null,
                                enabled = !busy,
                            )
                            Spacer(Modifier.height(8.dp))
                            NumberField(
                                Fa.movements.warehouseCartons,
                                cartons,
                                { if (!busy) cartons = it },
                                enabled = !busy,
                            )
                        }
                        OpeningPlace.Other -> {
                            NumberField(
                                otherQtyLabel,
                                pieces,
                                { if (!busy) pieces = it },
                                enabled = !busy,
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "${Fa.movements.liveTotal}: ${formatNumber(qty)}",
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Row {
                            OutlinedButton(onClick = { bump(-10) }, enabled = steppersEnabled) {
                                Text(Fa.movements.stepMinusTen)
                            }
                            Spacer(Modifier.width(4.dp))
                            OutlinedButton(onClick = { bump(-1) }, enabled = steppersEnabled) {
                                Text(Fa.common.minusOne)
                            }
                            Spacer(Modifier.width(4.dp))
                            OutlinedButton(onClick = { bump(1) }, enabled = steppersEnabled) {
                                Text(Fa.common.plusOne)
                            }
                            Spacer(Modifier.width(4.dp))
                            OutlinedButton(onClick = { bump(10) }, enabled = steppersEnabled) {
                                Text(Fa.movements.stepPlusTen)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                TextField(Fa.movements.note, note, { if (!busy) note = it }, enabled = !busy)
            }
        }

        item {
            Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Button(onClick = { submit() }, enabled = !busy) {
                    Text(action.label)
                }
            }
        }
    }

    if (scanOpen) {
        BarcodeScannerDialog(
            onResult = { code ->
                scanOpen = false
                if (busy) return@BarcodeScannerDialog
                val found = findProductByBarcode(products, code)
                if (found == null) {
                    showMessage(Fa.scan.notFound + " " + code)
                } else {
                    productId = found.id
                    query = ""
                    settledQuery = ""
                    showMessage(displayProductName(found.name))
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
                        discardDraft()
                        onDone()
                    },
                ) { Text(Fa.products.discardLeave) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text(Fa.products.keepEditing) }
            },
        )
    }
}

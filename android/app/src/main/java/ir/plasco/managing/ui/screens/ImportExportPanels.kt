package ir.plasco.managing.ui.screens

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.plasco.managing.data.AppContainer
import ir.plasco.managing.data.CommitResult
import ir.plasco.managing.data.ExportKind
import ir.plasco.managing.data.FileUnreadableException
import ir.plasco.managing.data.ImportContext
import ir.plasco.managing.data.ImportFields
import ir.plasco.managing.data.ImportMode
import ir.plasco.managing.data.ImportSession
import ir.plasco.managing.data.ImportStep
import ir.plasco.managing.data.ImportUndoBlockedException
import ir.plasco.managing.data.ImportUndoBlockedRow
import ir.plasco.managing.data.ImportUndoPlannedRow
import ir.plasco.managing.data.ImportUndoPreview
import ir.plasco.managing.data.ImportUndoReason
import ir.plasco.managing.data.PreparedRow
import ir.plasco.managing.data.RowAction
import ir.plasco.managing.data.guessImportMap
import ir.plasco.managing.data.importSignature
import ir.plasco.managing.data.prepareImportRows
import ir.plasco.managing.data.reconcileColumnMap
import ir.plasco.managing.data.readTableFile
import ir.plasco.managing.domain.formatJalali
import ir.plasco.managing.domain.formatNumber
import ir.plasco.managing.model.ImportBatch
import ir.plasco.managing.model.ImportEntryKind
import ir.plasco.managing.ui.Fa
import ir.plasco.managing.ui.LocalShowMessage
import ir.plasco.managing.ui.components.Glyphs
import ir.plasco.managing.ui.components.Panel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// --------------------------------------------------------------------------- متن‌های واگرد

internal fun importBlockedRowLabel(row: ImportUndoBlockedRow): String {
    val name = row.name ?: Fa.common.unknown
    return when (row.reason) {
        ImportUndoReason.STOCK_USED -> Fa.importexport.undoRowStock
            .replace("{name}", name)
            .replace("{location}", row.locationName ?: Fa.common.location)
            .replace("{qty}", formatNumber(row.qty))
        ImportUndoReason.HOLDS_STOCK -> if (row.qty > 0) {
            Fa.importexport.undoRowHeld.replace("{name}", name).replace("{qty}", formatNumber(row.qty))
        } else {
            Fa.importexport.undoRowHeldMovement.replace("{name}", name)
        }
        ImportUndoReason.CODE_TAKEN -> Fa.importexport.undoRowCodeTaken.replace("{name}", name)
        else -> Fa.importexport.undoRowInUse.replace("{name}", name)
    }
}

internal fun importBlockedList(rows: List<ImportUndoBlockedRow>): String {
    val labels = rows.take(4).map(::importBlockedRowLabel).toMutableList()
    val rest = rows.size - labels.size
    if (rest > 0) labels += Fa.importexport.undoRowMore.replace("{count}", formatNumber(rest))
    return labels.joinToString("، ")
}

private fun importKindLabel(kind: ImportEntryKind): String = when (kind) {
    ImportEntryKind.ProductCreated -> Fa.importexport.undoKindCreated
    ImportEntryKind.ProductUpdated -> Fa.importexport.undoKindUpdated
    ImportEntryKind.BrandCreated -> Fa.importexport.undoKindBrand
    ImportEntryKind.Movement -> Fa.importexport.undoKindMovement
}

internal fun importPlannedText(row: ImportUndoPlannedRow): String {
    val name = row.name ?: Fa.common.unknown
    if (row.kind == ImportEntryKind.Movement) {
        return Fa.importexport.undoPlannedMovement
            .replace("{name}", name)
            .replace("{location}", row.locationName ?: Fa.common.location)
            .replace("{qty}", formatNumber(kotlin.math.abs(row.qty)))
    }
    return Fa.importexport.undoPlannedRow.replace("{name}", name).replace("{kind}", importKindLabel(row.kind))
}

internal fun importPlannedList(rows: List<ImportUndoPlannedRow>): String {
    val labels = rows.take(5).map(::importPlannedText).toMutableList()
    val rest = rows.size - labels.size
    if (rest > 0) labels += Fa.importexport.undoRowMore.replace("{count}", formatNumber(rest))
    return labels.joinToString("، ")
}

internal fun importUndoDetail(preview: ImportUndoPreview): String =
    Fa.importexport.undoConfirmDetail
        .replace("{created}", formatNumber(preview.created))
        .replace("{updated}", formatNumber(preview.updated))
        .replace("{movements}", formatNumber(preview.movements))

/** متن دیالوگ تأیید واگرد: کامل یا قسمتی (با نام ردیف‌هایی که می‌مانند و چرا). */
internal fun importUndoDialogBody(preview: ImportUndoPreview): String =
    if (preview.blockedRows.isNotEmpty()) {
        listOf(
            Fa.importexport.undoPartial,
            Fa.importexport.undoPlanned
                .replace("{count}", formatNumber(preview.undoableRows))
                .replace("{rows}", importPlannedList(preview.plannedRows)),
            Fa.importexport.undoPartialWhy.replace("{names}", importBlockedList(preview.blockedRows)),
            Fa.importexport.undoPartialAsk,
        ).joinToString("\n\n")
    } else {
        Fa.importexport.undoConfirm + "\n\n" + importUndoDetail(preview)
    }

/** «plasco-products-2026-10-14.xlsx» با تاریخ UTC، مثل `toISOString().slice(0, 10)` وب. */
internal fun utcStamp(): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.format(Date())

// --------------------------------------------------------------------------- واردکردن فایل

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportPanel(container: AppContainer, busy: Boolean, setBusy: (Boolean) -> Unit) {
    val context = LocalContext.current
    val showMessage = LocalShowMessage.current
    val ops by container.dataOps.state.collectAsStateWithLifecycle()
    val session = ops.importSession

    fun updateSession(transform: (ImportSession) -> ImportSession) {
        container.dataOps.update { state ->
            val current = state.importSession ?: return@update state
            state.copy(importSession = transform(current))
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (container.dataOps.state.value.busy) return@rememberLauncherForActivityResult
        setBusy(true)
        container.appScope.launch {
            var temp: File? = null
            try {
                val copied = withContext(Dispatchers.IO) {
                    File.createTempFile("plasco-import-", ".tmp", context.cacheDir)
                }
                temp = copied
                container.dataOps.activeTempPaths.add(copied.absolutePath)
                val displayName = withContext(Dispatchers.IO) {
                    val queried = runCatching {
                        context.contentResolver.query(
                            uri,
                            arrayOf(OpenableColumns.DISPLAY_NAME),
                            null,
                            null,
                            null,
                        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                    }.getOrNull()
                    queried?.takeIf { it.isNotBlank() } ?: "import.xlsx"
                }
                withContext(Dispatchers.IO) {
                    val declared = runCatching {
                        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
                        }
                    }.getOrNull()
                    if (declared != null && declared > MAX_IMPORT_FILE_BYTES) throw FileUnreadableException()
                    val input = context.contentResolver.openInputStream(uri) ?: throw FileUnreadableException()
                    input.use { source ->
                        copied.outputStream().use { sink ->
                            val buffer = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                val read = source.read(buffer)
                                if (read < 0) break
                                total += read
                                if (total > MAX_IMPORT_FILE_BYTES) throw FileUnreadableException()
                                sink.write(buffer, 0, read)
                            }
                        }
                    }
                }
                val parsed = withContext(Dispatchers.IO) { readTableFile(copied, displayName) }
                val locations = container.hub.locations.value
                val ctx = ImportContext(
                    products = container.hub.products.value,
                    brands = container.hub.brands.value,
                    locations = locations,
                    defaultLocationId = locations.firstOrNull()?.id,
                )
                val saved = withContext(Dispatchers.IO) { container.importMappings.findSaved(parsed.headers) }
                val nextMap = if (saved != null) {
                    reconcileColumnMap(saved.map, parsed.headers)
                } else {
                    guessImportMap(parsed.headers)
                }
                val nextMode = ImportMode.fromWire(saved?.mode)
                val prepared = withContext(Dispatchers.Default) { prepareImportRows(parsed.rows, nextMap, ctx, nextMode) }
                container.dataOps.update { state ->
                    state.copy(
                        importSession = ImportSession(
                            fileName = displayName,
                            headers = parsed.headers,
                            rows = parsed.rows,
                            map = nextMap,
                            mode = nextMode,
                            context = ctx,
                            defaultLocationId = ctx.defaultLocationId,
                            restored = saved,
                            prepared = prepared,
                            step = ImportStep.Map,
                        ),
                    )
                }
            } catch (error: Throwable) {
                showMessage(importErrorText(error, Fa.importexport.badFile))
            } finally {
                temp?.let { file ->
                    withContext(Dispatchers.IO) { runCatching { file.delete() } }
                    container.dataOps.activeTempPaths.remove(file.absolutePath)
                }
                setBusy(false)
            }
        }
    }

    if (session == null) {
        Panel(modifier = Modifier.padding(horizontal = 12.dp)) {
            PanelTitle(Glyphs.FileSpreadsheet, Fa.importexport.importTitle)
            Spacer(Modifier.height(6.dp))
            Text(
                Fa.importexport.pickHint,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Button(
                enabled = !busy,
                onClick = { picker.launch(arrayOf("*/*")) },
            ) {
                Icon(Glyphs.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(Fa.importexport.pickFile)
            }
        }
        return
    }

    when (session.step) {
        ImportStep.Map -> MapStep(
            container = container,
            session = session,
            busy = busy,
            setBusy = setBusy,
            updateSession = ::updateSession,
        )

        ImportStep.Review -> ReviewStep(
            container = container,
            session = session,
            busy = busy,
            setBusy = setBusy,
            updateSession = ::updateSession,
        )

        ImportStep.Done -> DoneStep(
            session = session,
            busy = busy,
            onUndo = { batchId -> requestImportUndo(container, batchId, setBusy, showMessage) },
            onClose = { container.dataOps.update { it.copy(importSession = null) } },
        )
    }
}

private const val MAX_IMPORT_FILE_BYTES = 64L * 1024 * 1024

@Composable
private fun PanelTitle(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MapStep(
    container: AppContainer,
    session: ImportSession,
    busy: Boolean,
    setBusy: (Boolean) -> Unit,
    updateSession: ((ImportSession) -> ImportSession) -> Unit,
) {
    val showMessage = LocalShowMessage.current
    var openField by rememberSaveable { mutableStateOf<String?>(null) }
    var locationMenuOpen by rememberSaveable { mutableStateOf(false) }

    val pricesMapped = session.map[ImportFields.BUY] != null ||
        session.map[ImportFields.RETAIL] != null ||
        session.map[ImportFields.WHOLESALE] != null
    val identityMapped = session.map[ImportFields.NAME] != null ||
        session.map[ImportFields.CODE] != null ||
        session.map[ImportFields.BARCODE] != null
    val canDryRun = if (session.mode == ImportMode.Prices) pricesMapped && identityMapped else session.map[ImportFields.NAME] != null

    Panel(modifier = Modifier.padding(horizontal = 12.dp)) {
        PanelTitle(Glyphs.FileSpreadsheet, session.fileName)
        Text(
            "${formatNumber(session.rows.size)} ${Fa.importexport.rowsUnit} · ${formatNumber(session.headers.size)} ${Fa.importexport.columnsUnit}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))

        ImportFields.ALL.forEach { field ->
            val selected = session.map[field]
            ExposedDropdownMenuBox(
                expanded = openField == field,
                onExpandedChange = { if (!busy) openField = if (it) field else null },
            ) {
                OutlinedTextField(
                    value = selected ?: "—",
                    onValueChange = {},
                    readOnly = true,
                    singleLine = true,
                    label = { Text(ImportFields.SHORT_LABELS[field] ?: field) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = openField == field) },
                    enabled = !busy,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = !busy)
                        .fillMaxWidth(),
                )
                ExposedDropdownMenu(
                    expanded = openField == field,
                    onDismissRequest = { openField = null },
                ) {
                    DropdownMenuItem(
                        text = { Text("—") },
                        onClick = {
                            updateSession { it.copy(map = it.map - field) }
                            openField = null
                        },
                    )
                    session.headers.forEach { header ->
                        DropdownMenuItem(
                            text = { Text(header) },
                            onClick = {
                                updateSession { it.copy(map = it.map + (field to header)) }
                                openField = null
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }

        Spacer(Modifier.height(6.dp))
        Text(
            Fa.importexport.importMode,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(4.dp))
        FilterChip(
            selected = session.mode == ImportMode.Full,
            enabled = !busy,
            onClick = { updateSession { it.copy(mode = ImportMode.Full) } },
            label = { Text(Fa.importexport.modeFull) },
        )
        Spacer(Modifier.height(4.dp))
        FilterChip(
            selected = session.mode == ImportMode.Prices,
            enabled = !busy,
            onClick = { updateSession { it.copy(mode = ImportMode.Prices) } },
            label = { Text(Fa.importexport.modePrices) },
        )
        Spacer(Modifier.height(4.dp))
        Text(
            if (session.mode == ImportMode.Prices) Fa.importexport.modePricesHint else Fa.importexport.modeFullHint,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (session.mode == ImportMode.Prices && !pricesMapped) {
            Text(
                Fa.importexport.modePricesNeedColumn,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (session.mode == ImportMode.Prices && !identityMapped) {
            Text(
                Fa.importexport.modePricesNeedIdentity,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }

        Spacer(Modifier.height(10.dp))
        val selectedLocation = session.context.locations.firstOrNull { it.id == session.defaultLocationId }
        ExposedDropdownMenuBox(
            expanded = locationMenuOpen,
            onExpandedChange = { if (!busy) locationMenuOpen = it },
        ) {
            OutlinedTextField(
                value = selectedLocation?.name ?: "—",
                onValueChange = {},
                readOnly = true,
                singleLine = true,
                label = { Text(Fa.movements.location) },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = locationMenuOpen) },
                enabled = !busy,
                textStyle = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = !busy)
                    .fillMaxWidth(),
            )
            ExposedDropdownMenu(
                expanded = locationMenuOpen,
                onDismissRequest = { locationMenuOpen = false },
            ) {
                session.context.locations.forEach { location ->
                    DropdownMenuItem(
                        text = { Text(location.name) },
                        onClick = {
                            updateSession { it.copy(defaultLocationId = location.id) }
                            locationMenuOpen = false
                        },
                    )
                }
            }
        }
        if (session.mode == ImportMode.Full && session.map[ImportFields.QUANTITY] != null && session.defaultLocationId == null) {
            Text(
                Fa.importexport.needLocation,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }

        session.restored?.let { restored ->
            Spacer(Modifier.height(8.dp))
            Text(
                Fa.importexport.mappingRestored.replace("{label}", restored.label ?: Fa.importexport.fileNameUnnamed),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = canDryRun && !busy,
                onClick = {
                    // کالاها/برندها/مکان‌ها را همین حالا بخوان: ممکن است بین انتخاب فایل
                    // و این کلیک در تب دیگری چیزی عوض شده باشد. اجرای خشک روی چند هزار
                    // ردیف بیرون از نخ اصلی انجام می‌شود تا UI قفل نشود.
                    val locations = container.hub.locations.value
                    val defaultLocation = session.defaultLocationId
                        ?.takeIf { id -> locations.any { it.id == id } }
                        ?: locations.firstOrNull()?.id
                    val ctx = session.context.copy(
                        products = container.hub.products.value,
                        brands = container.hub.brands.value,
                        locations = locations,
                        defaultLocationId = defaultLocation,
                    )
                    setBusy(true)
                    container.appScope.launch {
                        try {
                            val prepared = withContext(Dispatchers.Default) {
                                prepareImportRows(session.rows, session.map, ctx, session.mode)
                            }
                            updateSession {
                                it.copy(
                                    prepared = prepared,
                                    step = ImportStep.Review,
                                    context = ctx,
                                    defaultLocationId = defaultLocation,
                                )
                            }
                            // نگاشت همین‌جا یاد گرفته می‌شود، نه سر ثبت: ممکن است مرحلهٔ اول فهرست قیمت
                            // به «نگاه اول» ختم شود. امضای خالی (فایل بی‌سرصفحه) ذخیره نمی‌شود.
                            if (importSignature(session.headers).isNotEmpty()) {
                                withContext(Dispatchers.IO) {
                                    container.importMappings.remember(session.headers, session.map, session.mode, session.fileName)
                                }
                            }
                        } catch (error: Throwable) {
                            showMessage(importErrorText(error, Fa.importexport.badFile))
                        } finally {
                            setBusy(false)
                        }
                    }
                },
            ) { Text(Fa.importexport.dryRun) }
            OutlinedButton(
                enabled = !busy,
                onClick = { container.dataOps.update { it.copy(importSession = null) } },
            ) { Text(Fa.common.cancel) }
        }
        if (busy) {
            Spacer(Modifier.height(8.dp))
            Text(
                Fa.backup.working,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ReviewStep(
    container: AppContainer,
    session: ImportSession,
    busy: Boolean,
    setBusy: (Boolean) -> Unit,
    updateSession: ((ImportSession) -> ImportSession) -> Unit,
) {
    val showMessage = LocalShowMessage.current
    val prepared = session.prepared
    // شمارش‌ها همان لحظه از روی ردیف‌های آماده حساب می‌شوند؛ نه با افکت و حالت
    // جدا که یک فریم اول صفر نشان می‌داد.
    val counts = remember(prepared) {
        intArrayOf(
            prepared.count { it.action == RowAction.New },
            prepared.count { it.action == RowAction.Update },
            prepared.count { it.action == RowAction.Missing },
            prepared.count { it.action == RowAction.Error },
        )
    }
    val newCount = counts[0]
    val updateCount = counts[1]
    val missingCount = counts[2]
    val errorCount = counts[3]

    Panel(modifier = Modifier.padding(horizontal = 12.dp)) {
        PanelTitle(Glyphs.FileSpreadsheet, session.fileName)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (session.mode == ImportMode.Prices) {
                ReviewStat(Fa.importexport.updatedRows, updateCount, MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                ReviewStat(Fa.importexport.missingRows, missingCount, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.weight(1f))
                ReviewStat(Fa.importexport.errorRows, errorCount, MaterialTheme.colorScheme.error, Modifier.weight(1f))
            } else {
                ReviewStat(Fa.importexport.newRows, newCount, MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                ReviewStat(Fa.importexport.updatedRows, updateCount, MaterialTheme.colorScheme.tertiary, Modifier.weight(1f))
                ReviewStat(Fa.importexport.errorRows, errorCount, MaterialTheme.colorScheme.error, Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(10.dp))

        // پیش‌نمایش مثل نسخهٔ وب داخل جعبهٔ محدود و اسکرول‌شونده است؛ وگرنه ۲۰۰ ردیف
        // دکمهٔ «ثبت» را چند ده صفحه پایین‌تر می‌برد و روی گوشی عملاً دست‌نیافتنی می‌شد.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 240.dp)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp),
        ) {
            prepared.take(200).forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ReviewRow(row)
            }
        }
        if (prepared.size > 200) {
            Spacer(Modifier.height(4.dp))
            Text(
                Fa.importexport.previewTruncated,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(8.dp))
        if (session.mode == ImportMode.Prices) {
            Text(
                Fa.importexport.modePricesHint,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    Fa.importexport.updateExistingStock,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = session.updateExistingStock,
                    enabled = !busy,
                    onCheckedChange = { value -> updateSession { it.copy(updateExistingStock = value) } },
                )
            }
        }

        if (busy) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { session.progress / 100f },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !busy && newCount + updateCount > 0,
                onClick = {
                    if (container.dataOps.state.value.busy) return@Button
                    setBusy(true)
                    container.appScope.launch {
                        try {
                            val outcome = container.importRepo.commit(
                                rows = prepared,
                                updateExistingStock = session.updateExistingStock,
                                fileName = session.fileName,
                                onProgress = { done, total ->
                                    val percent = ((done.toLong() * 100L) / maxOf(1, total)).toInt().coerceIn(0, 100)
                                    container.dataOps.update { state ->
                                        val current = state.importSession ?: return@update state
                                        state.copy(importSession = current.copy(progress = percent))
                                    }
                                },
                            )
                            container.dataOps.update { state ->
                                val current = state.importSession ?: return@update state
                                state.copy(
                                    importSession = current.copy(step = ImportStep.Done, result = outcome, progress = 100),
                                    historyVersion = state.historyVersion + 1,
                                )
                            }
                            showMessage(Fa.importexport.commitDone)
                        } catch (error: Throwable) {
                            showMessage(importErrorText(error, Fa.errors.failed))
                        } finally {
                            setBusy(false)
                        }
                    }
                },
            ) { Text(Fa.importexport.commit) }
            OutlinedButton(
                enabled = !busy,
                onClick = { updateSession { it.copy(step = ImportStep.Map) } },
            ) { Text(Fa.common.back) }
        }
    }
}

@Composable
private fun ReviewStat(label: String, value: Int, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            formatNumber(value),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = color,
        )
    }
}

@Composable
private fun ReviewRow(row: PreparedRow) {
    val label = when (row.action) {
        RowAction.Error, RowAction.Missing -> row.reason.orEmpty()
        RowAction.Update -> Fa.importexport.updatedRows
        RowAction.New -> Fa.importexport.newRows
    }
    val tone = when (row.action) {
        RowAction.Error -> MaterialTheme.colorScheme.error
        RowAction.Missing -> MaterialTheme.colorScheme.onSurfaceVariant
        RowAction.Update -> MaterialTheme.colorScheme.tertiary
        RowAction.New -> MaterialTheme.colorScheme.primary
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
    ) {
        Text(
            formatNumber(row.rowNumber),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(40.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                row.name ?: label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (row.quantitySkipped) {
                Text(
                    Fa.importexport.quantitySkipped,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = tone)
    }
}

@Composable
private fun DoneStep(
    session: ImportSession,
    busy: Boolean,
    onUndo: (String) -> Unit,
    onClose: () -> Unit,
) {
    val result: CommitResult = session.result ?: return
    Panel(modifier = Modifier.padding(horizontal = 12.dp)) {
        PanelTitle(Glyphs.FileSpreadsheet, Fa.importexport.commitDone)
        Spacer(Modifier.height(8.dp))
        ResultLine(Fa.importexport.newRows, result.created)
        ResultLine(Fa.importexport.updatedRows, result.updated)
        ResultLine(Fa.importexport.errorRows, result.failed)
        if (session.mode == ImportMode.Prices) {
            val missing = session.prepared.count { it.action == RowAction.Missing }
            ResultLine(Fa.importexport.missingRows, missing)
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            result.batchId?.let { batchId ->
                OutlinedButton(enabled = !busy, onClick = { onUndo(batchId) }) {
                    Icon(Glyphs.Undo, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(Fa.importexport.undoImport)
                }
            }
            OutlinedButton(enabled = !busy, onClick = onClose) { Text(Fa.common.ok) }
        }
    }
}

@Composable
private fun ResultLine(label: String, value: Int) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            formatNumber(value),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

// --------------------------------------------------------------------------- تاریخچه

@Composable
fun ImportHistoryPanel(
    container: AppContainer,
    busy: Boolean,
    requestUndo: (String) -> Unit,
) {
    val ops by container.dataOps.state.collectAsStateWithLifecycle()
    var batches by remember { mutableStateOf<List<ImportBatch>>(emptyList()) }
    var loadFailed by remember { mutableStateOf(false) }
    LaunchedEffect(ops.historyVersion) {
        val result = runCatching { container.importRepo.listBatches() }
        batches = result.getOrElse { emptyList() }
        loadFailed = result.isFailure
    }
    Panel(modifier = Modifier.padding(horizontal = 12.dp)) {
        PanelTitle(Glyphs.History, Fa.importexport.historyTitle)
        Spacer(Modifier.height(6.dp))
        if (loadFailed) {
            Text(
                Fa.errors.failed,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        } else if (batches.isEmpty()) {
            Text(
                Fa.importexport.historyEmpty,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            batches.forEachIndexed { index, batch ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(modifier = Modifier.padding(vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                batch.fileName ?: Fa.importexport.fileNameUnnamed,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                formatJalali(batch.createdAt) + " · " + Fa.importexport.historyLine
                                    .replace("{created}", formatNumber(batch.created))
                                    .replace("{updated}", formatNumber(batch.updated))
                                    .replace("{movements}", formatNumber(batch.movements)),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    if (batch.undoneAt != null) {
                        Text(
                            Fa.importexport.historyUndone,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        if (batch.partialUndoAt != null) {
                            Text(
                                Fa.importexport.historyPartial.replace("{count}", formatNumber(batch.partialRows ?: 0)),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Spacer(Modifier.height(4.dp))
                        }
                        OutlinedButton(
                            enabled = !busy,
                            onClick = { requestUndo(batch.id) },
                        ) {
                            Icon(Glyphs.Undo, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (batch.partialUndoAt != null) Fa.importexport.undoRemaining else Fa.importexport.undoImport,
                            )
                        }
                    }
                }
            }
        }
    }
}

// --------------------------------------------------------------------------- گرفتن فایل

@Composable
fun ExportPanel(
    container: AppContainer,
    busy: Boolean,
    setBusy: (Boolean) -> Unit,
    costVisible: Boolean,
) {
    val context = LocalContext.current
    val showMessage = LocalShowMessage.current

    fun startExport(uri: Uri?, kind: ExportKind) {
        if (uri == null) return
        if (container.dataOps.state.value.busy) return
        setBusy(true)
        container.appScope.launch {
            try {
                val payload = container.exportRepo.build(kind, costVisible)
                withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException(Fa.importexport.exportFailed)
                    stream.use { it.write(payload.bytes) }
                }
                container.dataOps.update { it.copy(lastResult = "${Fa.importexport.exportDone} — ${payload.fileName}") }
                showMessage(Fa.importexport.exportDone)
            } catch (error: Throwable) {
                // فایل نصفه‌نیمه نباید مثل خروجی سالم بماند.
                withContext(Dispatchers.IO) {
                    runCatching { context.contentResolver.delete(uri, null, null) }
                }
                showMessage(if (isNoSpaceError(error)) Fa.backup.noSpace else Fa.importexport.exportFailed)
            } finally {
                setBusy(false)
            }
        }
    }

    val xlsxLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(ExportKind.Xlsx.mime),
    ) { uri -> startExport(uri, ExportKind.Xlsx) }
    val csvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(ExportKind.Csv.mime),
    ) { uri -> startExport(uri, ExportKind.Csv) }

    Panel(modifier = Modifier.padding(horizontal = 12.dp)) {
        PanelTitle(Glyphs.Download, Fa.importexport.exportTitle)
        Spacer(Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                enabled = !busy,
                onClick = { xlsxLauncher.launch("plasco-products-${utcStamp()}.xlsx") },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(Fa.importexport.exportExcel) }
            OutlinedButton(
                enabled = !busy,
                onClick = { csvLauncher.launch("plasco-products-${utcStamp()}.csv") },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(Fa.importexport.exportCsv) }
        }
    }
}

// --------------------------------------------------------------------------- واگرد (منطق مشترک)

/**
 * پیش‌نمایش واگرد را می‌گیرد: اگر همه‌چیز برگشتنی باشد بی‌دیالوگ انجام می‌دهد،
 * اگر قسمتی برگردد دیالوگ تأیید را نشان می‌دهد و اگر چیزی برنگردد پیام می‌دهد.
 * تا پایان کار (شامل خود واگرد) صفحه مشغول می‌ماند.
 */
internal fun requestImportUndo(
    container: AppContainer,
    batchId: String,
    setBusy: (Boolean) -> Unit,
    showMessage: (String) -> Unit,
) {
    if (container.dataOps.state.value.busy) return
    setBusy(true)
    container.appScope.launch {
        try {
            val preview = container.importRepo.previewUndo(batchId)
            when {
                preview.entries == 0 -> showMessage(Fa.importexport.undoNothing)
                preview.undoableRows == 0 && preview.blockedRows.isEmpty() -> {
                    performImportUndo(container, batchId, showMessage)
                }
                // چیزی برنمی‌گردد ولی ردیف‌هایی گیر کرده‌اند: دیالوگ با دکمهٔ غیرفعال
                // نشان نده؛ همان پیام «نمی‌شود برگرداند» را با نام ردیف‌ها بگو.
                preview.undoableRows == 0 -> showMessage(undoErrorText(ImportUndoBlockedException(preview.blockedRows)))
                else -> container.dataOps.update { it.copy(undoDialog = preview) }
            }
        } catch (error: Throwable) {
            showMessage(undoErrorText(error))
        } finally {
            setBusy(false)
        }
    }
}

/** واگرد واقعی + پیام خلاصه؛ باید داخل setBusy(true) صدا زده شود. */
internal suspend fun performImportUndo(
    container: AppContainer,
    batchId: String,
    showMessage: (String) -> Unit,
) {
    container.dataOps.update { it.copy(undoDialog = null) }
    try {
        val outcome = container.importRepo.undoBatch(batchId)
        val undone = outcome.movementsUndone + outcome.productsRestored +
            outcome.productsDeleted + outcome.brandsDeleted
        val text = when {
            outcome.partial -> Fa.importexport.undoPartialDone + "\n" + Fa.importexport.undoPartialSummary
                .replace("{undone}", formatNumber(undone))
                .replace("{left}", formatNumber(outcome.rowsLeft))
                .replace("{names}", importBlockedList(outcome.blocked))
            undone == 0 -> Fa.importexport.undoNothing
            else -> Fa.importexport.undoDone + "\n" + Fa.importexport.undoSummary
                .replace("{created}", formatNumber(outcome.productsDeleted))
                .replace("{restored}", formatNumber(outcome.productsRestored))
                .replace("{movements}", formatNumber(outcome.movementsUndone))
        }
        container.dataOps.update { state ->
            state.copy(
                historyVersion = state.historyVersion + 1,
                importSession = if (state.importSession?.result?.batchId == batchId) null else state.importSession,
                lastResult = text.replace("\n", " — "),
            )
        }
        showMessage(text)
    } catch (error: Throwable) {
        showMessage(undoErrorText(error))
    }
}

internal fun undoErrorText(error: Throwable): String = when (error) {
    is ir.plasco.managing.data.ImportUndoBlockedException ->
        Fa.importexport.undoBlocked + " — " + importBlockedList(error.rows) + " — " + Fa.importexport.undoBlockedHint
    is ir.plasco.managing.data.ImportNothingToUndoException -> Fa.importexport.undoNothing
    is ir.plasco.managing.data.ImportAlreadyUndoneException -> Fa.importexport.undoNothing
    else -> importErrorText(error, Fa.errors.failed)
}

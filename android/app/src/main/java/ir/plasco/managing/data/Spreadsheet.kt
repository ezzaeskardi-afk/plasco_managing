package ir.plasco.managing.data

import ir.plasco.managing.domain.formatNumber
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * موتور اکسل/CSV خودی — بدون هیچ کتابخانهٔ بیرونی، فقط zip و XML استاندارد جاوا/اندروید.
 * خروجی `.xlsx` همان ظاهر خروجی نسخهٔ وب را دارد (برگهٔ راست‌به‌چپ، عنوان ادغام‌شده،
 * سرصفحهٔ فیروزه‌ای یخ‌زده، فیلتر، ردیف‌های راه‌راه، عدد سه‌رقمی‌جدا) و خوانندهٔ آن
 * هم فایل خود برنامه و هم فایل اکسل/WPS/شرکت‌ها را می‌خواند.
 */
class FileUnreadableException : Exception("FileUnreadable")

data class ParsedTable(
    val headers: List<String>,
    val rows: List<Map<String, String>>,
)

/** یک برگه برای نوشتن؛ خانه‌ها یا متن‌اند یا عدد (Int/Long). */
data class SheetSpec(
    val name: String,
    val title: String? = null,
    val header: List<String>,
    val rows: List<List<Any>>,
)

private const val MAX_TABLE_FILE_BYTES = 64L * 1024 * 1024
private const val MAX_ZIP_ENTRIES = 4096
private const val MAX_ZIP_UNCOMPRESSED = 256L * 1024 * 1024
private const val MAX_SHARED_STRINGS = 400_000

// ---------------------------------------------------------------------------
// نوشتن
// ---------------------------------------------------------------------------

/** CSV با BOM UTF-8 و خط پایان CRLF — مثل نسخهٔ وب، برای نمایش درست فارسی در اکسل. */
fun buildCsv(header: List<String>, rows: List<List<Any>>): ByteArray {
    val out = StringBuilder("\uFEFF")
    fun line(cells: List<String>) {
        out.append(cells.joinToString(",") { csvCell(it) })
    }
    line(header)
    for (row in rows) {
        out.append("\r\n")
        line(row.map { it.toString() })
    }
    return out.toString().toByteArray(Charsets.UTF_8)
}

private fun csvCell(raw: String): String {
    val text = raw
    val needsQuote = text.any { it == ',' || it == '"' || it == '\r' || it == '\n' } ||
        text.startsWith(' ') || text.endsWith(' ')
    if (!needsQuote) return text
    return "\"" + text.replace("\"", "\"\"") + "\""
}

fun buildXlsxBytes(sheets: List<SheetSpec>): ByteArray {
    val out = ByteArrayOutputStream()
    buildXlsx(sheets, out)
    return out.toByteArray()
}

fun buildXlsx(sheets: List<SheetSpec>, out: OutputStream) {
    if (sheets.isEmpty()) throw IllegalArgumentException("WorkbookNeedsASheet")
    val zip = ZipOutputStream(BufferedOutputStream(out))
    fun put(name: String, text: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(text.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    val sheetNames = sheets.mapIndexed { index, sheet -> safeSheetName(sheet.name, index) }
    val contentTypeOverrides = buildString {
        append("""<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>""")
        sheetNames.indices.forEach { index ->
            append("""<Override PartName="/xl/worksheets/sheet${index + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""")
        }
        append("""<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""")
    }
    put(
        "[Content_Types].xml",
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""" +
            """<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""" +
            """<Default Extension="xml" ContentType="application/xml"/>""" +
            contentTypeOverrides + "</Types>",
    )
    put(
        "_rels/.rels",
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
            """<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>""" +
            "</Relationships>",
    )

    val sheetsXml = sheetNames.mapIndexed { index, name ->
        """<sheet name="${xmlEscape(name)}" sheetId="${index + 1}" r:id="rId${index + 1}"/>"""
    }.joinToString("")
    put(
        "xl/workbook.xml",
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" """ +
            """xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">""" +
            """<bookViews><workbookView xWindow="0" yWindow="0" windowWidth="24000" windowHeight="12000"/></bookViews>""" +
            """<sheets>$sheetsXml</sheets></workbook>""",
    )

    val rels = buildString {
        sheetNames.indices.forEach { index ->
            append(
                """<Relationship Id="rId${index + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet${index + 1}.xml"/>""",
            )
        }
        append(
            """<Relationship Id="rId${sheetNames.size + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""",
        )
    }
    put(
        "xl/_rels/workbook.xml.rels",
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">$rels</Relationships>""",
    )
    put("xl/styles.xml", STYLES_XML)
    sheets.forEachIndexed { index, spec -> put("xl/worksheets/sheet${index + 1}.xml", sheetXml(spec)) }
    zip.finish()
    zip.flush()
}

/** نام برگه طبق قواعد اکسل: حداکثر ۳۱ نویسه و بدون `[]:*?/\\` و نقل‌قول آغاز/پایان. */
private fun safeSheetName(raw: String, index: Int): String {
    val cleaned = raw.filterNot { it in "[]:*?/\\" }.trim().trim('\'').take(31)
    return cleaned.ifEmpty { "Sheet${index + 1}" }
}

private fun colLetters(col: Int): String {
    var n = col + 1
    val out = StringBuilder()
    while (n > 0) {
        val rem = (n - 1) % 26
        out.append(('A'.code + rem).toChar())
        n = (n - 1) / 26
    }
    return out.reverse().toString()
}

private fun xmlEscape(raw: String): String {
    val out = StringBuilder(raw.length + 16)
    var i = 0
    while (i < raw.length) {
        val ch = raw[i]
        when {
            ch == '&' -> out.append("&amp;")
            ch == '<' -> out.append("&lt;")
            ch == '>' -> out.append("&gt;")
            ch == '"' -> out.append("&quot;")
            ch == '\'' -> out.append("&apos;")
            // XML 1.0 فقط tab/newline/CR و نویسه‌های >= 0x20 را می‌پذیرد (به‌جز
            // نیم‌جفت‌های بی‌جفت). نویسه‌های کنترلی حذف می‌شوند تا فایل خراب نشود.
            ch == '\t' || ch == '\n' || ch == '\r' -> out.append(ch)
            ch.code < 0x20 -> Unit
            Character.isHighSurrogate(ch) -> {
                if (i + 1 < raw.length && Character.isLowSurrogate(raw[i + 1])) {
                    out.append(ch).append(raw[i + 1])
                    i += 1
                }
            }
            Character.isLowSurrogate(ch) -> Unit
            ch == '\uFFFE' || ch == '\uFFFF' -> Unit
            else -> out.append(ch)
        }
        i += 1
    }
    return out.toString()
}

private fun inlineCell(ref: String, style: Int, text: String): String {
    val preserve = text.isNotEmpty() && (text.first().isWhitespace() || text.last().isWhitespace() || text.contains('\n'))
    val space = if (preserve) """ xml:space="preserve"""" else ""
    return """<c r="$ref" s="$style" t="inlineStr"><is><t$space>${xmlEscape(text)}</t></is></c>"""
}

private fun fitColumnWidths(header: List<String>, rows: List<List<Any>>): List<Int> =
    header.mapIndexed { index, title ->
        var longest = title.length
        for (row in rows) {
            val cell = row.getOrNull(index) ?: continue
            val text = cell.toString()
            if (text.isEmpty()) continue
            if (text.length > longest) longest = text.length
        }
        minOf(44, maxOf(10, Math.round(longest * 1.15).toInt() + 3))
    }

private fun sheetXml(spec: SheetSpec): String {
    val columns = spec.header.size.coerceAtLeast(1)
    val startRow = if (!spec.title.isNullOrEmpty()) 2 else 1
    val lastRow = startRow + spec.rows.size
    val numeric = spec.header.indices.map { col -> spec.rows.any { row -> row.getOrNull(col) is Number } }
    val widths = fitColumnWidths(spec.header, spec.rows)

    val sb = StringBuilder(4096)
    sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
    sb.append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
    // نمای راست‌به‌چپ + سرصفحهٔ یخ‌زده تا ردیف startRow.
    sb.append("""<sheetViews><sheetView rightToLeft="1" workbookViewId="0">""")
    sb.append("""<pane ySplit="$startRow" topLeftCell="A${startRow + 1}" activePane="bottomLeft" state="frozen"/>""")
    sb.append("""<selection pane="bottomLeft" activeCell="A${startRow + 1}" sqref="A${startRow + 1}"/>""")
    sb.append("""</sheetView></sheetViews>""")
    sb.append("""<sheetFormatPr defaultRowHeight="22"/>""")
    if (widths.isNotEmpty()) {
        sb.append("<cols>")
        widths.forEachIndexed { index, width ->
            sb.append("""<col min="${index + 1}" max="${index + 1}" width="$width" customWidth="1"/>""")
        }
        sb.append("</cols>")
    }
    sb.append("<sheetData>")

    if (!spec.title.isNullOrEmpty()) {
        sb.append("""<row r="1" ht="32" customHeight="1">""")
        sb.append(inlineCell("A1", 1, spec.title))
        sb.append("</row>")
    }

    sb.append("""<row r="$startRow" ht="30" customHeight="1">""")
    spec.header.forEachIndexed { col, title ->
        sb.append(inlineCell("${colLetters(col)}$startRow", 2, title))
    }
    sb.append("</row>")

    spec.rows.forEachIndexed { dataIndex, row ->
        val rowNumber = startRow + 1 + dataIndex
        val striped = (rowNumber - startRow) % 2 == 0
        sb.append("""<row r="$rowNumber">""")
        for (col in 0 until columns) {
            val value = row.getOrNull(col)
            val ref = "${colLetters(col)}$rowNumber"
            if (value is Number) {
                val style = if (striped) 6 else 5
                sb.append("""<c r="$ref" s="$style"><v>${value.toLong()}</v></c>""")
            } else {
                val style = if (striped) 4 else 3
                sb.append(inlineCell(ref, style, value?.toString() ?: ""))
            }
        }
        sb.append("</row>")
    }
    sb.append("</sheetData>")

    if (columns > 0) {
        val lastCol = colLetters(columns - 1)
        // فیلتر روی سرصفحه؛ حتی برگهٔ خالی هم سرصفحه‌اش فیلترشدنی می‌ماند.
        sb.append("""<autoFilter ref="A$startRow:$lastCol${maxOf(startRow, lastRow)}"/>""")
    }
    if (!spec.title.isNullOrEmpty() && columns > 1) {
        sb.append("""<mergeCells count="1"><mergeCell ref="A1:${colLetters(columns - 1)}1"/></mergeCells>""")
    }
    sb.append("""<pageMargins left="0.3" right="0.3" top="0.5" bottom="0.5" header="0.2" footer="0.2"/>""")
    sb.append("""<pageSetup paperSize="9" orientation="landscape" fitToWidth="1" fitToHeight="0"/>""")
    sb.append("</worksheet>")
    return sb.toString()
}

/**
 * استایل‌ها: 0 پیش‌فرض، 1 عنوان (سفید، درشت، پررنگ، فیروزه‌ای)، 2 سرصفحه،
 * 3 متن، 4 متن راه‌راه، 5 عدد (#,##0 وسط‌چین)، 6 عدد راه‌راه.
 */
private val STYLES_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
<numFmts count="1"><numFmt numFmtId="164" formatCode="#,##0"/></numFmts>
<fonts count="3">
<font><sz val="11"/><color rgb="FF12202A"/><name val="Tahoma"/><family val="2"/></font>
<font><b/><sz val="11"/><color rgb="FFFFFFFF"/><name val="Tahoma"/><family val="2"/></font>
<font><b/><sz val="13"/><color rgb="FFFFFFFF"/><name val="Tahoma"/><family val="2"/></font>
</fonts>
<fills count="4">
<fill><patternFill patternType="none"/></fill>
<fill><patternFill patternType="gray125"/></fill>
<fill><patternFill patternType="solid"><fgColor rgb="FF0B7285"/><bgColor indexed="64"/></patternFill></fill>
<fill><patternFill patternType="solid"><fgColor rgb="FFF3F8F9"/><bgColor indexed="64"/></patternFill></fill>
</fills>
<borders count="2">
<border><left/><right/><top/><bottom/><diagonal/></border>
<border>
<left style="thin"><color rgb="FFDCE4E7"/></left>
<right style="thin"><color rgb="FFDCE4E7"/></right>
<top style="thin"><color rgb="FFDCE4E7"/></top>
<bottom style="thin"><color rgb="FFDCE4E7"/></bottom>
<diagonal/>
</border>
</borders>
<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
<cellXfs count="7">
<xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
<xf numFmtId="0" fontId="2" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1" applyAlignment="1"><alignment horizontal="center" vertical="center"/></xf>
<xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="center" vertical="center" wrapText="1"/></xf>
<xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment vertical="center"/></xf>
<xf numFmtId="0" fontId="0" fillId="3" borderId="1" xfId="0" applyFill="1" applyBorder="1" applyAlignment="1"><alignment vertical="center"/></xf>
<xf numFmtId="164" fontId="0" fillId="0" borderId="1" xfId="0" applyNumberFormat="1" applyBorder="1" applyAlignment="1"><alignment horizontal="center" vertical="center"/></xf>
<xf numFmtId="164" fontId="0" fillId="3" borderId="1" xfId="0" applyNumberFormat="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="center" vertical="center"/></xf>
</cellXfs>
<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>
<dxfs count="0"/>
</styleSheet>"""

// ---------------------------------------------------------------------------
// خواندن
// ---------------------------------------------------------------------------

/** خواندن CSV با تشخیص خودکار جداکننده (ویرگول/ویرگول‌نقطه/تب/لوله) و نقل‌قول استاندارد. */
fun readCsvTable(bytes: ByteArray): ParsedTable {
    if (bytes.size > MAX_TABLE_FILE_BYTES) throw FileUnreadableException()
    val raw = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
    val delimiter = detectDelimiter(raw)
    val records = parseCsvRecords(raw, delimiter)
    if (records.isEmpty()) throw FileUnreadableException()

    val headerRow = records.first()
    val headers = mutableListOf<String>()
    val columns = mutableListOf<Int>()
    val counts = HashMap<String, Int>()
    headerRow.forEachIndexed { index, cell ->
        val text = cell.trim()
        if (text.isEmpty()) return@forEachIndexed
        val count = (counts[text] ?: 0) + 1
        counts[text] = count
        val unique = if (count == 1) text else "$text ${formatNumber(count)}"
        headers += unique
        columns += index
    }
    if (headers.isEmpty()) throw FileUnreadableException()

    val rows = mutableListOf<Map<String, String>>()
    for (record in records.drop(1)) {
        if (record.all { it.isBlank() }) continue
        val row = LinkedHashMap<String, String>()
        var has = false
        columns.forEachIndexed { h, col ->
            val value = record.getOrNull(col) ?: ""
            row[headers[h]] = value
            if (value.isNotBlank()) has = true
        }
        if (has) rows += row
    }
    return ParsedTable(headers, rows)
}

private fun detectDelimiter(text: String): Char {
    // فقط خط اول (بیرون از نقل‌قول) شمرده می‌شود؛ همان کاری که PapaParse تقریباً می‌کند.
    val counts = linkedMapOf(',' to 0, ';' to 0, '\t' to 0, '|' to 0)
    var quoted = false
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        if (ch == '"') {
            if (quoted && i + 1 < text.length && text[i + 1] == '"') i += 1 else quoted = !quoted
        } else if (!quoted && (ch == '\n' || ch == '\r')) {
            break
        } else if (!quoted && counts.containsKey(ch)) {
            counts[ch] = counts.getValue(ch) + 1
        }
        i += 1
    }
    var best: Char = ','
    var bestCount = 0
    for ((delimiter, count) in counts) {
        if (count > bestCount) {
            best = delimiter
            bestCount = count
        }
    }
    return best
}

private fun parseCsvRecords(text: String, delimiter: Char): List<List<String>> {
    val records = mutableListOf<List<String>>()
    var record = mutableListOf<String>()
    val field = StringBuilder()
    var quoted = false
    var fieldStarted = false
    var i = 0
    fun endField() {
        record.add(field.toString())
        field.setLength(0)
        fieldStarted = false
    }
    fun endRecord() {
        endField()
        // «skipEmptyLines: greedy» فقط ردیف‌هایی را که همهٔ خانه‌هایشان خالی است دور می‌ریزد.
        if (record.any { it.isNotEmpty() }) records += record
        record = mutableListOf()
    }
    while (i < text.length) {
        val ch = text[i]
        if (quoted) {
            if (ch == '"') {
                if (i + 1 < text.length && text[i + 1] == '"') {
                    field.append('"')
                    i += 1
                } else {
                    quoted = false
                }
            } else {
                field.append(ch)
            }
        } else {
            when {
                ch == '"' && !fieldStarted && field.isEmpty() -> {
                    quoted = true
                    fieldStarted = true
                }
                ch == delimiter -> endField()
                ch == '\r' -> {
                    if (i + 1 < text.length && text[i + 1] == '\n') i += 1
                    endRecord()
                }
                ch == '\n' -> endRecord()
                else -> {
                    field.append(ch)
                    fieldStarted = true
                }
            }
        }
        i += 1
    }
    if (quoted) throw FileUnreadableException()
    if (field.isNotEmpty() || record.isNotEmpty()) endRecord()
    return records
}

fun readTableFile(file: File, fileName: String): ParsedTable {
    if (file.length() > MAX_TABLE_FILE_BYTES) throw FileUnreadableException()
    return if (fileName.endsWith(".csv", ignoreCase = true)) {
        readCsvTable(file.readBytes())
    } else {
        readXlsxTable(file)
    }
}

private fun readXlsxTable(file: File): ParsedTable {
    val zip = try {
        ZipFile(file)
    } catch (error: Throwable) {
        throw FileUnreadableException()
    }
    zip.use { archive ->
        try {
            if (archive.size() > MAX_ZIP_ENTRIES) throw FileUnreadableException()
            var total = 0L
            val entries = archive.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.size > 0) total += entry.size
                if (total > MAX_ZIP_UNCOMPRESSED) throw FileUnreadableException()
            }

            fun entryText(name: String): String? {
                val entry = archive.getEntry(name) ?: return null
                if (entry.isDirectory) return null
                return archive.getInputStream(entry).use { stream ->
                    val bytes = readLimited(stream, MAX_TABLE_FILE_BYTES)
                    bytes.toString(Charsets.UTF_8)
                }
            }

            val workbookXml = entryText("xl/workbook.xml") ?: throw FileUnreadableException()
            val workbook = parseXml(workbookXml)
            val sheetElements = workbook.getElementsByTagNameNS("*", "sheet")
            val firstSheet = sheetElements.item(0) as? Element ?: throw FileUnreadableException()
            val relationshipId = firstSheet.getAttributeNS(
                "http://schemas.openxmlformats.org/officeDocument/2006/relationships",
                "id",
            ).ifEmpty { firstSheet.getAttribute("r:id") }
            val workbookRels = entryText("xl/_rels/workbook.xml.rels")?.let(::parseXml)
                ?: throw FileUnreadableException()
            var sheetPath: String? = null
            val relationships = workbookRels.getElementsByTagNameNS("*", "Relationship")
            for (i in 0 until relationships.length) {
                val rel = relationships.item(i) as? Element ?: continue
                if (rel.getAttribute("Id") == relationshipId) {
                    val target = rel.getAttribute("Target")
                    sheetPath = when {
                        target.startsWith("/") -> target.removePrefix("/")
                        target.startsWith("xl/") -> target
                        else -> "xl/" + target.removePrefix("./")
                    }
                    break
                }
            }
            if (sheetPath == null) {
                // بعضی سازنده‌ها رابطه را با ترتیب می‌نویسند؛ برگهٔ اول را مستقیم بردار.
                sheetPath = "xl/worksheets/sheet1.xml"
            }
            val sheetXml = entryText(sheetPath) ?: throw FileUnreadableException()
            val sharedStrings = entryText("xl/sharedStrings.xml")?.let(::parseSharedStrings).orEmpty()
            val sheet = parseXml(sheetXml)
            return parseSheet(sheet, sharedStrings)
        } catch (error: FileUnreadableException) {
            throw error
        } catch (error: Throwable) {
            throw FileUnreadableException()
        }
    }
}

private fun readLimited(input: InputStream, limit: Long): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    var total = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > limit) throw FileUnreadableException()
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

private fun parseXml(text: String): org.w3c.dom.Document {
    val factory = DocumentBuilderFactory.newInstance()
    factory.isNamespaceAware = true
    factory.isValidating = false
    factory.isExpandEntityReferences = false
    // فایل اکسل هرگز نباید موجودیت بیرونی/DOCTYPE باز کند (XXE).
    // بعضی پیاده‌سازی‌ها (از جمله پارسر اندروید) این ویژگی‌ها را ندارند و
    // استثنا می‌دهند؛ نبودِ ویژگی امن‌تر اینجا مشکلی ندارد چون EntityResolver
    // هر موجودیت بیرونی را خالی برمی‌گرداند.
    for (feature in listOf(
        "http://apache.org/xml/features/disallow-doctype-decl",
        "http://xml.org/sax/features/external-general-entities",
        "http://xml.org/sax/features/external-parameter-entities",
        "http://apache.org/xml/features/nonvalidating/load-external-dtd",
    )) {
        runCatching { factory.setFeature(feature, feature != "http://xml.org/sax/features/external-general-entities" && feature != "http://xml.org/sax/features/external-parameter-entities") }
    }
    // پارسر داخلی اندروید XInclude را پیاده نکرده و setXIncludeAware(false)
    // استثنای UnsupportedOperationException می‌دهد (تست امولیتور: کل خواندن
    // xlsx را می‌شکست). پس این هم باید بی‌صدا رد شود.
    runCatching { factory.isXIncludeAware = false }
    val builder = factory.newDocumentBuilder()
    builder.setEntityResolver { _, _ -> org.xml.sax.InputSource(java.io.StringReader("")) }
    return builder.parse(org.xml.sax.InputSource(java.io.StringReader(text)))
}

private fun Element.childElements(): List<Element> = buildList {
    val nodes = childNodes
    for (i in 0 until nodes.length) {
        val node = nodes.item(i)
        if (node is Element) add(node)
    }
}

/** متن یک `<si>`/`<is>`: همهٔ `<t>`ها (شامل اجرهای `<r><t>`) به هم می‌چسبند. */
private fun richText(element: Element): String {
    val texts = element.getElementsByTagNameNS("*", "t")
    if (texts.length == 0) return ""
    val out = StringBuilder()
    for (i in 0 until texts.length) out.append(texts.item(i).textContent ?: "")
    return out.toString()
}

private fun parseSharedStrings(xml: String): List<String> {
    val doc = parseXml(xml)
    val items = doc.getElementsByTagNameNS("*", "si")
    if (items.length > MAX_SHARED_STRINGS) throw FileUnreadableException()
    return buildList {
        for (i in 0 until items.length) add(richText(items.item(i) as Element))
    }
}

private fun parseSheet(sheet: org.w3c.dom.Document, sharedStrings: List<String>): ParsedTable {
    val rowElements = sheet.getElementsByTagNameNS("*", "row")
    val rowsByNumber = sortedMapOf<Int, Map<Int, String>>()
    var nextRow = 1
    var maxCol = 0
    for (i in 0 until rowElements.length) {
        val rowEl = rowElements.item(i) as? Element ?: continue
        val rowNumber = rowEl.getAttribute("r").toIntOrNull() ?: nextRow
        nextRow = rowNumber + 1
        val cells = sortedMapOf<Int, String>()
        var nextCol = 0
        for (cell in rowEl.childElements()) {
            if (cell.localName != "c" && cell.tagName != "c") continue
            val ref = cell.getAttribute("r")
            val col = columnIndex(ref).let { if (it >= 0) it else nextCol }
            nextCol = col + 1
            val type = cell.getAttribute("t")
            val valueEl = cell.childElements().firstOrNull { it.localName == "v" || it.tagName == "v" }
            val rawValue = valueEl?.textContent ?: ""
            val text = when (type) {
                "s" -> rawValue.trim().toIntOrNull()?.let { sharedStrings.getOrNull(it) } ?: ""
                "inlineStr" -> cell.childElements().firstOrNull { it.localName == "is" || it.tagName == "is" }
                    ?.let(::richText).orEmpty()
                "b" -> if (rawValue.trim() == "1") "TRUE" else "FALSE"
                "str", "e" -> rawValue
                else -> rawValue.trim()
            }
            if (text.isNotEmpty()) {
                cells[col] = text
                if (col + 1 > maxCol) maxCol = col + 1
            }
        }
        rowsByNumber[rowNumber] = cells
    }
    if (rowsByNumber.isEmpty()) throw FileUnreadableException()
    val maxRow = rowsByNumber.lastKey()
    val lastCandidate = minOf(5, maxRow)
    var headerRow = 1
    for (candidate in 1..lastCandidate) {
        val cells = rowsByNumber[candidate] ?: continue
        // عنوان ادغام‌شده فقط یک خانهٔ پرشده دارد؛ سرصفحه (حتی با نام‌های تکراری) دو تا.
        val filled = cells.values.count { it.isNotBlank() }
        if (filled >= 2) {
            headerRow = candidate
            break
        }
    }

    val headerCells = rowsByNumber[headerRow] ?: emptyMap()
    val headerAt = sortedMapOf<Int, String>()
    val counts = HashMap<String, Int>()
    for ((col, raw) in headerCells) {
        val text = raw.trim()
        if (text.isEmpty()) continue
        val count = (counts[text] ?: 0) + 1
        counts[text] = count
        headerAt[col] = if (count == 1) text else "$text ${formatNumber(count)}"
    }
    val headers = headerAt.values.toList()
    if (headers.isEmpty()) throw FileUnreadableException()

    val rows = mutableListOf<Map<String, String>>()
    for ((rowNumber, cells) in rowsByNumber) {
        if (rowNumber <= headerRow || cells.isEmpty()) continue
        val row = LinkedHashMap<String, String>()
        var has = false
        for ((col, header) in headerAt) {
            val value = cells[col].orEmpty()
            row[header] = value
            if (value.isNotBlank()) has = true
        }
        if (has) rows += row
    }
    return ParsedTable(headers, rows)
}

/** `C12` → 2 (صفر-پایه)؛ بدون شماره یا نامعتبر → -1. */
private fun columnIndex(ref: String): Int {
    if (ref.isEmpty()) return -1
    var value = 0
    var count = 0
    for (ch in ref) {
        val upper = ch.uppercaseChar()
        if (upper in 'A'..'Z') {
            value = value * 26 + (upper - 'A' + 1)
            count += 1
        } else {
            break
        }
    }
    return if (count == 0) -1 else value - 1
}

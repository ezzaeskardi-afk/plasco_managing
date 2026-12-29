package ir.plasco.managing.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.zip.ZipFile

class SpreadsheetTest {

    @get:Rule
    val temp = TemporaryFolder()

    // ------------------------------------------------------------------ CSV

    @Test
    fun csvRoundTripKeepsPersianQuotesDelimitersAndNumbers() {
        val header = listOf("کد", "نام", "بارکد", "قیمت خرید از کارخانه")
        val rows = listOf<List<Any>>(
            listOf("P-00001", "شیرآلات، مدل \"ویژه\"", "6261234567890 6260000000000", 1_250_000),
            listOf("P-00002", "  فاصلهٔ اول و آخر  ", "", 0L),
            listOf("P-00003", "خط\nبعد", "", 99),
        )
        val bytes = buildCsv(header, rows)

        // BOM برای نمایش درست فارسی در اکسل + پایان خط CRLF مثل نسخهٔ وب.
        assertArrayEquals(
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()),
            bytes.copyOfRange(0, 3),
        )
        val text = bytes.toString(Charsets.UTF_8)
        assertTrue(text.contains("\r\n"))
        assertFalse(text.removePrefix("\uFEFF").replace("\r\n", "").replace("خط\nبعد", "").contains("\n"))

        val parsed = readCsvTable(bytes)
        assertEquals(header, parsed.headers)
        assertEquals(3, parsed.rows.size)
        assertEquals("P-00001", parsed.rows[0]["کد"])
        assertEquals("شیرآلات، مدل \"ویژه\"", parsed.rows[0]["نام"])
        assertEquals("6261234567890 6260000000000", parsed.rows[0]["بارکد"])
        assertEquals("1250000", parsed.rows[0]["قیمت خرید از کارخانه"])
        assertEquals("  فاصلهٔ اول و آخر  ", parsed.rows[1]["نام"])
        assertEquals("0", parsed.rows[1]["قیمت خرید از کارخانه"])
        assertEquals("خط\nبعد", parsed.rows[2]["نام"])
    }

    @Test
    fun csvDetectsSemicolonTabAndPipe() {
        val semi = readCsvTable("\uFEFF\"نام\";\"قیمت\"\r\n\"بست\";\"۲٬۵۰۰\"\r\n".toByteArray(Charsets.UTF_8))
        assertEquals(listOf("نام", "قیمت"), semi.headers)
        assertEquals("بست", semi.rows[0]["نام"])
        assertEquals("۲٬۵۰۰", semi.rows[0]["قیمت"])

        val tab = readCsvTable("name\tqty\nbolt\t12\n".toByteArray(Charsets.UTF_8))
        assertEquals(listOf("name", "qty"), tab.headers)
        assertEquals("bolt", tab.rows[0]["name"])

        val pipe = readCsvTable("name|qty\nbolt|12\n".toByteArray(Charsets.UTF_8))
        assertEquals(listOf("name", "qty"), pipe.headers)
        assertEquals("12", pipe.rows[0]["qty"])
    }

    @Test
    fun csvDuplicateHeadersGetSuffixAndBlankRowsAreSkipped() {
        val parsed = readCsvTable("نام,نام,کد\nالف,ب,P-1\n,,\n\nج,د,P-2\n".toByteArray(Charsets.UTF_8))
        assertEquals(listOf("نام", "نام ۲", "کد"), parsed.headers)
        assertEquals(2, parsed.rows.size)
        assertEquals("الف", parsed.rows[0]["نام"])
        assertEquals("ب", parsed.rows[0]["نام ۲"])
        assertEquals("P-2", parsed.rows[1]["کد"])
    }

    @Test
    fun csvKeepsUnmappedTrailingCellsOutAndToleratesShortRows() {
        val parsed = readCsvTable("name,code,qty\nbolt,P-1\nnut,P-2,5,extra\n".toByteArray(Charsets.UTF_8))
        assertEquals(listOf("name", "code", "qty"), parsed.headers)
        assertEquals("", parsed.rows[0]["qty"])
        assertEquals("5", parsed.rows[1]["qty"])
        assertEquals(3, parsed.rows[1].size)
    }

    @Test
    fun csvRejectsBrokenQuotesAndEmptyFiles() {
        assertUnreadable { readCsvTable("\"نام,کد\nالف,P-1".toByteArray(Charsets.UTF_8)) }
        assertUnreadable { readCsvTable(ByteArray(0)) }
        assertUnreadable { readCsvTable(",,\n,,\n".toByteArray(Charsets.UTF_8)) }
    }

    // ------------------------------------------------------------------ XLSX

    @Test
    fun xlsxRoundTripKeepsTitlePersianMarkupAndNumbers() {
        val dataHeader = listOf("کد", "نام", "قیمت خرید از کارخانه", "موجودی کل")
        val dataRows = listOf<List<Any>>(
            listOf("P-00001", "شیر <فشار> & \"ویژه\" 'تک'", 1_250_000, 12),
            listOf("P-00002", "بست کمربندی", 0, 0L),
            listOf("P-00003", "با نویسهٔ کنترلی\u0001و تب\tو خط\nجدید", 500, -3),
        )
        val levelHeader = listOf("کد کالا", "نام کالا", "مکان", "قفسه", "موجودی")
        val levelRows = listOf<List<Any>>(
            listOf("P-00001", "شیر <فشار> & \"ویژه\" 'تک'", "انبار اصلی", "A-1", 12),
        )
        val bytes = buildXlsxBytes(
            listOf(
                SheetSpec("کالاها", "کالاها — پلاسکو منیجینگ — ۱۴۰۵/۱۰/۰۸", dataHeader, dataRows),
                SheetSpec("موجودی", "موجودی — پلاسکو منیجینگ — ۱۴۰۵/۱۰/۰۸", levelHeader, levelRows),
            ),
        )
        val file = temp.newFile("out.xlsx").apply { writeBytes(bytes) }

        // خواننده عنوان ادغام‌شدهٔ ردیف اول را رد می‌کند و سرصفحهٔ واقعی را برمی‌دارد.
        val parsed = readTableFile(file, "out.xlsx")
        assertEquals(dataHeader, parsed.headers)
        assertEquals(3, parsed.rows.size)
        assertEquals("P-00001", parsed.rows[0]["کد"])
        assertEquals("شیر <فشار> & \"ویژه\" 'تک'", parsed.rows[0]["نام"])
        assertEquals("1250000", parsed.rows[0]["قیمت خرید از کارخانه"])
        assertEquals("12", parsed.rows[0]["موجودی کل"])
        assertEquals("0", parsed.rows[1]["قیمت خرید از کارخانه"])
        assertEquals("0", parsed.rows[1]["موجودی کل"])
        assertEquals("با نویسهٔ کنترلیو تب\tو خط\nجدید", parsed.rows[2]["نام"])
        assertEquals("-3", parsed.rows[2]["موجودی کل"])

        ZipFile(file).use { zip ->
            val names = Collections.list(zip.entries()).map { it.name }.toSet()
            assertTrue("xl/worksheets/sheet1.xml" in names)
            assertTrue("xl/worksheets/sheet2.xml" in names)
            assertTrue("xl/styles.xml" in names)
            assertTrue("xl/_rels/workbook.xml.rels" in names)
            assertTrue("[Content_Types].xml" in names)
            val sheet1 = zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml")).readBytes().toString(Charsets.UTF_8)
            assertTrue(sheet1.contains("rightToLeft=\"1\""))
            assertTrue(sheet1.contains("mergeCell ref=\"A1:D1\""))
            assertTrue(sheet1.contains("<autoFilter ref=\"A2:D5\"/>"))
            assertTrue(sheet1.contains("<pane ySplit=\"2\""))
            assertTrue(sheet1.contains("<v>1250000</v>"))
            assertTrue(sheet1.contains("کالاها —"))
            assertFalse(sheet1.contains("موجودی —"))
            val sheet2 = zip.getInputStream(zip.getEntry("xl/worksheets/sheet2.xml")).readBytes().toString(Charsets.UTF_8)
            assertTrue(sheet2.contains("انبار اصلی"))
            assertTrue(sheet2.contains("mergeCell ref=\"A1:E1\""))
        }
    }

    @Test
    fun xlsxWithoutTitleKeepsDuplicateHeadersAndSingleColumnSheets() {
        val dupBytes = buildXlsxBytes(
            listOf(SheetSpec("Sheet", null, listOf("نام", "نام"), listOf(listOf("الف", "ب")))),
        )
        val dup = temp.newFile("dup.xlsx").apply { writeBytes(dupBytes) }
        val parsedDup = readTableFile(dup, "dup.xlsx")
        assertEquals(listOf("نام", "نام ۲"), parsedDup.headers)
        assertEquals("ب", parsedDup.rows[0]["نام ۲"])

        val oneBytes = buildXlsxBytes(
            listOf(SheetSpec("یک", null, listOf("نام"), listOf(listOf("الف"), listOf("ب")))),
        )
        val one = temp.newFile("one.xlsx").apply { writeBytes(oneBytes) }
        val parsedOne = readTableFile(one, "one.xlsx")
        assertEquals(listOf("نام"), parsedOne.headers)
        assertEquals(listOf("الف", "ب"), parsedOne.rows.map { it["نام"] })
    }

    @Test
    fun xlsxHandlesEmptySheetWithHeaderOnly() {
        val bytes = buildXlsxBytes(
            listOf(SheetSpec("خالی", "عنوان", listOf("کد", "نام"), emptyList())),
        )
        val file = temp.newFile("empty.xlsx").apply { writeBytes(bytes) }
        val parsed = readTableFile(file, "empty.xlsx")
        assertEquals(listOf("کد", "نام"), parsed.headers)
        assertTrue(parsed.rows.isEmpty())
    }

    @Test
    fun readTableFileUsesCsvReaderForCsvNamesRegardlessOfCase() {
        val file = temp.newFile("list.CSV").apply {
            writeText("\uFEFFنام,کد\r\nبست,P-1\r\n", Charsets.UTF_8)
        }
        val parsed = readTableFile(file, "list.CSV")
        assertEquals(listOf("نام", "کد"), parsed.headers)
        assertEquals("بست", parsed.rows[0]["نام"])
    }

    @Test
    fun readTableFileRejectsNonZipAndZipWithoutWorkbook() {
        val junk = temp.newFile("junk.xlsx").apply { writeText("not a zip") }
        assertUnreadable { readTableFile(junk, "junk.xlsx") }

        val noWorkbook = temp.newFile("nw.xlsx")
        java.util.zip.ZipOutputStream(noWorkbook.outputStream()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("xl/worksheets/sheet1.xml"))
            zip.write("<worksheet/>".toByteArray())
            zip.closeEntry()
        }
        assertUnreadable { readTableFile(noWorkbook, "nw.xlsx") }
    }

    @Test
    fun xlsxEscapesSheetNamesAndUnsafeCharacters() {
        val bytes = buildXlsxBytes(
            listOf(SheetSpec("a/b:c*?[د]'", null, listOf("x"), listOf(listOf("1")))),
        )
        ZipFile(temp.newFile("names.xlsx").apply { writeBytes(bytes) }).use { zip ->
            val workbook = zip.getInputStream(zip.getEntry("xl/workbook.xml")).readBytes().toString(Charsets.UTF_8)
            assertTrue(workbook.contains("name=\"abcد\""))
        }
    }

    // ------------------------------------------------------------------ کمکی

    private fun assertUnreadable(block: () -> Unit) {
        try {
            block()
            fail("باید FileUnreadableException می‌داد")
        } catch (expected: FileUnreadableException) {
            // ok
        }
    }
}

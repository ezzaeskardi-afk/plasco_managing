package ir.plasco.managing.data

import ir.plasco.managing.domain.normalizeFa
import ir.plasco.managing.model.Brand
import ir.plasco.managing.model.Location
import ir.plasco.managing.model.Product
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImporterTest {

    private val brandA = Brand(id = "b1", name = "برند الف", nameN = normalizeFa("برند الف"), createdAt = 1, updatedAt = 1)
    private val anbar = Location(id = "l1", name = "انبار اصلی", sort = 0, createdAt = 1, updatedAt = 1)
    private val shop = Location(id = "l2", name = "فروشگاه", sort = 1, createdAt = 1, updatedAt = 1)

    private val bolts = Product(
        id = "p1",
        code = "P-00001",
        name = "پیت حلبی",
        nameN = normalizeFa("پیت حلبی"),
        brandId = "b1",
        barcodes = listOf("6260000000001"),
        packLabel = "کارتن",
        packSize = 12,
        buyPrice = 1000,
        retailPrice = 1500,
        wholesalePrice = null,
        createdAt = 1,
        updatedAt = 1,
    )
    private val nut = Product(
        id = "p2",
        code = "P-00002",
        name = "پیچ شش‌گوش",
        nameN = normalizeFa("پیچ شش‌گوش"),
        brandId = null,
        barcodes = listOf("012345678905"),
        packLabel = "بسته",
        packSize = 1,
        buyPrice = 200,
        retailPrice = 300,
        wholesalePrice = 250,
        createdAt = 1,
        updatedAt = 1,
    )

    private val context = ImportContext(
        products = listOf(bolts, nut),
        brands = listOf(brandA),
        locations = listOf(anbar, shop),
        defaultLocationId = "l1",
    )

    // ------------------------------------------------------------------ نگاشت

    @Test
    fun guessMapsTheAppsOwnExportedHeaders() {
        val headers = listOf(
            "کد", "نام", "نسخه", "برند", "دسته", "بارکد", "تعداد در کارتن",
            "قیمت خرید از کارخانه", "قیمت فروش به مشتری", "قیمت فروش عمده",
            "حداقل موجودی", "موجودی کل", "ارزش خرید",
        )
        val map = guessImportMap(headers)
        assertEquals("کد", map[ImportFields.CODE])
        assertEquals("نام", map[ImportFields.NAME])
        assertEquals("برند", map[ImportFields.BRAND])
        assertEquals("بارکد", map[ImportFields.BARCODE])
        assertEquals("تعداد در کارتن", map[ImportFields.PACK_SIZE])
        assertEquals("قیمت خرید از کارخانه", map[ImportFields.BUY])
        assertEquals("قیمت فروش به مشتری", map[ImportFields.RETAIL])
        assertEquals("قیمت فروش عمده", map[ImportFields.WHOLESALE])
        assertEquals("موجودی کل", map[ImportFields.QUANTITY])
        assertNull(map[ImportFields.LOCATION])
        assertNull(map[ImportFields.PACK_LABEL])
    }

    @Test
    fun guessDoesNotReuseOneColumnTwice() {
        val map = guessImportMap(listOf("نام کالا", "قیمت خرید", "قیمت فروش", "BarCode", "Location"))
        assertEquals("نام کالا", map[ImportFields.NAME])
        assertEquals("قیمت خرید", map[ImportFields.BUY])
        assertEquals("قیمت فروش", map[ImportFields.RETAIL])
        assertEquals("BarCode", map[ImportFields.BARCODE])
        assertEquals("Location", map[ImportFields.LOCATION])
        assertEquals(5, map.size)
    }

    @Test
    fun signatureIsOrderAndSpellingIndependent() {
        val a = importSignature(listOf("نام", "کد", "قیمت خرید"))
        val b = importSignature(listOf(" قيمت  خريد ", "کد", "نام"))
        assertEquals(a, b)
        assertTrue(importSignature(emptyList()).isEmpty())
        assertTrue(importSignature(listOf("", "   ")).isEmpty())
    }

    @Test
    fun reconcileDropsVanishedColumnsAndMatchesSpelling() {
        val saved = mapOf(
            ImportFields.NAME to "نام",
            ImportFields.CODE to "كد",
            ImportFields.BUY to "ستون قدیمی",
        )
        val next = reconcileColumnMap(saved, listOf("نام", "کد", "موجودی"))
        assertEquals(mapOf(ImportFields.NAME to "نام", ImportFields.CODE to "کد"), next)
        assertEquals(ImportFields.ALL, ImportFields.ALL.distinct())
        assertEquals(ImportFields.ALL.size, ImportFields.ALL.map { ImportFields.LABELS[it] }.filterNotNull().size)
    }

    // ------------------------------------------------------------------ حالت کامل

    @Test
    fun fullModeUpdatesExistingByBarcodeAndKeepsMissingColumnsAbsent() {
        val rows = listOf(
            mapOf(
                "نام" to "اسم دیگری", // بارکد بر کد و نام مقدم است
                "برند" to "برند الف",
                "کد" to "P-00001",
                "بارکد" to "6260000000001",
                "خرید" to "۲٬۰۰۰",
                "فروش مشتری" to "",
                "عمده" to "1800",
                "کارتن" to "24",
                "واحد" to "بسته",
                "موجودی" to "5",
                "مکان" to "انبار اصلی",
            ),
        )
        val map = mapOf(
            ImportFields.NAME to "نام",
            ImportFields.BRAND to "برند",
            ImportFields.CODE to "کد",
            ImportFields.BARCODE to "بارکد",
            ImportFields.BUY to "خرید",
            ImportFields.RETAIL to "فروش مشتری",
            ImportFields.WHOLESALE to "عمده",
            ImportFields.PACK_SIZE to "کارتن",
            ImportFields.PACK_LABEL to "واحد",
            ImportFields.QUANTITY to "موجودی",
            ImportFields.LOCATION to "مکان",
        )
        val prepared = prepareImportRows(rows, map, context, ImportMode.Full)
        val row = prepared.single()
        assertEquals(RowAction.Update, row.action)
        assertEquals("p1", row.productId)
        assertEquals(2, row.rowNumber)
        assertEquals(5, row.quantity)
        assertEquals("l1", row.locationId)
        assertFalse(row.quantitySkipped)
        assertNull(row.newBrandName)
        val draft = row.draft!!
        assertEquals(normalizeFa("اسم دیگری"), normalizeFa(draft.name))
        assertEquals("P-00001", draft.code)
        assertEquals(listOf("6260000000001"), draft.barcodes)
        assertEquals(2000, draft.buyPrice)
        assertNull(draft.retailPrice)
        assertEquals(1800, draft.wholesalePrice)
        assertEquals(24, draft.packSize)
        assertEquals("بسته", draft.packLabel)
        assertEquals(
            setOf(
                ImportFields.NAME, ImportFields.BRAND, ImportFields.CODE, ImportFields.BARCODE,
                ImportFields.BUY, ImportFields.WHOLESALE, ImportFields.PACK_SIZE,
                ImportFields.PACK_LABEL,
            ),
            draft.present,
        )
        assertFalse(draft.has(ImportFields.RETAIL))
    }

    @Test
    fun fullModeMatchesByNameAndBrandAndCreatesNewBrand() {
        val rows = listOf(
            mapOf("نام" to "پیت حلبی", "برند" to "برند الف", "موجودی" to "2"),
            // same name, unknown brand → new product with a new brand
            mapOf("نام" to "پیت حلبی", "برند" to "برند نو", "بارکد" to "111 222,333", "موجودی" to "7"),
            mapOf("نام" to "پیت حلبی", "موجودی" to "1", "مکان" to "فروشگاه"),
        )
        val map = mapOf(
            ImportFields.NAME to "نام",
            ImportFields.BRAND to "برند",
            ImportFields.BARCODE to "بارکد",
            ImportFields.QUANTITY to "موجودی",
            ImportFields.LOCATION to "مکان",
        )
        val prepared = prepareImportRows(rows, map, context, ImportMode.Full)
        assertEquals(RowAction.Update, prepared[0].action)
        assertEquals("p1", prepared[0].productId)
        assertEquals("l1", prepared[0].locationId) // default
        assertEquals(RowAction.New, prepared[1].action)
        assertNull(prepared[1].productId)
        assertEquals("برند نو", prepared[1].newBrandName)
        assertEquals(listOf("111", "222", "333"), prepared[1].draft!!.barcodes)
        assertFalse(prepared[1].draft!!.has(ImportFields.BUY))
        assertEquals(RowAction.New, prepared[2].action) // no brand ≠ brand الف
        assertEquals("l2", prepared[2].locationId)
        assertFalse(prepared[2].draft!!.has(ImportFields.BRAND))
        assertNull(prepared[2].draft!!.brandId)
    }

    @Test
    fun matchingIndexKeepsPriorityAndFirstProductWins() {
        val dupA = bolts.copy(id = "d1", code = "P-00008", barcodes = listOf("999000000001"))
        val dupB = bolts.copy(id = "d2", code = "P-00009", barcodes = listOf("999000000001"))
        val ctx = context.copy(products = listOf(bolts, nut, dupA, dupB))
        // UPC-A input matches the stored UPC-A and its EAN-13 form (leading zero).
        assertEquals("p2", matchImportProduct(ctx, "0012345678905", "", "", null)?.id)
        // Barcode beats code and name; a duplicate barcode belongs to the first product in list order.
        assertEquals("d1", matchImportProduct(ctx, "999000000001", "P-00009", normalizeFa("پیت حلبی"), "b1")?.id)
        assertEquals("p1", matchImportProduct(ctx, "6260000000001", "P-00002", "", null)?.id)
        // Unknown barcode falls through to code, then to normalized name + brand.
        assertEquals("p2", matchImportProduct(ctx, "555", "P-00002", "", null)?.id)
        assertEquals("p1", matchImportProduct(ctx, "", "", normalizeFa("پیت حلبی"), "b1")?.id)
        assertNull(matchImportProduct(ctx, "", "", normalizeFa("پیت حلبی"), null))
        // prepareImportRows uses the same index: own-export-shaped rows all update the right product.
        val map = mapOf(
            ImportFields.NAME to "نام",
            ImportFields.BARCODE to "بارکد",
            ImportFields.CODE to "کد",
        )
        val prepared = prepareImportRows(
            listOf(
                mapOf("نام" to "اسم تازه", "بارکد" to "0012345678905", "کد" to "P-00001"),
                mapOf("نام" to "پیچ شش‌گوش", "بارکد" to "999000000001", "کد" to "P-00009"),
            ),
            map,
            ctx,
        )
        assertEquals(listOf("p2", "d1"), prepared.map { it.productId })
    }

    @Test
    fun fullModeUsesPackLabelFromFileAndFallsBackToNothing() {
        val map = mapOf(ImportFields.NAME to "نام", ImportFields.PACK_LABEL to "واحد")
        val prepared = prepareImportRows(
            listOf(mapOf("نام" to "تازه", "واحد" to ""), mapOf("نام" to "دوم", "واحد" to "شانه")),
            map,
            context,
        )
        assertFalse(prepared[0].draft!!.has(ImportFields.PACK_LABEL))
        assertTrue(prepared[1].draft!!.has(ImportFields.PACK_LABEL))
        assertEquals("شانه", prepared[1].draft!!.packLabel)
    }

    @Test
    fun fullModeRowErrorsAndDedupe() {
        val map = mapOf(
            ImportFields.NAME to "نام",
            ImportFields.CODE to "کد",
            ImportFields.BARCODE to "بارکد",
            ImportFields.QUANTITY to "موجودی",
            ImportFields.BUY to "خرید",
        )
        val rows = listOf(
            mapOf("نام" to "", "کد" to "P-9"), // 0: no name
            mapOf("نام" to "الف", "موجودی" to "abc"), // 1: qty not a number
            mapOf("نام" to "ب", "موجودی" to "10000000"), // 2: over MAX_QTY
            mapOf("نام" to "ج", "خرید" to "-5"), // 3: negative amount
            mapOf("نام" to "د", "بارکد" to "123456"), // 4: ok
            mapOf("نام" to "هـ", "بارکد" to "۱۲۳۴۵۶"), // 5: same barcode (Persian digits) → duplicate
            mapOf("نام" to "و", "کد" to "P-00001"), // 6: ok (same code updates existing)
            mapOf("نام" to "ز", "کد" to "P-00001"), // 7: duplicate code
        )
        val prepared = prepareImportRows(rows, map, context, ImportMode.Full)
        assertEquals(RowAction.Error, prepared[0].action)
        assertEquals("نام کالا خالی است.", prepared[0].reason)
        assertEquals(RowAction.Error, prepared[1].action)
        assertEquals("موجودی عدد نیست.", prepared[1].reason)
        assertEquals(RowAction.Error, prepared[2].action)
        assertEquals("موجودی بیشتر از ۹٬۹۹۹٬۹۹۹ عدد نمی‌شود.", prepared[2].reason)
        assertEquals(RowAction.Error, prepared[3].action)
        assertEquals("قیمت خرید از کارخانه نمی‌تواند منفی باشد.", prepared[3].reason)
        assertEquals(RowAction.New, prepared[4].action)
        assertEquals(RowAction.Error, prepared[5].action)
        assertEquals("این ردیف تکراری است.", prepared[5].reason)
        assertEquals(RowAction.Update, prepared[6].action)
        assertEquals("p1", prepared[6].productId)
        assertEquals(RowAction.Error, prepared[7].action)
        assertEquals(listOf(2, 3, 4, 5, 6, 7, 8, 9), prepared.map { it.rowNumber })
    }

    @Test
    fun quantityWithoutLocationIsSkippedAndReported() {
        val ctx = context.copy(defaultLocationId = null)
        val map = mapOf(ImportFields.NAME to "نام", ImportFields.QUANTITY to "موجودی")
        val prepared = prepareImportRows(
            listOf(mapOf("نام" to "تازه", "موجودی" to "4"), mapOf("نام" to "بی‌موجودی", "موجودی" to "")),
            map,
            ctx,
        )
        assertTrue(prepared[0].quantitySkipped)
        assertNull(prepared[0].locationId)
        assertEquals(4, prepared[0].quantity)
        assertFalse(prepared[1].quantitySkipped)
        assertNull(prepared[1].quantity)
    }

    @Test
    fun unknownLocationCellFallsBackToNothingNotDefault() {
        // مکانِ ناموجود در فایل نباید بی‌صدا در انبار پیش‌فرض بریزد؛ مثل وب quantitySkipped می‌شود.
        val map = mapOf(ImportFields.NAME to "نام", ImportFields.QUANTITY to "موجودی", ImportFields.LOCATION to "مکان")
        val prepared = prepareImportRows(
            listOf(mapOf("نام" to "تازه", "موجودی" to "4", "مکان" to "انبار ناشناخته")),
            map,
            context,
        )
        assertNull(prepared[0].locationId)
        assertTrue(prepared[0].quantitySkipped)
    }

    @Test
    fun packSizeIsClampedToOneAndNonNumericIgnored() {
        val map = mapOf(ImportFields.NAME to "نام", ImportFields.PACK_SIZE to "کارتن")
        val prepared = prepareImportRows(
            listOf(
                mapOf("نام" to "الف", "کارتن" to "0"),
                mapOf("نام" to "ب", "کارتن" to "خراب"),
            ),
            map,
            context,
        )
        assertEquals(1, prepared[0].draft!!.packSize)
        assertTrue(prepared[0].draft!!.has(ImportFields.PACK_SIZE))
        assertFalse(prepared[1].draft!!.has(ImportFields.PACK_SIZE))
        assertNull(prepared[1].draft!!.packSize)
    }

    @Test
    fun barcodeUPCAndEANMatchEachOther() {
        // nut has 12-digit 012345678905; importing its 13-digit zero-prefixed form finds it.
        val map = mapOf(ImportFields.NAME to "نام", ImportFields.BARCODE to "بارکد", ImportFields.RETAIL to "قیمت")
        val prepared = prepareImportRows(
            listOf(mapOf("نام" to "اسم دیگر", "بارکد" to "0012345678905", "قیمت" to "350")),
            map,
            context,
        )
        assertEquals(RowAction.Update, prepared[0].action)
        assertEquals("p2", prepared[0].productId)
    }

    @Test
    fun barcodeDedupeKeyIgnoresOrderSeparatorsAndUPCForm() {
        assertEquals(barcodeDedupeKey("123 456"), barcodeDedupeKey("456,123"))
        assertEquals(barcodeDedupeKey("123456789012"), barcodeDedupeKey("0123456789012"))
        // دو بارکد جدا ≠ یکی
        assertTrue(barcodeDedupeKey("111 222") != barcodeDedupeKey("111"))
    }

    // ------------------------------------------------------------------ حالت قیمت

    @Test
    fun pricesModeOnlyTouchesPriceFieldsAndNeverCreates() {
        val map = mapOf(
            ImportFields.NAME to "نام",
            ImportFields.BRAND to "برند",
            ImportFields.CODE to "کد",
            ImportFields.RETAIL to "فروش",
            ImportFields.QUANTITY to "موجودی",
            ImportFields.PACK_SIZE to "کارتن",
        )
        val rows = listOf(
            mapOf("نام" to "پیت حلبی", "برند" to "برند الف", "فروش" to "۱۷۰۰", "موجودی" to "99", "کارتن" to "5"),
            mapOf("نام" to "کالای ناموجود", "فروش" to "100"),
            mapOf("نام" to "پیچ شش‌گوش", "فروش" to ""),
            mapOf("کد" to "P-00002", "فروش" to "۳۳۰"),
            mapOf("کد" to "P-99999", "فروش" to "100"),
            mapOf("نام" to "", "کد" to "", "فروش" to "50"),
            mapOf("نام" to "منفی", "فروش" to "-2"),
        )
        val prepared = prepareImportRows(rows, map, context, ImportMode.Prices)

        assertEquals(RowAction.Update, prepared[0].action)
        assertEquals("p1", prepared[0].productId)
        assertEquals(setOf(ImportFields.RETAIL), prepared[0].draft!!.present)
        assertEquals(1700, prepared[0].draft!!.retailPrice)
        assertNull(prepared[0].quantity)
        assertNull(prepared[0].locationId)

        assertEquals(RowAction.Missing, prepared[1].action)
        assertEquals(RowAction.Error, prepared[2].action)
        assertEquals("این ردیف قیمتی ندارد.", prepared[2].reason)

        assertEquals(RowAction.Update, prepared[3].action)
        assertEquals("p2", prepared[3].productId)
        assertEquals("پیچ شش‌گوش", prepared[3].name)
        assertEquals(330, prepared[3].draft!!.retailPrice)

        assertEquals(RowAction.Missing, prepared[4].action)
        assertEquals(RowAction.Error, prepared[5].action)
        assertEquals("این ردیف نه کد دارد نه نام.", prepared[5].reason)
        assertEquals(RowAction.Error, prepared[6].action)
        assertEquals("قیمت فروش به مشتری نمی‌تواند منفی باشد.", prepared[6].reason)
    }

    @Test
    fun pricesModeMultiplePricesInOneRowAndMissingSinglePrice() {
        val map = mapOf(
            ImportFields.NAME to "نام",
            ImportFields.BRAND to "برند",
            ImportFields.BUY to "خرید",
            ImportFields.WHOLESALE to "عمده",
        )
        val prepared = prepareImportRows(
            listOf(
                mapOf("نام" to "پیت حلبی", "برند" to "برند الف", "خرید" to "1100", "عمده" to "1600"),
                mapOf("نام" to "پیچ شش‌گوش", "خرید" to "", "عمده" to ""),
            ),
            map,
            context,
            ImportMode.Prices,
        )
        assertEquals(RowAction.Update, prepared[0].action)
        assertEquals(setOf(ImportFields.BUY, ImportFields.WHOLESALE), prepared[0].draft!!.present)
        assertEquals(1100, prepared[0].draft!!.buyPrice)
        assertEquals(1600, prepared[0].draft!!.wholesalePrice)
        assertEquals(RowAction.Error, prepared[1].action)
    }

    // ------------------------------------------------------------------ کمکی
}

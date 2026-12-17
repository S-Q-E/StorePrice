package com.storeprice.app.domain.csv

import com.storeprice.app.domain.model.Product
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogCsvTest {

    @Test
    fun `export produces utf8 bom canonical header and preserves leading zeros`() {
        val csv = CatalogCsv.encode(
            listOf(
                Product(
                    id = "1",
                    barcode = "00123",
                    name = "Молоко, 3,2%",
                    priceKzt = 1_250,
                    createdAt = 1,
                    updatedAt = 1,
                    version = 1,
                ),
                Product(
                    id = "2",
                    barcode = null,
                    name = "Хлеб \"Бородинский\"",
                    priceKzt = 300,
                    createdAt = 1,
                    updatedAt = 1,
                    version = 1,
                ),
            ),
        )

        assertTrue(csv.startsWith("\uFEFFname,barcode,price_kzt\r\n"))
        assertTrue(csv.contains("\"Молоко, 3,2%\",00123,1250\r\n"))
        assertTrue(csv.contains("\"Хлеб \"\"Бородинский\"\"\",,300\r\n"))
        val lines = csv.removePrefix("\uFEFF").split("\r\n").filter { it.isNotEmpty() }
        assertEquals(3, lines.size)
    }

    @Test
    fun `exported csv round trips through preview`() {
        val csv = CatalogCsv.encodeRows(
            listOf(
                CatalogCsvRow("Молоко 3,2%", "00123", 1_250),
                CatalogCsvRow("Хлеб", null, 300),
                CatalogCsvRow("Сыр \"Гауда\"\nнарезка", "460000000001", 2_000),
            ),
        )

        val preview = CatalogCsv.preview(csv, emptySet())

        assertTrue(preview.canApply)
        assertEquals(3, preview.totalRows)
        assertEquals(
            listOf(
                CatalogCsvRow("Молоко 3,2%", "00123", 1_250),
                CatalogCsvRow("Хлеб", null, 300),
                CatalogCsvRow("Сыр \"Гауда\" нарезка", "460000000001", 2_000),
            ),
            preview.rows,
        )
    }

    @Test
    fun `import accepts russian headers semicolon delimiter and missing barcode column`() {
        val text = "\uFEFFНазвание;Штрихкод;Цена\r\n" +
            "Кефир;00123;450\r\n" +
            "Без кода;;80\r\n"

        val preview = CatalogCsv.preview(text, emptySet())

        assertTrue(preview.canApply)
        assertEquals(
            listOf(
                CatalogCsvRow("Кефир", "00123", 450),
                CatalogCsvRow("Без кода", null, 80),
            ),
            preview.rows,
        )

        val withoutBarcodeColumn = "name,price_kzt\nСоль,50\n"
        val previewWithoutBarcode = CatalogCsv.preview(withoutBarcodeColumn, emptySet())
        assertTrue(previewWithoutBarcode.canApply)
        assertEquals(listOf(CatalogCsvRow("Соль", null, 50)), previewWithoutBarcode.rows)
    }

    @Test
    fun `import accepts quoted multiline fields and spaces in prices`() {
        val text = "\"name\",\"barcode\",\"price_kzt\"\r\n" +
            "\"Молоко\n3,2%\",\"00123\",\"1 250\"\r\n"

        val preview = CatalogCsv.preview(text, emptySet())

        assertTrue(preview.canApply)
        assertEquals(CatalogCsvRow("Молоко 3,2%", "00123", 1_250), preview.rows.single())
    }

    @Test
    fun `duplicate barcode inside file and existing catalog are reported with lines`() {
        val text = "name,barcode,price\n" +
            "Первый,00123,100\n" +
            "Второй,00123,200\n" +
            "Третий,777,300\n"

        val preview = CatalogCsv.preview(text, setOf("777"))

        assertFalse(preview.canApply)
        assertEquals(1, preview.rows.size)
        assertEquals(2, preview.errors.size)
        assertTrue(preview.errors[0].message.contains("уже встречается в файле"))
        assertTrue(preview.errors[0].message.contains("строка 2"))
        assertTrue(preview.errors[1].message.contains("уже используется в каталоге"))
        assertEquals(3, preview.totalRows)
    }

    @Test
    fun `invalid rows are reported before any import is allowed`() {
        val text = "name,barcode,price_kzt\n" +
            ",123,100\n" +
            "Товар,123,abc\n" +
            "Товар 2,123,-5\n" +
            "Товар 3,123,100000001\n"

        val preview = CatalogCsv.preview(text, emptySet())

        assertFalse(preview.canApply)
        assertTrue(preview.rows.isEmpty())
        assertEquals(4, preview.totalRows)
        val messages = preview.errors.map { it.message }
        assertTrue(messages.any { it.contains("название") })
        assertTrue(messages.any { it.contains("целым неотрицательным") })
        assertTrue(messages.any { it.contains("100 000 000") })
    }

    @Test
    fun `header errors and empty files are reported`() {
        val empty = CatalogCsv.preview("  \n", emptySet())
        assertFalse(empty.canApply)
        assertTrue(empty.errors.single().message.contains("пуст"))

        val noPrice = CatalogCsv.preview("name,barcode\nТовар,123\n", emptySet())
        assertFalse(noPrice.canApply)
        assertTrue(noPrice.errors.single().message.contains("цена"))

        val noRows = CatalogCsv.preview("name,barcode,price_kzt\n\n", emptySet())
        assertFalse(noRows.canApply)
        assertTrue(noRows.errors.single().message.contains("не содержит товаров"))

        val unclosed = CatalogCsv.preview("name,barcode,price_kzt\n\"Товар,123,100\n", emptySet())
        assertFalse(unclosed.canApply)
        assertTrue(unclosed.errors.single().message.contains("кавычка"))
    }

    @Test
    fun `too many rows fails preview`() {
        val header = "name,barcode,price_kzt\n"
        val rows = (1..(CatalogCsv.MAX_IMPORT_ROWS + 1)).joinToString("") {
            "Товар $it,,$it\n"
        }

        val preview = CatalogCsv.preview(header + rows, emptySet())

        assertFalse(preview.canApply)
        assertTrue(preview.errors.any { it.message.contains("5000") })
    }
}

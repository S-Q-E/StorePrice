package com.storeprice.app.domain.csv

import com.storeprice.app.domain.model.Product
import com.storeprice.app.domain.validation.ProductFieldError
import com.storeprice.app.domain.validation.ProductValidationResult
import com.storeprice.app.domain.validation.ProductValidator
import java.util.Locale

/** Одна строка CSV для импорта или экспорта каталога. */
data class CatalogCsvRow(
    val name: String,
    val barcode: String?,
    val priceKzt: Long,
)

/** Ошибка проверки CSV с номером физической строки в файле. */
data class CatalogCsvError(
    val line: Int,
    val message: String,
)

/**
 * Результат предварительной проверки файла.
 *
 * [rows] содержит только полностью корректные строки. Импорт разрешён, только
 * когда ошибок нет: частично применять файл запрещено.
 */
data class CatalogCsvPreview(
    val rows: List<CatalogCsvRow>,
    val errors: List<CatalogCsvError>,
    val totalRows: Int,
) {
    val canApply: Boolean get() = rows.isNotEmpty() && errors.isEmpty()
}

/**
 * CSV-формат каталога StorePrice (UTF-8).
 *
 * Экспорт пишет BOM, чтобы Excel корректно открывал кириллицу, и цитирует
 * поля по RFC 4180. Импорт принимает BOM, CRLF/LF, запятую, точку с запятой
 * и табуляцию, а также русские и английские названия колонок. Формат
 * намеренно отделён от UI и сети, чтобы позже добавить XLSX-парсер.
 */
object CatalogCsv {

    const val EXPORT_HEADER = "name,barcode,price_kzt"
    const val MAX_IMPORT_ROWS = 5_000

    private const val UTF8_BOM = '\uFEFF'

    private val NAME_HEADERS = setOf("name", "название", "наименование", "товар")
    private val BARCODE_HEADERS = setOf("barcode", "штрихкод", "шк", "код")
    private val PRICE_HEADERS = setOf(
        "price_kzt",
        "price",
        "цена",
        "цена_тенге",
        "цена_kzt",
        "цена тг",
        "цена, тг",
    )

    /** Формирует CSV активного каталога для сохранения в файл. */
    fun encode(products: List<Product>): String = encodeRows(
        products.map { CatalogCsvRow(it.name, it.barcode, it.priceKzt) },
    )

    /** Формирует CSV из уже подготовленных строк. */
    fun encodeRows(rows: List<CatalogCsvRow>): String = buildString {
        append(UTF8_BOM)
        append("name,barcode,price_kzt\r\n")
        rows.forEach { row ->
            append(escapeField(row.name))
            append(',')
            append(row.barcode?.let(::escapeField).orEmpty())
            append(',')
            append(row.priceKzt)
            append("\r\n")
        }
    }

    /**
     * Разбирает и проверяет CSV без изменения каталога.
     *
     * @param existingActiveBarcodes штрихкоды активных товаров из локального
     * каталога; сравнение регистронезависимое и без крайних пробелов.
     */
    fun preview(
        text: String,
        existingActiveBarcodes: Set<String>,
    ): CatalogCsvPreview {
        val clean = text.removePrefix(UTF8_BOM.toString())
        if (clean.isBlank()) {
            return CatalogCsvPreview(
                rows = emptyList(),
                errors = listOf(CatalogCsvError(1, "Файл пуст")),
                totalRows = 0,
            )
        }

        val delimiter = detectDelimiter(clean)
        val parsed = parseRecords(clean, delimiter)
        if (parsed.unclosedQuoteLine != null) {
            return CatalogCsvPreview(
                rows = emptyList(),
                errors = listOf(
                    CatalogCsvError(
                        parsed.unclosedQuoteLine,
                        "Незакрытая кавычка в поле CSV",
                    ),
                ),
                totalRows = 0,
            )
        }

        val records = parsed.records
        val headerIndex = records.indexOfFirst { record -> record.fields.any { it.isNotBlank() } }
        if (headerIndex < 0) {
            return CatalogCsvPreview(
                rows = emptyList(),
                errors = listOf(CatalogCsvError(1, "Файл пуст")),
                totalRows = 0,
            )
        }

        val header = records[headerIndex]
        val columns = mapColumns(header)
        if (columns.errors.isNotEmpty()) {
            return CatalogCsvPreview(emptyList(), columns.errors, totalRows = 0)
        }

        val existing = existingActiveBarcodes
            .asSequence()
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .toMutableSet()

        val seenBarcodes = mutableMapOf<String, Int>()
        val validRows = mutableListOf<CatalogCsvRow>()
        val errors = mutableListOf<CatalogCsvError>()
        var totalRows = 0

        for (record in records.drop(headerIndex + 1)) {
            if (record.fields.all { it.isBlank() }) continue
            totalRows++
            if (totalRows > MAX_IMPORT_ROWS) {
                errors += CatalogCsvError(
                    record.line,
                    "Слишком много товаров в файле: максимум $MAX_IMPORT_ROWS",
                )
                break
            }

            val rowErrors = mutableListOf<String>()
            if (
                record.fields.size > header.fields.size &&
                record.fields.drop(header.fields.size).any { it.isNotBlank() }
            ) {
                rowErrors += "Слишком много колонок в строке"
            }

            val nameInput = record.fields.getOrNull(columns.nameIndex).orEmpty()
            val priceInput = record.fields.getOrNull(columns.priceIndex).orEmpty()
            val barcodeInput = columns.barcodeIndex
                ?.let { record.fields.getOrNull(it) }
                .orEmpty()

            when (
                val validation = ProductValidator.validate(
                    nameInput = nameInput,
                    priceInput = priceInput,
                    barcodeInput = barcodeInput,
                )
            ) {
                is ProductValidationResult.Invalid -> {
                    validation.nameError?.let { rowErrors += it.message() }
                    validation.priceError?.let { rowErrors += it.message() }
                    validation.barcodeError?.let { rowErrors += it.message() }
                }

                is ProductValidationResult.Valid -> {
                    val draft = validation.draft
                    val normalizedBarcode = draft.barcode?.lowercase(Locale.ROOT)
                    if (normalizedBarcode != null) {
                        if (normalizedBarcode in existing) {
                            rowErrors += "Штрихкод «${draft.barcode}» уже используется в каталоге"
                        }
                        val firstLine = seenBarcodes[normalizedBarcode]
                        if (firstLine != null) {
                            rowErrors += "Штрихкод «${draft.barcode}» уже встречается в файле (строка $firstLine)"
                        } else {
                            seenBarcodes[normalizedBarcode] = record.line
                        }
                    }

                    if (rowErrors.isEmpty()) {
                        validRows += CatalogCsvRow(
                            name = draft.name,
                            barcode = draft.barcode,
                            priceKzt = draft.priceKzt,
                        )
                    }
                }
            }

            rowErrors.forEach { errors += CatalogCsvError(record.line, it) }
        }

        if (totalRows == 0) {
            errors += CatalogCsvError(header.line, "Файл не содержит товаров")
        }

        return CatalogCsvPreview(
            rows = validRows,
            errors = errors.sortedWith(compareBy<CatalogCsvError> { it.line }.thenBy { it.message }),
            totalRows = totalRows,
        )
    }

    private fun ProductFieldError.message(): String = when (this) {
        ProductFieldError.NAME_REQUIRED -> "Не указано название товара"
        ProductFieldError.PRICE_REQUIRED -> "Не указана цена"
        ProductFieldError.PRICE_INVALID -> "Цена должна быть целым неотрицательным числом"
        ProductFieldError.PRICE_TOO_LARGE -> "Цена не должна превышать 100 000 000 ₸"
        ProductFieldError.BARCODE_TOO_LONG -> "Штрихкод длиннее 64 символов"
        ProductFieldError.BARCODE_DUPLICATE -> "Штрихкод уже используется"
    }

    private data class MappedColumns(
        val nameIndex: Int = -1,
        val barcodeIndex: Int? = null,
        val priceIndex: Int = -1,
        val errors: List<CatalogCsvError> = emptyList(),
    )

    private fun mapColumns(header: CsvRecord): MappedColumns {
        var nameIndex = -1
        var barcodeIndex: Int? = null
        var priceIndex = -1
        val errors = mutableListOf<CatalogCsvError>()

        header.fields.forEachIndexed { index, raw ->
            val normalized = normalizeHeader(raw)
            if (normalized.isEmpty()) return@forEachIndexed
            when {
                normalized in NAME_HEADERS -> {
                    if (nameIndex >= 0) {
                        errors += CatalogCsvError(header.line, "Колонка с названием указана дважды")
                    } else {
                        nameIndex = index
                    }
                }

                normalized in BARCODE_HEADERS -> {
                    if (barcodeIndex != null) {
                        errors += CatalogCsvError(header.line, "Колонка со штрихкодом указана дважды")
                    } else {
                        barcodeIndex = index
                    }
                }

                normalized in PRICE_HEADERS -> {
                    if (priceIndex >= 0) {
                        errors += CatalogCsvError(header.line, "Колонка с ценой указана дважды")
                    } else {
                        priceIndex = index
                    }
                }
            }
        }

        if (errors.isEmpty() && (nameIndex < 0 || priceIndex < 0)) {
            errors += CatalogCsvError(
                header.line,
                "В заголовке не найдены обязательные колонки: название (name) и цена (price_kzt)",
            )
        }
        return MappedColumns(nameIndex, barcodeIndex, priceIndex, errors)
    }

    private fun normalizeHeader(raw: String): String =
        raw.removePrefix(UTF8_BOM.toString())
            .trim()
            .lowercase(Locale.ROOT)
            .replace(Regex("\\s+"), " ")

    private fun detectDelimiter(text: String): Char {
        val counts = mapOf(',' to 0, ';' to 0, '\t' to 0).toMutableMap()
        var inQuotes = false
        var index = 0
        while (index < text.length) {
            val char = text[index]
            if (char == '"') {
                if (inQuotes && index + 1 < text.length && text[index + 1] == '"') {
                    index += 2
                    continue
                }
                inQuotes = !inQuotes
            } else if (!inQuotes) {
                if (char == '\n' || char == '\r') break
                counts[char]?.let { counts[char] = it + 1 }
            }
            index++
        }
        return counts.maxByOrNull { it.value }?.takeIf { it.value > 0 }?.key ?: ','
    }

    private data class CsvRecord(
        val line: Int,
        val fields: List<String>,
    )

    private data class CsvParseResult(
        val records: List<CsvRecord>,
        val unclosedQuoteLine: Int? = null,
    )

    private fun parseRecords(text: String, delimiter: Char): CsvParseResult {
        val records = mutableListOf<CsvRecord>()
        val fields = mutableListOf<String>()
        val field = StringBuilder()
        var index = 0
        var line = 1
        var recordStartLine = 1
        var inQuotes = false
        var fieldStarted = false
        var closedQuote = false

        fun finishField() {
            fields += field.toString()
            field.clear()
            fieldStarted = false
            closedQuote = false
        }

        fun finishRecord() {
            finishField()
            records += CsvRecord(recordStartLine, fields.toList())
            fields.clear()
        }

        while (index < text.length) {
            val char = text[index]
            if (inQuotes) {
                if (char == '"') {
                    if (index + 1 < text.length && text[index + 1] == '"') {
                        field.append('"')
                        index += 2
                        continue
                    }
                    inQuotes = false
                    closedQuote = true
                    index++
                    continue
                }
                if (char == '\n') line++
                field.append(char)
                index++
                continue
            }

            when {
                closedQuote && char == delimiter -> {
                    finishField()
                    index++
                }

                closedQuote && (char == '\r' || char == '\n') -> {
                    finishRecord()
                    index = consumeNewline(text, index)
                    line++
                    recordStartLine = line
                }

                closedQuote && char.isWhitespace() -> {
                    index++
                }

                closedQuote -> {
                    // Текст после закрывающей кавычки — некорректный CSV; сохраняем
                    // его в поле, чтобы проверка значения сообщила об ошибке.
                    field.append(char)
                    closedQuote = false
                    index++
                }

                char == '"' && field.isEmpty() && !fieldStarted -> {
                    inQuotes = true
                    fieldStarted = true
                    index++
                }

                char == delimiter -> {
                    finishField()
                    index++
                }

                char == '\r' || char == '\n' -> {
                    finishRecord()
                    index = consumeNewline(text, index)
                    line++
                    recordStartLine = line
                }

                else -> {
                    field.append(char)
                    fieldStarted = true
                    index++
                }
            }
        }

        if (inQuotes) {
            return CsvParseResult(records, unclosedQuoteLine = recordStartLine)
        }
        if (fieldStarted || field.isNotEmpty() || fields.isNotEmpty() || closedQuote) {
            finishRecord()
        }
        return CsvParseResult(records)
    }

    private fun consumeNewline(text: String, index: Int): Int =
        if (text[index] == '\r' && index + 1 < text.length && text[index + 1] == '\n') {
            index + 2
        } else {
            index + 1
        }

    private fun escapeField(value: String): String {
        val needsQuotes = value.any { it == ',' || it == '"' || it == '\r' || it == '\n' } ||
            value.isNotEmpty() && (value.first().isWhitespace() || value.last().isWhitespace())
        if (!needsQuotes) return value
        return buildString {
            append('"')
            value.forEach { char ->
                if (char == '"') append('"')
                append(char)
            }
            append('"')
        }
    }
}

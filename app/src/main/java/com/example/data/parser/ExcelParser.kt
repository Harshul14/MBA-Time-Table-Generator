package com.example.data.parser

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.data.local.TimetableEntry
import com.example.domain.AttendanceCalculator
import com.example.utils.DateUtils
import org.apache.poi.openxml4j.opc.OPCPackage
import org.apache.poi.openxml4j.opc.PackageAccess
import org.apache.poi.poifs.filesystem.FileMagic
import org.apache.poi.ss.usermodel.Cell
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.DateUtil
import org.apache.poi.ss.usermodel.FormulaEvaluator
import org.apache.poi.ss.usermodel.Row
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.ss.usermodel.WorkbookFactory
import org.apache.poi.xssf.eventusermodel.XSSFReader
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.XMLReader
import org.xml.sax.helpers.DefaultHandler
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import javax.xml.parsers.SAXParserFactory
import kotlin.math.roundToInt

object ExcelParser {

    private const val TAG = "ExcelParser"
    private const val PREVIEW_ROW_LIMIT = 25

    private fun logD(msg: String) {
        try { Log.d(TAG, msg) } catch (_: RuntimeException) { }
    }

    private fun logE(msg: String, t: Throwable) {
        try { Log.e(TAG, msg, t) } catch (_: RuntimeException) { }
    }

    /**
     * ─────────────────────────────────────────────────────────────────────────
     * DIVISION CONFIGURATION — THE ONLY PLACE YOU NEED TO CHANGE
     * ─────────────────────────────────────────────────────────────────────────
     * Change this letter to switch the entire app to a different division.
     * Valid values: "A", "B", "C", "D", "E" (must match what is in the Excel).
     * ─────────────────────────────────────────────────────────────────────────
     */
    const val DEFAULT_DIVISION = "A"

    /**
     * Result returned from all parse entry-points.
     * @param entries Filtered timetable entries for the selected division.
     * @param detectedTrimester Human-readable label e.g. "Trim II", "Trim IV".
     * @param availableDivisions All unique division letters found in the workbook (e.g. ["A","B","C"]).
     */
    data class ParseResult(
        val entries: List<TimetableEntry>,
        val detectedTrimester: String,
        val availableDivisions: List<String>
    )

    private data class CellData(
        val text: String,
        val numericValue: Double? = null,
        val isNumeric: Boolean = false,
        val isDateFormatted: Boolean = false
    )

    private class StopParsingException : SAXException("Preview row limit reached")

    // ─────────────────────────────────────────────────────────────
    // Public entry-points
    // ─────────────────────────────────────────────────────────────

    fun parseExcelFile(
        context: Context,
        uri: Uri,
        fileId: Int,
        selectedDivision: String = DEFAULT_DIVISION
    ): ParseResult {
        val inputStream: InputStream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Could not open input stream from Uri: $uri")
        return inputStream.use { parseExcelStream(it, fileId, selectedDivision) }
    }

    fun parseExcelFile(
        file: File,
        fileId: Int,
        selectedDivision: String = DEFAULT_DIVISION
    ): ParseResult {
        if (!file.exists() || file.length() == 0L)
            throw IllegalArgumentException("File does not exist or is empty: ${file.absolutePath}")

        val magic = FileInputStream(file).use { fis ->
            FileMagic.valueOf(BufferedInputStream(fis, 16))
        }
        return if (magic == FileMagic.OOXML) {
            OPCPackage.open(file, PackageAccess.READ).use { pkg ->
                parseXlsxPackage(pkg, fileId, selectedDivision)
            }
        } else {
            FileInputStream(file).use { fis ->
                parseLegacyWorkbookStream(fis, fileId, selectedDivision)
            }
        }
    }

    fun parseExcelStream(
        inputStream: InputStream,
        fileId: Int,
        selectedDivision: String = DEFAULT_DIVISION
    ): ParseResult {
        val buffered = BufferedInputStream(inputStream)
        return try {
            val magic = FileMagic.valueOf(buffered)
            if (magic == FileMagic.OOXML) {
                OPCPackage.open(buffered).use { pkg ->
                    parseXlsxPackage(pkg, fileId, selectedDivision)
                }
            } else {
                parseLegacyWorkbookStream(buffered, fileId, selectedDivision)
            }
        } catch (e: Exception) {
            logE("Error parsing workbook", e)
            throw e
        } finally {
            try { buffered.close() } catch (_: Exception) { }
        }
    }

    /**
     * Scans the workbook (without filtering) and returns all unique division letters found.
     * Useful for populating a division selector before the user chooses one.
     */
    fun getAvailableDivisions(inputStream: InputStream): List<String> {
        val divisions = mutableSetOf<String>()
        val buffered = BufferedInputStream(inputStream)
        try {
            val magic = FileMagic.valueOf(buffered)
            if (magic == FileMagic.OOXML) {
                OPCPackage.open(buffered).use { pkg ->
                    val reader = XSSFReader(pkg)
                    val sharedStrings = readSharedStrings(reader)
                    val styles = readStyles(reader)
                    val previews = collectXlsxPreviews(reader, sharedStrings, styles)
                    val selectedIndices = selectTargetSheetIndices(previews)

                    val sheetsIter = reader.sheetsData as XSSFReader.SheetIterator
                    var sheetIdx = 0
                    while (sheetsIter.hasNext()) {
                        sheetsIter.next().use { sheetStream ->
                            if (sheetIdx in selectedIndices) {
                                var divCol: Int? = null
                                streamXlsxSheet(sheetStream, sharedStrings, styles) { _, row ->
                                    if (divCol == null) {
                                        if (isHeaderRow(row)) {
                                            divCol = findDivColInRow(row)
                                        }
                                    } else {
                                        val col = divCol ?: return@streamXlsxSheet
                                        val normalized = normalizeDiv(row[col]?.text.orEmpty())
                                        if (normalized.isNotEmpty()) divisions.add(normalized)
                                    }
                                }
                            }
                        }
                        sheetIdx++
                    }
                }
            } else {
                val workbook = WorkbookFactory.create(buffered)
                val evaluator = workbook.creationHelper.createFormulaEvaluator()
                val sheetCount = workbook.numberOfSheets
                val previews = (0 until sheetCount).map { idx ->
                    val sheet = workbook.getSheetAt(idx)
                    SheetPreview(idx, sheet.sheetName, extractPreviewRows(sheet, evaluator))
                }
                val selectedIndices = selectTargetSheetIndices(previews)
                for (idx in selectedIndices) {
                    val sheet = workbook.getSheetAt(idx)
                    val divCol = findDivCol(sheet, evaluator) ?: continue
                    val rowIterator = sheet.rowIterator()
                    var headerPassed = false
                    while (rowIterator.hasNext()) {
                        val row = rowIterator.next()
                        if (!headerPassed) {
                            if (isHeaderRow(row, evaluator)) headerPassed = true
                            continue
                        }
                        val normalized = normalizeDiv(getCellValueAsString(row.getCell(divCol), evaluator))
                        if (normalized.isNotEmpty()) divisions.add(normalized)
                    }
                }
                workbook.close()
            }
        } catch (e: Exception) {
            logE("Error scanning divisions", e)
        } finally {
            try { buffered.close() } catch (_: Exception) { }
        }
        return divisions.sorted()
    }

    // ─────────────────────────────────────────────────────────────
    // Streaming XLSX implementation (SAX — low memory footprint)
    // ─────────────────────────────────────────────────────────────

    private data class SheetPreview(
        val index: Int,
        val sheetName: String,
        val rows: List<Map<Int, CellData>>
    )

    private class StylesInfo(
        private val customFormats: Map<Int, String>,
        private val cellXfsNumFmtIds: List<Int>
    ) {
        fun isDateStyle(styleIdx: Int): Boolean {
            if (styleIdx < 0 || styleIdx >= cellXfsNumFmtIds.size) return false
            val numFmtId = cellXfsNumFmtIds[styleIdx]
            val formatCode = customFormats[numFmtId]
            return DateUtil.isADateFormat(numFmtId, formatCode)
        }
    }

    private fun parseXlsxPackage(
        pkg: OPCPackage,
        fileId: Int,
        selectedDivision: String
    ): ParseResult {
        val reader = XSSFReader(pkg)
        val sharedStrings = readSharedStrings(reader)
        val styles = readStyles(reader)

        // Pass 1: Read only up to PREVIEW_ROW_LIMIT rows per sheet to identify target sheets & trimester
        val previews = collectXlsxPreviews(reader, sharedStrings, styles)
        val selectedIndices = selectTargetSheetIndices(previews)
        logD("Parsing OOXML workbook with ${previews.size} sheet(s), selected=${selectedIndices.size} for Division '$selectedDivision'…")

        var detectedTrimester = "Trim (Auto)"
        previews.firstOrNull { it.index in selectedIndices }?.let { first ->
            val label = detectTrimesterLabelFromRows(first.sheetName, first.rows)
            if (label != "Trim (Auto)") detectedTrimester = label
        }

        // Pass 2: Stream only selected sheets row-by-row without keeping sheets in memory
        val entries = mutableListOf<TimetableEntry>()
        val allDivisions = mutableSetOf<String>()
        val sheetsIter = reader.sheetsData as XSSFReader.SheetIterator
        var sheetIdx = 0
        while (sheetsIter.hasNext()) {
            sheetsIter.next().use { sheetStream ->
                val sheetName = sheetsIter.sheetName
                if (sheetIdx in selectedIndices) {
                    val parser = SheetRowParser(sheetName, fileId, selectedDivision)
                    streamXlsxSheet(sheetStream, sharedStrings, styles) { _, row ->
                        parser.onRow(row)
                    }
                    val (sheetEntries, sheetDivisions) = parser.finish()
                    entries.addAll(sheetEntries)
                    allDivisions.addAll(sheetDivisions)
                }
            }
            sheetIdx++
        }

        val result = ParseResult(
            entries = entries
                .distinctBy { "${it.date}_${it.slot1}_${it.slot2}_${it.slot3}" }
                .sortedBy { it.date },
            detectedTrimester = detectedTrimester,
            availableDivisions = allDivisions.sorted()
        )
        logD("ParseResult: trimester='${result.detectedTrimester}', divisions=${result.availableDivisions}, entries=${result.entries.size}")
        return result
    }

    private fun parseLegacyWorkbookStream(
        inputStream: InputStream,
        fileId: Int,
        selectedDivision: String
    ): ParseResult {
        val entries = mutableListOf<TimetableEntry>()
        var detectedTrimester = "Trim (Auto)"
        val allDivisions = mutableSetOf<String>()

        val workbook = WorkbookFactory.create(inputStream)
        try {
            val evaluator = workbook.creationHelper.createFormulaEvaluator()
            val sheetCount = workbook.numberOfSheets
            logD("Parsing legacy workbook with $sheetCount sheet(s) for Division '$selectedDivision'…")

            val previews = (0 until sheetCount).map { idx ->
                val sheet = workbook.getSheetAt(idx)
                SheetPreview(idx, sheet.sheetName, extractPreviewRows(sheet, evaluator))
            }
            val selectedIndices = selectTargetSheetIndices(previews)

            previews.firstOrNull { it.index in selectedIndices }?.let { first ->
                val label = detectTrimesterLabelFromRows(first.sheetName, first.rows)
                if (label != "Trim (Auto)") detectedTrimester = label
            }

            for (idx in selectedIndices) {
                val sheet = workbook.getSheetAt(idx)
                val parser = SheetRowParser(sheet.sheetName, fileId, selectedDivision)
                val rowIterator = sheet.rowIterator()
                while (rowIterator.hasNext()) {
                    parser.onRow(rowToCellMap(rowIterator.next(), evaluator))
                }
                val (sheetEntries, sheetDivisions) = parser.finish()
                entries.addAll(sheetEntries)
                allDivisions.addAll(sheetDivisions)
            }
        } finally {
            try { workbook.close() } catch (_: Exception) { }
        }

        val result = ParseResult(
            entries = entries
                .distinctBy { "${it.date}_${it.slot1}_${it.slot2}_${it.slot3}" }
                .sortedBy { it.date },
            detectedTrimester = detectedTrimester,
            availableDivisions = allDivisions.sorted()
        )
        logD("ParseResult: trimester='${result.detectedTrimester}', divisions=${result.availableDivisions}, entries=${result.entries.size}")
        return result
    }

    private fun newSaxReader(): XMLReader {
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        return factory.newSAXParser().xmlReader
    }

    private fun readSharedStrings(reader: XSSFReader): List<String> {
        val stream = try {
            reader.sharedStringsData
        } catch (_: Exception) {
            null
        } ?: return emptyList()

        val strings = ArrayList<String>()
        stream.use { input ->
            val xmlReader = newSaxReader()
            xmlReader.contentHandler = object : DefaultHandler() {
                private val currentText = StringBuilder()
                private var inSi = false
                private var inT = false
                private var inPhonetic = false

                override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                    when (localName ?: qName) {
                        "si" -> {
                            inSi = true
                            currentText.setLength(0)
                        }
                        "rPh" -> inPhonetic = true
                        "t" -> if (inSi && !inPhonetic) inT = true
                    }
                }

                override fun characters(ch: CharArray, start: Int, length: Int) {
                    if (inT) currentText.append(ch, start, length)
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    when (localName ?: qName) {
                        "t" -> inT = false
                        "rPh" -> inPhonetic = false
                        "si" -> {
                            if (inSi) strings.add(currentText.toString())
                            inSi = false
                        }
                    }
                }
            }
            xmlReader.parse(InputSource(input))
        }
        return strings
    }

    private fun readStyles(reader: XSSFReader): StylesInfo {
        val stream = try {
            reader.stylesData
        } catch (_: Exception) {
            null
        } ?: return StylesInfo(emptyMap(), emptyList())

        val customFormats = HashMap<Int, String>()
        val cellXfs = ArrayList<Int>()
        stream.use { input ->
            val xmlReader = newSaxReader()
            xmlReader.contentHandler = object : DefaultHandler() {
                private var inCellXfs = false

                override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                    val name = localName ?: qName
                    when (name) {
                        "numFmt" -> {
                            val id = attributes?.getValue("numFmtId")?.toIntOrNull()
                            val code = attributes?.getValue("formatCode")
                            if (id != null && code != null) customFormats[id] = code
                        }
                        "cellXfs" -> inCellXfs = true
                        "xf" -> if (inCellXfs) {
                            val numFmtId = attributes?.getValue("numFmtId")?.toIntOrNull() ?: 0
                            cellXfs.add(numFmtId)
                        }
                    }
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    if ((localName ?: qName) == "cellXfs") inCellXfs = false
                }
            }
            xmlReader.parse(InputSource(input))
        }
        return StylesInfo(customFormats, cellXfs)
    }

    private fun collectXlsxPreviews(
        reader: XSSFReader,
        sharedStrings: List<String>,
        styles: StylesInfo
    ): List<SheetPreview> {
        val previews = mutableListOf<SheetPreview>()
        val sheetsIter = reader.sheetsData as XSSFReader.SheetIterator
        var idx = 0
        while (sheetsIter.hasNext()) {
            sheetsIter.next().use { sheetStream ->
                val name = sheetsIter.sheetName
                val rows = mutableListOf<Map<Int, CellData>>()
                try {
                    streamXlsxSheet(sheetStream, sharedStrings, styles, maxRows = PREVIEW_ROW_LIMIT) { _, row ->
                        rows.add(row)
                    }
                } catch (_: StopParsingException) {
                    // Expected once PREVIEW_ROW_LIMIT rows are read
                }
                previews.add(SheetPreview(idx, name, rows))
            }
            idx++
        }
        return previews
    }

    private fun streamXlsxSheet(
        sheetStream: InputStream,
        sharedStrings: List<String>,
        styles: StylesInfo,
        maxRows: Int? = null,
        onRow: (rowIdx: Int, row: Map<Int, CellData>) -> Unit
    ) {
        val xmlReader = newSaxReader()
        xmlReader.contentHandler = object : DefaultHandler() {
            private var currentRowIdx = -1
            private var rowsSeen = 0
            private var currentRow = HashMap<Int, CellData>()
            private var currentColIdx = -1
            private var cellType = "n"
            private var styleIdx = -1
            private var inCell = false
            private var inValue = false
            private var inInlineStr = false
            private var inInlineText = false
            private val valueBuf = StringBuilder()

            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                when (localName ?: qName) {
                    "row" -> {
                        val rAttr = attributes?.getValue("r")?.toIntOrNull()
                        currentRowIdx = if (rAttr != null) rAttr - 1 else currentRowIdx + 1
                        if (maxRows != null && rowsSeen >= maxRows) {
                            throw StopParsingException()
                        }
                        currentRow = HashMap()
                        currentColIdx = -1
                    }
                    "c" -> {
                        inCell = true
                        val ref = attributes?.getValue("r")
                        currentColIdx = if (ref != null) parseColumnIndex(ref) else currentColIdx + 1
                        cellType = attributes?.getValue("t") ?: "n"
                        styleIdx = attributes?.getValue("s")?.toIntOrNull() ?: -1
                        valueBuf.setLength(0)
                    }
                    "v" -> if (inCell) inValue = true
                    "is" -> if (inCell) inInlineStr = true
                    "t" -> if (inCell && inInlineStr) inInlineText = true
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (inValue || inInlineText) {
                    valueBuf.append(ch, start, length)
                }
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                when (localName ?: qName) {
                    "v" -> inValue = false
                    "t" -> inInlineText = false
                    "is" -> inInlineStr = false
                    "c" -> {
                        if (inCell && currentColIdx >= 0) {
                            val raw = valueBuf.toString()
                            val cellData = buildCellData(cellType, styleIdx, raw, sharedStrings, styles)
                            if (cellData != null) {
                                currentRow[currentColIdx] = cellData
                            }
                        }
                        inCell = false
                    }
                    "row" -> {
                        rowsSeen++
                        onRow(currentRowIdx, currentRow)
                    }
                }
            }
        }
        xmlReader.parse(InputSource(sheetStream))
    }

    private fun parseColumnIndex(cellRef: String): Int {
        var col = 0
        for (ch in cellRef) {
            if (ch in 'A'..'Z') {
                col = col * 26 + (ch - 'A' + 1)
            } else if (ch in 'a'..'z') {
                col = col * 26 + (ch - 'a' + 1)
            } else {
                break
            }
        }
        return col - 1
    }

    private fun buildCellData(
        cellType: String,
        styleIdx: Int,
        raw: String,
        sharedStrings: List<String>,
        styles: StylesInfo
    ): CellData? {
        return when (cellType) {
            "s" -> {
                val idx = raw.trim().toIntOrNull() ?: return null
                val str = if (idx in sharedStrings.indices) sharedStrings[idx] else ""
                CellData(text = str)
            }
            "inlineStr", "str" -> CellData(text = raw)
            "b" -> CellData(text = if (raw.trim() == "1" || raw.trim().equals("true", ignoreCase = true)) "true" else "false")
            "e" -> CellData(text = "")
            else -> {
                val trimmed = raw.trim()
                if (trimmed.isEmpty()) return null
                val num = trimmed.toDoubleOrNull()
                if (num != null) {
                    val isDate = styles.isDateStyle(styleIdx)
                    val text = if (isDate) {
                        formatExcelDate(num) ?: formatNumber(num)
                    } else {
                        formatNumber(num)
                    }
                    CellData(text = text, numericValue = num, isNumeric = true, isDateFormatted = isDate)
                } else {
                    CellData(text = raw)
                }
            }
        }
    }

    private fun formatExcelDate(numericValue: Double): String? {
        return try {
            SimpleDateFormat("yyyy-MM-dd", Locale.US).format(DateUtil.getJavaDate(numericValue))
        } catch (_: Exception) {
            null
        }
    }

    private fun formatNumber(num: Double): String {
        return if (num == num.toInt().toDouble()) num.toInt().toString() else num.toString()
    }

    // ─────────────────────────────────────────────────────────────
    // Sheet identification helpers
    // ─────────────────────────────────────────────────────────────

    private fun selectTargetSheetIndices(previews: List<SheetPreview>): Set<Int> {
        val target = previews
            .filter { isBatch17AnyTrimSheet(it.sheetName, it.rows) }
            .also { list -> list.forEach { logD("Target sheet: '${it.sheetName}'") } }

        val chosen = target.ifEmpty {
            logD("No Batch 17 sheet found. Falling back to header scan…")
            previews
                .filter { hasScheduleHeaders(it.rows) }
                .ifEmpty { previews }
        }
        return chosen.map { it.index }.toSet()
    }

    private fun isBatch17AnyTrimSheet(sheetName: String, previewRows: List<Map<Int, CellData>>): Boolean {
        val clean = sheetName.uppercase(Locale.US).replace(Regex("[^A-Z0-9]"), " ")
        val has17 = clean.contains("17") || clean.contains("B17") || clean.contains("BATCH 17")

        if (has17 && (clean.contains("TRIM") || clean.contains("TRI") || clean.contains("MBA"))) return true
        if (has17) return true

        return checkRowsForBatch17(previewRows)
    }

    private fun checkRowsForBatch17(rows: List<Map<Int, CellData>>): Boolean {
        for (r in 0 until minOf(rows.size, 10)) {
            val row = rows[r]
            for ((col, cell) in row) {
                if (col >= 20) continue
                val txt = cell.text.uppercase(Locale.US)
                if ((txt.contains("BATCH 17") || txt.contains("B17") || txt.contains("BATCH-17")) &&
                    (txt.contains("TRIM") || txt.contains("TRI"))
                ) return true
            }
        }
        return false
    }

    // ─────────────────────────────────────────────────────────────
    // Trimester detection
    // ─────────────────────────────────────────────────────────────

    /**
     * Detects which trimester (I–VI) is referenced in the sheet name or its first 10 rows.
     * Longer Roman numerals are checked before shorter ones to avoid mis-matches (VI before V, IV before I, etc.).
     */
    fun detectTrimesterLabel(sheetName: String, sheet: Sheet): String {
        val rows = extractPreviewRows(sheet, null, maxRows = 10)
        return detectTrimesterLabelFromRows(sheetName, rows)
    }

    private fun detectTrimesterLabelFromRows(sheetName: String, rows: List<Map<Int, CellData>>): String {
        val textParts = mutableListOf(sheetName)
        val maxRows = minOf(rows.size, 10)
        for (r in 0 until maxRows) {
            val row = rows[r]
            for ((col, cell) in row) {
                if (col >= 20) continue
                val txt = cell.text
                if (txt.isNotBlank()) textParts.add(txt)
            }
        }
        val combined = textParts.joinToString(" ")
            .uppercase(Locale.US)
            .replace(Regex("[^A-Z0-9 ]"), " ")

        return when {
            Regex("TRIM\\s*VI|TRIMESTER\\s*VI|TRIM\\s*6|\\bT\\s*6\\b").containsMatchIn(combined) -> "Trim VI"
            Regex("TRIM\\s*IV|TRIMESTER\\s*IV|TRIM\\s*4|\\bT\\s*4\\b").containsMatchIn(combined) -> "Trim IV"
            Regex("TRIM\\s*V\\b|TRIMESTER\\s*V\\b|TRIM\\s*5|\\bT\\s*5\\b").containsMatchIn(combined) -> "Trim V"
            Regex("TRIM\\s*III|TRIMESTER\\s*III|TRIM\\s*3|\\bT\\s*3\\b").containsMatchIn(combined) -> "Trim III"
            Regex("TRIM\\s*II\\b|TRIMESTER\\s*II\\b|TRIM\\s*2|\\bT\\s*2\\b").containsMatchIn(combined) -> "Trim II"
            Regex("TRIM\\s*I\\b|TRIMESTER\\s*I\\b|TRIM\\s*1|\\bT\\s*1\\b").containsMatchIn(combined) -> "Trim I"
            else -> "Trim (Auto)"
        }
    }

    private fun hasScheduleHeaders(rows: List<Map<Int, CellData>>): Boolean {
        for (r in 0 until minOf(rows.size, PREVIEW_ROW_LIMIT)) {
            if (isHeaderRow(rows[r])) return true
        }
        return false
    }

    // ─────────────────────────────────────────────────────────────
    // Streaming sheet row parser
    // ─────────────────────────────────────────────────────────────

    private class SheetRowParser(
        private val sheetName: String,
        private val fileId: Int,
        private val selectedDivision: String
    ) {
        private val entries = mutableListOf<TimetableEntry>()
        private val seenDivisions = mutableSetOf<String>()

        private var headerFound = false
        private var dayCol = -1
        private var dateCol = -1
        private var roomCol = -1
        private var divCol = -1
        private var slot1Col = -1
        private var slot2Col = -1
        private var slot3Col = -1
        private var slot4Col = -1
        private var slot5Col = -1

        private var lastSeenDay = ""
        private var lastSeenDate: String? = null

        private val preHeaderRows = mutableListOf<Map<Int, CellData>>()
        private val trackerColToSubject = LinkedHashMap<Int, String>()
        private val normalizedSubjectToCol = HashMap<String, Int>()
        private val prevSheetCountsByDiv = HashMap<String, MutableMap<Int, Int>>()
        private val effectiveCountsByDiv = HashMap<String, MutableMap<Int, Int>>()

        fun onRow(row: Map<Int, CellData>) {
            if (!headerFound) {
                if (!isHeaderRow(row)) {
                    if (row.isNotEmpty()) preHeaderRows.add(row)
                    return
                }
                headerFound = true
                for ((colIdx, cell) in row) {
                    val cellText = cell.text.trim().uppercase(Locale.US)
                    if (cellText.isEmpty()) continue
                    if (cellText.contains("MIN") || cellText.contains("BREAK") ||
                        cellText.contains("INTERVAL") || cellText.contains("LUNCH")) continue

                    when {
                        cellText.contains("DAY") -> dayCol = colIdx
                        cellText.contains("DATE") || cellText.contains("DT") -> dateCol = colIdx
                        cellText.contains("ROOM") || cellText.contains("RM NO") ||
                            cellText.contains("RM.") || cellText.contains("CLASS") ||
                            cellText.contains("HALL") -> roomCol = colIdx
                        cellText.contains("DIV") || cellText.contains("DIVISION") ||
                            cellText.contains("SEC") || cellText.contains("SECTION") -> divCol = colIdx
                        cellText.contains("8:30") || cellText.contains("8.30") ||
                            cellText.contains("08:30") || cellText.contains("08.30") ||
                            (cellText.contains("SLOT") && cellText.contains("1")) -> slot1Col = colIdx
                        cellText.contains("10:15") || cellText.contains("10.15") ||
                            (cellText.contains("SLOT") && cellText.contains("2")) -> slot2Col = colIdx
                        cellText.contains("12:00") || cellText.contains("12.00") ||
                            cellText.contains("12-") || cellText.contains("12.0") ||
                            (cellText.contains("SLOT") && cellText.contains("3")) -> slot3Col = colIdx
                        cellText.contains("14:15") || cellText.contains("14.15") ||
                            cellText.contains("2:15") || cellText.contains("2.15") ||
                            (cellText.contains("SLOT") && cellText.contains("4")) -> slot4Col = colIdx
                        cellText.contains("16:00") || cellText.contains("16.00") ||
                            cellText.contains("4:00") || cellText.contains("4.00") ||
                            (cellText.contains("SLOT") && cellText.contains("5")) -> slot5Col = colIdx
                    }
                }

                val rightmostSlotCol = listOf(slot1Col, slot2Col, slot3Col, slot4Col, slot5Col)
                    .filter { it >= 0 }
                    .maxOrNull()
                    ?: listOf(dayCol, dateCol, roomCol, divCol).maxOrNull()
                    ?: -1

                fun registerTrackerHeaders(candidateRow: Map<Int, CellData>) {
                    for ((colIdx, cell) in candidateRow.entries.sortedBy { it.key }) {
                        if (colIdx <= rightmostSlotCol) continue
                        val cleaned = AttendanceCalculator.cleanSubjectName(cell.text)
                        if (cleaned.isEmpty() || cleaned.toDoubleOrNull() != null) continue
                        trackerColToSubject[colIdx] = cleaned
                        normalizedSubjectToCol[AttendanceCalculator.normalizeSubjectKey(cleaned)] = colIdx
                    }
                }

                for (preRow in preHeaderRows) {
                    registerTrackerHeaders(preRow)
                }
                registerTrackerHeaders(row)
                preHeaderRows.clear()
                return
            }

            if (dayCol == -1 || dateCol == -1 || divCol == -1) return

            val dayVal = row[dayCol]?.text?.trim().orEmpty()
            val dateCell = row[dateCol]
            val rawDateVal = dateCell?.text?.trim().orEmpty()

            var normalizedDate: String? = null
            if (dateCell != null && dateCell.isNumeric && dateCell.isDateFormatted && dateCell.numericValue != null) {
                normalizedDate = formatExcelDate(dateCell.numericValue)
            }
            if (normalizedDate == null && dateCell != null && dateCell.isNumeric && dateCell.numericValue != null) {
                try {
                    if (DateUtil.isValidExcelDate(dateCell.numericValue)) {
                        normalizedDate = formatExcelDate(dateCell.numericValue)
                    }
                } catch (_: Exception) { }
            }
            if (normalizedDate == null && rawDateVal.isNotEmpty()) {
                normalizedDate = DateUtils.normalizeDate(rawDateVal)
            }

            if (normalizedDate != null) {
                lastSeenDate = normalizedDate
                lastSeenDay = if (dayVal.isNotEmpty()) dayVal else DateUtils.getDayOfWeekName(normalizedDate)
            } else if (dayVal.isNotEmpty()) {
                lastSeenDay = dayVal
            }

            val effectiveDate = normalizedDate ?: lastSeenDate
            val effectiveDay = if (dayVal.isNotEmpty()) dayVal else lastSeenDay

            val divVal = row[divCol]?.text?.trim().orEmpty()
            val normalized = normalizeDiv(divVal)
            if (normalized.isNotEmpty()) seenDivisions.add(normalized)

            if (effectiveDate == null) return
            if (!matchesDivision(divVal, selectedDivision)) return

            val roomNo = (if (roomCol != -1) row[roomCol]?.text?.trim().orEmpty() else "").ifEmpty { "TBA" }

            fun slot(col: Int) = if (col != -1) row[col]?.text?.trim().orEmpty() else ""
            val finalSlot1 = slot(slot1Col).ifEmpty { "Free Slot" }
            val finalSlot2 = slot(slot2Col).ifEmpty { "Free Slot" }
            val finalSlot3 = slot(slot3Col).ifEmpty { "Free Slot" }
            val finalSlot4 = slot(slot4Col).ifEmpty { "Free Slot" }
            val finalSlot5 = slot(slot5Col).ifEmpty { "Free Slot" }

            if (effectiveDay.isEmpty() && finalSlot1 == "Free Slot" && finalSlot2 == "Free Slot" && finalSlot3 == "Free Slot") return

            val slotSessions = resolveSessionNumbers(
                divKey = normalized.ifEmpty { selectedDivision.trim().uppercase(Locale.US) },
                slots = listOf(finalSlot1, finalSlot2, finalSlot3, finalSlot4, finalSlot5),
                row = row
            )

            entries.add(
                TimetableEntry(
                    fileId = fileId,
                    day = if (effectiveDay.isEmpty()) DateUtils.getDayOfWeekName(effectiveDate) else effectiveDay,
                    date = effectiveDate,
                    roomNo = roomNo,
                    div = "Division ${selectedDivision.uppercase(Locale.US)}",
                    slot1 = finalSlot1,
                    slot2 = finalSlot2,
                    slot3 = finalSlot3,
                    slot4 = finalSlot4,
                    slot5 = finalSlot5,
                    slot1Session = slotSessions[0],
                    slot2Session = slotSessions[1],
                    slot3Session = slotSessions[2],
                    slot4Session = slotSessions[3],
                    slot5Session = slotSessions[4]
                )
            )
        }

        private fun resolveSessionNumbers(
            divKey: String,
            slots: List<String>,
            row: Map<Int, CellData>
        ): List<Int?> {
            if (trackerColToSubject.isEmpty()) return List(5) { null }

            val prevSheet = prevSheetCountsByDiv.getOrPut(divKey) { HashMap() }
            val effectiveCounts = effectiveCountsByDiv.getOrPut(divKey) { HashMap() }
            val result = arrayOfNulls<Int>(5)

            fun readIntCell(cell: CellData?): Int? {
                if (cell == null) return null
                return cell.numericValue?.roundToInt()
                    ?: cell.text.trim().toDoubleOrNull()?.roundToInt()
            }

            val slotsByTrackerCol = LinkedHashMap<Int, MutableList<Int>>()
            for (i in slots.indices) {
                val subject = slots[i]
                if (AttendanceCalculator.isNonClassSlot(subject)) continue
                val key = AttendanceCalculator.normalizeSubjectKey(subject)
                val colIdx = normalizedSubjectToCol[key] ?: continue
                slotsByTrackerCol.getOrPut(colIdx) { mutableListOf() }.add(i)
            }

            for ((colIdx, slotIndices) in slotsByTrackerCol) {
                val k = slotIndices.size
                val currentSheetVal = readIntCell(row[colIdx])
                val prevSheetVal = prevSheet[colIdx] ?: 0
                val prevEffective = effectiveCounts[colIdx] ?: 0

                val endSession = if (currentSheetVal != null && currentSheetVal > prevSheetVal && currentSheetVal > 0) {
                    if (currentSheetVal - prevSheetVal >= k) {
                        currentSheetVal
                    } else {
                        maxOf(currentSheetVal, prevEffective + k)
                    }
                } else {
                    maxOf(prevEffective, prevSheetVal) + k
                }

                val startSession = endSession - k + 1
                for ((offset, slotIdx) in slotIndices.withIndex()) {
                    result[slotIdx] = startSession + offset
                }
                effectiveCounts[colIdx] = maxOf(prevEffective, endSession)
            }

            for (colIdx in trackerColToSubject.keys) {
                val sheetVal = readIntCell(row[colIdx]) ?: continue
                prevSheet[colIdx] = sheetVal
                if (sheetVal > (effectiveCounts[colIdx] ?: 0)) {
                    effectiveCounts[colIdx] = sheetVal
                }
            }

            return result.toList()
        }

        fun finish(): Pair<List<TimetableEntry>, Set<String>> {
            if (!headerFound || dayCol == -1 || dateCol == -1 || divCol == -1) {
                logD("Sheet '$sheetName' skipped: Day/Date/Div columns not found.")
                return Pair(emptyList(), emptySet())
            }
            logD("Sheet '$sheetName': ${entries.size} entries for Division $selectedDivision")
            return Pair(entries, seenDivisions)
        }
    }

    // ─────────────────────────────────────────────────────────────
    // Division helpers
    // ─────────────────────────────────────────────────────────────

    /**
     * Normalises a raw div cell value to a single uppercase letter, e.g. "Division A" → "A".
     * Returns empty string if the value cannot be resolved to a single letter.
     */
    private fun normalizeDiv(raw: String): String {
        val clean = raw.uppercase(Locale.US)
            .replace(Regex("DIVISION|DIV\\.?|SEC(?:TION)?"), "")
            .replace(Regex("[^A-Z0-9]"), "")
            .trim()
        return if (clean.length == 1 && clean[0].isLetter()) clean else ""
    }

    /**
     * Matches the division cell value against [targetDiv] (defaults to [DEFAULT_DIVISION]).
     * Restores the exact matching logic that worked reliably earlier.
     */
    private fun matchesDivision(divStr: String, targetDiv: String = DEFAULT_DIVISION): Boolean {
        val clean = divStr.trim().uppercase(Locale.US)
        val target = targetDiv.trim().uppercase(Locale.US)
        if (clean == target ||
            clean == "DIV $target" ||
            clean == "DIVISION $target" ||
            clean == "DIV-$target" ||
            clean == "DIV$target" ||
            clean.contains("DIV $target") ||
            clean.startsWith("DIV $target") ||
            clean.startsWith("DIV-$target") ||
            clean.startsWith("DIVISION $target") ||
            clean.endsWith(" $target") ||
            clean.contains("DIV. $target") ||
            clean.contains("SEC $target") ||
            clean.contains("SECTION $target") ||
            clean == "DIVISION-$target"
        ) {
            return true
        }
        val normalized = normalizeDiv(divStr)
        return normalized == target
    }

    private fun findDivColInRow(row: Map<Int, CellData>): Int? {
        for ((colIdx, cell) in row) {
            val txt = cell.text.trim().uppercase(Locale.US)
            if (txt.contains("DIV") || txt.contains("DIVISION") ||
                txt.contains("SEC") || txt.contains("SECTION")) return colIdx
        }
        return null
    }

    /** Finds the 0-based column index of the Division column, or null if not found. */
    private fun findDivCol(sheet: Sheet, evaluator: FormulaEvaluator? = null): Int? {
        val rowIterator = sheet.rowIterator()
        while (rowIterator.hasNext()) {
            val row = rowIterator.next()
            if (!isHeaderRow(row, evaluator)) continue
            for (colIdx in 0 until row.lastCellNum) {
                val txt = getCellValueAsString(row.getCell(colIdx), evaluator).trim().uppercase(Locale.US)
                if (txt.contains("DIV") || txt.contains("DIVISION") ||
                    txt.contains("SEC") || txt.contains("SECTION")) return colIdx
            }
        }
        return null
    }

    // ─────────────────────────────────────────────────────────────
    // Row / cell utilities
    // ─────────────────────────────────────────────────────────────

    private fun isHeaderRow(row: Map<Int, CellData>): Boolean {
        var hasDay = false
        var hasDate = false
        var hasDivOrSlot = false
        for (cell in row.values) {
            val v = cell.text.trim().uppercase(Locale.US)
            if (v.contains("DAY")) hasDay = true
            if (v.contains("DATE") || v.contains("DT")) hasDate = true
            if (v.contains("DIV") || v.contains("DIVISION") || v.contains("SEC") ||
                v.contains("8:30") || v.contains("8.30") || v.contains("SLOT")) hasDivOrSlot = true
        }
        return hasDay && hasDate && hasDivOrSlot
    }

    private fun isHeaderRow(row: Row, evaluator: FormulaEvaluator? = null): Boolean {
        var hasDay = false; var hasDate = false; var hasDivOrSlot = false
        for (colIdx in 0 until row.lastCellNum) {
            val v = getCellValueAsString(row.getCell(colIdx), evaluator).trim().uppercase(Locale.US)
            if (v.contains("DAY")) hasDay = true
            if (v.contains("DATE") || v.contains("DT")) hasDate = true
            if (v.contains("DIV") || v.contains("DIVISION") || v.contains("SEC") ||
                v.contains("8:30") || v.contains("8.30") || v.contains("SLOT")) hasDivOrSlot = true
        }
        return hasDay && hasDate && hasDivOrSlot
    }

    private fun extractPreviewRows(
        sheet: Sheet,
        evaluator: FormulaEvaluator?,
        maxRows: Int = PREVIEW_ROW_LIMIT
    ): List<Map<Int, CellData>> {
        val rows = mutableListOf<Map<Int, CellData>>()
        val iter = sheet.rowIterator()
        while (iter.hasNext() && rows.size < maxRows) {
            rows.add(rowToCellMap(iter.next(), evaluator))
        }
        return rows
    }

    private fun rowToCellMap(row: Row, evaluator: FormulaEvaluator?): Map<Int, CellData> {
        val map = HashMap<Int, CellData>()
        val last = row.lastCellNum.toInt().coerceAtLeast(0)
        for (c in 0 until last) {
            val cell = row.getCell(c) ?: continue
            val cellData = when (cell.cellType) {
                CellType.NUMERIC -> {
                    val num = cell.numericCellValue
                    val isDate = DateUtil.isCellDateFormatted(cell)
                    val text = if (isDate) {
                        try {
                            SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cell.dateCellValue)
                        } catch (_: Exception) {
                            formatNumber(num)
                        }
                    } else {
                        formatNumber(num)
                    }
                    CellData(text = text, numericValue = num, isNumeric = true, isDateFormatted = isDate)
                }
                CellType.FORMULA -> {
                    val evaluated = try {
                        val eval = evaluator ?: cell.sheet.workbook.creationHelper.createFormulaEvaluator()
                        eval.evaluate(cell)
                    } catch (_: Exception) {
                        null
                    }
                    when {
                        evaluated != null && evaluated.cellType == CellType.NUMERIC -> {
                            val num = evaluated.numberValue
                            val isDate = DateUtil.isCellDateFormatted(cell)
                            val text = if (isDate) formatExcelDate(num) ?: formatNumber(num) else formatNumber(num)
                            CellData(text = text, numericValue = num, isNumeric = true, isDateFormatted = isDate)
                        }
                        evaluated != null && evaluated.cellType == CellType.STRING -> {
                            CellData(text = evaluated.stringValue)
                        }
                        cell.cachedFormulaResultType == CellType.NUMERIC -> {
                            val num = cell.numericCellValue
                            val isDate = DateUtil.isCellDateFormatted(cell)
                            val text = if (isDate) formatExcelDate(num) ?: formatNumber(num) else formatNumber(num)
                            CellData(text = text, numericValue = num, isNumeric = true, isDateFormatted = isDate)
                        }
                        cell.cachedFormulaResultType == CellType.STRING -> {
                            CellData(text = cell.stringCellValue)
                        }
                        else -> CellData(text = getCellValueAsString(cell, evaluator))
                    }
                }
                else -> CellData(text = getCellValueAsString(cell, evaluator))
            }
            map[c] = cellData
        }
        return map
    }

    fun getCellValueAsString(cell: Cell?, evaluator: FormulaEvaluator? = null): String {
        if (cell == null) return ""
        return when (cell.cellType) {
            CellType.STRING -> cell.stringCellValue
            CellType.NUMERIC -> {
                if (DateUtil.isCellDateFormatted(cell)) {
                    try { SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cell.dateCellValue) }
                    catch (_: Exception) { cell.numericCellValue.toString() }
                } else {
                    formatNumber(cell.numericCellValue)
                }
            }
            CellType.BOOLEAN -> cell.booleanCellValue.toString()
            CellType.FORMULA -> {
                try { cell.stringCellValue } catch (_: Exception) {
                    try {
                        val eval = evaluator ?: cell.sheet.workbook.creationHelper.createFormulaEvaluator()
                        val value = eval.evaluate(cell)
                        when (value.cellType) {
                            CellType.STRING -> value.stringValue
                            CellType.NUMERIC -> value.numberValue.toInt().toString()
                            else -> ""
                        }
                    } catch (_: Exception) { "" }
                }
            }
            else -> ""
        }
    }
}

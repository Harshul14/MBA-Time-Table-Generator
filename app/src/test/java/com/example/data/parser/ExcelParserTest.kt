package com.example.data.parser

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExcelParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `parseExcelFile streams xlsx with dates, formulas, and carried-forward rows`() {
        val xlsxFile = tempFolder.newFile("timetable.xlsx")
        XSSFWorkbook().use { wb ->
            val irrelevantSheet = wb.createSheet("Notes")
            irrelevantSheet.createRow(0).createCell(0).setCellValue("Ignore this sheet")

            val sheet = wb.createSheet("Batch 17 Trim IV")
            sheet.createRow(0).createCell(0).setCellValue("MBA Batch 17 - Trimester IV Timetable")

            val header = sheet.createRow(2)
            header.createCell(0).setCellValue("DAY")
            header.createCell(1).setCellValue("DATE")
            header.createCell(2).setCellValue("ROOM NO")
            header.createCell(3).setCellValue("DIV")
            header.createCell(4).setCellValue("8:30 - 10:00")
            header.createCell(5).setCellValue("10:15 - 11:45")
            header.createCell(6).setCellValue("12:00 - 1:30")

            val dateStyle = wb.createCellStyle().apply {
                dataFormat = wb.creationHelper.createDataFormat().getFormat("dd-mmm-yyyy")
            }
            val cal = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 14, 0, 0, 0) }

            // Row 3: Division A with Excel numeric date
            val rowA = sheet.createRow(3)
            rowA.createCell(0).setCellValue("Monday")
            rowA.createCell(1).apply {
                setCellValue(cal.time)
                cellStyle = dateStyle
            }
            rowA.createCell(2).setCellValue("CR-101")
            rowA.createCell(3).setCellValue("A")
            rowA.createCell(4).setCellValue("Corporate Finance")
            rowA.createCell(5).setCellValue("Marketing")

            // Row 4: Division B carrying forward Day and Date, with a formula cell
            val rowB = sheet.createRow(4)
            rowB.createCell(2).setCellValue("CR-102")
            rowB.createCell(3).setCellValue("Division B")
            rowB.createCell(4).apply {
                cellFormula = "E4"
            }
            wb.creationHelper.createFormulaEvaluator().evaluateAll()

            FileOutputStream(xlsxFile).use { wb.write(it) }
        }

        val resultA = ExcelParser.parseExcelFile(xlsxFile, fileId = 1, selectedDivision = "A")
        assertEquals("Trim IV", resultA.detectedTrimester)
        assertEquals(listOf("A", "B"), resultA.availableDivisions)
        assertEquals(1, resultA.entries.size)
        val entryA = resultA.entries.first()
        assertEquals("2026-12-14", entryA.date)
        assertEquals("Monday", entryA.day)
        assertEquals("CR-101", entryA.roomNo)
        assertEquals("Division A", entryA.div)
        assertEquals("Corporate Finance", entryA.slot1)
        assertEquals("Marketing", entryA.slot2)
        assertEquals("Free Slot", entryA.slot3)

        val resultB = ExcelParser.parseExcelFile(xlsxFile, fileId = 1, selectedDivision = "B")
        assertEquals(1, resultB.entries.size)
        val entryB = resultB.entries.first()
        assertEquals("2026-12-14", entryB.date)
        assertEquals("Monday", entryB.day)
        assertEquals("Corporate Finance", entryB.slot1)

        val divisions = FileInputStream(xlsxFile).use { ExcelParser.getAvailableDivisions(it) }
        assertEquals(listOf("A", "B"), divisions)
    }

    @Test
    fun `parseExcelFile supports legacy xls format`() {
        val xlsFile: File = tempFolder.newFile("timetable.xls")
        HSSFWorkbook().use { wb ->
            val sheet = wb.createSheet("Batch 17 Trim II")
            val header = sheet.createRow(0)
            header.createCell(0).setCellValue("DAY")
            header.createCell(1).setCellValue("DATE")
            header.createCell(2).setCellValue("DIV")
            header.createCell(3).setCellValue("8:30")

            val row = sheet.createRow(1)
            row.createCell(0).setCellValue("Tuesday")
            row.createCell(1).setCellValue("15-12-2026")
            row.createCell(2).setCellValue("A")
            row.createCell(3).setCellValue("Operations")

            FileOutputStream(xlsFile).use { wb.write(it) }
        }

        val result = ExcelParser.parseExcelFile(xlsFile, fileId = 2, selectedDivision = "A")
        assertEquals("Trim II", result.detectedTrimester)
        assertEquals(1, result.entries.size)
        assertEquals("2026-12-15", result.entries.first().date)
        assertEquals("Operations", result.entries.first().slot1)
        assertTrue(result.availableDivisions.contains("A"))
    }
}

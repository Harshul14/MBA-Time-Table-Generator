package com.example.data.parser

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Calendar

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
        assertNull(result.entries.first().slot1Session)
        assertTrue(result.availableDivisions.contains("A"))
    }

    @Test
    fun `xlsx extracts session numbers, handles double sessions, cancelled slots, and whitespace mismatch`() {
        val xlsxFile = tempFolder.newFile("sessions.xlsx")
        XSSFWorkbook().use { wb ->
            val sheet = wb.createSheet("MBA 17 Schedule Trim III")

            // Row 0: Subject tracker headers to the right of slot columns
            val row0 = sheet.createRow(0)
            row0.createCell(0).setCellValue("MBA - BATCH 17 SCHEDULE FOR TRIMESTER 03")
            row0.createCell(13).setCellValue("Corporate Finance - Dr. Kavitha Desai")
            row0.createCell(14).setCellValue("Human Resource Management - Dr. Sreeleakha P")
            row0.createCell(15).setCellValue("Sales Management - Div A Dr. Mallika Srivastava")

            // Row 1: Schedule header row
            val header = sheet.createRow(1)
            header.createCell(0).setCellValue("DAY")
            header.createCell(1).setCellValue("DATE")
            header.createCell(2).setCellValue("Room No.")
            header.createCell(3).setCellValue("Div")
            header.createCell(4).setCellValue("8:30 to 10:00")
            header.createCell(5).setCellValue("15 min")
            header.createCell(6).setCellValue("10:15 to 11:45")
            header.createCell(7).setCellValue("15 min")
            header.createCell(8).setCellValue("12:00 to 13:30")
            header.createCell(9).setCellValue("45 min")
            header.createCell(10).setCellValue("14:15 to 15:45")
            header.createCell(11).setCellValue("15 min")
            header.createCell(12).setCellValue("16:00 to 17:30")

            val dateStyle = wb.createCellStyle().apply {
                dataFormat = wb.creationHelper.createDataFormat().getFormat("dd-mmm-yyyy")
            }

            // Row 2: Day 1 Div A — Corporate Finance (S1), HRM cancelled (null), Sales double-space typo (COUNTIF stays 0 -> fallback S1)
            val r2 = sheet.createRow(2)
            val d1 = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 14, 0, 0, 0) }
            r2.createCell(0).setCellValue("Mon")
            r2.createCell(1).apply { setCellValue(d1.time); cellStyle = dateStyle }
            r2.createCell(2).setCellValue("LR-6")
            r2.createCell(3).setCellValue("A")
            r2.createCell(4).setCellValue("Corporate Finance - Dr. Kavitha Desai")
            r2.createCell(6).setCellValue("Human Resource Management - Dr. Sreeleakha P - Cancelled")
            r2.createCell(8).setCellValue("Sales Management - Div A Dr.  Mallika Srivastava")
            r2.createCell(10).setCellValue("Holiday - Republic Day")
            r2.createCell(12).setCellValue("We Care Civic Engagement")
            r2.createCell(13).cellFormula = "COUNTIF(\$E3:\$M3,N\$1)"
            r2.createCell(14).cellFormula = "COUNTIF(\$E3:\$M3,O\$1)"
            r2.createCell(15).cellFormula = "COUNTIF(\$E3:\$M3,P\$1)"

            // Row 3: Day 1 Div B — separate cumulative counter (S1 for HRM)
            val r3 = sheet.createRow(3)
            r3.createCell(2).setCellValue("LR-7")
            r3.createCell(3).setCellValue("B")
            r3.createCell(4).setCellValue("Human Resource Management - Dr. Sreeleakha P")
            r3.createCell(13).cellFormula = "COUNTIF(\$E4:\$M4,N\$1)"
            r3.createCell(14).cellFormula = "COUNTIF(\$E4:\$M4,O\$1)"
            r3.createCell(15).cellFormula = "COUNTIF(\$E4:\$M4,P\$1)"

            // Row 4: Day 2 Div A — double session of Corporate Finance (S2 & S3), HRM (S1), Exam (null), Sales typo (S2)
            val r4 = sheet.createRow(4)
            val d2 = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 15, 0, 0, 0) }
            r4.createCell(0).setCellValue("Tue")
            r4.createCell(1).apply { setCellValue(d2.time); cellStyle = dateStyle }
            r4.createCell(2).setCellValue("LR-6")
            r4.createCell(3).setCellValue("A")
            r4.createCell(4).setCellValue("Corporate Finance - Dr. Kavitha Desai")
            r4.createCell(6).setCellValue("Corporate Finance - Dr. Kavitha Desai")
            r4.createCell(8).setCellValue("Human Resource Management - Dr. Sreeleakha P")
            r4.createCell(10).setCellValue("Mid-term Exam")
            r4.createCell(12).setCellValue("Sales Management - Div A Dr.  Mallika Srivastava")
            r4.createCell(13).cellFormula = "COUNTIF(\$E5:\$M5,N\$1)+N3"
            r4.createCell(14).cellFormula = "COUNTIF(\$E5:\$M5,O\$1)+O3"
            r4.createCell(15).cellFormula = "COUNTIF(\$E5:\$M5,P\$1)+P3"

            // Row 5: Day 3 Div A — Booked / canceled lowercase
            val r5 = sheet.createRow(5)
            val d3 = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 16, 0, 0, 0) }
            r5.createCell(0).setCellValue("Wed")
            r5.createCell(1).apply { setCellValue(d3.time); cellStyle = dateStyle }
            r5.createCell(2).setCellValue("LR-6")
            r5.createCell(3).setCellValue("A")
            r5.createCell(4).setCellValue("Corporate Finance - Dr. Kavitha Desai - canceled")
            r5.createCell(6).setCellValue("Auditorium Booked")
            r5.createCell(13).cellFormula = "COUNTIF(\$E6:\$M6,N\$1)+N5"
            r5.createCell(14).cellFormula = "COUNTIF(\$E6:\$M6,O\$1)+O5"
            r5.createCell(15).cellFormula = "COUNTIF(\$E6:\$M6,P\$1)+P5"

            wb.creationHelper.createFormulaEvaluator().evaluateAll()
            FileOutputStream(xlsxFile).use { wb.write(it) }
        }

        val resultA = ExcelParser.parseExcelFile(xlsxFile, fileId = 10, selectedDivision = "A")
        assertEquals(3, resultA.entries.size)

        val day1A = resultA.entries[0]
        assertEquals(1, day1A.slot1Session)
        assertNull(day1A.slot2Session) // Cancelled
        assertEquals(1, day1A.slot3Session) // Whitespace mismatch fallback
        assertNull(day1A.slot4Session) // Holiday
        assertNull(day1A.slot5Session) // We Care

        val day2A = resultA.entries[1]
        assertEquals(2, day2A.slot1Session) // Double session 1st
        assertEquals(3, day2A.slot2Session) // Double session 2nd
        assertEquals(1, day2A.slot3Session) // HRM first actual session
        assertNull(day2A.slot4Session) // Exam
        assertEquals(2, day2A.slot5Session) // Sales whitespace mismatch fallback increments to 2

        val day3A = resultA.entries[2]
        assertNull(day3A.slot1Session) // canceled lowercase
        assertNull(day3A.slot2Session) // Booked
        assertNull(day3A.slot3Session) // Free Slot

        val resultB = ExcelParser.parseExcelFile(xlsxFile, fileId = 10, selectedDivision = "B")
        assertEquals(1, resultB.entries.size)
        assertEquals(1, resultB.entries[0].slot1Session)
    }

    @Test
    fun `legacy xls extracts session numbers identically to xlsx`() {
        val xlsFile = tempFolder.newFile("sessions.xls")
        HSSFWorkbook().use { wb ->
            val sheet = wb.createSheet("MBA 17 Schedule Trim III")
            val row0 = sheet.createRow(0)
            row0.createCell(0).setCellValue("MBA 17 Trim III")
            row0.createCell(7).setCellValue("Corporate Finance - Dr. Kavitha Desai")
            row0.createCell(8).setCellValue("Operations - Dr. Juned")

            val header = sheet.createRow(1)
            header.createCell(0).setCellValue("DAY")
            header.createCell(1).setCellValue("DATE")
            header.createCell(2).setCellValue("DIV")
            header.createCell(3).setCellValue("8:30 to 10:00")
            header.createCell(4).setCellValue("10:15 to 11:45")
            header.createCell(5).setCellValue("12:00 to 13:30")
            header.createCell(6).setCellValue("14:15 to 15:45")

            val r2 = sheet.createRow(2)
            r2.createCell(0).setCellValue("Mon")
            r2.createCell(1).setCellValue("14-12-2026")
            r2.createCell(2).setCellValue("A")
            r2.createCell(3).setCellValue("Corporate Finance - Dr. Kavitha Desai")
            r2.createCell(4).setCellValue("Operations - Dr. Juned - Cancelled")
            r2.createCell(7).cellFormula = "COUNTIF(\$D3:\$G3,H\$1)"
            r2.createCell(8).cellFormula = "COUNTIF(\$D3:\$G3,I\$1)"

            val r3 = sheet.createRow(3)
            r3.createCell(0).setCellValue("Tue")
            r3.createCell(1).setCellValue("15-12-2026")
            r3.createCell(2).setCellValue("A")
            r3.createCell(3).setCellValue("Corporate Finance - Dr. Kavitha Desai")
            r3.createCell(4).setCellValue("Corporate Finance - Dr. Kavitha Desai")
            r3.createCell(7).cellFormula = "COUNTIF(\$D4:\$G4,H\$1)+H3"
            r3.createCell(8).cellFormula = "COUNTIF(\$D4:\$G4,I\$1)+I3"

            wb.creationHelper.createFormulaEvaluator().evaluateAll()
            FileOutputStream(xlsFile).use { wb.write(it) }
        }

        val result = ExcelParser.parseExcelFile(xlsFile, fileId = 11, selectedDivision = "A")
        assertEquals(2, result.entries.size)
        assertEquals(1, result.entries[0].slot1Session)
        assertNull(result.entries[0].slot2Session)
        assertEquals(2, result.entries[1].slot1Session)
        assertEquals(3, result.entries[1].slot2Session)
    }

    @Test
    fun `real NMIMS workbook extracts session numbers when present`() {
        val realFile = File("..", "MBA Schedule Trim 3 & Trim 6.xlsx").takeIf { it.exists() }
            ?: File("MBA Schedule Trim 3 & Trim 6.xlsx")
        if (!realFile.exists()) return

        val resultA = ExcelParser.parseExcelFile(realFile, fileId = 99, selectedDivision = "A")
        assertTrue("Expected entries from real workbook", resultA.entries.isNotEmpty())
        val firstDay = resultA.entries.first()
        assertEquals("2026-12-11", firstDay.date)
        assertEquals(1, firstDay.slot2Session) // Human Resource Management - Dr. Sreeleakha P
        assertNull(firstDay.slot3Session) // Sales Management Cancelled

        // Cancelled slots must never receive a session number
        for (entry in resultA.entries) {
            val pairs = listOf(
                entry.slot1 to entry.slot1Session,
                entry.slot2 to entry.slot2Session,
                entry.slot3 to entry.slot3Session,
                entry.slot4 to entry.slot4Session,
                entry.slot5 to entry.slot5Session
            )
            for ((slotText, sessionNum) in pairs) {
                val lower = slotText.orEmpty().lowercase()
                if (lower.contains("cancelled") || lower.contains("canceled") || lower == "free slot") {
                    assertNull("Non-class slot '$slotText' on ${entry.date} must have null session", sessionNum)
                }
            }
        }
    }
}

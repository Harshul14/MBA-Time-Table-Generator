package com.example.domain

import com.example.data.local.AttendanceRecord
import com.example.data.local.AttendanceStatus
import com.example.data.local.TimetableEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttendanceCalculatorTest {

    @Test
    fun `zero marked classes never produce NaN or Infinity`() {
        val state = AttendanceCalculator.computeDashboardState(
            division = "A",
            records = emptyList(),
            scheduledEntries = emptyList()
        )
        assertEquals(0, state.attendedTotal)
        assertEquals(0, state.missedTotal)
        assertEquals(0, state.totalMarked)
        assertNull(state.overallPercentage)
        assertEquals("—", AttendanceCalculator.formatPercentage(state.overallPercentage))
        assertEquals(AttendanceHealth.NONE, state.overallHealth)
        assertTrue(state.subjects.isEmpty())
    }

    @Test
    fun `percentage formatting and health thresholds are accurate`() {
        assertEquals("100%", AttendanceCalculator.formatPercentage(100.0))
        assertEquals("75%", AttendanceCalculator.formatPercentage(75.0))
        assertEquals("0%", AttendanceCalculator.formatPercentage(0.0))
        assertEquals("84.6%", AttendanceCalculator.formatPercentage(84.615))
        assertEquals("—", AttendanceCalculator.formatPercentage(Double.NaN))
        assertEquals("—", AttendanceCalculator.formatPercentage(Double.POSITIVE_INFINITY))

        assertEquals(AttendanceHealth.ON_TRACK, AttendanceCalculator.classifyHealth(80.0))
        assertEquals(AttendanceHealth.BORDERLINE, AttendanceCalculator.classifyHealth(79.9))
        assertEquals(AttendanceHealth.BORDERLINE, AttendanceCalculator.classifyHealth(75.0))
        assertEquals(AttendanceHealth.LOW, AttendanceCalculator.classifyHealth(74.9))
        assertEquals(AttendanceHealth.LOW, AttendanceCalculator.classifyHealth(0.0))
        assertEquals(AttendanceHealth.NONE, AttendanceCalculator.classifyHealth(null))
    }

    @Test
    fun `resolveNextStatus toggles and unmarks cleanly`() {
        assertEquals(
            AttendanceStatus.PRESENT,
            AttendanceCalculator.resolveNextStatus(null, AttendanceStatus.PRESENT)
        )
        assertNull(
            AttendanceCalculator.resolveNextStatus(AttendanceStatus.PRESENT, AttendanceStatus.PRESENT)
        )
        assertEquals(
            AttendanceStatus.ABSENT,
            AttendanceCalculator.resolveNextStatus(AttendanceStatus.PRESENT, AttendanceStatus.ABSENT)
        )
        assertNull(
            AttendanceCalculator.resolveNextStatus(AttendanceStatus.ABSENT, AttendanceStatus.ABSENT)
        )
    }

    @Test
    fun `isNonClassSlot filters free, cancelled, holiday, exam, booked, and we care`() {
        assertTrue(AttendanceCalculator.isNonClassSlot(null))
        assertTrue(AttendanceCalculator.isNonClassSlot(""))
        assertTrue(AttendanceCalculator.isNonClassSlot("Free Slot"))
        assertTrue(AttendanceCalculator.isNonClassSlot("Corporate Finance - Cancelled"))
        assertTrue(AttendanceCalculator.isNonClassSlot("Predictive Analytics - canceled"))
        assertTrue(AttendanceCalculator.isNonClassSlot("Holiday"))
        assertTrue(AttendanceCalculator.isNonClassSlot("Mid-term Exam"))
        assertTrue(AttendanceCalculator.isNonClassSlot("Vacation Break"))
        assertTrue(AttendanceCalculator.isNonClassSlot("Hall Booked"))
        assertTrue(AttendanceCalculator.isNonClassSlot("We Care Activity"))

        assertFalse(AttendanceCalculator.isNonClassSlot("Corporate Finance - Dr. Kavitha Desai"))
        assertFalse(AttendanceCalculator.isNonClassSlot("Human Resource Management - Dr. Sreeleakha P"))
    }

    @Test
    fun `computeDashboardState isolates divisions, groups whitespace variants, and excludes cancelled`() {
        val entries = listOf(
            TimetableEntry(
                fileId = 1,
                day = "Monday",
                date = "2026-12-14",
                roomNo = "LR-6",
                div = "Division A",
                slot1 = "Corporate Finance - Dr. Kavitha Desai",
                slot2 = "Sales Management - Div A Dr.  Mallika Srivastava",
                slot3 = "HRM - Cancelled",
                slot4 = "Free Slot",
                slot5 = null,
                slot1Session = 1,
                slot2Session = 1,
                slot3Session = null
            ),
            TimetableEntry(
                fileId = 1,
                day = "Tuesday",
                date = "2026-12-15",
                roomNo = "LR-7",
                div = "Division B",
                slot1 = "Corporate Finance - Dr. Kavitha Desai",
                slot2 = "Free Slot",
                slot3 = "Free Slot",
                slot4 = "Free Slot",
                slot5 = "Free Slot",
                slot1Session = 1
            )
        )

        val records = listOf(
            AttendanceRecord("2026-12-14", 1, "A", "Corporate Finance - Dr. Kavitha Desai", 1, "PRESENT"),
            AttendanceRecord("2026-12-15", 1, "A", "Corporate Finance - Dr. Kavitha Desai", 2, "PRESENT"),
            AttendanceRecord("2026-12-16", 1, "A", "Corporate Finance - Dr. Kavitha Desai", 3, "ABSENT"),
            AttendanceRecord("2026-12-14", 2, "A", "Sales Management - Div A Dr. Mallika Srivastava", 1, "ABSENT"),
            AttendanceRecord("2026-12-14", 3, "A", "HRM - Cancelled", null, "PRESENT"),
            AttendanceRecord("2026-12-14", 1, "B", "Corporate Finance - Dr. Kavitha Desai", 1, "ABSENT")
        )

        val stateA = AttendanceCalculator.computeDashboardState("A", records, entries)
        assertEquals("A", stateA.division)
        assertEquals(2, stateA.attendedTotal)
        assertEquals(2, stateA.missedTotal)
        assertEquals(4, stateA.totalMarked)
        assertEquals(50.0, stateA.overallPercentage!!, 0.01)
        assertEquals(AttendanceHealth.LOW, stateA.overallHealth)
        assertEquals(2, stateA.subjects.size)

        val cf = stateA.subjects.first { it.title == "Corporate Finance" }
        assertEquals("Dr. Kavitha Desai", cf.faculty)
        assertEquals(2, cf.attendedCount)
        assertEquals(1, cf.missedCount)
        assertEquals(3, cf.totalMarked)
        assertEquals(3, cf.latestSessionNumber)
        assertEquals(1, cf.totalScheduledSessions)
        assertEquals(AttendanceHealth.LOW, cf.health)

        val sales = stateA.subjects.first { it.title == "Sales Management" }
        assertEquals(0, sales.attendedCount)
        assertEquals(1, sales.missedCount)
        assertEquals(1, sales.totalMarked)
        assertEquals(1, sales.totalScheduledSessions)

        val below75 = AttendanceCalculator.filterSubjects(stateA.subjects, AttendanceFilter.BELOW_75)
        assertEquals(listOf("Sales Management", "Corporate Finance"), below75.map { it.title })
    }

    @Test
    fun `filterSubjects handles ALL, MARKED, and BELOW_75`() {
        val records = listOf(
            AttendanceRecord("2026-12-14", 1, "A", "Subject A - Prof X", 1, "PRESENT"),
            AttendanceRecord("2026-12-15", 1, "A", "Subject B - Prof Y", 1, "ABSENT")
        )
        val entries = listOf(
            TimetableEntry(
                fileId = 1,
                day = "Monday",
                date = "2026-12-14",
                roomNo = "LR-6",
                div = "Division A",
                slot1 = "Subject A - Prof X",
                slot2 = "Subject B - Prof Y",
                slot3 = "Subject C - Prof Z",
                slot4 = "Free Slot",
                slot5 = "Free Slot"
            )
        )

        val state = AttendanceCalculator.computeDashboardState("A", records, entries)
        assertEquals(3, AttendanceCalculator.filterSubjects(state.subjects, AttendanceFilter.ALL).size)
        assertEquals(2, AttendanceCalculator.filterSubjects(state.subjects, AttendanceFilter.MARKED).size)
        assertEquals(
            listOf("Subject B"),
            AttendanceCalculator.filterSubjects(state.subjects, AttendanceFilter.BELOW_75).map { it.title }
        )
    }
}

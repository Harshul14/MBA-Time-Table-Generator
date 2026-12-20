package com.example.domain

import com.example.data.local.AttendanceRecord
import com.example.data.local.AttendanceStatus
import com.example.data.local.TimetableEntry
import java.util.Locale

enum class AttendanceHealth {
    ON_TRACK,
    BORDERLINE,
    LOW,
    NONE
}

enum class AttendanceFilter {
    ALL,
    MARKED,
    BELOW_75
}

data class SubjectAttendanceSummary(
    val subjectKey: String,
    val displayName: String,
    val title: String,
    val faculty: String?,
    val attendedCount: Int,
    val missedCount: Int,
    val totalMarked: Int,
    val percentage: Double?,
    val health: AttendanceHealth,
    val totalScheduledSessions: Int,
    val latestSessionNumber: Int?
)

data class AttendanceDashboardState(
    val division: String = "A",
    val attendedTotal: Int = 0,
    val missedTotal: Int = 0,
    val totalMarked: Int = 0,
    val overallPercentage: Double? = null,
    val overallHealth: AttendanceHealth = AttendanceHealth.NONE,
    val subjects: List<SubjectAttendanceSummary> = emptyList()
)

object AttendanceCalculator {

    private val MULTI_SPACE_REGEX = Regex("\\s+")
    private val NON_CLASS_KEYWORDS = listOf(
        "cancelled",
        "canceled",
        "holiday",
        "vacation",
        "exam",
        "booked",
        "we care"
    )

    fun cleanSubjectName(raw: String): String =
        raw.trim().replace(MULTI_SPACE_REGEX, " ")

    fun normalizeSubjectKey(raw: String): String =
        cleanSubjectName(raw).lowercase(Locale.US)

    fun isNonClassSlot(subject: String?): Boolean {
        if (subject.isNullOrBlank()) return true
        val cleaned = cleanSubjectName(subject)
        if (cleaned.equals("Free Slot", ignoreCase = true)) return true
        val lower = cleaned.lowercase(Locale.US)
        return NON_CLASS_KEYWORDS.any { keyword -> lower.contains(keyword) }
    }

    fun splitSubjectAndFaculty(subjectName: String): Pair<String, String?> {
        val cleaned = cleanSubjectName(subjectName)
        val separatorIndex = cleaned.indexOf(" - ")
        if (separatorIndex == -1) return cleaned to null
        val title = cleaned.substring(0, separatorIndex).trim()
        val faculty = cleaned.substring(separatorIndex + 3).trim().takeIf { it.isNotEmpty() }
        return if (title.isEmpty()) cleaned to null else title to faculty
    }

    fun calculatePercentage(attended: Int, totalMarked: Int): Double? {
        if (totalMarked <= 0) return null
        return (attended.coerceAtLeast(0).toDouble() / totalMarked.toDouble()) * 100.0
    }

    fun formatPercentage(percentage: Double?): String {
        if (percentage == null || !percentage.isFinite()) return "—"
        val formatted = String.format(Locale.US, "%.1f", percentage)
        return if (formatted.endsWith(".0")) {
            "${formatted.dropLast(2)}%"
        } else {
            "$formatted%"
        }
    }

    fun classifyHealth(percentage: Double?): AttendanceHealth = when {
        percentage == null || !percentage.isFinite() -> AttendanceHealth.NONE
        percentage >= 80.0 -> AttendanceHealth.ON_TRACK
        percentage >= 75.0 -> AttendanceHealth.BORDERLINE
        else -> AttendanceHealth.LOW
    }

    fun resolveNextStatus(
        current: AttendanceStatus?,
        tapped: AttendanceStatus
    ): AttendanceStatus? = if (current == tapped) null else tapped

    fun computeDashboardState(
        division: String,
        records: List<AttendanceRecord>,
        scheduledEntries: List<TimetableEntry>
    ): AttendanceDashboardState {
        val targetDiv = division.trim().uppercase(Locale.US)

        val validRecords = records.filter { record ->
            record.division.trim().uppercase(Locale.US) == targetDiv &&
                !isNonClassSlot(record.subjectName)
        }

        val matchingEntries = scheduledEntries.filter { entry ->
            val cleanDiv = entry.div.trim().uppercase(Locale.US)
            cleanDiv == targetDiv ||
                cleanDiv == "DIVISION $targetDiv" ||
                cleanDiv.endsWith(" $targetDiv")
        }

        data class SubjectAccumulator(
            var displayName: String,
            var attended: Int = 0,
            var missed: Int = 0,
            var scheduledCount: Int = 0,
            var latestSession: Int? = null
        )

        val accumulators = LinkedHashMap<String, SubjectAccumulator>()

        for (entry in matchingEntries) {
            val slots = listOf(
                1 to entry.slot1,
                2 to entry.slot2,
                3 to entry.slot3,
                4 to entry.slot4,
                5 to entry.slot5
            )
            for ((slotIdx, rawSubject) in slots) {
                if (isNonClassSlot(rawSubject)) continue
                val cleaned = cleanSubjectName(rawSubject.orEmpty())
                val key = cleaned.lowercase(Locale.US)
                val acc = accumulators.getOrPut(key) { SubjectAccumulator(displayName = cleaned) }
                acc.scheduledCount++
                val session = entry.sessionForSlot(slotIdx)
                if (session != null && (acc.latestSession == null || session > acc.latestSession!!)) {
                    acc.latestSession = session
                }
            }
        }

        var attendedTotal = 0
        var missedTotal = 0

        for (record in validRecords) {
            val status = try {
                AttendanceStatus.valueOf(record.status)
            } catch (_: IllegalArgumentException) {
                continue
            }
            val cleaned = cleanSubjectName(record.subjectName)
            val key = cleaned.lowercase(Locale.US)
            val acc = accumulators.getOrPut(key) { SubjectAccumulator(displayName = cleaned) }
            when (status) {
                AttendanceStatus.PRESENT -> {
                    acc.attended++
                    attendedTotal++
                }
                AttendanceStatus.ABSENT -> {
                    acc.missed++
                    missedTotal++
                }
            }
            val session = record.sessionNumber
            if (session != null && (acc.latestSession == null || session > acc.latestSession!!)) {
                acc.latestSession = session
            }
        }

        val subjects = accumulators.entries.map { (key, acc) ->
            val marked = acc.attended + acc.missed
            val percentage = calculatePercentage(acc.attended, marked)
            val (title, faculty) = splitSubjectAndFaculty(acc.displayName)
            SubjectAttendanceSummary(
                subjectKey = key,
                displayName = acc.displayName,
                title = title,
                faculty = faculty,
                attendedCount = acc.attended,
                missedCount = acc.missed,
                totalMarked = marked,
                percentage = percentage,
                health = classifyHealth(percentage),
                totalScheduledSessions = acc.scheduledCount,
                latestSessionNumber = acc.latestSession
            )
        }.sortedWith(
            compareBy<SubjectAttendanceSummary> { it.totalMarked == 0 }
                .thenBy { it.title.lowercase(Locale.US) }
        )

        val totalMarked = attendedTotal + missedTotal
        val overallPercentage = calculatePercentage(attendedTotal, totalMarked)

        return AttendanceDashboardState(
            division = targetDiv,
            attendedTotal = attendedTotal,
            missedTotal = missedTotal,
            totalMarked = totalMarked,
            overallPercentage = overallPercentage,
            overallHealth = classifyHealth(overallPercentage),
            subjects = subjects
        )
    }

    fun filterSubjects(
        subjects: List<SubjectAttendanceSummary>,
        filter: AttendanceFilter
    ): List<SubjectAttendanceSummary> = when (filter) {
        AttendanceFilter.ALL -> subjects
        AttendanceFilter.MARKED -> subjects.filter { it.totalMarked > 0 }
        AttendanceFilter.BELOW_75 -> subjects
            .filter { it.totalMarked > 0 && (it.percentage ?: 100.0) < 75.0 }
            .sortedBy { it.percentage }
    }
}

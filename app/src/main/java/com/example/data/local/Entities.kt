package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "uploaded_files")
data class UploadedFile(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val fileName: String,
    val filePath: String,
    val uploadTimestamp: Long = System.currentTimeMillis(),
    val isActive: Boolean = true
)

@Entity(tableName = "timetable_entries")
data class TimetableEntry(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val fileId: Int,
    val day: String,
    val date: String, // yyyy-MM-dd
    val roomNo: String,
    val div: String,
    val slot1: String?, // 8:30 to 10:00
    val slot2: String?, // 10:15 to 11:45
    val slot3: String?, // 12:00 to 13:30
    val slot4: String?, // 14:15 to 15:45
    val slot5: String?, // 16:00 to 17:30
    val slot1Session: Int? = null,
    val slot2Session: Int? = null,
    val slot3Session: Int? = null,
    val slot4Session: Int? = null,
    val slot5Session: Int? = null
) {
    fun sessionForSlot(slotIndex: Int): Int? = when (slotIndex) {
        1 -> slot1Session
        2 -> slot2Session
        3 -> slot3Session
        4 -> slot4Session
        5 -> slot5Session
        else -> null
    }
}

enum class AttendanceStatus { PRESENT, ABSENT }

@Entity(
    tableName = "attendance_records",
    primaryKeys = ["date", "slotIndex", "division"]
)
data class AttendanceRecord(
    val date: String,           // yyyy-MM-dd
    val slotIndex: Int,         // 1..5
    val division: String,       // normalized single letter e.g. "A"
    val subjectName: String,    // cleaned subject name for aggregation
    val sessionNumber: Int? = null,
    val status: String,         // AttendanceStatus.name ("PRESENT" | "ABSENT")
    val trimester: String = "",
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "generated_schedules")
data class GeneratedSchedule(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val weekStartDate: String, // yyyy-MM-dd
    val weekEndDate: String, // yyyy-MM-dd
    val pngPath: String,
    val generatedTimestamp: Long = System.currentTimeMillis()
)

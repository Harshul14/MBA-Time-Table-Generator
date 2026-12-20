package com.example.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppDatabaseMigrationTest {

    @Test
    fun migration1To2PreservesData() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_test_v1_v2.db"
        context.deleteDatabase(dbName)

        // Create a real Room v1 database schema
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { v1Db ->
            v1Db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `uploaded_files` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `fileName` TEXT NOT NULL,
                    `filePath` TEXT NOT NULL,
                    `uploadTimestamp` INTEGER NOT NULL,
                    `isActive` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            v1Db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `timetable_entries` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `fileId` INTEGER NOT NULL,
                    `day` TEXT NOT NULL,
                    `date` TEXT NOT NULL,
                    `roomNo` TEXT NOT NULL,
                    `div` TEXT NOT NULL,
                    `slot1` TEXT,
                    `slot2` TEXT,
                    `slot3` TEXT,
                    `slot4` TEXT,
                    `slot5` TEXT
                )
                """.trimIndent()
            )
            v1Db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `generated_schedules` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `weekStartDate` TEXT NOT NULL,
                    `weekEndDate` TEXT NOT NULL,
                    `pngPath` TEXT NOT NULL,
                    `generatedTimestamp` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            v1Db.execSQL(
                "INSERT INTO uploaded_files (fileName, filePath, uploadTimestamp, isActive) VALUES ('old.xlsx', '/tmp/old.xlsx', 1000, 1)"
            )
            v1Db.execSQL(
                "INSERT INTO timetable_entries (fileId, day, date, roomNo, div, slot1, slot2, slot3, slot4, slot5) VALUES (1, 'Monday', '2026-12-14', 'LR-6', 'Division A', 'Finance', 'HRM', 'Free Slot', 'Free Slot', 'Free Slot')"
            )
            v1Db.version = 1
        }

        val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()

        try {
            val entries = migratedDb.timetableEntryDao().getEntriesForFile(1).first()
            assertEquals(1, entries.size)
            assertEquals("Finance", entries[0].slot1)
            assertNull(entries[0].slot1Session)
            assertNull(entries[0].slot5Session)

            // Verify attendance survives timetable re-import (delete + re-insert with new IDs)
            val recordA = AttendanceRecord(
                date = "2026-12-14",
                slotIndex = 1,
                division = "A",
                subjectName = "Finance",
                sessionNumber = 4,
                status = AttendanceStatus.PRESENT.name,
                trimester = "Trim III"
            )
            val recordB = AttendanceRecord(
                date = "2026-12-14",
                slotIndex = 1,
                division = "B",
                subjectName = "Finance",
                sessionNumber = 2,
                status = AttendanceStatus.ABSENT.name,
                trimester = "Trim III"
            )
            migratedDb.attendanceDao().upsertAttendance(recordA)
            migratedDb.attendanceDao().upsertAttendance(recordB)

            // Simulate SharePoint sync wiping and re-inserting timetable_entries
            migratedDb.timetableEntryDao().deleteEntriesForFile(1)
            migratedDb.timetableEntryDao().insertEntries(
                listOf(
                    TimetableEntry(
                        fileId = 2,
                        day = "Monday",
                        date = "2026-12-14",
                        roomNo = "LR-6",
                        div = "Division A",
                        slot1 = "Finance",
                        slot2 = "HRM",
                        slot3 = "Free Slot",
                        slot4 = "Free Slot",
                        slot5 = "Free Slot",
                        slot1Session = 4
                    )
                )
            )

            val divARecords = migratedDb.attendanceDao().getAttendanceForDivision("A").first()
            assertEquals(1, divARecords.size)
            assertEquals(AttendanceStatus.PRESENT.name, divARecords[0].status)
            assertEquals(4, divARecords[0].sessionNumber)

            val divBRecords = migratedDb.attendanceDao().getAttendanceForDivision("B").first()
            assertEquals(1, divBRecords.size)
            assertEquals(AttendanceStatus.ABSENT.name, divBRecords[0].status)

            // Delete/unmark works for composite key only
            migratedDb.attendanceDao().deleteAttendance("2026-12-14", 1, "A")
            assertNull(migratedDb.attendanceDao().getAttendanceRecord("2026-12-14", 1, "A"))
            assertNotNull(migratedDb.attendanceDao().getAttendanceRecord("2026-12-14", 1, "B"))
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }
}

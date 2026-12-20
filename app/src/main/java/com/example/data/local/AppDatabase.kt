package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        UploadedFile::class,
        TimetableEntry::class,
        GeneratedSchedule::class,
        AttendanceRecord::class
    ],
    version = 2,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun uploadedFileDao(): UploadedFileDao
    abstract fun timetableEntryDao(): TimetableEntryDao
    abstract fun generatedScheduleDao(): GeneratedScheduleDao
    abstract fun attendanceDao(): AttendanceDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE timetable_entries ADD COLUMN slot1Session INTEGER")
                db.execSQL("ALTER TABLE timetable_entries ADD COLUMN slot2Session INTEGER")
                db.execSQL("ALTER TABLE timetable_entries ADD COLUMN slot3Session INTEGER")
                db.execSQL("ALTER TABLE timetable_entries ADD COLUMN slot4Session INTEGER")
                db.execSQL("ALTER TABLE timetable_entries ADD COLUMN slot5Session INTEGER")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `attendance_records` (
                        `date` TEXT NOT NULL,
                        `slotIndex` INTEGER NOT NULL,
                        `division` TEXT NOT NULL,
                        `subjectName` TEXT NOT NULL,
                        `sessionNumber` INTEGER,
                        `status` TEXT NOT NULL,
                        `trimester` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`date`, `slotIndex`, `division`)
                    )
                    """.trimIndent()
                )
            }
        }

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "timetable_generator_db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}

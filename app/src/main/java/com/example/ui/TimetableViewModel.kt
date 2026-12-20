package com.example.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.AttendanceRecord
import com.example.data.local.AttendanceStatus
import com.example.data.local.GeneratedSchedule
import com.example.data.local.TimetableEntry
import com.example.data.local.UploadedFile
import com.example.data.parser.ExcelParser
import com.example.data.remote.RemoteScheduleFetcher
import com.example.data.repository.TimetableRepository
import com.example.domain.AttendanceCalculator
import com.example.domain.AttendanceDashboardState
import com.example.utils.DateUtils
import com.example.utils.NotificationHelper
import com.example.utils.PngRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.util.Locale

class TimetableViewModel(private val repository: TimetableRepository) : ViewModel() {

    // ─── Core data ────────────────────────────────────────────────
    private val _activeFile = MutableStateFlow<UploadedFile?>(null)
    val activeFile: StateFlow<UploadedFile?> = _activeFile.asStateFlow()

    val uploadedFiles: StateFlow<List<UploadedFile>> = repository.allUploadedFiles
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val generatedSchedules: StateFlow<List<GeneratedSchedule>> = repository.allGeneratedSchedules
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _viewedWeekStartDate = MutableStateFlow<LocalDate>(DateUtils.getTargetWeekStartDate())
    val viewedWeekStartDate: StateFlow<LocalDate> = _viewedWeekStartDate.asStateFlow()

    private val _selectedWeekEntries = MutableStateFlow<List<TimetableEntry>>(emptyList())
    val selectedWeekEntries: StateFlow<List<TimetableEntry>> = _selectedWeekEntries.asStateFlow()

    private val _currentGeneratedSchedule = MutableStateFlow<GeneratedSchedule?>(null)
    val currentGeneratedSchedule: StateFlow<GeneratedSchedule?> = _currentGeneratedSchedule.asStateFlow()

    // ─── Dynamic metadata ─────────────────────────────────────────
    /** Human-readable trimester label, e.g. "Trim II", detected from the Excel file. */
    private val _detectedTrimester = MutableStateFlow("Trim (Auto)")
    val detectedTrimester: StateFlow<String> = _detectedTrimester.asStateFlow()

    /** The division letter configured for this build (from ExcelParser.DEFAULT_DIVISION). */
    private val _selectedDivision = MutableStateFlow(ExcelParser.DEFAULT_DIVISION)
    val selectedDivision: StateFlow<String> = _selectedDivision.asStateFlow()

    /** Available divisions (defaults to configured division). */
    private val _availableDivisions = MutableStateFlow<List<String>>(listOf(ExcelParser.DEFAULT_DIVISION))
    val availableDivisions: StateFlow<List<String>> = _availableDivisions.asStateFlow()

    // ─── Loading & messaging states ───────────────────────────────
    private val _isParsing = MutableStateFlow(false)
    val isParsing: StateFlow<Boolean> = _isParsing.asStateFlow()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    /** True while the timetable PNG is being auto-regenerated after a sync. */
    private val _isRegenerating = MutableStateFlow(false)
    val isRegenerating: StateFlow<Boolean> = _isRegenerating.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _success = MutableStateFlow<String?>(null)
    val success: StateFlow<String?> = _success.asStateFlow()

    private val _liveUrl = MutableStateFlow(RemoteScheduleFetcher.DEFAULT_SHAREPOINT_URL)
    val liveUrl: StateFlow<String> = _liveUrl.asStateFlow()

    private val _lastSyncTime = MutableStateFlow<String?>(null)
    val lastSyncTime: StateFlow<String?> = _lastSyncTime.asStateFlow()

    // ─── Attendance state ─────────────────────────────────────────
    @OptIn(ExperimentalCoroutinesApi::class)
    val weekAttendanceMap: StateFlow<Map<Pair<String, Int>, AttendanceStatus>> =
        combine(_viewedWeekStartDate, _selectedDivision) { weekStart, div ->
            val startStr = DateUtils.formatDateToStandard(weekStart)
            val endStr = DateUtils.formatDateToStandard(weekStart.plusDays(6))
            Triple(div.trim().uppercase(Locale.US), startStr, endStr)
        }.flatMapLatest { (div, startStr, endStr) ->
            repository.getAttendanceForWeek(div, startStr, endStr).map { records ->
                buildMap {
                    for (record in records) {
                        val status = try {
                            AttendanceStatus.valueOf(record.status)
                        } catch (_: IllegalArgumentException) {
                            continue
                        }
                        put(record.date to record.slotIndex, status)
                    }
                }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    @OptIn(ExperimentalCoroutinesApi::class)
    val attendanceDashboardState: StateFlow<AttendanceDashboardState> =
        combine(_activeFile, _selectedDivision) { active, div ->
            active?.id to div.trim().uppercase(Locale.US)
        }.flatMapLatest { (fileId, div) ->
            val entriesFlow = if (fileId != null) {
                repository.getEntriesForFile(fileId)
            } else {
                flowOf(emptyList())
            }
            combine(
                repository.getAttendanceForDivision(div),
                entriesFlow
            ) { records, entries ->
                AttendanceCalculator.computeDashboardState(
                    division = div,
                    records = records,
                    scheduledEntries = entries
                )
            }
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            AttendanceDashboardState(division = ExcelParser.DEFAULT_DIVISION)
        )

    fun toggleAttendance(
        date: String,
        slotIndex: Int,
        subjectName: String,
        sessionNumber: Int?,
        status: AttendanceStatus
    ) {
        if (AttendanceCalculator.isNonClassSlot(subjectName)) return
        val division = _selectedDivision.value.trim().uppercase(Locale.US)
        val cleanedSubject = AttendanceCalculator.cleanSubjectName(subjectName)
        val trimester = _detectedTrimester.value
        viewModelScope.launch(Dispatchers.IO) {
            val existing = repository.getAttendanceRecord(date, slotIndex, division)
            val existingStatus = existing?.let {
                try {
                    AttendanceStatus.valueOf(it.status)
                } catch (_: IllegalArgumentException) {
                    null
                }
            }
            val nextStatus = AttendanceCalculator.resolveNextStatus(existingStatus, status)
            if (nextStatus == null) {
                repository.deleteAttendance(date, slotIndex, division)
            } else {
                repository.upsertAttendance(
                    AttendanceRecord(
                        date = date,
                        slotIndex = slotIndex,
                        division = division,
                        subjectName = cleanedSubject,
                        sessionNumber = sessionNumber,
                        status = nextStatus.name,
                        trimester = trimester,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    init {
        loadActiveFileAndSchedule()
    }

    fun initPrefs(context: Context) {
        _liveUrl.value = repository.getSavedLiveUrl(context)
        _lastSyncTime.value = repository.getLastSyncTime(context)
        _detectedTrimester.value = repository.getDetectedTrimester(context)
        _selectedDivision.value = repository.getSelectedDivision(context)
        _availableDivisions.value = repository.getAvailableDivisions(context)
    }

    private fun loadActiveFileAndSchedule() {
        viewModelScope.launch {
            val active = repository.getActiveFile()
            _activeFile.value = active
            active?.let { loadWeekEntriesAndSchedule(it.id, _viewedWeekStartDate.value) }
        }
    }

    fun loadWeekEntriesAndSchedule(fileId: Int, weekStart: LocalDate) {
        viewModelScope.launch {
            val weekEnd = weekStart.plusDays(6)
            val startStr = DateUtils.formatDateToStandard(weekStart)
            val endStr = DateUtils.formatDateToStandard(weekEnd)
            _selectedWeekEntries.value = repository.getEntriesForWeek(fileId, startStr, endStr)
            _currentGeneratedSchedule.value = repository.getScheduleForWeek(startStr)
        }
    }

    fun changeViewedWeek(offsetWeeks: Long) {
        val newWeekStart = _viewedWeekStartDate.value.plusWeeks(offsetWeeks)
        _viewedWeekStartDate.value = newWeekStart
        activeFile.value?.let { loadWeekEntriesAndSchedule(it.id, newWeekStart) }
    }

    /**
     * Re-queries the current week's entries from the DB for the active division.
     * Lightweight — does not re-parse the Excel file.
     */
    fun refreshCurrentView() {
        val active = _activeFile.value ?: return
        loadWeekEntriesAndSchedule(active.id, _viewedWeekStartDate.value)
    }

    // ─────────────────────────────────────────────────────────────
    // Sync from SharePoint
    // ─────────────────────────────────────────────────────────────

    fun syncFromLiveLink(context: Context, customUrl: String? = null, isSilent: Boolean = false) {
        viewModelScope.launch {
            _isSyncing.value = !isSilent
            if (!isSilent) { _error.value = null; _success.value = null }

            val urlToUse = customUrl ?: _liveUrl.value
            try {
                val result = repository.syncFromRemoteUrl(context, urlToUse)
                _activeFile.value = result.uploadedFile
                _detectedTrimester.value = result.detectedTrimester
                _availableDivisions.value = result.availableDivisions.ifEmpty { listOf(_selectedDivision.value) }
                _lastSyncTime.value = repository.getLastSyncTime(context)

                if (!isSilent) {
                    _success.value = "Synced! MBA Batch 17 ${result.detectedTrimester} (Division ${_selectedDivision.value})"
                }
                loadWeekEntriesAndSchedule(result.uploadedFile.id, _viewedWeekStartDate.value)

                // Feature 2: Auto-regenerate PNG after every sync
                generateAndSaveImage(context, result.uploadedFile)

            } catch (e: Exception) {
                if (!isSilent) {
                    _error.value = e.message ?: "Failed to sync timetable from SharePoint link."
                }
                android.util.Log.e("TimetableViewModel", "Sync failed (silent=$isSilent): ${e.message}", e)
            } finally {
                _isSyncing.value = false
            }
        }
    }

    fun updateLiveUrl(context: Context, newUrl: String) {
        val trimmed = newUrl.trim()
        if (trimmed.isNotEmpty()) {
            repository.setSavedLiveUrl(context, trimmed)
            _liveUrl.value = trimmed
            _success.value = "Live SharePoint URL updated."
        }
    }

    fun resetLiveUrlToDefault(context: Context) {
        repository.setSavedLiveUrl(context, RemoteScheduleFetcher.DEFAULT_SHAREPOINT_URL)
        _liveUrl.value = RemoteScheduleFetcher.DEFAULT_SHAREPOINT_URL
        _success.value = "Reset to official MBA Batch 17 ${_detectedTrimester.value} link."
    }

    // ─────────────────────────────────────────────────────────────
    // Division selection
    // ─────────────────────────────────────────────────────────────

    fun selectDivision(context: Context, division: String) {
        if (division == _selectedDivision.value) return
        viewModelScope.launch {
            repository.setSelectedDivision(context, division)
            _isParsing.value = true
            _error.value = null
            try {
                val result = repository.reparseActiveFile(context)
                val active = _activeFile.value

                if (result != null && active != null) {
                    _detectedTrimester.value = result.detectedTrimester
                    _availableDivisions.value = result.availableDivisions.ifEmpty { listOf(division) }

                    val weekStart = _viewedWeekStartDate.value
                    val startStr = DateUtils.formatDateToStandard(weekStart)
                    val endStr = DateUtils.formatDateToStandard(weekStart.plusDays(6))
                    _selectedWeekEntries.value = repository.getEntriesForWeek(active.id, startStr, endStr)
                    _selectedDivision.value = division

                    // Regenerate the timetable image for the new division
                    generateAndSaveImage(context, active, division)
                } else {
                    _selectedWeekEntries.value = emptyList()
                    _currentGeneratedSchedule.value = null
                    _selectedDivision.value = division
                }
            } catch (e: Exception) {
                _error.value = "Failed to switch division: ${e.message}"
                _selectedWeekEntries.value = emptyList()
                _selectedDivision.value = division
            } finally {
                _isParsing.value = false
            }
        }
    }


    // ─────────────────────────────────────────────────────────────
    // Excel upload
    // ─────────────────────────────────────────────────────────────

    fun uploadExcelFile(context: Context, uri: Uri, fileName: String) {
        viewModelScope.launch {
            _isParsing.value = true
            _error.value = null
            _success.value = null
            try {
                val result = repository.importExcelFile(context, uri, fileName)
                _activeFile.value = result.uploadedFile
                _detectedTrimester.value = result.detectedTrimester
                _availableDivisions.value = result.availableDivisions.ifEmpty { listOf(_selectedDivision.value) }
                _success.value = "Excel uploaded! MBA Batch 17 ${result.detectedTrimester} (Division ${_selectedDivision.value}) parsed."
                loadWeekEntriesAndSchedule(result.uploadedFile.id, _viewedWeekStartDate.value)
                generateAndSaveImage(context, result.uploadedFile, _selectedDivision.value)
            } catch (e: Exception) {
                _error.value = e.message ?: "Failed to parse uploaded Excel file. Ensure headers are correct."
                e.printStackTrace()
            } finally {
                _isParsing.value = false
            }
        }
    }

    // ─────────────────────────────────────────────────────────────
    // PNG generation
    // ─────────────────────────────────────────────────────────────

    /**
     * Core PNG generation logic. Deletes the stale image first, then renders and saves a fresh one.
     * Used by both the manual "Generate Now" button and the auto-regen after sync.
     */
    private suspend fun generateAndSaveImage(
        context: Context,
        activeFile: UploadedFile,
        targetDivision: String = _selectedDivision.value
    ) {
        _isRegenerating.value = true
        try {
            val weekStart = _viewedWeekStartDate.value
            val weekEnd = weekStart.plusDays(6)
            val startStr = DateUtils.formatDateToStandard(weekStart)
            val endStr = DateUtils.formatDateToStandard(weekEnd)

            val entries = repository.getEntriesForWeek(activeFile.id, startStr, endStr)
            if (entries.isEmpty()) return

            // Delete old PNG to ensure a fresh render
            _currentGeneratedSchedule.value?.pngPath?.let { old ->
                val f = File(old)
                if (f.exists()) f.delete()
            }

            val pngPath = withContext(Dispatchers.IO) {
                PngRenderer.renderWeeklyTimetable(context, weekStart, entries, targetDivision)
            }

            val newSchedule = GeneratedSchedule(
                weekStartDate = startStr,
                weekEndDate = endStr,
                pngPath = pngPath
            )
            repository.insertGeneratedSchedule(newSchedule)
            _currentGeneratedSchedule.value = newSchedule

        } catch (e: Exception) {
            android.util.Log.e("TimetableViewModel", "Image generation failed: ${e.message}", e)
        } finally {
            _isRegenerating.value = false
        }
    }

    /** Manual trigger — shows the isParsing loader to the user. */
    fun generateNow(context: Context) {
        val active = _activeFile.value ?: run {
            _error.value = "No schedule active yet. Please sync from SharePoint or upload an Excel sheet."
            return
        }

        viewModelScope.launch {
            _isParsing.value = true
            _error.value = null
            _success.value = null
            try {
                generateAndSaveImage(context, active)
                val weekStart = _viewedWeekStartDate.value
                val weekEnd = weekStart.plusDays(6)
                val weekRangeStr = DateUtils.formatWeekRange(weekStart, weekEnd)
                NotificationHelper.showTimetableReadyNotification(context, weekRangeStr, _selectedDivision.value)
                _success.value = "Timetable PNG generated successfully!"
            } catch (e: Exception) {
                _error.value = "Generation failed: ${e.message}"
                e.printStackTrace()
            } finally {
                _isParsing.value = false
            }
        }
    }

    // ─────────────────────────────────────────────────────────────
    // Misc
    // ─────────────────────────────────────────────────────────────

    fun deleteFile(fileId: Int) {
        viewModelScope.launch {
            repository.deleteFile(fileId)
            if (_activeFile.value?.id == fileId) {
                _activeFile.value = null
                _selectedWeekEntries.value = emptyList()
                _currentGeneratedSchedule.value = null
            }
            _success.value = "File removed successfully."
        }
    }

    fun shareTimetablePng(context: Context, pngPath: String) {
        try {
            val file = File(pngPath)
            if (!file.exists()) {
                _error.value = "Timetable image does not exist. Please generate it first."
                return
            }
            val contentUri = FileProvider.getUriForFile(
                context, "${context.packageName}.fileprovider", file
            )
            val shareIntent = Intent().apply {
                action = Intent.ACTION_SEND
                putExtra(Intent.EXTRA_STREAM, contentUri)
                type = "image/png"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(shareIntent, "Share Timetable"))
        } catch (e: Exception) {
            _error.value = "Failed to share image: ${e.message}"
        }
    }

    fun clearMessages() { _error.value = null; _success.value = null }

    fun setError(message: String?) { _error.value = message }
}

class TimetableViewModelFactory(private val repository: TimetableRepository) :
    androidx.lifecycle.ViewModelProvider.Factory {
    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(TimetableViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return TimetableViewModel(repository) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}

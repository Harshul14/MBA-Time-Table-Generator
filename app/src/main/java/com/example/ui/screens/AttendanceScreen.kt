package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.example.domain.AttendanceCalculator
import com.example.domain.AttendanceDashboardState
import com.example.domain.AttendanceFilter
import com.example.domain.AttendanceHealth
import com.example.domain.SubjectAttendanceSummary
import com.example.ui.TimetableViewModel

private val EmeraldGreen = Color(0xFF10B981)
private val AmberWarning = Color(0xFFF59E0B)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttendanceScreen(viewModel: TimetableViewModel, navController: NavController) {
    val dashboardState by viewModel.attendanceDashboardState.collectAsState()
    val detectedTrimester by viewModel.detectedTrimester.collectAsState()
    val selectedDivision by viewModel.selectedDivision.collectAsState()

    var selectedFilter by remember { mutableStateOf(AttendanceFilter.ALL) }
    val filteredSubjects = remember(dashboardState.subjects, selectedFilter) {
        AttendanceCalculator.filterSubjects(dashboardState.subjects, selectedFilter)
    }

    Scaffold(
        topBar = {
            LargeTopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Attendance",
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "Batch 17 $detectedTrimester (Division $selectedDivision)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                },
                actions = {
                    Box(
                        modifier = Modifier
                            .padding(end = 16.dp)
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.secondaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "17$selectedDivision",
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            fontSize = 14.sp
                        )
                    }
                },
                colors = TopAppBarDefaults.largeTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)
        ) {
            // ── Overall Hero Summary Card ──────────────────────────
            item {
                AttendanceHeroCard(state = dashboardState)
            }

            // ── Empty State CTA when nothing marked yet ────────────
            if (dashboardState.totalMarked == 0) {
                item {
                    EmptyAttendanceCard(
                        division = selectedDivision,
                        onNavigateToTimetable = {
                            navController.navigate("timetable") {
                                popUpTo("home") { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                    )
                }
            }

            // ── Filter Chips Row ───────────────────────────────────
            if (dashboardState.subjects.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = selectedFilter == AttendanceFilter.ALL,
                            onClick = { selectedFilter = AttendanceFilter.ALL },
                            label = { Text("All (${dashboardState.subjects.size})") },
                            modifier = Modifier.testTag("attendance_filter_all")
                        )
                        val markedCount = dashboardState.subjects.count { it.totalMarked > 0 }
                        FilterChip(
                            selected = selectedFilter == AttendanceFilter.MARKED,
                            onClick = { selectedFilter = AttendanceFilter.MARKED },
                            label = { Text("Marked ($markedCount)") },
                            modifier = Modifier.testTag("attendance_filter_marked")
                        )
                        val belowCount = dashboardState.subjects.count {
                            it.totalMarked > 0 && (it.percentage ?: 100.0) < 75.0
                        }
                        FilterChip(
                            selected = selectedFilter == AttendanceFilter.BELOW_75,
                            onClick = { selectedFilter = AttendanceFilter.BELOW_75 },
                            label = { Text("Below 75% ($belowCount)") },
                            modifier = Modifier.testTag("attendance_filter_below_75")
                        )
                    }
                }

                item {
                    Text(
                        text = "Subject Breakdown",
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }

                if (filteredSubjects.isEmpty()) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            )
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = if (selectedFilter == AttendanceFilter.BELOW_75) {
                                        EmeraldGreen
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                    },
                                    modifier = Modifier.size(36.dp)
                                )
                                Text(
                                    text = when (selectedFilter) {
                                        AttendanceFilter.BELOW_75 -> "No subjects below 75%!"
                                        AttendanceFilter.MARKED -> "No subjects marked yet."
                                        AttendanceFilter.ALL -> "No scheduled subjects found."
                                    },
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = when (selectedFilter) {
                                        AttendanceFilter.BELOW_75 -> "All marked subjects are meeting the 75% threshold."
                                        else -> "Mark classes on the Timetable tab to track them here."
                                    },
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                } else {
                    items(filteredSubjects, key = { it.subjectKey }) { subject ->
                        SubjectAttendanceCard(subject = subject)
                    }
                }
            }
        }
    }
}

@Composable
private fun AttendanceHeroCard(state: AttendanceDashboardState) {
    val healthColor = healthColorFor(state.overallHealth)
    val healthLabel = when (state.overallHealth) {
        AttendanceHealth.ON_TRACK -> "On Track"
        AttendanceHealth.BORDERLINE -> "Borderline"
        AttendanceHealth.LOW -> "Low Attendance"
        AttendanceHealth.NONE -> "Not Started"
    }
    val healthIcon = when (state.overallHealth) {
        AttendanceHealth.ON_TRACK -> Icons.Default.CheckCircle
        AttendanceHealth.BORDERLINE -> Icons.Default.Warning
        AttendanceHealth.LOW -> Icons.Default.Warning
        AttendanceHealth.NONE -> Icons.Default.Info
    }
    val progressFraction = ((state.overallPercentage ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Overall Attendance",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = AttendanceCalculator.formatPercentage(state.overallPercentage),
                        fontSize = 40.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = if (state.overallHealth == AttendanceHealth.NONE) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            healthColor
                        },
                        modifier = Modifier.testTag("attendance_overall_percentage")
                    )
                }

                Surface(
                    color = healthColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = healthIcon,
                            contentDescription = null,
                            tint = healthColor,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = healthLabel,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = healthColor
                        )
                    }
                }
            }

            LinearProgressIndicator(
                progress = { progressFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(RoundedCornerShape(5.dp)),
                color = healthColor,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                StatSummaryTile(
                    label = "Attended",
                    value = state.attendedTotal.toString(),
                    accentColor = EmeraldGreen,
                    icon = Icons.Default.Check,
                    testTag = "attendance_total_attended",
                    modifier = Modifier.weight(1f)
                )
                StatSummaryTile(
                    label = "Missed",
                    value = state.missedTotal.toString(),
                    accentColor = MaterialTheme.colorScheme.error,
                    icon = Icons.Default.Close,
                    testTag = "attendance_total_missed",
                    modifier = Modifier.weight(1f)
                )
                StatSummaryTile(
                    label = "Total Marked",
                    value = state.totalMarked.toString(),
                    accentColor = MaterialTheme.colorScheme.primary,
                    icon = Icons.Default.DateRange,
                    testTag = "attendance_total_marked",
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun StatSummaryTile(
    label: String,
    value: String,
    accentColor: Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = value,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag(testTag)
            )
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SubjectAttendanceCard(subject: SubjectAttendanceSummary) {
    val healthColor = healthColorFor(subject.health)
    val progressFraction = ((subject.percentage ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = subject.title,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!subject.faculty.isNullOrBlank()) {
                        Text(
                            text = subject.faculty,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Surface(
                    color = healthColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        text = AttendanceCalculator.formatPercentage(subject.percentage),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = healthColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            LinearProgressIndicator(
                progress = { progressFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
                color = healthColor,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Attended: ${subject.attendedCount}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = EmeraldGreen
                    )
                    Text(
                        text = "Missed: ${subject.missedCount}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.error
                    )
                    Text(
                        text = "Marked: ${subject.totalMarked}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            val sessionMeta = buildList {
                if (subject.latestSessionNumber != null) {
                    add("Latest: Session ${subject.latestSessionNumber}")
                }
                if (subject.totalScheduledSessions > 0) {
                    add("Scheduled: ${subject.totalScheduledSessions}")
                }
            }.joinToString(" • ")

            if (sessionMeta.isNotEmpty()) {
                Text(
                    text = sessionMeta,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                )
            }
        }
    }
}

@Composable
private fun EmptyAttendanceCard(
    division: String,
    onNavigateToTimetable: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("attendance_empty_state_card"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.DateRange,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp)
                )
            }
            Text(
                text = "No Attendance Marked Yet",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Text(
                text = "Open your Division $division weekly timetable and tap P (Attended) or A (Missed) on any scheduled class card.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                textAlign = TextAlign.Center
            )
            Button(
                onClick = onNavigateToTimetable,
                modifier = Modifier.testTag("attendance_go_to_timetable_button")
            ) {
                Icon(Icons.Default.DateRange, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Go to Timetable")
            }
        }
    }
}

@Composable
private fun healthColorFor(health: AttendanceHealth): Color = when (health) {
    AttendanceHealth.ON_TRACK -> EmeraldGreen
    AttendanceHealth.BORDERLINE -> AmberWarning
    AttendanceHealth.LOW -> MaterialTheme.colorScheme.error
    AttendanceHealth.NONE -> MaterialTheme.colorScheme.onSurfaceVariant
}

package com.example.eaexecutiveassistant.features.report

import android.content.Context
import android.content.Intent
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import com.example.eaexecutiveassistant.core.data.local.dao.AuditLogDao
import com.example.eaexecutiveassistant.core.data.local.dao.CalendarEventDao
import com.example.eaexecutiveassistant.core.data.local.dao.SavedReportDao
import com.example.eaexecutiveassistant.core.data.local.dao.TaskDao
import com.example.eaexecutiveassistant.core.data.local.dao.UserDao
import com.example.eaexecutiveassistant.core.data.local.entity.AuditLogEntity
import com.example.eaexecutiveassistant.core.data.local.entity.CalendarEventEntity
import com.example.eaexecutiveassistant.core.data.local.entity.SavedReportEntity
import com.example.eaexecutiveassistant.core.data.local.entity.TaskEntity
import com.example.eaexecutiveassistant.core.data.local.entity.UserEntity
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.example.eaexecutiveassistant.theme.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*
import javax.inject.Inject

// ─────────────────────────────────────────────
// DATA CLASSES
// ─────────────────────────────────────────────

data class ReportData(
    val startDate: Long,
    val endDate: Long,
    val userName: String,
    val userEmail: String,            // Target User Email
    val generatedByEmail: String,     // Admin Email
    val adminName: String,            // Admin Display Name
    val generatedAt: Long,
    val completedTasks: List<TaskEntity>,
    val todayEvents: List<CalendarEventEntity>,
    val auditLogs: List<AuditLogEntity>
)

sealed class ReportState {
    object Loading : ReportState()
    object Empty : ReportState()
    data class Success(val data: ReportData) : ReportState()
}

// ─────────────────────────────────────────────
// VIEW MODEL
// ─────────────────────────────────────────────

@HiltViewModel
class ReportViewModel @Inject constructor(
    private val taskDao: TaskDao,
    private val calendarEventDao: CalendarEventDao,
    private val auditLogDao: AuditLogDao,
    private val reportDao: SavedReportDao,
    private val userDao: UserDao,
    private val prefs: EAPreferences,
    private val firestore: com.google.firebase.firestore.FirebaseFirestore,
    private val syncManager: com.example.eaexecutiveassistant.core.sync.SyncManager
) : ViewModel() {

    private val _startDate = MutableStateFlow(todayStartMs())
    val startDate: StateFlow<Long> = _startDate.asStateFlow()

    private val _endDate = MutableStateFlow(todayEndMs())
    val endDate: StateFlow<Long> = _endDate.asStateFlow()

    private val _selectedPeriod = MutableStateFlow("DAILY")
    val selectedPeriod: StateFlow<String> = _selectedPeriod.asStateFlow()

    private val _priorityFilter = MutableStateFlow("ALL")
    val priorityFilter: StateFlow<String> = _priorityFilter.asStateFlow()

    private val _targetUserEmail = MutableStateFlow("ALL")
    val targetUserEmail: StateFlow<String> = _targetUserEmail.asStateFlow()

    val userId = prefs.userId.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val userEmail = prefs.userEmail.stateIn(viewModelScope, SharingStarted.Eagerly, "")

    val allUsers: StateFlow<List<UserEntity>> = userDao.getAllUsers()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val assignedUserEmails: StateFlow<List<String>> = combine(taskDao.getAllTasks(), allUsers, userEmail, userId) { tasks, users, uemail, uid ->
        val safeUid = (uid ?: "").trim().lowercase()
        val safeEmail = (uemail ?: "").trim().lowercase()
        val userMapByUid = users.associateBy { it.id.trim().lowercase() }
        val emailsSet = mutableSetOf<String>()

        tasks.forEach { task ->
            val assignedTo = (task.assignedTo ?: "").trim().lowercase()
            val assignedBy = task.assignedBy.trim().lowercase()

            val isCreator = assignedBy.isNotBlank() && (assignedBy == safeUid || assignedBy == safeEmail)
            val isTarget = assignedTo.isNotBlank() && (assignedTo == safeUid || assignedTo == safeEmail)

            if (isCreator || isTarget) {
                if (assignedTo.contains("@")) emailsSet.add(assignedTo)
                else if (assignedTo.isNotBlank()) userMapByUid[assignedTo]?.email?.takeIf { it.contains("@") }?.let { emailsSet.add(it.lowercase()) }

                if (assignedBy.contains("@")) emailsSet.add(assignedBy)
                else if (assignedBy.isNotBlank()) userMapByUid[assignedBy]?.email?.takeIf { it.contains("@") }?.let { emailsSet.add(it.lowercase()) }
            }
        }

        if (safeEmail.contains("@")) emailsSet.add(safeEmail)
        emailsSet.sorted()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private var hasPreselectedTargetEmail = false

    init {
        viewModelScope.launch {
            combine(taskDao.getAllTasks(), allUsers, userEmail, userId) { tasks, users, uemail, uid ->
                val safeUid = (uid ?: "").trim().lowercase()
                val safeEmail = (uemail ?: "").trim().lowercase()
                val userMapByUid = users.associateBy { it.id.trim().lowercase() }

                // Find the email of the user to whom I assigned a task (most recently assigned first)
                val sortedTasks = tasks.sortedByDescending { maxOf(it.createdAt, it.updatedAt) }
                var assignedTargetEmail: String? = null

                for (task in sortedTasks) {
                    val assignedBy = task.assignedBy.trim().lowercase()
                    val assignedTo = (task.assignedTo ?: "").trim().lowercase()

                    val isCreator = assignedBy.isNotBlank() && (assignedBy == safeUid || assignedBy == safeEmail)
                    val isOtherTarget = assignedTo.isNotBlank() && assignedTo != safeUid && assignedTo != safeEmail

                    if (isCreator && isOtherTarget) {
                        val resolvedEmail = if (assignedTo.contains("@")) {
                            assignedTo
                        } else {
                            userMapByUid[assignedTo]?.email?.takeIf { it.contains("@") }?.lowercase()
                        }
                        if (!resolvedEmail.isNullOrBlank()) {
                            assignedTargetEmail = resolvedEmail
                            break
                        }
                    }
                }

                // If no task assigned to someone else, look for any user email in allUsers that is not my email
                if (assignedTargetEmail == null) {
                    assignedTargetEmail = users.map { it.email.trim().lowercase() }
                        .firstOrNull { it.contains("@") && it != safeEmail }
                }

                assignedTargetEmail
            }.collect { preselected ->
                if (!hasPreselectedTargetEmail && !preselected.isNullOrBlank()) {
                    _targetUserEmail.value = preselected
                    hasPreselectedTargetEmail = true
                }
            }
        }
    }

    private val filterState = combine(_startDate, _endDate, _priorityFilter, _targetUserEmail) { s, e, p, t ->
        Quad(s, e, p, t)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val reportState: StateFlow<ReportState> = combine(filterState, userId, userEmail, allUsers) { quad, uid, email, usersList ->
        Tuple4(quad, uid, email, usersList)
    }.flatMapLatest { (quad, uid, email, usersList) ->
        val (start, end, priority, targetEmail) = quad
        if (uid.isNullOrBlank()) flowOf(ReportState.Empty)
        else {
            val s = minOf(start, end)
            val e = maxOf(start, end)
            val rangeStart = dayStartOf(s)
            val rangeEnd = dayEndOf(e)

            val targetUserObj = usersList.find { it.email.equals(targetEmail, ignoreCase = true) }
            val targetUid = (targetUserObj?.id ?: "").trim().lowercase()
            val targetEmailClean = targetEmail.trim().lowercase()

            combine(
                taskDao.getAllTasks(),
                calendarEventDao.getEventsBetween(rangeStart, rangeEnd),
                auditLogDao.getRecentLogsForUser(uid, 500)
            ) { tasks: List<TaskEntity>, events: List<CalendarEventEntity>, logs: List<AuditLogEntity> ->
                val safeUid = uid.trim().lowercase()
                val safeEmail = (email ?: "").trim().lowercase()
                val fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
                val fbUid = (fbUser?.uid ?: "").trim().lowercase()
                val fbEmail = (fbUser?.email ?: "").trim().lowercase()

                val myEmails = setOfNotNull(safeEmail.ifBlank { null }, fbEmail.ifBlank { null })
                val myUids = setOfNotNull(safeUid.ifBlank { null }, fbUid.ifBlank { null })

                val resolvedName = if (targetEmail == "ALL") (prefs.userDisplayName.firstOrNull()?.ifBlank { null } ?: "Executive") else (targetUserObj?.displayName ?: targetEmailClean)

                val completedTasks = tasks.filter { task ->
                    val creator = task.assignedBy.trim().lowercase()
                    val target = (task.assignedTo ?: "").trim().lowercase()

                    val isCreator = creator.isNotBlank() && (myUids.contains(creator) || myEmails.contains(creator))
                    val isTarget = target.isNotBlank() && (myUids.contains(target) || myEmails.contains(target))

                    val matchesPriority = priority == "ALL" || task.priority.equals(priority, ignoreCase = true)
                    val matchesTarget = if (targetEmail == "ALL") true else {
                        creator == targetEmailClean || (targetUid.isNotBlank() && creator == targetUid) ||
                        target == targetEmailClean || (targetUid.isNotBlank() && target == targetUid)
                    }

                    val isTaskInDateRange = task.updatedAt in rangeStart..rangeEnd || (task.dueDate != null && task.dueDate in rangeStart..rangeEnd)

                    (isCreator || isTarget) && task.status == "DONE" && isTaskInDateRange && matchesPriority && matchesTarget
                }.sortedByDescending { it.updatedAt }

                val todayEvents = events.filter { event ->
                    if (event.isDeleted) return@filter false
                    val creator = event.createdBy.trim().lowercase()

                    val attendeesStr = try {
                        com.google.gson.Gson().fromJson<List<String>>(event.attendees, object : com.google.gson.reflect.TypeToken<List<String>>() {}.type) ?: emptyList()
                    } catch (_: Exception) { emptyList<String>() }

                    val isCreator = creator.isNotBlank() && (myUids.contains(creator) || myEmails.contains(creator))
                    val isAttendee = attendeesStr.any { att ->
                        att.split(",", ";", " ").any { tok ->
                            val clean = tok.trim().lowercase()
                            clean.isNotBlank() && (myUids.contains(clean) || myEmails.contains(clean))
                        }
                    }

                    val matchesTarget = if (targetEmail == "ALL") true else {
                        creator == targetEmailClean || (targetUid.isNotBlank() && creator == targetUid) ||
                        attendeesStr.any { att ->
                            val clean = att.trim().lowercase()
                            clean == targetEmailClean || (targetUid.isNotBlank() && clean == targetUid)
                        }
                    }

                    (isCreator || isAttendee) && matchesTarget
                }

                val auditLogs = logs
                    .filter { it.timestamp in rangeStart..rangeEnd }
                    .distinctBy { it.id }

                val adminEmail = safeEmail.ifBlank { fbEmail.ifBlank { "admin@ea.com" } }
                val activeTargetEmail = if (targetEmail == "ALL" || targetEmail.isBlank()) adminEmail else targetEmailClean

                val adminUserObj = usersList.find { it.id.equals(safeUid, ignoreCase = true) || it.email.equals(adminEmail, ignoreCase = true) }
                val resolvedAdminName = prefs.userDisplayName.firstOrNull()?.ifBlank { null }
                    ?: adminUserObj?.displayName?.ifBlank { null }
                    ?: fbUser?.displayName?.ifBlank { null }
                    ?: "Administrator"

                val data = ReportData(
                    startDate        = rangeStart,
                    endDate          = rangeEnd,
                    userName         = resolvedName,
                    userEmail        = activeTargetEmail,
                    generatedByEmail = adminEmail,
                    adminName        = resolvedAdminName,
                    generatedAt      = System.currentTimeMillis(),
                    completedTasks   = completedTasks,
                    todayEvents      = todayEvents,
                    auditLogs        = auditLogs
                )

                if (completedTasks.isEmpty() && todayEvents.isEmpty() && auditLogs.isEmpty()) {
                    ReportState.Empty
                } else {
                    ReportState.Success(data)
                }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ReportState.Loading)

    fun setDateRange(startMs: Long, endMs: Long) {
        _selectedPeriod.value = "CUSTOM"
        _startDate.value = dayStartOf(startMs)
        _endDate.value = dayEndOf(endMs)
    }

    fun selectPeriod(period: String) {
        _selectedPeriod.value = period
        val cal = Calendar.getInstance()
        when (period) {
            "DAILY" -> {
                _startDate.value = todayStartMs()
                _endDate.value = todayEndMs()
            }
            "WEEKLY" -> {
                cal.firstDayOfWeek = Calendar.SUNDAY
                cal.set(Calendar.DAY_OF_WEEK, Calendar.SUNDAY)
                cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
                _startDate.value = cal.timeInMillis

                val endCal = cal.clone() as Calendar
                endCal.add(Calendar.DAY_OF_MONTH, 6)
                endCal.set(Calendar.HOUR_OF_DAY, 23); endCal.set(Calendar.MINUTE, 59); endCal.set(Calendar.SECOND, 59); endCal.set(Calendar.MILLISECOND, 999)
                _endDate.value = endCal.timeInMillis
            }
            "MONTHLY" -> {
                cal.set(Calendar.DAY_OF_MONTH, 1)
                cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
                _startDate.value = cal.timeInMillis
                cal.set(Calendar.DAY_OF_MONTH, cal.getActualMaximum(Calendar.DAY_OF_MONTH))
                cal.set(Calendar.HOUR_OF_DAY, 23); cal.set(Calendar.MINUTE, 59); cal.set(Calendar.SECOND, 59); cal.set(Calendar.MILLISECOND, 999)
                _endDate.value = cal.timeInMillis
            }
            "YEARLY" -> {
                cal.set(Calendar.DAY_OF_YEAR, 1)
                cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
                _startDate.value = cal.timeInMillis
                cal.set(Calendar.DAY_OF_YEAR, cal.getActualMaximum(Calendar.DAY_OF_YEAR))
                cal.set(Calendar.HOUR_OF_DAY, 23); cal.set(Calendar.MINUTE, 59); cal.set(Calendar.SECOND, 59); cal.set(Calendar.MILLISECOND, 999)
                _endDate.value = cal.timeInMillis
            }
        }
    }

    fun setPriorityFilter(priority: String) {
        _priorityFilter.value = priority
    }

    fun setTargetUserEmail(email: String) {
        _targetUserEmail.value = email
    }

    fun refreshReport() {
        syncManager.triggerImmediateSync()
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
private data class Tuple4<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

// ─────────────────────────────────────────────
// HELPERS
// ─────────────────────────────────────────────

private fun todayStartMs(): Long {
    val cal = Calendar.getInstance()
    cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0);      cal.set(Calendar.MILLISECOND, 0)
    return cal.timeInMillis
}

private fun todayEndMs(): Long {
    val cal = Calendar.getInstance()
    cal.set(Calendar.HOUR_OF_DAY, 23); cal.set(Calendar.MINUTE, 59)
    cal.set(Calendar.SECOND, 59);      cal.set(Calendar.MILLISECOND, 999)
    return cal.timeInMillis
}

private fun dayStartOf(ms: Long): Long {
    val cal = Calendar.getInstance()
    cal.timeInMillis = ms
    cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0);      cal.set(Calendar.MILLISECOND, 0)
    return cal.timeInMillis
}

private fun dayEndOf(ms: Long): Long {
    val cal = Calendar.getInstance()
    cal.timeInMillis = ms
    cal.set(Calendar.HOUR_OF_DAY, 23); cal.set(Calendar.MINUTE, 59)
    cal.set(Calendar.SECOND, 59);      cal.set(Calendar.MILLISECOND, 999)
    return cal.timeInMillis
}

private fun Long.toDateLabel(): String =
    SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(this))

private fun formatDateRange(startMs: Long, endMs: Long): String {
    val startStr = startMs.toDateLabel()
    val endStr = endMs.toDateLabel()
    return if (startStr == endStr) startStr else "$startStr – $endStr"
}

private fun Long.toTimeLabel(): String =
    SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(this))

private fun priorityColor(priority: String): Color = when (priority) {
    "URGENT" -> PriorityUrgent
    "HIGH"   -> PriorityHigh
    "LOW"    -> PriorityLow
    else     -> PriorityNormal
}

private fun buildShareText(
    data: ReportData,
    showTaskDesc: Boolean,
    showProof: Boolean,
    showEventLocation: Boolean,
    showAuditDetails: Boolean
): String = buildString {
    val fmt = SimpleDateFormat("MMMM d, yyyy", Locale.getDefault())
    val printTimeStr = SimpleDateFormat("MMMM d, yyyy  h:mm:ss a z", Locale.getDefault()).format(Date())

    appendLine("===========================================")
    appendLine("  DAILY ACCOMPLISHMENT & SYSTEM REPORT")
    appendLine("===========================================")
    appendLine("  Date Range   : ${formatDateRange(data.startDate, data.endDate)}")
    appendLine("  Admin Name   : ${data.adminName}")
    appendLine("  Admin Email  : ${data.generatedByEmail}")
    appendLine("  Target User Email : ${data.userEmail}")
    appendLine("  Printed On   : $printTimeStr")
    appendLine()
    appendLine("-------------------------------------------")
    appendLine("  SUMMARY")
    appendLine("-------------------------------------------")
    appendLine("  Tasks Completed   : ${data.completedTasks.size}")
    appendLine("  Events Attended   : ${data.todayEvents.size}")
    appendLine("  System Activities : ${data.auditLogs.size}")
    appendLine()
    if (data.completedTasks.isNotEmpty()) {
        appendLine("-------------------------------------------")
        appendLine("  COMPLETED TASKS")
        appendLine("-------------------------------------------")
        data.completedTasks.forEachIndexed { i, t ->
            appendLine("  ${i + 1}. [${t.priority}] ${t.title}")
            if (showTaskDesc && !t.description.isNullOrBlank()) {
                appendLine("     Description: ${t.description}")
            }
            if (showProof && (!t.proofImageUrl.isNullOrBlank() || !t.proofNote.isNullOrBlank())) {
                appendLine("     With Proof of Accomplishment: Yes")
                if (!t.proofNote.isNullOrBlank()) appendLine("     Proof Note : ${t.proofNote}")
            }
            val createdDateStr = SimpleDateFormat("MMM d, yyyy, h:mm a", Locale.getDefault()).format(Date(t.createdAt))
            val completedDateStr = SimpleDateFormat("MMM d, yyyy, h:mm a", Locale.getDefault()).format(Date(t.updatedAt))
            appendLine("     Created  : $createdDateStr")
            appendLine("     Completed: $completedDateStr")
        }
        appendLine()
    }
    if (data.todayEvents.isNotEmpty()) {
        appendLine("-------------------------------------------")
        appendLine("  CALENDAR EVENTS")
        appendLine("-------------------------------------------")
        data.todayEvents.forEachIndexed { i, e ->
            val dateStr = SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(e.startTime))
            val timeText = if (e.isAllDay) "$dateStr • All Day" else "$dateStr, ${e.startTime.toTimeLabel()} - ${e.endTime.toTimeLabel()}"
            val createdDateStr = SimpleDateFormat("MMM d, yyyy, h:mm a", Locale.getDefault()).format(Date(e.createdAt))
            appendLine("  ${i + 1}. ${e.title}  ($timeText)")
            appendLine("     Created  : $createdDateStr")
            if (showEventLocation && !e.location.isNullOrBlank()) {
                appendLine("     Location: @ ${e.location}")
            }
        }
        appendLine()
    }
    if (data.auditLogs.isNotEmpty()) {
        appendLine("-------------------------------------------")
        appendLine("  SYSTEM ACTIVITY LOG")
        appendLine("-------------------------------------------")
        data.auditLogs.forEach { log ->
            appendLine("  [${log.timestamp.toTimeLabel()}] ${log.action} - ${log.entityType}")
            if (showAuditDetails && !log.details.isNullOrBlank()) {
                appendLine("     Details: ${log.details}")
            }
        }
        appendLine()
    }
    appendLine("===========================================")
    appendLine("  END OF REPORT - Printed On: $printTimeStr")
    appendLine("===========================================")
}

// ─────────────────────────────────────────────
// NATIVE PRINT / PDF EXPORT METHOD WITH TIMESTAMP
// ─────────────────────────────────────────────

fun printReport(
    context: Context,
    data: ReportData,
    showTaskDesc: Boolean,
    showProof: Boolean,
    showEventLocation: Boolean,
    showAuditDetails: Boolean
) {
    val printManager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager
    if (printManager == null) {
        Toast.makeText(context, "Printing services not available on this device", Toast.LENGTH_SHORT).show()
        return
    }

    val printTimestamp = SimpleDateFormat("MMMM d, yyyy 'at' h:mm:ss a z", Locale.getDefault()).format(Date())
    val dateRangeStr = formatDateRange(data.startDate, data.endDate)

    val htmlBuilder = StringBuilder()
    htmlBuilder.append("""
        <!DOCTYPE html>
        <html>
        <head>
            <meta charset="utf-8"/>
            <style>
                body { font-family: 'Helvetica Neue', Helvetica, Arial, sans-serif; padding: 24px; color: #212121; line-height: 1.5; }
                .header-box { border-bottom: 3px solid #1A237E; padding-bottom: 12px; margin-bottom: 20px; }
                .timestamp-badge { background-color: #E8EAF6; color: #1A237E; font-size: 11px; font-weight: bold; padding: 6px 12px; border-radius: 6px; float: right; }
                h1 { color: #1A237E; margin: 0 0 4px 0; font-size: 22px; font-weight: 800; text-transform: uppercase; }
                .subtitle { color: #5C6BC0; font-size: 13px; margin: 0; font-weight: 600; }
                .meta-table { width: 100%; margin-bottom: 20px; border-collapse: collapse; }
                .meta-table td { padding: 6px 0; font-size: 13px; }
                .meta-label { color: #666; font-weight: bold; width: 160px; }
                h2 { color: #0D47A1; font-size: 15px; border-bottom: 1px solid #C5CAE9; padding-bottom: 6px; margin-top: 24px; text-transform: uppercase; letter-spacing: 0.5px; }
                table.data-table { width: 100%; border-collapse: collapse; margin-top: 8px; }
                table.data-table th, table.data-table td { border: 1px solid #E0E0E0; padding: 8px 10px; text-align: left; font-size: 12px; }
                table.data-table th { background-color: #F5F5F5; color: #1A237E; font-weight: bold; }
                .prio-badge { display: inline-block; padding: 2px 6px; border-radius: 4px; font-size: 10px; font-weight: bold; }
                .prio-URGENT { background-color: #FFEBEE; color: #C62828; }
                .prio-HIGH { background-color: #FFF3E0; color: #EF6C00; }
                .prio-NORMAL { background-color: #E8F5E9; color: #2E7D32; }
                .prio-LOW { background-color: #E3F2FD; color: #1565C0; }
                .footer-stamp { margin-top: 36px; border-top: 1px solid #B0BEC5; padding-top: 12px; text-align: center; font-size: 11px; color: #78909C; }
            </style>
        </head>
        <body>
            <div class="header-box">
                <span class="timestamp-badge">PRINTED ON: $printTimestamp</span>
                <h1>Executive Assistant Application</h1>
                <p class="subtitle">Official Accomplishment Report</p>
            </div>

            <table class="meta-table">
                <tr><td class="meta-label">Date Range:</td><td><b>$dateRangeStr</b></td></tr>
                <tr><td class="meta-label">Admin Name:</td><td><b>${data.adminName}</b></td></tr>
                <tr><td class="meta-label">Admin Email:</td><td><b>${data.generatedByEmail}</b></td></tr>
                <tr><td class="meta-label">Target User Email:</td><td><b>${data.userEmail}</b></td></tr>
                <tr><td class="meta-label">Print Timestamp:</td><td><b>$printTimestamp</b></td></tr>
            </table>
    """.trimIndent())

    // 1. Completed Tasks Section
    if (data.completedTasks.isNotEmpty()) {
        htmlBuilder.append("<h2>Completed Tasks (${data.completedTasks.size})</h2>")
        htmlBuilder.append("<table class=\"data-table\"><thead><tr><th>Priority</th><th>Task Title</th>")
        if (showTaskDesc) htmlBuilder.append("<th>Description</th>")
        if (showProof) htmlBuilder.append("<th>Proof of Accomplishment</th>")
        htmlBuilder.append("<th>Created At</th><th>Completed At</th></tr></thead><tbody>")
        data.completedTasks.forEach { task ->
            htmlBuilder.append("<tr>")
            htmlBuilder.append("<td><span class=\"prio-badge prio-${task.priority}\">${task.priority}</span></td>")
            htmlBuilder.append("<td><b>${task.title}</b></td>")
            if (showTaskDesc) htmlBuilder.append("<td>${task.description ?: "-"}</td>")
            if (showProof) {
                val hasProof = !task.proofImageUrl.isNullOrBlank() || !task.proofNote.isNullOrBlank()
                if (hasProof) {
                    val noteHtml = if (!task.proofNote.isNullOrBlank()) "<div><b>Note:</b> ${task.proofNote}</div>" else ""
                    htmlBuilder.append("<td><b>With Proof of Accomplishment: Yes</b>$noteHtml</td>")
                } else {
                    htmlBuilder.append("<td>-</td>")
                }
            }
            val createdDateStr = SimpleDateFormat("MMM d, yyyy, h:mm a", Locale.getDefault()).format(Date(task.createdAt))
            val completedDateStr = SimpleDateFormat("MMM d, yyyy, h:mm a", Locale.getDefault()).format(Date(task.updatedAt))
            htmlBuilder.append("<td>$createdDateStr</td>")
            htmlBuilder.append("<td>$completedDateStr</td>")
            htmlBuilder.append("</tr>")
        }
        htmlBuilder.append("</tbody></table>")
    }

    // 2. Calendar Events Section
    if (data.todayEvents.isNotEmpty()) {
        htmlBuilder.append("<h2>Calendar Events (${data.todayEvents.size})</h2>")
        htmlBuilder.append("<table class=\"data-table\"><thead><tr><th>Category</th><th>Event Title</th><th>Schedule</th><th>Created At</th>")
        if (showEventLocation) htmlBuilder.append("<th>Location</th>")
        htmlBuilder.append("</tr></thead><tbody>")
        data.todayEvents.forEach { event ->
            val dateStr = SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(event.startTime))
            val timeText = if (event.isAllDay) "$dateStr • All Day Event" else "$dateStr, ${event.startTime.toTimeLabel()} - ${event.endTime.toTimeLabel()}"
            val createdDateStr = SimpleDateFormat("MMM d, yyyy, h:mm a", Locale.getDefault()).format(Date(event.createdAt))
            htmlBuilder.append("<tr>")
            htmlBuilder.append("<td><b>${event.category}</b></td>")
            htmlBuilder.append("<td><b>${event.title}</b></td>")
            htmlBuilder.append("<td>$timeText</td>")
            htmlBuilder.append("<td>$createdDateStr</td>")
            if (showEventLocation) htmlBuilder.append("<td>${event.location ?: "-"}</td>")
            htmlBuilder.append("</tr>")
        }
        htmlBuilder.append("</tbody></table>")
    }

    htmlBuilder.append("""
            <div class="footer-stamp">
                Executive Assistant Application &bull; Document Audit Trail &bull; Printed On: <b>$printTimestamp</b>
            </div>
        </body>
        </html>
    """.trimIndent())

    val webView = WebView(context)
    webView.webViewClient = object : WebViewClient() {
        override fun onPageFinished(view: WebView?, url: String?) {
            val printAdapter = webView.createPrintDocumentAdapter("EA_Report_${System.currentTimeMillis()}")
            val jobName = "EA_Report_${SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date())}"
            printManager.print(jobName, printAdapter, null)
        }
    }
    webView.loadDataWithBaseURL(null, htmlBuilder.toString(), "text/html", "utf-8", null)
}

// ─────────────────────────────────────────────
// DATE RANGE PICKER DIALOG
// ─────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReportDateRangePickerDialog(
    startMs: Long,
    endMs: Long,
    onConfirm: (Long, Long) -> Unit,
    onDismiss: () -> Unit
) {
    val state = rememberDateRangePickerState(
        initialSelectedStartDateMillis = startMs,
        initialSelectedEndDateMillis = endMs
    )
    val datePickerColors = DatePickerDefaults.colors(
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        headlineContentColor = MaterialTheme.colorScheme.onSurface,
        weekdayContentColor = EAPrimary,
        subheadContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        yearContentColor = MaterialTheme.colorScheme.onSurface,
        currentYearContentColor = EAPrimary,
        selectedYearContentColor = Color.White,
        selectedYearContainerColor = EAPrimary,
        dayContentColor = MaterialTheme.colorScheme.onSurface,
        disabledDayContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
        selectedDayContentColor = Color.White,
        disabledSelectedDayContentColor = Color.White.copy(alpha = 0.38f),
        selectedDayContainerColor = EAPrimary,
        disabledSelectedDayContainerColor = EAPrimary.copy(alpha = 0.38f),
        todayContentColor = EAPrimary,
        todayDateBorderColor = EAPrimary,
        dayInSelectionRangeContentColor = EAPrimary,
        dayInSelectionRangeContainerColor = EAPrimary.copy(alpha = 0.18f)
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                val selStart = state.selectedStartDateMillis ?: startMs
                val selEnd = state.selectedEndDateMillis ?: selStart
                onConfirm(selStart, selEnd)
                onDismiss()
            }) { Text("Apply Filter", fontWeight = FontWeight.Bold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    ) { DateRangePicker(state = state, colors = datePickerColors, modifier = Modifier.height(420.dp)) }
}

// ─────────────────────────────────────────────
// STAT CARD & SECTION HEADERS
// ─────────────────────────────────────────────

@Composable
private fun StatCard(
    label: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.height(96.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(3.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Box(
                modifier = Modifier.size(32.dp).background(accentColor.copy(alpha = 0.15f), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) { Icon(icon, null, tint = accentColor, modifier = Modifier.size(18.dp)) }
            Column {
                Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold, color = accentColor)
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun SectionHeader(
    title: String,
    count: Int,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    color: Color,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    Card(
        onClick = onToggle,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.08f)),
        border = BorderStroke(1.dp, color.copy(alpha = 0.25f))
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier.size(36.dp).background(color.copy(alpha = 0.18f), CircleShape),
                contentAlignment = Alignment.Center
            ) { Icon(icon, null, tint = color, modifier = Modifier.size(20.dp)) }
            Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Badge(containerColor = color.copy(alpha = 0.2f)) {
                Text("$count", color = color, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
            }
            Icon(
                if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                null, tint = color.copy(alpha = 0.7f), modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun CompletedTaskRow(task: TaskEntity, showDesc: Boolean, showProof: Boolean) {
    val prioColor = priorityColor(task.priority)
    val hasProof = !task.proofImageUrl.isNullOrBlank() || !task.proofNote.isNullOrBlank()

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Default.CheckCircle, null, tint = EASuccess, modifier = Modifier.size(22.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(task.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (showDesc && !task.description.isNullOrBlank()) {
                        Text(task.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    val createdDateStr = remember(task.createdAt) { SimpleDateFormat("MMM d, yyyy, h:mm a", Locale.getDefault()).format(Date(task.createdAt)) }
                    val completedDateStr = remember(task.updatedAt) { SimpleDateFormat("MMM d, yyyy, h:mm a", Locale.getDefault()).format(Date(task.updatedAt)) }
                    Text("Created: $createdDateStr • Completed: $completedDateStr", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Surface(shape = RoundedCornerShape(6.dp), color = prioColor.copy(alpha = 0.15f)) {
                    Text(task.priority, style = MaterialTheme.typography.labelSmall, color = prioColor, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp))
                }
            }

            if (showProof && hasProof) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = EASuccess.copy(alpha = 0.12f),
                    border = BorderStroke(0.5.dp, EASuccess.copy(alpha = 0.3f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Default.PhotoCamera, null, tint = EASuccess, modifier = Modifier.size(14.dp))
                            Text("With Proof of Accomplishment: Yes", style = MaterialTheme.typography.labelSmall, color = EASuccess, fontWeight = FontWeight.Bold)
                        }
                        if (!task.proofNote.isNullOrBlank()) {
                            Text("Note: ${task.proofNote}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EventRow(event: CalendarEventEntity, showLocation: Boolean) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.Event, null, tint = EventMeeting, modifier = Modifier.size(22.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(event.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val dateStr = remember(event.startTime) { SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(event.startTime)) }
                val timeText = if (event.isAllDay) "$dateStr • All Day Event" else "$dateStr, ${event.startTime.toTimeLabel()} - ${event.endTime.toTimeLabel()}"
                val createdDateStr = remember(event.createdAt) { SimpleDateFormat("MMM d, yyyy, h:mm a", Locale.getDefault()).format(Date(event.createdAt)) }
                Text(timeText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Created: $createdDateStr", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f))
                if (showLocation && !event.location.isNullOrBlank()) {
                    Text("@ ${event.location}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Surface(shape = RoundedCornerShape(6.dp), color = EventMeeting.copy(alpha = 0.12f)) {
                Text(event.category, style = MaterialTheme.typography.labelSmall, color = EventMeeting, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp))
            }
        }
    }
}

@Composable
private fun AuditLogRow(log: AuditLogEntity, showDetails: Boolean) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.History, null, tint = EAInfo, modifier = Modifier.size(18.dp).padding(top = 2.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(log.action, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                    Surface(shape = RoundedCornerShape(4.dp), color = EAInfo.copy(alpha = 0.12f)) {
                        Text(log.entityType, style = MaterialTheme.typography.labelSmall, color = EAInfo, modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
                    }
                }
                if (showDetails && !log.details.isNullOrBlank()) {
                    Text(log.details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Text(log.timestamp.toTimeLabel(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

// ─────────────────────────────────────────────
// MAIN SCREEN
// ─────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportModuleScreen(
    onBack: () -> Unit,
    vm: ReportViewModel = hiltViewModel()
) {
    val context            = LocalContext.current
    val startDate          by vm.startDate.collectAsState()
    val endDate            by vm.endDate.collectAsState()
    val selectedPeriod     by vm.selectedPeriod.collectAsState()
    val priorityFilter     by vm.priorityFilter.collectAsState()
    val targetUserEmail    by vm.targetUserEmail.collectAsState()
    val assignedUserEmails by vm.assignedUserEmails.collectAsState()
    val reportState        by vm.reportState.collectAsState()

    var showDatePicker    by remember { mutableStateOf(false) }
    var showFilterOptions by remember { mutableStateOf(false) }

    // Projection Checkboxes
    var showTaskDesc      by remember { mutableStateOf(true) }
    var showProof         by remember { mutableStateOf(true) }
    var showEventLocation by remember { mutableStateOf(true) }
    var showAuditDetails  by remember { mutableStateOf(true) }

    var tasksExpanded  by remember { mutableStateOf(true) }
    var eventsExpanded by remember { mutableStateOf(true) }
    var auditExpanded  by remember { mutableStateOf(false) }

    if (showDatePicker) {
        ReportDateRangePickerDialog(
            startMs   = startDate,
            endMs     = endDate,
            onConfirm = { s, e -> vm.setDateRange(s, e) },
            onDismiss = { showDatePicker = false }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                },
                title = {
                    Column {
                        Text("Report Module", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("Accomplishment Reports", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                actions = {
                    IconButton(onClick = { showFilterOptions = !showFilterOptions }) {
                        Icon(Icons.Default.FilterList, "Filter & Projection Options", tint = if (showFilterOptions) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    }
                    if (reportState is ReportState.Success) {
                        val data = (reportState as ReportState.Success).data
                        IconButton(onClick = { shareReport(context, buildShareText(data, showTaskDesc, showProof, showEventLocation, showAuditDetails)) }) {
                            Icon(Icons.Default.Share, "Share Report Text", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    IconButton(onClick = { vm.refreshReport() }) {
                        Icon(Icons.Default.Refresh, "Refresh")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {

            // Date Range Bar & Filter Toggle
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    var periodDropdownExpanded by remember { mutableStateOf(false) }

                    Box {
                        AssistChip(
                            onClick = { periodDropdownExpanded = true },
                            label = {
                                val labelText = when (selectedPeriod) {
                                    "DAILY" -> "Daily (${startDate.toDateLabel()})"
                                    "WEEKLY" -> "Weekly (This Week)"
                                    "MONTHLY" -> "Monthly (This Month)"
                                    "YEARLY" -> "Yearly (This Year)"
                                    else -> formatDateRange(startDate, endDate)
                                }
                                Text(labelText, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                            },
                            leadingIcon = { Icon(Icons.Default.DateRange, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary) },
                            trailingIcon = { Icon(Icons.Default.ArrowDropDown, null, Modifier.size(16.dp)) },
                            shape = RoundedCornerShape(12.dp)
                        )

                        DropdownMenu(
                            expanded = periodDropdownExpanded,
                            onDismissRequest = { periodDropdownExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Daily (Today)", fontWeight = if (selectedPeriod == "DAILY") FontWeight.Bold else FontWeight.Normal) },
                                onClick = { vm.selectPeriod("DAILY"); periodDropdownExpanded = false },
                                leadingIcon = { Icon(Icons.Default.Today, null, tint = MaterialTheme.colorScheme.primary) }
                            )
                            DropdownMenuItem(
                                text = { Text("Weekly (This Week)", fontWeight = if (selectedPeriod == "WEEKLY") FontWeight.Bold else FontWeight.Normal) },
                                onClick = { vm.selectPeriod("WEEKLY"); periodDropdownExpanded = false },
                                leadingIcon = { Icon(Icons.Default.ViewWeek, null, tint = MaterialTheme.colorScheme.primary) }
                            )
                            DropdownMenuItem(
                                text = { Text("Monthly (This Month)", fontWeight = if (selectedPeriod == "MONTHLY") FontWeight.Bold else FontWeight.Normal) },
                                onClick = { vm.selectPeriod("MONTHLY"); periodDropdownExpanded = false },
                                leadingIcon = { Icon(Icons.Default.CalendarMonth, null, tint = MaterialTheme.colorScheme.primary) }
                            )
                            DropdownMenuItem(
                                text = { Text("Yearly (This Year)", fontWeight = if (selectedPeriod == "YEARLY") FontWeight.Bold else FontWeight.Normal) },
                                onClick = { vm.selectPeriod("YEARLY"); periodDropdownExpanded = false },
                                leadingIcon = { Icon(Icons.Default.CalendarToday, null, tint = MaterialTheme.colorScheme.primary) }
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("Custom Date Range…", fontWeight = if (selectedPeriod == "CUSTOM") FontWeight.Bold else FontWeight.Normal) },
                                onClick = { periodDropdownExpanded = false; showDatePicker = true },
                                leadingIcon = { Icon(Icons.Default.EditCalendar, null, tint = MaterialTheme.colorScheme.secondary) }
                            )
                        }
                    }

                    FilterChip(
                        selected = showFilterOptions,
                        onClick = { showFilterOptions = !showFilterOptions },
                        label = { Text("Filters", style = MaterialTheme.typography.labelMedium) },
                        leadingIcon = { Icon(Icons.Default.Tune, null, Modifier.size(16.dp)) },
                        shape = RoundedCornerShape(12.dp)
                    )
                }
            }

            // Filter & Field Projection Panel
            if (showFilterOptions) {
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Database Filters & Column Projection", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            
                            // Target User Email Filter Chips (Assigned Users Only)
                            if (assignedUserEmails.isNotEmpty()) {
                                Text("Filter by User Email (Assigned Users):", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    FilterChip(
                                        selected = targetUserEmail == "ALL",
                                        onClick = { vm.setTargetUserEmail("ALL") },
                                        label = { Text("ALL", style = MaterialTheme.typography.labelSmall) },
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    assignedUserEmails.forEach { email ->
                                        FilterChip(
                                            selected = targetUserEmail.equals(email, ignoreCase = true),
                                            onClick = { vm.setTargetUserEmail(email) },
                                            label = { Text(email, style = MaterialTheme.typography.labelSmall) },
                                            shape = RoundedCornerShape(8.dp)
                                        )
                                    }
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                            }

                            // Task Priority Filter Chips
                            Text("Task Priority Filter:", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf("ALL", "URGENT", "HIGH", "NORMAL", "LOW").forEach { prio ->
                                    FilterChip(
                                        selected = priorityFilter == prio,
                                        onClick = { vm.setPriorityFilter(prio) },
                                        label = { Text(prio, style = MaterialTheme.typography.labelSmall) },
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                }
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))

                            Text("Projected Report Fields (Columns):", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                            
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { showTaskDesc = !showTaskDesc }) {
                                Checkbox(checked = showTaskDesc, onCheckedChange = { showTaskDesc = it })
                                Text("Include Task Descriptions", style = MaterialTheme.typography.bodySmall)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { showProof = !showProof }) {
                                Checkbox(checked = showProof, onCheckedChange = { showProof = it })
                                Text("Include Proof of Accomplishment Text", style = MaterialTheme.typography.bodySmall)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { showEventLocation = !showEventLocation }) {
                                Checkbox(checked = showEventLocation, onCheckedChange = { showEventLocation = it })
                                Text("Include Event Locations", style = MaterialTheme.typography.bodySmall)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { showAuditDetails = !showAuditDetails }) {
                                Checkbox(checked = showAuditDetails, onCheckedChange = { showAuditDetails = it })
                                Text("Include Audit Details", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }

            when (val state = reportState) {

                is ReportState.Loading -> item {
                    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 64.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                            Text("Querying database records…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                is ReportState.Empty -> item {
                    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 56.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.Assessment, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f), modifier = Modifier.size(72.dp))
                            Text("No Activity Found", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                "No completed tasks, events, or system\nactivity were found for the selected date range and target user.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(onClick = { showDatePicker = true }, shape = RoundedCornerShape(12.dp)) {
                                Icon(Icons.Default.CalendarToday, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Change Date Range")
                            }
                        }
                    }
                }

                is ReportState.Success -> {
                    val data = state.data

                    // Report Header Card
                    item {
                        Card(
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Brush.linearGradient(listOf(GradientStart, GradientMid, GradientEnd)), RoundedCornerShape(20.dp))
                                    .padding(20.dp)
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Icon(Icons.Default.Assignment, null, tint = Color.White, modifier = Modifier.size(20.dp))
                                        Text("ACCOMPLISHMENT REPORT", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.9f), fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                                    }
                                    Text(formatDateRange(data.startDate, data.endDate), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold, color = Color.White)
                                    Spacer(Modifier.height(4.dp))
                                    HorizontalDivider(color = Color.White.copy(alpha = 0.25f), thickness = 1.dp)
                                    Spacer(Modifier.height(4.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Icon(Icons.Default.Person, null, tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(14.dp))
                                        Text("User: ${data.userEmail}", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.9f), fontWeight = FontWeight.Medium)
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Icon(Icons.Default.AdminPanelSettings, null, tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(14.dp))
                                        Text("Admin: ${data.adminName} (${data.generatedByEmail})", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.9f), fontWeight = FontWeight.Medium)
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Icon(Icons.Default.Schedule, null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(12.dp))
                                        Text("Generated ${data.generatedAt.toTimeLabel()}", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.75f))
                                    }
                                }
                            }
                        }
                    }

                    // Summary stats
                    item {
                        val highPrioDone = data.completedTasks.count { it.priority == "URGENT" || it.priority == "HIGH" }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            StatCard("Tasks Done", "${data.completedTasks.size}", Icons.Default.CheckCircle, EASuccess, modifier = Modifier.weight(1f))
                            StatCard("Events", "${data.todayEvents.size}", Icons.Default.Event, EventMeeting, modifier = Modifier.weight(1f))
                            StatCard("Priority", "$highPrioDone", Icons.Default.PriorityHigh, PriorityUrgent, modifier = Modifier.weight(1f))
                        }
                    }

                    // Completed Tasks Section
                    item {
                        SectionHeader("Completed Tasks", data.completedTasks.size, Icons.Default.TaskAlt, EASuccess, tasksExpanded) { tasksExpanded = !tasksExpanded }
                    }
                    if (tasksExpanded) {
                        if (data.completedTasks.isEmpty()) {
                            item { Text("  No tasks matching filter.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp, top = 4.dp)) }
                        } else {
                            items(data.completedTasks) { CompletedTaskRow(it, showTaskDesc, showProof) }
                        }
                    }

                    // Calendar Events Section
                    item {
                        SectionHeader("Calendar Events", data.todayEvents.size, Icons.Default.Event, EventMeeting, eventsExpanded) { eventsExpanded = !eventsExpanded }
                    }
                    if (eventsExpanded) {
                        if (data.todayEvents.isEmpty()) {
                            item { Text("  No events scheduled in date range.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp, top = 4.dp)) }
                        } else {
                            items(data.todayEvents) { EventRow(it, showEventLocation) }
                        }
                    }

                    // Print / Share Buttons
                    item {
                        Spacer(Modifier.height(6.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { printReport(context, data, showTaskDesc, showProof, showEventLocation, showAuditDetails) },
                                modifier = Modifier.fillMaxWidth().height(50.dp),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                                elevation = ButtonDefaults.buttonElevation(4.dp)
                            ) {
                                Icon(Icons.Default.Print, null, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Print Report / Save PDF (With Date-Time Stamp)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            }

                            OutlinedButton(
                                onClick = { shareReport(context, buildShareText(data, showTaskDesc, showProof, showEventLocation, showAuditDetails)) },
                                modifier = Modifier.fillMaxWidth().height(48.dp),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Default.Share, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Share Report Text", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                }
            }
        }
    }
}

// ─────────────────────────────────────────────
// SHARE INTENT
// ─────────────────────────────────────────────

private fun shareReport(context: Context, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "Executive Assistant Accomplishment Report")
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(intent, "Share Report via..."))
}

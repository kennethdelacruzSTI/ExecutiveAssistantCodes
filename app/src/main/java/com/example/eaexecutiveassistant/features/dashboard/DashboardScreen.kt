package com.example.eaexecutiveassistant.features.dashboard

import android.content.Context
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.example.eaexecutiveassistant.core.data.local.dao.*
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.example.eaexecutiveassistant.core.domain.model.*
import com.example.eaexecutiveassistant.theme.*
import com.google.android.gms.auth.api.signin.GoogleSignIn
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*
import javax.inject.Inject

import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.Filter
import kotlinx.coroutines.tasks.await

// ─────────────────────────────────────────────
// VIEWMODEL
// ─────────────────────────────────────────────
@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val taskDao: TaskDao,
    private val userDao: UserDao,
    private val calendarEventDao: CalendarEventDao,
    private val contactDao: ContactDao,
    private val messageDao: MessageDao,
    private val auditLogDao: AuditLogDao,
    private val firestore: FirebaseFirestore,
    private val prefs: EAPreferences,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: Context
) : ViewModel() {

    val userName = prefs.userDisplayName.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val userEmail = prefs.userEmail.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val userRole = prefs.userRole.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val userId = prefs.userId.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val lastSync = prefs.lastSync.stateIn(viewModelScope, SharingStarted.Eagerly, 0L)
    val isTermsPending = prefs.isTermsPending.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    var isAcceptingTerms by mutableStateOf(false)
        private set

    private var hasAcceptedTermsInSession = false

    val pendingTasks = combine(taskDao.getAllTasks(), userDao.getAllUsers(), userId, userEmail, userRole) { tasks, activeUsers, uid, uemail, urole ->
        val safeUid = (uid ?: "").trim().lowercase()
        val safeEmail = (uemail ?: "").trim().lowercase()
        val fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
        val fbUid = (fbUser?.uid ?: "").trim().lowercase()
        val fbEmail = (fbUser?.email ?: "").trim().lowercase()
        val myEmails = setOfNotNull(safeEmail.ifBlank { null }, fbEmail.ifBlank { null })
        val myUids = setOfNotNull(safeUid.ifBlank { null }, fbUid.ifBlank { null })

        val activeUserTokens = activeUsers.flatMap { user ->
            listOfNotNull(
                user.id.trim().lowercase().ifBlank { null },
                user.email.trim().lowercase().ifBlank { null },
                user.displayName.trim().lowercase().ifBlank { null }
            )
        }.toSet()

        tasks.map { it.toDomain() }.filter { task ->
            val creator = task.assignedBy.trim().lowercase()
            val targetTokens = (task.assignedTo ?: "").split(",", ";", " ")
                .map { it.trim().lowercase() }
                .filter { it.isNotBlank() }

            val isCreator = creator.isNotBlank() && (myUids.contains(creator) || myEmails.contains(creator))
            val isTarget = targetTokens.any { t -> myUids.contains(t) || myEmails.contains(t) }

            val isAccessible = isCreator || isTarget
            if (!isAccessible) return@filter false

            val isSelfAssigned = targetTokens.isEmpty() || targetTokens.any { t -> myUids.contains(t) || myEmails.contains(t) }
            if (!isSelfAssigned) {
                val hasActiveAssignee = targetTokens.any { token -> activeUserTokens.contains(token) }
                if (!hasActiveAssignee) return@filter false
            }

            true
        }.count { it.status != TaskStatus.DONE && it.status != TaskStatus.CANCELLED }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    val overdueTasks = combine(taskDao.getAllTasks(), userDao.getAllUsers(), userId, userEmail, userRole) { tasks, activeUsers, uid, uemail, urole ->
        val safeUid = (uid ?: "").trim().lowercase()
        val safeEmail = (uemail ?: "").trim().lowercase()
        val fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
        val fbUid = (fbUser?.uid ?: "").trim().lowercase()
        val fbEmail = (fbUser?.email ?: "").trim().lowercase()
        val myEmails = setOfNotNull(safeEmail.ifBlank { null }, fbEmail.ifBlank { null })
        val myUids = setOfNotNull(safeUid.ifBlank { null }, fbUid.ifBlank { null })

        val activeUserTokens = activeUsers.flatMap { user ->
            listOfNotNull(
                user.id.trim().lowercase().ifBlank { null },
                user.email.trim().lowercase().ifBlank { null },
                user.displayName.trim().lowercase().ifBlank { null }
            )
        }.toSet()

        tasks.map { it.toDomain() }.filter { task ->
            val creator = task.assignedBy.trim().lowercase()
            val targetTokens = (task.assignedTo ?: "").split(",", ";", " ")
                .map { it.trim().lowercase() }
                .filter { it.isNotBlank() }

            val isCreator = creator.isNotBlank() && (myUids.contains(creator) || myEmails.contains(creator))
            val isTarget = targetTokens.any { t -> myUids.contains(t) || myEmails.contains(t) }

            val isAccessible = isCreator || isTarget
            if (!isAccessible) return@filter false

            val isSelfAssigned = targetTokens.isEmpty() || targetTokens.any { t -> myUids.contains(t) || myEmails.contains(t) }
            if (!isSelfAssigned) {
                val hasActiveAssignee = targetTokens.any { token -> activeUserTokens.contains(token) }
                if (!hasActiveAssignee) return@filter false
            }

            true
        }.count { it.isOverdue }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    val todayEvents: StateFlow<Int> = combine(
        calendarEventDao.getEventsBetween(startOfDay(), endOfDay()), 
        userId, userEmail, userRole
    ) { events, uid, uemail, urole ->
        val safeUid = (uid ?: "").trim().lowercase()
        val safeEmail = (uemail ?: "").trim().lowercase()
        val fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
        val fbUid = (fbUser?.uid ?: "").trim().lowercase()
        val fbEmail = (fbUser?.email ?: "").trim().lowercase()
        val myEmails = setOfNotNull(safeEmail.ifBlank { null }, fbEmail.ifBlank { null })
        val myUids = setOfNotNull(safeUid.ifBlank { null }, fbUid.ifBlank { null })

        events.map { it.toDomain() }.count { event ->
            val creator = event.createdBy.trim().lowercase()
            val isCreator = creator.isNotBlank() && (myUids.contains(creator) || myEmails.contains(creator))

            val isAttendee = event.attendees.any { att ->
                att.split(",", ";", " ").any { tok ->
                    val clean = tok.trim().lowercase()
                    clean.isNotBlank() && (myUids.contains(clean) || myEmails.contains(clean))
                }
            }

            isCreator || isAttendee
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    val upcomingEvents: StateFlow<List<CalendarEvent>> = combine(
        calendarEventDao.getEventsBetween(System.currentTimeMillis(), System.currentTimeMillis() + 7 * 24 * 60 * 60 * 1000L),
        userId, userEmail, userRole
    ) { events, uid, uemail, urole ->
        val safeUid = (uid ?: "").trim().lowercase()
        val safeEmail = (uemail ?: "").trim().lowercase()
        val fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
        val fbUid = (fbUser?.uid ?: "").trim().lowercase()
        val fbEmail = (fbUser?.email ?: "").trim().lowercase()
        val myEmails = setOfNotNull(safeEmail.ifBlank { null }, fbEmail.ifBlank { null })
        val myUids = setOfNotNull(safeUid.ifBlank { null }, fbUid.ifBlank { null })

        events.map { it.toDomain() }.filter { event ->
            val creator = event.createdBy.trim().lowercase()
            val isCreator = creator.isNotBlank() && (myUids.contains(creator) || myEmails.contains(creator))

            val isAttendee = event.attendees.any { att ->
                att.split(",", ";", " ").any { tok ->
                    val clean = tok.trim().lowercase()
                    clean.isNotBlank() && (myUids.contains(clean) || myEmails.contains(clean))
                }
            }

            isCreator || isAttendee
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val contacts = userId.flatMapLatest { uid ->
        if (uid.isNullOrBlank()) flowOf(emptyList())
        else contactDao.getAllContacts(uid)
    }.map { list -> list.map { it.toDomain() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val urgentTasks = combine(taskDao.getAllTasks(), userDao.getAllUsers(), userId, userEmail, userRole) { tasks, activeUsers, uid, uemail, urole ->
        val safeUid = (uid ?: "").trim().lowercase()
        val safeEmail = (uemail ?: "").trim().lowercase()
        val fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
        val fbUid = (fbUser?.uid ?: "").trim().lowercase()
        val fbEmail = (fbUser?.email ?: "").trim().lowercase()
        val myEmails = setOfNotNull(safeEmail.ifBlank { null }, fbEmail.ifBlank { null })
        val myUids = setOfNotNull(safeUid.ifBlank { null }, fbUid.ifBlank { null })

        val activeUserTokens = activeUsers.flatMap { user ->
            listOfNotNull(
                user.id.trim().lowercase().ifBlank { null },
                user.email.trim().lowercase().ifBlank { null },
                user.displayName.trim().lowercase().ifBlank { null }
            )
        }.toSet()

        tasks.map { it.toDomain() }.filter { task ->
            val creator = task.assignedBy.trim().lowercase()
            val targetTokens = (task.assignedTo ?: "").split(",", ";", " ")
                .map { it.trim().lowercase() }
                .filter { it.isNotBlank() }

            val isCreator = creator.isNotBlank() && (myUids.contains(creator) || myEmails.contains(creator))
            val isTarget = targetTokens.any { t -> myUids.contains(t) || myEmails.contains(t) }

            val isAccessible = isCreator || isTarget
            if (!isAccessible) return@filter false

            val isSelfAssigned = targetTokens.isEmpty() || targetTokens.any { t -> myUids.contains(t) || myEmails.contains(t) }
            if (!isSelfAssigned) {
                val hasActiveAssignee = targetTokens.any { token -> activeUserTokens.contains(token) }
                if (!hasActiveAssignee) return@filter false
            }

            task.priority == TaskPriority.URGENT && task.status != TaskStatus.DONE
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private suspend fun reconcileLocalTaskDeletions(activeRemoteIds: Set<String>) {
        try {
            val localTasks = taskDao.getAllTasksList()
            localTasks.forEach { localTask ->
                if (!activeRemoteIds.contains(localTask.id)) {
                    taskDao.permanentDelete(localTask.id)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private var eventListener: ListenerRegistration? = null
    private var taskListener: ListenerRegistration? = null
    private var contactListener: ListenerRegistration? = null

    init {
        viewModelScope.launch {
            combine(userId, userEmail, userRole) { uid, email, role -> Triple(uid, email ?: "", role ?: "USER") }
                .collect { (uid, email, role) ->
                    if (!uid.isNullOrBlank()) {
                        startListeners(uid, email, role)
                        checkTermsStatus(uid)
                    }
                }
        }
    }

    private fun checkTermsStatus(uid: String) {
        viewModelScope.launch {
            if (hasAcceptedTermsInSession) return@launch
            try {
                val doc = firestore.collection("users").document(uid).get().await()
                if (doc.exists()) {
                    val accepted = doc.getBoolean("termsAccepted") == true
                    if (!hasAcceptedTermsInSession) {
                        prefs.setTermsPending(!accepted)
                    }
                } else {
                    if (!hasAcceptedTermsInSession) {
                        prefs.setTermsPending(true)
                    }
                }
            } catch (_: Exception) {}
        }
    }

    fun acceptTerms() {
        if (isAcceptingTerms) return
        viewModelScope.launch {
            isAcceptingTerms = true
            hasAcceptedTermsInSession = true
            try {
                val uid = userId.value?.takeIf { it.isNotBlank() }
                    ?: com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid
                val now = System.currentTimeMillis()
                if (!uid.isNullOrBlank()) {
                    val payload = mapOf(
                        "termsAccepted" to true,
                        "termsAcceptedAt" to now,
                        "termsVersion" to "1.0",
                        "updatedAt" to now
                    )
                    try {
                        firestore.collection("users").document(uid)
                            .set(payload, com.google.firebase.firestore.SetOptions.merge())
                            .await()
                    } catch (_: Exception) {}
                    try {
                        auditLogDao.insertLog(
                            com.example.eaexecutiveassistant.core.data.local.entity.AuditLogEntity(
                                id = UUID.randomUUID().toString(),
                                userId = uid,
                                action = "ACCEPT_TERMS",
                                entityType = "PRIVACY_POLICY",
                                entityId = uid,
                                details = "Accepted Terms & Conditions (Data & Security / RA 10173 v1.0)"
                            )
                        )
                    } catch (_: Exception) {}
                }
                prefs.setTermsPending(false)
            } finally {
                isAcceptingTerms = false
            }
        }
    }

    private fun startListeners(uid: String, email: String, role: String) {
        eventListener?.remove()
        taskListener?.remove()
        contactListener?.remove()

        // Sync Contacts
        contactListener = firestore.collection("contacts")
            .whereEqualTo("createdBy", uid)
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                viewModelScope.launch {
                    snapshot.documentChanges.forEach { change ->
                        val doc = change.document
                        if (change.type == DocumentChange.Type.REMOVED || doc.getBoolean("isDeleted") == true) {
                            contactDao.deleteContact(doc.id)
                            return@forEach
                        }
                        try {
                            val entity = com.example.eaexecutiveassistant.core.data.local.entity.ContactEntity(
                                id = doc.getString("id") ?: doc.id,
                                firstName = doc.getString("firstName") ?: return@forEach,
                                lastName = doc.getString("lastName") ?: "",
                                company = doc.getString("company"),
                                role = doc.getString("role"),
                                email = doc.getString("email"),
                                phone = doc.getString("phone"),
                                notes = doc.getString("notes"),
                                category = doc.getString("category") ?: "CONTACT",
                                reminderDays = (doc.getLong("reminderDays") ?: 30).toInt(),
                                createdBy = doc.getString("createdBy") ?: "",
                                isDeleted = false,
                                lastSynced = System.currentTimeMillis()
                            )
                            contactDao.insertContact(entity)
                        } catch (_: Exception) {}
                    }
                }
            }

        // Fetch all non-deleted and filter locally to avoid complex index requirements
        eventListener = firestore.collection("events")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                viewModelScope.launch {
                    snapshot.documentChanges.forEach { change ->
                        val doc = change.document
                        if (change.type == DocumentChange.Type.REMOVED || doc.getBoolean("isDeleted") == true) {
                            calendarEventDao.permanentDelete(doc.id)
                            return@forEach
                        }

                        try {
                            val createdBy = doc.getString("createdBy") ?: ""
                            val attendees = doc.get("attendees") as? List<*> ?: emptyList<String>()

                            val fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
                            val fbUid = (fbUser?.uid ?: "").trim().lowercase()
                            val fbEmail = (fbUser?.email ?: "").trim().lowercase()
                            val myEmails = setOfNotNull(email.trim().lowercase().ifBlank { null }, fbEmail.ifBlank { null })
                            val myUids = setOfNotNull(uid.trim().lowercase().ifBlank { null }, fbUid.ifBlank { null })

                            val cleanBy = createdBy.trim().lowercase()
                            val isCreator = cleanBy.isNotBlank() && (myUids.contains(cleanBy) || myEmails.contains(cleanBy))
                            val isAttendee = attendees.any { att ->
                                val clean = att?.toString()?.trim()?.lowercase() ?: ""
                                clean.isNotBlank() && (myUids.contains(clean) || myEmails.contains(clean))
                            }
                            
                            val isAccessible = isCreator || isAttendee

                            if (isAccessible) {
                                val entity = com.example.eaexecutiveassistant.core.data.local.entity.CalendarEventEntity(
                                    id = doc.id,
                                    title = doc.getString("title") ?: return@forEach,
                                    description = doc.getString("description"),
                                    location = doc.getString("location"),
                                    startTime = doc.getLong("startTime") ?: return@forEach,
                                    endTime = doc.getLong("endTime") ?: return@forEach,
                                    isAllDay = doc.getBoolean("isAllDay") ?: false,
                                    category = doc.getString("category") ?: "GENERAL",
                                    reminderMinutes = (doc.getLong("reminderMinutes") ?: 30).toInt(),
                                    createdBy = createdBy,
                                    attendees = com.google.gson.Gson().toJson(attendees),
                                    pastDueNote = doc.getString("pastDueNote"),
                                    isReminded = doc.getBoolean("isReminded") ?: false,
                                    isDeleted = false,
                                    createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis(),
                                    updatedAt = doc.getLong("updatedAt") ?: System.currentTimeMillis(),
                                    lastSynced = System.currentTimeMillis()
                                )
                                calendarEventDao.insertEvent(entity)
                            } else {
                                calendarEventDao.permanentDelete(doc.id)
                            }
                        } catch (e: Exception) { null }
                    }
                }
            }

        // Sync Tasks
        taskListener = firestore.collection("tasks")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                viewModelScope.launch {
                    val activeRemoteIds = snapshot.documents
                        .filter { it.getBoolean("isDeleted") != true }
                        .map { it.id }.toSet()

                    reconcileLocalTaskDeletions(activeRemoteIds)
                    snapshot.documentChanges.forEach { change ->
                        val doc = change.document
                        if (change.type == DocumentChange.Type.REMOVED || doc.getBoolean("isDeleted") == true) {
                            taskDao.permanentDelete(doc.id)
                            return@forEach
                        }

                        try {
                            val assignedTo = doc.getString("assignedTo") ?: ""
                            val assignedBy = doc.getString("assignedBy") ?: ""

                            val fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
                            val fbUid = (fbUser?.uid ?: "").trim().lowercase()
                            val fbEmail = (fbUser?.email ?: "").trim().lowercase()
                            val myEmails = setOfNotNull(email.trim().lowercase().ifBlank { null }, fbEmail.ifBlank { null })
                            val myUids = setOfNotNull(uid.trim().lowercase().ifBlank { null }, fbUid.ifBlank { null })

                            val cleanBy = assignedBy.trim().lowercase()
                            val targetTokens = assignedTo.split(",", ";", " ")
                                .map { it.trim().lowercase() }
                                .filter { it.isNotBlank() }

                            val isCreator = cleanBy.isNotBlank() && (myUids.contains(cleanBy) || myEmails.contains(cleanBy))
                            val isTarget = targetTokens.any { t -> myUids.contains(t) || myEmails.contains(t) }

                            if (isCreator || isTarget) {
                                val entity = com.example.eaexecutiveassistant.core.data.local.entity.TaskEntity(
                                    id = doc.id,
                                    title = doc.getString("title") ?: return@forEach,
                                    description = doc.getString("description"),
                                    priority = doc.getString("priority") ?: "NORMAL",
                                    status = doc.getString("status") ?: "TODO",
                                    dueDate = doc.getLong("dueDate"),
                                    assignedTo = assignedTo,
                                    assignedBy = assignedBy,
                                    isPrivate = doc.getBoolean("isPrivate") ?: false,
                                    isDeleted = false,
                                    pastDueNote = doc.getString("pastDueNote"),
                                    isReminded = doc.getBoolean("isReminded") ?: false,
                                    proofImageUrl = doc.getString("proofImageUrl"),
                                    proofNote = doc.getString("proofNote"),
                                    createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis(),
                                    updatedAt = doc.getLong("updatedAt") ?: System.currentTimeMillis(),
                                    lastSynced = System.currentTimeMillis()
                                )
                                taskDao.insertTask(entity)
                            } else {
                                taskDao.permanentDelete(doc.id)
                            }
                        } catch (e: Exception) { null }
                    }
                }
            }
    }

    override fun onCleared() {
        super.onCleared()
        eventListener?.remove()
        taskListener?.remove()
        contactListener?.remove()
    }

    private fun startOfDay(): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0)
        return cal.timeInMillis
    }
    private fun endOfDay(): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 23); cal.set(Calendar.MINUTE, 59); cal.set(Calendar.SECOND, 59)
        return cal.timeInMillis
    }
}

// ─────────────────────────────────────────────
// SCREEN
// ─────────────────────────────────────────────
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    role: UserRole,
    onNavigate: (Any) -> Unit,
    onLogout: () -> Unit = {},
    paddingValues: PaddingValues = PaddingValues(0.dp),
    viewModel: DashboardViewModel = hiltViewModel()
) {
    val userName by viewModel.userName.collectAsState()
    val pendingTasks by viewModel.pendingTasks.collectAsState()
    val overdueTasks by viewModel.overdueTasks.collectAsState()
    val todayEvents by viewModel.todayEvents.collectAsState()
    val contacts by viewModel.contacts.collectAsState()
    val urgentTasks by viewModel.urgentTasks.collectAsState()
    val upcomingEvents by viewModel.upcomingEvents.collectAsState()
    val lastSync by viewModel.lastSync.collectAsState()
    val isTermsPending by viewModel.isTermsPending.collectAsState()

    val greeting = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
        in 0..11 -> "Good morning"
        in 12..17 -> "Good afternoon"
        else -> "Good evening"
    }

    var showLogoutConfirmDialog by remember { mutableStateOf(false) }

    if (isTermsPending) {
        TermsAndConditionsDialog(
            isAccepting = viewModel.isAcceptingTerms,
            onAccept = { viewModel.acceptTerms() },
            onDecline = { onLogout() }
        )
    }

    if (showLogoutConfirmDialog) {
        val scope = rememberCoroutineScope()
        AlertDialog(
            onDismissRequest = { showLogoutConfirmDialog = false },
            icon = {
                Icon(
                    Icons.AutoMirrored.Filled.Logout,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(32.dp)
                )
            },
            title = {
                Text("Confirm Sign-Out", fontWeight = FontWeight.Bold)
            },
            text = {
                Text("Are you sure you want to log out of your account? You will need to sign in again to access your dashboard.", style = MaterialTheme.typography.bodyMedium)
            },
            confirmButton = {
                Button(
                    onClick = {
                        showLogoutConfirmDialog = false
                        scope.launch { onLogout() }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Sign Out", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onError)
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showLogoutConfirmDialog = false },
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Cancel", fontWeight = FontWeight.SemiBold)
                }
            },
            shape = RoundedCornerShape(24.dp)
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                bottom = paddingValues.calculateBottomPadding() + 32.dp
            )
        ) {
            // Premium Header with Cinematic Effect
            item {
                val todayDate = remember { SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(Date()) }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(260.dp)
                ) {
                    // Background Photo
                    AsyncImage(
                        model = "https://images.unsplash.com/photo-1497366216548-37526070297c?q=80&w=2069&auto=format&fit=crop",
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                    
                    // Multi-layer Gradient Overlay for depth
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Black.copy(alpha = 0.3f),
                                        GradientStart.copy(alpha = 0.7f),
                                        GradientEnd.copy(alpha = 0.95f)
                                    )
                                )
                            )
                    )

                    // Header Content
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.Bottom
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            // High-End Avatar
                            Surface(
                                modifier = Modifier.size(64.dp),
                                shape = CircleShape,
                                color = Color.White.copy(alpha = 0.15f),
                                border = BorderStroke(2.dp, Color.White.copy(alpha = 0.3f))
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        userName?.take(1)?.uppercase() ?: "U",
                                        style = MaterialTheme.typography.headlineMedium,
                                        color = Color.White,
                                        fontWeight = FontWeight.Black
                                    )
                                }
                            }
                            
                            Spacer(Modifier.width(16.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "$greeting,", 
                                    style = MaterialTheme.typography.bodyLarge, 
                                    color = Color.White.copy(alpha = 0.8f),
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    userName ?: "User", 
                                    style = MaterialTheme.typography.headlineMedium, 
                                    color = Color.White, 
                                    fontWeight = FontWeight.Black,
                                    letterSpacing = (-0.5).sp
                                )
                                Text(
                                    todayDate,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White.copy(alpha = 0.6f),
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            // Professional Logout Action
                            IconButton(
                                onClick = { showLogoutConfirmDialog = true },
                                modifier = Modifier
                                    .background(Color.White.copy(alpha = 0.12f), CircleShape)
                                    .border(1.dp, Color.White.copy(alpha = 0.2f), CircleShape)
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.Logout,
                                    "Logout",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }

            // Glassmorphism Stats Overview
            item {
                Column(modifier = Modifier.padding(top = 20.dp)) {
                    Text(
                        "Status Overview",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.Black,
                        modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp)
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        item { DashboardStatCard("Pending", pendingTasks.toString(), Icons.Default.Assignment, EAInfo, "tasks") { onNavigate(com.example.eaexecutiveassistant.TasksRoute(filter = "PENDING")) } }
                        item { DashboardStatCard("Overdue", overdueTasks.toString(), Icons.Default.Warning, EAError, "milestones") { onNavigate(com.example.eaexecutiveassistant.TasksRoute(filter = "OVERDUE")) } }
                        item { DashboardStatCard("Today", todayEvents.toString(), Icons.Default.Today, EASuccess, "events") { onNavigate(CalendarRoute) } }
                        item { DashboardStatCard("Contacts", contacts.size.toString(), Icons.Default.People, EATertiary, "total") { onNavigate(ContactsRoute) } }
                    }
                }
            }

            // ─────────────────────────────────────────────
            // CORE SECTIONS
            // ─────────────────────────────────────────────

            // 1. URGENT TASKS
            item {
                DashboardSectionHeader("🚨 Urgent Tasks", onNavigate, com.example.eaexecutiveassistant.TasksRoute(filter = "URGENT"))
            }
            if (urgentTasks.isEmpty()) {
                item { DashboardEmptyState("No urgent tasks", Icons.Default.CheckCircle) }
            } else {
                items(urgentTasks.take(3)) { task ->
                    UrgentTaskCard(task) { onNavigate(TaskDetailRoute(task.id)) }
                }
            }

            // 2. UPCOMING EVENTS
            item { DashboardSectionHeader("📅 Upcoming Events", onNavigate, CalendarRoute) }
            if (upcomingEvents.isEmpty()) {
                item { DashboardEmptyState("No upcoming events", Icons.Default.Event) }
            } else {
                items(upcomingEvents.take(5)) { event ->
                    UpcomingEventCard(event) { onNavigate(EventDetailRoute(event.id)) }
                }
            }

            // 3. QUICK ACTIONS
            item {
                Spacer(Modifier.height(32.dp))
                Text(
                    "AI Meeting Assistant",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Black,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
                )
                AiMinuteTakerHeroCard { onNavigate(MinuteTakerRoute) }
            }
        }
    }
}

// ─────────────────────────────────────────────
// COMPONENTS
// ─────────────────────────────────────────────

@Composable
private fun AiMinuteTakerHeroCard(onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 4.dp)
            .height(130.dp),
        shape = RoundedCornerShape(24.dp),
        elevation = CardDefaults.cardElevation(6.dp),
        border = BorderStroke(1.dp, EASecondary.copy(alpha = 0.4f))
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Background Meeting Photo
            AsyncImage(
                model = "https://images.unsplash.com/photo-1590602847861-f357a9332bbc?q=80&w=2070&auto=format&fit=crop",
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )

            // Forest Green / Dark Gradient Overlay
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.85f),
                                GradientStart.copy(alpha = 0.75f),
                                GradientEnd.copy(alpha = 0.85f)
                            )
                        )
                    )
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.Start
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "AI Minute Taker",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.White
                    )
                    Box(
                        modifier = Modifier
                            .background(EASecondary, RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            "GEMINI AI",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.Black,
                            fontWeight = FontWeight.Black
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))

                Text(
                    "Live speech transcription & meeting minutes",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.85f),
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun DashboardStatCard(label: String, value: String, icon: ImageVector, color: Color, subtitle: String, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.width(140.dp),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(4.dp),
        border = BorderStroke(1.dp, color.copy(alpha = 0.2f))
    ) {
        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(color.copy(alpha = 0.1f), RoundedCornerShape(12.dp)), 
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, tint = color, modifier = Modifier.size(22.dp))
            }
            Column {
                Text(value, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.onSurface)
                Text(label, style = MaterialTheme.typography.labelMedium, color = color, fontWeight = FontWeight.Bold)
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
            }
        }
    }
}

@Composable
private fun DashboardSectionHeader(title: String, onNavigate: (Any) -> Unit, route: Any) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 12.dp, top = 24.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween, 
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Black)
        TextButton(onClick = { onNavigate(route) }) { 
            Text("See all", fontWeight = FontWeight.Bold, color = EAPrimary) 
        }
    }
}

@Composable
private fun DashboardEmptyState(text: String, icon: ImageVector) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Row(
            modifier = Modifier.padding(20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f))
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f))
        }
    }
}

@Composable
private fun UrgentTaskCard(task: Task, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(2.dp),
        border = BorderStroke(1.dp, EAError.copy(alpha = 0.15f))
    ) {
        Row(
            modifier = Modifier.padding(16.dp), 
            verticalAlignment = Alignment.CenterVertically, 
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .background(EAError.copy(alpha = 0.08f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.PriorityHigh, null, tint = EAError, modifier = Modifier.size(24.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    task.title, 
                    style = MaterialTheme.typography.bodyLarge, 
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
                task.dueDate?.let {
                    Text(
                        "Deadline: ${SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(it))}", 
                        style = MaterialTheme.typography.labelSmall, 
                        color = EAError,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                    )
                }
            }
            Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
        }
    }
}

@Composable
private fun UpcomingEventCard(event: CalendarEvent, onClick: () -> Unit) {
    val color = when (event.category) {
        EventCategory.MEETING -> EventMeeting
        EventCategory.TRAVEL -> EventTravel
        EventCategory.DEADLINE -> EventDeadline
        EventCategory.PERSONAL -> EventPersonal
        else -> EventGeneral
    }
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(2.dp)
    ) {
        Row(
            modifier = Modifier.padding(16.dp), 
            verticalAlignment = Alignment.CenterVertically, 
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(40.dp)
                    .background(color, RoundedCornerShape(2.dp))
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(event.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Default.Schedule, null, modifier = Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    val timeText = if (event.isAllDay) {
                        val dateStr = SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(event.startTime))
                        "$dateStr • All Day"
                    } else {
                        SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(event.startTime))
                    }
                    Text(
                        timeText,
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Box(
                modifier = Modifier
                    .background(color.copy(alpha = 0.1f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    event.category.name.lowercase().replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.labelSmall, 
                    color = color,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

// ─────────────────────────────────────────────
// TERMS & CONDITIONS DIALOG (NEW ACCOUNTS)
// ─────────────────────────────────────────────
@Composable
private fun TermsAndConditionsDialog(
    isAccepting: Boolean,
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    var hasAgreed by remember { mutableStateOf(false) }
    val scrollState = rememberScrollState()

    androidx.compose.ui.window.Dialog(
        onDismissRequest = { /* Mandatory for newly registered accounts */ },
        properties = androidx.compose.ui.window.DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false
        )
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .fillMaxHeight(0.86f),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 8.dp,
            shadowElevation = 16.dp
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header Banner
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(GradientStart, GradientMid, GradientEnd)
                            )
                        )
                        .padding(horizontal = 20.dp, vertical = 18.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .background(Color.White.copy(alpha = 0.16f), CircleShape)
                                .border(1.dp, Color.White.copy(alpha = 0.3f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.VerifiedUser,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Column {
                            Text(
                                "Terms & Conditions",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White
                            )
                            Text(
                                "Data & Security Policy • RA 10173",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White.copy(alpha = 0.85f),
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                // Scrollable Policy Content
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(scrollState)
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        "Welcome to the Executive Assistant Platform. Before accessing your dashboard, please review and agree to our Data & Security Terms and Conditions.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 19.sp
                    )

                    TermsSectionCard(
                        icon = Icons.Default.Storage,
                        accent = EAInfo,
                        title = "1. Information Collected, Processed & Stored",
                        bullets = listOf(
                            "Account & Profile Data: Your full name, email address, assigned role (Admin / Executive Assistant or User), and authentication credentials.",
                            "Workspace Records: Tasks, deadlines, task proof uploads, calendar schedules, executive contacts, interaction logs, messages, documents, Secure Vault entries, and saved reports.",
                            "Meeting Audio & Transcripts: Voice input converted to text when you actively use the AI Minute Taker feature."
                        )
                    )

                    TermsSectionCard(
                        icon = Icons.Default.Security,
                        accent = EAPrimary,
                        title = "2. Security Measures & Data Protection",
                        bullets = listOf(
                            "Secure User Authentication: Accounts are protected through Firebase Authentication with mandatory email verification, strong password rules, Google OAuth sign-in, and optional biometric lock.",
                            "Role-Based Access Control: Features, user management, documents, and administrative controls are strictly scoped to your assigned account role.",
                            "Data Encryption: All data transmitted between your device and cloud services is encrypted in transit (HTTPS/TLS), and sensitive Secure Vault entries and credentials are protected with industry-standard encryption.",
                            "Regular Backups: Automatic cloud synchronization via Firebase Firestore and optional Google Drive backup help safeguard your records against accidental loss."
                        )
                    )

                    TermsSectionCard(
                        icon = Icons.Default.DeleteSweep,
                        accent = EAWarning,
                        title = "3. Data Retention & Deletion Policy",
                        bullets = listOf(
                            "Retention: Your information is retained only while your account remains active or as necessary to fulfill operational, backup, and audit log purposes.",
                            "Deletion: You may delete individual records or permanently delete your account at any time in Settings. Account deletion purges local device storage, cached files, cloud database entries, Storage attachments, and backed-up Drive files."
                        )
                    )

                    TermsSectionCard(
                        icon = Icons.Default.AutoAwesome,
                        accent = EASecondaryVariant,
                        title = "4. Confidential Information & AI Features",
                        bullets = listOf(
                            "Controlled AI Processing: When you tap summarize in the AI Minute Taker, only the selected transcript is transmitted over encrypted HTTPS to the AI service (Google Gemini) to generate structured meeting minutes.",
                            "Confidentiality Safeguards: Do not include highly sensitive passwords, private security keys, or restricted personal secrets in AI prompts or live transcripts. Generated minutes are stored privately under your authenticated account."
                        )
                    )

                    TermsSectionCard(
                        icon = Icons.Default.Gavel,
                        accent = EASuccess,
                        title = "5. Philippine Data Privacy Act of 2012 (RA 10173)",
                        bullets = listOf(
                            "Regulatory Compliance: This system processes and protects personal data in compliance with Republic Act No. 10173 (Philippine Data Privacy Act of 2012) and its Implementing Rules and Regulations.",
                            "Your Data Subject Rights: You retain the right to be informed, to access, to object, to rectification, to erasure or blocking, to data portability, and to seek redress regarding your personal data."
                        )
                    )
                }

HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                // Consent Checkbox & Actions Footer
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = !isAccepting) { hasAgreed = !hasAgreed }
                            .padding(vertical = 4.dp, horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Checkbox(
                            checked = hasAgreed,
                            onCheckedChange = { if (!isAccepting) hasAgreed = it },
                            colors = CheckboxDefaults.colors(checkedColor = EAPrimary)
                        )
                        Text(
                            "I have read and agree to the Terms & Conditions, Data & Security Policy, and Philippine Data Privacy Act (RA 10173) compliance notice.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Medium,
                            lineHeight = 17.sp,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedButton(
                            onClick = onDecline,
                            enabled = !isAccepting,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text("Decline", fontWeight = FontWeight.SemiBold)
                        }

                        Button(
                            onClick = onAccept,
                            enabled = hasAgreed && !isAccepting,
                            modifier = Modifier.weight(1.4f),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = EAPrimary)
                        ) {
                            if (isAccepting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = Color.White,
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Text("I Agree & Continue", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TermsSectionCard(
    icon: ImageVector,
    accent: Color,
    title: String,
    bullets: List<String>
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .background(accent.copy(alpha = 0.15f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            bullets.forEach { bullet ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "•",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        color = accent
                    )
                    Text(
                        bullet,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 17.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun ContactDashboardCard(contact: Contact, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(2.dp)
    ) {
        Row(
            modifier = Modifier.padding(16.dp), 
            verticalAlignment = Alignment.CenterVertically, 
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .background(EATertiary.copy(alpha = 0.12f), CircleShape), 
                contentAlignment = Alignment.Center
            ) {
                Text(
                    contact.firstName.takeIf { it.isNotBlank() }?.first()?.uppercase() ?: "?",
                    style = MaterialTheme.typography.titleLarge, color = EATertiary, fontWeight = FontWeight.Black
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(contact.fullName, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                val subtitleText = when {
                    !contact.role.isNullOrBlank() && !contact.company.isNullOrBlank() -> "${contact.role} at ${contact.company}"
                    !contact.company.isNullOrBlank() -> contact.company
                    !contact.role.isNullOrBlank() -> contact.role
                    !contact.email.isNullOrBlank() -> contact.email
                    !contact.phone.isNullOrBlank() -> contact.phone
                    else -> "Executive Contact"
                }
                Text(
                    subtitleText, 
                    style = MaterialTheme.typography.labelSmall, 
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
            }
            Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
        }
    }
}

// Import-style route aliases (file-private)
private val CalendarRoute = com.example.eaexecutiveassistant.CalendarRoute
private val MessagesRoute = com.example.eaexecutiveassistant.MessagesRoute
private val ContactsRoute = com.example.eaexecutiveassistant.ContactsRoute
private val DocumentsRoute = com.example.eaexecutiveassistant.DocumentsRoute
private val UserManagementRoute = com.example.eaexecutiveassistant.UserManagementRoute
private val SecureVaultRoute = com.example.eaexecutiveassistant.SecureVaultRoute
private val DatabaseModuleRoute = com.example.eaexecutiveassistant.DatabaseModuleRoute
private val TaskDetailRoute: (String) -> com.example.eaexecutiveassistant.TaskDetailRoute = { com.example.eaexecutiveassistant.TaskDetailRoute(it) }
private fun EventDetailRoute(id: String) = com.example.eaexecutiveassistant.EventDetailRoute(id)
private fun ContactDetailRoute(id: String) = com.example.eaexecutiveassistant.ContactDetailRoute(id)
private val MinuteTakerRoute = com.example.eaexecutiveassistant.MinuteTakerRoute

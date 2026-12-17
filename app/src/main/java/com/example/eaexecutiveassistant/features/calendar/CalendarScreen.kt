package com.example.eaexecutiveassistant.features.calendar

import android.content.Context
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.example.eaexecutiveassistant.core.data.local.dao.AuditLogDao
import com.example.eaexecutiveassistant.core.data.local.dao.CalendarEventDao
import com.example.eaexecutiveassistant.core.data.local.dao.ChannelDao
import com.example.eaexecutiveassistant.core.data.local.dao.UserDao
import com.example.eaexecutiveassistant.core.data.local.entity.AuditLogEntity
import com.example.eaexecutiveassistant.core.data.local.entity.CalendarEventEntity
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.example.eaexecutiveassistant.core.domain.model.*
import com.example.eaexecutiveassistant.core.sync.SyncManager
import com.example.eaexecutiveassistant.theme.*
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Filter
import com.google.firebase.firestore.DocumentChange
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.*
import javax.inject.Inject

@HiltViewModel
class CalendarViewModel @Inject constructor(
    private val dao: CalendarEventDao,
    private val auditLogDao: AuditLogDao,
    private val prefs: EAPreferences,
    private val firestore: FirebaseFirestore,
    private val syncManager: SyncManager,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: Context
) : ViewModel() {
    private val _selectedDate = MutableStateFlow(System.currentTimeMillis())
    val selectedDate = _selectedDate.asStateFlow()
    val userId = prefs.userId.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val userEmail = prefs.userEmail.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val userRole = prefs.userRole.stateIn(viewModelScope, SharingStarted.Eagerly, "USER")
    val fieldLabelsJson = prefs.fieldLabels.stateIn(viewModelScope, SharingStarted.Eagerly, "{}")

    fun refresh() {
        syncManager.triggerImmediateSync()
    }

    fun getAuditLogsForEvent(eventId: String): Flow<List<AuditLogEntity>> =
        auditLogDao.getLogsForEntity(eventId)

    val allEvents = combine(dao.getAllEvents(), userId, userEmail, userRole) { events, uid, uemail, urole ->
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

            // Visible strictly if logged-in user is Creator or Attendee
            isCreator || isAttendee
        }.distinctBy { "${it.id}_${it.title.lowercase().trim()}_${it.startTime}" }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val selectedDayEvents: StateFlow<List<CalendarEvent>> = combine(_selectedDate, allEvents) { date, events ->
        val cal = Calendar.getInstance().apply { timeInMillis = date }
        val dayStart = cal.apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
        val dayEnd = cal.apply { set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59); set(Calendar.MILLISECOND, 999) }.timeInMillis
        
        events.filter { event ->
            if (event.isAllDay) {
                event.startTime <= dayEnd && event.endTime >= dayStart
            } else {
                event.startTime in dayStart..dayEnd
            }
        }.distinctBy { "${it.id}_${it.title.lowercase().trim()}_${it.startTime}" }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private var firestoreListener: ListenerRegistration? = null

    init {
        viewModelScope.launch {
            combine(userId, userEmail, userRole) { uid, email, role -> Triple(uid, email ?: "", role ?: "USER") }
                .collect { (uid, email, role) ->
                    if (!uid.isNullOrBlank()) {
                        startFirestoreListener(uid, email, role)
                    }
                }
        }
    }

    private fun startFirestoreListener(uid: String, email: String, role: String) {
        firestoreListener?.remove()

        firestoreListener = firestore.collection("events")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                viewModelScope.launch {
                    snapshot.documentChanges.forEach { change ->
                        val doc = change.document
                        
                        if (change.type == DocumentChange.Type.REMOVED || doc.getBoolean("isDeleted") == true) {
                            dao.permanentDelete(doc.id)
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
                                att?.toString()?.split(",", ";", " ")?.any { tok ->
                                    val clean = tok.trim().lowercase()
                                    clean.isNotBlank() && (myUids.contains(clean) || myEmails.contains(clean))
                                } == true
                            }
                            
                            val isAccessible = isCreator || isAttendee || role.equals("ADMIN", ignoreCase = true)

                            if (isAccessible) {
                                val entity = CalendarEventEntity(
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
                                dao.insertEvent(entity)
                            } else {
                                dao.permanentDelete(doc.id)
                            }
                        } catch (e: Exception) { null }
                    }
                }
            }
    }

    override fun onCleared() { super.onCleared(); firestoreListener?.remove() }

    fun selectDate(time: Long) { _selectedDate.value = time }

    fun deleteEvent(eventId: String) {
        viewModelScope.launch {
            dao.deleteEvent(eventId)
            try {
                firestore.collection("events").document(eventId).delete().await()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
}

@HiltViewModel
class AddEventViewModel @Inject constructor(
    private val dao: CalendarEventDao,
    private val auditLogDao: AuditLogDao,
    private val userDao: UserDao,
    private val channelDao: ChannelDao,
    private val prefs: EAPreferences,
    private val firestore: FirebaseFirestore,
    private val syncManager: SyncManager
) : ViewModel() {
    val fieldLabelsJson = prefs.fieldLabels.stateIn(viewModelScope, SharingStarted.Eagerly, "{}")
    val userId = prefs.userId.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val myEmail = prefs.userEmail.stateIn(viewModelScope, SharingStarted.Eagerly, "")

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val chattedUserEmails: StateFlow<List<String>> = combine(
        userId.flatMapLatest { uid -> if (uid.isNullOrBlank()) flowOf(emptyList()) else channelDao.getChannelsForUser(uid) },
        userDao.getAllUsers(),
        myEmail
    ) { channels, users, myEm ->
        val safeMyEmail = myEm ?: ""
        val chattedMemberIds = channels.flatMap { c ->
            runCatching { 
                com.google.gson.Gson().fromJson(c.memberIds, Array<String>::class.java).toList() 
            }.getOrDefault(emptyList())
        }.toSet()

        val userMap = users.associate { it.id to it.email }
        
        chattedMemberIds.mapNotNull { memberId ->
            userMap[memberId]
        }.filter { email ->
            email.isNotBlank() && !email.equals(safeMyEmail, ignoreCase = true)
        }.distinct()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    var eventId by mutableStateOf<String?>(null)
    var title by mutableStateOf("")
    var description by mutableStateOf("")
    var location by mutableStateOf("")
    var attendeeEmail by mutableStateOf("")
    var category by mutableStateOf(EventCategory.GENERAL)
    var startDate by mutableStateOf(System.currentTimeMillis())
    var endDate by mutableStateOf(System.currentTimeMillis() + 3600000L)
    var reminderMinutes by mutableStateOf(30)
    var isAllDay by mutableStateOf(false)
    var isSaving by mutableStateOf(false)
    var errorMessage by mutableStateOf<String?>(null)

    var pastDueNote by mutableStateOf("")
    var isReminded by mutableStateOf(false)

    val isPastDue: Boolean
        get() = if (isAllDay) endDate < System.currentTimeMillis() else startDate < System.currentTimeMillis() - 60000

    val isDateRangeValid: Boolean
        get() = (isAllDay || endDate > startDate) && (!isPastDue || (pastDueNote.isNotBlank() && isReminded))

    fun loadEvent(id: String?) {
        if (id == null) {
            eventId = null
            title = ""
            description = ""
            location = ""
            attendeeEmail = ""
            category = EventCategory.GENERAL
            startDate = System.currentTimeMillis()
            endDate = System.currentTimeMillis() + 3600000L
            reminderMinutes = 30
            isAllDay = false
            isSaving = false
            errorMessage = null
            pastDueNote = ""
            isReminded = false
            return
        }
        if (id == eventId) return
        viewModelScope.launch {
            dao.getEventById(id)?.let { entity ->
                eventId = entity.id
                title = entity.title
                description = entity.description ?: ""
                location = entity.location ?: ""
                category = runCatching { EventCategory.valueOf(entity.category) }.getOrDefault(EventCategory.GENERAL)
                startDate = entity.startTime
                endDate = entity.endTime
                isAllDay = entity.isAllDay
                reminderMinutes = entity.reminderMinutes
                pastDueNote = entity.pastDueNote ?: ""
                isReminded = entity.isReminded
                
                val attendeesList = runCatching { 
                    com.google.gson.Gson().fromJson(entity.attendees, Array<String>::class.java).toList()
                }.getOrDefault(emptyList())
                attendeeEmail = attendeesList.joinToString(", ")
            }
        }
    }

    fun save(onDone: () -> Unit) {
        if (title.isBlank() || !isDateRangeValid) return
        viewModelScope.launch {
            isSaving = true
            errorMessage = null

            // Validate single attendee email input
            val trimmedAttendee = attendeeEmail.trim()
            if (trimmedAttendee.contains(",") || trimmedAttendee.contains(";")) {
                errorMessage = "Please enter only 1 attendee email."
                isSaving = false
                return@launch
            }

            if (trimmedAttendee.isNotBlank()) {
                val token = trimmedAttendee.trim().trim('<', '>', '"', '\'').lowercase()
                val allUsers = userDao.getAllUsersList()
                val existsLocally = allUsers.any { 
                    it.email.equals(token, ignoreCase = true) || 
                    it.id.equals(token, ignoreCase = true) 
                }
                if (!existsLocally) {
                    val firestoreDocs = try {
                        firestore.collection("users").whereEqualTo("email", token).limit(1).get().await()
                    } catch (_: Exception) { null }

                    val existsInFirestore = firestoreDocs != null && !firestoreDocs.isEmpty

                    if (!existsInFirestore) {
                        errorMessage = "The user or email '$token' does not exist in the system database. Please register the user first."
                        isSaving = false
                        return@launch
                    }
                }
            }

            val userId = prefs.userId.firstOrNull() ?: return@launch
            val currentId = eventId ?: UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val attendees = if (trimmedAttendee.isNotBlank()) listOf(trimmedAttendee) else emptyList()
            
            val existing = if (eventId != null) dao.getEventById(eventId!!) else null
            val createdAt = existing?.createdAt ?: now

            val finalStart = if (isAllDay) {
                Calendar.getInstance().apply {
                    timeInMillis = startDate
                    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                }.timeInMillis
            } else startDate

            val finalEnd = if (isAllDay) {
                Calendar.getInstance().apply {
                    timeInMillis = endDate
                    set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59); set(Calendar.MILLISECOND, 999)
                }.timeInMillis
            } else endDate

            dao.insertEvent(CalendarEventEntity(
                id = currentId, title = title, description = description.ifBlank { null },
                location = location.ifBlank { null }, startTime = finalStart, endTime = finalEnd,
                isAllDay = isAllDay, category = category.name, reminderMinutes = reminderMinutes,
                createdBy = existing?.createdBy ?: userId,
                attendees = com.google.gson.Gson().toJson(attendees),
                pastDueNote = if (isPastDue) pastDueNote.ifBlank { null } else null,
                isReminded = if (isPastDue) isReminded else false,
                createdAt = createdAt, updatedAt = now
            ))
            // Push to Firestore immediately
            firestore.collection("events").document(currentId).set(hashMapOf(
                "id" to currentId, "title" to title,
                "description" to description.ifBlank { null },
                "location" to location.ifBlank { null },
                "startTime" to finalStart, "endTime" to finalEnd,
                "isAllDay" to isAllDay, "category" to category.name,
                "reminderMinutes" to reminderMinutes, 
                "createdBy" to (existing?.createdBy ?: userId),
                "attendees" to attendees,
                "pastDueNote" to (if (isPastDue) pastDueNote.ifBlank { null } else null),
                "isReminded" to (if (isPastDue) isReminded else false),
                "isDeleted" to false, "createdAt" to createdAt, "updatedAt" to now
            )).addOnSuccessListener {
                syncManager.triggerImmediateSync()
            }

            // Record Audit Log / History for Integrity
            val actionType = if (eventId != null) "EVENT_UPDATED" else "EVENT_CREATED"
            val myUserEmail = prefs.userEmail.firstOrNull() ?: ""
            val userIdentifier = if (myUserEmail.isNotBlank()) myUserEmail else userId
            val sdf = SimpleDateFormat("MMM d, yyyy h:mm a", Locale.getDefault())
            val changeSummary = if (eventId != null) {
                "Event '$title' updated by $userIdentifier (Time: ${sdf.format(Date(startDate))}, Location: '${location.ifBlank { "Virtual/Office" }}')"
            } else {
                "Event '$title' created by $userIdentifier"
            }

            // Post notifications for attendees when an event is created or updated
            if (attendees.isNotEmpty()) {
                val formattedStart = sdf.format(Date(finalStart))
                val formattedEnd = sdf.format(Date(finalEnd))
                val notifTitle = if (eventId == null) "📅 New Event Added: $title" else "✏️ Event Updated: $title"
                val notifBody = if (eventId == null) {
                    "$userIdentifier added you to '$title' on $formattedStart."
                } else {
                    "'$title' updated by $userIdentifier. Starts: $formattedStart | Ends: $formattedEnd"
                }

                for (att in attendees) {
                    if (att.isNotBlank() && !att.equals(myUserEmail, ignoreCase = true) && !att.equals(userId, ignoreCase = true)) {
                        val notifData = hashMapOf(
                            "recipientId" to att,
                            "recipientEmail" to att.lowercase(),
                            "title" to notifTitle,
                            "body" to notifBody,
                            "isRead" to false,
                            "createdAt" to now
                        )
                        try {
                            firestore.collection("notifications").add(notifData)
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                }
            }

            val auditLog = AuditLogEntity(
                id = UUID.randomUUID().toString(),
                userId = userIdentifier,
                action = actionType,
                entityType = "CALENDAR_EVENT",
                entityId = currentId,
                details = changeSummary,
                timestamp = now
            )
            auditLogDao.insertLog(auditLog)

            firestore.collection("audit_logs").document(auditLog.id).set(hashMapOf(
                "id" to auditLog.id,
                "userId" to userIdentifier,
                "action" to actionType,
                "entityType" to "CALENDAR_EVENT",
                "entityId" to currentId,
                "details" to changeSummary,
                "timestamp" to now
            ))

            isSaving = false
            onDone()
        }
    }
}

// ─── CALENDAR SCREEN ───
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalendarScreen(
    onAddEvent: () -> Unit, 
    onEventClick: (String) -> Unit, 
    role: UserRole,
    paddingValues: PaddingValues = PaddingValues(0.dp),
    vm: CalendarViewModel = hiltViewModel()
) {
    val events by vm.allEvents.collectAsState()
    val selectedDate by vm.selectedDate.collectAsState()
    val selectedDayEvents by vm.selectedDayEvents.collectAsState()
    var viewMode by remember { mutableStateOf(0) } // 0=month, 1=week, 2=agenda

    LaunchedEffect(Unit) {
        vm.selectDate(System.currentTimeMillis())
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        floatingActionButton = {
            if (role == UserRole.ADMIN) {
                ExtendedFloatingActionButton(
                    onClick = onAddEvent,
                    icon = { Icon(Icons.Default.Add, null) },
                    text = { Text("New Event", fontWeight = FontWeight.Bold) },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shape = RoundedCornerShape(16.dp)
                )
            }
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize()) {
            // Standardized Header
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp)
            ) {
                AsyncImage(
                    model = "https://images.unsplash.com/photo-1497366216548-37526070297c?q=80&w=2069&auto=format&fit=crop",
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Black.copy(alpha = 0.5f),
                                    GradientStart.copy(alpha = 0.7f),
                                    GradientEnd.copy(alpha = 0.95f)
                                )
                            )
                        )
                )
                
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 24.dp, end = 12.dp, bottom = 28.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "Schedule & Events",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White,
                            modifier = Modifier.weight(1f)
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (role == UserRole.ADMIN) {
                                IconButton(onClick = onAddEvent) { 
                                    Icon(Icons.Default.AddCircleOutline, "Add Event", tint = Color.White)
                                }
                            }
                        }
                    }
                    Text(
                        "Calendar management & planning",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.7f),
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }

            // View mode tabs
            TabRow(
                selectedTabIndex = viewMode,
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.primary,
                indicator = { tabPositions ->
                    TabRowDefaults.SecondaryIndicator(
                        Modifier.tabIndicatorOffset(tabPositions[viewMode]),
                        color = MaterialTheme.colorScheme.primary,
                        height = 3.dp
                    )
                },
                divider = {}
            ) {
                listOf("Month", "Week", "Agenda").forEachIndexed { i, label ->
                    Tab(
                        selected = viewMode == i, 
                        onClick = { viewMode = i }, 
                        text = { 
                            Text(
                                label, 
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (viewMode == i) FontWeight.Bold else FontWeight.Medium
                            ) 
                        }
                    )
                }
            }
            
            Box(modifier = Modifier.weight(1f).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))) {
                val labelsJson by vm.fieldLabelsJson.collectAsState()
                val fieldOverrides = remember(labelsJson) { com.example.eaexecutiveassistant.features.maintenance.parseFieldLabels(labelsJson) }

                when (viewMode) {
                    0 -> MonthView(events, selectedDate, vm::selectDate, selectedDayEvents, onEventClick, paddingValues.calculateBottomPadding() + 80.dp, fieldOverrides)
                    1 -> WeekView(events, selectedDate, vm::selectDate, selectedDayEvents, onEventClick, paddingValues.calculateBottomPadding() + 80.dp, fieldOverrides)
                    2 -> AgendaView(events, onEventClick, paddingValues.calculateBottomPadding() + 80.dp, fieldOverrides)
                }
            }
        }
    }
}

fun getEventCategoryColor(category: EventCategory): Color = when (category) {
    EventCategory.MEETING -> EventMeeting
    EventCategory.TRAVEL -> EventTravel
    EventCategory.DEADLINE -> EventDeadline
    EventCategory.PERSONAL -> EventPersonal
    else -> EventGeneral
}

@Composable
fun MonthView(events: List<CalendarEvent>, selectedDate: Long, onDateSelect: (Long) -> Unit, dayEvents: List<CalendarEvent>, onEventClick: (String) -> Unit, bottomPadding: Dp, labelsMap: Map<String, String> = emptyMap()) {
    val sdf = SimpleDateFormat("MMMM yyyy", Locale.getDefault())
    var displayedMonth by remember { mutableStateOf(Calendar.getInstance().apply { timeInMillis = selectedDate }) }

    LaunchedEffect(selectedDate) {
        displayedMonth = Calendar.getInstance().apply { timeInMillis = selectedDate }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottomPadding + 32.dp)
    ) {
        // Month navigation with premium styling
        item {
            Card(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), 
                    horizontalArrangement = Arrangement.SpaceBetween, 
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { displayedMonth = (displayedMonth.clone() as Calendar).apply { add(Calendar.MONTH, -1) } }) {
                        Icon(Icons.Default.ChevronLeft, "Previous")
                    }
                    Text(sdf.format(displayedMonth.time), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.primary)
                    IconButton(onClick = { displayedMonth = (displayedMonth.clone() as Calendar).apply { add(Calendar.MONTH, 1) } }) {
                        Icon(Icons.Default.ChevronRight, "Next")
                    }
                }
            }
        }

        // Day headers
        item {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat").forEach { day ->
                    Text(
                        day, 
                        modifier = Modifier.weight(1f), 
                        style = MaterialTheme.typography.labelSmall, 
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), 
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Calendar grid
        item {
            val firstDayOfMonth = (displayedMonth.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1) }
            val startOffset = firstDayOfMonth.get(Calendar.DAY_OF_WEEK) - 1
            val daysInMonth = displayedMonth.getActualMaximum(Calendar.DAY_OF_MONTH)
            val today = Calendar.getInstance()
            val cells = startOffset + daysInMonth
            val rows = (cells + 6) / 7

            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                repeat(rows) { row ->
                    Row(modifier = Modifier.fillMaxWidth()) {
                        repeat(7) { col ->
                            val cellIndex = row * 7 + col
                            val day = cellIndex - startOffset + 1
                            if (day < 1 || day > daysInMonth) {
                                Spacer(Modifier.weight(1f).aspectRatio(1.2f))
                            } else {
                                val dayTimestamp = Calendar.getInstance().apply {
                                    set(Calendar.YEAR, displayedMonth.get(Calendar.YEAR))
                                    set(Calendar.MONTH, displayedMonth.get(Calendar.MONTH))
                                    set(Calendar.DAY_OF_MONTH, day)
                                    set(Calendar.HOUR_OF_DAY, 12)
                                    set(Calendar.MINUTE, 0)
                                    set(Calendar.SECOND, 0)
                                }.timeInMillis

                                val dayStart = Calendar.getInstance().apply { timeInMillis = dayTimestamp; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
                                val dayEnd = Calendar.getInstance().apply { timeInMillis = dayTimestamp; set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59); set(Calendar.MILLISECOND, 999) }.timeInMillis
                                val cellEvents = events.filter { event ->
                                    if (event.isAllDay) {
                                        event.startTime <= dayEnd && event.endTime >= dayStart
                                    } else {
                                        event.startTime <= dayEnd && event.endTime >= dayStart
                                    }
                                }.distinctBy { "${it.id}_${it.title.lowercase().trim()}_${it.startTime}" }
                                val isSelected = run {
                                    val selCal = Calendar.getInstance().apply { timeInMillis = selectedDate }
                                    selCal.get(Calendar.DAY_OF_MONTH) == day && selCal.get(Calendar.MONTH) == displayedMonth.get(Calendar.MONTH) && selCal.get(Calendar.YEAR) == displayedMonth.get(Calendar.YEAR)
                                }
                                val isToday = today.get(Calendar.DAY_OF_MONTH) == day && today.get(Calendar.MONTH) == displayedMonth.get(Calendar.MONTH) && today.get(Calendar.YEAR) == displayedMonth.get(Calendar.YEAR)

                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .aspectRatio(1.2f)
                                        .padding(4.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(
                                            when {
                                                isSelected -> MaterialTheme.colorScheme.primary
                                                isToday -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                                else -> Color.Transparent
                                            }
                                        )
                                        .clickable { onDateSelect(dayTimestamp) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            day.toString(), 
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = when { 
                                                isSelected -> Color.White
                                                isToday -> MaterialTheme.colorScheme.primary
                                                else -> MaterialTheme.colorScheme.onSurface 
                                            },
                                            fontWeight = if (isToday || isSelected) FontWeight.ExtraBold else FontWeight.Medium
                                        )
                                        if (cellEvents.isNotEmpty()) {
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                cellEvents.take(3).forEach { event ->
                                                    val eventEnded = System.currentTimeMillis() > event.endTime
                                                    Box(
                                                        modifier = Modifier
                                                            .size(5.dp)
                                                            .background(
                                                                if (isSelected) Color.White else if (eventEnded) EAError else getEventCategoryColor(event.category),
                                                                CircleShape
                                                            )
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item { 
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(modifier = Modifier.width(4.dp).height(16.dp).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp)))
                Text(
                    text = "Daily Agenda",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.weight(1f))
                Text(
                    SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(selectedDate)),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        if (dayEvents.isEmpty()) {
            item { 
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.5f)),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                ) {
                    Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text("No events scheduled", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        } else {
            items(dayEvents, key = { it.id }) { EventListItem(it, onEventClick, labelsMap) }
        }
    }
}

@Composable
fun WeekView(
    events: List<CalendarEvent>,
    selectedDate: Long,
    onDateSelect: (Long) -> Unit,
    dayEvents: List<CalendarEvent>,
    onEventClick: (String) -> Unit,
    bottomPadding: Dp,
    labelsMap: Map<String, String> = emptyMap()
) {
    val weekStart = remember(selectedDate) {
        Calendar.getInstance().apply {
            timeInMillis = selectedDate
            firstDayOfWeek = Calendar.SUNDAY // Explicitly enforce Sunday as first day of week on ALL devices
            set(Calendar.DAY_OF_WEEK, Calendar.SUNDAY)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
    }
    Column(modifier = Modifier.fillMaxSize()) {
        Card(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(2.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth().padding(6.dp)) {
                repeat(7) { i ->
                    val dayCal = (weekStart.clone() as Calendar).apply { add(Calendar.DAY_OF_WEEK, i) }
                    val dayTimestamp = dayCal.timeInMillis
                    val isSelected = SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date(dayTimestamp)) ==
                            SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date(selectedDate))
                    val dayStart = (dayCal.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
                    val dayEnd = (dayCal.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59); set(Calendar.MILLISECOND, 999) }.timeInMillis
                    val cellEvents = events.filter { event ->
                        if (event.isAllDay) {
                            event.startTime <= dayEnd && event.endTime >= dayStart
                        } else {
                            event.startTime <= dayEnd && event.endTime >= dayStart
                        }
                    }.distinctBy { "${it.id}_${it.title.lowercase().trim()}_${it.startTime}" }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent
                            )
                            .clickable { onDateSelect(dayTimestamp) }
                            .padding(vertical = 10.dp, horizontal = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            SimpleDateFormat("EEE", Locale.getDefault()).format(Date(dayTimestamp)).take(3), 
                            style = MaterialTheme.typography.labelSmall, 
                            color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            SimpleDateFormat("d", Locale.getDefault()).format(Date(dayTimestamp)),
                            style = MaterialTheme.typography.bodyMedium, 
                            fontWeight = FontWeight.ExtraBold, 
                            color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurface
                        )
                        if (cellEvents.isNotEmpty()) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                cellEvents.take(3).forEach { event ->
                                    val eventEnded = System.currentTimeMillis() > event.endTime
                                    Box(
                                        modifier = Modifier
                                            .size(5.dp)
                                            .background(
                                                if (isSelected) Color.White else if (eventEnded) EAError else getEventCategoryColor(event.category),
                                                CircleShape
                                            )
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(modifier = Modifier.width(4.dp).height(16.dp).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp)))
            Text(
                text = "Events for Date",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.ExtraBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.weight(1f))
            Text(
                SimpleDateFormat("EEE, MMM d, yyyy", Locale.getDefault()).format(Date(selectedDate)),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f), 
            contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding + 32.dp), 
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (dayEvents.isEmpty()) {
                item { 
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.5f)),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                    ) {
                        Box(modifier = Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
                            Text("No events scheduled for this date", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            } else {
                items(dayEvents, key = { it.id }) { EventListItem(it, onEventClick, labelsMap) }
            }
        }
    }
}

@Composable
fun DailyView(
    events: List<CalendarEvent>,
    selectedDate: Long,
    onDateSelect: (Long) -> Unit,
    dayEvents: List<CalendarEvent>,
    onEventClick: (String) -> Unit,
    bottomPadding: Dp,
    labelsMap: Map<String, String> = emptyMap()
) {
    val dayCal = remember(selectedDate) { Calendar.getInstance().apply { timeInMillis = selectedDate } }
    val sdfFull = SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.getDefault())

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = bottomPadding + 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Day Navigation Header
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        val prev = (dayCal.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, -1) }
                        onDateSelect(prev.timeInMillis)
                    }) {
                        Icon(Icons.Default.ChevronLeft, "Previous Day")
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = sdfFull.format(dayCal.time),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "${dayEvents.size} event(s) for this day",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = {
                        val next = (dayCal.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 1) }
                        onDateSelect(next.timeInMillis)
                    }) {
                        Icon(Icons.Default.ChevronRight, "Next Day")
                    }
                }
            }
        }

        if (dayEvents.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.5f)),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                ) {
                    Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text("No events scheduled for this day", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        } else {
            items(dayEvents, key = { it.id }) { EventListItem(it, onEventClick, labelsMap) }
        }
    }
}

@Composable
fun YearlyView(
    events: List<CalendarEvent>,
    selectedDate: Long,
    onDateSelect: (Long) -> Unit,
    onSwitchToMonth: () -> Unit,
    onEventClick: (String) -> Unit,
    bottomPadding: Dp,
    labelsMap: Map<String, String> = emptyMap()
) {
    var displayedYear by remember { mutableStateOf(Calendar.getInstance().apply { timeInMillis = selectedDate }.get(Calendar.YEAR)) }
    val monthNames = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    val yearlyEvents = remember(events, displayedYear) {
        events.filter { event ->
            val cal = Calendar.getInstance().apply { timeInMillis = event.startTime }
            cal.get(Calendar.YEAR) == displayedYear
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = bottomPadding + 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Year Navigation Header
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { displayedYear-- }) {
                        Icon(Icons.Default.ChevronLeft, "Previous Year")
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = displayedYear.toString(),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "${yearlyEvents.size} total events in $displayedYear",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { displayedYear++ }) {
                        Icon(Icons.Default.ChevronRight, "Next Year")
                    }
                }
            }
        }

        // 12 Months Grid Overview
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for (row in 0 until 4) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        for (col in 0 until 3) {
                            val monthIndex = row * 3 + col
                            val monthCal = Calendar.getInstance().apply {
                                set(Calendar.YEAR, displayedYear)
                                set(Calendar.MONTH, monthIndex)
                                set(Calendar.DAY_OF_MONTH, 1)
                                set(Calendar.HOUR_OF_DAY, 0)
                                set(Calendar.MINUTE, 0)
                                set(Calendar.SECOND, 0)
                                set(Calendar.MILLISECOND, 0)
                            }
                            val monthStart = monthCal.timeInMillis
                            val monthEnd = (monthCal.clone() as Calendar).apply {
                                set(Calendar.DAY_OF_MONTH, getActualMaximum(Calendar.DAY_OF_MONTH))
                                set(Calendar.HOUR_OF_DAY, 23)
                                set(Calendar.MINUTE, 59)
                                set(Calendar.SECOND, 59)
                                set(Calendar.MILLISECOND, 999)
                            }.timeInMillis

                            val monthEvents = yearlyEvents.filter { it.startTime in monthStart..monthEnd }
                            val isCurrentMonth = Calendar.getInstance().get(Calendar.YEAR) == displayedYear && Calendar.getInstance().get(Calendar.MONTH) == monthIndex

                            Card(
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1.1f)
                                    .clickable {
                                        onDateSelect(monthStart)
                                        onSwitchToMonth()
                                    },
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = if (isCurrentMonth) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f) else MaterialTheme.colorScheme.surface
                                ),
                                border = BorderStroke(
                                    width = if (isCurrentMonth) 2.dp else 1.dp,
                                    color = if (isCurrentMonth) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp).fillMaxSize(),
                                    verticalArrangement = Arrangement.SpaceBetween,
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        text = monthNames[monthIndex],
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isCurrentMonth) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                    )
                                    Box(
                                        modifier = Modifier
                                            .size(36.dp)
                                            .background(
                                                color = if (monthEvents.isNotEmpty()) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceVariant,
                                                shape = CircleShape
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "${monthEvents.size}",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = if (monthEvents.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Text(
                                        text = if (monthEvents.isEmpty()) "No events" else "${monthEvents.size} events",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AgendaView(events: List<CalendarEvent>, onEventClick: (String) -> Unit, bottomPadding: Dp, labelsMap: Map<String, String> = emptyMap()) {
    val upcoming = events.filter { it.startTime >= System.currentTimeMillis() }.sortedBy { it.startTime }
    LazyColumn(
        contentPadding = PaddingValues(top = 16.dp, bottom = bottomPadding + 32.dp), 
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (upcoming.isEmpty()) {
            item { 
                Box(modifier = Modifier.fillMaxWidth().padding(top = 64.dp), contentAlignment = Alignment.Center) {
                    Text("No upcoming events", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            items(upcoming, key = { it.id }) { EventListItem(it, onEventClick, labelsMap) }
        }
    }
}

@Composable
fun EventListItem(event: CalendarEvent, onClick: (String) -> Unit, labelsMap: Map<String, String> = emptyMap()) {
    val eventCategoryLabel = labelsMap["event_category"] ?: "Event Category"
    val eventLocationLabel = labelsMap["event_location"] ?: "Event Location"
    val dueDateLabel = labelsMap["due_date"] ?: "Schedule"

    val currentTime by produceState(initialValue = System.currentTimeMillis()) {
        while (true) {
            delay(5_000L) // Refresh time every 5 seconds for real-time automatic transition
            value = System.currentTimeMillis()
        }
    }
    val isEnded = currentTime > event.endTime

    val color = when (event.category) {
        EventCategory.MEETING -> EventMeeting
        EventCategory.TRAVEL -> EventTravel
        EventCategory.DEADLINE -> EventDeadline
        EventCategory.PERSONAL -> EventPersonal
        else -> EventGeneral
    }
    val activeColor = if (isEnded) EAError else color
    
    val categoryIcon = when (event.category) {
        EventCategory.MEETING -> Icons.Default.Groups
        EventCategory.TRAVEL -> Icons.Default.FlightTakeoff
        EventCategory.DEADLINE -> Icons.Default.Alarm
        EventCategory.PERSONAL -> Icons.Default.Favorite
        else -> Icons.Default.Event
    }

    Card(
        onClick = { onClick(event.id) }, 
        shape = RoundedCornerShape(16.dp), 
        colors = CardDefaults.cardColors(
            containerColor = if (isEnded) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surface
        ), 
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(
            width = 1.5.dp,
            color = if (isEnded) EAError else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
        ),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.padding(14.dp).fillMaxWidth(), 
            verticalAlignment = Alignment.CenterVertically, 
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(if (isEnded) EAError.copy(alpha = 0.15f) else color.copy(alpha = 0.12f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isEnded) Icons.Default.Flag else categoryIcon,
                    contentDescription = null,
                    tint = activeColor,
                    modifier = Modifier.size(22.dp)
                )
            }
            
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Surface(shape = RoundedCornerShape(6.dp), color = activeColor.copy(alpha = 0.12f)) {
                        Text(
                            "$eventCategoryLabel: ${event.category.name}",
                            style = MaterialTheme.typography.labelSmall,
                            color = activeColor,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    if (isEnded) {
                        Surface(shape = RoundedCornerShape(6.dp), color = EAError.copy(alpha = 0.18f)) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Default.Flag, null, tint = EAError, modifier = Modifier.size(10.dp))
                                Text(
                                    "EVENT ENDED",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                    color = EAError,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                        }
                    }
                }
                Text(
                    event.title, 
                    style = MaterialTheme.typography.bodyLarge, 
                    fontWeight = FontWeight.Bold,
                    color = if (isEnded) EAError else MaterialTheme.colorScheme.onSurface
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(
                        Icons.Default.Schedule, 
                        null, 
                        modifier = Modifier.size(12.dp), 
                        tint = if (isEnded) EAError else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val timeText = if (event.isAllDay) {
                        "All Day"
                    } else {
                        val sdf = SimpleDateFormat("h:mm a", Locale.getDefault())
                        "${sdf.format(Date(event.startTime))} – ${sdf.format(Date(event.endTime))}"
                    }
                    Text(
                        "$dueDateLabel: $timeText",
                        style = MaterialTheme.typography.labelSmall, 
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!event.location.isNullOrBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(
                            Icons.Default.LocationOn, 
                            null, 
                            modifier = Modifier.size(12.dp), 
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "$eventLocationLabel: ${event.location}", 
                            style = MaterialTheme.typography.labelSmall, 
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                    }
                }
            }
            
            Icon(
                Icons.Default.ChevronRight, 
                null, 
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
            )
        }
    }
}

// ─── EVENT DETAIL ───
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventDetailScreen(eventId: String, onBack: () -> Unit, onEdit: (String) -> Unit, role: UserRole, vm: CalendarViewModel = hiltViewModel()) {
    val events by vm.allEvents.collectAsState()
    val event = events.find { it.id == eventId }
    val currentUserId by vm.userId.collectAsState()
    val currentUserEmail by vm.userEmail.collectAsState()
    
    val isCreator = event?.createdBy == currentUserId || (!currentUserEmail.isNullOrBlank() && event?.createdBy?.equals(currentUserEmail, ignoreCase = true) == true)
    val isAttendee = event?.attendees?.any { att ->
        att.equals(currentUserId, ignoreCase = true) || (!currentUserEmail.isNullOrBlank() && att.equals(currentUserEmail, ignoreCase = true))
    } == true
    val canModify = role == UserRole.ADMIN || isCreator || isAttendee

    val auditLogs by vm.getAuditLogsForEvent(eventId).collectAsState(initial = emptyList())

    Scaffold(topBar = { TopAppBar(title = { Text("Event Details") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, null) } },
        actions = {
            if (canModify) {
                IconButton(onClick = { onEdit(eventId) }) { Icon(Icons.Default.Edit, null) }
                event?.let { IconButton(onClick = { vm.deleteEvent(it.id); onBack() }) { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) } }
            }
        }) }) { padding ->
        if (event == null) { Box(modifier = Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }; return@Scaffold }
        LazyColumn(modifier = Modifier.padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val isEnded = System.currentTimeMillis() > event.endTime
            if (isEnded) {
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = EAError.copy(alpha = 0.12f)),
                        border = BorderStroke(1.dp, EAError.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(Icons.Default.Flag, null, tint = EAError, modifier = Modifier.size(24.dp))
                            Column {
                                Text("EVENT ENDED", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.ExtraBold, color = EAError)
                                Text("This event has reached its scheduled end time.", style = MaterialTheme.typography.bodySmall, color = EAError)
                            }
                        }
                    }
                }
            }

            item {
                val color = if (isEnded) EAError else when (event.category) { EventCategory.MEETING -> EventMeeting; EventCategory.TRAVEL -> EventTravel; EventCategory.DEADLINE -> EventDeadline; EventCategory.PERSONAL -> EventPersonal; else -> EventGeneral }
                Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.1f))) {
                    Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(event.category.name, style = MaterialTheme.typography.labelSmall, color = color)
                        Text(event.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Schedule, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                            val timeText = if (event.isAllDay) {
                                val dateStr = SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(event.startTime))
                                "$dateStr • All Day Event"
                            } else {
                                val sdf = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
                                "${sdf.format(Date(event.startTime))} – ${sdf.format(Date(event.endTime))}"
                            }
                            Text(timeText, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        }
                        event.location?.let { Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Default.LocationOn, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp)); Text(it, style = MaterialTheme.typography.bodyMedium) } }
                        event.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        
                        if (event.attendees.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.People, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                                Text("Recipient Email: ${event.attendees.joinToString(", ")}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }

            // Audit Trail / History Section
            item {
                if (auditLogs.isNotEmpty()) {
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Default.History, null, tint = MaterialTheme.colorScheme.primary)
                                Text(
                                    "Edit History & Integrity Log",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                            auditLogs.forEach { log ->
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            log.action.replace("_", " "),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            SimpleDateFormat("MMM d, yyyy h:mm a", Locale.getDefault()).format(Date(log.timestamp)),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    log.details?.let {
                                        Text(
                                            it,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

// ─── ADD/EDIT EVENT SCREEN ───
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddEventScreen(eventId: String? = null, onBack: () -> Unit, vm: AddEventViewModel = hiltViewModel()) {
    var showCategoryMenu by remember { mutableStateOf(false) }
    val labelsJson by vm.fieldLabelsJson.collectAsState()
    val fieldOverrides = remember(labelsJson) { com.example.eaexecutiveassistant.features.maintenance.parseFieldLabels(labelsJson) }
    val eventCategoryLabel = fieldOverrides["event_category"] ?: "Event Category"
    val eventLocationLabel = fieldOverrides["event_location"] ?: "Event Location"

    LaunchedEffect(eventId) {
        vm.loadEvent(eventId)
    }

    // Date & Time Picker Dialog Visibility Flags
    var showDatePicker by remember { mutableStateOf(false) }
    var showStartTimePicker by remember { mutableStateOf(false) }
    var showEndTimePicker by remember { mutableStateOf(false) }

    Scaffold(
        topBar = { TopAppBar(title = { Text(if (eventId == null) "New Event" else "Edit Event") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.Close, null) } },
            actions = { TextButton(onClick = { vm.save(onBack) }, enabled = vm.title.isNotBlank() && !vm.isSaving && vm.isDateRangeValid) { Text(if (eventId == null) "Save" else "Update") } }) }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedTextField(value = vm.title, onValueChange = { vm.title = it }, label = { Text("Event Title *") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
            OutlinedTextField(value = vm.description, onValueChange = { vm.description = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth(), minLines = 2, shape = RoundedCornerShape(12.dp))
            OutlinedTextField(value = vm.location, onValueChange = { vm.location = it }, label = { Text(eventLocationLabel) }, leadingIcon = { Icon(Icons.Default.LocationOn, null) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
            OutlinedTextField(
                value = vm.attendeeEmail, 
                onValueChange = { vm.attendeeEmail = it }, 
                label = { Text("Recipient Email") }, 
                placeholder = { Text("e.g. user@gmail.com") },
                leadingIcon = { Icon(Icons.Default.Email, null) }, 
                trailingIcon = { if (vm.attendeeEmail.isNotBlank()) IconButton(onClick = { vm.attendeeEmail = "" }) { Icon(Icons.Default.Clear, null) } },
                modifier = Modifier.fillMaxWidth(), 
                shape = RoundedCornerShape(12.dp)
            )

            val chattedEmails by vm.chattedUserEmails.collectAsState()
            val myEm by vm.myEmail.collectAsState()
            val filteredSuggestions = remember(chattedEmails, vm.attendeeEmail, myEm) {
                chattedEmails.filter { 
                    it.isNotBlank() && !it.equals(myEm, ignoreCase = true)
                }.take(5)
            }

            if (filteredSuggestions.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Suggested Chat Contacts (Tap to select):",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        filteredSuggestions.forEach { suggestedEmail ->
                            SuggestionChip(
                                onClick = { vm.attendeeEmail = suggestedEmail },
                                label = { Text(suggestedEmail, style = MaterialTheme.typography.labelSmall) },
                                icon = { Icon(Icons.Default.Person, null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary) },
                                shape = RoundedCornerShape(10.dp)
                            )
                        }
                    }
                }
            }

            // Category
            ExposedDropdownMenuBox(expanded = showCategoryMenu, onExpandedChange = { showCategoryMenu = it }) {
                OutlinedTextField(value = vm.category.name, onValueChange = {}, readOnly = true, label = { Text(eventCategoryLabel) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(showCategoryMenu) }, modifier = Modifier.fillMaxWidth().menuAnchor(), shape = RoundedCornerShape(12.dp))
                ExposedDropdownMenu(expanded = showCategoryMenu, onDismissRequest = { showCategoryMenu = false }) {
                    EventCategory.entries.forEach { cat ->
                        DropdownMenuItem(text = { Text(cat.name) }, onClick = { vm.category = cat; showCategoryMenu = false })
                    }
                }
            }

            // All Day Switch
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("All day event", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = vm.isAllDay,
                    onCheckedChange = { checked ->
                        vm.isAllDay = checked
                        if (checked) {
                            val startCal = Calendar.getInstance().apply {
                                timeInMillis = vm.startDate
                                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                            }
                            val endCal = Calendar.getInstance().apply {
                                timeInMillis = vm.endDate
                                set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59); set(Calendar.MILLISECOND, 999)
                            }
                            vm.startDate = startCal.timeInMillis
                            vm.endDate = endCal.timeInMillis
                        }
                    }
                )
            }

            // Date Selection
            OutlinedCard(
                onClick = { showDatePicker = true },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Default.Event, null, tint = MaterialTheme.colorScheme.primary)
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Date", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(SimpleDateFormat("EEEE, MMM d, yyyy", Locale.getDefault()).format(Date(vm.startDate)), style = MaterialTheme.typography.bodyMedium)
                    }
                    // Category indicator dot for the event being added
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .background(getEventCategoryColor(vm.category).copy(alpha = 0.12f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(getEventCategoryColor(vm.category), CircleShape)
                        )
                        Text(
                            text = vm.category.name,
                            style = MaterialTheme.typography.labelSmall,
                            color = getEventCategoryColor(vm.category),
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            if (!vm.isAllDay) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    // Start Time
                    OutlinedCard(
                        onClick = { showStartTimePicker = true },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.Schedule, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            Column {
                                Text("Starts", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(vm.startDate)), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }

                    // End Time
                    OutlinedCard(
                        onClick = { showEndTimePicker = true },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.Schedule, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            Column {
                                Text("Ends", style = MaterialTheme.typography.labelSmall, color = if (!vm.isDateRangeValid) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(vm.endDate)), style = MaterialTheme.typography.bodyMedium, color = if (!vm.isDateRangeValid) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                }
                if (!vm.isDateRangeValid && !vm.isPastDue) {
                    Text("End time must be after start time", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 4.dp))
                }
            }

            // Past Due Note Section
            androidx.compose.animation.AnimatedVisibility(
                visible = vm.isPastDue,
                enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.expandVertically(),
                exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.shrinkVertically()
            ) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.1f)),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.3f))
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
                            Text("Event is in the past", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                        }
                        Text("Please provide a note and confirm that attendees were notified to proceed.", style = MaterialTheme.typography.bodySmall)
                        
                        OutlinedTextField(
                            value = vm.pastDueNote,
                            onValueChange = { vm.pastDueNote = it },
                            label = { Text("Justification Note *") },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            isError = vm.pastDueNote.isBlank()
                        )
                        
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Checkbox(checked = vm.isReminded, onCheckedChange = { vm.isReminded = it })
                            Text("Attendees have been notified", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }

            vm.errorMessage?.let { msg ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer), shape = RoundedCornerShape(12.dp)) {
                    Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Error, null, tint = MaterialTheme.colorScheme.error)
                        Text(msg, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            if (vm.isSaving) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .background(getEventCategoryColor(vm.category), CircleShape)
                    )
                    Text(
                        "Adding event to Calendar...",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                }
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }

    // Dialogs
    if (showDatePicker) {
        val initialUtcMs = remember(vm.startDate) {
            val localCal = Calendar.getInstance().apply { timeInMillis = vm.startDate }
            val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                set(localCal.get(Calendar.YEAR), localCal.get(Calendar.MONTH), localCal.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }
            utcCal.timeInMillis
        }
        val dateState = rememberDatePickerState(initialSelectedDateMillis = initialUtcMs)

        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    val selectedUtcMs = dateState.selectedDateMillis ?: System.currentTimeMillis()
                    val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = selectedUtcMs }
                    val year = utcCal.get(Calendar.YEAR)
                    val month = utcCal.get(Calendar.MONTH)
                    val day = utcCal.get(Calendar.DAY_OF_MONTH)

                    val currentStartCal = Calendar.getInstance().apply { timeInMillis = vm.startDate }
                    val currentEndCal = Calendar.getInstance().apply { timeInMillis = vm.endDate }

                    val startCal = Calendar.getInstance().apply {
                        set(year, month, day, currentStartCal.get(Calendar.HOUR_OF_DAY), currentStartCal.get(Calendar.MINUTE), 0)
                        set(Calendar.MILLISECOND, 0)
                    }

                    val endCal = Calendar.getInstance().apply {
                        set(year, month, day, currentEndCal.get(Calendar.HOUR_OF_DAY), currentEndCal.get(Calendar.MINUTE), 0)
                        set(Calendar.MILLISECOND, 0)
                    }

                    vm.startDate = startCal.timeInMillis
                    vm.endDate = if (endCal.timeInMillis > startCal.timeInMillis) endCal.timeInMillis else startCal.timeInMillis + 3600000L
                    showDatePicker = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { showDatePicker = false }) { Text("Cancel") } }
        ) { DatePicker(state = dateState) }
    }

    if (showStartTimePicker) {
        val initialCal = remember(vm.startDate) {
            Calendar.getInstance().apply { timeInMillis = vm.startDate }
        }
        val startTimeState = rememberTimePickerState(
            initialHour = initialCal.get(Calendar.HOUR_OF_DAY),
            initialMinute = initialCal.get(Calendar.MINUTE)
        )

        TimePickerDialog(
            onDismissRequest = { showStartTimePicker = false },
            onConfirm = {
                val startCal = Calendar.getInstance().apply {
                    timeInMillis = vm.startDate
                    set(Calendar.HOUR_OF_DAY, startTimeState.hour)
                    set(Calendar.MINUTE, startTimeState.minute)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                vm.startDate = startCal.timeInMillis
                if (vm.endDate <= vm.startDate) {
                    vm.endDate = vm.startDate + 3600000L
                }
                showStartTimePicker = false
            }
        ) { TimePicker(state = startTimeState) }
    }

    if (showEndTimePicker) {
        val initialCal = remember(vm.endDate) {
            Calendar.getInstance().apply { timeInMillis = vm.endDate }
        }
        val endTimeState = rememberTimePickerState(
            initialHour = initialCal.get(Calendar.HOUR_OF_DAY),
            initialMinute = initialCal.get(Calendar.MINUTE)
        )

        TimePickerDialog(
            onDismissRequest = { showEndTimePicker = false },
            onConfirm = {
                val endCal = Calendar.getInstance().apply {
                    timeInMillis = vm.startDate // Set hour/minute on the same day as startDate!
                    set(Calendar.HOUR_OF_DAY, endTimeState.hour)
                    set(Calendar.MINUTE, endTimeState.minute)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                vm.endDate = endCal.timeInMillis
                showEndTimePicker = false
            }
        ) { TimePicker(state = endTimeState) }
    }
}

@Composable
fun TimePickerDialog(
    onDismissRequest: () -> Unit,
    onConfirm: () -> Unit,
    content: @Composable () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = { TextButton(onClick = onConfirm) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismissRequest) { Text("Cancel") } },
        text = { Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { content() } }
    )
}

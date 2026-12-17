package com.example.eaexecutiveassistant.core.notifications

import android.content.Context
import com.example.eaexecutiveassistant.core.data.local.dao.*
import com.example.eaexecutiveassistant.core.data.local.entity.*
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.example.eaexecutiveassistant.core.data.repository.GoogleDriveRepository
import com.example.eaexecutiveassistant.core.domain.model.parseAllowedUserIds
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GlobalNotificationManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val messageDao: MessageDao,
    private val channelDao: ChannelDao,
    private val taskDao: TaskDao,
    private val userDao: UserDao,
    private val calendarEventDao: CalendarEventDao,
    private val documentDao: DocumentDao,
    private val auditLogDao: AuditLogDao,
    private val prefs: EAPreferences,
    private val firestore: FirebaseFirestore,
    private val driveRepo: GoogleDriveRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var channelListener: ListenerRegistration? = null
    private var taskListener: ListenerRegistration? = null
    private var userListener: ListenerRegistration? = null
    private var calendarListener: ListenerRegistration? = null
    private val documentListeners = java.util.Collections.synchronizedList(mutableListOf<ListenerRegistration>())
    private var auditLogListener: ListenerRegistration? = null
    private val messageListeners = ConcurrentHashMap<String, ListenerRegistration>()
    private var isObserving = false

    // Tracks IDs of notifications already shown to prevent duplicates across listener re-attaches
    private val shownNotificationIds = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    // Set by the UI when a chat screen is open — notifications for this channel are suppressed
    @Volatile var activeChannelId: String? = null

    fun startObserving() {
        if (isObserving) return
        isObserving = true

        scope.launch {
            // Pre-seed the dedup set with every message ID already in Room so that
            // a cold-start or process restart never re-notifies for old messages.
            seedShownIdsFromLocalDb()

            // distinctUntilChanged prevents re-attaching all listeners when UID hasn't actually changed
            prefs.userId.distinctUntilChanged().collect { uid ->
                val resolvedUid = if (!uid.isNullOrBlank()) uid else ""
                val email = prefs.userEmail.firstOrNull() ?: ""
                val role = prefs.userRole.firstOrNull() ?: "USER"
                if (resolvedUid.isNotBlank()) {
                    attachUserObserver()
                    attachChannelObserver(resolvedUid)
                    attachTaskObserver(resolvedUid, email)
                    attachCalendarObserver(resolvedUid, email, role)
                    attachDocumentObserver(resolvedUid, email)
                    attachSharedFieldLabelsObserver(resolvedUid, email)
                    attachAuditLogObserver()
                    startPeriodicOverdueCheck(resolvedUid, email)
                    startPeriodicEventCheck(resolvedUid, email)
                } else {
                    stopObserving()
                }
            }
        }
    }

    /**
     * Pre-populate the dedup set with IDs of items already stored locally,
     * so a fresh listener attach never re-notifies for data already seen.
     */
    private suspend fun seedShownIdsFromLocalDb() {
        try {
            // Seed message IDs already in Room
            messageDao.getAllMessageIds().forEach { id -> shownNotificationIds.add("msg:$id") }
            // Seed task IDs already in Room
            taskDao.getAllTasksList().forEach { task -> shownNotificationIds.add("task:${task.id}") }
            // Seed calendar event IDs already in Room
            calendarEventDao.getAllEventsList().forEach { event -> shownNotificationIds.add("event:${event.id}") }
            // Seed document IDs already in Room
            documentDao.getAllDocumentsList().forEach { doc -> shownNotificationIds.add("doc:${doc.id}") }
        } catch (e: Exception) {
            // Non-fatal — dedup set will still work for new items going forward
        }
    }

    private fun attachUserObserver() {
        userListener?.remove()
        userListener = firestore.collection("users")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                scope.launch {
                    val activeDocIds = snapshot.documents.map { it.id }.toSet()
                    val localUsers = userDao.getAllUsersList()
                    for (local in localUsers) {
                        if (!activeDocIds.contains(local.id)) {
                            userDao.deleteUserById(local.id)
                            taskDao.deleteTasksForUser(local.id, local.email)
                            documentDao.deleteDocumentsForUser(local.id, local.email)
                        }
                    }

                    snapshot.documentChanges.forEach { change ->
                        val doc = change.document
                        val docEmail = doc.getString("email") ?: ""
                        if (change.type == com.google.firebase.firestore.DocumentChange.Type.REMOVED || doc.getBoolean("isActive") == false) {
                            userDao.deleteUserById(doc.id)
                            taskDao.deleteTasksForUser(doc.id, docEmail)
                            documentDao.deleteDocumentsForUser(doc.id, docEmail)
                        } else {
                            val entity = com.example.eaexecutiveassistant.core.data.local.entity.UserEntity(
                                id = doc.id,
                                email = docEmail,
                                displayName = doc.getString("displayName") ?: "",
                                role = doc.getString("role") ?: "USER",
                                phone = doc.getString("phone"),
                                avatarUrl = doc.getString("avatarUrl"),
                                isActive = doc.getBoolean("isActive") ?: true,
                                createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis(),
                                updatedAt = doc.getLong("updatedAt") ?: System.currentTimeMillis()
                            )
                            userDao.insertUser(entity)
                        }
                    }
                }
            }
    }

    private fun attachChannelObserver(uid: String) {
        channelListener?.remove()
        channelListener = firestore.collection("channels")
            .whereArrayContains("memberIds", uid)
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                scope.launch {
                    val entities = snapshot.documents.mapNotNull { doc ->
                        try {
                            val channelId = doc.getString("id") ?: doc.id

                            if (doc.getBoolean("isDeleted") == true) {
                                channelDao.permanentDelete(channelId)
                                messageListeners.remove(channelId)?.remove()
                                return@mapNotNull null
                            }

                            observeChannelMessages(channelId, uid)

                            ChannelEntity(
                                id = channelId,
                                name = doc.getString("name") ?: "",
                                description = doc.getString("description"),
                                type = doc.getString("type") ?: "GROUP",
                                memberIds = com.google.gson.Gson().toJson(doc.get("memberIds") as? List<*> ?: listOf(uid)),
                                createdBy = doc.getString("createdBy") ?: "",
                                lastMessageAt = doc.getLong("lastMessageAt") ?: 0L,
                                isDeleted = false,
                                lastSynced = System.currentTimeMillis()
                            )
                        } catch (e: Exception) { null }
                    }
                    if (entities.isNotEmpty()) channelDao.insertChannels(entities)
                }
            }
    }

    private fun observeChannelMessages(channelId: String, currentUid: String) {
        // Guard: never attach a second listener for the same channel
        if (messageListeners.containsKey(channelId)) return

        var isInitialLoad = true

        val listener = firestore.collection("messages")
            .whereEqualTo("channelId", channelId)
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener

                // Capture and flip the flag synchronously on the Firestore callback thread
                // BEFORE launching the coroutine, to avoid the race where the coroutine
                // hasn't set it yet when the next snapshot arrives.
                val capturedIsInitial = isInitialLoad
                isInitialLoad = false

                scope.launch {
                    if (!capturedIsInitial) {
                        snapshot.documentChanges.forEach { change ->
                            if (change.type == DocumentChange.Type.ADDED) {
                                val doc = change.document
                                val msgId = doc.getString("id") ?: doc.id
                                val senderId = doc.getString("senderId") ?: ""
                                val senderName = doc.getString("senderName") ?: "Executive Assistant"
                                val content = doc.getString("content") ?: ""

                                // Skip if: wrong sender, already notified, channel is active (user is reading it),
                                // or the message already exists in Room as read.
                                val alreadyRead = messageDao.getMessageById(msgId)?.isRead == true
                                if (senderId.isNotBlank() && senderId != currentUid &&
                                    content.isNotBlank() &&
                                    channelId != activeChannelId &&
                                    !alreadyRead &&
                                    shownNotificationIds.add("msg:$msgId")
                                ) {
                                    NotificationHelper.sendNotification(
                                        context,
                                        "New Message from $senderName",
                                        content,
                                        notificationId = "msg:$msgId".hashCode(),
                                        targetScreen = "chat",
                                        targetId = channelId
                                    )
                                }
                            }
                        }
                    }

                    val entities = snapshot.documents.mapNotNull { doc ->
                        try {
                            if (doc.getBoolean("isDeleted") == true) {
                                messageDao.permanentDelete(doc.id)
                                return@mapNotNull null
                            }
                            MessageEntity(
                                id = doc.getString("id") ?: doc.id,
                                channelId = doc.getString("channelId") ?: return@mapNotNull null,
                                senderId = doc.getString("senderId") ?: "",
                                senderName = doc.getString("senderName") ?: "",
                                content = doc.getString("content") ?: "",
                                isDeleted = false,
                                createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis(),
                                lastSynced = System.currentTimeMillis()
                            )
                        } catch (e: Exception) { null }
                    }
                    if (entities.isNotEmpty()) messageDao.insertMessages(entities)
                }
            }
        messageListeners[channelId] = listener
    }

    private fun attachTaskObserver(uid: String, email: String) {
        taskListener?.remove()
        var isInitialLoad = true

        taskListener = firestore.collection("tasks")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener

                val capturedIsInitial = isInitialLoad
                isInitialLoad = false

                scope.launch {
                    snapshot.documentChanges.forEach { change ->
                        if (change.type == DocumentChange.Type.REMOVED) {
                            taskDao.permanentDelete(change.document.id)
                        } else if (!capturedIsInitial &&
                            // Only notify on ADDED — not MODIFIED — to prevent re-notifications
                            // when a task's status, priority, or other fields are updated.
                            change.type == DocumentChange.Type.ADDED
                        ) {
                            val doc = change.document
                            val taskId = doc.id
                            val assignedTo = doc.getString("assignedTo") ?: ""
                            val assignedBy = doc.getString("assignedBy") ?: ""
                            val title = doc.getString("title") ?: "Task"
                            val priority = doc.getString("priority") ?: "NORMAL"
                            val notifKey = "task:$taskId"

                            if ((assignedTo == uid || (email.isNotBlank() && assignedTo.equals(email, ignoreCase = true))) &&
                                assignedBy != uid && assignedBy.isNotBlank() &&
                                shownNotificationIds.add(notifKey)
                            ) {
                                NotificationHelper.sendNotification(
                                    context,
                                    "New Task Assigned: $title",
                                    "Priority: $priority | Assigned to you",
                                    notificationId = notifKey.hashCode(),
                                    targetScreen = "task_detail",
                                    targetId = taskId
                                )
                            }
                        }
                    }

                    val activeRemoteIds = snapshot.documents
                        .filter { it.getBoolean("isDeleted") != true }
                        .map { it.id }.toSet()

                    val localTasks = taskDao.getAllTasksList()
                    for (local in localTasks) {
                        if (!activeRemoteIds.contains(local.id)) {
                            val userProofDriveId = prefs.getUserProofDriveFileId(local.id)
                            val proofUrl = local.proofImageUrl
                            val cleanTitle = local.title.take(30).replace(Regex("[^a-zA-Z0-9_ -]"), "").trim().ifBlank { "Task" }
                            val fileName = "Proof_${cleanTitle}_${local.id.take(8)}.jpg"
                            try {
                                driveRepo.deleteFileFromDrive(proofUrl, fileName, userProofDriveId)
                                driveRepo.deleteFileFromDrive(null, "proof_${local.id}.jpg", null)
                            } catch (_: Exception) {}
                            prefs.removeProofBackedUpToDrive(local.id)
                            taskDao.permanentDelete(local.id)
                        }
                    }

                    val now = System.currentTimeMillis()
                    val sdf = SimpleDateFormat("MMM d, yyyy h:mm a", Locale.getDefault())

                    val entities = snapshot.documents.mapNotNull { doc ->
                        try {
                            if (doc.getBoolean("isDeleted") == true) {
                                val localTask = taskDao.getTaskById(doc.id)
                                val userProofDriveId = prefs.getUserProofDriveFileId(doc.id)
                                val proofUrl = localTask?.proofImageUrl ?: doc.getString("proofImageUrl")
                                val title = localTask?.title ?: doc.getString("title") ?: "Task"
                                val cleanTitle = title.take(30).replace(Regex("[^a-zA-Z0-9_ -]"), "").trim().ifBlank { "Task" }
                                val fileName = "Proof_${cleanTitle}_${doc.id.take(8)}.jpg"
                                try {
                                    driveRepo.deleteFileFromDrive(proofUrl, fileName, userProofDriveId)
                                    driveRepo.deleteFileFromDrive(null, "proof_${doc.id}.jpg", null)
                                } catch (_: Exception) {}
                                prefs.removeProofBackedUpToDrive(doc.id)
                                taskDao.permanentDelete(doc.id)
                                return@mapNotNull null
                            }
                            val assignedTo = doc.getString("assignedTo") ?: ""
                            val assignedBy = doc.getString("assignedBy") ?: ""
                            val isMyTask = assignedTo == uid || assignedBy == uid ||
                                           (email.isNotBlank() && (assignedTo.equals(email, ignoreCase = true) || assignedBy.equals(email, ignoreCase = true)))
                            if (isMyTask) {
                                val title = doc.getString("title") ?: ""
                                val dueDate = doc.getLong("dueDate")
                                val status = doc.getString("status") ?: "TODO"
                                val isOverdue = dueDate != null && dueDate < now && status != "DONE" && status != "CANCELLED"
                                val overdueNotifKey = "overdue:${doc.id}"

                                if (isOverdue && shownNotificationIds.add(overdueNotifKey)) {
                                    val formattedDue = sdf.format(Date(dueDate))
                                    NotificationHelper.sendNotification(
                                        context,
                                        "⚠️ Overdue Task Alert: $title",
                                        "This task was due on $formattedDue. Please review or update status.",
                                        notificationId = overdueNotifKey.hashCode(),
                                        targetScreen = "task_detail",
                                        targetId = doc.id
                                    )
                                    firestore.collection("tasks").document(doc.id).update("isReminded", true)
                                }

                                TaskEntity(
                                    id = doc.id,
                                    title = title,
                                    description = doc.getString("description"),
                                    priority = doc.getString("priority") ?: "NORMAL",
                                    status = status,
                                    dueDate = dueDate,
                                    assignedTo = assignedTo,
                                    assignedBy = assignedBy,
                                    isPrivate = doc.getBoolean("isPrivate") ?: false,
                                    isDeleted = false,
                                    pastDueNote = doc.getString("pastDueNote"),
                                    isReminded = (doc.getBoolean("isReminded") ?: false) || isOverdue,
                                    proofImageUrl = doc.getString("proofImageUrl"),
                                    proofNote = doc.getString("proofNote"),
                                    createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis(),
                                    updatedAt = doc.getLong("updatedAt") ?: System.currentTimeMillis(),
                                    lastSynced = System.currentTimeMillis()
                                )
                            }
                            else null
                        } catch (e: Exception) { null }
                    }
                    if (entities.isNotEmpty()) taskDao.insertTasks(entities)
                }
            }
    }

    private fun attachCalendarObserver(uid: String, email: String, role: String) {
        calendarListener?.remove()
        var isInitialLoad = true

        calendarListener = firestore.collection("events")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener

                val capturedIsInitial = isInitialLoad
                isInitialLoad = false

                scope.launch {
                    snapshot.documentChanges.forEach { change ->
                        if (change.type == DocumentChange.Type.REMOVED) {
                            calendarEventDao.permanentDelete(change.document.id)
                        } else if (!capturedIsInitial && change.type == DocumentChange.Type.ADDED) {
                            val doc = change.document
                            val eventId = doc.id
                            val createdBy = doc.getString("createdBy") ?: ""
                            val attendees = doc.get("attendees") as? List<*> ?: emptyList<String>()
                            val title = doc.getString("title") ?: "Calendar Event"
                            val location = doc.getString("location") ?: "Virtual / Office"
                            val startTime = doc.getLong("startTime") ?: System.currentTimeMillis()
                            val notifKey = "new_event_added:$eventId"

                            val isAttendee = attendees.any { att ->
                                val str = att.toString()
                                str.equals(uid, ignoreCase = true) || (email.isNotBlank() && str.equals(email, ignoreCase = true))
                            }
                            if (isAttendee && createdBy != uid && createdBy.isNotBlank() &&
                                shownNotificationIds.add(notifKey)
                            ) {
                                val sdf = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
                                val timeStr = sdf.format(Date(startTime))
                                NotificationHelper.sendNotification(
                                    context,
                                    "📅 New Event Added: $title",
                                    "Time: $timeStr | Location: $location",
                                    notificationId = notifKey.hashCode(),
                                    targetScreen = "event_detail",
                                    targetId = eventId
                                )
                            }
                        } else if (!capturedIsInitial && change.type == DocumentChange.Type.MODIFIED) {
                            val doc = change.document
                            val eventId = doc.id
                            val createdBy = doc.getString("createdBy") ?: ""
                            val attendees = doc.get("attendees") as? List<*> ?: emptyList<String>()
                            val title = doc.getString("title") ?: "Calendar Event"
                            val startTime = doc.getLong("startTime") ?: System.currentTimeMillis()
                            val endTime = doc.getLong("endTime") ?: System.currentTimeMillis()
                            val modKey = "event_updated:${eventId}_${doc.getLong("updatedAt") ?: System.currentTimeMillis()}"

                            val isAttendee = attendees.any { att ->
                                val str = att.toString()
                                str.equals(uid, ignoreCase = true) || (email.isNotBlank() && str.equals(email, ignoreCase = true))
                            }
                            if ((isAttendee || createdBy == uid) && shownNotificationIds.add(modKey)) {
                                val sdf = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
                                val startStr = sdf.format(Date(startTime))
                                val endStr = sdf.format(Date(endTime))
                                NotificationHelper.sendNotification(
                                    context,
                                    "✏️ Event Updated: $title",
                                    "Starts: $startStr | Ends: $endStr",
                                    notificationId = modKey.hashCode(),
                                    targetScreen = "event_detail",
                                    targetId = eventId
                                )
                            }
                        }
                    }

                    val entities = snapshot.documents.mapNotNull { doc ->
                        try {
                            if (doc.getBoolean("isDeleted") == true) {
                                calendarEventDao.permanentDelete(doc.id)
                                return@mapNotNull null
                            }
                            val createdBy = doc.getString("createdBy") ?: ""
                            val attendeesStr = doc.get("attendees") as? List<*> ?: emptyList<String>()

                            val myEmails = setOfNotNull(email.trim().lowercase().ifBlank { null })
                            val myUids = setOfNotNull(uid.trim().lowercase().ifBlank { null })

                            val cleanBy = createdBy.trim().lowercase()
                            val isCreator = cleanBy.isNotBlank() && (myUids.contains(cleanBy) || myEmails.contains(cleanBy))
                            val isAttendee = attendeesStr.any { att ->
                                val clean = att?.toString()?.trim()?.lowercase() ?: ""
                                clean.isNotBlank() && (myUids.contains(clean) || myEmails.contains(clean))
                            }

                            val isAccessible = isCreator || isAttendee

                            if (isAccessible) {
                                CalendarEventEntity(
                                    id = doc.id,
                                    title = doc.getString("title") ?: "",
                                    description = doc.getString("description"),
                                    location = doc.getString("location"),
                                    startTime = doc.getLong("startTime") ?: return@mapNotNull null,
                                    endTime = doc.getLong("endTime") ?: return@mapNotNull null,
                                    isAllDay = doc.getBoolean("isAllDay") ?: false,
                                    category = doc.getString("category") ?: "GENERAL",
                                    reminderMinutes = (doc.getLong("reminderMinutes") ?: 30).toInt(),
                                    createdBy = createdBy,
                                    attendees = com.google.gson.Gson().toJson(attendeesStr),
                                    pastDueNote = doc.getString("pastDueNote"),
                                    isReminded = doc.getBoolean("isReminded") ?: false,
                                    isDeleted = false,
                                    createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis(),
                                    updatedAt = doc.getLong("updatedAt") ?: System.currentTimeMillis(),
                                    lastSynced = System.currentTimeMillis()
                                )
                            } else null
                        } catch (e: Exception) { null }
                    }
                    if (entities.isNotEmpty()) calendarEventDao.insertEvents(entities)
                }
            }
    }

    private fun attachDocumentObserver(uid: String, email: String) {
        synchronized(documentListeners) {
            documentListeners.forEach { it.remove() }
            documentListeners.clear()
        }
        var isInitialLoad = true

        val onSnapshot: (com.google.firebase.firestore.QuerySnapshot?, com.google.firebase.firestore.FirebaseFirestoreException?) -> Unit = { snapshot, error ->
            if (error == null && snapshot != null) {
                val capturedIsInitial = isInitialLoad
                isInitialLoad = false

                scope.launch {
                    val activeRemoteIds = snapshot.documents
                        .filter { it.getBoolean("isDeleted") != true }
                        .map { it.id }.toSet()

                    val localDocs = documentDao.getAllDocumentsList()
                    for (local in localDocs) {
                        if (!activeRemoteIds.contains(local.id)) {
                            documentDao.permanentDelete(local.id)
                        }
                    }

                    snapshot.documentChanges.forEach { change ->
                        val isServerDeleted = change.document.getBoolean("isDeleted") == true
                        if (isServerDeleted || change.type == DocumentChange.Type.REMOVED) {
                            val docId = change.document.id
                            val existing = documentDao.getDocumentById(docId)
                            documentDao.permanentDelete(docId)
                            if (existing != null) {
                                val remoteUrl = existing.remoteUrl ?: change.document.getString("remoteUrl")
                                val fileName = existing.name ?: change.document.getString("name")
                                val driveFileId = change.document.getString("driveFileId")
                                val knownFileId = prefs.getUserDriveFileId(docId) ?: driveFileId
                                try {
                                    driveRepo.deleteFileFromDrive(remoteUrl, fileName, knownFileId)
                                    val currentEmail = email.ifBlank { prefs.userEmail.firstOrNull() ?: com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.email ?: "" }.trim().lowercase()
                                    prefs.removeDocBackedUpToDrive(docId, currentEmail)
                                } catch (e: Exception) {
                                    e.printStackTrace()
                                }
                            }
                            return@forEach
                        } else if (!capturedIsInitial && change.type == DocumentChange.Type.ADDED) {
                            val doc = change.document
                            val docId = doc.id
                            val uploadedBy = doc.getString("uploadedBy") ?: ""
                            val allowed = parseAllowedUserIds(doc.get("allowedUserIds"), doc.data)
                            val name = doc.getString("name") ?: "Document"
                            val category = doc.getString("category") ?: "GENERAL"
                            val notifKey = "doc:$docId"

                            val currentUid = uid.ifBlank { prefs.userId.firstOrNull() ?: com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid ?: "" }.trim()
                            val currentEmail = email.ifBlank { prefs.userEmail.firstOrNull() ?: com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.email ?: "" }.trim().lowercase()

                            val isTargetRecipient = allowed.isNotEmpty() && allowed.any { rawTarget ->
                                val cleanTargets = rawTarget.replace("[", "").replace("]", "").replace("\"", "").replace("'", "")
                                    .split(",", ";", " ")
                                    .map { it.trim().trim('<', '>', '"', '\'').lowercase() }
                                    .filter { it.isNotBlank() }
                                cleanTargets.any { cleanTarget ->
                                    (currentUid.isNotBlank() && cleanTarget == currentUid.lowercase()) ||
                                    (currentEmail.isNotBlank() && (cleanTarget == currentEmail || (cleanTarget.contains("@") && cleanTarget.contains(currentEmail)))) ||
                                    (!cleanTarget.contains("@") && currentEmail.isNotBlank() && cleanTarget == currentEmail.substringBefore("@"))
                                }
                            }
                            if (isTargetRecipient && uploadedBy != currentUid && uploadedBy.isNotBlank() && (currentEmail.isBlank() || !uploadedBy.equals(currentEmail, ignoreCase = true))) {
                                if (shownNotificationIds.add(notifKey)) {
                                    NotificationHelper.sendNotification(
                                        context,
                                        "New Document Shared: $name",
                                        "Category: $category",
                                        notificationId = notifKey.hashCode(),
                                        targetScreen = "document_detail",
                                        targetId = docId
                                    )
                                }
                            }
                        }
                    }

                    val entities = snapshot.documents.mapNotNull { doc ->
                        try {
                            if (doc.getBoolean("isDeleted") == true) {
                                val existing = documentDao.getDocumentById(doc.id)
                                if (existing != null) {
                                    val remoteUrl = existing.remoteUrl ?: doc.getString("remoteUrl")
                                    val fileName = existing.name ?: doc.getString("name")
                                    val driveFileId = doc.getString("driveFileId")
                                    val knownFileId = prefs.getUserDriveFileId(doc.id) ?: driveFileId
                                    documentDao.permanentDelete(doc.id)
                                    try {
                                        driveRepo.deleteFileFromDrive(remoteUrl, fileName, knownFileId)
                                        val currentEmail = email.ifBlank { prefs.userEmail.firstOrNull() ?: com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.email ?: "" }.trim().lowercase()
                                        prefs.removeDocBackedUpToDrive(doc.id, currentEmail)
                                    } catch (e: Exception) {
                                        e.printStackTrace()
                                    }
                                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                                        try {
                                            firestore.collection("documents").document(doc.id).delete().await()
                                        } catch (_: Exception) {}
                                    }
                                }
                                return@mapNotNull null
                            }
                            val uploadedBy = doc.getString("uploadedBy") ?: ""
                            val allowed = parseAllowedUserIds(doc.get("allowedUserIds"), doc.data)
                            val roles = (doc.get("allowedRoles") as? List<*>)?.mapNotNull { it?.toString() }?.ifEmpty { null }
                                ?: if (allowed.isEmpty()) listOf("ADMIN") else listOf("ADMIN", "USER")
                            val existing = documentDao.getDocumentById(doc.id)
                            DocumentEntity(
                                id = doc.id,
                                name = doc.getString("name") ?: "",
                                description = doc.getString("description"),
                                fileType = doc.getString("fileType") ?: "OTHER",
                                fileSize = doc.getLong("fileSize") ?: 0L,
                                localPath = existing?.localPath ?: doc.getString("localPath"),
                                remoteUrl = doc.getString("remoteUrl") ?: existing?.remoteUrl,
                                category = doc.getString("category") ?: "GENERAL",
                                uploadedBy = uploadedBy,
                                allowedRoles = com.google.gson.Gson().toJson(roles),
                                allowedUserIds = com.google.gson.Gson().toJson(allowed),
                                isDeleted = false,
                                createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis(),
                                updatedAt = doc.getLong("updatedAt") ?: System.currentTimeMillis(),
                                lastSynced = System.currentTimeMillis()
                            )
                        } catch (e: Exception) { null }
                    }
                    if (entities.isNotEmpty()) documentDao.insertDocuments(entities)
                }
            }
        }

        // 1. Broad observer
        try {
            val l = firestore.collection("documents").addSnapshotListener(onSnapshot)
            synchronized(documentListeners) { documentListeners.add(l) }
        } catch (_: Exception) {}

        val cleanEmail = email.trim().lowercase()
        val cleanUid = uid.trim()

        // 2. Targeted observers matching security rules
        if (cleanEmail.isNotBlank()) {
            try {
                val l = firestore.collection("documents").whereEqualTo("targetEmail", cleanEmail).addSnapshotListener(onSnapshot)
                synchronized(documentListeners) { documentListeners.add(l) }
            } catch (_: Exception) {}

            try {
                val l = firestore.collection("documents").whereEqualTo("targetUserEmail", cleanEmail).addSnapshotListener(onSnapshot)
                synchronized(documentListeners) { documentListeners.add(l) }
            } catch (_: Exception) {}

            try {
                val l = firestore.collection("documents").whereArrayContains("allowedUserIds", cleanEmail).addSnapshotListener(onSnapshot)
                synchronized(documentListeners) { documentListeners.add(l) }
            } catch (_: Exception) {}
        }

        if (cleanUid.isNotBlank()) {
            try {
                val l = firestore.collection("documents").whereArrayContains("allowedUserIds", cleanUid).addSnapshotListener(onSnapshot)
                synchronized(documentListeners) { documentListeners.add(l) }
            } catch (_: Exception) {}
        }
    }

    private var fieldLabelsListener: ListenerRegistration? = null

    private fun attachSharedFieldLabelsObserver(uid: String, email: String) {
        fieldLabelsListener?.remove()
        fieldLabelsListener = firestore.collection("system_settings").document("field_labels")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null || !snapshot.exists()) return@addSnapshotListener
                val json = snapshot.getString("labelsJson") ?: "{}"
                val targetEmail = snapshot.getString("sharedEmail") ?: ""
                val updatedBy = snapshot.getString("updatedBy") ?: ""

                val isMatch = targetEmail.isNotBlank() && (
                    (email.isNotBlank() && targetEmail.contains(email, ignoreCase = true)) ||
                    (uid.isNotBlank() && targetEmail.contains(uid, ignoreCase = true)) ||
                    (uid.isNotBlank() && updatedBy.contains(uid, ignoreCase = true))
                )

                if (isMatch) {
                    scope.launch {
                        prefs.saveFieldLabels(json)
                        if (updatedBy != uid && targetEmail.isNotBlank()) {
                            prefs.saveFieldLabelsSharedEmail(targetEmail)
                        }
                    }
                }
            }
    }

    private fun attachAuditLogObserver() {
        auditLogListener?.remove()
        auditLogListener = firestore.collection("audit_logs")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                scope.launch {
                    val entities = snapshot.documents.mapNotNull { doc ->
                        try {
                            AuditLogEntity(
                                id = doc.id,
                                userId = doc.getString("userId") ?: "",
                                action = doc.getString("action") ?: "",
                                entityType = doc.getString("entityType") ?: "",
                                entityId = doc.getString("entityId") ?: "",
                                details = doc.getString("details"),
                                timestamp = doc.getLong("timestamp") ?: System.currentTimeMillis()
                            )
                        } catch (e: Exception) { null }
                    }
                    if (entities.isNotEmpty()) auditLogDao.insertLogs(entities)
                }
            }
    }

    private var overdueCheckJob: Job? = null

    private fun startPeriodicOverdueCheck(uid: String, email: String) {
        overdueCheckJob?.cancel()
        overdueCheckJob = scope.launch {
            while (isActive) {
                try {
                    val now = System.currentTimeMillis()
                    val sdf = SimpleDateFormat("MMM d, yyyy h:mm a", Locale.getDefault())
                    val localTasks = taskDao.getAllTasksList()

                    for (task in localTasks) {
                        val targetTokens = (task.assignedTo ?: "").split(",", ";", " ")
                            .map { it.trim().lowercase() }
                            .filter { it.isNotBlank() }

                        val isMyTask = task.assignedBy.trim().equals(uid, ignoreCase = true) ||
                                       (email.isNotBlank() && task.assignedBy.trim().equals(email, ignoreCase = true)) ||
                                       targetTokens.any { t -> t == uid.trim().lowercase() || (email.isNotBlank() && t == email.trim().lowercase()) }
                        
                        val dueDate = task.dueDate
                        val isOverdue = isMyTask && dueDate != null && dueDate < now &&
                                        task.status != "DONE" && task.status != "CANCELLED"
                        
                        val overdueNotifKey = "overdue:${task.id}"

                        if (isOverdue && !task.isReminded && shownNotificationIds.add(overdueNotifKey)) {
                            val formattedDue = sdf.format(Date(dueDate))
                            NotificationHelper.sendNotification(
                                context,
                                "⚠️ Overdue Task Alert: ${task.title}",
                                "This task was due on $formattedDue. Please review or update status.",
                                notificationId = overdueNotifKey.hashCode()
                            )
                            val updatedTask = task.copy(isReminded = true)
                            taskDao.insertTask(updatedTask)
                            try {
                                firestore.collection("tasks").document(task.id).update("isReminded", true)
                            } catch (e: Exception) {
                                e.printStackTrace()
                            }
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                delay(30_000L) // Check every 30 seconds
            }
        }
    }

    private var eventCheckJob: Job? = null

    private fun startPeriodicEventCheck(uid: String, email: String) {
        eventCheckJob?.cancel()
        eventCheckJob = scope.launch {
            while (isActive) {
                try {
                    checkEventStartAndEnd(uid, email)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                delay(30_000L) // Check every 30 seconds
            }
        }
    }

    suspend fun checkEventStartAndEnd(uid: String, email: String) {
        val now = System.currentTimeMillis()
        val myEmails = setOfNotNull(email.trim().lowercase().ifBlank { null })
        val myUids = setOfNotNull(uid.trim().lowercase().ifBlank { null })

        val localEvents = calendarEventDao.getAllEventsList()

        for (event in localEvents) {
            if (event.isDeleted) continue

            val createdBy = event.createdBy.trim().lowercase()
            val attendeesStr = try {
                com.google.gson.Gson().fromJson<List<String>>(event.attendees, object : com.google.gson.reflect.TypeToken<List<String>>() {}.type) ?: emptyList()
            } catch (_: Exception) { emptyList<String>() }

            val isCreator = createdBy.isNotBlank() && (myUids.contains(createdBy) || myEmails.contains(createdBy))
            val isAttendee = attendeesStr.any { att ->
                val clean = att.trim().lowercase()
                clean.isNotBlank() && (myUids.contains(clean) || myEmails.contains(clean))
            }

            val isAccessible = isCreator || isAttendee
            if (!isAccessible) continue

            val title = event.title.ifBlank { "Calendar Event" }
            val categoryStr = event.category.ifBlank { "EVENT" }.uppercase()
            val locationStr = event.location?.trim() ?: ""

            // 1. Event Start Notification
            val startKey = "event_start:${event.id}_${event.startTime}"
            val startWindowMs = 24 * 60 * 60 * 1000L // 24-hour window
            val isStartWindow = now >= event.startTime && now <= (event.startTime + startWindowMs)
            if (isStartWindow && !prefs.isNotified(startKey) && shownNotificationIds.add(startKey)) {
                val locText = if (locationStr.isNotBlank()) " at $locationStr" else ""
                NotificationHelper.sendNotification(
                    context,
                    "🔔 Event Started: $title",
                    "$categoryStr • $title is starting now$locText.",
                    notificationId = startKey.hashCode(),
                    targetScreen = "event_detail",
                    targetId = event.id
                )
                prefs.markNotified(startKey)
            }

            // 2. Event End Notification
            val endKey = "event_end:${event.id}_${event.endTime}"
            val endWindowMs = 24 * 60 * 60 * 1000L // 24-hour window
            val isEndWindow = now >= event.endTime && now <= (event.endTime + endWindowMs)
            if (isEndWindow && !prefs.isNotified(endKey) && shownNotificationIds.add(endKey)) {
                NotificationHelper.sendNotification(
                    context,
                    "🏁 Event Ended: $title",
                    "$categoryStr • $title has ended.",
                    notificationId = endKey.hashCode(),
                    targetScreen = "event_detail",
                    targetId = event.id
                )
                prefs.markNotified(endKey)
            }
        }
    }

    fun stopObserving() {
        isObserving = false
        overdueCheckJob?.cancel()
        overdueCheckJob = null
        eventCheckJob?.cancel()
        eventCheckJob = null
        userListener?.remove()
        userListener = null
        auditLogListener?.remove()
        auditLogListener = null
        fieldLabelsListener?.remove()
        fieldLabelsListener = null
        channelListener?.remove()
        channelListener = null
        taskListener?.remove()
        taskListener = null
        calendarListener?.remove()
        calendarListener = null
        synchronized(documentListeners) {
            documentListeners.forEach { it.remove() }
            documentListeners.clear()
        }
        messageListeners.values.forEach { it.remove() }
        messageListeners.clear()
        // Do NOT clear shownNotificationIds here. Clearing it would cause all previously
        // seen items to be re-notified the next time listeners re-attach (e.g., on resume).
        // Call clearState() only on an explicit user sign-out.
    }

    /**
     * Call this on user sign-out to fully reset notification state.
     * Distinct from stopObserving() which intentionally preserves the dedup set.
     */
    fun clearState() {
        stopObserving()
        shownNotificationIds.clear()
    }
}

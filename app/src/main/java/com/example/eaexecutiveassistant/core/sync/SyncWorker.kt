package com.example.eaexecutiveassistant.core.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.*
import com.example.eaexecutiveassistant.core.data.local.dao.*
import com.example.eaexecutiveassistant.core.data.local.entity.*
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.example.eaexecutiveassistant.core.data.repository.GoogleDriveRepository
import com.example.eaexecutiveassistant.core.domain.model.parseAllowedUserIds
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Filter
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import com.example.eaexecutiveassistant.core.notifications.NotificationHelper
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParams: WorkerParameters,
    private val syncQueueDao: SyncQueueDao,
    private val firestore: FirebaseFirestore,
    private val taskDao: TaskDao,
    private val channelDao: ChannelDao,
    private val messageDao: MessageDao,
    private val documentDao: DocumentDao,
    private val calendarEventDao: CalendarEventDao,
    private val contactDao: ContactDao,
    private val auditLogDao: AuditLogDao,
    private val trackerDao: CustomTrackerDao,
    private val reportDao: SavedReportDao,
    private val prefs: EAPreferences,
    private val driveRepo: GoogleDriveRepository
) : CoroutineWorker(context, workerParams) {

    private val tableToCollection = mapOf(
        "tasks"              to "tasks",
        "calendar_events"    to "events",
        "contacts"           to "contacts",
        "expenses"           to "expenses",
        "documents"          to "documents",
        "travel_itineraries" to "travel",
        "channels"           to "channels",
        "messages"           to "messages",
        "users"              to "users",
        "audit_logs"         to "audit_logs",
        "custom_trackers"    to "custom_trackers",
        "tracker_entries"    to "tracker_entries",
        "saved_reports"      to "reports"
    )

    override suspend fun doWork(): Result {
        return try {
            // 1. PUSH LOCAL CHANGES
            syncQueueDao.removeFailedItems()
            val pending = syncQueueDao.getPendingSyncItems()
            for (item in pending) {
                try {
                    val collection = tableToCollection[item.tableName] ?: continue
                    val jsonObj = JSONObject(item.payload)
                    val entityId = item.entityId
                    val data = jsonObj.toMap()

                    when (item.operation) {
                        "INSERT", "UPDATE" -> {
                            firestore.collection(collection).document(entityId).set(data, SetOptions.merge()).await()
                        }
                        "DELETE" -> {
                            firestore.collection(collection).document(entityId).update("isDeleted", true).await()
                        }
                    }
                    syncQueueDao.dequeue(item.id)
                } catch (e: Exception) {
                    syncQueueDao.incrementRetry(item.id)
                }
            }

            // 2. PULL REMOTE CHANGES
            val uid = prefs.userId.first()
            val email = prefs.userEmail.first() ?: ""
            val role = prefs.userRole.first() ?: "USER"
            
            if (!uid.isNullOrBlank()) {
                pullTasks(uid, email, role)
                pullCalendarEvents(uid, email, role)
                pullContacts(uid)
                pullMessagingData(uid)
                pullNotifications(uid)
                pullDocuments(uid, email)
                pullCustomTrackers(uid)
                pullSavedReports(uid)
                pullAuditLogs(uid)
            }

            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    private suspend fun pullTasks(uid: String, email: String, role: String) {
        val matchingDocs = mutableListOf<com.google.firebase.firestore.DocumentSnapshot>()
        try {
            val snap = firestore.collection("tasks").get().await()
            matchingDocs.addAll(snap.documents)
        } catch (_: Exception) {
            val userTokens = setOfNotNull(uid.trim().lowercase().ifBlank { null }, email.trim().lowercase().ifBlank { null })
            for (token in userTokens) {
                try {
                    val q1 = firestore.collection("tasks").whereEqualTo("assignedTo", token).get().await()
                    matchingDocs.addAll(q1.documents)
                } catch (_: Exception) {}
                try {
                    val q2 = firestore.collection("tasks").whereEqualTo("assignedBy", token).get().await()
                    matchingDocs.addAll(q2.documents)
                } catch (_: Exception) {}
            }
        }

        val remoteDocs = matchingDocs.distinctBy { it.id }
        if (remoteDocs.isEmpty()) return

        val activeRemoteIds = remoteDocs
            .filter { doc -> doc.getBoolean("isDeleted") != true }
            .map { it.id }.toSet()

        // Delete local tasks that are no longer active or do not belong to the current user
        val localTasks = taskDao.getAllTasksList()
        val myEmails = setOfNotNull(email.trim().lowercase().ifBlank { null })
        val myUids = setOfNotNull(uid.trim().lowercase().ifBlank { null })

        for (local in localTasks) {
            val cleanBy = local.assignedBy.trim().lowercase()
            val targetTokens = (local.assignedTo ?: "").split(",", ";", " ")
                .map { it.trim().lowercase() }
                .filter { it.isNotBlank() }

            val isCreator = cleanBy.isNotBlank() && (myUids.contains(cleanBy) || myEmails.contains(cleanBy))
            val isTarget = targetTokens.any { t -> myUids.contains(t) || myEmails.contains(t) }
            val isMyTask = isCreator || isTarget || role.equals("ADMIN", ignoreCase = true)

            if (!activeRemoteIds.contains(local.id) || !isMyTask) {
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

        for (doc in remoteDocs) {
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
                    continue
                }

                val assignedTo = doc.getString("assignedTo") ?: ""
                val assignedBy = doc.getString("assignedBy") ?: ""

                val cleanBy = assignedBy.trim().lowercase()
                val targetTokens = assignedTo.split(",", ";", " ")
                    .map { it.trim().lowercase() }
                    .filter { it.isNotBlank() }

                val isCreator = cleanBy.isNotBlank() && (myUids.contains(cleanBy) || myEmails.contains(cleanBy))
                val isTarget = targetTokens.any { t -> myUids.contains(t) || myEmails.contains(t) }

                val isMyTask = isCreator || isTarget || role.equals("ADMIN", ignoreCase = true)

                if (isMyTask) {
                    val title = doc.getString("title") ?: ""
                    val dueDate = doc.getLong("dueDate")
                    val status = doc.getString("status") ?: "TODO"
                    val now = System.currentTimeMillis()
                    val isOverdue = dueDate != null && dueDate < now && status != "DONE" && status != "CANCELLED"
                    val isReminded = doc.getBoolean("isReminded") ?: false

                    if (isOverdue && !isReminded) {
                        val formattedDue = SimpleDateFormat("MMM d, yyyy h:mm a", Locale.getDefault()).format(Date(dueDate))
                        NotificationHelper.sendNotification(
                            applicationContext,
                            "⚠️ Overdue Task Alert: $title",
                            "This task was due on $formattedDue. Please review or update status.",
                            notificationId = ("overdue:" + doc.id).hashCode()
                        )
                        firestore.collection("tasks").document(doc.id).update("isReminded", true)
                    }

                    val entity = TaskEntity(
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
                        isReminded = isReminded || isOverdue,
                        proofImageUrl = doc.getString("proofImageUrl"),
                        proofNote = doc.getString("proofNote"),
                        createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis(),
                        updatedAt = doc.getLong("updatedAt") ?: System.currentTimeMillis(),
                        lastSynced = System.currentTimeMillis()
                    )
                    taskDao.insertTask(entity)
                }
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    private suspend fun pullCalendarEvents(uid: String, email: String, role: String) {
        val snap = firestore.collection("events").get().await()
        val activeRemoteIds = snap.documents
            .filter { doc -> doc.getBoolean("isDeleted") != true }
            .map { it.id }.toSet()

        // Delete local events that are no longer active or do not belong to the current user
        val localEvents = calendarEventDao.getAllEventsList()
        val myEmails = setOfNotNull(email.trim().lowercase().ifBlank { null })
        val myUids = setOfNotNull(uid.trim().lowercase().ifBlank { null })

        for (local in localEvents) {
            val cleanBy = local.createdBy.trim().lowercase()
            val isCreator = cleanBy.isNotBlank() && (myUids.contains(cleanBy) || myEmails.contains(cleanBy))

            val attendeesList = runCatching { 
                com.google.gson.Gson().fromJson(local.attendees, Array<String>::class.java).toList() 
            }.getOrDefault(emptyList<String>())

            val isAttendee = attendeesList.any { att ->
                att.split(",", ";", " ").any { tok ->
                    val clean = tok.trim().lowercase()
                    clean.isNotBlank() && (myUids.contains(clean) || myEmails.contains(clean))
                }
            }

            val isMyEvent = isCreator || isAttendee || role.equals("ADMIN", ignoreCase = true)

            if (!activeRemoteIds.contains(local.id) || !isMyEvent) {
                calendarEventDao.permanentDelete(local.id)
            }
        }

        for (doc in snap.documents) {
            try {
                if (doc.getBoolean("isDeleted") == true) {
                    calendarEventDao.permanentDelete(doc.id)
                    continue
                }

                val createdBy = doc.getString("createdBy") ?: ""
                val rawAttendees = doc.get("attendees")
                val attendeeTokens = mutableListOf<String>()
                if (rawAttendees is List<*>) {
                    rawAttendees.forEach { item ->
                        item?.toString()?.split(",", ";", " ")?.forEach { tok ->
                            val c = tok.trim().lowercase()
                            if (c.isNotBlank()) attendeeTokens.add(c)
                        }
                    }
                } else if (rawAttendees is String) {
                    rawAttendees.split(",", ";", " ").forEach { tok ->
                        val c = tok.trim().lowercase()
                        if (c.isNotBlank()) attendeeTokens.add(c)
                    }
                }

                val myEmails = setOfNotNull(email.trim().lowercase().ifBlank { null })
                val myUids = setOfNotNull(uid.trim().lowercase().ifBlank { null })

                val cleanBy = createdBy.trim().lowercase()
                val isCreator = cleanBy.isNotBlank() && (myUids.contains(cleanBy) || myEmails.contains(cleanBy))
                val isAttendee = attendeeTokens.any { t -> myUids.contains(t) || myEmails.contains(t) }

                val isAccessible = isCreator || isAttendee || role.equals("ADMIN", ignoreCase = true)

                if (isAccessible) {
                    val entity = CalendarEventEntity(
                        id = doc.id,
                        title = doc.getString("title") ?: "",
                        description = doc.getString("description"),
                        location = doc.getString("location"),
                        startTime = doc.getLong("startTime") ?: continue,
                        endTime = doc.getLong("endTime") ?: continue,
                        isAllDay = doc.getBoolean("isAllDay") ?: false,
                        category = doc.getString("category") ?: "GENERAL",
                        reminderMinutes = (doc.getLong("reminderMinutes") ?: 30).toInt(),
                        createdBy = createdBy,
                        attendees = com.google.gson.Gson().toJson(attendeeTokens),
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
            } catch (e: Exception) { e.printStackTrace() }
        }

        // Check Event Start and Event End Notifications during sync
        try {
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
                val startWindowMs = 24 * 60 * 60 * 1000L
                val isStartWindow = now >= event.startTime && now <= (event.startTime + startWindowMs)
                if (isStartWindow && !prefs.isNotified(startKey)) {
                    val locText = if (locationStr.isNotBlank()) " at $locationStr" else ""
                    NotificationHelper.sendNotification(
                        applicationContext,
                        "🔔 Event Started: $title",
                        "$categoryStr • $title is starting now$locText.",
                        notificationId = startKey.hashCode()
                    )
                    prefs.markNotified(startKey)
                }

                // 2. Event End Notification
                val endKey = "event_end:${event.id}_${event.endTime}"
                val endWindowMs = 24 * 60 * 60 * 1000L
                val isEndWindow = now >= event.endTime && now <= (event.endTime + endWindowMs)
                if (isEndWindow && !prefs.isNotified(endKey)) {
                    NotificationHelper.sendNotification(
                        applicationContext,
                        "🏁 Event Ended: $title",
                        "$categoryStr • $title has ended.",
                        notificationId = endKey.hashCode()
                    )
                    prefs.markNotified(endKey)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private suspend fun pullContacts(uid: String) {
        val snap = firestore.collection("contacts").get().await()
        for (doc in snap.documents) {
            try {
                if (doc.getBoolean("isDeleted") == true || doc.getString("createdBy") != uid) {
                    contactDao.permanentDelete(doc.id)
                    continue
                }

                val entity = ContactEntity(
                    id = doc.id,
                    firstName = doc.getString("firstName") ?: "",
                    lastName = doc.getString("lastName") ?: "",
                    email = doc.getString("email") ?: "",
                    phone = doc.getString("phone"),
                    company = doc.getString("company"),
                    role = doc.getString("role"),
                    category = doc.getString("category") ?: "GENERAL",
                    reminderDays = (doc.getLong("reminderDays") ?: 30).toInt(),
                    lastContactDate = doc.getLong("lastContactDate"),
                    createdBy = doc.getString("createdBy") ?: uid,
                    isDeleted = false,
                    createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis(),
                    updatedAt = doc.getLong("updatedAt") ?: System.currentTimeMillis(),
                    lastSynced = System.currentTimeMillis()
                )
                contactDao.insertContact(entity)
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    private suspend fun pullMessagingData(uid: String) {
        val lastSync = prefs.lastSync.first()
        val channelsSnap = firestore.collection("channels")
            .whereArrayContains("memberIds", uid)
            .whereEqualTo("isDeleted", false)
            .get().await()
        val channelEntities = channelsSnap.documents.mapNotNull { doc ->
            try {
                ChannelEntity(
                    id = doc.id,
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
        if (channelEntities.isNotEmpty()) {
            channelDao.insertChannels(channelEntities)
            for (channel in channelEntities) {
                pullMessages(channel.id, uid, lastSync)
            }
        }
    }

    private suspend fun pullMessages(channelId: String, currentUid: String, lastSync: Long) {
        val messagesSnap = firestore.collection("messages")
            .whereEqualTo("channelId", channelId)
            .whereEqualTo("isDeleted", false)
            .get().await()
        val messageEntities = messagesSnap.documents.mapNotNull { doc ->
            try {
                val createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis()
                val senderId = doc.getString("senderId") ?: ""
                val senderName = doc.getString("senderName") ?: "Executive Assistant"
                val content = doc.getString("content") ?: ""

                if (lastSync > 0L && createdAt > lastSync && senderId.isNotBlank() && senderId != currentUid && content.isNotBlank()) {
                    NotificationHelper.sendNotification(
                        applicationContext,
                        "New Message from $senderName",
                        content
                    )
                }

                MessageEntity(
                    id = doc.id,
                    channelId = channelId,
                    senderId = senderId,
                    senderName = senderName,
                    content = content,
                    createdAt = createdAt,
                    lastSynced = System.currentTimeMillis()
                )
            } catch (e: Exception) { null }
        }
        if (messageEntities.isNotEmpty()) messageDao.insertMessages(messageEntities)
    }

    private suspend fun pullNotifications(uid: String) {
        try {
            val lastSync = prefs.lastSync.first()
            val snap = firestore.collection("notifications")
                .whereEqualTo("recipientId", uid)
                .whereEqualTo("isRead", false)
                .get().await()

            for (doc in snap.documents) {
                try {
                    val title = doc.getString("title") ?: "EA Notification"
                    val body = doc.getString("body") ?: ""
                    val createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis()

                    if (createdAt > lastSync) {
                        com.example.eaexecutiveassistant.core.notifications.NotificationHelper.sendNotification(
                            applicationContext,
                            title,
                            body
                        )
                    }

                    firestore.collection("notifications").document(doc.id).update("isRead", true)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private suspend fun pullDocuments(uid: String, email: String) {
        val cleanEmail = email.trim().lowercase()
        val cleanUid = uid.trim()

        val allDocs = mutableListOf<com.google.firebase.firestore.DocumentSnapshot>()

        // 1. Broad query
        try {
            val docsSnap = firestore.collection("documents").get().await()
            allDocs.addAll(docsSnap.documents)
        } catch (_: Exception) {}

        // 2. Targeted queries that match granular Firestore security rules
        if (cleanEmail.isNotBlank()) {
            try {
                val s1 = firestore.collection("documents").whereEqualTo("targetEmail", cleanEmail).get().await()
                allDocs.addAll(s1.documents)
            } catch (_: Exception) {}
            try {
                val s2 = firestore.collection("documents").whereEqualTo("targetUserEmail", cleanEmail).get().await()
                allDocs.addAll(s2.documents)
            } catch (_: Exception) {}
            try {
                val s3 = firestore.collection("documents").whereArrayContains("allowedUserIds", cleanEmail).get().await()
                allDocs.addAll(s3.documents)
            } catch (_: Exception) {}
        }
        if (cleanUid.isNotBlank()) {
            try {
                val s4 = firestore.collection("documents").whereArrayContains("allowedUserIds", cleanUid).get().await()
                allDocs.addAll(s4.documents)
            } catch (_: Exception) {}
        }

        val distinctDocs = allDocs.distinctBy { it.id }
        val validRemoteIds = distinctDocs
            .filter { it.getBoolean("isDeleted") != true }
            .map { it.id }
            .toSet()

        // Ensure local documents are preserved; push unsynced docs to Firestore
        try {
            val localDocs = documentDao.getAllDocumentsList()
            for (local in localDocs) {
                if (local.isDeleted) {
                    documentDao.permanentDelete(local.id)
                    continue
                }
                if (!validRemoteIds.contains(local.id)) {
                    if (local.lastSynced > 0L) {
                        // Previously synced to Firestore, but no longer in Firestore -> It was deleted from Firestore!
                        documentDao.permanentDelete(local.id)
                        continue
                    }
                    // Locally created document not yet in Firestore -> push to Firestore!
                    try {
                        val roles = try { com.google.gson.Gson().fromJson<List<String>>(local.allowedRoles, object : com.google.gson.reflect.TypeToken<List<String>>() {}.type) } catch (_: Exception) { listOf("ADMIN", "USER") }
                        val allowed = try { com.google.gson.Gson().fromJson<List<String>>(local.allowedUserIds, object : com.google.gson.reflect.TypeToken<List<String>>() {}.type) } catch (_: Exception) { emptyList() }
                        val targetEmail = allowed.firstOrNull { it.contains("@") } ?: ""
                        val safeRemoteUrl = if (local.remoteUrl?.startsWith("data:") == true && local.remoteUrl.length > 800_000) null else local.remoteUrl
                        val data = hashMapOf(
                            "id" to local.id,
                            "name" to local.name,
                            "description" to local.description,
                            "fileType" to local.fileType,
                            "fileSize" to local.fileSize,
                            "remoteUrl" to safeRemoteUrl,
                            "category" to local.category,
                            "uploadedBy" to local.uploadedBy,
                            "allowedRoles" to (roles.ifEmpty { if (allowed.isEmpty()) listOf("ADMIN") else listOf("ADMIN", "USER") }),
                            "allowedUserIds" to allowed,
                            "targetUserEmail" to targetEmail,
                            "targetEmail" to targetEmail.lowercase(),
                            "isDeleted" to false,
                            "createdAt" to local.createdAt,
                            "updatedAt" to local.updatedAt
                        )
                        firestore.collection("documents").document(local.id).set(data).await()
                        documentDao.insertDocument(local.copy(lastSynced = System.currentTimeMillis()))
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            }
        } catch (_: Exception) {}

        for (doc in distinctDocs) {
            try {
                val docId = doc.id
                
                // 1. Check for global deletion
                if (doc.getBoolean("isDeleted") == true) {
                    val existing = documentDao.getDocumentById(docId)
                    if (existing != null) {
                        val remoteUrl = existing.remoteUrl ?: doc.getString("remoteUrl")
                        val fileName = existing.name ?: doc.getString("name")
                        val driveFileId = doc.getString("driveFileId")
                        val knownFileId = prefs.getUserDriveFileId(docId) ?: driveFileId
                        try {
                            driveRepo.deleteFileFromDrive(remoteUrl, fileName, knownFileId)
                            val currentEmail = prefs.userEmail.firstOrNull() ?: ""
                            prefs.removeDocBackedUpToDrive(docId, currentEmail)
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                        documentDao.permanentDelete(docId)
                    }
                    // Completely delete residual document from Firestore
                    try {
                        firestore.collection("documents").document(docId).delete().await()
                    } catch (_: Exception) {}
                    continue
                }

                val existing = documentDao.getDocumentById(docId)
                
                val uploadedBy = doc.getString("uploadedBy") ?: ""
                val allowed = parseAllowedUserIds(doc.get("allowedUserIds"), doc.data)
                val roles = (doc.get("allowedRoles") as? List<*>)?.mapNotNull { it?.toString() }?.ifEmpty { null }
                    ?: if (allowed.isEmpty()) listOf("ADMIN") else listOf("ADMIN", "USER")
                
                val entity = DocumentEntity(
                    id = docId,
                    name = doc.getString("name") ?: "",
                    description = doc.getString("description"),
                    fileType = doc.getString("fileType") ?: "OTHER",
                    fileSize = doc.getLong("fileSize") ?: 0L,
                    localPath = existing?.localPath ?: doc.getString("localPath"), // PRESERVE LOCAL PATH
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
                documentDao.insertDocument(entity)
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    private suspend fun pullAuditLogs(uid: String) {
        val snap = firestore.collection("audit_logs")
            .whereEqualTo("userId", uid)
            .limit(200)
            .get().await()
        for (doc in snap.documents) {
            try {
                val entity = AuditLogEntity(
                    id = doc.id,
                    userId = doc.getString("userId") ?: uid,
                    action = doc.getString("action") ?: "",
                    entityType = doc.getString("entityType") ?: "",
                    entityId = doc.getString("entityId") ?: "",
                    details = doc.getString("details"),
                    timestamp = doc.getLong("timestamp") ?: System.currentTimeMillis()
                )
                auditLogDao.insertLog(entity)
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    private suspend fun pullSavedReports(uid: String) {
        val snap = firestore.collection("reports")
            .whereEqualTo("userId", uid)
            .whereEqualTo("isDeleted", false)
            .get().await()
        for (doc in snap.documents) {
            try {
                val report = SavedReportEntity(
                    id = doc.id,
                    reportDate = doc.getLong("reportDate") ?: 0L,
                    title = doc.getString("title") ?: "Report",
                    content = doc.getString("content") ?: "",
                    userId = uid,
                    generatedAt = doc.getLong("generatedAt") ?: System.currentTimeMillis(),
                    isDeleted = false,
                    lastSynced = System.currentTimeMillis(),
                    isVerifiedByEA = doc.getBoolean("isVerifiedByEA") ?: false,
                    verifiedTimestamp = doc.getLong("verifiedTimestamp")
                )
                reportDao.insertReport(report)
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    private suspend fun pullCustomTrackers(uid: String) {
        val trackersSnap = firestore.collection("custom_trackers")
            .whereEqualTo("createdBy", uid)
            .get().await()
        for (doc in trackersSnap.documents) {
            try {
                val tracker = CustomTrackerEntity(
                    id = doc.id,
                    name = doc.getString("name") ?: "",
                    fields = doc.getString("fields") ?: "[]",
                    createdBy = uid,
                    createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis(),
                    updatedAt = doc.getLong("updatedAt") ?: System.currentTimeMillis()
                )
                trackerDao.insertTracker(tracker)
                pullTrackerEntries(doc.id)
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    private suspend fun pullTrackerEntries(trackerId: String) {
        val entriesSnap = firestore.collection("tracker_entries")
            .whereEqualTo("trackerId", trackerId)
            .get().await()
        for (doc in entriesSnap.documents) {
            try {
                val entry = TrackerEntryEntity(
                    id = doc.id,
                    trackerId = trackerId,
                    values = doc.getString("values") ?: "{}",
                    loggedBy = doc.getString("loggedBy") ?: "",
                    loggedAt = doc.getLong("loggedAt") ?: System.currentTimeMillis()
                )
                trackerDao.insertEntry(entry)
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    companion object {
        const val WORK_NAME_PERIODIC = "ea_sync_periodic"
        const val WORK_NAME_IMMEDIATE = "ea_sync_immediate"

        fun periodicRequest(): PeriodicWorkRequest =
            PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .build()

        fun oneTimeRequest(): OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
    }
}

private fun JSONObject.toMap(): Map<String, Any> {
    val map = mutableMapOf<String, Any>()
    keys().forEach { key ->
        map[key] = when (val value = this[key]) {
            is JSONObject -> value.toMap()
            else -> value
        }
    }
    return map
}

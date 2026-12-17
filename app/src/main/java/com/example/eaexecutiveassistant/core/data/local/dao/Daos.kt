package com.example.eaexecutiveassistant.core.data.local.dao

import androidx.room.*
import com.example.eaexecutiveassistant.core.data.local.entity.*
import kotlinx.coroutines.flow.Flow

// ─────────────────────────────────────────────
// MODULE 1: User Mgt & Security — USER DAO
// ─────────────────────────────────────────────
@Dao
interface UserDao {
    @Query("SELECT * FROM users ORDER BY displayName ASC")
    fun getAllUsers(): Flow<List<UserEntity>>

    @Query("SELECT * FROM users ORDER BY displayName ASC")
    fun getAllUsersForManagement(): Flow<List<UserEntity>>

    @Query("SELECT * FROM users")
    suspend fun getAllUsersList(): List<UserEntity>

    @Query("SELECT * FROM users WHERE id = :id")
    suspend fun getUserById(id: String): UserEntity?

    @Query("SELECT * FROM users WHERE email = :email")
    suspend fun getUserByEmail(email: String): UserEntity?

    @Query("SELECT * FROM users WHERE role = :role AND isActive = 1")
    fun getUsersByRole(role: String): Flow<List<UserEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUser(user: UserEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUsers(users: List<UserEntity>)

    @Update
    suspend fun updateUser(user: UserEntity)

    @Query("UPDATE users SET isActive = :isActive, updatedAt = :time WHERE id = :id")
    suspend fun setUserActiveStatus(id: String, isActive: Boolean, time: Long = System.currentTimeMillis())

    @Query("UPDATE users SET isActive = 0, updatedAt = :time WHERE id = :id")
    suspend fun deactivateUser(id: String, time: Long = System.currentTimeMillis())

    @Query("DELETE FROM users WHERE id = :id")
    suspend fun deleteUserById(id: String)

    @Query("DELETE FROM users WHERE LOWER(email) = LOWER(:email)")
    suspend fun deleteUserByEmail(email: String)

    @Query("SELECT COUNT(*) FROM users WHERE isActive = 1")
    suspend fun getActiveUserCount(): Int
}

// ─────────────────────────────────────────────
// MODULE 4: Calendar — CALENDAR DAO
// ─────────────────────────────────────────────
@Dao
interface CalendarEventDao {
    @Query("SELECT * FROM calendar_events WHERE isDeleted = 0 ORDER BY startTime ASC")
    fun getAllEvents(): Flow<List<CalendarEventEntity>>

    @Query("SELECT * FROM calendar_events WHERE isDeleted = 0")
    suspend fun getAllEventsList(): List<CalendarEventEntity>

    @Query("SELECT * FROM calendar_events WHERE isDeleted = 0 AND ((startTime >= :from AND startTime <= :to) OR (isAllDay = 1 AND endTime >= :from AND startTime <= :to)) ORDER BY startTime ASC")
    fun getEventsBetween(from: Long, to: Long): Flow<List<CalendarEventEntity>>

    @Query("SELECT * FROM calendar_events WHERE id = :id AND isDeleted = 0")
    suspend fun getEventById(id: String): CalendarEventEntity?

    @Query("SELECT * FROM calendar_events WHERE isDeleted = 0 AND createdBy = :userId ORDER BY startTime ASC")
    fun getEventsByUser(userId: String): Flow<List<CalendarEventEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvent(event: CalendarEventEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvents(events: List<CalendarEventEntity>)

    @Update
    suspend fun updateEvent(event: CalendarEventEntity)

    @Query("UPDATE calendar_events SET isDeleted = 1, updatedAt = :time WHERE id = :id")
    suspend fun deleteEvent(id: String, time: Long = System.currentTimeMillis())

    @Query("DELETE FROM calendar_events WHERE id = :id")
    suspend fun permanentDelete(id: String)

    @Query("SELECT COUNT(*) FROM calendar_events WHERE isDeleted = 0 AND startTime >= :todayStart AND startTime <= :todayEnd")
    suspend fun getEventCountToday(todayStart: Long, todayEnd: Long): Int

    @Query("SELECT COUNT(*) FROM calendar_events WHERE isDeleted = 0")
    suspend fun getCount(): Int

    @Query("DELETE FROM calendar_events WHERE isDeleted = 1")
    suspend fun purgeDeleted(): Int
}

// ─────────────────────────────────────────────
// MODULE 5: Communication & CRM — CONTACT DAO
// ─────────────────────────────────────────────
@Dao
interface ContactDao {
    @Query("SELECT * FROM contacts WHERE isDeleted = 0 AND createdBy = :userId ORDER BY lastName, firstName ASC")
    fun getAllContacts(userId: String): Flow<List<ContactEntity>>

    @Query("SELECT * FROM contacts WHERE isDeleted = 0 AND createdBy = :userId AND (firstName LIKE :q OR lastName LIKE :q OR company LIKE :q OR email LIKE :q) ORDER BY lastName ASC")
    fun searchContacts(userId: String, q: String): Flow<List<ContactEntity>>

    @Query("SELECT * FROM contacts WHERE id = :id AND isDeleted = 0")
    suspend fun getContactById(id: String): ContactEntity?

    @Query("SELECT * FROM contacts WHERE isDeleted = 0 AND createdBy = :userId AND lastContactDate IS NOT NULL AND ((:now - lastContactDate) / 86400000) >= reminderDays")
    fun getContactsDueForFollowUp(userId: String, now: Long = System.currentTimeMillis()): Flow<List<ContactEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertContact(contact: ContactEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertContacts(contacts: List<ContactEntity>)

    @Update
    suspend fun updateContact(contact: ContactEntity)

    @Query("UPDATE contacts SET isDeleted = 1, updatedAt = :time WHERE id = :id")
    suspend fun deleteContact(id: String, time: Long = System.currentTimeMillis())

    @Query("DELETE FROM contacts WHERE id = :id")
    suspend fun permanentDelete(id: String)

    @Query("SELECT COUNT(*) FROM contacts WHERE isDeleted = 0")
    suspend fun getCount(): Int

    @Query("DELETE FROM contacts WHERE isDeleted = 1")
    suspend fun purgeDeleted(): Int
}

// ─────────────────────────────────────────────
// MODULE 5: CRM — INTERACTION LOG DAO
// ─────────────────────────────────────────────
@Dao
interface InteractionLogDao {
    @Query("SELECT * FROM interaction_logs WHERE isDeleted = 0 AND contactId = :contactId ORDER BY date DESC")
    fun getLogsForContact(contactId: String): Flow<List<InteractionLogEntity>>

    @Query("SELECT * FROM interaction_logs WHERE isDeleted = 0 ORDER BY date DESC LIMIT :limit")
    fun getRecentInteractions(limit: Int = 20): Flow<List<InteractionLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(log: InteractionLogEntity)

    @Update
    suspend fun updateLog(log: InteractionLogEntity)

    @Query("UPDATE interaction_logs SET isDeleted = 1, updatedAt = :time WHERE id = :id")
    suspend fun deleteLog(id: String, time: Long = System.currentTimeMillis())

    @Query("DELETE FROM interaction_logs WHERE id = :id")
    suspend fun permanentDelete(id: String)
}

// ─────────────────────────────────────────────
// MODULE 7: Task & Project Coordination — TASK DAO
// ─────────────────────────────────────────────
@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks WHERE isDeleted = 0 ORDER BY createdAt DESC")
    fun getAllTasks(): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE isDeleted = 0 AND assignedTo = :userId ORDER BY createdAt DESC")
    fun getTasksForUser(userId: String): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE isDeleted = 0 AND status != 'DONE' AND status != 'CANCELLED' AND dueDate IS NOT NULL AND dueDate <= :deadline ORDER BY dueDate ASC")
    fun getOverdueTasks(deadline: Long = System.currentTimeMillis()): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE id = :id AND isDeleted = 0")
    suspend fun getTaskById(id: String): TaskEntity?

    @Query("SELECT * FROM tasks WHERE isDeleted = 0 AND parentTaskId = :parentId")
    fun getSubTasks(parentId: String): Flow<List<TaskEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTask(task: TaskEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTasks(tasks: List<TaskEntity>)

    @Update
    suspend fun updateTask(task: TaskEntity)

    @Query("UPDATE tasks SET isDeleted = 1, updatedAt = :time WHERE id = :id")
    suspend fun deleteTask(id: String, time: Long = System.currentTimeMillis())

    @Query("DELETE FROM tasks WHERE id = :id")
    suspend fun permanentDelete(id: String)

    @Query("SELECT COUNT(*) FROM tasks WHERE isDeleted = 0 AND status != 'DONE' AND status != 'CANCELLED' AND assignedTo = :userId")
    suspend fun getPendingTaskCount(userId: String): Int

    @Query("SELECT COUNT(*) FROM tasks WHERE isDeleted = 0")
    suspend fun getCount(): Int

    @Query("DELETE FROM tasks WHERE isDeleted = 1")
    suspend fun purgeDeleted(): Int

    @Query("SELECT * FROM tasks WHERE isDeleted = 0")
    suspend fun getAllTasksList(): List<TaskEntity>

    @Query("SELECT * FROM tasks WHERE isDeleted = 0 AND (assignedBy = :userId OR assignedBy = :email OR LOWER(assignedBy) = LOWER(:email) OR assignedTo = :userId OR assignedTo = :email OR LOWER(assignedTo) = LOWER(:email))")
    fun getTasksForReport(userId: String, email: String): Flow<List<TaskEntity>>

    @Query("DELETE FROM tasks WHERE assignedTo = :userId OR assignedTo = :email OR LOWER(assignedTo) = LOWER(:email) OR assignedBy = :userId OR assignedBy = :email OR LOWER(assignedBy) = LOWER(:email) OR assignedTo LIKE '%' || :userId || '%' OR (LENGTH(:email) > 0 AND LOWER(assignedTo) LIKE '%' || LOWER(:email) || '%')")
    suspend fun deleteTasksForUser(userId: String, email: String)
}

// ─────────────────────────────────────────────
// MODULE 6: Document & Information Control — DOCUMENT DAO
// ─────────────────────────────────────────────
@Dao
interface DocumentDao {
    @Query("SELECT * FROM documents WHERE isDeleted = 0 ORDER BY updatedAt DESC")
    fun getAllDocuments(): Flow<List<DocumentEntity>>

    @Query("SELECT * FROM documents WHERE isDeleted = 0 AND (name LIKE :q OR description LIKE :q OR category LIKE :q) ORDER BY updatedAt DESC")
    fun searchDocuments(q: String): Flow<List<DocumentEntity>>

    @Query("SELECT * FROM documents WHERE id = :id AND isDeleted = 0")
    suspend fun getDocumentById(id: String): DocumentEntity?

    @Query("SELECT * FROM documents WHERE isDeleted = 0 AND fileType = :type ORDER BY updatedAt DESC")
    fun getDocumentsByType(type: String): Flow<List<DocumentEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDocument(document: DocumentEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDocuments(documents: List<DocumentEntity>)

    @Update
    suspend fun updateDocument(document: DocumentEntity)

    @Query("UPDATE documents SET isDeleted = 1, updatedAt = :time WHERE id = :id")
    suspend fun deleteDocument(id: String, time: Long = System.currentTimeMillis())

    @Query("DELETE FROM documents WHERE id = :id")
    suspend fun permanentDelete(id: String)

    @Query("SELECT COUNT(*) FROM documents WHERE isDeleted = 0")
    suspend fun getCount(): Int

    @Query("DELETE FROM documents WHERE isDeleted = 1")
    suspend fun purgeDeleted(): Int

    @Query("SELECT * FROM documents WHERE isDeleted = 0")
    suspend fun getAllDocumentsList(): List<DocumentEntity>

    @Query("DELETE FROM documents WHERE uploadedBy = :userId OR uploadedBy = :email OR LOWER(uploadedBy) = LOWER(:email) OR uploadedBy LIKE '%' || :userId || '%' OR (LENGTH(:email) > 0 AND LOWER(uploadedBy) LIKE '%' || LOWER(:email) || '%')")
    suspend fun deleteDocumentsForUser(userId: String, email: String)
}

// ─────────────────────────────────────────────
// MODULE 5: Communication — MESSAGING DAOs
// ─────────────────────────────────────────────
@Dao
interface ChannelDao {
    // memberIds is stored as a JSON array: ["uid1","uid2",...]
    // We wrap the search term in quotes to prevent false-positive substring matches where
    // one UID happens to be a substring of another UID stored in the JSON array.
    @Query("SELECT * FROM channels WHERE isDeleted = 0 AND (memberIds LIKE '%\"' || :userId || '\"%' OR memberIds LIKE '%[' || :userId || ']%' OR memberIds LIKE '%[' || :userId || ',%' OR memberIds LIKE '%,' || :userId || ']%') ORDER BY lastMessageAt DESC")
    fun getChannelsForUser(userId: String): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM channels WHERE isDeleted = 0 ORDER BY lastMessageAt DESC")
    fun getAllChannels(): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM channels WHERE id = :id AND isDeleted = 0")
    suspend fun getChannelById(id: String): ChannelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChannel(channel: ChannelEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChannels(channels: List<ChannelEntity>)

    @Update
    suspend fun updateChannel(channel: ChannelEntity)

    @Query("UPDATE channels SET isDeleted = 1, updatedAt = :time WHERE id = :id")
    suspend fun deleteChannel(id: String, time: Long = System.currentTimeMillis())

    @Query("DELETE FROM channels WHERE id = :id")
    suspend fun permanentDelete(id: String)

    @Query("UPDATE channels SET name = :newName WHERE type = 'DIRECT' AND (memberIds LIKE '%\"' || :userId || '\"%' OR memberIds LIKE '%[' || :userId || '%')")
    suspend fun updateDirectChannelNameForUser(userId: String, newName: String)
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE isDeleted = 0 AND channelId = :channelId ORDER BY createdAt ASC")
    fun getMessagesForChannel(channelId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE id = :id")
    suspend fun getMessageById(id: String): MessageEntity?

    @Query("SELECT id FROM messages WHERE isDeleted = 0")
    suspend fun getAllMessageIds(): List<String>

    @Query("SELECT COUNT(*) FROM messages WHERE isDeleted = 0 AND isRead = 0 AND senderId != :currentUserId")
    fun getUnreadMessageCount(currentUserId: String): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessages(messages: List<MessageEntity>)

    @Update
    suspend fun updateMessage(message: MessageEntity)

    @Query("UPDATE messages SET isRead = 1 WHERE channelId = :channelId AND senderId != :currentUserId AND isRead = 0")
    suspend fun markChannelAsRead(channelId: String, currentUserId: String = "")

    @Query("UPDATE messages SET isDeleted = 1 WHERE id = :id")
    suspend fun softDeleteMessage(id: String)

    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun permanentDelete(id: String)

    @Query("DELETE FROM messages WHERE channelId = :channelId")
    suspend fun deleteMessagesForChannel(channelId: String)

    /** Bulk-update the senderName for all messages sent by a given user.
     *  Called whenever a user's displayName changes so old messages immediately
     *  reflect the new name without requiring a full Firestore re-sync. */
    @Query("UPDATE messages SET senderName = :newName WHERE senderId = :senderId")
    suspend fun updateSenderName(senderId: String, newName: String)
}

// ─────────────────────────────────────────────
// MODULE 3: Database — SYNC QUEUE DAO
// ─────────────────────────────────────────────
@Dao
interface SyncQueueDao {
    @Query("SELECT * FROM sync_queue ORDER BY createdAt ASC")
    suspend fun getPendingSyncItems(): List<SyncQueueEntity>

    @Insert
    suspend fun enqueue(item: SyncQueueEntity)

    @Query("DELETE FROM sync_queue WHERE id = :id")
    suspend fun dequeue(id: Long)

    @Query("UPDATE sync_queue SET retryCount = retryCount + 1 WHERE id = :id")
    suspend fun incrementRetry(id: Long)

    @Query("DELETE FROM sync_queue WHERE retryCount > 5")
    suspend fun removeFailedItems()
}

// ─────────────────────────────────────────────
// MODULE 3: Database — AUDIT LOG DAO
// ─────────────────────────────────────────────
@Dao
interface AuditLogDao {
    @Query("SELECT * FROM audit_logs ORDER BY timestamp DESC LIMIT :limit")
    fun getRecentLogs(limit: Int = 100): Flow<List<AuditLogEntity>>

    @Query("SELECT * FROM audit_logs WHERE entityType = :entityType ORDER BY timestamp DESC")
    fun getLogsForEntityType(entityType: String): Flow<List<AuditLogEntity>>

    @Query("SELECT * FROM audit_logs WHERE entityId = :entityId ORDER BY timestamp DESC")
    fun getLogsForEntity(entityId: String): Flow<List<AuditLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(log: AuditLogEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLogs(logs: List<AuditLogEntity>)

    @Query("SELECT * FROM audit_logs WHERE userId = :userId ORDER BY timestamp DESC LIMIT :limit")
    fun getRecentLogsForUser(userId: String, limit: Int = 100): Flow<List<AuditLogEntity>>
}

// ─────────────────────────────────────────────
// MODULE 7: SECURE VAULT DAO
// ─────────────────────────────────────────────
@Dao
interface VaultDao {
    @Query("SELECT * FROM vault_entries WHERE createdBy = :userId ORDER BY createdAt DESC")
    fun getVaultEntriesForUser(userId: String): Flow<List<VaultEntryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEntry(entry: VaultEntryEntity)

    @Query("DELETE FROM vault_entries WHERE id = :id")
    suspend fun deleteEntry(id: String)
}

// ─────────────────────────────────────────────
// CMS: Custom Tracker DAO
// ─────────────────────────────────────────────
@Dao
interface CustomTrackerDao {

    // ── Tracker definitions ───────────────────
    @Query("SELECT * FROM custom_trackers ORDER BY createdAt DESC")
    fun getAllTrackers(): Flow<List<CustomTrackerEntity>>

    @Query("SELECT * FROM custom_trackers WHERE id = :id")
    suspend fun getTrackerById(id: String): CustomTrackerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTracker(tracker: CustomTrackerEntity)

    @Update
    suspend fun updateTracker(tracker: CustomTrackerEntity)

    @Query("DELETE FROM custom_trackers WHERE id = :id")
    suspend fun deleteTracker(id: String)

    // ── Tracker entries ───────────────────────
    @Query("SELECT * FROM tracker_entries WHERE trackerId = :trackerId ORDER BY loggedAt DESC")
    fun getEntriesForTracker(trackerId: String): Flow<List<TrackerEntryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEntry(entry: TrackerEntryEntity)

    @Query("DELETE FROM tracker_entries WHERE id = :id")
    suspend fun deleteEntry(id: String)

    @Query("DELETE FROM tracker_entries WHERE trackerId = :trackerId")
    suspend fun deleteAllEntriesForTracker(trackerId: String)

    @Query("DELETE FROM tracker_entries WHERE id = :id")
    suspend fun permanentDelete(id: String)
}

// ─────────────────────────────────────────────
// REPORT MODULE: SAVED REPORTS DAO
// ─────────────────────────────────────────────
@Dao
interface SavedReportDao {
    @Query("SELECT * FROM saved_reports WHERE userId = :userId AND isDeleted = 0 ORDER BY reportDate DESC")
    fun getSavedReportsForUser(userId: String): Flow<List<SavedReportEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReport(report: SavedReportEntity)

    @Query("UPDATE saved_reports SET isDeleted = 1 WHERE id = :id")
    suspend fun deleteReport(id: String)

    @Query("DELETE FROM saved_reports WHERE id = :id")
    suspend fun permanentDelete(id: String)
}

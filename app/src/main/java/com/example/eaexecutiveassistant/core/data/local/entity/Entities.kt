package com.example.eaexecutiveassistant.core.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "users")
data class UserEntity(
    @PrimaryKey val id: String,
    val email: String,
    val displayName: String,
    val role: String, // ADMIN, USER
    val phone: String? = null,
    val avatarUrl: String? = null,
    val isActive: Boolean = true,
    val subscriptionPlan: String = "FREE",
    val billingCycle: String? = null,
    val subscriptionStatus: String = "ACTIVE",
    val lastTransactionId: String? = null,
    val subscriptionUpdatedAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val lastSynced: Long = 0L
)

@Entity(tableName = "calendar_events")
data class CalendarEventEntity(
    @PrimaryKey val id: String,
    val title: String,
    val description: String? = null,
    val location: String? = null,
    val startTime: Long,
    val endTime: Long,
    val isAllDay: Boolean = false,
    val category: String = "GENERAL", // MEETING, TRAVEL, DEADLINE, PERSONAL, GENERAL
    val color: Int = 0xFF2196F3.toInt(),
    val recurrenceRule: String? = null,
    val attendees: String = "[]", // JSON array
    val reminderMinutes: Int = 30,
    val createdBy: String,
    val pastDueNote: String? = null,
    val isReminded: Boolean = false,
    val isDeleted: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val lastSynced: Long = 0L
)

@Entity(tableName = "contacts")
data class ContactEntity(
    @PrimaryKey val id: String,
    val firstName: String,
    val lastName: String,
    val company: String? = null,
    val role: String? = null,
    val email: String? = null,
    val phone: String? = null,
    val privatePhone: String? = null, // encrypted
    val address: String? = null,
    val notes: String? = null,
    val tags: String = "[]", // JSON array
    val avatarUrl: String? = null,
    val lastContactDate: Long? = null,
    val reminderDays: Int = 30, // remind to contact after X days
    val category: String = "CONTACT", // CLIENT, STAKEHOLDER, VENDOR, PARTNER
    val createdBy: String,
    val isDeleted: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val lastSynced: Long = 0L
)

@Entity(tableName = "interaction_logs")
data class InteractionLogEntity(
    @PrimaryKey val id: String,
    val contactId: String,
    val date: Long,
    val type: String = "MEETING", // MEETING, CALL, EMAIL, OTHER
    val notes: String? = null,
    val followUpAction: String? = null,
    val followUpDate: Long? = null,
    val createdBy: String,
    val isDeleted: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val lastSynced: Long = 0L
)

@Entity(tableName = "tasks")
data class TaskEntity(
    @PrimaryKey val id: String,
    val title: String,
    val description: String? = null,
    val priority: String = "NORMAL", // URGENT, HIGH, NORMAL, LOW
    val status: String = "TODO", // TODO, IN_PROGRESS, DONE, CANCELLED
    val dueDate: Long? = null,
    val assignedTo: String? = null,
    val assignedBy: String,
    val parentTaskId: String? = null, // for sub-tasks
    val dependencyIds: String = "[]", // JSON array of task IDs
    val tags: String = "[]",
    val isPrivate: Boolean = false,
    val isDeleted: Boolean = false,
    val pastDueNote: String? = null,
    val isReminded: Boolean = false,
    val proofImageUrl: String? = null,
    val proofNote: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val lastSynced: Long = 0L
)

@Entity(tableName = "documents")
data class DocumentEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String? = null,
    val fileType: String, // PDF, DOCX, XLSX, IMAGE, VIDEO
    val fileSize: Long,
    val localPath: String? = null,
    val remoteUrl: String? = null,
    val thumbnailUrl: String? = null,
    val category: String = "GENERAL",
    val tags: String = "[]",
    val allowedRoles: String = "[\"ADMIN\"]", // JSON
    val allowedUserIds: String = "[]", // JSON
    val version: Int = 1,
    val uploadedBy: String,
    val isDeleted: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val lastSynced: Long = 0L
)

@Entity(tableName = "messages")
data class MessageEntity(
    @PrimaryKey val id: String,
    val channelId: String,
    val senderId: String,
    val senderName: String,
    val content: String,
    val attachmentUrl: String? = null,
    val attachmentType: String? = null,
    val isRead: Boolean = false,
    val isDeleted: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val lastSynced: Long = 0L
)

@Entity(tableName = "channels")
data class ChannelEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String? = null,
    val type: String = "GROUP", // GROUP, DIRECT
    val memberIds: String = "[]", // JSON
    val createdBy: String,
    val lastMessageAt: Long = 0L,
    val isDeleted: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val lastSynced: Long = 0L
)

@Entity(tableName = "sync_queue")
data class SyncQueueEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tableName: String,
    val entityId: String,
    val operation: String, // INSERT, UPDATE, DELETE
    val payload: String, // JSON
    val createdAt: Long = System.currentTimeMillis(),
    val retryCount: Int = 0
)

@Entity(tableName = "audit_logs")
data class AuditLogEntity(
    @PrimaryKey val id: String,
    val userId: String,
    val action: String,
    val entityType: String,
    val entityId: String,
    val details: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "vault_entries")
data class VaultEntryEntity(
    @PrimaryKey val id: String,
    val label: String,
    val value: String, // Store encrypted in a real app, plaintext for thesis demo
    val type: String = "TEXT",
    val createdBy: String,
    val createdAt: Long = System.currentTimeMillis()
)

// ─── REPORT MODULE: Cloud Archive ───────────────────────────────────────────

@Entity(tableName = "saved_reports")
data class SavedReportEntity(
    @PrimaryKey val id: String,
    val reportDate: Long,
    val title: String,
    val content: String, // Full formatted report text
    val userId: String,
    val generatedAt: Long = System.currentTimeMillis(),
    val isDeleted: Boolean = false,
    val lastSynced: Long = 0L,
    val isVerifiedByEA: Boolean = false,
    val verifiedTimestamp: Long? = null
)

// ─── CMS: Custom Trackers ───────────────────────────────────────────────────

/**
 * A named tracker created by the assistant via the CMS.
 * [fields] is a JSON array: [{"name":"Task Name","type":"TEXT"}, ...]
 * Supported types: TEXT, NUMBER, DATE, YESNO
 */
@Entity(tableName = "custom_trackers")
data class CustomTrackerEntity(
    @PrimaryKey val id: String,
    val name: String,
    val fields: String = "[]",   // JSON array of {name, type}
    val createdBy: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * One logged row for a tracker.
 * [values] is a JSON object: {"field_name": "value", ...}
 */
@Entity(tableName = "tracker_entries")
data class TrackerEntryEntity(
    @PrimaryKey val id: String,
    val trackerId: String,
    val values: String = "{}",   // JSON map of field name → value string
    val loggedBy: String,
    val loggedAt: Long = System.currentTimeMillis()
)

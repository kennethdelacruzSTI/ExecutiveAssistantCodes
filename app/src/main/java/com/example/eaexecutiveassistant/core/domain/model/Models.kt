package com.example.eaexecutiveassistant.core.domain.model

// ─────────────────────────────────────────────
// ENUMS
// ─────────────────────────────────────────────

enum class UserRole { ADMIN, USER }

enum class TaskPriority { URGENT, HIGH, NORMAL, LOW }

enum class TaskStatus { TODO, IN_PROGRESS, DONE, CANCELLED }

enum class DocumentType { PDF, DOCX, XLSX, IMAGE, VIDEO, OTHER }

enum class EventCategory { MEETING, TRAVEL, DEADLINE, PERSONAL, GENERAL }

enum class InteractionType { MEETING, CALL, EMAIL, OTHER }

enum class ContactCategory { CLIENT, STAKEHOLDER, VENDOR, PARTNER, CONTACT }

// ─────────────────────────────────────────────
// DOMAIN MODELS
// ─────────────────────────────────────────────

data class User(
    val id: String,
    val email: String,
    val displayName: String,
    val role: UserRole,
    val phone: String? = null,
    val avatarUrl: String? = null,
    val isActive: Boolean = true,
    val subscriptionPlan: String = "FREE",
    val billingCycle: String? = null,
    val subscriptionStatus: String = "ACTIVE",
    val lastTransactionId: String? = null,
    val subscriptionUpdatedAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis()
) {
    val isProUser: Boolean get() = subscriptionPlan == "PRO" && subscriptionStatus == "ACTIVE"
}

data class CalendarEvent(
    val id: String,
    val title: String,
    val description: String? = null,
    val location: String? = null,
    val startTime: Long,
    val endTime: Long,
    val isAllDay: Boolean = false,
    val category: EventCategory = EventCategory.GENERAL,
    val attendees: List<String> = emptyList(),
    val reminderMinutes: Int = 30,
    val recurrenceRule: String? = null,
    val createdBy: String,
    val pastDueNote: String? = null,
    val isReminded: Boolean = false
) {
    val isPastDue: Boolean get() = startTime < System.currentTimeMillis()
}

data class Contact(
    val id: String,
    val firstName: String,
    val lastName: String,
    val company: String? = null,
    val role: String? = null,
    val email: String? = null,
    val phone: String? = null,
    val privatePhone: String? = null,
    val address: String? = null,
    val notes: String? = null,
    val tags: List<String> = emptyList(),
    val avatarUrl: String? = null,
    val lastContactDate: Long? = null,
    val reminderDays: Int = 30,
    val category: ContactCategory = ContactCategory.CONTACT,
    val createdBy: String
) {
    val fullName: String get() = "$firstName $lastName"
    val daysSinceContact: Int?
        get() = lastContactDate?.let {
            ((System.currentTimeMillis() - it) / 86400000).toInt()
        }
    val needsFollowUp: Boolean
        get() = daysSinceContact?.let { it >= reminderDays } ?: false
}

data class InteractionLog(
    val id: String,
    val contactId: String,
    val date: Long,
    val type: InteractionType = InteractionType.MEETING,
    val notes: String? = null,
    val followUpAction: String? = null,
    val followUpDate: Long? = null,
    val createdBy: String
)

data class Task(
    val id: String,
    val title: String,
    val description: String? = null,
    val priority: TaskPriority = TaskPriority.NORMAL,
    val status: TaskStatus = TaskStatus.TODO,
    val dueDate: Long? = null,
    val assignedTo: String? = null,
    val assignedBy: String,
    val parentTaskId: String? = null,
    val dependencyIds: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val isPrivate: Boolean = false,
    val pastDueNote: String? = null,
    val isReminded: Boolean = false,
    val proofImageUrl: String? = null,
    val proofNote: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
) {
    val isOverdue: Boolean get() = dueDate?.let { it < System.currentTimeMillis() && status != TaskStatus.DONE && status != TaskStatus.CANCELLED } ?: false
}

data class Document(
    val id: String,
    val name: String,
    val description: String? = null,
    val fileType: DocumentType,
    val fileSize: Long,
    val localPath: String? = null,
    val remoteUrl: String? = null,
    val thumbnailUrl: String? = null,
    val category: String = "GENERAL",
    val tags: List<String> = emptyList(),
    val allowedRoles: List<String> = listOf("ADMIN"),
    val allowedUserIds: List<String> = emptyList(),
    val version: Int = 1,
    val uploadedBy: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

data class Message(
    val id: String,
    val channelId: String,
    val senderId: String,
    val senderName: String,
    val content: String,
    val attachmentUrl: String? = null,
    val attachmentType: String? = null,
    val isRead: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

data class Channel(
    val id: String,
    val name: String,
    val description: String? = null,
    val type: String = "GROUP",
    val memberIds: List<String> = emptyList(),
    val createdBy: String,
    val lastMessageAt: Long = 0L
)

data class DashboardStats(
    val pendingTasks: Int,
    val overdueTaskCount: Int,
    val todayEventCount: Int,
    val unreadMessages: Int,
    val contactsNeedingFollowUp: Int
)

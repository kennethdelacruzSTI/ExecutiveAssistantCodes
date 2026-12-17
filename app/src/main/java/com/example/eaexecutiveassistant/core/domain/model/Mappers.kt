package com.example.eaexecutiveassistant.core.domain.model

import com.example.eaexecutiveassistant.core.data.local.entity.*
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

private val gson = Gson()

// ─────────── User ───────────
fun UserEntity.toDomain() = User(
    id = id, email = email, displayName = displayName,
    role = try { 
        if (role == "SUPER_ADMIN") UserRole.ADMIN 
        else UserRole.valueOf(role) 
    } catch (_: Exception) { UserRole.USER },
    phone = phone,
    avatarUrl = avatarUrl, isActive = isActive, createdAt = createdAt
)
fun User.toEntity() = UserEntity(
    id = id, email = email, displayName = displayName,
    role = role.name, phone = phone, avatarUrl = avatarUrl,
    isActive = isActive, createdAt = createdAt
)

// ─────────── CalendarEvent ───────────
fun CalendarEventEntity.toDomain() = CalendarEvent(
    id = id, title = title, description = description,
    location = location, startTime = startTime, endTime = endTime,
    isAllDay = isAllDay,
    category = runCatching { EventCategory.valueOf(category) }.getOrDefault(EventCategory.GENERAL),
    attendees = gson.fromJson(attendees, object : TypeToken<List<String>>() {}.type),
    reminderMinutes = reminderMinutes, recurrenceRule = recurrenceRule, createdBy = createdBy,
    pastDueNote = pastDueNote, isReminded = isReminded
)
fun CalendarEvent.toEntity() = CalendarEventEntity(
    id = id, title = title, description = description,
    location = location, startTime = startTime, endTime = endTime,
    isAllDay = isAllDay, category = category.name,
    attendees = gson.toJson(attendees),
    reminderMinutes = reminderMinutes, recurrenceRule = recurrenceRule, createdBy = createdBy,
    pastDueNote = pastDueNote, isReminded = isReminded
)

// ─────────── Contact ───────────
fun ContactEntity.toDomain() = Contact(
    id = id, firstName = firstName, lastName = lastName,
    company = company, role = role, email = email, phone = phone,
    privatePhone = privatePhone, address = address, notes = notes,
    tags = gson.fromJson(tags, object : TypeToken<List<String>>() {}.type),
    avatarUrl = avatarUrl, lastContactDate = lastContactDate,
    reminderDays = reminderDays,
    category = ContactCategory.valueOf(category),
    createdBy = createdBy
)
fun Contact.toEntity() = ContactEntity(
    id = id, firstName = firstName, lastName = lastName,
    company = company, role = role, email = email, phone = phone,
    privatePhone = privatePhone, address = address, notes = notes,
    tags = gson.toJson(tags), avatarUrl = avatarUrl,
    lastContactDate = lastContactDate, reminderDays = reminderDays,
    category = category.name, createdBy = createdBy
)

// ─────────── InteractionLog ───────────
fun InteractionLogEntity.toDomain() = InteractionLog(
    id = id, contactId = contactId, date = date,
    type = InteractionType.valueOf(type), notes = notes,
    followUpAction = followUpAction, followUpDate = followUpDate, createdBy = createdBy
)
fun InteractionLog.toEntity() = InteractionLogEntity(
    id = id, contactId = contactId, date = date,
    type = type.name, notes = notes, followUpAction = followUpAction,
    followUpDate = followUpDate, createdBy = createdBy
)

// ─────────── Task ───────────
fun TaskEntity.toDomain() = Task(
    id = id, title = title, description = description,
    priority = runCatching { TaskPriority.valueOf(priority) }.getOrDefault(TaskPriority.NORMAL),
    status = when (status.uppercase()) {
        "DONE", "COMPLETED" -> TaskStatus.DONE
        "IN_PROGRESS", "INPROGRESS" -> TaskStatus.IN_PROGRESS
        "CANCELLED" -> TaskStatus.CANCELLED
        else -> runCatching { TaskStatus.valueOf(status) }.getOrDefault(TaskStatus.TODO)
    },
    dueDate = dueDate, assignedTo = assignedTo, assignedBy = assignedBy,
    parentTaskId = parentTaskId,
    dependencyIds = gson.fromJson(dependencyIds, object : TypeToken<List<String>>() {}.type),
    tags = gson.fromJson(tags, object : TypeToken<List<String>>() {}.type),
    isPrivate = isPrivate,
    pastDueNote = pastDueNote,
    isReminded = isReminded,
    proofImageUrl = proofImageUrl,
    proofNote = proofNote,
    createdAt = createdAt,
    updatedAt = updatedAt
)
fun Task.toEntity() = TaskEntity(
    id = id, title = title, description = description,
    priority = priority.name, status = status.name,
    dueDate = dueDate, assignedTo = assignedTo, assignedBy = assignedBy,
    parentTaskId = parentTaskId, dependencyIds = gson.toJson(dependencyIds),
    tags = gson.toJson(tags), isPrivate = isPrivate,
    pastDueNote = pastDueNote, isReminded = isReminded,
    proofImageUrl = proofImageUrl, proofNote = proofNote,
    createdAt = createdAt, updatedAt = updatedAt
)

// ─────────── Document ───────────
fun parseAllowedUserIds(rawAllowed: Any?, docMap: Map<String, Any?>? = null): List<String> {
    val results = mutableListOf<String>()

    fun addCleanString(s: String) {
        val trimmed = s.trim()
        if (trimmed.isNotBlank() && trimmed != "[]" && trimmed != "null") {
            val cleaned = trimmed.replace("[", "").replace("]", "").replace("\"", "").replace("'", "")
            cleaned.split(",", ";", " ").map { it.trim() }.filter { it.isNotBlank() }.forEach {
                results.add(it)
            }
        }
    }

    when (rawAllowed) {
        is List<*> -> {
            rawAllowed.forEach { item ->
                if (item != null) addCleanString(item.toString())
            }
        }
        is String -> {
            if (rawAllowed.isNotBlank() && rawAllowed != "[]") {
                try {
                    val parsed = gson.fromJson<List<String>>(rawAllowed, object : TypeToken<List<String>>() {}.type)
                    if (!parsed.isNullOrEmpty()) {
                        parsed.forEach { addCleanString(it) }
                    } else {
                        addCleanString(rawAllowed)
                    }
                } catch (_: Exception) {
                    addCleanString(rawAllowed)
                }
            }
        }
    }

    if (docMap != null) {
        listOf("targetUserEmail", "targetEmail", "allowedUsers", "targetUser", "sharedWith").forEach { key ->
            val v = docMap[key]
            when (v) {
                is List<*> -> v.forEach { item -> if (item != null) addCleanString(item.toString()) }
                is String -> addCleanString(v)
            }
        }
    }

    return results.distinct()
}

fun DocumentEntity.toDomain() = Document(
    id = id, name = name, description = description,
    fileType = try { DocumentType.valueOf(fileType.uppercase()) } catch (_: Exception) { DocumentType.OTHER },
    fileSize = fileSize,
    localPath = localPath, remoteUrl = remoteUrl, thumbnailUrl = thumbnailUrl,
    category = category,
    tags = try { gson.fromJson(tags, object : TypeToken<List<String>>() {}.type) ?: emptyList() } catch (_: Exception) { emptyList() },
    allowedRoles = try { gson.fromJson(allowedRoles, object : TypeToken<List<String>>() {}.type) ?: emptyList() } catch (_: Exception) { emptyList() },
    allowedUserIds = parseAllowedUserIds(allowedUserIds),
    version = version, uploadedBy = uploadedBy, createdAt = createdAt, updatedAt = updatedAt
)
fun Document.toEntity() = DocumentEntity(
    id = id, name = name, description = description,
    fileType = fileType.name, fileSize = fileSize,
    localPath = localPath, remoteUrl = remoteUrl, thumbnailUrl = thumbnailUrl,
    category = category, tags = gson.toJson(tags),
    allowedRoles = gson.toJson(allowedRoles), allowedUserIds = gson.toJson(allowedUserIds),
    version = version, uploadedBy = uploadedBy
)

// ─────────── Message ───────────
fun MessageEntity.toDomain() = Message(
    id = id, channelId = channelId, senderId = senderId,
    senderName = senderName, content = content, attachmentUrl = attachmentUrl,
    attachmentType = attachmentType, isRead = isRead, createdAt = createdAt
)
fun Message.toEntity() = MessageEntity(
    id = id, channelId = channelId, senderId = senderId,
    senderName = senderName, content = content, attachmentUrl = attachmentUrl,
    attachmentType = attachmentType, isRead = isRead, createdAt = createdAt
)

// ─────────── Channel ───────────
fun ChannelEntity.toDomain() = Channel(
    id = id, name = name, description = description, type = type,
    memberIds = gson.fromJson(memberIds, object : TypeToken<List<String>>() {}.type),
    createdBy = createdBy, lastMessageAt = lastMessageAt
)
fun Channel.toEntity() = ChannelEntity(
    id = id, name = name, description = description, type = type,
    memberIds = gson.toJson(memberIds), createdBy = createdBy, lastMessageAt = lastMessageAt
)

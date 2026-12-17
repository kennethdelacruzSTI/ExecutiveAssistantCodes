package com.example.eaexecutiveassistant.features.messages

import androidx.compose.animation.*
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
import androidx.compose.ui.graphics.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import android.view.WindowManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.content.Context
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.example.eaexecutiveassistant.core.data.local.dao.ChannelDao
import com.example.eaexecutiveassistant.core.data.local.dao.MessageDao
import com.example.eaexecutiveassistant.core.data.local.dao.UserDao
import com.example.eaexecutiveassistant.core.data.local.entity.ChannelEntity
import com.example.eaexecutiveassistant.core.data.local.entity.MessageEntity
import com.example.eaexecutiveassistant.core.data.local.entity.UserEntity
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.example.eaexecutiveassistant.core.domain.model.*
import com.example.eaexecutiveassistant.core.notifications.GlobalNotificationManager
import com.example.eaexecutiveassistant.core.notifications.NotificationHelper
import com.example.eaexecutiveassistant.core.sync.SyncManager
import com.example.eaexecutiveassistant.theme.*
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.*
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MessagesViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val channelDao: ChannelDao,
    private val messageDao: MessageDao,
    private val userDao: UserDao,
    private val prefs: EAPreferences,
    private val firestore: FirebaseFirestore,
    private val syncManager: SyncManager,
    private val globalNotificationManager: GlobalNotificationManager
) : ViewModel() {
    val userId = prefs.userId.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val userEmail = prefs.userEmail.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val userName = prefs.userDisplayName.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val userRole = prefs.userRole.stateIn(viewModelScope, SharingStarted.Eagerly, "USER")

    private val _channelAdmins = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val channelAdmins: StateFlow<Map<String, Set<String>>> = _channelAdmins.asStateFlow()

    // Only show channels where the user is a member
    val channels: StateFlow<List<Channel>> = userId.flatMapLatest { uid ->
        if (uid.isNullOrBlank()) flowOf(emptyList())
        else channelDao.getChannelsForUser(uid)
    }.map { list -> list.map { c -> c.toDomain() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val users: StateFlow<List<User>> = userDao.getAllUsers()
        .map { list -> list.map { u -> u.toDomain() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /**
     * Channel-level read receipts: maps channelId -> { userId -> lastReadTimestamp }.
     * Updated in real-time by the channel snapshot listener whenever any participant
     * writes their readBy.{uid} entry.  Used by ChatScreen to compute isSeen without
     * touching individual message documents at all.
     */
    private val _readByMap = MutableStateFlow<Map<String, Map<String, Long>>>(emptyMap())
    val readByMap: StateFlow<Map<String, Map<String, Long>>> = _readByMap.asStateFlow()

    val searchedUser = MutableStateFlow<User?>(null)
    val isSearchingUser = MutableStateFlow(false)

    fun searchUserByEmail(email: String) {
        val target = email.trim().lowercase()
        // Always clear the previous result immediately so stale names never linger
        searchedUser.value = null
        if (target.isBlank() || !target.contains("@") || !target.contains(".")) {
            return
        }
        viewModelScope.launch {
            isSearchingUser.value = true
            try {
                val currentUid = userId.value ?: ""
                val snap = firestore.collection("users")
                    .whereEqualTo("email", target)
                    .get().await()
                
                if (!snap.isEmpty) {
                    val doc = snap.documents.first()
                    val uid = doc.id
                    val isDeleted = doc.getBoolean("isDeleted") == true
                    val isActive = doc.getBoolean("isActive") ?: true

                    if (isDeleted || !isActive) {
                        try { doc.reference.delete().await() } catch (_: Exception) {}
                        try { userDao.deleteUserById(uid) } catch (_: Exception) {}
                        try { userDao.deleteUserByEmail(target) } catch (_: Exception) {}
                        searchedUser.value = null
                    } else if (uid != currentUid) {
                        val entity = UserEntity(
                            id = uid,
                            email = doc.getString("email") ?: target,
                            displayName = doc.getString("displayName") ?: "",
                            role = doc.getString("role") ?: "USER",
                            phone = doc.getString("phone"),
                            avatarUrl = doc.getString("avatarUrl"),
                            isActive = true,
                            createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis(),
                            updatedAt = doc.getLong("updatedAt") ?: System.currentTimeMillis()
                        )
                        userDao.insertUser(entity)
                        searchedUser.value = entity.toDomain()
                    } else {
                        searchedUser.value = null
                    }
                } else {
                    try { userDao.deleteUserByEmail(target) } catch (_: Exception) {}
                    searchedUser.value = null
                }
            } catch (e: Exception) {
                e.printStackTrace()
                searchedUser.value = null
            } finally {
                isSearchingUser.value = false
            }
        }
    }

    fun refresh() {
        syncManager.triggerImmediateSync()
    }

    private var channelListener: ListenerRegistration? = null
    private var userListener: ListenerRegistration? = null
    private val messageListeners = mutableMapOf<String, ListenerRegistration>()

    init { 
        startChannelListener()
        startUserUpdateListener()
        preloadMessageListeners()   // Boot real-time message listeners from local DB immediately
    }

    /**
     * Immediately attach Firestore real-time listeners for every channel the current user
     * is already a member of (read from local Room DB).
     *
     * This is critical for fast message delivery: without it, the recipient has no
     * message listeners until the Firestore channel snapshot fires (which can take 1-2 s).
     * By reading from Room first we get listeners running in <50 ms.
     */
    private fun preloadMessageListeners() {
        viewModelScope.launch {
            val uid = userId.value?.takeIf { it.isNotBlank() }
                ?: prefs.userId.firstOrNull()?.takeIf { it.isNotBlank() }
                ?: return@launch
            // Collect just the first emission from the Room Flow — we only need the current list
            channelDao.getChannelsForUser(uid).firstOrNull()?.forEach { channel ->
                listenToChannel(channel.id)
            }
        }
    }

    private fun startUserUpdateListener() {
        userListener = firestore.collection("users")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                viewModelScope.launch {
                    val myUid = userId.value?.takeIf { it.isNotBlank() } ?: prefs.userId.firstOrNull() ?: ""
                    val updates = snapshot.documents.mapNotNull { doc ->
                        try {
                            UserEntity(
                                id = doc.id,
                                email = doc.getString("email") ?: "",
                                displayName = doc.getString("displayName") ?: "",
                                role = doc.getString("role") ?: "USER",
                                phone = doc.getString("phone"),
                                avatarUrl = doc.getString("avatarUrl"),
                                isActive = doc.getBoolean("isActive") ?: true,
                                createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis(),
                                updatedAt = doc.getLong("updatedAt") ?: System.currentTimeMillis()
                            )
                        } catch (e: Exception) { null }
                    }

                    // Propagate display name changes to messages, direct channels, and preferences in real-time.
                    for (updated in updates) {
                        if (updated.displayName.isNotBlank()) {
                            messageDao.updateSenderName(updated.id, updated.displayName)
                            channelDao.updateDirectChannelNameForUser(updated.id, updated.displayName)
                        }
                        if (updated.id == myUid && updated.displayName.isNotBlank()) {
                            prefs.saveSession(updated.id, updated.email, updated.displayName, updated.role)
                        }
                    }

                    if (updates.isNotEmpty()) userDao.insertUsers(updates)
                }
            }
    }

    /** Real-time listener: sync only relevant channels from Firestore */
    private fun startChannelListener() {
        viewModelScope.launch {
            userId.collect { uidFlow ->
                val uid = if (!uidFlow.isNullOrBlank()) uidFlow else prefs.userId.firstOrNull() ?: ""
                if (uid.isNotBlank()) {
                    attachChannelListener(uid)
                }
            }
        }
        viewModelScope.launch {
            channels.collect { channelList ->
                channelList.forEach { channel ->
                    listenToChannel(channel.id)
                }
            }
        }
    }

    private fun attachChannelListener(uid: String) {
        channelListener?.remove()
        channelListener = firestore.collection("channels")
            .whereArrayContains("memberIds", uid)
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                viewModelScope.launch {
                    val newReadByMap = _readByMap.value.toMutableMap()

                    snapshot.documentChanges.forEach { change ->
                        val docId = change.document.id
                        if (change.type == com.google.firebase.firestore.DocumentChange.Type.REMOVED ||
                            change.document.getBoolean("isDeleted") == true) {
                            channelDao.permanentDelete(docId)
                            messageDao.deleteMessagesForChannel(docId)
                            messageListeners.remove(docId)?.remove()
                            newReadByMap.remove(docId)
                        }
                    }

                    val entities = snapshot.documents.mapNotNull { doc ->
                        try {
                            val channelId = doc.getString("id") ?: doc.id

                            if (doc.getBoolean("isDeleted") == true) {
                                channelDao.permanentDelete(channelId)
                                messageDao.deleteMessagesForChannel(channelId)
                                messageListeners.remove(channelId)?.remove()
                                newReadByMap.remove(channelId)
                                return@mapNotNull null
                            }

                            // Parse channel admin IDs
                            val rawAdmins = (doc.get("adminIds") as? List<*>)?.mapNotNull { it?.toString()?.trim()?.lowercase() }
                            val creator = (doc.getString("createdBy") ?: "").trim().lowercase()
                            val adminSet = if (rawAdmins != null && rawAdmins.isNotEmpty()) {
                                rawAdmins.toSet()
                            } else {
                                setOfNotNull(creator.ifBlank { null })
                            }

                            val currentAdminMap = _channelAdmins.value.toMutableMap()
                            currentAdminMap[channelId] = adminSet
                            _channelAdmins.value = currentAdminMap

                            // Parse readBy map: { userId -> lastReadTimestamp }
                            // This is how the sender knows their message was seen.
                            @Suppress("UNCHECKED_CAST")
                            val readBy = (doc.get("readBy") as? Map<String, Any>)
                                ?.mapNotNull { (k, v) ->
                                    val ts = (v as? Long) ?: (v as? Number)?.toLong()
                                    if (ts != null) k to ts else null
                                }?.toMap() ?: emptyMap()
                            newReadByMap[channelId] = readBy

                            // Automatically start listening to messages for any new or updated channel
                            listenToChannel(channelId)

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
                        } catch (_: Exception) { null }
                    }

                    _readByMap.value = newReadByMap
                    if (entities.isNotEmpty()) channelDao.insertChannels(entities)
                }
            }
    }

    /** Real-time listener: sync messages for a specific channel */
    fun listenToChannel(channelId: String) {
        if (messageListeners.containsKey(channelId)) return

        val listener = firestore.collection("messages")
            .whereEqualTo("channelId", channelId)
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                viewModelScope.launch {
                    snapshot.documentChanges.forEach { change ->
                        if (change.type == com.google.firebase.firestore.DocumentChange.Type.REMOVED ||
                            change.document.getBoolean("isDeleted") == true) {
                            messageDao.permanentDelete(change.document.id)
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
                                isRead = doc.getBoolean("isRead") ?: false,
                                isDeleted = false,
                                createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis(),
                                lastSynced = System.currentTimeMillis()
                            )
                        } catch (e: Exception) { null }
                    }
                    if (entities.isNotEmpty()) {
                        messageDao.insertMessages(entities)
                        // If this channel is currently open, mark all messages read.
                        // Pass the already-fetched snapshot docs directly to avoid
                        // a redundant Firestore get() call inside markRead.
                        if (channelId == globalNotificationManager.activeChannelId) {
                            markRead(channelId)
                        }
                    }
                }
            }
        messageListeners[channelId] = listener
    }

    override fun onCleared() {
        super.onCleared()
        channelListener?.remove()
        userListener?.remove()
        messageListeners.values.forEach { it.remove() }
        messageListeners.clear()
    }

    fun startDirectMessage(otherUser: User) {
        viewModelScope.launch {
            val currentUid = userId.value
            val uid = if (!currentUid.isNullOrBlank()) currentUid else prefs.userId.firstOrNull() ?: ""
            if (uid.isBlank() || uid == otherUser.id) return@launch

            // Clean up any stale direct channel from a previously deleted account with the same email
            val staleChannels = channels.value.filter { ch ->
                ch.type == "DIRECT" && ch.memberIds.contains(uid) && !ch.memberIds.contains(otherUser.id) &&
                run {
                    val otherMemberId = ch.memberIds.find { it != uid }
                    val cachedMember = users.value.find { it.id == otherMemberId }
                    cachedMember?.email.equals(otherUser.email, ignoreCase = true)
                }
            }

            for (stale in staleChannels) {
                channelDao.permanentDelete(stale.id)
                firestore.collection("channels").document(stale.id).delete()
            }

            val channelId = if (uid < otherUser.id) "${uid}_${otherUser.id}" else "${otherUser.id}_$uid"
            val now = System.currentTimeMillis()
            val memberIds = listOf(uid, otherUser.id)

            val existingChannel = channelDao.getChannelById(channelId)
            val lastMsgAt = existingChannel?.lastMessageAt ?: 0L

            val entity = ChannelEntity(
                id = channelId, name = otherUser.displayName, type = "DIRECT",
                memberIds = com.google.gson.Gson().toJson(memberIds),
                createdBy = uid, lastMessageAt = lastMsgAt, createdAt = now, updatedAt = now
            )
            channelDao.insertChannel(entity)
            channelDao.updateDirectChannelNameForUser(otherUser.id, otherUser.displayName)
            messageDao.updateSenderName(otherUser.id, otherUser.displayName)

            // Start listening immediately
            listenToChannel(channelId)

            // Non-blocking Firestore push
            launch {
                try {
                    firestore.collection("channels").document(channelId).set(
                        hashMapOf(
                            "id" to channelId, "name" to otherUser.displayName, "type" to "DIRECT",
                            "memberIds" to memberIds, "createdBy" to uid,
                            "lastMessageAt" to lastMsgAt, "isDeleted" to false,
                            "updatedAt" to now
                        ),
                        com.google.firebase.firestore.SetOptions.merge()
                    )
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    fun getMessagesForChannel(channelId: String) =
        messageDao.getMessagesForChannel(channelId).map { it.map { m -> m.toDomain() } }

    fun sendMessage(channelId: String, content: String) {
        val text = content.trim()
        if (text.isBlank()) return
        viewModelScope.launch {
            val currentUid = userId.value
            val uid = if (!currentUid.isNullOrBlank()) currentUid else prefs.userId.firstOrNull() ?: ""
            val currentUname = userName.value
            val uname = if (!currentUname.isNullOrBlank()) currentUname else prefs.userDisplayName.firstOrNull() ?: "User"
            if (uid.isBlank()) return@launch

            // Guard: verify the current user is still a member of this channel before sending.
            // Block sending if the channel no longer exists locally (user was kicked — Firestore
            // REMOVED the doc from their query and permanentDelete cleared it from Room).
            val channelEntity = channelDao.getChannelById(channelId)
            if (channelEntity == null) return@launch   // channel gone (kicked or deleted)
            val memberIds = runCatching {
                com.google.gson.Gson().fromJson(channelEntity.memberIds, Array<String>::class.java).toList()
            }.getOrDefault(emptyList())
            if (channelEntity.type == "GROUP" && !memberIds.contains(uid)) return@launch

            val msgId = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()

            // Phase 1 — UI-critical work: write to local Room DB instantly.
            // The sender sees their message appear immediately without any network wait.
            messageDao.insertMessage(MessageEntity(
                id = msgId, channelId = channelId,
                senderId = uid, senderName = uname, content = text,
                createdAt = now
            ))
            channelDao.getChannelById(channelId)?.let {
                channelDao.updateChannel(it.copy(lastMessageAt = now))
            }

            // Phase 2 — Parallel cloud push: run concurrently so the UI is never blocked.
            // The Firestore SDK writes to its local cache first (near-instant), then syncs
            // to the server. The recipient's addSnapshotListener fires as soon as the server
            // processes the write — typically under 500 ms on a good connection.
            launch {
                try {
                    // Write message and update channel timestamp in parallel (both fire-and-await)
                    val msgTask = firestore.collection("messages").document(msgId).set(hashMapOf(
                        "id" to msgId, "channelId" to channelId,
                        "senderId" to uid, "senderName" to uname,
                        "content" to text, "isRead" to false,
                        "isDeleted" to false, "createdAt" to now
                    ))
                    val channelTask = firestore.collection("channels").document(channelId).set(
                        hashMapOf("lastMessageAt" to now, "updatedAt" to now),
                        com.google.firebase.firestore.SetOptions.merge()
                    )
                    // Await both before proceeding to FCM (ensures message exists server-side)
                    msgTask.await()
                    channelTask.await()

                    // FCM push notification to every other member
                    val channelDoc = firestore.collection("channels").document(channelId).get().await()
                    val memberIds = channelDoc.get("memberIds") as? List<*> ?: emptyList<String>()
                    for (member in memberIds) {
                        val recipientId = member.toString()
                        if (recipientId != uid && recipientId.isNotBlank()) {
                            firestore.collection("notifications").add(
                                hashMapOf(
                                    "recipientId" to recipientId,
                                    "title" to "New message from $uname",
                                    "body" to text,
                                    "createdAt" to now,
                                    "isRead" to false
                                )
                            )
                            com.example.eaexecutiveassistant.core.notifications.FCMNotificationSender.sendNotificationToUser(
                                firestore = firestore,
                                recipientUserId = recipientId,
                                title = "New message from $uname",
                                body = text,
                                dataPayload = mapOf(
                                    "type" to "MESSAGE", "id" to msgId,
                                    "channelId" to channelId,
                                    "senderId" to uid, "senderName" to uname
                                )
                            )
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    /**
     * Marks this channel as read for the current user.
     *
     * Strategy: write readBy.{myUid} = now on the CHANNEL document (not on individual
     * messages).  This single field write is:
     *   • Allowed by Firestore rules (user writes their own entry only)
     *   • Immediately picked up by the sender's existing channel snapshot listener
     *   • Race-condition free — no per-message batch writes, no stale cache reads
     *
     * The sender's ChatScreen computes isSeen by checking:
     *   readByMap[channelId][otherUserId] >= msg.createdAt
     */
    fun markRead(channelId: String) {
        viewModelScope.launch {
            val myUid = userId.value?.takeIf { it.isNotBlank() } ?: prefs.userId.firstOrNull() ?: ""
            if (myUid.isBlank()) return@launch

            // 1. Update Room locally so unread badge clears immediately
            messageDao.markChannelAsRead(channelId, myUid)

            // 2. Write readBy.{myUid} = now on the channel doc.
            //    The sender's channel listener will fire and update _readByMap,
            //    which drives the "Seen ✓✓" display in real-time.
            try {
                firestore.collection("channels").document(channelId)
                    .update("readBy.$myUid", System.currentTimeMillis())
                    .await()
            } catch (e: Exception) {
                // If update fails (channel doc may not exist yet), fall back to set+merge
                try {
                    firestore.collection("channels").document(channelId)
                        .set(
                            mapOf("readBy" to mapOf(myUid to System.currentTimeMillis())),
                            com.google.firebase.firestore.SetOptions.merge()
                        ).await()
                } catch (e2: Exception) {
                    e2.printStackTrace()
                }
            }
        }
    }

    /** Called by ChatScreen when it becomes active/inactive for a channel. */
    fun setActiveChannel(channelId: String?) {
        globalNotificationManager.activeChannelId = channelId
        if (channelId != null) {
            markRead(channelId)
        }
    }

    /** Create a transparent group chat channel with multiple team members. */
    fun createGroupChannel(groupName: String, description: String?, memberEmails: List<String>, onCreated: (String, String) -> Unit) {
        val trimmedName = groupName.trim()
        if (trimmedName.isBlank()) return

        viewModelScope.launch {
            val currentUid = userId.value?.takeIf { it.isNotBlank() } ?: prefs.userId.firstOrNull() ?: ""
            val currentEmail = userEmail.value?.takeIf { it.isNotBlank() } ?: prefs.userEmail.firstOrNull() ?: ""
            if (currentUid.isBlank()) return@launch

            val allUsersList = userDao.getAllUsersList()
            val userMap = allUsersList.associateBy { it.email.lowercase() }

            val memberIdsSet = mutableSetOf(currentUid)
            memberEmails.forEach { email ->
                val cleanEmail = email.trim().lowercase()
                userMap[cleanEmail]?.let { memberIdsSet.add(it.id) }
            }

            for (email in memberEmails) {
                val cleanEmail = email.trim().lowercase()
                if (cleanEmail.isNotBlank() && cleanEmail != currentEmail.lowercase()) {
                    try {
                        val snap = firestore.collection("users")
                            .whereEqualTo("email", cleanEmail)
                            .get().await()
                        if (!snap.isEmpty) {
                            val doc = snap.documents.first()
                            memberIdsSet.add(doc.id)
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            }

            // Enforce minimum 3 members rule (creator + at least 2 added members)
            if (memberIdsSet.size < 3) return@launch

            val channelId = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val memberIdsList = memberIdsSet.toList()

            val entity = ChannelEntity(
                id = channelId,
                name = trimmedName,
                description = description?.ifBlank { null },
                type = "GROUP",
                memberIds = com.google.gson.Gson().toJson(memberIdsList),
                createdBy = currentUid,
                lastMessageAt = now,
                createdAt = now,
                updatedAt = now
            )
            channelDao.insertChannel(entity)
            listenToChannel(channelId)

            val firestoreData = hashMapOf(
                "id" to channelId,
                "name" to trimmedName,
                "description" to description?.ifBlank { null },
                "type" to "GROUP",
                "memberIds" to memberIdsList,
                "adminIds" to listOfNotNull(currentUid.takeIf { it.isNotBlank() }, currentEmail.trim().lowercase().takeIf { it.isNotBlank() }),
                "createdBy" to currentUid,
                "lastMessageAt" to now,
                "isDeleted" to false,
                "createdAt" to now,
                "updatedAt" to now
            )
            firestore.collection("channels").document(channelId).set(firestoreData)

            sendMessage(channelId, "👋 Group chat '$trimmedName' created for transparent team communication.")

            onCreated(channelId, trimmedName)
        }
    }

    /** Add a new member to an existing group conversation. */
    fun addMemberToGroup(channelId: String, emailToAdd: String) {
        val cleanEmail = emailToAdd.trim().lowercase()
        if (cleanEmail.isBlank()) return
        viewModelScope.launch {
            try {
                val channel = channelDao.getChannelById(channelId) ?: return@launch
                val currentMembers = runCatching {
                    com.google.gson.Gson().fromJson(channel.memberIds, Array<String>::class.java).toMutableList()
                }.getOrDefault(mutableListOf())

                val allUsers = userDao.getAllUsersList()
                var userToAdd = allUsers.find { it.email.lowercase() == cleanEmail }

                // Always fetch from Firestore to get the latest displayName,
                // even if the user already exists locally (to avoid stale cached names).
                val snap = firestore.collection("users").whereEqualTo("email", cleanEmail).get().await()
                if (!snap.isEmpty) {
                    val doc = snap.documents.first()
                    val freshUser = UserEntity(
                        id = doc.id, email = cleanEmail, displayName = doc.getString("displayName") ?: "",
                        role = doc.getString("role") ?: "USER", createdAt = System.currentTimeMillis()
                    )
                    userDao.insertUser(freshUser)
                    userToAdd = freshUser
                }

                if (userToAdd != null && !currentMembers.contains(userToAdd.id)) {
                    currentMembers.add(userToAdd.id)
                    val updatedEntity = channel.copy(
                        memberIds = com.google.gson.Gson().toJson(currentMembers),
                        updatedAt = System.currentTimeMillis()
                    )
                    channelDao.insertChannel(updatedEntity)
                    firestore.collection("channels").document(channelId)
                        .update("memberIds", currentMembers, "updatedAt", System.currentTimeMillis())

                    sendMessage(channelId, "➕ ${userToAdd.displayName} was added to the group.")
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /** Update the name of a group chat channel. */
    fun updateGroupName(channelId: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isBlank()) return
        viewModelScope.launch {
            try {
                val currentUname = userName.value?.takeIf { it.isNotBlank() } ?: prefs.userDisplayName.firstOrNull() ?: "Admin"
                val channel = channelDao.getChannelById(channelId) ?: return@launch
                val oldName = channel.name
                if (oldName == trimmed) return@launch

                val updatedEntity = channel.copy(
                    name = trimmed,
                    updatedAt = System.currentTimeMillis()
                )
                channelDao.insertChannel(updatedEntity)
                firestore.collection("channels").document(channelId)
                    .update("name", trimmed, "updatedAt", System.currentTimeMillis()).await()

                sendMessage(channelId, "✏️ $currentUname renamed the group chat to '$trimmed'.")
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /** Leave a group conversation. */
    fun leaveGroupChannel(channelId: String, onLeft: () -> Unit) {
        viewModelScope.launch {
            try {
                val currentUid = userId.value?.takeIf { it.isNotBlank() } ?: prefs.userId.firstOrNull() ?: ""
                val currentUname = userName.value?.takeIf { it.isNotBlank() } ?: prefs.userDisplayName.firstOrNull() ?: "Member"
                if (currentUid.isBlank()) return@launch

                val channel = channelDao.getChannelById(channelId) ?: return@launch
                val currentMembers = runCatching {
                    com.google.gson.Gson().fromJson(channel.memberIds, Array<String>::class.java).toMutableList()
                }.getOrDefault(mutableListOf())

                if (currentMembers.contains(currentUid)) {
                    currentMembers.remove(currentUid)

                    // Unregister active message listener immediately
                    messageListeners.remove(channelId)?.remove()

                    if (currentMembers.isEmpty()) {
                        // Last member leaving — wipe channel and messages for everyone locally in Room DB and remotely in Firestore
                        channelDao.permanentDelete(channelId)
                        messageDao.deleteMessagesForChannel(channelId)

                        try {
                            firestore.collection("channels").document(channelId).delete().await()

                            val messagesSnap = firestore.collection("messages")
                                .whereEqualTo("channelId", channelId)
                                .get().await()

                            if (!messagesSnap.isEmpty) {
                                val batch = firestore.batch()
                                for (doc in messagesSnap.documents) {
                                    batch.delete(doc.reference)
                                }
                                batch.commit().await()
                            }
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    } else {
                        // Other members still remain — the channel must NOT be deleted from
                        // Firestore. Only remove this user from the memberIds list.

                        // Step 1: Post the "left" system message FIRST while Room still has
                        // the channel entity (sendMessage guard requires it to exist).
                        sendMessage(channelId, "🚪 $currentUname left the group.")

                        // Step 2: Remove leaver from memberIds on Firestore only — do NOT
                        // delete the document so remaining members keep their channel.
                        firestore.collection("channels").document(channelId)
                            .update("memberIds", currentMembers, "updatedAt", System.currentTimeMillis())

                        // Step 3: Immediately purge the channel and its messages from the
                        // LEAVER's local Room DB so it vanishes from their list at once,
                        // without waiting for the Firestore whereArrayContains REMOVED event.
                        channelDao.permanentDelete(channelId)
                        messageDao.deleteMessagesForChannel(channelId)
                    }
                    onLeft()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /** Kick/Remove a member from a group conversation (For Admin/Creator). */
    fun kickMemberFromGroup(channelId: String, memberToKick: User) {
        viewModelScope.launch {
            try {
                val currentUname = userName.value?.takeIf { it.isNotBlank() } ?: prefs.userDisplayName.firstOrNull() ?: "Admin"
                val channel = channelDao.getChannelById(channelId) ?: return@launch
                val currentMembers = runCatching {
                    com.google.gson.Gson().fromJson(channel.memberIds, Array<String>::class.java).toMutableList()
                }.getOrDefault(mutableListOf())

                if (currentMembers.contains(memberToKick.id)) {
                    currentMembers.remove(memberToKick.id)
                    val updatedEntity = channel.copy(
                        memberIds = com.google.gson.Gson().toJson(currentMembers),
                        updatedAt = System.currentTimeMillis()
                    )
                    channelDao.insertChannel(updatedEntity)
                    firestore.collection("channels").document(channelId)
                        .update("memberIds", currentMembers, "updatedAt", System.currentTimeMillis())

                    sendMessage(channelId, "🚫 ${memberToKick.displayName} was removed from the group by $currentUname.")
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /** Promote a group member to Group Chat ADMIN. */
    fun promoteMemberToAdmin(channelId: String, memberToPromote: User) {
        viewModelScope.launch {
            try {
                val currentUid = userId.value?.takeIf { it.isNotBlank() } ?: prefs.userId.firstOrNull() ?: ""
                val currentUname = userName.value?.takeIf { it.isNotBlank() } ?: prefs.userDisplayName.firstOrNull() ?: "Admin"

                val adminAdditions = listOfNotNull(
                    memberToPromote.id.takeIf { it.isNotBlank() },
                    memberToPromote.email.trim().lowercase().takeIf { it.isNotBlank() }
                )

                firestore.collection("channels").document(channelId)
                    .update("adminIds", com.google.firebase.firestore.FieldValue.arrayUnion(*adminAdditions.toTypedArray()))
                    .await()

                sendMessage(channelId, "⭐ ${memberToPromote.displayName} was promoted to Group Admin by $currentUname.")
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /** Demote a group member from Group Chat ADMIN to regular Member. */
    fun demoteAdminToUser(channelId: String, memberToDemote: User) {
        viewModelScope.launch {
            try {
                val currentUid = userId.value?.takeIf { it.isNotBlank() } ?: prefs.userId.firstOrNull() ?: ""
                val currentUname = userName.value?.takeIf { it.isNotBlank() } ?: prefs.userDisplayName.firstOrNull() ?: "Admin"

                val adminRemovals = listOfNotNull(
                    memberToDemote.id.takeIf { it.isNotBlank() },
                    memberToDemote.email.trim().lowercase().takeIf { it.isNotBlank() }
                )

                firestore.collection("channels").document(channelId)
                    .update("adminIds", com.google.firebase.firestore.FieldValue.arrayRemove(*adminRemovals.toTypedArray()))
                    .await()

                sendMessage(channelId, "⬇️ ${memberToDemote.displayName} was demoted to regular Member by $currentUname.")
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /** Delete a single message (permanently locally + permanently on Firestore). */
    fun deleteMessage(messageId: String) {
        viewModelScope.launch {
            messageDao.permanentDelete(messageId)
            try {
                firestore.collection("messages").document(messageId).delete().await()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /** Delete an entire conversation (channel + all messages) permanently from Room & Firestore. */
    fun deleteConversation(channelId: String) {
        viewModelScope.launch {
            // 1. Remove active message listener
            messageListeners.remove(channelId)?.remove()

            // 2. Delete all messages for this channel locally in Room
            messageDao.deleteMessagesForChannel(channelId)
            
            // 3. Delete the channel locally in Room
            channelDao.permanentDelete(channelId)

            // 4. Permanently delete channel and all its messages from Firestore
            try {
                firestore.collection("channels").document(channelId).delete().await()

                val messagesSnap = firestore.collection("messages")
                    .whereEqualTo("channelId", channelId)
                    .get()
                    .await()

                if (!messagesSnap.isEmpty) {
                    val batch = firestore.batch()
                    for (doc in messagesSnap.documents) {
                        batch.delete(doc.reference)
                    }
                    batch.commit().await()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun MessagesScreen(
    onChannelClick: (String, String) -> Unit, 
    paddingValues: PaddingValues = PaddingValues(0.dp),
    vm: MessagesViewModel = hiltViewModel()
) {
    val channels by vm.channels.collectAsState()
    val users by vm.users.collectAsState()
    
    var showNewChatSheet by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableStateOf(0) } // 0 = Direct Message, 1 = Group Chat
    val currentUserId by vm.userId.collectAsState()
    
    // For direct message search
    var emailInput by remember { mutableStateOf("") }
    val searchedUser by vm.searchedUser.collectAsState()
    val isSearchingUser by vm.isSearchingUser.collectAsState()

    // For Group Chat creation
    var groupNameInput by remember { mutableStateOf("") }
    var groupDescInput by remember { mutableStateOf("") }
    var memberEmailInput by remember { mutableStateOf("") }
    val addedMemberEmails = remember { mutableStateListOf<String>() }

    val coroutineScope = rememberCoroutineScope()
    val searchEmailRequester = remember { BringIntoViewRequester() }
    val groupNameRequester = remember { BringIntoViewRequester() }
    val groupDescRequester = remember { BringIntoViewRequester() }
    val memberEmailRequester = remember { BringIntoViewRequester() }

    LaunchedEffect(emailInput) {
        kotlinx.coroutines.delay(400)
        vm.searchUserByEmail(emailInput)
    }

    val matchedUser = searchedUser ?: users.find { 
        it.email.equals(emailInput.trim(), ignoreCase = true) && it.id != currentUserId && it.isActive
    }

    if (showNewChatSheet) {
        Dialog(
            onDismissRequest = { 
                showNewChatSheet = false 
                emailInput = ""
                groupNameInput = ""
                groupDescInput = ""
                memberEmailInput = ""
                addedMemberEmails.clear()
            },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnBackPress = true,
                dismissOnClickOutside = false
            )
        ) {
            val view = LocalView.current
            DisposableEffect(Unit) {
                val window = (view.parent as? DialogWindowProvider)?.window
                window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                onDispose {}
            }

            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.surface
            ) {
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .background(EAPrimary.copy(alpha = 0.12f), CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Filled.Chat,
                                            contentDescription = null, 
                                            tint = EAPrimary, 
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                    Column {
                                        Text(
                                            "Start Communication", 
                                            style = MaterialTheme.typography.titleMedium, 
                                            fontWeight = FontWeight.ExtraBold
                                        )
                                        Text(
                                            "1-on-1 direct messaging & transparent team chats", 
                                            style = MaterialTheme.typography.bodySmall, 
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            },
                            navigationIcon = {
                                IconButton(
                                    onClick = {
                                        showNewChatSheet = false 
                                        emailInput = ""
                                        groupNameInput = ""
                                        groupDescInput = ""
                                        memberEmailInput = ""
                                        addedMemberEmails.clear()
                                    }
                                ) {
                                    Icon(Icons.Default.Close, "Close")
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.surface
                            )
                        )
                    }
                ) { innerPadding ->
                    val dialogScrollState = rememberScrollState()

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .padding(horizontal = 20.dp, vertical = 8.dp)
                            .verticalScroll(dialogScrollState)
                    ) {
                        // Custom Executive Segmented Selector
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        ) {
                            Row(modifier = Modifier.padding(4.dp)) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (selectedTab == 0) EAPrimary else Color.Transparent)
                                        .clickable { selectedTab = 0 }
                                        .padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically, 
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Filled.Chat, 
                                            null, 
                                            tint = if (selectedTab == 0) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            "Direct Message", 
                                            fontWeight = FontWeight.Bold, 
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = if (selectedTab == 0) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }

                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (selectedTab == 1) EAPrimary else Color.Transparent)
                                        .clickable { selectedTab = 1 }
                                        .padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically, 
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Groups, 
                                            null, 
                                            tint = if (selectedTab == 1) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            "Group Chat", 
                                            fontWeight = FontWeight.Bold, 
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = if (selectedTab == 1) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(Modifier.height(16.dp))

                        if (selectedTab == 0) {
                            // ─────────────────────────────────────────────
                            // TAB 0: DIRECT MESSAGE (1-on-1)
                            // ─────────────────────────────────────────────
                            OutlinedTextField(
                                value = emailInput, 
                                onValueChange = { emailInput = it },
                                label = { Text("Search Colleague by Email") },
                                placeholder = { Text("colleague@company.com") },
                                leadingIcon = { Icon(Icons.Default.Search, null, tint = EAPrimary) },
                                trailingIcon = {
                                    if (emailInput.isNotEmpty()) {
                                        IconButton(onClick = { emailInput = "" }) {
                                            Icon(Icons.Default.Close, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .bringIntoViewRequester(searchEmailRequester)
                                    .onFocusChanged { focusState ->
                                        if (focusState.isFocused) {
                                            coroutineScope.launch {
                                                kotlinx.coroutines.delay(250)
                                                searchEmailRequester.bringIntoView()
                                            }
                                        }
                                    },
                                shape = RoundedCornerShape(16.dp),
                                singleLine = true,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = EAPrimary,
                                    unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                                )
                            )
                            
                            if (isSearchingUser) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                            }

                            Spacer(Modifier.height(16.dp))
                            
                            AnimatedVisibility(
                                visible = matchedUser != null,
                                enter = fadeIn() + expandVertically(),
                                exit = fadeOut() + shrinkVertically()
                            ) {
                                matchedUser?.let { user ->
                                    Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(20.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.05f)),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.15f))
                                    ) {
                                        Column(modifier = Modifier.padding(20.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(56.dp)
                                                        .background(EAPrimary.copy(alpha = 0.15f), CircleShape),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Text(
                                                        user.displayName.take(1).uppercase(),
                                                        style = MaterialTheme.typography.headlineSmall,
                                                        fontWeight = FontWeight.Bold,
                                                        color = EAPrimary
                                                    )
                                                }
                                                Spacer(Modifier.width(16.dp))
                                                Column {
                                                    Text(user.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                                    Text(user.email, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                    user.phone?.let { 
                                                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) 
                                                    }
                                                    Box(
                                                        modifier = Modifier
                                                            .padding(top = 4.dp)
                                                            .background(EASecondary.copy(alpha = 0.15f), RoundedCornerShape(6.dp))
                                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                                    ) {
                                                        Text(user.role.name, style = MaterialTheme.typography.labelSmall, color = EASecondary, fontWeight = FontWeight.Bold)
                                                    }
                                                }
                                            }
                                            
                                            Spacer(Modifier.height(20.dp))
                                            
                                            Button(
                                                onClick = { 
                                                    vm.startDirectMessage(user)
                                                    showNewChatSheet = false
                                                    emailInput = ""
                                                },
                                                modifier = Modifier.fillMaxWidth().height(48.dp),
                                                shape = RoundedCornerShape(12.dp),
                                                colors = ButtonDefaults.buttonColors(containerColor = EAPrimary)
                                            ) {
                                                Icon(Icons.AutoMirrored.Filled.Chat, null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(8.dp))
                                                Text("Start 1-on-1 Conversation", fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                            
                            if (matchedUser == null && emailInput.contains("@") && emailInput.contains(".")) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 12.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "No registered user found with this email", 
                                        style = MaterialTheme.typography.bodySmall, 
                                        color = EAError
                                    )
                                }
                            }
                        } else {
                            // ─────────────────────────────────────────────
                            // TAB 1: GROUP CHAT CREATION
                            // ─────────────────────────────────────────────
                            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                // Section 1: Group Details
                                Card(
                                    shape = RoundedCornerShape(20.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(Icons.Default.Groups, null, tint = EAPrimary, modifier = Modifier.size(20.dp))
                                            Text("Group Details", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                        }

                                        OutlinedTextField(
                                            value = groupNameInput,
                                            onValueChange = { groupNameInput = it },
                                            label = { Text("Group Name *") },
                                            placeholder = { Text("e.g. Executive Leadership, Operations") },
                                            leadingIcon = { Icon(Icons.Default.Edit, null, tint = EAPrimary) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .bringIntoViewRequester(groupNameRequester)
                                                .onFocusChanged { focusState ->
                                                    if (focusState.isFocused) {
                                                        coroutineScope.launch {
                                                            kotlinx.coroutines.delay(150)
                                                            dialogScrollState.animateScrollTo(0)
                                                        }
                                                    }
                                                },
                                            shape = RoundedCornerShape(14.dp),
                                            singleLine = true
                                        )

                                        OutlinedTextField(
                                            value = groupDescInput,
                                            onValueChange = { groupDescInput = it },
                                            label = { Text("Purpose / Description (Optional)") },
                                            placeholder = { Text("e.g. Team updates & transparent discussion") },
                                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.Notes, null, tint = EAPrimary) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .bringIntoViewRequester(groupDescRequester)
                                                .onFocusChanged { focusState ->
                                                    if (focusState.isFocused) {
                                                        coroutineScope.launch {
                                                            kotlinx.coroutines.delay(150)
                                                            dialogScrollState.animateScrollTo((dialogScrollState.maxValue * 0.35f).toInt())
                                                        }
                                                    }
                                                },
                                            shape = RoundedCornerShape(14.dp),
                                            minLines = 2
                                        )
                                    }
                                }

                                // Section 2: Add Members
                                Card(
                                    shape = RoundedCornerShape(20.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(Icons.Default.PersonAdd, null, tint = EAPrimary, modifier = Modifier.size(20.dp))
                                            Text("Add Group Members", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                        }

                                        // Member Email Add Field
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            OutlinedTextField(
                                                value = memberEmailInput,
                                                onValueChange = { memberEmailInput = it },
                                                label = { Text("Member Email") },
                                                placeholder = { Text("colleague@company.com") },
                                                leadingIcon = { Icon(Icons.Default.AlternateEmail, null, tint = EAPrimary) },
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .bringIntoViewRequester(memberEmailRequester)
                                                    .onFocusChanged { focusState ->
                                                        if (focusState.isFocused) {
                                                            coroutineScope.launch {
                                                                kotlinx.coroutines.delay(150)
                                                                dialogScrollState.animateScrollTo(dialogScrollState.maxValue)
                                                            }
                                                        }
                                                    },
                                                shape = RoundedCornerShape(14.dp),
                                                singleLine = true
                                            )

                                            Button(
                                                onClick = {
                                                    val clean = memberEmailInput.trim().lowercase()
                                                    if (clean.isNotBlank() && !addedMemberEmails.contains(clean)) {
                                                        addedMemberEmails.add(clean)
                                                        memberEmailInput = ""
                                                    }
                                                },
                                                enabled = memberEmailInput.contains("@") && memberEmailInput.contains("."),
                                                shape = RoundedCornerShape(12.dp),
                                                colors = ButtonDefaults.buttonColors(containerColor = EAPrimary)
                                            ) {
                                                Text("Add")
                                            }
                                        }

                                        // Added Member Chips
                                        if (addedMemberEmails.isNotEmpty()) {
                                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(
                                                    "Added Members (${addedMemberEmails.size}):", 
                                                    style = MaterialTheme.typography.labelSmall, 
                                                    fontWeight = FontWeight.Bold,
                                                    color = EAPrimary
                                                )
                                                FlowRow(
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    addedMemberEmails.forEach { email ->
                                                        InputChip(
                                                            selected = true,
                                                            onClick = { addedMemberEmails.remove(email) },
                                                            label = { Text(email, style = MaterialTheme.typography.labelSmall) },
                                                            trailingIcon = { Icon(Icons.Default.Close, "Remove", modifier = Modifier.size(14.dp)) },
                                                            shape = RoundedCornerShape(10.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        if (addedMemberEmails.size < 2) {
                                            Text(
                                                "⚠️ Group chats require a minimum of 3 total members (yourself + at least 2 added members). Add at least ${2 - addedMemberEmails.size} more member(s).",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = EAError,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
                                            )
                                        }
                                    }
                                }

                                Button(
                                    onClick = {
                                        vm.createGroupChannel(
                                            groupName = groupNameInput,
                                            description = groupDescInput,
                                            memberEmails = addedMemberEmails.toList()
                                        ) { channelId, channelName ->
                                            showNewChatSheet = false
                                            onChannelClick(channelId, channelName)
                                        }
                                    },
                                    enabled = groupNameInput.isNotBlank() && addedMemberEmails.size >= 2,
                                    modifier = Modifier.fillMaxWidth().height(52.dp),
                                    shape = RoundedCornerShape(16.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = EAPrimary),
                                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 4.dp)
                                ) {
                                    Icon(Icons.Default.Groups, null)
                                    Spacer(Modifier.width(8.dp))
                                    Text("Create Group Chat", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        
                        Spacer(Modifier.height(450.dp))
                    }
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { showNewChatSheet = true }, 
                icon = { Icon(Icons.Default.Edit, null) }, 
                text = { Text("New Chat", fontWeight = FontWeight.Bold) },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = RoundedCornerShape(16.dp)
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize()) {
            // Standardized Header
            Box(modifier = Modifier.fillMaxWidth().height(200.dp)) {
                AsyncImage(
                    model = "https://images.unsplash.com/photo-1573164713714-d95e436ab8d6?q=80&w=2069&auto=format&fit=crop",
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
                Box(modifier = Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.4f),
                            GradientStart.copy(alpha = 0.7f),
                            GradientEnd.copy(alpha = 0.95f)
                        )
                    )
                ))
                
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
                            "Communications",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White,
                            modifier = Modifier.weight(1f)
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { showNewChatSheet = true }) {
                                Icon(Icons.Default.AddCircleOutline, "New Chat", tint = Color.White)
                            }
                        }
                    }
                    Text(
                        "Internal messaging & chat channels",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.7f),
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }

            Box(modifier = Modifier.weight(1f).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))) {
                if (channels.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.Forum, null, modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
                            Text("No channels yet", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("Create a channel to start messaging", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(top = 12.dp, bottom = paddingValues.calculateBottomPadding() + 80.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(channels, key = { it.id }) { channel ->
                            val currentUid by vm.userId.collectAsState()
                            val safeUid = currentUid?.takeIf { it.isNotBlank() } ?: ""

                            val displayName = if (channel.type == "DIRECT" && safeUid.isNotBlank()) {
                                val otherId = channel.memberIds.find { it != safeUid }
                                if (otherId != null && otherId != safeUid) {
                                    users.find { it.id == otherId }?.displayName ?: channel.name
                                } else {
                                    users.find { it.id == safeUid }?.displayName ?: channel.name
                                }
                            } else if (channel.type == "DIRECT") {
                                val otherId = channel.memberIds.find { it != safeUid }
                                users.find { it.id == otherId }?.displayName ?: channel.name
                            } else {
                                channel.name
                            }

                            var showDeleteDialog by remember { mutableStateOf(false) }

                            if (showDeleteDialog) {
                                AlertDialog(
                                    onDismissRequest = { showDeleteDialog = false },
                                    icon = {
                                        Icon(
                                            Icons.Default.Delete,
                                            null,
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    },
                                    title = { Text("Delete Conversation") },
                                    text = {
                                        Text(
                                            "\"$displayName\" will be deleted for everyone. This cannot be undone."
                                        )
                                    },
                                    confirmButton = {
                                        TextButton(
                                            onClick = {
                                                vm.deleteConversation(channel.id)
                                                showDeleteDialog = false
                                            },
                                            colors = ButtonDefaults.textButtonColors(
                                                contentColor = MaterialTheme.colorScheme.error
                                            )
                                        ) {
                                            Text("Delete", fontWeight = FontWeight.Bold)
                                        }
                                    },
                                    dismissButton = {
                                        TextButton(onClick = { showDeleteDialog = false }) {
                                            Text("Cancel")
                                        }
                                    }
                                )
                            }

                            ChannelItem(
                                channel = channel,
                                displayName = displayName,
                                onClick = {
                                    vm.markRead(channel.id)
                                    onChannelClick(channel.id, displayName)
                                },
                                onLongPress = { showDeleteDialog = true }
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChannelItem(channel: Channel, displayName: String, onClick: () -> Unit, onLongPress: () -> Unit = {}) {
    val sdf = SimpleDateFormat("h:mm a", Locale.getDefault())
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(2.dp),
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongPress
            )
    ) {
        Row(
            modifier = Modifier.padding(16.dp), 
            verticalAlignment = Alignment.CenterVertically, 
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Premium Avatar
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .background(EAPrimary.copy(alpha = 0.12f), CircleShape)
                    .border(1.dp, EAPrimary.copy(alpha = 0.1f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (channel.type == "DIRECT") {
                    Text(
                        displayName.take(1).uppercase(), 
                        style = MaterialTheme.typography.titleLarge, 
                        color = EAPrimary,
                        fontWeight = FontWeight.Bold
                    )
                } else {
                    Icon(Icons.Default.Groups, null, tint = EAPrimary, modifier = Modifier.size(28.dp))
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically, 
                    horizontalArrangement = Arrangement.SpaceBetween, 
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = displayName, 
                        style = MaterialTheme.typography.bodyLarge, 
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (channel.lastMessageAt > 0L) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = sdf.format(Date(channel.lastMessageAt)), 
                            style = MaterialTheme.typography.labelSmall, 
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    if (channel.type == "DIRECT") "Private Conversation" else "${channel.memberIds.size} Members", 
                    style = MaterialTheme.typography.labelMedium, 
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
            }
            
            Icon(
                Icons.Default.ChevronRight,
                null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(channelId: String, channelName: String, onBack: () -> Unit, vm: MessagesViewModel = hiltViewModel()) {
    val messages by vm.getMessagesForChannel(channelId).collectAsState(initial = emptyList())
    val users by vm.users.collectAsState()
    val channels by vm.channels.collectAsState()
    val currentUserId by vm.userId.collectAsState()
    val currentUserName by vm.userName.collectAsState()
    val readByMap by vm.readByMap.collectAsState()
    var messageText by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    // readBy entries for THIS channel: { userId -> lastReadTimestamp }
    val channelReadBy = readByMap[channelId] ?: emptyMap()

    val userNameMap = remember(users, currentUserId, currentUserName) { 
        users.associate { it.id to it.displayName }.toMutableMap().apply {
            currentUserId?.let { uid ->
                currentUserName?.let { name -> put(uid, name) }
            }
        }
    }

    val displayTitle = remember(channelName, users, channels, currentUserId) {
        val channel = channels.find { it.id == channelId }
        if (channel?.type == "DIRECT") {
            val safeUid = currentUserId ?: ""
            val otherId = channel.memberIds.find { it != safeUid }
            if (otherId != null && otherId != safeUid) {
                userNameMap[otherId] ?: channel?.name ?: channelName
            } else {
                channel?.name ?: channelName
            }
        } else {
            channel?.name ?: channelName
        }
    }

    // Register this channel as "active" so notifications are suppressed while the user is here.
    // DisposableEffect ensures we clear it when the screen leaves composition.
    DisposableEffect(channelId) {
        vm.setActiveChannel(channelId)
        vm.listenToChannel(channelId)
        onDispose {
            vm.setActiveChannel(null)
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }

    val currentChannel = channels.find { it.id == channelId }
    val userRole by vm.userRole.collectAsState()
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showGroupInfoDialog by remember { mutableStateOf(false) }
    var addMemberInput by remember { mutableStateOf("") }
    var isEditingGroupName by remember { mutableStateOf(false) }
    var groupNameEditInput by remember { mutableStateOf("") }

    // Track whether this channel was ever present in the channels list (so we can
    // distinguish "initial load not yet complete" from "kicked and channel removed").
    val safeCurrentUserId = currentUserId ?: ""
    val hadChannelRef = remember { mutableStateOf(false) }
    LaunchedEffect(channels, safeCurrentUserId) {
        val ch = channels.find { it.id == channelId }
        if (ch != null) {
            hadChannelRef.value = true
            // Also handle the edge case where the local Room DB hasn't been cleaned
            // yet and the channel still exists but user is no longer a member.
            if (ch.type == "GROUP" && safeCurrentUserId.isNotBlank() &&
                !ch.memberIds.contains(safeCurrentUserId)) {
                onBack()
            }
        } else if (hadChannelRef.value) {
            // Channel disappeared from the list after being present — user was kicked.
            // (Firestore REMOVED event → permanentDelete in Room → channel gone)
            onBack()
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            icon = { Icon(Icons.Default.DeleteForever, null, tint = EAError) },
            title = { Text("Delete Conversation?") },
            text = { Text("This will permanently delete this conversation and all chat history for all participants.") },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteDialog = false
                        vm.deleteConversation(channelId)
                        onBack()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = EAError)
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { showDeleteDialog = false }) { Text("Cancel") } }
        )
    }

    if (showGroupInfoDialog && currentChannel != null) {
        val currentUserObj = users.find { it.id == currentUserId }
        val channelAdminsMap by vm.channelAdmins.collectAsState()
        val gcAdmins = channelAdminsMap[channelId] ?: emptySet()

        val cleanCreator = currentChannel.createdBy.trim().lowercase()
        val cleanUid = (currentUserId ?: "").trim().lowercase()
        val cleanEmail = (currentUserObj?.email ?: "").trim().lowercase()

        val isGroupAdmin = gcAdmins.contains(cleanUid) || gcAdmins.contains(cleanEmail) ||
                           (gcAdmins.isEmpty() && cleanCreator.isNotBlank() && (cleanCreator == cleanUid || cleanCreator == cleanEmail))
        val memberUsers = currentChannel.memberIds.mapNotNull { mId -> users.find { it.id == mId } }

        AlertDialog(
            onDismissRequest = { 
                showGroupInfoDialog = false 
                isEditingGroupName = false
            },
            icon = { Icon(Icons.Default.Groups, null, tint = EAPrimary) },
            title = {
                if (isEditingGroupName && isGroupAdmin) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedTextField(
                            value = groupNameEditInput,
                            onValueChange = { groupNameEditInput = it },
                            label = { Text("Group Chat Name") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        )
                        IconButton(
                            onClick = {
                                if (groupNameEditInput.isNotBlank()) {
                                    vm.updateGroupName(channelId, groupNameEditInput)
                                    isEditingGroupName = false
                                }
                            },
                            enabled = groupNameEditInput.isNotBlank()
                        ) {
                            Icon(Icons.Default.Check, "Save", tint = EAPrimary)
                        }
                        IconButton(
                            onClick = {
                                isEditingGroupName = false
                            }
                        ) {
                            Icon(Icons.Default.Close, "Cancel", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(currentChannel.name, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        if (isGroupAdmin) {
                            IconButton(
                                onClick = { 
                                    groupNameEditInput = currentChannel.name
                                    isEditingGroupName = true 
                                },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Default.Edit, "Edit Group Name", tint = EAPrimary, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (!currentChannel.description.isNullOrBlank()) {
                        Text(currentChannel.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text("Group Members (${currentChannel.memberIds.size}):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    
                    Column(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        memberUsers.forEach { member ->
                            val isMe = member.id == currentUserId
                            val mUid = member.id.trim().lowercase()
                            val mEmail = member.email.trim().lowercase()
                            val isMemberCreator = cleanCreator.isNotBlank() && (cleanCreator == mUid || cleanCreator == mEmail)
                            val isMemberAdmin = gcAdmins.contains(mUid) || gcAdmins.contains(mEmail) ||
                                                (gcAdmins.isEmpty() && isMemberCreator)

                            Card(
                                shape = RoundedCornerShape(12.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier.size(32.dp).background(EAPrimary.copy(alpha = 0.15f), CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            member.displayName.take(1).uppercase(),
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = EAPrimary
                                        )
                                    }

                                    Column(modifier = Modifier.weight(1f)) {
                                        if (isMemberAdmin) {
                                            Surface(
                                                shape = RoundedCornerShape(4.dp),
                                                color = if (isMemberCreator && isMemberAdmin) EAPrimary.copy(alpha = 0.2f) else EASecondary.copy(alpha = 0.2f),
                                                modifier = Modifier.padding(bottom = 2.dp)
                                            ) {
                                                Text(
                                                    if (isMemberCreator && isMemberAdmin) "CREATOR / ADMIN" else "ADMIN",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                                    color = if (isMemberCreator && isMemberAdmin) EAPrimary else EASecondary,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                                )
                                            }
                                        }
                                        Text(
                                            text = member.displayName + if (isMe) " (You)" else "",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = member.email,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    if (isGroupAdmin && !isMe) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            // Promote / Demote Button
                                            if (!isMemberAdmin) {
                                                IconButton(
                                                    onClick = { vm.promoteMemberToAdmin(channelId, member) },
                                                    modifier = Modifier.size(30.dp)
                                                ) {
                                                    Icon(Icons.Default.VerifiedUser, "Promote to Admin", tint = EAPrimary, modifier = Modifier.size(18.dp))
                                                }
                                            } else {
                                                IconButton(
                                                    onClick = { vm.demoteAdminToUser(channelId, member) },
                                                    modifier = Modifier.size(30.dp)
                                                ) {
                                                    Icon(Icons.Default.RemoveCircleOutline, "Demote to User", tint = EASecondary, modifier = Modifier.size(18.dp))
                                                }
                                            }

                                            // Kick Member Button
                                            IconButton(
                                                onClick = { vm.kickMemberFromGroup(channelId, member) },
                                                modifier = Modifier.size(30.dp)
                                            ) {
                                                Icon(Icons.Default.PersonRemove, "Kick Member", tint = EAError, modifier = Modifier.size(18.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider()

                    Text("Add Team Member:", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = addMemberInput,
                            onValueChange = { addMemberInput = it },
                            label = { Text("Member Email") },
                            placeholder = { Text("email@example.com") },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            singleLine = true
                        )
                        Button(
                            onClick = {
                                vm.addMemberToGroup(channelId, addMemberInput)
                                addMemberInput = ""
                            },
                            enabled = addMemberInput.contains("@") && addMemberInput.contains("."),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = EAPrimary)
                        ) {
                            Text("Add")
                        }
                    }

                    HorizontalDivider()

                    // Leave Group Chat Button
                    OutlinedButton(
                        onClick = {
                            showGroupInfoDialog = false
                            vm.leaveGroupChannel(channelId) {
                                onBack()
                            }
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = EAError),
                        border = BorderStroke(1.dp, EAError.copy(alpha = 0.5f)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ExitToApp, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Leave Group Chat", fontWeight = FontWeight.Bold)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showGroupInfoDialog = false }) { Text("Close") }
            }
        )
    }

    Scaffold(
        topBar = { 
            TopAppBar(
                title = { 
                    Column {
                        Text(
                            text = displayTitle, 
                            style = MaterialTheme.typography.titleMedium, 
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                        if (currentChannel?.type == "GROUP") {
                            Text(
                                text = "${currentChannel.memberIds.size} Members • Group Chat", 
                                style = MaterialTheme.typography.labelSmall, 
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
                actions = {
                    if (currentChannel?.type == "GROUP") {
                        IconButton(onClick = { showGroupInfoDialog = true }) {
                            Icon(Icons.Default.Group, "Group Info", tint = EAPrimary)
                        }
                    }
                    IconButton(onClick = { showDeleteDialog = true }) {
                        Icon(Icons.Default.DeleteOutline, "Delete Conversation", tint = EAError)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            ) 
        },
        bottomBar = {
            // A user is considered a valid member if:
            // - The channel is DIRECT (no membership to check), OR
            // - The channel still exists in the list AND their id is in memberIds.
            // If currentChannel is null AND hadChannelRef is true, the user was kicked
            // (channel removed from Room via permanentDelete after Firestore REMOVED event).
            val isCurrentUserMember = currentChannel != null &&
                (currentChannel.type != "GROUP" ||
                    currentChannel.memberIds.contains(safeCurrentUserId))

            Surface(
                tonalElevation = 8.dp,
                shadowElevation = 16.dp,
                color = MaterialTheme.colorScheme.surface
            ) {
                if (!isCurrentUserMember) {
                    // Removed banner — replaces the input bar entirely
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 14.dp)
                            .navigationBarsPadding(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            Icons.Default.Block,
                            contentDescription = null,
                            tint = EAError,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "You've been removed from this group.",
                            style = MaterialTheme.typography.bodySmall,
                            color = EAError,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                } else {
                    // Normal message input
                    Row(
                        modifier = Modifier
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                            .navigationBarsPadding()
                            .imePadding(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedTextField(
                            value = messageText,
                            onValueChange = { messageText = it },
                            placeholder = { Text("Type a message...", style = MaterialTheme.typography.bodyMedium) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(28.dp),
                            maxLines = 4,
                            colors = OutlinedTextFieldDefaults.colors(
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                unfocusedBorderColor = Color.Transparent,
                                focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
                            )
                        )

                        FloatingActionButton(
                            onClick = {
                                if (messageText.isNotBlank()) {
                                    vm.sendMessage(channelId, messageText)
                                    messageText = ""
                                }
                            },
                            shape = CircleShape,
                            containerColor = if (messageText.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = if (messageText.isNotBlank()) Color.White else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                            elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp),
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, null, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
    ) { padding ->
        Box(modifier = Modifier.padding(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding()).fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f))) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (messages.isEmpty()) {
                    item { 
                        Box(Modifier.fillParentMaxSize(), Alignment.Center) { 
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Default.ChatBubbleOutline, null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
                                Text("No messages yet. Say hello! 👋", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) 
                            }
                        } 
                    }
                } else {
                    items(messages, key = { it.id }) { msg ->
                        val isMe = msg.senderId == currentUserId
                        val latestName = userNameMap[msg.senderId] ?: msg.senderName
                        var showDeleteDialog by remember { mutableStateOf(false) }

                        // A message is "seen" when any OTHER participant's readBy timestamp
                        // is >= this message's createdAt.  This is computed from the channel
                        // document — no individual message updates needed.
                        val isSeen = remember(channelReadBy, currentUserId, msg.createdAt) {
                            channelReadBy.any { (uid, ts) ->
                                uid != currentUserId && ts >= msg.createdAt
                            }
                        }

                        // For group chats: collect display names of all members (excluding
                        // the sender) whose readBy timestamp covers this message.
                        val seenByNames = remember(channelReadBy, currentUserId, msg.createdAt, userNameMap, currentChannel) {
                            if (currentChannel?.type == "GROUP") {
                                channelReadBy.mapNotNull { (uid, ts) ->
                                    if (uid != currentUserId && ts >= msg.createdAt) {
                                        userNameMap[uid] ?: uid
                                    } else null
                                }
                            } else emptyList()
                        }

                        if (showDeleteDialog) {
                            AlertDialog(
                                onDismissRequest = { showDeleteDialog = false },
                                icon = { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) },
                                title = { Text("Delete Message") },
                                text = { Text("This message will be removed for everyone in the conversation.") },
                                confirmButton = {
                                    TextButton(
                                        onClick = {
                                            vm.deleteMessage(msg.id)
                                            showDeleteDialog = false
                                        },
                                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                                    ) { Text("Delete", fontWeight = FontWeight.Bold) }
                                },
                                dismissButton = {
                                    TextButton(onClick = { showDeleteDialog = false }) { Text("Cancel") }
                                }
                            )
                        }

                        MessageBubble(
                            msg = msg,
                            isMe = isMe,
                            isSeen = isSeen,
                            seenByNames = seenByNames,
                            senderDisplayName = latestName,
                            onLongPress = if (isMe) { { showDeleteDialog = true } } else null
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageBubble(
    msg: Message,
    isMe: Boolean,
    senderDisplayName: String,
    isSeen: Boolean = false,
    seenByNames: List<String> = emptyList(),
    onLongPress: (() -> Unit)? = null
) {
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isMe) Arrangement.End else Arrangement.Start
    ) {
        if (!isMe) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .background(EASecondary.copy(alpha = 0.15f), CircleShape)
                    .border(1.dp, EASecondary.copy(alpha = 0.1f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    senderDisplayName.take(1).uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = EASecondary,
                    fontWeight = FontWeight.ExtraBold
                )
            }
            Spacer(Modifier.width(8.dp))
        }

        Column(horizontalAlignment = if (isMe) Alignment.End else Alignment.Start) {
            if (!isMe) {
                Text(
                    senderDisplayName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
                    fontWeight = FontWeight.Bold
                )
            }

            Surface(
                color = if (isMe) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(
                    topStart = 20.dp,
                    topEnd = 20.dp,
                    bottomStart = if (isMe) 20.dp else 4.dp,
                    bottomEnd = if (isMe) 4.dp else 20.dp
                ),
                shadowElevation = 1.dp,
                border = if (isMe) null else BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                modifier = Modifier.combinedClickable(
                    onClick = {},
                    onLongClick = if (onLongPress != null) {{
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongPress()
                    }} else null
                )
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp).widthIn(max = 260.dp)) {
                    Text(
                        msg.content,
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (isMe) Color.White else MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // Timestamp row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(top = 3.dp, start = if (isMe) 0.dp else 4.dp, end = if (isMe) 4.dp else 0.dp)
            ) {
                Text(
                    SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(msg.createdAt)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                )

                if (isMe) {
                    // Group chat: show named seen list; Direct chat: simple Seen/Sent
                    if (seenByNames.isNotEmpty()) {
                        // Already handled below — keep tick consistent
                        Text(
                            "✓✓",
                            style = MaterialTheme.typography.labelSmall,
                            color = EASuccess,
                            fontWeight = FontWeight.Bold
                        )
                    } else if (isSeen) {
                        Text(
                            "Seen ✓✓",
                            style = MaterialTheme.typography.labelSmall,
                            color = EASuccess,
                            fontWeight = FontWeight.Bold
                        )
                    } else {
                        Text(
                            "Sent ✓",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        )
                    }
                }
            }

            // Group chat "Seen by" list — shown only for the sender's own messages
            if (isMe && seenByNames.isNotEmpty()) {
                val displayNames = if (seenByNames.size <= 3) {
                    seenByNames.joinToString(", ")
                } else {
                    // Show first 3 names then "+N more"
                    seenByNames.take(3).joinToString(", ") + " +${seenByNames.size - 3} more"
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier
                        .padding(top = 2.dp, end = 4.dp)
                        .widthIn(max = 260.dp)
                ) {
                    Icon(
                        Icons.Default.DoneAll,
                        contentDescription = null,
                        tint = EASuccess,
                        modifier = Modifier.size(11.dp)
                    )
                    Text(
                        "Seen by $displayNames",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = EASuccess,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

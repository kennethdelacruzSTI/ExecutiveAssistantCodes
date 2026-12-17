package com.example.eaexecutiveassistant.core.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.eaexecutiveassistant.core.data.local.dao.MessageDao
import com.example.eaexecutiveassistant.core.data.local.entity.MessageEntity
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class EAFirebaseMessagingService : FirebaseMessagingService() {

    @Inject lateinit var messageDao: MessageDao
    @Inject lateinit var prefs: EAPreferences
    @Inject lateinit var firestore: FirebaseFirestore
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        const val CHANNEL_ID = "ea_notifications"
        const val CHANNEL_NAME = "EA Notifications"

        fun createNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Deadline alerts, reminders, and message notifications"
                    enableVibration(true)
                }
                val manager = context.getSystemService(NotificationManager::class.java)
                manager.createNotificationChannel(channel)
            }
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        
        // Handle data payload for real-time message sync
        val type = remoteMessage.data["type"]
        if (type == "MESSAGE") {
            val msgId = remoteMessage.data["id"]
            val channelId = remoteMessage.data["channelId"]
            val senderId = remoteMessage.data["senderId"]
            val senderName = remoteMessage.data["senderName"]
            val content = remoteMessage.data["content"]
            val createdAt = remoteMessage.data["createdAt"]?.toLongOrNull() ?: System.currentTimeMillis()

            if (msgId != null && channelId != null && content != null) {
                serviceScope.launch {
                    messageDao.insertMessage(
                        MessageEntity(
                            id = msgId,
                            channelId = channelId,
                            senderId = senderId ?: "",
                            senderName = senderName ?: "",
                            content = content,
                            createdAt = createdAt,
                            lastSynced = System.currentTimeMillis()
                        )
                    )
                }
            }
        }

        val title = remoteMessage.notification?.title ?: remoteMessage.data["title"] ?: "EA Notification"
        val body = remoteMessage.notification?.body ?: remoteMessage.data["body"] ?: ""
        val targetScreen = remoteMessage.data["targetScreen"] ?: remoteMessage.data["target_screen"]
        val targetId = remoteMessage.data["targetId"] ?: remoteMessage.data["channelId"] ?: remoteMessage.data["taskId"] ?: remoteMessage.data["eventId"] ?: remoteMessage.data["documentId"]
        val targetName = remoteMessage.data["targetName"]

        if (title.isNotBlank() || body.isNotBlank()) {
            NotificationHelper.sendNotification(
                context = this,
                title = title,
                body = body,
                targetScreen = targetScreen,
                targetId = targetId,
                targetName = targetName
            )
        }
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        serviceScope.launch {
            val uid = prefs.userId.firstOrNull() ?: ""
            if (uid.isNotBlank()) {
                try {
                    firestore.collection("users").document(uid).update("fcmToken", token)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }
}

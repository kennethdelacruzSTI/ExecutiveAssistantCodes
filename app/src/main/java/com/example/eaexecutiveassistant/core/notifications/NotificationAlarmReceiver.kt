package com.example.eaexecutiveassistant.core.notifications

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.google.firebase.firestore.FirebaseFirestore
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import javax.inject.Inject

@AndroidEntryPoint
class NotificationAlarmReceiver : BroadcastReceiver() {

    @Inject lateinit var prefs: EAPreferences
    @Inject lateinit var firestore: FirebaseFirestore
    @Inject lateinit var globalNotificationManager: GlobalNotificationManager

    companion object {
        const val ALARM_ACTION = "com.example.eaexecutiveassistant.CHECK_NOTIFICATIONS"
        const val ALARM_INTERVAL_MS = 60000L // Check every 60 seconds when closed

        fun scheduleAlarm(context: Context) {
            try {
                val intent = Intent(context, NotificationAlarmReceiver::class.java).apply {
                    action = ALARM_ACTION
                }
                val pendingIntent = PendingIntent.getBroadcast(
                    context, 1001, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                val triggerAt = System.currentTimeMillis() + ALARM_INTERVAL_MS

                alarmManager.setInexactRepeating(
                    AlarmManager.RTC_WAKEUP,
                    triggerAt,
                    ALARM_INTERVAL_MS,
                    pendingIntent
                )
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val uid = prefs.userId.firstOrNull() ?: ""
                val email = prefs.userEmail.firstOrNull() ?: ""
                if (uid.isNotBlank()) {
                    // 1. Check unread push notifications
                    try {
                        val snap = firestore.collection("notifications")
                            .whereEqualTo("recipientId", uid)
                            .whereEqualTo("isRead", false)
                            .get().await()

                        for (doc in snap.documents) {
                            try {
                                val title = doc.getString("title") ?: "EA Notification"
                                val body = doc.getString("body") ?: ""
                                if (title.isNotBlank() || body.isNotBlank()) {
                                    NotificationHelper.sendNotification(context, title, body)
                                }
                                firestore.collection("notifications").document(doc.id).update("isRead", true).await()
                            } catch (e: Exception) {
                                e.printStackTrace()
                            }
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }

                    // 2. Check Event Start and Event End notifications
                    try {
                        globalNotificationManager.checkEventStartAndEnd(uid, email)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                pendingResult.finish()
            }
        }
    }
}

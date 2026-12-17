package com.example.eaexecutiveassistant.core.notifications

import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object FCMNotificationSender {

    private const val FCM_SERVER_KEY = "BKLM_XLutv9b3k7-bANDbsg8YFIBQRf4Jzhwl9yLFYhclygMXkac879Zlq01RZWs7viilN2qVef3Fx8uHkEHRmU"

    suspend fun sendNotificationToUser(
        firestore: FirebaseFirestore,
        recipientUserId: String,
        title: String,
        body: String,
        dataPayload: Map<String, String> = emptyMap()
    ) {
        withContext(Dispatchers.IO) {
            try {
                val userDoc = firestore.collection("users").document(recipientUserId).get().await()
                val fcmToken = userDoc.getString("fcmToken")
                if (fcmToken.isNullOrBlank()) return@withContext

                sendNotificationToToken(fcmToken, title, body, dataPayload)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private suspend fun sendNotificationToToken(
        fcmToken: String,
        title: String,
        body: String,
        dataPayload: Map<String, String> = emptyMap()
    ) {
        withContext(Dispatchers.IO) {
            try {
                val json = JSONObject().apply {
                    put("to", fcmToken)
                    put("priority", "high")
                    put("notification", JSONObject().apply {
                        put("title", title)
                        put("body", body)
                        put("sound", "default")
                    })
                    put("data", JSONObject().apply {
                        put("title", title)
                        put("body", body)
                        dataPayload.forEach { (k, v) -> put(k, v) }
                    })
                }

                val url = URL("https://fcm.googleapis.com/fcm/send")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("Authorization", "key=$FCM_SERVER_KEY")
                conn.doOutput = true
                conn.outputStream.use { os ->
                    os.write(json.toString().toByteArray(Charsets.UTF_8))
                }
                val responseCode = conn.responseCode
                conn.disconnect()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
}

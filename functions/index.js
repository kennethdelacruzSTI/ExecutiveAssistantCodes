const functions = require("firebase-functions");
const admin = require("firebase-admin");
admin.initializeApp();

/**
 * 1. REAL-TIME CHAT MESSAGE PUSH NOTIFICATIONS
 * Triggers automatically when a new document is added to the "messages" collection.
 * Delivers FCM v1 high-priority notification to Google Play Services on recipient devices.
 */
exports.sendPushOnMessage = functions.firestore
  .document("messages/{messageId}")
  .onCreate(async (snapshot) => {
    const msg = snapshot.data();
    if (!msg || !msg.channelId || !msg.senderId) return null;

    try {
      const channelSnap = await admin.firestore().collection("channels").doc(msg.channelId).get();
      if (!channelSnap.exists) return null;

      const memberIds = channelSnap.data()?.memberIds || [];
      const senderName = msg.senderName || "Executive Assistant";
      const content = msg.content || "New message received";

      for (const memberId of memberIds) {
        if (memberId !== msg.senderId) {
          const userSnap = await admin.firestore().collection("users").doc(memberId).get();
          const fcmToken = userSnap.data()?.fcmToken;

          if (fcmToken) {
            await admin.messaging().send({
              token: fcmToken,
              notification: {
                title: `New message from ${senderName}`,
                body: content
              },
              data: {
                type: "MESSAGE",
                id: snapshot.id,
                channelId: msg.channelId,
                senderId: msg.senderId
              },
              android: {
                priority: "high",
                notification: {
                  sound: "default",
                  channelId: "ea_notifications"
                }
              }
            });
          }
        }
      }
    } catch (e) {
      console.error("Error sending message push notification:", e);
    }
    return null;
  });

/**
 * 2. REAL-TIME TASK ASSIGNMENT PUSH NOTIFICATIONS
 * Triggers automatically when a new task is assigned in the "tasks" collection.
 */
exports.sendPushOnTaskAssigned = functions.firestore
  .document("tasks/{taskId}")
  .onCreate(async (snapshot) => {
    const task = snapshot.data();
    if (!task || !task.assignedTo || task.assignedTo === task.assignedBy) return null;

    try {
      const recipientSnap = await admin.firestore().collection("users").doc(task.assignedTo).get();
      const fcmToken = recipientSnap.data()?.fcmToken;

      if (fcmToken) {
        await admin.messaging().send({
          token: fcmToken,
          notification: {
            title: `New Task Assigned: ${task.title || "Task"}`,
            body: `Priority: ${task.priority || "NORMAL"} | Assigned to you`
          },
          data: {
            type: "TASK",
            id: snapshot.id
          },
          android: {
            priority: "high",
            notification: {
              sound: "default",
              channelId: "ea_notifications"
            }
          }
        });
      }
    } catch (e) {
      console.error("Error sending task push notification:", e);
    }
    return null;
  });

/**
 * 3. REAL-TIME CALENDAR EVENT PUSH NOTIFICATIONS
 * Triggers automatically when a new calendar event is created in "events" collection.
 */
exports.sendPushOnCalendarEvent = functions.firestore
  .document("events/{eventId}")
  .onCreate(async (snapshot) => {
    const event = snapshot.data();
    if (!event || !event.attendees || !Array.isArray(event.attendees)) return null;

    try {
      const attendees = event.attendees;
      const title = event.title || "Calendar Event";
      const location = event.location || "Virtual / Office";

      for (const recipientId of attendees) {
        if (recipientId !== event.createdBy) {
          const userSnap = await admin.firestore().collection("users").doc(recipientId).get();
          const fcmToken = userSnap.data()?.fcmToken;

          if (fcmToken) {
            await admin.messaging().send({
              token: fcmToken,
              notification: {
                title: `Calendar Event: ${title}`,
                body: `Location: ${location}`
              },
              data: {
                type: "CALENDAR",
                id: snapshot.id
              },
              android: {
                priority: "high",
                notification: {
                  sound: "default",
                  channelId: "ea_notifications"
                }
              }
            });
          }
        }
      }
    } catch (e) {
      console.error("Error sending calendar push notification:", e);
    }
    return null;
  });

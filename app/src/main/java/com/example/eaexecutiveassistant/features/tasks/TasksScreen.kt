package com.example.eaexecutiveassistant.features.tasks

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import com.example.eaexecutiveassistant.core.data.local.dao.ChannelDao
import com.example.eaexecutiveassistant.core.data.local.dao.TaskDao
import com.example.eaexecutiveassistant.core.data.local.dao.UserDao
import com.example.eaexecutiveassistant.core.data.local.entity.TaskEntity
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.example.eaexecutiveassistant.core.data.repository.GoogleDriveRepository
import com.example.eaexecutiveassistant.core.domain.model.*
import com.example.eaexecutiveassistant.core.sync.SyncManager
import com.example.eaexecutiveassistant.theme.*
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.api.services.drive.DriveScopes
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.Filter
import com.google.firebase.storage.FirebaseStorage
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*
import javax.inject.Inject

fun extractDriveId(url: String): String? {
    val fileDMatch = Regex("/file/d/([a-zA-Z0-9_-]+)").find(url)
    if (fileDMatch != null) return fileDMatch.groupValues[1]

    val idParamMatch = Regex("[?&]id=([a-zA-Z0-9_-]+)").find(url)
    if (idParamMatch != null) return idParamMatch.groupValues[1]

    val lh3Match = Regex("lh3\\.googleusercontent\\.com/d/([a-zA-Z0-9_-]+)").find(url)
    if (lh3Match != null) return lh3Match.groupValues[1]

    return null
}

/**
 * Helper function to format proof image models for Coil AsyncImage.
 * Handles local file paths, Base64 data URLs, and Google Drive URLs (converting them to direct CDN image URLs).
 */
fun formatProofImageModel(urlOrPath: Any?): Any? {
    if (urlOrPath == null) return null
    if (urlOrPath is String) {
        if (urlOrPath.isBlank()) return null
        if (urlOrPath.startsWith("/")) return File(urlOrPath)
        if (urlOrPath.startsWith("data:image")) {
            return try {
                val base64Data = urlOrPath.substringAfter("base64,")
                android.util.Base64.decode(base64Data, android.util.Base64.DEFAULT)
            } catch (e: Exception) {
                urlOrPath
            }
        }
        val driveId = extractDriveId(urlOrPath)
        if (driveId != null) {
            return "https://lh3.googleusercontent.com/d/$driveId"
        }
        return urlOrPath
    }
    return urlOrPath
}

fun uriToBase64DataUrl(context: Context, uri: Uri): String? {
    return try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val bitmap = android.graphics.BitmapFactory.decodeStream(input) ?: return null
            val maxDimension = 800
            val scale = Math.min(1.0f, maxDimension.toFloat() / Math.max(bitmap.width, bitmap.height))
            val scaledBitmap = if (scale < 1.0f) {
                android.graphics.Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * scale).toInt(),
                    (bitmap.height * scale).toInt(),
                    true
                )
            } else bitmap

            val outputStream = java.io.ByteArrayOutputStream()
            scaledBitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, outputStream)
            val byteArray = outputStream.toByteArray()
            "data:image/jpeg;base64," + android.util.Base64.encodeToString(byteArray, android.util.Base64.NO_WRAP)
        }
    } catch (e: Exception) {
        e.printStackTrace()
        null
    }
}

suspend fun uploadTaskProofOfAccomplishment(
    taskId: String,
    imageUri: Uri
): Result<String> {
    return try {
        // Storage Reference: gs://ea-assistant-e6e84.firebasestorage.app/task_proofs/{taskId}.jpg
        val storageRef = FirebaseStorage.getInstance("gs://ea-assistant-e6e84.firebasestorage.app")
            .reference
            .child("task_proofs/$taskId.jpg")

        storageRef.putFile(imageUri).await()
        val downloadUrl = storageRef.downloadUrl.await().toString()

        val updates = mapOf(
            "proofImageUrl" to downloadUrl,
            "updatedAt" to System.currentTimeMillis()
        )

        FirebaseFirestore.getInstance()
            .collection("tasks")
            .document(taskId)
            .update(updates)
            .await()

        Result.success(downloadUrl)
    } catch (e: Exception) {
        Result.failure(e)
    }
}

@HiltViewModel
class TasksViewModel @Inject constructor(
    private val dao: TaskDao,
    private val userDao: UserDao,
    private val prefs: EAPreferences,
    private val firestore: FirebaseFirestore,
    private val syncManager: SyncManager,
    private val driveRepo: GoogleDriveRepository,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: Context
) : ViewModel() {
    val userId = prefs.userId.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val userEmail = prefs.userEmail.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val userRole = prefs.userRole.stateIn(viewModelScope, SharingStarted.Eagerly, "USER")
    val fieldLabelsJson = prefs.fieldLabels.stateIn(viewModelScope, SharingStarted.Eagerly, "{}")

    fun refresh() {
        syncManager.triggerImmediateSync()
    }

    private val _filter = MutableStateFlow("ALL") // ALL, URGENT, HIGH, MY_TASKS, OVERDUE
    val filter = _filter.asStateFlow()

    fun setFilter(f: String) { _filter.value = f }

    private val _selectedPeriod = MutableStateFlow("ALL") // ALL, DAILY, WEEKLY, MONTHLY, YEARLY
    val selectedPeriod = _selectedPeriod.asStateFlow()

    fun setPeriodFilter(p: String) { _selectedPeriod.value = p }

    // For past due note requirement
    var taskPendingNote by mutableStateOf<Task?>(null)
    var pastDueNoteInput by mutableStateOf("")

    val allTasks = combine(dao.getAllTasks(), userDao.getAllUsers(), userId, userEmail, userRole) { tasks, activeUsers, uid, uemail, urole ->
        val safeUid = (uid ?: "").trim().lowercase()
        val safeEmail = (uemail ?: "").trim().lowercase()
        val fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
        val fbUid = (fbUser?.uid ?: "").trim().lowercase()
        val fbEmail = (fbUser?.email ?: "").trim().lowercase()
        val myEmails = setOfNotNull(safeEmail.ifBlank { null }, fbEmail.ifBlank { null })
        val myUids = setOfNotNull(safeUid.ifBlank { null }, fbUid.ifBlank { null })

        val activeUserTokens = activeUsers.flatMap { user ->
            listOfNotNull(
                user.id.trim().lowercase().ifBlank { null },
                user.email.trim().lowercase().ifBlank { null },
                user.displayName.trim().lowercase().ifBlank { null }
            )
        }.toSet()

        tasks.map { it.toDomain() }.filter { task ->
            val creator = task.assignedBy.trim().lowercase()
            val targetTokens = (task.assignedTo ?: "").split(",", ";", " ")
                .map { it.trim().lowercase() }
                .filter { it.isNotBlank() }

            val isCreator = creator.isNotBlank() && (myUids.contains(creator) || myEmails.contains(creator))
            val isTarget = targetTokens.any { t -> myUids.contains(t) || myEmails.contains(t) }

            val isAccessible = isCreator || isTarget
            if (!isAccessible) return@filter false

            // If task was assigned to someone else (not self-assigned), check if assigned user still exists
            val isSelfAssigned = targetTokens.isEmpty() || targetTokens.any { t -> myUids.contains(t) || myEmails.contains(t) }
            if (!isSelfAssigned) {
                val hasActiveAssignee = targetTokens.any { token -> activeUserTokens.contains(token) }
                if (!hasActiveAssignee) {
                    return@filter false
                }
            }

            true
        }.sortedByDescending { it.createdAt }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val filteredTasks: StateFlow<List<Task>> = combine(allTasks, _filter, _selectedPeriod) { tasks, f, period ->
        val cal = Calendar.getInstance()
        val periodFiltered = when (period) {
            "DAILY" -> {
                val start = cal.apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
                val end = cal.apply { set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59); set(Calendar.MILLISECOND, 999) }.timeInMillis
                tasks.filter { (it.dueDate != null && it.dueDate in start..end) || (it.updatedAt in start..end) || (it.createdAt in start..end) }
            }
            "WEEKLY" -> {
                cal.firstDayOfWeek = Calendar.SUNDAY
                cal.set(Calendar.DAY_OF_WEEK, Calendar.SUNDAY)
                val start = cal.apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
                val end = System.currentTimeMillis() + 86400000L * 7
                tasks.filter { (it.dueDate != null && it.dueDate in start..end) || (it.updatedAt in start..end) || (it.createdAt in start..end) }
            }
            "MONTHLY" -> {
                val start = cal.apply { set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
                val end = cal.apply { set(Calendar.DAY_OF_MONTH, cal.getActualMaximum(Calendar.DAY_OF_MONTH)); set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59); set(Calendar.MILLISECOND, 999) }.timeInMillis
                tasks.filter { (it.dueDate != null && it.dueDate in start..end) || (it.updatedAt in start..end) || (it.createdAt in start..end) }
            }
            "YEARLY" -> {
                val start = cal.apply { set(Calendar.DAY_OF_YEAR, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
                val end = cal.apply { set(Calendar.DAY_OF_YEAR, cal.getActualMaximum(Calendar.DAY_OF_YEAR)); set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59); set(Calendar.MILLISECOND, 999) }.timeInMillis
                tasks.filter { (it.dueDate != null && it.dueDate in start..end) || (it.updatedAt in start..end) || (it.createdAt in start..end) }
            }
            else -> tasks
        }

        when (f) {
            "DONE" -> periodFiltered.filter { it.status == TaskStatus.DONE }
            "PENDING" -> periodFiltered.filter { it.status != TaskStatus.DONE && it.status != TaskStatus.CANCELLED }
            "URGENT" -> periodFiltered.filter { it.status != TaskStatus.DONE && it.priority == TaskPriority.URGENT }
            "HIGH" -> periodFiltered.filter { it.status != TaskStatus.DONE && it.priority == TaskPriority.HIGH }
            "NORMAL" -> periodFiltered.filter { it.status != TaskStatus.DONE && it.priority == TaskPriority.NORMAL }
            "LOW" -> periodFiltered.filter { it.status != TaskStatus.DONE && it.priority == TaskPriority.LOW }
            "OVERDUE" -> periodFiltered.filter { it.status != TaskStatus.DONE && it.isOverdue }
            else -> periodFiltered.filter { it.status != TaskStatus.DONE }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private var firestoreListener: ListenerRegistration? = null

    init {
        viewModelScope.launch {
            combine(userId, userEmail, userRole) { uid, email, role -> Triple(uid, email ?: "", role ?: "USER") }
                .collect { (uid, email, role) ->
                    if (!uid.isNullOrBlank()) {
                        startFirestoreListener(uid, email, role)
                    }
                }
        }
    }

    /** Real-time Firestore → Room sync for tasks */
    private fun startFirestoreListener(uid: String, email: String, role: String) {
        firestoreListener?.remove()

        firestoreListener = firestore.collection("tasks")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                viewModelScope.launch {
                    val activeRemoteIds = snapshot.documents
                        .filter { it.getBoolean("isDeleted") != true }
                        .map { it.id }.toSet()

                    reconcileLocalTaskDeletions(activeRemoteIds)

                    snapshot.documentChanges.forEach { change ->
                        val doc = change.document
                        
                        if (change.type == DocumentChange.Type.REMOVED || doc.getBoolean("isDeleted") == true) {
                            handleTaskDeleted(doc.id, doc.getString("proofImageUrl"), doc.getString("title"))
                            return@forEach
                        }

                        try {
                            val assignedTo = doc.getString("assignedTo") ?: ""
                            val assignedBy = doc.getString("assignedBy") ?: ""

                            val fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
                            val fbUid = (fbUser?.uid ?: "").trim().lowercase()
                            val fbEmail = (fbUser?.email ?: "").trim().lowercase()
                            val myEmails = setOfNotNull(email.trim().lowercase().ifBlank { null }, fbEmail.ifBlank { null })
                            val myUids = setOfNotNull(uid.trim().lowercase().ifBlank { null }, fbUid.ifBlank { null })

                            val cleanBy = assignedBy.trim().lowercase()
                            val targetTokens = assignedTo.split(",", ";", " ")
                                .map { it.trim().lowercase() }
                                .filter { it.isNotBlank() }

                            val isCreator = cleanBy.isNotBlank() && (myUids.contains(cleanBy) || myEmails.contains(cleanBy))
                            val isTarget = targetTokens.any { t -> myUids.contains(t) || myEmails.contains(t) }

                            val isAccessible = isCreator || isTarget || role.equals("ADMIN", ignoreCase = true)

                            if (isAccessible) {
                                val entity = TaskEntity(
                                    id = doc.id,
                                    title = doc.getString("title") ?: return@forEach,
                                    description = doc.getString("description"),
                                    priority = doc.getString("priority") ?: "NORMAL",
                                    status = doc.getString("status") ?: "TODO",
                                    dueDate = doc.getLong("dueDate"),
                                    assignedTo = assignedTo,
                                    assignedBy = assignedBy,
                                    isPrivate = doc.getBoolean("isPrivate") ?: false,
                                    isDeleted = false,
                                    pastDueNote = doc.getString("pastDueNote"),
                                    isReminded = doc.getBoolean("isReminded") ?: false,
                                    proofImageUrl = doc.getString("proofImageUrl"),
                                    proofNote = doc.getString("proofNote"),
                                    createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis(),
                                    updatedAt = doc.getLong("updatedAt") ?: System.currentTimeMillis(),
                                    lastSynced = System.currentTimeMillis()
                                )
                                dao.insertTask(entity)
                            } else {
                                handleTaskDeleted(doc.id, doc.getString("proofImageUrl"), doc.getString("title"))
                            }
                        } catch (e: Exception) { null }
                    }
                }
            }
    }

    private fun handleTaskDeleted(taskId: String, remoteProofUrl: String?, taskTitle: String?) {
        viewModelScope.launch(Dispatchers.IO) {
            val localTask = dao.getTaskById(taskId)
            dao.permanentDelete(taskId)

            val proofUrl = localTask?.proofImageUrl ?: remoteProofUrl
            val title = localTask?.title ?: taskTitle ?: "Task"
            val userProofDriveId = prefs.getUserProofDriveFileId(taskId)
            val cleanTitle = title.take(30).replace(Regex("[^a-zA-Z0-9_ -]"), "").trim().ifBlank { "Task" }
            val fileName = "Proof_${cleanTitle}_${taskId.take(8)}.jpg"

            try {
                driveRepo.deleteFileFromDrive(proofUrl, fileName, userProofDriveId)
                driveRepo.deleteFileFromDrive(null, "proof_$taskId.jpg", null)
            } catch (_: Exception) {}

            prefs.removeProofBackedUpToDrive(taskId)
        }
    }

    private suspend fun reconcileLocalTaskDeletions(activeRemoteIds: Set<String>) {
        try {
            val localTasks = dao.getAllTasksList()
            localTasks.forEach { localTask ->
                if (!activeRemoteIds.contains(localTask.id)) {
                    val taskId = localTask.id
                    val proofUrl = localTask.proofImageUrl
                    val userProofDriveId = prefs.getUserProofDriveFileId(taskId)
                    val cleanTitle = localTask.title.take(30).replace(Regex("[^a-zA-Z0-9_ -]"), "").trim().ifBlank { "Task" }
                    val fileName = "Proof_${cleanTitle}_${taskId.take(8)}.jpg"

                    dao.permanentDelete(taskId)
                    try {
                        driveRepo.deleteFileFromDrive(proofUrl, fileName, userProofDriveId)
                        driveRepo.deleteFileFromDrive(null, "proof_$taskId.jpg", null)
                    } catch (_: Exception) {}
                    prefs.removeProofBackedUpToDrive(taskId)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onCleared() {
        super.onCleared()
        firestoreListener?.remove()
    }

    fun toggleDone(task: Task) {
        if (task.isOverdue && task.status != TaskStatus.DONE) {
            // Check if notified/reminded and require note
            if (!task.isReminded) {
                // In a real app, we might show a snackbar: "User must be notified before updating overdue task"
                // For this demo, we'll allow it if they provide a note, but we'll flag it.
            }
            taskPendingNote = task
            return
        }

        viewModelScope.launch {
            val updated = task.copy(status = if (task.status == TaskStatus.DONE) TaskStatus.TODO else TaskStatus.DONE)
            dao.insertTask(updated.toEntity())
            // Also update in Firestore immediately
            firestore.collection("tasks").document(task.id)
                .update("status", updated.status.name, "updatedAt", System.currentTimeMillis())
        }
    }

    fun completeOverdueTaskWithNote() {
        val task = taskPendingNote ?: return
        if (pastDueNoteInput.isBlank()) return

        viewModelScope.launch {
            val updated = task.copy(
                status = TaskStatus.DONE,
                pastDueNote = pastDueNoteInput,
                updatedAt = System.currentTimeMillis() // Assuming I can add this or it's handled by toEntity
            )
            dao.insertTask(updated.toEntity())
            
            firestore.collection("tasks").document(task.id).update(
                "status", "DONE",
                "pastDueNote", pastDueNoteInput,
                "updatedAt", System.currentTimeMillis()
            )
            
            taskPendingNote = null
            pastDueNoteInput = ""
        }
    }

    private val inFlightProofBackups = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    fun autoSaveTaskProofToUserDrive(context: Context, task: Task, force: Boolean = false) {
        val proofUrl = task.proofImageUrl ?: return
        if (proofUrl.isBlank()) return

        viewModelScope.launch(Dispatchers.IO) {
            val account = GoogleSignIn.getLastSignedInAccount(context) ?: return@launch
            val hasScope = GoogleSignIn.hasPermissions(account, com.google.android.gms.common.api.Scope(DriveScopes.DRIVE_FILE))
                || account.grantedScopes.any { it.scopeUri.contains("drive", ignoreCase = true) }
            if (!hasScope) return@launch

            val googleEmail = (account.email ?: "").trim().lowercase()
            if (googleEmail.isBlank()) return@launch

            // Check if already backed up to THIS Google account
            val backedUpIds = prefs.driveBackedUpProofIds.first()
            if (!force && prefs.isProofBackedUp(backedUpIds, task.id, googleEmail)) return@launch

            // Concurrency lock to prevent duplicate parallel saves
            val lockKey = "${googleEmail}_${task.id}"
            if (!inFlightProofBackups.add(lockKey)) return@launch

            try {
                // Immediately record in persistent DataStore so subsequent queries skip
                prefs.markProofBackedUpToDrive(task.id, googleEmail)

                val cleanTitle = task.title.take(30).replace(Regex("[^a-zA-Z0-9_ -]"), "").trim().ifBlank { "Task" }
                val fileName = "Proof_${cleanTitle}_${task.id.take(8)}.jpg"
                val mimeType = "image/jpeg"
                var driveLink: String? = null

                // 1. Try server-side copy first if it has a Drive file ID
                val fileId = driveRepo.extractDriveFileId(proofUrl)
                if (fileId != null) {
                    driveLink = driveRepo.copyFileToMyDrive(fileId, fileName)
                }

                // 2. If copy wasn't possible or failed, download content and upload directly to this user's Drive
                if (driveLink == null) {
                    driveLink = driveRepo.uploadFileFromUrl(proofUrl, fileName, mimeType)
                }

                if (driveLink != null) {
                    val savedFileId = driveRepo.extractDriveFileId(driveLink)
                    if (savedFileId != null) {
                        prefs.saveUserProofDriveFileId(task.id, savedFileId)
                    }
                    withContext(Dispatchers.Main) {
                        android.widget.Toast.makeText(
                            context,
                            "📁 Task proof for '${task.title}' saved to your Google Drive!",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("TasksScreen", "autoSaveTaskProofToUserDrive error for ${task.title}: ${e.message}", e)
            } finally {
                inFlightProofBackups.remove(lockKey)
            }
        }
    }

    fun deleteTask(taskId: String) {
        viewModelScope.launch {
            val currentTask = dao.getTaskById(taskId)
            val proofUrl = currentTask?.proofImageUrl
            val title = currentTask?.title ?: "Task"
            val cleanTitle = title.take(30).replace(Regex("[^a-zA-Z0-9_ -]"), "").trim().ifBlank { "Task" }
            val fileName = "Proof_${cleanTitle}_${taskId.take(8)}.jpg"
            val userProofDriveId = prefs.getUserProofDriveFileId(taskId)

            // 1. Delete locally in Room DB immediately so task disappears in offline mode
            dao.deleteTask(taskId)
            dao.permanentDelete(taskId)

            // 2. Execute remote deletions asynchronously in background
            launch(Dispatchers.IO) {
                try {
                    driveRepo.deleteFileFromDrive(proofUrl, fileName, userProofDriveId)
                    driveRepo.deleteFileFromDrive(null, "proof_$taskId.jpg", null)
                    prefs.removeProofBackedUpToDrive(taskId)
                } catch (_: Exception) {}

                try {
                    FirebaseStorage.getInstance("gs://ea-assistant-e6e84.firebasestorage.app")
                        .reference.child("task_proofs/$taskId.jpg").delete()
                } catch (_: Exception) {}

                try {
                    firestore.collection("tasks").document(taskId)
                        .update("isDeleted", true, "updatedAt", System.currentTimeMillis())
                } catch (_: Exception) {}

                try {
                    firestore.collection("tasks").document(taskId).delete()
                } catch (_: Exception) {}
            }
        }
    }

    fun submitProofOfAccomplishment(
        task: Task,
        imageUri: Uri?,
        note: String,
        context: Context,
        onComplete: () -> Unit
    ) {
        viewModelScope.launch {
            var imageUrl: String? = task.proofImageUrl

            if (imageUri != null) {
                // Clean up previous Google Drive proof file if updating
                val oldDriveId = task.proofImageUrl?.let { driveRepo.extractDriveFileId(it) }
                if (oldDriveId != null) {
                    driveRepo.deleteFileFromDrive(task.proofImageUrl, "proof_${task.id}.jpg", oldDriveId)
                }

                // 1. Prioritize uploading proof photo directly to Google Drive
                val shareTarget = listOfNotNull(
                    task.assignedTo?.takeIf { it.contains("@") },
                    task.assignedBy?.takeIf { it.contains("@") },
                    "public"
                ).joinToString(",")

                val driveUrl = driveRepo.uploadFile(
                    uri = imageUri,
                    name = "proof_${task.id}_${System.currentTimeMillis()}.jpg",
                    mimeType = "image/jpeg",
                    targetEmail = shareTarget
                )

                if (!driveUrl.isNullOrBlank()) {
                    imageUrl = driveUrl
                } else {
                    // 2. If Google Drive fails or is not connected, fallback to Firebase Storage
                    val uploadRes = uploadTaskProofOfAccomplishment(task.id, imageUri)
                    if (uploadRes.isSuccess && !uploadRes.getOrNull().isNullOrBlank()) {
                        imageUrl = uploadRes.getOrNull()
                    } else {
                        // 3. Fallback to Base64 data URL for global sync
                        val base64Url = uriToBase64DataUrl(context, imageUri)
                        if (!base64Url.isNullOrBlank()) {
                            imageUrl = base64Url
                        } else {
                            // 4. Local disk fallback
                            try {
                                val localDir = File(context.filesDir, "proofs").apply { mkdirs() }
                                val destFile = File(localDir, "proof_${task.id}_${System.currentTimeMillis()}.jpg")
                                context.contentResolver.openInputStream(imageUri)?.use { input ->
                                    FileOutputStream(destFile).use { output -> input.copyTo(output) }
                                }
                                imageUrl = destFile.absolutePath
                            } catch (e: Exception) {
                                e.printStackTrace()
                            }
                        }
                    }
                }
            }

            if (imageUrl != null) {
                val currentGoogleAccount = GoogleSignIn.getLastSignedInAccount(context)
                val uploaderGoogleEmail = currentGoogleAccount?.email?.trim()?.lowercase()
                if (!uploaderGoogleEmail.isNullOrBlank()) {
                    prefs.markProofBackedUpToDrive(task.id, uploaderGoogleEmail)
                    val uploaderFileId = driveRepo.extractDriveFileId(imageUrl)
                    if (uploaderFileId != null) {
                        prefs.saveUserProofDriveFileId(task.id, uploaderFileId)
                    }
                }
            }

            val updatedTask = task.copy(
                proofImageUrl = imageUrl,
                proofNote = note.ifBlank { null },
                updatedAt = System.currentTimeMillis()
            )

            dao.insertTask(updatedTask.toEntity())

            try {
                val updates = hashMapOf<String, Any?>(
                    "proofImageUrl" to imageUrl,
                    "proofNote" to note.ifBlank { null },
                    "updatedAt" to System.currentTimeMillis()
                )
                firestore.collection("tasks").document(task.id)
                    .update(updates)
                    .await()
            } catch (e: Exception) {
                e.printStackTrace()
            }

            onComplete()
        }
    }
}

@HiltViewModel
class AddTaskViewModel @Inject constructor(
    private val dao: TaskDao,
    private val userDao: UserDao,
    private val channelDao: ChannelDao,
    private val prefs: EAPreferences,
    private val firestore: FirebaseFirestore,
    private val syncManager: SyncManager
) : ViewModel() {
    val fieldLabelsJson = prefs.fieldLabels.stateIn(viewModelScope, SharingStarted.Eagerly, "{}")
    val userId = prefs.userId.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val myEmail = prefs.userEmail.stateIn(viewModelScope, SharingStarted.Eagerly, "")

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val chattedUserEmails: StateFlow<List<String>> = combine(
        userId.flatMapLatest { uid -> if (uid.isNullOrBlank()) flowOf(emptyList()) else channelDao.getChannelsForUser(uid) },
        userDao.getAllUsers(),
        myEmail
    ) { channels, users, myEm ->
        val safeMyEmail = myEm ?: ""
        val chattedMemberIds = channels.flatMap { c ->
            runCatching { 
                com.google.gson.Gson().fromJson(c.memberIds, Array<String>::class.java).toList() 
            }.getOrDefault(emptyList())
        }.toSet()

        val userMap = users.associate { it.id to it.email }
        
        chattedMemberIds.mapNotNull { memberId ->
            userMap[memberId]
        }.filter { email ->
            email.isNotBlank() && !email.equals(safeMyEmail, ignoreCase = true)
        }.distinct()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    var taskId by mutableStateOf<String?>(null)
    var title by mutableStateOf("")
    var description by mutableStateOf("")
    var priority by mutableStateOf(TaskPriority.NORMAL)
    var dueDate by mutableStateOf<Long?>(null)
    var assignedTo by mutableStateOf("")
    var isPrivate by mutableStateOf(false)
    var isSaving by mutableStateOf(false)
    var errorMessage by mutableStateOf<String?>(null)

    val isDateValid: Boolean
        get() {
            val now = System.currentTimeMillis()
            return taskId != null || dueDate == null || dueDate!! >= now - 60000
        }

    fun loadTask(id: String?) {
        if (id == null) {
            taskId = null
            title = ""
            description = ""
            priority = TaskPriority.NORMAL
            dueDate = null
            assignedTo = ""
            isPrivate = false
            isSaving = false
            errorMessage = null
            return
        }
        if (id == taskId) return
        viewModelScope.launch {
            dao.getTaskById(id)?.let { entity ->
                taskId = entity.id
                title = entity.title
                description = entity.description ?: ""
                priority = runCatching { TaskPriority.valueOf(entity.priority) }.getOrDefault(TaskPriority.NORMAL)
                dueDate = entity.dueDate
                assignedTo = entity.assignedTo ?: ""
                isPrivate = entity.isPrivate
            }
        }
    }

    fun save(onDone: () -> Unit) {
        if (title.isBlank()) return
        
        // ─────────────────────────────────────────────
        // DATE RANGE VALIDATION
        // ─────────────────────────────────────────────
        val now = System.currentTimeMillis()
        if (taskId == null && dueDate != null && dueDate!! < now - 60000) { // allow 1 min buffer
             errorMessage = "Due date cannot be in the past"
             return
        }

        viewModelScope.launch {
            isSaving = true
            errorMessage = null

            // Validate single email input
            val trimmedAssigned = assignedTo.trim()
            if (trimmedAssigned.contains(",") || trimmedAssigned.contains(";")) {
                errorMessage = "Please enter only 1 assigned user email."
                isSaving = false
                return@launch
            }

            if (trimmedAssigned.isNotBlank()) {
                val token = trimmedAssigned.trim().trim('<', '>', '"', '\'').lowercase()
                val allUsers = userDao.getAllUsersList()
                val existsLocally = allUsers.any { 
                    it.email.equals(token, ignoreCase = true) || 
                    it.id.equals(token, ignoreCase = true) 
                }
                if (!existsLocally) {
                    val firestoreDocs = try {
                        firestore.collection("users").whereEqualTo("email", token).limit(1).get().await()
                    } catch (_: Exception) { null }

                    val existsInFirestore = firestoreDocs != null && !firestoreDocs.isEmpty

                    if (!existsInFirestore) {
                        errorMessage = "The user or email '$token' does not exist in the system database. Please register the user first."
                        isSaving = false
                        return@launch
                    }
                }
            }
            val myUserId = prefs.userId.firstOrNull() ?: ""
            val myUserEmail = prefs.userEmail.firstOrNull() ?: ""
            val creatorIdentifier = if (myUserEmail.isNotBlank()) myUserEmail else myUserId
            val currentId = taskId ?: UUID.randomUUID().toString()
            
            // Check if it's an update or new
            val existingTask = if (taskId != null) dao.getTaskById(taskId!!) else null
            val createdAt = existingTask?.createdAt ?: now
            val assignedByEmail = existingTask?.assignedBy ?: creatorIdentifier
            val assignedToIdentifier = assignedTo.ifBlank { creatorIdentifier }

            val entity = TaskEntity(
                id = currentId, title = title,
                description = description.ifBlank { null }, priority = priority.name,
                status = existingTask?.status ?: "TODO", dueDate = dueDate,
                assignedTo = assignedToIdentifier, assignedBy = assignedByEmail,
                isPrivate = isPrivate, createdAt = createdAt, updatedAt = now,
                pastDueNote = existingTask?.pastDueNote,
                isReminded = existingTask?.isReminded ?: false,
                proofImageUrl = existingTask?.proofImageUrl,
                proofNote = existingTask?.proofNote,
                lastSynced = System.currentTimeMillis()
            )
            // Save locally
            dao.insertTask(entity)
            // Save to Firestore immediately so all users see it
            val data = hashMapOf(
                "id" to currentId, "title" to title,
                "description" to description.ifBlank { null },
                "priority" to priority.name, "status" to (existingTask?.status ?: "TODO"),
                "dueDate" to dueDate,
                "assignedTo" to assignedToIdentifier,
                "assignedBy" to assignedByEmail,
                "isPrivate" to isPrivate, "isDeleted" to false,
                "createdAt" to createdAt, "updatedAt" to now,
                "pastDueNote" to existingTask?.pastDueNote,
                "isReminded" to (existingTask?.isReminded ?: false),
                "proofImageUrl" to existingTask?.proofImageUrl,
                "proofNote" to existingTask?.proofNote
            )
            firestore.collection("tasks").document(currentId).set(data).addOnSuccessListener {
                syncManager.triggerImmediateSync()
                val recipientId = assignedTo.ifBlank { myUserId }
                if (recipientId != myUserId && recipientId != myUserEmail && recipientId.isNotBlank()) {
                    viewModelScope.launch {
                        firestore.collection("notifications").add(
                            hashMapOf(
                                "recipientId" to recipientId,
                                "title" to "New Task Assigned: $title",
                                "body" to description.ifBlank { "You have been assigned a new task." },
                                "createdAt" to now,
                                "isRead" to false
                            )
                        )

                        com.example.eaexecutiveassistant.core.notifications.FCMNotificationSender.sendNotificationToUser(
                            firestore = firestore,
                            recipientUserId = recipientId,
                            title = "New Task Assigned: $title",
                            body = description.ifBlank { "You have been assigned a new task." },
                            dataPayload = mapOf("type" to "TASK", "id" to currentId)
                        )
                    }
                }
            }
            isSaving = false
            onDone()
        }
    }
}


// ─── TASKS SCREEN ───
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksScreen(
    onAddTask: () -> Unit,
    onTaskClick: (String) -> Unit,
    role: UserRole,
    initialFilter: String? = null,
    paddingValues: PaddingValues = PaddingValues(0.dp),
    vm: TasksViewModel = hiltViewModel()
) {
    LaunchedEffect(initialFilter) {
        initialFilter?.let { vm.setFilter(it) }
    }
    val tasks by vm.filteredTasks.collectAsState()
    val allTasksList by vm.allTasks.collectAsState()
    val filter by vm.filter.collectAsState()
    val fieldLabelsJson by vm.fieldLabelsJson.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(allTasksList) {
        allTasksList.filter { !it.proofImageUrl.isNullOrBlank() }.forEach { t ->
            vm.autoSaveTaskProofToUserDrive(context, t)
        }
    }
    val fieldOverrides = remember(fieldLabelsJson) { com.example.eaexecutiveassistant.features.maintenance.parseFieldLabels(fieldLabelsJson) }
    val filters = listOf("PENDING", "ALL", "URGENT", "HIGH", "NORMAL", "LOW", "OVERDUE", "DONE")

    // ─────────────────────────────────────────────
    // PAST DUE NOTE DIALOG
    // ─────────────────────────────────────────────
    vm.taskPendingNote?.let { task ->
        AlertDialog(
            onDismissRequest = { vm.taskPendingNote = null },
            title = { Text("Task is Past Due") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This task is overdue. Please provide a reason/note to proceed.")
                    OutlinedTextField(
                        value = vm.pastDueNoteInput,
                        onValueChange = { vm.pastDueNoteInput = it },
                        label = { Text("Note") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (!task.isReminded) {
                        Text(
                            "Warning: User has not been officially notified yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { vm.completeOverdueTaskWithNote() },
                    enabled = vm.pastDueNoteInput.isNotBlank()
                ) { Text("Complete with Note") }
            },
            dismissButton = {
                TextButton(onClick = { vm.taskPendingNote = null }) { Text("Cancel") }
            }
        )
    }

    Scaffold(
        topBar = { 
            TopAppBar(
                title = { },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            ) 
        },
        floatingActionButton = {
            if (role == UserRole.ADMIN) {
                ExtendedFloatingActionButton(
                    onClick = onAddTask, 
                    icon = { Icon(Icons.Default.Add, null) }, 
                    text = { Text("New Task", fontWeight = FontWeight.Bold) },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shape = RoundedCornerShape(16.dp)
                )
            }
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize()) {
            // Standardized Header
            Box(modifier = Modifier.fillMaxWidth().height(200.dp)) {
                AsyncImage(
                    model = "https://images.unsplash.com/photo-1484480974693-6ca0a78fb36b?q=80&w=2072&auto=format&fit=crop",
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
                Box(modifier = Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.5f),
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
                            "Project Coordination",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White,
                            modifier = Modifier.weight(1f)
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (role == UserRole.ADMIN) {
                                IconButton(onClick = onAddTask) { 
                                    Icon(Icons.Default.AddCircleOutline, "Add Task", tint = Color.White)
                                }
                            }
                        }
                    }
                    Text(
                        "Task management & milestones",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.7f),
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }

            // Refined Filters
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.background(MaterialTheme.colorScheme.surface)
            ) {
                items(filters) { f ->
                    FilterChip(
                        selected = filter == f, 
                        onClick = { vm.setFilter(f) }, 
                        label = { Text(f.replace("_", " "), style = MaterialTheme.typography.labelMedium) },
                        shape = RoundedCornerShape(12.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f),
                            selectedLabelColor = MaterialTheme.colorScheme.primary
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = filter == f,
                            borderColor = MaterialTheme.colorScheme.outlineVariant,
                            selectedBorderColor = MaterialTheme.colorScheme.primary
                        )
                    )
                }
            }
            
            Box(modifier = Modifier.weight(1f).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))) {
                LazyColumn(
                    contentPadding = PaddingValues(top = 8.dp, bottom = paddingValues.calculateBottomPadding() + 80.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (tasks.isEmpty()) {
                        item {
                            Box(modifier = Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Default.TaskAlt, null, modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f))
                                    Text("No tasks found", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    } else {
                        items(tasks, key = { it.id }) { task ->
                            TaskItem(task, onTaskClick, fieldOverrides)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TaskItem(task: Task, onClick: (String) -> Unit, labelsMap: Map<String, String> = emptyMap()) {
    val priorityLabel = labelsMap["priority"] ?: "Priority"
    val taskStatusLabel = labelsMap["task_status"] ?: "Status"
    val assignedToLabel = labelsMap["assigned_to"] ?: "Assigned To"
    val dueDateLabel = labelsMap["due_date"] ?: "Due Date"

    val priorityColor = when (task.priority) {
        TaskPriority.URGENT -> PriorityUrgent
        TaskPriority.HIGH -> PriorityHigh
        TaskPriority.NORMAL -> PriorityNormal
        TaskPriority.LOW -> PriorityLow
    }

    Card(
        onClick = { onClick(task.id) },
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(2.dp),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.padding(16.dp), 
            verticalAlignment = Alignment.CenterVertically, 
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Task Status/Priority Leading Indicator
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .background(priorityColor.copy(alpha = 0.12f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (task.status == TaskStatus.DONE) Icons.Default.CheckCircle else Icons.Default.Assignment,
                    contentDescription = null,
                    tint = if (task.status == TaskStatus.DONE) EASuccess else priorityColor,
                    modifier = Modifier.size(24.dp)
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    task.title, 
                    style = MaterialTheme.typography.bodyLarge, 
                    fontWeight = FontWeight.Bold,
                    textDecoration = if (task.status == TaskStatus.DONE) androidx.compose.ui.text.style.TextDecoration.LineThrough else null,
                    color = if (task.status == TaskStatus.DONE) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
                )
                
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (task.proofImageUrl != null) {
                        Surface(
                            color = EASuccess.copy(alpha = 0.15f),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    Icons.Default.PhotoCamera,
                                    contentDescription = null,
                                    tint = EASuccess,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    "Proof Attached",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = EASuccess,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                    if (task.isOverdue && task.status != TaskStatus.DONE) {
                        Text(
                            "OVERDUE", 
                            style = MaterialTheme.typography.labelSmall, 
                            color = EAError,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                    if (task.pastDueNote != null) {
                        Icon(Icons.Default.StickyNote2, null, tint = EAError, modifier = Modifier.size(12.dp))
                    }
                    task.dueDate?.let {
                        Text(
                            text = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(it)),
                            style = MaterialTheme.typography.labelSmall, 
                            color = if (task.isOverdue && task.status != TaskStatus.DONE) EAError else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                    }
                }
            }
            
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    modifier = Modifier
                        .background(priorityColor.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        task.priority.name,
                        style = MaterialTheme.typography.labelSmall, 
                        color = priorityColor,
                        fontWeight = FontWeight.Bold
                    )
                }
                Icon(
                    Icons.Default.ChevronRight, 
                    null, 
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskDetailScreen(taskId: String, onBack: () -> Unit, onEdit: (String) -> Unit, vm: TasksViewModel = hiltViewModel()) {
    val tasks by vm.allTasks.collectAsState()
    val task = tasks.find { it.id == taskId }
    val userRole by vm.userRole.collectAsState()
    val userId by vm.userId.collectAsState()
    val labelsJson by vm.fieldLabelsJson.collectAsState()
    val fieldOverrides = remember(labelsJson) { com.example.eaexecutiveassistant.features.maintenance.parseFieldLabels(labelsJson) }
    val priorityLabel = fieldOverrides["priority"] ?: "Priority"
    val taskStatusLabel = fieldOverrides["task_status"] ?: "Status"
    val assignedToLabel = fieldOverrides["assigned_to"] ?: "Assigned To"
    val dueDateLabel = fieldOverrides["due_date"] ?: "Due Date"

    val isCreator = task?.assignedBy == userId
    val canModify = userRole == "ADMIN" || isCreator
    var showProofDialog by remember { mutableStateOf(false) }
    var showProofFullscreen by remember { mutableStateOf(false) }
    val context = LocalContext.current

    LaunchedEffect(task?.proofImageUrl) {
        task?.let {
            if (!it.proofImageUrl.isNullOrBlank()) {
                vm.autoSaveTaskProofToUserDrive(context, it)
            }
        }
    }

    if (showProofDialog && task != null) {
        SubmitProofDialog(
            task = task,
            onDismiss = { showProofDialog = false },
            onSubmit = { uri, note ->
                vm.submitProofOfAccomplishment(task, uri, note, context) {
                    showProofDialog = false
                }
            }
        )
    }

    if (showProofFullscreen && task?.proofImageUrl != null) {
        Dialog(
            onDismissRequest = { showProofFullscreen = false },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnBackPress = true,
                dismissOnClickOutside = true
            )
        ) {
            var scale by remember { mutableFloatStateOf(1f) }
            var offsetX by remember { mutableFloatStateOf(0f) }
            var offsetY by remember { mutableFloatStateOf(0f) }
            var showOverlay by remember { mutableStateOf(true) }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                // Interactive Zoomable & Pannable Photo
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onTap = {
                                    showOverlay = !showOverlay
                                },
                                onDoubleTap = {
                                    if (scale > 1f) {
                                        scale = 1f
                                        offsetX = 0f
                                        offsetY = 0f
                                    } else {
                                        scale = 2.5f
                                    }
                                }
                            )
                        }
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val newScale = (scale * zoom).coerceIn(1f, 5f)
                                scale = newScale
                                if (newScale > 1f) {
                                    offsetX += pan.x
                                    offsetY += pan.y
                                } else {
                                    offsetX = 0f
                                    offsetY = 0f
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    AsyncImage(
                        model = formatProofImageModel(task.proofImageUrl),
                        contentDescription = "Full Proof Photo",
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = 80.dp, bottom = 120.dp)
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = offsetX
                                translationY = offsetY
                            },
                        contentScale = ContentScale.Fit
                    )
                }

                // Top Header Overlay Bar (Title, Zoom In/Out Controls & Close)
                AnimatedVisibility(
                    visible = showOverlay,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.TopCenter)
                ) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.85f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.weight(1f, fill = false)
                            ) {
                                IconButton(onClick = { showProofFullscreen = false }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close", tint = Color.White)
                                }
                                Column {
                                    Text(
                                        "Proof Photo",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        task.title,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color.White.copy(alpha = 0.7f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            // Manual Zoom Buttons
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                IconButton(
                                    onClick = {
                                        scale = (scale - 0.5f).coerceAtLeast(1f)
                                        if (scale == 1f) { offsetX = 0f; offsetY = 0f }
                                    },
                                    enabled = scale > 1f,
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Remove,
                                        "Zoom Out",
                                        tint = if (scale > 1f) Color.White else Color.White.copy(alpha = 0.3f),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Text(
                                    String.format(Locale.getDefault(), "%.1fx", scale),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 2.dp)
                                )
                                IconButton(
                                    onClick = {
                                        scale = (scale + 0.5f).coerceAtMost(5f)
                                    },
                                    enabled = scale < 5f,
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Add,
                                        "Zoom In",
                                        tint = if (scale < 5f) Color.White else Color.White.copy(alpha = 0.3f),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                if (scale > 1f) {
                                    IconButton(
                                        onClick = {
                                            scale = 1f
                                            offsetX = 0f
                                            offsetY = 0f
                                        },
                                        modifier = Modifier.size(36.dp)
                                    ) {
                                        Icon(Icons.Default.Refresh, "Reset Zoom", tint = Color.White, modifier = Modifier.size(18.dp))
                                    }
                                }
                                if (!task.proofImageUrl.isNullOrBlank() && (task.proofImageUrl.startsWith("http://") || task.proofImageUrl.startsWith("https://"))) {
                                    IconButton(
                                        onClick = {
                                            try {
                                                val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(task.proofImageUrl))
                                                context.startActivity(intent)
                                            } catch (e: Exception) {
                                                e.printStackTrace()
                                            }
                                        },
                                        modifier = Modifier.size(36.dp)
                                    ) {
                                        Icon(Icons.Default.OpenInNew, "Open in Drive / Browser", tint = Color.White, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }

                // Bottom Overlay Bar (Pinch Tip & Submission Note with Safe Clearance)
                AnimatedVisibility(
                    visible = showOverlay,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.BottomCenter)
                ) {
                    val navBarHeight = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                    val safeBottomPadding = if (navBarHeight > 0.dp) navBarHeight + 24.dp else 80.dp

                    Surface(
                        color = Color.Black.copy(alpha = 0.85f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = safeBottomPadding),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (!task.proofNote.isNullOrBlank()) {
                                Text(
                                    text = "Note: ${task.proofNote}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                            }
                            Text(
                                text = "💡 Pinch, drag, or double-tap photo to zoom in/out",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.7f)
                            )
                        }
                    }
                }
            }
        }
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Task Details", color = if (task != null) Color.White else MaterialTheme.colorScheme.onSurface) }, 
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = if (task != null) Color.White else MaterialTheme.colorScheme.onSurface) } },
        actions = { 
            if (canModify) {
                IconButton(onClick = { onEdit(taskId) }) { Icon(Icons.Default.Edit, null, tint = if (task != null) Color.White else MaterialTheme.colorScheme.onSurface) }
                task?.let { IconButton(onClick = { vm.deleteTask(it.id); onBack() }) { Icon(Icons.Default.Delete, null, tint = if (task != null) Color.White.copy(alpha = 0.8f) else MaterialTheme.colorScheme.error) } }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)) }
    ) { padding ->
        if (task == null) { Box(modifier = Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }; return@Scaffold }
        
        Column(modifier = Modifier.fillMaxSize()) {
            // Task Detail Header Photo
            Box(modifier = Modifier.fillMaxWidth().height(140.dp)) {
                AsyncImage(
                    model = "https://images.unsplash.com/photo-1484480974693-6ca0a78fb36b?q=80&w=2072&auto=format&fit=crop",
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
                Box(modifier = Modifier.fillMaxSize().background(
                    Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.5f), MaterialTheme.colorScheme.surface.copy(alpha = 0.8f)))
                ))
            }

            val priorityColor = when (task.priority) { TaskPriority.URGENT -> PriorityUrgent; TaskPriority.HIGH -> PriorityHigh; TaskPriority.NORMAL -> PriorityNormal; TaskPriority.LOW -> PriorityLow }
            LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item {
                    Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = priorityColor.copy(alpha = 0.1f))) {
                        Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(modifier = Modifier.background(priorityColor.copy(alpha = 0.2f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp)) {
                                    Text("$priorityLabel: ${task.priority.name}", style = MaterialTheme.typography.labelSmall, color = priorityColor, fontWeight = FontWeight.Bold)
                                }
                                Box(modifier = Modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp)) {
                                    Text("$taskStatusLabel: ${task.status.name}", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                }
                            }
                            Text(task.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            task.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            
                            if (task.pastDueNote != null) {
                                Spacer(Modifier.height(8.dp))
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = EAError.copy(alpha = 0.05f)),
                                    border = BorderStroke(1.dp, EAError.copy(alpha = 0.2f))
                                ) {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        Text("Past Due Note:", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = EAError)
                                        Text(task.pastDueNote, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }

                            task.dueDate?.let {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Event, null, modifier = Modifier.size(16.dp), tint = if (task.isOverdue) EAError else MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text("$dueDateLabel: ${SimpleDateFormat("MMM d, yyyy h:mm a", Locale.getDefault()).format(Date(it))}", style = MaterialTheme.typography.bodySmall, color = if (task.isOverdue) EAError else MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            val assignStr = task.assignedTo ?: ""
                            if (assignStr.isNotBlank()) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Person, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text("$assignedToLabel: $assignStr", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            if (task.dependencyIds.isNotEmpty()) {
                                Text("Dependencies: ${task.dependencyIds.size} linked tasks", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }

                            if (task.proofImageUrl != null) {
                                Spacer(Modifier.height(12.dp))
                                Card(
                                    onClick = { showProofFullscreen = true },
                                    shape = RoundedCornerShape(16.dp),
                                    colors = CardDefaults.cardColors(containerColor = EASuccess.copy(alpha = 0.08f)),
                                    border = BorderStroke(1.dp, EASuccess.copy(alpha = 0.3f))
                                ) {
                                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Icon(Icons.Default.Verified, null, tint = EASuccess, modifier = Modifier.size(20.dp))
                                                Text("Proof of Accomplishment Attached", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = EASuccess)
                                            }
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                IconButton(
                                                    onClick = { vm.autoSaveTaskProofToUserDrive(context, task, force = true) },
                                                    modifier = Modifier.size(32.dp)
                                                ) {
                                                    Icon(Icons.Default.CloudDownload, "Save to my Google Drive", tint = EASuccess, modifier = Modifier.size(20.dp))
                                                }
                                                IconButton(
                                                    onClick = { showProofFullscreen = true },
                                                    modifier = Modifier.size(32.dp)
                                                ) {
                                                    Icon(Icons.Default.Fullscreen, "Full Screen", tint = EASuccess, modifier = Modifier.size(20.dp))
                                                }
                                            }
                                        }
                                        AsyncImage(
                                            model = formatProofImageModel(task.proofImageUrl),
                                            contentDescription = "Proof Photo",
                                            modifier = Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(12.dp)),
                                            contentScale = ContentScale.Crop
                                        )
                                        if (!task.proofNote.isNullOrBlank()) {
                                            Text(task.proofNote, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                                        }
                                        Text("Tap photo to view Full Screen (Zoom in/out) 🔍", style = MaterialTheme.typography.labelSmall, color = EASuccess, fontWeight = FontWeight.Medium)
                                    }
                                }
                            }
                        }
                    }
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // 1. Submit Proof of Accomplishment (Hidden for ADMIN)
                        if (userRole != "ADMIN") {
                            Button(
                                onClick = { showProofDialog = true },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(containerColor = EAPrimary)
                            ) {
                                Icon(Icons.Default.AddAPhoto, null)
                                Spacer(Modifier.width(8.dp))
                                Text(if (task.proofImageUrl == null) "Submit Proof of Accomplishment" else "Update Proof Photo")
                            }
                        }

                        // 2. Mark Complete / Mark Incomplete (Hidden for USER — ADMIN only)
                        if (userRole == "ADMIN") {
                            OutlinedButton(onClick = { vm.toggleDone(task) }, modifier = Modifier.fillMaxWidth()) {
                                Icon(if (task.status == TaskStatus.DONE) Icons.AutoMirrored.Filled.Undo else Icons.Default.Check, null)
                                Spacer(Modifier.width(8.dp))
                                Text(if (task.status == TaskStatus.DONE) "Mark Incomplete" else "Mark Complete")
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubmitProofDialog(
    task: Task,
    onDismiss: () -> Unit,
    onSubmit: (Uri?, String) -> Unit
) {
    var selectedUri by remember { mutableStateOf<Uri?>(null) }
    var noteInput by remember { mutableStateOf(task.proofNote ?: "") }
    var isUploading by remember { mutableStateOf(false) }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) selectedUri = uri
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.AddAPhoto, null, tint = EAPrimary)
                Text("Proof of Accomplishment", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Upload a photo as proof of accomplishment for this task.", style = MaterialTheme.typography.bodySmall)

                if (selectedUri != null || task.proofImageUrl != null) {
                    Box(modifier = Modifier.fillMaxWidth().height(160.dp).clip(RoundedCornerShape(12.dp))) {
                        AsyncImage(
                            model = formatProofImageModel(selectedUri ?: task.proofImageUrl),
                            contentDescription = "Selected Proof Photo",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    }
                }

                OutlinedButton(
                    onClick = { photoPickerLauncher.launch("image/*") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.PhotoLibrary, null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (selectedUri == null && task.proofImageUrl == null) "Select Photo from Gallery" else "Change Selected Photo")
                }

                OutlinedTextField(
                    value = noteInput,
                    onValueChange = { noteInput = it },
                    label = { Text("Accomplishment Note (Optional)") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    shape = RoundedCornerShape(12.dp)
                )

                if (isUploading) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Uploading proof to Google Drive...", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    isUploading = true
                    onSubmit(selectedUri, noteInput)
                },
                enabled = !isUploading && (selectedUri != null || task.proofImageUrl != null || noteInput.isNotBlank()),
                colors = ButtonDefaults.buttonColors(containerColor = EAPrimary)
            ) {
                Text("Upload Proof Photo")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isUploading) {
                Text("Cancel")
            }
        }
    )
}

// ─── ADD TASK SCREEN ───
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddTaskScreen(taskId: String? = null, onBack: () -> Unit, vm: AddTaskViewModel = hiltViewModel()) {
    var showPriorityMenu by remember { mutableStateOf(false) }
    val labelsJson by vm.fieldLabelsJson.collectAsState()
    val fieldOverrides = remember(labelsJson) { com.example.eaexecutiveassistant.features.maintenance.parseFieldLabels(labelsJson) }

    val priorityLabel = fieldOverrides["priority"] ?: "Priority"
    val dueDateLabel = fieldOverrides["due_date"] ?: "Due Date"
    val assignedToLabel = fieldOverrides["assigned_to"] ?: "Assign To"

    LaunchedEffect(taskId) {
        vm.loadTask(taskId)
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text(if (taskId == null) "New Task" else "Edit Task") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.Close, null) } },
            actions = { TextButton(onClick = { vm.save(onBack) }, enabled = vm.title.isNotBlank() && !vm.isSaving && vm.isDateValid) { Text(if (taskId == null) "Save" else "Update") } }) }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedTextField(value = vm.title, onValueChange = { vm.title = it }, label = { Text("Task Title *") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
            OutlinedTextField(value = vm.description, onValueChange = { vm.description = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth(), minLines = 2, shape = RoundedCornerShape(12.dp))

            // Priority Dropdown
            ExposedDropdownMenuBox(expanded = showPriorityMenu, onExpandedChange = { showPriorityMenu = it }) {
                OutlinedTextField(value = vm.priority.name, onValueChange = {}, readOnly = true, label = { Text(priorityLabel) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(showPriorityMenu) }, modifier = Modifier.fillMaxWidth().menuAnchor(), shape = RoundedCornerShape(12.dp))
                ExposedDropdownMenu(expanded = showPriorityMenu, onDismissRequest = { showPriorityMenu = false }) {
                    TaskPriority.entries.forEach { p ->
                        DropdownMenuItem(text = { Text(p.name) }, onClick = { vm.priority = p; showPriorityMenu = false })
                    }
                }
            }

            // Due Date & Time Picker
            var showDatePicker by remember { mutableStateOf(false) }
            var showTimePicker by remember { mutableStateOf(false) }

            OutlinedCard(
                onClick = { showDatePicker = true },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(Icons.Default.Schedule, null, tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text("$dueDateLabel & Time", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = if (vm.dueDate == null) "Not set"
                            else SimpleDateFormat("MMM d, yyyy h:mm a", Locale.getDefault()).format(Date(vm.dueDate!!)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (!vm.isDateValid) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    if (!vm.isDateValid) {
                        Icon(Icons.Default.Error, null, tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(8.dp))
                    }
                    if (vm.dueDate != null) {
                        IconButton(onClick = { vm.dueDate = null }) {
                            Icon(Icons.Default.Clear, null)
                        }
                    }
                }
            }

            if (showDatePicker) {
                val initialUtcMs = remember(vm.dueDate) {
                    val targetMs = vm.dueDate ?: System.currentTimeMillis()
                    val localCal = Calendar.getInstance().apply { timeInMillis = targetMs }
                    val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                        set(localCal.get(Calendar.YEAR), localCal.get(Calendar.MONTH), localCal.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
                        set(Calendar.MILLISECOND, 0)
                    }
                    utcCal.timeInMillis
                }
                val dateState = rememberDatePickerState(initialSelectedDateMillis = initialUtcMs)

                DatePickerDialog(
                    onDismissRequest = { showDatePicker = false },
                    confirmButton = {
                        TextButton(onClick = {
                            val selectedUtcMs = dateState.selectedDateMillis ?: System.currentTimeMillis()
                            val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = selectedUtcMs }
                            val year = utcCal.get(Calendar.YEAR)
                            val month = utcCal.get(Calendar.MONTH)
                            val day = utcCal.get(Calendar.DAY_OF_MONTH)

                            val existingHourMin = if (vm.dueDate != null) {
                                val c = Calendar.getInstance().apply { timeInMillis = vm.dueDate!! }
                                Pair(c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
                            } else Pair(9, 0)

                            val localCal = Calendar.getInstance().apply {
                                set(year, month, day, existingHourMin.first, existingHourMin.second, 0)
                                set(Calendar.MILLISECOND, 0)
                            }
                            vm.dueDate = localCal.timeInMillis
                            showDatePicker = false
                            showTimePicker = true
                        }) { Text("Next") }
                    },
                    dismissButton = { TextButton(onClick = { showDatePicker = false }) { Text("Cancel") } }
                ) {
                    DatePicker(state = dateState)
                }
            }

            if (showTimePicker) {
                val initialCal = remember(vm.dueDate) {
                    Calendar.getInstance().apply { timeInMillis = vm.dueDate ?: System.currentTimeMillis() }
                }
                val timeState = rememberTimePickerState(
                    initialHour = initialCal.get(Calendar.HOUR_OF_DAY),
                    initialMinute = initialCal.get(Calendar.MINUTE)
                )

                DatePickerDialog(
                    onDismissRequest = { showTimePicker = false },
                    confirmButton = {
                        TextButton(onClick = {
                            val cal = Calendar.getInstance().apply {
                                timeInMillis = vm.dueDate ?: System.currentTimeMillis()
                                set(Calendar.HOUR_OF_DAY, timeState.hour)
                                set(Calendar.MINUTE, timeState.minute)
                                set(Calendar.SECOND, 0)
                                set(Calendar.MILLISECOND, 0)
                            }
                            vm.dueDate = cal.timeInMillis
                            showTimePicker = false
                        }) { Text("OK") }
                    },
                    dismissButton = { TextButton(onClick = { showTimePicker = false }) { Text("Cancel") } }
                ) {
                    Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        TimePicker(state = timeState)
                    }
                }
            }

            OutlinedTextField(
                value = vm.assignedTo, 
                onValueChange = { vm.assignedTo = it }, 
                label = { Text(assignedToLabel) }, 
                placeholder = { Text("e.g. user@gmail.com") },
                leadingIcon = { Icon(Icons.Default.AlternateEmail, null, tint = EAPrimary) },
                trailingIcon = { if (vm.assignedTo.isNotBlank()) IconButton(onClick = { vm.assignedTo = "" }) { Icon(Icons.Default.Clear, null) } },
                modifier = Modifier.fillMaxWidth(), 
                shape = RoundedCornerShape(12.dp)
            )

            val chattedEmails by vm.chattedUserEmails.collectAsState()
            val myEm by vm.myEmail.collectAsState()
            val filteredSuggestions = remember(chattedEmails, vm.assignedTo, myEm) {
                chattedEmails.filter { 
                    it.isNotBlank() && !it.equals(myEm, ignoreCase = true)
                }.take(5)
            }

            if (filteredSuggestions.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Suggested Chat Contacts (Tap to select):",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        filteredSuggestions.forEach { suggestedEmail ->
                            SuggestionChip(
                                onClick = { vm.assignedTo = suggestedEmail },
                                label = { Text(suggestedEmail, style = MaterialTheme.typography.labelSmall) },
                                icon = { Icon(Icons.Default.Person, null, modifier = Modifier.size(14.dp), tint = EAPrimary) },
                                shape = RoundedCornerShape(10.dp)
                            )
                        }
                    }
                }
            }

            vm.errorMessage?.let { msg ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer), shape = RoundedCornerShape(12.dp)) {
                    Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Error, null, tint = MaterialTheme.colorScheme.error)
                        Text(msg, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (vm.isSaving) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}

package com.example.eaexecutiveassistant.features.documents

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.example.eaexecutiveassistant.core.data.local.dao.ChannelDao
import com.example.eaexecutiveassistant.core.data.local.dao.DocumentDao
import com.example.eaexecutiveassistant.core.data.local.dao.UserDao
import com.example.eaexecutiveassistant.core.data.local.entity.DocumentEntity
import com.example.eaexecutiveassistant.core.data.local.entity.UserEntity
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import android.content.Context
import com.example.eaexecutiveassistant.core.data.repository.GoogleDriveRepository
import com.example.eaexecutiveassistant.core.domain.model.*
import com.example.eaexecutiveassistant.theme.*
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.api.services.drive.DriveScopes
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.*
import javax.inject.Inject

// =============================================================================
// DOCUMENTS VIEW MODEL
// =============================================================================
@HiltViewModel
class DocumentsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: DocumentDao,
    private val userDao: UserDao,
    private val prefs: EAPreferences,
    private val firestore: FirebaseFirestore,
    val driveRepo: GoogleDriveRepository
) : ViewModel() {
    private val _query = MutableStateFlow("")
    val query = _query.asStateFlow()
    val userId = prefs.userId.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val userEmail = prefs.userEmail.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val userRole = prefs.userRole.stateIn(viewModelScope, SharingStarted.Eagerly, "USER")
    val fieldLabelsJson = prefs.fieldLabels.stateIn(viewModelScope, SharingStarted.Eagerly, "{}")
    val explicitRole = MutableStateFlow<String?>(null)
    fun setExplicitRole(r: String) { explicitRole.value = r }
    val isDriveApiDisabled: Boolean get() = driveRepo.isDriveApiDisabledOnServer

    val users: StateFlow<List<User>> = userDao.getAllUsers().map { list -> list.map { it.toDomain() } }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _driveQuota = MutableStateFlow<com.example.eaexecutiveassistant.core.data.repository.DriveStorageQuota?>(null)
    val driveQuota = _driveQuota.asStateFlow()

    fun fetchDriveQuota() {
        viewModelScope.launch {
            _driveQuota.value = driveRepo.getStorageQuota()
        }
    }

    private val deletedDocIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val processedCleanedDocIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val inFlightBackups = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val documents: StateFlow<List<Document>> = combine(
        _query.flatMapLatest { q ->
            if (q.isBlank()) dao.getAllDocuments() else dao.searchDocuments("%$q%")
        },
        userId,
        userEmail,
        userRole,
        explicitRole
    ) { list, uid, uemail, role, expRole ->
        val safeUid = uid ?: ""
        val safeEmail = uemail ?: ""
        val safeRole = role ?: "USER"

        val fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
        val fbUid = fbUser?.uid ?: ""
        val fbEmail = fbUser?.email ?: ""

        val effectiveUid = if (safeUid.isNotBlank()) safeUid else fbUid
        val effectiveEmail = if (safeEmail.isNotBlank()) safeEmail else fbEmail
        val cleanEmail = effectiveEmail.trim().lowercase()
        val cleanUid = effectiveUid.trim()
        val fbCleanUid = fbUid.trim()
        val fbCleanEmail = fbEmail.trim().lowercase()

        val localUser = (if (effectiveUid.isNotBlank()) userDao.getUserById(effectiveUid) else null)
            ?: (if (cleanEmail.isNotBlank()) userDao.getUserByEmail(cleanEmail) else null)
        val localUserEmail = localUser?.email?.trim()?.lowercase() ?: ""
        val localUserUid = localUser?.id?.trim() ?: ""

        val isRoleAdmin = safeRole.equals("ADMIN", ignoreCase = true) ||
                          expRole?.equals("ADMIN", ignoreCase = true) == true ||
                          localUser?.role?.equals("ADMIN", ignoreCase = true) == true ||
                          (cleanEmail.isNotBlank() && userDao.getAllUsersList().find { it.email.equals(cleanEmail, ignoreCase = true) }?.role.equals("ADMIN", ignoreCase = true))

        list.mapNotNull {
            try { it.toDomain() } catch (_: Exception) { null }
        }.filter { doc ->
            // Immediately exclude any document marked deleted locally in this session
            if (deletedDocIds.contains(doc.id)) return@filter false

            val isUploader = doc.uploadedBy.isBlank() ||
                             (cleanUid.isNotBlank() && doc.uploadedBy.trim().equals(cleanUid, ignoreCase = true)) ||
                             (cleanEmail.isNotBlank() && doc.uploadedBy.trim().equals(cleanEmail, ignoreCase = true)) ||
                             (fbCleanUid.isNotBlank() && doc.uploadedBy.trim().equals(fbCleanUid, ignoreCase = true)) ||
                             (fbCleanEmail.isNotBlank() && doc.uploadedBy.trim().equals(fbCleanEmail, ignoreCase = true)) ||
                             (localUserUid.isNotBlank() && doc.uploadedBy.trim().equals(localUserUid, ignoreCase = true)) ||
                             (localUserEmail.isNotBlank() && doc.uploadedBy.trim().equals(localUserEmail, ignoreCase = true)) ||
                             !doc.localPath.isNullOrBlank()

            // 1. Uploader always sees their own documents
            if (isUploader) return@filter true

            val myEmails = listOf(cleanEmail, fbCleanEmail, localUserEmail).filter { it.isNotBlank() }.distinct()
            val myUids = listOf(cleanUid, fbCleanUid, localUserUid).filter { it.isNotBlank() }.map { it.lowercase() }.distinct()

            // 2. Targeted document: target user in granted access list sees it
            val isTargetRecipient = doc.allowedUserIds.any { rawTarget ->
                val cleanTargets = rawTarget.replace("[", "").replace("]", "").replace("\"", "").replace("'", "")
                    .split(",", ";", " ")
                    .map { it.trim().trim('<', '>', '"', '\'').lowercase() }
                    .filter { it.isNotBlank() }
                cleanTargets.any { cleanTarget ->
                    myUids.any { it == cleanTarget } ||
                    myEmails.any { myEm ->
                        cleanTarget == myEm ||
                        (cleanTarget.contains("@") && myEm.contains("@") && (cleanTarget.contains(myEm) || myEm.contains(cleanTarget))) ||
                        (!cleanTarget.contains("@") && cleanTarget == myEm.substringBefore("@"))
                    }
                }
            }
            if (isTargetRecipient) return@filter true

            // Also check if description or tags mentions target email if allowedUserIds was somehow empty
            val isTargetInMeta = if (doc.allowedUserIds.isEmpty()) {
                val meta = "${doc.description ?: ""} ${doc.tags.joinToString(" ")}".lowercase()
                myEmails.any { myEm -> meta.contains(myEm) }
            } else false
            if (isTargetInMeta) return@filter true

            return@filter false
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val firestoreListeners = java.util.Collections.synchronizedList(mutableListOf<ListenerRegistration>())

    init {
        viewModelScope.launch {
            combine(prefs.userId, prefs.userEmail) { u, e -> Pair(u, e) }
                .collectLatest { (u, e) ->
                    val fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
                    val effectiveUid = (u ?: "").ifBlank { fbUser?.uid ?: "" }
                    val effectiveEmail = (e ?: "").ifBlank { fbUser?.email ?: "" }
                    restartFirestoreListeners(effectiveUid, effectiveEmail)
                    fetchDocuments(effectiveUid, effectiveEmail)
                }
        }
    }

    fun refresh() {
        val fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
        val effectiveUid = (userId.value ?: "").ifBlank { fbUser?.uid ?: "" }
        val effectiveEmail = (userEmail.value ?: "").ifBlank { fbUser?.email ?: "" }
        restartFirestoreListeners(effectiveUid, effectiveEmail)
        fetchDocuments(effectiveUid, effectiveEmail)
    }

    private fun fetchDocuments(effectiveUid: String, effectiveEmail: String) {
        viewModelScope.launch {
            val cleanEmail = effectiveEmail.trim().lowercase()
            val cleanUid = effectiveUid.trim()

            // 1. Broad query (works when admin or when rules allow collection get)
            try {
                val snapshot = firestore.collection("documents").get().await()
                processDocumentsSnapshot(snapshot.documents)
                val activeIds = snapshot.documents.filter { it.getBoolean("isDeleted") != true }.map { it.id }.toSet()
                reconcileLocalDeletions(activeIds)
            } catch (e: Exception) {
                // In restricted security rules, broad collection get is rejected with PERMISSION_DENIED.
            }

            // 2. Targeted queries that match granular Firestore security rules for this recipient
            if (cleanEmail.isNotBlank()) {
                try {
                    val s = firestore.collection("documents").whereEqualTo("targetEmail", cleanEmail).get().await()
                    processDocumentsSnapshot(s.documents)
                } catch (_: Exception) {}

                try {
                    val s = firestore.collection("documents").whereEqualTo("targetUserEmail", cleanEmail).get().await()
                    processDocumentsSnapshot(s.documents)
                } catch (_: Exception) {}

                try {
                    val s = firestore.collection("documents").whereArrayContains("allowedUserIds", cleanEmail).get().await()
                    processDocumentsSnapshot(s.documents)
                } catch (_: Exception) {}

                try {
                    val s = firestore.collection("documents").whereEqualTo("uploadedBy", cleanEmail).get().await()
                    processDocumentsSnapshot(s.documents)
                } catch (_: Exception) {}
            }

            if (cleanUid.isNotBlank()) {
                try {
                    val s = firestore.collection("documents").whereArrayContains("allowedUserIds", cleanUid).get().await()
                    processDocumentsSnapshot(s.documents)
                } catch (_: Exception) {}

                try {
                    val s = firestore.collection("documents").whereEqualTo("uploadedBy", cleanUid).get().await()
                    processDocumentsSnapshot(s.documents)
                } catch (_: Exception) {}
            }
        }
    }

    private suspend fun reconcileLocalDeletions(activeRemoteIds: Set<String>) {
        if (activeRemoteIds.isEmpty()) return
        try {
            val now = System.currentTimeMillis()
            val docsDir = java.io.File(context.filesDir, "documents")
            val localDocs = dao.getAllDocumentsList()
            localDocs.forEach { localDoc ->
                val isRecentlyCreated = (now - localDoc.createdAt) < 5 * 60 * 1000L

                if (!activeRemoteIds.contains(localDoc.id) && !isRecentlyCreated) {
                    deletedDocIds.add(localDoc.id)
                    dao.permanentDelete(localDoc.id)
                    try {
                        if (!localDoc.localPath.isNullOrBlank()) {
                            val uri = Uri.parse(localDoc.localPath)
                            val f = if (uri.scheme == "file") java.io.File(uri.path ?: "") else java.io.File(localDoc.localPath)
                            if (f.exists()) f.delete()
                        }
                        val fallback = java.io.File(docsDir, "${localDoc.id}_${localDoc.name}")
                        if (fallback.exists()) fallback.delete()
                    } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}
    }

    private fun processSnapshotRemovals(snapshot: com.google.firebase.firestore.QuerySnapshot) {
        snapshot.documentChanges.filter { it.type == com.google.firebase.firestore.DocumentChange.Type.REMOVED }.forEach { dc ->
            val removedId = dc.document.id
            deletedDocIds.add(removedId)
            viewModelScope.launch(Dispatchers.IO) {
                val localDoc = dao.getDocumentById(removedId)
                dao.permanentDelete(removedId)
                val remoteUrl = localDoc?.remoteUrl ?: dc.document.getString("remoteUrl")
                val fileName = localDoc?.name ?: dc.document.getString("name")
                val driveFileId = dc.document.getString("driveFileId")
                val knownFileId = prefs.getUserDriveFileId(removedId) ?: driveFileId
                val myEmail = prefs.userEmail.firstOrNull() ?: ""
                try {
                    driveRepo.deleteFileFromDrive(remoteUrl, fileName, knownFileId)
                    prefs.removeDocBackedUpToDrive(removedId, myEmail)
                } catch (_: Exception) {}
                try {
                    if (!localDoc?.localPath.isNullOrBlank()) {
                        val uri = Uri.parse(localDoc.localPath)
                        val f = if (uri.scheme == "file") java.io.File(uri.path ?: "") else java.io.File(localDoc.localPath)
                        if (f.exists()) f.delete()
                    }
                    val fallback = java.io.File(context.filesDir, "documents/${removedId}_$fileName")
                    if (fallback.exists()) fallback.delete()
                } catch (_: Exception) {}
            }
        }
    }

    private fun restartFirestoreListeners(effectiveUid: String, effectiveEmail: String) {
        synchronized(firestoreListeners) {
            firestoreListeners.forEach { it.remove() }
            firestoreListeners.clear()
        }

        val cleanEmail = effectiveEmail.trim().lowercase()
        val cleanUid = effectiveUid.trim()

        // 1. Broad listener
        try {
            val l = firestore.collection("documents")
                .addSnapshotListener { snapshot, error ->
                    if (error != null || snapshot == null) return@addSnapshotListener
                    processSnapshotRemovals(snapshot)
                    viewModelScope.launch { processDocumentsSnapshot(snapshot.documents) }
                }
            synchronized(firestoreListeners) { firestoreListeners.add(l) }
        } catch (_: Exception) {}

        // 2. Targeted listeners matching security rules
        if (cleanEmail.isNotBlank()) {
            try {
                val l = firestore.collection("documents").whereEqualTo("targetEmail", cleanEmail)
                    .addSnapshotListener { snapshot, error ->
                        if (error != null || snapshot == null) return@addSnapshotListener
                        processSnapshotRemovals(snapshot)
                        viewModelScope.launch { processDocumentsSnapshot(snapshot.documents) }
                    }
                synchronized(firestoreListeners) { firestoreListeners.add(l) }
            } catch (_: Exception) {}

            try {
                val l = firestore.collection("documents").whereEqualTo("targetUserEmail", cleanEmail)
                    .addSnapshotListener { snapshot, error ->
                        if (error != null || snapshot == null) return@addSnapshotListener
                        processSnapshotRemovals(snapshot)
                        viewModelScope.launch { processDocumentsSnapshot(snapshot.documents) }
                    }
                synchronized(firestoreListeners) { firestoreListeners.add(l) }
            } catch (_: Exception) {}

            try {
                val l = firestore.collection("documents").whereArrayContains("allowedUserIds", cleanEmail)
                    .addSnapshotListener { snapshot, error ->
                        if (error != null || snapshot == null) return@addSnapshotListener
                        processSnapshotRemovals(snapshot)
                        viewModelScope.launch { processDocumentsSnapshot(snapshot.documents) }
                    }
                synchronized(firestoreListeners) { firestoreListeners.add(l) }
            } catch (_: Exception) {}
        }

        if (cleanUid.isNotBlank()) {
            try {
                val l = firestore.collection("documents").whereArrayContains("allowedUserIds", cleanUid)
                    .addSnapshotListener { snapshot, error ->
                        if (error != null || snapshot == null) return@addSnapshotListener
                        processSnapshotRemovals(snapshot)
                        viewModelScope.launch { processDocumentsSnapshot(snapshot.documents) }
                    }
                synchronized(firestoreListeners) { firestoreListeners.add(l) }
            } catch (_: Exception) {}
        }
    }

    private suspend fun processDocumentsSnapshot(documents: List<com.google.firebase.firestore.DocumentSnapshot>) {
        // 1. Process deletions
        documents.forEach { doc ->
            val isServerDeleted = doc.getBoolean("isDeleted") == true
            val isLocalDeleted = deletedDocIds.contains(doc.id)
            if (isServerDeleted || isLocalDeleted) {
                val docId = doc.id
                deletedDocIds.add(docId)
                val localDoc = dao.getDocumentById(docId)
                if (localDoc == null && processedCleanedDocIds.contains(docId)) {
                    return@forEach
                }
                processedCleanedDocIds.add(docId)

                val remoteUrl = localDoc?.remoteUrl ?: doc.getString("remoteUrl")
                val fileName = localDoc?.name ?: doc.getString("name")
                val driveFileId = doc.getString("driveFileId")
                dao.permanentDelete(docId)
                viewModelScope.launch(Dispatchers.IO) {
                    try {
                        val knownFileId = prefs.getUserDriveFileId(docId) ?: driveFileId
                        val myEmail = prefs.userEmail.firstOrNull() ?: ""
                        driveRepo.deleteFileFromDrive(remoteUrl, fileName, knownFileId)
                        prefs.removeDocBackedUpToDrive(docId, myEmail)
                    } catch (_: Exception) {}
                    try {
                        if (!remoteUrl.isNullOrBlank() && (remoteUrl.contains("firebasestorage.googleapis.com") || remoteUrl.contains("gs://"))) {
                            com.google.firebase.storage.FirebaseStorage.getInstance().getReferenceFromUrl(remoteUrl).delete().await()
                        }
                    } catch (_: Exception) {}
                    try {
                        if (!localDoc?.localPath.isNullOrBlank()) {
                            val uri = Uri.parse(localDoc.localPath)
                            val f = if (uri.scheme == "file") java.io.File(uri.path ?: "") else java.io.File(localDoc.localPath)
                            if (f.exists()) f.delete()
                        }
                        val fallback = java.io.File(context.filesDir, "documents/${docId}_$fileName")
                        if (fallback.exists()) fallback.delete()
                    } catch (_: Exception) {}
                    try {
                        firestore.collection("documents").document(docId).delete().await()
                    } catch (_: Exception) {}
                }
            }
        }

        // 2. Map and insert all active documents
        val entities = documents.mapNotNull { doc ->
            try {
                if (doc.getBoolean("isDeleted") == true || deletedDocIds.contains(doc.id)) {
                    return@mapNotNull null
                }
                val docId = doc.id
                val existing = dao.getDocumentById(docId)
                val uploadedBy = doc.getString("uploadedBy") ?: ""
                val allowed = parseAllowedUserIds(doc.get("allowedUserIds"), doc.data)
                val roles = (doc.get("allowedRoles") as? List<*>)?.mapNotNull { it?.toString() }?.ifEmpty { null }
                    ?: if (allowed.isEmpty()) listOf("ADMIN") else listOf("ADMIN", "USER")

                val docsDir = java.io.File(context.filesDir, "documents")
                val matchedLocalFile = docsDir.listFiles()?.find { (it.name.startsWith(docId) || it.name.contains(docId)) && it.length() > 0L }
                val resolvedLocalPath = existing?.localPath 
                    ?: matchedLocalFile?.let { Uri.fromFile(it).toString() } 
                    ?: doc.getString("localPath")

                DocumentEntity(
                    id = docId,
                    name = doc.getString("name") ?: "",
                    description = doc.getString("description"),
                    fileType = doc.getString("fileType") ?: "OTHER",
                    fileSize = doc.getLong("fileSize") ?: 0L,
                    localPath = resolvedLocalPath,
                    remoteUrl = doc.getString("remoteUrl") ?: existing?.remoteUrl,
                    category = doc.getString("category") ?: "GENERAL",
                    uploadedBy = uploadedBy,
                    allowedRoles = com.google.gson.Gson().toJson(roles),
                    allowedUserIds = com.google.gson.Gson().toJson(allowed),
                    isDeleted = false,
                    createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis(),
                    updatedAt = doc.getLong("updatedAt") ?: System.currentTimeMillis(),
                    lastSynced = System.currentTimeMillis()
                )
            } catch (e: Exception) {
                e.printStackTrace()
                null
            }
        }
        if (entities.isNotEmpty()) {
            dao.insertDocuments(entities)
            entities.mapNotNull { it.toDomain() }.forEach { doc ->
                autoSaveDocumentToUserDrive(context, doc)
            }
        }
    }

    private suspend fun shouldAutoSaveToCurrentDrive(doc: Document, googleEmail: String): Boolean {
        val prefUid = prefs.userId.first()?.trim() ?: ""
        val prefEmail = prefs.userEmail.first()?.trim()?.lowercase() ?: ""
        val fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
        val fbUid = fbUser?.uid?.trim() ?: ""
        val fbEmail = fbUser?.email?.trim()?.lowercase() ?: ""
        val localUser = if (prefUid.isNotBlank()) userDao.getUserById(prefUid) else if (prefEmail.isNotBlank()) userDao.getUserByEmail(prefEmail) else null
        val localUid = localUser?.id?.trim() ?: ""
        val localEmail = localUser?.email?.trim()?.lowercase() ?: ""
        val prefRole = prefs.userRole.first()?.trim()?.uppercase() ?: "USER"
        val isRoleAdmin = prefRole == "ADMIN" || localUser?.role?.uppercase() == "ADMIN" ||
                (prefEmail.isNotBlank() && userDao.getAllUsersList().find { it.email.equals(prefEmail, ignoreCase = true) }?.role?.uppercase() == "ADMIN")

        val myEmails = listOf(prefEmail, fbEmail, localEmail, googleEmail).filter { it.isNotBlank() }.distinct()
        val myUids = listOf(prefUid, fbUid, localUid).filter { it.isNotBlank() }.distinct()

        val uploadedByTrimmed = doc.uploadedBy.trim()
        val isUploader = myUids.any { it.equals(uploadedByTrimmed, ignoreCase = true) } ||
                         myEmails.any { it.equals(uploadedByTrimmed, ignoreCase = true) } ||
                         (uploadedByTrimmed.equals("admin", ignoreCase = true) && isRoleAdmin)

        // If target user email is empty, this document is private to the uploader only!
        if (doc.allowedUserIds.isEmpty()) {
            return isUploader
        }

        if (isUploader) return true

        val isTargetRecipient = doc.allowedUserIds.any { rawTarget ->
            val cleanTargets = rawTarget.replace("[", "").replace("]", "").replace("\"", "").replace("'", "")
                .split(",", ";", " ")
                .map { it.trim().trim('<', '>', '"', '\'').lowercase() }
                .filter { it.isNotBlank() }
            cleanTargets.any { cleanTarget ->
                myUids.any { it.equals(cleanTarget, ignoreCase = true) } ||
                myEmails.any { myEm ->
                    cleanTarget == myEm ||
                    (cleanTarget.contains("@") && myEm.contains("@") && (cleanTarget.contains(myEm) || myEm.contains(cleanTarget))) ||
                    (!cleanTarget.contains("@") && cleanTarget == myEm.substringBefore("@"))
                }
            }
        }
        return isTargetRecipient
    }

    /**
     * Auto-saves a document into the current user's Google Drive account.
     * Guaranteed to execute at most once per document per Google account using persistent DataStore
     * and inFlightBackups lock.
     */
    fun autoSaveDocumentToUserDrive(context: android.content.Context, doc: Document) {
        viewModelScope.launch(Dispatchers.IO) {
            val account = GoogleSignIn.getLastSignedInAccount(context) ?: return@launch
            val hasScope = GoogleSignIn.hasPermissions(account, com.google.android.gms.common.api.Scope(DriveScopes.DRIVE_FILE))
                || account.grantedScopes.any { it.scopeUri.contains("drive", ignoreCase = true) }
            if (!hasScope) return@launch

            val googleEmail = (account.email ?: "").trim().lowercase()
            if (googleEmail.isBlank()) return@launch

            // Check if current user is authorized to save this document into their Google Drive
            if (!shouldAutoSaveToCurrentDrive(doc, googleEmail)) {
                // If not authorized, clean up any previously saved copy in this user's Google Drive
                val forbiddenFileId = prefs.getUserDriveFileId(doc.id)
                if (!forbiddenFileId.isNullOrBlank()) {
                    try {
                        driveRepo.deleteFileFromDrive(null, doc.name, forbiddenFileId)
                        prefs.removeDocBackedUpToDrive(doc.id, googleEmail)
                    } catch (_: Exception) {}
                }
                return@launch
            }

            // Check if already backed up to THIS Google account
            val backedUpIds = prefs.driveBackedUpDocIds.first()
            if (prefs.isDocBackedUp(backedUpIds, doc.id, googleEmail)) return@launch

            // Concurrency lock to prevent duplicate parallel uploads
            val lockKey = "${googleEmail}_${doc.id}"
            if (!inFlightBackups.add(lockKey)) return@launch

            try {
                // Immediately record in persistent DataStore so subsequent calls immediately skip
                prefs.markDocBackedUpToDrive(doc.id, googleEmail)

                val ext = doc.name.substringAfterLast('.', "").uppercase()
                val mimeType = getMimeTypeFromExtension(ext)
                var driveLink: String? = null

                // 1. Try server-side copy first if it has a Drive file ID
                val fileId = driveRepo.extractDriveFileId(doc.remoteUrl ?: "")
                if (fileId != null) {
                    driveLink = driveRepo.copyFileToMyDrive(fileId, doc.name)
                }

                // 2. If server-side copy wasn't possible or failed, download content and upload directly to user's Drive
                if (driveLink == null) {
                    var localFile = resolveLocalFile(context, doc.localPath)
                    if ((localFile == null || !localFile.exists() || localFile.length() == 0L) && !doc.remoteUrl.isNullOrBlank()) {
                        localFile = downloadRemoteDocumentLocally(context, doc.id, doc.remoteUrl, doc.name, driveRepo)
                    }
                    if (localFile != null && localFile.exists() && localFile.length() > 0L) {
                        dao.getDocumentById(doc.id)?.let { entity ->
                            dao.insertDocument(entity.copy(localPath = Uri.fromFile(localFile).toString()))
                        }
                        driveLink = driveRepo.uploadFile(Uri.fromFile(localFile), doc.name, mimeType)
                    } else if (!doc.remoteUrl.isNullOrBlank()) {
                        driveLink = driveRepo.uploadFileFromUrl(doc.remoteUrl, doc.name, mimeType)
                    }
                }

                if (driveLink != null) {
                    val savedFileId = driveRepo.extractDriveFileId(driveLink)
                    if (savedFileId != null) {
                        prefs.saveUserDriveFileId(doc.id, savedFileId)
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "📁 '${doc.name}' auto-saved to your Google Drive!", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("DocumentsScreen", "autoSaveDocumentToUserDrive error for ${doc.name}: ${e.message}", e)
            } finally {
                inFlightBackups.remove(lockKey)
            }
        }
    }

    fun triggerAutoDriveBackup(context: android.content.Context, specificDocs: List<Document>? = null) {
        val list = specificDocs ?: documents.value
        list.forEach { doc -> autoSaveDocumentToUserDrive(context, doc) }
    }

    fun backupDocumentToDrive(context: android.content.Context, doc: Document) {
        viewModelScope.launch {
            val account = GoogleSignIn.getLastSignedInAccount(context)
            val googleEmail = (account?.email ?: "").trim().lowercase()
            if (!shouldAutoSaveToCurrentDrive(doc, googleEmail)) {
                Toast.makeText(context, "This private document is only available in the uploader's Google Drive.", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val userEmail = prefs.userEmail.first()
            val ext = doc.name.substringAfterLast('.', "").uppercase()

            var localFile = resolveLocalFile(context, doc.localPath)
            if (localFile == null || !localFile.exists() || localFile.length() == 0L) {
                val internalDir = java.io.File(context.filesDir, "documents")
                localFile = internalDir.listFiles()?.find { it.name.startsWith(doc.id) && it.length() > 0L }
            }
            if ((localFile == null || !localFile.exists()) && !doc.remoteUrl.isNullOrBlank()) {
                localFile = downloadRemoteDocumentLocally(context, doc.id, doc.remoteUrl, doc.name, driveRepo)
                if (localFile != null) {
                    dao.getDocumentById(doc.id)?.let { entity ->
                        dao.insertDocument(entity.copy(localPath = Uri.fromFile(localFile).toString()))
                    }
                }
            }

            val mimeType = if (localFile != null) detectMimeType(localFile, doc.name, doc.fileType) else getMimeTypeFromExtension(ext)

            var newDriveLink: String? = null
            try {
                if (localFile != null && localFile.exists()) {
                    newDriveLink = driveRepo.uploadFile(Uri.fromFile(localFile), doc.name, mimeType)
                } else if (!doc.remoteUrl.isNullOrBlank()) {
                    newDriveLink = driveRepo.uploadFileFromUrl(doc.remoteUrl, doc.name, mimeType)
                }
            } catch (e: Exception) { e.printStackTrace() }

            if (newDriveLink != null) {
                val savedFileId = driveRepo.extractDriveFileId(newDriveLink)
                if (savedFileId != null) {
                    prefs.saveUserDriveFileId(doc.id, savedFileId)
                }
                prefs.markDocBackedUpToDrive(doc.id, userEmail)
                dao.getDocumentById(doc.id)?.let { entity ->
                    dao.insertDocument(entity.copy(remoteUrl = newDriveLink))
                }
                Toast.makeText(context, "📁 '${doc.name}' saved to your Google Drive!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun updateLocalPath(docId: String, newLocalPath: String) {
        viewModelScope.launch {
            dao.getDocumentById(docId)?.let { dao.insertDocument(it.copy(localPath = newLocalPath)) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        synchronized(firestoreListeners) {
            firestoreListeners.forEach { it.remove() }
            firestoreListeners.clear()
        }
    }
    fun setQuery(q: String) { _query.value = q }

    fun deleteDocument(id: String) {
        deletedDocIds.add(id)

        viewModelScope.launch {
            val docEntity = dao.getDocumentById(id)
            val remoteUrl = docEntity?.remoteUrl
            val fileName = docEntity?.name
            val localPath = docEntity?.localPath

            // 1. Immediately delete completely from local Room database
            dao.permanentDelete(id)
            dao.purgeDeleted()

            // 2. Notify any active listeners with isDeleted=true, then completely delete from Firestore
            try {
                withTimeoutOrNull(2_000L) {
                    firestore.collection("documents").document(id)
                        .set(mapOf("isDeleted" to true, "updatedAt" to System.currentTimeMillis()), com.google.firebase.firestore.SetOptions.merge())
                        .await()
                }
            } catch (_: Exception) {}

            try {
                withTimeoutOrNull(5_000L) {
                    firestore.collection("documents").document(id)
                        .delete()
                        .await()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }

            // 3. Asynchronously clean up local file and cloud storage in background
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    if (!localPath.isNullOrBlank()) {
                        val uri = Uri.parse(localPath)
                        val f = if (uri.scheme == "file") java.io.File(uri.path ?: "") else java.io.File(localPath)
                        if (f.exists()) f.delete()
                    }
                    val fallbackFile = java.io.File(context.filesDir, "documents/${id}_$fileName")
                    if (fallbackFile.exists()) fallbackFile.delete()
                } catch (_: Exception) {}

                try {
                    val knownFileId = prefs.getUserDriveFileId(id)
                    val myEmail = prefs.userEmail.firstOrNull() ?: ""
                    driveRepo.deleteFileFromDrive(remoteUrl, fileName, knownFileId)
                    prefs.removeDocBackedUpToDrive(id, myEmail)
                } catch (_: Exception) {}

                try {
                    if (!remoteUrl.isNullOrBlank() && (remoteUrl.contains("firebasestorage.googleapis.com") || remoteUrl.contains("gs://"))) {
                        com.google.firebase.storage.FirebaseStorage.getInstance().getReferenceFromUrl(remoteUrl).delete().await()
                    }
                } catch (_: Exception) {}
            }
        }
    }
}

// =============================================================================
// ADD DOCUMENT VIEW MODEL
// =============================================================================
@HiltViewModel
class AddDocumentViewModel @Inject constructor(
    private val dao: DocumentDao,
    private val userDao: UserDao,
    private val channelDao: ChannelDao,
    private val driveRepo: GoogleDriveRepository,
    private val firestore: FirebaseFirestore,
    private val prefs: EAPreferences
) : ViewModel() {
    init {
        viewModelScope.launch {
            try {
                val snapshot = firestore.collection("users").get().await()
                val updates = snapshot.documents.mapNotNull { doc ->
                    try {
                        UserEntity(
                            id = doc.id,
                            email = doc.getString("email") ?: "",
                            displayName = doc.getString("displayName") ?: (doc.getString("email") ?: ""),
                            role = doc.getString("role") ?: "USER",
                            phone = doc.getString("phone"),
                            avatarUrl = doc.getString("avatarUrl"),
                            isActive = doc.getBoolean("isActive") ?: true,
                            createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis(),
                            updatedAt = doc.getLong("updatedAt") ?: System.currentTimeMillis()
                        )
                    } catch (_: Exception) { null }
                }
                if (updates.isNotEmpty()) {
                    userDao.insertUsers(updates)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    val fieldLabelsJson = prefs.fieldLabels.stateIn(viewModelScope, SharingStarted.Eagerly, "{}")
    val userId = prefs.userId.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val myEmail = prefs.userEmail.stateIn(viewModelScope, SharingStarted.Eagerly, "")

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val chattedUserEmails: StateFlow<List<String>> = combine(
        userId.flatMapLatest { prefUid ->
            val uid = prefUid?.ifBlank { null }
                ?: com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid?.ifBlank { null }
                ?: ""
            if (uid.isBlank()) flowOf(emptyList()) else channelDao.getChannelsForUser(uid)
        },
        userDao.getAllUsers(),
        myEmail
    ) { channels, users, myEm ->
        val safeMyEmail = (myEm ?: com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.email ?: "").trim().lowercase()
        val chattedMemberIds = channels.flatMap { c ->
            runCatching {
                com.google.gson.Gson().fromJson(c.memberIds, Array<String>::class.java).toList()
            }.getOrDefault(emptyList())
        }.toSet()
        val userMap = users.associate { it.id to it.email }
        val emailMap = users.associate { it.email.lowercase() to it.email }
        chattedMemberIds.mapNotNull { m ->
            userMap[m] ?: emailMap[m.lowercase()] ?: if (m.contains("@")) m else null
        }.filter { email ->
            email.isNotBlank() && !email.trim().lowercase().equals(safeMyEmail, ignoreCase = true)
        }.distinct().sorted()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    var name by mutableStateOf("")
    var description by mutableStateOf("")
    var category by mutableStateOf("GENERAL")
    var targetUserEmail by mutableStateOf("")
    var selectedUri by mutableStateOf<Uri?>(null)
    var selectedFileName by mutableStateOf<String?>(null)
    var isSaving by mutableStateOf(false)
    var errorMessage by mutableStateOf<String?>(null)
    var showDriveDisabledNotice by mutableStateOf(false)
    val isDriveApiDisabled: Boolean get() = driveRepo.isDriveApiDisabledOnServer
    val userRole = prefs.userRole.stateIn(viewModelScope, SharingStarted.Eagerly, "USER")

    fun resetForm() {
        name = ""
        description = ""
        category = "GENERAL"
        targetUserEmail = ""
        selectedUri = null
        selectedFileName = null
        isSaving = false
        errorMessage = null
        showDriveDisabledNotice = false
    }

    fun save(context: android.content.Context, onDone: () -> Unit) {
        val uri = selectedUri ?: run {
            errorMessage = "Please select a file to upload."
            Toast.makeText(context, "Please select a file to upload.", Toast.LENGTH_SHORT).show()
            return
        }

        viewModelScope.launch {
            isSaving = true
            errorMessage = null

            // Validate single recipient email input
            val trimmedTarget = targetUserEmail.trim()
            if (trimmedTarget.contains(",") || trimmedTarget.contains(";")) {
                errorMessage = "Please enter only 1 recipient email."
                isSaving = false
                return@launch
            }

            if (trimmedTarget.isNotBlank()) {
                val token = trimmedTarget.trim().trim('<', '>', '"', '\'').lowercase()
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

            var insertedLocally = false
            try {
                val prefEmail = prefs.userEmail.first()?.trim()
                val googleSignInEmail = GoogleSignIn.getLastSignedInAccount(context)?.email?.trim()
                val firebaseEmail = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.email?.trim()
                val prefUid = prefs.userId.first()?.trim()
                val firebaseUid = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid?.trim()

                val uid = prefEmail?.takeIf { it.contains("@") }
                    ?: googleSignInEmail?.takeIf { it.contains("@") }
                    ?: firebaseEmail?.takeIf { it.contains("@") }
                    ?: prefUid?.ifBlank { null }
                    ?: firebaseUid?.ifBlank { null }
                    ?: "Admin"

                val currentId = UUID.randomUUID().toString()
                val now = System.currentTimeMillis()

                // Resolve file name and size from content resolver
                var originalDisplayName = ""
                var fileSize = 0L
                try {
                    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (cursor.moveToFirst()) {
                            if (nameIndex >= 0) originalDisplayName = cursor.getString(nameIndex) ?: ""
                            if (sizeIndex >= 0) fileSize = cursor.getLong(sizeIndex)
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                if (originalDisplayName.isBlank()) originalDisplayName = uri.lastPathSegment ?: ""
                val contentMime = try { context.contentResolver.getType(uri) ?: "" } catch (_: Exception) { "" }
                val originalExt = originalDisplayName.substringAfterLast('.', "")

                // Preserve original extension if user-provided name omitted it
                var rawFileName = name.trim().ifBlank { originalDisplayName.ifBlank { "document_${currentId.take(8)}" } }
                if (!rawFileName.contains(".") && originalExt.isNotBlank()) {
                    rawFileName = "$rawFileName.$originalExt"
                } else if (!rawFileName.contains(".") && contentMime.isNotBlank()) {
                    val guessed = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(contentMime)
                    if (!guessed.isNullOrBlank()) rawFileName = "$rawFileName.$guessed"
                }

                // Sanitize file name for filesystem safety
                val fileName = rawFileName.replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")

                val ext = fileName.substringAfterLast('.', "").uppercase()
                val docType = when (ext) {
                    "PDF" -> "PDF"
                    "DOC", "DOCX" -> "DOCX"
                    "XLS", "XLSX" -> "XLSX"
                    "PNG", "JPG", "JPEG", "GIF", "WEBP", "BMP" -> "IMAGE"
                    "MP4", "MOV", "MKV", "AVI", "3GP" -> "VIDEO"
                    else -> when {
                        contentMime.startsWith("image/") -> "IMAGE"
                        contentMime.startsWith("video/") -> "VIDEO"
                        contentMime.contains("pdf") -> "PDF"
                        contentMime.contains("word") -> "DOCX"
                        contentMime.contains("excel") || contentMime.contains("spreadsheet") -> "XLSX"
                        else -> "OTHER"
                    }
                }
                val mimeType = if (contentMime.isNotBlank()) contentMime else getMimeTypeFromExtension(ext)

                // Step 1: Copy to internal storage for local access immediately
                val internalFile = java.io.File(context.filesDir, "documents/${currentId}_$fileName")
                internalFile.parentFile?.mkdirs()
                try {
                    val inputStream = if (uri.scheme == "file") {
                        java.io.File(uri.path ?: "").takeIf { it.exists() }?.inputStream()
                    } else {
                        context.contentResolver.openInputStream(uri)
                    }
                    inputStream?.use { input ->
                        internalFile.outputStream().use { output -> input.copyTo(output) }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                if (fileSize <= 0L && internalFile.exists()) {
                    fileSize = internalFile.length()
                }
                val localPath = if (internalFile.exists() && internalFile.length() > 0L) Uri.fromFile(internalFile).toString() else null

                // Step 2: Build allowedUserIds
                val myEmailVal = prefs.userEmail.first() ?: ""
                val cleanTargetEmail = targetUserEmail.trim().trim('<', '>', '"', '\'').lowercase()

                val allowedUserIds: List<String> = if (cleanTargetEmail.isNotBlank()) {
                    val allowedList = mutableListOf<String>()
                    val targets = targetUserEmail.split(",", ";", " ")
                        .map { it.trim().trim('<', '>', '"', '\'') }
                        .filter { it.isNotBlank() }

                    val allLocalUsers = userDao.getAllUsersList()
                    targets.forEach { t ->
                        val lower = t.lowercase()
                        allowedList.add(t)
                        allowedList.add(lower)
                        if (lower.contains("@")) {
                            allowedList.add(lower.substringBefore("@"))
                        }

                        val matchedLocal = allLocalUsers.find {
                            it.email.equals(lower, ignoreCase = true) ||
                            it.id.equals(t, ignoreCase = true) ||
                            it.displayName.equals(t, ignoreCase = true)
                        }
                        if (matchedLocal != null) {
                            allowedList.add(matchedLocal.id)
                            allowedList.add(matchedLocal.email.lowercase())
                            allowedList.add(matchedLocal.email)
                        }
                    }

                    // Look up in Firestore users collection
                    try {
                        withTimeoutOrNull(5_000L) {
                            targets.forEach { t ->
                                val lower = t.lowercase()
                                val snapLower = firestore.collection("users").whereEqualTo("email", lower).get().await()
                                snapLower.documents.forEach { d ->
                                    allowedList.add(d.id)
                                    d.getString("email")?.let { em ->
                                        allowedList.add(em.lowercase())
                                        allowedList.add(em)
                                    }
                                }
                                if (t != lower) {
                                    val snapOrig = firestore.collection("users").whereEqualTo("email", t).get().await()
                                    snapOrig.documents.forEach { d ->
                                        allowedList.add(d.id)
                                        d.getString("email")?.let { em ->
                                            allowedList.add(em.lowercase())
                                            allowedList.add(em)
                                        }
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) { e.printStackTrace() }

                    allowedList.filter { it.isNotBlank() }.distinct()
                } else {
                    // Blank/empty target user email: document is strictly private to the uploader(admin)
                    emptyList()
                }

                val allowedRoles = if (allowedUserIds.isEmpty()) listOf("ADMIN") else listOf("ADMIN", "USER")

                // Step 3: Insert into Room IMMEDIATELY so the user document is never lost
                val entity = DocumentEntity(
                    id = currentId,
                    name = fileName,
                    description = description.ifBlank { null },
                    fileType = docType,
                    fileSize = fileSize,
                    localPath = localPath,
                    remoteUrl = null,
                    category = category,
                    uploadedBy = uid,
                    allowedRoles = com.google.gson.Gson().toJson(allowedRoles),
                    allowedUserIds = com.google.gson.Gson().toJson(allowedUserIds),
                    isDeleted = false,
                    createdAt = now,
                    updatedAt = now
                )
                dao.insertDocument(entity)
                insertedLocally = true

                // Step 4: Ensure Firebase Auth has a session (sign in anonymously if needed for Storage rules)
                if (com.google.firebase.auth.FirebaseAuth.getInstance().currentUser == null) {
                    try {
                        com.google.firebase.auth.FirebaseAuth.getInstance().signInAnonymously().await()
                    } catch (_: Exception) {}
                }

                // Step 5: Automatically upload to Admin's logged-in Google Drive Account and share with target User's Google Drive Account
                var googleDriveUrl: String? = null
                var googleDriveFileId: String? = null
                if (internalFile.exists()) {
                    try {
                        withTimeoutOrNull(45_000L) {
                            googleDriveUrl = driveRepo.uploadFile(
                                uri = Uri.fromFile(internalFile),
                                name = fileName,
                                mimeType = mimeType,
                                targetEmail = cleanTargetEmail.ifBlank { null }
                            )
                            if (!googleDriveUrl.isNullOrBlank()) {
                                googleDriveFileId = driveRepo.extractDriveFileId(googleDriveUrl!!)
                                if (!googleDriveFileId.isNullOrBlank()) {
                                    prefs.saveUserDriveFileId(currentId, googleDriveFileId!!)
                                }
                                prefs.markDocBackedUpToDrive(currentId, myEmailVal)
                                val account = GoogleSignIn.getLastSignedInAccount(context)
                                account?.email?.let { prefs.markDocBackedUpToDrive(currentId, it) }
                            }
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("DocumentsScreen", "Google Drive upload: ${e.message}", e)
                    }
                }

                // Step 6: Update Room with Google Drive link
                val effectiveRemoteUrl = googleDriveUrl
                if (!effectiveRemoteUrl.isNullOrBlank()) {
                    dao.insertDocument(entity.copy(remoteUrl = effectiveRemoteUrl))
                }

                // Step 9: Sync to Firestore
                val data = hashMapOf(
                    "id" to currentId,
                    "name" to fileName,
                    "description" to description.ifBlank { null },
                    "fileType" to docType,
                    "fileSize" to fileSize,
                    "remoteUrl" to effectiveRemoteUrl,
                    "driveUrl" to googleDriveUrl,
                    "driveFileId" to googleDriveFileId,
                    "category" to category,
                    "uploadedBy" to uid,
                    "allowedRoles" to allowedRoles,
                    "allowedUserIds" to allowedUserIds,
                    "targetUserEmail" to targetUserEmail.trim(),
                    "targetEmail" to cleanTargetEmail,
                    "isDeleted" to false,
                    "createdAt" to now,
                    "updatedAt" to now
                )
                try {
                    withContext(Dispatchers.IO) {
                        firestore.collection("documents").document(currentId)
                            .set(data, com.google.firebase.firestore.SetOptions.merge())
                            .await()
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                    // If initial set fails (e.g. oversize payload or network glitch),
                    // retry immediately with remoteUrl stripped so metadata & access grant are guaranteed in Firestore
                    try {
                        withContext(NonCancellable) {
                            val fallbackData = HashMap(data)
                            fallbackData["remoteUrl"] = null
                            firestore.collection("documents").document(currentId)
                                .set(fallbackData, com.google.firebase.firestore.SetOptions.merge())
                                .await()
                        }
                    } catch (retryEx: Exception) {
                        retryEx.printStackTrace()
                        throw retryEx
                    }
                }

                withContext(Dispatchers.Main) {
                    if (!googleDriveUrl.isNullOrBlank()) {
                        val shareInfo = if (cleanTargetEmail.isNotBlank()) " & shared with $cleanTargetEmail" else ""
                        Toast.makeText(context, "✅ Uploaded to Google Drive$shareInfo!", Toast.LENGTH_SHORT).show()
                        resetForm()
                        onDone()
                    } else if (driveRepo.isDriveApiDisabledOnServer) {
                        showDriveDisabledNotice = true
                    } else if (driveRepo.lastDriveError != null) {
                        Toast.makeText(context, "⚠️ Saved in app, but Google Drive: ${driveRepo.lastDriveError}", Toast.LENGTH_LONG).show()
                        resetForm()
                        onDone()
                    } else {
                        Toast.makeText(context, "Document uploaded successfully!", Toast.LENGTH_SHORT).show()
                        resetForm()
                        onDone()
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                errorMessage = e.localizedMessage ?: "Failed to upload document"
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Upload error: ${e.localizedMessage ?: "Unknown error"}", Toast.LENGTH_LONG).show()
                    if (insertedLocally) {
                        resetForm()
                        onDone()
                    }
                }
            } finally {
                isSaving = false
            }
        }
    }
}

// =============================================================================
// DOCUMENT LIST SCREEN
// =============================================================================
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentsScreen(
    role: UserRole,
    onDocumentClick: (String) -> Unit,
    onAddDocument: () -> Unit,
    onBack: () -> Unit,
    vm: DocumentsViewModel = hiltViewModel()
) {
    val docs by vm.documents.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(role) {
        vm.setExplicitRole(role.name)
    }

    var isGoogleConnected by remember { mutableStateOf(false) }
    var connectedEmail by remember { mutableStateOf<String?>(null) }
    var googleConnectionError by remember { mutableStateOf<String?>(null) }

    val gso = remember {
        GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(com.google.android.gms.common.api.Scope(DriveScopes.DRIVE_FILE))
            .build()
    }
    val googleSignInClient = remember { GoogleSignIn.getClient(context, gso) }

    val googleSignInLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        try {
            val account = task.getResult(com.google.android.gms.common.api.ApiException::class.java)
            val hasScope = account != null && (
                GoogleSignIn.hasPermissions(account, com.google.android.gms.common.api.Scope(DriveScopes.DRIVE_FILE))
                || account.grantedScopes.any { it.scopeUri.contains("drive", ignoreCase = true) }
            )
            isGoogleConnected = hasScope
            connectedEmail = account?.email
            googleConnectionError = null
            if (isGoogleConnected) {
                Toast.makeText(context, "Google Drive connected! Auto-saving documents...", Toast.LENGTH_SHORT).show()
                vm.triggerAutoDriveBackup(context)
            } else if (account != null) {
                googleConnectionError = "Drive permission not granted. Please allow Drive access to enable auto-save."
            }
        } catch (e: com.google.android.gms.common.api.ApiException) {
            isGoogleConnected = false
            googleConnectionError = when (e.statusCode) {
                10 -> "Developer Error: SHA-1 or Package Name mismatch."
                7 -> "Network Error: Please check your internet connection."
                else -> "Sign-In failed (${e.statusCode})"
            }
        }
    }

    LaunchedEffect(Unit) {
        vm.refresh()
        val account = GoogleSignIn.getLastSignedInAccount(context)
        val hasScope = account != null && (
            GoogleSignIn.hasPermissions(account, com.google.android.gms.common.api.Scope(DriveScopes.DRIVE_FILE))
            || account.grantedScopes.any { it.scopeUri.contains("drive", ignoreCase = true) }
        )
        isGoogleConnected = hasScope
        connectedEmail = account?.email
    }

    LaunchedEffect(isGoogleConnected, docs.size) {
        if (isGoogleConnected) {
            vm.fetchDriveQuota()
            if (docs.isNotEmpty()) {
                docs.forEach { doc -> vm.autoSaveDocumentToUserDrive(context, doc) }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, null, tint = Color.White) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        floatingActionButton = {
            if (role == UserRole.ADMIN) {
                ExtendedFloatingActionButton(
                    onClick = onAddDocument,
                    icon = { Icon(Icons.Default.Upload, null) },
                    text = { Text("Upload") }
                )
            }
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.fillMaxWidth().height(200.dp)) {
                AsyncImage(
                    model = "https://images.unsplash.com/photo-1497215728101-856f4ea42174?q=80&w=2070&auto=format&fit=crop",
                    contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop
                )
                Box(modifier = Modifier.fillMaxSize().background(
                    Brush.verticalGradient(colors = listOf(Color.Black.copy(alpha = 0.4f), GradientStart.copy(alpha = 0.7f), GradientEnd.copy(alpha = 0.95f)))
                ))
                Column(modifier = Modifier.align(Alignment.BottomStart).padding(start = 24.dp, end = 24.dp, bottom = 32.dp)) {
                    Text("Digital Archive", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold, color = Color.White)
                    Text("Secure document storage & control", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.7f), fontWeight = FontWeight.Medium)
                }
            }

            // Google Drive Auto-Sync Banner
            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                colors = CardDefaults.cardColors(containerColor = if (isGoogleConnected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f) else MaterialTheme.colorScheme.surfaceVariant),
                shape = RoundedCornerShape(14.dp)
            ) {
                Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        modifier = Modifier.size(38.dp).background(
                            if (isGoogleConnected) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.15f), CircleShape
                        ), contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (isGoogleConnected) Icons.Default.CloudDone else Icons.Default.CloudQueue, null,
                            tint = if (isGoogleConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(if (isGoogleConnected) "Google Drive Connected" else "Connect Google Drive", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(
                            if (isGoogleConnected) "Documents auto-saved to your Drive ($connectedEmail)" else "Connect to auto-save admin documents to your personal Drive",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (isGoogleConnected) {
                            val quota by vm.driveQuota.collectAsState()
                            quota?.let { q ->
                                Column(modifier = Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(
                                            "Storage: ${q.usedFormatted} / ${q.limitFormatted} used",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            q.percentText,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    LinearProgressIndicator(
                                        progress = { q.percentUsed },
                                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                                        color = MaterialTheme.colorScheme.primary,
                                        trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                                    )
                                }
                            }
                        }
                        if (googleConnectionError != null) Text(googleConnectionError!!, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                    if (!isGoogleConnected) {
                        Button(onClick = {
                            googleSignInClient.signOut().addOnCompleteListener {
                                googleSignInLauncher.launch(googleSignInClient.signInIntent)
                            }
                        }, shape = RoundedCornerShape(10.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                            Text("Connect", style = MaterialTheme.typography.labelMedium)
                        }
                    } else {
                        IconButton(onClick = {
                            googleSignInClient.signOut().addOnCompleteListener {
                                googleSignInClient.revokeAccess().addOnCompleteListener {
                                    isGoogleConnected = false; connectedEmail = null
                                    Toast.makeText(context, "Google Drive Disconnected", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }) { Icon(Icons.AutoMirrored.Filled.Logout, "Disconnect", tint = MaterialTheme.colorScheme.error) }
                    }
                }
            }

            if (isGoogleConnected && vm.isDriveApiDisabled) {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.error)
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Google Drive API Disabled", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onErrorContainer)
                            Text("Google Drive API is disabled in project ea-assistant-e6e84. Tap 'Enable' to activate it in Google Cloud Console.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                        Button(
                            onClick = {
                                try {
                                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://console.developers.google.com/apis/api/drive.googleapis.com/overview?project=717461771467")).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(intent)
                                } catch (_: Exception) {}
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        ) {
                            Text("Enable")
                        }
                    }
                }
            }

            val query by vm.query.collectAsState()
            OutlinedTextField(
                value = query, onValueChange = { vm.setQuery(it) },
                placeholder = { Text("Search documents...") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                shape = RoundedCornerShape(16.dp), singleLine = true
            )

            Box(modifier = Modifier.weight(1f).imePadding()) {
                val labelsJson by vm.fieldLabelsJson.collectAsState()
                val fieldOverrides = remember(labelsJson) { com.example.eaexecutiveassistant.features.maintenance.parseFieldLabels(labelsJson) }
                val documentTypeLabel = fieldOverrides["document_type"] ?: "Document Type"

                if (docs.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
                            Spacer(Modifier.height(12.dp))
                            Text("No documents yet", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (role == UserRole.ADMIN) {
                                Text("Tap Upload to add a document", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
                            }
                        }
                    }
                } else {
                    val currentUid by vm.userId.collectAsState()
                    val currentUserEmail by vm.userEmail.collectAsState()
                    val usersList by vm.users.collectAsState()
                    LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(docs, key = { it.id }) { doc ->
                            DocumentItem(
                                doc = doc,
                                role = role,
                                documentTypeLabel = documentTypeLabel,
                                currentUserId = currentUid ?: "",
                                currentUserEmail = currentUserEmail ?: "",
                                users = usersList,
                                onClick = { onDocumentClick(it) },
                                onDelete = { vm.deleteDocument(it) }
                            )
                        }
                    }
                }
            }
        }
    }
}

fun resolveUploaderName(uploadedBy: String, users: List<User>): String {
    val clean = uploadedBy.trim()
    if (clean.isBlank()) return "Admin"

    // 1. If clean is already an email address
    if (clean.contains("@")) return clean

    // 2. Check users list for matching UID or email
    val match = users.find {
        it.id.trim().equals(clean, ignoreCase = true) ||
        it.email.trim().equals(clean, ignoreCase = true)
    }
    if (match != null && match.email.isNotBlank() && match.email.contains("@")) {
        return match.email
    }

    // 3. Check current logged-in Firebase user ONLY IF clean matches current user
    val fbUser = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
    if (fbUser != null) {
        val fbUid = fbUser.uid.trim()
        val fbEmail = (fbUser.email ?: "").trim()
        if (clean.equals(fbUid, ignoreCase = true) || (fbEmail.isNotBlank() && clean.equals(fbEmail, ignoreCase = true))) {
            if (fbEmail.isNotBlank() && fbEmail.contains("@")) {
                return fbEmail
            }
        }
    }

    // 4. Fallback if clean is a raw UID that couldn't be resolved
    return "Admin"
}

// =============================================================================
// DOCUMENT LIST ITEM
// =============================================================================
@Composable
fun DocumentItem(
    doc: Document,
    role: UserRole,
    documentTypeLabel: String = "Document Type",
    currentUserId: String = "",
    currentUserEmail: String = "",
    users: List<User> = emptyList(),
    onClick: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    val (icon, color) = when (doc.fileType) {
        DocumentType.PDF -> Icons.Default.PictureAsPdf to Color(0xFFE53935)
        DocumentType.DOCX -> Icons.Default.Description to Color(0xFF1976D2)
        DocumentType.XLSX -> Icons.Default.TableChart to Color(0xFF388E3C)
        DocumentType.IMAGE -> Icons.Default.Image to Color(0xFF7B1FA2)
        DocumentType.VIDEO -> Icons.Default.VideoFile to Color(0xFFE64A19)
        else -> Icons.Default.InsertDriveFile to MaterialTheme.colorScheme.onSurfaceVariant
    }

    var showDeleteConfirm by remember { mutableStateOf(false) }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete Document") },
            text = { Text("Delete \"${doc.name}\"? This cannot be undone.") },
            confirmButton = {
                Button(onClick = { onDelete(doc.id); showDeleteConfirm = false }, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") } }
        )
    }

    val canDelete = role == UserRole.ADMIN ||
        (currentUserId.isNotBlank() && doc.uploadedBy.trim().equals(currentUserId.trim(), ignoreCase = true)) ||
        (currentUserEmail.isNotBlank() && doc.uploadedBy.trim().equals(currentUserEmail.trim(), ignoreCase = true))

    Card(onClick = { onClick(doc.id) }, shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), elevation = CardDefaults.cardElevation(2.dp)) {
        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(modifier = Modifier.size(48.dp).background(color.copy(alpha = 0.15f), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = color, modifier = Modifier.size(24.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Surface(shape = RoundedCornerShape(6.dp), color = color.copy(alpha = 0.12f), modifier = Modifier.padding(bottom = 2.dp)) {
                    Text("$documentTypeLabel: ${doc.fileType.name}", style = MaterialTheme.typography.labelSmall, color = color, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                }
                Text(doc.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                Text(doc.category + " - v${doc.version}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Uploaded by: ${resolveUploaderName(doc.uploadedBy, users)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                Text(SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(doc.updatedAt)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                val targetEmails = doc.allowedUserIds.filter { it.contains("@") }
                val targetDisplay = if (targetEmails.isNotEmpty()) {
                    "Shared with: ${targetEmails.joinToString(", ")}"
                } else if (doc.allowedUserIds.isNotEmpty()) {
                    "Shared with: ${doc.allowedUserIds.joinToString(", ")}"
                } else {
                    if (role == UserRole.ADMIN) "Private (Admin only)" else null
                }
                if (targetDisplay != null) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = if (targetEmails.isNotEmpty() || doc.allowedUserIds.isNotEmpty()) EAPrimary.copy(alpha = 0.1f) else MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                if (targetEmails.isNotEmpty() || doc.allowedUserIds.isNotEmpty()) Icons.Default.Person else Icons.Default.Lock,
                                null,
                                tint = if (targetEmails.isNotEmpty() || doc.allowedUserIds.isNotEmpty()) EAPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = targetDisplay,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (targetEmails.isNotEmpty() || doc.allowedUserIds.isNotEmpty()) EAPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                if (canDelete) {
                    IconButton(onClick = { showDeleteConfirm = true }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Delete, null, tint = EAError, modifier = Modifier.size(18.dp))
                    }
                }
                Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

// =============================================================================
// DOCUMENT DETAIL SCREEN
// =============================================================================
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentDetailScreen(documentId: String, onBack: () -> Unit, role: UserRole, vm: DocumentsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val docs by vm.documents.collectAsState()
    val doc = docs.find { it.id == documentId }

    var isOpening by remember { mutableStateOf(false) }
    var openError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    var isGoogleConnected by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val account = GoogleSignIn.getLastSignedInAccount(context)
        isGoogleConnected = account != null && GoogleSignIn.hasPermissions(account, com.google.android.gms.common.api.Scope(DriveScopes.DRIVE_FILE))
    }

    fun openDocument(d: Document) {
        if (isOpening) return
        isOpening = true
        openError = null
        scope.launch {
            try {
                // 1. Resolve local file (via localPath or matching docId in internal storage)
                var fileToOpen = resolveLocalFile(context, d.localPath)
                if (fileToOpen == null || !fileToOpen.exists() || fileToOpen.length() == 0L) {
                    val docsDir = java.io.File(context.filesDir, "documents")
                    val matched = docsDir.listFiles()?.find { 
                        (it.name.startsWith(d.id) || it.name.contains(d.id) || (d.name.isNotBlank() && it.name.lowercase().contains(d.name.lowercase()))) && it.length() > 0L 
                    }
                    if (matched != null) {
                        fileToOpen = matched
                        vm.updateLocalPath(d.id, Uri.fromFile(matched).toString())
                    }
                }

                // 2. If not found locally, try downloading from remoteUrl
                if ((fileToOpen == null || !fileToOpen.exists() || fileToOpen.length() == 0L) && !d.remoteUrl.isNullOrBlank()) {
                    val downloaded = downloadRemoteDocumentLocally(context, d.id, d.remoteUrl, d.name, vm.driveRepo)
                    if (downloaded != null && downloaded.exists() && downloaded.length() > 0L) {
                        fileToOpen = downloaded
                        vm.updateLocalPath(d.id, Uri.fromFile(downloaded).toString())
                    }
                }

                // 3. If file exists on disk, launch via FileProvider and chooser
                if (fileToOpen != null && fileToOpen.exists() && fileToOpen.length() > 0L) {
                    val detectedMime = detectMimeType(fileToOpen, d.name, d.fileType)
                    val contentUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", fileToOpen)

                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(contentUri, detectedMime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    val chooser = Intent.createChooser(intent, "Open Document").apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }

                    try {
                        context.startActivity(chooser)
                        isOpening = false
                        return@launch
                    } catch (e: ActivityNotFoundException) {
                        // Fallback: try opening with generic chooser
                        try {
                            val fallbackIntent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(contentUri, "*/*")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            context.startActivity(Intent.createChooser(fallbackIntent, "Open with").apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            })
                            isOpening = false
                            return@launch
                        } catch (_: Exception) {
                            openError = "No app found to open this file ($detectedMime). Use 'Share' below to view or export it."
                            isOpening = false
                            return@launch
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                        openError = "Error opening file: ${e.localizedMessage ?: "Unknown error"}"
                        isOpening = false
                        return@launch
                    }
                }

                // 4. If no local file could be found or downloaded, but remoteUrl is a web link (Google Drive, HTTP, etc.), open in browser
                if (!d.remoteUrl.isNullOrBlank() && (d.remoteUrl.startsWith("http://") || d.remoteUrl.startsWith("https://"))) {
                    try {
                        val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(d.remoteUrl)).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(browserIntent)
                        isOpening = false
                        return@launch
                    } catch (e: Exception) { e.printStackTrace() }
                }

                openError = "Cannot open document. No accessible file content found."
            } finally {
                isOpening = false
            }
        }
    }

    fun shareDocument(d: Document) {
        var localFile = resolveLocalFile(context, d.localPath)
        if (localFile == null || !localFile.exists() || localFile.length() == 0L) {
            val docsDir = java.io.File(context.filesDir, "documents")
            localFile = docsDir.listFiles()?.find { it.name.startsWith(d.id) && it.length() > 0L }
        }
        val mimeType = if (localFile != null) detectMimeType(localFile, d.name, d.fileType) else getMimeTypeForFile(d.name, d.fileType)
        if (localFile != null && localFile.exists() && localFile.length() > 0L) {
            try {
                val contentUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", localFile)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = mimeType
                    putExtra(Intent.EXTRA_STREAM, contentUri)
                    if (!d.remoteUrl.isNullOrBlank()) putExtra(Intent.EXTRA_TEXT, "${d.name}\n${d.remoteUrl}")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(Intent.createChooser(intent, "Share Document").apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                return
            } catch (e: Exception) { e.printStackTrace() }
        }
        if (!d.remoteUrl.isNullOrBlank()) {
            try {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "Shared Document: ${d.name}\n${d.remoteUrl}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(Intent.createChooser(intent, "Share Document").apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                return
            } catch (e: Exception) { e.printStackTrace() }
        }
        Toast.makeText(context, "No file or link available to share.", Toast.LENGTH_SHORT).show()
    }

    val currentUid by vm.userId.collectAsState()
    val currentUserEmail by vm.userEmail.collectAsState()
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val canDelete = role == UserRole.ADMIN ||
        (!currentUid.isNullOrBlank() && doc?.uploadedBy?.trim().equals(currentUid?.trim(), ignoreCase = true)) ||
        (!currentUserEmail.isNullOrBlank() && doc?.uploadedBy?.trim().equals(currentUserEmail?.trim(), ignoreCase = true))

    if (showDeleteConfirm && doc != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete Document") },
            text = { Text("Delete \"${doc.name}\"? This cannot be undone.") },
            confirmButton = {
                Button(
                    onClick = {
                        vm.deleteDocument(doc.id)
                        showDeleteConfirm = false
                        onBack()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Document Details") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, null) } },
                actions = {
                    if (canDelete && doc != null) {
                        IconButton(onClick = { showDeleteConfirm = true }) {
                            Icon(Icons.Default.Delete, "Delete Document", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            )
        }
    ) { padding ->
        if (doc == null) {
            Box(modifier = Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(8.dp))
                    Text("Loading document...", style = MaterialTheme.typography.bodyMedium)
                }
            }
            return@Scaffold
        }

        val (icon, color) = when (doc.fileType) {
            DocumentType.PDF -> Icons.Default.PictureAsPdf to Color(0xFFE53935)
            DocumentType.DOCX -> Icons.Default.Description to Color(0xFF1976D2)
            DocumentType.XLSX -> Icons.Default.TableChart to Color(0xFF388E3C)
            DocumentType.IMAGE -> Icons.Default.Image to Color(0xFF7B1FA2)
            DocumentType.VIDEO -> Icons.Default.VideoFile to Color(0xFFE64A19)
            else -> Icons.Default.InsertDriveFile to MaterialTheme.colorScheme.onSurfaceVariant
        }

        LazyColumn(modifier = Modifier.padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item {
                Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.1f))) {
                    Column(modifier = Modifier.padding(24.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(modifier = Modifier.size(80.dp).background(color.copy(alpha = 0.2f), RoundedCornerShape(20.dp)), contentAlignment = Alignment.Center) {
                            Icon(icon, null, tint = color, modifier = Modifier.size(40.dp))
                        }
                        Text(doc.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        doc.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
                    }
                }
            }
            item {
                val usersList by vm.users.collectAsState()
                Card(shape = RoundedCornerShape(16.dp)) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        InfoRow(Icons.Default.Category, "Category", doc.category)
                        InfoRow(Icons.Default.Tag, "Type", doc.fileType.name)
                        InfoRow(Icons.Default.Numbers, "Version", "v${doc.version}")
                        InfoRow(Icons.Default.Person, "Uploaded By", resolveUploaderName(doc.uploadedBy, usersList))
                        InfoRow(Icons.Default.CalendarToday, "Last Updated", SimpleDateFormat("MMM d, yyyy h:mm a", Locale.getDefault()).format(Date(doc.updatedAt)))
                        if (doc.fileSize > 0) InfoRow(Icons.Default.Storage, "Size", formatFileSize(doc.fileSize))
                        val targetEmails = doc.allowedUserIds.filter { it.contains("@") }
                        if (targetEmails.isNotEmpty()) {
                            InfoRow(Icons.Default.Person, "Shared With", targetEmails.joinToString(", "))
                        } else if (doc.allowedUserIds.isNotEmpty()) {
                            InfoRow(Icons.Default.Person, "Shared With", doc.allowedUserIds.joinToString(", "))
                        } else {
                            InfoRow(Icons.Default.Lock, "Access", "Private (Admin only)")
                        }
                        if (doc.allowedRoles.isNotEmpty()) InfoRow(Icons.Default.Security, "Access Roles", doc.allowedRoles.joinToString(", "))
                    }
                }
            }
            if (openError != null) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer), shape = RoundedCornerShape(12.dp)) {
                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.Error, null, tint = MaterialTheme.colorScheme.error)
                            Text(openError!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                    }
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Primary open button
                    Button(
                        onClick = { openDocument(doc) },
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = EAPrimary),
                        enabled = !isOpening
                    ) {
                        if (isOpening) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = Color.White)
                            Spacer(Modifier.width(8.dp))
                            Text("Opening...", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        } else {
                            Icon(Icons.Default.OpenInNew, null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Open Document", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        }
                    }

                    OutlinedButton(
                        onClick = { shareDocument(doc) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Share, null)
                        Spacer(Modifier.width(4.dp))
                        Text("Share Document")
                    }
                }
            }
        }
    }
}

// =============================================================================
// ADD DOCUMENT SCREEN
// =============================================================================
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddDocumentScreen(onBack: () -> Unit, vm: AddDocumentViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val labelsJson by vm.fieldLabelsJson.collectAsState()
    val fieldOverrides = remember(labelsJson) { com.example.eaexecutiveassistant.features.maintenance.parseFieldLabels(labelsJson) }
    val documentTypeLabel = fieldOverrides["document_type"] ?: "Document Type"

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let {
            vm.selectedUri = it
            var disp = ""
            try {
                context.contentResolver.query(it, null, null, null, null)?.use { cursor ->
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (cursor.moveToFirst() && nameIdx >= 0) disp = cursor.getString(nameIdx) ?: ""
                }
            } catch (_: Exception) {}
            if (disp.isBlank()) disp = it.lastPathSegment ?: "Selected File"
            vm.selectedFileName = disp
            vm.name = if (disp.contains(".")) disp.substringBeforeLast(".") else disp
        }
    }

    var googleConnectionError by remember { mutableStateOf<String?>(null) }
    var isGoogleConnected by remember { mutableStateOf(false) }
    var connectedEmail by remember { mutableStateOf<String?>(null) }

    var autoUploadAfterConnect by remember { mutableStateOf(false) }
    var showUploadWithoutDriveDialog by remember { mutableStateOf(false) }

    val refreshGoogleStatus = {
        val account = GoogleSignIn.getLastSignedInAccount(context)
        val hasScope = account != null && (
            GoogleSignIn.hasPermissions(account, com.google.android.gms.common.api.Scope(DriveScopes.DRIVE_FILE))
            || account.grantedScopes.any { it.scopeUri.contains("drive", ignoreCase = true) }
        )
        isGoogleConnected = hasScope
        connectedEmail = account?.email
    }

    LaunchedEffect(Unit) {
        vm.resetForm()
        refreshGoogleStatus()
    }

    DisposableEffect(Unit) {
        onDispose {
            vm.resetForm()
        }
    }

    val gso = remember {
        GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(com.google.android.gms.common.api.Scope(DriveScopes.DRIVE_FILE))
            .build()
    }
    val googleSignInClient = remember { GoogleSignIn.getClient(context, gso) }

    val googleSignInLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        try {
            val account = task.getResult(com.google.android.gms.common.api.ApiException::class.java)
            val hasScope = account != null && (
                GoogleSignIn.hasPermissions(account, com.google.android.gms.common.api.Scope(DriveScopes.DRIVE_FILE))
                || account.grantedScopes.any { it.scopeUri.contains("drive", ignoreCase = true) }
            )
            isGoogleConnected = hasScope
            connectedEmail = account?.email
            googleConnectionError = null
            if (isGoogleConnected) {
                Toast.makeText(context, "Google Drive connected: ${account?.email}", Toast.LENGTH_SHORT).show()
                if (autoUploadAfterConnect) {
                    autoUploadAfterConnect = false
                    vm.save(context, onBack)
                }
            } else if (account != null) {
                googleConnectionError = "Drive permission not granted. Please allow Drive access to enable automatic document uploads."
                if (autoUploadAfterConnect) {
                    autoUploadAfterConnect = false
                    showUploadWithoutDriveDialog = true
                }
            }
        } catch (e: com.google.android.gms.common.api.ApiException) {
            isGoogleConnected = false
            googleConnectionError = when (e.statusCode) {
                10 -> "Developer Error: SHA-1 or Package Name mismatch."
                7 -> "Network Error: Check your internet connection."
                12501 -> "Sign-in cancelled."
                else -> "Connection failed (Error ${e.statusCode})"
            }
            if (autoUploadAfterConnect) {
                autoUploadAfterConnect = false
                showUploadWithoutDriveDialog = true
            }
        }
    }

    val userRole by vm.userRole.collectAsState()
    val chattedEmails by vm.chattedUserEmails.collectAsState()
    val myEm by vm.myEmail.collectAsState()

    val emailSuggestions = remember(chattedEmails, vm.targetUserEmail, myEm) {
        chattedEmails.filter { email ->
            email.isNotBlank() && !email.equals(myEm, ignoreCase = true) &&
            (vm.targetUserEmail.isBlank() || email.contains(vm.targetUserEmail.trim(), ignoreCase = true))
        }.take(8)
    }

    if (vm.showDriveDisabledNotice) {
        AlertDialog(
            onDismissRequest = { vm.showDriveDisabledNotice = false; onBack() },
            title = { Text("Google Drive API Not Enabled") },
            text = { Text("The document is saved in the app, but Google requires the Google Drive API to be enabled for project ea-assistant-e6e84 before files can be automatically uploaded to Google Drive accounts.\n\nTap 'Enable API' to open Google Cloud Console and click the blue 'ENABLE' button.") },
            confirmButton = {
                Button(onClick = {
                    vm.showDriveDisabledNotice = false
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://console.developers.google.com/apis/api/drive.googleapis.com/overview?project=717461771467")).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                    } catch (_: Exception) {}
                    onBack()
                }) { Text("Enable API") }
            },
            dismissButton = {
                TextButton(onClick = { vm.showDriveDisabledNotice = false; onBack() }) { Text("Done") }
            }
        )
    }

    if (showUploadWithoutDriveDialog) {
        AlertDialog(
            onDismissRequest = { showUploadWithoutDriveDialog = false },
            title = { Text("Google Drive Not Connected") },
            text = { Text("Google Drive was not connected. Do you want to upload this document to internal cloud storage anyway?") },
            confirmButton = {
                Button(onClick = {
                    showUploadWithoutDriveDialog = false
                    vm.save(context, onBack)
                }) { Text("Upload Anyway") }
            },
            dismissButton = {
                TextButton(onClick = { showUploadWithoutDriveDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (vm.isSaving) {
        androidx.compose.ui.window.Dialog(onDismissRequest = {}) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    CircularProgressIndicator()
                    Text("Uploading Document...", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (vm.targetUserEmail.isNotBlank())
                            "Uploading to Google Drive & sharing directly with ${vm.targetUserEmail}..."
                        else
                            "Uploading to Google Drive & internal cloud archive...",
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Upload Document") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, null) } }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier.padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Info banner
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)), shape = RoundedCornerShape(12.dp)) {
                Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Info, null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(18.dp).padding(top = 2.dp))
                    Column {
                        Text("Stored securely in Google Drive", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        Text("Target users will see this document in their Documents list and it automatically auto-saves to both the Admin's and the User's Google Drive accounts.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                }
            }

            // Google Drive status card
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (isGoogleConnected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f) else MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)
                ), 
                shape = RoundedCornerShape(12.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(
                            if (isGoogleConnected) Icons.Default.CloudDone else Icons.Default.CloudOff, 
                            null, 
                            tint = if (isGoogleConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                if (isGoogleConnected) "Google Drive Connected" else "Connect Google Drive Required", 
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (isGoogleConnected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                if (isGoogleConnected) 
                                    "Auto-uploads to your Drive ($connectedEmail) & shares with target email" 
                                else 
                                    "Required to automatically upload to your Drive and recipient's Google Drive", 
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        if (!isGoogleConnected) {
                            Button(
                                onClick = {
                                    googleSignInClient.signOut().addOnCompleteListener {
                                        googleSignInLauncher.launch(googleSignInClient.signInIntent)
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) { Text("Connect") }
                        } else {
                            IconButton(onClick = {
                                googleSignInClient.signOut().addOnCompleteListener {
                                    googleSignInClient.revokeAccess().addOnCompleteListener {
                                        isGoogleConnected = false; connectedEmail = null
                                        Toast.makeText(context, "Google Drive Disconnected", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }) { Icon(Icons.AutoMirrored.Filled.Logout, "Logout", tint = MaterialTheme.colorScheme.error) }
                        }
                    }
                    if (googleConnectionError != null) Text(googleConnectionError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                }
            }

            // File picker
            OutlinedCard(
                onClick = { launcher.launch("*/*") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                border = if (vm.selectedUri != null) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Box(modifier = Modifier.padding(32.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(if (vm.selectedUri != null) Icons.Default.CheckCircle else Icons.Default.Upload, null, modifier = Modifier.size(40.dp), tint = if (vm.selectedUri != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = vm.selectedFileName ?: "Tap to select a file",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (vm.selectedUri != null) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                        Text("PDF, DOCX, XLSX, Images, Videos", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            OutlinedTextField(value = vm.name, onValueChange = { vm.name = it }, label = { Text("Document Name") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), singleLine = true)
            OutlinedTextField(value = vm.description, onValueChange = { vm.description = it }, label = { Text("Description (optional)") }, modifier = Modifier.fillMaxWidth(), minLines = 2, shape = RoundedCornerShape(12.dp))
            OutlinedTextField(value = vm.category, onValueChange = { vm.category = it }, label = { Text(documentTypeLabel) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), singleLine = true)

            OutlinedTextField(
                value = vm.targetUserEmail,
                onValueChange = { vm.targetUserEmail = it },
                label = { Text("Target User Email (Optional)") },
                placeholder = { Text("e.g. user@gmail.com") },
                leadingIcon = { Icon(Icons.Default.Person, null) },
                trailingIcon = { if (vm.targetUserEmail.isNotBlank()) IconButton(onClick = { vm.targetUserEmail = "" }) { Icon(Icons.Default.Clear, null) } },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                singleLine = true,
                supportingText = {
                    if (vm.targetUserEmail.isBlank()) Text("Private: Only visible to uploader (admin)")
                    else Text("Access Granted: Visible to uploader and ${vm.targetUserEmail}")
                }
            )

            if (emailSuggestions.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Suggested Chat Contacts (tap to select):", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        emailSuggestions.forEach { suggestedEmail ->
                            SuggestionChip(
                                onClick = { vm.targetUserEmail = suggestedEmail },
                                label = { Text(suggestedEmail, style = MaterialTheme.typography.labelSmall) },
                                icon = { Icon(Icons.Default.Person, null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary) },
                                shape = RoundedCornerShape(10.dp)
                            )
                        }
                    }
                }
            }

            val errMsg = vm.errorMessage
            if (errMsg != null) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer), shape = RoundedCornerShape(12.dp)) {
                    Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Error, null, tint = MaterialTheme.colorScheme.error)
                        Text(errMsg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
            }

            if (vm.isSaving) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(4.dp))
                    Text("Uploading and saving document...", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            Spacer(Modifier.height(12.dp))

            Button(
                onClick = {
                    if (!isGoogleConnected) {
                        autoUploadAfterConnect = true
                        googleSignInClient.signOut().addOnCompleteListener {
                            googleSignInLauncher.launch(googleSignInClient.signInIntent)
                        }
                    } else {
                        vm.save(context, onBack)
                    }
                },
                enabled = (vm.selectedUri != null || vm.name.isNotBlank()) && !vm.isSaving,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                if (vm.isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.5.dp
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("Uploading & Saving...", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                } else {
                    Icon(Icons.Default.Upload, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Upload Document", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

// =============================================================================
// UTILITY FUNCTIONS
// =============================================================================

fun uriToDataUrl(context: android.content.Context, uri: Uri, mimeType: String): String? {
    return try {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        if (bytes.isEmpty() || bytes.size > 600_000) return null
        val base64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        "data:$mimeType;base64,$base64"
    } catch (e: Exception) { e.printStackTrace(); null }
}

/**
 * Robustly inspects the file name, extension, and actual content (magic bytes) to determine MIME type.
 */
fun detectMimeType(file: java.io.File, fileName: String, fileType: DocumentType): String {
    // 1. Try known file extensions and document type first
    val knownMime = getMimeTypeForFile(fileName, fileType)
    if (knownMime != "*/*" && knownMime != "application/octet-stream") return knownMime

    val diskMime = getMimeTypeForFile(file.name, fileType)
    if (diskMime != "*/*" && diskMime != "application/octet-stream") return diskMime

    // 2. Try MimeTypeMap fallback
    val ext = fileName.substringAfterLast('.', "").lowercase()
    if (ext.isNotBlank()) {
        val mimeFromExt = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        if (!mimeFromExt.isNullOrBlank()) return mimeFromExt
    }

    // 2. Try file name from disk
    val diskExt = file.name.substringAfterLast('.', "").lowercase()
    if (diskExt.isNotBlank() && diskExt != ext) {
        val mimeFromDiskExt = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(diskExt)
        if (!mimeFromDiskExt.isNullOrBlank()) return mimeFromDiskExt
    }

    // 3. Inspect magic bytes of the file content
    try {
        if (file.exists() && file.length() >= 4L) {
            file.inputStream().use { stream ->
                val header = ByteArray(32)
                val bytesRead = stream.read(header)
                if (bytesRead >= 4) {
                    // PDF: %PDF
                    if (header[0] == 0x25.toByte() && header[1] == 0x50.toByte() && header[2] == 0x44.toByte() && header[3] == 0x46.toByte()) {
                        return "application/pdf"
                    }
                    // JPEG: FF D8 FF
                    if (header[0] == 0xFF.toByte() && header[1] == 0xD8.toByte() && header[2] == 0xFF.toByte()) {
                        return "image/jpeg"
                    }
                    // PNG: 89 50 4E 47
                    if (header[0] == 0x89.toByte() && header[1] == 0x50.toByte() && header[2] == 0x4E.toByte() && header[3] == 0x47.toByte()) {
                        return "image/png"
                    }
                    // GIF: GIF8
                    if (header[0] == 0x47.toByte() && header[1] == 0x49.toByte() && header[2] == 0x46.toByte() && header[3] == 0x38.toByte()) {
                        return "image/gif"
                    }
                    // ZIP-based (DOCX, XLSX, APK, ZIP): PK 03 04
                    if (header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() && header[2] == 0x03.toByte() && header[3] == 0x04.toByte()) {
                        return when (fileType) {
                            DocumentType.DOCX -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                            DocumentType.XLSX -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                            else -> "application/zip"
                        }
                    }
                    // MP4: ....ftyp
                    if (bytesRead >= 8 && header[4] == 0x66.toByte() && header[5] == 0x74.toByte() && header[6] == 0x79.toByte() && header[7] == 0x70.toByte()) {
                        return "video/mp4"
                    }
                }
            }
        }
    } catch (_: Exception) {}

    // 4. Fallback based on DocumentType
    return when (fileType) {
        DocumentType.PDF -> "application/pdf"
        DocumentType.DOCX -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        DocumentType.XLSX -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        DocumentType.IMAGE -> "image/*"
        DocumentType.VIDEO -> "video/*"
        else -> "application/octet-stream"
    }
}

/**
 * Downloads a remote document to local storage.
 * Handles Firebase Storage URLs, Google Drive viewer links, base64 data URLs.
 */
suspend fun downloadRemoteDocumentLocally(
    context: android.content.Context,
    docId: String,
    remoteUrl: String,
    fileName: String,
    driveRepo: GoogleDriveRepository? = null
): java.io.File? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    try {
        val targetFile = java.io.File(context.filesDir, "documents/${docId}_$fileName")
        targetFile.parentFile?.mkdirs()

        when {
            remoteUrl.startsWith("data:") -> {
                val base64Data = remoteUrl.substringAfter("base64,")
                val bytes = android.util.Base64.decode(base64Data, android.util.Base64.DEFAULT)
                targetFile.writeBytes(bytes)
            }
            remoteUrl.contains("firebasestorage.googleapis.com") || remoteUrl.startsWith("gs://") -> {
                var downloaded = false
                try {
                    val storage = try {
                        com.google.firebase.storage.FirebaseStorage.getInstance("gs://ea-assistant-e6e84.firebasestorage.app")
                    } catch (_: Exception) {
                        com.google.firebase.storage.FirebaseStorage.getInstance()
                    }
                    storage.getReferenceFromUrl(remoteUrl).getFile(targetFile).await()
                    downloaded = targetFile.exists() && targetFile.length() > 0L
                } catch (e: Exception) { e.printStackTrace() }

                if (!downloaded) {
                    try {
                        val url = java.net.URL(remoteUrl)
                        val connection = url.openConnection() as java.net.HttpURLConnection
                        connection.instanceFollowRedirects = true
                        connection.connectTimeout = 15_000
                        connection.readTimeout = 60_000
                        connection.connect()
                        if (connection.responseCode in 200..299) {
                            connection.inputStream.use { input ->
                                java.io.FileOutputStream(targetFile).use { output -> input.copyTo(output) }
                            }
                        }
                    } catch (e: Exception) { e.printStackTrace() }
                }
            }
            remoteUrl.contains("drive.google.com") || remoteUrl.contains("docs.google.com") -> {
                val fileId = extractDriveFileIdFromUrl(remoteUrl)
                if (fileId != null) {
                    var downloaded = false
                    if (driveRepo != null) {
                        try {
                            downloaded = driveRepo.downloadDriveFile(fileId, targetFile)
                        } catch (_: Exception) {}
                    }
                    if (!downloaded) {
                        val downloadUrls = listOf(
                            "https://drive.usercontent.google.com/download?id=$fileId&export=download&confirm=t",
                            "https://drive.google.com/uc?export=download&id=$fileId&confirm=t",
                            "https://docs.google.com/uc?export=download&id=$fileId&confirm=t"
                        )
                        for (downloadUrl in downloadUrls) {
                        try {
                            var currentUrl = downloadUrl
                            for (redirectCount in 0..4) {
                                val url = java.net.URL(currentUrl)
                                val connection = url.openConnection() as java.net.HttpURLConnection
                                connection.instanceFollowRedirects = true
                                connection.connectTimeout = 15_000
                                connection.readTimeout = 30_000
                                connection.setRequestProperty("User-Agent", "Mozilla/5.0")
                                val code = connection.responseCode
                                if (code in 300..399) {
                                    val loc = connection.getHeaderField("Location") ?: break
                                    currentUrl = loc
                                    continue
                                }
                                if (code in 200..299) {
                                    val cType = connection.contentType ?: ""
                                    if (cType.contains("text/html") && !fileName.endsWith(".html", ignoreCase = true)) {
                                        break
                                    }
                                    connection.inputStream.use { input ->
                                        java.io.FileOutputStream(targetFile).use { output -> input.copyTo(output) }
                                    }
                                    if (targetFile.exists() && targetFile.length() > 0L) {
                                        downloaded = true
                                        break
                                    }
                                }
                                break
                            }
                        } catch (e: Exception) { e.printStackTrace() }
                        if (downloaded) break
                    }
                }
            }
        }
        else -> {
                val url = java.net.URL(remoteUrl)
                val connection = url.openConnection() as java.net.HttpURLConnection
                connection.instanceFollowRedirects = true
                connection.connectTimeout = 15_000
                connection.readTimeout = 60_000
                connection.connect()
                if (connection.responseCode in 200..299) {
                    connection.inputStream.use { input ->
                        java.io.FileOutputStream(targetFile).use { output -> input.copyTo(output) }
                    }
                }
            }
        }

        if (targetFile.exists() && targetFile.length() > 0L) targetFile else null
    } catch (e: Exception) { e.printStackTrace(); null }
}

private fun extractDriveFileIdFromUrl(url: String): String? {
    val fileDMatch = Regex("/file/d/([a-zA-Z0-9_-]+)").find(url)
    if (fileDMatch != null) return fileDMatch.groupValues[1]
    val idParamMatch = Regex("[?&]id=([a-zA-Z0-9_-]+)").find(url)
    if (idParamMatch != null) return idParamMatch.groupValues[1]
    return null
}

private fun resolveLocalFile(context: android.content.Context, pathString: String?): java.io.File? {
    if (pathString.isNullOrBlank()) return null
    return try {
        val uri = Uri.parse(pathString)
        val file = when {
            uri.scheme == "file" -> java.io.File(uri.path ?: "")
            uri.scheme == null -> java.io.File(pathString)
            else -> null
        }
        if (file != null && file.exists() && file.length() > 0L) file else null
    } catch (_: Exception) { null }
}

private fun getMimeTypeForFile(fileName: String, fileType: DocumentType): String {
    val ext = fileName.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "pdf" -> "application/pdf"
        "doc" -> "application/msword"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xls" -> "application/vnd.ms-excel"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "mp4" -> "video/mp4"
        "mov" -> "video/quicktime"
        "txt" -> "text/plain"
        else -> getMimeTypeFromDocumentType(fileType)
    }
}

private fun getMimeTypeFromDocumentType(type: DocumentType): String {
    return when (type) {
        DocumentType.PDF -> "application/pdf"
        DocumentType.DOCX -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        DocumentType.XLSX -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        DocumentType.IMAGE -> "image/*"
        DocumentType.VIDEO -> "video/*"
        else -> "*/*"
    }
}

private fun getMimeTypeFromExtension(ext: String): String {
    return when (ext.uppercase()) {
        "PDF" -> "application/pdf"
        "DOC", "DOCX" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "XLS", "XLSX" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "PNG" -> "image/png"
        "JPG", "JPEG" -> "image/jpeg"
        "MP4" -> "video/mp4"
        "MOV" -> "video/quicktime"
        "TXT" -> "text/plain"
        else -> "application/octet-stream"
    }
}

private fun formatFileSize(bytes: Long): String {
    return when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        bytes < 1024 * 1024 * 1024 -> "${bytes / (1024 * 1024)} MB"
        else -> "${bytes / (1024 * 1024 * 1024)} GB"
    }
}

@Composable
private fun InfoRow(icon: ImageVector, label: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp).padding(top = 2.dp))
        Column {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

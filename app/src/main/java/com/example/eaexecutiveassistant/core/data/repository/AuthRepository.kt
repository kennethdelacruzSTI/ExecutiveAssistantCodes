package com.example.eaexecutiveassistant.core.data.repository

import android.content.Context
import com.example.eaexecutiveassistant.core.data.local.AppDatabase
import com.example.eaexecutiveassistant.core.data.local.dao.AuditLogDao
import com.example.eaexecutiveassistant.core.data.local.dao.MessageDao
import com.example.eaexecutiveassistant.core.data.local.dao.UserDao
import com.example.eaexecutiveassistant.core.data.local.entity.AuditLogEntity
import com.example.eaexecutiveassistant.core.data.local.entity.UserEntity
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.example.eaexecutiveassistant.core.domain.model.User
import com.example.eaexecutiveassistant.core.domain.model.UserRole
import com.example.eaexecutiveassistant.core.domain.model.toDomain
import com.example.eaexecutiveassistant.core.notifications.EAForegroundService
import com.example.eaexecutiveassistant.core.sync.SyncManager
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

sealed class AuthResult {
    data class Success(val user: User) : AuthResult()
    data class Error(val message: String) : AuthResult()
    object Loading : AuthResult()
}

@Singleton
class AuthRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val firebaseAuth: FirebaseAuth,
    private val firestore: FirebaseFirestore,
    private val db: AppDatabase,
    private val userDao: UserDao,
    private val messageDao: MessageDao,
    private val auditLogDao: AuditLogDao,
    private val prefs: EAPreferences,
    private val syncManager: SyncManager,
    private val driveRepo: GoogleDriveRepository
) {
    val currentUser: Flow<User?> = prefs.userId.map { uid ->
        uid?.let { userDao.getUserById(it)?.toDomain() }
    }

    suspend fun signIn(email: String, password: String): AuthResult {
        try {
            val result = firebaseAuth.signInWithEmailAndPassword(email, password).await()
            val firebaseUser = result.user ?: return AuthResult.Error("Sign-in failed")
            val uid = firebaseUser.uid

            // EMAIL VERIFICATION CHECK
            if (!firebaseUser.isEmailVerified) {
                firebaseAuth.signOut()
                return AuthResult.Error("Email not verified. Please check your email inbox and click the verification link before signing in.")
            }

            // Fetch user profile from Firestore
            val docSnap = try {
                firestore.collection("users").document(uid).get().await()
            } catch (e: Exception) {
                null
            }

            val isDeletedDoc = docSnap?.getBoolean("isDeleted") == true
            if (docSnap == null || !docSnap.exists() || isDeletedDoc) {
                // Account not found in Database or marked as deleted.
                // Is this a first-time system setup?
                val allUsersSnap = try {
                    firestore.collection("users").limit(1).get().await()
                } catch (e: Exception) { null }

                if (allUsersSnap != null && allUsersSnap.isEmpty) {
                    // This is the VERY first user — auto-provision as ADMIN
                    val name = email.substringBefore("@").replaceFirstChar { it.uppercase() }
                    val role = UserRole.ADMIN.name
                    val userData = hashMapOf(
                        "id" to uid, "email" to email, "displayName" to name,
                        "role" to role, "isActive" to true, "isDeleted" to false,
                        "createdAt" to System.currentTimeMillis()
                    )
                    firestore.collection("users").document(uid).set(userData).await()
                    
                    prefs.saveSession(uid, email, name, role)
                    userDao.insertUser(UserEntity(
                        id = uid, email = email, displayName = name,
                        role = role, isActive = true,
                        createdAt = System.currentTimeMillis(), updatedAt = System.currentTimeMillis()
                    ))
                    messageDao.updateSenderName(uid, name)
                    return AuthResult.Success(User(id = uid, email = email, displayName = name, role = UserRole.ADMIN))
                } else {
                    // This account was deleted or no longer exists. Deny sign-in!
                    firebaseAuth.signOut()
                    return AuthResult.Error("This account has been deleted. Please register for a new account.")
                }
            }

            // CHECK IF USER IS ACTIVE / UNLOCKED
            val isActive = docSnap.getBoolean("isActive") ?: true
            if (!isActive) {
                firebaseAuth.signOut()
                return AuthResult.Error("Your account has been locked by an administrator. Please contact your system admin for assistance.")
            }

            val rawRole = docSnap.getString("role") ?: "USER"
            val role = if (rawRole == "SUPER_ADMIN") "ADMIN" else rawRole
            val name = docSnap.getString("displayName")?.takeIf { it.isNotBlank() }
                ?: firebaseUser.displayName?.takeIf { it.isNotBlank() }
                ?: email.substringBefore("@").replaceFirstChar { it.uppercase() }

            // Clear all stale local Room DB tables from previous user sessions to ensure 100% data isolation
            try {
                withContext(Dispatchers.IO) {
                    db.clearAllTables()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }

            // Save session & update local UserDao & MessageDao
            prefs.saveSession(uid, email, name, role)
            prefs.setTermsPending(docSnap.getBoolean("termsAccepted") != true)
            userDao.insertUser(UserEntity(
                id = uid, email = email, displayName = name,
                role = role, isActive = true,
                createdAt = System.currentTimeMillis(), updatedAt = System.currentTimeMillis()
            ))
            messageDao.updateSenderName(uid, name)
            syncFcmToken()

            auditLogDao.insertLog(AuditLogEntity(
                id = UUID.randomUUID().toString(),
                userId = uid, action = "SIGN_IN",
                entityType = "AUTH", entityId = uid
            ))
            
            // Trigger an immediate sync to pull down latest data
            syncManager.triggerImmediateSync()

            return AuthResult.Success(User(
                id = uid, email = email, displayName = name,
                role = try { UserRole.valueOf(role) } catch (_: Exception) { UserRole.USER }
            ))

        } catch (e: Exception) {
            // AUTHENTICATION FAILED OR NETWORK ERROR

            // Check if this was a "deleted user" case that we already handled
            if (e.message?.contains("Access Denied") == true) {
                return AuthResult.Error(e.message ?: "Access Denied")
            }

            // Check if we should allow offline login
            // If the error is likely a network issue (not a wrong password)
            val isNetworkIssue = e is com.google.firebase.FirebaseNetworkException ||
                                e.message?.contains("network", ignoreCase = true) == true

            if (isNetworkIssue) {
                val cachedUser = userDao.getUserByEmail(email)
                if (cachedUser != null) {
                    prefs.saveSession(cachedUser.id, cachedUser.email, cachedUser.displayName, cachedUser.role)
                    return AuthResult.Success(cachedUser.toDomain())
                }
            }

            return AuthResult.Error(e.message ?: "Authentication failed")
        }
    }


    suspend fun signOut() {
        val uid = prefs.userId.firstOrNull()
        uid?.let {
            try {
                auditLogDao.insertLog(AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    userId = it, action = "SIGN_OUT", entityType = "AUTH", entityId = it
                ))
            } catch (_: Exception) {}
        }
        try {
            firebaseAuth.signOut()
        } catch (_: Exception) {}
        try {
            prefs.clearSession()
        } catch (_: Exception) {}
        try {
            withContext(Dispatchers.IO) {
                db.clearAllTables()
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        clearLocalFiles()
        try {
            EAForegroundService.stopService(context)
        } catch (_: Exception) {}
    }

    suspend fun createUser(email: String, password: String, displayName: String, role: UserRole): AuthResult {
        val trimmedEmail = email.trim()
        val lowerEmail = trimmedEmail.lowercase()
        return try {
            // 1. Check if an account with this email address already exists in Firestore
            val existingFirestoreDocs = try {
                firestore.collection("users")
                    .whereEqualTo("email", trimmedEmail)
                    .get()
                    .await()
            } catch (_: Exception) { null }

            val activeExisting = existingFirestoreDocs?.documents?.firstOrNull { doc ->
                doc.getBoolean("isDeleted") != true
            }

            if (activeExisting != null) {
                return AuthResult.Error("An account with the email '$trimmedEmail' already exists.")
            }

            // Clean up any stale deleted local Room DB entity
            userDao.deleteUserByEmail(trimmedEmail)
            userDao.deleteUserByEmail(lowerEmail)

            // Use secondary Firebase App instance so Admin's active FirebaseAuth session is NEVER disturbed
            val secondaryApp = try {
                com.google.firebase.FirebaseApp.getInstance("secondary")
            } catch (_: Exception) {
                com.google.firebase.FirebaseApp.initializeApp(context, com.google.firebase.FirebaseApp.getInstance().options, "secondary")
            }
            val secondaryAuth = FirebaseAuth.getInstance(secondaryApp)

            // Attempt to create user in secondary Firebase Auth instance
            val firebaseUser = try {
                val result = secondaryAuth.createUserWithEmailAndPassword(trimmedEmail, password).await()
                result.user
            } catch (collisionEx: Exception) {
                val isCollision = collisionEx is com.google.firebase.auth.FirebaseAuthUserCollisionException || 
                                  collisionEx.message?.contains("already in use", ignoreCase = true) == true ||
                                  collisionEx.message?.contains("already exists", ignoreCase = true) == true

                if (isCollision) {
                    return AuthResult.Error("An account with the email '$trimmedEmail' already exists.")
                } else {
                    throw collisionEx
                }
            }

            if (firebaseUser == null) {
                return AuthResult.Error("Failed to create user.")
            }

            val uid = firebaseUser.uid

            // Update Firebase Auth user profile on secondary instance
            try {
                val profileUpdates = com.google.firebase.auth.userProfileChangeRequest {
                    this.displayName = displayName
                }
                firebaseUser.updateProfile(profileUpdates).await()
            } catch (e: Exception) {
                e.printStackTrace()
            }

            // Send Verification Link
            try {
                firebaseUser.sendEmailVerification().await()
            } catch (e: Exception) {
                e.printStackTrace()
            }

            // Sign out from secondary auth instance so it stays clean
            try {
                secondaryAuth.signOut()
            } catch (_: Exception) {}

            // Create/overwrite user profile document in Firestore cleanly
            val userData = hashMapOf(
                "id" to uid, "email" to trimmedEmail, "displayName" to displayName,
                "role" to role.name, "isActive" to true, "isDeleted" to false,
                "isRegistered" to true,
                "termsAccepted" to false,
                "createdAt" to System.currentTimeMillis(), "updatedAt" to System.currentTimeMillis()
            )
            firestore.collection("users").document(uid).set(userData).await()
            prefs.setTermsPending(true)

            val currentUserId = prefs.userId.firstOrNull() ?: ""
            auditLogDao.insertLog(AuditLogEntity(
                id = UUID.randomUUID().toString(),
                userId = currentUserId, action = "CREATE_USER",
                entityType = "USER", entityId = uid, details = "role=${role.name}"
            ))

            // Insert into local UserDao & update MessageDao
            userDao.insertUser(UserEntity(
                id = uid, email = trimmedEmail, displayName = displayName,
                role = role.name, isActive = true,
                createdAt = System.currentTimeMillis(), updatedAt = System.currentTimeMillis()
            ))
            messageDao.updateSenderName(uid, displayName)

            // Automatically add to Admin's personnel list
            prefs.addPersonnelId(uid)

            AuthResult.Success(User(id = uid, email = trimmedEmail, displayName = displayName, role = role))
        } catch (e: Exception) {
            AuthResult.Error(e.message ?: "Failed to create user")
        }
    }

    suspend fun resendVerificationEmail(email: String, password: String): AuthResult {
        return try {
            val result = firebaseAuth.signInWithEmailAndPassword(email, password).await()
            val firebaseUser = result.user ?: return AuthResult.Error("User not found")
            firebaseUser.sendEmailVerification().await()
            firebaseAuth.signOut()
            AuthResult.Success(User(id = firebaseUser.uid, email = email, displayName = "", role = UserRole.USER))
        } catch (e: Exception) {
            AuthResult.Error(e.message ?: "Failed to resend verification email")
        }
    }

    suspend fun signInWithGoogleAccount(
        idToken: String?,
        email: String,
        displayName: String,
        role: UserRole = UserRole.USER,
        isSignUp: Boolean = false
    ): AuthResult {
        val finalEmail = email.trim().lowercase()
        val finalName = displayName.trim().ifBlank { finalEmail.substringBefore("@").replaceFirstChar { it.uppercase() } }

        if (finalEmail.isBlank()) {
            return AuthResult.Error("Unable to retrieve email from Google Account")
        }

        return try {
            // PRE-AUTHENTICATION REGISTRATION CHECK FOR LOGIN FLOW:
            // Check Firestore BEFORE attempting Firebase Auth or creating any user profile
            var existingDoc: com.google.firebase.firestore.DocumentSnapshot? = null
            if (!isSignUp) {
                val firestoreSnap = try {
                    firestore.collection("users")
                        .whereEqualTo("email", finalEmail)
                        .get().await()
                } catch (e: Exception) { null }

                val lockedDoc = firestoreSnap?.documents?.firstOrNull { doc ->
                    doc.getBoolean("isDeleted") != true &&
                    doc.getBoolean("isActive") == false
                }
                if (lockedDoc != null) {
                    firebaseAuth.signOut()
                    return AuthResult.Error("Your account has been locked by an administrator. Please contact your system admin for assistance.")
                }

                existingDoc = firestoreSnap?.documents?.firstOrNull { doc ->
                    doc.getBoolean("isDeleted") != true &&
                    doc.getBoolean("isActive") != false &&
                    doc.getBoolean("isRegistered") == true
                }

                if (existingDoc == null) {
                    firebaseAuth.signOut()
                    return AuthResult.Error("No registered account found for $finalEmail. Please tap 'CREATE NEW ACCOUNT' to register first.")
                }
            }

            val uid: String
            if (!idToken.isNullOrBlank()) {
                val credential = com.google.firebase.auth.GoogleAuthProvider.getCredential(idToken, null)
                val authResult = firebaseAuth.signInWithCredential(credential).await()
                val firebaseUser = authResult.user ?: return AuthResult.Error("Google Authentication failed")
                uid = firebaseUser.uid
            } else {
                val existing = firestore.collection("users").whereEqualTo("email", finalEmail).get().await()
                if (!existing.isEmpty) {
                    uid = existing.documents.first().id
                } else {
                    val currentUser = firebaseAuth.currentUser
                    uid = currentUser?.uid ?: UUID.randomUUID().toString()
                }
            }

            userDao.deleteUserByEmail(finalEmail)

            val userDoc = existingDoc ?: try {
                firestore.collection("users").document(uid).get().await().takeIf { it.exists() }
            } catch (_: Exception) { null }

            val existingRole = if (isSignUp) role.name else (userDoc?.getString("role")?.takeIf { it.isNotBlank() } ?: role.name)
            val existingName = userDoc?.getString("displayName")?.takeIf { it.isNotBlank() } ?: finalName

            val isTermsAccepted = userDoc?.getBoolean("termsAccepted") == true
            val userData = hashMapOf(
                "id" to uid,
                "email" to finalEmail,
                "displayName" to existingName,
                "role" to existingRole,
                "isActive" to true,
                "isDeleted" to false,
                "isRegistered" to true,
                "termsAccepted" to isTermsAccepted,
                "createdAt" to (userDoc?.getLong("createdAt") ?: System.currentTimeMillis()),
                "updatedAt" to System.currentTimeMillis()
            )
            firestore.collection("users").document(uid).set(userData, com.google.firebase.firestore.SetOptions.merge()).await()

            userDao.insertUser(UserEntity(
                id = uid, email = finalEmail, displayName = existingName,
                role = existingRole, isActive = true,
                createdAt = System.currentTimeMillis(), updatedAt = System.currentTimeMillis()
            ))
            messageDao.updateSenderName(uid, existingName)
            prefs.saveSession(uid, finalEmail, existingName, existingRole)
            prefs.setTermsPending(!isTermsAccepted)
            syncFcmToken()
            syncManager.triggerImmediateSync()

            AuthResult.Success(User(id = uid, email = finalEmail, displayName = existingName, role = try { UserRole.valueOf(existingRole) } catch (_: Exception) { UserRole.USER }))
        } catch (e: Exception) {
            e.printStackTrace()
            AuthResult.Error(e.message ?: "Google Sign-In failed")
        }
    }

    suspend fun updateUserRole(userId: String, newRole: UserRole): Boolean {
        return try {
            firestore.collection("users").document(userId).update("role", newRole.name).await()
            val entity = userDao.getUserById(userId)?.copy(role = newRole.name)
            entity?.let { userDao.updateUser(it) }
            true
        } catch (e: Exception) { false }
    }

    suspend fun sendPasswordlessEmailLink(email: String): Result<String> {
        val target = email.trim()
        if (target.isBlank() || !target.contains("@")) return Result.failure(Exception("Please enter a valid email address"))

        return try {
            val actionCodeSettings = com.google.firebase.auth.ActionCodeSettings.newBuilder()
                .setUrl("https://ea-assistant-e6e84.firebaseapp.com/login")
                .setHandleCodeInApp(true)
                .setAndroidPackageName("com.example.eaexecutiveassistant", true, "12")
                .build()

            firebaseAuth.sendSignInLinkToEmail(target, actionCodeSettings).await()
            prefs.savePendingEmailLink(target)
            Result.success("Passwordless sign-in link dispatched to $target")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun completePasswordlessSignIn(emailLink: String): AuthResult {
        return try {
            if (!firebaseAuth.isSignInWithEmailLink(emailLink)) {
                return AuthResult.Error("Invalid authentication link")
            }

            val email = prefs.pendingEmailLink.firstOrNull() ?: ""
            if (email.isBlank()) {
                return AuthResult.Error("Pending email link session expired. Please request a new link.")
            }

            val result = firebaseAuth.signInWithEmailLink(email, emailLink).await()
            val firebaseUser = result.user ?: return AuthResult.Error("Passwordless sign-in failed")
            val uid = firebaseUser.uid

            // Fetch or provision user profile in Firestore
            var docSnap = try {
                firestore.collection("users").document(uid).get().await()
            } catch (e: Exception) { null }

            if (docSnap == null || !docSnap.exists()) {
                val name = email.substringBefore("@").replaceFirstChar { it.uppercase() }
                val role = UserRole.USER.name
                val userData = hashMapOf(
                    "id" to uid, "email" to email, "displayName" to name,
                    "role" to role, "isActive" to true,
                    "createdAt" to System.currentTimeMillis()
                )
                firestore.collection("users").document(uid).set(userData).await()
                docSnap = firestore.collection("users").document(uid).get().await()
            }

            val isActive = docSnap?.getBoolean("isActive") ?: true
            if (!isActive) {
                firebaseAuth.signOut()
                return AuthResult.Error("Your account has been deactivated. Please contact the administrator.")
            }

            val rawRole = docSnap?.getString("role") ?: "USER"
            val role = if (rawRole == "SUPER_ADMIN") "ADMIN" else rawRole
            val name = docSnap?.getString("displayName") ?: email

            prefs.saveSession(uid, email, name, role)
            prefs.clearPendingEmailLink()

            auditLogDao.insertLog(AuditLogEntity(
                id = UUID.randomUUID().toString(),
                userId = uid, action = "SIGN_IN_PASSWORDLESS_LINK",
                entityType = "AUTH", entityId = uid
            ))

            syncManager.triggerImmediateSync()

            AuthResult.Success(User(
                id = uid, email = email, displayName = name,
                role = try { UserRole.valueOf(role) } catch (_: Exception) { UserRole.USER }
            ))
        } catch (e: Exception) {
            AuthResult.Error(e.message ?: "Passwordless sign-in failed")
        }
    }

    suspend fun setUserActiveStatus(userId: String, isActive: Boolean): Boolean {
        return try {
            firestore.collection("users").document(userId).update("isActive", isActive).await()
            userDao.setUserActiveStatus(userId, isActive)
            val currentUserId = prefs.userId.firstOrNull() ?: ""
            val action = if (isActive) "UNLOCK_USER" else "LOCK_USER"
            try {
                auditLogDao.insertLog(AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    userId = currentUserId, action = action,
                    entityType = "USER", entityId = userId
                ))
            } catch (_: Exception) {}
            true
        } catch (e: Exception) { false }
    }

    suspend fun deactivateUser(userId: String): Boolean {
        return try {
            firestore.collection("users").document(userId).update("isActive", false).await()
            userDao.deactivateUser(userId)
            true
        } catch (e: Exception) { false }
    }

    suspend fun deactivateMyAccount(): Boolean {
        val uid = firebaseAuth.currentUser?.uid ?: return false
        return try {
            // 1. Update Firestore
            firestore.collection("users").document(uid).update("isActive", false).await()
            
            // 2. Update Local DB
            userDao.deactivateUser(uid)
            
            // 3. Log the action
            auditLogDao.insertLog(AuditLogEntity(
                id = UUID.randomUUID().toString(),
                userId = uid, action = "SELF_DEACTIVATE_ACCOUNT",
                entityType = "USER", entityId = uid
            ))
            
            // 4. Sign out
            signOut()
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun clearLocalFiles() {
        try {
            val docsDir = java.io.File(context.filesDir, "documents")
            if (docsDir.exists()) docsDir.deleteRecursively()

            val proofsDir = java.io.File(context.filesDir, "proofs")
            if (proofsDir.exists()) proofsDir.deleteRecursively()

            val cacheFiles = context.cacheDir.listFiles()
            if (cacheFiles != null) {
                for (f in cacheFiles) {
                    try { f.deleteRecursively() } catch (_: Exception) {}
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private suspend fun clearAllLocalData() {
        withContext(Dispatchers.IO) {
            // 1. Wipe Room SQLite database completely
            try {
                db.clearAllTables()
            } catch (e: Exception) {
                e.printStackTrace()
            }

            // Fallback: manually truncate all SQLite tables
            try {
                val tables = listOf(
                    "users", "calendar_events", "contacts", "interaction_logs",
                    "tasks", "documents", "messages", "channels", "sync_queue",
                    "audit_logs", "vault_entries", "custom_trackers", "tracker_entries", "saved_reports"
                )
                val sdb = db.openHelper.writableDatabase
                for (t in tables) {
                    try { sdb.execSQL("DELETE FROM $t") } catch (_: Exception) {}
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }

            // 2. Wipe cached files, documents, proofs, and temp files
            clearLocalFiles()
        }
    }

    private suspend fun purgeAllCloudUserData(uid: String, email: String) = withContext(NonCancellable + Dispatchers.IO) {
        val cleanEmail = email.trim()
        val lowerEmail = cleanEmail.lowercase()
        val cleanUid = uid.trim().lowercase()

        val userDoc = try { firestore.collection("users").document(uid).get().await() } catch (_: Exception) { null }
        val docEmail = userDoc?.getString("email")?.trim()?.lowercase() ?: ""
        val docName = userDoc?.getString("displayName")?.trim()?.lowercase() ?: ""

        val userIdentifiers = setOfNotNull(
            cleanUid.ifBlank { null },
            lowerEmail.ifBlank { null },
            docEmail.ifBlank { null },
            docName.ifBlank { null }
        )

        // 1. Delete user's tasks from Firestore (and task proof images from Firebase Storage)
        try {
            val matchingTaskDocs = mutableListOf<com.google.firebase.firestore.DocumentSnapshot>()

            // Query by user identifiers to pass Firestore rule security checks
            for (identifier in userIdentifiers) {
                try {
                    val assignedToSnap = firestore.collection("tasks").whereEqualTo("assignedTo", identifier).get().await()
                    matchingTaskDocs.addAll(assignedToSnap.documents)
                } catch (_: Exception) {}
                try {
                    val assignedBySnap = firestore.collection("tasks").whereEqualTo("assignedBy", identifier).get().await()
                    matchingTaskDocs.addAll(assignedBySnap.documents)
                } catch (_: Exception) {}
            }

            // Fallback scan if admin/privileged user is executing account deletion
            try {
                val tasksSnap = firestore.collection("tasks").get().await()
                for (doc in tasksSnap.documents) {
                    val assignedToRaw = (doc.getString("assignedTo") ?: "").trim().lowercase()
                    val assignedByRaw = (doc.getString("assignedBy") ?: "").trim().lowercase()
                    val targetTokens = assignedToRaw.split(",", ";", " ").map { it.trim() }.filter { it.isNotBlank() }

                    if (userIdentifiers.contains(assignedToRaw) || targetTokens.any { userIdentifiers.contains(it) } || userIdentifiers.contains(assignedByRaw)) {
                        matchingTaskDocs.add(doc)
                    }
                }
            } catch (_: Exception) {}

            val distinctTaskDocs = matchingTaskDocs.distinctBy { it.id }
            for (doc in distinctTaskDocs) {
                val proofUrl = doc.getString("proofImageUrl")
                if (!proofUrl.isNullOrBlank() && (proofUrl.contains("firebasestorage.googleapis.com") || proofUrl.contains("gs://"))) {
                    try {
                        com.google.firebase.storage.FirebaseStorage.getInstance().getReferenceFromUrl(proofUrl).delete().await()
                    } catch (_: Exception) {}
                }
                try {
                    firestore.collection("tasks").document(doc.id).update("isDeleted", true, "updatedAt", System.currentTimeMillis()).await()
                } catch (_: Exception) {}
                try {
                    firestore.collection("tasks").document(doc.id).delete().await()
                } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // 2. Delete user's calendar events from Firestore
        try {
            val eventsSnap = firestore.collection("events").get().await()
            for (doc in eventsSnap.documents) {
                val createdBy = doc.getString("createdBy") ?: ""
                val attendees = (doc.get("attendees") as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
                if (createdBy == uid || createdBy.equals(cleanEmail, ignoreCase = true)) {
                    try {
                        firestore.collection("events").document(doc.id).delete().await()
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                } else if (attendees.contains(uid) || attendees.any { it.equals(cleanEmail, ignoreCase = true) }) {
                    val updatedAttendees = attendees.filter { it != uid && !it.equals(cleanEmail, ignoreCase = true) }
                    try {
                        firestore.collection("events").document(doc.id).update("attendees", updatedAttendees).await()
                    } catch (_: Exception) {}
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // 3. Delete user's contacts from Firestore
        try {
            val contactsSnap = firestore.collection("contacts").get().await()
            for (doc in contactsSnap.documents) {
                val createdBy = doc.getString("createdBy") ?: ""
                val docEmail = doc.getString("email") ?: ""
                if (createdBy == uid || createdBy.equals(cleanEmail, ignoreCase = true) ||
                    (docEmail.isNotBlank() && docEmail.equals(cleanEmail, ignoreCase = true))) {
                    try {
                        firestore.collection("contacts").document(doc.id).delete().await()
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // 4. Delete user's uploaded documents from Firestore, Firebase Storage & Google Drive
        try {
            val matchingDocSnapshots = mutableListOf<com.google.firebase.firestore.DocumentSnapshot>()

            for (identifier in userIdentifiers) {
                try {
                    val s1 = firestore.collection("documents").whereEqualTo("uploadedBy", identifier).get().await()
                    matchingDocSnapshots.addAll(s1.documents)
                } catch (_: Exception) {}
                try {
                    val s2 = firestore.collection("documents").whereArrayContains("allowedUserIds", identifier).get().await()
                    matchingDocSnapshots.addAll(s2.documents)
                } catch (_: Exception) {}
            }

            try {
                val allDocs = firestore.collection("documents").get().await()
                for (doc in allDocs.documents) {
                    val uploadedBy = (doc.getString("uploadedBy") ?: "").trim().lowercase()
                    val allowed = (doc.get("allowedUserIds") as? List<*>)?.mapNotNull { it?.toString()?.trim()?.lowercase() } ?: emptyList()
                    if (userIdentifiers.contains(uploadedBy) || allowed.any { userIdentifiers.contains(it) }) {
                        matchingDocSnapshots.add(doc)
                    }
                }
            } catch (_: Exception) {}

            val distinctDocs = matchingDocSnapshots.distinctBy { it.id }
            for (doc in distinctDocs) {
                val remoteUrl = doc.getString("remoteUrl")
                val fileName = doc.getString("name")
                if (!remoteUrl.isNullOrBlank()) {
                    try { driveRepo.deleteFileFromDrive(remoteUrl, fileName) } catch (_: Exception) {}
                    try {
                        if (remoteUrl.contains("firebasestorage.googleapis.com") || remoteUrl.contains("gs://")) {
                            com.google.firebase.storage.FirebaseStorage.getInstance().getReferenceFromUrl(remoteUrl).delete().await()
                        }
                    } catch (_: Exception) {}
                }
                try {
                    firestore.collection("documents").document(doc.id).update("isDeleted", true, "updatedAt", System.currentTimeMillis()).await()
                } catch (_: Exception) {}
                try {
                    firestore.collection("documents").document(doc.id).delete().await()
                } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // 5. Delete user's vault entries from Firestore (both 'vault' and 'vault_entries' collections)
        try {
            for (coll in listOf("vault", "vault_entries")) {
                try {
                    val vaultSnap = firestore.collection(coll).whereEqualTo("createdBy", uid).get().await()
                    for (doc in vaultSnap.documents) {
                        try {
                            firestore.collection(coll).document(doc.id).delete().await()
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                } catch (_: Exception) {}
                if (cleanEmail.isNotBlank()) {
                    try {
                        val vaultByEmail = firestore.collection(coll).whereEqualTo("createdBy", cleanEmail).get().await()
                        for (doc in vaultByEmail.documents) {
                            try {
                                firestore.collection(coll).document(doc.id).delete().await()
                            } catch (_: Exception) {}
                        }
                    } catch (_: Exception) {}
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // 6. Delete user's saved reports from Firestore
        try {
            val reportsSnap = firestore.collection("reports").whereEqualTo("userId", uid).get().await()
            for (doc in reportsSnap.documents) {
                try {
                    firestore.collection("reports").document(doc.id).delete().await()
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
            if (cleanEmail.isNotBlank()) {
                val reportsByEmail = firestore.collection("reports").whereEqualTo("userId", cleanEmail).get().await()
                for (doc in reportsByEmail.documents) {
                    try { firestore.collection("reports").document(doc.id).delete().await() } catch (_: Exception) {}
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // 7. Delete user's custom trackers & tracker entries from Firestore
        try {
            val trackersSnap = firestore.collection("custom_trackers").whereEqualTo("createdBy", uid).get().await()
            for (doc in trackersSnap.documents) {
                try {
                    val entriesSnap = firestore.collection("tracker_entries").whereEqualTo("trackerId", doc.id).get().await()
                    for (entryDoc in entriesSnap.documents) {
                        try {
                            firestore.collection("tracker_entries").document(entryDoc.id).delete().await()
                        } catch (_: Exception) {}
                    }
                    firestore.collection("custom_trackers").document(doc.id).delete().await()
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
            val myEntriesSnap = firestore.collection("tracker_entries").whereEqualTo("loggedBy", uid).get().await()
            for (doc in myEntriesSnap.documents) {
                try {
                    firestore.collection("tracker_entries").document(doc.id).delete().await()
                } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // 8. Delete user's messages & clean up channels from Firestore
        try {
            val messagesSnap = firestore.collection("messages").whereEqualTo("senderId", uid).get().await()
            for (doc in messagesSnap.documents) {
                try {
                    firestore.collection("messages").document(doc.id).delete().await()
                } catch (_: Exception) {}
            }

            val channelsSnap = firestore.collection("channels").whereArrayContains("memberIds", uid).get().await()
            for (doc in channelsSnap.documents) {
                val memberIds = (doc.get("memberIds") as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
                val createdBy = doc.getString("createdBy") ?: ""
                if (memberIds.size <= 2 || createdBy == uid) {
                    try {
                        val cMsgs = firestore.collection("messages").whereEqualTo("channelId", doc.id).get().await()
                        for (m in cMsgs.documents) {
                            try {
                                firestore.collection("messages").document(m.id).delete().await()
                            } catch (_: Exception) {}
                        }
                    } catch (_: Exception) {}
                    try {
                        firestore.collection("channels").document(doc.id).delete().await()
                    } catch (_: Exception) {}
                } else {
                    val updated = memberIds.filter { it != uid }
                    try {
                        firestore.collection("channels").document(doc.id).update("memberIds", updated).await()
                    } catch (_: Exception) {}
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // 9. Delete user's audit logs from Firestore
        try {
            val auditSnap = firestore.collection("audit_logs").whereEqualTo("userId", uid).get().await()
            for (doc in auditSnap.documents) {
                try {
                    firestore.collection("audit_logs").document(doc.id).delete().await()
                } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // 10. Delete user's notifications from Firestore
        try {
            val notifSnap = firestore.collection("notifications").whereEqualTo("recipientId", uid).get().await()
            for (doc in notifSnap.documents) {
                try {
                    firestore.collection("notifications").document(doc.id).delete().await()
                } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // 11. Delete user profile doc from Firestore using rule-compliant direct refs & targeted queries
        val targetDocIds = setOfNotNull(
            uid.ifBlank { null },
            cleanEmail.ifBlank { null },
            lowerEmail.ifBlank { null }
        )

        targetDocIds.forEach { docId ->
            try {
                firestore.collection("users").document(docId).update(mapOf("isActive" to false, "isDeleted" to true)).await()
            } catch (_: Exception) {}
            try {
                firestore.collection("users").document(docId).delete().await()
            } catch (e: Exception) { e.printStackTrace() }
        }

        try {
            if (uid.isNotBlank()) {
                val byIdSnap = firestore.collection("users").whereEqualTo("id", uid).get().await()
                for (doc in byIdSnap.documents) {
                    try { firestore.collection("users").document(doc.id).update(mapOf("isActive" to false, "isDeleted" to true)).await() } catch (_: Exception) {}
                    try { firestore.collection("users").document(doc.id).delete().await() } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}

        try {
            if (cleanEmail.isNotBlank()) {
                val byEmail = firestore.collection("users").whereEqualTo("email", cleanEmail).get().await()
                for (doc in byEmail.documents) {
                    try { firestore.collection("users").document(doc.id).update(mapOf("isActive" to false, "isDeleted" to true)).await() } catch (_: Exception) {}
                    try { firestore.collection("users").document(doc.id).delete().await() } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}

        try {
            if (lowerEmail.isNotBlank() && lowerEmail != cleanEmail) {
                val byLowerEmail = firestore.collection("users").whereEqualTo("email", lowerEmail).get().await()
                for (doc in byLowerEmail.documents) {
                    try { firestore.collection("users").document(doc.id).update(mapOf("isActive" to false, "isDeleted" to true)).await() } catch (_: Exception) {}
                    try { firestore.collection("users").document(doc.id).delete().await() } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}

        // 12. Force an immediate network flush to Google Cloud servers
        try {
            firestore.waitForPendingWrites().await()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    suspend fun deleteUser(userId: String): Boolean {
        return try {
            val currentUid = firebaseAuth.currentUser?.uid
            val userDoc = try { firestore.collection("users").document(userId).get().await() } catch (_: Exception) { null }
            val userEmail = userDoc?.getString("email") ?: ""

            // 1. Purge ALL cloud data for that user
            purgeAllCloudUserData(userId, userEmail)

            // 2. Delete local user entity and local records
            withContext(Dispatchers.IO) {
                userDao.deleteUserById(userId)
                if (userEmail.isNotBlank()) {
                    userDao.deleteUserByEmail(userEmail)
                }
                try {
                    val sdb = db.openHelper.writableDatabase
                    val cleanUid = userId.trim()
                    val cleanEmail = userEmail.trim().lowercase()
                    sdb.execSQL("DELETE FROM tasks WHERE assignedTo LIKE '%$cleanUid%' OR (LENGTH('$cleanEmail') > 0 AND LOWER(assignedTo) LIKE '%$cleanEmail%') OR assignedBy = '$cleanUid' OR (LENGTH('$cleanEmail') > 0 AND LOWER(assignedBy) = '$cleanEmail')")
                    sdb.execSQL("DELETE FROM contacts WHERE createdBy = '$cleanUid' OR (LENGTH('$cleanEmail') > 0 AND LOWER(createdBy) = '$cleanEmail')")
                    sdb.execSQL("DELETE FROM documents WHERE uploadedBy = '$cleanUid' OR (LENGTH('$cleanEmail') > 0 AND LOWER(uploadedBy) = '$cleanEmail')")
                    sdb.execSQL("DELETE FROM messages WHERE senderId = '$cleanUid'")
                    sdb.execSQL("DELETE FROM vault_entries WHERE createdBy = '$cleanUid'")
                } catch (_: Exception) {}
            }

            prefs.removePersonnelId(userId)

            val currentUserId = prefs.userId.firstOrNull() ?: ""
            try {
                auditLogDao.insertLog(AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    userId = currentUserId, action = "DELETE_USER",
                    entityType = "USER", entityId = userId
                ))
            } catch (_: Exception) {}

            // If the user deleted themselves, wipe local data & sign out
            if (userId == currentUid) {
                clearAllLocalData()
                try { prefs.clearAllPreferences() } catch (_: Exception) {}
                try { EAForegroundService.stopService(context) } catch (_: Exception) {}
                try { firebaseAuth.signOut() } catch (_: Exception) {}
            }

            true
        } catch (e: Exception) { false }
    }

    /**
     * Re-authenticates the current user with their password, then performs a complete account
     * deletion from Firestore, Firebase Authentication, local Room/SQLite DB, cached files, and preferences.
     *
     * Cloud data is purged FIRST while the user is still authenticated (preventing Firestore permission errors).
     *
     * @throws Exception if re-authentication fails (wrong password, network error, etc.)
     */
    suspend fun reauthenticateAndDeleteAccount(password: String): Boolean {
        val firebaseUser = firebaseAuth.currentUser
            ?: throw Exception("No authenticated user found. Please sign in again.")

        val email = firebaseUser.email
            ?: prefs.userEmail.firstOrNull()
            ?: throw Exception("Unable to determine account email.")

        val uid = firebaseUser.uid

        // Step 1 — Re-authenticate so Firebase Auth accepts the subsequent delete() call
        val credential = com.google.firebase.auth.EmailAuthProvider.getCredential(email, password)
        firebaseUser.reauthenticate(credential).await()

        // Step 2 — Purge all Firestore data FIRST while user is still authenticated!
        try {
            purgeAllCloudUserData(uid, email)
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // Step 3 — Delete Firebase Auth user account
        try {
            firebaseUser.delete().await()
        } catch (e: Exception) {
            e.printStackTrace()
            throw Exception("Failed to delete authentication credentials: ${e.message}")
        }

        // Step 4 — Wipe local SQLite / Room database and cached files completely
        clearAllLocalData()

        // Step 5 — Wipe ALL DataStore preferences completely
        try {
            prefs.clearAllPreferences()
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // Step 6 — Stop background service
        try {
            EAForegroundService.stopService(context)
        } catch (_: Exception) {}

        // Step 7 — Sign out
        try {
            firebaseAuth.signOut()
        } catch (_: Exception) {}

        return true
    }

    suspend fun deleteMyAccount(): Boolean {
        val firebaseUser = firebaseAuth.currentUser
        val uid = firebaseUser?.uid ?: prefs.userId.firstOrNull() ?: return false
        val email = firebaseUser?.email ?: prefs.userEmail.firstOrNull() ?: ""

        return try {
            // Step 1 — Purge all Firestore cloud data FIRST while user is still authenticated!
            try {
                purgeAllCloudUserData(uid, email)
            } catch (e: Exception) {
                e.printStackTrace()
            }

            // Step 2 — Delete Firebase Auth account
            try {
                firebaseUser?.delete()?.await()
            } catch (e: Exception) {
                e.printStackTrace()
            }

            // Step 3 — Wipe local SQLite / Room database and cached files completely
            clearAllLocalData()

            // Step 4 — Wipe ALL DataStore preferences completely
            try {
                prefs.clearAllPreferences()
            } catch (e: Exception) {
                e.printStackTrace()
            }

            // Step 5 — Stop background service
            try {
                EAForegroundService.stopService(context)
            } catch (_: Exception) {}

            // Step 6 — Sign out
            try {
                firebaseAuth.signOut()
            } catch (_: Exception) {}

            true
        } catch (e: Exception) {
            // Even if cloud deletion had an issue, guarantee local wipe
            try {
                clearAllLocalData()
                prefs.clearAllPreferences()
                EAForegroundService.stopService(context)
                firebaseAuth.signOut()
            } catch (_: Exception) {}
            false
        }
    }

    suspend fun resetPassword(email: String): Boolean {
        return try {
            firebaseAuth.sendPasswordResetEmail(email).await()
            true
        } catch (e: Exception) { false }
    }

    val isGoogleUser: Boolean
        get() = firebaseAuth.currentUser?.providerData?.any { it.providerId == "google.com" } == true

    fun isLoggedIn(): Boolean = firebaseAuth.currentUser != null

    suspend fun verifySession(): Boolean {
        val uid = firebaseAuth.currentUser?.uid ?: return false
        return try {
            // We use a non-blocking get() with a timeout for robustness
            val docSnap = firestore.collection("users").document(uid).get().await()
            
            if (docSnap.exists()) {
                val isActive = docSnap.getBoolean("isActive") ?: true
                val isDeleted = docSnap.getBoolean("isDeleted") ?: false
                if (!isActive || isDeleted) {
                    signOut()
                    false
                } else {
                    true
                }
            } else {
                // If the user document is missing, the account was deleted
                signOut()
                false
            }
        } catch (e: Exception) {
            // CRITICAL FIX: If there's a network error or timeout, DO NOT sign out.
            // This prevents "automatic logout" when the app is opened without a stable connection.
            true
        }
    }

    suspend fun updateDisplayName(newName: String): Boolean {
        val uid = firebaseAuth.currentUser?.uid ?: return false
        val currentEmail = prefs.userEmail.firstOrNull() ?: ""
        val currentRole = prefs.userRole.firstOrNull() ?: "USER"
        return try {
            firestore.collection("users").document(uid).update("displayName", newName).await()
            // Update local DB if user exists in personnel table
            userDao.getUserById(uid)?.let {
                userDao.updateUser(it.copy(displayName = newName))
            }
            // Always update preferences
            prefs.saveSession(uid, currentEmail, newName, currentRole)
            // Immediately update senderName on all local messages sent by this user so that
            // the MessageBubble senderName fallback is also correct without waiting for
            // the Firestore snapshot → Room pipeline to propagate the change.
            messageDao.updateSenderName(uid, newName)
            true
        } catch (e: Exception) {
            false
        }
    }

    suspend fun updatePassword(currentPassword: String, newPassword: String): AuthResult {
        val user = firebaseAuth.currentUser ?: return AuthResult.Error("User is not authenticated.")
        val email = user.email ?: prefs.userEmail.firstOrNull() ?: return AuthResult.Error("User email not found.")

        return try {
            // Re-authenticate user with Current Password
            val credential = com.google.firebase.auth.EmailAuthProvider.getCredential(email, currentPassword)
            user.reauthenticate(credential).await()

            // Apply new password
            user.updatePassword(newPassword).await()
            AuthResult.Success(User(id = user.uid, email = email, displayName = user.displayName ?: "", role = UserRole.USER))
        } catch (e: com.google.firebase.auth.FirebaseAuthInvalidCredentialsException) {
            AuthResult.Error("The Current Password you entered is incorrect. Please try again.")
        } catch (e: com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException) {
            AuthResult.Error("For security reasons, changing your password requires recent authentication. Please verify your current password and try again.")
        } catch (e: Exception) {
            AuthResult.Error(e.localizedMessage ?: "Failed to update password.")
        }
    }

    suspend fun getCurrentUserRole(): UserRole? {
        val roleStr = prefs.userRole.firstOrNull() ?: return null
        return try {
            if (roleStr == "SUPER_ADMIN") UserRole.ADMIN
            else UserRole.valueOf(roleStr)
        } catch (e: Exception) { null }
    }

    fun syncFcmToken() {
        try {
            com.google.firebase.messaging.FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                if (task.isSuccessful && task.result != null) {
                    val token = task.result
                    val uid = firebaseAuth.currentUser?.uid
                    if (!uid.isNullOrBlank()) {
                        firestore.collection("users").document(uid).update("fcmToken", token)
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}

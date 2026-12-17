package com.example.eaexecutiveassistant.core.data.repository

import android.content.Context
import android.net.Uri
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.api.client.googleapis.extensions.android.gms.auth.GoogleAccountCredential
import com.google.api.client.http.FileContent
import com.google.api.client.http.javanet.NetHttpTransport
import com.google.api.client.json.gson.GsonFactory
import com.google.api.services.drive.Drive
import com.google.api.services.drive.DriveScopes
import com.google.api.services.drive.model.File
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileOutputStream
import java.util.*
import javax.inject.Inject
import javax.inject.Singleton

data class DriveStorageQuota(
    val limitBytes: Long,
    val usageBytes: Long,
    val usageInDriveBytes: Long
) {
    val usedFormatted: String get() = formatBytes(usageBytes)
    val limitFormatted: String get() = if (limitBytes > 0) formatBytes(limitBytes) else "Unlimited"
    val percentUsed: Float get() = if (limitBytes > 0) (usageBytes.toFloat() / limitBytes.toFloat()).coerceIn(0f, 1f) else 0f
    val percentText: String get() = String.format(Locale.getDefault(), "%.1f%%", percentUsed * 100)

    private fun formatBytes(bytes: Long): String {
        val gb = bytes.toDouble() / (1024 * 1024 * 1024)
        if (gb >= 1.0) return String.format(Locale.getDefault(), "%.2f GB", gb)
        val mb = bytes.toDouble() / (1024 * 1024)
        return String.format(Locale.getDefault(), "%.1f MB", mb)
    }
}

@Singleton
class GoogleDriveRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val jsonFactory = GsonFactory.getDefaultInstance()
    private val transport = NetHttpTransport()

    var lastDriveError: String? = null
        private set

    var isDriveApiDisabledOnServer: Boolean = false
        private set

    suspend fun getStorageQuota(): DriveStorageQuota? = withContext(Dispatchers.IO) {
        try {
            val account = GoogleSignIn.getLastSignedInAccount(context) ?: return@withContext null
            val service = getDriveService(account) ?: return@withContext null
            val about = service.about().get().setFields("storageQuota").execute()
            val quota = about.storageQuota ?: return@withContext null
            DriveStorageQuota(
                limitBytes = quota.limit ?: 0L,
                usageBytes = quota.usage ?: 0L,
                usageInDriveBytes = quota.usageInDrive ?: 0L
            )
        } catch (e: Exception) {
            android.util.Log.e("GoogleDrive", "getStorageQuota error: ${e.message}", e)
            null
        }
    }

    private fun getDriveService(account: GoogleSignInAccount): Drive? {
        val googleAccount = account.account
            ?: account.email?.let { android.accounts.Account(it, "com.google") }
            ?: return null
        val credential = GoogleAccountCredential.usingOAuth2(
            context, Collections.singleton(DriveScopes.DRIVE_FILE)
        )
        credential.selectedAccount = googleAccount
        account.email?.let { credential.selectedAccountName = it }
        return Drive.Builder(transport, jsonFactory, credential)
            .setApplicationName("EA Executive Assistant")
            .build()
    }

    fun isConnectedAndAuthorized(): Boolean {
        val account = GoogleSignIn.getLastSignedInAccount(context) ?: return false
        return GoogleSignIn.hasPermissions(account, com.google.android.gms.common.api.Scope(DriveScopes.DRIVE_FILE))
            || account.grantedScopes.any { it.scopeUri.contains("drive", ignoreCase = true) }
    }

    suspend fun uploadFile(uri: Uri, name: String, mimeType: String, targetEmail: String? = null): String? = withContext(Dispatchers.IO) {
        lastDriveError = null
        try {
            val account = GoogleSignIn.getLastSignedInAccount(context)
            if (account == null) {
                lastDriveError = "No Google account signed in"
                android.util.Log.e("GoogleDrive", "uploadFile: $lastDriveError")
                return@withContext null
            }
            
            val hasScope = GoogleSignIn.hasPermissions(account, com.google.android.gms.common.api.Scope(DriveScopes.DRIVE_FILE))
                || account.grantedScopes.any { it.scopeUri.contains("drive", ignoreCase = true) }
            if (!hasScope) {
                lastDriveError = "Google Drive permission not granted for ${account.email}"
                android.util.Log.e("GoogleDrive", "uploadFile: $lastDriveError")
                return@withContext null
            }

            val service = getDriveService(account)
            if (service == null) {
                lastDriveError = "Could not initialize Google Drive service"
                android.util.Log.e("GoogleDrive", "uploadFile: $lastDriveError")
                return@withContext null
            }

            // Create temporary file from Uri
            val tempFile = java.io.File(context.cacheDir, "temp_upload_${UUID.randomUUID()}")
            val inputStream = if (uri.scheme == "file") {
                java.io.File(uri.path ?: "").takeIf { it.exists() }?.inputStream()
            } else {
                context.contentResolver.openInputStream(uri)
            }
            inputStream?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                }
            }

            if (!tempFile.exists() || tempFile.length() == 0L) {
                lastDriveError = "Selected file could not be read (0 bytes)"
                android.util.Log.e("GoogleDrive", "uploadFile: $lastDriveError")
                return@withContext null
            }

            val fileMetadata = File().apply {
                setName(name)
            }
            val mediaContent = FileContent(mimeType, tempFile)

            val driveFile = service.files().create(fileMetadata, mediaContent)
                .setFields("id, webViewLink, webContentLink")
                .execute()

            android.util.Log.d("GoogleDrive", "uploadFile: File created on Google Drive with ID ${driveFile.id}")

            if (!targetEmail.isNullOrBlank()) {
                makeFilePubliclyReadable(service, driveFile.id)
                val emailList = targetEmail.split(",", ";", " ")
                    .map { it.trim().trim('<', '>', '"', '\'').lowercase() }
                    .filter { it.contains("@") }
                    .distinct()
                for (em in emailList) {
                    shareFileWithUser(service, driveFile.id, em)
                }
            }

            tempFile.delete()
            val resultUrl = driveIdToUrl(driveFile.id)
            android.util.Log.d("GoogleDrive", "uploadFile: Completed successfully -> $resultUrl")
            resultUrl
        } catch (e: Exception) {
            val msg = e.message ?: ""
            if (msg.contains("SERVICE_DISABLED", ignoreCase = true) || msg.contains("has not been used in project", ignoreCase = true)) {
                isDriveApiDisabledOnServer = true
                lastDriveError = "Google Drive API is disabled in Google Cloud Console for project ea-assistant-e6e84. Please enable it in Google Cloud Console."
            } else {
                lastDriveError = e.localizedMessage ?: e.message ?: "Upload failed"
            }
            android.util.Log.e("GoogleDrive", "uploadFile failed with exception: ${e.message}", e)
            e.printStackTrace()
            null
        }
    }

    /**
     * Copies an existing Google Drive file directly into the current user's Google Drive root.
     * Uses Google Drive API's native files.copy endpoint for instantaneous server-side duplication.
     */
    suspend fun copyFileToMyDrive(fileId: String, name: String): String? = withContext(Dispatchers.IO) {
        try {
            val account = GoogleSignIn.getLastSignedInAccount(context) ?: return@withContext null
            val hasScope = GoogleSignIn.hasPermissions(account, com.google.android.gms.common.api.Scope(DriveScopes.DRIVE_FILE))
                || account.grantedScopes.any { it.scopeUri.contains("drive", ignoreCase = true) }
            if (!hasScope) return@withContext null

            val service = getDriveService(account) ?: return@withContext null

            val copyMetadata = File().apply {
                setName(name)
            }
            val copiedFile = service.files().copy(fileId, copyMetadata)
                .setFields("id, webViewLink, webContentLink")
                .execute()

            makeFilePubliclyReadable(service, copiedFile.id)
            val resultUrl = driveIdToUrl(copiedFile.id)
            android.util.Log.d("GoogleDrive", "copyFileToMyDrive: Successfully copied $fileId to user's Drive as ${copiedFile.id} -> $resultUrl")
            resultUrl
        } catch (e: Exception) {
            val msg = e.message ?: ""
            if (msg.contains("SERVICE_DISABLED", ignoreCase = true) || msg.contains("has not been used in project", ignoreCase = true)) {
                isDriveApiDisabledOnServer = true
                lastDriveError = "Google Drive API is disabled in Google Cloud Console for project ea-assistant-e6e84."
            }
            android.util.Log.w("GoogleDrive", "copyFileToMyDrive failed for $fileId: ${e.message}")
            null
        }
    }

    suspend fun uploadFileFromUrl(remoteUrl: String, name: String, mimeType: String): String? = withContext(Dispatchers.IO) {
        try {
            val account = GoogleSignIn.getLastSignedInAccount(context)
            if (account == null) {
                android.util.Log.e("GoogleDrive", "uploadFileFromUrl: No Google account found")
                return@withContext null
            }
            val hasScope = GoogleSignIn.hasPermissions(account, com.google.android.gms.common.api.Scope(DriveScopes.DRIVE_FILE))
                || account.grantedScopes.any { it.scopeUri.contains("drive", ignoreCase = true) }
            if (!hasScope) {
                android.util.Log.e("GoogleDrive", "uploadFileFromUrl: DRIVE_FILE scope not granted")
                return@withContext null
            }
            val service = getDriveService(account) ?: return@withContext null

            val fileId = extractDriveFileId(remoteUrl)

            // Step 1: If it's a Drive file, try direct server-side copy to user's Drive first
            if (fileId != null) {
                val directCopy = copyFileToMyDrive(fileId, name)
                if (directCopy != null) {
                    return@withContext directCopy
                }
            }

            val tempFile = java.io.File(context.cacheDir, "temp_drive_${UUID.randomUUID()}")

            // Step 2: Download the file content to temp file
            val inputStream: java.io.InputStream? = if (fileId != null) {
                var stream: java.io.InputStream? = null
                try {
                    stream = service.files().get(fileId).executeMediaAsInputStream()
                } catch (_: Exception) {
                    val downloadUrls = listOf(
                        "https://drive.usercontent.google.com/download?id=$fileId&export=download&confirm=t",
                        "https://drive.google.com/uc?export=download&id=$fileId&confirm=t",
                        "https://docs.google.com/uc?export=download&id=$fileId&confirm=t"
                    )
                    for (dUrl in downloadUrls) {
                        try {
                            val conn = java.net.URL(dUrl).openConnection() as java.net.HttpURLConnection
                            conn.instanceFollowRedirects = true
                            conn.connectTimeout = 15_000
                            conn.readTimeout = 30_000
                            conn.setRequestProperty("User-Agent", "Mozilla/5.0")
                            if (conn.responseCode in 200..299) {
                                val cType = conn.contentType ?: ""
                                if (!cType.contains("text/html") || name.endsWith(".html", ignoreCase = true)) {
                                    stream = conn.inputStream
                                    break
                                }
                            }
                        } catch (_: Exception) {}
                    }
                }
                stream
            } else if (remoteUrl.startsWith("data:")) {
                val base64Data = remoteUrl.substringAfter("base64,")
                val bytes = android.util.Base64.decode(base64Data, android.util.Base64.DEFAULT)
                java.io.ByteArrayInputStream(bytes)
            } else {
                try {
                    val conn = java.net.URL(remoteUrl).openConnection() as java.net.HttpURLConnection
                    conn.instanceFollowRedirects = true
                    conn.connectTimeout = 15_000
                    conn.readTimeout = 60_000
                    if (conn.responseCode in 200..299) conn.inputStream else null
                } catch (_: Exception) {
                    java.net.URL(remoteUrl).openStream()
                }
            }

            if (inputStream == null) {
                android.util.Log.e("GoogleDrive", "uploadFileFromUrl: inputStream is null for $remoteUrl")
                return@withContext null
            }

            inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                }
            }

            if (!tempFile.exists() || tempFile.length() == 0L) return@withContext null

            val fileMetadata = File().apply {
                setName(name)
            }
            val mediaContent = FileContent(mimeType, tempFile)

            val driveFile = service.files().create(fileMetadata, mediaContent)
                .setFields("id, webViewLink, webContentLink")
                .execute()

            makeFilePubliclyReadable(service, driveFile.id)

            tempFile.delete()
            val resultUrl = driveIdToUrl(driveFile.id)
            android.util.Log.d("GoogleDrive", "uploadFileFromUrl: Saved file copy to user Drive -> $resultUrl")
            resultUrl
        } catch (e: Exception) {
            android.util.Log.e("GoogleDrive", "uploadFileFromUrl failed: ${e.message}", e)
            e.printStackTrace()
            null
        }
    }

    suspend fun downloadDriveFile(fileId: String, targetFile: java.io.File): Boolean = withContext(Dispatchers.IO) {
        try {
            val account = GoogleSignIn.getLastSignedInAccount(context) ?: return@withContext false
            val hasScope = GoogleSignIn.hasPermissions(account, com.google.android.gms.common.api.Scope(DriveScopes.DRIVE_FILE))
                || account.grantedScopes.any { it.scopeUri.contains("drive", ignoreCase = true) }
            if (!hasScope) return@withContext false
            val service = getDriveService(account) ?: return@withContext false

            targetFile.parentFile?.mkdirs()
            service.files().get(fileId).executeMediaAsInputStream()?.use { input ->
                FileOutputStream(targetFile).use { output -> input.copyTo(output) }
            }
            targetFile.exists() && targetFile.length() > 0L
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    suspend fun deleteFileFromDrive(remoteUrl: String?, fileName: String?, knownFileId: String? = null): Boolean = withContext(Dispatchers.IO) {
        try {
            val account = GoogleSignIn.getLastSignedInAccount(context) ?: return@withContext false
            val hasScope = GoogleSignIn.hasPermissions(account, com.google.android.gms.common.api.Scope(DriveScopes.DRIVE_FILE))
                || account.grantedScopes.any { it.scopeUri.contains("drive", ignoreCase = true) }
            if (!hasScope) return@withContext false
            val service = getDriveService(account) ?: return@withContext false

            var deletedAny = false

            // 1. Try deleting specific known file ID (e.g. from user's personal Drive or remoteUrl)
            val targetIds = mutableSetOf<String>()
            if (!knownFileId.isNullOrBlank()) {
                val extracted = extractDriveFileId(knownFileId)
                if (extracted != null) {
                    targetIds.add(extracted)
                } else if (!knownFileId.contains("/") && !knownFileId.contains(":")) {
                    targetIds.add(knownFileId.trim())
                }
            }
            if (!remoteUrl.isNullOrBlank()) {
                val remoteId = extractDriveFileId(remoteUrl)
                if (remoteId != null) {
                    targetIds.add(remoteId)
                } else if (!remoteUrl.contains("/") && !remoteUrl.contains(":")) {
                    targetIds.add(remoteUrl.trim())
                }
            }

            for (fid in targetIds) {
                try {
                    service.files().delete(fid).execute()
                    deletedAny = true
                    android.util.Log.d("GoogleDrive", "deleteFileFromDrive: Deleted Drive file ID $fid")
                } catch (e: Exception) {
                    android.util.Log.w("GoogleDrive", "deleteFileFromDrive: Could not delete $fid: ${e.message}")
                }
            }

            // 2. Search and delete by exact fileName if provided
            if (!fileName.isNullOrBlank()) {
                try {
                    val safeName = fileName.replace("'", "\\'")
                    val query = "name = '$safeName' and trashed = false"
                    val fileList = service.files().list()
                        .setQ(query)
                        .setFields("files(id, name)")
                        .execute()
                    for (f in fileList.files ?: emptyList()) {
                        service.files().delete(f.id).execute()
                        deletedAny = true
                        android.util.Log.d("GoogleDrive", "deleteFileFromDrive: Deleted by filename '${f.name}' (ID: ${f.id})")
                    }
                } catch (e: Exception) {
                    android.util.Log.w("GoogleDrive", "deleteFileFromDrive: Filename query failed for $fileName: ${e.message}")
                }
            }

            deletedAny
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    fun extractDriveFileId(url: String): String? {
        val fileDMatch = Regex("/file/d/([a-zA-Z0-9_-]+)").find(url)
        if (fileDMatch != null) return fileDMatch.groupValues[1]

        val idParamMatch = Regex("[?&]id=([a-zA-Z0-9_-]+)").find(url)
        if (idParamMatch != null) return idParamMatch.groupValues[1]

        return null
    }

    private fun makeFilePubliclyReadable(service: Drive, fileId: String) {
        try {
            val permission = com.google.api.services.drive.model.Permission().apply {
                type = "anyone"
                role = "reader"
            }
            service.permissions().create(fileId, permission).setFields("id").execute()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun shareFileWithUser(service: Drive, fileId: String, userEmail: String) {
        val cleanEmail = userEmail.trim().lowercase()
        if (cleanEmail.isBlank() || !cleanEmail.contains("@")) return
        try {
            val permission = com.google.api.services.drive.model.Permission().apply {
                type = "user"
                role = "reader"
                emailAddress = cleanEmail
            }
            try {
                service.permissions().create(fileId, permission)
                    .setSendNotificationEmail(true)
                    .setFields("id")
                    .execute()
                android.util.Log.d("GoogleDrive", "shareFileWithUser: Shared $fileId with $cleanEmail (with email notification)")
            } catch (notifyEx: Exception) {
                android.util.Log.w("GoogleDrive", "shareFileWithUser: Retrying without email notification for $cleanEmail: ${notifyEx.message}")
                service.permissions().create(fileId, permission)
                    .setSendNotificationEmail(false)
                    .setFields("id")
                    .execute()
                android.util.Log.d("GoogleDrive", "shareFileWithUser: Shared $fileId with $cleanEmail (silent permission)")
            }
        } catch (e: Exception) {
            android.util.Log.e("GoogleDrive", "shareFileWithUser failed for $cleanEmail: ${e.message}", e)
            e.printStackTrace()
        }
    }

    private fun driveIdToUrl(id: String): String {
        return "https://drive.google.com/file/d/$id/view?usp=sharing"
    }
}

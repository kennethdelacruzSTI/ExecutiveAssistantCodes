package com.example.eaexecutiveassistant.core.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.firstOrNull
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "ea_prefs")

@Singleton
class EAPreferences @Inject constructor(@ApplicationContext private val context: Context) {

    companion object {
        val KEY_USER_ID = stringPreferencesKey("user_id")
        val KEY_USER_EMAIL = stringPreferencesKey("user_email")
        val KEY_USER_DISPLAY_NAME = stringPreferencesKey("user_display_name")
        val KEY_USER_ROLE = stringPreferencesKey("user_role")
        val KEY_IS_BIOMETRIC_ENABLED = booleanPreferencesKey("biometric_enabled")
        val KEY_IS_DARK_MODE = booleanPreferencesKey("dark_mode")
        val KEY_LAST_SYNC = longPreferencesKey("last_sync")
        val KEY_GEMINI_API_KEY = stringPreferencesKey("gemini_api_key")
        val KEY_EXPENSE_LIMIT_TRANSPORT = doublePreferencesKey("expense_limit_transport")
        val KEY_EXPENSE_LIMIT_MEALS = doublePreferencesKey("expense_limit_meals")
        val KEY_EXPENSE_LIMIT_ACCOMMODATION = doublePreferencesKey("expense_limit_accommodation")
        val KEY_INACTIVITY_TIMEOUT_MIN = intPreferencesKey("inactivity_timeout_min")
        val KEY_NOTIFICATION_DEADLINE_HOURS = intPreferencesKey("notification_deadline_hours")
        val KEY_PERSONNEL_IDS = stringSetPreferencesKey("personnel_ids")
        val KEY_FIELD_LABELS = stringPreferencesKey("field_labels") // JSON object of label overrides
        val KEY_FIELD_LABELS_SHARED_EMAIL = stringPreferencesKey("field_labels_shared_email")
        val KEY_PENDING_EMAIL_LINK = stringPreferencesKey("pending_email_link")
        val KEY_DRIVE_BACKED_UP_DOC_IDS = stringSetPreferencesKey("drive_backed_up_doc_ids")
        val KEY_DRIVE_USER_FILE_IDS = stringPreferencesKey("drive_user_file_ids")
        val KEY_DRIVE_BACKED_UP_PROOF_IDS = stringSetPreferencesKey("drive_backed_up_proof_ids")
        val KEY_DRIVE_USER_PROOF_FILE_IDS = stringPreferencesKey("drive_user_proof_file_ids")
        val KEY_NOTIFIED_KEYS = stringSetPreferencesKey("notified_keys")
        val KEY_TERMS_PENDING = booleanPreferencesKey("terms_pending")
        val KEY_SUBSCRIPTION_PLAN = stringPreferencesKey("subscription_plan")
        val KEY_BILLING_CYCLE = stringPreferencesKey("billing_cycle")
        val KEY_SUBSCRIPTION_STATUS = stringPreferencesKey("subscription_status")
        val KEY_LAST_TRANSACTION_ID = stringPreferencesKey("last_transaction_id")
        val KEY_SUBSCRIPTION_UPDATED_AT = longPreferencesKey("subscription_updated_at")
    }

    val driveBackedUpDocIds: Flow<Set<String>> = context.dataStore.data.map { it[KEY_DRIVE_BACKED_UP_DOC_IDS] ?: emptySet() }
    val driveBackedUpProofIds: Flow<Set<String>> = context.dataStore.data.map { it[KEY_DRIVE_BACKED_UP_PROOF_IDS] ?: emptySet() }
    val isTermsPending: Flow<Boolean> = context.dataStore.data.map { it[KEY_TERMS_PENDING] ?: false }

    suspend fun setTermsPending(pending: Boolean) {
        context.dataStore.edit { it[KEY_TERMS_PENDING] = pending }
    }

    suspend fun markDocBackedUpToDrive(docId: String, userEmail: String? = null) {
        context.dataStore.edit { prefs ->
            val current = prefs[KEY_DRIVE_BACKED_UP_DOC_IDS] ?: emptySet()
            val scopedKey = if (!userEmail.isNullOrBlank()) "${userEmail.trim().lowercase()}_$docId" else docId
            prefs[KEY_DRIVE_BACKED_UP_DOC_IDS] = current + scopedKey
        }
    }

    suspend fun removeDocBackedUpToDrive(docId: String, userEmail: String? = null) {
        context.dataStore.edit { prefs ->
            val current = prefs[KEY_DRIVE_BACKED_UP_DOC_IDS] ?: emptySet()
            val scopedKey = if (!userEmail.isNullOrBlank()) "${userEmail.trim().lowercase()}_$docId" else docId
            prefs[KEY_DRIVE_BACKED_UP_DOC_IDS] = current - scopedKey - docId
        }
    }

    suspend fun saveUserDriveFileId(docId: String, fileId: String) {
        context.dataStore.edit { prefs ->
            val json = prefs[KEY_DRIVE_USER_FILE_IDS] ?: "{}"
            val map = try {
                com.google.gson.Gson().fromJson(json, Map::class.java)?.toMutableMap() ?: mutableMapOf<Any?, Any?>()
            } catch (_: Exception) { mutableMapOf<Any?, Any?>() }
            map[docId] = fileId
            prefs[KEY_DRIVE_USER_FILE_IDS] = com.google.gson.Gson().toJson(map)
        }
    }

    suspend fun getUserDriveFileId(docId: String): String? {
        val json = context.dataStore.data.map { it[KEY_DRIVE_USER_FILE_IDS] }.firstOrNull() ?: return null
        return try {
            val map = com.google.gson.Gson().fromJson(json, Map::class.java)
            map?.get(docId)?.toString()
        } catch (_: Exception) { null }
    }

    fun isDocBackedUp(allBackedUp: Set<String>, docId: String, userEmail: String? = null): Boolean {
        val scopedKey = if (!userEmail.isNullOrBlank()) "${userEmail.trim().lowercase()}_$docId" else docId
        return allBackedUp.contains(scopedKey)
    }

    suspend fun markProofBackedUpToDrive(taskId: String, userEmail: String? = null) {
        context.dataStore.edit { prefs ->
            val current = prefs[KEY_DRIVE_BACKED_UP_PROOF_IDS] ?: emptySet()
            val scopedKey = if (!userEmail.isNullOrBlank()) "${userEmail.trim().lowercase()}_$taskId" else taskId
            prefs[KEY_DRIVE_BACKED_UP_PROOF_IDS] = current + scopedKey
        }
    }

    suspend fun removeProofBackedUpToDrive(taskId: String, userEmail: String? = null) {
        context.dataStore.edit { prefs ->
            val current = prefs[KEY_DRIVE_BACKED_UP_PROOF_IDS] ?: emptySet()
            val scopedKey = if (!userEmail.isNullOrBlank()) "${userEmail.trim().lowercase()}_$taskId" else taskId
            prefs[KEY_DRIVE_BACKED_UP_PROOF_IDS] = current - scopedKey - taskId
        }
    }

    suspend fun saveUserProofDriveFileId(taskId: String, fileId: String) {
        context.dataStore.edit { prefs ->
            val json = prefs[KEY_DRIVE_USER_PROOF_FILE_IDS] ?: "{}"
            val map = try {
                com.google.gson.Gson().fromJson(json, Map::class.java)?.toMutableMap() ?: mutableMapOf<Any?, Any?>()
            } catch (_: Exception) { mutableMapOf<Any?, Any?>() }
            map[taskId] = fileId
            prefs[KEY_DRIVE_USER_PROOF_FILE_IDS] = com.google.gson.Gson().toJson(map)
        }
    }

    suspend fun getUserProofDriveFileId(taskId: String): String? {
        val json = context.dataStore.data.map { it[KEY_DRIVE_USER_PROOF_FILE_IDS] }.firstOrNull() ?: return null
        return try {
            val map = com.google.gson.Gson().fromJson(json, Map::class.java)
            map?.get(taskId)?.toString()
        } catch (_: Exception) { null }
    }

    fun isProofBackedUp(allBackedUp: Set<String>, taskId: String, userEmail: String? = null): Boolean {
        val scopedKey = if (!userEmail.isNullOrBlank()) "${userEmail.trim().lowercase()}_$taskId" else taskId
        return allBackedUp.contains(scopedKey)
    }

    val userId: Flow<String?> = context.dataStore.data.map { it[KEY_USER_ID] }
    val userEmail: Flow<String?> = context.dataStore.data.map { it[KEY_USER_EMAIL] }
    val userDisplayName: Flow<String?> = context.dataStore.data.map { it[KEY_USER_DISPLAY_NAME] }
    val userRole: Flow<String?> = context.dataStore.data.map { it[KEY_USER_ROLE] }
    val pendingEmailLink: Flow<String?> = context.dataStore.data.map { it[KEY_PENDING_EMAIL_LINK] }
    val isBiometricEnabled: Flow<Boolean> = context.dataStore.data.map { it[KEY_IS_BIOMETRIC_ENABLED] ?: false }
    val isDarkMode: Flow<Boolean> = context.dataStore.data.map { it[KEY_IS_DARK_MODE] ?: false }
    val lastSync: Flow<Long> = context.dataStore.data.map { it[KEY_LAST_SYNC] ?: 0L }
    val geminiApiKey: Flow<String?> = context.dataStore.data.map { it[KEY_GEMINI_API_KEY] }
    val inactivityTimeoutMin: Flow<Int> = context.dataStore.data.map { it[KEY_INACTIVITY_TIMEOUT_MIN] ?: 15 }
    val notificationDeadlineHours: Flow<Int> = context.dataStore.data.map { it[KEY_NOTIFICATION_DEADLINE_HOURS] ?: 24 }
    val personnelIds: Flow<Set<String>> = context.dataStore.data.map { it[KEY_PERSONNEL_IDS] ?: emptySet() }
    val fieldLabels: Flow<String> = context.dataStore.data.map { it[KEY_FIELD_LABELS] ?: "{}" }
    val fieldLabelsSharedEmail: Flow<String> = context.dataStore.data.map { it[KEY_FIELD_LABELS_SHARED_EMAIL] ?: "" }
    val subscriptionPlan: Flow<String> = context.dataStore.data.map { it[KEY_SUBSCRIPTION_PLAN] ?: "FREE" }
    val billingCycle: Flow<String?> = context.dataStore.data.map { it[KEY_BILLING_CYCLE] }
    val subscriptionStatus: Flow<String> = context.dataStore.data.map { it[KEY_SUBSCRIPTION_STATUS] ?: "ACTIVE" }
    val lastTransactionId: Flow<String?> = context.dataStore.data.map { it[KEY_LAST_TRANSACTION_ID] }
    val isProUser: Flow<Boolean> = context.dataStore.data.map { (it[KEY_SUBSCRIPTION_PLAN] ?: "FREE") == "PRO" && (it[KEY_SUBSCRIPTION_STATUS] ?: "ACTIVE") == "ACTIVE" }

    suspend fun saveSession(userId: String, email: String, name: String, role: String) {
        context.dataStore.edit { prefs ->
            prefs[KEY_USER_ID] = userId
            prefs[KEY_USER_EMAIL] = email
            prefs[KEY_USER_DISPLAY_NAME] = name
            prefs[KEY_USER_ROLE] = role
        }
    }

    suspend fun saveUserRole(role: String) {
        context.dataStore.edit { prefs ->
            prefs[KEY_USER_ROLE] = role
        }
    }

    suspend fun addPersonnelId(id: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[KEY_PERSONNEL_IDS] ?: emptySet()
            prefs[KEY_PERSONNEL_IDS] = current + id
        }
    }

    suspend fun removePersonnelId(id: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[KEY_PERSONNEL_IDS] ?: emptySet()
            prefs[KEY_PERSONNEL_IDS] = current - id
        }
    }

    suspend fun clearPersonnelIds() {
        context.dataStore.edit { prefs ->
            prefs.remove(KEY_PERSONNEL_IDS)
        }
    }

    suspend fun savePendingEmailLink(email: String) {
        context.dataStore.edit { it[KEY_PENDING_EMAIL_LINK] = email }
    }

    suspend fun clearPendingEmailLink() {
        context.dataStore.edit { it.remove(KEY_PENDING_EMAIL_LINK) }
    }

    suspend fun clearSession() {
        context.dataStore.edit { prefs ->
            prefs.remove(KEY_USER_ID)
            prefs.remove(KEY_USER_EMAIL)
            prefs.remove(KEY_USER_DISPLAY_NAME)
            prefs.remove(KEY_USER_ROLE)
            prefs.remove(KEY_PERSONNEL_IDS)
            prefs.remove(KEY_LAST_SYNC)
            prefs.remove(KEY_PENDING_EMAIL_LINK)
            prefs.remove(KEY_DRIVE_BACKED_UP_DOC_IDS)
            prefs.remove(KEY_FIELD_LABELS_SHARED_EMAIL)
            prefs.remove(KEY_TERMS_PENDING)
            prefs.remove(KEY_SUBSCRIPTION_PLAN)
            prefs.remove(KEY_BILLING_CYCLE)
            prefs.remove(KEY_SUBSCRIPTION_STATUS)
            prefs.remove(KEY_LAST_TRANSACTION_ID)
            prefs.remove(KEY_SUBSCRIPTION_UPDATED_AT)
        }
    }

    suspend fun updateSubscription(
        plan: String,
        cycle: String?,
        transactionId: String?,
        status: String = "ACTIVE",
        updatedAt: Long = System.currentTimeMillis()
    ) {
        context.dataStore.edit { prefs ->
            prefs[KEY_SUBSCRIPTION_PLAN] = plan
            if (cycle != null) prefs[KEY_BILLING_CYCLE] = cycle else prefs.remove(KEY_BILLING_CYCLE)
            prefs[KEY_SUBSCRIPTION_STATUS] = status
            if (transactionId != null) prefs[KEY_LAST_TRANSACTION_ID] = transactionId else prefs.remove(KEY_LAST_TRANSACTION_ID)
            prefs[KEY_SUBSCRIPTION_UPDATED_AT] = updatedAt
        }
    }

    suspend fun clearAllPreferences() {
        context.dataStore.edit { it.clear() }
    }

    suspend fun setBiometric(enabled: Boolean) {
        context.dataStore.edit { it[KEY_IS_BIOMETRIC_ENABLED] = enabled }
    }

    suspend fun setDarkMode(enabled: Boolean) {
        context.dataStore.edit { it[KEY_IS_DARK_MODE] = enabled }
    }

    suspend fun setLastSync(time: Long) {
        context.dataStore.edit { it[KEY_LAST_SYNC] = time }
    }

    suspend fun setGeminiApiKey(key: String) {
        context.dataStore.edit { it[KEY_GEMINI_API_KEY] = key }
    }

    suspend fun setExpenseLimits(transport: Double, meals: Double, accommodation: Double) {
        context.dataStore.edit { prefs ->
            prefs[KEY_EXPENSE_LIMIT_TRANSPORT] = transport
            prefs[KEY_EXPENSE_LIMIT_MEALS] = meals
            prefs[KEY_EXPENSE_LIMIT_ACCOMMODATION] = accommodation
        }
    }

    suspend fun setInactivityTimeout(minutes: Int) {
        context.dataStore.edit { it[KEY_INACTIVITY_TIMEOUT_MIN] = minutes }
    }

    suspend fun setNotificationDeadlineHours(hours: Int) {
        context.dataStore.edit { it[KEY_NOTIFICATION_DEADLINE_HOURS] = hours }
    }

    suspend fun saveFieldLabels(json: String) {
        context.dataStore.edit { it[KEY_FIELD_LABELS] = json }
    }

    suspend fun saveFieldLabelsSharedEmail(email: String) {
        context.dataStore.edit { it[KEY_FIELD_LABELS_SHARED_EMAIL] = email }
    }

    suspend fun isNotified(key: String): Boolean {
        val set = context.dataStore.data.map { it[KEY_NOTIFIED_KEYS] ?: emptySet() }.firstOrNull() ?: emptySet()
        return set.contains(key)
    }

    suspend fun markNotified(key: String) {
        context.dataStore.edit { prefs ->
            val set = prefs[KEY_NOTIFIED_KEYS] ?: emptySet()
            prefs[KEY_NOTIFIED_KEYS] = set + key
        }
    }

    // Blocking read for use in non-coroutine contexts
    suspend fun getCurrentUserId(): String? {
        var id: String? = null
        context.dataStore.data.map { it[KEY_USER_ID] }.collect { id = it; return@collect }
        return id
    }
}

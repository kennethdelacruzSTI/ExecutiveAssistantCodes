package com.example.eaexecutiveassistant.features.maintenance

import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.eaexecutiveassistant.core.data.local.dao.AuditLogDao
import com.example.eaexecutiveassistant.core.data.local.entity.AuditLogEntity
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.example.eaexecutiveassistant.theme.*
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*
import javax.inject.Inject

// ─────────────────────────────────────────────
// DATA HELPERS
// ─────────────────────────────────────────────

val DEFAULT_FIELD_LABELS: Map<String, String> = linkedMapOf(
    "priority"          to "Priority",
    "task_status"       to "Task Status",
    "assigned_to"       to "Assigned To",
    "due_date"          to "Due Date",
    "event_category"    to "Event Category",
    "event_location"    to "Event Location",
    "contact_category"  to "Contact Category",
    "document_type"     to "Document Type"
)

val FIELD_LABEL_DESCRIPTIONS: Map<String, String> = mapOf(
    "priority"          to "Appears on Task Cards, Add Task Form, Task Details & Dashboard",
    "task_status"       to "Appears on Task Cards, Task Filters & Completion Status",
    "assigned_to"       to "Appears on Task Assignment fields & Responsibilities",
    "due_date"          to "Appears on Task Deadlines, Calendar Items & Due Dates",
    "event_category"    to "Appears on Calendar Event Cards & Meeting Creation",
    "event_location"    to "Appears on Calendar Event Location & Meeting Venues",
    "contact_category"  to "Appears on Contact Cards & Relationship Management",
    "document_type"     to "Appears on Document Cards & File Upload Classification"
)

fun parseFieldLabels(json: String): Map<String, String> = runCatching {
    val obj = JSONObject(json)
    obj.keys().asSequence().associateWith { obj.getString(it) }
}.getOrDefault(emptyMap())

fun encodeFieldLabels(map: Map<String, String>): String {
    val obj = JSONObject()
    map.forEach { (k, v) -> obj.put(k, v) }
    return obj.toString()
}

// ─────────────────────────────────────────────
// VIEW MODEL
// ─────────────────────────────────────────────

@HiltViewModel
class FileMaintViewModel @Inject constructor(
    private val auditLogDao: AuditLogDao,
    private val prefs: EAPreferences,
    private val firestore: FirebaseFirestore
) : ViewModel() {

    val userId = prefs.userId.stateIn(viewModelScope, SharingStarted.Eagerly, "")

    var isPrimaryAdmin by mutableStateOf(false)

    val auditLogs = userId.flatMapLatest { uid ->
        if (uid.isNullOrBlank()) flowOf(emptyList())
        else auditLogDao.getRecentLogsForUser(uid, 200)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val fieldLabelsJson = prefs.fieldLabels
        .stateIn(viewModelScope, SharingStarted.Eagerly, "{}")

    val userEmail = prefs.userEmail.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val sharedEmail = prefs.fieldLabelsSharedEmail.stateIn(viewModelScope, SharingStarted.Eagerly, "")

    init {
        checkPrimaryAdminStatus()
        observeSharedFieldLabels()
    }

    private fun checkPrimaryAdminStatus() {
        viewModelScope.launch {
            val uid = userId.value ?: return@launch
            try {
                val snapshot = firestore.collection("users")
                    .orderBy("createdAt", Query.Direction.ASCENDING)
                    .limit(1)
                    .get()
                    .await()
                
                if (!snapshot.isEmpty) {
                    val firstUserId = snapshot.documents.first().id
                    isPrimaryAdmin = uid == firstUserId
                }
            } catch (e: Exception) {
                isPrimaryAdmin = false
            }
        }
    }

    private fun observeSharedFieldLabels() {
        firestore.collection("system_settings").document("field_labels")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null || !snapshot.exists()) return@addSnapshotListener
                val json = snapshot.getString("labelsJson") ?: "{}"
                val targetEmail = snapshot.getString("sharedEmail") ?: ""
                val updatedBy = snapshot.getString("updatedBy") ?: ""
                val myEmail = userEmail.value ?: ""
                val myUid = userId.value ?: ""

                val isMatch = targetEmail.isNotBlank() && (
                    (myEmail.isNotBlank() && targetEmail.contains(myEmail, ignoreCase = true)) ||
                    (myUid.isNotBlank() && targetEmail.contains(myUid, ignoreCase = true)) ||
                    (myUid.isNotBlank() && updatedBy.contains(myUid, ignoreCase = true))
                )

                if (isMatch) {
                    viewModelScope.launch {
                        prefs.saveFieldLabels(json)
                        if (updatedBy != myUid && targetEmail.isNotBlank()) {
                            prefs.saveFieldLabelsSharedEmail(targetEmail)
                        }
                    }
                }
            }
    }

    fun updateSharedEmail(targetEmail: String) {
        viewModelScope.launch {
            val trimmedTarget = targetEmail.trim()
            prefs.saveFieldLabelsSharedEmail(trimmedTarget)

            val myEm = userEmail.value ?: ""
            val myId = userId.value ?: ""
            val finalTargetEmail = if (trimmedTarget.isBlank()) (if (myEm.isNotBlank()) myEm else myId) else trimmedTarget

            try {
                firestore.collection("system_settings").document("field_labels").set(
                    hashMapOf(
                        "labelsJson" to fieldLabelsJson.value,
                        "sharedEmail" to finalTargetEmail,
                        "updatedBy" to myId,
                        "updatedAt" to System.currentTimeMillis()
                    )
                )
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun saveFieldLabel(key: String, newLabel: String, targetEmail: String = "") {
        viewModelScope.launch {
            val current = parseFieldLabels(fieldLabelsJson.value).toMutableMap()
            if (newLabel.isBlank() || newLabel == DEFAULT_FIELD_LABELS[key]) {
                current.remove(key)
            } else {
                current[key] = newLabel
            }
            val encoded = encodeFieldLabels(current)
            prefs.saveFieldLabels(encoded)

            val trimmedTarget = targetEmail.trim()
            val myEm = userEmail.value ?: ""
            val myId = userId.value ?: ""
            val finalTargetEmail = if (trimmedTarget.isBlank()) (if (myEm.isNotBlank()) myEm else myId) else trimmedTarget

            try {
                firestore.collection("system_settings").document("field_labels").set(
                    hashMapOf(
                        "labelsJson" to encoded,
                        "sharedEmail" to finalTargetEmail,
                        "updatedBy" to myId,
                        "updatedAt" to System.currentTimeMillis()
                    )
                )
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun resetAllLabels() {
        viewModelScope.launch {
            prefs.saveFieldLabels("{}")
            try {
                firestore.collection("system_settings").document("field_labels").set(
                    hashMapOf("labelsJson" to "{}", "sharedEmail" to "", "updatedAt" to System.currentTimeMillis())
                )
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
}

// ─────────────────────────────────────────────
// MAIN SCREEN
// ─────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileMaintScreen(onBack: () -> Unit, vm: FileMaintViewModel = hiltViewModel()) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") }
                },
                title = {
                    Column {
                        Text("File Maintenance", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                        Text("Content Management System", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
        ) {
            FieldLabelsTab(vm)
        }
    }
}

// ═══════════════════════════════════════════════
// FIELD LABELS
// ═══════════════════════════════════════════════

@Composable
private fun FieldLabelsTab(vm: FileMaintViewModel) {
    val labelsJson by vm.fieldLabelsJson.collectAsState()
    val overrides = remember(labelsJson) { parseFieldLabels(labelsJson) }
    var editingKey by remember { mutableStateOf<String?>(null) }
    var editingValue by remember { mutableStateOf("") }
    var showResetConfirm by remember { mutableStateOf(false) }

    val currentSharedEmail by vm.sharedEmail.collectAsState()
    var sharedEmailInput by remember(currentSharedEmail) { mutableStateOf(currentSharedEmail) }

    LaunchedEffect(currentSharedEmail) {
        sharedEmailInput = currentSharedEmail
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            icon = { Icon(Icons.Default.RestartAlt, null, tint = EAError) },
            title = { Text("Reset All Labels?") },
            text = { Text("All custom field names will be restored to their original defaults.") },
            confirmButton = {
                Button(
                    onClick = { vm.resetAllLabels(); showResetConfirm = false },
                    colors = ButtonDefaults.buttonColors(containerColor = EAError)
                ) { Text("Reset") }
            },
            dismissButton = { TextButton(onClick = { showResetConfirm = false }) { Text("Cancel") } }
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, EAPrimary.copy(alpha = 0.2f))
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.AlternateEmail, null, tint = EAPrimary, modifier = Modifier.size(20.dp))
                        Text("Share Custom Field Labels With Specific Email", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = EAPrimary)
                    }
                    Text(
                        "Enter a recipient's email address below to sync these custom field labels directly to their device. If left blank, these custom labels will be private and visible to you only.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val context = androidx.compose.ui.platform.LocalContext.current
                    OutlinedTextField(
                        value = sharedEmailInput,
                        onValueChange = { sharedEmailInput = it },
                        label = { Text("Recipient Email Address") },
                        placeholder = { Text("e.g. boss@company.com") },
                        leadingIcon = { Icon(Icons.Default.AlternateEmail, null, tint = EAPrimary) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Button(
                            onClick = {
                                vm.updateSharedEmail(sharedEmailInput)
                                android.widget.Toast.makeText(
                                    context,
                                    if (sharedEmailInput.isBlank()) "Custom labels set to Private (visible to you only)"
                                    else "Recipient email saved: ${sharedEmailInput.trim()}",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            },
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Default.Save, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Save Recipient Email")
                        }
                    }
                }
            }
        }
        item {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = EAPrimary.copy(alpha = 0.08f)),
                border = BorderStroke(1.dp, EAPrimary.copy(alpha = 0.25f))
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(Icons.Default.Edit, null, tint = EAPrimary, modifier = Modifier.size(22.dp).padding(top = 2.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Rename Field Labels", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = EAPrimary)
                        Text(
                            "Customize how fields are named across the app to match your department. Tap the pencil icon to rename any field.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        items(DEFAULT_FIELD_LABELS.entries.toList()) { (key, default) ->
            val currentLabel = overrides[key] ?: default
            val isEditing = editingKey == key
            val isCustomized = overrides.containsKey(key)
            val description = FIELD_LABEL_DESCRIPTIONS[key] ?: ""

            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (isCustomized) EAPrimary.copy(alpha = 0.06f) else MaterialTheme.colorScheme.surface
                ),
                elevation = CardDefaults.cardElevation(if (isEditing) 4.dp else 1.dp),
                border = if (isCustomized) BorderStroke(1.dp, EAPrimary.copy(alpha = 0.3f)) else null
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(currentLabel, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                                if (isCustomized) {
                                    Surface(shape = RoundedCornerShape(4.dp), color = EAPrimary.copy(alpha = 0.15f)) {
                                        Text("Custom", style = MaterialTheme.typography.labelSmall, color = EAPrimary,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
                                    }
                                }
                            }
                            if (description.isNotBlank()) {
                                Text(description, style = MaterialTheme.typography.labelSmall, color = EAPrimary, fontWeight = FontWeight.Medium)
                            }
                            if (isCustomized) {
                                Text("Default: $default", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (isCustomized && !isEditing) {
                            IconButton(onClick = { vm.saveFieldLabel(key, default, sharedEmailInput) }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Default.RestartAlt, "Reset", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                            }
                        }
                        IconButton(
                            onClick = {
                                if (isEditing) { editingKey = null } else { editingKey = key; editingValue = currentLabel }
                            },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                if (isEditing) Icons.Default.Close else Icons.Default.Edit,
                                null,
                                tint = if (isEditing) EAError else EAPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    AnimatedVisibility(visible = isEditing) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = editingValue,
                                onValueChange = { editingValue = it },
                                label = { Text("New label") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(
                                    onDone = {
                                        if (editingValue.isNotBlank()) {
                                            vm.saveFieldLabel(key, editingValue.trim(), sharedEmailInput)
                                            editingKey = null
                                        }
                                    }
                                ),
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp)
                            )
                            Button(
                                onClick = { vm.saveFieldLabel(key, editingValue.trim(), sharedEmailInput); editingKey = null },
                                enabled = editingValue.isNotBlank(),
                                shape = RoundedCornerShape(10.dp)
                            ) { Text("Save") }
                        }
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { showResetConfirm = true },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = EAError),
                border = BorderStroke(1.dp, EAError.copy(alpha = 0.5f))
            ) {
                Icon(Icons.Default.RestartAlt, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Reset All to Defaults")
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ═══════════════════════════════════════════════
// AUDIT LOG
// ═══════════════════════════════════════════════

@Composable
private fun AuditLogTab(logs: List<AuditLogEntity>) {
    val sdf = remember { SimpleDateFormat("MMM d, h:mm:ss a", Locale.getDefault()) }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (logs.isEmpty()) {
            item {
                Box(Modifier.fillMaxWidth().padding(top = 48.dp), Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.History, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f), modifier = Modifier.size(48.dp))
                        Text("No audit logs yet", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        } else {
            items(logs) { log ->
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(1.dp)
                ) {
                    Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                        Box(modifier = Modifier.size(8.dp).background(EASecondary, CircleShape).padding(top = 6.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                Text(log.action, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = EASecondary)
                                Text(sdf.format(Date(log.timestamp)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text("${log.entityType} - ${log.userId.take(12)}...", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            log.details?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }
        }
    }
}

// ─────────────────────────────────────────────
// AUDIT LOG SCREEN — standalone for navigation
// ─────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuditLogScreen(onBack: () -> Unit, vm: FileMaintViewModel = hiltViewModel()) {
    val auditLogs by vm.auditLogs.collectAsState()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Audit Log", fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, null) } }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.padding(padding)) { AuditLogTab(auditLogs) }
    }
}

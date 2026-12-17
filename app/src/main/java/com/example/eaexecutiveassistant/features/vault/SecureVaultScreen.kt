package com.example.eaexecutiveassistant.features.vault

import android.widget.Toast
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.*
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.example.eaexecutiveassistant.core.data.local.dao.VaultDao
import com.example.eaexecutiveassistant.core.data.local.entity.VaultEntryEntity
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.example.eaexecutiveassistant.core.domain.model.UserRole
import com.example.eaexecutiveassistant.theme.*
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class VaultEntry(val id: String, val label: String, val value: String, val type: String = "TEXT")

@HiltViewModel
class VaultViewModel @Inject constructor(
    private val vaultDao: VaultDao,
    private val prefs: EAPreferences,
    private val firestore: FirebaseFirestore
) : ViewModel() {
    var isUnlocked by mutableStateOf(false)
    
    val userId = prefs.userId.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val entries: StateFlow<List<VaultEntry>> = userId.flatMapLatest { uid ->
        if (uid.isNullOrBlank()) flowOf(emptyList())
        else vaultDao.getVaultEntriesForUser(uid).map { entities ->
            entities.map { VaultEntry(it.id, it.label, it.value, it.type) }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private var firestoreListener: ListenerRegistration? = null

    init {
        viewModelScope.launch {
            userId.collect { uid ->
                if (!uid.isNullOrBlank()) startFirestoreListener(uid)
            }
        }
    }

    private fun startFirestoreListener(uid: String) {
        firestoreListener?.remove()
        firestoreListener = firestore.collection("vault")
            .whereEqualTo("createdBy", uid)
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                viewModelScope.launch {
                    val entities = snapshot.documents.mapNotNull { doc ->
                        try {
                            VaultEntryEntity(
                                id = doc.getString("id") ?: doc.id,
                                label = doc.getString("label") ?: "",
                                value = doc.getString("value") ?: "",
                                type = doc.getString("type") ?: "TEXT",
                                createdBy = uid,
                                createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis()
                            )
                        } catch (_: Exception) { null }
                    }
                    if (entities.isNotEmpty()) {
                        entities.forEach { vaultDao.insertEntry(it) }
                    }
                }
            }
    }

    var newLabel by mutableStateOf("")
    var newValue by mutableStateOf("")
    var showAddDialog by mutableStateOf(false)

    fun addEntry() {
        if (newLabel.isBlank() || newValue.isBlank()) return
        viewModelScope.launch {
            val uid = userId.value ?: return@launch
            
            val entryId = java.util.UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            
            val entity = VaultEntryEntity(
                id = entryId,
                label = newLabel,
                value = newValue,
                createdBy = uid,
                createdAt = now
            )
            
            // Save locally
            vaultDao.insertEntry(entity)
            
            // Sync with Firestore
            firestore.collection("vault").document(entryId).set(hashMapOf(
                "id" to entryId,
                "label" to newLabel,
                "value" to newValue,
                "type" to "TEXT",
                "createdBy" to uid,
                "createdAt" to now
            ))
            
            newLabel = ""; newValue = ""; showAddDialog = false
        }
    }

    fun deleteEntry(id: String) { 
        viewModelScope.launch {
            vaultDao.deleteEntry(id)
            firestore.collection("vault").document(id).delete()
        } 
    }

    override fun onCleared() {
        super.onCleared()
        firestoreListener?.remove()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SecureVaultScreen(onBack: () -> Unit, role: UserRole, vm: VaultViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val entries by vm.entries.collectAsState()

    fun authenticate() {
        val biometricManager = BiometricManager.from(context)
        val canAuthenticate = biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)

        if (canAuthenticate == BiometricManager.BIOMETRIC_SUCCESS) {
            val executor = ContextCompat.getMainExecutor(context)
            val activity = context as? FragmentActivity
            
            if (activity != null) {
                val biometricPrompt = BiometricPrompt(activity, executor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { 
                        vm.isUnlocked = true 
                    }
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        Toast.makeText(context, "Authentication error: $errString", Toast.LENGTH_SHORT).show()
                    }
                    override fun onAuthenticationFailed() {
                        Toast.makeText(context, "Authentication failed", Toast.LENGTH_SHORT).show()
                    }
                })
                val promptInfo = BiometricPrompt.PromptInfo.Builder()
                    .setTitle("EA Secure Vault")
                    .setSubtitle("Authenticate to access sensitive information")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .build()
                biometricPrompt.authenticate(promptInfo)
            } else {
                // Fallback if not an activity
                vm.isUnlocked = true
            }
        } else {
            // Fallback: just unlock for devices without biometrics
            vm.isUnlocked = true
        }
    }

    if (vm.showAddDialog) {
        var showValue by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { vm.showAddDialog = false },
            title = { Text("Add Vault Entry") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = vm.newLabel, onValueChange = { vm.newLabel = it }, label = { Text("Label (e.g. 'CEO Private Number')") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = vm.newValue, onValueChange = { vm.newValue = it }, label = { Text("Secure Value") }, modifier = Modifier.fillMaxWidth(),
                        visualTransformation = if (showValue) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = { IconButton(onClick = { showValue = !showValue }) { Icon(if (showValue) Icons.Default.VisibilityOff else Icons.Default.Visibility, null) } })
                }
            },
            confirmButton = { Button(onClick = { vm.addEntry() }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { vm.showAddDialog = false }) { Text("Cancel") } }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Lock, null, tint = EAError)
                        Text("Secure Vault", fontWeight = FontWeight.Bold)
                    }
                },
                navigationIcon = { IconButton(onClick = { vm.isUnlocked = false; onBack() }) { Icon(Icons.Default.ArrowBack, null) } },
                actions = { 
                    if (vm.isUnlocked) IconButton(onClick = { vm.isUnlocked = false }) { Icon(Icons.Default.LockOpen, "Lock Vault") }
                }
            )
        },
        floatingActionButton = {
            if (vm.isUnlocked) {
                ExtendedFloatingActionButton(onClick = { vm.showAddDialog = true }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("Add Entry") })
            }
        }
    ) { padding ->
        if (!vm.isUnlocked) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Background
                AsyncImage(
                    model = "https://images.unsplash.com/photo-1486406146926-c627a92ad1ab?q=80&w=2070&auto=format&fit=crop",
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
                
                // Dark Overlay
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.7f))
                )

                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp)
                        .imePadding()
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(24.dp)
                ) {
                    Box(modifier = Modifier.size(100.dp).background(Color.White.copy(alpha = 0.15f), CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Lock, null, modifier = Modifier.size(48.dp), tint = Color.White)
                    }
                    Text("Secure Vault", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Color.White)
                    Text(
                        "This area contains sensitive information.\nAuthentication is required to access.", 
                        style = MaterialTheme.typography.bodyMedium, 
                        color = Color.White.copy(alpha = 0.8f), 
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                    Button(
                        onClick = { authenticate() }, 
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                        modifier = Modifier.height(52.dp).fillMaxWidth(0.8f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Fingerprint, null); Spacer(Modifier.width(8.dp)); Text("Authenticate")
                    }
                }
            }
        } else {
            Column(modifier = Modifier.padding(padding)) {
                // Header when unlocked
                Box(modifier = Modifier.fillMaxWidth().height(120.dp)) {
                    AsyncImage(
                        model = "https://images.unsplash.com/photo-1486406146926-c627a92ad1ab?q=80&w=2070&auto=format&fit=crop",
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                    Box(modifier = Modifier.fillMaxSize().background(
                        Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.3f), MaterialTheme.colorScheme.surface))
                    ))
                    Text(
                        "Authorized Access",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.CenterStart).padding(24.dp)
                    )
                }
                Card(modifier = Modifier.fillMaxWidth().padding(16.dp), colors = CardDefaults.cardColors(containerColor = EASuccess.copy(alpha = 0.1f)), shape = RoundedCornerShape(12.dp)) {
                    Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.CheckCircle, null, tint = EASuccess)
                        Text("Vault unlocked. Tap 🔓 to lock again.", style = MaterialTheme.typography.bodySmall, color = EASuccess)
                    }
                }

                if (entries.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.VpnKey, null, modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
                            Text("No vault entries yet", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("Add sensitive information like private numbers,\npasswords, or confidential notes", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        }
                    }
                } else {
                    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(entries, key = { it.id }) { entry ->
                            VaultEntryItem(entry, role) { vm.deleteEntry(it) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun VaultEntryItem(entry: VaultEntry, role: UserRole, onDelete: (String) -> Unit) {
    var revealed by remember { mutableStateOf(false) }
    Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), elevation = CardDefaults.cardElevation(2.dp),
        border = BorderStroke(1.dp, EAError.copy(alpha = 0.2f))) {
        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(modifier = Modifier.size(44.dp).background(EAError.copy(alpha = 0.1f), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.VpnKey, null, tint = EAError, modifier = Modifier.size(22.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(entry.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(if (revealed) entry.value else "•".repeat(minOf(entry.value.length, 12)), style = MaterialTheme.typography.bodySmall, color = if (revealed) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { revealed = !revealed }) { Icon(if (revealed) Icons.Default.VisibilityOff else Icons.Default.Visibility, null) }
            if (role == UserRole.ADMIN) {
                IconButton(onClick = { onDelete(entry.id) }) { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

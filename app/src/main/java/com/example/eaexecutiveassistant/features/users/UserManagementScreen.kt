package com.example.eaexecutiveassistant.features.users

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.example.eaexecutiveassistant.core.data.local.dao.UserDao
import com.example.eaexecutiveassistant.core.data.local.entity.UserEntity
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.example.eaexecutiveassistant.core.data.repository.AuthRepository
import com.example.eaexecutiveassistant.core.domain.model.*
import com.example.eaexecutiveassistant.theme.*
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import javax.inject.Inject

@HiltViewModel
class UserManagementViewModel @Inject constructor(
    private val userDao: UserDao,
    private val authRepo: AuthRepository,
    private val firestore: FirebaseFirestore,
    private val prefs: EAPreferences
) : ViewModel() {
    val users = combine(userDao.getAllUsersForManagement(), prefs.personnelIds) { all, ids ->
        all.filter { ids.contains(it.id) }.map { it.toDomain() }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    var isSearching by mutableStateOf(false)
    var searchError by mutableStateOf<String?>(null)

    private var userListener: ListenerRegistration? = null

    init {
        startUserUpdateListener()
    }

    private fun startUserUpdateListener() {
        userListener = firestore.collection("users")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                viewModelScope.launch {
                    val managedIds = prefs.personnelIds.first()
                    val updates = mutableListOf<UserEntity>()
                    val snapshotDocIds = snapshot.documents.map { it.id }.toSet()

                    for (doc in snapshot.documents) {
                        val isDeleted = doc.getBoolean("isDeleted") ?: false
                        if (managedIds.contains(doc.id)) {
                            if (isDeleted) {
                                prefs.removePersonnelId(doc.id)
                                userDao.deleteUserById(doc.id)
                            } else {
                                updates.add(
                                    UserEntity(
                                        id = doc.id,
                                        email = doc.getString("email") ?: "",
                                        displayName = doc.getString("displayName") ?: "",
                                        role = doc.getString("role") ?: "USER",
                                        phone = doc.getString("phone"),
                                        avatarUrl = doc.getString("avatarUrl"),
                                        isActive = doc.getBoolean("isActive") ?: true,
                                        createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis(),
                                        updatedAt = doc.getLong("updatedAt") ?: System.currentTimeMillis()
                                    )
                                )
                            }
                        }
                    }

                    if (snapshot.documents.isNotEmpty()) {
                        managedIds.forEach { id ->
                            if (!snapshotDocIds.contains(id)) {
                                prefs.removePersonnelId(id)
                                userDao.deleteUserById(id)
                            }
                        }
                    }

                    if (updates.isNotEmpty()) {
                        userDao.insertUsers(updates)
                    }
                }
            }
    }

    fun addUserByEmail(email: String) {
        val trimmed = email.trim()
        if (trimmed.isBlank()) return
        viewModelScope.launch {
            isSearching = true
            searchError = null
            try {
                val snapshot = firestore.collection("users")
                    .whereEqualTo("email", trimmed)
                    .limit(1)
                    .get()
                    .await()

                if (snapshot.isEmpty) {
                    searchError = "User not found"
                } else {
                    val doc: DocumentSnapshot = snapshot.documents.first()
                    val managedIds = prefs.personnelIds.first()
                    if (managedIds.contains(doc.id)) {
                        searchError = "This email ($trimmed) is already added to your personnel list."
                        return@launch
                    }

                    val entity = UserEntity(
                        id = doc.id,
                        email = doc.getString("email") ?: "",
                        displayName = doc.getString("displayName") ?: "",
                        role = doc.getString("role") ?: "USER",
                        phone = doc.getString("phone"),
                        avatarUrl = doc.getString("avatarUrl"),
                        isActive = doc.getBoolean("isActive") ?: true,
                        createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis(),
                        updatedAt = doc.getLong("updatedAt") ?: System.currentTimeMillis()
                    )
                    userDao.insertUser(entity)
                    prefs.addPersonnelId(doc.id) // Manually add to personnel list
                    searchError = null
                }
            } catch (e: Exception) {
                searchError = "Error: ${e.message}"
            } finally {
                isSearching = false
            }
        }
    }

    var deletingUserId by mutableStateOf<String?>(null)

    fun deleteUserAccount(userId: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            deletingUserId = userId
            try {
                authRepo.deleteUser(userId)
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                deletingUserId = null
                onDone()
            }
        }
    }

    fun removePersonnel(userId: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            deletingUserId = userId
            try {
                prefs.removePersonnelId(userId)
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                deletingUserId = null
                onDone()
            }
        }
    }

    fun updateRole(userId: String, newRole: UserRole) {
        viewModelScope.launch { authRepo.updateUserRole(userId, newRole) }
    }

    fun clearPersonnel() {
        viewModelScope.launch {
            prefs.clearPersonnelIds()
        }
    }

    override fun onCleared() {
        super.onCleared()
        userListener?.remove()
    }
}

@HiltViewModel
class CreateUserViewModel @Inject constructor(private val authRepo: AuthRepository) : ViewModel() {
    var email by mutableStateOf("")
    var password by mutableStateOf("")
    var confirmPassword by mutableStateOf("")
    var displayName by mutableStateOf("")
    var selectedRole by mutableStateOf(UserRole.USER)
    var isSaving by mutableStateOf(false)
    var errorMessage by mutableStateOf<String?>(null)
    var successMessage by mutableStateOf<String?>(null)

    val hasMinLength get() = password.length >= 8
    val hasUppercase get() = password.any { it.isUpperCase() }
    val hasLowercase get() = password.any { it.isLowerCase() }
    val hasDigit get() = password.any { it.isDigit() }
    val hasSpecial get() = password.any { !it.isLetterOrDigit() }

    val passwordScore: Int
        get() {
            var score = 0
            if (hasMinLength) score++
            if (hasUppercase) score++
            if (hasLowercase) score++
            if (hasDigit) score++
            if (hasSpecial) score++
            return score
        }

    val isPasswordStrong get() = passwordScore == 5

    fun validatePasswordStrength(): String? {
        if (!hasMinLength) return "Password must be at least 8 characters long"
        if (!hasUppercase) return "Password must contain at least one uppercase letter (A-Z)"
        if (!hasLowercase) return "Password must contain at least one lowercase letter (a-z)"
        if (!hasDigit) return "Password must contain at least one number (0-9)"
        if (!hasSpecial) return "Password must contain at least one special character (@#\$%^&*!)"
        return null
    }

    fun create(onSuccess: (String) -> Unit) {
        val trimmedEmail = email.trim()
        val trimmedDisplayName = displayName.trim()

        if (trimmedEmail.isBlank() || password.isBlank() || confirmPassword.isBlank() || trimmedDisplayName.isBlank()) {
            errorMessage = "All fields are required"; return
        }

        val passwordError = validatePasswordStrength()
        if (passwordError != null) {
            errorMessage = passwordError; return
        }

        if (password != confirmPassword) {
            errorMessage = "Passwords do not match"; return
        }

        viewModelScope.launch {
            isSaving = true; errorMessage = null
            when (val result = authRepo.createUser(trimmedEmail, password, trimmedDisplayName, selectedRole)) {
                is com.example.eaexecutiveassistant.core.data.repository.AuthResult.Success -> { 
                    successMessage = "Account created for $trimmedEmail! Verification email sent."
                    clearForm()
                    onSuccess(trimmedEmail)
                }
                is com.example.eaexecutiveassistant.core.data.repository.AuthResult.Error -> errorMessage = result.message
                else -> {}
            }
            isSaving = false
        }
    }

    fun clearForm() {
        email = ""
        password = ""
        confirmPassword = ""
        displayName = ""
        selectedRole = UserRole.USER
        errorMessage = null
        successMessage = null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserManagementScreen(
    role: UserRole = UserRole.USER,
    onCreateUser: () -> Unit,
    onBack: () -> Unit,
    vm: UserManagementViewModel = hiltViewModel()
) {
    val users by vm.users.collectAsState()
    var showRoleDialog by remember { mutableStateOf<User?>(null) }
    var showDeleteConfirmDialog by remember { mutableStateOf<User?>(null) }
    var showAddEmailDialog by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var emailInput by remember { mutableStateOf("") }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Reset Personnel List") },
            text = { Text("This will clear all users from this management list. You can add them back manually by email later. (This does not delete their accounts)") },
            confirmButton = {
                Button(onClick = { vm.clearPersonnel(); showClearConfirm = false }, colors = ButtonDefaults.buttonColors(containerColor = EAError)) {
                    Text("Clear All")
                }
            },
            dismissButton = { TextButton(onClick = { showClearConfirm = false }) { Text("Cancel") } }
        )
    }

    if (showAddEmailDialog) {
        AlertDialog(
            onDismissRequest = { showAddEmailDialog = false },
            title = { Text("Add Personnel by Email") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Enter the exact email address of the registered user account to add them to your personnel list.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = emailInput,
                        onValueChange = { emailInput = it },
                        label = { Text("User Email") },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    )
                    if (vm.searchError != null) {
                        Text(vm.searchError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                    }
                    if (vm.isSearching) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { vm.addUserByEmail(emailInput) },
                    enabled = !vm.isSearching && emailInput.isNotBlank()
                ) { Text("Add Personnel") }
            },
            dismissButton = {
                TextButton(onClick = { 
                    showAddEmailDialog = false 
                    emailInput = ""
                    vm.searchError = null
                }) { Text("Cancel") }
            }
        )

        LaunchedEffect(users.size) {
            if (emailInput.isNotBlank() && vm.searchError == null && !vm.isSearching) {
                if (users.any { it.email.equals(emailInput.trim(), ignoreCase = true) }) {
                    showAddEmailDialog = false
                    emailInput = ""
                }
            }
        }
    }

    showRoleDialog?.let { user ->
        var newRole by remember { mutableStateOf(user.role) }
        AlertDialog(onDismissRequest = { showRoleDialog = null },
            title = { Text("Change Role: ${user.displayName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    UserRole.entries.forEach { r ->
                        Row(modifier = Modifier.fillMaxWidth().selectable(selected = newRole == r, onClick = { newRole = r }).padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RadioButton(selected = newRole == r, onClick = { newRole = r })
                            Text(r.name, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = { Button(onClick = { vm.updateRole(user.id, newRole); showRoleDialog = null }) { Text("Update") } },
            dismissButton = { TextButton(onClick = { showRoleDialog = null }) { Text("Cancel") } }
        )
    }

    showDeleteConfirmDialog?.let { targetUser ->
        AlertDialog(
            onDismissRequest = { if (vm.deletingUserId == null) showDeleteConfirmDialog = null },
            icon = { Icon(Icons.Default.PersonRemove, null, tint = EAError, modifier = Modifier.size(32.dp)) },
            title = { Text("Account & Personnel Options", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Select an action for ${targetUser.displayName} (${targetUser.email}):")
                    
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f),
                        border = BorderStroke(1.dp, EAError.copy(alpha = 0.3f)),
                        modifier = Modifier.fillMaxWidth().clickable(enabled = vm.deletingUserId == null) {
                            vm.deleteUserAccount(targetUser.id) {
                                showDeleteConfirmDialog = null
                            }
                        }
                    ) {
                        Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.DeleteForever, null, tint = EAError, modifier = Modifier.size(24.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Delete Account & Purge Data", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = EAError)
                                Text("Permanently deletes user account from database and purges cloud records.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                        modifier = Modifier.fillMaxWidth().clickable(enabled = vm.deletingUserId == null) {
                            vm.removePersonnel(targetUser.id) {
                                showDeleteConfirmDialog = null
                            }
                        }
                    ) {
                        Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.PersonOff, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Remove from Personnel List Only", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                                Text("Removes from this view without deleting their account.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }

                    if (vm.deletingUserId == targetUser.id) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Processing deletion...", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(
                    onClick = { showDeleteConfirmDialog = null },
                    enabled = vm.deletingUserId == null
                ) { Text("Cancel") }
            },
            shape = RoundedCornerShape(24.dp)
        )
    }

    Scaffold(
        topBar = { 
            TopAppBar(
                title = { }, 
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, null, tint = Color.White) } },
                actions = {
                    if (role != UserRole.ADMIN) {
                        IconButton(onClick = { showAddEmailDialog = true }) { Icon(Icons.Default.PersonSearch, null, tint = Color.White) }
                    }
                    IconButton(onClick = { showClearConfirm = true }) { Icon(Icons.Default.DeleteSweep, null, tint = Color.White) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            ) 
        },
        floatingActionButton = { 
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.End) {
                if (role == UserRole.ADMIN) {
                    ExtendedFloatingActionButton(
                        onClick = onCreateUser,
                        icon = { Icon(Icons.Default.PersonAdd, null) },
                        text = { Text("Register an Email") },
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                } else {
                    ExtendedFloatingActionButton(
                        onClick = { showAddEmailDialog = true },
                        icon = { Icon(Icons.Default.Email, null) },
                        text = { Text("Add by Email") }
                    )
                }
            }
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize()) {
            // Standardized Header
            Box(modifier = Modifier.fillMaxWidth().height(200.dp)) {
                AsyncImage(
                    model = "https://images.unsplash.com/photo-1556761175-b413da4baf72?q=80&w=2074&auto=format&fit=crop",
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
                Box(modifier = Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.3f),
                            GradientStart.copy(alpha = 0.7f),
                            GradientEnd.copy(alpha = 0.95f)
                        )
                    )
                ))
                
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 24.dp, end = 24.dp, bottom = 32.dp)
                ) {
                    Text(
                        "System Personnel",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.White
                    )
                    Text(
                        "User accounts & access permissions",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.7f),
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Row(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatChip("Total", users.size.toString(), EAInfo)
                        StatChip("Admins", users.count { it.role == UserRole.ADMIN }.toString(), EASecondary)
                        StatChip("Users", users.count { it.role == UserRole.USER }.toString(), EASuccess)
                    }
                }
                if (users.isEmpty()) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            elevation = CardDefaults.cardElevation(2.dp)
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(32.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    Icons.Default.GroupAdd,
                                    contentDescription = null,
                                    modifier = Modifier.size(48.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    "No Personnel Accounts Added",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    if (role == UserRole.ADMIN)
                                        "Click 'Register an Email' below to add a registered user account to system personnel."
                                    else
                                        "Click 'Add by Email' below to add a registered user account to your personnel management view.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                            }
                        }
                    }
                } else {
                    items(users, key = { it.id }) { user ->
                        UserItem(
                            user = user, 
                            isDeleting = vm.deletingUserId == user.id,
                            canManageRole = role == UserRole.ADMIN,
                            onRoleChange = { showRoleDialog = user }, 
                            onDelete = { showDeleteConfirmDialog = user }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun StatChip(label: String, value: String, color: Color) {
    Card(shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.1f))) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold, color = color)
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun UserItem(
    user: User,
    isDeleting: Boolean = false,
    canManageRole: Boolean = true,
    onRoleChange: () -> Unit,
    onDelete: () -> Unit
) {
    val roleColor = when (user.role) { UserRole.ADMIN -> EASecondary; UserRole.USER -> EASuccess }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(2.dp)
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .background(roleColor.copy(alpha = 0.15f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    user.displayName.takeIf { it.isNotBlank() }?.first()?.uppercase() ?: "?",
                    style = MaterialTheme.typography.titleMedium,
                    color = roleColor,
                    fontWeight = FontWeight.Bold
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    user.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    user.email,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .background(roleColor.copy(alpha = 0.15f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(user.role.name, style = MaterialTheme.typography.labelSmall, color = roleColor)
                    }
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (canManageRole) {
                    IconButton(
                        onClick = onRoleChange,
                        enabled = !isDeleting,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Default.ManageAccounts, null, tint = EASecondary, modifier = Modifier.size(18.dp))
                    }
                }

                if (isDeleting) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), color = EAError, strokeWidth = 2.dp)
                } else {
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Default.Delete, null, tint = EAError, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun RequirementPill(label: String, isMet: Boolean) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (isMet) EASuccess.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, if (isMet) EASuccess.copy(alpha = 0.3f) else Color.Transparent)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                if (isMet) Icons.Default.Check else Icons.Default.Close,
                null,
                tint = if (isMet) EASuccess else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(12.dp)
            )
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = if (isMet) EASuccess else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (isMet) FontWeight.Bold else FontWeight.Normal
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CreateUserScreen(presetRole: String = "USER", onBack: () -> Unit, vm: CreateUserViewModel = hiltViewModel()) {
    LaunchedEffect(presetRole) {
        vm.clearForm()
        vm.selectedRole = runCatching { UserRole.valueOf(presetRole) }.getOrDefault(UserRole.USER)
    }
    var showRoleMenu by remember { mutableStateOf(false) }
    var passwordVisible by remember { mutableStateOf(false) }
    var confirmPasswordVisible by remember { mutableStateOf(false) }
    var createdUserEmail by remember { mutableStateOf<String?>(null) }

    createdUserEmail?.let { userEmail ->
        AlertDialog(
            onDismissRequest = { createdUserEmail = null; onBack() },
            icon = { Icon(Icons.Default.MarkEmailRead, null, tint = EAPrimary, modifier = Modifier.size(36.dp)) },
            title = { Text("Verification Link Sent!", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("User account successfully created for $userEmail.", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text("An official email verification link has been sent to $userEmail. The user must click the link to verify their address before accessing the system.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        createdUserEmail = null
                        onBack()
                    },
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("OK", fontWeight = FontWeight.Bold)
                }
            },
            shape = RoundedCornerShape(24.dp)
        )
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Create User") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.Close, null) } },
        actions = { TextButton(onClick = { vm.create { createdUserEmail = it } }, enabled = !vm.isSaving) { Text("Create") } }) }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Email Verification Requirement Notice
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.MarkEmailRead, null, tint = EAPrimary, modifier = Modifier.size(22.dp))
                    Text(
                        "Account Provisioning Notice: An official verification link will be sent to the registered email address. Please ensure the email address is active and correct for validation and system access.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            OutlinedTextField(value = vm.displayName, onValueChange = { vm.displayName = it }, label = { Text("Full Name *") }, leadingIcon = { Icon(Icons.Default.Badge, null, tint = EAPrimary) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
            OutlinedTextField(value = vm.email, onValueChange = { vm.email = it }, label = { Text("Email Address *") }, leadingIcon = { Icon(Icons.Default.Email, null, tint = EAPrimary) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Email))
            
            OutlinedTextField(
                value = vm.password,
                onValueChange = { vm.password = it },
                label = { Text("Password *") },
                leadingIcon = { Icon(Icons.Default.Lock, null, tint = EAPrimary) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                visualTransformation = if (passwordVisible) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                trailingIcon = { IconButton(onClick = { passwordVisible = !passwordVisible }) { Icon(if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility, null, tint = EAPrimary) } }
            )

            // Live Password Strength Meter
            androidx.compose.animation.AnimatedVisibility(visible = vm.password.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val score = vm.passwordScore
                    val strengthColor = when {
                        score <= 2 -> EAError
                        score <= 4 -> EAWarning
                        else -> EASuccess
                    }
                    val strengthLabel = when {
                        score <= 2 -> "Weak Password"
                        score <= 4 -> "Medium Strength"
                        else -> "Strong Password"
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Strength: $strengthLabel", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = strengthColor)
                        Text("$score/5 Requirements", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }

                    LinearProgressIndicator(
                        progress = { score / 5f },
                        modifier = Modifier.fillMaxWidth().height(6.dp),
                        color = strengthColor,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(top = 4.dp)
                    ) {
                        RequirementPill("8+ Chars", vm.hasMinLength)
                        RequirementPill("Uppercase (A-Z)", vm.hasUppercase)
                        RequirementPill("Lowercase (a-z)", vm.hasLowercase)
                        RequirementPill("Number (0-9)", vm.hasDigit)
                        RequirementPill("Symbol (@#$%)", vm.hasSpecial)
                    }
                }
            }

            OutlinedTextField(
                value = vm.confirmPassword,
                onValueChange = { vm.confirmPassword = it },
                label = { Text("Confirm Password *") },
                leadingIcon = { Icon(Icons.Default.Lock, null, tint = EAPrimary) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                visualTransformation = if (confirmPasswordVisible) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                trailingIcon = { IconButton(onClick = { confirmPasswordVisible = !confirmPasswordVisible }) { Icon(if (confirmPasswordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility, null, tint = EAPrimary) } }
            )

            ExposedDropdownMenuBox(expanded = showRoleMenu, onExpandedChange = { showRoleMenu = it }) {
                OutlinedTextField(value = vm.selectedRole.name, onValueChange = {}, readOnly = true, label = { Text("Role") }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(showRoleMenu) }, modifier = Modifier.fillMaxWidth().menuAnchor(), shape = RoundedCornerShape(12.dp))
                ExposedDropdownMenu(expanded = showRoleMenu, onDismissRequest = { showRoleMenu = false }) {
                    UserRole.entries.forEach { r -> DropdownMenuItem(text = { Text(r.name) }, onClick = { vm.selectedRole = r; showRoleMenu = false }) }
                }
            }

            vm.errorMessage?.let { Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) { Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { Icon(Icons.Default.Error, null, tint = MaterialTheme.colorScheme.error); Text(it, color = MaterialTheme.colorScheme.onErrorContainer) } } }
            vm.successMessage?.let { Text(it, color = EASuccess, style = MaterialTheme.typography.bodyMedium) }
            if (vm.isSaving) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}

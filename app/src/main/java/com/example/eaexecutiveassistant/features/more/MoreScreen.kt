package com.example.eaexecutiveassistant.features.more

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.*
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.ui.platform.LocalContext
import android.widget.Toast
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.example.eaexecutiveassistant.core.data.repository.AuthRepository
import com.example.eaexecutiveassistant.core.domain.model.UserRole
import com.example.eaexecutiveassistant.theme.*
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import javax.inject.Inject

@HiltViewModel
class MoreViewModel @Inject constructor(
    private val prefs: EAPreferences,
    private val authRepo: AuthRepository,
    private val firestore: FirebaseFirestore
) : ViewModel() {
    val isDarkMode = prefs.isDarkMode
    val userEmail = prefs.userEmail
    val isProUser = prefs.isProUser
    val subscriptionPlan = prefs.subscriptionPlan

    var isPrimaryAdmin by mutableStateOf(false)

    init {
        checkPrimaryAdminStatus()
    }

    private fun checkPrimaryAdminStatus() {
        viewModelScope.launch {
            val uid = prefs.userId.firstOrNull() ?: return@launch
            try {
                val snapshot = firestore.collection("users")
                    .orderBy("createdAt", Query.Direction.ASCENDING)
                    .limit(1)
                    .get()
                    .await()
                if (!snapshot.isEmpty) {
                    isPrimaryAdmin = uid == snapshot.documents.first().id
                }
            } catch (e: Exception) {
                isPrimaryAdmin = false
            }
        }
    }

    val isGoogleUser get() = authRepo.isGoogleUser

    fun toggleDarkMode(enabled: Boolean) {
        viewModelScope.launch {
            prefs.setDarkMode(enabled)
        }
    }

    var isDeletingAccount by mutableStateOf(false)
    var reauthError by mutableStateOf<String?>(null)

    fun deleteAccountWithReauth(
        password: String,
        onSuccess: () -> Unit,
        onWrongPassword: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        viewModelScope.launch {
            isDeletingAccount = true
            reauthError = null
            try {
                authRepo.reauthenticateAndDeleteAccount(password)
                onSuccess()
            } catch (e: com.google.firebase.auth.FirebaseAuthInvalidCredentialsException) {
                val msg = "Incorrect password. Please try again."
                reauthError = msg
                onWrongPassword(msg)
            } catch (e: Exception) {
                val msg = e.message ?: "Failed to delete account. Please try again."
                onError(msg)
            } finally {
                isDeletingAccount = false
            }
        }
    }

    fun deleteAccount(onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            isDeletingAccount = true
            try {
                val deleted = authRepo.deleteMyAccount()
                if (deleted) {
                    onSuccess()
                } else {
                    onError("Failed to delete account. Please try again.")
                }
            } catch (e: Exception) {
                onError(e.message ?: "Failed to delete account. Please try again.")
            } finally {
                isDeletingAccount = false
            }
        }
    }

    fun updateName(newName: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            val success = authRepo.updateDisplayName(newName)
            if (success) onSuccess() else onError("Failed to update name")
        }
    }

    fun hasMinLength(pass: String) = pass.length >= 8
    fun hasUppercase(pass: String) = pass.any { it.isUpperCase() }
    fun hasLowercase(pass: String) = pass.any { it.isLowerCase() }
    fun hasDigit(pass: String) = pass.any { it.isDigit() }
    fun hasSpecial(pass: String) = pass.any { !it.isLetterOrDigit() }

    fun getPasswordScore(pass: String): Int {
        var score = 0
        if (hasMinLength(pass)) score++
        if (hasUppercase(pass)) score++
        if (hasLowercase(pass)) score++
        if (hasDigit(pass)) score++
        if (hasSpecial(pass)) score++
        return score
    }

    fun validatePasswordStrength(pass: String): String? {
        if (!hasMinLength(pass)) return "Password must be at least 8 characters long"
        if (!hasUppercase(pass)) return "Password must contain at least one uppercase letter (A-Z)"
        if (!hasLowercase(pass)) return "Password must contain at least one lowercase letter (a-z)"
        if (!hasDigit(pass)) return "Password must contain at least one number (0-9)"
        if (!hasSpecial(pass)) return "Password must contain at least one special character (@#\$%^&*!)"
        return null
    }

    fun updatePassword(currentPass: String, newPass: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            when (val result = authRepo.updatePassword(currentPass, newPass)) {
                is com.example.eaexecutiveassistant.core.data.repository.AuthResult.Success -> onSuccess()
                is com.example.eaexecutiveassistant.core.data.repository.AuthResult.Error -> onError(result.message)
                else -> onError("Failed to update password.")
            }
        }
    }
}

data class MoreMenuItem(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val color: Color,
    val route: Any,
    val requiredRoles: List<UserRole> = UserRole.entries.toList()
)

@Composable
fun MoreScreen(
    role: UserRole, 
    onNavigate: (Any) -> Unit, 
    onLogout: () -> Unit, 
    paddingValues: PaddingValues = PaddingValues(0.dp),
    vm: MoreViewModel = hiltViewModel()
) {
    val isDarkMode by vm.isDarkMode.collectAsState(initial = false)
    val userEmail by vm.userEmail.collectAsState(initial = "")
    val isProUser by vm.isProUser.collectAsState(initial = false)

    // Step 1: password re-auth dialog for Email/Password users
    var showReauthDialog by remember { mutableStateOf(false) }
    // Direct confirmation dialog for Google users
    var showGoogleDeleteDialog by remember { mutableStateOf(false) }
    // Step 2: final confirmation dialog (shown after password verified)
    var showDeleteConfirm by remember { mutableStateOf(false) }
    // Password entered in step 1
    var deletePassword by remember { mutableStateOf("") }
    var deletePasswordVisible by remember { mutableStateOf(false) }
    var deletePasswordError by remember { mutableStateOf<String?>(null) }

    var showChangeNameDialog by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }

    var showChangePasswordDialog by remember { mutableStateOf(false) }
    var showGooglePasswordDialog by remember { mutableStateOf(false) }
    var currentPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmNewPassword by remember { mutableStateOf("") }

    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    if (showChangeNameDialog) {
        AlertDialog(
            onDismissRequest = { showChangeNameDialog = false },
            title = { Text("Change Display Name") },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("New Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    if (newName.isNotBlank()) {
                        vm.updateName(newName, { showChangeNameDialog = false; scope.launch { snackbarHostState.showSnackbar("Name updated") } }, { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } })
                    }
                }) { Text("Update") }
            },
            dismissButton = { TextButton(onClick = { showChangeNameDialog = false }) { Text("Cancel") } }
        )
    }

    if (showChangePasswordDialog) {
        var passwordVisible by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = {
                showChangePasswordDialog = false
                currentPassword = ""
                newPassword = ""
                confirmNewPassword = ""
            },
            title = { Text("Change Password", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = currentPassword,
                        onValueChange = { currentPassword = it },
                        label = { Text("Current Password *") },
                        trailingIcon = {
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Icon(if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility, null)
                            }
                        },
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    )

                    OutlinedTextField(
                        value = newPassword,
                        onValueChange = { newPassword = it },
                        label = { Text("New Password *") },
                        trailingIcon = {
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Icon(if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility, null)
                            }
                        },
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    )

                    // Password Strength & Requirement Badges
                    AnimatedVisibility(visible = newPassword.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val score = vm.getPasswordScore(newPassword)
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

                            @OptIn(ExperimentalLayoutApi::class)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(top = 2.dp)
                            ) {
                                PasswordPill("8+ Chars", vm.hasMinLength(newPassword))
                                PasswordPill("Uppercase (A-Z)", vm.hasUppercase(newPassword))
                                PasswordPill("Lowercase (a-z)", vm.hasLowercase(newPassword))
                                PasswordPill("Number (0-9)", vm.hasDigit(newPassword))
                                PasswordPill("Symbol (@#$%)", vm.hasSpecial(newPassword))
                            }
                        }
                    }

                    OutlinedTextField(
                        value = confirmNewPassword,
                        onValueChange = { confirmNewPassword = it },
                        label = { Text("Confirm New Password *") },
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (currentPassword.isBlank()) {
                            val msg = "Please enter your Current Password"
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            scope.launch { snackbarHostState.showSnackbar(msg) }
                            return@Button
                        }
                        val passError = vm.validatePasswordStrength(newPassword)
                        if (passError != null) {
                            Toast.makeText(context, passError, Toast.LENGTH_SHORT).show()
                            scope.launch { snackbarHostState.showSnackbar(passError) }
                            return@Button
                        }
                        if (newPassword != confirmNewPassword) {
                            val msg = "New Passwords do not match"
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            scope.launch { snackbarHostState.showSnackbar(msg) }
                            return@Button
                        }
                        vm.updatePassword(currentPassword, newPassword, {
                            showChangePasswordDialog = false
                            currentPassword = ""
                            newPassword = ""
                            confirmNewPassword = ""
                            val msg = "Password updated successfully!"
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            scope.launch { snackbarHostState.showSnackbar(msg) }
                        }, { msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            scope.launch { snackbarHostState.showSnackbar(msg) }
                        })
                    },
                    shape = RoundedCornerShape(12.dp)
                ) { Text("Update Password") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showChangePasswordDialog = false
                    currentPassword = ""
                    newPassword = ""
                    confirmNewPassword = ""
                }) { Text("Cancel") }
            },
            shape = RoundedCornerShape(24.dp)
        )
    }

    if (showGooglePasswordDialog) {
        AlertDialog(
            onDismissRequest = { showGooglePasswordDialog = false },
            icon = {
                Icon(
                    Icons.Default.VpnKey,
                    contentDescription = null,
                    tint = EAPrimary,
                    modifier = Modifier.size(32.dp)
                )
            },
            title = {
                Text(
                    "Google Account Password",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Your account uses Google Sign-In. Password changes cannot be performed inside the application.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "To change or reset your password, please manage your credentials directly through your Google Account security settings.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showGooglePasswordDialog = false
                        try {
                            val intent = android.content.Intent(
                                android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse("https://myaccount.google.com/security")
                            )
                            context.startActivity(intent)
                        } catch (_: Exception) {}
                    },
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Manage Google Account")
                }
            },
            dismissButton = {
                TextButton(onClick = { showGooglePasswordDialog = false }) {
                    Text("Close")
                }
            },
            shape = RoundedCornerShape(24.dp)
        )
    }

    // Module 5: Communication & CRM (Contacts)
    // Module 6: Document and Information Control
    // Module 7: Task & Project Coordination — Secure Vault
    // Module 1: User Mgt & Security — User Management (admin only)
    // Module 3: Database — central data repository (admin only)
    val menuItems = remember {
        listOf(
            MoreMenuItem(
                "Contacts & CRM",
                "Manage clients, stakeholders, and interaction logs",
                Icons.Default.People,
                EASecondary,
                com.example.eaexecutiveassistant.ContactsRoute
            ),
            MoreMenuItem(
                "Documents",
                "Upload and control access to files and media",
                Icons.Default.FolderOpen,
                Color(0xFF7B1FA2),
                com.example.eaexecutiveassistant.DocumentsRoute
            ),

            MoreMenuItem(
                "Report Module",
                "Generate daily accomplishment & audit reports",
                Icons.Default.Assessment,
                Color(0xFF1565C0),
                com.example.eaexecutiveassistant.ReportModuleRoute,
                listOf(UserRole.ADMIN)
            ),
            MoreMenuItem(
                "User Management",
                "Create and manage user accounts and roles",
                Icons.Default.ManageAccounts,
                EASecondary,
                com.example.eaexecutiveassistant.UserManagementRoute
            ),
            MoreMenuItem(
                "File Maintenance",
                "Central data repository & CRUD operations",
                Icons.Default.Storage,
                EATertiary,
                com.example.eaexecutiveassistant.DatabaseModuleRoute,
                listOf(UserRole.ADMIN)
            )
        )
    }

    // ── Step 1: Password Re-Authentication Dialog ────────────────────────────
    if (showReauthDialog) {
        AlertDialog(
            onDismissRequest = {
                if (!vm.isDeletingAccount) {
                    showReauthDialog = false
                    deletePassword = ""
                    deletePasswordError = null
                    deletePasswordVisible = false
                }
            },
            icon = {
                Icon(
                    Icons.Default.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = {
                Text(
                    "Confirm Your Identity",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "For your security, please enter your password to continue with account deletion.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = deletePassword,
                        onValueChange = {
                            deletePassword = it
                            deletePasswordError = null
                        },
                        label = { Text("Password") },
                        isError = deletePasswordError != null,
                        supportingText = deletePasswordError?.let { err ->
                            { Text(err, color = MaterialTheme.colorScheme.error) }
                        },
                        trailingIcon = {
                            IconButton(onClick = { deletePasswordVisible = !deletePasswordVisible }) {
                                Icon(
                                    if (deletePasswordVisible) Icons.Default.VisibilityOff
                                    else Icons.Default.Visibility,
                                    contentDescription = if (deletePasswordVisible) "Hide password" else "Show password"
                                )
                            }
                        },
                        visualTransformation = if (deletePasswordVisible) VisualTransformation.None
                                               else PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (deletePassword.isBlank()) {
                            deletePasswordError = "Password cannot be empty."
                            return@Button
                        }
                        vm.deleteAccountWithReauth(
                            password = deletePassword,
                            onSuccess = {
                                showReauthDialog = false
                                deletePassword = ""
                                deletePasswordError = null
                                onLogout()
                            },
                            onWrongPassword = { msg ->
                                deletePasswordError = msg
                            },
                            onError = { msg ->
                                showReauthDialog = false
                                deletePassword = ""
                                deletePasswordError = null
                                scope.launch { snackbarHostState.showSnackbar(msg) }
                            }
                        )
                    },
                    enabled = !vm.isDeletingAccount,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (vm.isDeletingAccount) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = Color.White,
                                strokeWidth = 2.dp
                            )
                            Text("Deleting...")
                        }
                    } else {
                        Text("Verify & Delete")
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showReauthDialog = false
                        deletePassword = ""
                        deletePasswordError = null
                        deletePasswordVisible = false
                    },
                    enabled = !vm.isDeletingAccount
                ) { Text("Cancel") }
            },
            shape = RoundedCornerShape(28.dp),
            containerColor = MaterialTheme.colorScheme.surface
        )
    }

    if (showGoogleDeleteDialog) {
        val userEmail by vm.userEmail.collectAsState(initial = "")
        AlertDialog(
            onDismissRequest = {
                if (!vm.isDeletingAccount) {
                    showGoogleDeleteDialog = false
                }
            },
            icon = {
                Icon(
                    Icons.Default.DeleteForever,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(36.dp)
                )
            },
            title = {
                Text(
                    "Delete Account",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "Are you sure you want to permanently delete your account (${(userEmail ?: "").ifBlank { "Google Account" }})?",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "This will permanently erase your profile, messages, files, and settings. This action cannot be undone.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        vm.deleteAccount(
                            onSuccess = {
                                showGoogleDeleteDialog = false
                                onLogout()
                            },
                            onError = { msg ->
                                showGoogleDeleteDialog = false
                                scope.launch { snackbarHostState.showSnackbar(msg) }
                            }
                        )
                    },
                    enabled = !vm.isDeletingAccount,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (vm.isDeletingAccount) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = Color.White,
                                strokeWidth = 2.dp
                            )
                            Text("Deleting...")
                        }
                    } else {
                        Text("Permanently Delete Account", fontWeight = FontWeight.Bold)
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showGoogleDeleteDialog = false },
                    enabled = !vm.isDeletingAccount
                ) { Text("Cancel") }
            },
            shape = RoundedCornerShape(28.dp),
            containerColor = MaterialTheme.colorScheme.surface
        )
    }

    Scaffold(
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = paddingValues.calculateBottomPadding())
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding()),
            contentPadding = PaddingValues(
                start = 16.dp, 
                end = 16.dp, 
                top = 16.dp, 
                bottom = paddingValues.calculateBottomPadding() + 16.dp
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Text(
                    "More",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 16.dp, bottom = 16.dp)
                )
            }

            // Subscription & Plans Card
            item {
                Card(
                    onClick = { onNavigate(com.example.eaexecutiveassistant.SubscriptionPlansRoute) },
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isProUser) EAPrimary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surface
                    ),
                    border = BorderStroke(1.dp, if (isProUser) EAPrimary.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant),
                    elevation = CardDefaults.cardElevation(2.dp),
                    modifier = Modifier.padding(bottom = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .background(
                                    if (isProUser) EAPrimary else EAPrimary.copy(alpha = 0.15f),
                                    RoundedCornerShape(14.dp)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.CardMembership,
                                contentDescription = null,
                                tint = if (isProUser) Color.White else EAPrimary,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "Subscription & Plans",
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Text(
                                if (isProUser) "Pro Plan active • High-capacity cloud & 2 GB SQLite sync" else "Free Tier • Tap to view Pro plans",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isProUser) EAPrimary else MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Text(
                                if (isProUser) "PRO" else "FREE",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (isProUser) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            // Theme Toggle Card
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(2.dp),
                    modifier = Modifier.padding(bottom = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f), RoundedCornerShape(14.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (isDarkMode) Icons.Default.DarkMode else Icons.Default.LightMode,
                                null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Dark Mode", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (isDarkMode) "Dark theme enabled" else "Switch to dark theme",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = isDarkMode,
                            onCheckedChange = { vm.toggleDarkMode(it) }
                        )
                    }
                }
            }

            items(menuItems.filter { role in it.requiredRoles }) { item ->
                MoreMenuCard(item) { onNavigate(item.route) }
            }

            // Background Notification & Battery Settings
            item {
                val context = androidx.compose.ui.platform.LocalContext.current
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(2.dp),
                    modifier = Modifier.padding(vertical = 8.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .background(EASuccess.copy(alpha = 0.15f), RoundedCornerShape(14.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.NotificationsActive, null, tint = EASuccess, modifier = Modifier.size(24.dp))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text("App Notifications & Background Sync", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                                Text("Allow background activity for closed-app notifications", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = {
                                    val intent = android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                        putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    }
                                    context.startActivity(intent)
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("System Alerts", style = MaterialTheme.typography.labelMedium)
                            }
                            OutlinedButton(
                                onClick = {
                                    val intent = android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                    context.startActivity(intent)
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("Battery Saver", style = MaterialTheme.typography.labelMedium)
                            }
                        }

                        OutlinedButton(
                            onClick = {
                                com.example.eaexecutiveassistant.core.notifications.DeviceBackgroundManager.openAutoStartSettings(context)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, EAWarning)
                        ) {
                            val deviceBrand = com.example.eaexecutiveassistant.core.notifications.DeviceBackgroundManager.getDeviceBrandName()
                            Icon(Icons.Default.PowerSettingsNew, null, modifier = Modifier.size(16.dp), tint = EAWarning)
                            Spacer(Modifier.width(8.dp))
                            Text("$deviceBrand Auto-Start Settings", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = EAWarning)
                        }
                    }
                }
            }

            // Profile Customization
            item {
                Spacer(Modifier.height(16.dp))
                Text(
                    "Profile Security",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)
                )
            }

            item {
                MoreActionCard("Change Display Name", "Update your terminal ID", Icons.Default.Badge, EAPrimary) {
                    showChangeNameDialog = true
                }
            }

            item {
                MoreActionCard("Change Password", "Update your secure credentials", Icons.Default.VpnKey, EASecondary) {
                    if (vm.isGoogleUser) {
                        showGooglePasswordDialog = true
                    } else {
                        showChangePasswordDialog = true
                    }
                }
            }

            // Account Management Section
            item {
                Spacer(Modifier.height(16.dp))
                Text(
                    "Account Management",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)
                )
            }

            item {
                Card(
                    onClick = {
                        if (vm.isGoogleUser) {
                            showGoogleDeleteDialog = true
                        } else {
                            showReauthDialog = true
                        }
                    },
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.2f)),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.3f))
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .background(MaterialTheme.colorScheme.error.copy(alpha = 0.1f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.PersonRemove, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(24.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Delete My Account", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                            Text("Permanently remove your profile and access", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error.copy(alpha = 0.8f))
                        }
                        Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.error.copy(alpha = 0.5f))
                    }
                }
            }

            // Logged-In User Email Banner
            item {
                Spacer(Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Logged in as: ${userEmail ?: "User"}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
fun MoreMenuCard(item: MoreMenuItem, onClick: () -> Unit) {
    MoreActionCard(item.title, item.subtitle, item.icon, item.color, onClick)
}

@Composable
fun MoreActionCard(title: String, subtitle: String, icon: ImageVector, color: Color, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(2.dp)
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .background(color.copy(alpha = 0.15f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, tint = color, modifier = Modifier.size(24.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PasswordPill(label: String, fulfilled: Boolean) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (fulfilled) EASuccess.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        border = BorderStroke(0.5.dp, if (fulfilled) EASuccess else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Icon(
                if (fulfilled) Icons.Default.Check else Icons.Default.Close,
                contentDescription = null,
                tint = if (fulfilled) EASuccess else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.size(10.dp)
            )
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = if (fulfilled) EASuccess else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (fulfilled) FontWeight.Bold else FontWeight.Normal
            )
        }
    }
}

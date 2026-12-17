package com.example.eaexecutiveassistant.features.auth

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import com.example.eaexecutiveassistant.core.data.repository.AuthRepository
import com.example.eaexecutiveassistant.core.data.repository.AuthResult
import com.example.eaexecutiveassistant.core.domain.model.UserRole
import com.example.eaexecutiveassistant.theme.*
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

// ─────────────────────────────────────────────
// REGISTRATION VIEWMODEL
// ─────────────────────────────────────────────
@HiltViewModel
class RegistrationViewModel @Inject constructor(private val authRepo: AuthRepository) : ViewModel() {
    var email by mutableStateOf("")
    var confirmEmail by mutableStateOf("")
    var password by mutableStateOf("")
    var confirmPassword by mutableStateOf("")
    var displayName by mutableStateOf("")
    var selectedRole by mutableStateOf(UserRole.USER)
    var isLoading by mutableStateOf(false)
    var errorMessage by mutableStateOf<String?>(null)
    var showSuccessDialog by mutableStateOf(false)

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

    fun register(onSuccess: () -> Unit) {
        val trimmedEmail = email.trim()
        val trimmedConfirmEmail = confirmEmail.trim()
        val trimmedDisplayName = displayName.trim()

        if (trimmedEmail.isBlank() || trimmedConfirmEmail.isBlank() || 
            password.isBlank() || confirmPassword.isBlank() || trimmedDisplayName.isBlank()) {
            errorMessage = "All fields are required"
            return
        }

        if (trimmedEmail != trimmedConfirmEmail) {
            errorMessage = "Email addresses do not match"
            return
        }

        val passwordError = validatePasswordStrength()
        if (passwordError != null) {
            errorMessage = passwordError
            return
        }

        if (password != confirmPassword) {
            errorMessage = "Passwords do not match"
            return
        }

        viewModelScope.launch {
            isLoading = true
            errorMessage = null
            when (val result = authRepo.createUser(trimmedEmail, password, trimmedDisplayName, selectedRole)) {
                is AuthResult.Success -> {
                    authRepo.signOut() // Sign out so they can log in manually
                    showSuccessDialog = true
                }
                is AuthResult.Error -> errorMessage = result.message
                else -> {}
            }
            isLoading = false
        }
    }

    fun clearForm() {
        email = ""
        confirmEmail = ""
        password = ""
        confirmPassword = ""
        displayName = ""
        errorMessage = null
        showSuccessDialog = false
    }

    fun registerWithGoogle(idToken: String?, email: String, displayName: String, onSuccess: () -> Unit) {
        viewModelScope.launch {
            isLoading = true
            errorMessage = null
            when (val result = authRepo.signInWithGoogleAccount(idToken, email, displayName, selectedRole, isSignUp = true)) {
                is AuthResult.Success -> onSuccess()
                is AuthResult.Error -> errorMessage = result.message
                else -> {}
            }
            isLoading = false
        }
    }
}

// ─────────────────────────────────────────────
// REGISTRATION SCREEN
// ─────────────────────────────────────────────
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RegistrationScreen(onRegisterSuccess: () -> Unit, onBack: () -> Unit, viewModel: RegistrationViewModel = hiltViewModel()) {
    LaunchedEffect(Unit) {
        viewModel.clearForm()
    }

    val focusManager = LocalFocusManager.current
    val context = LocalContext.current
    var passwordVisible by remember { mutableStateOf(false) }

    val gso = remember {
        val builder = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestProfile()
            .requestScopes(com.google.android.gms.common.api.Scope(com.google.api.services.drive.DriveScopes.DRIVE_FILE))

        val webClientIdRes = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
        if (webClientIdRes != 0) {
            builder.requestIdToken(context.getString(webClientIdRes))
        }
        builder.build()
    }
    val googleSignInClient = remember(gso) { GoogleSignIn.getClient(context, gso) }
    var pendingGoogleAccount by remember { mutableStateOf<Triple<String?, String, String>?>(null) }

    val googleSignInLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        try {
            val account = task.getResult(com.google.android.gms.common.api.ApiException::class.java)
            if (account != null) {
                val email = account.email ?: ""
                val name = account.displayName ?: ""
                val idToken = account.idToken
                pendingGoogleAccount = Triple(idToken, email, name)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            viewModel.errorMessage = "Google Sign-Up failed: ${e.localizedMessage ?: "Unknown error"}"
        }
    }

    if (pendingGoogleAccount != null) {
        val (idToken, email, name) = pendingGoogleAccount!!
        var roleToAssign by remember { mutableStateOf(viewModel.selectedRole) }

        AlertDialog(
            onDismissRequest = { pendingGoogleAccount = null },
            icon = { Icon(Icons.Default.ManageAccounts, null, tint = EAPrimary, modifier = Modifier.size(36.dp)) },
            title = { Text("Select Role for Google Account", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Registering $email with Google.", style = MaterialTheme.typography.bodyMedium)
                    Text("Select your account role:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = EAPrimary)

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        RoleOption(
                            label = "Admin (Executive Assistant)",
                            selected = roleToAssign == UserRole.ADMIN,
                            modifier = Modifier.weight(1f),
                            onClick = { roleToAssign = UserRole.ADMIN }
                        )
                        RoleOption(
                            label = "User",
                            selected = roleToAssign == UserRole.USER,
                            modifier = Modifier.weight(1f),
                            onClick = { roleToAssign = UserRole.USER }
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val currentPending = pendingGoogleAccount
                        pendingGoogleAccount = null
                        if (currentPending != null) {
                            viewModel.selectedRole = roleToAssign
                            viewModel.registerWithGoogle(currentPending.first, currentPending.second, currentPending.third, onRegisterSuccess)
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = EAPrimary)
                ) {
                    Text("Register & Continue", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingGoogleAccount = null }) {
                    Text("Cancel")
                }
            },
            shape = RoundedCornerShape(24.dp)
        )
    }

    if (viewModel.showSuccessDialog) {
        AlertDialog(
            onDismissRequest = { 
                viewModel.showSuccessDialog = false
                onRegisterSuccess() 
            },
            icon = { Icon(Icons.Default.MarkEmailRead, null, tint = EAPrimary, modifier = Modifier.size(36.dp)) },
            title = { Text("Verification Email Sent", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Your account has been created successfully!")
                    Text("A verification link has been sent to ${viewModel.email}. Please check your inbox and click the link to verify your email before logging in.", style = MaterialTheme.typography.bodyMedium)
                }
            },
            confirmButton = {
                Button(
                    onClick = { 
                        viewModel.clearForm()
                        onRegisterSuccess() 
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = EAPrimary)
                ) {
                    Text("Continue to Sign In")
                }
            },
            shape = RoundedCornerShape(24.dp)
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // HD Background
        AsyncImage(
            model = "https://images.unsplash.com/photo-1542744094-24638eff58bb?q=80&w=2070&auto=format&fit=crop",
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )

        // Glassy Green Overlay
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            GradientStart.copy(alpha = 0.9f),
                            GradientEnd.copy(alpha = 0.98f)
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(40.dp))
            // High-End Logo
            Surface(
                modifier = Modifier.size(80.dp),
                shape = CircleShape,
                color = Color.White.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f))
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Default.PersonAdd, 
                        contentDescription = null, 
                        tint = Color.White, 
                        modifier = Modifier.size(40.dp)
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
            Text(
                "Create Account", 
                style = MaterialTheme.typography.headlineMedium, 
                color = Color.White,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                "Join the Executive Assistant Platform", 
                style = MaterialTheme.typography.bodyMedium, 
                color = Color.White.copy(alpha = 0.75f),
                letterSpacing = 1.sp
            )
            Spacer(Modifier.height(32.dp))

            // Premium Registration Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f)),
                elevation = CardDefaults.cardElevation(12.dp)
            ) {
                Column(modifier = Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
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
                                "Account Activation Notice: An official verification email will be sent to your registered address upon submission. Please ensure you enter a valid, active email address to complete validation and activate your executive account.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    OutlinedTextField(
                        value = viewModel.displayName,
                        onValueChange = { viewModel.displayName = it },
                        label = { Text("Full Name") },
                        leadingIcon = { Icon(Icons.Default.Badge, null, tint = EAPrimary) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = EAPrimary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                        )
                    )

                    OutlinedTextField(
                        value = viewModel.email,
                        onValueChange = { viewModel.email = it },
                        label = { Text("Email Address") },
                        leadingIcon = { Icon(Icons.Default.Email, null, tint = EAPrimary) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = EAPrimary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                        )
                    )

                    OutlinedTextField(
                        value = viewModel.confirmEmail,
                        onValueChange = { viewModel.confirmEmail = it },
                        label = { Text("Confirm Email Address") },
                        leadingIcon = { Icon(Icons.Default.Email, null, tint = EAPrimary) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = EAPrimary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                        )
                    )

                    OutlinedTextField(
                        value = viewModel.password,
                        onValueChange = { viewModel.password = it },
                        label = { Text("Password") },
                        leadingIcon = { Icon(Icons.Default.Lock, null, tint = EAPrimary) },
                        trailingIcon = {
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Icon(if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility, null, tint = EAPrimary)
                            }
                        },
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = EAPrimary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                        )
                    )

                    // Live Password Strength & Requirements Indicator
                    AnimatedVisibility(visible = viewModel.password.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val score = viewModel.passwordScore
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
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(top = 4.dp)
                            ) {
                                RequirementPill("8+ Chars", viewModel.hasMinLength)
                                RequirementPill("Uppercase (A-Z)", viewModel.hasUppercase)
                                RequirementPill("Lowercase (a-z)", viewModel.hasLowercase)
                                RequirementPill("Number (0-9)", viewModel.hasDigit)
                                RequirementPill("Symbol (@#$%)", viewModel.hasSpecial)
                            }
                        }
                    }

                    OutlinedTextField(
                        value = viewModel.confirmPassword,
                        onValueChange = { viewModel.confirmPassword = it },
                        label = { Text("Confirm Password") },
                        leadingIcon = { Icon(Icons.Default.Lock, null, tint = EAPrimary) },
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { viewModel.register(onRegisterSuccess) }),
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = EAPrimary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                        )
                    )



                    // Role Selection
                    Text("Register as:", style = MaterialTheme.typography.labelMedium, color = EAPrimary, fontWeight = FontWeight.Bold)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        RoleOption(
                            label = "Admin (Executive Assistant)",
                            selected = viewModel.selectedRole == UserRole.ADMIN,
                            modifier = Modifier.weight(1f),
                            onClick = { viewModel.selectedRole = UserRole.ADMIN }
                        )
                        RoleOption(
                            label = "User",
                            selected = viewModel.selectedRole == UserRole.USER,
                            modifier = Modifier.weight(1f),
                            onClick = { viewModel.selectedRole = UserRole.USER }
                        )
                    }

                    AnimatedVisibility(visible = viewModel.errorMessage != null) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Error, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
                                Text(viewModel.errorMessage ?: "", color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }

                    Button(
                        onClick = { viewModel.register(onRegisterSuccess) },
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                        shape = RoundedCornerShape(16.dp),
                        enabled = !viewModel.isLoading,
                        colors = ButtonDefaults.buttonColors(containerColor = EAPrimary)
                    ) {
                        if (viewModel.isLoading) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp), color = Color.White, strokeWidth = 3.dp)
                        } else {
                            Text("REGISTER", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        }
                    }

                    // OR Divider
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        HorizontalDivider(modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Text("OR", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Bold)
                        HorizontalDivider(modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }

                    // Google Sign-Up Button
                    Surface(
                        onClick = {
                            googleSignInClient.signOut().addOnCompleteListener {
                                googleSignInLauncher.launch(googleSignInClient.signInIntent)
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = Color.White,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                        shadowElevation = 2.dp
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .background(Color(0xFF4285F4), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("G", color = Color.White, fontWeight = FontWeight.Black, fontSize = 14.sp)
                            }
                            Spacer(Modifier.width(12.dp))
                            Text(
                                "Sign up with Google",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF1F1F1F)
                            )
                        }
                    }

                    TextButton(
                        onClick = onBack,
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    ) {
                        Text("Already have an account? Sign In", style = MaterialTheme.typography.bodyMedium, color = EAPrimary, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun RoleOption(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
        ),
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null
    ) {
        Box(modifier = Modifier.padding(12.dp), contentAlignment = Alignment.Center) {
            Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

@Composable
private fun RequirementPill(label: String, fulfilled: Boolean) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (fulfilled) EASuccess.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        border = BorderStroke(0.5.dp, if (fulfilled) EASuccess else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                if (fulfilled) Icons.Default.Check else Icons.Default.Close,
                contentDescription = null,
                tint = if (fulfilled) EASuccess else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.size(12.dp)
            )
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = if (fulfilled) EASuccess else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (fulfilled) FontWeight.Bold else FontWeight.Normal
            )
        }
    }
}

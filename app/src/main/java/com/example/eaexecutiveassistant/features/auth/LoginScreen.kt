package com.example.eaexecutiveassistant.features.auth

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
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
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import com.example.eaexecutiveassistant.core.data.repository.AuthRepository
import com.example.eaexecutiveassistant.core.data.repository.AuthResult
import com.example.eaexecutiveassistant.theme.*
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

// ─────────────────────────────────────────────
// CUSTOM EXECUTIVE ASSISTANT LOGO
// ─────────────────────────────────────────────
@Composable
fun EALogo(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        Color(0xFF1B5E20), // Deep Executive Emerald
                        Color(0xFF0D3B11),
                        Color(0xFF051D08)
                    )
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "EA",
            style = MaterialTheme.typography.displayMedium,
            fontWeight = FontWeight.Black,
            color = Color.White,
            letterSpacing = 3.sp
        )
    }
}

// ─────────────────────────────────────────────
// SPLASH SCREEN
// ─────────────────────────────────────────────
@Composable
fun SplashScreen(
    onNavigateToLogin: () -> Unit,
    onNavigateToMain: () -> Unit,
    isLoggedIn: Boolean,
    viewModel: LoginViewModel = hiltViewModel()
) {
    val scale by animateFloatAsState(
        targetValue = 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "splash_scale"
    )
    val alpha by animateFloatAsState(targetValue = 1f, animationSpec = tween(1000), label = "splash_alpha")

    LaunchedEffect(isLoggedIn) {
        if (isLoggedIn) {
            // Check session but don't block navigation on slow networks
            viewModel.verifySession { isValid ->
                if (!isValid) onNavigateToLogin()
            }
            // Navigate to main immediately if we have a local session
            kotlinx.coroutines.delay(1500)
            onNavigateToMain()
        } else {
            kotlinx.coroutines.delay(2000)
            onNavigateToLogin()
        }
    }

    Box(
        modifier = Modifier.fillMaxSize()
    ) {
        // High-Quality Office Background
        AsyncImage(
            model = "https://images.unsplash.com/photo-1497366216548-37526070297c?q=80&w=2069&auto=format&fit=crop",
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )
        
        // Deep Greenish Gradient Overlay
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.5f),
                            GradientStart.copy(alpha = 0.8f),
                            GradientEnd.copy(alpha = 0.95f)
                        )
                    )
                )
        )

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Surface(
                modifier = Modifier
                    .size(140.dp)
                    .scale(scale),
                shape = CircleShape,
                color = Color.White.copy(alpha = 0.15f),
                border = BorderStroke(2.5.dp, Brush.linearGradient(listOf(Color(0xFFFFD700), Color(0xFF81C784))))
            ) {
                EALogo(modifier = Modifier.fillMaxSize())
            }
            
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "EXECUTIVE ASSISTANT", 
                    style = MaterialTheme.typography.titleLarge, 
                    color = Color.White, 
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 2.sp
                )
            }
            
            Spacer(Modifier.height(16.dp))
            CircularProgressIndicator(
                color = EASecondary, 
                modifier = Modifier.size(32.dp), 
                strokeWidth = 3.dp
            )
        }
    }
}

// ─────────────────────────────────────────────
// LOGIN VIEWMODEL
// ─────────────────────────────────────────────
@HiltViewModel
class LoginViewModel @Inject constructor(private val authRepo: AuthRepository) : ViewModel() {
    var email by mutableStateOf("")
    var password by mutableStateOf("")
    var isLoading by mutableStateOf(false)
    var errorMessage by mutableStateOf<String?>(null)
    var resendSuccessMessage by mutableStateOf<String?>(null)
    var resetEmail by mutableStateOf("")
    var showResetDialog by mutableStateOf(false)
    var resetSuccess by mutableStateOf(false)

    var isVerifyingSession by mutableStateOf(false)

    fun verifySession(onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            isVerifyingSession = true
            val isValid = authRepo.verifySession()
            isVerifyingSession = false
            onResult(isValid)
        }
    }

    fun signIn(onSuccess: () -> Unit) {
        val trimmedEmail = email.trim()
        val trimmedPassword = password // Passwords should not be trimmed normally
        if (trimmedEmail.isBlank() || trimmedPassword.isBlank()) {
            errorMessage = "Please enter email and password"
            return
        }
        viewModelScope.launch {
            isLoading = true
            errorMessage = null
            resendSuccessMessage = null
            when (val result = authRepo.signIn(trimmedEmail, trimmedPassword)) {
                is AuthResult.Success -> {
                    clearForm()
                    onSuccess()
                }
                is AuthResult.Error -> errorMessage = result.message
                else -> {}
            }
            isLoading = false
        }
    }

    fun clearForm() {
        email = ""
        password = ""
        errorMessage = null
        resendSuccessMessage = null
        resetEmail = ""
        showResetDialog = false
    }

    fun signInWithGoogle(idToken: String?, email: String, displayName: String, onSuccess: () -> Unit) {
        viewModelScope.launch {
            isLoading = true
            errorMessage = null
            resendSuccessMessage = null
            when (val result = authRepo.signInWithGoogleAccount(idToken, email, displayName, isSignUp = false)) {
                is AuthResult.Success -> {
                    clearForm()
                    onSuccess()
                }
                is AuthResult.Error -> errorMessage = result.message
                else -> {}
            }
            isLoading = false
        }
    }

    fun resendVerificationEmail() {
        val trimmedEmail = email.trim()
        val trimmedPassword = password
        if (trimmedEmail.isBlank() || trimmedPassword.isBlank()) {
            errorMessage = "Please enter your email and password above to resend the verification link."
            return
        }
        viewModelScope.launch {
            isLoading = true
            errorMessage = null
            resendSuccessMessage = null
            when (val result = authRepo.resendVerificationEmail(trimmedEmail, trimmedPassword)) {
                is AuthResult.Success -> {
                    resendSuccessMessage = "Verification email resent to $trimmedEmail. Please check your inbox."
                }
                is AuthResult.Error -> {
                    errorMessage = result.message
                }
                else -> {}
            }
            isLoading = false
        }
    }

    fun sendPasswordReset() {
        val trimmedResetEmail = resetEmail.trim()
        if (trimmedResetEmail.isBlank()) return
        viewModelScope.launch {
            isLoading = true
            resetSuccess = authRepo.resetPassword(trimmedResetEmail)
            isLoading = false
            if (resetSuccess) showResetDialog = false
        }
    }
}

// ─────────────────────────────────────────────
// LOGIN SCREEN
// ─────────────────────────────────────────────
@Composable
fun LoginScreen(
    onLoginSuccess: () -> Unit,
    onNavigateToRegister: () -> Unit,
    viewModel: LoginViewModel = hiltViewModel()
) {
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
                viewModel.signInWithGoogle(idToken, email, name, onLoginSuccess)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            viewModel.errorMessage = "Google Sign-In failed: ${e.localizedMessage ?: "Unknown error"}"
        }
    }

    if (viewModel.showResetDialog) {
        AlertDialog(
            onDismissRequest = { viewModel.showResetDialog = false },
            title = { Text("Reset Password") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Enter your email to receive a reset link.")
                    OutlinedTextField(
                        value = viewModel.resetEmail,
                        onValueChange = { viewModel.resetEmail = it },
                        label = { Text("Email") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email)
                    )
                }
            },
            confirmButton = {
                Button(onClick = { viewModel.sendPasswordReset() }) { Text("Send Reset Link") }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.showResetDialog = false }) { Text("Cancel") }
            }
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // HD Background
        AsyncImage(
            model = "https://images.unsplash.com/photo-1497215728101-856f4ea42174?q=80&w=2070&auto=format&fit=crop",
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
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            Spacer(Modifier.height(80.dp))
            // Custom Executive Assistant Logo
            Surface(
                modifier = Modifier.size(110.dp),
                shape = CircleShape,
                color = Color.White.copy(alpha = 0.12f),
                border = BorderStroke(2.5.dp, Brush.linearGradient(listOf(Color(0xFFFFD700), Color(0xFF81C784))))
            ) {
                EALogo(modifier = Modifier.fillMaxSize())
            }
            Spacer(Modifier.height(24.dp))
            Text(
                "Executive Assistant Application",
                style = MaterialTheme.typography.titleMedium, 
                color = Color.White, 
                fontWeight = FontWeight.ExtraBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "Secure Access to Executive Terminal", 
                style = MaterialTheme.typography.bodySmall, 
                color = Color.White.copy(alpha = 0.75f),
                letterSpacing = 1.sp,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(48.dp))

            // Premium Login Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f)),
                elevation = CardDefaults.cardElevation(12.dp)
            ) {
                Column(modifier = Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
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
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { viewModel.signIn(onLoginSuccess) }),
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = EAPrimary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                        )
                    )

                    AnimatedVisibility(visible = viewModel.errorMessage != null) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Error, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
                                    Text(viewModel.errorMessage ?: "", color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                }
                                if (viewModel.errorMessage?.contains("not verified", ignoreCase = true) == true) {
                                    TextButton(
                                        onClick = { viewModel.resendVerificationEmail() },
                                        modifier = Modifier.align(Alignment.End)
                                    ) {
                                        Icon(Icons.Default.MarkEmailRead, null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Resend Verification Link", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }

                    AnimatedVisibility(visible = viewModel.resendSuccessMessage != null) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                Text(viewModel.resendSuccessMessage ?: "", color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }

                    Button(
                        onClick = { viewModel.signIn(onLoginSuccess) },
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                        shape = RoundedCornerShape(16.dp),
                        enabled = !viewModel.isLoading,
                        colors = ButtonDefaults.buttonColors(containerColor = EAPrimary)
                    ) {
                        if (viewModel.isLoading) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp), color = Color.White, strokeWidth = 3.dp)
                        } else {
                            Icon(Icons.Default.Login, null)
                            Spacer(Modifier.width(12.dp))
                            Text("SIGN IN", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        }
                    }

                    TextButton(
                        onClick = { viewModel.showResetDialog = true },
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    ) {
                        Text("Forgot Password?", style = MaterialTheme.typography.bodyMedium, color = EAPrimary, fontWeight = FontWeight.Bold)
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

                    // Google Sign-In Button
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
                                "Sign in with Google",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF1F1F1F)
                            )
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    OutlinedButton(
                        onClick = onNavigateToRegister,
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.5.dp, EAPrimary)
                    ) {
                        Text("CREATE NEW ACCOUNT", style = MaterialTheme.typography.titleMedium, color = EAPrimary, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Spacer(Modifier.height(40.dp))
            Text("EA PLATFORM • PROFESSIONAL EDITION", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.6f), fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        }
    }
}

package com.example.eaexecutiveassistant

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.widget.Toast
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.example.eaexecutiveassistant.core.data.repository.AuthRepository
import com.example.eaexecutiveassistant.core.domain.model.UserRole
import com.example.eaexecutiveassistant.core.notifications.GlobalNotificationManager
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import com.example.eaexecutiveassistant.features.auth.LoginScreen
import com.example.eaexecutiveassistant.features.auth.RegistrationScreen
import com.example.eaexecutiveassistant.features.auth.SplashScreen
import com.example.eaexecutiveassistant.features.calendar.AddEventScreen
import com.example.eaexecutiveassistant.features.calendar.CalendarScreen
import com.example.eaexecutiveassistant.features.calendar.EventDetailScreen
import com.example.eaexecutiveassistant.features.contacts.AddContactScreen
import com.example.eaexecutiveassistant.features.contacts.ContactDetailScreen
import com.example.eaexecutiveassistant.features.contacts.ContactsScreen
import com.example.eaexecutiveassistant.features.contacts.InteractionLogsScreen
import com.example.eaexecutiveassistant.features.dashboard.DashboardScreen
import com.example.eaexecutiveassistant.features.documents.AddDocumentScreen
import com.example.eaexecutiveassistant.features.documents.DocumentDetailScreen
import com.example.eaexecutiveassistant.features.documents.DocumentsScreen
import com.example.eaexecutiveassistant.features.maintenance.AuditLogScreen
import com.example.eaexecutiveassistant.features.maintenance.FileMaintScreen
import com.example.eaexecutiveassistant.features.messages.ChatScreen
import com.example.eaexecutiveassistant.features.messages.MessagesScreen
import com.example.eaexecutiveassistant.features.more.MoreScreen
import com.example.eaexecutiveassistant.features.tasks.AddTaskScreen
import com.example.eaexecutiveassistant.features.tasks.TaskDetailScreen
import com.example.eaexecutiveassistant.features.tasks.TasksScreen
import com.example.eaexecutiveassistant.features.users.CreateUserScreen
import com.example.eaexecutiveassistant.features.users.UserManagementScreen
import com.example.eaexecutiveassistant.features.minutetaker.MinuteTakerScreen
import com.example.eaexecutiveassistant.features.report.ReportModuleScreen
import com.example.eaexecutiveassistant.features.vault.SecureVaultScreen
import com.example.eaexecutiveassistant.features.subscription.SubscriptionPlansScreen
import com.example.eaexecutiveassistant.features.subscription.CheckoutScreen
import com.example.eaexecutiveassistant.features.subscription.PaymentConfirmationScreen
import com.example.eaexecutiveassistant.features.subscription.SubscriptionViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

// ─────────────────────────────────────────────
// SCREEN STATE SEALED CLASS
// ─────────────────────────────────────────────
sealed class Screen {
    object Splash : Screen()
    object Login : Screen()
    object Register : Screen()
    object Main : Screen()
    // Full-screen overlays — 7 approved modules
    data class AddEvent(val eventId: String? = null) : Screen()
    data class AddTask(val taskId: String? = null) : Screen()
    data class AddContact(val contactId: String? = null) : Screen()
    object AddDocument : Screen()
    object SecureVault : Screen()
    object DatabaseModule : Screen()          // Module 3: Database
    object AuditLog : Screen()
    object UserManagement : Screen()
    object Contacts : Screen()
    object Documents : Screen()
    data class TaskDetail(val taskId: String) : Screen()
    data class EventDetail(val eventId: String) : Screen()
    data class ContactDetail(val contactId: String) : Screen()
    data class InteractionLogs(val contactId: String) : Screen()
    data class DocumentDetail(val documentId: String) : Screen()
    data class CreateUser(val presetRole: String = "USER") : Screen()
    data class Chat(val channelId: String, val channelName: String) : Screen()
    object MinuteTaker : Screen()
    object ReportModule : Screen()
    object SubscriptionPlans : Screen()
    data class Checkout(val plan: String, val cycle: String, val price: String) : Screen()
    data class PaymentConfirmation(
        val referenceId: String,
        val plan: String,
        val cycle: String,
        val amount: String,
        val paymentMethod: String
    ) : Screen()
}

// ─────────────────────────────────────────────
// NAV VIEWMODEL
// ─────────────────────────────────────────────
@HiltViewModel
class NavViewModel @Inject constructor(
    private val authRepo: AuthRepository,
    private val firestore: FirebaseFirestore,
    private val firebaseAuth: FirebaseAuth,
    private val globalNotificationManager: GlobalNotificationManager,
    prefs: EAPreferences
) : ViewModel() {
    val userId = prefs.userId.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val userRole = prefs.userRole.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    var selectedTab by mutableIntStateOf(0)
    var taskFilter by mutableStateOf<String?>(null)

    private var sessionListener: ListenerRegistration? = null

    fun startSessionMonitor(onSessionRevoked: (String) -> Unit) {
        sessionListener?.remove()
        val uid = firebaseAuth.currentUser?.uid ?: return

        sessionListener = firestore.collection("users").document(uid)
            .addSnapshotListener { snapshot, error ->
                if (error != null) return@addSnapshotListener
                viewModelScope.launch {
                    val currentUid = firebaseAuth.currentUser?.uid ?: return@launch
                    if (currentUid != uid) return@launch

                    if (snapshot == null || !snapshot.exists()) {
                        try {
                            firebaseAuth.currentUser?.delete()?.await()
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                        logout()
                        onSessionRevoked("")
                    } else {
                        val isDeleted = snapshot.getBoolean("isDeleted") ?: false
                        val isActive = snapshot.getBoolean("isActive") ?: true

                        if (isDeleted) {
                            try {
                                firebaseAuth.currentUser?.delete()?.await()
                            } catch (e: Exception) {
                                e.printStackTrace()
                            }
                            logout()
                            onSessionRevoked("")
                        } else if (!isActive) {
                            logout()
                            onSessionRevoked("Your account has been locked by an administrator.")
                        }
                    }
                }
            }
    }

    suspend fun logout() {
        sessionListener?.remove()
        sessionListener = null
        globalNotificationManager.clearState()
        authRepo.signOut()
        selectedTab = 0
        taskFilter = null
    }

    override fun onCleared() {
        super.onCleared()
        sessionListener?.remove()
    }
}

// ─────────────────────────────────────────────
// MAIN NAVIGATION HOST
// ─────────────────────────────────────────────
@Composable
fun EANavigation() {
    val navViewModel: NavViewModel = hiltViewModel()
    val userId by navViewModel.userId.collectAsState()
    val userRoleStr by navViewModel.userRole.collectAsState()
    val userRole = userRoleStr?.let { runCatching { UserRole.valueOf(it) }.getOrNull() } ?: UserRole.USER

    // Simple back-stack
    val backStack = remember { mutableStateListOf<Screen>(Screen.Splash) }
    val current = backStack.lastOrNull() ?: Screen.Splash

    fun push(screen: Screen) { backStack.add(screen) }
    fun pop() { if (backStack.size > 1) backStack.removeLastOrNull() }
    fun replaceAll(screen: Screen) { backStack.clear(); backStack.add(screen) }

    val context = LocalContext.current
    val mainActivity = context as? MainActivity
    val pendingIntent = mainActivity?.pendingDeepLinkIntent

    LaunchedEffect(userId) {
        val uid = userId ?: return@LaunchedEffect
        navViewModel.startSessionMonitor { reason ->
            if (reason.isNotBlank()) {
                Toast.makeText(context, reason, Toast.LENGTH_LONG).show()
            }
            replaceAll(Screen.Login)
        }
    }

    LaunchedEffect(pendingIntent, userId) {
        val intent = pendingIntent ?: return@LaunchedEffect
        if (userId.isNullOrBlank()) return@LaunchedEffect // Wait until user is authenticated

        val targetScreen = intent.getStringExtra("target_screen")
        val targetId = intent.getStringExtra("target_id") ?: ""
        val targetName = intent.getStringExtra("target_name") ?: "Chat"

        if (!targetScreen.isNullOrBlank()) {
            when (targetScreen) {
                "chat", "messages" -> {
                    replaceAll(Screen.Main)
                    navViewModel.selectedTab = 3
                    if (targetId.isNotBlank()) {
                        push(Screen.Chat(channelId = targetId, channelName = targetName))
                    }
                }
                "task_detail", "task", "tasks" -> {
                    replaceAll(Screen.Main)
                    navViewModel.selectedTab = 2
                    if (targetId.isNotBlank()) {
                        push(Screen.TaskDetail(taskId = targetId))
                    }
                }
                "event_detail", "event", "calendar" -> {
                    replaceAll(Screen.Main)
                    navViewModel.selectedTab = 1
                    if (targetId.isNotBlank()) {
                        push(Screen.EventDetail(eventId = targetId))
                    }
                }
                "document_detail", "document", "documents" -> {
                    replaceAll(Screen.Main)
                    navViewModel.selectedTab = 4
                    if (targetId.isNotBlank()) {
                        push(Screen.DocumentDetail(documentId = targetId))
                    }
                }
            }
            mainActivity.pendingDeepLinkIntent = null
        }
    }

    var showExitDialog by remember { mutableStateOf(false) }

    // Intercept system back button
    BackHandler(enabled = true) {
        if (backStack.size > 1) {
            pop()
        } else {
            showExitDialog = true
        }
    }

    if (showExitDialog) {
        val activity = androidx.compose.ui.platform.LocalContext.current as? ComponentActivity
        AlertDialog(
            onDismissRequest = { showExitDialog = false },
            title = { Text("Exit EA") },
            text = { Text("Are you sure you want to exit the application?") },
            confirmButton = {
                Button(onClick = { activity?.finish() }) { Text("Exit") }
            },
            dismissButton = {
                TextButton(onClick = { showExitDialog = false }) { Text("Cancel") }
            }
        )
    }

    AnimatedContent(
        targetState = current,
        transitionSpec = {
            (slideInHorizontally(tween(300)) { it / 4 } + fadeIn(tween(300))).togetherWith(
                slideOutHorizontally(tween(300)) { -it / 4 } + fadeOut(tween(300))
            )
        },
        label = "nav_transition"
    ) { screen ->
        when (screen) {
            is Screen.Splash -> SplashScreen(
                onNavigateToLogin = { replaceAll(Screen.Login) },
                onNavigateToMain = { replaceAll(Screen.Main) },
                isLoggedIn = userId != null
            )
            is Screen.Login -> LoginScreen(
                onLoginSuccess = { replaceAll(Screen.Main) },
                onNavigateToRegister = { push(Screen.Register) }
            )
            is Screen.Register -> RegistrationScreen(
                onRegisterSuccess = { replaceAll(Screen.Login) },
                onBack = ::pop
            )
            is Screen.Main -> {
                val scope = rememberCoroutineScope()
                MainShell(
                    userRole = userRole,
                    navViewModel = navViewModel,
                    onNavigate = { push(it) },
                    onLogout = { 
                        scope.launch {
                            navViewModel.logout()
                            replaceAll(Screen.Login)
                        }
                    }
                )
            }
            is Screen.AddEvent -> AddEventScreen(eventId = screen.eventId, onBack = ::pop)
            is Screen.AddTask -> AddTaskScreen(taskId = screen.taskId, onBack = ::pop)
            is Screen.AddContact -> AddContactScreen(contactId = screen.contactId, onBack = ::pop)
            is Screen.AddDocument -> AddDocumentScreen(onBack = ::pop)
            is Screen.SecureVault -> SecureVaultScreen(onBack = ::pop, role = userRole)
            is Screen.DatabaseModule -> FileMaintScreen(onBack = ::pop)
            is Screen.AuditLog -> AuditLogScreen(onBack = ::pop)
            is Screen.UserManagement -> UserManagementScreen(
                role = userRole,
                onCreateUser = { push(Screen.CreateUser()) },
                onBack = ::pop
            )
            is Screen.Contacts -> ContactsScreen(
                role = userRole,
                onContactClick = { push(Screen.ContactDetail(it)) },
                onAddContact = { push(Screen.AddContact()) },
                onBack = ::pop
            )
            is Screen.Documents -> DocumentsScreen(
                role = userRole,
                onDocumentClick = { push(Screen.DocumentDetail(it)) },
                onAddDocument = { push(Screen.AddDocument) },
                onBack = ::pop
            )
            is Screen.TaskDetail -> TaskDetailScreen(
                taskId = screen.taskId,
                onBack = ::pop,
                onEdit = { push(Screen.AddTask(it)) }
            )
            is Screen.EventDetail -> EventDetailScreen(
                eventId = screen.eventId, 
                onBack = ::pop, 
                onEdit = { push(Screen.AddEvent(it)) },
                role = userRole
            )
            is Screen.ContactDetail -> ContactDetailScreen(
                contactId = screen.contactId,
                onBack = ::pop,
                onViewLogs = { push(Screen.InteractionLogs(it)) },
                onEdit = { push(Screen.AddContact(it)) },
                role = userRole
            )
            is Screen.InteractionLogs -> InteractionLogsScreen(contactId = screen.contactId, onBack = ::pop)
            is Screen.DocumentDetail -> DocumentDetailScreen(
                documentId = screen.documentId,
                onBack = ::pop,
                role = userRole
            )
            is Screen.CreateUser -> CreateUserScreen(presetRole = screen.presetRole, onBack = ::pop)
            is Screen.Chat -> ChatScreen(channelId = screen.channelId, channelName = screen.channelName, onBack = ::pop)
            is Screen.MinuteTaker -> MinuteTakerScreen(onBack = ::pop)
            is Screen.ReportModule -> ReportModuleScreen(onBack = ::pop)
            is Screen.SubscriptionPlans -> {
                val subVm: SubscriptionViewModel = hiltViewModel()
                SubscriptionPlansScreen(
                    vm = subVm,
                    onBack = ::pop,
                    onNavigateToCheckout = { plan, cycle, price ->
                        push(Screen.Checkout(plan, cycle, price))
                    }
                )
            }
            is Screen.Checkout -> {
                val subVm: SubscriptionViewModel = hiltViewModel()
                CheckoutScreen(
                    vm = subVm,
                    plan = screen.plan,
                    cycle = screen.cycle,
                    price = screen.price,
                    onBack = ::pop,
                    onPaymentSuccess = { refId, p, c, amt, method ->
                        push(Screen.PaymentConfirmation(refId, p, c, amt, method))
                    }
                )
            }
            is Screen.PaymentConfirmation -> {
                PaymentConfirmationScreen(
                    referenceId = screen.referenceId,
                    plan = screen.plan,
                    cycle = screen.cycle,
                    amount = screen.amount,
                    paymentMethod = screen.paymentMethod,
                    onDone = {
                        replaceAll(Screen.Main)
                        navViewModel.selectedTab = 0
                    }
                )
            }
        }
    }
}

// ─────────────────────────────────────────────
// MAIN SHELL (Bottom Nav)
// ─────────────────────────────────────────────
@Composable
fun MainShell(
    userRole: UserRole, 
    navViewModel: NavViewModel,
    onNavigate: (Screen) -> Unit, 
    onLogout: () -> Unit
) {
    // Return to Dashboard tab when system back button is pressed on any other bottom nav tab
    BackHandler(enabled = navViewModel.selectedTab != 0) {
        navViewModel.selectedTab = 0
    }

    fun handleDashboardNavigation(route: Any) {
        when (route) {
            is CalendarRoute -> navViewModel.selectedTab = 1
            is TasksRoute -> {
                navViewModel.taskFilter = route.filter
                navViewModel.selectedTab = 2
            }
            is MessagesRoute -> navViewModel.selectedTab = 3
            else -> navigateFromRoute(route, onNavigate)
        }
    }

    Scaffold(
        bottomBar = {
            Surface(
                tonalElevation = 8.dp,
                shadowElevation = 16.dp,
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            ) {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    windowInsets = NavigationBarDefaults.windowInsets
                ) {
                    bottomNavItems.forEachIndexed { index, item ->
                        val isSelected = navViewModel.selectedTab == index
                        NavigationBarItem(
                            selected = isSelected,
                            onClick = { 
                                if (index == 2) navViewModel.taskFilter = null
                                navViewModel.selectedTab = index 
                            },
                            icon = { 
                                Icon(
                                    imageVector = if (isSelected) item.selectedIcon else item.icon, 
                                    contentDescription = item.label,
                                    modifier = Modifier.size(24.dp)
                                ) 
                            },
                            label = { 
                                Text(
                                    text = item.label, 
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.Medium,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                ) 
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
                            )
                        )
                    }
                }
            }
        }
    ) { paddingValues ->
        Box(modifier = Modifier.fillMaxSize()) {
            when (navViewModel.selectedTab) {
                0 -> DashboardScreen(
                    role = userRole, 
                    onNavigate = ::handleDashboardNavigation, 
                    onLogout = { onLogout() },
                    paddingValues = paddingValues
                )
                1 -> CalendarScreen(
                    onAddEvent = { onNavigate(Screen.AddEvent()) },
                    onEventClick = { onNavigate(Screen.EventDetail(it)) },
                    role = userRole,
                    paddingValues = paddingValues
                )
                2 -> TasksScreen(
                    onAddTask = { onNavigate(Screen.AddTask()) },
                    onTaskClick = { onNavigate(Screen.TaskDetail(it)) },
                    role = userRole,
                    initialFilter = navViewModel.taskFilter,
                    paddingValues = paddingValues
                )
                3 -> MessagesScreen(
                    onChannelClick = { id, name -> onNavigate(Screen.Chat(id, name)) },
                    paddingValues = paddingValues
                )
                4 -> {
                    val scope = rememberCoroutineScope()
                    MoreScreen(
                        role = userRole, 
                        onNavigate = ::handleDashboardNavigation, 
                        onLogout = {
                            scope.launch {
                                navViewModel.logout()
                                onLogout()
                            }
                        },
                        paddingValues = paddingValues
                    )
                }
            }
        }
    }
}

// ─────────────────────────────────────────────
// ROUTE → SCREEN mapper (for Dashboard / More)
// ─────────────────────────────────────────────
private fun navigateFromRoute(route: Any, onNavigate: (Screen) -> Unit) {
    when (route) {
        is TasksRoute -> { /* handled by bottom nav */ }
        is CalendarRoute -> { /* handled by bottom nav */ }
        is ContactsRoute -> onNavigate(Screen.Contacts)
        is DocumentsRoute -> onNavigate(Screen.Documents)
        is UserManagementRoute -> onNavigate(Screen.UserManagement)
        is SecureVaultRoute -> onNavigate(Screen.SecureVault)
        is DatabaseModuleRoute -> onNavigate(Screen.DatabaseModule)
        is AuditLogRoute -> onNavigate(Screen.AuditLog)
        is TaskDetailRoute -> onNavigate(Screen.TaskDetail(route.taskId))
        is EventDetailRoute -> onNavigate(Screen.EventDetail(route.eventId))
        is ContactDetailRoute -> onNavigate(Screen.ContactDetail(route.contactId))
        is AddEventRoute -> onNavigate(Screen.AddEvent())
        is AddTaskRoute -> onNavigate(Screen.AddTask())
        is AddContactRoute -> onNavigate(Screen.AddContact(route.contactId))
        is MinuteTakerRoute -> onNavigate(Screen.MinuteTaker)
        is ReportModuleRoute -> onNavigate(Screen.ReportModule)
        is SubscriptionPlansRoute -> onNavigate(Screen.SubscriptionPlans)
        is CheckoutRoute -> onNavigate(Screen.Checkout(route.plan, route.cycle, route.price))
        is PaymentConfirmationRoute -> onNavigate(
            Screen.PaymentConfirmation(
                route.referenceId,
                route.plan,
                route.cycle,
                route.amount,
                route.paymentMethod
            )
        )
    }
}

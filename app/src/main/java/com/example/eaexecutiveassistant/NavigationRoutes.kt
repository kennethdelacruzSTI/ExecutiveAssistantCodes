package com.example.eaexecutiveassistant

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.serialization.Serializable

// ─────────────────────────────────────────────
// ROUTE DESTINATIONS (Navigation3)
// ─────────────────────────────────────────────

@Serializable object SplashRoute
@Serializable object LoginRoute
@Serializable object MainRoute

// Bottom nav destinations
@Serializable object DashboardRoute
@Serializable object CalendarRoute
@Serializable data class TasksRoute(val filter: String? = null)
@Serializable object MessagesRoute
@Serializable object MoreRoute

// Full-screen destinations — 7-module scope
@Serializable object UserManagementRoute
@Serializable object ContactsRoute
@Serializable data class ContactDetailRoute(val contactId: String)
@Serializable data class InteractionLogsRoute(val contactId: String)
@Serializable object DocumentsRoute
@Serializable data class DocumentDetailRoute(val documentId: String)
@Serializable object DatabaseModuleRoute          // Module 3: Database (was FileMaintRoute)
@Serializable object AuditLogRoute
@Serializable object SecureVaultRoute
@Serializable data class TaskDetailRoute(val taskId: String)
@Serializable data class EventDetailRoute(val eventId: String)
@Serializable object AddEventRoute
@Serializable object AddTaskRoute
@Serializable data class AddContactRoute(val contactId: String? = null)
@Serializable object AddDocumentRoute
@Serializable data class CreateUserRoute(val presetRole: String = "USER")
@Serializable data class ChatRoute(val channelId: String, val channelName: String)
@Serializable object MinuteTakerRoute
@Serializable object ReportModuleRoute
@Serializable object SubscriptionPlansRoute
@Serializable data class CheckoutRoute(val plan: String, val cycle: String, val price: String)
@Serializable data class PaymentConfirmationRoute(
    val referenceId: String,
    val plan: String,
    val cycle: String,
    val amount: String,
    val paymentMethod: String
)

// ─────────────────────────────────────────────
// BOTTOM NAV ITEMS
// ─────────────────────────────────────────────

data class BottomNavItem(
    val route: Any,
    val label: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector = icon
)

val bottomNavItems = listOf(
    BottomNavItem(DashboardRoute, "Dashboard", Icons.Default.Dashboard),
    BottomNavItem(CalendarRoute, "Calendar", Icons.Default.CalendarMonth),
    BottomNavItem(TasksRoute(), "Tasks", Icons.Default.CheckCircle),
    BottomNavItem(MessagesRoute, "Messages", Icons.Default.Forum),
    BottomNavItem(MoreRoute, "More", Icons.Default.GridView)
)

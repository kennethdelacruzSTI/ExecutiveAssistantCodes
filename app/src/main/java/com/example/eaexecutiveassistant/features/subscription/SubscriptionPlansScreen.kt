package com.example.eaexecutiveassistant.features.subscription

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.eaexecutiveassistant.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubscriptionPlansScreen(
    vm: SubscriptionViewModel,
    onBack: () -> Unit,
    onNavigateToCheckout: (plan: String, cycle: String, price: String) -> Unit
) {
    val currentPlan by vm.subscriptionPlan.collectAsState()
    val isProUser by vm.isProUser.collectAsState()
    val selectedCycle = vm.selectedCycle

    var showCompareMatrix by remember { mutableStateOf(false) }

    val proPriceFormatted = if (selectedCycle == BillingCycle.MONTHLY) "₱799.00 PHP / month" else "₱9,588.00 PHP / year"
    val cycleCode = if (selectedCycle == BillingCycle.MONTHLY) "MONTHLY" else "YEARLY"

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            "Subscription Plans",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "Choose the tier for your executive workflow",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Current Plan Status Banner
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (isProUser) EAPrimary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    border = BorderStroke(1.dp, if (isProUser) EAPrimary else MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                if (isProUser) Icons.Default.Stars else Icons.Default.Verified,
                                contentDescription = null,
                                tint = if (isProUser) EAPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                            Column {
                                Text(
                                    "Your Active Tier",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    if (isProUser) "Pro Plan (High-Capacity Quotas)" else "Free Tier / Standard",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isProUser) EAPrimary else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = if (isProUser) EAPrimary else MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
                        ) {
                            Text(
                                if (isProUser) "PRO ACTIVE" else "FREE TIER",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (isProUser) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            // Billing Cycle Toggle (Monthly vs Yearly)
            item {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    ) {
                        Row(
                            modifier = Modifier.padding(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val monthlySelected = selectedCycle == BillingCycle.MONTHLY
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(if (monthlySelected) EAPrimary else Color.Transparent)
                                    .clickable { vm.selectedCycle = BillingCycle.MONTHLY }
                                    .padding(horizontal = 20.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "Monthly Billing",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (monthlySelected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (monthlySelected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            val yearlySelected = selectedCycle == BillingCycle.YEARLY
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(if (yearlySelected) EAPrimary else Color.Transparent)
                                    .clickable { vm.selectedCycle = BillingCycle.YEARLY }
                                    .padding(horizontal = 20.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        "Yearly Billing",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (yearlySelected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (yearlySelected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (yearlySelected) Color.White else EASecondary
                                    ) {
                                        Text(
                                            "Save 20%",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = if (yearlySelected) EAPrimary else Color.White,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Card 1: Free Tier / Standard
            item {
                PlanCard(
                    title = "Free Tier / Standard",
                    badgeText = "Standard",
                    badgeColor = MaterialTheme.colorScheme.outlineVariant,
                    priceText = "₱0.00 PHP / month",
                    subtitle = "Essential tools for everyday task, schedule, and meeting management.",
                    isHighlight = false,
                    buttonLabel = if (!isProUser) "Current Plan" else "Downgrade to Free",
                    isCurrentPlan = !isProUser,
                    onButtonClick = { /* Already on Free or handle downgrade */ },
                    features = listOf(
                        PlanFeatureItem("Tasks", "Limited to 20 tasks", Icons.Default.CheckCircle),
                        PlanFeatureItem("Calendar", "Limited to 20 schedules / calendar events", Icons.Default.CalendarMonth),
                        PlanFeatureItem("Documents", "Limited to 20 document uploads (15 GB Drive)", Icons.Default.FolderOpen),
                        PlanFeatureItem("AI Minute Taker", "Limited to 20 AI summaries (max 1,500 chars, EN/TL)", Icons.Default.AutoAwesome),
                        PlanFeatureItem("Database Mode", "Online mode only (requires active Firebase internet)", Icons.Default.Cloud),
                        PlanFeatureItem("File Maintenance (CMS)", "Limited to 5 editable labels", Icons.Default.Edit),
                        PlanFeatureItem("Reports", "Standard daily accomplishment PDF export", Icons.Default.Assessment),
                        PlanFeatureItem("Communication", "Standard private text messaging", Icons.Default.Forum)
                    )
                )
            }

            // Card 2: Pro Plan (Highlighted Card)
            item {
                PlanCard(
                    title = "Pro Plan",
                    badgeText = "RECOMMENDED • FULL ACCESS",
                    badgeColor = EASecondary,
                    priceText = proPriceFormatted,
                    subtitle = "High-capacity cloud quotas, 2 GB offline-first SQLite sync, and full executive productivity.",
                    isHighlight = true,
                    buttonLabel = if (isProUser) "Current Pro Plan" else "Upgrade to Pro",
                    isCurrentPlan = isProUser,
                    onButtonClick = {
                        if (!isProUser) {
                            val rawPrice = if (selectedCycle == BillingCycle.MONTHLY) "₱799.00 PHP" else "₱9,588.00 PHP"
                            onNavigateToCheckout("Pro Plan", cycleCode, rawPrice)
                        }
                    },
                    featuresSectionTitle = "Everything in Free Tier, upgraded to:",
                    features = listOf(
                        PlanFeatureItem("Tasks", "Up to 10,000 tasks with priority tracking, delegation & logging", Icons.Default.CheckCircle, isPro = true),
                        PlanFeatureItem("Calendar", "Up to 10,000 schedules, appointments & shared team visibility", Icons.Default.CalendarMonth, isPro = true),
                        PlanFeatureItem("Documents", "200 GB Google One cloud storage allocation & Drive v3 API", Icons.Default.FolderOpen, isPro = true),
                        PlanFeatureItem("AI Minute Taker", "High-throughput Gemini AI REST API (15 RPM / 1.5K RPD, EN/TL)", Icons.Default.AutoAwesome, isPro = true),
                        PlanFeatureItem("Database Mode", "Online & 2 GB Offline-First (local Room/SQLite + Firebase sync)", Icons.Default.CloudSync, isPro = true),
                        PlanFeatureItem("File Maintenance (CMS)", "Up to 500 editable labels & workspace customization", Icons.Default.Edit, isPro = true),
                        PlanFeatureItem("Reports", "Daily, weekly & monthly PDF reports with SQLite audit logs", Icons.Default.Assessment, isPro = true),
                        PlanFeatureItem("Communication", "Up to 50,000 private text messages", Icons.Default.Forum, isPro = true)
                    )
                )
            }

            // Collapsible "Compare All Features" Matrix Toggle
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    onClick = { showCompareMatrix = !showCompareMatrix }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                Icons.Default.CompareArrows,
                                contentDescription = null,
                                tint = EAPrimary
                            )
                            Text(
                                "Compare All Features Matrix",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Icon(
                            if (showCompareMatrix) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Expanded Comparison Matrix
            if (showCompareMatrix) {
                item {
                    ComparisonMatrixCard()
                }
            }
        }
    }
}

data class PlanFeatureItem(
    val category: String,
    val description: String,
    val icon: ImageVector,
    val isPro: Boolean = false
)

@Composable
private fun PlanCard(
    title: String,
    badgeText: String,
    badgeColor: Color,
    priceText: String,
    subtitle: String,
    isHighlight: Boolean,
    buttonLabel: String,
    isCurrentPlan: Boolean,
    onButtonClick: () -> Unit,
    featuresSectionTitle: String? = null,
    features: List<PlanFeatureItem>
) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isHighlight) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(if (isHighlight) 8.dp else 2.dp),
        border = BorderStroke(
            width = if (isHighlight) 2.dp else 1.dp,
            color = if (isHighlight) EAPrimary else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Header Row with Badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = badgeColor.copy(alpha = 0.15f),
                    border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.4f))
                ) {
                    Text(
                        badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            // Price & Subtitle
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    priceText,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Black,
                    color = if (isHighlight) EAPrimary else MaterialTheme.colorScheme.onSurface
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 18.sp
                )
            }

            // Action Button
            if (isHighlight) {
                Button(
                    onClick = onButtonClick,
                    enabled = !isCurrentPlan,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EAPrimary,
                        disabledContainerColor = EAPrimary.copy(alpha = 0.38f)
                    )
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Bolt, contentDescription = null, tint = Color.White)
                        Text(
                            buttonLabel,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White
                        )
                    }
                }
            } else {
                OutlinedButton(
                    onClick = onButtonClick,
                    enabled = false, // Free plan default state
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Text(
                        buttonLabel,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            // Features Checklist
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!featuresSectionTitle.isNullOrBlank()) {
                    Text(
                        featuresSectionTitle,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = EAPrimary
                    )
                }

                features.forEach { feature ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .background(
                                    if (feature.isPro) EAPrimary.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceVariant,
                                    CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (feature.isPro) Icons.Default.Check else Icons.Default.Check,
                                contentDescription = null,
                                tint = if (feature.isPro) EAPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                feature.category,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                feature.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                lineHeight = 16.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ComparisonMatrixCard() {
    val rows = listOf(
        Triple("Tasks Module", "Limited to 20 tasks", "Up to 10,000 creation, delegation & priorities"),
        Triple("Calendar Schedules", "Limited to 20 events", "Up to 10,000 shared calendar entries"),
        Triple("Documents & Media", "Limited to 20 files (15GB Drive)", "Up to 200 GB Google One (Drive v3 API)"),
        Triple("AI Minute Taker", "20 summaries (1,500 chars)", "Gemini AI REST API (15 RPM / 1.5K RPD)"),
        Triple("Database Mode", "Online Firebase Mode Only", "Online + 2 GB Offline-First Room/SQLite Sync"),
        Triple("File Maintenance (CMS)", "Limited to 5 editable labels", "Up to 500 editable labels & customization"),
        Triple("Reports Export", "Daily accomplishment PDF", "Daily, Weekly, Monthly PDF + SQLite Audit Logs"),
        Triple("Messaging CRM", "Standard private text messaging", "Up to 50,000 private text messages")
    )

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "Full Feature Comparison",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.ExtraBold,
                color = MaterialTheme.colorScheme.onSurface
            )

            // Header Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
                        RoundedCornerShape(8.dp)
                    )
                    .padding(8.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Module / Feature", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.1f))
                Text("Free Tier", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
                Text("Pro Plan", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = EAPrimary, modifier = Modifier.weight(1.2f), textAlign = TextAlign.Center)
            }

            rows.forEach { (module, free, pro) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        module,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1.1f)
                    )
                    Text(
                        free,
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center
                    )
                    Text(
                        pro,
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = EAPrimary,
                        modifier = Modifier.weight(1.2f),
                        textAlign = TextAlign.Center
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
            }
        }
    }
}

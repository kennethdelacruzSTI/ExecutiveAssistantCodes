package com.example.eaexecutiveassistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.example.eaexecutiveassistant.core.data.repository.AuthRepository
import com.example.eaexecutiveassistant.core.notifications.EAFirebaseMessagingService
import com.example.eaexecutiveassistant.core.notifications.GlobalNotificationManager
import com.example.eaexecutiveassistant.theme.EAExecutiveAssistantTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject
    lateinit var prefs: EAPreferences

    @Inject
    lateinit var authRepo: AuthRepository

    @Inject
    lateinit var globalNotificationManager: GlobalNotificationManager

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted) {
            authRepo.syncFcmToken()
        }
    }

    var pendingDeepLinkIntent by mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        EAFirebaseMessagingService.createNotificationChannel(this)
        globalNotificationManager.startObserving()
        try {
            com.example.eaexecutiveassistant.core.notifications.NotificationAlarmReceiver.scheduleAlarm(this)
            com.example.eaexecutiveassistant.core.notifications.EAForegroundService.startService(this)
        } catch (e: Exception) {
            e.printStackTrace()
        }
        requestNotificationPermission()
        handleEmailLinkIntent(intent)
        pendingDeepLinkIntent = intent

        setContent {
            val isDarkMode by prefs.isDarkMode.collectAsState(initial = false)
            EAExecutiveAssistantTheme(darkTheme = isDarkMode) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    EANavigation()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleEmailLinkIntent(intent)
        pendingDeepLinkIntent = intent
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                authRepo.syncFcmToken()
            }
        } else {
            authRepo.syncFcmToken()
        }
    }

    private fun handleEmailLinkIntent(intent: Intent?) {
        val link = intent?.data?.toString() ?: return
        lifecycleScope.launch {
            val result = authRepo.completePasswordlessSignIn(link)
            if (result is com.example.eaexecutiveassistant.core.data.repository.AuthResult.Success) {
                Toast.makeText(this@MainActivity, "Passwordless Sign-In Successful! Welcome ${result.user.displayName}", Toast.LENGTH_LONG).show()
            }
        }
    }
}

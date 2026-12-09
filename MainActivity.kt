package com.amine.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.amine.app.assistant.AssistantPrefs
import com.amine.app.assistant.AssistantService
import com.amine.app.service.AppState
import com.amine.app.service.Notifications
import com.amine.app.ui.navigation.AmineNavHost
import com.amine.app.ui.theme.AmineTheme

class MainActivity : ComponentActivity() {
    private val askNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as AmineApp).container
        if (savedInstanceState == null) {
            openFrom(intent)
            askOnFirstRun()
        }
        setContent {
            AmineTheme {
                AmineNavHost(container)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFrom(intent)
    }

    override fun onStart() {
        super.onStart()
        AppState.visible = true
        // التطبيق ظاهر الآن، فهذا أضمن وقت لإعادة المساعد إن كان مفعّلاً وتوقف.
        if (AssistantPrefs.isEnabled(this)) AssistantService.startIfAllowed(this)
    }

    override fun onStop() {
        AppState.visible = false
        super.onStop()
    }

    private fun openFrom(intent: Intent?) {
        intent?.getStringExtra(Notifications.EXTRA_ROUTE)?.let { AppState.route.value = it }
    }

    private fun askOnFirstRun() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val prefs = getSharedPreferences("app", MODE_PRIVATE)
        if (prefs.getBoolean("asked_notifications", false)) return
        prefs.edit().putBoolean("asked_notifications", true).apply()
        askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

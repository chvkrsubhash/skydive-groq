package com.example.skydive

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.skydive.agent.AgentController
import com.example.skydive.agent.SkydiveAccessibilityService
import com.example.skydive.overlay.OverlayController

class MainActivity : AppCompatActivity() {

    companion object {
        private const val PREFS_NAME = "skydive_prefs"
        private const val KEY_BACKEND_URL = "backend_url"
        private const val DEFAULT_BACKEND_URL = "http://192.168.1.10:8000"

        @Volatile
        private var sharedAgentController: AgentController? = null

        @Volatile
        private var sharedOverlayController: OverlayController? = null

        @Volatile
        private var activeStatusCallback: ((String) -> Unit)? = null
    }

    private lateinit var etBackendUrl: EditText
    private lateinit var btnSaveUrl: Button
    private lateinit var btnTestBackend: Button
    private lateinit var badgeAccessibility: TextView
    private lateinit var badgeOverlay: TextView
    private lateinit var badgeMic: TextView
    private lateinit var btnGrantMic: Button
    private lateinit var btnOpenOverlay: Button
    private lateinit var btnOpenAccessibility: Button
    private lateinit var btnTogglePill: Button
    private lateinit var etManualGoal: EditText
    private lateinit var btnRunGoal: Button
    private lateinit var tvMainStatus: TextView

    private lateinit var agentController: AgentController
    private lateinit var overlayController: OverlayController

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshStatusBadges()
        val msg = if (granted) "Microphone permission granted" else "Microphone permission denied"
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etBackendUrl = findViewById(R.id.etBackendUrl)
        btnSaveUrl = findViewById(R.id.btnSaveUrl)
        btnTestBackend = findViewById(R.id.btnTestBackend)
        badgeAccessibility = findViewById(R.id.badgeAccessibility)
        badgeOverlay = findViewById(R.id.badgeOverlay)
        badgeMic = findViewById(R.id.badgeMic)
        btnGrantMic = findViewById(R.id.btnGrantMic)
        btnOpenOverlay = findViewById(R.id.btnOpenOverlay)
        btnOpenAccessibility = findViewById(R.id.btnOpenAccessibility)
        btnTogglePill = findViewById(R.id.btnTogglePill)
        etManualGoal = findViewById(R.id.etManualGoal)
        btnRunGoal = findViewById(R.id.btnRunGoal)
        tvMainStatus = findViewById(R.id.tvMainStatus)

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedUrl = prefs.getString(KEY_BACKEND_URL, DEFAULT_BACKEND_URL) ?: DEFAULT_BACKEND_URL
        etBackendUrl.setText(savedUrl)

        val appCtx = applicationContext
        val controller = sharedAgentController ?: AgentController(
            backendUrlProvider = {
                appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getString(KEY_BACKEND_URL, DEFAULT_BACKEND_URL)
                    ?.trimEnd('/')
                    ?: DEFAULT_BACKEND_URL
            },
            statusListener = { status ->
                activeStatusCallback?.invoke(status)
                sharedOverlayController?.updateStatus(status)
            }
        ).also { sharedAgentController = it }
        agentController = controller

        overlayController = sharedOverlayController ?: OverlayController(appCtx, controller)
            .also { sharedOverlayController = it }

        activeStatusCallback = { status ->
            tvMainStatus.text = status
        }

        btnSaveUrl.setOnClickListener {
            val url = etBackendUrl.text.toString().trim().trimEnd('/')
            if (url.isEmpty()) {
                Toast.makeText(this, "Enter a valid backend URL", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            prefs.edit().putString(KEY_BACKEND_URL, url).apply()
            tvMainStatus.text = "Saved backend URL: $url"
            Toast.makeText(this, "Backend URL saved", Toast.LENGTH_SHORT).show()
        }

        btnTestBackend.setOnClickListener {
            val url = etBackendUrl.text.toString().trim().trimEnd('/')
            if (url.isNotEmpty()) {
                prefs.edit().putString(KEY_BACKEND_URL, url).apply()
            }
            tvMainStatus.text = "Checking $url/health ..."
            agentController.checkHealth { ok, message ->
                tvMainStatus.text = message
                Toast.makeText(
                    this,
                    if (ok) "Backend connected!" else "Backend unreachable",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        btnGrantMic.setOnClickListener {
            if (hasMicPermission()) {
                Toast.makeText(this, "Microphone already granted", Toast.LENGTH_SHORT).show()
            } else {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }

        btnOpenOverlay.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        btnOpenAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnTogglePill.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(
                    this,
                    "Grant Overlay permission first",
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }

            if (overlayController.isShowing()) {
                agentController.stop()
                overlayController.hide()
                btnTogglePill.text = "Start Floating Pill"
            } else {
                overlayController.show()
                btnTogglePill.text = "Stop Floating Pill"
            }
        }

        btnRunGoal.setOnClickListener {
            val goal = etManualGoal.text.toString().trim()
            if (goal.isEmpty()) {
                Toast.makeText(this, "Type a goal to run", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (!isAccessibilityEnabled()) {
                Toast.makeText(
                    this,
                    "Enable Accessibility Service first",
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }
            agentController.runGoal(goal)
        }

        refreshStatusBadges()
    }

    override fun onResume() {
        super.onResume()
        refreshStatusBadges()
    }

    override fun onDestroy() {
        activeStatusCallback = null
        super.onDestroy()
    }

    private fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun isAccessibilityEnabled(): Boolean {
        if (SkydiveAccessibilityService.instance != null) return true
        val expectedService = "$packageName/${SkydiveAccessibilityService::class.java.name}"
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false

        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabledServices)
        while (splitter.hasNext()) {
            val componentName = splitter.next()
            if (componentName.equals(expectedService, ignoreCase = true)) {
                return true
            }
        }
        return false
    }

    private fun refreshStatusBadges() {
        setBadge(badgeAccessibility, isAccessibilityEnabled())
        setBadge(badgeOverlay, Settings.canDrawOverlays(this))
        setBadge(badgeMic, hasMicPermission())
        btnTogglePill.text = if (overlayController.isShowing()) {
            "Stop Floating Pill"
        } else {
            "Start Floating Pill"
        }
    }

    private fun setBadge(badge: TextView, granted: Boolean) {
        if (granted) {
            badge.text = "ON"
            badge.setBackgroundColor(Color.parseColor("#238636"))
        } else {
            badge.text = "OFF"
            badge.setBackgroundColor(Color.parseColor("#DA3633"))
        }
    }
}


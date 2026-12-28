package com.example.skydive.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import com.example.skydive.R
import com.example.skydive.agent.AgentController
import com.example.skydive.agent.VoiceRecorder
import kotlin.math.abs

class OverlayController(
    context: Context,
    private val agentController: AgentController
) {
    private val appContext = context.applicationContext
    private val windowManager =
        appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val voiceRecorder = VoiceRecorder(appContext)

    private var overlayView: View? = null
    private var statusTextView: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    fun isShowing(): Boolean = overlayView != null

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    fun show() {
        if (overlayView != null) return

        val view = LayoutInflater.from(appContext).inflate(R.layout.overlay_pill, null)
        val btnVoice = view.findViewById<Button>(R.id.btnOverlayVoice)
        val tvStatus = view.findViewById<TextView>(R.id.tvOverlayStatus)
        val btnStop = view.findViewById<Button>(R.id.btnOverlayStop)
        statusTextView = tvStatus

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 180
        }
        layoutParams = params

        // Hold-to-talk button
        btnVoice.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val file = voiceRecorder.startRecording()
                    if (file != null) {
                        updateStatus("Listening...")
                    } else {
                        updateStatus("Mic error")
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    val recorded = voiceRecorder.stopRecording()
                    if (recorded != null) {
                        agentController.transcribeAndRun(recorded)
                    } else {
                        updateStatus("Hold longer to speak")
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    voiceRecorder.cancelRecording()
                    updateStatus("Idle")
                    true
                }

                else -> false
            }
        }

        // Red kill-switch button
        btnStop.setOnClickListener {
            voiceRecorder.cancelRecording()
            agentController.stop()
            updateStatus("Stopped")
        }

        // Dragging via the pill root / status text
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        val dragListener = View.OnTouchListener { _, event ->
            val currentParams = layoutParams ?: return@OnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = currentParams.x
                    initialY = currentParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 4 || abs(dy) > 4) {
                        currentParams.x = initialX + dx
                        currentParams.y = initialY + dy
                        overlayView?.let { windowManager.updateViewLayout(it, currentParams) }
                    }
                    true
                }

                else -> false
            }
        }

        view.setOnTouchListener(dragListener)
        tvStatus.setOnTouchListener(dragListener)

        windowManager.addView(view, params)
        overlayView = view
        updateStatus("Idle")
    }

    fun hide() {
        voiceRecorder.cancelRecording()
        val view = overlayView ?: return
        try {
            windowManager.removeView(view)
        } catch (_: Exception) {
            // View may already be detached
        }
        overlayView = null
        statusTextView = null
        layoutParams = null
    }

    fun updateStatus(text: String) {
        mainHandler.post {
            statusTextView?.text = text
        }
    }
}


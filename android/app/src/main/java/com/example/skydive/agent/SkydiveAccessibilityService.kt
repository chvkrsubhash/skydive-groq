package com.example.skydive.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume

class SkydiveAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: SkydiveAccessibilityService? = null
            private set

        val BLOCKED_PACKAGES: Set<String> = setOf(
            "com.google.android.apps.nbu.paisa.user",
            "com.phonepe.app",
            "net.one97.paytm",
            "com.sbi.lotusintouch",
            "com.csam.icici.bank.imobile",
            "com.axis.mobile"
        )
    }

    data class ActionResult(
        val success: Boolean,
        val done: Boolean = false,
        val blocked: Boolean = false,
        val summary: String = ""
    )

    private val nodeCache = mutableMapOf<Int, AccessibilityNodeInfo>()
    private val boundsCache = mutableMapOf<Int, Rect>()

    @Volatile
    private var lastKnownPackage: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        clearNodeCaches()
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearNodeCaches()
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()
            if (!pkg.isNullOrBlank() && pkg != packageName && pkg != "com.android.systemui") {
                lastKnownPackage = pkg
            }
        }
    }

    override fun onInterrupt() {
        // No ongoing speech or feedback to interrupt.
    }

    fun isCurrentAppBlocked(): Boolean {
        val activePkg = rootInActiveWindow?.packageName?.toString()
        if (activePkg != null && activePkg in BLOCKED_PACKAGES) {
            return true
        }
        val fallbackPkg = if (activePkg == null || activePkg == "com.android.systemui") {
            lastKnownPackage
        } else {
            activePkg
        }
        return fallbackPkg != null && fallbackPkg in BLOCKED_PACKAGES
    }

    fun captureUiTree(): JSONArray {
        clearNodeCaches()
        val result = JSONArray()

        if (isCurrentAppBlocked()) {
            return result
        }

        val root = rootInActiveWindow ?: return result
        var nextId = 1

        fun traverse(node: AccessibilityNodeInfo?) {
            if (node == null || !node.isVisibleToUser) return

            val text = node.text?.toString()?.trim().orEmpty()
            val contentDesc = node.contentDescription?.toString()?.trim().orEmpty()
            val isClickable = node.isClickable
            val isEditable = node.isEditable

            if (isClickable || isEditable || text.isNotEmpty() || contentDesc.isNotEmpty()) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0) {
                    val id = nextId++
                    nodeCache[id] = node
                    boundsCache[id] = rect

                    val item = JSONObject().apply {
                        put("node_id", id)
                        put("text", text)
                        put("content_desc", contentDesc)
                        put("class", node.className?.toString().orEmpty())
                        put("clickable", isClickable)
                        put("editable", isEditable)
                        put("bounds", "${rect.left},${rect.top},${rect.right},${rect.bottom}")
                    }
                    result.put(item)
                }
            }

            val childCount = node.childCount
            for (i in 0 until childCount) {
                traverse(node.getChild(i))
            }
        }

        traverse(root)
        return result
    }

    suspend fun executeAction(actionJson: JSONObject): ActionResult {
        if (isCurrentAppBlocked()) {
            return ActionResult(
                success = false,
                done = true,
                blocked = true,
                summary = "Blocked on sensitive banking/UPI app."
            )
        }

        return when (val action = actionJson.optString("action", "").trim()) {
            "tap" -> {
                val nodeId = actionJson.optInt("node_id", -1)
                val reason = actionJson.optString("reason", "tap node $nodeId")
                val clicked = performTap(nodeId)
                ActionResult(
                    success = clicked,
                    summary = if (clicked) "tap($nodeId): $reason" else "tap($nodeId) failed"
                )
            }

            "type" -> {
                val nodeId = actionJson.optInt("node_id", -1)
                val text = actionJson.optString("text", "")
                val reason = actionJson.optString("reason", "type text")
                val typed = performType(nodeId, text)
                ActionResult(
                    success = typed,
                    summary = if (typed) "type($nodeId, \"$text\"): $reason" else "type($nodeId) failed"
                )
            }

            "scroll" -> {
                val direction = actionJson.optString("direction", "down").lowercase()
                val reason = actionJson.optString("reason", "scroll $direction")
                val scrolled = performScroll(direction)
                ActionResult(
                    success = scrolled,
                    summary = if (scrolled) "scroll($direction): $reason" else "scroll($direction) failed"
                )
            }

            "back" -> {
                val reason = actionJson.optString("reason", "navigate back")
                val ok = performGlobalAction(GLOBAL_ACTION_BACK)
                ActionResult(success = ok, summary = if (ok) "back: $reason" else "back failed")
            }

            "home" -> {
                val reason = actionJson.optString("reason", "go home")
                val ok = performGlobalAction(GLOBAL_ACTION_HOME)
                ActionResult(success = ok, summary = if (ok) "home: $reason" else "home failed")
            }

            "done" -> {
                val message = actionJson.optString("message", "Done.")
                ActionResult(success = true, done = true, summary = message)
            }

            else -> {
                ActionResult(success = false, summary = "Unknown action: $action")
            }
        }
    }

    private suspend fun performTap(nodeId: Int): Boolean {
        val node = nodeCache[nodeId]
        if (node != null) {
            val directClick = try {
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            } catch (_: Exception) {
                false
            }
            if (directClick) {
                return true
            }
        }

        val rect = boundsCache[nodeId] ?: return false
        return dispatchTapGesture(rect.centerX().toFloat(), rect.centerY().toFloat())
    }

    private fun performType(nodeId: Int, text: String): Boolean {
        val node = nodeCache[nodeId] ?: return false
        return try {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun performScroll(direction: String): Boolean {
        val metrics = resources.displayMetrics
        val centerX = metrics.widthPixels * 0.5f
        val startY: Float
        val endY: Float

        if (direction == "up") {
            startY = metrics.heightPixels * 0.30f
            endY = metrics.heightPixels * 0.78f
        } else {
            startY = metrics.heightPixels * 0.78f
            endY = metrics.heightPixels * 0.30f
        }

        val path = Path().apply {
            moveTo(centerX, startY)
            lineTo(centerX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 350L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureAsync(gesture)
    }

    private suspend fun dispatchTapGesture(x: Float, y: Float): Boolean {
        val path = Path().apply {
            moveTo(x, y)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureAsync(gesture)
    }

    private suspend fun dispatchGestureAsync(gesture: GestureDescription): Boolean {
        return suspendCancellableCoroutine { cont ->
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
            if (!dispatched && cont.isActive) {
                cont.resume(false)
            }
        }
    }

    private fun clearNodeCaches() {
        nodeCache.clear()
        boundsCache.clear()
    }
}


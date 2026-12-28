package com.example.skydive.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class AgentController(
    private val backendUrlProvider: () -> String,
    private val statusListener: (String) -> Unit
) {
    companion object {
        private const val MAX_STEPS = 15
        private const val STEP_DELAY_MS = 1200L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val AUDIO_MEDIA_TYPE = "audio/mp4".toMediaType()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val killSwitch = AtomicBoolean(false)
    private var currentJob: Job? = null

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .build()

    fun stop() {
        killSwitch.set(true)
        currentJob?.cancel()
        currentJob = null
        scope.launch {
            updateStatus("Stopped")
        }
    }

    fun checkHealth(onResult: (Boolean, String) -> Unit) {
        scope.launch {
            val result = try {
                val url = "${normalizeBaseUrl()}/health"
                val request = Request.Builder().url(url).get().build()
                client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (response.isSuccessful) {
                        true to "Backend online (HTTP ${response.code}): $body"
                    } else {
                        false to "Backend error (HTTP ${response.code}): $body"
                    }
                }
            } catch (e: Exception) {
                false to "Unreachable: ${e.message ?: "connection failed"}"
            }
            withContext(Dispatchers.Main) {
                onResult(result.first, result.second)
            }
        }
    }

    fun transcribeAndRun(audioFile: File) {
        currentJob?.cancel()
        killSwitch.set(false)
        currentJob = scope.launch {
            try {
                updateStatus("Transcribing...")
                val goal = transcribeAudio(audioFile)
                audioFile.delete()

                if (killSwitch.get()) {
                    updateStatus("Stopped")
                    return@launch
                }
                if (goal.isBlank()) {
                    updateStatus("Empty transcript")
                    return@launch
                }

                updateStatus("Goal: $goal")
                executeGoalLoop(goal)
            } catch (_: CancellationException) {
                updateStatus("Stopped")
            } catch (e: Exception) {
                updateStatus("Error: ${e.message ?: "unknown"}")
            }
        }
    }

    fun runGoal(goal: String) {
        val trimmed = goal.trim()
        if (trimmed.isEmpty()) {
            scope.launch {
                updateStatus("Enter a goal first")
            }
            return
        }

        currentJob?.cancel()
        killSwitch.set(false)
        currentJob = scope.launch {
            try {
                executeGoalLoop(trimmed)
            } catch (_: CancellationException) {
                updateStatus("Stopped")
            } catch (e: Exception) {
                updateStatus("Error: ${e.message ?: "unknown"}")
            }
        }
    }

    private suspend fun executeGoalLoop(goal: String) {
        val history = mutableListOf<String>()

        for (step in 1..MAX_STEPS) {
            if (killSwitch.get()) {
                updateStatus("Stopped")
                return
            }

            val service = SkydiveAccessibilityService.instance
            if (service == null) {
                updateStatus("Enable Accessibility")
                return
            }

            if (service.isCurrentAppBlocked()) {
                updateStatus("Blocked: banking/UPI app")
                return
            }

            val uiTree = service.captureUiTree()
            if (killSwitch.get()) {
                updateStatus("Stopped")
                return
            }

            updateStatus("Step $step: thinking...")
            val actionJson = requestNextAction(goal, uiTree, history)

            if (killSwitch.get()) {
                updateStatus("Stopped")
                return
            }

            val actionName = actionJson.optString("action", "unknown")
            val reason = actionJson.optString("reason", "")
            val statusLabel = if (reason.isNotBlank()) {
                "Step $step: $actionName ($reason)"
            } else {
                "Step $step: $actionName"
            }
            updateStatus(statusLabel)

            val result = service.executeAction(actionJson)
            history.add("Step $step: ${result.summary}")

            if (result.blocked) {
                updateStatus(result.summary)
                return
            }

            if (result.done) {
                updateStatus("Done: ${result.summary}")
                return
            }

            if (step < MAX_STEPS) {
                delay(STEP_DELAY_MS)
            }
        }

        updateStatus("Reached max steps ($MAX_STEPS)")
    }

    private fun normalizeBaseUrl(): String {
        return backendUrlProvider().trim().trimEnd('/')
    }

    private fun transcribeAudio(audioFile: File): String {
        val url = "${normalizeBaseUrl()}/transcribe"
        val fileBody = audioFile.asRequestBody(AUDIO_MEDIA_TYPE)
        val requestBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", audioFile.name, fileBody)
            .build()

        val request = Request.Builder()
            .url(url)
            .post(requestBody)
            .build()

        client.newCall(request).execute().use { response ->
            val bodyString = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}: $bodyString")
            }
            val json = JSONObject(bodyString)
            return json.optString("text", "").trim()
        }
    }

    private fun requestNextAction(
        goal: String,
        uiTree: JSONArray,
        history: List<String>
    ): JSONObject {
        val url = "${normalizeBaseUrl()}/act"
        val payload = JSONObject().apply {
            put("goal", goal)
            put("ui_tree", uiTree)
            put("history", JSONArray(history))
        }

        val request = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        client.newCall(request).execute().use { response ->
            val bodyString = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}: $bodyString")
            }
            return JSONObject(bodyString)
        }
    }

    private suspend fun updateStatus(message: String) {
        withContext(Dispatchers.Main) {
            statusListener(message)
        }
    }
}


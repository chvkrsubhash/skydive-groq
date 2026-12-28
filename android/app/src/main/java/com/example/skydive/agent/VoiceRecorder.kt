package com.example.skydive.agent

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import java.io.File

class VoiceRecorder(private val context: Context) {

    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var isRecording = false

    fun startRecording(): File? {
        if (isRecording) {
            return outputFile
        }

        val file = File(context.cacheDir, "skydive_voice_${System.currentTimeMillis()}.m4a")
        return try {
            val mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }

            mediaRecorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(96000)
                setAudioSamplingRate(16000)
                setOutputFile(file.absolutePath)
                prepare()
                start()
            }

            recorder = mediaRecorder
            outputFile = file
            isRecording = true
            file
        } catch (_: Exception) {
            releaseRecorder()
            if (file.exists()) {
                file.delete()
            }
            outputFile = null
            isRecording = false
            null
        }
    }

    fun stopRecording(): File? {
        if (!isRecording) {
            return null
        }

        val file = outputFile
        val succeeded = try {
            recorder?.stop()
            true
        } catch (_: RuntimeException) {
            false
        } finally {
            releaseRecorder()
            isRecording = false
            outputFile = null
        }

        if (!succeeded || file == null || !file.exists() || file.length() == 0L) {
            file?.delete()
            return null
        }
        return file
    }

    fun cancelRecording() {
        val file = outputFile
        try {
            if (isRecording) {
                recorder?.stop()
            }
        } catch (_: RuntimeException) {
            // Ignore short/invalid recordings when cancelling
        } finally {
            releaseRecorder()
            isRecording = false
            outputFile = null
            file?.delete()
        }
    }

    private fun releaseRecorder() {
        try {
            recorder?.reset()
        } catch (_: Exception) {
            // Ignore reset errors
        }
        try {
            recorder?.release()
        } catch (_: Exception) {
            // Ignore release errors
        }
        recorder = null
    }
}


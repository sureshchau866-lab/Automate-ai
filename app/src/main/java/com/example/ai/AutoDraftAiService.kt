package com.example.ai

import android.graphics.Bitmap
import android.util.Base64
import android.util.Log
import com.example.data.StudioMode
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream

private const val TAG = "AutoDraftAiService"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val IMAGE_TIMEOUT_MS = 60_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

class AutoDraftAiService {

    private val systemInstructionContent = content {
        text(
            "You are AutoDraft Studio Engine, a senior 2D animation director and character designer. " +
                "Respond cleanly, concisely, and ready for production use with clear sections."
        )
    }

    private fun createTextModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = systemInstructionContent
        )

    private val primaryTextModel by lazy {
        createTextModel(modelName = "gemini-4-hydrogen", level = ThinkingLevel.LOW)
    }

    private val fallbackTextModel by lazy {
        createTextModel(modelName = "gemini-3.5-flash-lite", level = ThinkingLevel.MINIMAL)
    }

    private val sceneImageModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-nano-banana-2.1",
            generationConfig = generationConfig {
                responseModalities = listOf(ResponseModality.IMAGE)
            }
        )
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primaryTextModel) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallbackTextModel) }
    }

    suspend fun streamStudioDraft(
        mode: StudioMode,
        artStyle: String,
        prompt: String,
        onChunk: (String) -> Unit
    ): String {
        val structuredPrompt = when (mode) {
            StudioMode.CHARACTER -> """
                Create an AutoDraft 2D Character Sheet in "$artStyle" style for:
                "$prompt"
                Include:
                1. Character Name & Visual Silhouette
                2. Color Palette & Outfit Notes
                3. 4 Key Animation Poses & Facial Expressions
                4. Lip-Sync / Signature Catchphrase
            """.trimIndent()

            StudioMode.STORYBOARD -> """
                Create a 4-Panel AutoDraft Animation Storyboard in "$artStyle" style for:
                "$prompt"
                For each panel include: Shot Framing, Camera Motion, Character Action, and Duration (sec).
            """.trimIndent()

            StudioMode.VOICEOVER -> """
                Write an AutoDraft Voiceover & SFX Script matching "$artStyle" tone for:
                "$prompt"
                Include narrator/character lines with [TIMING], [EMOTION], and [SFX] markers.
            """.trimIndent()

            StudioMode.SCENE -> prompt
        }

        return runWithFallback { model ->
            val accumulated = StringBuilder()
            model.generateContentStream(structuredPrompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    onChunk(accumulated.toString())
                }
            }
            accumulated.toString()
        }
    }

    suspend fun generateSceneBitmap(
        artStyle: String,
        prompt: String
    ): Bitmap? {
        val fullPrompt = "2D $artStyle animation background and keyframe artwork: $prompt. Crisp linework, rich lighting, no text or watermarks."
        return withTimeout(IMAGE_TIMEOUT_MS) {
            val response = sceneImageModel.generateContent(fullPrompt)
            response.candidates.firstOrNull()
                ?.content?.parts?.filterIsInstance<ImagePart>()
                ?.firstOrNull()?.image
        }
    }

    fun encodeThumbnailBase64(bitmap: Bitmap): String? {
        return try {
            val maxDim = 320
            val scale = minOf(
                maxDim.toFloat() / bitmap.width.coerceAtLeast(1),
                maxDim.toFloat() / bitmap.height.coerceAtLeast(1),
                1f
            )
            val targetW = (bitmap.width * scale).toInt().coerceAtLeast(1)
            val targetH = (bitmap.height * scale).toInt().coerceAtLeast(1)
            val scaled = if (scale < 1f) {
                Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
            } else {
                bitmap
            }
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 72, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to compress thumbnail", e)
            null
        }
    }
}

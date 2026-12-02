package com.example.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import com.example.model.ChatMessage
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.GenerateContentResponse
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

private const val TAG = "GeminiAiService"

private const val PRIMARY_TEXT_MODEL = "gemini-3.8-flash"
private const val FALLBACK_TEXT_MODEL = "gemini-3.5-flash-lite"
private const val PRIMARY_IMAGE_MODEL = "gemini-nano-banana-2.1"
private const val FALLBACK_IMAGE_MODEL = "gemini-3.1-flash-lite-image"

class GeminiAiService(private val context: Context) {

    private val systemPromptContent by lazy {
        content {
            text(
                "You are Neon Chat, an advanced, highly knowledgeable, and friendly AI assistant. " +
                "You provide clear, accurate, helpful, and beautifully structured responses covering science, mathematics, " +
                "programming, education, writing, translation, and everyday problem solving. Use Markdown formatting, bullet points, " +
                "and code blocks where appropriate."
            )
        }
    }

    // General purpose Gemini 3.8 Flash model for high-efficiency conversation, coding, science, and reasoning
    private val primaryTextChatModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_TEXT_MODEL,
            systemInstruction = systemPromptContent
        )
    }

    // Supported fallback text/multimodal model when primary model experiences high demand
    private val fallbackTextChatModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_TEXT_MODEL,
            systemInstruction = systemPromptContent
        )
    }

    private val textChatModels: List<Pair<String, GenerativeModel>> by lazy {
        listOf(
            PRIMARY_TEXT_MODEL to primaryTextChatModel,
            FALLBACK_TEXT_MODEL to fallbackTextChatModel
        )
    }

    // Image generating model (gemini-nano-banana-2.1)
    private val primaryImageGenModel: GenerativeModel by lazy {
        val config = generationConfig {
            responseModalities = listOf(ResponseModality.IMAGE)
        }
        Firebase.ai.generativeModel(
            modelName = PRIMARY_IMAGE_MODEL,
            generationConfig = config
        )
    }

    // Supported fallback image model (gemini-3.1-flash-lite-image)
    private val fallbackImageGenModel: GenerativeModel by lazy {
        val config = generationConfig {
            responseModalities = listOf(ResponseModality.IMAGE)
        }
        Firebase.ai.generativeModel(
            modelName = FALLBACK_IMAGE_MODEL,
            generationConfig = config
        )
    }

    private val imageGenModels: List<Pair<String, GenerativeModel>> by lazy {
        listOf(
            PRIMARY_IMAGE_MODEL to primaryImageGenModel,
            FALLBACK_IMAGE_MODEL to fallbackImageGenModel
        )
    }

    /**
     * Streams conversation response from Gemini with multi-turn history,
     * automatic exponential backoff retry, and fallback to another supported Gemini model.
     */
    fun streamChatResponse(
        prompt: String,
        history: List<ChatMessage>,
        attachmentBitmap: Bitmap?,
        enableSearchGrounding: Boolean,
        onStatusUpdate: ((String) -> Unit)? = null
    ): Flow<String> = flow {
        val historyContents = mutableListOf<Content>()

        // Take last 10 messages for context window
        val recentHistory = history.takeLast(10)
        for (msg in recentHistory) {
            val role = if (msg.sender == ChatMessage.SENDER_USER) "user" else "model"
            if (msg.text.isNotBlank()) {
                historyContents.add(content(role) { text(msg.text) })
            }
        }

        val augmentedPrompt = if (enableSearchGrounding) {
            "$prompt\n\n[Instruction: If this query references recent events, facts, or real-time topics, provide up-to-date information and cite key web sources or references where possible.]"
        } else {
            prompt
        }

        val currentInput = content("user") {
            if (attachmentBitmap != null) {
                image(attachmentBitmap)
            }
            text(augmentedPrompt)
        }

        val retryConfig = AiErrorHandler.RetryConfig(
            maxAttemptsPerModel = 2,
            initialDelayMs = 1_200L,
            maxDelayMs = 6_000L
        )

        var lastError: Throwable? = null
        var succeeded = false

        modelLoop@ for ((modelIndex, modelPair) in textChatModels.withIndex()) {
            val (modelName, model) = modelPair
            for (attempt in 0 until retryConfig.maxAttemptsPerModel) {
                var emittedAnyChunk = false
                try {
                    withTimeout(60_000L) {
                        val chat = model.startChat(history = historyContents)
                        chat.sendMessageStream(currentInput).collect { chunk: GenerateContentResponse ->
                            val text = chunk.text
                            if (!text.isNullOrEmpty()) {
                                if (!emittedAnyChunk) {
                                    emittedAnyChunk = true
                                    onStatusUpdate?.invoke("")
                                }
                                emit(text)
                            }
                        }
                    }
                    succeeded = true
                    break@modelLoop
                } catch (e: TimeoutCancellationException) {
                    lastError = e
                    Log.w(TAG, "Stream timeout on $modelName (attempt ${attempt + 1})", e)
                    if (emittedAnyChunk) {
                        throw FriendlyAiException(AiErrorHandler.toUserFriendlyMessage(e), e)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                    Log.w(TAG, "Stream error on $modelName (attempt ${attempt + 1}): ${e.message}", e)
                    if (emittedAnyChunk || !AiErrorHandler.isTransientOrHighDemand(e)) {
                        throw FriendlyAiException(AiErrorHandler.toUserFriendlyMessage(e), e)
                    }
                }

                // Backoff or fallback before next attempt
                val hasMoreAttemptsOnCurrent = attempt + 1 < retryConfig.maxAttemptsPerModel
                val hasFallbackModel = modelIndex + 1 < textChatModels.size
                if (hasMoreAttemptsOnCurrent) {
                    val delayMs = AiErrorHandler.computeBackoffDelayMs(attempt, retryConfig)
                    onStatusUpdate?.invoke("High demand — retrying automatically...")
                    kotlinx.coroutines.delay(delayMs)
                } else if (hasFallbackModel) {
                    onStatusUpdate?.invoke("Switching to backup Gemini model...")
                    kotlinx.coroutines.delay(400L)
                }
            }
        }

        if (!succeeded) {
            val finalError = lastError ?: IllegalStateException("Unable to generate response.")
            throw FriendlyAiException(AiErrorHandler.toUserFriendlyMessage(finalError), finalError)
        }
    }

    /**
     * Generates a realistic image using gemini-nano-banana-2.1 with retry and fallback support.
     */
    suspend fun generateImage(
        prompt: String,
        onStatusUpdate: ((String) -> Unit)? = null
    ): Result<Bitmap> = withContext(Dispatchers.IO) {
        try {
            val bitmap = AiErrorHandler.executeWithRetryAndFallback(
                models = imageGenModels,
                modelLabel = { it.first },
                config = AiErrorHandler.RetryConfig(
                    maxAttemptsPerModel = 2,
                    initialDelayMs = 1_500L,
                    maxDelayMs = 6_000L
                ),
                onStatusUpdate = onStatusUpdate
            ) { (_, model) ->
                val response = withTimeout(60_000L) {
                    model.generateContent(prompt)
                }
                val imagePart = response.candidates.firstOrNull()
                    ?.content?.parts?.filterIsInstance<ImagePart>()
                    ?.firstOrNull()
                imagePart?.image ?: throw IllegalStateException("No image was returned by the image model.")
            }
            Result.success(bitmap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Image generation error", e)
            Result.failure(FriendlyAiException(AiErrorHandler.toUserFriendlyMessage(e), e))
        }
    }

    /**
     * Edits or generates image-to-image using gemini-nano-banana-2.1 with retry and fallback support.
     */
    suspend fun editImage(
        inputBitmap: Bitmap,
        editInstruction: String,
        onStatusUpdate: ((String) -> Unit)? = null
    ): Result<Bitmap> = withContext(Dispatchers.IO) {
        try {
            val bitmap = AiErrorHandler.executeWithRetryAndFallback(
                models = imageGenModels,
                modelLabel = { it.first },
                config = AiErrorHandler.RetryConfig(
                    maxAttemptsPerModel = 2,
                    initialDelayMs = 1_500L,
                    maxDelayMs = 6_000L
                ),
                onStatusUpdate = onStatusUpdate
            ) { (_, model) ->
                val response = withTimeout(60_000L) {
                    model.generateContent(
                        content {
                            image(inputBitmap)
                            text(editInstruction)
                        }
                    )
                }
                val imagePart = response.candidates.firstOrNull()
                    ?.content?.parts?.filterIsInstance<ImagePart>()
                    ?.firstOrNull()
                imagePart?.image ?: throw IllegalStateException("No edited image returned.")
            }
            Result.success(bitmap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Image edit failed", e)
            Result.failure(FriendlyAiException(AiErrorHandler.toUserFriendlyMessage(e), e))
        }
    }

    /**
     * Saves a bitmap to local app storage for persistent chat display and returns the file URI string.
     */
    suspend fun saveImageLocally(bitmap: Bitmap): String = withContext(Dispatchers.IO) {
        val imagesDir = File(context.filesDir, "neon_chat_images")
        if (!imagesDir.exists()) {
            imagesDir.mkdirs()
        }
        val file = File(imagesDir, "img_${UUID.randomUUID()}.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
        }
        Uri.fromFile(file).toString()
    }

    /**
     * Copies an uploaded image Uri to local app storage and scales if necessary to keep under 20MB.
     */
    suspend fun processUploadedImage(uri: Uri): Pair<Bitmap, String> = withContext(Dispatchers.IO) {
        val inputStream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Cannot open image input stream")

        val rawBitmap = BitmapFactory.decodeStream(inputStream)
            ?: throw IllegalArgumentException("Unable to decode image file")

        // Max dimension 2048 to stay under 20MB payload limit
        val maxDim = 2048
        val scaledBitmap = if (rawBitmap.width > maxDim || rawBitmap.height > maxDim) {
            val ratio = rawBitmap.width.toFloat() / rawBitmap.height.toFloat()
            val newWidth = if (ratio > 1) maxDim else (maxDim * ratio).toInt()
            val newHeight = if (ratio > 1) (maxDim / ratio).toInt() else maxDim
            Bitmap.createScaledBitmap(rawBitmap, newWidth, newHeight, true)
        } else {
            rawBitmap
        }

        val localUri = saveImageLocally(scaledBitmap)
        Pair(scaledBitmap, localUri)
    }
}

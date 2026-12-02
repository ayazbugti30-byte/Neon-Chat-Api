package com.example.ui.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.ai.AiErrorHandler
import com.example.ai.GeminiAiService
import com.example.auth.AuthManager
import com.example.auth.AuthState
import com.example.data.ChatRepository
import com.example.model.ChatMessage
import com.example.model.ComposerMode
import com.example.model.Conversation
import com.example.model.PendingAttachment
import com.example.network.NetworkMonitor
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

private const val TAG = "ChatViewModel"

data class ChatUiState(
    val activeConversation: Conversation? = null,
    val conversations: List<Conversation> = emptyList(),
    val messages: List<ChatMessage> = emptyList(),
    val isGenerating: Boolean = false,
    val streamingChunk: String = "",
    val retryStatus: String? = null,
    val errorMessage: String? = null,
    val composerMode: ComposerMode = ComposerMode.CHAT,
    val pendingAttachment: PendingAttachment? = null,
    val isOnline: Boolean = true,
    val searchGroundingEnabled: Boolean = false,
    val currentUser: FirebaseUser? = null,
    val isGuest: Boolean = true,
    val isHistoryDrawerOpen: Boolean = false,
    val previewingImageUrl: String? = null
)

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val authManager = AuthManager(application)
    private val repository = ChatRepository(application)
    private val aiService = GeminiAiService(application)
    private val networkMonitor = NetworkMonitor(application)

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var activeGenerationJob: Job? = null
    private var observeMessagesJob: Job? = null
    private var observeConversationsJob: Job? = null

    init {
        // Monitor connectivity
        viewModelScope.launch {
            networkMonitor.isOnline.collectLatest { online ->
                _uiState.value = _uiState.value.copy(isOnline = online)
            }
        }

        // Monitor Auth state
        viewModelScope.launch {
            authManager.authState.collectLatest { authState ->
                when (authState) {
                    is AuthState.Authenticated -> {
                        _uiState.value = _uiState.value.copy(
                            currentUser = authState.user,
                            isGuest = false
                        )
                        loadConversations(authState.user.uid)
                    }
                    is AuthState.Guest -> {
                        _uiState.value = _uiState.value.copy(
                            currentUser = null,
                            isGuest = true
                        )
                        loadConversations(null)
                    }
                    is AuthState.Error -> {
                        _uiState.value = _uiState.value.copy(
                            errorMessage = authState.message
                        )
                    }
                    AuthState.Loading -> {
                        // Keep current
                    }
                }
            }
        }

        // Silent auto sign-in attempt
        viewModelScope.launch {
            authManager.attemptAutoSignIn()
        }
    }

    private fun loadConversations(userId: String?) {
        observeConversationsJob?.cancel()
        observeConversationsJob = viewModelScope.launch {
            repository.observeConversations(userId).collectLatest { list ->
                _uiState.value = _uiState.value.copy(conversations = list)
                // If no active conversation, pick the first or create a new one
                if (_uiState.value.activeConversation == null) {
                    if (list.isNotEmpty()) {
                        selectConversation(list.first())
                    } else {
                        createNewConversation("New Conversation")
                    }
                }
            }
        }
    }

    fun selectConversation(conversation: Conversation) {
        _uiState.value = _uiState.value.copy(
            activeConversation = conversation,
            isHistoryDrawerOpen = false,
            errorMessage = null
        )
        observeMessages(conversation.id)
    }

    private fun observeMessages(conversationId: String) {
        observeMessagesJob?.cancel()
        observeMessagesJob = viewModelScope.launch {
            val userId = _uiState.value.currentUser?.uid
            repository.observeMessages(userId, conversationId).collectLatest { messages ->
                _uiState.value = _uiState.value.copy(messages = messages)
            }
        }
    }

    fun createNewConversation(initialTitle: String = "New Conversation") {
        viewModelScope.launch {
            val userId = _uiState.value.currentUser?.uid
            val result = repository.createConversation(userId, initialTitle)
            result.onSuccess { conv ->
                selectConversation(conv)
            }.onFailure { e ->
                _uiState.value = _uiState.value.copy(errorMessage = "Failed to create conversation: ${e.message}")
            }
        }
    }

    fun renameConversation(conversationId: String, newTitle: String) {
        viewModelScope.launch {
            val userId = _uiState.value.currentUser?.uid
            repository.renameConversation(userId, conversationId, newTitle)
                .onSuccess {
                    if (_uiState.value.activeConversation?.id == conversationId) {
                        _uiState.value = _uiState.value.copy(
                            activeConversation = _uiState.value.activeConversation?.copy(title = newTitle)
                        )
                    }
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(errorMessage = "Failed to rename: ${e.message}")
                }
        }
    }

    fun deleteConversation(conversationId: String) {
        viewModelScope.launch {
            val userId = _uiState.value.currentUser?.uid
            repository.deleteConversation(userId, conversationId)
                .onSuccess {
                    if (_uiState.value.activeConversation?.id == conversationId) {
                        val remaining = _uiState.value.conversations.filterNot { it.id == conversationId }
                        if (remaining.isNotEmpty()) {
                            selectConversation(remaining.first())
                        } else {
                            createNewConversation()
                        }
                    }
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(errorMessage = "Failed to delete: ${e.message}")
                }
        }
    }

    fun setComposerMode(mode: ComposerMode) {
        _uiState.value = _uiState.value.copy(composerMode = mode)
    }

    fun toggleSearchGrounding() {
        _uiState.value = _uiState.value.copy(
            searchGroundingEnabled = !_uiState.value.searchGroundingEnabled
        )
    }

    fun setHistoryDrawerOpen(isOpen: Boolean) {
        _uiState.value = _uiState.value.copy(isHistoryDrawerOpen = isOpen)
    }

    fun setPreviewingImageUrl(url: String?) {
        _uiState.value = _uiState.value.copy(previewingImageUrl = url)
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(errorMessage = null)
    }

    fun attachImage(uri: Uri) {
        viewModelScope.launch {
            try {
                val (bitmap, localUri) = aiService.processUploadedImage(uri)
                val attachment = PendingAttachment(
                    uri = Uri.parse(localUri),
                    bitmap = bitmap,
                    mimeType = "image/jpeg",
                    fileName = "attachment_${System.currentTimeMillis()}",
                    sizeBytes = bitmap.byteCount.toLong()
                )
                _uiState.value = _uiState.value.copy(pendingAttachment = attachment)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to attach image", e)
                _uiState.value = _uiState.value.copy(errorMessage = "Unable to process selected image: ${e.message}")
            }
        }
    }

    fun removeAttachment() {
        _uiState.value = _uiState.value.copy(pendingAttachment = null)
    }

    fun sendMessage(inputText: String) {
        val trimmed = inputText.trim()
        val attachment = _uiState.value.pendingAttachment
        if (trimmed.isEmpty() && attachment == null) return

        val conv = _uiState.value.activeConversation ?: return
        val userId = _uiState.value.currentUser?.uid
        val mode = _uiState.value.composerMode
        val grounding = _uiState.value.searchGroundingEnabled

        activeGenerationJob?.cancel()
        activeGenerationJob = viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                isGenerating = true,
                streamingChunk = "",
                retryStatus = null,
                errorMessage = null
            )

            // 1. Determine message type
            val messageType = when {
                mode == ComposerMode.IMAGE_GEN -> ChatMessage.TYPE_IMAGE_GEN
                attachment != null -> ChatMessage.TYPE_PHOTO_QA
                else -> ChatMessage.TYPE_TEXT
            }

            // 2. Save user message
            val userMsg = ChatMessage(
                id = UUID.randomUUID().toString(),
                conversationId = conv.id,
                sender = ChatMessage.SENDER_USER,
                text = trimmed,
                messageType = messageType,
                imageUrl = attachment?.uri?.toString()
            )
            repository.saveMessage(userId, conv.id, userMsg)

            // Auto-title conversation if default
            if (conv.title == "New Conversation" && trimmed.isNotEmpty()) {
                val autoTitle = if (trimmed.length > 30) trimmed.take(30) + "..." else trimmed
                renameConversation(conv.id, autoTitle)
            }

            // Clear input attachment
            _uiState.value = _uiState.value.copy(pendingAttachment = null)

            // 3. Dispatch to appropriate AI capability
            if (mode == ComposerMode.IMAGE_GEN) {
                // Feature 3: Image Generation with gemini-nano-banana-2.1 and fallback support
                val promptText = trimmed.ifBlank { "A stunning neon cyberpunk cityscape at sunset" }
                val onStatus: (String) -> Unit = { status ->
                    _uiState.value = _uiState.value.copy(retryStatus = status.ifBlank { null })
                }
                val imageResult = if (attachment != null) {
                    aiService.editImage(attachment.bitmap, promptText, onStatus)
                } else {
                    aiService.generateImage(promptText, onStatus)
                }

                imageResult.onSuccess { bitmap ->
                    val savedUri = aiService.saveImageLocally(bitmap)
                    val modelMsg = ChatMessage(
                        id = UUID.randomUUID().toString(),
                        conversationId = conv.id,
                        sender = ChatMessage.SENDER_MODEL,
                        text = "Generated image for: \"$promptText\"",
                        messageType = ChatMessage.TYPE_IMAGE_GEN,
                        imageUrl = savedUri
                    )
                    repository.saveMessage(userId, conv.id, modelMsg)
                    _uiState.value = _uiState.value.copy(isGenerating = false, streamingChunk = "", retryStatus = null)
                }.onFailure { err ->
                    _uiState.value = _uiState.value.copy(
                        isGenerating = false,
                        streamingChunk = "",
                        retryStatus = null,
                        errorMessage = AiErrorHandler.toUserFriendlyMessage(err)
                    )
                }
            } else {
                // Feature 1 & 4: Multi-turn streaming chat & photo QA with gemini-3.8-flash and fallback support
                val accumulated = StringBuilder()
                try {
                    val history = _uiState.value.messages
                    aiService.streamChatResponse(
                        prompt = trimmed,
                        history = history,
                        attachmentBitmap = attachment?.bitmap,
                        enableSearchGrounding = grounding,
                        onStatusUpdate = { status ->
                            _uiState.value = _uiState.value.copy(retryStatus = status.ifBlank { null })
                        }
                    ).collect { chunk ->
                        accumulated.append(chunk)
                        _uiState.value = _uiState.value.copy(streamingChunk = accumulated.toString())
                    }

                    val finalResponseText = accumulated.toString()
                    if (finalResponseText.isNotBlank()) {
                        val modelMsg = ChatMessage(
                            id = UUID.randomUUID().toString(),
                            conversationId = conv.id,
                            sender = ChatMessage.SENDER_MODEL,
                            text = finalResponseText,
                            messageType = messageType,
                            groundingSources = if (grounding) "[Grounding active]" else null
                        )
                        repository.saveMessage(userId, conv.id, modelMsg)
                    }
                    _uiState.value = _uiState.value.copy(isGenerating = false, streamingChunk = "", retryStatus = null)
                } catch (e: CancellationException) {
                    // User pressed stop - save what we accumulated if any
                    val partialText = accumulated.toString()
                    if (partialText.isNotBlank()) {
                        val modelMsg = ChatMessage(
                            id = UUID.randomUUID().toString(),
                            conversationId = conv.id,
                            sender = ChatMessage.SENDER_MODEL,
                            text = "$partialText [stopped]",
                            messageType = messageType
                        )
                        repository.saveMessage(userId, conv.id, modelMsg)
                    }
                    _uiState.value = _uiState.value.copy(isGenerating = false, streamingChunk = "", retryStatus = null)
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Chat generation failed", e)
                    _uiState.value = _uiState.value.copy(
                        isGenerating = false,
                        streamingChunk = "",
                        retryStatus = null,
                        errorMessage = AiErrorHandler.toUserFriendlyMessage(e)
                    )
                }
            }
        }
    }

    fun stopGeneration() {
        activeGenerationJob?.cancel()
        _uiState.value = _uiState.value.copy(isGenerating = false, streamingChunk = "", retryStatus = null)
    }

    fun regenerateLastMessage() {
        val lastUserMsg = _uiState.value.messages.lastOrNull { it.sender == ChatMessage.SENDER_USER } ?: return
        sendMessage(lastUserMsg.text)
    }

    fun updateMessageFeedback(messageId: String, isLiked: Boolean?, isDisliked: Boolean?) {
        viewModelScope.launch {
            val conv = _uiState.value.activeConversation ?: return@launch
            val userId = _uiState.value.currentUser?.uid
            repository.updateMessageFeedback(userId, conv.id, messageId, isLiked, isDisliked)
        }
    }

    fun signInWithGoogle() {
        viewModelScope.launch {
            authManager.signInWithGoogle()
                .onFailure { e ->
                    Log.w(TAG, "Sign in result failed", e)
                }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            authManager.signOut()
        }
    }

    fun continueAsGuest() {
        authManager.continueAsGuest()
    }
}

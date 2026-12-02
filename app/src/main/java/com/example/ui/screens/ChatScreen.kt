package com.example.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.model.ComposerMode
import com.example.ui.components.AccountDialog
import com.example.ui.components.ChatInputBar
import com.example.ui.components.ChatMessageItem
import com.example.ui.components.ChatTopBar
import com.example.ui.components.HistoryDrawerContent
import com.example.ui.components.ImagePreviewDialog
import com.example.ui.components.StreamingMessageItem
import com.example.ui.components.saveImageToMediaStore
import com.example.ui.theme.BackgroundLight
import com.example.ui.theme.BorderLight
import com.example.ui.theme.NeonCyan
import com.example.ui.theme.NeonPink
import com.example.ui.theme.NeonPurple
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.viewmodel.ChatViewModel
import kotlinx.coroutines.launch

@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    var showAccountDialog by remember { mutableStateOf(false) }

    // Sync drawer open state
    LaunchedEffect(uiState.isHistoryDrawerOpen) {
        if (uiState.isHistoryDrawerOpen) {
            drawerState.open()
        } else {
            drawerState.close()
        }
    }

    LaunchedEffect(drawerState.isOpen) {
        if (!drawerState.isOpen && uiState.isHistoryDrawerOpen) {
            viewModel.setHistoryDrawerOpen(false)
        }
    }

    // Handle back button for drawer
    BackHandler(enabled = drawerState.isOpen) {
        scope.launch { drawerState.close() }
        viewModel.setHistoryDrawerOpen(false)
    }

    // Auto-scroll on new message or streaming token
    LaunchedEffect(uiState.messages.size, uiState.streamingChunk) {
        if (uiState.messages.isNotEmpty() || uiState.isGenerating) {
            val targetIndex = (uiState.messages.size + if (uiState.isGenerating) 1 else 0) - 1
            if (targetIndex >= 0) {
                listState.animateScrollToItem(targetIndex)
            }
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            HistoryDrawerContent(
                conversations = uiState.conversations,
                activeConversation = uiState.activeConversation,
                currentUser = uiState.currentUser,
                isGuest = uiState.isGuest,
                onSelectConversation = { conv ->
                    viewModel.selectConversation(conv)
                    scope.launch { drawerState.close() }
                },
                onNewChat = {
                    viewModel.createNewConversation()
                    scope.launch { drawerState.close() }
                },
                onRenameConversation = { id, title ->
                    viewModel.renameConversation(id, title)
                },
                onDeleteConversation = { id ->
                    viewModel.deleteConversation(id)
                },
                onSignInWithGoogle = {
                    viewModel.signInWithGoogle()
                },
                onSignOut = {
                    viewModel.signOut()
                }
            )
        }
    ) {
        Scaffold(
            topBar = {
                ChatTopBar(
                    activeConversation = uiState.activeConversation,
                    isOnline = uiState.isOnline,
                    searchGroundingEnabled = uiState.searchGroundingEnabled,
                    currentUser = uiState.currentUser,
                    onOpenDrawer = {
                        viewModel.setHistoryDrawerOpen(true)
                    },
                    onNewChat = {
                        viewModel.createNewConversation()
                    },
                    onToggleGrounding = {
                        viewModel.toggleSearchGrounding()
                    },
                    onAccountClick = {
                        showAccountDialog = true
                    }
                )
            },
            bottomBar = {
                ChatInputBar(
                    isGenerating = uiState.isGenerating,
                    composerMode = uiState.composerMode,
                    pendingAttachment = uiState.pendingAttachment,
                    onSendMessage = { prompt ->
                        viewModel.sendMessage(prompt)
                    },
                    onStopGeneration = {
                        viewModel.stopGeneration()
                    },
                    onModeChange = { mode ->
                        viewModel.setComposerMode(mode)
                    },
                    onImageSelected = { uri ->
                        viewModel.attachImage(uri)
                    },
                    onRemoveAttachment = {
                        viewModel.removeAttachment()
                    },
                    modifier = Modifier.imePadding()
                )
            },
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            containerColor = BackgroundLight,
            modifier = modifier.fillMaxSize()
        ) { paddingValues ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color(0xFFFBFBFE),
                                Color(0xFFFFF7F9),
                                Color(0xFFF5FAFF)
                            )
                        )
                    )
            ) {
                if (uiState.messages.isEmpty() && !uiState.isGenerating) {
                    // Empty conversation greeting & starter prompts
                    ConversationStarterGreeting(
                        onSelectPrompt = { prompt, isImage ->
                            if (isImage) {
                                viewModel.setComposerMode(ComposerMode.IMAGE_GEN)
                            } else {
                                viewModel.setComposerMode(ComposerMode.CHAT)
                            }
                            viewModel.sendMessage(prompt)
                        }
                    )
                } else {
                    // Messages list
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(top = 10.dp, bottom = 16.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("chat_messages_list")
                    ) {
                        items(uiState.messages, key = { it.id }) { msg ->
                            ChatMessageItem(
                                message = msg,
                                onRegenerate = {
                                    viewModel.regenerateLastMessage()
                                },
                                onFeedback = { isLiked, isDisliked ->
                                    viewModel.updateMessageFeedback(msg.id, isLiked, isDisliked)
                                },
                                onPreviewImage = { url ->
                                    viewModel.setPreviewingImageUrl(url)
                                },
                                onSaveImage = { url ->
                                    scope.launch {
                                        val saved = saveImageToMediaStore(context, url)
                                        if (saved) {
                                            Toast.makeText(context, "Saved to Pictures!", Toast.LENGTH_SHORT).show()
                                        } else {
                                            Toast.makeText(context, "Failed to save image", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            )
                        }

                        // Streaming response bubble
                        if (uiState.isGenerating) {
                            item(key = "streaming_bubble") {
                                StreamingMessageItem(
                                    streamingChunk = uiState.streamingChunk,
                                    composerMode = uiState.composerMode,
                                    retryStatus = uiState.retryStatus,
                                    onStop = { viewModel.stopGeneration() }
                                )
                            }
                        }
                    }
                }

                // Clean user-friendly notice card
                AnimatedVisibility(
                    visible = uiState.errorMessage != null,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    uiState.errorMessage?.let { friendlyText ->
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = androidx.compose.foundation.BorderStroke(1.dp, BorderLight),
                            shadowElevation = 4.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("friendly_error_card")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Info,
                                    contentDescription = "Notice",
                                    tint = NeonCyan,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = friendlyText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextPrimary,
                                    modifier = Modifier.weight(1f)
                                )
                                if (uiState.messages.any { it.isUser } && !uiState.isGenerating) {
                                    TextButton(
                                        onClick = {
                                            viewModel.clearError()
                                            viewModel.regenerateLastMessage()
                                        },
                                        modifier = Modifier.testTag("error_retry_button")
                                    ) {
                                        Text(
                                            text = "Retry",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = NeonPink,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { viewModel.clearError() },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Dismiss notice",
                                        tint = TextSecondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Image fullscreen preview modal
    ImagePreviewDialog(
        imageUrl = uiState.previewingImageUrl,
        onDismiss = { viewModel.setPreviewingImageUrl(null) }
    )

    // Account modal dialog
    if (showAccountDialog) {
        AccountDialog(
            currentUser = uiState.currentUser,
            isGuest = uiState.isGuest,
            onDismiss = { showAccountDialog = false },
            onSignInWithGoogle = {
                viewModel.signInWithGoogle()
            },
            onSignOut = {
                viewModel.signOut()
            }
        )
    }
}

@Composable
fun ConversationStarterGreeting(
    onSelectPrompt: (prompt: String, isImage: Boolean) -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp)
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(Color(0xFFFFF1F4))
                .border(2.dp, Color(0xFFFFCCD6), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_neon_chat_logo),
                contentDescription = "Neon Chat Logo",
                modifier = Modifier.size(52.dp)
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = "Neon Chat",
            style = MaterialTheme.typography.headlineMedium.copy(
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp
            ),
            color = TextPrimary
        )

        Text(
            text = "AI Chat Assistant & Image Generator\npowered by Google Gemini",
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp)
        )

        Spacer(modifier = Modifier.height(28.dp))

        Text(
            text = "Suggested Prompts",
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = TextSecondary
        )

        Spacer(modifier = Modifier.height(12.dp))

        // Suggested prompts cards
        val suggestions = listOf(
            Triple("Explain quantum computing in simple terms", Icons.Default.Science, false),
            Triple("Create a neon cyberpunk sunset digital artwork", Icons.Default.Palette, true),
            Triple("Write a clean Kotlin Jetpack Compose sample", Icons.Default.Code, false),
            Triple("What are the latest discoveries in space exploration?", Icons.Default.AutoAwesome, false)
        )

        suggestions.forEach { (prompt, icon, isImage) ->
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderLight),
                shadowElevation = 1.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .clickable { onSelectPrompt(prompt, isImage) }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (isImage) NeonPink else NeonCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = prompt,
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

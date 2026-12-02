package com.example.data

import android.content.Context
import android.util.Log
import com.example.model.ChatMessage
import com.example.model.Conversation
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot.ServerTimestampBehavior
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.util.UUID

private const val TAG = "ChatRepository"

class ChatRepository(private val context: Context) {

    private val firestore: FirebaseFirestore by lazy {
        val resId = context.resources.getIdentifier("firestore_database_id", "string", context.packageName)
        val databaseId = if (resId != 0) context.getString(resId) else "ai-studio-android-neonchat-412d1274-424c-48e0-b10f-af279536e501"
        FirebaseFirestore.getInstance(databaseId)
    }

    // Guest Mode in-memory storage
    private val guestConversations = MutableStateFlow<List<Conversation>>(emptyList())
    private val guestMessages = MutableStateFlow<Map<String, List<ChatMessage>>>(emptyMap())

    // --- CONVERSATION OPERATIONS ---

    fun observeConversations(userId: String?): Flow<List<Conversation>> {
        if (userId.isNullOrBlank()) {
            return guestConversations
        }

        return callbackFlow {
            val collectionRef = firestore.collection("users")
                .document(userId)
                .collection("conversations")
                .orderBy("updatedAt", Query.Direction.DESCENDING)

            val registration = collectionRef.addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e(TAG, "Error observing conversations", error)
                    close(error)
                    return@addSnapshotListener
                }
                val conversations = snapshot?.documents?.mapNotNull { doc ->
                    doc.toObject(Conversation::class.java, ServerTimestampBehavior.ESTIMATE)
                } ?: emptyList()
                trySend(conversations)
            }

            awaitClose {
                registration.remove()
            }
        }
    }

    suspend fun createConversation(userId: String?, title: String): Result<Conversation> {
        val convId = UUID.randomUUID().toString()
        val now = Timestamp.now()

        if (userId.isNullOrBlank()) {
            val conv = Conversation(
                id = convId,
                userId = "guest",
                title = title.ifBlank { "New Conversation" },
                messageCount = 0,
                createdAt = now,
                updatedAt = now
            )
            guestConversations.value = listOf(conv) + guestConversations.value
            return Result.success(conv)
        }

        return try {
            val docRef = firestore.collection("users")
                .document(userId)
                .collection("conversations")
                .document(convId)

            val payload = hashMapOf<String, Any>(
                "userId" to userId,
                "title" to title.ifBlank { "New Conversation" },
                "messageCount" to 0,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )

            docRef.set(payload).await()
            val createdConv = Conversation(
                id = convId,
                userId = userId,
                title = title.ifBlank { "New Conversation" },
                messageCount = 0,
                createdAt = now,
                updatedAt = now
            )
            Result.success(createdConv)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create conversation", e)
            Result.failure(e)
        }
    }

    suspend fun renameConversation(userId: String?, conversationId: String, newTitle: String): Result<Unit> {
        if (userId.isNullOrBlank()) {
            guestConversations.value = guestConversations.value.map {
                if (it.id == conversationId) it.copy(title = newTitle, updatedAt = Timestamp.now()) else it
            }
            return Result.success(Unit)
        }

        return try {
            firestore.collection("users")
                .document(userId)
                .collection("conversations")
                .document(conversationId)
                .update(
                    mapOf(
                        "title" to newTitle,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to rename conversation", e)
            Result.failure(e)
        }
    }

    suspend fun deleteConversation(userId: String?, conversationId: String): Result<Unit> {
        if (userId.isNullOrBlank()) {
            guestConversations.value = guestConversations.value.filterNot { it.id == conversationId }
            guestMessages.value = guestMessages.value - conversationId
            return Result.success(Unit)
        }

        return try {
            firestore.collection("users")
                .document(userId)
                .collection("conversations")
                .document(conversationId)
                .delete()
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete conversation", e)
            Result.failure(e)
        }
    }

    // --- MESSAGE OPERATIONS ---

    fun observeMessages(userId: String?, conversationId: String): Flow<List<ChatMessage>> {
        if (userId.isNullOrBlank()) {
            return guestMessages.map { map -> map[conversationId] ?: emptyList() }
        }

        return callbackFlow {
            val collectionRef = firestore.collection("users")
                .document(userId)
                .collection("conversations")
                .document(conversationId)
                .collection("messages")
                .orderBy("createdAt", Query.Direction.ASCENDING)

            val registration = collectionRef.addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e(TAG, "Error observing messages", error)
                    close(error)
                    return@addSnapshotListener
                }
                val messages = snapshot?.documents?.mapNotNull { doc ->
                    doc.toObject(ChatMessage::class.java, ServerTimestampBehavior.ESTIMATE)
                } ?: emptyList()
                trySend(messages)
            }

            awaitClose {
                registration.remove()
            }
        }
    }

    suspend fun saveMessage(
        userId: String?,
        conversationId: String,
        message: ChatMessage
    ): Result<ChatMessage> {
        val messageId = message.id.ifBlank { UUID.randomUUID().toString() }
        val now = Timestamp.now()
        val finalMessage = message.copy(id = messageId, conversationId = conversationId, createdAt = now)

        if (userId.isNullOrBlank()) {
            val currentList = guestMessages.value[conversationId] ?: emptyList()
            guestMessages.value = guestMessages.value + (conversationId to (currentList + finalMessage))
            // Update messageCount in guest conversation
            guestConversations.value = guestConversations.value.map {
                if (it.id == conversationId) it.copy(messageCount = it.messageCount + 1, updatedAt = now) else it
            }
            return Result.success(finalMessage)
        }

        return try {
            val docRef = firestore.collection("users")
                .document(userId)
                .collection("conversations")
                .document(conversationId)
                .collection("messages")
                .document(messageId)

            val payload = hashMapOf<String, Any?>(
                "conversationId" to conversationId,
                "sender" to message.sender,
                "text" to message.text,
                "messageType" to message.messageType,
                "imageUrl" to message.imageUrl,
                "isLiked" to message.isLiked,
                "isDisliked" to message.isDisliked,
                "groundingSources" to message.groundingSources,
                "createdAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }

            docRef.set(payload).await()

            // Update conversation updatedAt & messageCount
            firestore.collection("users")
                .document(userId)
                .collection("conversations")
                .document(conversationId)
                .update(
                    mapOf(
                        "messageCount" to FieldValue.increment(1),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()

            Result.success(finalMessage)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save message", e)
            Result.failure(e)
        }
    }

    suspend fun updateMessageFeedback(
        userId: String?,
        conversationId: String,
        messageId: String,
        isLiked: Boolean?,
        isDisliked: Boolean?
    ): Result<Unit> {
        if (userId.isNullOrBlank()) {
            val list = guestMessages.value[conversationId] ?: emptyList()
            guestMessages.value = guestMessages.value + (conversationId to list.map {
                if (it.id == messageId) it.copy(isLiked = isLiked, isDisliked = isDisliked) else it
            })
            return Result.success(Unit)
        }

        return try {
            val updates = hashMapOf<String, Any?>()
            if (isLiked != null) updates["isLiked"] = isLiked
            if (isDisliked != null) updates["isDisliked"] = isDisliked

            firestore.collection("users")
                .document(userId)
                .collection("conversations")
                .document(conversationId)
                .collection("messages")
                .document(messageId)
                .update(updates)
                .await()

            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update feedback", e)
            Result.failure(e)
        }
    }
}

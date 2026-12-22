package com.streamify.app.data

data class ChatReactionIntent(val revision: String, val emoji: String?, val acknowledged: Boolean = false)

/** Client-only presentation state. A server echo shares the preallocated ID,
 * and overrides remain until that echo confirms the last requested value. */
fun visibleChatMessages(remote: List<ChatMessage>, outbox: Map<String, ChatMessage>, reactions: Map<String, ChatReactionIntent>, user: String?): List<ChatMessage> {
    val ids = remote.map { it.id }.toSet()
    return (remote.map { item -> outbox[item.id]?.let { item.copy(pending = it.pending, deliveryError = it.deliveryError) } ?: item } +
        outbox.values.filter { it.id !in ids }).map { item ->
        val intent = reactions[item.id] ?: return@map item
        val uid = user ?: "local-self"
        item.copy(votes = if (intent.emoji == null) item.votes - uid else item.votes + (uid to intent.emoji))
    }
}

package com.streamify.app.data

import org.junit.Assert.*
import org.junit.Test

class ChatOptimismTest {
    private val message = ChatMessage("id", "Go team!", "Maya", "me", 1234L, ChatReply("quote", "Alex", "Nice shot"))

    @Test fun pendingMessageAppearsImmediatelyAndSharesItsServerID() {
        val local = message.copy(pending = true)
        val outbox = mapOf(message.id to local)
        assertEquals(listOf(local), visibleChatMessages(emptyList(), outbox, emptyMap(), "me"))
        val echoed = visibleChatMessages(listOf(message), outbox, emptyMap(), "me")
        assertEquals(1, echoed.size)
        assertTrue(echoed.single().pending)
        assertEquals(message.reply, echoed.single().reply)
        val failed = local.copy(pending = false, deliveryError = "Try again")
        assertEquals("Try again", visibleChatMessages(emptyList(), mapOf(message.id to failed), emptyMap(), "me").single().deliveryError)
    }

    @Test fun reactionIsVisibleBeforeAcknowledgementAndPreservesOtherUsers() {
        val original = message.copy(votes = mapOf("other" to "🔥"))
        val intent = mapOf(message.id to ChatReactionIntent("first", "❤️"))
        val visible = visibleChatMessages(listOf(original), emptyMap(), intent, "me").single()
        assertEquals(mapOf("other" to "🔥", "me" to "❤️"), visible.votes)
        assertEquals(original.votes, visibleChatMessages(listOf(original), emptyMap(), emptyMap(), "me").single().votes)
    }

    @Test fun latestReactionIncludingRemovalOverridesAnOlderServerEcho() {
        val oldEcho = message.copy(votes = mapOf("me" to "🔥", "other" to "👍"))
        val latest = mapOf(message.id to ChatReactionIntent("newest", "❤️", acknowledged = true))
        assertEquals("❤️", visibleChatMessages(listOf(oldEcho), emptyMap(), latest, "me").single().votes["me"])
        val removal = mapOf(message.id to ChatReactionIntent("remove", null, acknowledged = true))
        assertEquals(mapOf("other" to "👍"), visibleChatMessages(listOf(oldEcho), emptyMap(), removal, "me").single().votes)
    }
}

package com.streamify.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddReaction
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PeopleOutline
import androidx.compose.material.icons.rounded.Reply
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.streamify.app.Destination
import com.streamify.app.StreamifyViewModel
import com.streamify.app.data.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

@Composable
fun LiveChat(game: Game, vm: StreamifyViewModel) {
    LiveChatRoom(chatRoomId(game), vm.accounts, displayTitle = "${game.away.abbreviation.ifBlank { game.away.name }} vs ${game.home.abbreviation.ifBlank { game.home.name }}") { vm.navigate(Destination.Account) }
}

/** The existing room/auth lifecycle stays outside the presentational chat UI. */
@Composable
fun LiveChatRoom(room: String, accounts: AccountRepository, modifier: Modifier = Modifier, expanded: Boolean = false, focusComposer: Boolean = false, displayTitle: String? = null, onSignIn: () -> Unit) {
    var user by remember { mutableStateOf(accounts.auth.currentUser?.uid) }
    DisposableEffect(accounts.auth) {
        val listener = com.google.firebase.auth.FirebaseAuth.AuthStateListener { user = it.currentUser?.uid }
        accounts.auth.addAuthStateListener(listener)
        onDispose { accounts.auth.removeAuthStateListener(listener) }
    }
    val repo = remember(accounts) { LiveChatRepository(accounts.auth, accounts.db) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var state by remember(room) { mutableStateOf(ChatState()) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(room, user, retry, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            state = state.copy(loading = state.messages.isEmpty(), error = null)
            repo.messages(room).collect { update ->
                state = if (update.error != null && update.messages.isEmpty()) update.copy(messages = state.messages) else update
            }
        }
    }
    key(room) {
        LiveChatContent(displayTitle ?: room.replace("-", " vs "), state, user, modifier, expanded, focusComposer,
            onRetry = { retry++ }, onSend = { id, text, reply -> repo.send(room, text, reply, id) },
            senderName = accounts.auth.currentUser?.displayName?.takeIf { it.isNotBlank() } ?: user?.let { "Guest ${it.takeLast(4)}" } ?: "Guest",
            onReact = { id, emoji -> repo.react(room, id, emoji) })
    }
}

/** Callback-only content lets local fixtures exercise every interaction without an account or network. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LiveChatContent(
    title: String,
    state: ChatState,
    user: String?,
    modifier: Modifier = Modifier,
    expanded: Boolean = false,
    focusComposer: Boolean = false,
    onRetry: () -> Unit,
    onSend: suspend (String, String, ChatMessage?) -> Unit,
    onReact: suspend (String, String?) -> Unit,
    senderName: String = "You"
) {
    val scope = rememberCoroutineScope()
    val inputFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var requestedInitialFocus by remember { mutableStateOf(false) }
    LaunchedEffect(focusComposer, windowFocused) {
        if (focusComposer && windowFocused && !requestedInitialFocus) {
            inputFocus.requestFocus()
            keyboard?.show()
            requestedInitialFocus = true
        }
    }
    val focus = LocalFocusManager.current
    val list = rememberLazyListState()
    var message by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reply by remember { mutableStateOf<ChatMessage?>(null) }
    var highlighted by remember { mutableStateOf<String?>(null) }
    var hasPositioned by remember { mutableStateOf(false) }
    var outbox by remember { mutableStateOf<Map<String, ChatMessage>>(emptyMap()) }
    var reactionIntents by remember { mutableStateOf<Map<String, ChatReactionIntent>>(emptyMap()) }
    val reacting = remember { mutableSetOf<String>() }
    val messages = visibleChatMessages(state.messages, outbox, reactionIntents, user)
    LaunchedEffect(state.messages, outbox, reactionIntents, user) {
        val known = state.messages.associateBy { it.id }
        outbox = outbox.filter { (id, local) -> local.pending || known[id] == null || known[id]?.pending == true }
        reactionIntents = reactionIntents.filter { (id, intent) ->
            val confirmed = known[id]?.takeUnless { it.pending }
            !intent.acknowledged || confirmed == null || confirmed.votes[user ?: "local-self"] != intent.emoji
        }
    }
    fun sendPost(post: ChatMessage) {
        if (sending) return
        sending = true; error = null
        outbox = outbox + (post.id to post.copy(pending = true, deliveryError = null))
        scope.launch {
            try {
                val quote = post.reply?.let { ChatMessage(it.id, it.message, it.sender, "", 0) }
                onSend(post.id, post.message, quote)
                outbox = outbox + (post.id to post.copy(pending = false, deliveryError = null))
            } catch (failure: Exception) {
                coroutineContext.ensureActive()
                outbox = outbox + (post.id to post.copy(pending = false, deliveryError = failure.localizedMessage ?: "Couldn’t send this message."))
            } finally { sending = false }
        }
    }
    val ink = MaterialTheme.colorScheme.onSurface
    val secondary = ink.copy(alpha = .58f)
    LaunchedEffect(messages.lastOrNull()?.id) {
        if (messages.isNotEmpty()) {
            val nearBottom = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= messages.lastIndex - 2 } ?: true
            if (!hasPositioned || nearBottom || messages.last().uid == user) {
                list.animateScrollToItem(messages.lastIndex)
                hasPositioned = true
            }
        }
    }
    fun react(item: ChatMessage, emoji: String) {
        if (item.pending || item.deliveryError != null) return
        error = null
        val intent = reactionIntents[item.id]
        val selected = if (intent != null) intent.emoji else item.votes[user ?: "local-self"]
        val desired = if (selected == emoji) null else emoji
        reactionIntents = reactionIntents + (item.id to ChatReactionIntent(java.util.UUID.randomUUID().toString(), desired))
        if (!reacting.add(item.id)) return
        scope.launch {
            try {
                while (true) {
                    val intent = reactionIntents[item.id]?.takeUnless { it.acknowledged } ?: break
                    try {
                        onReact(item.id, intent.emoji)
                        if (reactionIntents[item.id]?.revision == intent.revision) {
                            reactionIntents = reactionIntents + (item.id to intent.copy(acknowledged = true)); break
                        }
                    } catch (failure: Exception) {
                        coroutineContext.ensureActive()
                        if (reactionIntents[item.id]?.revision == intent.revision) {
                            reactionIntents = reactionIntents - item.id; error = failure.localizedMessage; break
                        }
                    }
                }
            } finally { reacting.remove(item.id) }
        }
    }
    fun jumpTo(id: String) {
        keyboard?.hide()
        focus.clearFocus()
        val index = messages.indexOfFirst { it.id == id }
        if (index < 0) { error = "The original message is no longer in this conversation."; return }
        scope.launch {
            list.animateScrollToItem(index)
            highlighted = id
            delay(1400)
            if (highlighted == id) highlighted = null
        }
    }
    BoxWithConstraints(modifier.fillMaxWidth().then(if (expanded) Modifier.fillMaxHeight() else Modifier)) {
    // The presentation already has a close/title bar. In a short keyboard viewport,
    // keep the composer and conversation available instead of repeating that header.
    val compact = expanded && maxHeight < 240.dp
    val singleLineViewport = expanded && maxHeight < 120.dp
    Column(Modifier.fillMaxWidth().then(if (expanded) Modifier.fillMaxHeight() else Modifier).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp)) {
        if (!compact) Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text("Live conversation", color = secondary, style = MaterialTheme.typography.labelSmall)
            }
            Text("Public", style = MaterialTheme.typography.labelSmall, color = secondary)
        }
        state.error?.let { issue ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(ink.copy(alpha = .045f)).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(issue, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = secondary)
                TextButton(onClick = hapticClick(onRetry)) { Text("Retry", color = ink) }
            }
        }
        LazyColumn(state = list,
            modifier = Modifier.fillMaxWidth().then(if (expanded) Modifier.weight(1f) else Modifier.heightIn(min = 180.dp, max = 360.dp)),
            contentPadding = PaddingValues(top = 10.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(messages, key = { it.id }) { item ->
                ChatMessageRow(item, own = item.uid == user, user = user, highlighted = highlighted == item.id,
                    onMention = { message = message.trimEnd() + " @${item.handle()} "; inputFocus.requestFocus(); keyboard?.show() },
                    onReply = { reply = item; inputFocus.requestFocus(); keyboard?.show() }, onReact = { react(item, it) }, onQuote = ::jumpTo,
                    onOpenActions = { focus.clearFocus(); keyboard?.hide() }, onRetrySend = { sendPost(item) })
            }
            if (messages.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(vertical = 34.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Surface(shape = CircleShape, color = ink.copy(alpha = .05f)) {
                        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            if (state.loading) CircularProgressIndicator(Modifier.size(20.dp), color = secondary, strokeWidth = 2.dp)
                            else Icon(Icons.Rounded.ChatBubbleOutline, null, Modifier.size(22.dp), tint = secondary)
                        }
                    }
                    Text(if (state.loading) "Joining the conversation…" else if (state.error != null) "Chat is taking a moment" else "Start the conversation",
                        style = MaterialTheme.typography.titleSmall, color = ink)
                    Text(if (state.loading) "Messages will appear here." else if (state.error != null) "Your draft stays here while you retry." else "Say hello to other fans watching.",
                        style = MaterialTheme.typography.bodySmall, color = secondary)
                }
            }
        }
        Surface(shape = RoundedCornerShape(22.dp), color = ink.copy(alpha = .035f), border = BorderStroke(1.dp, ink.copy(alpha = .12f))) {
            Column(Modifier.padding(6.dp)) {
                AnimatedVisibility(reply != null, enter = expandVertically(tween(180)) + fadeIn(tween(160)), exit = shrinkVertically(tween(180)) + fadeOut(tween(120))) {
                    reply?.let { quoted ->
                        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 2.dp, top = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            ChatQuote(quoted.sender, quoted.message, Modifier.weight(1f), prefix = "Replying to ")
                            IconButton(onClick = hapticClick { reply = null }, modifier = Modifier.size(40.dp)) { Icon(Icons.Rounded.Close, "Cancel reply", Modifier.size(18.dp), tint = secondary) }
                        }
                    }
                }
                val mention = Regex("(?:^|\\s)@([A-Za-z0-9_]*)$").find(message)
                if (mention != null) {
                    messages.distinctBy { it.uid }.filter { it.handle().startsWith(mention.groupValues[1], ignoreCase = true) }.take(4).forEach { person ->
                        Text("@${person.handle()}", Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = hapticClick {
                            message = message.substring(0, message.lastIndexOf('@')) + "@${person.handle()} "
                        }).padding(horizontal = 12.dp, vertical = 10.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BasicTextField(message, { message = it.take(1000) },
                        modifier = Modifier.weight(1f).heightIn(min = 44.dp).padding(horizontal = 12.dp, vertical = if (compact) 8.dp else 12.dp).focusRequester(inputFocus).semantics { contentDescription = "Message" },
                        maxLines = if (singleLineViewport) 1 else if (compact) 2 else 4, textStyle = MaterialTheme.typography.bodyMedium.copy(color = ink), cursorBrush = SolidColor(ink),
                        decorationBox = { input -> Box { if (message.isEmpty()) Text("Message the fans…", color = secondary, style = MaterialTheme.typography.bodyMedium); input() } })
                    FilledIconButton(onClick = hapticClick {
                        if (!sending && message.isNotBlank()) {
                            val submittedText = message.trim()
                            val submittedReply = reply
                            val post = ChatMessage(java.util.UUID.randomUUID().toString(), submittedText, senderName, user ?: "local-self", System.currentTimeMillis(),
                                submittedReply?.let { ChatReply(it.id, it.sender, it.message) }, pending = true)
                            message = ""; reply = null
                            sendPost(post)
                        }
                    }, modifier = Modifier.size(44.dp), enabled = message.isNotBlank() && !sending,
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = ink, contentColor = MaterialTheme.colorScheme.surface,
                            disabledContainerColor = ink.copy(alpha = .08f), disabledContentColor = ink.copy(alpha = .3f))) {
                        if (sending) CircularProgressIndicator(Modifier.size(18.dp).semantics { contentDescription = "Sending message" }, color = secondary, strokeWidth = 2.dp)
                        else Icon(Icons.Rounded.ArrowUpward, "Send message", Modifier.size(20.dp))
                    }
                }
            }
        }
        error?.let { Text(it, Modifier.padding(horizontal = 6.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        if (message.length >= 900) Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${message.length}/1000", color = secondary, style = MaterialTheme.typography.labelSmall)
        }
    }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun ChatMessageRow(item: ChatMessage, own: Boolean, user: String?, highlighted: Boolean,
    onMention: () -> Unit, onReply: () -> Unit, onReact: (String) -> Unit, onQuote: (String) -> Unit, onOpenActions: () -> Unit, onRetrySend: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    val secondary = ink.copy(alpha = .56f)
    val color = Color(android.graphics.Color.parseColor(chatNameColorHex(item.sender, MaterialTheme.colorScheme.surface.luminance() > .5f)))
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var choosing by remember(item.id) { mutableStateOf(false) }
    var pending by remember(item.id) { mutableStateOf<(() -> Unit)?>(null) }
    LaunchedEffect(choosing, pending) {
        if (!choosing && pending != null) {
            // Let the floating menu finish dismissing before restoring composer focus.
            delay(180)
            val action = pending; pending = null; action?.invoke()
        }
    }
    fun select(action: () -> Unit) { pending = action; choosing = false }
    val highlight by animateColorAsState(color.copy(alpha = if (highlighted) .12f else 0f), tween(250), label = "Quoted message highlight")
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(highlight).padding(horizontal = 6.dp, vertical = 3.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item.reply?.let { quote -> ChatQuote(quote.sender, quote.message,
            Modifier.fillMaxWidth().semantics { contentDescription = "Show message from ${quote.sender}" }.clickable(onClick = hapticClick { onQuote(quote.id) }), prefix = "Reply to ") }
        Box {
            Row(Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClickLabel = "Message options",
                onLongClick = hapticClick { onOpenActions(); choosing = true }).padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(buildAnnotatedString {
                    append(item.sender + ": ")
                    addStyle(SpanStyle(color = color, fontWeight = FontWeight.SemiBold), 0, length)
                    val offset = length
                    append(item.message)
                    Regex("@[A-Za-z0-9_]+").findAll(item.message).forEach { match -> addStyle(SpanStyle(fontWeight = FontWeight.SemiBold), offset + match.range.first, offset + match.range.last + 1) }
                }, Modifier.weight(1f).alignByBaseline().semantics { contentDescription = "Message from ${item.sender}: ${item.message}" },
                    style = MaterialTheme.typography.bodyMedium, color = ink)
                if (item.pending) Text("Sending…", Modifier.alignByBaseline(), style = MaterialTheme.typography.labelSmall, color = secondary)
                else if (item.deliveryError != null) Text("Not sent · Retry", Modifier.alignByBaseline().clickable(onClick = hapticClick(onRetrySend)).semantics { contentDescription = "Retry message" }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                else if (item.sentAt > 0) Text(android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(item.sentAt)),
                    Modifier.alignByBaseline(), style = MaterialTheme.typography.labelSmall, color = secondary)
            }
            DropdownMenu(choosing, { choosing = false }, modifier = Modifier.width(264.dp), shape = RoundedCornerShape(18.dp), containerColor = MaterialTheme.colorScheme.surface) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    chatReactions.forEach { emoji ->
                        TextButton(onClick = hapticClick { select { onReact(emoji) } }, enabled = !item.pending && item.deliveryError == null, modifier = Modifier.size(44.dp).semantics { contentDescription = "React $emoji" },
                            contentPadding = PaddingValues(0.dp), shape = CircleShape,
                            colors = ButtonDefaults.textButtonColors(containerColor = if (item.votes[user] == emoji) ink.copy(alpha = .09f) else Color.Transparent)) {
                            Text(emoji, style = MaterialTheme.typography.titleLarge)
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 8.dp), color = ink.copy(alpha = .08f))
                DropdownMenuItem(text = { Text("Reply") }, trailingIcon = { Icon(Icons.Rounded.Reply, null) }, onClick = hapticClick { select(onReply) }, enabled = !item.pending && item.deliveryError == null)
                DropdownMenuItem(text = { Text("Copy text") }, trailingIcon = { Icon(Icons.Rounded.ContentCopy, null) }, onClick = hapticClick { select { clipboard.setText(AnnotatedString(item.message)) } })
                DropdownMenuItem(text = { Text("Mention") }, trailingIcon = { Icon(Icons.Rounded.AlternateEmail, null) }, onClick = hapticClick { select(onMention) })
            }
        }
        if (item.votes.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item.votes.values.groupingBy { it }.eachCount().forEach { (emoji, count) ->
                val selected = item.votes[user] == emoji
                Surface(shape = CircleShape, color = ink.copy(alpha = if (selected) .12f else .035f),
                    border = BorderStroke(if (selected) 1.dp else .5.dp, ink.copy(alpha = if (selected) .42f else .08f)),
                    modifier = Modifier.semantics { contentDescription = "$emoji, $count reactions${if (selected) ", selected" else ""}" },
                    onClick = hapticClick { onReact(emoji) }, enabled = !item.pending && item.deliveryError == null) {
                    Text("$emoji  $count", Modifier.padding(horizontal = 10.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun ChatQuote(sender: String, text: String, modifier: Modifier = Modifier, prefix: String = "") {
    val ink = MaterialTheme.colorScheme.onSurface
    val color = Color(android.graphics.Color.parseColor(chatNameColorHex(sender, MaterialTheme.colorScheme.surface.luminance() > .5f)))
    Row(modifier.clip(RoundedCornerShape(11.dp)).background(ink.copy(alpha = .055f)).height(IntrinsicSize.Min)) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(color.copy(alpha = .75f)))
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(prefix + sender, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = color)
            Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = ink.copy(alpha = .6f))
        }
    }
}

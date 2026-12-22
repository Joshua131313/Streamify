package com.streamify.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.streamify.app.*
import com.streamify.app.R
import com.streamify.app.data.*
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

@Composable
fun AccountScreen(vm: StreamifyViewModel) {
    val context = LocalContext.current
    val activity = remember(context) { generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }.filterIsInstance<android.app.Activity>().firstOrNull() }
    val scope = rememberCoroutineScope()
    val account = vm.account
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var createAccount by rememberSaveable { mutableStateOf(false) }
    var deviceDialog by remember { mutableStateOf(false) }
    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true; message = null
        scope.launch {
            try { action() }
            catch (_: GetCredentialCancellationException) { message = "Sign-in cancelled." }
            catch (_: NoCredentialException) { message = "No Google account is available. Add one in your device’s Settings, then try again." }
            catch (error: Exception) { coroutineContext.ensureActive(); message = error.localizedMessage ?: "Please try again." }
            finally { busy = false }
        }
    }
    LazyColumn(Modifier.imePadding(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        item { ScreenHeading("Account", vm::back) }
        item { SecondaryButton(onClick = { com.streamify.app.downloads.openDownloads(context) }, modifier = Modifier.padding(horizontal = 20.dp).fillMaxWidth()) { Icon(Icons.Rounded.Download, null); Spacer(Modifier.width(10.dp)); Text("View downloads") } }
        item { PagePanel(Modifier.padding(horizontal = 20.dp)) {
            ProfileAvatarImage(vm.profileState.active.avatar, null, Modifier.size(64.dp))
            Text(if (account.uid == null) "Pick up where you left off." else account.name.ifBlank { "Welcome back" }, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            if (account.uid == null) {
                Text("Sign in to sync your profiles and preferences across devices.", color = Muted)
                OutlinedTextField(email, { email = it }, label = { Text("Email") }, singleLine = true, enabled = !busy,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Email),
                    shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(password, { password = it }, label = { Text("Password") }, singleLine = true, enabled = !busy,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
                    shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth())
                Button(onClick = hapticClick { perform {
                    vm.accounts.signInWithEmail(email.trim(), password, createAccount)
                    password = ""
                } }, enabled = !busy && email.isNotBlank() && password.isNotBlank(), shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.onSurface, contentColor = MaterialTheme.colorScheme.surface)) {
                    Text(if (busy) "Connecting…" else if (createAccount) "Create account" else "Sign in")
                }
                TextButton(onClick = hapticClick { createAccount = !createAccount; message = null }, enabled = !busy) {
                    Text(if (createAccount) "Already have an account? Sign in" else "Create an account", color = MaterialTheme.colorScheme.onSurface)
                }
                Button(onClick = hapticClick { perform {
                    val option = GetSignInWithGoogleOption.Builder(context.getString(R.string.default_web_client_id)).build()
                    val result = CredentialManager.create(context).getCredential(activity ?: error("Open sign-in from the app."), GetCredentialRequest.Builder().addCredentialOption(option).build())
                    val credential = result.credential as? CustomCredential ?: error("Google did not return a sign-in credential.")
                    check(credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) { "Unsupported Google sign-in response." }
                    vm.accounts.signInGoogle(GoogleIdTokenCredential.createFrom(credential.data).idToken)
                } }, enabled = !busy, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp), colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .08f), contentColor = MaterialTheme.colorScheme.onSurface)) { Text("Continue with Google") }
                if (!createAccount) SecondaryButton(onClick = { deviceDialog = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Sign in with your phone") }
                SecondaryButton(onClick = vm::back, enabled = !busy) { Text("Continue as guest") }
            } else {
                Text(account.email, color = Muted)
                SecondaryButton(onClick = { deviceDialog = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Link a TV or another device") }
                Text(when { account.loading -> "Loading your account…"; account.pendingWrites -> "Changes waiting to sync"; account.offline -> "Showing cached account data"; else -> "Connected to your web account" }, color = Muted)
                Button(onClick = hapticClick { vm.navigate(Destination.Preferences) }, enabled = !account.loading, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) { Text(if (account.onboardingComplete) "Genres & followed teams" else "Finish account setup") }
                SecondaryButton(onClick = { vm.accounts.retrySync() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Refresh account sync") }
                SecondaryButton(onClick = { perform {
                    vm.accounts.signOut()
                    try { CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest()) } catch (_: Exception) { coroutineContext.ensureActive() }
                } }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Sign out") }
                Text("Guest browsing stays separate on this device. Signing out restores your guest library.", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        } }
        if (busy) item { Loading() }
        message?.let { item { Text(it, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error) } }
        account.error?.let { item { ErrorBanner(it) { vm.accounts.retrySync() } } }
    }
    if (deviceDialog) DeviceSignInDialog(vm.accounts, account.uid != null, scope) { deviceDialog = false }
}

@Composable
private fun DeviceSignInDialog(accounts: AccountRepository, approving: Boolean, accountScope: kotlinx.coroutines.CoroutineScope, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    var pairing by remember { mutableStateOf<JSONObject?>(null) }
    fun cancel() {
        pairing?.let { session ->
            accountScope.launch {
                runCatching {
                    deviceAuthRequest("cancel", JSONObject().put("code", session.getString("code")).put("secret", session.getString("secret")))
                }
            }
        }
        close()
    }
    LaunchedEffect(pairing) {
        val session = pairing ?: return@LaunchedEffect
        val proof = JSONObject().put("code", session.getString("code")).put("secret", session.getString("secret"))
        val interval = session.getLong("interval") * 1000
        val expiresAt = session.getLong("expiresAt")
        try {
            while (System.currentTimeMillis() < expiresAt) {
                delay(interval)
                val poll = try { deviceAuthRequest("poll", proof) } catch (error: java.io.IOException) { continue }
                if (poll.getString("status") == "approved") {
                    accounts.receiveDeviceSignIn(poll.getString("token"))
                    close()
                    return@LaunchedEffect
                }
            }
            error = "This code has expired. Get a new code."
        } catch (failure: Exception) {
            coroutineContext.ensureActive()
            error = failure.localizedMessage ?: "Could not finish signing in."
        }
        pairing = null
    }
    AlertDialog(onDismissRequest = ::cancel,
        title = { Text(if (approving) "Link a TV or another device" else "Sign in with your phone") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    done -> Text("Device approved. Return to your TV to finish signing in.")
                    approving -> {
                        Text("Only approve if the code matches the one on your TV.")
                        OutlinedTextField(code, { code = it.uppercase().filter { char -> char in 'A'..'Z' || char in '0'..'9' }.take(10) },
                            label = { Text("Code shown on your TV") }, singleLine = true, enabled = !busy)
                    }
                    pairing != null -> {
                        val bitmap = remember(pairing) { runCatching {
                            val data = android.util.Base64.decode(pairing?.optString("qr").orEmpty(), android.util.Base64.DEFAULT)
                            android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size)
                        }.getOrNull() }
                        bitmap?.let { Image(it.asImageBitmap(), "Scan to approve this device on your phone", Modifier.size(150.dp).background(Color.White)) }
                        Text("Scan the QR code or open streamify.watch/link-device on your phone and enter this code.")
                        Text(pairing?.getString("code").orEmpty().chunked(5).joinToString("-"), style = MaterialTheme.typography.headlineSmall)
                        Text("Waiting for approval…")
                    }
                    else -> Text("Use your phone to sign into Streamify on this device.")
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (done) TextButton(onClick = close) { Text("Done") }
            else if (approving || pairing == null) TextButton(enabled = !busy && (!approving || code.length == 10), onClick = {
                busy = true
                error = null
                scope.launch {
                    try {
                        if (approving) { accounts.approveDevice(code); done = true }
                        else pairing = deviceAuthRequest("start?qr=1", JSONObject())
                    } catch (failure: Exception) {
                        coroutineContext.ensureActive()
                        error = failure.localizedMessage ?: "Please try again."
                    } finally { busy = false }
                }
            }) { Text(if (busy) "Connecting…" else if (approving) "Approve device" else "Get sign-in code") }
        },
        dismissButton = { if (!done) TextButton(onClick = ::cancel) { Text("Cancel") } }
    )
}
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PreferencesScreen(vm: StreamifyViewModel, loadTeams: suspend (League) -> List<LeagueTeam> = { SportsData.teams(it) }) {
    val account = vm.account
    val scope = rememberCoroutineScope()
    var chosen by rememberSaveable(account.uid) { mutableStateOf(account.genres.toList()) }
    var league by rememberSaveable { mutableStateOf(League.NBA) }
    var retry by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val genres by produceState(LoadState<List<Genre>>(loading = true), retry) {
        value = LoadState(loading = true)
        try { value = LoadState(coroutineScope { val movies = async { vm.repository.genres(MediaType.MOVIE) }; val tv = async { vm.repository.genres(MediaType.TV) }; (movies.await() + tv.await()).distinctBy { it.id }.sortedBy { it.name } }) }
        catch (failure: Exception) { coroutineContext.ensureActive(); value = LoadState(error = failure.localizedMessage) }
    }
    val teams by produceState(LoadState<List<LeagueTeam>>(loading = true), league, retry) {
        value = LoadState(loading = true)
        try { value = LoadState(loadTeams(league)) } catch (failure: Exception) { coroutineContext.ensureActive(); value = LoadState(error = failure.localizedMessage) }
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        item { ScreenHeading("Make it yours", vm::back) }
        item { SectionLabel("Favorite genres", "Choose the stories you want to see more of.", Modifier.padding(horizontal = 20.dp)) }
        if (genres.loading) item { Loading() }
        genres.error?.let { item { ErrorBanner(it) { retry++ } } }
        item {
            val columns = if (androidx.compose.ui.platform.LocalConfiguration.current.fontScale >= 1.5f) 1 else 2
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${chosen.size} selected", color = Muted, style = MaterialTheme.typography.bodySmall)
                genres.data.orEmpty().chunked(columns).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { genre ->
                            val id = genre.id.toString(); val selected = id in chosen
                            Surface(onClick = hapticClick { chosen = if (selected) chosen - id else chosen + id }, enabled = !busy,
                                modifier = Modifier.weight(1f).heightIn(min = 64.dp), shape = RoundedCornerShape(14.dp),
                                color = if (selected) MaterialTheme.colorScheme.onSurface.copy(alpha = .10f) else Panel,
                                border = androidx.compose.foundation.BorderStroke(if (selected) 1.2.dp else .7.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = if (selected) .5f else .10f))) {
                                Row(Modifier.padding(horizontal = 14.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Icon(when (genre.id) { 28 -> Icons.Rounded.Bolt; 12 -> Icons.Rounded.Explore; 16 -> Icons.Rounded.AutoAwesome; 35 -> Icons.Rounded.SentimentSatisfied; 10749 -> Icons.Rounded.FavoriteBorder; 878 -> Icons.Rounded.Public; else -> Icons.Rounded.Theaters }, null, Modifier.size(22.dp))
                                    Text(genre.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                    if (selected) Icon(Icons.Rounded.CheckCircle, null, Modifier.size(14.dp))
                                }
                            }
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        item { Button(onClick = hapticClick { if (!busy) { busy = true; error = null; scope.launch {
            try { vm.accounts.savePreferences(chosen.toSet()); vm.back() }
            catch (failure: Exception) { coroutineContext.ensureActive(); error = failure.localizedMessage }
            finally { busy = false }
        } } }, enabled = !busy && !account.loading, shape = RoundedCornerShape(12.dp), modifier = Modifier.padding(horizontal = 20.dp).fillMaxWidth().heightIn(min = 50.dp)) { Text(if (busy) "Saving…" else "Save preferences") } }
        if (!account.onboardingComplete) item { SecondaryButton(onClick = { if (!busy) { busy = true; scope.launch {
            try { vm.accounts.savePreferences(account.genres); vm.back() } catch (failure: Exception) { coroutineContext.ensureActive(); error = failure.localizedMessage } finally { busy = false }
        } } }, enabled = !busy, modifier = Modifier.padding(horizontal = 20.dp)) { Text("Skip for now") } }
        error?.let { item { Text(it, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error) } }
        item { SectionLabel("Follow your teams", "Team choices sync as you select them.", Modifier.padding(horizontal = 20.dp)) }
        item { LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(sportsLeagueDisplayOrder) { item -> FilterPill(item.displayName, league == item, { league = item }, leading = { LeagueLogo(item, Modifier.size(26.dp)) }) }
        } }
        if (league == League.TENNIS) item { Text("Hold a player on a tennis match card to follow them.", Modifier.padding(horizontal = 20.dp), color = Muted) }
        if (teams.loading) item { Loading() }
        teams.error?.let { item { ErrorBanner(it) { retry++ } } }
        items(teams.data.orEmpty(), key = { "${it.league}:${it.team.id}" }) { item ->
            Surface(Modifier.fillMaxWidth().padding(horizontal = 20.dp), shape = RoundedCornerShape(16.dp), color = Panel) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                RemoteImage(item.team.logo, null, Modifier.size(40.dp).padding(3.dp), androidx.compose.ui.layout.ContentScale.Fit); Text(item.team.name, Modifier.weight(1f).padding(start = 12.dp))
                Checkbox(vm.isFollowing(item.league, item.team), hapticToggle { vm.toggleTeam(item.league, item.team) }, enabled = !account.loading)
            }
            }
        }
    }
}

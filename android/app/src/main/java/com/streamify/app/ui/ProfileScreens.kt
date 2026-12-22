package com.streamify.app.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.streamify.app.StreamifyViewModel
import com.streamify.app.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.net.HttpURLConnection
import java.net.URL

private val profileArtworkCache = ConcurrentHashMap<String, ImageBitmap>()

@Composable
private fun ProfileAsset(path: String, description: String?, modifier: Modifier = Modifier, scale: ContentScale = ContentScale.Crop) {
    val context = LocalContext.current
    val bitmap by produceState(profileArtworkCache[path], path) {
        if (value == null) value = withContext(Dispatchers.IO) {
            runCatching { context.assets.open(path).use { BitmapFactory.decodeStream(it, null,
                BitmapFactory.Options().apply { inSampleSize = if (path.endsWith(".png")) 2 else 1 })?.asImageBitmap() } }.getOrNull()
                ?.also { profileArtworkCache[path] = it }
        }
    }
    bitmap?.let { Image(it, description, modifier, contentScale = scale) }
}

@Composable
fun ProfileAvatarImage(avatar: ProfileAvatar, description: String?, modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(20)).background(Color(0xFF302D34))) {
        ProfileAsset("profile-avatars/${avatar.key}.png", description, Modifier.fillMaxSize())
    }
}

@Composable
private fun ProfileFeaturedArtwork(media: Media?, modifier: Modifier, wide: Boolean = false) {
    val url = media?.image(wide)?.replace("/w342/", "/w780/")
    val bitmap by produceState(url?.let { profileArtworkCache[it] }, url) {
        if (value == null && url != null && httpsUrl(url)) value = withContext(Dispatchers.IO) {
            runCatching {
                val connection = URL(url).openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = 8_000; connection.readTimeout = 8_000
                    connection.inputStream.use { BitmapFactory.decodeStream(it)?.asImageBitmap() }
                } finally { connection.disconnect() }
            }.getOrNull()?.also { profileArtworkCache[url] = it }
        }
    }
    bitmap?.let { Image(it, null, modifier, contentScale = ContentScale.Crop) }
}

/** Sits above the entire app, including offline downloads. The feed never reserves a bottom-bar shelf. */
@Composable
fun ProfilePortal(vm: StreamifyViewModel) {
    val state = vm.profileState
    AnimatedVisibility(state.requiresSelection, enter = fadeIn(tween(360)) + scaleIn(tween(460), initialScale = 1.035f),
        exit = fadeOut(tween(340)) + scaleOut(tween(420), targetScale = 1.025f)) {
        ProfileChooser(vm, state)
    }
    AnimatedVisibility(vm.profileTransition != null, enter = fadeIn(tween(180)), exit = fadeOut(tween(360))) {
        val transitioning = vm.profileTransition ?: state.active
        Box(Modifier.fillMaxSize().background(Color(0xFF0B0D10).copy(alpha = .94f)).clickable(
            indication = null, interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }) {}, contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
                ProfileAvatarImage(transitioning.avatar, null, Modifier.size(94.dp))
                Text(transitioning.name, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun ProfileChooser(vm: StreamifyViewModel, state: ProfileState) {
    val featured = remember(vm.home.data) { vm.home.data?.firstOrNull()?.items?.firstOrNull { it.poster.isNotBlank() && it.backdrop.isNotBlank() } }
    ProfileChooserContent(state, featured, vm.hasChosenProfile, cancel = { vm.profiles.cancelChooser() }, select = vm::chooseProfile,
        add = vm.profiles::add, update = vm.profiles::update, remove = vm.profiles::remove,
        retry = { vm.profiles.retrySync() }, reload = vm.profiles::reloadRemote)
}

/** Pure UI entry point also used by the isolated debug preview, without Firebase or catalog services. */
@Composable
fun ProfileChooserContent(state: ProfileState, featured: Media? = null, isSwitching: Boolean = false,
    cancel: () -> Unit = {}, select: (String) -> Unit, add: (String, ProfileAvatar) -> Unit,
    update: (String, String, ProfileAvatar) -> Unit, remove: (String) -> Unit, retry: () -> Unit = {}, reload: () -> Unit = {}) {
    var editing by rememberSaveable(state.owner) { mutableStateOf(false) }
    var editor by remember(state.owner) { mutableStateOf<AppProfile?>(null) }
    var adding by remember(state.owner) { mutableStateOf(false) }
    var confirmReload by remember(state.owner) { mutableStateOf(false) }
    val nextAvatar = ProfileAvatar.entries.firstOrNull { avatar -> state.profiles.none { it.avatar == avatar } } ?: ProfileAvatar.CRIMSON
    BackHandler(isSwitching, cancel)
    MaterialTheme(colorScheme = darkColorScheme(primary = Color.White, background = Color(0xFF0B0D10), surface = Color(0xFF252128), onSurface = Color.White)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF2B2424)).clickable(
            indication = null, interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }) {}) {
            val availableHeight = maxHeight
            val landscape = maxWidth > availableHeight
            val artwork=Modifier.fillMaxWidth().fillMaxHeight(.8f).align(Alignment.TopCenter)
            ProfileAsset("profile-avatars/cinematic-backdrop.jpg", null, artwork)
            ProfileFeaturedArtwork(featured, artwork, landscape)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha=.22f), .18f to Color.Transparent,
                .36f to Color.Transparent, .55f to Color(0xFF1B1718).copy(alpha=.65f), .78f to Color(0xFF1B1718), .9f to Color(0xFF2B2424))))
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Box(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Image(androidx.compose.ui.res.painterResource(com.streamify.app.R.drawable.streamify_logo), null, Modifier.size(22.dp))
                        Text("STREAMIFY", color = Color.White, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.SemiBold)
                    }
                    if (isSwitching) IconButton(onClick = hapticClick(cancel), Modifier.align(Alignment.CenterEnd).size(44.dp).background(Color.White.copy(alpha = .09f), CircleShape)) {
                        Icon(Icons.Rounded.Close, "Cancel switching profiles", Modifier.size(19.dp), tint = Color.White)
                    }
                }
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(Modifier.height(if (landscape) 20.dp else availableHeight * .27f))
                    Text(if (featured == null) "FEATURED COLLECTION" else "FEATURED ON STREAMIFY", color = Color(0xFFE8D4BA), letterSpacing = 2.sp, fontSize = 10.sp)
                    Text(featured?.title ?: "The Hobbit", Modifier.padding(top = 9.dp, start = 28.dp, end = 28.dp),
                        color = Color.White, fontFamily = FontFamily.Serif, fontSize = 32.sp, textAlign = TextAlign.Center, maxLines = 3)
                    Spacer(Modifier.height(if (landscape) 20.dp else 34.dp))
                    Column(Modifier.fillMaxWidth().heightIn(min = if (landscape) 0.dp else availableHeight * .45f).background(
                        Brush.verticalGradient(listOf(Color(0xFF2B2424).copy(alpha=.5f),Color(0xFF2B2424))), ProfilePanelShape).padding(top = 28.dp, bottom = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (editing) "Edit profiles" else "Choose your profile", color = Color.White.copy(alpha = .88f), fontSize = 17.sp)
                        Spacer(Modifier.height(22.dp))
                        val columns = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.5f) 2 else 3
                        val tiles = state.profiles.map { it as AppProfile? } + (if (state.profiles.size < 5) listOf(null) else emptyList())
                        val total = tiles.size + if (editing) 0 else 1
                        Column(Modifier.widthIn(max = 460.dp).fillMaxWidth().padding(horizontal = 28.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
                            (0 until (total + columns - 1) / columns).forEach { row ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                                    (0 until columns).forEach { column ->
                                        val index = row * columns + column
                                        Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
                                            when {
                                                index < tiles.size && tiles[index] != null -> {
                                                    val profile = tiles[index]!!
                                                    ProfileTile(profile.name, avatar = profile.avatar, selected = state.activeID == profile.id,
                                                        edit = editing, enabled = !editing || state.canEdit) { if (editing) editor = profile else select(profile.id) }
                                                }
                                                index < tiles.size -> ProfileTile("Add profile", icon = Icons.Rounded.Add, enabled = state.canEdit) { adding = true }
                                                !editing && index == tiles.size -> ProfileTile("Edit", icon = Icons.Rounded.Edit, enabled = state.canEdit) { editing = true }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (editing) {
                            Spacer(Modifier.height(22.dp))
                            Surface(onClick = hapticClick { editing = false },
                                modifier = Modifier.widthIn(max = 280.dp).fillMaxWidth().height(48.dp),
                                shape = RoundedCornerShape(12.dp), color = Color.White, contentColor = Color.Black) {
                                Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                                    Icon(Icons.Rounded.Check, null, Modifier.size(18.dp))
                                    Text("Done", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        if (state.owner != null && !state.busy && state.status !in setOf("Profile preferences synced", "Saved on this device")) {
                            Spacer(Modifier.height(22.dp))
                            Text(state.status, Modifier.padding(horizontal = 28.dp), color = Color.White.copy(alpha = .62f), fontSize = 11.sp, textAlign = TextAlign.Center)
                            if (!state.busy) TextButton(onClick = hapticClick { if (state.status == PROFILE_CONFLICT) confirmReload = true else retry() }) {
                                Text(if (state.status == PROFILE_CONFLICT) "Reload account profiles" else "Refresh sync", color = Color.White.copy(alpha = .85f), fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
        if (adding || editor != null) ProfileEditor(editor, nextAvatar, canDelete = state.profiles.size > 1,
            dismiss = { editor = null; adding = false }, save = { name, avatar ->
                editor?.let { update(it.id, name, avatar) } ?: add(name, avatar)
                editor = null; adding = false
            }, delete = { editor?.let { remove(it.id) }; editor = null; adding = false })
        if (confirmReload) AlertDialog(onDismissRequest = { confirmReload = false }, title = { Text("Use account profiles?") },
            text = { Text("This replaces local profile edits with the account copy. Local library files remain on this device.") },
            confirmButton = { TextButton(onClick = hapticClick { confirmReload = false; reload() }) { Text("Use account copy") } },
            dismissButton = { TextButton(onClick = hapticClick { confirmReload = false }) { Text("Cancel") } })
    }
}

private val ProfilePanelShape = object : androidx.compose.ui.graphics.Shape {
    override fun createOutline(size: androidx.compose.ui.geometry.Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection, density: androidx.compose.ui.unit.Density): androidx.compose.ui.graphics.Outline {
        val bend=with(density){16.dp.toPx()}
        return androidx.compose.ui.graphics.Outline.Generic(androidx.compose.ui.graphics.Path().apply {
            moveTo(0f,bend);quadraticTo(size.width/2,-bend,size.width,bend)
            lineTo(size.width,size.height);lineTo(0f,size.height);close()
        })
    }
}

@Composable
private fun ProfileTile(label: String, avatar: ProfileAvatar? = null, icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    selected: Boolean = false, edit: Boolean = false, enabled: Boolean = true, click: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).clickable(enabled = enabled, onClick = hapticClick(click)).padding(vertical = 3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(76.dp).clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = .09f))
            .then(if (selected) Modifier.border(1.5.dp, Color.White.copy(alpha = .75f), RoundedCornerShape(16.dp)) else Modifier), contentAlignment = Alignment.Center) {
            if (avatar != null) ProfileAvatarImage(avatar, null, Modifier.fillMaxSize())
            else if (icon != null) Icon(icon, null, Modifier.size(30.dp), tint = Color.White)
            if (edit) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .35f)), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Edit, null, Modifier.size(27.dp), tint = Color.White) }
        }
        Text(label, Modifier.padding(top = 9.dp), color = Color.White.copy(alpha = if (enabled) 1f else .45f), fontSize = 13.sp,
            fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ProfileEditor(profile: AppProfile?, initialAvatar: ProfileAvatar, canDelete: Boolean, dismiss: () -> Unit,
    save: (String, ProfileAvatar) -> Unit, delete: () -> Unit) {
    var name by remember(profile?.id) { mutableStateOf(profile?.name.orEmpty()) }
    var avatar by remember(profile?.id) { mutableStateOf(profile?.avatar ?: initialAvatar) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (profile == null) "Add profile" else "Edit profile") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) { ProfileAvatarImage(avatar, null, Modifier.size(88.dp)) }
                OutlinedTextField(name, { name = it; error = null }, label = { Text("Name") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
                Text("Choose an avatar", fontWeight = FontWeight.Medium)
                ProfileAvatar.entries.chunked(3).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { candidate -> Box(Modifier.weight(1f).aspectRatio(1f).border(if (candidate == avatar) 2.dp else 0.dp, if (candidate == avatar) Color.White else Color.Transparent, RoundedCornerShape(17.dp))
                            .padding(3.dp).clip(RoundedCornerShape(14.dp)).clickable(onClick = hapticClick { avatar = candidate })) {
                            ProfileAvatarImage(candidate, candidate.title, Modifier.fillMaxSize())
                        } }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (profile != null && canDelete) TextButton(onClick = hapticClick { confirmDelete = true }) { Text("Delete profile", color = Color(0xFFFF858D)) }
            }
        }, confirmButton = { TextButton(onClick = hapticClick { try { save(name, avatar) } catch (failure: Exception) { error = failure.localizedMessage } }) { Text("Save") } },
        dismissButton = { TextButton(onClick = hapticClick(dismiss)) { Text("Cancel") } })
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("Delete ${profile?.name}?") },
        text = { Text("This removes this profile and its local library from this device.") }, confirmButton = { TextButton(onClick = hapticClick(delete)) { Text("Delete") } },
        dismissButton = { TextButton(onClick = hapticClick { confirmDelete = false }) { Text("Cancel") } })
}

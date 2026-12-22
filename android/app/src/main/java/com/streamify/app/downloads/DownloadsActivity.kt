package com.streamify.app.downloads

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.streamify.app.PlayerActivity
import com.streamify.app.data.AccountRepository
import com.streamify.app.data.Media
import com.streamify.app.data.MediaType
import com.streamify.app.data.NetworkStatus
import com.streamify.app.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.io.File
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.semantics.*
import kotlin.math.roundToInt

fun openDownloads(context: Context) { context.startActivity(Intent(context,DownloadsActivity::class.java)) }

@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun DownloadButton(media: Media, season: Int = 0, episode: Int = 0, compact: Boolean = false, episodeTitle: String = "", thumbnail: String? = null) {
    if (media.type == MediaType.ANIME && !validAnimeDownloadRequest(media.id, season, episode)) return
    val context=LocalContext.current
    val store=remember { DownloadStore.get(context) }
    val downloads by store.items.collectAsState()
    val key="${media.type.path}_${media.id}_${season}_$episode"
    val existing=downloads.firstOrNull { it.key==key }
    val online by remember { NetworkStatus.get(context).online }.collectAsState()
    val progressAction = existing?.progressAction()
    var quality by remember {mutableIntStateOf(store.preferredQuality)}
    var qualityPicker by remember {mutableStateOf(false)}
    var cinejoy by remember(media.id, media.type, season, episode) { mutableStateOf(false) }
    var cinejoyOptions by remember(media.id, media.type, season, episode) { mutableStateOf<List<CinejoyVariant>>(emptyList()) }
    var cinejoySelection by remember(media.id, media.type, season, episode) { mutableStateOf<CinejoyVariant?>(null) }
    var cinejoyLoading by remember { mutableStateOf(false) }
    var cinejoyError by remember { mutableStateOf<String?>(null) }
    var cinejoyAttempt by remember { mutableIntStateOf(0) }
    val cinejoyAvailable = CinejoyDownloads.enabled && media.type != MediaType.ANIME
    val cinejoyChoices = listOf(1080, 2160).mapNotNull { resolution ->
        val options = cinejoyOptions.filter { it.quality == resolution }
        cinejoySelection?.takeIf { it in options } ?: options.minByOrNull { it.size }
    }
    val selectedCinejoyFile = cinejoyChoices.firstOrNull { option ->
        if (cinejoySelection == null) option.quality == 1080 else option == cinejoySelection
    }
    LaunchedEffect(qualityPicker, cinejoyAvailable, cinejoy, cinejoyAttempt, media.id, media.type, season, episode) {
        if (!qualityPicker || !cinejoy || !cinejoyAvailable) return@LaunchedEffect
        cinejoyLoading = true
        cinejoyError = null
        cinejoyOptions = emptyList()
        try {
            cinejoyOptions = withContext(Dispatchers.IO) { CinejoyDownloads.load(media.type, media.id, season, episode) }
        } catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) { cinejoyError = failure.localizedMessage ?: "Cinejoy files are unavailable." }
        finally { cinejoyLoading = false }
    }
    if(qualityPicker) ModalBottomSheet(onDismissRequest={qualityPicker=false}, sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true), containerColor=Canvas) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=24.dp).padding(bottom=24.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text(if (media.type == MediaType.ANIME) "Maximum download quality" else "Download quality", style=MaterialTheme.typography.titleLarge)
            Text(media.title + if(season>0) " · ${downloadEpisodeLabel(media.type, season, episode)}" else "", color=Muted, style=MaterialTheme.typography.bodyMedium)
            if (cinejoyAvailable) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterPill("Streamify", selected = !cinejoy, onClick = { cinejoy = false })
                    FilterPill("Cinejoy", selected = cinejoy, onClick = { cinejoy = true })
                }
            }
            if (cinejoy) {
                when {
                    cinejoyLoading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    cinejoyError != null -> {
                        Text(cinejoyError.orEmpty(), color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { cinejoyAttempt++ }) { Text("Try again") }
                    }
                    cinejoyOptions.isEmpty() -> Text("Cinejoy has no files for this title or episode.", color = Muted)
                    else -> {
                        val colors = MaterialTheme.colorScheme
                        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (option in cinejoyChoices) {
                                val size = android.text.format.Formatter.formatFileSize(context, option.size)
                                DownloadQualityTile(option.quality, "~$size", option == selectedCinejoyFile,
                                    Modifier.weight(1f), onClick = { cinejoySelection = option })
                            }
                        }
                        Text("Cinejoy lists estimated source sizes. Saved MP4 sizes vary.", color = Muted,
                            style = MaterialTheme.typography.bodySmall)
                        if (cinejoySelection != null && selectedCinejoyFile == null) {
                            Text("The selected file is no longer available. Choose a download quality again.",
                                color = colors.error, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            } else BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
                val options = listOf(1080 to "Full HD", 720 to "HD", 480 to "SD", 360 to "Saves space")
                val columns = if (maxWidth >= 390.dp && LocalDensity.current.fontScale <= 1.3f) 4 else 2
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (row in options.chunked(columns)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((resolution, description) in row) {
                                DownloadQualityTile(resolution, description, quality == resolution, Modifier.weight(1f),
                                    onClick = { quality = resolution })
                            }
                        }
                    }
                }
            }
            if (media.type == MediaType.ANIME) {
                Text("Streamify may save a lower resolution if needed for this episode or device.", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            Button(
                enabled = online && (!cinejoy || selectedCinejoyFile != null && !cinejoyLoading),
                onClick = {
                    val option = selectedCinejoyFile.takeIf { cinejoy }
                    if (cinejoy) cinejoySelection = option
                    if (!cinejoy) store.preferredQuality = quality
                    qualityPicker = false
                    store.enqueue(media, season, episode, episodeTitle, thumbnail, quality = option?.quality ?: quality,
                        cinejoyOption = option?.id.orEmpty())
                    android.widget.Toast.makeText(context, "Added to downloads", android.widget.Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.Download, null)
                Spacer(Modifier.width(8.dp))
                Text("Start download")
            }
        }
    }
    val action = {
        when {
            existing == null -> qualityPicker = true
            progressAction != null -> DownloadStore.command(context, progressAction.command, existing.key)
            else -> openDownloads(context)
        }
    }
    val label=when(existing?.state) {
        "resolving" -> existing.cinejoyProgressLabel()?.let { "Pause download · $it" } ?: "Pause download"
        "downloading" -> if(existing.total>0) "Pause download · ${(existing.bytes.toDouble()/existing.total*100).toInt().coerceIn(0,100)}%" else "Pause download"
        "complete" -> "Downloaded"
        else -> progressAction?.label ?: when (media.type) {
            MediaType.ANIME -> "Download episode $episode"
            MediaType.TV -> "Download S$season E$episode"
            MediaType.MOVIE -> "Download"
        }
    }
    val enabled = existing?.state != "deleting" &&
        (online || existing?.state == "complete" || progressAction == DownloadProgressAction.Pause)
    if(compact) IconButton(enabled=enabled,onClick=hapticClick(action),modifier=Modifier.semantics {contentDescription="$label · Episode $episode"}) { DownloadStatusIcon(existing) }
    else Column(Modifier.fillMaxWidth()) {
        SecondaryButton(enabled=enabled,onClick=action,modifier=Modifier.fillMaxWidth().heightIn(min=50.dp)) { DownloadStatusIcon(existing);Spacer(Modifier.width(10.dp));Text(label) }
        if (progressAction == DownloadProgressAction.Retry && existing.cinejoyOption.isNotBlank() && existing.error.isNotBlank()) {
            Text(existing.error, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun DownloadQualityTile(resolution: Int, description: String, isSelected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    SecondaryButton(onClick = onClick,
        modifier = modifier.heightIn(min = 76.dp).semantics { selected = isSelected },
        colors = ButtonDefaults.buttonColors(
            containerColor = if (isSelected) colors.onSurface else colors.surfaceVariant,
            contentColor = if (isSelected) colors.surface else colors.onSurface
        ), contentPadding = PaddingValues(10.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(if (resolution == 2160) "4K" else "${resolution}p", style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center)
            Text(description, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        }
    }
}

@Composable
fun DownloadStatusIcon(item: DownloadItem?, modifier: Modifier=Modifier) {
    val preparationProgress = item?.takeIf { it.state == "resolving" && it.cinejoyOption.isNotEmpty() }?.cinejoyFraction
    val progress by animateFloatAsState(preparationProgress?.toFloat() ?: if(item!=null && item.total>0) (item.bytes.toDouble()/item.total).toFloat().coerceIn(0f,1f) else 0f,label="Download progress")
    Box(modifier.size(26.dp),contentAlignment=Alignment.Center) {
        when(item?.state) {
            "queued","resolving","downloading","paused" -> {
                if(preparationProgress!=null || item.total>0 || item.state=="paused") CircularProgressIndicator(progress={progress},modifier=Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.onSurface,trackColor=Muted.copy(alpha=.3f),strokeWidth=2.dp,gapSize=0.dp)
                else CircularProgressIndicator(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.onSurface,strokeWidth=2.dp)
                Icon(if(item.state=="paused") Icons.Rounded.PlayArrow else Icons.Rounded.Pause,null,Modifier.size(12.dp))
            }
            "complete" -> Icon(Icons.Rounded.DownloadDone,null)
            "error","failed" -> Icon(Icons.Rounded.Refresh,null)
            else -> Icon(Icons.Rounded.Download,null)
        }
    }
}

@Composable
fun DownloadsToolbarButton() {
    val context=LocalContext.current
    val downloads by remember {DownloadStore.get(context)}.items.collectAsState()
    val active=downloads.filter {it.state in listOf("queued","resolving","downloading")}
    IconButton(onClick=hapticClick {openDownloads(context)}) {
        Box(Modifier.size(30.dp)) {
            Icon(Icons.Rounded.Download,"Downloads",Modifier.align(Alignment.Center).size(24.dp))
            if(active.isNotEmpty()) Box(Modifier.align(Alignment.TopEnd).size(12.dp).background(MaterialTheme.colorScheme.background,CircleShape)) {
                val known=active.all {it.total>0}
                if(known) CircularProgressIndicator(progress={(active.sumOf {it.bytes}.toDouble()/active.sumOf {it.total}).toFloat().coerceIn(0f,1f)},modifier=Modifier.fillMaxSize(),color=StreamRed,strokeWidth=2.dp,gapSize=0.dp)
                else CircularProgressIndicator(Modifier.fillMaxSize(),color=StreamRed,strokeWidth=2.dp)
            }
        }
    }
}

class DownloadsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if(android.os.Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 700)
        setContent { StreamifyTheme { Surface(Modifier.fillMaxSize()) { DownloadsPage { finish() } } } }
    }
}

@Composable
fun DownloadsPage(back: (() -> Unit)? = null) {
    val context=LocalContext.current
    val online by remember { NetworkStatus.get(context).online }.collectAsState()
    val store=remember { DownloadStore.get(context) }
    val allDownloads by store.items.collectAsState()
    val downloads=allDownloads.filter {it.state!="deleting"}
    LaunchedEffect(online,downloads.map {it.key}) {
        if(online) {
            val repository=com.streamify.app.data.StreamifyRepository(com.streamify.app.data.LocalStore(context))
            downloads.filter {it.landscape.isBlank()}.groupBy {it.id to it.mediaType}.forEach { (identity,items) ->
                runCatching {repository.media(identity.first, identity.second)}.getOrNull()?.let {media ->
                    if(media.backdrop.isNotBlank()) items.forEach {item->store.change(item.key) {it.copy(landscape=media.image(true).orEmpty())}}
                }
            }
        }
    }
    var selectedShow by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var browseEpisodes by rememberSaveable { mutableStateOf(false) }
    BackHandler(selectedShow!=null) { if(browseEpisodes) browseEpisodes=false else {selectedShow=null;editing=false} }
    val selectedEntry=selectedShow?.let { show -> downloads.firstOrNull { it.seriesKey==show } }
    val showTitle=selectedEntry?.title
    LaunchedEffect(showTitle) { if(showTitle==null) selectedShow=null }
    var legacyMessage by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        legacyMessage=withContext(Dispatchers.IO) {
            val prefs=context.getSharedPreferences("movie-download-test",Context.MODE_PRIVATE)
            val id=prefs.getLong("id",-1)
            if(id == -1L || prefs.getBoolean("migrated",false)) return@withContext ""
            runCatching {
                val manager=context.getSystemService(DownloadManager::class.java)
                manager.query(DownloadManager.Query().setFilterById(id)).use { c ->
                    if(!c.moveToFirst()) return@use ""
                    if(c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) != DownloadManager.STATUS_SUCCESSFUL) return@use "Your earlier Titanic test is still managed by Android. Reopen Downloads after it finishes to import it."
                    val item=DownloadItem("movie_597_0_0",597,"Titanic",state="complete")
                    val old=File(context.getExternalFilesDir(null),"titanic-download-test.mp4")
                    if(old.exists() && store.get(item.key)==null) {
                        val target=store.file(item.key)
                        check(store.directory.usableSpace>old.length()) { "Not enough room to import Titanic." }
                        old.copyTo(target,overwrite=true)
                        store.update(item.copy(bytes=target.length(),total=target.length()))
                        manager.remove(id)
                    }
                    prefs.edit().putBoolean("migrated",true).apply()
                    ""
                }
            }.getOrElse { "Could not import the earlier test download: ${it.localizedMessage}" }
        }
    }
    if(browseEpisodes && selectedEntry!=null && online) {
        val vm:com.streamify.app.StreamifyViewModel=androidx.lifecycle.viewmodel.compose.viewModel()
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            DetailScreen(Media(selectedEntry.id, selectedEntry.mediaType, selectedEntry.title),vm) {browseEpisodes=false}
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize().safeDrawingPadding(),contentPadding=PaddingValues(bottom=24.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
        item { Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=12.dp),verticalAlignment=Alignment.CenterVertically) {
            if(back!=null || selectedShow!=null) IconButton(onClick=hapticClick {if(selectedShow!=null) {selectedShow=null;editing=false} else back?.invoke()}, colors=IconButtonDefaults.iconButtonColors(containerColor=Color.White.copy(alpha=.08f),contentColor=Color.White)) { Icon(Icons.Rounded.ArrowBack,"Back") }
            Text(showTitle ?: "Downloads",Modifier.weight(1f).padding(horizontal=12.dp),style=MaterialTheme.typography.titleLarge,maxLines=1,overflow=TextOverflow.Ellipsis)
            IconButton(onClick=hapticClick {editing=!editing}) { Icon(if(editing) Icons.Rounded.Check else Icons.Rounded.Edit,if(editing) "Done editing" else "Edit downloads") }
        } }
        if(!online) item { PagePanel(Modifier.padding(horizontal=20.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Rounded.CloudOff,null)
                Text("You’re offline",style=MaterialTheme.typography.titleMedium)
            }
            Text("Your downloaded movies and episodes are ready to watch. Browsing returns automatically when you reconnect.",color=Muted)
        } }
        item { Text("On this device · ${downloads.count { it.state=="complete" }} ready to watch",Modifier.padding(horizontal=20.dp),color=Muted) }
        if(legacyMessage.isNotBlank()) item { Column(Modifier.padding(horizontal=20.dp)) { Text(legacyMessage,color=Muted); SecondaryButton(onClick={context.startActivity(Intent(context,com.streamify.app.DownloadTestActivity::class.java))}) { Text("View earlier test download") } } }
        if(downloads.isEmpty()) item { Message("Your offline library", if(online) "Download a movie or an episode from its details page. Your saved videos will appear here, even without internet." else "No downloads saved yet. Connect to the internet to download movies and episodes for your next offline session.") }
        val groups=if(selectedShow==null) downloads.groupBy { it.seriesKey ?: it.key }.values.sortedBy { it.first().title }
            else downloads.filter { it.seriesKey==selectedShow }.sortedWith(compareBy({it.season},{it.episode})).map { listOf(it) }
        groups.forEach { group ->
            val entry=group.first()
            val series=selectedShow==null && entry.seriesKey!=null
            if(selectedShow!=null && groups.firstOrNull { it.first().season==entry.season }?.first()?.key==entry.key) item(key="season_${entry.season}") {
                Text(if(entry.mediaType == MediaType.ANIME) "Episodes" else "Season ${entry.season}", Modifier.padding(horizontal=20.dp), style=MaterialTheme.typography.titleMedium)
            }
            item(key=if(selectedShow==null) entry.seriesKey ?: entry.key else entry.key) {
                CompactDownloadRow(group,series,selectedShow!=null,editing,online,
                    open={
                        when {
                            series -> { selectedShow=entry.seriesKey; editing=false }
                            entry.season>0 -> browseEpisodes=true
                            else -> playDownload(context, store, entry, online)
                        }
                    },
                    play={ playDownload(context, store, entry, online) },
                    delete={DownloadStore.delete(context,group.map {it.key})})
            }
        }
        if(selectedShow!=null) item(key="more_episodes") {
            Column(Modifier.fillMaxWidth().padding(horizontal=24.dp,vertical=16.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                Button(onClick=hapticClick {browseEpisodes=true},enabled=online,shape=RoundedCornerShape(12.dp),
                    colors=ButtonDefaults.buttonColors(containerColor=MaterialTheme.colorScheme.onSurface,contentColor=MaterialTheme.colorScheme.surface),
                    contentPadding=PaddingValues(horizontal=24.dp,vertical=12.dp)) {Text("View more episodes",style=MaterialTheme.typography.titleSmall)}
                if(!online) Text("Connect to the internet to browse more episodes",color=Muted,style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(top=8.dp))
            }
        }
    }
}

private fun playDownload(context: Context, store: DownloadStore, entry: DownloadItem, online: Boolean) {
    val item = store.get(entry.key) ?: return
    if (item.state == "complete" && store.file(item.key).length() > 0L) {
        context.startActivity(Intent(context, OfflinePlayerActivity::class.java).putExtra("key", item.key))
    } else if (online && item.state != "deleting") {
        val accounts = AccountRepository.get(context)
        val media = Media(item.id, item.mediaType, item.title)
        val season = item.season.coerceAtLeast(1)
        val episode = item.episode.coerceAtLeast(1)
        val server = accounts.store.servers.firstOrNull { it.id == accounts.store.serverId } ?: accounts.store.servers.first()
        context.startActivity(PlayerActivity.mediaIntent(context, media, season, episode, server.id))
    }
}

@Composable
private fun CompactDownloadRow(group: List<DownloadItem>, series: Boolean, episode: Boolean, editing: Boolean, online: Boolean,
    open: ()->Unit, play: ()->Unit, delete: ()->Unit) {
    val item=group.first()
    val context=LocalContext.current
    val width=with(LocalDensity.current) { 76.dp.toPx() }
    var offset by remember(if(series) item.seriesKey else item.key) { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    val shift by animateFloatAsState(if(editing) -width else offset,if(dragging) snap() else tween(180),label="Reveal delete")
    val ready=group.all { it.state=="complete" }
    val bytes=group.sumOf { it.bytes };val total=group.sumOf { it.total }
    val progressAction = item.progressAction()
    val status=when { !online && !ready -> "Waiting for connection"; ready -> "${bytes/1_000_000} MB"; series -> "${group.count { it.state=="complete" }}/${group.size} ready · ${bytes/1_000_000} MB"; item.state=="paused" -> "Paused · ${bytes/1_000_000} MB";item.state=="error" -> "Tap retry";item.state=="resolving" -> item.cinejoyProgressLabel() ?: "Finding download…";item.state=="queued" -> "Queued";else -> "${bytes/1_000_000} / ${if(total>0) total/1_000_000 else "?"} MB" }
    Column(Modifier.padding(horizontal=16.dp)) {
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))) {
            if(shift < -1f) Box(Modifier.align(Alignment.CenterEnd).width(76.dp).height(86.dp).background(Color(0xFF292929)).clickable(onClick=hapticClick(delete)).semantics { contentDescription="Delete ${item.title}" },contentAlignment=Alignment.Center) {
                Icon(Icons.Rounded.Close,null,tint=Color.White)
            }
            Row(Modifier.offset { IntOffset(shift.roundToInt(),0) }.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
                .draggable(rememberDraggableState { offset=(offset+it).coerceIn(-width,0f) },Orientation.Horizontal,enabled=!editing,onDragStarted={dragging=true},onDragStopped={dragging=false;offset=if(offset < -width/3) -width else 0f})
                .semantics { customActions=listOf(CustomAccessibilityAction("Show delete") {offset=-width;true}) }
                .clickable(enabled=!editing && (series || (episode && online) || (!episode && ready)),
                    onClickLabel=if(episode) "Open ${item.title}" else null,
                    onClick = hapticClick { if(offset<0) offset=0f else open() })
                .padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Box(Modifier.width(112.dp).height(70.dp).clip(RoundedCornerShape(4.dp)),contentAlignment=Alignment.Center) {
                    RemoteImage(item.landscape.ifBlank {item.poster},null,Modifier.fillMaxSize(),scale=androidx.compose.ui.layout.ContentScale.Fit)
                    if(!series && (ready || (episode && online))) {
                        IconButton(
                            enabled=!editing,
                            onClick=hapticClick { if(offset<0) offset=0f else play() },
                            colors=IconButtonDefaults.iconButtonColors(containerColor=Color.Black.copy(alpha=.72f),contentColor=Color.White)
                        ) {
                            Icon(Icons.Rounded.PlayArrow,
                                when {
                                    !episode -> "Watch offline"
                                    item.mediaType == MediaType.ANIME -> "Play ${item.title}, episode ${item.episode}"
                                    else -> "Play ${item.title}, season ${item.season} episode ${item.episode}"
                                })
                        }
                    }
                }
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                    Text(if(episode) "${item.episode}. ${item.episodeTitle.ifBlank { "Episode ${item.episode}" }}" else item.title,style=MaterialTheme.typography.titleSmall,maxLines=2,overflow=TextOverflow.Ellipsis)
                    Text(if(series) "${group.size} episode${if(group.size==1) "" else "s"} · $status" else status,style=MaterialTheme.typography.bodySmall,color=Muted,maxLines=1,overflow=TextOverflow.Ellipsis)
                    if(!ready) LinearProgressIndicator(progress={if(total>0) (bytes.toFloat()/total).coerceIn(0f,1f) else 0f},modifier=Modifier.fillMaxWidth().height(3.dp),color=StreamRed,trackColor=Muted.copy(alpha=.25f),gapSize=0.dp,strokeCap=StrokeCap.Butt,drawStopIndicator={})
                }
                if(series) Icon(Icons.Rounded.ChevronRight,"View episodes",Modifier.padding(end=8.dp))
                else if(ready) Icon(Icons.Rounded.DownloadDone,"Downloaded",Modifier.padding(end=8.dp).size(24.dp))
                else if(progressAction != null) IconButton(enabled=!editing && (progressAction==DownloadProgressAction.Pause || online),
                    onClick=hapticClick {DownloadStore.command(context,progressAction.command,item.key)},
                    modifier=Modifier.semantics {contentDescription=progressAction.label}) { DownloadStatusIcon(item) }
            }
        }
        if(item.error.isNotBlank() && online && !series) Text(item.error,style=MaterialTheme.typography.bodySmall,color=Muted,modifier=Modifier.padding(start=124.dp,top=4.dp))
    }
}

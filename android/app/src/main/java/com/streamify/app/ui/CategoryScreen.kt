package com.streamify.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.streamify.app.LoadState
import com.streamify.app.PlayerActivity
import com.streamify.app.StreamifyViewModel
import com.streamify.app.data.*
import kotlinx.coroutines.CancellationException

/** Independent browse feeds: opening a category never changes or focuses Search. */
@Composable
fun CategoryScreen(vm: StreamifyViewModel, type: MediaType) {
    val title = when (type) { MediaType.MOVIE -> "Movies"; MediaType.TV -> "Shows"; MediaType.ANIME -> "Anime" }
    var category by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val context = LocalContext.current
    val genres by produceState<List<Pair<String, String>>>(emptyList(), type, vm.catalogRevision) {
        value = if (type == MediaType.ANIME) listOf("Action", "Adventure", "Comedy", "Drama", "Fantasy", "Romance", "Sci-Fi", "Sports", "Thriller").map { it to it }
        else try { vm.repository.genres(type).map { it.id.toString() to it.name } } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
    }
    val tint = when (type) { MediaType.MOVIE -> Color(0xFF23352D); MediaType.TV -> Color(0xFF24344E); MediaType.ANIME -> Color(0xFF452C4E) }
    val gridKey = "category-grid:${type.name}:$category:${vm.catalogRevision}"
    var grid by remember(gridKey) { mutableStateOf(vm.discoveryCache[gridKey]?.data) }
    var loading by remember(gridKey) { mutableStateOf(false) }
    var error by remember(gridKey) { mutableStateOf<String?>(null) }
    var retry by remember(gridKey) { mutableIntStateOf(0) }
    var handledEmptyRetry by remember(gridKey) { mutableIntStateOf(0) }
    var autoBlocked by remember(gridKey) { mutableStateOf(false) }
    val nearEnd by remember { derivedStateOf {
        (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= list.layoutInfo.totalItemsCount - 4
    } }
    LaunchedEffect(gridKey, nearEnd, retry, grid?.page) {
        if (!nearEnd || loading || error != null || (grid != null && grid!!.page >= grid!!.pages) || ((autoBlocked || grid?.items?.isEmpty() == true) && retry <= handledEmptyRetry)) return@LaunchedEffect
        loading = true
        handledEmptyRetry = retry
        try {
            val next = categoryPage(vm, type, category, false, (grid?.page ?: 0) + 1)
            autoBlocked = next.items.isEmpty()
            grid = next.copy(items = (grid?.items.orEmpty() + next.items).distinctBy { it.key })
            vm.discoveryCache[gridKey] = LoadState(grid)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "Unable to load more titles" }
        finally { loading = false }
    }
    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(tint, Canvas), endY = 1200f))) {
        Box(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 16.dp)) {
            FilledTonalIconButton(onClick = hapticClick { vm.tab = "Home" }, modifier = Modifier.align(Alignment.CenterStart)) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to home")
            }
            Text(title, Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Row(Modifier.align(Alignment.CenterEnd)) {
        com.streamify.app.downloads.DownloadsToolbarButton()
            IconButton(onClick = hapticClick { vm.browse(type); vm.openMediaSearch() }) {
                Icon(Icons.Rounded.Search, "Search $title")
            }
            }
        }
        LazyColumn(state = list, contentPadding = PaddingValues(bottom = 116.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            item(key = "categories") {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Box {
                        Button(onClick = hapticClick { menu = true }, shape = CircleShape, colors = ButtonDefaults.buttonColors(containerColor = Color.White.copy(alpha = .16f), contentColor = Color.White)) {
                            Text(genres.firstOrNull { it.first == category }?.second ?: "Categories")
                            Spacer(Modifier.width(12.dp)); Icon(Icons.Rounded.ExpandMore, null)
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("All $title") }, onClick = hapticClick { category = ""; menu = false })
                            genres.forEach { (id, label) -> DropdownMenuItem(text = { Text(label) }, onClick = hapticClick { category = id; menu = false }) }
                        }
                    }
                }
            }
            item(key = "featured:$category") {
                CategoryFeed(vm, type, category, false) { media ->
                    media.firstOrNull()?.let { featured ->
                        FeaturedHero(featured, details = { vm.selected = featured }, play = {
                            val previous = vm.history.firstOrNull { it.media.key == featured.key && !it.completed }
                            val season = previous?.season ?: 1; val episode = previous?.episode ?: 1
                            vm.record(featured, season, episode)
                            context.startActivity(PlayerActivity.mediaIntent(context, featured, season, episode, vm.store.serverId))
                        }, save = { vm.toggleSaved(featured) }, saved = vm.saved.any { it.key == featured.key })
                        Spacer(Modifier.height(24.dp))
                        MediaShelf("Popular $title", media) { vm.selected = it }
                    }
                }
            }
            item(key = "rated:$category") {
                CategoryFeed(vm, type, category, true) { media -> MediaShelf("Top rated $title", media) { vm.selected = it } }
            }
            item(key = "explore-heading") { Text("Explore $title", Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
            items(grid?.items.orEmpty().filter { it.releasedForBrowsing() }.chunked(3), key = { "grid:${it.first().key}" }) { row ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { media -> MediaPoster(media, { vm.selected = media }, Modifier.weight(1f), roomy = true) }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            item(key = "grid-status") {
                if (loading) Loading()
                error?.let { ErrorBanner(it) { error = null; retry++ } }
                if (grid?.items?.isEmpty() == true && !loading) {
                    Text("No released titles on this page.", Modifier.padding(20.dp), color = Muted)
                }
                if ((autoBlocked || grid?.items?.isEmpty() == true) && !loading && error == null && grid != null && grid!!.page < grid!!.pages)
                    SecondaryButton(onClick = { retry++ }) { Text("Load more") }
            }
            item { Text(if (type == MediaType.ANIME) "Anime catalog by AniList" else "Film and series data by TMDB", Modifier.padding(horizontal = 20.dp), color = Muted, style = MaterialTheme.typography.labelSmall) }
        }
    }
}

@Composable
private fun CategoryFeed(vm: StreamifyViewModel, type: MediaType, genre: String, rated: Boolean, content: @Composable (List<Media>) -> Unit) {
    val key = "category:${type.name}:$genre:$rated:${vm.catalogRevision}"
    var retry by remember { mutableIntStateOf(0) }
    val state by produceState(vm.discoveryCache[key] ?: LoadState<MediaPage>(loading = true), key, retry) {
        value = vm.discoveryCache[key] ?: LoadState(loading = true)
        if (value.data != null) return@produceState
        try {
            val page = categoryPage(vm, type, genre, rated, 1)
            value = LoadState(page); vm.discoveryCache[key] = value
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { value = LoadState(error = e.message ?: "Unable to load titles") }
    }
    Column {
        if (state.loading) Loading()
        state.error?.let { ErrorBanner(it) { retry++ } }
        state.data?.items?.filter { it.releasedForBrowsing() }?.let { if (it.isEmpty()) Text("No titles in this category yet.", Modifier.padding(20.dp), color = Muted) else content(it) }
    }
}

private suspend fun categoryPage(vm: StreamifyViewModel, type: MediaType, genre: String, rated: Boolean, page: Int): MediaPage {
    val key = "category-page:${type.name}:$genre:$rated:$page:${vm.catalogRevision}"
    vm.discoveryCache[key]?.data?.let { return it }
    val result = if (type == MediaType.ANIME) AnimeCatalog.catalog(page, "", rated, genre.ifBlank { null })
    else if (genre.isBlank()) vm.repository.catalog("${type.path}/${if (rated) "top_rated" else "popular"}", type, page = page)
    else vm.repository.catalog("discover/${type.path}", type, page = page, params = mapOf("with_genres" to genre, "sort_by" to if (rated) "vote_average.desc" else "popularity.desc", "vote_count.gte" to "200"))
    vm.discoveryCache[key] = LoadState(result)
    return result
}

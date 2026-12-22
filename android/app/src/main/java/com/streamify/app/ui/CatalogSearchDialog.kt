package com.streamify.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp
import com.streamify.app.StreamifyViewModel
import com.streamify.app.data.Genre
import com.streamify.app.data.MediaType
import com.streamify.app.data.catalogProviders
import kotlinx.coroutines.launch

@Composable
fun CatalogSearchDialog(vm: StreamifyViewModel, origin: Rect, genres: List<Genre>, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val expansion = remember { Animatable(0f) }
    var target by remember { mutableStateOf(Rect.Zero) }
    var closing by remember { mutableStateOf(false) }
    val suggestionGenres = if (vm.browseType == MediaType.TV && !vm.browseAll)
        listOf(10759 to "Action", 35 to "Comedy", 18 to "Drama", 10765 to "Sci-Fi", 9648 to "Mystery")
    else listOf(28 to "Action", 35 to "Comedy", 18 to "Drama", 878 to "Sci-Fi", 9648 to "Mystery")
    val availableGenres = genres.associate { it.id to it.name }
    fun discover(genre: Int = vm.browseGenre, provider: Int = vm.browseProvider) {
        if (vm.browseAll) vm.searchScope(MediaType.MOVIE)
        vm.filterCatalog(genre = genre, provider = provider)
    }
    val close = {
        if (!closing) {
            closing = true
            scope.launch { expansion.animateTo(0f, tween(180)); vm.search(""); dismiss() }
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Canvas).statusBarsPadding().navigationBarsPadding().imePadding()) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 48.dp).graphicsLayer { alpha = expansion.value }) {
                SecondaryButton(onClick = close, shape = CircleShape, modifier = Modifier.align(Alignment.CenterStart).height(44.dp).semantics { contentDescription = "Close search" },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha=.06f), contentColor = MaterialTheme.colorScheme.onSurface)) { Text("Cancel") }
                Text("Search", Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleMedium)
            }
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                PageSearchField(vm.query, vm::search, "Movies, series & anime",
                    Modifier.fillMaxWidth().focusRequester(focus).onGloballyPositioned { target = it.boundsInWindow() }
                        .graphicsLayer {
                            val from = if (origin.width > 0 && target.width > 0) origin else target
                            val remaining = 1 - expansion.value
                            transformOrigin = TransformOrigin(0f, 0f)
                            translationX = (from.left - target.left) * remaining
                            translationY = (from.top - target.top) * remaining
                            scaleX = 1 + (if (target.width > 0) from.width / target.width - 1 else 0f) * remaining
                            scaleY = 1 + (if (target.height > 0) from.height / target.height - 1 else 0f) * remaining
                        })
            }
            if (expansion.value > .6f && !closing) {
                val hasQuery = vm.query.isNotBlank()
                LazyVerticalGrid(catalogGridCells(), Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                item { FilterPill("All", vm.browseAll, { vm.searchScope(null) }) }
                                item { FilterPill("Movies", !vm.browseAll && vm.browseType == MediaType.MOVIE, { vm.searchScope(MediaType.MOVIE) }) }
                                item { FilterPill("Series", !vm.browseAll && vm.browseType == MediaType.TV, { vm.searchScope(MediaType.TV) }) }
                                item { FilterPill("Anime", !vm.browseAll && vm.browseType == MediaType.ANIME, { vm.searchScope(MediaType.ANIME) }) }
                            }
                            if (!hasQuery && vm.searches.isNotEmpty()) {
                                Text("Recent searches", style = MaterialTheme.typography.titleSmall, color = Muted)
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(vm.searches) { term -> FilterPill(term, false, { vm.search(term) }) }
                                }
                            }
                        }
                    }
                    if (!hasQuery) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (vm.browseAll || vm.browseType != MediaType.ANIME) {
                                    Text("Genres", color = Muted, style = MaterialTheme.typography.labelMedium)
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        items(suggestionGenres) { (id, label) ->
                                            FilterPill(availableGenres[id] ?: label, vm.browseGenre == id, {
                                                discover(genre = if (vm.browseGenre == id) 0 else id)
                                            })
                                        }
                                    }
                                    Text("Providers", color = Muted, style = MaterialTheme.typography.labelMedium)
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        items(catalogProviders) { provider ->
                                            FilterPill(provider.name, vm.browseProvider == provider.id, {
                                                discover(provider = if (vm.browseProvider == provider.id) 0 else provider.id)
                                            })
                                        }
                                    }
                                }
                                Text(if (vm.browseGenre > 0 || vm.browseProvider > 0) "Matches" else "Popular right now", style = MaterialTheme.typography.titleSmall)
                            }
                        }
                    }
                    items(vm.catalog.data?.items.orEmpty(), key = { it.key }) { media ->
                        MediaPoster(media, onClick = {
                            if (hasQuery) vm.rememberSearch()
                            dismiss()
                            vm.selected = media
                        }, roomy = hasQuery)
                    }
                    vm.catalog.error?.let { message -> item(span = { GridItemSpan(maxLineSpan) }) { ErrorBanner(message) { vm.loadCatalog() } } }
                    if (vm.catalog.loading) item(span = { GridItemSpan(maxLineSpan) }) { Loading() }
                    if (!vm.catalog.loading && vm.catalog.error == null && vm.catalog.data?.items?.isEmpty() == true) item(span = { GridItemSpan(maxLineSpan) }) {
                        if (hasQuery) Message("No matches", "Try a different title or change your filters.")
                        else Text("No titles match these filters.", color = Muted)
                    }
                    if (!vm.catalog.loading && (vm.catalog.data?.page ?: 1) < (vm.catalog.data?.pages ?: 1)) item(span = { GridItemSpan(maxLineSpan) }) {
                        SecondaryButton(onClick = { vm.loadCatalog(more = true) }, modifier = Modifier.fillMaxWidth()) { Text("Load more") }
                    }
                }
            }
        }
        LaunchedEffect(Unit) {
            if (vm.query.isBlank()) vm.loadCatalog()
            expansion.animateTo(1f, tween(240))
            focus.requestFocus()
        }
    }
}

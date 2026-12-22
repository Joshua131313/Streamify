package com.streamify.app

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.streamify.app.data.*
import com.streamify.app.data.Collection
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.time.LocalDate
import kotlin.coroutines.coroutineContext

data class Shelf(val title: String, val items: List<Media>)
data class LoadState<T>(val data: T? = null, val loading: Boolean = false, val error: String? = null)
sealed interface Destination {
    data class MediaDetail(val media: Media) : Destination
    data class GameDetail(val game: Game) : Destination
    data object Collections : Destination
    data object MultiWatch : Destination
    data object Account : Destination
    data object Preferences : Destination
    data class CollectionDetail(val collection: Collection) : Destination
    data class PersonDetail(val id: Int) : Destination
    data class TeamDetail(val league: League, val team: Team) : Destination
}

data class NavigationEntry(val id: Long, val destination: Destination)

class StreamifyViewModel @JvmOverloads constructor(application: Application, accountsOverride: AccountRepository? = null,
    repositoryOverride: StreamifyRepository? = null, private val nowMillis: () -> Long = System::currentTimeMillis) : AndroidViewModel(application) {
    val accounts = accountsOverride ?: AccountRepository.get(application)
    val store = accounts.store
    val profiles = requireNotNull(accounts.profiles)
    var profileState by mutableStateOf(profiles.state.value); private set
    var hasChosenProfile by mutableStateOf(false); private set
    var profileTransition by mutableStateOf<AppProfile?>(null); private set
    private var profileSwitchJob: Job? = null
    var account by mutableStateOf(accounts.account.value); private set
    internal var catalogCredential by mutableStateOf(accounts.catalogCredential.value); private set
    val repository = repositoryOverride ?: StreamifyRepository(store)
    val multiWatch = mutableStateListOf<Stream>()
    fun queueStream(stream: Stream) { if (multiWatch.none { it.url == stream.url } && multiWatch.size < 4) multiWatch.add(stream) }
    var rootScrollRequest by mutableStateOf(0)
    var tab by mutableStateOf("Home")
    private val destinations = mutableStateListOf<NavigationEntry>()
    private var nextDestinationId = 0L
    val navigationEntries: List<NavigationEntry> get() = destinations.toList()
    val destination get() = destinations.lastOrNull()?.destination
    fun navigate(screen: Destination) { destinations.add(NavigationEntry(++nextDestinationId, screen)) }
    fun returnHome() { destinations.clear(); tab = "Home" }
    fun back() { if (destinations.isNotEmpty()) destinations.removeAt(destinations.lastIndex) }
    var selected: Media?
        get() = (destination as? Destination.MediaDetail)?.media
        set(value) { if (value == null) back() else navigate(Destination.MediaDetail(value)) }
    var selectedGame: Game?
        get() = (destination as? Destination.GameDetail)?.game
        set(value) { if (value == null) back() else navigate(Destination.GameDetail(value)) }
    var saved by mutableStateOf(store.saved); private set
    var history by mutableStateOf(store.history); private set
    var favorites by mutableStateOf(store.favorites); private set
    var home by mutableStateOf(LoadState<List<Shelf>>()); private set
    var catalog by mutableStateOf(LoadState<MediaPage>()); private set
    var sports by mutableStateOf(LoadState<Schedule>()); private set
    var query by mutableStateOf(""); private set
    var browseType by mutableStateOf(MediaType.MOVIE); private set
    var browseAll by mutableStateOf(true); private set
    var browseSort by mutableStateOf("popular"); private set
    var browseGenre by mutableStateOf(0); private set
    var browseProvider by mutableStateOf(0); private set
    var providerBrowseEntry by mutableStateOf(0); private set
    var searches by mutableStateOf(store.searches); private set
    var sportsSearchRequested by mutableStateOf(false)
    var catalogSearchOpen by mutableStateOf(false)
    fun openMediaSearch() { catalogSearchOpen = true; tab = "Browse" }
    val discoveryCache = mutableMapOf<String, LoadState<MediaPage>>()
    var selectedLeagues by mutableStateOf(League.entries.toSet()); private set
    val league: League? get() = selectedLeagues.singleOrNull()
    var day by mutableStateOf(LocalDate.now()); private set
    private var sportsToday = LocalDate.now()
    private var followSportsToday = true
    var settingsRevision by mutableStateOf(0); private set
    internal var catalogRevision by mutableStateOf(0); private set
    private var homeJob: Job? = null
    private var catalogJob: Job? = null
    private var catalogDay = LocalDate.now()
    private var sportsJob: Job? = null
    private var loadedSportsKey: Pair<Set<League>, LocalDate>? = null
    private val sportsScheduleCache = linkedMapOf<Pair<Set<League>, LocalDate>, Schedule>()
    private val sportsFetchedAt = mutableMapOf<Pair<Set<League>, LocalDate>, Long>()

    init {
        var appliedKey = store.tmdbKey
        loadHome()
        viewModelScope.launch { accounts.account.collect { account = it } }
        viewModelScope.launch {
            accounts.catalogCredential.collect { next ->
                val key = store.tmdbKey
                if (appliedKey != key || catalogCredential.owner != next.owner) {
                    appliedKey = key
                    discoveryCache.clear()
                    catalogRevision++
                    settingsRevision++
                    loadHome()
                    loadCatalog()
                }
                catalogCredential = next
            }
        }
        viewModelScope.launch { accounts.library.collect { saved = it.saved; history = it.history; favorites = it.favorites; searches = it.searches } }
        viewModelScope.launch { profiles.state.collect { next ->
            if (profileState.context != next.context) {
                returnHome(); catalogSearchOpen = false; query = ""; sportsSearchRequested = false
                browseGenre = 0; browseProvider = 0; settingsRevision++
                // The public catalog and schedules remain warm while private library/preferences change.
                saved = store.saved; history = store.history; favorites = store.favorites; searches = store.searches
            }
            profileState = next
        } }
        viewModelScope.launch { accounts.signInCompleted.collect { hasChosenProfile = true; returnHome() } }
    }

    fun loadHome() {
        homeJob?.cancel()
        homeJob = viewModelScope.launch {
            home = LoadState(home.data, loading = true)
            val shelves = listOf(Triple("TOP 10 Today", "trending/all/day", null),
                Triple("Popular movies", "movie/popular", MediaType.MOVIE), Triple("Series to get into", "tv/popular", MediaType.TV),
                Triple("Top rated", "movie/top_rated", MediaType.MOVIE))
            val results = shelves.map { (name, path, type) -> async {
                try { Result.success(Shelf(name, repository.catalog(path, type).items)) }
                catch (error: Exception) { coroutineContext.ensureActive(); Result.failure<Shelf>(error) }
            } }.awaitAll()
            home = LoadState(results.mapNotNull { it.getOrNull() }.takeIf { it.isNotEmpty() }, error =
                if (results.any { it.isFailure }) results.first { it.isFailure }.exceptionOrNull()?.localizedMessage else null)
        }
    }

    fun search(value: String) { query = value; loadCatalog(debounce = true) }
    fun rememberSearch() { accounts.rememberSearch(query) }
    fun clearSearches() { viewModelScope.launch { try { accounts.clearSearches() } catch (error: Exception) { coroutineContext.ensureActive(); accounts.showError(error) } } }
    fun refreshLocal() {
        history = store.history
        val today = LocalDate.now()
        if (today != catalogDay) {
            catalogDay = today
            discoveryCache.clear()
            catalogRevision++
            loadHome()
            loadCatalog()
        }
        if (profileState.owner != null && !profileState.busy && profileState.status != "Profile preferences synced") profiles.retrySync()
    }
    fun showProfiles() { catalogSearchOpen = false; profiles.showChooser() }
    fun chooseProfile(id: String) {
        if (profileSwitchJob?.isActive == true) return
        val profile = profileState.profiles.firstOrNull { it.id == id } ?: return
        val requestedOwner = profileState.owner
        profileSwitchJob = viewModelScope.launch {
            try {
                profileTransition = profile
                delay(200)
                if (profileState.owner != requestedOwner || profileState.profiles.none { it.id == id }) {
                    return@launch
                }
                profiles.select(id); hasChosenProfile = true; returnHome()
                delay(300)
            } finally { profileTransition = null }
        }
    }
    fun filterCatalog(genre: Int = browseGenre, provider: Int = browseProvider) { browseGenre = genre; browseProvider = provider; loadCatalog() }
    fun browseByProvider(provider: Int) {
        browseAll = false
        browseType = MediaType.MOVIE
        browseSort = "popular"
        browseGenre = 0
        browseProvider = provider
        query = ""
        catalogSearchOpen = false
        providerBrowseEntry++
        tab = "Browse"
        loadCatalog()
    }
    fun browse(type: MediaType = browseType, sort: String = browseSort) {
        if (type != browseType) browseGenre = 0
        browseAll = false; browseType = type; browseSort = sort; query = ""; loadCatalog()
    }
    fun browseAllMedia() { browseAll = true; browseGenre = 0; browseProvider = 0; query = ""; loadCatalog() }
    fun searchScope(type: MediaType?) { browseAll = type == null; if (type != null) browseType = type; browseGenre = 0; browseProvider = 0; loadCatalog() }
    fun clearWatchHistory() { history.toList().forEach { removeHistory(it.media) } }
    fun loadCatalog(more: Boolean = false, debounce: Boolean = false) {
        if (more && (catalog.loading || (catalog.data?.page ?: 1) >= (catalog.data?.pages ?: 1))) return
        catalogJob?.cancel()
        val previous = if (more) catalog.data else null
        catalogJob = viewModelScope.launch {
            catalog = LoadState(previous, loading = true)
            if (debounce) delay(350)
            try {
                val text = query.trim()
                val filtered = browseGenre > 0 || browseProvider > 0
                val params = if (filtered) mapOf("with_genres" to browseGenre.takeIf { it > 0 }?.toString().orEmpty(),
                    "with_watch_providers" to browseProvider.takeIf { it > 0 }?.toString().orEmpty(), "watch_region" to "US",
                    "sort_by" to if (browseSort == "top_rated") "vote_average.desc" else "popularity.desc", "vote_count.gte" to "100") else emptyMap()
                val result = if (!browseAll && browseType == MediaType.ANIME) AnimeCatalog.catalog((previous?.page ?: 0) + 1, text, browseSort == "top_rated") else repository.catalog(
                    if (text.isNotBlank()) (if (browseAll) "search/multi" else "search/${browseType.path}")
                    else if (browseAll) "trending/all/day" else if (filtered) "discover/${browseType.path}" else "${browseType.path}/$browseSort",
                    if (browseAll) null else browseType, (previous?.page ?: 0) + 1, text, if (browseAll) emptyMap() else params)
                catalog = LoadState(result.copy(items = ((previous?.items ?: emptyList()) + result.items).distinctBy { it.key }))
            } catch (error: Exception) { coroutineContext.ensureActive(); catalog = LoadState(previous, error = error.localizedMessage) }
        }
    }

    fun chooseLeague(value: League?) = chooseLeagues(value?.let { setOf(it) } ?: League.entries.toSet())
    fun chooseLeagues(values: Set<League>) {
        selectedLeagues = effectiveLeagueSelection(values).toSet()
        loadSports()
    }
    fun setSportsLiveDay(enabled: Boolean) { followSportsToday = enabled }
    fun chooseDay(value: LocalDate) {
        sportsToday = LocalDate.now()
        day = value.coerceIn(sportsToday.minusDays(2), sportsToday.plusDays(13))
        followSportsToday = day == sportsToday
        loadSports()
    }
    fun loadSports(refresh: Boolean = false) {
        val today = LocalDate.now()
        day = sportsDayAfterRollover(day, sportsToday, today, followToday = followSportsToday)
        sportsToday = today
        val requestedLeagues = selectedLeagues
        val requestedLeague = requestedLeagues.singleOrNull()
        val requestedDate = day
        val requestedKey = requestedLeagues to requestedDate
        if (!refresh && loadedSportsKey == requestedKey && sportsJob?.isActive == true) return
        sportsJob?.cancel()
        val retained = if (loadedSportsKey == requestedKey) sports.data else sportsScheduleCache[requestedKey]
        val cachedAt = sportsFetchedAt[requestedKey]
        if (!refresh && retained != null && cachedAt != null && nowMillis() - cachedAt in 0L until 30_000L) {
            loadedSportsKey = requestedKey
            sports = LoadState(retained)
            return
        }
        sportsJob = viewModelScope.launch {
            sports = LoadState(retained, loading = retained == null)
            loadedSportsKey = requestedKey
            try {
                val base = if (requestedLeague != null) repository.schedule(requestedLeague, requestedDate)
                else {
                    val results = requestedLeagues.map { item -> async {
                        try { Result.success(repository.schedule(item, requestedDate)) }
                        catch (error: Exception) { coroutineContext.ensureActive(); Result.failure<Schedule>(error) }
                    } }.awaitAll()
                    if (results.all { it.isFailure }) throw results.first().exceptionOrNull()!!
                    Schedule(results.flatMap { it.getOrNull()?.games.orEmpty() }.sortedBy { it.date }, results.any { it.isFailure || it.getOrNull()?.partial == true })
                }
                coroutineContext.ensureActive()
                if (day != requestedDate || selectedLeagues != requestedLeagues) return@launch
                loadedSportsKey = requestedKey
                sportsScheduleCache[requestedKey] = base
                sportsFetchedAt[requestedKey] = nowMillis()
                sports = LoadState(base)
                // Cards become usable before optional live metadata is requested.
                val enriched = repository.enrichLiveGames(base.games, requestedDate, refresh)
                coroutineContext.ensureActive()
                if (day != requestedDate || selectedLeagues != requestedLeagues) return@launch
                val complete = base.copy(games = enriched)
                sportsScheduleCache[requestedKey] = complete
                while (sportsScheduleCache.size > 12) {
                    val oldest = sportsScheduleCache.keys.first()
                    sportsScheduleCache.remove(oldest); sportsFetchedAt.remove(oldest)
                }
                sports = LoadState(complete)
            }
            catch (error: Exception) {
                coroutineContext.ensureActive()
                if (day == requestedDate && selectedLeagues == requestedLeagues) sports = LoadState(sports.data, error = error.localizedMessage)
            }
        }
    }
    fun stopSportsRefresh() { sportsJob?.cancel(); sports = sports.copy(loading = false) }
    fun toggleSaved(media: Media) = accounts.toggleSaved(media)
    fun record(media: Media, season: Int = 1, episode: Int = 1) = accounts.record(media, season, episode)
    fun removeHistory(media: Media) = accounts.removeHistory(media)
    fun toggleTeam(league: League, team: Team) = accounts.toggleTeam(league, team)
    fun setLiveTeamAlerts(enabled:Boolean){store.liveTeamAlerts=enabled;settingsRevision++}
    fun isFollowing(league: League, team: Team) = accounts.isFollowing(league, team, favorites)
    fun saveSettings(key: String?, api: String, server: String?, catalogOwner: String?): String? {
        if (store.currentAccountID != catalogOwner) return "The account changed. Open settings and try again."
        key?.let { accounts.saveCatalogCredential(catalogOwner, it)?.let { error -> return error } }
        store.apiBase = api
        server?.let { store.serverId = it }
        settingsRevision++; loadHome(); loadCatalog(); loadSports(refresh = true)
        return null
    }
}

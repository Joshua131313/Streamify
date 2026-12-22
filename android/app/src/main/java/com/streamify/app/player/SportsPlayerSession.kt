package com.streamify.app.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.streamify.app.data.*
import kotlinx.coroutines.*
import java.time.Instant
import java.time.LocalDate
import kotlin.coroutines.coroutineContext

internal data class SportsPlayerSelection(val game: Game, val sources: List<Stream>, val url: String)

/** Game selection resolves sources before touching the currently playing document. */
internal class SportsPlayerSession(
    val initialGame: Game,
    private val initialURL: String? = null,
    private val loadGames: suspend () -> Schedule,
    private val loadStreams: suspend (Game) -> List<Stream>,
    private val selected: (Game, String) -> Unit = { _, _ -> },
    private val preferredServer: () -> String? = { null },
    private val saveServer: (String) -> Unit = {},
    private val rememberInitialSource: Boolean = true,
    private val now: () -> Instant = Instant::now
) {
    var selection by mutableStateOf<SportsPlayerSelection?>(null); private set
    var liveGames by mutableStateOf(listOf(initialGame).filter { it.live || it.postgameWatchUntil(now()) != null }); private set
    private var openingGame by mutableStateOf(initialGame)
    val currentGame get() = selection?.game ?: openingGame
    var loading by mutableStateOf(false); private set
    var refreshing by mutableStateOf(false); private set
    var switchingKey by mutableStateOf<String?>(null); private set
    var error by mutableStateOf<String?>(null); private set
    var gamesError by mutableStateOf<String?>(null); private set
    private val remembered = mutableMapOf<String, String>()
    private var generation = 0
    private var closed = false

    suspend fun start() {
        val game = currentGame
        if (selection != null || loading || closed || !game.canWatch(now())) return
        loading = true; error = null
        val request = ++generation
        try {
            val sources = withTimeout(30_000) { loadStreams(game) }.validSources()
            coroutineContext.ensureActive()
            if (closed || request != generation || !currentGame.canWatch(now())) return
            val explicit = sources.firstOrNull { it.url == initialURL }
            val source = explicit ?: SportsServerPreference.source(sources, preferredServer())
            if (source == null) error = "No stream is available for this game yet."
            else {
                if (explicit != null && rememberInitialSource) saveServer(explicit.label)
                apply(currentGame, sources, source.url)
            }
        } catch (failure: Exception) {
            coroutineContext.ensureActive()
            if (!closed && request == generation) error = failure.localizedMessage ?: "Streams unavailable. Try again."
        } finally { if (request == generation) loading = false }
    }

    suspend fun refresh() {
        if (closed || refreshing) return
        refreshing = true
        try {
            val result = withTimeout(35_000) { loadGames() }
            coroutineContext.ensureActive()
            if (closed) return
            val snapshots = mergeSportsSnapshots(result.games)
            val current = currentGame
            snapshots.firstOrNull { it.key == current.key && parseTimestamp(it.date) == parseTimestamp(current.date) }?.let { update ->
                val fresh = update.preservingPresentation(current)
                openingGame = fresh
                // Change score/status metadata without opening a new document.
                selection = selection?.copy(game = fresh)
            }
            val instant = now()
            liveGames = snapshots.filter { it.live || it.postgameWatchUntil(instant) != null }
                .sortedWith(compareBy({ it.league.ordinal }, { it.date }, { it.key }))
            gamesError = if (result.partial) "Some leagues could not be refreshed." else null
        } catch (failure: Exception) {
            coroutineContext.ensureActive()
            if (!closed) gamesError = failure.localizedMessage ?: "Live games could not be refreshed."
        } finally { refreshing = false }
    }

    suspend fun chooseGame(game: Game) {
        if (closed || selection == null || selection?.game?.key == game.key) return
        val target = liveGames.firstOrNull { it.key == game.key && it.canWatch(now()) } ?: return
        val request = ++generation
        switchingKey = game.key; error = null
        try {
            val sources = withTimeout(30_000) { loadStreams(target) }.validSources()
            coroutineContext.ensureActive()
            if (closed || request != generation) return
            val latest = liveGames.firstOrNull { it.key == game.key && it.canWatch(now()) }
            if (latest == null) {
                error = "This game is no longer available. Your current stream is still playing."
                return
            }
            val source = sources.firstOrNull { it.url == remembered[game.key] } ?: SportsServerPreference.source(sources, preferredServer())
            if (source == null) error = "No stream is available for this game yet. Your current stream is still playing."
            else apply(latest, sources, source.url)
        } catch (failure: Exception) {
            coroutineContext.ensureActive()
            if (!closed && request == generation) error = failure.localizedMessage ?: "Couldn’t switch game. Your current stream is still playing."
        } finally { if (request == generation) switchingKey = null }
    }

    fun chooseSource(stream: Stream) {
        val current = selection ?: return
        if (closed || switchingKey != null || current.sources.none { it.url == stream.url }) return
        saveServer(stream.label)
        if (current.url == stream.url) return
        apply(current.game, current.sources, stream.url)
    }
    fun clearError() { error = null }
    fun close() { closed = true; generation++; switchingKey = null; loading = false }
    private fun apply(game: Game, sources: List<Stream>, url: String) {
        remembered[game.key] = url
        selection = SportsPlayerSelection(game, sources, url)
        selected(game, url)
    }
    private fun List<Stream>.validSources() = filter { httpsUrl(it.url) }.distinctBy { it.url }

    companion object {
        fun create(repository: StreamifyRepository, game: Game, initialURL: String?, selected: (Game, String) -> Unit, store: LocalStore, rememberInitialSource: Boolean = false): SportsPlayerSession {
            val profile = store.profileContext
            return SportsPlayerSession(sportsFinishObserver.latest(game), initialURL, loadGames = {
                val results = coroutineScope {
                    League.entries.map { league -> async {
                        try { Result.success(repository.schedule(league, LocalDate.now())) }
                        catch (failure: Exception) { coroutineContext.ensureActive(); Result.failure<Schedule>(failure) }
                    } }.awaitAll()
                }
                if (results.all { it.isFailure }) throw results.first().exceptionOrNull()!!
                Schedule(results.flatMap { it.getOrNull()?.games.orEmpty() }, results.any { it.isFailure || it.getOrNull()?.partial == true })
            }, loadStreams = repository::streams, selected = selected,
                preferredServer = { store.sportsServerPreference.takeIf { store.profileContext == profile } },
                saveServer = { if (store.profileContext == profile) store.sportsServerPreference = it },
                rememberInitialSource = rememberInitialSource)
        }
    }
}

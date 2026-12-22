package com.streamify.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Locale

enum class MediaType(val path: String, val label: String) { MOVIE("movie", "Movie"), TV("tv", "Series"), ANIME("anime", "Anime") }

data class Media(
    val id: Int, val type: MediaType, val title: String, val overview: String = "",
    val poster: String = "", val backdrop: String = "", val rating: Double = 0.0, val date: String = "", val genreIds: List<Int> = emptyList(),
    val releaseStatus: String = "", val popularity: Double = 0.0
) {
    val key get() = "${type.path}:$id"
    val year get() = date.take(4)
    fun image(wide: Boolean = false) = (if (wide) backdrop.ifBlank { poster } else poster)
        .let { if (it.startsWith("/")) "https://image.tmdb.org/t/p/${if (wide) "w780" else "w342"}$it" else it.takeIf { value -> httpsUrl(value) } }
    fun json() = JSONObject().put("id", id).put("media_type", type.path).put("title", title)
        .put("overview", overview).put("poster_path", poster).put("backdrop_path", backdrop)
        .put("vote_average", rating).put("release_date", date).put("genre_ids", JSONArray(genreIds)).put("release_status", releaseStatus).put("popularity", popularity)

    companion object {
        fun parse(json: JSONObject, type: MediaType? = null): Media? {
            val kind = type ?: when (json.text("media_type")) {
                "movie" -> MediaType.MOVIE
                "tv" -> MediaType.TV
                "anime" -> MediaType.ANIME
                else -> return null
            }
            if (json.optInt("id") <= 0) return null
            return Media(json.optInt("id"), kind, json.text("title").ifBlank { json.text("name") },
                json.text("overview"), json.text("poster_path"), json.text("backdrop_path"),
                json.optDouble("vote_average", 0.0), json.text("release_date").ifBlank { json.text("first_air_date") },
                json.optJSONArray("genre_ids")?.let { a -> (0 until a.length()).map { a.optInt(it) }.filter { it > 0 } }
                    ?: json.optJSONArray("genres").objects().map { it.optInt("id") }.filter { it > 0 }, json.text("release_status"),
                json.optDouble("popularity", 0.0).takeIf { it.isFinite() && it >= 0 } ?: 0.0)
        }
    }
}

data class MediaPage(val items: List<Media>, val page: Int, val pages: Int)
data class Season(val number: Int, val name: String, val count: Int)
data class Episode(val number: Int, val title: String, val overview: String, val still: String, val date: String, val runtime: Int = 0)
data class Credit(val name: String, val character: String, val image: String, val id: Int = 0)
data class Genre(val id: Int, val name: String)
data class CollectionMediaReference(val id: Int, val type: MediaType, val title: String) {
    val key get() = "${type.path}:$id"
}
data class Collection(val id: Int, val name: String, val backdrop: String, val genres: List<Int>, val featured: Boolean,
                      val includes: List<CollectionMediaReference> = emptyList()) {
    companion object {
        fun parse(item: JSONObject): Collection = Collection(item.getInt("id"), item.getString("name"),
            item.getString("backdrop").substringAfterLast('/'),
            item.optJSONArray("genres")?.let { values -> (0 until values.length()).map { values.getInt(it) } }.orEmpty(),
            item.optBoolean("featured"), item.optJSONArray("includes").objects().mapNotNull { reference ->
                val type = when (reference.text("kind")) { "movie" -> MediaType.MOVIE; "tv" -> MediaType.TV; else -> return@mapNotNull null }
                reference.optInt("id").takeIf { it > 0 }?.let { CollectionMediaReference(it, type, reference.text("title")) }
            }.distinctBy { it.key })
    }
}
data class CollectionDetails(val overview: String, val movies: List<Media>, val unavailableCount: Int = 0) {
    val mediaSummary get(): String {
        val movieCount = movies.count { it.type == MediaType.MOVIE }
        val seriesCount = movies.count { it.type == MediaType.TV }
        return listOfNotNull(if (movieCount > 0) "$movieCount ${if (movieCount == 1) "movie" else "movies"}" else null,
            if (seriesCount > 0) "$seriesCount series" else null).joinToString(" · ").ifBlank { "0 titles" }
    }
}

internal fun mergeCollectionTitles(base: List<Media>, additional: List<Media>): List<Media> =
    (base + additional).distinctBy { it.key }.sortedWith(compareBy<Media> { it.date.ifBlank { "9999" } }.thenBy { it.key })
data class Person(val name: String, val image: String, val biography: String, val birthday: String, val birthplace: String, val credits: List<Media>)
data class Provider(val id: Int, val name: String, val shortName: String = name)
val featuredCatalogProviders = listOf(
    Provider(8, "Netflix", "N"),
    Provider(9, "Amazon Prime Video", "Prime"),
    Provider(337, "Disney Plus", "Disney+"),
    Provider(350, "Apple TV+", "Apple TV"),
    Provider(15, "Hulu"),
    Provider(1899, "HBO Max", "Max"),
    Provider(2303, "Paramount Plus", "Paramount+")
)
val catalogProviders = featuredCatalogProviders + listOf(
    Provider(386, "Peacock Premium", "Peacock"),
    Provider(283, "Crunchyroll"),
    Provider(520, "Discovery+"),
    Provider(99, "Shudder"),
    Provider(151, "BritBox"),
    Provider(258, "Criterion Channel", "Criterion"),
    Provider(11, "MUBI"),
    Provider(188, "YouTube Premium", "YouTube"),
    Provider(207, "The Roku Channel", "Roku"),
    Provider(73, "Tubi TV", "Tubi"),
    Provider(300, "Pluto TV")
)
data class Details(val media: Media, val genres: String, val runtime: String, val seasons: List<Season>,
                   val cast: List<Credit>, val related: List<Media>, val trailer: String?)
data class History(val media: Media, val season: Int = 1, val episode: Int = 1, val watchedAt: Long = System.currentTimeMillis(), val positionSeconds: Double = 0.0, val durationSeconds: Double = 0.0) {
    val progress get() = if (durationSeconds > 0) (positionSeconds / durationSeconds).coerceIn(0.0, 1.0).toFloat() else 0f
    val completed get() = durationSeconds > 0 && progress >= .95f
    val resumable get() = positionSeconds >= 5 && durationSeconds > 0 && !completed
}

enum class League(val sport: String, val category: String) {
    NFL("football", "american-football"), NBA("basketball", "basketball"),
    WNBA("basketball", "basketball"), NHL("hockey", "hockey"), MLB("baseball", "baseball"),
    NCAAF("football", "american-football"), TENNIS("tennis", "tennis"),
    NCAAM("basketball", "basketball"), NCAAW("basketball", "basketball"),
    CFL("football", "american-football")
}
val sportsLeagueDisplayOrder = listOf(League.NHL, League.NBA, League.WNBA, League.NCAAM, League.NCAAW, League.NFL, League.CFL, League.NCAAF, League.TENNIS, League.MLB)
val League.displayName: String get() = when (this) { League.TENNIS -> "Tennis"; League.NCAAF -> "CFB"; League.NCAAM -> "NCAA Men"; League.NCAAW -> "NCAA Women"; else -> name }
val League.isCollegeBasketball: Boolean get() = this == League.NCAAM || this == League.NCAAW
internal val League.isCollege: Boolean get() = this == League.NCAAF || isCollegeBasketball
internal val League.profileKey: String get() = if (isCollegeBasketball) espnSlug else name.lowercase(Locale.ROOT)
data class Team(val id: String, val name: String, val abbreviation: String, val logo: String, val score: String, val record: String, val nickname: String = "", val streamNames: List<String> = emptyList(), val primaryColorHex: String? = null, val portrait: String? = null, val tennisMembers: List<TennisPlayerIdentity> = emptyList(), val rank: Int? = null) : java.io.Serializable
fun Team.rankedName(): String = rank?.takeIf { it in 1..25 }?.let { "#$it $name" } ?: name
/** Snapshot supplied by the feed; never inferred from the last scorer or defender. */
data class SportsLiveSituation(val period: Int? = null, val clock: String? = null, val possessionTeamId: String? = null,
    val downDistance: String? = null, val fieldPosition: String? = null, val fieldProgress: Double? = null,
    val hockey:HockeySituation? = null) : java.io.Serializable
data class Game(val id: String, val league: League, val date: String, val state: String, val status: String,
                val home: Team, val away: Team, val venue: String, val broadcasts: String, val link: String, val baseball: BaseballLive? = null,
                val liveSituation: SportsLiveSituation? = null, val tennis: TennisMatchInfo? = null,
                val broadcastLinks: List<SportsBroadcastLink> = emptyList(), val round: String = "",
                val endedAt: String? = null) : java.io.Serializable {
    val key get() = "${league.name}:$id"
    val live get() = state == "in"
    val possessionTeam: Team? get() = if (live && league.sport in setOf("football", "basketball"))
        listOf(away, home).firstOrNull { it.id.isNotBlank() && it.id == liveSituation?.possessionTeamId } else null
    val possessionOpponent: Team? get() = possessionTeam?.let { if (it.id == home.id) away else home }
    fun canWatch(now: java.time.Instant = java.time.Instant.now()): Boolean {
        if (live) return true
        if (state == "post") return postgameWatchUntil(now) != null
        if (tennis?.timeKnown == false) return false
        val start = parseTimestamp(date) ?: return false
        return state == "pre" && !start.isBefore(now) && !start.isAfter(now.plusSeconds(3600))
    }
    val localDate: LocalDate? get() = parseTimestamp(date)?.atZone(ZoneId.systemDefault())?.toLocalDate()
}
data class Schedule(val games: List<Game>, val partial: Boolean = false)
data class Stream(val label: String, val url: String)
data class StreamSource(val source: String, val id: String)
data class StreamMatch(val title: String, val category: String, val date: Long,
                       val home: String, val away: String, val sources: List<StreamSource>)

fun normalizeTeam(value: String): String = value.lowercase(Locale.ROOT)
    .replace(Regex("\\bst\\.? louis\\b"), "saint louis")
    .replace(Regex("\\bla\\b"), "los angeles").replace(Regex("[^a-z0-9]"), "")

fun findMatch(matches: List<StreamMatch>, game: Game, now: Long = System.currentTimeMillis()): StreamMatch? {
    if (game.league == League.NCAAF) return findCollegeFootballMatch(matches, game, now)
    // The retired category-only feed cannot distinguish men's/women's NCAA
    // fixtures. Current providers use explicit league or exact ESPN identity.
    if (game.league.isCollegeBasketball || game.league == League.CFL) return null
    val home = normalizeTeam(game.home.name)
    val away = normalizeTeam(game.away.name)
    if (home.isBlank() || away.isBlank()) return null
    return matches.filter {
        it.category == game.league.category && it.sources.isNotEmpty() &&
            (it.date == 1L || kotlin.math.abs(it.date - now) <= 18 * 60 * 60 * 1000L) &&
            ((listOf(normalizeTeam(it.home), normalizeTeam(it.away)).containsAll(listOf(home, away))) ||
                (normalizeTeam(it.title).contains(home) && normalizeTeam(it.title).contains(away)))
    }.minByOrNull { kotlin.math.abs(it.date - now) }
}

data class MediaServer(val id: String, val label: String, val movie: String, val tv: String) {
    fun url(media: Media, season: Int = 1, episode: Int = 1): String =
        (if (media.type == MediaType.MOVIE) movie else tv).replace("{id}", media.id.toString())
            .replace("{season}", season.coerceAtLeast(1).toString()).replace("{episode}", episode.coerceAtLeast(1).toString())
}

fun httpsUrl(value: String): Boolean = runCatching {
    val uri = URI(value)
    uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null
}.getOrDefault(false)
// ESPN frequently omits seconds (23:30Z); ISO_INSTANT parsing alone rejects that form.
fun parseTimestamp(value: String): Instant? = runCatching { OffsetDateTime.parse(value).toInstant() }.getOrNull()
fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key, "")
fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

enum class BaseballInningHalf(val label: String) { TOP("Top"), BOTTOM("Bottom"), MIDDLE("Middle"), END("End") }
data class BaseballLive(val first: Boolean?, val second: Boolean?, val third: Boolean?, val balls: Int?, val strikes: Int?, val outs: Int?,
    val batter: String, val headshot: String, val summary: String, val pitcher: String = "", val pitcherHeadshot: String = "", val pitcherSummary: String = "",
    val inning: Int? = null, val half: BaseballInningHalf? = null) : java.io.Serializable {
    val hasBaseData get() = first != null || second != null || third != null
}
internal fun parseBaseball(json: JSONObject?, espn: Boolean = false, status: JSONObject? = null): BaseballLive? {
    if (json == null) return null
    val bases = if (espn) json else json.optJSONObject("bases")
    fun base(name: String): Boolean? = bases?.let { val key = if (espn) "on" + name.replaceFirstChar(Char::uppercaseChar) else name; baseOccupied(it.opt(key)) }
    val batter = json.optJSONObject("batter")
    val athlete = batter?.optJSONObject("athlete") ?: batter
    val pitcher = json.optJSONObject("pitcher")
    val pitcherAthlete = pitcher?.optJSONObject("athlete") ?: pitcher
    return BaseballLive(base("first"), base("second"), base("third"), boundedInt(json.opt("balls"), 0..4), boundedInt(json.opt("strikes"), 0..3), boundedInt(json.opt("outs"), 0..3),
        athlete?.text(if (espn) "displayName" else "name").orEmpty().ifBlank { athlete?.text("shortName").orEmpty() },
        athlete?.optJSONObject("headshot")?.text("href") ?: athlete?.text("headshot").orEmpty(), batter?.text("summary").orEmpty(),
        pitcherAthlete?.text(if (espn) "displayName" else "name").orEmpty().ifBlank { pitcherAthlete?.text("shortName").orEmpty() },
        pitcherAthlete?.optJSONObject("headshot")?.text("href") ?: pitcherAthlete?.text("headshot").orEmpty(), pitcher?.text("summary").orEmpty(),
        boundedInt(status?.opt("period") ?: json.opt("inning"), 1..30),
        when ((status?.text("periodPrefix") ?: json.text("half")).lowercase(Locale.ROOT)) {
            "top" -> BaseballInningHalf.TOP; "bottom" -> BaseballInningHalf.BOTTOM
            "middle", "mid" -> BaseballInningHalf.MIDDLE; "end" -> BaseballInningHalf.END; else -> null
        })
}

fun Team.cardName(): String = nickname.ifBlank {
    val parts = name.split(" ")
    if (parts.takeLast(2).joinToString(" ") in setOf("Trail Blazers", "Blue Jays", "Red Sox", "White Sox", "Golden Knights", "Maple Leafs", "Red Wings")) parts.takeLast(2).joinToString(" ") else parts.lastOrNull().orEmpty()
}.ifBlank { abbreviation }

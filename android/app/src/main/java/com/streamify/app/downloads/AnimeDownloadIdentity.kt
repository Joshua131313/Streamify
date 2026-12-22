package com.streamify.app.downloads

import com.streamify.app.data.MediaType
import com.streamify.app.data.objects
import org.json.JSONObject

data class AnimeDownloadEpisode(val tmdbID: Int, val season: Int, val episode: Int) {
    init { require(tmdbID > 0 && (season == 0 && episode == 0 || season > 0 && episode > 0)) }
}

private data class AnimeRelease(val tmdbID: Int, val season: Int, val offset: Int, val episodeCount: Int)

// AniList lists separate parts, while TMDB numbers the episodes within a season.
// https://anilist.co/anime/16498 and https://www.themoviedb.org/tv/1429
private val verifiedAnimeReleases = mapOf(
    16498 to AnimeRelease(1429, 1, 0, 25),
    20958 to AnimeRelease(1429, 2, 0, 12),
    99147 to AnimeRelease(1429, 3, 0, 12),
    104578 to AnimeRelease(1429, 3, 12, 10),
    110277 to AnimeRelease(1429, 4, 0, 16),
    131681 to AnimeRelease(1429, 4, 16, 12),
)

internal fun animeDownloadEpisode(aniListID: Int, season: Int, episode: Int): AnimeDownloadEpisode? {
    val release = verifiedAnimeReleases[aniListID] ?: return null
    if (season != 1 || episode !in 1..release.episodeCount) return null
    return AnimeDownloadEpisode(release.tmdbID, release.season, episode + release.offset)
}

internal fun validAnimeDownloadRequest(aniListID: Int, season: Int, episode: Int): Boolean =
    aniListID > 0 && season == 1 && episode in 1..3000

internal suspend fun verifyAnimeDownloadEpisode(
    aniListID: Int,
    season: Int,
    episode: Int,
    loadMapping: suspend (Int) -> JSONObject?,
    tmdb: suspend (String, Map<String, String>) -> JSONObject,
): AnimeDownloadEpisode? {
    if (!validAnimeDownloadRequest(aniListID, season, episode)) return null
    animeDownloadEpisode(aniListID, season, episode)?.let { return it }
    val release = loadMapping(aniListID) ?: return null
    val mapping = release.optJSONObject("mappings") ?: return null
    if (catalogIdentityNumber(mapping, "anilist_id") != aniListID) return null
    val providerID = catalogIdentityNumber(mapping, "themoviedb_id") ?: return null
    val row = release.optJSONObject("episodes")?.optJSONObject(episode.toString()) ?: return null
    if (catalogIdentityNumber(row, "episode") != episode) return null

    if (mapping.optString("type") == "MOVIE") {
        val imdbID = mapping.optString("imdb_id")
        if (episode != 1 || !imdbID.matches(Regex("tt[0-9]{7,12}"))) return null
        val external = tmdb("movie/$providerID/external_ids", emptyMap())
        return AnimeDownloadEpisode(providerID, 0, 0).takeIf {
            catalogIdentityNumber(external, "id") == providerID && external.optString("imdb_id") == imdbID
        }
    }

    val tvdbSeries = catalogIdentityNumber(mapping, "thetvdb_id") ?: return null
    if (catalogIdentityNumber(row, "tvdbShowId") != tvdbSeries) return null
    val tvdbEpisode = catalogIdentityNumber(row, "tvdbId") ?: return null
    // TVDB and TMDB can use different season structures and episode numbering.
    val result = tmdb("find/$tvdbEpisode", mapOf("external_source" to "tvdb_id"))
    return result.optJSONArray("tv_episode_results").objects().mapNotNull { candidate ->
        if (candidate.optString("media_type") != "tv_episode" ||
            catalogIdentityNumber(candidate, "show_id") != providerID || catalogIdentityNumber(candidate, "id") == null) return@mapNotNull null
        val tmdbSeason = catalogIdentityNumber(candidate, "season_number") ?: return@mapNotNull null
        val tmdbEpisode = catalogIdentityNumber(candidate, "episode_number") ?: return@mapNotNull null
        AnimeDownloadEpisode(providerID, tmdbSeason, tmdbEpisode)
    }.distinct().singleOrNull()
}

private fun catalogIdentityNumber(value: JSONObject, key: String): Int? =
    value.opt(key)?.toString()?.toIntOrNull()?.takeIf { it > 0 }

internal fun downloadEpisodeLabel(type: MediaType, season: Int, episode: Int): String = when (type) {
    MediaType.MOVIE -> "Movie"
    MediaType.TV -> "Season $season · Episode $episode"
    MediaType.ANIME -> "Episode $episode"
}

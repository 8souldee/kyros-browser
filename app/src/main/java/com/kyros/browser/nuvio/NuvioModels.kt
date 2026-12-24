package com.kyros.browser.nuvio

data class NuvioAddon(
    val id: String,
    val name: String,
    val baseUrl: String,
    val description: String = "",
    val resources: List<String> = emptyList(),
    val types: List<String> = emptyList(),
    val enabled: Boolean = true
)

data class NuvioMetaItem(
    val id: String,
    val type: String,
    val title: String,
    val posterUrl: String = "",
    val backdropUrl: String = "",
    val releaseInfo: String = "",
    val imdbRating: String = "",
    val description: String = "",
    val genres: List<String> = emptyList(),
    val episodes: List<NuvioEpisode> = emptyList()
)

data class NuvioEpisode(
    val id: String,
    val season: Int,
    val episode: Int,
    val title: String,
    val released: String = ""
)

data class NuvioStream(
    val addonName: String,
    val title: String,
    val url: String,
    val externalUrl: String = "",
    val qualityTag: String = "",
    val infoHash: String = "",
    val fileIdx: Int? = null,
    val requestHeaders: Map<String, String> = emptyMap()
)

data class NuvioWatchEntry(
    val id: String,
    val type: String,
    val title: String,
    val posterUrl: String,
    val streamUrl: String,
    val episodeId: String = "",
    val episodeLabel: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val updatedMs: Long = System.currentTimeMillis()
)

enum class DebridProvider(val label: String) {
    NONE("None (Direct HTTPS Addons Only)"),
    TORBOX("TorBox"),
    REALDEBRID("Real-Debrid"),
    ALLDEBRID("AllDebrid")
}

package com.nuvio.tv.domain.contentfilter

/**
 * A title's TMDB facts, as the content filter reads them (Nuvio KE Spec 117 P3/P4, plus the US
 * age rating for Kable Killers' rating limits).
 */
data class TitleTags(
    val genreIds: Set<Int>,
    val keywordIds: Set<Int>,
    /** Keyword names, lowercased, in the same order as [keywordIds]. */
    val keywordNames: List<String>,
    val originalLanguage: String?,
    val adult: Boolean,
    /** US certification (G, PG-13, TV-MA...), or null when TMDB has none. */
    val usCertification: String? = null
)

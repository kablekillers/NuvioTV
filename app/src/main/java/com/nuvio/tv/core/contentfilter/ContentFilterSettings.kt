package com.nuvio.tv.core.contentfilter

import android.content.Context
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.security.MessageDigest

/**
 * Per-profile content filters and rating limits, ported in idea from Nuvio KE (Spec 64 rating limits,
 * Spec 117 content filter packs; GPL-3.0) and reshaped for Kable Killers:
 *
 * - Stored on this TV only, per profile, never synced (customer profiles already live per device).
 * - Guarded by one device "parental PIN" instead of KE's primary-profile rule, because on the
 *   customer login Profile 1 belongs to Kable Killers, and parents manage their own kids' profiles.
 */
enum class RatingLimit(val key: String, val label: String, val detail: String) {
    LITTLE_KIDS("little_kids", "Little kids", "Up to G and TV-G (TV-Y included)"),
    OLDER_KIDS("older_kids", "Older kids", "Up to PG and TV-PG (TV-Y7 included)"),
    TEENS("teens", "Teens", "Up to PG-13 and TV-14");

    /** The US ratings this limit allows. Anything else, unrated titles included, is hidden. */
    val allowed: Set<String>
        get() = when (this) {
            LITTLE_KIDS -> setOf("G", "TV-Y", "TV-G")
            OLDER_KIDS -> setOf("G", "TV-Y", "TV-G", "PG", "TV-PG", "TV-Y7", "TV-Y7-FV")
            TEENS -> setOf("G", "TV-Y", "TV-G", "PG", "TV-PG", "TV-Y7", "TV-Y7-FV", "PG-13", "TV-14")
        }

    fun allows(rating: String?): Boolean {
        val code = normalizeRating(rating) ?: return false
        return code in allowed
    }

    companion object {
        fun fromKey(key: String?): RatingLimit? = entries.firstOrNull { it.key == key }

        /** "PG-13", "pg13", "TV-14", "tv14", "US: PG" all read as their US code; others (NR, 16+) as null. */
        fun normalizeRating(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val cleaned = raw.substringAfterLast(':').trim().uppercase().replace(" ", "")
            val known = listOf("TV-Y7-FV", "TV-Y7", "TV-Y", "TV-G", "TV-PG", "TV-14", "TV-MA", "NC-17", "PG-13", "PG", "G", "R")
            known.firstOrNull { it == cleaned }?.let { return it }
            val noDash = cleaned.replace("-", "")
            return known.firstOrNull { it.replace("-", "") == noDash }
        }
    }
}

@Serializable
data class ProfileContentFilter(
    @SerialName("ratingLimit") val ratingLimitKey: String? = null,
    @SerialName("packs") val enabledPacks: Set<String> = emptySet(),
    @SerialName("myWords") val myWords: List<String> = emptyList()
) {
    val ratingLimit: RatingLimit? get() = RatingLimit.fromKey(ratingLimitKey)
    val isOff: Boolean get() = ratingLimit == null && enabledPacks.isEmpty() && myWords.isEmpty()
}

/** Device-local storage: profile id -> filters, plus the parental PIN (hashed). */
internal class ContentFilterStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val mapSerializer = MapSerializer(String.serializer(), ProfileContentFilter.serializer())

    fun readAll(): Map<Int, ProfileContentFilter> = runCatching {
        val raw = prefs.getString(KEY_FILTERS, null) ?: return emptyMap()
        json.decodeFromString(mapSerializer, raw).mapNotNull { (k, v) -> k.toIntOrNull()?.let { it to v } }.toMap()
    }.getOrDefault(emptyMap())

    fun writeAll(all: Map<Int, ProfileContentFilter>) {
        val encoded = json.encodeToString(mapSerializer, all.filterValues { !it.isOff }.mapKeys { it.key.toString() })
        prefs.edit().putString(KEY_FILTERS, encoded).apply()
    }

    fun hasPin(): Boolean = !prefs.getString(KEY_PIN, null).isNullOrBlank()

    fun checkPin(pin: String): Boolean {
        val stored = prefs.getString(KEY_PIN, null) ?: return true
        return stored == hash(pin.trim())
    }

    fun setPin(pin: String?) {
        if (pin.isNullOrBlank()) prefs.edit().remove(KEY_PIN).apply()
        else prefs.edit().putString(KEY_PIN, hash(pin.trim())).apply()
    }

    private fun hash(pin: String): String =
        MessageDigest.getInstance("SHA-256").digest("kk-content-filter:$pin".toByteArray())
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val PREFS = "kk_content_filters"
        const val KEY_FILTERS = "filters"
        const val KEY_PIN = "parental_pin"
    }
}

/** Names for the built-in packs (ids from assets/content_filter_packs.json). */
internal val ContentFilterPackNames: Map<String, Pair<String, String>> = linkedMapOf(
    "scary_kids" to ("Scary for little kids" to "Monsters, ghosts, nightmares"),
    "horror" to ("Horror" to "Horror genre, slashers, zombies, hauntings"),
    "violence" to ("Graphic violence and gore" to "Gore, torture, massacres"),
    "sexual_content" to ("Sexual content and nudity" to "Sex, nudity, erotica"),
    "abuse" to ("Abuse and sexual violence" to "Rape, abuse, trafficking"),
    "suicide" to ("Suicide and self-harm" to "Suicide, self-harm, overdose"),
    "drugs" to ("Drugs and alcohol" to "Drug use, addiction, cartels, drinking"),
    "crime" to ("Crime and true crime" to "Crime genre, murders, heists"),
    "war" to ("War and military" to "War films, soldiers, the military"),
    "occult" to ("Occult, witchcraft and demons" to "Witches, demons, possession, the occult"),
    "gambling" to ("Gambling" to "Casinos, poker, betting"),
    "romance" to ("Romance and dating" to "Romance genre, dating shows"),
    "reality_tv" to ("Reality, talk and soap TV" to "Reality, Talk and Soap genres"),
    "anime" to ("Anime" to "Japanese animation"),
    "sports_awards" to ("Sports and awards shows" to "Wrestling, sports entertainment, award shows"),
    "politics" to ("Politics and current affairs" to "News, elections, government, every side"),
    "religion" to ("Religion and spirituality" to "Every faith, and none"),
    "lgbtq" to ("LGBTQ+ themes" to "LGBTQ+ characters and stories"),
)

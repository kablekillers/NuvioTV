package com.nuvio.tv.installapps

import org.json.JSONObject

/** An app listed in the Kable Killers store catalog (apps.json) that can be installed from inside the app. */
data class InstallableApp(
    val id: String,
    val name: String,
    val description: String,
    val apkUrl: String,
    val packageName: String? = null
)

data class InstallAppsUiState(
    val isLoading: Boolean = false,
    val apps: List<InstallableApp> = emptyList(),
    val loadFailed: Boolean = false,
    /** Id of the app currently downloading, or [URL_INSTALL_ID] for a link install. */
    val activeDownloadId: String? = null,
    val downloadProgress: Float? = null,
    val showUnknownSourcesDialog: Boolean = false,
    val message: String? = null
)

const val URL_INSTALL_ID = "__url__"

/** Store catalog read by both the TV and Mobile apps. */
const val INSTALL_APPS_CATALOG_URL =
    "https://raw.githubusercontent.com/kablekillers/Kable-Killers-Store/main/apps.json"

/** The Kable Killers store page itself: every APK card on it is listed in the app too. */
const val INSTALL_APPS_STORE_PAGE_URL =
    "https://raw.githubusercontent.com/kablekillers/Kable-Killers-Store/main/index.html"

object InstallAppsCatalog {

    /**
     * Parses the store catalog. Only entries whose "platforms" list contains [platform]
     * (or that have no platforms list) and that have an http(s) apkUrl are returned.
     */
    fun parse(json: String, platform: String): List<InstallableApp> {
        val apps = JSONObject(json).optJSONArray("apps") ?: return emptyList()
        return (0 until apps.length()).mapNotNull { index ->
            val item = apps.optJSONObject(index) ?: return@mapNotNull null
            val platforms = item.optJSONArray("platforms")
            if (platforms != null) {
                val names = (0 until platforms.length()).map { platforms.optString(it).lowercase() }
                if (platform.lowercase() !in names) return@mapNotNull null
            }
            val name = item.optString("name").trim()
            val apkUrl = item.optString("apkUrl").trim()
            if (name.isEmpty() || normalizeApkUrl(apkUrl) == null) return@mapNotNull null
            InstallableApp(
                id = item.optString("id").trim().ifEmpty { name },
                name = name,
                description = item.optString("description").trim(),
                apkUrl = apkUrl,
                packageName = item.optString("packageName").trim().ifEmpty { null }
            )
        }
    }

    private val CARD = Regex("""<a\b([^>]*)>(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val HREF = Regex("""href\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE)
    private val NAME = Regex("""<div\s+class="name"\s*>(.*?)</div>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val DESC = Regex("""<div\s+class="desc"\s*>(.*?)</div>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

    /**
     * Every download card on the store page ([INSTALL_APPS_STORE_PAGE_URL]) whose link is an .apk, so the
     * in-app list always matches the store without keeping a second list. Windows downloads are skipped.
     */
    fun parseStorePage(html: String): List<InstallableApp> =
        CARD.findAll(html).mapNotNull { match ->
            val attributes = match.groupValues[1]
            if (!Regex("""class\s*=\s*"[^"]*\bcard\b""", RegexOption.IGNORE_CASE).containsMatchIn(attributes)) return@mapNotNull null
            val href = HREF.find(attributes)?.groupValues?.get(1)?.trim() ?: return@mapNotNull null
            if (!href.substringBefore('?').lowercase().endsWith(".apk")) return@mapNotNull null
            val apkUrl = normalizeApkUrl(href) ?: return@mapNotNull null
            val body = match.groupValues[2]
            val name = NAME.find(body)?.groupValues?.get(1)?.let(::plainText).orEmpty()
            if (name.isEmpty()) return@mapNotNull null
            InstallableApp(
                id = "store:" + apkUrl.substringAfterLast('/').substringBefore('?'),
                name = name,
                description = DESC.find(body)?.groupValues?.get(1)?.let(::plainText).orEmpty(),
                apkUrl = apkUrl
            )
        }.toList()

    /**
     * Store apps left out of Install Apps on the TV: the phone-only Spotify, the two phone
     * installers (KK Installer, KK Install Checker) and the Dartball app.
     */
    private val HIDDEN = listOf(
        Regex("spotify.*mobile", RegexOption.IGNORE_CASE),
        Regex("\\bkk[ -]?install", RegexOption.IGNORE_CASE),
        Regex("dartball", RegexOption.IGNORE_CASE),
    )

    fun isHidden(app: InstallableApp): Boolean {
        val file = app.apkUrl.substringAfterLast('/').substringBefore('?')
        return HIDDEN.any { it.containsMatchIn(app.name) || it.containsMatchIn(file) }
    }

    /** apps.json entries first (they can carry a package name), then store-page cards not already listed. */
    fun merge(catalog: List<InstallableApp>, storePage: List<InstallableApp>): List<InstallableApp> {
        val seenUrls = catalog.map { it.apkUrl.lowercase() }.toMutableSet()
        val seenNames = catalog.map { it.name.lowercase() }.toMutableSet()
        return (catalog + storePage.filter { app ->
            seenUrls.add(app.apkUrl.lowercase()) && seenNames.add(app.name.lowercase())
        }).filterNot(::isHidden)
    }

    private fun plainText(html: String): String =
        html.replace(Regex("<[^>]+>"), " ")
            .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    /** Returns an http(s) URL, adding https:// when no scheme was typed, or null if it isn't a usable link. */
    fun normalizeApkUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
        val withScheme = if (trimmed.contains("://")) trimmed else "https://$trimmed"
        val lower = withScheme.lowercase()
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) return null
        val host = withScheme.substringAfter("://").substringBefore('/').substringBefore('?')
        if (host.isEmpty() || !host.contains('.')) return null
        return withScheme
    }
}

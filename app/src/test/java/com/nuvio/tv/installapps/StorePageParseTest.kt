package com.nuvio.tv.installapps

import org.junit.Assert.assertEquals
import org.junit.Test

class StorePageParseTest {
    private val html = """
        <main class="apps">
        <a class="card" href="https://github.com/kablekillers/Kable-Killers-Store/releases/download/Sportszx-3.2/SportzX_3.2v.apk">
        <div class="icon">🏟️</div><div class="name">SportzX</div><div class="desc">SportzX sports app — Version 3.2</div></a>
        <a
        class="card"
        id="kk-windows-card"
        href="https://github.com/kablekillers/NuvioMobile/releases/download/windows-v1.0.0/Kable-Killers-Windows-1.0.0.exe"
        ><div class="name">Kable Killers for Windows</div></a>
        <a class="card" id="kk-installer-card" href="https://example.com/KK-Installer-v1.29.apk">
        <div class="name">
        KK Installer
        </div>
        <div class="desc">Install &amp; uninstall. <span id="v">Version 1.29</span></div></a>
        <a class="other" href="https://example.com/x.apk"><div class="name">Not a card</div></a>
        </main>
    """.trimIndent()

    @Test
    fun `apk cards are listed and windows downloads skipped`() {
        val apps = InstallAppsCatalog.parseStorePage(html)
        assertEquals(listOf("SportzX", "KK Installer"), apps.map { it.name })
        assertEquals("Install & uninstall. Version 1.29", apps[1].description)
    }

    @Test
    fun `apps json entries come first and duplicates drop`() {
        val nebula = InstallableApp("nebula", "Nebula", "", "https://example.com/nebula.apk")
        val store = InstallAppsCatalog.parseStorePage(html) +
            InstallableApp("store:n", "Nebula", "", "https://other.example.com/nebula.apk")
        assertEquals(listOf("Nebula", "SportzX", "KK Installer"), InstallAppsCatalog.merge(listOf(nebula), store).map { it.name })
    }
}

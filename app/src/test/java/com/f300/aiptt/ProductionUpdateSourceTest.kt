package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** R198: one-time migration from local USB update source to signed HTTPS production source. */
class ProductionUpdateSourceTest {
    @Test fun productionDefaultAndLegacyLocalBothResolveToRemoteHttps() {
        assertEquals("https://f300.hermes.cc.cd/update-manifest.json", AppConfig().updateUrl)
        assertNull(updateManifestUrlError(AppConfig().updateUrl))
        assertEquals(PRODUCTION_UPDATE_URL, normalizeConfiguredUpdateUrl(""))
        assertEquals(PRODUCTION_UPDATE_URL, normalizeConfiguredUpdateUrl("  $LEGACY_LOCAL_UPDATE_URL  "))
        assertEquals(PRODUCTION_UPDATE_URL, normalizeConfiguredUpdateUrl(PRODUCTION_UPDATE_URL))
    }

    @Test fun explicitCustomUpdateSourceIsNotOverwritten() {
        assertEquals("https://updates.example.test/custom.json", normalizeConfiguredUpdateUrl("https://updates.example.test/custom.json"))
        assertEquals("http://127.0.0.1:18080/custom-test.json", normalizeConfiguredUpdateUrl("http://127.0.0.1:18080/custom-test.json"))
    }
}

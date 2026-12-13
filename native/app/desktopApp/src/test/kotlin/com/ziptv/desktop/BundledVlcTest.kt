package com.ziptv.desktop

import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * CI only (ZIPTV_VLC_LIB = the bundle's libvlc folder): the installer's trimmed VLC loads through the same
 * discovery VlcjPlayer uses, plugins included. Catches a broken Mac/Windows VLC layout before it ships.
 */
class BundledVlcTest {
    @Test
    fun bundledVlcLoads() {
        val lib = System.getenv("ZIPTV_VLC_LIB") ?: return
        System.setProperty("jna.library.path", lib)
        val discovery = uk.co.caprica.vlcj.factory.discovery.NativeDiscovery()
        assertTrue(discovery.discover(), "libvlc not found in $lib")
        val used = java.io.File(discovery.discoveredPath()).canonicalPath
        assertTrue(used == java.io.File(lib).canonicalPath, "used $used, not the bundle")
        val factory = uk.co.caprica.vlcj.factory.MediaPlayerFactory("--reset-plugins-cache")
        try {
            println("VLC ${factory.application().version()}")
            // Both lists come from plugins: empty = the plugins folder wasn't found.
            assertTrue(factory.application().videoFilters().isNotEmpty() || factory.application().audioFilters().isNotEmpty(), "no VLC plugins loaded")
        } finally { factory.release() }
    }
}

package com.ziptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import com.ziptv.core.WebTab
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopToolbarTest {
    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun destinationsAndUtilitiesAreClickableOnTheSameRow() {
        for (width in listOf(640, 1216)) {
            val hits = mutableListOf<String>()
            val scene = ImageComposeScene(width, 120) {
                ZipTheme(DeviceClass.Desktop) {
                    NavigationToolbar(true, Tab.Home, null, listOf(WebTab("video", "YouTube", "", "")),
                        Tab.entries, { hits += it.name }, { hits += it }, {}, 3, { hits += "Bell" })
                }
            }
            try {
                scene.render().close()
                for (x in 8 until width step 12) {
                    val point = Offset(x.toFloat(), 32f)
                    scene.sendPointerEvent(PointerEventType.Press, point)
                    scene.sendPointerEvent(PointerEventType.Release, point)
                    scene.render().close()
                }
                assertEquals(listOf("Home", "Live", "Movies", "Series", "Anime", "video", "Search", "Bell", "Settings"), hits.distinct())
            } finally {
                scene.close()
            }
        }
    }
}

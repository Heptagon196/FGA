package io.github.fate_grand_automata.scripts

import io.github.fate_grand_automata.scripts.enums.GameServers
import io.github.fate_grand_automata.scripts.locations.*
import io.github.fate_grand_automata.scripts.models.BoostItem
import io.github.fate_grand_automata.scripts.prefs.IPreferences
import io.github.lib_automata.*
import io.mockk.*
import kotlin.test.*

class BoostItemLocationsTest {
    @Test fun boostChoicesStayInsideStandardAndWideGameAreas() {
        for (width in listOf(1280, 1600)) {
            val prefs = mockk<IPreferences>()
            every { prefs.gameServer } returns GameServers.default
            val scale = mockk<Scale>()
            every { scale.scriptToScreen } returns 0.5
            val area = mockk<GameAreaManager>()
            every { area.gameArea } returns Region(0, 0, width, 720)
            val platform = mockk<PlatformImpl>()
            every { platform.canLongSwipe } returns true
            val transforms = ScriptAreaTransforms(prefs, scale, area, platform)
            val locations = Locations(transforms, mockk(), mockk(), mockk(), mockk(), mockk(), mockk())
            for (choice in listOf(BoostItem.Enabled.Skip, BoostItem.Enabled.BoostItem1,
                BoostItem.Enabled.BoostItem2, BoostItem.Enabled.BoostItem3)) {
                val point = locations.locate(choice)
                assertTrue(point.x in 0 until transforms.scriptArea.width && point.y in 0 until 1440,
                    "Boost choice $choice lies outside ${transforms.scriptArea}: $point")
            }
        }
    }
}

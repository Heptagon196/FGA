package io.github.fate_grand_automata.scripts

import io.github.fate_grand_automata.scripts.enums.GameServer
import io.github.fate_grand_automata.scripts.enums.GameServers
import io.github.fate_grand_automata.scripts.locations.AttackScreenLocations
import io.github.fate_grand_automata.scripts.locations.ScriptAreaTransforms
import io.github.fate_grand_automata.scripts.models.CommandCard
import io.github.fate_grand_automata.scripts.prefs.IPreferences
import io.github.lib_automata.Location
import io.github.lib_automata.PlatformImpl
import io.github.lib_automata.RealScale
import io.github.lib_automata.RealTransformer
import io.github.lib_automata.Region
import io.github.lib_automata.Size
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class WidescreenNpLocationTest {

    private data class Pipeline(
        val gameAreaManager: FgoGameAreaManager,
        val scale: RealScale,
        val transformer: RealTransformer,
        val transforms: ScriptAreaTransforms,
        val attack: AttackScreenLocations,
    )

    private fun buildPipeline(
        width: Int,
        height: Int,
        server: GameServer = GameServer.Cn,
        offset: Location = Location(0, 0),
    ): Pipeline {
        val prefs = mockk<IPreferences>(relaxed = true)
        every { prefs.gameServer } returns server
        val platform = mockk<PlatformImpl>(relaxed = true)
        every { platform.canLongSwipe } returns true

        val gameAreaManager = FgoGameAreaManager(
            gameSizeWithBorders = Size(width, height),
            offset = { offset },
        )
        val scale = RealScale(gameAreaManager)
        val transformer = RealTransformer(gameAreaManager, scale)
        val transforms = ScriptAreaTransforms(prefs, scale, gameAreaManager, platform)
        val attack = AttackScreenLocations(transforms)
        return Pipeline(gameAreaManager, scale, transformer, transforms, attack)
    }

    @Test
    fun `20x9 widescreen 2400x1080 maps NP A centered on slot 1 instead of old 990x165 offset across all servers`() {
        for (server in GameServers.values) {
            val p = buildPipeline(width = 2400, height = 1080, server = server)

            assertEquals(Region(0, 0, 2400, 1080), p.gameAreaManager.gameArea, "server=$server")
            assertEquals(0.75, p.scale.scriptToScreen, 1e-9, "server=$server")
            assertEquals(Region(0, 0, 3200, 1440), p.transforms.scriptArea, "server=$server")
            assertTrue(p.transforms.isWide, "2400x1080 (20:9) must be wide for server=$server")

            val npA = p.transformer.toScreen(p.attack.clickLocation(CommandCard.NP.A))
            val npB = p.transformer.toScreen(p.attack.clickLocation(CommandCard.NP.B))
            val npC = p.transformer.toScreen(p.attack.clickLocation(CommandCard.NP.C))

            // Regression check for Issue #1: old Location(-280, 220) produced (990, 165) which missed slot 1 NP card.
            assertNotEquals(Location(990, 165), npA, "NP.A must not hit legacy offset (990, 165)")
            assertEquals(Location(855, 300), npA, "NP.A on 2400x1080 must center on slot 1 NP card (~850, 290)")
            assertEquals(Location(1215, 300), npB, "NP.B on 2400x1080 must remain unchanged")
            assertEquals(Location(1545, 300), npC, "NP.C on 2400x1080 must remain unchanged")

            // Exact horizontal symmetry of NP.A and NP.C around screen center (1200)
            assertEquals(1200 - npA.x, npC.x - 1200, "NP.A and NP.C must be horizontally symmetric around center")

            // Verify all 5 face cards remain centered in their slots
            assertEquals(Location(465, 750), p.transformer.toScreen(p.attack.clickLocation(CommandCard.Face.A)))
            assertEquals(Location(803, 750), p.transformer.toScreen(p.attack.clickLocation(CommandCard.Face.B)))
            assertEquals(Location(1215, 750), p.transformer.toScreen(p.attack.clickLocation(CommandCard.Face.C)))
            assertEquals(Location(1590, 750), p.transformer.toScreen(p.attack.clickLocation(CommandCard.Face.D)))
            assertEquals(Location(2003, 750), p.transformer.toScreen(p.attack.clickLocation(CommandCard.Face.E)))
        }
    }

    @Test
    fun `standard 16x9 resolutions 1920x1080 and 1280x720 map NP A, B, C and face cards accurately`() {
        val p1080 = buildPipeline(width = 1920, height = 1080, server = GameServers.default)
        assertEquals(Region(0, 0, 1920, 1080), p1080.gameAreaManager.gameArea)
        assertEquals(Location(615, 300), p1080.transformer.toScreen(p1080.attack.clickLocation(CommandCard.NP.A)))
        assertEquals(Location(975, 300), p1080.transformer.toScreen(p1080.attack.clickLocation(CommandCard.NP.B)))
        assertEquals(Location(1305, 300), p1080.transformer.toScreen(p1080.attack.clickLocation(CommandCard.NP.C)))
        assertEquals(Location(225, 750), p1080.transformer.toScreen(p1080.attack.clickLocation(CommandCard.Face.A)))
        assertEquals(Location(975, 750), p1080.transformer.toScreen(p1080.attack.clickLocation(CommandCard.Face.C)))
        assertEquals(Location(1763, 750), p1080.transformer.toScreen(p1080.attack.clickLocation(CommandCard.Face.E)))

        val p720 = buildPipeline(width = 1280, height = 720, server = GameServers.deserialize("Jp")!!)
        assertEquals(Region(0, 0, 1280, 720), p720.gameAreaManager.gameArea)
        assertEquals(Location(410, 200), p720.transformer.toScreen(p720.attack.clickLocation(CommandCard.NP.A)))
        assertEquals(Location(650, 200), p720.transformer.toScreen(p720.attack.clickLocation(CommandCard.NP.B)))
        assertEquals(Location(870, 200), p720.transformer.toScreen(p720.attack.clickLocation(CommandCard.NP.C)))
        assertEquals(Location(150, 500), p720.transformer.toScreen(p720.attack.clickLocation(CommandCard.Face.A)))
        assertEquals(Location(650, 500), p720.transformer.toScreen(p720.attack.clickLocation(CommandCard.Face.C)))
        assertEquals(Location(1175, 500), p720.transformer.toScreen(p720.attack.clickLocation(CommandCard.Face.E)))
    }

    @Test
    fun `NP A, B, C stay centered inside servantNPMatchRegion across 18x9, 19_5x9, 20x9, 21x9, ultrawide, and 4x3`() {
        data class ScreenCase(
            val label: String,
            val width: Int,
            val height: Int,
            val expectedNpA: Location,
            val expectedNpB: Location,
            val expectedNpC: Location,
        )

        val cases = listOf(
            ScreenCase("16:9 1280x720", 1280, 720, Location(410, 200), Location(650, 200), Location(870, 200)),
            ScreenCase("16:9 1920x1080", 1920, 1080, Location(615, 300), Location(975, 300), Location(1305, 300)),
            ScreenCase("18:9 2160x1080", 2160, 1080, Location(735, 300), Location(1095, 300), Location(1425, 300)),
            ScreenCase("19.5:9 2340x1080", 2340, 1080, Location(825, 300), Location(1185, 300), Location(1515, 300)),
            ScreenCase("wide-ref 1584x720", 1584, 720, Location(562, 200), Location(802, 200), Location(1022, 200)),
            ScreenCase("20:9 2400x1080", 2400, 1080, Location(855, 300), Location(1215, 300), Location(1545, 300)),
            ScreenCase("21:9 2520x1080", 2520, 1080, Location(915, 300), Location(1275, 300), Location(1605, 300)),
            ScreenCase("22.5:9 2700x1080", 2700, 1080, Location(1005, 300), Location(1365, 300), Location(1695, 300)),
            ScreenCase("4:3 1600x1200", 1600, 1200, Location(513, 400), Location(813, 400), Location(1088, 400)),
        )

        for (tc in cases) {
            val p = buildPipeline(width = tc.width, height = tc.height, server = GameServer.Cn)
            val npA = p.transformer.toScreen(p.attack.clickLocation(CommandCard.NP.A))
            val npB = p.transformer.toScreen(p.attack.clickLocation(CommandCard.NP.B))
            val npC = p.transformer.toScreen(p.attack.clickLocation(CommandCard.NP.C))

            assertEquals(tc.expectedNpA, npA, "${tc.label}: NP.A mismatch")
            assertEquals(tc.expectedNpB, npB, "${tc.label}: NP.B mismatch")
            assertEquals(tc.expectedNpC, npC, "${tc.label}: NP.C mismatch")
            assertEquals(npA.y, npB.y, "${tc.label}: NP.A and NP.B must share the same Y")
            assertEquals(npB.y, npC.y, "${tc.label}: NP.B and NP.C must share the same Y")
            assertTrue(npA.x < npB.x && npB.x < npC.x, "${tc.label}: NP order must be A < B < C")

            // Each NP click must sit well inside its corresponding servantNPMatchRegion horizontally
            for (card in CommandCard.NP.list) {
                val click = p.transformer.toScreen(p.attack.clickLocation(card))
                val matchRegion = p.transformer.toScreen(p.attack.servantNPMatchRegion(card))
                val marginX = (matchRegion.width * 0.25).toInt()
                assertTrue(
                    click.x in (matchRegion.x + marginX)..(matchRegion.right - marginX),
                    "${tc.label} $card click.x=${click.x} must be centered inside matchRegion=$matchRegion",
                )
            }
        }
    }

    @Test
    fun `window notch offset shifts transformed NP coordinates identically`() {
        val offset = Location(48, 0)
        val p = buildPipeline(width = 2400, height = 1080, server = GameServer.Cn, offset = offset)
        assertEquals(Location(855 + 48, 300), p.transformer.toScreen(p.attack.clickLocation(CommandCard.NP.A)))
        assertEquals(Location(1215 + 48, 300), p.transformer.toScreen(p.attack.clickLocation(CommandCard.NP.B)))
        assertEquals(Location(1545 + 48, 300), p.transformer.toScreen(p.attack.clickLocation(CommandCard.NP.C)))
    }
}

package com.skystormer.skysstructuremap

import com.google.gson.JsonObject
import com.mojang.blaze3d.vertex.VertexConsumer
import org.joml.Matrix4f
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** An add-on that fails costs only what it was asked for. */
class ExtensionTest {

    @AfterEach
    fun without() {
        Addons.extensions = emptyList()
    }

    private val box = Box(0, 60, 0, 10, 70, 10)

    private fun share(code: String) = ExtraShare(listOf("Buried Thing"), code, StructureType.END_CITY, "about") { error("broken") }

    private val broken = object : Extension {
        override fun writeSettings(json: JsonObject) {
            json.add("theirs", JsonObject())
            error("broken halfway")
        }
        override fun roundBorder(dimension: String): RoundBorders.Border = error("broken")
        override val shares: List<ExtraShare> get() = error("broken")
        override val fileNames: List<String> get() = error("broken")
    }

    private val working = object : Extension {
        override fun writeSettings(json: JsonObject) = json.addProperty("mine", 1)
        override fun roundBorder(dimension: String) = RoundBorders.Border(1.0, 2.0, 300.0)
        override val shares = listOf(share("d"))
    }

    @Test
    fun oneThatFailsLeavesTheRest() {
        Addons.extensions = listOf(broken, working)
        val saved = Addons.settings()
        assertFalse(saved.has("theirs"), "half its settings are not written over those saved")
        assertEquals(1, saved.get("mine").asInt)
        assertEquals(300.0, RoundBorders.of(OVERWORLD)?.radius)
        assertEquals("d", StructureShare.readLine("Buried Thing: 5 65 5 (End) · box 0 60 0 to 10 70 10")!!.second.extra?.code)
        assertEquals("singleplayer-Castle", WorldFiles.ofSave("Castle"))
    }

    @Test
    fun noTwoAreCalledTheSame() {
        class Same : Extension
        val three = listOf(Same(), broken, Same())
        Addons.extensions = three
        assertEquals(3, three.map(Addons::nameOf).toSet().size)
        assertEquals("Same (2)", Addons.nameOf(three[2]))
        // Nor one called what another's number would make it.
        class `Same (2)` : Extension
        Addons.extensions = listOf<Extension>(`Same (2)`()) + three
        assertEquals(4, Addons.extensions.map(Addons::nameOf).toSet().size)
    }

    @Test
    fun aLayerThatFailsIsNotThereToDraw() {
        var drawn = 0
        fun layer(on: () -> Boolean, draw: () -> Unit) = object : MapLayer {
            override val what = "Drawing a test"
            override val active get() = on()
            override fun drawWorldMap(dimension: String, buffer: VertexConsumer, matrix: Matrix4f, originX: Int, originZ: Int, area: Area, blocksPerUnit: Float) = draw()
            override fun drawMinimap(dimension: String, buffer: VertexConsumer, matrix: Matrix4f, originX: Int, originZ: Int) = draw()
        }
        val layers = listOf(layer({ error("broken") }) { drawn += 100 }, layer({ true }) { error("broken") }, layer({ true }) { drawn++ })
        assertTrue(MapLayers.anyActive(layers))
        assertFalse(MapLayers.anyActive(layers.take(1)))
        MapLayers.each(layers) { it.drawWorldMap(OVERWORLD, noBuffer, Matrix4f(), 0, 0, Area.around(0.0, 0.0, 10.0, 10.0), 1f) }
        assertEquals(1, drawn, "the one that works is drawn though those before it failed")
    }

    /** Never touched by the layers here. */
    private val noBuffer = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(VertexConsumer::class.java)) { _, _, _ -> null } as VertexConsumer

    @Test
    fun theLongestNameIsMeant() {
        fun named(name: String) = ExtraShare(listOf(name), name, StructureType.VILLAGE, "about") { error("broken") }
        Addons.extensions = listOf(object : Extension { override val shares = listOf(named("City"), named("Lost City"), named("Igloo")) })
        fun read(name: String) = StructureShare.readLine("$name: 5 65 5 (End) · box 0 60 0 to 10 70 10")!!.second
        assertNull(read("End City").extra)
        assertEquals(StructureType.END_CITY, read("End City").type)
        assertEquals("Lost City", read("Lost City").extra?.code)
        assertNull(read("Igloo").extra, "a structure's own name is a structure")
    }

    @Test
    fun aLayerThatCannotBeNamedIsDrawnAllTheSame() {
        assertTrue(MapLayers.anyActive(listOf(nameless)))
        var drawn = 0
        MapLayers.each(listOf(nameless)) { drawn++ }
        assertEquals(1, drawn)
    }

    private val nameless = object : MapLayer {
        override val what: String get() = error("broken")
        override val active = true
        override fun drawWorldMap(dimension: String, buffer: VertexConsumer, matrix: Matrix4f, originX: Int, originZ: Int, area: Area, blocksPerUnit: Float) {}
        override fun drawMinimap(dimension: String, buffer: VertexConsumer, matrix: Matrix4f, originX: Int, originZ: Int) {}
    }

    @Test
    fun aCodeSaysWhichAddOnItIsOf() {
        val village = StructureShare.Shared(StructureType.VILLAGE, OVERWORLD, box, null)
        // An add-on's letter that is also a name in every structure's code.
        Addons.extensions = listOf(working)
        assertNull(StructureShare.decode(StructureShare.encode(village))!!.extra, "a village stays a village")
        val code = StructureShare.encode(StructureShare.Shared(StructureType.END_CITY, END, box, null, share("d")))
        assertNotNull(StructureShare.decode(code)!!.extra)
        Addons.extensions = emptyList()
        assertNull(StructureShare.decode(code), "with its add-on gone it is nothing, not an End City found")
        assertNotNull(StructureShare.decode(StructureShare.encode(village)))
    }

    @Test
    fun aWorldsNameDoesNotGoByTheAddOns() {
        val names = listOf("Castle", "Castle.things", "Castle.borders", "Test.21", "v1.2b")
        val without = names.map(WorldFiles::ofSave)
        Addons.extensions = listOf(object : Extension { override val fileNames = listOf("things") })
        assertEquals(without, names.map(WorldFiles::ofSave))
        assertTrue(without[1] != "singleplayer-Castle.things", "it could be kept beside Castle's")
    }
}

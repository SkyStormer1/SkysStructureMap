package com.skystormer.skysstructuremap

import com.skystormer.skysstructuremap.api.ApiBox
import com.skystormer.skysstructuremap.api.ApiKind
import com.skystormer.skysstructuremap.api.ApiPiece
import com.skystormer.skysstructuremap.api.ApiStructure
import com.skystormer.skysstructuremap.api.StructureMapApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

class ApiTest {

    companion object {
        @BeforeAll
        @JvmStatic
        fun setUp() {
            SharedConstants.tryDetectVersion()
            Bootstrap.bootStrap()
        }
    }

    /**
     * What add-ons compiled against version 1 call. Never take one away or change it: an add-on built
     * against it would fail at run time. Add new ones (and raise [StructureMapApi.version]) instead.
     */
    private val version1 = listOf(
        "StructureMapApi.getVersion()",
        "StructureMapApi.getWorldKey()",
        "StructureMapApi.getWorldFolder()",
        "StructureMapApi.getShowing()",
        "StructureMapApi.kinds()",
        "StructureMapApi.kind(String)",
        "StructureMapApi.isSent(String)",
        "StructureMapApi.isReceived(String)",
        "StructureMapApi.sharesStructures()",
        "StructureMapApi.structures()",
        "StructureMapApi.structuresIn(String)",
        "StructureMapApi.structure(String)",
        "StructureMapApi.put(ApiStructure)",
        "StructureMapApi.remove(String)",
        "StructureMapApi.isDeleted(String,String,ApiBox)",
        "StructureMapApi.isSame(ApiStructure,ApiStructure)",
        "StructureMapApi.addHider(Hider)",
        "StructureMapApi.hidingChanged()",
        "Hider.hides(String,String)",
        "ApiStructure.getId()", "ApiStructure.getKind()", "ApiStructure.getDimension()", "ApiStructure.getBox()",
        "ApiStructure.getDiscovered()", "ApiStructure.getVariant()", "ApiStructure.getCompleted()", "ApiStructure.getPieces()",
        "ApiStructure.getCentre()", "ApiStructure.getStartChunk()", "ApiStructure.withCompleted(boolean)",
        "ApiBox.getMinX()", "ApiBox.getMinY()", "ApiBox.getMinZ()", "ApiBox.getMaxX()", "ApiBox.getMaxY()", "ApiBox.getMaxZ()",
        "ApiPiece.getKind()", "ApiPiece.getBox()",
        "ApiKind.getId()", "ApiKind.getName()", "ApiKind.getPlural()", "ApiKind.getDimension()",
    )

    /** What version 2 added. */
    private val version2 = listOf(
        "StructureMapApi.getPlaceKey()",
        "StructureMapApi.structures(String)",
        "StructureMapApi.structuresIn(String,String)",
        "StructureMapApi.put(String,ApiStructure)",
        "StructureMapApi.isDeleted(String,String,String,ApiBox)",
    )

    @Test
    fun nothingAddOnsCallIsTakenAway() {
        val classes = listOf(StructureMapApi::class.java, StructureMapApi.Hider::class.java, ApiStructure::class.java,
            ApiBox::class.java, ApiPiece::class.java, ApiKind::class.java)
        val there = classes.flatMap { c ->
            c.methods.filter { java.lang.reflect.Modifier.isPublic(it.modifiers) }
                .map { m -> "${c.simpleName}.${m.name}(${m.parameterTypes.joinToString(",") { it.simpleName }})" }
        }.toSet()
        assertEquals(emptyList<String>(), (version1 + version2).filter { it !in there })
        // And called as Java would, without the Kotlin object's INSTANCE: static.
        assertTrue(java.lang.reflect.Modifier.isStatic(StructureMapApi::class.java.getMethod("structures").modifiers))
        // The constructor add-ons make structures with.
        ApiStructure::class.java.getConstructor(String::class.java, String::class.java, String::class.java, ApiBox::class.java,
            Long::class.javaPrimitiveType, String::class.java, Boolean::class.javaPrimitiveType, List::class.java, ApiBox::class.java, Pair::class.java)
        assertEquals(2, StructureMapApi.version)
    }

    /** What each gives back: an add-on built against another return type would fail at run time too. */
    @Test
    fun whatTheyGiveBackStaysTheSame() {
        val gives = listOf(StructureMapApi::class.java, ApiStructure::class.java).flatMap { c ->
            c.declaredMethods.filter { java.lang.reflect.Modifier.isPublic(it.modifiers) && !it.isSynthetic }
                .map { m -> "${c.simpleName}.${m.name}(${m.parameterCount}) ${m.returnType.simpleName}" }
        }.toSet()
        val wanted = listOf(
            "StructureMapApi.getVersion(0) int", "StructureMapApi.getWorldKey(0) String", "StructureMapApi.getPlaceKey(0) String",
            "StructureMapApi.getWorldFolder(0) Path", "StructureMapApi.getShowing(0) boolean", "StructureMapApi.kinds(0) List",
            "StructureMapApi.kind(1) ApiKind", "StructureMapApi.isSent(1) boolean", "StructureMapApi.isReceived(1) boolean",
            "StructureMapApi.sharesStructures(0) void", "StructureMapApi.structures(0) List", "StructureMapApi.structures(1) List",
            "StructureMapApi.structuresIn(1) List", "StructureMapApi.structuresIn(2) List", "StructureMapApi.structure(1) ApiStructure",
            "StructureMapApi.put(1) boolean", "StructureMapApi.put(2) boolean", "StructureMapApi.remove(1) void",
            "StructureMapApi.isDeleted(3) boolean", "StructureMapApi.isDeleted(4) boolean", "StructureMapApi.isSame(2) boolean",
            "StructureMapApi.addHider(1) void", "StructureMapApi.hidingChanged(0) void",
            "ApiStructure.getId(0) String", "ApiStructure.getKind(0) String", "ApiStructure.getDimension(0) String", "ApiStructure.getBox(0) ApiBox",
            "ApiStructure.getDiscovered(0) long", "ApiStructure.getVariant(0) String", "ApiStructure.getCompleted(0) boolean",
            "ApiStructure.getPieces(0) List", "ApiStructure.getCentre(0) ApiBox", "ApiStructure.getStartChunk(0) Pair", "ApiStructure.withCompleted(1) ApiStructure",
        )
        assertEquals(emptyList<String>(), wanted.filter { it !in gives })
        // The one Kotlin add-ons call when they leave values out: the same values, which are left out, and a mark.
        assertTrue(ApiStructure::class.java.declaredConstructors.any { c ->
            c.isSynthetic && c.parameterTypes.map { it.simpleName } ==
                listOf("String", "String", "String", "ApiBox", "long", "String", "boolean", "List", "ApiBox", "Pair", "int", "DefaultConstructorMarker")
        })
    }

    @Test
    fun whatNoStructureCouldBeIsTurnedDown(@org.junit.jupiter.api.io.TempDir folder: java.nio.file.Path) {
        StructureStore.openAt(folder.resolve("server.json"), "server")
        try {
            val box = ApiBox(0, 60, 0, 10, 70, 10)
            fun put(id: String = "x", dimension: String = OVERWORLD, box: ApiBox = ApiBox(0, 60, 0, 10, 70, 10)) =
                StructureMapApi.put(ApiStructure(id, "igloo", dimension, box, 1L))
            assertFalse(put(id = ""))
            assertFalse(put(id = "deleted"), "what this mod marks a deleted one with")
            assertFalse(put(dimension = "no such place!"))
            assertFalse(put(box = ApiBox(0, 0, 0, 2_000_000_000, 10, 10)))
            assertTrue(put())
            StructureStore.remove("x")
            assertTrue(StructureMapApi.isDeleted("igloo", OVERWORLD, box))
            assertFalse(StructureMapApi.isDeleted("igloo", OVERWORLD, ApiBox(-2_000_000_000, 0, -2_000_000_000, 2_000_000_000, 10, 2_000_000_000)))
            val huge = ApiBox(-2_000_000_000, 0, 0, 2_000_000_000, 10, 10)
            assertTrue(StructureMapApi.put(ApiStructure("f", "fortress", NETHER, box, 1L, pieces = listOf(ApiPiece("nebcr", box), ApiPiece("nebs", huge)), centre = huge)))
            assertEquals(listOf(ApiPiece("nebcr", box)), StructureMapApi.structure("f")!!.pieces)
            assertNull(StructureMapApi.structure("f")!!.centre)
        } finally {
            StructureStore.close()
        }
    }

    @Test
    fun kindsAreTheModsOwnByTheirIds() {
        assertEquals(StructureType.entries.map { it.id }, StructureMapApi.kinds().map { it.id })
        assertEquals("Nether Fortresses", StructureMapApi.kind("fortress")!!.plural)
        assertEquals(NETHER, StructureMapApi.kind("fortress")!!.dimension)
        assertNull(StructureMapApi.kind("no_such_kind"))
    }

    @Test
    fun sharingSwitchesAsTheModComes() {
        assertTrue(StructureMapApi.isSent("village"))
        assertTrue(StructureMapApi.isReceived("ancient_city"))
        assertFalse(StructureMapApi.isSent("dungeon"))
        assertFalse(StructureMapApi.isReceived("mineshaft"))
        assertFalse(StructureMapApi.isSent("no_such_kind"))
    }

    @Test
    fun oneStructureSavedTwiceIsTheSame() {
        val a = ApiStructure("a", "desert_temple", OVERWORLD, ApiBox(1000, 49, 2000, 1020, 73, 2020), 1L)
        val b = ApiStructure("b", "desert_temple", OVERWORLD, ApiBox(1002, 50, 2001, 1022, 74, 2021), 2L)
        val far = ApiStructure("c", "desert_temple", OVERWORLD, ApiBox(5000, 49, 2000, 5020, 73, 2020), 3L)
        assertTrue(StructureMapApi.isSame(a, b))
        assertFalse(StructureMapApi.isSame(a, far))
        assertFalse(StructureMapApi.isSame(a, ApiStructure("d", "jungle_temple", OVERWORLD, a.box, 4L)))
        assertFalse(StructureMapApi.isSame(a, ApiStructure("e", "desert_temple", NETHER, a.box, 5L)))
        assertFalse(StructureMapApi.isSame(a, ApiStructure("f", "no_such_kind", OVERWORLD, a.box, 6L)))
        // One known whole is itself, though two such never are one; and only in its own dimension.
        StructureStore.put(Structure("whole", StructureType.WITCH_HUT, OVERWORLD, Box(96, 67, -160, 103, 73, -152), 1L, exact = true))
        try {
            val whole = StructureMapApi.structure("whole")!!
            assertTrue(StructureMapApi.isSame(whole, whole))
            assertFalse(StructureMapApi.isSame(whole, ApiStructure("whole", "witch_hut", NETHER, whole.box, 1L)))
            assertFalse(StructureMapApi.isSame(whole, ApiStructure("whole", "witch_hut", OVERWORLD, ApiBox(0, 0, 0, 2_000_000_000, 10, 10), 1L)))
            // One saved in another of the server's worlds, beside one that does not say its world.
            StructureStore.put(StructureStore.byId("whole")!!.copy(world = "other", exact = false))
            val theirs = ApiStructure("theirs", "witch_hut", OVERWORLD, whole.box, 1L)
            assertTrue(StructureMapApi.isSame(whole, theirs) && StructureMapApi.isSame(theirs, whole))
        } finally {
            StructureStore.drop("whole")
        }
        assertEquals(a.withCompleted(true).completed, true)
        assertEquals(a, a.withCompleted(false))
        assertEquals(listOf(ApiPiece("x", a.box)), ApiStructure("g", "fortress", NETHER, a.box, 7L, pieces = listOf(ApiPiece("x", a.box))).pieces)
    }
}

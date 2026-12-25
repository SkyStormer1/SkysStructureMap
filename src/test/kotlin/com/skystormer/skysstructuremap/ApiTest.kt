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
        assertEquals(a.withCompleted(true).completed, true)
        assertEquals(a, a.withCompleted(false))
        assertEquals(listOf(ApiPiece("x", a.box)), ApiStructure("g", "fortress", NETHER, a.box, 7L, pieces = listOf(ApiPiece("x", a.box))).pieces)
    }
}

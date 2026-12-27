package com.modporter.core.transforms.structural

import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

class LegacyWorldStateReadsTest {
    private val level = "net.minecraft.world.level.Level"
    private val blockEvent = "net.neoforged.neoforge.event.level.BlockEvent"
    private val snapshot = "net.neoforged.neoforge.common.util.BlockSnapshot"
    private val dimension = """
        import $level;
        class Worlds {
            Object key(Level world) { return world.dimensionTypeId(/* keep */); }
            Object other(Other world) { return world.dimensionTypeId(); }
        }
    """.trimIndent()
    private val placement = """
        import $blockEvent;
        class Placement {
            Object previous(BlockEvent.EntityPlaceEvent event) {
                return event.getBlockSnapshot().getReplacedBlock();
            }
        }
    """.trimIndent()

    private fun verify(source: String, expected: String = source) {
        val result = LegacyWorldStateReads.migrate(source)
        assertEquals(expected, result)
        assertEquals(expected, LegacyWorldStateReads.migrate(result))
    }

    @Test
    fun preservesDimensionTypeKeyAndSameNamedForeignParameter() {
        for (source in listOf(dimension, dimension.replace("Level", "ServerLevel")
            .replace("world.level.ServerLevel", "server.level.ServerLevel"))) {
            verify(source, source.replaceFirst("dimensionTypeId", "dimensionTypeRegistration().unwrapKey().orElseThrow"))
        }
    }

    @Test
    fun snapshotReadUsesStoredStateAndEvaluatesTheEventOnce() {
        for (source in listOf(placement, placement.replace("EntityPlaceEvent", "EntityMultiPlaceEvent"),
            placement.replace(blockEvent, snapshot).replace("BlockEvent.EntityPlaceEvent", "BlockSnapshot")
                .replace(".getBlockSnapshot()", ""))) {
            verify(source, source.replace("getReplacedBlock", "getState"))
        }
    }

    @Test
    fun leavesForeignTypesAndShadowedImportsAlone() {
        for (source in listOf(
            dimension.replace(level, "other.Level"),
            dimension.replace("Worlds", "Worlds<Level>"),
            dimension.replace("Worlds", "Worlds extends Parent"),
            dimension.replace("class Worlds {", "class Worlds { class Level {}"),
            dimension.replace("Level world", "Level... world"),
            dimension.replace("Level world", "Level[] world"),
            placement.replace(blockEvent, "other.BlockEvent"),
            placement.replace("Placement", "Placement<BlockEvent>"),
            placement.replace("EntityPlaceEvent", "BreakEvent"),
            placement.replace("import $blockEvent;", "import $blockEvent; import other.BlockEvent;")
        )) verify(source)
    }

    @Test
    fun skipsOverloadsAndUnprovenChains() {
        for (source in listOf(
            placement.replace("getBlockSnapshot()", "getBlockSnapshot(0)"),
            placement.replace("getReplacedBlock()", "getReplacedBlock(0)"),
            placement.replace("getBlockSnapshot()", "snapshot()"),
            placement.replace("event.getBlockSnapshot()", "other.event.getBlockSnapshot()"),
            dimension.replace("/* keep */", "1"),
            dimension.replace("world.dimension", "world.<String>dimension")
        )) verify(source)
    }

    @Test
    fun neverCapturesInsideNestedClassesOrLiterals() {
        verify("""
            import $level;
            class Outer {
                void call(Level world) {
                    // world.dimensionTypeId()
                    String s = "world.dimensionTypeId()";
                    class Child { Object key() { return world.dimensionTypeId(); } }
                    Object o = new Other() { Object key() { return world.dimensionTypeId(); } };
                }
            }
        """.trimIndent())
    }

    @Test
    fun keepsQualifiedReceiversAndEditsOnlyMethodTokensAcrossCrLf() {
        val source = "class Example {\r\n  Object f($snapshot snap) { return snap /* a */ .getReplacedBlock( ); }\r\n}"
        verify(source, source.replace("getReplacedBlock", "getState"))
    }
}

package com.modporter.routes

import com.modporter.rules.legacy.Forge1710To189Directions
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1710To189DirectionsTest {
    @Test fun updatesTypedLexicalOffsetsAndSixElementIteration() {
        val legacy = """
            import net.minecraftforge.common.util.ForgeDirection;
            class Example {
                ForgeDirection field = ForgeDirection.WEST;
                void scan() {
                    read(field.offsetX);
                    for (ForgeDirection local : ForgeDirection.VALID_DIRECTIONS) {
                        read(local.offsetY);
                    }
                }
                void unrelated(Other field) { read(field.offsetX); }
            }
        """.trimIndent()
        val result = Forge1710To189Directions.rewrite(legacy)
        assertTrue(result.refused.isEmpty())
        assertTrue("EnumFacing field = EnumFacing.WEST;" in result.source)
        assertTrue("read(field.getFrontOffsetX());" in result.source)
        assertTrue("EnumFacing local : EnumFacing.values()" in result.source)
        assertTrue("read(local.getFrontOffsetY());" in result.source)
        assertTrue("void unrelated(Other field) { read(field.offsetX); }" in result.source)
        assertTrue(Forge1710To189Directions.rewrite(result.source).edits.isEmpty())
    }

    @Test fun changingTheProjectNamespaceAndOwnerDoesNotChangeDirectionMigration() {
        val old = """
            package org.firstproject;
            import net.minecraftforge.common.util.ForgeDirection;
            class FirstMachine {
                ForgeDirection side = ForgeDirection.WEST;
                int offset() { return side.offsetZ; }
            }
        """.trimIndent()
        fun rename(input: String) = input.replace("org.firstproject", "com.unseenproject")
            .replace("FirstMachine", "UnknownBlock")
        val original = Forge1710To189Directions.rewrite(old)
        val renamed = Forge1710To189Directions.rewrite(rename(old))
        assertTrue(original.edits.isNotEmpty())
        assertTrue(original.refused.isEmpty())
        assertEquals(original.refused, renamed.refused)
        assertEquals(original.edits.size, renamed.edits.size)
        assertEquals(rename(original.source), renamed.source)
    }

    @Test fun preservesTheLegacyPostfixArrayDeclaration() {
        val legacy = """
            import net.minecraftforge.common.util.ForgeDirection;
            class Example {
                ForgeDirection directions[] = { ForgeDirection.WEST };
                ForgeDirection select(ForgeDirection ports[]) { return ports[0]; }
            }
        """.trimIndent()
        val result = Forge1710To189Directions.rewrite(legacy)
        assertTrue(result.refused.isEmpty())
        assertTrue("EnumFacing directions[] = { EnumFacing.WEST };" in result.source)
        assertTrue("EnumFacing select(EnumFacing ports[])" in result.source)
        assertTrue(Forge1710To189Directions.rewrite(result.source).edits.isEmpty())
    }

    @Test fun unsafeUnknownAndIndexesRefuseInsteadOfGuessing() {
        for (site in listOf("ForgeDirection.UNKNOWN", "ForgeDirection.getOrientation(anyIndex)")) {
            val legacy = "import net.minecraftforge.common.util.ForgeDirection; class Example { Object sample = $site; }"
            val result = Forge1710To189Directions.rewrite(legacy)
            assertTrue(result.refused.isNotEmpty())
            assertTrue(result.edits.isEmpty())
            assertEquals(legacy, result.source)
        }
    }
}

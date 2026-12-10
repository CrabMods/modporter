package com.modporter.core.transforms.structural

import kotlin.test.Test
import kotlin.test.assertEquals

class ModIdOwnerLookupTest {
    @Test
    fun `cross file owner lookup keeps nested wildcard imports and accessibility`() {
        val entry = """
            package consumer;
            import ids.*;
            @Mod(Owner.Nested.MOD_ID)
            public class EntryPoint {}
        """.trimIndent()
        val constants = """
            package ids;
            public class Owner {
                public static class Nested {
                    public static final String MOD_ID = "the_owner";
                }
            }
        """.trimIndent()
        val unrelated = """
            package consumer;
            // The Owner and Nested names occur here but this type owns neither.
            class Other {
                static final String MOD_ID = "unrelated";
            }
        """.trimIndent()

        val pass = StructuralRefactorPass()
        with(pass) {
            assertEquals(setOf("the_owner"), detectCrossFileModIds(listOf(entry, unrelated, constants)))
            val inaccessible = constants.replace("public class Owner", "class Owner")
            assertEquals(emptySet(), detectCrossFileModIds(listOf(entry, unrelated, inaccessible)))
        }
    }
}

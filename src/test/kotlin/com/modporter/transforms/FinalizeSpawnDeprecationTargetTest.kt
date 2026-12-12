package com.modporter.core.transforms.structural

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test

class FinalizeSpawnDeprecationTargetTest {
    @Test fun existingAnnotationsAreNotRepeatedAndNewExactOverridesAreStable() = runControls()
    companion object {
        val four = "ServerLevelAccessor level, DifficultyInstance difficulty, MobSpawnType kind, SpawnGroupData state"
        private fun source(annotations: String, parent: String = "Mob", parameters: String = four, additions: String = "") = """
            package neutral;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.entity.SpawnGroupData;
            import net.minecraft.world.entity.MobSpawnType;
            import net.minecraft.world.DifficultyInstance;
            import net.minecraft.world.level.ServerLevelAccessor;
            $additions
            class Fixture extends $parent {
            $annotations
                public SpawnGroupData finalizeSpawn($parameters) { return state; }
            }
        """.trimIndent()
        fun runControls() {
            val pass = StructuralRefactorPass()
            val existing = listOf(
                source("    @Override\n        @Deprecated"),
                source("    @Deprecated(since = \"1\")\n        @Override"),
                source("    @Override // attached\n  @java.lang.Deprecated(forRemoval = false)").replace("\n","\r\n"),
                source("    @Deprecated @Override"),
                source("    @Override\n        @Deprecated", additions = "import other.Deprecated;"),
                source("    @Override\n        @other.Deprecated")
            )
            for ((i, text) in existing.withIndex()) check(pass.markRequiredDeprecatedOverrides(text) == text) { i }
            val plain = source("    @Override").replace("\n","\r\n")
            val fix = pass.markRequiredDeprecatedOverrides(plain)
            check(fix == plain.replace("    @Override", "    @java.lang.Deprecated\r\n    @Override"))
            check(pass.markRequiredDeprecatedOverrides(fix) == fix)
            val neighbors = listOf(
                source("    @Override", parent = "Foreign"),
                source("    @Override", parameters = "$four, net.minecraft.nbt.CompoundTag legacy"),
                source("    @Override", parameters = four.replace("DifficultyInstance", "other.DifficultyInstance")),
                source("    @Override", additions = "import other.Override;"),
                source("    @Override", additions = "import other.Deprecated;"),
                source("    @Override", additions = "import other.*;"),
                source("    @Override").replace("class Fixture extends Mob {", "class Fixture extends Mob { @interface Deprecated {}"),
                source("    @Override").replace("class Fixture extends Mob {", "class Fixture extends Mob { @interface Override {}"),
                source("    @Override").replace("    public SpawnGroupData", "    public static SpawnGroupData"),
                source("    @Override").replace("    public SpawnGroupData", "    protected SpawnGroupData"),
                source("    // mention @Override"),
                source("    @Override").replace("finalizeSpawn(", "finalizeShadow(")
            )
            for ((i, text) in neighbors.withIndex()) check(pass.markRequiredDeprecatedOverrides(text) == text) { i }
            val near = source("    @Override").replace("class Fixture extends Mob {", """
                class Fixture extends Mob {
                    @Deprecated public int near() { return 1; }
            """.trimIndent())
            val out = pass.markRequiredDeprecatedOverrides(near)
            check("@Deprecated public int near() { return 1; }" in out)
            check(out.split("@java.lang.Deprecated").size == 2)
            println("six existing or shadow annotation controls; 12 non-owner/arity/shadow controls; newly exact CRLF preserved and repeat stable; adjacent annotation unaffected")
        }
    }
}

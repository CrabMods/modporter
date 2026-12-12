package com.modporter.transforms

import com.modporter.core.transforms.structural.NativeGolemCrackinessLevel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NativeGolemCrackinessLevelTest {
    private val oldOwner = "net.minecraft.world.entity.animal.IronGolem"
    private val imported = "import $oldOwner;"
    private val stockLayer = "net.minecraft.client.renderer.entity.layers.RenderLayer"
    private val old = "IronGolem.Crackiness"
    private val target = "net.minecraft.world.entity.Crackiness.Level"

    @Test
    fun movesProvenJavaTypesAndConstantsWithoutChangingGetters() {
        for ((name, pkg) in listOf("Layer" to "example.drawable", "Renamed" to "other.project")) {
            val before = """
                package $pkg;
                $imported
                import $stockLayer;
                import java.util.Map;
                class $name extends RenderLayer<Object, Object> {
                    Map<$old, String> textures = Map.of($old.LOW, "a", $old.HIGH, "b");
                    void draw(IronGolem source) {
                        $old stage = source.getCrackiness();
                        if (stage != $old.NONE) texture(stage);
                    }
                }
            """.trimIndent()
            val expected = before.replace(old, target)
            assertEquals(expected, NativeGolemCrackinessLevel.migrate(before))
            assertEquals(expected, NativeGolemCrackinessLevel.migrate(expected))
        }
        val fqn = "class Root { $oldOwner.Crackiness stage = $oldOwner.Crackiness.MEDIUM; }"
        val same = fqn.replace("$oldOwner.Crackiness", target)
        assertEquals(same, NativeGolemCrackinessLevel.migrate(fqn))
        val cr = "$imported\r\nclass Root {\r\t$old stage = /* 彩🧭 */ $old.HIGH;\r}\r"
        assertEquals(cr.replace(old, target), NativeGolemCrackinessLevel.migrate(cr))
        val literal = "$imported class Root { String documentation = \"$old.NONE\"; $old stage = $old.NONE; }"
        assertEquals(literal.replace("$old stage = $old.NONE", "$target stage = $target.NONE"),
            NativeGolemCrackinessLevel.migrate(literal))
        val ownershipConflict = "$imported class Root { $old state = $old.NONE; }"
        assertEquals(ownershipConflict, NativeGolemCrackinessLevel.migrate(ownershipConflict) { true })
    }

    @Test
    fun keepsUnknownAndOutOfScopeShapesByteIdentical() {
        for (source in listOf(
            "import example.IronGolem; class Root { $old stage = $old.NONE; }",
            "class Root { class IronGolem { enum Crackiness { NONE } } $old stage = $old.NONE; }",
            "$imported class Root<IronGolem> { $old stage; }",
            "$imported class Root { Object IronGolem; void run(){ consume($old.NONE); } }",
            "$imported class Root extends Unknown { $old stage; }",
            "$imported class Root implements Unknown { $old stage; }",
            "$imported class Root { Object net; $old stage = $old.NONE; }",
            "$imported class Root { $old stage = $old.byFraction(0.25F); }",
            "$imported import static $oldOwner.Crackiness.NONE; class Root { $old stage = NONE; }",
            "import $oldOwner.Crackiness; class Root { Crackiness stage = Crackiness.NONE; }",
            "$imported class Root { String state = \"$old.NONE\"; }",
            "$imported class Root { $old stage = $old.NONE; void f($old other) {} }",
            "$imported class Root { $old stage = $old.CUSTOM; }",
            "$imported class Root { $old stage = $old.NONE; Object f = $old::values; }",
            "$imported class Root { $old stage = $old.NONE; } // " + '\\' + "u000a hidden"
        )) {
            assertEquals(source, NativeGolemCrackinessLevel.migrate(source))
        }
    }
}

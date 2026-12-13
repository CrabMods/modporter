package com.modporter.transforms

import com.modporter.core.transforms.ast.AstTransformPass
import com.modporter.core.transforms.structural.LegacyLocalTeleporters
import com.modporter.core.transforms.structural.StructuralRefactorPass
import com.modporter.mapping.MappingDatabase
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class LegacyLocalTeleportersTest {
    @TempDir lateinit var root: Path

    private val portal = """
        package demo;
        import net.minecraft.world.entity.Entity;
        import net.minecraft.server.level.ServerLevel;
        import net.neoforged.neoforge.common.util.ITeleporter;
        class Portal {
            void enter(Entity entity, ServerLevel target) {
                ITeleporter local = new Transfer(next());
                entity.changeDimension(target, local);
                // entity.changeDimension(target, local);
            }
            int next() { return 1; }
        }
    """.trimIndent()

    private val implementation = """
        package demo;
        import net.neoforged.neoforge.common.util.ITeleporter;
        import net.minecraft.world.entity.Entity;
        import net.minecraft.server.level.ServerLevel;
        import net.minecraft.world.level.portal.PortalInfo;
        import java.util.function.Function;
        public class Transfer implements ITeleporter {
            public Transfer(int value) {}
            @Override
            public boolean playTeleportSound(ServerPlayer p, ServerLevel from, ServerLevel to) { return false; }
            @Override
            public PortalInfo getPortalInfo(Entity entity, ServerLevel target, Function<ServerLevel, PortalInfo> fallback) {
                return new PortalInfo(entity.position(), Vec3.ZERO, -180f, entity.getXRot());
            }
        }
    """.trimIndent()

    private fun put(name: String, text: String) = root.resolve("src/main/java/demo/$name.java").also {
        it.parent.createDirectories()
        it.writeText(text)
    }

    @Test fun `single use portal keeps construction and evaluates the receiver once`() {
        val caller = put("Portal", portal)
        val provider = put("Transfer", implementation)
        val pass = StructuralRefactorPass()
        val preview = pass.analyze(root)
        assertTrue(preview.changes.any { it.ruleId == "struct-local-teleporter-transition" }, preview.errors.toString())
        assertEquals(portal, caller.readText())
        val result = pass.apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        val text = caller.readText()
        assertContains(text, "Transfer local = new Transfer(next())")
        assertContains(text, "entity.changeDimension(local.getPortalInfo(entity, target))")
        assertContains(text, "// entity.changeDimension(target, local);")
        assertFalse("ITeleporter" in text)
        assertEquals(1, Regex("new Transfer").findAll(text).count())
        assertContains(provider.readText(), "new DimensionTransition(target,")
        assertTrue(pass.apply(root).changes.none { it.ruleId == "struct-local-teleporter-transition" })
    }

    @Test fun `extra uses unproven owners and custom teleporter callbacks are not inlined`() {
        val file = put("Transfer", implementation)
        fun rewrite(text: String) = LegacyLocalTeleporters(StructuralRefactorPass(), listOf(file)).rewrite(text)
        for (input in listOf(
            portal.replace("entity.changeDimension", "other().changeDimension"),
            portal.replace("entity.changeDimension", "consume(local); entity.changeDimension"),
            portal.replace("net.minecraft.world.entity.Entity", "example.Entity"),
            portal.replace("Transfer(next())", "Unknown(next())"),
            portal.replace("ServerLevel target", "String target")
        )) assertEquals(input, rewrite(input))
        file.writeText(implementation.replace("return false;", "return true;"))
        assertEquals(portal, rewrite(portal))
        file.writeText(implementation.replace("public Transfer", "void placeEntity() {} public Transfer"))
        assertEquals(portal, rewrite(portal))
    }

    @Test fun `unused JSON imports are removed only when no source use remains`() {
        val file = put("Example", """
            package demo;
            import javax.json.Json;
            import javax.json.JsonObject;
            import net.neoforged.neoforge.common.data.ForgeItemTagsProvider;
            class Example {
                JsonObject data;
                String label = "Json";
            }
        """.trimIndent())
        val pass = AstTransformPass(MappingDatabase.loadDefault())
        assertTrue(pass.apply(root).errors.isEmpty())
        val output = file.readText()
        assertContains(output, "import javax.json.JsonObject;")
        assertFalse("import javax.json.Json;" in output)
        assertFalse("ForgeItemTagsProvider" in output)
        assertTrue(pass.apply(root).changes.isEmpty())
    }
}

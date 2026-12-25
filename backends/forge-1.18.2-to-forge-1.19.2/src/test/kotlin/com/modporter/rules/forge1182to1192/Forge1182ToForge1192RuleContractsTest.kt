package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1182ToForge1192RuleContractsTest {
    @TempDir lateinit var temp: Path

    @Test fun `rewrites reviewed guarded and one-way merge contracts with paired synthetic SDK`() {
        val sdkPair = buildSdkPair(temp.resolve("sdk-match"))
        val modDir = temp.resolve("match-mod").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/contract").createDirectories()
        val sample = pkg.resolve("ContractTypes.java")
        sample.writeText(
            """
            package com.example.contract;

            import net.minecraft.network.chat.BaseComponent;
            import net.minecraftforge.client.event.ColorHandlerEvent;
            import net.minecraftforge.client.event.ParticleFactoryRegisterEvent;
            import net.minecraftforge.client.event.RenderGameOverlayEvent;
            import net.minecraftforge.client.model.ForgeModelDataManager;
            import net.minecraftforge.client.model.data.IModelData;
            import net.minecraftforge.event.entity.EntityJoinWorldEvent;
            import net.minecraftforge.event.entity.EntityLeaveWorldEvent;
            import net.minecraftforge.event.world.WorldEvent;
            import net.minecraftforge.fluids.FluidAttributes;

            public class ContractTypes {
                public BaseComponent text;
                public EntityJoinWorldEvent joinEv;
                public EntityLeaveWorldEvent leaveEv;
                public WorldEvent worldEv;
                public FluidAttributes fluid;
                public IModelData modelData;
                public ForgeModelDataManager dataMgr;
                public RenderGameOverlayEvent overlayEv;
                public ColorHandlerEvent colorEv;
                public ParticleFactoryRegisterEvent particleEv;
            }
            """.trimIndent(),
        )

        val ctx = Forge1182SdkContext(sdkPair)
        val result = Forge1182ToForge1192TypedApiPass(ctx).apply(modDir)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val ported = sample.readText()
        assertTrue("import net.minecraft.network.chat.MutableComponent;" in ported, ported)
        assertTrue("import net.minecraftforge.event.entity.EntityJoinLevelEvent;" in ported, ported)
        assertTrue("import net.minecraftforge.event.entity.EntityLeaveLevelEvent;" in ported, ported)
        assertTrue("import net.minecraftforge.event.level.LevelEvent;" in ported, ported)
        assertTrue("import net.minecraftforge.fluids.FluidType;" in ported, ported)
        assertTrue("import net.minecraftforge.client.model.data.ModelData;" in ported, ported)
        assertTrue("import net.minecraftforge.client.model.data.ModelDataManager;" in ported, ported)
        assertTrue("import net.minecraftforge.client.event.RenderGuiOverlayEvent;" in ported, ported)
        assertTrue("import net.minecraftforge.client.event.RegisterColorHandlersEvent;" in ported, ported)
        assertTrue("import net.minecraftforge.client.event.RegisterParticleProvidersEvent;" in ported, ported)
        assertFalse("EntityJoinWorldEvent" in ported, ported)
        assertFalse("EntityLeaveWorldEvent" in ported, ported)
        assertFalse("ForgeModelDataManager" in ported, ported)
        assertFalse("IModelData" in ported, ported)

        val valRes = Forge1182ToForge1192ValidationPass(ctx).analyze(modDir)
        assertTrue(valRes.errors.isEmpty(), "Unexpected validation errors: ${valRes.errors}")
    }

    @Test fun `leaves unrelated user symbols untouched and rejects forbidden surviving 1_18_2 imports`() {
        val sdkPair = buildSdkPair(temp.resolve("sdk-neg"))
        val modDir = temp.resolve("unrelated-mod").createDirectories()
        val customPkg = modDir.resolve("src/main/java/com/example/custom").createDirectories()
        customPkg.resolve("WorldEvent.java").writeText("package com.example.custom; public class WorldEvent {}")
        customPkg.resolve("FluidAttributes.java").writeText("package com.example.custom; public class FluidAttributes {}")
        customPkg.resolve("IModelData.java").writeText("package com.example.custom; public interface IModelData {}")
        customPkg.resolve("EntityLeaveWorldEvent.java").writeText("package com.example.custom; public class EntityLeaveWorldEvent {}")

        val usePkg = modDir.resolve("src/main/java/com/example/use").createDirectories()
        val useFile = usePkg.resolve("UnrelatedUser.java")
        useFile.writeText(
            """
            package com.example.use;

            import com.example.custom.EntityLeaveWorldEvent;
            import com.example.custom.FluidAttributes;
            import com.example.custom.IModelData;
            import com.example.custom.WorldEvent;

            public class UnrelatedUser {
                public WorldEvent worldEv;
                public FluidAttributes fluid;
                public IModelData data;
                public EntityLeaveWorldEvent leaveEv;
            }
            """.trimIndent(),
        )

        val ctx = Forge1182SdkContext(sdkPair)
        val result = Forge1182ToForge1192TypedApiPass(ctx).apply(modDir)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val ported = useFile.readText()
        assertTrue("import com.example.custom.WorldEvent;" in ported, ported)
        assertTrue("import com.example.custom.FluidAttributes;" in ported, ported)
        assertTrue("import com.example.custom.IModelData;" in ported, ported)
        assertTrue("import com.example.custom.EntityLeaveWorldEvent;" in ported, ported)
        assertFalse("LevelEvent" in ported, ported)
        assertFalse("FluidType" in ported, ported)
        assertFalse("EntityLeaveLevelEvent" in ported, ported)

        // Validation pass must reject surviving forbidden 1.18.2 imports explicitly
        val staleDir = temp.resolve("stale-mod").createDirectories()
        val stalePkg = staleDir.resolve("src/main/java/com/example/stale").createDirectories()
        stalePkg.resolve("Stale.java").writeText(
            """
            package com.example.stale;
            import net.minecraft.network.chat.BaseComponent;
            import net.minecraftforge.event.RegistryEvent;
            public class Stale {}
            """.trimIndent(),
        )
        val valRes = Forge1182ToForge1192ValidationPass(ctx).analyze(staleDir)
        assertTrue(valRes.errors.any { "BaseComponent" in it }, valRes.errors.toString())
        assertTrue(valRes.errors.any { "RegistryEvent" in it }, valRes.errors.toString())
    }

    private fun buildSdkPair(dir: Path): SdkPair {
        dir.createDirectories()
        val srcJar = compileStubJar(
            dir.resolve("src-1.18.2"),
            dir.resolve("forge-1.18.2.jar"),
            mapOf(
                "net/minecraft/network/chat/BaseComponent.java" to "package net.minecraft.network.chat; public abstract class BaseComponent {}",
                "net/minecraftforge/client/event/ColorHandlerEvent.java" to "package net.minecraftforge.client.event; public class ColorHandlerEvent {}",
                "net/minecraftforge/client/event/ParticleFactoryRegisterEvent.java" to "package net.minecraftforge.client.event; public class ParticleFactoryRegisterEvent {}",
                "net/minecraftforge/client/event/RenderGameOverlayEvent.java" to "package net.minecraftforge.client.event; public class RenderGameOverlayEvent {}",
                "net/minecraftforge/client/model/ForgeModelDataManager.java" to "package net.minecraftforge.client.model; public class ForgeModelDataManager {}",
                "net/minecraftforge/client/model/data/IModelData.java" to "package net.minecraftforge.client.model.data; public interface IModelData {}",
                "net/minecraftforge/event/entity/EntityJoinWorldEvent.java" to "package net.minecraftforge.event.entity; public class EntityJoinWorldEvent {}",
                "net/minecraftforge/event/entity/EntityLeaveWorldEvent.java" to "package net.minecraftforge.event.entity; public class EntityLeaveWorldEvent {}",
                "net/minecraftforge/event/world/WorldEvent.java" to "package net.minecraftforge.event.world; public class WorldEvent {}",
                "net/minecraftforge/fluids/FluidAttributes.java" to "package net.minecraftforge.fluids; public class FluidAttributes {}",
            ),
        )
        val dstJar = compileStubJar(
            dir.resolve("dst-1.19.2"),
            dir.resolve("forge-1.19.2.jar"),
            mapOf(
                "net/minecraft/network/chat/MutableComponent.java" to "package net.minecraft.network.chat; public class MutableComponent {}",
                "net/minecraftforge/client/event/RegisterColorHandlersEvent.java" to "package net.minecraftforge.client.event; public class RegisterColorHandlersEvent {}",
                "net/minecraftforge/client/event/RegisterParticleProvidersEvent.java" to "package net.minecraftforge.client.event; public class RegisterParticleProvidersEvent {}",
                "net/minecraftforge/client/event/RenderGuiOverlayEvent.java" to "package net.minecraftforge.client.event; public class RenderGuiOverlayEvent {}",
                "net/minecraftforge/client/model/data/ModelDataManager.java" to "package net.minecraftforge.client.model.data; public class ModelDataManager {}",
                "net/minecraftforge/client/model/data/ModelData.java" to "package net.minecraftforge.client.model.data; public class ModelData {}",
                "net/minecraftforge/event/entity/EntityJoinLevelEvent.java" to "package net.minecraftforge.event.entity; public class EntityJoinLevelEvent {}",
                "net/minecraftforge/event/entity/EntityLeaveLevelEvent.java" to "package net.minecraftforge.event.entity; public class EntityLeaveLevelEvent {}",
                "net/minecraftforge/event/level/LevelEvent.java" to "package net.minecraftforge.event.level; public class LevelEvent {}",
                "net/minecraftforge/fluids/FluidType.java" to "package net.minecraftforge.fluids; public class FluidType {}",
            ),
        )
        val lock = dir.resolve("sdk.json")
        lock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.18.2-to-forge-1.19.2",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent(),
        )
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        return requireNotNull(SdkPair.resolve(lock, ctx))
    }

    private fun compileStubJar(srcRoot: Path, outJar: Path, sources: Map<String, String>): Path {
        val classesDir = srcRoot.resolve("classes").createDirectories()
        val javaFiles = sources.map { (rel, body) ->
            val p = srcRoot.resolve("src/$rel")
            p.parent.createDirectories()
            p.writeText(body)
            p
        }
        val javac = ToolProvider.getSystemJavaCompiler()
        val fm = javac.getStandardFileManager(null, null, null)
        val ok = javac.getTask(null, fm, null, listOf("-d", classesDir.toString()), null, fm.getJavaFileObjectsFromPaths(javaFiles)).call()
        fm.close()
        assertTrue(ok, "Synthetic SDK stub compilation failed for $outJar")
        JarOutputStream(Files.newOutputStream(outJar)).use { jar ->
            Files.walk(classesDir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.sorted().forEach { cls ->
                    jar.putNextEntry(JarEntry(classesDir.relativize(cls).toString().replace('\\', '/')))
                    jar.write(Files.readAllBytes(cls))
                    jar.closeEntry()
                }
            }
        }
        return outJar
    }

    private fun sha256(path: Path): String =
        MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
            .joinToString("") { "%02x".format(it) }
}

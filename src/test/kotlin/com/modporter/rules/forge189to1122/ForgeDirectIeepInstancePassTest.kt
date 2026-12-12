package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeDirectIeepInstancePassTest {
    @TempDir lateinit var temp: Path
    private val direct = ForgeLegacyIeepInstancePass.directProfile
    private val previous = ForgeLegacyIeepInstancePass.profile
    private val provider = Forge189ToForge1122RulePackProvider()
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }

    private fun manifest(): Path {
        val path = System.getenv("MODPORTER_FORGE189_DIRECT_IEEP_INPUTS")
        assumeTrue(!path.isNullOrBlank(), "Requires pinned direct IEEP runtime and original SDKs")
        return Path.of(requireNotNull(path))
    }

    private fun selected(path: Path = manifest(), profile: String = direct) =
        provider.create(context, PipelineOptions(routeRuleInputs = path, validatedRouteRuleInputProfile = profile))

    @Test fun directAndInitialSelectorsAreIndependent() {
        assertTrue(listOf(direct, previous).all { it in provider.routeRuleInputProfiles })
        assertTrue(provider.create(context, PipelineOptions()).none { direct in it.registeredRuleIds })
        assertEquals(setOf(direct), selected(temp).single().registeredRuleIds)
        assertTrue(selected(temp, previous).none { direct in it.registeredRuleIds })
        assertEquals("modporter\$ieepV1\$register", ForgeLegacyIeepInstancePlanner.Abi.INITIAL.register)
        assertEquals("modporter\$ieepV2\$lookup", ForgeLegacyIeepInstancePlanner.Abi.DIRECT.lookup)
    }

    private fun source() = """
        package sample;
        import net.minecraft.entity.Entity;
        import net.minecraft.world.World;
        import net.minecraft.nbt.NBTTagCompound;
        import net.minecraftforge.common.IExtendedEntityProperties;
        import net.minecraftforge.fml.common.Mod;
        @Mod(modid="state")
        public final class Host {
            private static final class Record implements IExtendedEntityProperties {
                public void init(Entity e, World w) {}
                public void saveNBTData(NBTTagCompound root) { root.setInteger("saved", 1); }
                public void loadNBTData(NBTTagCompound root) { root.getInteger("saved"); }
            }
            private static final class Owner extends Entity {
                Owner(World world) { super(world); }
                protected void entityInit() {
                    this.registerExtendedProperties("x", new Record());
                    this.registerExtendedProperties("x", new Record());
                }
                private IExtendedEntityProperties read() { return this.getExtendedProperties("x1"); }
                protected void readEntityFromNBT(NBTTagCompound root) {}
                protected void writeEntityToNBT(NBTTagCompound root) {}
            }
        }
    """.trimIndent().replace("\n", "\r\n")

    private fun put(s: String): Path {
        val dir = Files.createDirectories(temp.resolve("src/main/java/sample"))
        return Files.writeString(dir.resolve("Host.java"), s)
    }

    @Test fun directInstanceAbiPreservesCallbacksAndInstallsNothing() {
        val rule = selected().single()
        val before = source()
        val file = put(before)
        assertEquals(3, rule.analyze(temp).acceptedMatches.size)
        assertEquals(before, Files.readString(file))
        val result = rule.apply(temp)
        assertEquals(3, result.acceptedMatches.size, result.toString())
        val expected = before.replace("net.minecraftforge.common.IExtendedEntityProperties",
                "com.modporter.runtime.forge1122.ieep.LegacyEntityProperties.IExtendedEntityProperties")
            .replace("@Mod(modid=\"state\")",
                "@Mod(modid=\"state\", dependencies = \"required-after:modporter_ieep_1122_runtime@[0.2.0]\")")
            .replace("registerExtendedProperties", "modporter\$ieepV2\$register")
            .replace("getExtendedProperties", "modporter\$ieepV2\$lookup")
        assertEquals(expected, Files.readString(file))
        assertFalse(Files.exists(temp.resolve("modporter-runtime")))
        assertFalse(Files.exists(temp.resolve("build.gradle")))
    }

    @Test fun assertEvidenceCannotBeReclassifiedByEditingTheFirstLine() {
        val lines = Files.readAllLines(manifest()).toMutableList()
        val before = source()
        val file = put(before)
        val stale = Files.write(temp.resolve("manifest"), listOf(previous) + lines.drop(1))
        val legacy = selected(stale, previous).filterIsInstance<ForgeLegacyIeepInstancePass>().single()
        assertTrue(legacy.apply(temp).errors.single().contains("runtime pin mismatch"))
        lines[3] = lines[2]
        Files.write(stale, lines)
        assertTrue(selected(stale).single().apply(temp).errors.single().contains("overlay pin mismatch"))
        assertEquals(before, Files.readString(file))
    }

    @Test fun dynamicKeyOpenClassEscapedMethodAndLifecycleReentryAreHeld() {
        val rule = selected().single()
        for (text in listOf(
            source().replace("final class Owner", "class Owner"),
            source().replace("final class Record", "class Record"),
            source().replace("\"x1\"", "new String(\"x1\")"),
            source().replace("return this.getExtendedProperties", "entityInit(); return this.getExtendedProperties"),
            source().replace("private IExtendedEntityProperties read()", "public IExtendedEntityProperties read()"),
            source().replace("private IExtendedEntityProperties read()",
                "private java.util.function.Function<String, Object> ref() { return this::getExtendedProperties; }\n" +
                    "private IExtendedEntityProperties read()")
        )) {
            val path = put(text)
            val result = rule.apply(temp)
            assertEquals(0, result.changeCount, result.toString())
            assertTrue(result.errors.isNotEmpty(), result.toString())
            assertEquals(text, Files.readString(path))
        }
    }

    @Test fun anotherCompilationUnitPreventsPartialRewrite() {
        val original = source()
        val file = put(original)
        val additional = Files.writeString(file.resolveSibling("Unrelated.java"), "package sample; final class Unrelated {}")
        val result = selected().single().apply(temp)
        assertEquals(0, result.changeCount)
        assertTrue(result.errors.single().contains("exactly one"))
        assertEquals(original, Files.readString(file))
        assertEquals("package sample; final class Unrelated {}", Files.readString(additional))
    }
}

package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Sources are small complete Java compilation units, not migrated mods or substitute SDK stubs. */
class ForgeTypedBlocksFieldPassTest {
    @TempDir lateinit var temp: Path

    @Test fun typedProfileIsNotInDefaultProvider() {
        val route = MigrationRoute("forge189-test", "forge@1.8.9", "forge@1.12.2",
            listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL)
        val context = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target),
            allowExperimental = true)
        val provider = Forge189ToForge1122RulePackProvider()
        assertTrue(provider.create(context, PipelineOptions()).none { it is ForgeTypedBlocksFieldPass })
        val path = root().resolve("selection.txt")
        val withProfile = PipelineOptions(routeRuleInputs = path, validatedRouteRuleInputProfile = ForgeTypedBlocksFieldPass.profile)
        assertTrue(provider.create(context, withProfile).single { it is ForgeTypedBlocksFieldPass } is ForgeTypedBlocksFieldPass)
    }

    @Test fun rejectsUnpinnedOldSdkBeforeAttribution() {
        val project = root()
        val source = java(project, "probe/A.java", IMPORTED)
        val bogus = blankJar()
        rejected(project, source, ForgeTypedBlocksFieldPass(profile(bogus, bogus)), "old named SDK pin mismatch")
    }

    @Test fun importedAliasIsStagedAndRepeatedPassIsANoop() {
        val project = root()
        val source = java(project, "probe/A.java", IMPORTED)
        val pass = withPinnedSdks()
        val report = pass.analyze(project)
        assertTrue(report.errors.isEmpty(), report.errors.toString())
        assertTrue(report.changes.isNotEmpty())
        assertEquals(IMPORTED, Files.readString(source))
        val applied = pass.apply(project)
        assertTrue(applied.errors.isEmpty(), applied.errors.toString())
        assertTrue(applied.changes.isNotEmpty())
        val migrated = IMPORTED.replace(".grass", ".GRASS").replace(".dirt", ".DIRT")
        assertEquals(migrated, Files.readString(source))
        val repeated = pass.apply(project)
        assertTrue(repeated.errors.isEmpty(), repeated.errors.toString())
        assertTrue(repeated.changes.isEmpty())
        assertEquals(migrated, Files.readString(source))
    }

    @Test fun fullyQualifiedAliasKeepsQualifierAndComments() {
        val project = root()
        val source = java(project, "shape/B.java", QUALIFIED)
        val pass = withPinnedSdks()
        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        assertTrue(result.changes.isNotEmpty())
        assertEquals(QUALIFIED.replace(".flowing_water", ".FLOWING_WATER").replace(".water", ".WATER"),
            Files.readString(source))
    }

    @Test fun rejectsSameFqnAndAuthoredQualifierShadows() {
        val pass = withPinnedSdks()
        val nativeShadow = root()
        val fake = java(nativeShadow, "net/minecraft/init/Blocks.java",
            "package net.minecraft.init; public class Blocks { public static final int grass=4; int read(){return Blocks.grass;} }")
        rejected(nativeShadow, fake, pass, "Authored stock namespace")
        val project = root()
        val local = java(project, "probe/A.java",
            "package probe; class A { static class Blocks { static int grass=1; } int read(){return Blocks.grass;} }")
        rejected(project, local, pass, "does not belong to the native typed owner")
    }

    @Test fun rejectsWrongTargetAuthorityAndTargetInvalidExactOutput() {
        val project = root()
        val source = java(project, "probe/A.java", IMPORTED)
        val (old, _) = pinnedSdks()
        rejected(project, source, ForgeTypedBlocksFieldPass(profile(old, blankJar())), "target named SDK pin mismatch")
        val preflight = root()
        val oldApi = java(preflight, "probe/A.java", """
            package probe;
            import net.minecraft.init.Blocks;
            import net.minecraft.world.World;
            class A { Object read(World w){w.getBiomeGenForCoords(w.getSpawnPoint());return Blocks.grass;} }
        """.trimIndent())
        rejected(preflight, oldApi, withPinnedSdks(), "target javac attribution rejected")
    }

    @Test fun rejectsAlternateSourceTopologyAndStaticImport() {
        val pass = withPinnedSdks()
        val project = root()
        val source = java(project, "probe/A.java", IMPORTED)
        Files.writeString(project.resolve("build.gradle"), "// alternate source topology not qualified")
        rejected(project, source, pass, "not build scripts")
        val staticImport = root()
        val file = java(staticImport, "probe/A.java",
            "package probe; import static net.minecraft.init.Blocks.grass; class A { Object read(){return grass;} }")
        rejected(staticImport, file, pass, "Static Blocks imports")
    }

    @Test fun legitimateEmptyAndUnrelatedCohortsDoNothing() {
        val pass = withPinnedSdks()
        val empty = pass.apply(root())
        assertTrue(empty.errors.isEmpty())
        assertTrue(empty.changes.isEmpty())
        val project = root()
        val contents = "package probe; class U { static class Seed { static int grass=1; } int read(){return Seed.grass;} }"
        val source = java(project, "probe/U.java", contents)
        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        assertTrue(result.changes.isEmpty())
        assertEquals(contents, Files.readString(source))
    }

    private fun root(): Path = Files.createTempDirectory(temp, "physical-project-").toRealPath()
    private fun java(root: Path, relative: String, source: String): Path =
        root.resolve("src/main/java").resolve(relative).also {
            Files.createDirectories(it.parent)
            Files.writeString(it, source)
        }

    private fun profile(old: Path, target: Path): Path = Files.createTempFile(temp, "profile-", ".txt").toRealPath().also {
        Files.writeString(it, "${ForgeTypedBlocksFieldPass.profile}\n$old\n$target\n")
    }

    private fun blankJar(): Path = Files.createTempFile(temp, "untrusted-", ".jar").toRealPath().also {
        JarOutputStream(Files.newOutputStream(it)).use { }
    }

    private fun pinnedSdks(): Pair<Path,Path> {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),
            "Use the two exact pinned named SDKs documented for the typed Blocks profile")
        return Path.of(old!!).toRealPath() to Path.of(target!!).toRealPath()
    }

    private fun withPinnedSdks(): ForgeTypedBlocksFieldPass =
        pinnedSdks().let { (old, target) -> ForgeTypedBlocksFieldPass(profile(old, target)) }

    private fun rejected(project: Path, source: Path, pass: ForgeTypedBlocksFieldPass, message: String) {
        val before = Files.readString(source)
        val result = pass.apply(project)
        assertTrue(result.errors.any { message in it }, result.errors.toString())
        assertTrue(result.changes.isEmpty())
        assertEquals(before, Files.readString(source))
    }

    private companion object {
        val IMPORTED = """
            package probe;
            import net.minecraft.init.Blocks;
            class A { Object[] read(){return new Object[]{Blocks.grass, Blocks.dirt};} }
        """.trimIndent()
        val QUALIFIED = """
            package shape;
            class B {
                Object[] read(){return new Object[]{net.minecraft.init.Blocks /* gap */ .flowing_water, net.minecraft.init.Blocks.water};}
            }
        """.trimIndent()
    }
}

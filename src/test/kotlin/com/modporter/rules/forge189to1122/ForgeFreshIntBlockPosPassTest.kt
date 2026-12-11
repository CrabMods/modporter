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

class ForgeFreshIntBlockPosPassTest {
    @TempDir lateinit var temp: Path

    @Test fun defaultDoesNotLoadProfile() {
        val r = MigrationRoute("forge-int-coordinate-proof", "forge@1.8.9", "forge@1.12.2",
            listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL)
        val context = MigrationContext(r,PlatformProfiles.get(r.source),PlatformProfiles.get(r.target),allowExperimental = true)
        val provider = Forge189ToForge1122RulePackProvider()
        assertTrue(provider.create(context,PipelineOptions()).none { it is ForgeFreshIntBlockPosPass })
        val options = PipelineOptions(routeRuleInputs = root().resolve("selected.txt"),
            validatedRouteRuleInputProfile = ForgeFreshIntBlockPosPass.profile)
        assertTrue(provider.create(context,options).any { it is ForgeFreshIntBlockPosPass })
    }

    @Test fun wrongOldAuthorityLeavesSourceUnchanged() {
        val project = root()
        val source = source(project,IMPORTED)
        val untrusted = blankJar()
        rejects(project,source,ForgeFreshIntBlockPosPass(profile(untrusted,untrusted)),"old named SDK pin mismatch")
    }

    @Test fun exactImportedIntegerOffsetsPreserveArgumentTextAndAreIdempotent() {
        val project = root()
        val source = source(project,IMPORTED)
        val pass = exact()
        val report = pass.analyze(project)
        assertTrue(report.errors.isEmpty(),report.errors.toString())
        assertTrue(report.changes.isNotEmpty())
        assertEquals(IMPORTED,Files.readString(source))
        positive(project,source,pass,IMPORTED.replace(OLD,TARGET))
        val second = pass.apply(project)
        assertTrue(second.errors.isEmpty(),second.errors.toString())
        assertTrue(second.changes.isEmpty())
        assertEquals(IMPORTED.replace(OLD,TARGET),Files.readString(source))
    }

    @Test fun exactFullyQualifiedIntegerAllocationAndChainedReads() {
        val project = root()
        val file = source(project,QUALIFIED)
        positive(project,file,exact(),QUALIFIED.replace(OLD,TARGET))
    }

    @Test fun rejectsDoubleAndMutableConstructorsEvenIfTheyProduceBlockPos() {
        val pass = exact()
        blocked(pass,"Object read(){final BlockPos p=new BlockPos(1.25,2,3);return p.getX();}", "three-int")
        blocked(pass,"Object read(){final BlockPos p=new BlockPos.MutableBlockPos(1,2,3);return p.getX();}", "three-int")
        blocked(pass,"Object read(){final BlockPos p=new BlockPos(1,2,3){};return p.getX();}", "fresh final locals")
    }

    @Test fun rejectsFieldsOpenParametersAndEscapingCoordinateValues() {
        val pass = exact()
        blocked(pass,"final BlockPos p=new BlockPos(1,2,3); int read(){return p.getX();}", "fields, parameters")
        blocked(pass,"int read(BlockPos p){return p.getX();}", "fields, parameters")
        blocked(pass,"Object read(){final BlockPos p=new BlockPos(1,2,3);return p;}", "escapes")
        blocked(pass,"Object read(){final BlockPos p=new BlockPos(1,2,3);return p.add(1,1,1);}", "only be consumed")
        blocked(pass,"Object read(){final BlockPos p=new BlockPos(1,2,3);java.util.function.IntSupplier s=p::getX;return s;}", "escapes")
        blocked(pass,"Object read(){return BlockPos.ORIGIN;}", "Unexpected native coordinate type use")
        blocked(pass,"java.util.function.IntSupplier read(){final BlockPos p=new BlockPos(1,2,3);return () -> p.getX();}", "captured")
        blocked(pass,"Object read(){final BlockPos p=new BlockPos(1,2,3);class Nested{int x(){return p.getX();}} return new Nested();}", "captured")
    }

    @Test fun unrelatedAuthoredCoordinatesAndTextRemainExactlyUnchanged() {
        val project = root()
        val text = """
            package probe;
            class A {
                static final class BlockPos {
                    int ordinary;
                    BlockPos(int x,int y,int z){ordinary=x+y+z;}
                }
                String ownerSpelling = "$OLD";
                int read(){ final BlockPos p=new BlockPos(1,2,3);return p.ordinary; }
            }
        """.trimIndent()
        val file = source(project,text)
        val report = exact().apply(project)
        assertTrue(report.errors.isEmpty(),report.errors.toString())
        assertTrue(report.changes.isEmpty())
        assertEquals(text,Files.readString(file))
    }

    @Test fun rejectsWrongTargetAuthorityAndOldValidTargetInvalidWholeFile() {
        val (old, _) = pinned()
        val project = root()
        val file = source(project,IMPORTED)
        rejects(project,file,ForgeFreshIntBlockPosPass(profile(old,blankJar())),"target named SDK pin mismatch")
        val oldType = root()
        val source = source(oldType,"""
            package probe;
            import net.minecraft.world.World;
            import $OLD;
            class A { int read(World w) {w.getBiomeGenForCoords(w.getSpawnPoint());final BlockPos p=new BlockPos(1,2,3);return p.getY();} }
        """.trimIndent())
        rejects(oldType,source,exact(),"target javac attribution rejected")
    }

    @Test fun preflightsSameFqnShadowAndAlternateBuildTopology() {
        val pass = exact()
        val shadow = root()
        val source = source(shadow,"package net.minecraft.util; public class BlockPos { public BlockPos(int x,int y,int z){} }",
            "net/minecraft/util/BlockPos.java")
        rejects(shadow,source,pass,"Authored stock namespace")
        val alternate = root()
        val file = source(alternate,IMPORTED)
        Files.writeString(alternate.resolve("build.gradle"),"// external topology not qualified")
        rejects(alternate,file,pass,"not build scripts")
    }

    private fun root() = Files.createTempDirectory(temp,"coordinate-source-").toRealPath()
    private fun source(project: Path, text: String, name: String = "probe/A.java") = project.resolve("src/main/java").resolve(name).also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }

    private fun blocked(pass: ForgeFreshIntBlockPosPass, body: String, message: String) {
        val project = root()
        val source = source(project,"package probe; import $OLD; class A { $body }")
        rejects(project,source,pass,message)
    }

    private fun profile(old: Path, target: Path): Path = Files.createTempFile(temp,"coordinate-profile-",".txt").toRealPath().also {
        Files.writeString(it,"${ForgeFreshIntBlockPosPass.profile}\n$old\n$target\n")
    }

    private fun pinned(): Pair<Path,Path> {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"Native Forge SDKs documented by the source profile")
        return Path.of(old!!).toRealPath() to Path.of(target!!).toRealPath()
    }

    private fun exact() = pinned().let { (old,target)-> ForgeFreshIntBlockPosPass(profile(old,target)) }
    private fun blankJar() = Files.createTempFile(temp,"untrusted-",".jar").toRealPath().also {
        JarOutputStream(Files.newOutputStream(it)).use {}
    }

    private fun positive(project: Path, source: Path, pass: ForgeFreshIntBlockPosPass, expected: String) {
        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(),result.errors.toString())
        assertTrue(result.changes.isNotEmpty())
        assertEquals(expected,Files.readString(source))
    }

    private fun rejects(project: Path, source: Path, pass: ForgeFreshIntBlockPosPass, expected: String) {
        val before = Files.readString(source)
        val result = pass.apply(project)
        assertTrue(result.errors.any { expected in it },result.errors.toString())
        assertTrue(result.changes.isEmpty())
        assertEquals(before,Files.readString(source))
    }

    private companion object {
        const val OLD = "net.minecraft.util.BlockPos"
        const val TARGET = "net.minecraft.util.math.BlockPos"
        val IMPORTED = """
            package probe;
            import $OLD;
            class A {
                int read(int x,int y,int z) {
                    final BlockPos pos = new BlockPos(x++, y, z);
                    return x + pos.getX() + pos.add(-2,0,4).getZ();
                }
            }
        """.trimIndent()
        val QUALIFIED = """
            package probe;
            class A {
                int read() {
                    final $OLD p = new $OLD(-30, -1, -300);
                    return p.add(0,0,0).add(1,-2,3).getY();
                }
            }
        """.trimIndent()
    }
}

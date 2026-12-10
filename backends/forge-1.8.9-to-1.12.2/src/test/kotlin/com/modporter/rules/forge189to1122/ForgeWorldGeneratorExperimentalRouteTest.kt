package com.modporter.rules.forge189to1122

import com.github.ajalt.clikt.core.UsageError
import com.modporter.cli.PortCommand
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.routes.RouteStatus
import com.modporter.rules.RulePackProvider
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.ServiceLoader
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ForgeWorldGeneratorExperimentalRouteTest {
    @TempDir lateinit var temp: Path

    @Test
    fun `experimental gate and provider are linked once`() {
        val from = PlatformCoordinate.parse("forge@1.8.9")
        val to = PlatformCoordinate.parse("forge@1.12.2")
        val plan = MigrationRoutes.planner.plan(from, to)
        assertEquals(RouteStatus.EXPERIMENTAL, plan.steps.single().status)
        assertFailsWith<IllegalArgumentException> { MigrationEngine.context(plan) }
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        assertEquals("14.23.5.2860", ctx.target.loaderVersion)
        assertEquals("forge-1.12.2-source-only", ctx.route.validationProfile)
        assertEquals(1, ServiceLoader.load(RulePackProvider::class.java)
            .count { it.id == "forge189-forge1122" })
    }

    @Test
    fun `CLI refuses without opt-in and edits only the exact copied signature when opted in`() {
        val source = temp.resolve("source")
        val rel = Path.of("src/main/java/newplace/CaveDecorator.java")
        Files.createDirectories(source.resolve(rel).parent)
        val original = """
            package newplace;
            import java.util.Random;
            import net.minecraft.world.World;
            import net.minecraft.world.chunk.IChunkProvider;
            import net.minecraftforge.fml.common.IWorldGenerator;
            class CaveDecorator implements IWorldGenerator {
                @Override public void generate(Random r, int x, int z, World w,
                        IChunkProvider generator, IChunkProvider provider) {
                    if (provider != null) w.toString();
                }
            }
        """.trimIndent()
        Files.writeString(source.resolve(rel), original)
        val build = "minecraft_version=1.8.9\n"
        Files.writeString(source.resolve("gradle.properties"), build)
        val out = temp.resolve("output")
        val args = listOf("--src", source.toString(), "--out", out.toString(), "--offline",
            "--no-resolve-deps", "--from", "forge@1.8.9", "--to", "forge@1.12.2")

        val failure = assertFailsWith<UsageError> { PortCommand().parse(args) }
        assertTrue(failure.message.orEmpty().contains("--experimental"))
        assertFalse(Files.exists(out))
        PortCommand().parse(args + "--experimental")
        assertEquals(original, Files.readString(source.resolve(rel)))
        assertEquals(original.replace("IChunkProvider generator,",
            "net.minecraft.world.gen.IChunkGenerator generator,"), Files.readString(out.resolve(rel)))
        assertEquals(build, Files.readString(out.resolve("gradle.properties")))
    }
}

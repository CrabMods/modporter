package com.modporter.routes

import com.modporter.compat.biomeoccurrence.provenance.NativeBiomeProjectOptIn
import com.modporter.compat.biomeoccurrence.provenance.ProjectBiomeEvidence
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class Forge1182NativeBiomeExplicitOptInTest {
    @TempDir
    lateinit var workspace: Path

    @Test
    fun normalSourceMigrationIgnoresAmbientNativeEvidence() {
        val metadata = workspace.resolve("src/main/resources/pack.mcmeta")
        val language = workspace.resolve("src/main/resources/assets/example/lang/en_us.json")
        Files.createDirectories(language.parent)
        val original = """{"pack":{"pack_format":8,"description":"fixture"}}"""
        Files.writeString(metadata, original)
        Files.writeString(language, """{"example":"A translation"}""")
        val unrelated = workspace.resolve("native-biome-project-approval.json")
        val fake = """{"approved":true,"publicKey":"self-selected"}"""
        Files.writeString(unrelated, fake)
        val route = MigrationRoutes.planner.plan(PlatformCoordinate.parse("forge@1.18.2"),
            PlatformCoordinate.parse("forge@1.19.2"))
        assertFailsWith<IllegalArgumentException> { MigrationEngine.context(route) }
        val context = MigrationEngine.context(route, allowExperimental = true)
        val opts = PipelineOptions(offline = true, resolveDeps = false)
        val preview = MigrationEngine.run(workspace, context, opts, dryRun = true)
        assertEquals(1, preview.totalChanges)
        assertEquals(original, Files.readString(metadata))
        assertEquals(fake, Files.readString(unrelated))
        assertEquals(1, MigrationEngine.run(workspace, context, opts).totalChanges)
        assertEquals(original.replace("format\":8", "format\":9"), Files.readString(metadata))
        assertEquals(fake, Files.readString(unrelated))
    }

    @Test
    fun explicitNativeAcceptanceStillRequiresExperimentalRoutePermission() {
        val source = workspace.toRealPath().resolve("source.artifact")
        val target = workspace.toRealPath().resolve("target.artifact")
        val a = "initial source".encodeToByteArray()
        val b = "translated target".encodeToByteArray()
        Files.write(source, a)
        Files.write(target, b)
        val from = NativeBiomeProjectOptIn.Artifact(source, ProjectBiomeEvidence.sha(a))
        val to = NativeBiomeProjectOptIn.Artifact(target, ProjectBiomeEvidence.sha(b))
        val project = ProjectBiomeEvidence.ActiveProject("test.route", from.sha256(), to.sha256(),
            "1.18.2", "40.1.0", "1.19.2", "43.5.0")
        val owner = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().public.encoded
        val evidence = mapOf("example:sample" to ProjectBiomeEvidence.EvidenceRow("1".repeat(64), "2".repeat(64)))
        val request = NativeBiomeProjectOptIn(project, from, to, owner, ProjectBiomeEvidence.sha(owner),
            "3".repeat(64), "4".repeat(64), evidence)
        val route = MigrationRoutes.planner.plan(PlatformCoordinate.parse("forge@1.18.2"),
            PlatformCoordinate.parse("forge@1.19.2"))
        val context = MigrationEngine.context(route, allowExperimental = true)
        assertFailsWith<IllegalArgumentException> {
            MigrationEngine.prepareNativeBiomeProject(context.copy(allowExperimental = false), request)
        }
        // Mere preparation does not install an issuer or run Forge.
        assertEquals("example:sample",
            MigrationEngine.prepareNativeBiomeProject(context, request).takeOldWorkerOrder().orElseThrow()
                .selections().single().element())
    }
}

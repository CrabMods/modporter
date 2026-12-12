package com.modporter.cli

import com.github.ajalt.clikt.core.UsageError
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePacks
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class LegacyForgeRouteCompositionTest {
    @TempDir lateinit var work: Path

    private fun coordinate(version: String) = PlatformCoordinate("forge", version)

    @Test fun theSharedProfileRemainsThePreviousTargetAndTheNextSource() {
        val middle = coordinate("1.8.9")
        val profile = PlatformProfiles.get(middle)
        assertEquals("11.15.1.2318-1.8.9", profile.loaderVersion)
        assertEquals("2.14", profile.gradleVersion)
        val left = MigrationRoutes.planner.plan(coordinate("1.7.10"), middle)
        val right = MigrationRoutes.planner.plan(middle, coordinate("1.12.2"))
        val chain = MigrationRoutes.planner.plan(left.source, right.target)
        assertEquals(left.steps + right.steps, chain.steps)
        assertFailsWith<IllegalArgumentException> { MigrationEngine.context(chain, allowExperimental = true) }
        assertEquals(setOf("modporter.dimension-visits.v1", "modporter.world-content.v1"),
            right.steps.single().requiredWorldGates.toSet())
        val first = RulePacks.descriptor(left.steps.single().rulePacks.single())
        val second = RulePacks.descriptor(right.steps.single().rulePacks.single())
        assertTrue(first.requiresSdkPair && first.previewOnProjectCopy)
        assertFalse(second.requiresSdkPair)
        assertNull(SdkPair.resolve(null, MigrationEngine.context(right, allowExperimental = true)))
    }

    @Test fun commandsRejectTheWrongSdkRoleBeforeAllocatingOutput() {
        val src = Files.createDirectory(work.resolve("source"))
        val out = work.resolve("out")
        val lock = Files.writeString(work.resolve("not-read"), "invalid")
        for (port in listOf(true, false)) {
            fun rejected(from: String, to: String, extra: List<String>, reason: String) {
                val args = listOf("--src", src.toString(), "--from", "forge@$from", "--to", "forge@$to",
                    "--experimental") + extra
                val failure = assertFailsWith<UsageError> {
                    if (port) PortCommand().parse(args + listOf("--out", out.toString(), "--offline"))
                    else AnalyzeCommand().parse(args)
                }
                assertTrue(reason in failure.message.orEmpty(), failure.toString())
                assertFalse(Files.exists(out))
            }
            rejected("1.8.9", "1.12.2", listOf("--sdk-lock", lock.toString()), "does not consume --sdk-lock")
            rejected("1.7.10", "1.8.9", emptyList(), "requires --sdk-lock")
            rejected("1.7.10", "1.8.9", listOf("--route-rule-inputs", lock.toString()), "is not supported by route")
        }
    }

    @Test fun explicitlySelectedLoaderModuleStillKeepsItsBuildRootAndSibling() {
        val root = Files.createDirectory(work.resolve("project"))
        val leaf = root.resolve("loader")
        val file = leaf.resolve("src/main/java/sample/Marker.java")
        Files.createDirectories(file.parent)
        Files.writeString(root.resolve("settings.gradle"), "include 'loader', 'shared'\n")
        Files.writeString(leaf.resolve("build.gradle"), "apply plugin: 'net.minecraftforge.gradle.forge'\n")
        val sibling = Files.createDirectory(root.resolve("shared")).resolve("keep.txt")
        Files.writeString(sibling, "untouched")
        val body = "package sample; class Marker {}"
        Files.writeString(file, body)
        val request = resolveMigrationRequest(leaf, "forge@1.8.9", "forge@1.12.2", null, true)
        assertEquals(root, request.sourceRoot)
        val out = work.resolve("ported")
        val args = listOf("--src", leaf.toString(), "--out", out.toString(), "--experimental",
            "--from", "forge@1.8.9", "--to", "forge@1.12.2", "--offline", "--no-resolve-deps")
        PortCommand().parse(args + "--dry-run")
        assertFalse(Files.exists(out))
        PortCommand().parse(args)
        assertEquals("untouched", Files.readString(out.resolve(root.relativize(sibling))))
        assertEquals(body, Files.readString(out.resolve(root.relativize(file))))
        assertEquals(body, Files.readString(file))
        assertTrue(Files.exists(out.resolve("settings.gradle")))
    }
}

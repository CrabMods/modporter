package com.modporter.core.transforms.structural

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LegacyLootingArtifactInputsTest {
    @TempDir
    lateinit var temporary: Path

    @Test
    fun `sealed source and target inventories resolve exact production input roles`() {
        val fixture = fixture()

        val inputs = LegacyLootingArtifactInputs.resolve(
            fixture.ownerProject,
            fixture.inventory,
            fixture.profile
        )

        assertEquals(fixture.leafProject, inputs.project)
        assertEquals(fixture.sourceNamed.file, inputs.legacyPlatformJar)
        assertEquals(fixture.targetMerged.file, inputs.targetPlatformJar)
        assertEquals(fixture.targetSources.file, inputs.targetSourcesJar)
        assertEquals(fixture.mixinExtras.file, inputs.mixinExtrasJar)
    }

    @Test
    fun `source platform identity cannot substitute a different Forge patch line`() {
        val fixture = fixture()
        val wrongSource = LegacyMigrationArtifactInventory.Source(
            fixture.inventory.source.platformIdentity.copy(
                loaderVersion = "47.4.10",
                resolvedLoaderCoordinate = "net.minecraftforge:forge:1.20.1-47.4.10"
            ),
            fixture.inventory.source.platformArtifacts,
            fixture.inventory.source.closureArtifacts,
            fixture.inventory.source.classRuntimeFeature,
            fixture.inventory.source.compileClasspathConfiguration
        )
        val inventory = LegacyMigrationArtifactPair(
            fixture.ownerProject,
            fixture.leafProject,
            fixture.sealedRunRoot,
            wrongSource,
            fixture.inventory.target
        )

        val failure = assertFailsWith<IllegalArgumentException> {
            LegacyLootingArtifactInputs.resolve(
                fixture.ownerProject,
                inventory,
                fixture.profile
            )
        }

        assertTrue(failure.message.orEmpty().contains("Forge 1.20.1-47.1.33"))
    }

    @Test
    fun `MixinExtras must be the exact target graph module`() {
        val fixture = fixture()
        val wrongMixin = artifact(
            "io.github.llamalad7:mixinextras-neoforge:0.5.2",
            LegacyMigrationArtifactInventory.ComponentKind.MODULE,
            "mixinextras-neoforge-0.5.2.jar",
            setOf("compileClasspath"),
            'x',
            fixture.sealedRunRoot
        )
        val wrongTarget = LegacyMigrationArtifactInventory.Target(
            fixture.inventory.target.platformIdentity,
            fixture.inventory.target.platformArtifacts,
            fixture.inventory.target.closureArtifacts
                .filterNot { it == fixture.mixinExtras } + wrongMixin
        )
        val inventory = LegacyMigrationArtifactPair(
            fixture.ownerProject,
            fixture.leafProject,
            fixture.sealedRunRoot,
            fixture.inventory.source,
            wrongTarget
        )

        val failure = assertFailsWith<IllegalArgumentException> {
            LegacyLootingArtifactInputs.resolve(
                fixture.ownerProject,
                inventory,
                fixture.profile
            )
        }

        assertTrue(failure.message.orEmpty().contains("unexpected coordinate"))
    }

    @Test
    fun `artifact handoff serves both aliases until explicit owner release`() {
        val fixture = fixture()

        LegacyMigrationArtifactInventoryHandoff.publish(fixture.inventory)

        assertSame(
            fixture.inventory,
            LegacyMigrationArtifactInventoryHandoff.require(fixture.ownerProject)
        )
        assertSame(
            fixture.inventory,
            LegacyMigrationArtifactInventoryHandoff.require(fixture.leafProject)
        )
        assertTrue(LegacyMigrationArtifactInventoryHandoff.release(fixture.ownerProject))
        assertFailsWith<IllegalStateException> {
            LegacyMigrationArtifactInventoryHandoff.require(fixture.ownerProject)
        }
        assertFailsWith<IllegalStateException> {
            LegacyMigrationArtifactInventoryHandoff.require(fixture.leafProject)
        }
    }

    @Test
    fun `verified publish replaces the prior run for the same owner`() {
        val first = fixture()
        LegacyMigrationArtifactInventoryHandoff.publish(first.inventory)

        val second = fixture("replacement")
        LegacyMigrationArtifactInventoryHandoff.publish(second.inventory)

        assertSame(
            second.inventory,
            LegacyMigrationArtifactInventoryHandoff.require(second.ownerProject)
        )
        assertSame(
            second.inventory,
            LegacyMigrationArtifactInventoryHandoff.require(second.leafProject)
        )
        assertFailsWith<IllegalStateException> {
            LegacyMigrationArtifactInventoryHandoff.require(first.leafProject)
        }
        assertTrue(LegacyMigrationArtifactInventoryHandoff.release(second.ownerProject))
    }

    @Test
    fun `resolver rejects projects outside the exact owner and leaf aliases`() {
        val fixture = fixture()
        val unrelated = temporary.resolve("unrelated").createDirectories()

        val failure = assertFailsWith<IllegalArgumentException> {
            LegacyLootingArtifactInputs.resolve(
                unrelated,
                fixture.inventory,
                fixture.profile
            )
        }

        assertTrue(failure.message.orEmpty().contains("different project"))
    }

    @Test
    fun `production resolver fails when no sealed inventory was published`() {
        val project = temporary.resolve("missing-inventory").createDirectories()

        val failure = assertFailsWith<IllegalStateException> {
            LegacyLootingArtifactInputs.resolve(project)
        }

        assertTrue(failure.message.orEmpty().contains("No sealed legacy migration"))
    }

    @Test
    fun `resolver rehashes artifact records after the inventory was sealed`() {
        val fixture = fixture()
        fixture.sourceNamed.file.writeBytes("changed-after-seal".toByteArray())

        val failure = assertFailsWith<IllegalArgumentException> {
            LegacyLootingArtifactInputs.resolve(
                fixture.ownerProject,
                fixture.inventory,
                fixture.profile
            )
        }

        assertTrue(failure.message.orEmpty().contains("changed after sealing"))
    }

    @Test
    fun `conflicting MixinExtras versions make the target graph ambiguous`() {
        val fixture = fixture()
        val conflictingMixin = artifact(
            "io.github.llamalad7:mixinextras-neoforge:0.5.2",
            LegacyMigrationArtifactInventory.ComponentKind.MODULE,
            "mixinextras-neoforge-0.5.2.jar",
            setOf("compileClasspath"),
            'x',
            fixture.sealedRunRoot
        )
        val inventory = LegacyMigrationArtifactPair(
            fixture.ownerProject,
            fixture.leafProject,
            fixture.sealedRunRoot,
            fixture.inventory.source,
            LegacyMigrationArtifactInventory.Target(
                fixture.inventory.target.platformIdentity,
                fixture.inventory.target.platformArtifacts,
                fixture.inventory.target.closureArtifacts + conflictingMixin
            )
        )

        val failure = assertFailsWith<IllegalArgumentException> {
            LegacyLootingArtifactInputs.resolve(
                fixture.ownerProject,
                inventory,
                fixture.profile
            )
        }

        assertTrue(failure.message.orEmpty().contains("unambiguous"))
    }

    @Test
    fun `production profile binds actual Create source and target artifacts`() {
        val profile =
            LegacyLootingArtifactProfile.CREATE_FORGE_47_1_33_TO_NEOFORGE_21_1_230

        assertEquals("47.1.33", profile.sourceIdentity.loaderVersion)
        assertEquals(
            "a1270c7d64018ba097add19d5dcee698abf8eb9971c8d5f91c7f1732e1e84ff3",
            profile.sourceNamedSha256
        )
        assertEquals("21.1.230", profile.targetIdentity.loaderVersion)
        assertEquals(
            "da2570515920276bb884d59868915e924bc80523e8771e145a11b12db41d5b2b",
            profile.targetNamedSha256
        )
        assertEquals(
            "830d5991464c1c43d6960c2aaae6b2e3e61f83021aa192ae3783d47317d806f4",
            profile.targetSourcesSha256
        )
        assertEquals(
            "9822e773bd9f42d36ed53ea3d67486207291747a7bfacc29beeb92040721bc9b",
            profile.mixinExtrasSha256
        )
    }

    @Test
    fun `reviewed target tuples admit exact variants and reject mixed or unknown hashes`() {
        val original =
            LegacyLootingArtifactProfile.CREATE_FORGE_47_1_33_TO_NEOFORGE_21_1_230
        val dependencyPrepass =
            LegacyLootingArtifactProfile
                .CREATE_FORGE_47_1_33_TO_NEOFORGE_21_1_230_DEPENDENCY_PREPASS

        assertSame(
            original,
            LegacyLootingArtifactProfile.requireReviewedTargetTuple(
                original.targetNamedSha256,
                original.targetMergedSha256,
                original.targetSourcesSha256
            )
        )
        assertSame(
            dependencyPrepass,
            LegacyLootingArtifactProfile.requireReviewedTargetTuple(
                dependencyPrepass.targetNamedSha256,
                dependencyPrepass.targetMergedSha256,
                dependencyPrepass.targetSourcesSha256
            )
        )
        assertSame(
            dependencyPrepass,
            LegacyLootingArtifactProfile.requireReviewedTargetAuxiliaryTuple(
                dependencyPrepass.targetMergedSha256,
                dependencyPrepass.targetSourcesSha256
            )
        )

        val mixed = assertFailsWith<IllegalArgumentException> {
            LegacyLootingArtifactProfile.requireReviewedTargetTuple(
                dependencyPrepass.targetNamedSha256,
                original.targetMergedSha256,
                dependencyPrepass.targetSourcesSha256
            )
        }
        assertTrue(mixed.message.orEmpty().contains("exactly one reviewed tuple"))

        val mixedAuxiliary = assertFailsWith<IllegalArgumentException> {
            LegacyLootingArtifactProfile.requireReviewedTargetAuxiliaryTuple(
                original.targetMergedSha256,
                dependencyPrepass.targetSourcesSha256
            )
        }
        assertTrue(mixedAuxiliary.message.orEmpty().contains("exactly one reviewed tuple"))

        val unknown = assertFailsWith<IllegalArgumentException> {
            LegacyLootingArtifactProfile.requireReviewedTargetTuple(
                "f".repeat(64),
                dependencyPrepass.targetMergedSha256,
                dependencyPrepass.targetSourcesSha256
            )
        }
        assertTrue(unknown.message.orEmpty().contains("exactly one reviewed tuple"))
    }

    @Test
    fun `timestamp-shifted platform archives resolve when entry-tree digests match and reject extra entries`() {
        val ownerProject = temporary.resolve("shifted-project").createDirectories()
        val leafProject = ownerProject.resolve("modules/app").createDirectories()
        val sealedRunRoot = temporary.resolve("shifted-sealed").createDirectories()
        val sourceIdentity = LegacyMigrationArtifactInventory.PlatformIdentity(
            "legacy-forge",
            "1.20.1",
            "47.1.33",
            "net.minecraftforge:forge:1.20.1-47.1.33"
        )
        val targetIdentity = LegacyMigrationArtifactInventory.PlatformIdentity(
            "neoforge",
            "1.21.1",
            "21.1.230",
            "net.neoforged:neoforge:21.1.230"
        )
        val mixinExtras = artifact(
            "io.github.llamalad7:mixinextras-neoforge:0.5.3",
            LegacyMigrationArtifactInventory.ComponentKind.MODULE,
            "mixinextras-neoforge-0.5.3.jar",
            setOf("compileClasspath"),
            'g',
            sealedRunRoot
        )
        val entriesByRole = mapOf(
            "sourceNamed" to mapOf("net/minecraftforge/Forge.class" to "forge-named".toByteArray()),
            "sourceMerged" to mapOf("net/minecraftforge/Forge.java" to "forge-merged".toByteArray()),
            "sourceSources" to mapOf("net/minecraftforge/Forge.java" to "forge-sources".toByteArray()),
            "targetNamed" to mapOf("net/neoforged/NeoForge.class" to "neoforge-named".toByteArray()),
            "targetMerged" to mapOf("net/neoforged/NeoForge.java" to "neoforge-merged".toByteArray()),
            "targetSources" to mapOf("net/neoforged/NeoForge.java" to "neoforge-sources".toByteArray())
        )
        val baseline = entriesByRole.mapValues { (role, entries) ->
            jarArtifact(
                component = "platform:$role",
                kind = if (role.endsWith("Named")) {
                    LegacyMigrationArtifactInventory.ComponentKind.GENERATED_PLATFORM
                } else {
                    LegacyMigrationArtifactInventory.ComponentKind.PLATFORM_AUXILIARY
                },
                displayName = "$role.jar",
                configurations = setOf("compileClasspath", "runtimeClasspath"),
                entries = entries,
                entryTime = 0L,
                sealedRunRoot = sealedRunRoot,
                suffix = "base-$role"
            )
        }
        val shiftedTime = 1_796_617_600_000L
        val shifted = entriesByRole.mapValues { (role, entries) ->
            jarArtifact(
                component = "platform:$role",
                kind = if (role.endsWith("Named")) {
                    LegacyMigrationArtifactInventory.ComponentKind.GENERATED_PLATFORM
                } else {
                    LegacyMigrationArtifactInventory.ComponentKind.PLATFORM_AUXILIARY
                },
                displayName = "$role.jar",
                configurations = setOf("compileClasspath", "runtimeClasspath"),
                entries = entries,
                entryTime = shiftedTime,
                sealedRunRoot = sealedRunRoot,
                suffix = "shifted-$role"
            )
        }
        assertNotEquals(
            baseline.getValue("sourceNamed").sha256,
            shifted.getValue("sourceNamed").sha256
        )
        assertNotEquals(
            baseline.getValue("targetMerged").sha256,
            shifted.getValue("targetMerged").sha256
        )

        val profile = LegacyLootingArtifactProfile(
            sourceIdentity = sourceIdentity,
            targetIdentity = targetIdentity,
            sourceNamedDisplayName = "sourceNamed.jar",
            sourceNamedSha256 = baseline.getValue("sourceNamed").sha256,
            sourceMergedDisplayName = "sourceMerged.jar",
            sourceMergedSha256 = baseline.getValue("sourceMerged").sha256,
            sourceSourcesDisplayName = "sourceSources.jar",
            sourceSourcesSha256 = baseline.getValue("sourceSources").sha256,
            targetNamedDisplayName = "targetNamed.jar",
            targetNamedSha256 = baseline.getValue("targetNamed").sha256,
            targetMergedDisplayName = "targetMerged.jar",
            targetMergedSha256 = baseline.getValue("targetMerged").sha256,
            targetSourcesDisplayName = "targetSources.jar",
            targetSourcesSha256 = baseline.getValue("targetSources").sha256,
            mixinExtrasComponent = mixinExtras.component,
            mixinExtrasSha256 = mixinExtras.sha256,
            sourceNamedEntryTreeSha256 =
                JarEntryTreeDigest.sha256(baseline.getValue("sourceNamed").file),
            sourceMergedEntryTreeSha256 =
                JarEntryTreeDigest.sha256(baseline.getValue("sourceMerged").file),
            sourceSourcesEntryTreeSha256 =
                JarEntryTreeDigest.sha256(baseline.getValue("sourceSources").file),
            targetNamedEntryTreeSha256 =
                JarEntryTreeDigest.sha256(baseline.getValue("targetNamed").file),
            targetMergedEntryTreeSha256 =
                JarEntryTreeDigest.sha256(baseline.getValue("targetMerged").file),
            targetSourcesEntryTreeSha256 =
                JarEntryTreeDigest.sha256(baseline.getValue("targetSources").file)
        )
        val shiftedInventory = LegacyMigrationArtifactPair(
            ownerProject = ownerProject,
            leafProject = leafProject,
            sealedRunRoot = sealedRunRoot,
            source = LegacyMigrationArtifactInventory.Source(
                sourceIdentity,
                LegacyMigrationArtifactInventory.PlatformArtifacts(
                    shifted.getValue("sourceNamed"),
                    shifted.getValue("sourceMerged"),
                    shifted.getValue("sourceSources")
                ),
                listOf(shifted.getValue("sourceNamed")),
                classRuntimeFeature = 17,
                compileClasspathConfiguration = ":|compileClasspath"
            ),
            target = LegacyMigrationArtifactInventory.Target(
                targetIdentity,
                LegacyMigrationArtifactInventory.PlatformArtifacts(
                    shifted.getValue("targetNamed"),
                    shifted.getValue("targetMerged"),
                    shifted.getValue("targetSources")
                ),
                listOf(shifted.getValue("targetNamed"), mixinExtras)
            )
        )

        val resolved = LegacyLootingArtifactInputs.resolve(
            ownerProject,
            shiftedInventory,
            profile
        )
        assertEquals(shifted.getValue("sourceNamed").file, resolved.legacyPlatformJar)
        assertEquals(shifted.getValue("targetMerged").file, resolved.targetPlatformJar)
        assertEquals(shifted.getValue("targetSources").file, resolved.targetSourcesJar)

        val tamperedMerged = jarArtifact(
            component = "platform:targetMerged",
            kind = LegacyMigrationArtifactInventory.ComponentKind.PLATFORM_AUXILIARY,
            displayName = "targetMerged.jar",
            configurations = setOf("compileClasspath", "runtimeClasspath"),
            entries = entriesByRole.getValue("targetMerged") +
                ("META-INF/tampered.txt" to "extra".toByteArray()),
            entryTime = shiftedTime,
            sealedRunRoot = sealedRunRoot,
            suffix = "tampered-targetMerged"
        )
        val tamperedInventory = LegacyMigrationArtifactPair(
            ownerProject = ownerProject,
            leafProject = leafProject,
            sealedRunRoot = sealedRunRoot,
            source = shiftedInventory.source,
            target = LegacyMigrationArtifactInventory.Target(
                targetIdentity,
                LegacyMigrationArtifactInventory.PlatformArtifacts(
                    shifted.getValue("targetNamed"),
                    tamperedMerged,
                    shifted.getValue("targetSources")
                ),
                listOf(shifted.getValue("targetNamed"), mixinExtras)
            )
        )
        assertFailsWith<IllegalArgumentException> {
            LegacyLootingArtifactInputs.resolve(ownerProject, tamperedInventory, profile)
        }
        assertFailsWith<IllegalArgumentException> {
            LegacyLootingArtifactProfile.requireReviewedTargetAuxiliaryTuple(
                tamperedMerged.file,
                tamperedMerged.sha256,
                shifted.getValue("targetSources").file,
                shifted.getValue("targetSources").sha256
            )
        }
    }

    private fun fixture(runName: String = "initial"): Fixture {
        val ownerProject = temporary.resolve("project").createDirectories()
        val leafProject = ownerProject.resolve("modules/$runName").createDirectories()
        val sealedRunRoot = temporary.resolve("sealed-run-$runName").createDirectories()
        val sourceIdentity = LegacyMigrationArtifactInventory.PlatformIdentity(
            "legacy-forge",
            "1.20.1",
            "47.1.33",
            "net.minecraftforge:forge:1.20.1-47.1.33"
        )
        val targetIdentity = LegacyMigrationArtifactInventory.PlatformIdentity(
            "neoforge",
            "1.21.1",
            "21.1.230",
            "net.neoforged:neoforge:21.1.230"
        )
        val sourceNamed = artifact(
            "generated-platform:source:named",
            LegacyMigrationArtifactInventory.ComponentKind.GENERATED_PLATFORM,
            "source-named.jar",
            setOf("compileClasspath", "runtimeClasspath"),
            'a',
            sealedRunRoot
        )
        val sourceMerged = artifact(
            "generated-platform:source:merged",
            LegacyMigrationArtifactInventory.ComponentKind.PLATFORM_AUXILIARY,
            "source-merged.jar",
            emptySet(),
            'b',
            sealedRunRoot
        )
        val sourceSources = artifact(
            "generated-platform:source:sources",
            LegacyMigrationArtifactInventory.ComponentKind.PLATFORM_AUXILIARY,
            "source-sources.jar",
            emptySet(),
            'c',
            sealedRunRoot
        )
        val targetNamed = artifact(
            "generated-platform:target:named",
            LegacyMigrationArtifactInventory.ComponentKind.GENERATED_PLATFORM,
            "target-named.jar",
            setOf("compileClasspath", "runtimeClasspath"),
            'd',
            sealedRunRoot
        )
        val targetMerged = artifact(
            "generated-platform:target:merged",
            LegacyMigrationArtifactInventory.ComponentKind.PLATFORM_AUXILIARY,
            "target-merged.jar",
            emptySet(),
            'e',
            sealedRunRoot
        )
        val targetSources = artifact(
            "generated-platform:target:sources",
            LegacyMigrationArtifactInventory.ComponentKind.PLATFORM_AUXILIARY,
            "target-sources.jar",
            emptySet(),
            'f',
            sealedRunRoot
        )
        val mixinExtras = artifact(
            "io.github.llamalad7:mixinextras-neoforge:0.5.3",
            LegacyMigrationArtifactInventory.ComponentKind.MODULE,
            "mixinextras-neoforge-0.5.3.jar",
            setOf("compileClasspath"),
            'g',
            sealedRunRoot
        )
        val profile = LegacyLootingArtifactProfile(
            sourceIdentity = sourceIdentity,
            targetIdentity = targetIdentity,
            sourceNamedDisplayName = sourceNamed.displayName,
            sourceNamedSha256 = sourceNamed.sha256,
            sourceMergedDisplayName = sourceMerged.displayName,
            sourceMergedSha256 = sourceMerged.sha256,
            sourceSourcesDisplayName = sourceSources.displayName,
            sourceSourcesSha256 = sourceSources.sha256,
            targetNamedDisplayName = targetNamed.displayName,
            targetNamedSha256 = targetNamed.sha256,
            targetMergedDisplayName = targetMerged.displayName,
            targetMergedSha256 = targetMerged.sha256,
            targetSourcesDisplayName = targetSources.displayName,
            targetSourcesSha256 = targetSources.sha256,
            mixinExtrasComponent = mixinExtras.component,
            mixinExtrasSha256 = mixinExtras.sha256
        )
        val inventory = LegacyMigrationArtifactPair(
            ownerProject,
            leafProject,
            sealedRunRoot,
            source = LegacyMigrationArtifactInventory.Source(
                sourceIdentity,
                LegacyMigrationArtifactInventory.PlatformArtifacts(
                    sourceNamed,
                    sourceMerged,
                    sourceSources
                ),
                listOf(sourceNamed),
                classRuntimeFeature = 17,
                compileClasspathConfiguration = ":|compileClasspath"
            ),
            target = LegacyMigrationArtifactInventory.Target(
                targetIdentity,
                LegacyMigrationArtifactInventory.PlatformArtifacts(
                    targetNamed,
                    targetMerged,
                    targetSources
                ),
                listOf(targetNamed, mixinExtras)
            )
        )
        return Fixture(
            ownerProject,
            leafProject,
            sealedRunRoot,
            profile,
            inventory,
            sourceNamed,
            targetMerged,
            targetSources,
            mixinExtras
        )
    }

    private fun jarArtifact(
        component: String,
        kind: LegacyMigrationArtifactInventory.ComponentKind,
        displayName: String,
        configurations: Set<String>,
        entries: Map<String, ByteArray>,
        entryTime: Long,
        sealedRunRoot: Path,
        suffix: String
    ): LegacyMigrationArtifactInventory.Artifact {
        val file = sealedRunRoot.resolve("artifacts/$suffix-$displayName")
        file.parent.createDirectories()
        JarOutputStream(Files.newOutputStream(file)).use { output ->
            entries.toSortedMap().forEach { (name, bytes) ->
                val entry = JarEntry(name)
                entry.time = entryTime
                output.putNextEntry(entry)
                output.write(bytes)
                output.closeEntry()
            }
        }
        return LegacyMigrationArtifactInventory.Artifact(
            component,
            kind,
            displayName,
            configurations,
            file,
            sha256(file),
            resolutionConfigurations = configurations.map {
                if ('|' in it) it else ":|$it"
            }.toSet(),
            configurationOrder = configurations.map {
                (if ('|' in it) it else ":|$it") to 0
            }.toMap()
        )
    }

    private fun artifact(
        component: String,
        kind: LegacyMigrationArtifactInventory.ComponentKind,
        displayName: String,
        configurations: Set<String>,
        seed: Char,
        sealedRunRoot: Path
    ): LegacyMigrationArtifactInventory.Artifact {
        val file = sealedRunRoot.resolve("artifacts/$seed-$displayName")
        file.parent.createDirectories()
        file.writeBytes(seed.toString().repeat(32).toByteArray())
        return LegacyMigrationArtifactInventory.Artifact(
            component,
            kind,
            displayName,
            configurations,
            file,
            sha256(file),
            resolutionConfigurations = configurations.map {
                if ('|' in it) it else ":|$it"
            }.toSet(),
            configurationOrder = configurations.map {
                (if ('|' in it) it else ":|$it") to 0
            }.toMap()
        )
    }

    private data class Fixture(
        val ownerProject: Path,
        val leafProject: Path,
        val sealedRunRoot: Path,
        val profile: LegacyLootingArtifactProfile,
        val inventory: LegacyMigrationArtifactPair,
        val sourceNamed: LegacyMigrationArtifactInventory.Artifact,
        val targetMerged: LegacyMigrationArtifactInventory.Artifact,
        val targetSources: LegacyMigrationArtifactInventory.Artifact,
        val mixinExtras: LegacyMigrationArtifactInventory.Artifact
    )

    private fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(path.toFile().readBytes())
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

package com.modporter.rules.forge189to1122

import com.modporter.dependencies.PinnedPortCandidate
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import java.nio.file.Files
import java.util.Properties
import java.util.jar.JarFile

/** A caller-supplied dependency pin with genuine native per-artifact attestations. */
internal object Forge189LegacyRuntimePin {
    const val module = "com.modporter:forge1122-legacy-runtime"
    const val coordinate = "$module:1.0.0"
    const val rangedCoordinate = "$module:1.1.0"
    const val abi = "forge1122-legacy-world-difficulty/1"
    const val rangedAbi = "forge1122-legacy-ranged-task/1"
    private const val rangedTraceSha256 = "ccdaecc7d72ee3b8e5518e8c8b3f0d18ef0e637138544bbf13a24c581098256b"
    private const val pkg = "com/modporter/runtime/forge1122/legacy/"
    private val receipts = listOf("nativeCompatibleDualLoad", "nativeRequiredVersionRejection",
        "nativeWrongCapabilityRejection", "nativeReobfHelperInvocation")
    private val classes = listOf("LegacyRuntimeAbi", "LegacyRuntimeMod", "LegacyWorldDifficulty")

    data class Profile(val version: String, val ranged: Boolean) {
        val artifactName: String get() = "forge1122-legacy-runtime-$version.jar"
    }
    val difficultyOnly = Profile("1.0.0", false)
    val difficultyAndRanged = Profile("1.1.0", true)

    fun profileFor(gav: String): Profile? = when (gav) {
        coordinate -> difficultyOnly
        rangedCoordinate -> difficultyAndRanged
        else -> null
    }

    fun resolve(catalog: PortCandidateCatalog, target: PlatformCoordinate): PinnedPortCandidate? {
        val pin = catalog.find(module, target) ?: return null
        val profile = profileFor(pin.entry.coordinate)
        require(target.toString() == "forge@1.12.2" && profile != null) {
            "Incompatible Forge legacy runtime coordinate: ${pin.entry.coordinate}"
        }
        require(pin.entry.packagePrefixes == listOf(pkg.replace('/', '.'))) {
            "Forge legacy runtime pin has ambiguous source package ownership"
        }
        JarFile(pin.artifact.toFile()).use { jar ->
            val expectedClasses = if (profile.ranged)
                classes + listOf("ai/LegacyRangedAttackMob", "ai/LegacyRangedAttackGoal") else classes
            require(jar.manifest?.mainAttributes?.getValue("Maven-Artifact") == pin.entry.coordinate &&
                expectedClasses.all { jar.getJarEntry(pkg + it + ".class") != null }) {
                "Forge legacy runtime pin lacks canonical manifest or reobfuscated runtime closure"
            }
        }
        val p = Properties()
        Files.newInputStream(pin.receipt).use(p::load)
        require(p.getProperty("runtimeAbi") == abi &&
            p.getProperty("runtimeSha256").equals(pin.entry.sha256, ignoreCase = true) &&
            receipts.all { p.getProperty(it)?.matches(Regex("[a-f0-9]{64}")) == true }) {
            "Forge legacy runtime validation does not attest this artifact and the exact required native gates"
        }
        if (profile.ranged) {
            require(p.getProperty("rangedAbi") == rangedAbi &&
                p.getProperty("rangedTraceSha256") == rangedTraceSha256 &&
                p.getProperty("nativeMixedVersionRejection")?.matches(Regex("[a-f0-9]{64}")) == true &&
                p.getProperty("nativeRangedTaskInvocation")?.matches(Regex("[a-f0-9]{64}")) == true) {
                "Forge 1.12.2 runtime 1.1.0 shared artifact receipt lacks the verified ranged behavior and exact version conflict gates"
            }
        }
        return pin
    }
}

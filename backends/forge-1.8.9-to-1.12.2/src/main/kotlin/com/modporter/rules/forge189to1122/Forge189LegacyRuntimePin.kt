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
    const val abi = "forge1122-legacy-world-difficulty/1"
    private const val pkg = "com/modporter/runtime/forge1122/legacy/"
    private val receipts = listOf("nativeCompatibleDualLoad", "nativeRequiredVersionRejection",
        "nativeWrongCapabilityRejection", "nativeReobfHelperInvocation")
    private val classes = listOf("LegacyRuntimeAbi", "LegacyRuntimeMod", "LegacyWorldDifficulty")

    fun resolve(catalog: PortCandidateCatalog, target: PlatformCoordinate): PinnedPortCandidate? {
        val pin = catalog.find(module, target) ?: return null
        require(target.toString() == "forge@1.12.2" && pin.entry.coordinate == coordinate) {
            "Incompatible Forge legacy runtime coordinate: ${pin.entry.coordinate}"
        }
        require(pin.entry.packagePrefixes == listOf(pkg.replace('/', '.'))) {
            "Forge legacy runtime pin has ambiguous source package ownership"
        }
        JarFile(pin.artifact.toFile()).use { jar ->
            require(jar.manifest?.mainAttributes?.getValue("Maven-Artifact") == coordinate &&
                classes.all { jar.getJarEntry(pkg + it + ".class") != null }) {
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
        return pin
    }
}

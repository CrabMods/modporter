package com.modporter.rules.forge189to1122

import com.modporter.dependencies.PinnedPortCandidate
import com.modporter.rules.forge189to1122.ForgeTypedLegacyNbtRuntime.Capability
import com.modporter.rules.forge189to1122.ForgeTypedLegacyNbtRuntime.Edit
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.jar.JarFile

/** One typed transaction per exact native slot ABI. The original 2.0 event-only selection stays frozen. */
internal object ForgeNativeEventSlots {
    const val profile = "forge1122-typed-shared-native-event-slots-v2"
    const val version = "2.0.0"
    const val coordinate = "com.modporter:forge1122-legacy-runtime:$version"
    const val token = "forge1122-native-event-slots/2"
    const val prefix = "com.modporter.runtime.forge1122.legacy.nativeevents."
    const val runtime = prefix + "NativeEventSlots"
    const val clientSdk = "af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
    const val binary = "70e5bdd355b0d7cd036ccdc6aa5fab8ad8d998d99c45a40ac81ab7cdd9e5e42b"
    const val revision = "2701cc6c752763589803ed382a11baab6680c259"
    const val receipt = "b90648c674de8195c9eec94e2b86f0699aa384ac3ee54df937fe2deb7847ea4e"
    const val stackProfile = "forge1122-typed-shared-native-event-stack-slots-v21"
    const val stackVersion = "2.1.0"
    const val stackCoordinate = "com.modporter:forge1122-legacy-runtime:$stackVersion"
    const val stackToken = "forge1122-native-stack-item-tag-comparison/2"
    const val stackRuntime = prefix + "LegacyStackItemTagComparison"
    const val stackBinary = "674d4e17dc3a54e730352a139b0dfced45c124a1d8a613ffab78ae142785a669"
    const val stackRevision = "3379030a7f3f903b411ec70dcc70671ab7a01ce7"
    const val stackReceipt = "2aada677390f59cac824f250af764339807fa49e1ee44a34797aa22650c5a3bf"
    private const val previous = "com.modporter.runtime.forge1122.legacy."
    private val planner = ForgeTypedRegistryFieldPlanner(
        TypedRegistryFieldSchema(ForgeTypedLegacyHurtRuntime.stock, "native event slots", emptyList()))

    private val roles get() = listOf(Capability.HURT, Capability.WORLD_EVENT, Capability.ENTITY_EVENT,
        Capability.PLAYER_EVENT, Capability.PLAYER_CLONE, Capability.LIVING_ATTACK, Capability.LIVING_DROPS)
    private fun owner(c: Capability) = prefix + c.namespace.removePrefix(previous)
    fun role(name: String?, capability: Capability): Capability? =
        if (capability == Capability.NATIVE_EVENT_STACK && name == stackRuntime) capability
        else roles.singleOrNull { owner(it) == name }

    private data class Release(val artifact: String, val digest: String, val source: String, val proof: String,
                               val attribute: String, val additional: List<String>)
    private val events = Release(coordinate, binary, revision, receipt, "modporter_events_at.cfg", emptyList())
    private val combined = Release(stackCoordinate, stackBinary, stackRevision, stackReceipt,
        "modporter_slots_at.cfg", listOf(stackRuntime))

    private val decoration = Release(ForgeTypedDecorationSlots.coordinate,
        "8620902fd55277cdfe1500788ab7a63b71a512904c1b272f4021c93dec03ce97",
        "e5aa0013adb56a77275b14f3c5745feb1c54f8e1",
        "0ed4ac9ce7b28d86353ee2c2683cece2b270c54a4493f6af3d6f80e9afec9abf",
        "modporter_slots_at.cfg", listOf(stackRuntime, ForgeTypedDecorationSlots.helper))

    private val count = Release(ForgeTypedStackCountPass.coordinate,
        "faaf4c0e2cb6778c0fac828f992bd276dc1f1af9a71ff1fc4894c56ae347f58e",
        "51b5da05f1d961f4df539842174b72acb43fadc1",
        "1a510e100a93fa538848cc2dd573d49b75f4556cb8ed104ecc5c1845a3927917",
        "modporter_slots_at.cfg", listOf(stackRuntime, ForgeTypedDecorationSlots.helper, ForgeTypedStackCountPass.helper))

    fun verifyCount(pin: PinnedPortCandidate) = verifyRelease(pin, count)

    fun verifyDecoration(pin: PinnedPortCandidate) = verifyRelease(pin, decoration)

    fun verify(pin: PinnedPortCandidate, capability: Capability) {
        val release = when (capability) {
            Capability.NATIVE_EVENTS -> events
            Capability.NATIVE_EVENT_STACK -> combined
            else -> error("Not a native slot capability")
        }
        verifyRelease(pin, release)
    }

    private fun verifyRelease(pin: PinnedPortCandidate, release: Release) {
        val entry = pin.entry
        require(entry.sourceModule == Forge189LegacyRuntimePin.module && entry.coordinate == release.artifact &&
            entry.targetPlatform == "forge@1.12.2" && entry.packagePrefixes == listOf(prefix) &&
            entry.sha256 == release.digest && entry.validationReceiptSha256 == release.proof &&
            entry.sourceRevision == release.source && entry.upstreamUrl == "https://github.com/CrabMods/modporter" &&
            entry.license == "Apache-2.0" && entry.producer == "ModPorter") {
            "Expected the exact audited native slot catalog and receipt for ${release.artifact}"
        }
        for (file in listOf(pin.artifact, pin.receipt)) {
            require(file.isAbsolute && file == file.toRealPath() && Files.isRegularFile(file, NOFOLLOW_LINKS)) {
                "Native event evidence must use canonical physical files"
            }
        }
        // Both digests are fixed above, not selected by the input catalog. Each release
        // binds its native observations and missing-access controls separately.
        pin.verify()
        JarFile(pin.artifact.toFile(), false).use { jar ->
            val attributes = jar.manifest.mainAttributes
            require(attributes.getValue("FMLAT") == release.attribute &&
                attributes.getValue("Maven-Artifact") == release.artifact) { "Missing native slot runtime metadata" }
            val classes = roles.map(::owner) + runtime + (prefix + "LegacyRuntimeMod") + release.additional
            val expected = classes.map { it.replace('.', '/') + ".class" } +
                listOf("META-INF/MANIFEST.MF", "META-INF/${release.attribute}")
            val entries = jar.entries().asSequence().map { it.name }.toList()
            require(entries.sorted() == expected.sorted()) { "Unexpected native event runtime contents" }
        }
    }

    fun plan(sources: Map<Path,String>, path: Path, pin: PinnedPortCandidate,
             capability: Capability): ForgeTypedLegacyNbtRuntime.Planned {
        verify(pin, capability)
        val inputs = ForgeTypedLegacyNbtRuntime.Inputs(path.toAbsolutePath().normalize(), capability)
        inputs.verify()
        val edits = planner.analyze(sources, listOf(inputs.old), "old") { graph ->
            graph.associate { scope ->
                val text = sources.getValue(scope.file)
                val pkg = scope.unit.packageName?.toString().orEmpty()
                require(pkg != "com.modporter" && !pkg.startsWith("com.modporter.") &&
                    "com.modporter.runtime" !in text && "modporter_legacy_runtime_1122" !in text) {
                    "Existing runtime references or ownership in event-slot input"
                }
                // In a combined request, use exactly one classifier for the inherited player slot.
                // The clone-specific classifier selects only Clone.original.
                val eventEdits = buildList {
                    addAll(ForgeTypedLegacyHurtRuntime.inspect(scope, text))
                    addAll(ForgeTypedLegacyWorldEventRuntime.inspect(scope, text))
                    addAll(ForgeTypedLegacyEntityEventRuntime.inspect(scope, text))
                    addAll(ForgeTypedLegacyPlayerEventRuntime.inspect(scope, text))
                    addAll(ForgeTypedLegacyPlayerCloneRuntime.inspect(scope, text, profile, includePlayer = false))
                    addAll(ForgeTypedLegacyLivingAttackRuntime.inspect(scope, text, profile))
                    addAll(ForgeTypedLegacyLivingDropsRuntime.inspect(scope, text))
                }.map { edit ->
                    val code = edit.change.after
                    val replacement = if (edit.counts) {
                        require(roles.any { code.startsWith(it.namespace + ".") }) { "Unknown event slot operation" }
                        // Change the helper owner only. Never replace text inside a receiver or a nested RHS.
                        prefix + code.removePrefix(previous)
                    } else {
                        require(code == ")" && edit.change.before.isEmpty()) { "Unrecognized hurt-assignment suffix" }
                        code
                    }
                    edit.copy(change = edit.change.copy(after = replacement, ruleId = capability.selector))
                }
                val stackEdits = if (capability == Capability.NATIVE_EVENT_STACK)
                    ForgeTypedLegacyStackItemTagRuntime.inspect(scope, text, capability)
                else emptyList()
                val selected = (eventEdits + stackEdits).sortedBy(Edit::offset)
                require(selected.zipWithNext().none { (a,b) -> a.offset + a.change.before.length > b.offset }) {
                    "Overlapping native slot source rewrites"
                }
                scope.file to selected
            }
        }.filterValues { it.isNotEmpty() }
        return ForgeTypedLegacyNbtRuntime.Planned(edits, inputs, pin, capability)
    }
}

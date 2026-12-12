package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.OutcomeGatePass
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile

/**
 * Opt-in source rebuild for a Java-only set of value objects, not a replacement
 * SDK. Both stock sides must independently resolve every allowed slot and ID
 * operation. A full Forge project, arbitrary caller or binary client is not in
 * this contract. Do not relax any of the existing named or fixed-mask profiles.
 */
internal class Forge1165SlotRecordsPass(
    private val marker: Path,
    private val writer: Forge1165NamespaceWriteback = Forge1165NamespaceWriteback(),
    private val configIndex: Boolean = false,
    private val loadout: Boolean = false,
    private val playerModel: Boolean = false,
    private val providerView: Boolean = false,
    private val equippedState: Boolean = false,
    private val packaged: Boolean = false,
    private val breakSpeed: Boolean = false,
    private val soundRegistry: Boolean = false,
    private val waterAttachment: Boolean = false,
    private val registeredBlocks: Boolean = false,
    private val armorMaterials: Boolean = false,
    private val energyCells: Boolean = false,
    private val stackInventory: Boolean = false,
    private val configuredFeatures: Boolean = false,
    private val biomeFeatures: Boolean = false,
) : OutcomeGatePass {
    init {
        require((!loadout || configIndex) && (!playerModel || loadout) && (!providerView || playerModel) &&
            (!equippedState || providerView) && (!packaged || equippedState) && (!breakSpeed || packaged) &&
            (!soundRegistry || !configIndex) && (!waterAttachment || !configIndex && !soundRegistry) &&
            (!registeredBlocks || waterAttachment) &&
            (!biomeFeatures || configuredFeatures) &&
            (!configuredFeatures || !stackInventory && !energyCells && !armorMaterials && !configIndex &&
                !waterAttachment && !soundRegistry) &&
            (!stackInventory || !energyCells && !armorMaterials && !configIndex && !waterAttachment && !soundRegistry) &&
            (!energyCells || !armorMaterials && !configIndex && !waterAttachment && !soundRegistry) &&
            (!armorMaterials || !configIndex && !waterAttachment && !soundRegistry))
    }
    private val selectedProfile = when {
        biomeFeatures -> Forge1165BiomeFeatures.profile
        configuredFeatures -> Forge1165ConfiguredFeatures.profile
        stackInventory -> Forge1165EnergyCells.inventoryProfile
        energyCells -> Forge1165EnergyCells.profile
        armorMaterials -> Forge1165ArmorMaterials.profile
        registeredBlocks -> Forge1165MineableBlocks.profile
        waterAttachment -> Forge1165WaterAttachment.profile
        soundRegistry -> Forge1165DeferredSound.profile
        breakSpeed -> Forge1165BreakSpeed.profile
        packaged -> Forge1165StatePackage.profile
        equippedState -> Forge1165EquippedState.profile
        providerView -> Forge1165CapabilityViews.profile
        playerModel -> Forge1165PlayerStateBindings.profile
        loadout -> Forge1165ConfigSlotLoadout.profile
        configIndex -> Forge1165ConfigSlotIndex.profile
        else -> profile
    }
    override val name = if (biomeFeatures) "Forge native biome feature bindings"
        else if (configuredFeatures) "Forge native feature configuration and placement"
        else if (stackInventory) "Forge native stack inventories and lazy provider"
        else if (energyCells) "Forge native energy cells and lazy provider"
        else if (armorMaterials) "Forge native configured armor materials"
        else if (registeredBlocks) "Forge native mixed block registrations and mining tools"
        else if (waterAttachment) "Forge native waterlogged attachments"
        else if (soundRegistry) "Forge native deferred sound events"
        else if (breakSpeed) "Forge equipment and block speed subscriber"
        else if (packaged) "Forge bound equipment state and JavaFML resources"
        else if (equippedState) "Forge native equipped state"
        else if (providerView) "Forge native capability views"
        else if (playerModel) "Forge native player state contracts"
        else if (loadout) "Forge native slot configuration equipment"
        else if (configIndex) "Forge native slot configuration index" else "Forge native slot configuration records"
    override val order = 99
    override val migratesBuildRoot = true
    override val registeredRuleIds = if (packaged) setOf(selectedProfile, Forge1165ConfigPackage.rule)
        else setOf(selectedProfile)
    private data class Proof(
        val root: Path,
        val resources: Forge1165ConfigPackage?,
        val mining: Forge1165MineableBlocks?,
        val before: Map<Path, String>,
        val after: Map<Path, String>,
        val verify: (Set<Path>, Boolean) -> Unit,
    )
    private var current: Proof? = null

    /** Only a complete two-sided binding may exclude unrelated named passes. */
    fun route(minecraft: List<Pass>, resources: Pass, noOtherSdk: Boolean): List<Pass> {
        val inventory = object : ProjectScopedPass {
            override val name = if (biomeFeatures) "Bound biome callbacks and feature registries"
                else if (configuredFeatures) "Bound feature, block and live configuration graph"
                else if (stackInventory) "Bound stack inventory, provider key and registration phase"
                else if (energyCells) "Bound energy contract, storage and registration phase"
                else if (armorMaterials) "Bound armor, configuration and physical sides"
                else if (registeredBlocks) "Bound registration, attachment and mining-tool inventory"
                else if (waterAttachment) "Bound attachment and liquid inventory"
                else if (soundRegistry) "Bound deferred sound registrar inventory"
                else if (packaged) "Bound JavaFML and equipment state inventory"
                else if (equippedState) "Native equipped state inventory"
                else if (providerView) "Native capability view inventory"
                else if (playerModel) "Native player contract inventory"
                else if (loadout) "Native configuration equipment inventory"
                else if (configIndex) "Native configuration index inventory" else "Stock slot record owner inventory"
            override val order = 0
            override val migratesBuildRoot = true
            override fun analyze(projectDir: Path) = inventory(projectDir)
            override fun apply(projectDir: Path) = inventory(projectDir)
            private fun inventory(project: Path): PassResult {
                current = null
                return try {
                    require(noOtherSdk) { "Do not mix an independent named producer with the stock record proof" }
                    current = prepare(project)
                    PassResult(name, emptyList(), notes = listOf(ReportNote("Owner inventory",
                        if (biomeFeatures) "Bound biome additions, block and feature registrations and the tool tag. Verify setup timing, terrain and external packs separately."
                        else if (configuredFeatures) "Bound deferred feature suppliers; verify block registration, placement callers and terrain separately."
                        else if (stackInventory) "Complete stack handler, key provider and generic view. Rebuild all consumers separately."
                        else if (energyCells) "Complete cell, API, key provider and generic view; stock cell optional. Rebuild all consumers separately."
                        else if (armorMaterials) "Three complete source units: armor contract, stock configuration and catalog. Rebuild all outside callers."
                        else if (registeredBlocks) "Two-class registration scope plus one tool tag. Verify all callers, loot and external packs separately."
                        else if (waterAttachment) "Only a complete attachment class. Rebuild registry owners and every external caller."
                        else if (soundRegistry) "Bound sound registration methods only; callers, assets and playback are external."
                        else if (packaged) "One checked JavaFML owner, configuration, index reload, state graph and translations."
                        else if (equippedState) "Stock equipped level, original guarded integer reads and virtual methods; no attachment or persistence changes."
                        else if (providerView) "Direct identity lookup keeps lazy aliasing; no attachment, registration or serialization changes."
                        else if (playerModel) "Typed payload contracts only; rebuild all callers. No capability registration or serialization translation."
                        else if (loadout) "Closed stock inventory reads retain hand order and numeric overloads; rebuild all callers."
                        else if (configIndex) "Stock list declarations, first-valid indexes and native getters are closed; rebuild all consumers."
                        else "Only stock equipment slots and resource IDs are reachable; rebuild all source consumers.")))
                } catch (e: Exception) {
                    PassResult(name, emptyList(), errors = listOf(e.message ?: "Unbound slot record source"))
                }
            }
            override fun finishProject(projectDir: Path) { current = null }
        }
        val gated = minecraft.map { pass ->
            object : Pass by pass {
                private fun excluded(dir: Path) = current?.root == dir.toAbsolutePath().normalize()
                override fun isApplicable(projectDir: Path) =
                    !excluded(projectDir) && pass.isApplicable(projectDir)
                override fun isApplicable(projectDir: Path, context: MigrationContext) =
                    !excluded(projectDir) && pass.isApplicable(projectDir, context)
            }
        }
        // A late resource cannot be committed independently during a Java proof.
        val guard = object : Pass by resources {
            override fun apply(projectDir: Path) = analyze(projectDir)
            override fun analyze(projectDir: Path): PassResult {
                val preview = resources.analyze(projectDir)
                if (packaged && preview == current?.resources?.preview(resources.name))
                    return preview.copy(changes = emptyList())
                return if (!packaged && preview.changes.isEmpty()) preview else PassResult(name, emptyList(),
                    errors = listOf("Unexpected resource edit during slot record publication"))
            }
        }
        return listOf(inventory, guard) + gated + this
    }

    override fun analyze(projectDir: Path) = run(projectDir, false, emptyList(), false)
    override fun apply(projectDir: Path) = if (packaged) {
        PassResult(name, emptyList(), errors = listOf("The state package needs the joint route outcome"))
    } else run(projectDir, true, emptyList(), false)
    override fun analyze(projectDir: Path, precedingResults: List<PassResult>) =
        run(projectDir, false, precedingResults, true)
    override fun apply(projectDir: Path, precedingResults: List<PassResult>) =
        run(projectDir, true, precedingResults, true)

    private fun run(root: Path, write: Boolean, prior: List<PassResult>, routed: Boolean): PassResult {
        if (prior.any { it.errorCount != 0 || it.skipped.isNotEmpty() || it.changes.isNotEmpty() }) {
            return PassResult(name, emptyList(), notes = listOf(ReportNote("Slot records",
                "Earlier obligations preclude a closed source rebuild.")))
        }
        return try {
            val proof = if (routed) requireNotNull(current) else prepare(root)
            require(proof.root == root.toAbsolutePath().normalize())
            proof.verify(emptySet(), false)
            val edits = proof.before.mapNotNull { (file, original) ->
                val emitted = proof.after.getValue(file)
                if (emitted == original) null else Forge1165NamespaceWriteback.Plan(file, original, emitted)
            }
            val execution = RuleExecution()
            val language = proof.resources?.preview(name)?.changes?.singleOrNull()
            fun id(path: Path) = if (path == language?.file) Forge1165ConfigPackage.rule else selectedProfile
            val selected = edits.associate {
                it.path to execution.match(id(it.path), it.path, if (language != null && it.path == language.file) language.line else 1)
            }
            val tag = proof.mining?.takeIf { it.fresh }
            val match = tag?.let { execution.match(selectedProfile, it.path, 1) }
            val result = when {
                !write -> Forge1165NamespaceWriteback.Outcome(selected.keys + setOfNotNull(tag?.path), emptyList())
                tag != null && biomeFeatures -> {
                    val expected = proof.before.filter { (path, value) -> proof.after.getValue(path) != value }.keys
                    tag.publishBound(writer, edits, expected, proof.verify)
                }
                tag != null -> tag.publish(writer, edits, proof.verify)
                else -> writer.publishChecked(edits, proof.verify)
            }
            val changes = edits.filter { it.path in result.written }.map {
                selected.getValue(it.path).accept()
                if (language != null && it.path == language.file) language
                else Change(it.path, 1, if (biomeFeatures) "Bind current configured values to the same ordered biome additions"
                    else if (configuredFeatures) "Bind the feature context and keep the live draw and block protocols"
                    else if (stackInventory) "Keep lazy tag reloads, slot writeback and pre-registration key capture"
                    else if (energyCells) "Preserve energy tags, simulated transfers and pre-registration key capture"
                    else if (armorMaterials) "Keep live configuration reads, slot indices and a side-safe material name"
                    else if (registeredBlocks) "Preserve mixed block suppliers, keys and water behavior"
                    else if (waterAttachment) "Keep placement draws, water ticks and removal side effects"
                    else if (soundRegistry) "Preserve lazy sound registration, keys and mod-bus attachment"
                    else if (packaged) "Preserve the subscribed owner, native index refresh and typed state graph"
                    else if (playerModel) "Preserve direct player payloads, integer state transitions and optional equipment consumers"
                    else if (loadout) "Preserve ordered equipment reads, lookup contracts and Java 8 slot records"
                    else if (configIndex) "Preserve configuration declarations, first-valid registry lookups and Java 8 slot records"
                    else "Preserve the slot sequence, resource identifier and Java 8 decimal language",
                    it.before, it.after, Confidence.HIGH, selectedProfile)
            }
            val reported = if (tag != null && tag.path in result.written) {
                requireNotNull(match).accept()
                changes + Change(tag.path, 1, "Keep pickaxe mining without requiring a stone tier",
                    "", tag.text, Confidence.HIGH, selectedProfile)
            } else changes
            execution.recordIn(PassResult(name, reported, errors = result.errors))
        } catch (e: Exception) {
            PassResult(name, emptyList(), errors = listOf(e.message ?: "Slot record preimage changed"))
        }
    }

    private fun sources(root: Path, owned: Set<Path>, packageData: Forge1165ConfigPackage?): Map<Path, String> {
        val java = root.resolve("src/main/java")
        val result = sortedMapOf<Path, String>()
        var bytes = 0L
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (dir.parent == root && dir.fileName.toString() in setOf(".git", ".gradle", "build", "out"))
                    return FileVisitResult.SKIP_SUBTREE
                return FileVisitResult.CONTINUE
            }
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (file in owned || packageData != null && (file == packageData.pack || file in packageData.evidence))
                    return FileVisitResult.CONTINUE
                require(attrs.isRegularFile && !attrs.isSymbolicLink && file.toRealPath() == file)
                if ((registeredBlocks || biomeFeatures) && file == Forge1165MineableBlocks.target(root)) return FileVisitResult.CONTINUE
                val name = file.fileName.toString()
                if (file.parent == root && name in setOf("LICENSE", "LICENSE.md", "README.md", ".gitignore"))
                    return FileVisitResult.CONTINUE
                require(file.startsWith(java) && name.endsWith(".java") && name != "module-info.java") {
                    "Slot records require an isolated source cohort with no unbound producers or resources"
                }
                bytes += attrs.size()
                require(result.size < 128 && bytes <= 1_048_576)
                result[file] = Forge1165TranslatableConstructorPass.readNativeInput(file, 131_072)
                return FileVisitResult.CONTINUE
            }
        })
        require(result.isNotEmpty())
        return result
    }

    private fun prepare(project: Path): Proof {
        val root = project.toAbsolutePath().normalize()
        require(root.toRealPath() == root)
        fun descriptor() = Forge1165TranslatableConstructorPass.readNativeInput(marker, 16_384)
        val original = descriptor()
        val lines = original.removeSuffix("\n").split('\n')
        val envelope = when {
            packaged || soundRegistry || waterAttachment || armorMaterials || energyCells || stackInventory || configuredFeatures -> Forge1165ConfigSlotIndex.archives + Forge1165PlayerStateBindings.archiveSuffix +
                Forge1165StatePackage.jars
            playerModel -> Forge1165ConfigSlotIndex.archives + Forge1165PlayerStateBindings.archiveSuffix
            configIndex -> Forge1165ConfigSlotIndex.archives
            else -> archives
        }
        val extra = if (soundRegistry || registeredBlocks || armorMaterials || energyCells || stackInventory || configuredFeatures) 5 else if (breakSpeed) 4 else 1
        require(lines.size == envelope.size + extra && lines.first() == selectedProfile) {
            "Expected a complete, profile-specific set of compiler inputs"
        }
        val paths = lines.drop(1).take(envelope.size).map { Path.of(it) }
        // Compiler-only class of the original owner supplying the annotation constant.
        // Keep it off both SDK class paths; expose only this one class on legacy.
        val producer = if (breakSpeed || soundRegistry || registeredBlocks || armorMaterials || energyCells || stackInventory || configuredFeatures)
            Forge1165AnnotationOwner.read(root, lines.drop(1 + envelope.size).take(3)) else null
        val registryId = if (soundRegistry || registeredBlocks || armorMaterials || energyCells || stackInventory || configuredFeatures) lines.last().also {
            require(Regex("[a-z][a-z0-9_]{1,63}").matches(it)) { "Expected the registering mod ID" }
        } else null
        fun verifyInputs() {
            require(descriptor() == original) { "Slot record evidence changed" }
            producer?.verify()
            paths.zip(envelope).forEach { (p, allowed) -> pin(p, allowed) }
        }
        verifyInputs()
        val java = root.resolve("src/main/java")
        val packageData = if (packaged) Forge1165ConfigPackage.read(root) else null
        val input = sources(root, emptySet(), packageData)
        val tools = if (registeredBlocks || biomeFeatures) mutableSetOf<String>() else null
        val output = if (configIndex || soundRegistry || waterAttachment || armorMaterials || energyCells || stackInventory || configuredFeatures) Forge1165ConfigSlotIndex.plan(
            java, input, paths, loadout, playerModel, providerView, equippedState, packageData, marker, producer, registryId, waterAttachment, tools, armorMaterials, energyCells, stackInventory, configuredFeatures, biomeFeatures
        )
        else {
            fun bind(values: Map<Path, String>, index: Int) =
                Forge1165SlotRecordsBindings.bind(java, values, listOf(paths[index], paths.last()), index != 3)
            val source = bind(input, 0)
            val output = if (source != null) {
                require(source == bind(input, 1)) { "Inconsistent native side bindings" }
                source.output
            } else input
            val target = requireNotNull(bind(output, 3))
            require(target.output == output && (source == null || target.roles == source.roles)) {
                "Source/target slot record contracts differ"
            }
            output
        }
        val resource = packageData?.preview(name)?.changes?.singleOrNull()
        val before = if (resource == null) input else input + (resource.file to resource.before)
        val after = if (resource == null) output else output + (resource.file to resource.after)
        val mining = tools?.let { Forge1165MineableBlocks(root, it, input != output) }
        val proof = Proof(root, packageData, mining, before, after) { staging, installed ->
            packageData?.verify(installed)
            verifyInputs()
            require(root.toRealPath() == root && sources(root, staging, packageData) == (if (installed) output else input)) {
                "Slot record ownership or source bytes changed"
            }
            mining?.verify()
        }
        proof.verify(emptySet(), false)
        return proof
    }

    companion object {
        const val profile = "forge-native-java-stock-slot-records-v1"

        // Whole immutable projections, not caller-selected hashes. Source userdev
        // adds compareNamespaced but does not replace a role admitted here.
        private val archives = listOf(
            setOf("b4905b126c0ed1ef97b2f1f92ed48af00c2c157b5c740f4531b617d4d558ce48"),
            setOf("a886f3e7f1403de0d017109188430e70400d03a32e8256c6ffc80945de05f4d5"),
            setOf("c799d94f703ca7a0e74eaed8a771e48a1b5d9776a4ccd6301dba6f3ba732a50b",
                "7fdf58513f2cff7a5c3007e0dd0ee36fb4dc40a0c68c18f86d9799b0ea382c1f"),
            setOf("eb9a1d21baa1c1e97813be474d66f27e1da908c177e8aeb831290a357fe35bba"),
            setOf("766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7"),
        )
        private fun pin(file: Path, accepted: Set<String>) {
            require(file.isAbsolute && file.toRealPath() == file && Files.isRegularFile(file, NOFOLLOW_LINKS))
            val hash = MessageDigest.getInstance("SHA-256")
            val size = Files.size(file)
            require(size in 1..45_000_000L)
            Files.newInputStream(file, READ, NOFOLLOW_LINKS).use { stream ->
                val block = ByteArray(65_536)
                var total = 0L
                while (true) {
                    val n = stream.read(block)
                    if (n < 0) break
                    total += n
                    require(total <= size)
                    hash.update(block, 0, n)
                }
                require(total == size)
            }
            require(HexFormat.of().formatHex(hash.digest()) in accepted) { "Unexpected slot record producer" }
            JarFile(file.toFile(), false).use {
                val attrs = it.manifest?.mainAttributes
                require(attrs?.getValue("Class-Path") == null && attrs?.getValue("Multi-Release") == null)
            }
        }
    }
}

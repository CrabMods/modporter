package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.dependencies.PinnedPortCandidate
import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.io.IOException
import java.nio.file.attribute.PosixFileAttributeView
import java.util.jar.JarFile
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind
import javax.lang.model.type.DeclaredType
import javax.lang.model.util.Elements
import javax.tools.*

/** Closed primitive stock methods, verified independently of unresolved target calls elsewhere. */
internal class ForgeTypedPartialMathCohortPass(private val profileFile: Path, private val slots: Boolean = false, private val worlds: Boolean = false, private val buttons: Boolean = false, private val experience: Boolean = false, private val registry: Boolean = false, private val screenFont: Boolean = false, private val armorIndex: Boolean = false, private val eventPreview: Boolean = false,
    private val previewRuntime: PinnedPortCandidate? = null, stockBlocks: Boolean = false,
    coordinateCarrier: Boolean = false, private val doorReads: Boolean = false,
    private val biomeNames: Boolean = false, private val providerSlot: Boolean = false,
    private val decoration: PinnedPortCandidate? = null, private val blockRead: Boolean = false,
    private val blockKeys: Boolean = false, private val stateViews: Boolean = false,
    private val biomeMembership: Boolean = false, private val blockLabels: Boolean = false,
    private val freshBlocks: Boolean = false, private val directFactories: Boolean = false,
    private val clientOwner: Boolean = false) : Pass {
    init {
        require(!clientOwner || directFactories)
        require(!directFactories || freshBlocks && !blockLabels) { "Direct item construction is standalone only" }
        require(!freshBlocks || blockLabels && biomeMembership || !blockLabels && !biomeMembership &&
            !providerSlot && !biomeNames && !stateViews && !blockKeys && decoration == null && !eventPreview) {
            "Fresh registration requires the standalone or complete label gameplay profile"
        }
        require(!blockLabels || biomeMembership || !providerSlot && !biomeNames && !stateViews && !blockKeys &&
            decoration == null && !eventPreview) { "Block labels require the standalone or complete gameplay profile" }
        require(!providerSlot || biomeNames) { "Provider ABI requires the full inherited biome cohort" }
        require(!biomeMembership || blockKeys && !stateViews) { "Biome membership requires the gameplay key profile" }
        require(!stateViews || blockKeys) { "State data views require the complete key profile" }
        require(!blockKeys || blockRead) { "Block keys require the entire world read cohort" }
        require(!blockRead || decoration != null) { "World reads require the entire native decoration cohort" }
        require(decoration == null || providerSlot) { "Decoration slots require the inherited provider cohort" }
    }
    private val coordinateCarrier = coordinateCarrier || biomeNames
    private val expandedStock = stockBlocks || this.coordinateCarrier || doorReads
    override val order = Int.MIN_VALUE
    override val name = when {
        eventPreview -> "Forge v1.15 nonvirtual entity event source observation"
        clientOwner -> "Forge source item constructors with a pending client model key (scoped)"
        directFactories -> "Forge statically selected authored ItemBlock constructors (scoped)"
        freshBlocks -> "Forge statically bound fresh block registration (scoped)"
        blockLabels -> "Forge deferred Block labels at the client locale handoff (scoped)"
        biomeMembership -> "Forge lifecycle-bound biome membership and stock identity (scoped)"
        stateViews -> "Forge isolated block metadata records (data only)"
        blockKeys -> "Forge lifecycle block keys and inherited stock sites (scoped)"
        blockRead -> "Forge scoped virtual World reads and inherited stock sites (scoped)"
        decoration != null -> "Forge native decoration fields and inherited stock sites (scoped)"
        providerSlot -> "Forge original WorldProvider slot and inherited stock sites (scoped)"
        biomeNames -> "Forge lifecycle-bound stock biome name projectors (scoped)"
        doorReads -> "Forge descriptor-preserving stock door reads (scoped)"
        coordinateCarrier -> "Forge qualified integer coordinate carriers and verified stock fields (scoped)"
        expandedStock -> "Forge independently verified fields and expanded stock registry constants (scoped)"
        armorIndex -> "Forge independently verified fields and legacy armor index (scoped)"
        screenFont -> "Forge independently verified fields, registry, XP and screen font (scoped)"
        registry -> "Forge independently verified fields, stock registry constants and XP (scoped)"
        experience -> "Forge independently verified primitive fields and direct XP packet (scoped)"
        buttons -> "Forge pinned primitive math, slot, world and button coordinates (scoped)"
        worlds -> "Forge pinned primitive math, slot and world references (scoped)"
        slots -> "Forge pinned primitive math and slot coordinates (scoped)"
        else -> "Forge pinned primitive math cohort (scoped)"
    }
    private val selected = when { eventPreview -> eventPreviewProfile; clientOwner -> ForgeTypedClientModelBoundary.profile; directFactories -> ForgeTypedItemFactory.profile; freshBlocks -> if (biomeMembership) ForgeTypedBlockRegistration.gameplay else ForgeTypedBlockRegistration.profile; blockLabels -> if (biomeMembership) ForgeTypedBlockLabels.gameplay else ForgeTypedBlockLabels.profile; biomeMembership -> ForgeTypedBiomeMembership.profile; stateViews -> ForgeTypedStateViews.profile; blockKeys -> ForgeTypedBlockKeys.profile; blockRead -> ForgeTypedWorldRead.profile; decoration != null -> ForgeTypedDecorationSlots.profile; providerSlot -> ForgeTypedProviderSlot.profile; biomeNames -> ForgeTypedBiomeNames.profile; doorReads -> ForgeTypedDoorReads.profile; coordinateCarrier -> ForgeTypedCoordinateCarrier.profile; expandedStock -> stockBlocksProfile; armorIndex -> armorIndexProfile; screenFont -> screenFontProfile; registry -> registryProfile; experience -> experienceProfile; buttons -> buttonProfile; worlds -> worldProfile; slots -> slotProfile; else -> profile }
    // The double overload is admitted only with a primitive double expression. In particular,
    // a widening int used to select (D)I; the new overloaded floor would instead bind (F)I.
    private val methods = if (expandedStock) primitiveMethods + ("floor_double" to "floor") else primitiveMethods
    private val includesArmorIndex = armorIndex || expandedStock
    private val includesScreenFont = screenFont || includesArmorIndex
    private val includesRegistry = registry || includesScreenFont
    private val includesExperience = experience || includesRegistry
    private val includesButtons = buttons || includesExperience
    private val includesWorlds = worlds || includesButtons
    private val fieldGroups = (if (slots || includesWorlds) listOf(slotGroup) else emptyList()) +
        (if (includesWorlds) listOf(clientGroup,entityGroup) else emptyList()) +
        (if (includesButtons) listOf(buttonGroup) else emptyList()) +
        (if (includesRegistry) listOf(itemsGroup, if (expandedStock) expandedBlocksGroup else blocksGroup) else emptyList()) +
        (if (includesScreenFont) listOf(screenFontGroup) else emptyList())
    override val registeredRuleIds = setOf(selected)
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = if (eventPreview)
        PassResult(name, emptyList(), errors = listOf(
            "Entity event source observation is Analyze-only. No source, dependency or runtime is published."))
        else run(projectDir, true)

    private data class Range(val from: Int, val to: Int)
    private data class Edit(val at: Range, val after: String)
    private data class Use(val call: Range, val selector: Range, val method: String,
                           val arguments: List<TypeKind>, val line: Int, val receiver: String? = null, val operator: Int? = null)
    private data class UnitProof(val imports: List<Edit>, val uses: List<Use>,
                                 val deferred: List<ForgeTypedBlockRegistration.Open> = emptyList(),
                                 val nameOverrides: List<Int> = emptyList(), val registersItem: Boolean = false,
                                 val directFactory: Boolean = false,
                                 val pendingClients: List<ForgeTypedClientModelBoundary.Pending> = emptyList())
    private data class Graph(val proof: Map<Path, UnitProof>, val errors: List<Diagnostic<out JavaFileObject>>,
                             val coordinateEdges: List<String>, val authoredReads: List<String>,
                             val names: ForgeTypedBiomeNames.Proof?, val membership: ForgeTypedBiomeMembership.Proof?)
    private data class Inputs(val old: List<Path>, val target: List<Path>, val authored: Forge189AuthorDeclaration? = null,
                              val registryData: Forge189BlockRegistryInputs? = null,
                              val biomeData: Forge189BiomeRegistryInputs? = null)
    private class Held(val file: Path, val line: Int, message: String): IllegalArgumentException(message)

    private fun run(raw: Path, write: Boolean): PassResult {
        val decisions = RuleExecution()
        val changes = mutableListOf<Change>()
        val details = if (eventPreview)
            "Read-only exact old receiver/field attribution. Target compilation and runtime installation are unverified; no source, Gradle or launcher is changed."
            else "Exact selected stock sites only. Per-file atomic replacement, not a project transaction or target compile acceptance. Other rules and existing gates still run."
        val subject = when {
            eventPreview -> "Entity event observation"
            freshBlocks -> "Typed fresh Block registrations"
            blockLabels -> "Typed default legacy Block labels"
            biomeMembership -> "Typed pre-registered biome membership scope"
            stateViews -> "Isolated state data only; not for placement"
            blockKeys -> "Typed lifecycle block key scope"
            blockRead -> "Typed virtual world read scope"
            decoration != null -> "Typed decoration field scope"
            providerSlot -> "Typed WorldProvider virtual slot scope"
            biomeNames -> "Typed stock biome name scope"
            doorReads -> "Typed stock door scope"
            else -> "Primitive math scope"
        }
        val notes = mutableListOf(ReportNote(subject, details))
        fun result(errors: List<String> = emptyList()) = decisions.recordIn(
            PassResult(name, changes, errors = errors, notes = notes))
        return try {
            val root = raw.toAbsolutePath().normalize()
            val profilePath = profileFile.toAbsolutePath().normalize()
            require(!profilePath.startsWith(root)) { "Compiler profile must not be part of the mutable project" }
            val specification = Forge189SourcePreimage.capture(profilePath).text
            val inputs = verify(specification)
            if (freshBlocks) {
                require(!inputs.target.last().startsWith(root)) { "Registration module must be external" }
                notes += ReportNote("Fresh registration deployment",
                    "One exact 1.0.0 registration module on both 2859 sides. " +
                    (if (directFactories) "Only the verified direct source constructors, stock operations and null. "
                    else "Only direct stock constructors or null. ") +
                    "Require fresh, injective keys, the same active pre-init owner and compatible legacy read scopes. " +
                    "When registering items, all supplied blocks must inherit the original Block name getter. " +
                    "Check external classes and transformations separately: the 2859 statistics remap can read names again. " +
                    "This profile neither installs modules nor migrates assets, numeric ids or existing saves.")
            }
            if (blockLabels) {
                require(!inputs.target[inputs.target.lastIndex - (if (freshBlocks) 1 else 0)].startsWith(root)) { "Labels runtime must be outside the mutable tree" }
                notes += ReportNote("Legacy language deployment",
                    "Use one exact label module 1.0.0 on the compile classpath and as an early mod on both 2859 sides. " +
                    "Only direct Block defaults are admitted. They merge after resource loading on a verified client " +
                    "reload, never by immediate injection. This pass does not install the runtime or migrate pack contents.")
            }
            if (providerSlot) {
                require(inputs.target.takeLast(if (freshBlocks) 7 else if (blockLabels) 6 else if (stateViews || biomeMembership) 5 else if (blockKeys) 4 else if (blockRead) 3 else if (decoration == null) 1 else 2).none { it.startsWith(root) } &&
                    decoration?.receipt?.startsWith(root) != true) { "Runtime and receipt must be outside the mutable source tree" }
                if (stateViews) notes += ReportNote("Isolated data view: no native state transport",
                    "Use the exact 1.0.0 state view module with the other four dependencies in a standalone data loader. " +
                    "Exported IBlockState values belong to the 2318 data protocol. Do not pass them to native game, " +
                    "chunk, rendering, network or persistence calls. This profile cannot be used to install a game mod.")
                inputs.biomeData?.let { data ->
                    require(data.paths.none { it.startsWith(root) }) { "Biome observations must be outside the project" }
                    notes += ReportNote("Legacy biome dictionary deployment",
                        "Install the exact biome tags 1.0.0 JAR and use -Dmodporter.forge1122.biomeSnapshots for " +
                        "nonstock <sha256>.tsv files. Requires stable captured memberships at all reads, stock " +
                        "identities and no early query that triggers old registration. This is a closed source " +
                        "migration, not an externally linked ABI or verified installation. Phase pins: " + data.pins)
                }
                inputs.registryData?.let { data ->
                    require(data.paths.none { it.startsWith(root) }) { "Block captures must be external to the project" }
                    notes += ReportNote("Legacy block registry deployment",
                        "Add the exact block key 1.0.0 JAR to the compile classpath and install one copy on each " +
                        "Forge 2859 side. For nonstock tables deploy <sha256>.tsv via -Dmodporter.forge1122.blockSnapshots. " +
                        "Pre-init and later digests: " + data.pair + ". Requires stable observations at every read, " +
                        "including world changes. No installation or registry mutation is performed by this pass.")
                }
                if (blockRead) notes += ReportNote("World read deployment",
                    "Add the exact scoped world read 1.0.0 JAR to the compile classpath and install one early " +
                    "copy on each Forge 2859 side. Preserves the virtual read and 2318 base predicate on the " +
                    "same receiver and fresh position. Does not convert World subclasses, install or patch the game here.")
                if (decoration != null) notes += ReportNote("Decoration slot deployment",
                    "Compile with the exact shared native 2.2.0 catalog artifact and install it once as a standalone mod. " +
                    "The source pass does not install it. Event fields only; upstream TerrainGen origin changes are not migrated.")
                notes += ReportNote("Provider slot deployment", "Use the exact pinned provider-slot 1.0.0 JAR on the " +
                    "consumer compile classpath and install it once as a separate early mod in Forge 2859. " +
                    "No runtime copy, game patch or installation is performed by this source pass.")
            }
            if (inputs.authored != null) require(!Path.of(specification.lines()[13]).startsWith(root)) {
                "Author release must be outside the mutable project"
            }
            val first = inventory(root)
            val originals = first.first
            if (eventPreview) {
                if (originals.isEmpty()) return result()
                val artifact = previewRuntime
                if (artifact != null) {
                    require(artifact.entry.coordinate == eventRuntime &&
                        artifact.entry.sha256.equals(eventV115Digest, ignoreCase = true)) {
                        "Entity event observation only recognizes the exact immutable 1.15.0 runtime"
                    }
                    artifact.verify()
                    pin(artifact.artifact,eventV115Digest)
                    JarFile(artifact.artifact.toFile(),false).use { jar ->
                        val entry = requireNotNull(jar.getJarEntry(
                            ForgeTypedLegacyEntityEventRuntime.runtime.replace('.','/')+".class")) {
                            "Pinned runtime lacks the audited entity slots class"
                        }
                        val bytes = jar.getInputStream(entry).use { it.readNBytes(65537) }
                        require(bytes.size <= 65536 && ForgeObservedJavaInventory.sha256(bytes) == eventClassDigest) {
                            "Pinned runtime entity slots class digest mismatch"
                        }
                    }
                }
                val graph = scan(originals, inputs.old, true, authored = inputs.authored, registryData = inputs.registryData, biomeData = inputs.biomeData)
                require(graph.errors.isEmpty()) { "Old Forge compiler did not attribute the complete physical cohort (${graph.errors.size} errors)" }
                require(Forge189SourcePreimage.capture(profilePath).text == specification &&
                    inventory(root) == first) { "Entity event observation inputs changed" }
                verify(specification)
                artifact?.verify()
                val requiredAfter = "required-after:modporter_legacy_runtime_1122@[1.15.0]"
                val reason = if (artifact == null)
                    "Verified old native read; no exact $eventRuntime was supplied, and installation is unverified"
                else "Verified old native read; exact 1.15.0 artifact verified, but installation and target staged binding are unverified"
                graph.proof.forEach { (file, proof) ->
                    proof.uses.forEach { use -> decisions.match(selected,file,use.line).refuse("$reason; ${use.method}") }
                }
                notes += ReportNote("Runtime needed, no installation asserted",
                    "Requires exact $eventRuntime ($eventV115Digest), $requiredAfter and native preInit ABI ${ForgeTypedLegacyEntityEventRuntime.abi}. " +
                      if (artifact == null) "No authorized matching artifact supplied." else "The candidate bytes match but are not an installation receipt.")
                return result()
            }
            if (freshBlocks && originals.values.none { "registerBlock" in it }) return result()
            if (blockLabels && originals.values.none { "LanguageRegistry" in it }) return result()
            if (!freshBlocks && !blockLabels && decoration == null && (!providerSlot || originals.values.none { "getDimensionId" in it }) &&
                (!biomeNames || originals.values.none { "BiomeDictionary" in it }) &&
                (!coordinateCarrier || originals.values.none { "BlockPos" in it }) &&
                originals.values.none { oldOwner in it || includesExperience && xp.oldOwner.substringAfterLast('.') in it } &&
                (fieldGroups.isEmpty() || !hasFieldCue(originals.values)) &&
                (!includesArmorIndex || originals.values.none { "armorType" in it })) return result()
            require(originals.values.none { "\\u" in it }) { "Escaped Java is outside partial stock attribution" }
            val old = scan(originals, inputs.old, true, authored = inputs.authored, registryData = inputs.registryData, biomeData = inputs.biomeData)
            if (fieldGroups.isNotEmpty() && old.errors.isNotEmpty() && scan(originals, inputs.target, false, inspect = false, authored = inputs.authored, registryData = inputs.registryData, biomeData = inputs.biomeData).errors.isEmpty())
                return result() // Complete target-only attribution is an idempotent/no-write outcome, not a port claim.
            require(old.errors.isEmpty()) { "Old compiler rejected the complete physical Java input (${old.errors.size} errors)" }
            fun requireInheritedNames(graph: Graph) {
                if (!freshBlocks || graph.proof.values.none { it.registersItem }) return
                for ((file, proof) in graph.proof) proof.nameOverrides.firstOrNull()?.let { line ->
                    throw Held(file, line, "2859 statistics can call a virtual Block name getter again. " +
                        "Require the inherited stock getter throughout an item registration cohort.")
                }
            }
            requireInheritedNames(old)
            if (directFactories) require(old.proof.values.any { it.directFactory }) {
                "The direct-factory profile needs a verified source constructor."
            }
            if (freshBlocks) require(old.proof.values.any { proof ->
                proof.uses.any { it.method.startsWith(ForgeTypedBlockRegistration.prefix) }
            }) { "No verified statically selected block constructor" }
            if (blockLabels) require(old.proof.values.any { proof ->
                proof.uses.any { it.method.startsWith(ForgeTypedBlockLabels.prefix + "addName|") }
            }) { "No verified direct legacy default labels" }
            if (inputs.authored != null) require(old.proof.values.any { proof ->
                proof.uses.any { it.method.startsWith(ForgeTypedDoorReads.prefix) }
            }) { "Project declarations are only admitted for verified door reads" }
            val editsByFile = linkedMapOf<Path, List<Edit>>()
            val after = originals.toMutableMap()
            val expected = linkedMapOf<Path, List<Use>>()
            val chosen = old.proof.mapValues { it.value.uses }.toMutableMap()
            fun stage() {
                editsByFile.clear()
                expected.clear()
                after.putAll(originals)
                old.proof.forEach { (file, proof) ->
                    val uses = chosen.getValue(file)
                    if (uses.isEmpty()) return@forEach
                    val text = originals.getValue(file)
                    val prefix=if (includesArmorIndex) ForgeTypedArmorInventoryIndex.prefix(text,portableEnumOwner = true) else ""
                    val edits = (proof.imports + uses.map {
                        val replacement=if (it.method == armorRole)
                            prefix+text.substring(it.selector.from,it.selector.to)+")" else rename(it.method)
                        Edit(it.selector, replacement)
                    }).sortedBy { it.at.from }
                    require(edits.zipWithNext().none { (a,b) -> a.at.to > b.at.from }) { "Overlapping stock spans" }
                    fun moved(x:Int) = x + edits.filter { it.at.to <= x }.sumOf { it.after.length - it.at.to + it.at.from }
                    fun shifted(r:Range) = Range(moved(r.from), moved(r.to))
                    expected[file] = uses.map {
                        if (it.method == armorRole) {
                            val a=moved(it.selector.from)+prefix.length
                            val span=Range(a,a+it.selector.to-it.selector.from)
                            Use(Range(a-prefix.length,span.to+1),span,armorRole,it.arguments,it.line)
                        } else Use(shifted(it.call), shifted(it.selector), targetRole(it.method), it.arguments, it.line, it.receiver)
                    }
                    after[file] = StringBuilder(text).apply {
                        edits.asReversed().forEach { replace(it.at.from, it.at.to, it.after) }
                    }.toString()
                    editsByFile[file] = edits
                }
            }
            stage()
            if (editsByFile.isEmpty()) return result()
            val beforeTarget = scan(originals, inputs.target, false, inspect = false, authored = inputs.authored, registryData = inputs.registryData, biomeData = inputs.biomeData)
            var target = scan(after, inputs.target, false, expectedArmor=expected, authored = inputs.authored, registryData = inputs.registryData, biomeData = inputs.biomeData)
            if (freshBlocks) {
                requireInheritedNames(target)
                if (clientOwner) {
                    val clients = old.proof.values.flatMap { it.pendingClients }.distinct()
                    require(clients.isNotEmpty() && target.errors.size == clients.size * 2) {
                        "Require one unchanged pair of unresolved model diagnostics per constructor owner"
                    }
                    val projection = after.toMutableMap()
                    for (site in clients) {
                        val file = originals.keys.single { it.toUri() == site.uri }
                        require(after.getValue(file) == originals.getValue(file)) { "Client owner was edited" }
                        site.verify(beforeTarget.errors, target.errors)
                        projection[file] = site.projection(after.getValue(file))
                        notes += ReportNote("Unresolved client model key left unchanged",
                            file.fileName.toString() + ":" + site.line + " still needs a complete model-key domain. " +
                            "The target folds dynamic paths; an import rename is not behavioral proof. " +
                            "The full target still does not compile.")
                    }
                    // Diagnostic control only. Never write the unchecked model relocation.
                    require(scan(projection,inputs.target,false,inspect = false).errors.isEmpty()) {
                        "The client model diagnostic control did not fully attribute"
                    }
                }
                require(clientOwner || biomeMembership || target.errors.isEmpty()) {
                    "Standalone fresh registration requires complete target attribution"
                }
                for ((file, proof) in old.proof) {
                    val pending = target.proof.getValue(file).deferred
                    require(proof.deferred.size == pending.size) { "Changed number of unresolved Class wrappers" }
                    for ((before, afterSite) in proof.deferred.zip(pending)) {
                        val edits = editsByFile[file].orEmpty()
                        fun shifted(offset: Int) = offset + edits.filter { it.at.to <= offset }
                            .sumOf { it.after.length - it.at.to + it.at.from }
                        require(afterSite == before.copy(from = shifted(before.from), to = shifted(before.to))) {
                            "An open class-token wrapper was changed"
                        }
                        fun missing(graph: Graph, site: ForgeTypedBlockRegistration.Open) = graph.errors.count {
                            it.source?.toUri() == file.toUri() && it.code == "compiler.err.cant.resolve.location.args" &&
                                it.position in site.from.toLong() until site.to.toLong()
                        } == 1
                        require(missing(beforeTarget, before) && missing(target, afterSite)) {
                            "Open Class registration must retain its original missing-API diagnostic"
                        }
                        notes += ReportNote("Unresolved registration left unchanged",
                            file.fileName.toString() + ":" + before.line + " still requires a closed constructor domain. " +
                            "No class default was assumed. The full target still does not compile.")
                    }
                }
            }
            require(!blockLabels || biomeMembership || target.errors.isEmpty()) {
                "The standalone label profile requires complete target attribution"
            }
            require(!stateViews || target.errors.isEmpty()) { "Isolated metadata output must be fully attributed" }
            val heldReceivers = linkedMapOf<Path,List<Use>>()
            if (includesWorlds) {
                // An obsolete public producer can hide a target access error until its enclosing old
                // field name is tentatively resolved. This rejection applies to that field site only.
                expected.forEach { (file, rows) ->
                    val blocked = rows.zip(chosen.getValue(file)).mapNotNull { (site, original) ->
                        original.takeIf { ':' in site.method && target.errors.any { d ->
                            d.code == "compiler.err.report.access" && d.source?.toUri() == file.toUri() &&
                                d.position in site.call.from.toLong() until (site.selector.from - 1).toLong()
                        } }
                    }
                    if (blocked.isNotEmpty()) heldReceivers[file] = blocked
                }
                if (heldReceivers.isNotEmpty()) {
                    heldReceivers.forEach { (file, blocked) -> chosen[file] = chosen.getValue(file) - blocked.toSet() }
                    stage()
                    target = scan(after, inputs.target, false, expectedArmor=expected, authored = inputs.authored, registryData = inputs.registryData, biomeData = inputs.biomeData)
                }
            }
            require(!blockLabels || heldReceivers.isEmpty()) { "Block labels cannot be mixed with held receivers" }
            if (doorReads && chosen.values.any { sites -> sites.any { it.method.startsWith(ForgeTypedDoorReads.prefix) } }) {
                require(target.errors.isEmpty() && heldReceivers.isEmpty() && old.authoredReads == target.authoredReads) {
                    "Door staging requires full target attribution and unchanged companion reads"
                }
            }
            if (biomeNames) {
                val afterNames = requireNotNull(target.names)
                val beforeNames = requireNotNull(old.names)
                require(beforeNames.calls.map { it.signature } == afterNames.calls.map { it.signature } &&
                    beforeNames.edges == afterNames.edges && target.errors.none { d ->
                        afterNames.regions.any { region -> d.source?.toUri() == region.file.toUri() &&
                            d.position in region.from.toLong() until region.to.toLong() }
                    }) { "Staging changed a stock name overload, lifecycle path or consumer" }
            }
            if (biomeMembership) {
                val proof = requireNotNull(target.membership)
                require(requireNotNull(old.membership).edges == proof.edges && target.errors.none { d ->
                    proof.regions.any { region -> region.file.toUri() == d.source?.toUri() &&
                        d.position in region.from.toLong() until region.to.toLong() }
                }) { "Staging changed a biome declaration, value flow, overload or native membership operation" }
            }
            require(old.coordinateEdges == target.coordinateEdges) {
                "Staging changed an integer carrier call site or its consuming overload"
            }
            val allowedErrors = setOf("compiler.err.cant.resolve.location", "compiler.err.cant.resolve.location.args")
            fun key(d: Diagnostic<out JavaFileObject>) = d.source?.toUri() to d.code
            fun counts(errors: List<Diagnostic<out JavaFileObject>>) = errors.groupingBy(::key).eachCount()
            val beforeErrors = counts(beforeTarget.errors)
            val afterErrors = counts(target.errors)
            val ambiguousProjections = if (biomeNames) counts(beforeTarget.errors.filter { d ->
                d.code == "compiler.err.ref.ambiguous" && old.names?.calls.orEmpty().any { call ->
                    call.file.toUri() == d.source?.toUri() && d.position in call.from.toLong() until call.to.toLong()
                }
            }) else emptyMap()
            // Access errors can disappear only at the selected historical field selectors.
            val decorationDiagnostics = if (decoration != null) counts(beforeTarget.errors.filter { d ->
                d.code == "compiler.err.report.access" && chosen.any { (path, uses) ->
                    d.source?.toUri() == path.toUri() && uses.any {
                        it.method.startsWith(ForgeTypedDecorationSlots.prefix) &&
                            d.position in it.selector.from.toLong() until it.selector.to.toLong()
                    }
                }
            }) else emptyMap()
            val blockImportDiagnostics = if (blockKeys || blockLabels) counts(beforeTarget.errors.filter { d ->
                d.code == "compiler.err.cant.resolve" && chosen.any { (path, uses) ->
                    d.source?.toUri() == path.toUri() && uses.any {
                        (it.method == ForgeTypedBlockKeys.prefix + "import" ||
                            it.method == ForgeTypedBlockLabels.prefix + "import") &&
                            d.position in it.selector.from.toLong() until it.selector.to.toLong()
                    }
                }
            }) else emptyMap()
            val selectedFontDiagnostics = if (includesScreenFont) counts(beforeTarget.errors.filter { d ->
                d.code == "compiler.err.cant.resolve" && chosen.entries.any { (path, uses) ->
                    d.source?.toUri() == path.toUri() && uses.any {
                        it.method.startsWith("screenfont:") &&
                            d.position in (it.selector.from - 1).toLong() until it.selector.to.toLong()
                    }
                }
            }) else emptyMap()
            val armorDiagnostics = if (includesArmorIndex) counts(beforeTarget.errors.filter { d ->
                d.code == "compiler.err.operator.cant.be.applied.1" && chosen.entries.any { (path, uses) ->
                    d.source?.toUri() == path.toUri() && uses.any {
                        it.method==armorRole && it.operator?.toLong()==d.position
                    }
                }
            }) else emptyMap()
            require(afterErrors.all { (id,n) -> n <= (beforeErrors[id] ?: 0) } &&
                beforeErrors.all { (id,n) ->
                    val removed=n-(afterErrors[id]?:0)
                    if (biomeNames && id.second == "compiler.err.ref.ambiguous") removed == (ambiguousProjections[id] ?: 0)
                    else if (decoration != null && id.second == "compiler.err.report.access") removed == (decorationDiagnostics[id] ?: 0)
                    else removed==0 || id.second in allowedErrors || removed in 1..((selectedFontDiagnostics[id]?:0)+(armorDiagnostics[id]?:0)+(blockImportDiagnostics[id]?:0))
                }) {
                val changedDiagnostic = (beforeErrors.keys + afterErrors.keys).firstOrNull { id ->
                    val removed = (beforeErrors[id] ?: 0) - (afterErrors[id] ?: 0)
                    if (biomeNames && id.second == "compiler.err.ref.ambiguous") removed != (ambiguousProjections[id] ?: 0)
                    else if (decoration != null && id.second == "compiler.err.report.access") removed != (decorationDiagnostics[id] ?: 0)
                    else removed < 0 || removed > 0 && id.second !in allowedErrors &&
                        removed > (selectedFontDiagnostics[id] ?: 0) + (armorDiagnostics[id] ?: 0) + (blockImportDiagnostics[id] ?: 0)
                }
                val detail = if (coordinateCarrier && changedDiagnostic != null)
                    ": " + changedDiagnostic.first?.path?.substringAfterLast('/') + " " + changedDiagnostic.second +
                        " (" + (beforeErrors[changedDiagnostic] ?: 0) + " -> " + (afterErrors[changedDiagnostic] ?: 0) + ")" else ""
                "Staging the partial math changes introduced or altered unrelated target diagnostics" + detail
            }
            // A diagnostic may span a larger broken constructor while its preferred position identifies
            // that enclosing operation. The checked call and every argument already have exact types.
            for ((file, wanted) in expected) {
                val observed = target.proof[file]?.uses.orEmpty()
                require(observed.sortedBy { it.selector.from } == wanted.sortedBy { it.selector.from }) {
                    if (coordinateCarrier) "Staged target changed a selected stock or coordinate role"
                    else "Staged target did not preserve exact math call sites and argument roles"
                }
                val blocked = target.errors.firstOrNull { d ->
                    d.source?.toUri() == file.toUri() && (d.position < 0 ||
                        wanted.any { d.position in it.call.from.toLong() until it.call.to.toLong() })
                }
                if (blocked != null) throw Held(file,blocked.lineNumber.toInt(),
                    "Target compiler rejected an enclosing selected span: ${blocked.code}")
            }
            val current = originals.toMutableMap()
            val snapshots = editsByFile.keys.associateWith { Forge189SourcePreimage.capture(it) }
            fun revalidate() {
                require(Forge189SourcePreimage.capture(profilePath).text == specification) { "Compiler manifest changed" }
                val checked = verify(specification)
                require(checked.registryData == inputs.registryData && checked.biomeData == inputs.biomeData) {
                    "Block or biome observations changed before write"
                }
                require(inventory(root) == (current to first.second)) { "Java or build input changed before write" }
            }
            revalidate()
            heldReceivers.forEach { (file, blocked) ->
                blocked.forEach { use -> decisions.match(selected, file, use.line)
                    .refuse("Selected stock field receiver is not accessible in the target; field left unchanged") }
            }
            for (file in editsByFile.keys) {
                val revised = after.getValue(file)
                if (write) {
                    val snapshot = snapshots.getValue(file)
                    require(snapshot.text == current.getValue(file)) { "Captured source preimage changed" }
                    val tmp = Files.createTempFile(file.parent, ".forge-partial-math-", ".tmp")
                    try {
                        Files.writeString(tmp, revised)
                        Files.getFileAttributeView(file, PosixFileAttributeView::class.java, NOFOLLOW_LINKS)?.let {
                            Files.setPosixFilePermissions(tmp, it.readAttributes().permissions())
                        }
                        revalidate()
                        val fresh = Forge189SourcePreimage.capture(file)
                        require(fresh.key == snapshot.key && fresh.parentKey == snapshot.parentKey &&
                            fresh.bytes.contentEquals(snapshot.bytes)) { "Source identity changed before atomic write" }
                        Files.move(tmp, file, ATOMIC_MOVE, REPLACE_EXISTING)
                    } finally { Files.deleteIfExists(tmp) }
                    current[file] = revised
                }
                chosen.getValue(file).forEach { decisions.match(selected, file, it.line).accept() }
                changes += Change(file, 1, if (freshBlocks) "Bind fresh block registrations and selected attributed sites" else if (blockLabels) "Restore deferred Block labels and selected attributed sites" else if (fieldGroups.isNotEmpty()) "Relocate attributed stock primitive math and selected fields" else "Relocate attributed stock primitive math calls", originals.getValue(file), revised, Confidence.HIGH, selected)
            }
            result()
        } catch (e: Held) {
            decisions.match(selected,e.file,e.line).refuse(requireNotNull(e.message))
            result()
        } catch (_: IOException) {
            result(listOf("Physical primitive math cohort unavailable: I/O failure"))
        } catch (e: IllegalArgumentException) {
            result(listOf(e.message ?: "Closed primitive math attribution was not established"))
        }
    }

    private fun hasFieldCue(sources:Collection<String>):Boolean {
        val names=fieldGroups.flatMap { g ->
            g.fields.map { it.old } + if (expandedStock) g.held.keys else emptySet()
        }.toSet()
        val parser=JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        return sources.any { text ->
            if (names.none { it in text } && !(expandedStock && "Blocks" in text)) return@any false
            val parsed=parser.parse(text)
            val unit=parsed.result.orElse(null)
            !parsed.isSuccessful || unit==null ||
                (expandedStock && unit.imports.any { it.isStatic && (it.nameAsString == blocksGroup.owner ||
                    it.nameAsString.startsWith(blocksGroup.owner + ".")) }) ||
                unit.findAll(FieldAccessExpr::class.java).any { it.nameAsString in names } ||
                unit.findAll(NameExpr::class.java).any { it.nameAsString in names }
        }
    }

    private fun inventory(root: Path): Pair<Map<Path,String>,Map<Path,String>> {
        require(root.toRealPath() == root && Files.isDirectory(root, NOFOLLOW_LINKS)) { "Nonphysical project" }
        val units = linkedMapOf<Path,String>()
        val controls = linkedMapOf<Path,String>()
        var size = 0L
        Files.walk(root).use { files ->
            files.sorted().forEach { p ->
                require(!Files.isSymbolicLink(p)) { "Nonphysical source or repository link" }
                if (!Files.isRegularFile(p, NOFOLLOW_LINKS)) return@forEach
                val name = p.fileName.toString().lowercase(java.util.Locale.ROOT)
                val rel = root.relativize(p).joinToString("/")
                if (rel in ForgeObservedJavaInventory.controlNames) {
                    require(Files.size(p) <= 1048576) { "Build input too large for bounded comparison" }
                    controls[p] = ForgeObservedJavaInventory.sha256(Files.readAllBytes(p))
                } else {
                    require(name !in setOf("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts",
                        "pom.xml") && !name.endsWith(".kt") && !name.endsWith(".scala") && !name.endsWith(".groovy")) {
                        "Alternate JVM/build source topology is outside the physical Java cohort"
                    }
                    if (name.endsWith(".java")) {
                        require(p.startsWith(root.resolve("src/main/java")) && units.size < 256) { "Alternate or oversized Java topology" }
                        size += Files.size(p)
                        require(size <= 4194304) { "Java cohort exceeds byte limit" }
                        units[p] = Forge189SourcePreimage.capture(p).text
                    }
                }
            }
        }
        require(!Files.exists(root.resolve("buildSrc"),NOFOLLOW_LINKS)) { "Alternate Gradle build source topology" }
        return units to controls
    }

    private fun scan(sources: Map<Path,String>, cp: List<Path>, old: Boolean, inspect: Boolean = true,
                     expectedArmor:Map<Path,List<Use>> = emptyMap(), authored: Forge189AuthorDeclaration? = null,
                     registryData: Forge189BlockRegistryInputs? = null,
                     biomeData: Forge189BiomeRegistryInputs? = null): Graph {
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler()) { "Full JDK is required for the math cohort" }
        val diagnostic = DiagnosticCollector<JavaFileObject>()
        return compiler.getStandardFileManager(diagnostic, null, Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList<Path>())
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH, cp)
            val keys = sources.keys.associateBy(Path::toUri)
            val objects = sources.map { (file,text) ->
                object:SimpleJavaFileObject(file.toUri(), JavaFileObject.Kind.SOURCE) {
                    override fun getCharContent(ignoreEncodingErrors:Boolean):CharSequence = text
                }
            }
            val task = compiler.getTask(null,authored?.manager(fm) ?: fm,diagnostic,listOf("-proc:none","-source","8","-target","8","-Xmaxerrs","1000"),
                null, objects) as JavacTask
            val units = task.parse().toList()
            require(units.size == sources.size && units.map { it.sourceFile.toUri() }.toSet() == keys.keys &&
                diagnostic.diagnostics.none { it.kind == Diagnostic.Kind.ERROR }) { "Physical Java parse did not give an exact cohort" }
            require(units.none { u ->
                val pkg = u.packageName?.toString().orEmpty()
                listOf("net.minecraft","net.minecraftforge").any { pkg == it || pkg.startsWith("$it.") }
            }) { "Authored native namespace shadows the pinned compiler" }
            task.analyze()
            val errors = diagnostic.diagnostics.filter { it.kind == Diagnostic.Kind.ERROR }
            require(errors.size < 1000) { "Partial attribution diagnostic budget exceeded" }
            val trees = Trees.instance(task)
            val projected = if (biomeNames && inspect && (!old || errors.isEmpty())) try {
                ForgeTypedBiomeNames.inspect(sources, units, trees, old)
            } catch (blocked: ForgeTypedRegistryFieldPlanner.HeldField) {
                throw Held(blocked.file, blocked.line, requireNotNull(blocked.message))
            } else null
            val links = if (coordinateCarrier && inspect) ForgeTypedCoordinateCarrier.Bindings(old) else null
            val proof = if (!inspect || old && errors.isNotEmpty()) emptyMap() else units.associate { u ->
                val file = keys.getValue(u.sourceFile.toUri())
                file to inspectUnit(file, u, trees, task.elements, sources.getValue(file), old,
                    expectedArmor[file].orEmpty(), links, projected?.edits?.get(file).orEmpty(), registryData)
            }
            val edges = try { links?.trace(units, trees).orEmpty() }
            catch (blocked: ForgeTypedRegistryFieldPlanner.HeldField) {
                throw Held(blocked.file, blocked.line, requireNotNull(blocked.message))
            }
            val reads = if (inspect && errors.isEmpty()) authored?.trace(units, trees, task.elements).orEmpty() else emptyList()
            val membership = if (biomeMembership && projected != null) try {
                ForgeTypedBiomeMembership.inspect(sources, units, trees, old, projected, requireNotNull(links),
                    requireNotNull(biomeData))
            } catch (blocked: ForgeTypedRegistryFieldPlanner.HeldField) {
                throw Held(blocked.file, blocked.line, requireNotNull(blocked.message))
            } else null
            val complete = if (membership == null) proof else proof.mapValues { (file, prior) ->
                val uses = membership.edits[file].orEmpty().map { site ->
                    val area = Range(site.from, site.to)
                    Use(area, area, ForgeTypedBiomeMembership.prefix + site.replacement, emptyList(), site.line)
                }
                prior.copy(uses = prior.uses + uses)
            }
            Graph(complete, errors, edges, reads, projected, membership)
        }
    }

    private fun targetRole(role:String):String {
        if (role.startsWith(ForgeTypedBlockRegistration.prefix)) return role
        if (role.startsWith(ForgeTypedBlockLabels.prefix)) return role
        if (role.startsWith(ForgeTypedBiomeMembership.prefix)) return role
        if (role.startsWith(ForgeTypedStateViews.prefix)) return role
        if (role.startsWith(ForgeTypedBlockKeys.prefix)) return role
        if (role.startsWith(ForgeTypedWorldRead.prefix)) return role
        if (role.startsWith(ForgeTypedDecorationSlots.prefix)) return role
        if (role.startsWith(ForgeTypedBiomeNames.prefix) || role.startsWith(ForgeTypedProviderSlot.prefix)) return role
        if (role.startsWith(coordinateRole) || role.startsWith("xp|") || role.startsWith(ForgeTypedDoorReads.prefix)) return role
        if (':' !in role) return methods.getValue(role)
        val (group, mode, name) = role.split(':')
        val field = fieldGroups.single { it.name == group }.fields.single { it.old == name }
        return "$group:$mode:${field.target}"
    }

    private fun rename(role:String):String = when {
        role.startsWith(ForgeTypedBlockRegistration.prefix) -> role.removePrefix(ForgeTypedBlockRegistration.prefix)
        role.startsWith(ForgeTypedBlockLabels.prefix) -> ForgeTypedBlockLabels.replacement(role)
        role.startsWith(ForgeTypedBiomeMembership.prefix) -> role.removePrefix(ForgeTypedBiomeMembership.prefix)
        role.startsWith(ForgeTypedBiomeNames.prefix) -> role.removePrefix(ForgeTypedBiomeNames.prefix)
        role.startsWith(ForgeTypedStateViews.prefix) -> ForgeTypedStateViews.replacement(role)
        role.startsWith(ForgeTypedBlockKeys.prefix) -> ForgeTypedBlockKeys.replacement(role)
        role.startsWith(ForgeTypedWorldRead.prefix) -> ForgeTypedWorldRead.replacement(role)
        role.startsWith(ForgeTypedDecorationSlots.prefix) -> ForgeTypedDecorationSlots.replacement(role)
        role.startsWith(ForgeTypedProviderSlot.prefix) -> ForgeTypedProviderSlot.replacement(role.removePrefix(ForgeTypedProviderSlot.prefix))
        role.startsWith(ForgeTypedDoorReads.prefix) -> ForgeTypedDoorReads.replacement(role)
        role.startsWith(coordinateRole) -> ForgeTypedCoordinateCarrier.Kind
            .valueOf(role.removePrefix(coordinateRole)).replacement
        role=="xp|connection" -> xp.connection.targetReceiverField
        role=="xp|short" -> xp.targetOwner.substringAfterLast('.')
        role=="xp|fq" || role=="xp|import" -> xp.targetOwner
        ':' in role -> targetRole(role).substringAfterLast(':')
        else -> "MathHelper.${targetRole(role)}"
    }

    private fun inspectUnit(file:Path, unit:CompilationUnitTree, trees:Trees,elements:Elements,text:String, old:Boolean, staged:List<Use>,
                            links: ForgeTypedCoordinateCarrier.Bindings?,
                            projected: List<ForgeTypedBiomeNames.Selection>,
                            registryData: Forge189BlockRegistryInputs?):UnitProof {
        if (eventPreview) {
            val scope=ForgeTypedRegistryFieldPlanner.Scope(file,unit,trees,elements)
            val matches = try { ForgeTypedLegacyEntityEventRuntime.inspect(scope,text) }
            catch (e:ForgeTypedRegistryFieldPlanner.HeldField) {
                throw Held(e.file,e.line,requireNotNull(e.message))
            }
            return UnitProof(emptyList(),matches.map { edit ->
                val n=edit.change.before.substringAfterLast('.')
                val a=edit.offset+edit.change.before.length-1-n.length
                val r=Range(a,a+n.length+1)
                Use(r,r,"stock $n",emptyList(),edit.change.line)
            })
        }

        val owner = if (old) oldOwner else newOwner
        val uses = mutableListOf<Use>()
        projected.forEach { site ->
            val area = Range(site.from, site.to)
            uses += Use(area, area, ForgeTypedBiomeNames.prefix + site.replacement, emptyList(), site.line)
        }
        val imports = mutableListOf<Edit>()
        val admitted = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
        fun span(t:Tree):Range {
            val a = trees.sourcePositions.getStartPosition(unit,t).toInt()
            val b = trees.sourcePositions.getEndPosition(unit,t).toInt()
            require(a >= 0 && b in (a+1)..text.length) { "No physical math source span" }
            return Range(a,b)
        }
        fun line(t:Tree) = unit.lineMap.getLineNumber(trees.sourcePositions.getStartPosition(unit,t)).toInt()
        fun hold(t:Tree,why:String):Nothing = throw Held(file,line(t),why)
        fun stock(e:Element?) = e is TypeElement && e.qualifiedName.contentEquals(owner) && trees.getPath(e) == null
        fun literal(r:Range) = text.substring(r.from,r.to)
        fun owningGroup(e:Element?):FieldGroup? {
            if (e !is VariableElement || e.kind != ElementKind.FIELD ||
                e.enclosingElement !is TypeElement || trees.getPath(e.enclosingElement) != null) return null
            return fieldGroups.singleOrNull { it.owner == e.enclosingElement.toString() }
        }
        fun nativeField(e:Element?, site:Tree):Pair<FieldGroup,NativeRegistryField>? {
            val group=owningGroup(e) ?: return null
            val member=requireNotNull(e).simpleName.toString()
            if (old && doorReads && group.name == "blocks" && member in group.held && site is MemberSelectTree)
                return null // The dedicated inspector below must prove the full widening expression.
            if (old && member in group.held) hold(site,group.held.getValue(member))
            val native=group.fields.singleOrNull { (if(old) it.old else it.target) == member } ?: return null
            return group to native
        }
        object:TreePathScanner<Unit,Unit>() {
            override fun visitIdentifier(t:IdentifierTree, v:Unit?) {
                if (nativeField(trees.getElement(currentPath), t) != null) hold(t,"Unqualified inherited selected stock field")
                super.visitIdentifier(t,v)
            }
            override fun visitMemberSelect(t:MemberSelectTree,v:Unit?) {
                val e=trees.getElement(currentPath)
                nativeField(e,t)?.let { (group,spec) ->
                    val field=e as VariableElement
                    val raw=span(t)
                    val member=field.simpleName.toString()
                    val receiver=trees.getTypeMirror(TreePath(currentPath,t.expression)) as? DeclaredType
                    val receiverType=receiver?.asElement() as? TypeElement
                    val receiverName=receiverType?.qualifiedName?.toString()
                    val admittedReceiver=when {
                        group.static -> {
                            val memberOwner=trees.getElement(TreePath(currentPath,t.expression))
                            memberOwner is TypeElement && memberOwner.qualifiedName.contentEquals(group.owner) &&
                                trees.getPath(memberOwner)==null &&
                                t.expression.toString() in setOf(group.owner,group.owner.substringAfterLast('.'))
                        }
                        group.protectedThis -> t.expression is IdentifierTree &&
                            (t.expression as IdentifierTree).name.contentEquals("this") &&
                            receiverType != null && !receiverName.isNullOrEmpty() &&
                            trees.getPath(receiverType) != null
                        !group.inherited -> receiverName==group.owner
                        else -> receiverName?.startsWith("net.minecraft.entity.")==true && trees.getPath(receiverType)==null
                    }
                    // A third-party subclass could hide the target field and is not an admitted receiver.
                    val unchangedReceiver=receiver?.toString()==receiverName
                    var operand:Tree=t
                    var chain=currentPath.parentPath
                    while (chain?.leaf is ParenthesizedTree) {
                        operand=chain.leaf
                        chain=chain.parentPath
                    }
                    val p=chain?.leaf
                    val role=when {
                        p is CompoundAssignmentTree && p.variable === operand -> {
                            val rhs = trees.getTypeMirror(TreePath(chain,p.expression))
                            if (group.name != "button" || rhs?.kind != TypeKind.INT ||
                                p.kind !in setOf(Tree.Kind.PLUS_ASSIGNMENT,Tree.Kind.MINUS_ASSIGNMENT))
                                hold(t,"Only exact int GuiButton plus/minus compound assignment is supported")
                            p.kind.name
                        }
                        p is UnaryTree && p.kind in mutationKinds ->
                            hold(t,"Increment/decrement of a selected stock field is outside this selector")
                        p is AssignmentTree && p.variable === operand -> "write"
                        else -> "read"
                    }
                    val from=raw.to-member.length
                    val access=when {
                        group.static -> setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)
                        group.protectedThis -> setOf(Modifier.PROTECTED)
                        else -> setOf(Modifier.PUBLIC)
                    }
                    if (group.protectedThis && role != "read") hold(t,"Screen font fields are only relocated for a protected read")
                    if (field.modifiers != access || field.asType().toString() != group.descriptorRoot+spec.descriptorType ||
                        !admittedReceiver || !unchangedReceiver || from <= raw.from ||
                        text.substring(from-1,raw.to)!=".$member")
                        hold(t,"Selected stock accessor must retain its exact typed receiver and field")
                    uses += Use(raw,Range(from,raw.to),"${group.name}:$role:$member",emptyList(),line(t),receiverName)
                }
                super.visitMemberSelect(t,v)
            }
            override fun visitImport(t:ImportTree,v:Unit?) {
                val q = t.qualifiedIdentifier
                if (old && expandedStock && t.isStatic && q.toString().startsWith(blocksGroup.owner + "."))
                    hold(t,"Static Blocks import is not a closed stock field selector")
                if (old && q.toString().startsWith("$owner."))
                    hold(t,"Static native import is not a closed primitive math selector")
                if (old && !t.isStatic && q.toString()==owner) {
                    val r=span(q)
                    if(literal(r)!=owner) hold(t,"Noncanonical primitive math import")
                    imports += Edit(r,newOwner)
                }
            }
            override fun visitMethodInvocation(t:MethodInvocationTree,v:Unit?) {
                val bound = trees.getElement(currentPath) as? ExecutableElement
                if (bound != null && stock(bound.enclosingElement)) {
                    val name=bound.simpleName.toString()
                    val method=if(old) methods[name] else name
                    val p = when(method) {
                        "ceil" -> listOf(TypeKind.FLOAT)
                        "floor" -> if (expandedStock && (if (old) name == "floor_double"
                            else bound.parameters.singleOrNull()?.asType()?.kind == TypeKind.DOUBLE))
                            listOf(TypeKind.DOUBLE) else listOf(TypeKind.FLOAT)
                        "clamp" -> List(3) { TypeKind.INT }
                        else -> hold(t,"Unsupported stock math descriptor in edited source unit")
                    }
                    val select=t.methodSelect as? MemberSelectTree ?: hold(t,"Unqualified native math call")
                    val root=TreePath(TreePath(currentPath,select),select.expression)
                    val r=span(select)
                    val args=t.arguments.map { trees.getTypeMirror(TreePath(currentPath,it))?.kind ?: TypeKind.ERROR }
                    val canWiden = when (p.first()) {
                        TypeKind.DOUBLE -> setOf(TypeKind.DOUBLE)
                        TypeKind.FLOAT -> floatInputs
                        else -> intInputs
                    }
                    if (bound.returnType.kind != TypeKind.INT || bound.parameters.map { it.asType().kind } != p ||
                        bound.modifiers != setOf(Modifier.PUBLIC,Modifier.STATIC) || bound.isVarArgs ||
                        args.size != p.size || args.any { it !in canWiden } || t.typeArguments.isNotEmpty() ||
                        !stock(trees.getElement(root)) || literal(r)!="MathHelper.$name")
                        hold(t,"Math invocation does not have the exact stock primitive role")
                    admitted.add(select.expression)
                    uses += Use(span(t),r,name,args,line(t))
                }
                super.visitMethodInvocation(t,v)
            }
        }.scan(unit,null)
        if (old && imports.isNotEmpty()) {
            if (uses.none { it.method in methods } || imports.size != 1) throw Held(file,1,"Unproved native math import")
            object:TreePathScanner<Unit,Unit>(){
                override fun visitImport(t:ImportTree,v:Unit?) = Unit
                private fun check(t:Tree) {
                    if (t !in admitted && stock(trees.getElement(currentPath))) hold(t,"Native math identity escapes the closed selector")
                }
                override fun visitIdentifier(t:IdentifierTree,v:Unit?){check(t);super.visitIdentifier(t,v)}
                override fun visitMemberSelect(t:MemberSelectTree,v:Unit?){check(t);super.visitMemberSelect(t,v)}
            }.scan(unit,null)
        }
        if (old && uses.any { it.method in methods } && imports.size!=1)
            throw Held(file,uses.first().line,"Native math calls must have the exact canonical import")
        if (old && includesButtons && uses.any { it.method.startsWith("button:") }) {
            val spec = ForgeTypedGuiButtonPositionPass.buttonPositions.heldOverrides.single()
            val native = requireNotNull(elements.getTypeElement(buttonGroup.owner))
            require(trees.getPath(native)==null) { "GuiButton callback owner is not stock" }
            val callback = native.enclosedElements.filterIsInstance<ExecutableElement>().single {
                it.simpleName.contentEquals(spec.name) && it.returnType.toString()==spec.returns &&
                    it.parameters.map { p -> p.asType().toString() }==spec.parameters
            }
            object:TreePathScanner<Unit,Unit>() {
                override fun visitMethod(t:MethodTree,v:Unit?) {
                    val method=trees.getElement(currentPath) as? ExecutableElement
                    val declaring=method?.enclosingElement as? TypeElement
                    if (method != null && declaring != null && method.simpleName.contentEquals(spec.name) &&
                        elements.overrides(method,callback,declaring))
                        hold(t,"Legacy GuiButton override requires separate callback migration")
                    super.visitMethod(t,v)
                }
            }.scan(unit,null)
        }
        if (includesExperience) {
            val liveXp = try { xp.selectWithConnection(file,unit,trees,text,!old,true) }
            catch (blocked:ForgeTypedRegistryFieldPlanner.HeldField) {
                throw Held(blocked.file,blocked.line,requireNotNull(blocked.message))
            }
            liveXp.forEach { site ->
                val range=Range(site.start,site.end)
                val role=when(site.kind) {
                    TypedConstructionContract.Kind.DIRECT_CONNECTION -> "xp|connection"
                    TypedConstructionContract.Kind.IMPORT -> "xp|import"
                    TypedConstructionContract.Kind.CONSTRUCTOR ->
                        if ('.' in literal(range)) "xp|fq" else "xp|short"
                    else -> error("Unexpected gated experience site " + site.kind)
                }
                uses += Use(range,range,role,emptyList(),site.line)
            }
        }
        if (stateViews) {
            val scope = ForgeTypedRegistryFieldPlanner.Scope(file, unit, trees, elements)
            val sites = try { ForgeTypedStateViews.inspect(scope, text, old) }
            catch (blocked: ForgeTypedRegistryFieldPlanner.HeldField) {
                throw Held(blocked.file, blocked.line, requireNotNull(blocked.message))
            }
            sites.forEach {
                val range = Range(it.from, it.to)
                uses += Use(range, range, it.role, emptyList(), it.line, it.binding)
            }
        }
        val registrations = if (freshBlocks) {
            val scope = ForgeTypedRegistryFieldPlanner.Scope(file, unit, trees, elements)
            try { ForgeTypedBlockRegistration.inspect(scope, text, old, biomeMembership, directFactories, clientOwner) }
            catch (blocked: ForgeTypedRegistryFieldPlanner.HeldField) {
                throw Held(blocked.file, blocked.line, requireNotNull(blocked.message))
            }
        } else null
        registrations?.sites?.forEach {
            val range = Range(it.from, it.to)
            uses += Use(range, range, ForgeTypedBlockRegistration.prefix + it.replacement, emptyList(), it.line, it.binding)
        }
        if (blockLabels) {
            val scope = ForgeTypedRegistryFieldPlanner.Scope(file, unit, trees, elements)
            val sites = try { ForgeTypedBlockLabels.inspect(scope, text, old) }
            catch (blocked: ForgeTypedRegistryFieldPlanner.HeldField) {
                throw Held(blocked.file, blocked.line, requireNotNull(blocked.message))
            }
            sites.forEach {
                val range = Range(it.from, it.to)
                uses += Use(range, range, it.role, emptyList(), it.line, it.binding)
            }
        }
        if (blockKeys) {
            val scope = ForgeTypedRegistryFieldPlanner.Scope(file, unit, trees, elements)
            val sites = try { ForgeTypedBlockKeys.inspect(scope, text, old, requireNotNull(registryData)) }
            catch (blocked: ForgeTypedRegistryFieldPlanner.HeldField) {
                throw Held(blocked.file, blocked.line, requireNotNull(blocked.message))
            }
            sites.forEach {
                val range = Range(it.from, it.to)
                uses += Use(range, range, it.role, emptyList(), it.line, it.binding)
            }
        }
        if (blockRead) {
            val scope = ForgeTypedRegistryFieldPlanner.Scope(file, unit, trees, elements)
            val sites = try { ForgeTypedWorldRead.inspect(scope, text, old, requireNotNull(links)) }
            catch (blocked: ForgeTypedRegistryFieldPlanner.HeldField) {
                throw Held(blocked.file, blocked.line, requireNotNull(blocked.message))
            }
            sites.forEach {
                val range = Range(it.from, it.to)
                uses += Use(range, range, it.role, emptyList(), it.line, it.binding)
            }
        }
        if (decoration != null) {
            val scope = ForgeTypedRegistryFieldPlanner.Scope(file, unit, trees, elements)
            val sites = try { ForgeTypedDecorationSlots.inspect(scope, text, old, requireNotNull(links)) }
            catch (blocked: ForgeTypedRegistryFieldPlanner.HeldField) {
                throw Held(blocked.file, blocked.line, requireNotNull(blocked.message))
            }
            sites.forEach {
                val range = Range(it.from, it.to)
                uses += Use(range, range, it.role, emptyList(), it.line, it.binding)
            }
        }
        if (providerSlot) {
            val scope = ForgeTypedRegistryFieldPlanner.Scope(file, unit, trees, elements)
            val sites = try { ForgeTypedProviderSlot.inspect(scope, text, old) }
            catch (blocked: ForgeTypedRegistryFieldPlanner.HeldField) {
                throw Held(blocked.file, blocked.line, requireNotNull(blocked.message))
            }
            sites.forEach {
                val range = Range(it.from, it.to)
                uses += Use(range, range, ForgeTypedProviderSlot.prefix + it.receiver, emptyList(), it.line, it.binding)
            }
        }
        if (doorReads) {
            val scope = ForgeTypedRegistryFieldPlanner.Scope(file, unit, trees, elements)
            val sites = try { ForgeTypedDoorReads.inspect(scope, text, old) }
            catch (blocked: ForgeTypedRegistryFieldPlanner.HeldField) {
                throw Held(blocked.file, blocked.line, requireNotNull(blocked.message))
            }
            sites.forEach {
                uses += Use(Range(it.callStart, it.callEnd), Range(it.start, it.end), it.role,
                    emptyList(), it.line, it.consumer)
            }
        }
        if (coordinateCarrier) {
            val scope = ForgeTypedRegistryFieldPlanner.Scope(file, unit, trees, elements)
            val sites = try { ForgeTypedCoordinateCarrier.inspect(scope, text, old, requireNotNull(links)) }
            catch (blocked: ForgeTypedRegistryFieldPlanner.HeldField) {
                throw Held(blocked.file, blocked.line, requireNotNull(blocked.message))
            }
            sites.forEach {
                val range = Range(it.from, it.to)
                uses += Use(Range(it.callStart, it.callEnd), range, coordinateRole + it.kind.name,
                    emptyList(), it.line, it.shape)
            }
        }
        if (includesArmorIndex) {
            val scope=ForgeTypedRegistryFieldPlanner.Scope(file,unit,trees,elements)
            try {
                if (old) {
                    ForgeTypedArmorInventoryIndex.oldSites(scope,text).forEach { site ->
                        if (site.operator == null) throw Held(file,site.line,
                            "Incremental armor index requires a directly bound integer plus operator")
                        val span=Range(site.start,site.end)
                        uses += Use(span,span,armorRole,emptyList(),site.line,operator=site.operator)
                    }
                } else {
                    val expected=staged.filter { it.method==armorRole }
                    if (expected.isNotEmpty()) ForgeTypedArmorInventoryIndex.verify(scope,expected.associate {
                        it.selector.from to ForgeTypedArmorInventoryIndex.Site(it.selector.from,it.selector.to,it.line)
                    })
                    uses += expected
                }
            } catch (e:ForgeTypedRegistryFieldPlanner.HeldField) {
                throw Held(e.file,e.line,requireNotNull(e.message))
            }
        }
        return UnitProof(imports, uses, registrations?.deferred.orEmpty(),
            registrations?.nameOverrides.orEmpty(), registrations?.sites?.any { it.createsItem } == true,
            registrations?.sites?.any { it.directFactory } == true, registrations?.sites?.mapNotNull { it.pending }.orEmpty())
    }

    private fun verify(specification:String):Inputs {
        val all=specification.removeSuffix("\n").split('\n')
        val tagged = if (freshBlocks) {
            require(all.size == (if (biomeMembership) 34 else 14) &&
                all[all.lastIndex - 1] == ForgeTypedBlockRegistration.module) {
                "Expected the exact fresh registration module"
            }
            all.dropLast(2)
        } else all
        val lines = if (blockLabels) {
            require(tagged.size == (if (biomeMembership) 32 else 14) && tagged[tagged.lastIndex - 1] == ForgeTypedBlockLabels.module) {
                "Expected the exact labels runtime appendage"
            }
            tagged.dropLast(2)
        } else tagged
        val external = doorReads && lines.size == 17 && lines[12] == Forge189AuthorDeclaration.version
        val shape = if (blockKeys) (if (stateViews) lines.size == 26 && lines[23] == ForgeTypedStateViews.module &&
            lines[25] == ForgeTypedStateViews.scopeRole else if (biomeMembership)
                lines.size == 30 && lines[23] == ForgeTypedBiomeMembership.module &&
                    lines[25] == Forge189BiomeRegistryInputs.role else lines.size == 23) && lines[12] == ForgeTypedProviderSlot.module &&
            lines[14] == ForgeTypedWorldRead.module && lines[16] == ForgeTypedBlockKeys.module &&
            lines[18] == Forge189BlockRegistryInputs.role
            else if (blockRead) lines.size == 16 && lines[12] == ForgeTypedProviderSlot.module &&
            lines[14] == ForgeTypedWorldRead.module
            else if (providerSlot) lines.size == 14 && lines[12] == ForgeTypedProviderSlot.module
            else lines.size == 12 || external
        require(shape && lines.first()==selected && lines[3]==Forge189ClientCompilerLibraries.version) {
            "Expected exact pinned Forge SDKs and six ordered compiler-support inputs plus two Guava roles"
        }
        val p=lines.take(12).drop(1).mapIndexedNotNull { i,s -> if(i==2) null else Path.of(s) }
        val old=pin(p[0],oldSdk)
        val target=pin(p[1],targetSdk)
        val cps=Forge189ClientCompilerLibraries.verify(old,target,p.subList(2,5),p.subList(5,8))
        val authored = if (!external) null else Forge189AuthorDeclaration.read(
            pin(Path.of(lines[13]), lines[14]), lines[15], lines[16])
        val runtime = if (providerSlot) listOf(pin(Path.of(lines[13]), ForgeTypedProviderSlot.sha)) else emptyList()
        val event = decoration?.let {
            ForgeNativeEventSlots.verifyDecoration(it)
            listOf(it.artifact)
        }.orEmpty()
        val read = if (blockRead) listOf(pin(Path.of(lines[15]), ForgeTypedWorldRead.sha)) else emptyList()
        val keys = if (blockKeys) listOf(pin(Path.of(lines[17]), ForgeTypedBlockKeys.sha)) else emptyList()
        val views = if (stateViews) listOf(pin(Path.of(lines[24]), ForgeTypedStateViews.sha)) else emptyList()
        val tags = if (biomeMembership) listOf(pin(Path.of(lines[24]), ForgeTypedBiomeMembership.sha)) else emptyList()
        val labels = if (blockLabels) listOf(pin(Path.of(tagged.last()), ForgeTypedBlockLabels.sha)) else emptyList()
        val fresh = if (freshBlocks) listOf(pin(Path.of(all.last()), ForgeTypedBlockRegistration.sha)) else emptyList()
        val biomes = if (biomeMembership) Forge189BiomeRegistryInputs.read(lines.subList(26, 30)) else null
        val observations = if (blockKeys) Forge189BlockRegistryInputs.read(lines.subList(19, 23)) else null
        return Inputs(cps.first + listOf(pin(p[8],guavaOld)),
            cps.second + listOf(pin(p[9],guavaTarget)) + runtime + event + read + keys + views + tags + labels + fresh,
            authored, observations, biomes)
    }

    private fun pin(p:Path,sha:String):Path {
        require(p.isAbsolute && p.normalize()==p && p.toRealPath()==p && Files.isRegularFile(p,NOFOLLOW_LINKS) &&
            Files.size(p) <= 40000000) { "Noncanonical compiler input" }
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        Files.newInputStream(p,NOFOLLOW_LINKS).use { stream ->
            val b=ByteArray(65536)
            while(true) {
                val n=stream.read(b)
                if (n<0) break
                digest.update(b,0,n)
            }
        }
        require(java.util.HexFormat.of().formatHex(digest.digest())==sha) { "Pinned math compiler input digest mismatch" }
        JarFile(p.toFile(),false).use { j ->
            val attrs=j.manifest?.mainAttributes
            require(attrs?.getValue("Class-Path")==null && attrs?.getValue("Multi-Release")==null &&
                j.getJarEntry("META-INF/INDEX.LIST")==null) { "Implicit compiler classpath is unsupported" }
        }
        return p
    }

    private data class FieldGroup(val name:String,val owner:String,val fields:List<NativeRegistryField>,
                                  val inherited:Boolean = false,val static:Boolean = false,
                                  val descriptorRoot:String = "",val held:Map<String,String> = emptyMap(),val protectedThis:Boolean = false)

    companion object {
        const val slotProfile="forge1122-typed-primitive-math-slot-cohort-v1"
        const val eventPreviewProfile="forge1122-typed-v115-entity-event-preview-v1"
        private const val eventRuntime="com.modporter:forge1122-legacy-runtime:1.15.0"
        private const val eventV115Digest="a4baef375c3f2cb1e15df41a9e000fd87cde5526b188d23c0d8a1f32e631a40e"
        private const val eventClassDigest="299d3329a6c67bb1577d926e048a0aae966251bc0bf4d0e016202a6c26f98f98"
        private const val coordinateRole = "coordinate|"
        const val stockBlocksProfile = "forge1122-typed-incremental-stock-blocks-v2"
        private val expandedBlocksGroup by lazy {
            ForgeTypedStockBlocksCohortPass.blocks.let {
                FieldGroup("blocks", it.owner, it.fields, static = true, descriptorRoot = it.descriptorRoot, held = it.held)
            }
        }
        const val armorIndexProfile="forge1122-typed-incremental-armor-index-v1"
        private const val armorRole="armor|index"
        const val screenFontProfile="forge1122-typed-incremental-screen-font-v1"
        private val screenFontGroup=ForgeTypedGuiScreenFontPass.screenFont.let {
            FieldGroup("screenfont",it.owner,it.fields,protectedThis=true)
        }
        const val registryProfile="forge1122-typed-incremental-primitive-registry-experience-v1"
        private val itemsGroup=ForgeVanillaItemsFields.schema.let {
            FieldGroup("items",it.owner,it.fields,static=true,descriptorRoot=it.descriptorRoot,held=it.held)
        }
        private val blocksGroup=ForgeTypedItemsBlocksFieldUnionPass.blockSchema.let {
            FieldGroup("blocks",it.owner,it.fields,static=true,descriptorRoot=it.descriptorRoot,held=it.held)
        }
        const val experienceProfile="forge1122-typed-incremental-primitive-fields-experience-v1"
        private val xp get()=ForgeTypedExperienceSyncPass.experience
        const val buttonProfile="forge1122-typed-primitive-math-slot-world-button-cohort-v1"
        const val worldProfile="forge1122-typed-primitive-math-slot-world-cohort-v1"
        private val buttonGroup=ForgeTypedGuiButtonPositionPass.buttonPositions.let { FieldGroup("button",it.owner,it.fields) }
        private val slotGroup=ForgeTypedSlotPositionPass.slotPositions.let { FieldGroup("slot",it.owner,it.fields) }
        private val clientGroup=ForgeTypedMinecraftClientFieldPass.clientReferences.let { FieldGroup("client",it.owner,it.fields) }
        private val entityGroup=ForgeTypedEntityWorldFieldPass.worldField.let { FieldGroup("entity",it.owner,it.fields,inherited=true) }
        private val mutationKinds=setOf(Tree.Kind.PREFIX_INCREMENT,Tree.Kind.POSTFIX_INCREMENT,
            Tree.Kind.PREFIX_DECREMENT,Tree.Kind.POSTFIX_DECREMENT)
        const val profile="forge1122-typed-partial-primitive-math-cohort-v1"
        private const val oldOwner="net.minecraft.util.MathHelper"
        private const val newOwner="net.minecraft.util.math.MathHelper"
        private const val oldSdk="0f96b578156f7508806de0cc8c26ddd2b3dbd41d28d913ad5531177626629192"
        private const val targetSdk="af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
        private const val guavaOld="8c36a80ea613d0b6b8040a17cf837c5bbe3677bc1b06a058a6c174fdb787ebbc"
        private const val guavaTarget="972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480"
        private val primitiveMethods=mapOf("ceiling_float_int" to "ceil","floor_float" to "floor","clamp_int" to "clamp")
        private val intInputs=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT)
        private val floatInputs=intInputs+setOf(TypeKind.LONG,TypeKind.FLOAT)
    }
}

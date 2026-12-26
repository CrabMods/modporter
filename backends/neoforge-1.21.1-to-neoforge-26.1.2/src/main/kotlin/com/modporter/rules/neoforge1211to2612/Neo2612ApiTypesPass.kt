package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.*
import com.modporter.platforms.SourceMask
import com.modporter.routes.MigrationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.IdentityHashMap
import kotlin.io.path.*

@Serializable
private data class TypeDelta(val from: String, val to: String, val targetSource: String, val targetSourceSha256: String,
    val targetTypeArguments: List<String> = emptyList(),
    /** A behavior-free subclass merged into [to]: identity tests compare this value class (Neo2612PropertyIdentity). */
    val propertyValueClass: String? = null,
    /** A source-hierarchy replacement: a mixin unit names the vanilla class it targets, which stays a 26.1.2 class. */
    val outsideMixins: Boolean = false,
    /** Member types of [from] that 26.1.2 keeps there (HumanoidModel.ArmPose): their references keep the qualified source owner. */
    val keepNested: List<String> = emptyList(),
    /** True when the 26.1.2 target class dropped its 1.21.1 type parameters (e.g. non-generic model classes). */
    val dropTypeArguments: Boolean = false)
/**
 * `targetArguments` is the complete target argument list; `@n@` names source argument n.
 * Source arguments a template drops must equal their `literalArguments` value, and a
 * template that reorders source arguments requires them to be free of evaluation effects.
 */
@Serializable
private data class MethodDelta(val owner: String, val name: String, val parameters: List<String>, val targetName: String,
    val appendArguments: List<String> = emptyList(), val targetScope: String? = null,
    val bundleType: String? = null, val bundleExtraArguments: List<String> = emptyList(), val variadic: Boolean = false,
    val targetArguments: List<String> = emptyList(), val literalArguments: Map<Int, String> = emptyMap(),
    val targetSource: String? = null, val targetSourceSha256: String? = null, val orderedHelper: String? = null,
    /** A virtual rename that follows overriding declarations; bound by Neo2612MemberRenames (erased parameters). */
    val overrides: Boolean = false, val resultOffset: Int = 0)
@Serializable
private data class FieldDelta(val owner: String, val name: String, val getter: String? = null,
    /** A static field renamed with the same value: `evidence` names the 26.1.2 rename (for registry ids, its DataFixer). */
    val targetName: String? = null, val targetSource: String? = null, val targetSourceSha256: String? = null, val evidence: String? = null,
    /** The 26.1.2 class declaring the renamed static field, when it moved; read through a type name only. */
    val targetOwner: String? = null)
@Serializable
private data class ApiTypes(val from: String, val to: String, val targetLoaderVersion: String,
    val types: List<TypeDelta>, val methods: List<MethodDelta> = emptyList(), val fields: List<FieldDelta> = emptyList())
@Serializable
private data class ExternalLibraryTypeDelta(val schemaVersion: Int, val sourceModule: String, val sourceVersion: String,
    val sourceSha256: String, val targetVersion: String, val targetModules: Map<String, String>, val types: List<TypeDelta>)
private data class VariableTypeProjection(val variable: VariableDeclarator, val replacement: Type,
    val references: IdentityHashMap<ClassOrInterfaceType, ClassOrInterfaceType>)
private data class WildcardTypeProjection(val owner: Type, val replacement: Type,
    val references: IdentityHashMap<ClassOrInterfaceType, ClassOrInterfaceType>)
/** A planned rename of one source type reference: its target simple name, qualifier and generic arguments. */
private class TypeRename(val node: ClassOrInterfaceType, private val name: String, private val scope: String?,
    private val typeArguments: com.github.javaparser.ast.NodeList<Type>?,
    val dropsTypeArguments: Boolean = false) {
    /**
     * The node replaced to carry this rename. The lexical printer does not observe a replaced owner scope inside a
     * member type (`Owner.Member`), so the rename of a scope replaces the outermost member type of its scope chain.
     */
    val root: ClassOrInterfaceType = generateSequence(node) { current ->
        (current.parentNode.orElse(null) as? ClassOrInterfaceType)?.takeIf { it.scope.orElse(null) === current }
    }.last()
    /** Nesting depth of [root]; a deeper reference is renamed before the type that contains it copies it. */
    val depth = generateSequence(root.parentNode.orElse(null)) { it.parentNode.orElse(null) }.count()
    /** Distance of [node] below [root]: renames sharing a root apply to its copy innermost first. */
    val innerDepth = generateSequence<Node>(node) { current -> current.takeUnless { it === root }?.parentNode?.orElse(null) }.count()
    fun applyTo(target: ClassOrInterfaceType) {
        target.setName(name)
        if (scope != null) target.setScope(StaticJavaParser.parseClassOrInterfaceType(scope))
        if (dropsTypeArguments) target.removeTypeArguments()
        else if (typeArguments != null) target.setTypeArguments(typeArguments.map { it.clone() }.toCollection(com.github.javaparser.ast.NodeList()))
    }
}
private data class BoundJavaUnit(val file: Path, val before: String,
    val unit: com.github.javaparser.ast.CompilationUnit, val actions: List<() -> Unit>,
    val reprints: List<com.github.javaparser.ast.expr.Expression>,
    val semanticTransport: Boolean, val visualTransport: Boolean)

/** Rewrites resolved type references. A value or inherited field named like a type keeps its identity. */
class Neo2612ApiTypesPass(
    context: MigrationContext,
    private val configuration: () -> ParserConfiguration,
    private val types: () -> TypeSolver,
    private val visuals: Neo2612ItemVisuals? = null,
    private val recipes: Neo2612Recipes = Neo2612Recipes(),
    private val nbt: Neo2612NbtContracts = Neo2612NbtContracts(),
    private val datagen: Neo2612Datagen = Neo2612Datagen(),
    /** Library re-exports of data provider members and the provider shapes libraries keep (round 5A). */
    private val libraryDatagen: Neo2612LibraryDatagen = Neo2612LibraryDatagen(),
    private val transfers: Neo2612TransferContracts = Neo2612TransferContracts(),
    private val outlines: Neo2612BlockOutlines = Neo2612BlockOutlines(),
    private val layers: Neo2612BlockLayers = Neo2612BlockLayers(),
    private val spawnEggs: Neo2612SpawnEggs = Neo2612SpawnEggs(),
    private val blockColors: Neo2612BlockColors = Neo2612BlockColors(),
    private val tags: Neo2612TagProviderContracts = Neo2612TagProviderContracts(),
    private val storage: Neo2612ItemStorageContracts = Neo2612ItemStorageContracts(),
    private val inventories: Neo2612InventoryLists = Neo2612InventoryLists(),
    private val interactions: Neo2612InteractionResults = Neo2612InteractionResults(),
    private val blockEntities: Neo2612BlockEntityContracts = Neo2612BlockEntityContracts(),
    private val propertyIdentity: Neo2612PropertyIdentity = Neo2612PropertyIdentity(),
    private val gameTestStructures: Neo2612GameTestStructures? = null,
    /** Java roots of every declared source set, main first; the conventional `src/<set>/java` roots by default. */
    private val javaRoots: (Path) -> List<Path> = { Neo2612SourceSets.conventionalJavaRoots(it) },
    /** Main Java roots (module + shared common main roots) exempt from the secondary-source-set textual pre-filter. */
    private val mainJavaRoots: (Path) -> Set<Path> = { project ->
        javaRoots(project).map { it.toAbsolutePath().normalize() }.filter { it.endsWith("src/main/java") }.toSet()
            .ifEmpty { setOf(project.resolve("src/main/java").toAbsolutePath().normalize()) }
    },
    private val screens: Neo2612ContainerScreens = Neo2612ContainerScreens(),
    private val guiText: Neo2612GuiText = Neo2612GuiText(),
    /** Static helpers that only set 1.21.1 global render state: withheld when uncalled, fail closed when called. */
    private val renderState: Neo2612RenderStateHelpers = Neo2612RenderStateHelpers(),
    /** Project @Inject handlers into vanilla methods whose 26.1.2 descriptor gained parameters. */
    private val mixinTargets: Neo2612MixinTargetMethods = Neo2612MixinTargetMethods(),
    private val legacyItemModels: Neo2612LegacyItemModels? = null,
    private val general: Neo2612GeneralContracts = Neo2612GeneralContracts(),
    /** Generated mixins of the project; the resources pass declares their configuration. */
    private val mixins: Neo2612GeneratedMixins = Neo2612GeneratedMixins(),
    /** Access transformer entries the Java contracts need (appended by the access transformer pass). */
    private val widenings: Neo2612AccessWidenings = Neo2612AccessWidenings(),
    /** Client colour and chunk layer tables of a ported library, with their manifest. */
    private val library: Neo2612LibraryClientContracts = Neo2612LibraryClientContracts(),
    /** Client tables of ported libraries on the source classpath that this mod's registrations link to. */
    private val linked: Neo2612LinkedClientContracts? = null,
    /** Members that pinned port candidates on the source classpath withheld; any use fails closed. */
    private val withheld: Neo2612WithheldMembers? = null,
    /** Static fields the contracts rely on as immutable; Neo2612StaticFieldProofPass proves them over the 26.1.2 closure. */
    private val staticFields: Neo2612StaticFieldObligations = Neo2612StaticFieldObligations(),
    /** Equipment assets of ported armour materials; the resources pass writes them. */
    private val equipmentAssets: Neo2612EquipmentAssets? = null,
    /** Dimension type migration of the resources pass; this pass records the project's level data proof for it. */
    private val dimensionTypes: Neo2612DimensionTypes? = null,
    /** `gamerule` commands of function files: the game rule family records mod rules and rule readers for the resources pass. */
    private val gameRuleFunctions: Neo2612GameRuleFunctions? = null,
    /** The legacy cutout sprite source of the baked model runtime; the resources pass adds it to the blocks atlas definition. */
    private val cutoutAtlas: Neo2612CutoutAtlas = Neo2612CutoutAtlas(),
    /** NeoForge 21.1 geometry loaders the project registers; the resources pass rewrites the definitions reaching them. */
    private val legacyGeometry: Neo2612LegacyGeometryResources = Neo2612LegacyGeometryResources(),
    /** The resolved 1.21.1 build modules (the RenderFog memoization evidence pins their versions; the Curios client contract is keyed by them). */
    private val sourceModules: () -> List<com.modporter.platforms.neoforge.ResolvedSourceModule> = { emptyList() },
    /** Library classes the pinned 26.1.2 library no longer ships, replicated from their hash-bound 1.21.1 classes. */
    private val libraryReplicas: Neo2612LibraryReplicas = Neo2612LibraryReplicas(),
    private val targetPonderPinned: Boolean = false,
    private val targetFtbPinned: Boolean = false,
    private val targetComputerDetailsPinned: Boolean = false,
    private val targetXaeroWorldMapPinned: Boolean = false,
    private val targetFlywheelModelsPinned: Boolean = false,
    private val hasCutoutAtlasConsumer: Boolean = false,
    private val targetGeckoLibPinned: Boolean = false,
    private val targetBotaniaPinned: Boolean = false
) : ProjectScopedPass {
    override val name = "NeoForge 26.1.2 API types"
    override val order = 1
    override val registeredRuleIds = setOf(Neo2612LegacyScreenInput.CHARACTER_RULE_ID)
    init { general.bindMixins(mixins) }
    private val delta = loadDelta().also {
        require(it.from == context.source.platform && it.to == context.target.platform && it.targetLoaderVersion == context.target.loaderVersion)
    }
    /** Model-generator replicas a unit inherits from a linked library instead of its own (Neo2612LinkedDatagenTypes). */
    private val linkedDatagen = Neo2612LinkedDatagenTypes { linked?.libraries().orEmpty() }
    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    /** Generated mixins and access widenings exist only with the Java edits that need them. */
    private fun process(project: Path, write: Boolean): PassResult {
        mixins.reset(project)
        widenings.reset(project)
        tags.reset()
        staticFields.reset()
        equipmentAssets?.outputs?.clear()
        cutoutAtlas.request(project, null)
        legacyGeometry.request(project, null)
        val ruleExecution = RuleExecution()
        val result = ruleExecution.recordIn(processBound(project, write, ruleExecution))
        if (result.errorCount != 0) {
            mixins.reset(project); widenings.reset(project); tags.reset(); equipmentAssets?.outputs?.clear(); cutoutAtlas.request(project, null); legacyGeometry.request(project, null)
        }
        return result
    }

    /** Datagen lookup sites the data run does not reach (computed by [Neo2612Datagen.prepare]); an early
     * failure of another contract reports them too, so one family does not hide the other. */
    private fun datagenSoftErrors() = datagen.errors().map { "Cannot prove datagen lookup transport: $it" } +
        datagen.stackTimingErrors().map { "Cannot prove ItemStack construction after item component binding: $it" } +
        datagen.trimErrors().map { "Cannot prove trim material transport: $it" }
    private fun ponderCatnipLibraryTypeMoves(): List<TypeDelta> {
        val resource = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/ponder-catnip-type-relocations.json"))
        val evidence = Json { ignoreUnknownKeys = true }.decodeFromString<ExternalLibraryTypeDelta>(resource.bufferedReader().use { it.readText() })
        require(evidence.schemaVersion == 1 && evidence.sourceModule == Neo2612LibraryApiSurfaces.PONDER_MODULE &&
            "${evidence.sourceModule}:${evidence.targetVersion}" == Neo2612LibraryApiSurfaces.TARGET_PONDER &&
            evidence.targetModules.keys == setOf(evidence.sourceModule, Neo2612LibraryApiSurfaces.CATNIP_MODULE)) {
            "Client-library relocation manifest does not match the selected dependency route"
        }
        val source = sourceModules().filter { it.key == evidence.sourceModule }
        val artifact = source.map { it.file }.distinct().singleOrNull()
        require(artifact != null && source.all { it.version == evidence.sourceVersion } &&
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(artifact))) == evidence.sourceSha256) {
            "Client-library type moves require the exact audited 1.21.1 Ponder artifact"
        }
        require(evidence.types.map { it.from }.distinct().size == evidence.types.size) { "Client-library source bindings overlap" }
        return evidence.types
    }

    private fun libraryTypeMoves(manifest: String, module: String, target: String): List<TypeDelta> {
        val resource = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$manifest"))
        val evidence = Json.decodeFromString<ExternalLibraryTypeDelta>(resource.bufferedReader().use { it.readText() })
        require(evidence.schemaVersion == 1 && evidence.sourceModule == module &&
            evidence.targetModules.keys == setOf(target.substringBeforeLast(':')) &&
            evidence.targetVersion == target.substringAfterLast(':')) {
            "Type relocation manifest $manifest does not match the selected dependency route"
        }
        val source = sourceModules().filter { it.key == module }
        val artifact = source.map { it.file }.distinct().singleOrNull()
        require(artifact != null && source.all { it.version == evidence.sourceVersion } &&
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(artifact))) == evidence.sourceSha256) {
            "Migration of $module requires the audited 1.21.1 source artifact"
        }
        return evidence.types
    }

    private fun legacyPlatformAliases(base: ApiTypes): ApiTypes = base.copy(
        types = base.types + listOf(
            TypeDelta(Neo2612LegacyMinecartFactories.SOURCE_TYPE, Neo2612LegacyMinecartFactories.targetType("@MODID@"),
                "/rules/neoforge1211to2612/LegacyMinecartFactories.java.template",
                "4c5d963ef833dd95bb4a131b275dd691d12cca1bb1bf98fc431c55350765d2a9"),
            // The target PoseStack reuses pushed poses and copies both matrices from the previous entry.
            TypeDelta("dev.engine_room.flywheel.lib.util.RecyclingPoseStack", "com.mojang.blaze3d.vertex.PoseStack",
                "com/mojang/blaze3d/vertex/PoseStack.java",
                "671901688a1871af51561fa908ac40e68f02d60b3b2dc086a30c991195a31c9f")
        )
    )

    private fun renamedType(root: ClassOrInterfaceType, renames: List<TypeRename>): ClassOrInterfaceType {
        val replacement = root.clone()
        val originals = root.findAll(ClassOrInterfaceType::class.java)
        val copies = replacement.findAll(ClassOrInterfaceType::class.java)
        check(originals.size == copies.size) { "Type rename copy differs from its target: $root" }
        // Locate every copy before edits replace any owner scope.
        renames.map { rename ->
            val index = originals.indexOfFirst { it === rename.node }
            check(index >= 0) { "Type rename target left its member type: ${rename.node}" }
            rename to copies[index]
        }.sortedByDescending { it.first.innerDepth }.forEach { (rename, target) -> rename.applyTo(target) }
        return replacement
    }

    private fun projectVariableTypes(originals: List<VariableDeclarator>, copies: List<VariableDeclarator>,
                                     projections: List<VariableTypeProjection>) {
        for (projection in projections) {
            val index = originals.indexOfFirst { it === projection.variable }
            check(index >= 0) { "Shared type projection lost its declarator: ${projection.variable}" }
            copies[index].setType(projection.replacement.clone())
        }
    }

    private fun processBound(project: Path, write: Boolean, ruleExecution: RuleExecution): PassResult {
        gameTestStructures?.required?.clear()
        mixins.reset(project)
        if (!needsSymbols(project, javaRoots(project))) return PassResult(name, emptyList())
        val base = legacyPlatformAliases(this.delta)
        val geckoLib = targetGeckoLibPinned && Neo2612LibraryApiSurfaces.hasModule(sourceModules(), Neo2612GeckoLibControllers.MODULE)
        val botania = targetBotaniaPinned && Neo2612LibraryApiSurfaces.hasModule(sourceModules(), Neo2612LibraryApiSurfaces.BOTANIA_MODULE)
        val linkedRelocated = linked?.relocatedTypes().orEmpty()
        val baseDelta = try {
            val explicitFroms = base.types.map { it.from }.toMutableSet()
            val moves = buildList {
                if (geckoLib) addAll(libraryTypeMoves("geckolib-type-relocations.json",
                    Neo2612GeckoLibControllers.MODULE, Neo2612GeckoLibControllers.TARGET))
                if (botania) addAll(libraryTypeMoves("botania-type-relocations.json",
                    Neo2612LibraryApiSurfaces.BOTANIA_MODULE, Neo2612LibraryApiSurfaces.TARGET_BOTANIA))
            }.toMutableList()
            explicitFroms.addAll(moves.map { it.from })
            for (rel in linkedRelocated) {
                if (explicitFroms.add(rel.from)) moves += TypeDelta(rel.from, rel.to, rel.targetClass, rel.sha256)
            }
            if (moves.isEmpty()) base else base.copy(types = base.types + moves)
        } catch (failure: IllegalArgumentException) {
            return PassResult(name, emptyList(), errors = listOf("Cannot bind library API migration: ${failure.message}"))
        }
        val linkedRelocationMap = linkedRelocated.associate { it.from to it.to }
        val hasPonderSource = Neo2612LibraryApiSurfaces.hasModule(sourceModules(), Neo2612LibraryApiSurfaces.PONDER_MODULE)
        val delta = if (targetPonderPinned && hasPonderSource) try {
            baseDelta.copy(types = baseDelta.types + ponderCatnipLibraryTypeMoves() + TypeDelta(
                "net.createmod.catnip.data.TriState", "net.minecraft.util.TriState",
                "net/minecraft/util/TriState.java", "d1b20f261ebdda3d2be317cb5f59211639a23beaa000056736858e968ab250f2"))
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot bind Ponder/Catnip library type moves: ${failure.message}"))
        } else baseDelta
        val roots = javaRoots(project).map { it.toAbsolutePath().normalize() }.distinct().filter { it.isDirectory() }
        val parser = JavaParser(configuration())
        val targetParser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val updates = linkedMapOf<Path, String>()
        val retirements = linkedSetOf<Path>()
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val commentNotes = mutableListOf<ReportNote>()
        val occlusionNotes = mutableListOf<ReportNote>()
        val sourceUnits = linkedMapOf<Path, Pair<String, com.github.javaparser.ast.CompilationUnit>>()
        val canonicalPrintUnits = mutableSetOf<Path>()
        val boundUnits = mutableListOf<BoundJavaUnit>()
        val patternRenames = IdentityHashMap<com.github.javaparser.ast.expr.Expression, MutableList<TypeRename>>()
        val patternOperandGetters = IdentityHashMap<InstanceOfExpr, String>()
        val patternOperandReplacements = IdentityHashMap<InstanceOfExpr, String>()
        val sharedVariableTypes = IdentityHashMap<com.github.javaparser.ast.expr.VariableDeclarationExpr, MutableList<VariableTypeProjection>>()
        val sharedFieldTypes = IdentityHashMap<FieldDeclaration, MutableList<VariableTypeProjection>>()
        val creationTypeRenames = IdentityHashMap<ObjectCreationExpr, List<TypeRename>>()
        val mainRoots = mainJavaRoots(project).map { it.toAbsolutePath().normalize() }.toSet()
        try {
            // A consumer links the datagen contracts its ported libraries publish (Neo2612LookupCarriers, threaded public members).
            linked?.let { datagen.linkedContracts = it.datagenContracts() }
            // Item data provenance reads the 26.1.2 bytecode of linked library classes a holder extends.
            linked?.let { nbt.libraries = it.libraries() }
            // A unit inheriting a linked library's model-generator replicas needs none of this project's own.
            datagen.linkedGenerators = { unit -> linkedDatagen.owner(unit) != null }
            datagen.libraryContracts = { libraryDatagen.contracts() }
            datagen.libraryFiles = { root -> libraryDatagen.generated(root) }
            libraryDatagen.withhold = { root, member -> renderState.withhold(root, member) }
            Neo2612Resolution.memoized { datagen.prepare(project, parser, types(), mainRoots) }
            // This project's trim materials on vanilla armour icons (Neo2612TrimMaterials#casesMixin, lead decision datagen round 7).
            datagen.trimCasesMixin()?.let { mixins.register(project, it) }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove datagen lookup transport: ${failure.message}"))
        }
        val unitRoots = linkedMapOf<Path, Path>()
        val migrated = migratedNames()
        val methodsByName = delta.methods.filterNot { it.overrides }.groupBy { it.name }
        val fieldsByName = delta.fields.groupBy { it.name }
        val declaredBy = linkedMapOf<String, Path>()
        for (root in roots) for (file in Neo2612SourceSets.javaFiles(root)) {
            // One solver binds every source set: a type declared by two of them has no single owner.
            val relative = root.relativize(file).toString().replace('\\', '/')
            if (isV2612GeneratedPath(relative)) continue
            val before = file.readText()
            if (isMigrated2612GameTestShim(relative, before)) continue
            declaredBy.putIfAbsent(relative, root)?.let { other ->
                errors += "Source sets ${project.relativize(other)} and ${project.relativize(root)} both declare $relative; one shared type solver cannot bind both"
            }
            // Secondary source sets (tests, test mods) take the same textual gate as needsSymbols per file:
            // a file naming no migrated API stays untouched and is left to the target compiler.
            if (root !in mainRoots) {
                val executable = SourceMask.mask(before)
                if (migrated.none { it.containsMatchIn(executable) }) continue
            }
            try {
                val result = parser.parse(before)
                require(result.isSuccessful) { "Cannot bind source syntax: ${result.problems}" }
                // Hash-bound generated-source families need the exact file whose unchanged bytes were parsed here.
                val unit = result.result.orElseThrow().setStorage(file)
                // The lexical range index repeatedly scans large ASTs, such as embedded data corpora, and
                // JavaParser's RecordDeclaration ConcreteSyntaxModel omits TYPE_PARAMETERS (crashing LPP at '<' on edit).
                // Those units keep their original bytes if untouched and use the same verified printer if changed.
                val hasGenericRecord = unit.findAll(com.github.javaparser.ast.body.RecordDeclaration::class.java)
                    .any { it.typeParameters.isNotEmpty() }
                if (before.length >= 1024 * 1024 || hasGenericRecord) canonicalPrintUnits.add(file)
                else LexicalPreservingPrinter.setup(unit)
                sourceUnits[file] = before to unit
                unitRoots[file] = root
            } catch (failure: Exception) {
                errors += "Cannot bind source syntax in $file: ${failure.message}"
            }
        }
        if (errors.isNotEmpty()) return PassResult(name, emptyList(), errors)
        try {
            Neo2612ScrollbarTargetCollisions.verify(sourceUnits.values.map { it.second }, types())
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot preserve scrollbar hook dispatch: ${failure.message}"))
        }
        // The dimension type migration (resources pass) needs the unedited units' proof that no level keeps its own day time.
        if (dimensionTypes != null && dimensionTypes.declared(project).isNotEmpty()) {
            val levelScan = Neo2612LevelInternals(sourceUnits.values.map { it.second }).apply { this.project = project }
            dimensionTypes.levelData(project, levelScan.levelDataProof())
            dimensionTypes.legacyClocks(project, levelScan.legacyClock.clocks(project).associateBy { it.type })
            dimensionTypes.customEffects(project, Neo2612DimensionTypes.scanCustomEffects(sourceUnits.values.map { it.second }))
        }
        val geckoMovement = if (geckoLib) Neo2612GeckoLibMovement.registeredRenderers(sourceUnits.values.map { it.second }) else emptyMap()
        val geckoMovementActors = geckoMovement.values.toSet()
        val geckoPoses = try {
            if (geckoLib) Neo2612GeckoLibPoses(project, sourceUnits.values.map { it.second }) else null
        } catch (failure: IllegalArgumentException) {
            return PassResult(name, emptyList(), errors = listOf("Cannot bind GeckoLib procedural animation: ${failure.message}"))
        }
        val constructorIds = Neo2612ConstructorIdentities(sourceUnits.values.map { it.second }, "com.modporter.generated.${datagen.modId(project)}.v2612.items",
            delta.methods.filter { it.appendArguments.isEmpty() && it.targetScope == null && it.bundleType == null && !it.variadic && it.targetArguments.isEmpty() &&
                it.literalArguments.isEmpty() && it.targetSource == null && it.orderedHelper == null && !it.overrides && it.resultOffset == 0 }
                .groupBy({ Triple(it.owner, it.name, it.parameters.size) }, { it.targetName }).mapValues { it.value.toSet() }, nbt.libraries)
        val unitCodecs = Neo2612UnitCodecs(project)
        val serializers = try { Neo2612SerializerContracts(project, sourceUnits.values.map { it.second }, types()) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove custom serializer registration: ${failure.message}") + datagenSoftErrors())
        }
        // A codec getter read of another artifact's non-final static field holds only if nothing writes it after class
        // initialization: no project source here, and no class of the 26.1.2 runtime closure (Neo2612StaticFieldProofPass).
        val staticWrites = serializers.staticReads.flatMap { field -> Neo2612StaticFieldWrites.sourceWrites(field, sourceUnits.values.map { it.second }) }
        if (staticWrites.isNotEmpty()) return PassResult(name, emptyList(), errors = listOf("Cannot prove custom serializer registration: " +
            "a static field a codec getter reads may be written after class initialization: ${staticWrites.take(8).joinToString("; ")}") + datagenSoftErrors())
        val emptyIngredients = try {
            val blueprint = sourceUnits.values.any { Neo2612LegacyBlueprintIngredients.matches(it.second) }
            Neo2612EmptyIngredients(project, sourceUnits.values.map { it.second }, types(), required = blueprint)
        }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove legacy empty ingredient contracts: ${failure.message}"))
        }
        val recipeOps = Neo2612RecipeOps(project, sourceUnits.values.map { it.second }, types())
        val recipeStacks = Neo2612RecipeStacks(project, sourceUnits.values.map { it.second }, types(), mixins)
        val airLoot = Neo2612AirLoot(project, sourceUnits.values.map { it.second }, types(), sourceModules())
        airLoot.linkedRegistrateBlocks(mixins)
        val entityDrops = Neo2612EntityDrops(project, sourceUnits.values.map { it.second }, types())
        val lootTables = Neo2612LootTables(project, sourceUnits.values.map { it.second }, types(), mixins)
        val effectCallbacks = try { Neo2612EffectCallbacks(project, sourceUnits.values.map { it.second }, types()) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove effect removal callbacks: ${failure.message}"))
        }
        val villagerTrades = runCatching { Neo2612VillagerTrades(project, sourceUnits.values.map { it.second }) }.getOrNull()
        val dynamicVillagerTrades = Neo2612DynamicVillagerTrades(
            enabled = villagerTrades == null || villagerTrades.generated().isEmpty(),
            mixins = mixins,
            markBaseHelperUsed = general::markVillagerTradesUsed
        )
        val containerScreenBackground = Neo2612ContainerScreenBackground(mixins)
        val anvilRepair = Neo2612AnvilRepair(project, sourceUnits.values.map { it.second }, mixins)
        var dynamicPlayerMessages = false
        val tagStrings = Neo2612NbtStrings(project)
        val ownership = try { Neo2612Ownership(project, sourceUnits.values.map { it.second }, types()) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove legacy ownership storage: ${failure.message}"))
        }
        val itemCooldowns = Neo2612ItemCooldowns(project,sourceUnits.values.map{it.second},types(),mixins)
        val itemComponentApply = Neo2612ItemComponentApply(project, types())
        val collapsedEnumAnnotations = try {
            Neo2612CollapsedEnumAnnotations(project, sourceUnits.values.map { it.second }, types())
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot preserve collapsed enum annotation identity: ${failure.message}"))
        }
        val attributeComputations = Neo2612AttributeComputations(project)
        val damageDefaults = try { Neo2612EntityHurtDefaults(sourceUnits.values.map { it.second }, project, mixins) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove inherited entity damage defaults: ${failure.message}"))
        }
        val entityPhysical = try { Neo2612EntityPhysicalContracts(project, sourceUnits.values.map { it.second }, types(), mixins) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove entity physical contracts: ${failure.message}"))
        }
        val mixinResourceRoots = roots.map { it.resolveSibling("resources") }.distinct().filter { it.isDirectory() }
        val detachedMixins = Neo2612DetachedMixinInterfaces(project, sourceUnits.values.map { it.second }, mixins, mixinResourceRoots)
        val mixinTargetContracts = try { Neo2612MixinTargetContracts(project, sourceUnits.values.map { it.second }, types(), mixins, detachedMixins) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove mixin target contracts: ${failure.message}"))
        }
        val entityQueries = Neo2612EntityQueries(project, sourceUnits.values.map { it.second }, types(), mixins)
        val entityLootQueries = try { Neo2612EntityLootQueries(project, sourceUnits.values.map { it.second }, types(), mixins) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove closed entity loot queries: ${failure.message}"))
        }
        val toolDropQueries = try { Neo2612ToolDropQueries(project, sourceUnits.values.map { it.second }, types()) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove closed tool drop queries: ${failure.message}"))
        }
        val toolComponentConstructors = try { Neo2612ToolComponentConstructors(sourceUnits.values.map { it.second }, types()) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove Tool component constructors: ${failure.message}"))
        }
        val brushableBlocks = try { Neo2612BrushableBlocks(project, sourceUnits.values.map { it.second }, types(), mixins) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove legacy brushing: ${failure.message}"))
        }
        val entityTypeTags = try { Neo2612EntityTypeTags(project, sourceUnits.values.map { it.second }, types(), mixins) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove native EntityType holder queries: ${failure.message}"))
        }
        val entityReferences = try { Neo2612EntityReferences(project, sourceUnits.values.map { it.second }, types(), mixins) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove entity reference transport: ${failure.message}"))
        }
        val animalVariants = Neo2612AnimalVariants(project, types(), widenings)
        val soundConstants = Neo2612SoundConstants(project, sourceUnits.values.map { it.second }, types())
        val modFilePacks = try { Neo2612ModFilePacks(project, sourceUnits.values.map { it.second }, types()) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove mod-file pack JarContents transport: ${failure.message}"))
        }
        general.bindModFilePacks(modFilePacks::hasCandidates)
        val notifySounds = try { Neo2612NotifySounds(project, sourceUnits.values.map { it.second }, types()) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove legacy player notification sounds: ${failure.message}"))
        }
        val entityAi = try { Neo2612EntityAiContracts(project, sourceUnits.values.map { it.second }, types(), mixins) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove entity AI contracts: ${failure.message}"))
        }
        val projectileConstructors = try { Neo2612ProjectileConstructors(project, sourceUnits.values.map { it.second }) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove item projectile constructors: ${failure.message}"))
        }
        val clientDamageAmount = Neo2612ClientDamageAmount(project, mixins)
        val damageOverrides = try { Neo2612DamageOverrides(sourceUnits.values.map { it.second }, types(), clientDamageAmount) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove project entity damage hooks: ${failure.message}"))
        }
        val damageCalls = try { Neo2612DamageCalls(sourceUnits.values.map { it.second }, types(), damageOverrides) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove source damage dispatch: ${failure.message}"))
        }
        val mathContracts = try {
            Neo2612MathContracts(project, sourceUnits.map { (file, input) -> input.second to unitRoots.getValue(file) }, types())
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove math parameter-order contracts: ${failure.message}"))
        }
        val entityKill = try { Neo2612EntityKill(sourceUnits.values.map { it.second }, types()) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove source entity kill hooks: ${failure.message}"))
        }
        val actualHurt = try { Neo2612ActualHurt(project, sourceUnits.values.map { it.second }, types(), mixins) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove legacy actuallyHurt transport: ${failure.message}"))
        }
        val bookEnchanting = try { Neo2612BookEnchanting(project, sourceUnits.values.map { it.second }, types(), mixins) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove legacy book enchanting: ${failure.message}"))
        }
        val inventoryTicks = try { Neo2612InventoryTicks(project, sourceUnits.values.map { it.second }, types(), mixins) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove legacy inventory tick transport: ${failure.message}"))
        }
        val specialRecipes = try { Neo2612SpecialRecipeContracts(project, sourceUnits.values.map { it.second }) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove special recipe contracts: ${failure.message}") + datagenSoftErrors())
        }
        val particles = try { Neo2612ParticleContracts(project, sourceUnits.values.map { it.second }, types(), sourceModules) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove particle extraction contracts: ${failure.message}"))
        }
        particles.sceneMixins.forEach { mixins.register(project, it) }
        var guiCalls = false
        // Project call sites for constant-argument proofs; a method reference hides its arguments.
        val callsByName by lazy { sourceUnits.values.flatMap { it.second.findAll(MethodCallExpr::class.java) }.groupBy { it.nameAsString } }
        val projectUnits by lazy { sourceUnits.values.map { it.second } }
        val ownedContainers by lazy { Neo2612OwnedContainers(projectUnits) }
        val clientEventWiring = Neo2612ClientEventWiring(project, projectUnits)
        val uiResources = Neo2612UiResources()
        val clientSends by lazy { Neo2612PayloadContracts.clientOnlySends(callsByName, types()) }
        val fluidStorage = Neo2612FluidStorage(projectUnits)
        val projectDeclaredTypes by lazy { Neo2612LibraryApiSurfaces.projectDeclaredTypes(projectUnits) }
        val clientReflection by lazy { Neo2612ClientBoundaries.ReflectionSites(projectUnits) }
        val methodReferences by lazy { sourceUnits.values.flatMap { it.second.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java) }.map { it.identifier }.toSet() }
        val blockEntityRenderers = try { Neo2612BlockEntityRenderers(project, sourceUnits.values.map { it.second }, types()) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove block entity renderer submission contracts: ${failure.message}"))
        }
        val avatarModelFlow = Neo2612AvatarModelFlow(projectUnits, types())
        val entityMixinContracts = try {
            Neo2612EntityMixinContracts(project, projectUnits, mixins, targetPonderPinned, avatarModelFlow)
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove entity mixin contracts: ${failure.message}"))
        }
        val entityRendering = try { Neo2612EntityRendering(project, projectUnits, types(), mixins,
            sourceModules(), blockEntityRenderers.cameraOrientations, avatarModelFlow.claimedNodes(), avatarModelFlow::ownsPlayerModel,
            linked?.libraries().orEmpty()) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove entity rendering contracts: ${failure.message}"))
        }
        val livingRenderHeads = try { Neo2612LivingRenderHeads(project, sourceUnits.values.map { it.second }, mixins, entityRendering) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove living render HEAD contracts: ${failure.message}"))
        }
        val curioChangeListeners = try { Neo2612CurioChangeListeners(project, sourceUnits.values.map { it.second }, sourceModules()) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove Curios change event listeners: ${failure.message}"))
        }
        val datagenRegistries = try { Neo2612DatagenRegistries(project, sourceUnits.values.map { it.second }) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove source registry datagen lookup: ${failure.message}"))
        }
        val clientFluids = Neo2612ClientFluids()
        clientFluids.prepare(sourceUnits.values.map { it.second })
        try { tags.prepare(sourceUnits.values.map { it.second }, types()) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove tag provider contracts: ${failure.message}"))
        }
        // The linked library rule retypes the mod's ItemColor references only when a linked library declares an item colour
        // table; otherwise the project rule (Neo2612ProjectItemColors) generates the mod's own interface.
        val viewportEvents = Neo2612ViewportEvents(sourceUnits.values.map { it.second }, sourceModules, types = types,
            linkedClientContracts = { linked?.linksItemColors() == true },
            forceItemColors = { visuals?.needsProjectItemColors == true })
        // The 1.21.1 isFoggyAt entry of the current client level's effects, requested by the families that reproduce its readers.
        val dimensionEffects = Neo2612DimensionEffects({ sourceUnits.values.map { it.second } }) { linked?.manifests().orEmpty() }
        dimensionEffects.prepare()
        if (!ClientContracts.isLibrary(project)) clientFluids.linkedFluids = linked?.manifests().orEmpty().mapNotNull { manifest ->
            manifest.fluidTypes?.let { types -> types to requireNotNull(manifest.fluidExtensions) { "Client contract manifest of ${manifest.library} names fluid types without their extensions" } }
        }
        val bakedModels = try {
            Neo2612BakedModels(project, sourceUnits.values.map { it.second }, types(), mixins,
                transportedStaticItemCalls = blockEntityRenderers.transportedStaticItemCalls,
                linkedGenerators = { unit -> linkedDatagen.owner(unit) != null },
                sourceModules = sourceModules, targetPonderPinned = targetPonderPinned)
        }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove legacy baked model contracts: ${failure.message}"))
        }
        val replicas = try { libraryReplicas.plan(project, sourceUnits.values.map { it.second }) }
        catch (failure: IllegalArgumentException) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove library class replicas: ${failure.message}"))
        }
        val fuseBlockRenderers = try { Neo2612FuseBlockEntityRenderers(project, sourceUnits.values.map { it.second }, types()) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove raw-fuse block entity renderer contracts: ${failure.message}"))
        }
        val guiHeartState = try { Neo2612GuiHeartState(project, sourceUnits.values.map { it.second }, types()) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove GUI heart render state: ${failure.message}"))
        }
        val serverCommands = Neo2612ServerCommandContracts(mixins, widenings,
            delta.methods.map { "${it.owner}#${it.name}" }.toSet() + delta.fields.map { "${it.owner}.${it.name}" },
            sourceUnits.values.map { it.second }, gameRuleFunctions)
        val renderContracts = Neo2612RenderContracts(project, sourceUnits.values.map { it.second }, types(), widenings, mixins) { unit ->
            serverCommands.ownsMirrorEffects(unit, types())
        }
        val weatherData = try { Neo2612WeatherData(project, sourceUnits.values.map { it.second }, types(), mixins,
            claimedCall = { general.ownsWeatherCall(it, types()) || serverCommands.legacyLevelData.ownsWeatherSetterCall(it, types()) },
            legacyLevelData = serverCommands.legacyLevelData) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove legacy LevelData weather: ${failure.message}"))
        }
        val renderShapeQueries = Neo2612RenderShapeQueries(project, types(), layers)
        replicas.itemExtensionOwners.forEach(blockEntityRenderers::requireItemExtensions)
        // Blocks whose every variant renders through the legacy geometry bridge draw cutout quads from binarized sprite copies.
        layers.binarizedBlocks = bakedModels.geometryBlocks()
        layers.copyNativeCutoutSprites = bakedModels.usesRegistryBridge
        layers.allowNativeCutoutBinarization = hasCutoutAtlasConsumer
        layers.inheritedAnimated = bakedModels.inheritedAnimated
        layers.entitySceneTransport = blockEntityRenderers.legacyItemModelType != null
        layers.provenEntitySceneBlocks = libraryReplicas.entitySceneBlocks(sourceUnits.values.map { it.second }, bakedModels.inheritedAnimated.keys, replicas.customRendererItems)
        // Item registration names of replica custom-renderer items, read before any source rewrite (resources pass, vanilla builtin/entity parents).
        val customRendererItemNames = libraryReplicas.customRendererHolderNames(sourceUnits.values.map { it.second }, replicas.customRendererItems) + blockEntityRenderers.customRendererItemNames
        val (provenRegisteredItems, provenRegisteredItemsReason) = Neo2612LegacyItemModels.proveRegisteredItemPaths(project, sourceUnits.values.map { it.second })
        val gameTests = try {
            Neo2612GameTests(project, sourceUnits.map { (file, input) -> input.second to unitRoots.getValue(file) }, types(), mixins, gameTestStructures,
                delta.types.filter { it.from != it.to && !it.to.contains("@MODID@") }.associate { it.from to it.to })
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove GameTest registrations: ${failure.message}"))
        }
        val serverInternals = Neo2612ServerInternals(sourceUnits.values.map { it.second }, project, mixins)
        // Server tick listeners keep 1.21.1's full integrated-server tick before any login.
        val startTick = Neo2612IntegratedServerStartTick(project, sourceUnits.values.map { it.second }, mixins)
        val itemHitTransport = Neo2612ItemHitTransport(project, mixins)
        val itemRecipes = try {
            Neo2612ItemRecipeContracts(
                project, sourceUnits.values.map { it.second }, mixins, types(), itemHitTransport,
                useDatagenSafeRemainder = { datagen.handlesDatagenCraftingRemainder(it) }
            ).also { it.prepareDescriptions() }
        }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove item and recipe contracts: ${failure.message}"))
        }
        val itemInterfaces = try { Neo2612ItemInterfaces(project, sourceUnits.values.map { it.second }, mixins) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove legacy item interfaces: ${failure.message}"))
        }
        itemRecipes.ingredientValueLookup = datagen::ingredientValueLookup
        val plainItemHits = try { Neo2612PlainItemHits(project, sourceUnits.values.map { it.second }, types(), mixins, itemHitTransport) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove plain Item hit transport: ${failure.message}"))
        }
        val itemBaseDescriptions = try { Neo2612ItemBaseDescriptions(project, sourceUnits.values.map { it.second }, types(), mixins, itemRecipes::ownsDescription) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove base Item descriptions: ${failure.message}"))
        }
        val legacyTrimModels = try { Neo2612LegacyTrimModels(project, projectUnits, mixins, itemRecipes.materials::registeredItemId) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove legacy armour trim models: ${failure.message}"))
        }
        val legacyTagAppenders = Neo2612LegacyTagAppenders(project, mixins)
        val armour = try { Neo2612ArmorMaterials(project, projectUnits.filter { legacyTrimModels.replacement(it) == null && !legacyTrimModels.retires(it) }, types(), itemRecipes.materials::repairTag, equipmentAssets, mixins,
            registeredItemId = itemRecipes.materials::registeredItemId, trimOwned = datagen::trimOwned) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove armour material contracts: ${failure.message}"))
        }
        if (armour.failures.isNotEmpty()) return PassResult(name, emptyList(), errors = armour.failures.distinct().map { "Cannot prove armour material contracts: $it" })
        // A material with a generated equipment asset has no baby layer: the armour family generates LegacyBabyArmor for it.
        entityRendering.armour(armour.wornMaterials, armour.equipmentAssetFiles, armour.babyArmor)
        // Ported armour hooks and armour-piece/wings mixins read the wearer through the entity family's LegacyArmorWearer.
        val usesElytraWearer = projectUnits.any { u ->
            u.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.client.renderer.entity.layers.ElytraLayer" } &&
                u.findAll(ClassOrInterfaceDeclaration::class.java).any { c -> c.annotations.any { a -> a.nameAsString.endsWith("Mixin") } }
        }
        if (armour.wearerUsed || usesElytraWearer) entityRendering.armorWearer()
        // A layered armour drawing (marker items drawn by a project HumanoidArmorLayer mixin) is the armour family's whole.
        entityRendering.claim(armour.layeredClaims)
        val repairs = Neo2612RepairContracts(project, sourceUnits.values.map { it.second }, mixins)
        val useExits = Neo2612ItemContracts.useExits(sourceUnits.values.map { it.second })
        val (itemProducers, retainedItemProducers) = try {
            Neo2612ItemContracts.producers(projectUnits) to Neo2612ItemContracts.retainedProducers(projectUnits)
        }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove item interaction holder producers: ${failure.message}"))
        }
        val retainedStaticHolders by lazy {
            Neo2612ItemContracts.retainedStaticHolders(projectUnits, types(), itemRecipes.itemUseResults)
        }
        val clientSingletonCaches = Neo2612InputContracts.planClientSingletonCaches(projectUnits, types())
        val blockConstructors = Neo2612BlockConstructors(project, types())
        val containerOpeners = try { Neo2612ContainerOpenersContracts(project, sourceUnits.values.map { it.second }, types()) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove container opener callbacks: ${failure.message}"))
        }
        val blockCallbacks = try { Neo2612BlockCallbacks(project, sourceUnits.values.map { it.second }, types(), mixins, true) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove legacy block callbacks: ${failure.message}"))
        }
        val blockClones = try { Neo2612BlockCloneContracts(project, sourceUnits.values.map { it.second }, types(), mixins) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove block clone item callbacks: ${failure.message}"))
        }
        val lifecycle = try {
            val unitFiles = java.util.IdentityHashMap<com.github.javaparser.ast.CompilationUnit, Path>()
            sourceUnits.forEach { (file, unit) -> unitFiles[unit.second] = file }
            Neo2612BlockLifecycle(project, sourceUnits.values.map { it.second }, types(), mixins, unitFiles)
        }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove block lifecycle contracts: ${failure.message}"))
        }
        val tooltipAppenders = Neo2612TooltipAppenders(project, sourceUnits.values.map { it.second }, types())
        val blockTooltips = try { Neo2612BlockTooltips(project, sourceUnits.values.map { it.second }, types(), mixins, tooltipAppenders) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove block tooltip contracts: ${failure.message}"))
        }
        // HUD layers, the GUI pose with item decorators, and changed screen and widget members (Neo2612GuiContracts).
        val helmetOverlay = Neo2612HelmetOverlay(project, types())
        val gui = Neo2612GuiContracts(project, types(), mixins, targetPonderPinned, sourceModules, targetFtbPinned, sourceUnits.values.map { it.second }) { unit -> sourceUnits.entries.first { it.value.second === unit }.key.let { file ->
            runCatching { project.relativize(file) }.getOrDefault(file).toString().replace('\\', '/') } }
        val guiTint = Neo2612GuiTintContracts(project, sourceUnits.values.map { it.second }, types())
        val commonSetupStacks = Neo2612CommonSetupStacks(project, sourceUnits.values.map { it.second }, types())
        val creativeTabDisplay = Neo2612CreativeTabDisplay(project, types())
        val dynamicItemAttributes = Neo2612DynamicItemAttributes(project, types())
        entityRendering.claim(gui.claimedDispatcherCalls())
        val avatarEntityCapture = Neo2612LegacyAvatarEntityCapture(project, mixins, enabled = true, units = projectUnits)
        val ponderParrot = Neo2612PonderParrotElement(project, sourceModules, targetPonderPinned)
        val dynamicTileRenderer = Neo2612DynamicTileRenderer(project, targetPonderPinned)
        val legacyAddresses = Neo2612LegacyAddresses(project, targetPonderPinned, mixins)
        val legacyMenuSupport = Neo2612LegacyMenuSupport(project, projectUnits, targetPonderPinned, mixins)
        val legacyGuiFinish = Neo2612LegacyGuiFinish(project, units = projectUnits)
        val legacyGuiVisuals = Neo2612LegacyGuiVisuals(project)
        val legacyModelPreviews = Neo2612LegacyModelPreviews(project, targetPonderPinned, mixins)
        val legacyCachedBuffers = Neo2612LegacyCachedBuffers(project, targetPonderPinned)
        val legacyAnimationClock = Neo2612LegacyAnimationClock(project, targetPonderPinned)
        val legacyBufferTransforms = Neo2612LegacyBufferTransforms(project, targetPonderPinned)
        val legacyTintViews = Neo2612LegacyTintViews()
        val legacyModelQueries = Neo2612LegacyModelQueries(project, enabled = true, units = projectUnits)
        val catnipConfigSpec = Neo2612CatnipConfigSpec(project, targetPonderPinned)
        val catnipGoggleText = Neo2612CatnipGoggleText(project, targetPonderPinned)
        val catnipPlacementHelpers = Neo2612CatnipPlacementHelpers(project, targetPonderPinned)
        val catnipServices = Neo2612CatnipServices(targetPonderPinned, sourceModules)
        val computerDetails = Neo2612ComputerDetails(targetComputerDetailsPinned, sourceModules, projectUnits)
        val legacyWorldHooks = Neo2612LegacyWorldHooks(project)
        val legacyBlockParticles = Neo2612LegacyBlockParticles(project, enabled = true, mixins = mixins)
        val legacyBlockEntityVisibility = Neo2612LegacyBlockEntityVisibility(project, enabled = true, mixins = mixins)
        val legacyPersistence = Neo2612LegacyPersistence(project)
        val legacyEntityCallbacks = Neo2612LegacyEntityCallbacks(project)
        val legacyInteractionPackets = Neo2612LegacyInteractionPackets(project, enabled = true, mixins = mixins)
        val legacyFakePlayerFood = Neo2612LegacyFakePlayerFood(project, mixins)
        val legacyEntityHandInteraction = Neo2612LegacyEntityHandInteraction(project, mixins)
        val curiosSlots = Neo2612CuriosSlots(project, enabled = true)
        val legacyStationMarkers = Neo2612LegacyStationMarkers()
        val legacyNeighborOrigins = Neo2612LegacyNeighborOrigins(project, mixins, blockCallbacks.usesOriginMixins)
        val jeiCallbacks = Neo2612JeiCallbacks(enabled = true)
        val legacyScreenInput = Neo2612LegacyScreenInput(enabled = true, project = project, mixins = mixins)
        val characterMatches = linkedMapOf<Path, MutableList<Pair<Node, RuleExecution.Match>>>()
        val legacyRecipeIdentity = Neo2612LegacyRecipeIdentity()
        val legacyCraftingRecipes = Neo2612LegacyCraftingRecipes(project)
        val legacyFluidRecipes = Neo2612LegacyFluidRecipes(project)
        val legacyMinecartFactories = Neo2612LegacyMinecartFactories(project)
        val legacyMinecartRails = Neo2612LegacyMinecartRails(project, mixins)
        val legacyNoShadowFont = Neo2612LegacyNoShadowFont(project, enabled = true, mixins = mixins)
        val legacyClipboard = Neo2612LegacyClipboard(enabled = true)
        val legacyStageListeners = Neo2612LegacyStageListeners(enabled = true, targetPonderPinned = targetPonderPinned)
        val flywheelModels = Neo2612FlywheelModels(project, targetFlywheelModelsPinned)
        val legacyPotionProjectiles = Neo2612LegacyPotionProjectiles()
        val legacyFluidEnvironment = Neo2612LegacyFluidEnvironment()
        val legacyRenderTypes = Neo2612LegacyRenderTypes(project, enabled = true, units = projectUnits)
        val catnipSimpleActions = Neo2612CatnipSimpleActions(project, targetPonderPinned)
        val builderDatagen = Neo2612BuilderDatagen(project, projectUnits, targetPonderPinned, mixins)
        val lightCoords = Neo2612LightCoords(project, types())
        val legacyGlyphs = Neo2612LegacyGlyphs(project, widenings)
        val legacyPackageMotion = Neo2612LegacyPackageMotion(project)
        val legacyDatagenIngredient = Neo2612LegacyDatagenIngredient(project)
        val recipeBook = Neo2612RecipeBookContracts(project, projectUnits)
        val legacyDataAndTags = Neo2612LegacyDataAndTagContracts(project, projectUnits, types(), mixins, detachedMixins)
        val legacyClientExtras = Neo2612LegacyClientExtras(project, projectUnits, types(), mixins, { gui.markQuadsUsed() }, { renderContracts.markShaderUsed() }, { renderContracts.markLightTextureUsed() }, { renderContracts.markVboAndSkyCloudsUsed() })
        val entityWorldContracts = Neo2612EntityWorldContracts(project, projectUnits, types(), mixins)
        recipes.onRecipeCompatUsed = general::markRecipeCompatUsed
        for ((file, input) in sourceUnits) {
                val (before, unit) = input
                try {
                    if (entityRendering.retiresLegacyHatAccessor(unit)) {
                        retirements.add(file)
                        changes += Change(file, 1, "Retire the old hat model accessor", before, "",
                            Confidence.MEDIUM, "neo2612-legacy-hat-layer")
                        continue
                    }
                    if (legacyMenuSupport.retires(unit)) {
                        retirements.add(file)
                        changes += Change(file, 1, "Retire the old panorama renderer bridge", before, "",
                            Confidence.MEDIUM, "neo2612-legacy-menu")
                        continue
                    }
                    if (legacyTrimModels.retires(unit)) {
                        retirements.add(file)
                        changes += Change(file, 1, "Retire the replaced 1.21.1 armour trim model accessor", before, "",
                            Confidence.MEDIUM, Neo2612LegacyTrimModels.REGISTRY_RULE)
                        continue
                    }
                    if (legacyNoShadowFont.retires(unit)) {
                        retirements.add(file)
                        changes += Change(file, 1, "Use the target Font provider directly", before, "",
                            Confidence.MEDIUM, "neo2612-legacy-no-shadow-font")
                        continue
                    }
                    if (renderContracts.retires(unit)) {
                        retirements.add(file)
                        changes += Change(file, 1, "Use the target camera's public frustum methods", before, "",
                            Confidence.MEDIUM, "neo2612-legacy-item-frustum")
                        continue
                    }
                    if (blockColors.retires(project, unit, mixins)) {
                        retirements.add(file)
                        changes += Change(file, 1, "Replace removed BlockColors field accessor with RegisterColorHandlersEvent view", before, "",
                            Confidence.MEDIUM, "neo2612-block-colors-accessor")
                        continue
                    }
                    if (viewportEvents.retiresItemColorsAccessor(project, unit, mixins)) {
                        retirements.add(file)
                        changes += Change(file, 1, "Replace removed ItemColors field accessor with LegacyItemColors entries view", before, "",
                            Confidence.MEDIUM, "neo2612-item-colors-accessor")
                        continue
                    }
                    val gameTestReplacement = gameTests.replacement(unit)
                    val legacyArmPoseReplacement = itemRecipes.legacyArmPoses.replacement(unit)
                    val avatarEntityCaptureReplacement = avatarEntityCapture.replacement(unit, before)
                    val ponderParrotReplacement = ponderParrot.replacement(unit)
                    val dynamicTileReplacement = dynamicTileRenderer.replacement(unit)
                    val legacyAddressReplacement = legacyAddresses.replacement(unit)
                    val legacyMinecartReplacement = legacyMinecartFactories.replacement(unit)
                    val legacyRenderTypesReplacement = legacyRenderTypes.replacement(unit)
                    val reviewedReplacement = gameTestReplacement ?: legacyArmPoseReplacement ?: avatarEntityCaptureReplacement
                        ?: ponderParrotReplacement ?: dynamicTileReplacement ?: legacyAddressReplacement
                        ?: legacyMinecartReplacement ?: legacyRenderTypesReplacement ?: legacyTrimModels.replacement(unit)
                    if (reviewedReplacement != null) {
                        require(targetParser.parse(reviewedReplacement).isSuccessful) { "Invalid reviewed target adapter: $file" }
                        updates[file] = reviewedReplacement
                        changes += Change(file, 1, "Transport reviewed target adapter", before, reviewedReplacement, Confidence.MEDIUM,
                            when {
                                gameTestReplacement != null -> "neo2612-gametest-registry"
                                legacyArmPoseReplacement != null -> Neo2612LegacyArmPoses.RULE
                                avatarEntityCaptureReplacement != null -> Neo2612LegacyAvatarEntityCapture.RULE
                                ponderParrotReplacement != null -> Neo2612PonderParrotElement.RULE
                                dynamicTileReplacement != null -> Neo2612DynamicTileRenderer.RULE
                                legacyAddressReplacement != null -> Neo2612LegacyAddresses.RULE
                                legacyMinecartReplacement != null -> Neo2612LegacyMinecartFactories.RULE
                                legacyRenderTypesReplacement != null -> Neo2612LegacyRenderTypes.RULE
                                else -> Neo2612LegacyTrimModels.REGISTRY_RULE
                            })
                        continue
                    }
                    val actions = mutableListOf<() -> Unit>()
                    val reprintExpressions = mutableListOf<com.github.javaparser.ast.expr.Expression>()
                    val earlyRenderActions = renderContracts.plan(unit, reprintExpressions)
                    actions += earlyRenderActions
                    // Bind the 1.21.1 predicate before changing any GeckoLib type.
                    val geckoLibActions = if (geckoLib) Neo2612GeckoLibControllers.plan(unit, geckoMovementActors) +
                        Neo2612GeckoLibRenderers.plan(unit, geckoMovement) else emptyList()
                    actions += recipeBook.plan(unit, types())
                    val exactCustomModelData = Neo2612ExactCustomModelData.planWithClaims(unit, types(), projectUnits)
                    // Plan the whole-expression families while every source node is still bound, before type deltas claim patterns.
                    val generalActions = general.plan(project, unit, types(), { itemRecipes.replaces(it) || emptyIngredients.ownsCall(it) },
                        reprintExpressions, gui::ownsInventoryCall, projectDeclaredTypes, exactCustomModelData.claimedNodes,
                        claimedLevelDataCall = { serverCommands.legacyLevelData.ownsWeatherSetterCall(it, types()) || serverCommands.legacyClock.ownsLevelDataDayTimeCall(project, it, types()) })
                    val variableTypes = mutableListOf<VariableTypeProjection>()
                    val wildcardTypes = mutableListOf<WildcardTypeProjection>()
                    val mixinUnit = Neo2612EntityRendering.isMixinUnit(unit)
                    // Type references renamed by node replacement, applied deepest-first once every delta has planned:
                    // a replaced type is a reparsed copy, so a rename inside it must already be in place.
                    val typeRenames = mutableListOf<TypeRename>()
                    val typeLoopStart = actions.size
                    // A library's chunk layer declarations and proven constant-factory layer maps are re-declared by their layer contract, not by the type delta.
                    val libraryClaims = library.claims(project, unit) + layers.claims(project, unit, projectUnits, types())
                    val tagAppenderBase = legacyTagAppenders.sourceBase(unit)
                    val datagenOwner = linkedDatagen.owner(unit)
                    // This loop only schedules edits. Discard the index before applying them.
                    val maskedSource by lazy(LazyThreadSafetyMode.NONE) { SourceMask.mask(before) }
                    val typesByName by lazy(LazyThreadSafetyMode.NONE) {
                        unit.findAll(ClassOrInterfaceType::class.java).groupBy { it.nameAsString }
                    }
                    for (specification in delta.types) {
                        if (specification.outsideMixins && mixinUnit) continue
                        if (specification.from == Neo2612AnvilRepair.ANVIL_REPAIR_EVENT && anvilRepair.ownsEvent) continue
                        if (specification.from == Neo2612EntityRendering.HUMANOID_MODEL && entityRendering.ownsNativePoseModel(unit)) continue
                        if (specification.from == Neo2612AvatarModelFlow.PLAYER_MODEL &&
                            avatarModelFlow.ownsPlayerModel(unit)) continue
                        if (!Neo2612LibraryApiSurfaces.isExternalLibraryType(specification.from, projectDeclaredTypes)) continue
                        val simple = specification.from.substringAfterLast('.')
                        val relevant = unit.imports.any { it.nameAsString == specification.from || it.nameAsString == specification.from.substringBeforeLast('.') || it.nameAsString.startsWith(specification.from + ".") ||
                            (it.isAsterisk && !it.isStatic && it.nameAsString == specification.from.substringBeforeLast('.')) } ||
                            maskedSource.contains(specification.from) ||
                            typesByName.containsKey(simple)
                        if (!relevant) continue
                        val rule = modIdTarget(specification, project, datagenOwner, entityRendering.sharedModelBasePackage)
                        if (datagenOwner != null && Neo2612LinkedDatagenTypes.retargets(specification.from, specification.to) &&
                            typesByName.containsKey(simple)) linkedDatagen.requireShipped(datagenOwner, rule.to)
                        val newSimple = rule.to.substringAfterLast('.')
                        val unitCollision = unit.imports.any { !it.isStatic && it.nameAsString.substringAfterLast('.') == newSimple && it.nameAsString !in setOf(rule.to, rule.from) } ||
                            unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == newSimple } ||
                            unit.findAll(TypeParameter::class.java).any { it.nameAsString == newSimple }
                        // A package move keeps the simple name: an explicit source import is rewritten to the target, so
                        // a static receiver naming the source type by its simple name already names the target type.
                        val importedMove = newSimple == simple && !unitCollision &&
                            unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == rule.from }
                        fun needsQualification(node: Node, expression: Boolean = false): Boolean {
                            if (unitCollision) return true
                            // A generated helper is only importable through a renamed single-type import of its source type.
                            if (rule.to.startsWith("com.modporter.generated.") &&
                                unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == rule.from }) return true
                            val scope = JavaParserFactory.getContext(node, types())
                            if (expression && scope.solveSymbol(newSimple).isSolved) return true
                            val existing = scope.solveType(newSimple)
                            return existing.isSolved && existing.correspondingDeclaration.qualifiedName != rule.to
                        }
                        typesByName[simple].orEmpty().forEach typeLoop@{ node ->
                            if (node === tagAppenderBase || libraryClaims.any { it === node } || geckoPoses?.ownsType(node) == true || collapsedEnumAnnotations.ownsNode(node)) return@typeLoop
                            val referenceScope = (node.parentNode.orElse(null) as? com.github.javaparser.ast.expr.TypeExpr)?.let { expression ->
                                (expression.parentNode.orElse(null) as? com.github.javaparser.ast.expr.MethodReferenceExpr)?.takeIf { it.scope === expression }
                            }
                            val scope = JavaParserFactory.getContext(node, types())
                            if (referenceScope != null && node.typeArguments.isEmpty && scope.solveSymbol(node.nameWithScope.substringBefore('.')).isSolved) return@typeLoop
                            val patternTest = node.findAncestor(com.github.javaparser.ast.expr.InstanceOfExpr::class.java).orElse(null)
                                ?.takeIf { test -> test.pattern.isPresent && (test.type === node || test.type.isAncestorOf(node) ||
                                    test.pattern.get().isAncestorOf(node)) }
                            val patternType = patternTest != null
                            if (patternTest != null && (itemRecipes.ownsPattern(patternTest) || general.ownsPattern(patternTest) ||
                                    entityRendering.ownsPattern(patternTest))) return@typeLoop
                            if (patternType) {
                                val memberRoot = generateSequence(node) { current ->
                                    (current.parentNode.orElse(null) as? ClassOrInterfaceType)?.takeIf { it.scope.orElse(null) === current }
                                }.last()
                                if (memberRoot !== node) {
                                    val memberOwner = runCatching { memberRoot.resolve().asReferenceType().qualifiedName }.getOrNull()
                                    // A full nested-type delta owns its scope too (Boat.Status -> AbstractBoat.Status).
                                    if (delta.types.any { it.from == memberOwner }) return@typeLoop
                                }
                            }
                            // InstanceOfExpr and its TypePatternExpr both carry the type. Only identity-preserving package
                            // moves enter this lane; reprint both bound type references after all child actions.
                            val resolved = try {
                                node.resolve()
                            } catch (failure: com.github.javaparser.resolution.UnsolvedSymbolException) {
                                // JLS 6.5.5.2: inherited nested member types (e.g. InvertedLootItemCondition.Builder
                                // inherited from LootItemCondition.Builder) are missed by JavaParser's direct lookup.
                                val inherited = node.scope.orElse(null)?.let { ownerNode ->
                                    runCatching {
                                        val ownerDecl = ownerNode.resolve().asReferenceType().typeDeclaration.orElse(null)
                                        ownerDecl?.allAncestors?.firstNotNullOfOrNull { ancestor ->
                                            ancestor.typeDeclaration.orElse(null)?.internalTypes()?.firstOrNull { it.name == node.nameAsString }
                                        }?.let { com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl(it) }
                                    }.getOrNull()
                                }
                                inherited ?: throw failure
                            }
                            if (resolved.isReferenceType && resolved.asReferenceType().qualifiedName == rule.from) {
                                if (rule.from == rule.to && rule.dropTypeArguments && node.typeArguments.isEmpty) return@typeLoop
                                if (patternType) {
                                    require(entityRendering.retargetsPattern(test = requireNotNull(patternTest)) ||
                                        newSimple == simple && rule.targetTypeArguments.isEmpty() && !rule.to.startsWith("com.modporter.generated.")) {
                                        "A renamed or specialized pattern type needs a separate runtime identity contract: $node"
                                    }
                                    val test = requireNotNull(patternTest)
                                    if (reprintExpressions.none { it === test }) reprintExpressions += test
                                    val qualified = node.scope.isPresent || needsQualification(node)
                                    // JavaParser's lexical observer cannot mutate the duplicated pattern types. Keep the
                                    // original tree until every child action is done, then rename both types on its reprint.
                                    patternRenames.getOrPut(test) { mutableListOf() } += TypeRename(node, newSimple,
                                        if (qualified) rule.to.substringBeforeLast('.') else null, null, rule.dropTypeArguments)
                                    return@typeLoop
                                }
                                // A kept member type stays the 26.1.2 member of the unchanged owner, named by its qualified name.
                                // The printer observes the replacement of the member type, not of its owner scope inside it.
                                val member = node.parentNode.orElse(null) as? ClassOrInterfaceType
                                val kept = member != null && member.scope.orElse(null) === node && member.nameAsString in rule.keepNested
                                val renameNode = if (kept) member!! else node
                                val renamed = if (kept) member!!.nameAsString else newSimple
                                val targetPackage = if (kept) rule.from else rule.to.substringBeforeLast('.')
                                if (!kept && rule.targetTypeArguments.isNotEmpty()) {
                                    val parent = node.parentNode.orElse(null)
                                    val valueClass = rule.propertyValueClass
                                    if (valueClass != null) {
                                        val test = propertyIdentity.instanceTest(project, node, valueClass)
                                        if (test != null) { actions += test; return@typeLoop }
                                    }
                                    val dominatedCast = valueClass != null && propertyIdentity.dominatedCast(node, rule.from)
                                    val identityTypes = listOf(
                                        node.findAncestor(com.github.javaparser.ast.expr.ClassExpr::class.java).orElse(null)?.type,
                                        node.findAncestor(com.github.javaparser.ast.expr.CastExpr::class.java).orElse(null)?.takeUnless { dominatedCast }?.type,
                                        node.findAncestor(com.github.javaparser.ast.expr.InstanceOfExpr::class.java).orElse(null)?.type)
                                    require(parent !is com.github.javaparser.ast.expr.ClassExpr &&
                                        (parent !is com.github.javaparser.ast.expr.CastExpr || dominatedCast) &&
                                        parent !is com.github.javaparser.ast.expr.TypePatternExpr &&
                                        parent !is com.github.javaparser.ast.expr.InstanceOfExpr &&
                                        parent !is com.github.javaparser.ast.expr.ObjectCreationExpr &&
                                        !(parent is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration && parent.extendedTypes.any { it === node }) &&
                                        identityTypes.filterNotNull().none { type -> type.findAll(ClassOrInterfaceType::class.java).any { it === node } }) {
                                        "Specialized property runtime identity needs a separate target contract: $node"
                                    }
                                    require(referenceScope?.identifier !in setOf("new", "create")) {
                                        "Specialized property factory references need explicit argument transport: $referenceScope"
                                    }
                                }
                                val genericArguments = if (kept || rule.targetTypeArguments.isEmpty()) null else targetArguments(rule,
                                    node.typeArguments.orElseGet { com.github.javaparser.ast.NodeList() }.map { projectTypeArgument(it, project, datagenOwner, entityRendering.sharedModelBasePackage) })
                                val qualified = kept || node.scope.isPresent || needsQualification(node, expression = referenceScope != null)
                                if (referenceScope != null && qualified) require(!scope.solveSymbol(targetPackage.substringBefore('.')).isSolved) {
                                    "Method reference target package is shadowed by a value: $referenceScope"
                                }
                                // A creation type that gains a scope is not always observed by the lexical printer either.
                                // That includes a renamed scope or type argument inside the created type (new ResourceLocation.Serializer()).
                                node.findAncestor(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).orElse(null)
                                    ?.takeIf { creation -> creation.type.findAll(ClassOrInterfaceType::class.java).any { it === node } }
                                    ?.let { reprintExpressions += it }
                                node.findAncestor(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).ifPresent { reprintExpressions += it }
                                // Nor is a class literal's type (@Mixin(value = Villager.class), addListener(GatherDataEvent.Client.class, ...)).
                                node.findAncestor(com.github.javaparser.ast.expr.ClassExpr::class.java).orElse(null)
                                    ?.takeIf { literal -> literal.type.findAll(ClassOrInterfaceType::class.java).any { it === node } }
                                    ?.takeIf { literal -> reprintExpressions.none { it === literal } }
                                    ?.let { reprintExpressions += it }
                                val variable = node.findAncestor(VariableDeclarator::class.java).orElse(null)
                                    ?.takeIf { owner -> owner.type.findAll(ClassOrInterfaceType::class.java).any { it === node } }
                                val replacedResult = variable?.let { serializers.replacedHolderResult(it) }
                                if (replacedResult != null) {
                                    // The serializer contract replaces this registered holder's result type argument as a whole.
                                    require(replacedResult.findAll(ClassOrInterfaceType::class.java).any { it === node }) {
                                        "Renamed type outside a replaced serializer holder result: $variable"
                                    }
                                } else if (variable != null) {
                                    // VariableDeclarator types may be lexical phantom nodes shared by a field.
                                    // Replace the owning type so the printer receives a real TYPE transition.
                                    val projection = variableTypes.firstOrNull { it.variable === variable } ?: run {
                                        val copy = variable.type.clone()
                                        val references = IdentityHashMap<ClassOrInterfaceType, ClassOrInterfaceType>()
                                        variable.type.findAll(ClassOrInterfaceType::class.java)
                                            .zip(copy.findAll(ClassOrInterfaceType::class.java)).forEach { (original, cloned) -> references[original] = cloned }
                                        VariableTypeProjection(variable, copy, references).also { variableTypes += it }
                                    }
                                    val target = requireNotNull(projection.references[renameNode])
                                    target.setName(renamed)
                                    if (qualified) target.setScope(StaticJavaParser.parseClassOrInterfaceType(targetPackage))
                                    if (!kept && rule.dropTypeArguments) target.removeTypeArguments()
                                    else if (genericArguments != null) target.setTypeArguments(genericArguments)
                                } else if (node.findAncestor(com.github.javaparser.ast.type.WildcardType::class.java).isPresent) {
                                    // The lexical printer drops replacements inside wildcard bounds.
                                    // Project the outermost owning type, then replace it as a whole.
                                    var outer: Type = node
                                    while (outer.parentNode.orElse(null).let { it is Type && it !is TypeParameter }) outer = outer.parentNode.get() as Type
                                    val owner = outer
                                    val projection = wildcardTypes.firstOrNull { it.owner === owner } ?: run {
                                        val copy = owner.clone()
                                        val references = IdentityHashMap<ClassOrInterfaceType, ClassOrInterfaceType>()
                                        owner.findAll(ClassOrInterfaceType::class.java)
                                            .zip(copy.findAll(ClassOrInterfaceType::class.java)).forEach { (original, cloned) -> references[original] = cloned }
                                        WildcardTypeProjection(owner, copy, references).also { wildcardTypes += it }
                                    }
                                    val target = requireNotNull(projection.references[renameNode])
                                    target.setName(renamed)
                                    if (qualified) target.setScope(StaticJavaParser.parseClassOrInterfaceType(targetPackage))
                                    if (!kept && rule.dropTypeArguments) target.removeTypeArguments()
                                    else if (genericArguments != null) target.setTypeArguments(genericArguments)
                                } else {
                                    typeRenames += TypeRename(renameNode, renamed, if (qualified) targetPackage else null, genericArguments, !kept && rule.dropTypeArguments)
                                    // The lexical printer never observes a replaced array creation element type (`new T[] {...}`): reprint the creation.
                                    (renameNode.parentNode.orElse(null) as? com.github.javaparser.ast.expr.ArrayCreationExpr)
                                        ?.takeIf { it.elementType === renameNode }?.let { reprintExpressions += it }
                                }
                            }
                        }
                        unit.findAll(NameExpr::class.java).filter { it.nameAsString == simple }.forEach { node ->
                            if (collapsedEnumAnnotations.ownsNode(node)) return@forEach
                            // A same-spelling explicit import already transports bare type qualifiers. No lookup of
                            // unrelated value patterns in a switch or lambda is needed to keep that spelling.
                            if (importedMove && rule.keepNested.isEmpty()) return@forEach
                            val scope = JavaParserFactory.getContext(node, types())
                            if (!scope.solveSymbol(simple).isSolved) {
                                val resolved = scope.solveType(simple)
                                if (resolved.isSolved && resolved.correspondingDeclaration.isReferenceType &&
                                    resolved.correspondingDeclaration.asReferenceType().qualifiedName == rule.from &&
                                    !(importedMove && !scope.solveSymbol(newSimple).isSolved)) {
                                    val qualified = needsQualification(node, expression = true)
                                    val keptMember = (node.parentNode.orElse(null) as? FieldAccessExpr)
                                        ?.takeIf { it.scope === node && it.nameAsString in rule.keepNested }
                                    actions += {
                                        if (keptMember != null) node.replace(StaticJavaParser.parseExpression(rule.from))
                                        else if (qualified) node.replace(StaticJavaParser.parseExpression(rule.to))
                                        else node.setName(newSimple)
                                    }
                                }
                            }
                        }
                        unit.findAll(FieldAccessExpr::class.java).filter { it.toString() == rule.from &&
                            !collapsedEnumAnnotations.ownsNode(it) &&
                            (it.parentNode.orElse(null) as? FieldAccessExpr)?.takeIf { owner -> owner.scope === it }?.nameAsString !in rule.keepNested }.forEach { node ->
                            val scope = JavaParserFactory.getContext(node, types())
                            if (!scope.solveSymbol(rule.from.substringBefore('.')).isSolved) {
                                val resolved = scope.solveType(rule.from)
                                if (resolved.isSolved && resolved.correspondingDeclaration.isReferenceType &&
                                    resolved.correspondingDeclaration.asReferenceType().qualifiedName == rule.from) {
                                    actions += { node.replace(StaticJavaParser.parseExpression(rule.to)) }
                                }
                            }
                        }
                        unit.imports.filter { it.nameAsString == rule.from || (it.isStatic && it.nameAsString.startsWith(rule.from + ".") &&
                            it.nameAsString.removePrefix(rule.from + ".").substringBefore('.') !in rule.keepNested) }
                            .forEach { imported ->
                                if (collapsedEnumAnnotations.ownsImport(unit, imported)) return@forEach
                                val replacement = rule.to + imported.nameAsString.removePrefix(rule.from)
                                actions += {
                                    val alreadyImported = unit.imports.any { it !== imported && it.nameAsString == replacement &&
                                        it.isStatic == imported.isStatic && it.isAsterisk == imported.isAsterisk }
                                    if ((unitCollision && !imported.isStatic) || alreadyImported) imported.remove()
                                    else imported.setName(replacement)
                                }
                            }
                    }
                    // A reference inside a projected wildcard owner is renamed in that owner's copy, which replaces the
                    // owner whole; the others replace their own node, deepest first, before the other type contracts run.
                    val ownRenames = typeRenames.filter { rename ->
                        val projection = wildcardTypes.firstOrNull { it.owner === rename.node || it.owner.isAncestorOf(rename.node) }
                            ?: return@filter true
                        rename.applyTo(requireNotNull(projection.references[rename.node]))
                        false
                    }
                    // Renames sharing a replacement root (an owner scope and its member type) apply to one copy of it.
                    val renameRoots = IdentityHashMap<ClassOrInterfaceType, MutableList<TypeRename>>()
                    ownRenames.forEach { rename -> renameRoots.getOrPut(rename.root) { mutableListOf() } += rename }
                    val renamedReferences = mutableListOf<() -> Unit>()
                    for ((root, renames) in renameRoots.entries.sortedByDescending { it.value.first().depth }) {
                        val creation = (root.parentNode.orElse(null) as? ObjectCreationExpr)?.takeIf {
                            it.type === root && (renames.any { r -> r.dropsTypeArguments } || (root.scope.isPresent &&
                                (root.typeArguments.map { arguments -> arguments.isEmpty() }.orElse(false) ||
                                    root.nameAsString == "Compartment" && root.scope.orElseThrow().nameAsString == "SuperByteBufferCache")))
                        }
                        if (creation != null) {
                            creationTypeRenames[creation] = renames
                            if (reprintExpressions.none { it === creation }) reprintExpressions += creation
                            continue
                        }
                        renamedReferences += {
                            check(root.findCompilationUnit().orElse(null) === unit) {
                                "Type rename target left the unit before its replacement: $root"
                            }
                            // Clones retain lexical token data. Reparse the changed type before attaching it.
                            check(root.replace(StaticJavaParser.parseClassOrInterfaceType(renamedType(root, renames).toString()))) {
                                "Type rename target cannot be replaced: $root"
                            }
                        }
                    }
                    actions.addAll(typeLoopStart, renamedReferences)
                    val scopedHelmet = helmetOverlay.plan(unit)
                    scopedHelmet?.let { actions += it.apply }
                    val inputPlan = legacyScreenInput.plan(unit, types()) { node ->
                        characterMatches.getOrPut(file) { mutableListOf() } += node to ruleExecution.match(
                            Neo2612LegacyScreenInput.CHARACTER_RULE_ID, file, node.range.orElse(null)?.begin?.line ?: 1)
                    }
                    for (call in unit.findAll(MethodCallExpr::class.java)) {
                        if (scopedHelmet?.consumed?.any { it === call } == true) continue
                        if (call in inputPlan.calls) continue
                        val possible = methodsByName[call.nameAsString].orEmpty().filter {
                            if (it.variadic) call.arguments.size >= it.parameters.size - 1 else it.parameters.size == call.arguments.size }
                        if (possible.isEmpty()) continue
                        // The item contracts replace this call as a whole (a cooking recipe's getIngredients().get(0)).
                        if (itemRecipes.replaces(call)) continue
                        // A call that cannot be any candidate owner's method needs no resolution to be left alone.
                        val resolved = try { Neo2612Resolution.method(call, types()) } catch (failure: RuntimeException) {
                            if (Neo2612Resolution.excludesRegistryGet(call, possible.map { it.owner to it.parameters }, types()) ||
                                Neo2612Resolution.excludesPrimitiveResultAsScope(call, possible.map { Triple(it.owner, it.name, it.parameters) }, types()) ||
                                Neo2612Resolution.cannotBeOwnedBy(call, possible.map { it.owner }.toSet(), types())) continue else throw failure
                        }
                        val owner = resolved.declaringType().qualifiedName
                        val parameters = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
                        val method = possible.singleOrNull { it.owner == owner && it.parameters == parameters } ?: continue
                        val placeholder = Regex("@(\\d+)@")
                        if (method.targetArguments.isNotEmpty()) {
                            val order = method.targetArguments.flatMap { template -> placeholder.findAll(template).map { it.groupValues[1].toInt() }.toList() }
                            for ((index, literal) in method.literalArguments) {
                                val value = constantArgument(call.getArgument(index), callsByName, methodReferences, 0)
                                require(value != null && (value == literal.toDouble() ||
                                    allowsNegativeBlitOffset(call, method.owner, literal, value, callsByName, methodReferences, types()))) {
                                    "Source argument ${index + 1} has no target equivalent unless it is the literal $literal: $call"
                                }
                            }
                            require(call.arguments.indices.all { it in order || it in method.literalArguments } && order.distinct().size == order.size) {
                                "Argument template drops or repeats an unbound source argument: ${method.owner}.${method.name}"
                            }
                            if (order != order.sorted() && !order.all { effectFree(call.getArgument(it)) }) {
                                // Effects keep their source order when the call goes through a generated
                                // helper that takes the receiver and the bound source arguments in order.
                                require(method.orderedHelper != null && call.scope.isPresent && !call.scope.get().isSuperExpr) {
                                    "Reordered API arguments have evaluation effects that need a separate rule: $call"
                                }
                                val helper = "com.modporter.generated.${datagen.modId(project)}.v2612.client.gui.LegacyGuiCalls"
                                guiCalls = true
                                actions += {
                                    val receiver = call.scope.orElseThrow()
                                    val ordered = call.arguments.filterIndexed { index, _ -> index !in method.literalArguments }
                                    val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), method.orderedHelper)
                                    call.replace(replacement)
                                    replacement.addArgument(receiver)
                                    ordered.forEach { replacement.addArgument(it) }
                                }
                                continue
                            }
                        }
                        if (method.targetScope != null) {
                            require(resolved.isStatic) { "API scope replacement requires a static source method: $call" }
                            call.scope.ifPresent { scope ->
                                val scopeText = scope.toString()
                                val isSubtypeStaticType = (scope is NameExpr || scope is FieldAccessExpr) && runCatching {
                                    val ctx = JavaParserFactory.getContext(scope, types())
                                    !ctx.solveSymbol(scopeText.substringBefore('.')).isSolved &&
                                        ctx.solveType(scopeText).let { solved ->
                                            solved.isSolved && (solved.correspondingDeclaration.qualifiedName == method.owner ||
                                                solved.correspondingDeclaration.asReferenceType().allAncestors.any { it.qualifiedName == method.owner })
                                        }
                                }.getOrDefault(false)
                                require(scopeText == method.owner || scopeText == method.owner.substringAfterLast('.') || isSubtypeStaticType) {
                                    "Static API receiver has evaluation effects that need a separate rule: $call"
                                }
                            }
                        }
                        actions += {
                            call.setName(method.targetName)
                            method.targetScope?.let { call.setScope(StaticJavaParser.parseExpression(it)) }
                            method.bundleType?.let { type ->
                                val bundle = com.github.javaparser.ast.expr.ObjectCreationExpr()
                                    .setType(StaticJavaParser.parseClassOrInterfaceType(type))
                                call.arguments.forEach { bundle.addArgument(it.clone()) }
                                method.bundleExtraArguments.forEach { bundle.addArgument(StaticJavaParser.parseExpression(it)) }
                                call.setArguments(com.github.javaparser.ast.NodeList(bundle))
                            }
                            method.appendArguments.forEach { call.addArgument(StaticJavaParser.parseExpression(it)) }
                            if (method.targetArguments.isNotEmpty()) {
                                // Move the source argument nodes so later contracts still reach them.
                                val sources = call.arguments.toList()
                                val targets = method.targetArguments.map { template ->
                                    val single = placeholder.matchEntire(template)
                                    if (single != null) sources[single.groupValues[1].toInt()] else {
                                        val parsed = StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>(
                                            placeholder.replace(template) { "modporterSourceArgument${it.groupValues[1]}" })
                                        parsed.findAll(NameExpr::class.java).filter { it.nameAsString.startsWith("modporterSourceArgument") }.forEach { name ->
                                            name.replace(com.github.javaparser.ast.expr.EnclosedExpr(sources[name.nameAsString.removePrefix("modporterSourceArgument").toInt()]))
                                        }
                                        parsed
                                    }
                                }
                                call.setArguments(com.github.javaparser.ast.NodeList(targets))
                            }
                        }
                    }
                    // A type-scoped reference to a moved static method binds the same target overload when every
                    // static overload of that name has one argument-preserving target (RenderType::entityTranslucent).
                    for (reference in unit.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java)) {
                        val scope = reference.scope as? com.github.javaparser.ast.expr.TypeExpr ?: continue
                        if (methodsByName[reference.identifier].orEmpty().none { it.targetScope != null }) continue
                        val owner = runCatching { Neo2612Resolution.referenceScope(scope, types()) }.getOrNull()
                            ?.takeIf { it.isReferenceType }?.asReferenceType() ?: continue
                        val matching = methodsByName[reference.identifier].orEmpty().filter { it.owner == owner.qualifiedName }
                        if (matching.none { it.targetScope != null }) continue
                        val overloads = owner.typeDeclaration.orElseThrow().allMethods.filter { it.name == reference.identifier && it.declaration.isStatic }
                            .map { method -> (0 until method.noParams).map { method.declaration.getParam(it).type.describe() } }
                        val target = matching.map { it.targetScope to it.targetName }.distinct().singleOrNull()
                        // A target scope that is an expression would be evaluated once, when the reference is created.
                        require(target?.first?.matches(Regex("[A-Za-z_$][\\w$]*(\\.[A-Za-z_$][\\w$]*)*")) == true &&
                            overloads.isNotEmpty() && overloads.all { signature -> matching.any { it.parameters == signature } } &&
                            matching.all { it.appendArguments.isEmpty() && it.bundleType == null && it.targetArguments.isEmpty() && !it.variadic && it.resultOffset == 0 }) {
                            "Static API method reference has no single argument-preserving target for every overload: $reference"
                        }
                        val replacement = StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.MethodReferenceExpr>("${target!!.first}::${target.second}")
                        actions += { reference.replace(replacement) }
                        reprintExpressions += replacement
                    }
                    for (field in unit.findAll(FieldAccessExpr::class.java)) {
                        val candidates = fieldsByName[field.nameAsString].orEmpty()
                        if (candidates.isEmpty()) continue
                        val parentFa = field.parentNode.orElse(null) as? FieldAccessExpr
                        if (parentFa != null && parentFa.scope === field &&
                            runCatching { JavaParserFactory.getContext(field, types()).solveType(parentFa.toString()).isSolved }.getOrDefault(false)
                        ) continue
                        val resolved = Neo2612Resolution.field(field, types())
                        if (!resolved.isField) continue
                        val contract = candidates.singleOrNull { it.owner == resolved.asField().declaringType().qualifiedName } ?: continue
                        require((contract.getter == null) != (contract.targetName == null)) { "Field delta needs exactly one of getter and targetName: ${contract.owner}.${contract.name}" }
                        if (contract.getter != null) {
                            val test = field.parentNode.orElse(null) as? InstanceOfExpr
                            if (test != null && test.pattern.isPresent && test.expression === field) {
                                // Editing the operand under lexical observation loses the pattern's binding token.
                                patternOperandGetters[test] = contract.getter
                                if (reprintExpressions.none { it === test }) reprintExpressions += test
                            } else actions += {
                                val receiver = field.scope
                                val getter = MethodCallExpr(contract.getter)
                                check(field.replace(getter)) { "Field getter replacement lost its source receiver: $field" }
                                getter.setScope(receiver)
                            }
                        } else {
                            // An interface field is implicitly static (JLS 9.3); a source-declared one carries no modifier.
                            val staticField = resolved.asField().isStatic || runCatching { resolved.asField().declaringType().isInterface }.getOrDefault(false)
                            require(staticField && contract.targetSource != null && contract.targetSourceSha256 != null && contract.evidence != null) {
                                "Static field rename needs a static source field and 26.1.2 evidence: ${contract.owner}.${contract.name}"
                            }
                            if (contract.targetOwner != null) {
                                // A moved static field: the access names its new owner. Only a type name receiver evaluates nothing.
                                val scope = field.scope
                                val typeName = (scope is com.github.javaparser.ast.expr.NameExpr || scope is FieldAccessExpr) &&
                                    runCatching { com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory.getContext(scope, types())
                                        .solveType(scope.toString()).isSolved }.getOrDefault(false)
                                require(typeName) { "Moved static field ${contract.owner}.${contract.name} is read through an expression: $field" }
                                actions += { field.replace(StaticJavaParser.parseExpression("${contract.targetOwner}.${contract.targetName}")) }
                            } else actions += { field.setName(contract.targetName!!) }
                        }
                    }
                    // A renamed static field read through a static import has no qualified access to rename.
                    val staticReadImports = mutableSetOf<String>()
                    for (name in unit.findAll(com.github.javaparser.ast.expr.NameExpr::class.java)) {
                        val candidates = fieldsByName[name.nameAsString].orEmpty()
                        if (candidates.isEmpty()) continue
                        val resolved = runCatching { name.resolve() }.getOrNull() ?: continue
                        if (!resolved.isField) continue
                        val owner = resolved.asField().declaringType().qualifiedName
                        val contract = candidates.singleOrNull { it.owner == owner } ?: continue
                        require((contract.getter == null) != (contract.targetName == null)) { "Field delta needs exactly one of getter and targetName: ${contract.owner}.${contract.name}" }
                        // A static field read without a qualifier (a static import, or an inherited static) becomes the
                        // qualified static getter; the single static import of the removed field goes with it.
                        val staticField = resolved.asField().isStatic || runCatching { resolved.asField().declaringType().isInterface }.getOrDefault(false)
                        if (!staticField) continue
                        require(contract.evidence != null) { "Static field getter needs 26.1.2 evidence: ${contract.owner}.${contract.name}" }
                        val parent = name.parentNode.orElse(null)
                        require(!(parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === name) &&
                            !(parent is com.github.javaparser.ast.expr.UnaryExpr)) { "Static field ${contract.owner}.${contract.name} is written: $parent" }
                        staticReadImports += "${contract.owner}.${contract.name}"
                        val replacement = if (contract.targetName != null) {
                            require(contract.targetSource != null && contract.targetSourceSha256 != null) {
                                "Static field rename needs 26.1.2 evidence: ${contract.owner}.${contract.name}"
                            }
                            "${contract.targetOwner ?: owner}.${contract.targetName}"
                        } else "$owner.${contract.getter}()"
                        actions += { name.replace(StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>(replacement)) }
                    }
                    for (imported in unit.imports.filter { it.isStatic && !it.isAsterisk && it.nameAsString in staticReadImports }) {
                        actions += { imported.remove() }
                    }
                    for (projection in variableTypes) {
                        val field = projection.variable.parentNode.orElse(null) as? FieldDeclaration
                        val declaration = projection.variable.parentNode.orElse(null) as? com.github.javaparser.ast.expr.VariableDeclarationExpr
                        if (field != null && field.variables.size > 1) {
                            sharedFieldTypes.getOrPut(field) { mutableListOf() } += projection
                        } else if (declaration != null && declaration.variables.size > 1) {
                            // Several local declarators share the same printed type. Reprint their declaration once.
                            sharedVariableTypes.getOrPut(declaration) { mutableListOf() } += projection
                            if (reprintExpressions.none { it === declaration }) reprintExpressions += declaration
                        } else actions += {
                            check(projection.variable.findCompilationUnit().orElse(null) === unit) {
                                "Type rename target left the unit before its replacement: ${projection.variable}"
                            }
                            projection.variable.setType(projection.replacement)
                        }
                    }
                    wildcardTypes.forEach { projection -> actions += {
                        check(projection.owner.findCompilationUnit().orElse(null) === unit) {
                            "Type rename target left the unit before its replacement: ${projection.owner}"
                        }
                        val parsedReplacement: Type = if (projection.replacement is com.github.javaparser.ast.type.WildcardType) {
                            StaticJavaParser.parseType("X<${projection.replacement}>").asClassOrInterfaceType().typeArguments.get()[0]
                        } else {
                            StaticJavaParser.parseType(projection.replacement.toString())
                        }
                        check(projection.owner.replace(parsedReplacement)) {
                            "Type rename target cannot be replaced: ${projection.owner}"
                        }
                    } }
                    val apiActionCount = actions.size
                    actions += clientSingletonCaches[unit].orEmpty()
                    actions += geckoLibActions
                    actions += geckoPoses?.plan(unit).orEmpty()
                    reprintExpressions += bakedModels.reprints(unit)
                    actions += generalActions
                    if (unit.findFirst(MethodCallExpr::class.java) { it.nameAsString == "playToServer" }.isPresent) {
                        actions += Neo2612PayloadContracts.repairClientSends(unit, clientSends, types())
                    }
                    actions += Neo2612PropertyContracts.plan(unit, types())
                    actions += exactCustomModelData.actions
                    actions += Neo2612ServerPlayerShoulders.plan(unit, types())
                    actions += Neo2612BlockInteractionContracts.plan(unit, types())
                    actions += Neo2612Registrations.plan(unit, constructorIds, types(), projectUnits)
                    actions += Neo2612LibraryFactoryIdentities.plan(unit)
                    actions += Neo2612LibraryLifecycleStacks.plan(project, unit)
                    actions += commonSetupStacks.plan(unit)
                    actions += creativeTabDisplay.plan(unit)
                    actions += dynamicItemAttributes.plan(unit)
                    actions += Neo2612ScreenContracts.plan(unit, inputPlan.handlers)
                    actions += inputPlan.actions
                    actions += screens.plan(project, unit)
                    actions += guiTint.plan(unit, guiHeartState::ownsRenderState)
                    actions += guiText.plan(project, unit, types(), preserveTintResets = guiTint.tintedProject)
                    actions += renderState.plan(project, unit, projectUnits)
                    actions += mixinTargets.plan(unit)
                    actions += entityMixinContracts.plan(unit)
                    actions += avatarModelFlow.plan(unit)
                    withheld?.let { actions += it.plan(unit) }
                    actions += blockEntityRenderers.plan(unit)
                    reprintExpressions += blockEntityRenderers.reprints(unit)
                    actions += fuseBlockRenderers.plan(unit)
                    // The hat layer and stock keeper preview copy their draw bodies. Bind their buffer
                    // operations before those copies so the removed Catnip calls cannot survive in them.
                    actions += legacyCachedBuffers.plan(unit, types())
                    actions += legacyBufferTransforms.plan(unit, types())
                    actions += entityRendering.plan(unit)
                    for ((test, replacementText) in entityRendering.patternOperandRewrites(unit)) {
                        patternOperandReplacements[test] = replacementText
                        if (reprintExpressions.none { it === test }) reprintExpressions += test
                    }
                    actions += livingRenderHeads.plan(unit)
                    actions += curioChangeListeners.plan(unit)
                    actions += bakedModels.plan(unit)
                    actions += clientFluids.plan(project, unit, legacyFluidEnvironment.usesCylindricalFog(unit))
                    reprintExpressions += clientFluids.reprints(unit)
                    actions += viewportEvents.plan(project, unit)
                    actions += lightCoords.plan(unit, reprintExpressions)
                    actions += Neo2612InputContracts.plan(unit, types())
                    actions += Neo2612InputContracts.planKeyCategories(project, unit)
                    actions += Neo2612PlayerContracts.plan(project, unit, types()) { dynamicPlayerMessages = true }
                    actions += gui.plan(unit)
                    actions += Neo2612ButtonContracts.plan(unit, types())
                    actions += clientEventWiring.plan(unit)
                    actions += Neo2612SelectionListContracts.plan(unit)
                    actions += Neo2612WindowRedirect.plan(unit)
                    actions += uiResources.plan(project, unit, types())
                    actions += legacyStageListeners.plan(unit)
                    actions += flywheelModels.plan(unit)
                    actions += Neo2612XaeroWorldMap.plan(unit, targetXaeroWorldMapPinned)
                    actions += jeiCallbacks.plan(unit)
                    actions += legacyMenuSupport.plan(unit)
                    actions += legacyMenuSupport.planUnretiredPanoramaMixin(unit)
                    actions += legacyGuiFinish.plan(unit)
                    actions += legacyGuiVisuals.plan(unit)
                    actions += legacyModelPreviews.plan(unit)
                    actions += builderDatagen.plan(unit)
                    actions += legacyAnimationClock.plan(unit, types())
                    actions += legacyGlyphs.plan(unit)
                    actions += legacyPackageMotion.plan(unit)
                    actions += spawnEggs.plan(project, unit, visuals)
                    spawnEggs.observeLibraryUse(project, unit, types())
                    actions += inventories.plan(project, unit, types(), mixins)
                    actions += inventoryTicks.plan(unit)
                    actions += entityDrops.plan(unit)
                    actions += lootTables.plan(unit)
                    actions += effectCallbacks.plan(unit)
                    actions += ownership.plan(unit)
                    actions += containerOpeners.plan(unit)
                    reprintExpressions += containerOpeners.reprints(unit)
                    actions += blockCallbacks.plan(unit)
                    actions += blockClones.plan(unit)
                    actions += villagerTrades?.plan(unit).orEmpty()
                    actions += dynamicVillagerTrades.plan(project, unit)
                    actions += containerScreenBackground.plan(project, unit)
                    actions += anvilRepair.plan(project, unit)
                    actions += tagStrings.plan(unit,types())
                    actions += itemCooldowns.plan(unit)
                    actions += itemComponentApply.plan(unit)
                    actions += collapsedEnumAnnotations.plan(unit, reprintExpressions)
                    actions += attributeComputations.plan(unit,types())
                    actions += damageDefaults.plan(unit)
                    actions += entityPhysical.plan(unit)
                    actions += mixinTargetContracts.plan(unit)
                    actions += entityQueries.plan(unit) { geckoPoses?.ownsEntityRead(it) == true }
                    actions += entityLootQueries.plan(unit)
                    actions += toolDropQueries.plan(unit)
                    actions += toolComponentConstructors.plan(unit)
                    actions += brushableBlocks.plan(unit)
                    actions += entityTypeTags.plan(unit)
                    actions += entityReferences.plan(unit)
                    actions += animalVariants.plan(unit)
                    actions += soundConstants.plan(unit)
                    actions += modFilePacks.plan(unit)
                    actions += notifySounds.plan(unit)
                    actions += entityAi.plan(unit)
                    actions += damageCalls.plan(unit)
                    actions += mathContracts.plan(unit, reprintExpressions)
                    actions += entityKill.plan(unit)
                    actions += actualHurt.plan(unit)
                    actions += bookEnchanting.plan(unit)
                    actions += serverInternals.plan(unit, types())
                    val claimedNeighbor = legacyNeighborOrigins.sender(unit, types())
                    actions += legacyNeighborOrigins.plan(unit, claimedNeighbor)
                    actions += serverCommands.plan(project, unit, types(), claimedNeighbor)
                    actions += repairs.plan(unit)
                    val itemActions = Neo2612ItemContracts.plan(unit, types(), interactions.itemUse(project, unit, types()),
                        itemProducers, retainedItemProducers, useExits, itemRecipes.itemUseResults, tooltipAppenders)
                    actions += itemActions
                    actions += retainedStaticHolders[unit].orEmpty()
                    val recipeActions = recipes.plan(project, unit)
                    actions += recipeActions
                    actions += serializers.plan(unit)
                    actions += unitCodecs.plan(unit, types())
                    actions += specialRecipes.plan(unit)
                    actions += emptyIngredients.plan(unit)
                    actions += recipeOps.plan(unit)
                    actions += recipeStacks.plan(unit)
                    actions += airLoot.plan(unit)
                    actions += particles.plan(unit)
                    actions += itemInterfaces.plan(unit)
                    actions += plainItemHits.plan(unit)
                    actions += itemBaseDescriptions.plan(unit)
                    actions += legacyDataAndTags.planEarly(unit)
                    actions += legacyClientExtras.planEarly(unit)
                    actions += entityWorldContracts.plan(unit)
                    actions += itemRecipes.plan(unit)
                    actions += armour.plan(unit)
                    reprintExpressions += armour.reprints(unit)
                    actions += gameTests.plan(unit, reprintExpressions)
                    actions += libraryDatagen.plan(project, unit, types(), projectUnits, datagen.linkedContracts)
                    actions += datagenRegistries.plan(unit)
                    actions += datagen.plan(project, unit, reprintExpressions)
                    actions += tags.plan(project, unit)
                    actions += legacyTagAppenders.plan(unit, tagAppenderBase)
                    actions += nbt.plan(project, unit, types(), projectUnits)
                    actions += transfers.plan(project, unit, ownedContainers)
                    actions += Neo2612Resolution.memoized {
                        fluidStorage.plan(project, unit, types(), reprintExpressions)
                    }
                    actions += storage.plan(project, unit, reprintExpressions, types())
                    actions += outlines.plan(project, unit)
                    actions += library.plan(project, unit)
                    linked?.let { actions += it.plan(project, unit, visuals, layers, blockColors, types(), units = projectUnits) }
                    actions += renderShapeQueries.plan(unit)
                    actions += layers.plan(project, unit, types(), projectUnits)
                    clientFluids.mixin(project)?.let { mixins.register(project, it) }
                    actions += blockColors.plan(project, unit, types())
                    actions += interactions.plan(project, unit, types()) { collapsedEnumAnnotations.ownsInteractionType(it) }
                    actions += blockEntities.plan(project, unit, types())
                    actions += lifecycle.plan(unit)
                    actions += blockTooltips.plan(unit)
                    actions += Neo2612SolidRender.plan(unit, types(), occlusionNotes, project.relativize(file).toString().replace('\\', '/'), projectUnits)
                    actions += blockConstructors.plan(unit)
                    actions += Neo2612ConstantValues.plan(unit, types())
                    val visualActions = visuals?.plan(project, unit, projectUnits, linked, linkedRelocationMap).orEmpty()
                    actions += visualActions
                    val nativePositionCallback = legacyEntityCallbacks.sourceLerp(unit)
                    actions += Neo2612ClientBoundaries.plan(unit, delta.types.filter { it.from != it.to }.map { it.from }.toSet(),
                        projectUnits, project, clientReflection, armour::layeredClientParameters, armour.layeredClaims,
                        nativePositionCallback ?: legacyGuiFinish.iconBind(unit),
                        typeRenames = delta.types.filter { it.from != it.to && !it.to.contains("@MODID@") }.associate { it.from to it.to })
                    actions += legacyEntityCallbacks.plan(unit, nativePositionCallback)
                    actions += Neo2612LegacyFluidTint.plan(project, unit)
                    actions += Neo2612LegacyPotionUtils.plan(project, unit)
                    actions += weatherData.plan(unit)
                    actions += guiHeartState.plan(unit)
                    actions += legacyDatagenIngredient.plan(unit)
                    actions += legacyTintViews.plan(unit)
                    actions += legacyModelQueries.plan(unit)
                    actions += catnipConfigSpec.plan(unit)
                    actions += catnipGoggleText.plan(unit, types())
                    actions += catnipPlacementHelpers.plan(unit)
                    actions += catnipServices.plan(unit, types(), gui::ownsFluidBox)
                    actions += computerDetails.plan(unit, types())
                    actions += legacyRecipeIdentity.plan(unit)
                    actions += legacyCraftingRecipes.plan(unit)
                    actions += legacyFluidRecipes.plan(unit)
                    actions += legacyMinecartFactories.plan(unit)
                    actions += legacyMinecartRails.plan(unit)
                    actions += legacyNoShadowFont.plan(unit)
                    actions += legacyClipboard.plan(unit)
                    actions += legacyPotionProjectiles.plan(unit)
                    actions += Neo2612LegacyWorldActions.plan(unit)
                    actions += legacyFluidEnvironment.plan(unit)
                    actions += legacyRenderTypes.plan(unit)
                    actions += catnipSimpleActions.plan(unit)
                    actions += legacyWorldHooks.plan(unit, types())
                    actions += legacyInteractionPackets.plan(unit)
                    actions += legacyBlockParticles.plan(unit)
                    actions += legacyBlockEntityVisibility.plan(unit)
                    actions += Neo2612LegacyToolboxStorage.planMenu(unit)
                    actions += legacyPersistence.plan(unit)
                    actions += legacyFakePlayerFood.plan(unit)
                    actions += legacyEntityHandInteraction.plan(unit)
                    actions += curiosSlots.plan(unit)
                    actions += legacyStationMarkers.plan(unit)
                    actions += Neo2612LegacyBlueprintDirection.plan(unit)
                    actions += Neo2612CumulusCubeMap.plan(unit, projectUnits)
                    actions += Neo2612BatchA26ClientAndCompatContracts.planLateOptionalSubscriberIsolation(unit)
                    actions += Neo2612BatchA26ClientAndCompatContracts.planLateDatapackRecordItemStackCodecs(unit, projectUnits)
                    actions += Neo2612BatchA26ClientAndCompatContracts.planLateCustomDataChildMutationWriteback(unit)
                    actions += legacyDataAndTags.planLate(unit)
                    actions += legacyClientExtras.planLate(unit)
                    actions += planLateMixinPackageMoveDescriptors(unit)
                    val semanticTransport = earlyRenderActions.isNotEmpty() || actions.size > apiActionCount
                    boundUnits += BoundJavaUnit(file, before, unit, actions, reprintExpressions,
                        semanticTransport, visualActions.isNotEmpty())
                } catch (failure: Exception) {
                    // A rule's own refusal names its shape; any other failure also names the rule frame it escaped from.
                    // A shared resolution helper's frame is followed by the rule that called it.
                    fun frame(element: StackTraceElement) = "${element.className.substringAfterLast('.')}.${element.methodName}:${element.lineNumber}"
                    val stdlibCollectionFailure = failure is NoSuchElementException ||
                        (failure is IllegalArgumentException && failure.message in setOf(
                            "Collection contains more than one matching element.",
                            "Array contains more than one matching element.",
                            "Sequence contains more than one matching element."
                        ))
                    val origin = if ((failure is IllegalArgumentException || failure is IllegalStateException) && !stdlibCollectionFailure) "" else {
                        val rules = failure.stackTrace.filter { "modporter.rules" in it.className }
                        rules.firstOrNull()?.let { first ->
                            val caller = if (first.className.endsWith(".Neo2612Resolution")) rules.firstOrNull { !it.className.endsWith(".Neo2612Resolution") } else null
                            " (${failure.javaClass.simpleName} in ${frame(first)}${caller?.let { " via ${frame(it)}" }.orEmpty()})"
                        }.orEmpty()
                    }
                    errors += "Cannot prove API type ownership in $file: ${failure.message}$origin"
                }
        }
        // A library's test mod consumes contracts collected from all of its source units.
        if (errors.isEmpty()) for (index in boundUnits.indices) {
            val bound = boundUnits[index]
            try {
                val ownActions = library.planOwn(project, bound.unit, visuals, layers, blockColors, types())
                if (ownActions.isNotEmpty()) boundUnits[index] = bound.copy(
                    actions = bound.actions + ownActions,
                    semanticTransport = true
                )
            } catch (failure: Exception) {
                errors += "Cannot prove library client contracts in ${bound.file}: ${failure.message}"
            }
        }
        if (errors.isEmpty()) try {
            registerModelMixins(project, layers, datagen)
            Neo2612PropertyContracts.registerStateHolderMixinIfNeeded(project, sourceUnits.values.map { it.second }, mixins)
        } catch (failure: Exception) {
            errors += "Cannot prove fluid layer runtime ownership: ${failure.message}"
        }
        try { constructorIds.validate() } catch (failure: Exception) {
            errors += "Cannot prove registry constructor identities: ${failure.message}"
        }
        // Every source unit has planned its recipe compatibility calls now. Its datagen lookup
        // registration must be decided before those planned edits are applied.
        if (errors.isEmpty() && (general.usesRecipeCompat(project) || emptyIngredients.usesStacks)) datagen.requireDefaults()
        // Bind the complete project before mutating any unit. Cross-file source
        // contracts can now refer to the same canonical AST nodes as local ones.
        if (errors.isEmpty()) for (bound in boundUnits) {
            try { bound.actions.forEach { it() } } catch (failure: Exception) {
                val rule = failure.stackTrace.firstOrNull { it.className.startsWith("com.modporter.rules.") }
                val origin = rule?.let { " (${it.className.substringAfterLast('.').substringBefore('$')}:${it.lineNumber})" }.orEmpty()
                errors += "Cannot apply bound API contracts in ${bound.file}: ${failure.message}$origin"
            }
        }
        if (errors.isEmpty()) for (bound in boundUnits) {
            try { guiHeartState.late(bound.unit).forEach { it() } } catch (failure: Exception) {
                errors += "Cannot apply GUI heart render state in ${bound.file}: ${failure.message}"
            }
        }
        if (errors.isEmpty()) for (bound in boundUnits) {
            try { constructorIds.actions(bound.unit).forEach { it() } } catch (failure: Exception) {
                errors += "Cannot apply source constructor identities in ${bound.file}: ${failure.message}"
            }
        }
        // Tool properties move into target factories only after identities have wrapped them.
        if (errors.isEmpty()) for (bound in boundUnits) {
            try { itemRecipes.lateActions(bound.unit).forEach { it() } } catch (failure: Exception) {
                errors += "Cannot apply tool property contracts in ${bound.file}: ${failure.message}"
            }
        }
        // Block tooltip interfaces go onto their root blocks after every other edit of the class (Neo2612BlockTooltips#lateActions).
        if (errors.isEmpty()) for (bound in boundUnits) {
            try { fuseBlockRenderers.late(bound.unit).forEach { it() } } catch (failure: Exception) {
                errors += "Cannot apply raw-fuse block entity renderer contracts in ${bound.file}: ${failure.message}"
            }
        }
        // Split Entity#hurt after body-level rewrites so DualSideBridge/IncomingEvent/Shared clones keep rewritten APIs.
        if (errors.isEmpty()) for (bound in boundUnits) {
            try { damageOverrides.plan(bound.unit).forEach { it() } } catch (failure: Exception) {
                errors += "Cannot split entity damage hooks in ${bound.file}: ${failure.message}"
            }
        }
        if (errors.isEmpty()) for (bound in boundUnits) {
            try { (renderContracts.lateActions(bound.unit) + guiTint.lateActions(bound.unit) + commonSetupStacks.lateActions(bound.unit) + creativeTabDisplay.lateActions(bound.unit) + dynamicItemAttributes.lateActions(bound.unit) + blockTooltips.lateActions(bound.unit) + inventoryTicks.lateActions(bound.unit) + bookEnchanting.lateActions(bound.unit) + actualHurt.lateActions(bound.unit) + clientDamageAmount.lateActions(bound.unit) + entityLootQueries.lateActions(bound.unit) + entityPhysical.lateActions(bound.unit) + entityReferences.lateActions(bound.unit) + ownership.lateActions(bound.unit) + projectileConstructors.lateActions(bound.unit) + itemInterfaces.lateActions(bound.unit) + entityAi.lateActions(bound.unit) + modFilePacks.lateActions(bound.unit) + curioChangeListeners.lateActions(bound.unit) + blockClones.lateActions(bound.unit) + lifecycle.lateActions(bound.unit) + legacyClientExtras.lateActions(bound.unit) + entityWorldContracts.lateActions(bound.unit)).forEach { it() } } catch (failure: Exception) {
                errors += "Cannot apply late source interfaces in ${bound.file}: ${failure.message}"
            }
        }
        // Vanilla texture path literals as every other edit left them (Neo2612VanillaLiterals).
        if (errors.isEmpty()) for (bound in boundUnits) {
            try { viewportEvents.lateActions(project, bound.unit).forEach { it() } } catch (failure: Exception) {
                errors += "Cannot prove vanilla resource literals in ${bound.file}: ${failure.message}"
            }
        }
        // Relocate retired detached mixin interfaces and update all references after late edits.
        if (errors.isEmpty() && detachedMixins.hasRelocations()) for (bound in boundUnits) {
            try { detachedMixins.applyLate(bound.unit) } catch (failure: Exception) {
                errors += "Cannot relocate detached mixin interface references in ${bound.file}: ${failure.message}"
            }
        }
        // Access widenings follow the narrowed members the transported source still names.
        if (errors.isEmpty()) for (bound in boundUnits) {
            try { serverCommands.widen(project, bound.unit, types()) } catch (failure: Exception) {
                errors += "Cannot prove access widenings in ${bound.file}: ${failure.message}"
            }
        }
        val prunedImportUnits = java.util.Collections.newSetFromMap(IdentityHashMap<CompilationUnit, Boolean>())
        if (errors.isEmpty()) for (bound in boundUnits) {
            if (pruneUnusedRemovedImports(bound.unit)) prunedImportUnits += bound.unit
        }
        if (errors.isEmpty()) for (bound in boundUnits) {
            val unit = bound.unit
            try {
                    val fieldsToReprint = applyDeferredReprints(
                        unit, bound.reprints + constructorIds.reprints(unit), targetParser,
                        patternRenames, patternOperandGetters, patternOperandReplacements,
                        sharedVariableTypes, sharedFieldTypes, creationTypeRenames
                    )
                    if (unit in prunedImportUnits || damageOverrides.plan(unit).isNotEmpty() || bound.actions.isNotEmpty() || bound.reprints.isNotEmpty() || fieldsToReprint.isNotEmpty() || constructorIds.actions(unit).isNotEmpty() || itemRecipes.lateActions(unit).isNotEmpty() ||
                        blockTooltips.lateActions(unit).isNotEmpty() || creativeTabDisplay.hasLateEdit(unit) || dynamicItemAttributes.hasLateEdit(unit) || entityLootQueries.lateActions(unit).isNotEmpty() || entityPhysical.lateActions(unit).isNotEmpty() || entityReferences.lateActions(unit).isNotEmpty() || ownership.lateActions(unit).isNotEmpty() || projectileConstructors.lateActions(unit).isNotEmpty() || itemInterfaces.lateActions(unit).isNotEmpty() || entityAi.lateActions(unit).isNotEmpty() || modFilePacks.lateActions(unit).isNotEmpty() || lifecycle.lateActions(unit).isNotEmpty() || legacyClientExtras.hasLateEdit(unit) || entityWorldContracts.hasLateEdit(unit) || detachedMixins.hasEdit(unit)) {
                        // The lexical printer can drop a comment next to a rewritten node; restore it before the statement.
                        val canonical = bound.file in canonicalPrintUnits || mixinTargetContracts.needsCanonicalPrint(unit) || detachedMixins.needsCanonicalPrint(unit)
                        val relocated = detachedMixins.relocatedPath(unit, unitRoots[bound.file])
                        if (relocated == null && canonical && runCatching { Neo2612PrintedSource.verify(unit, bound.before, targetParser) }.isSuccess) continue
                        val rendered = Neo2612PrintedSource.printVerified(unit, targetParser, canonical) {
                            entityLootQueries.printed(unit, blockClones.printed(unit, itemRecipes.printed(unit, clientDamageAmount.printed(unit,
                                modFilePacks.printed(unit, ownership.printed(unit, actualHurt.printed(unit, bookEnchanting.printed(unit,
                                    inventoryTicks.printed(unit, livingRenderHeads.printed(unit, LexicalPreservingPrinter.print(unit)))))))))))
                        }
                        val printed = rendered.source
                        rendered.movedComments.forEach { commentNotes += ReportNote("Moved source comments", "${bound.file}: $it") }
                        if (rendered.canonicalFormatting) commentNotes += ReportNote("Canonical Java formatting",
                            if (canonical) "${bound.file}: verified structure and comments after canonical formatting"
                            else "${bound.file}: lexical output differed; verified the rewritten structure and comments after canonical formatting")
                        if (relocated != null) {
                            require(!relocated.exists() || relocated.readText() == printed) {
                                "Relocated detached mixin interface conflicts with an input file: $relocated"
                            }
                            updates[relocated] = printed
                            retirements.add(bound.file)
                            changes += Change(bound.file, 1, "Relocate detached mixin interface out of active mixin package",
                                bound.before, "", Confidence.MEDIUM, "neo2612-detached-mixin-interface")
                            changes += Change(relocated, 1, "Relocate detached mixin interface out of active mixin package",
                                "", printed, Confidence.MEDIUM, "neo2612-detached-mixin-interface")
                        } else if (printed != bound.before) {
                            updates[bound.file] = printed
                            changes += Change(bound.file, 1, "Migrate source-resolved Java contracts", bound.before, printed,
                                if (bound.semanticTransport || constructorIds.actions(unit).isNotEmpty() || itemRecipes.lateActions(unit).isNotEmpty()) Confidence.MEDIUM else Confidence.HIGH,
                                if (!bound.visualTransport) "neo2612-resolved-api-types" else "neo2612-legacy-item-visuals")
                        }
                    }
                } catch (failure: Exception) {
                    errors += "Cannot print bound API contracts in ${bound.file}: ${failure.message}"
                }
        }
        if (errors.isEmpty() && detachedMixins.hasRelocations()) {
            val relocations = detachedMixins.relocations()
            for (root in roots) {
                if (root in mainRoots) continue
                for (secFile in Neo2612SourceSets.javaFiles(root)) {
                    if (secFile in sourceUnits) continue
                    val secBefore = secFile.readText()
                    if (relocations.none { it.oldPkg in secBefore || it.simpleName in secBefore }) continue
                    try {
                        val parsed = targetParser.parse(secBefore)
                        if (!parsed.isSuccessful) continue
                        val secUnit = parsed.result.orElseThrow().setStorage(secFile)
                        detachedMixins.applyLate(secUnit)
                        if (detachedMixins.hasEdit(secUnit)) {
                            val rendered = Neo2612PrintedSource.printVerified(secUnit, targetParser, true) { secUnit.toString() }
                            if (rendered.source != secBefore) {
                                updates[secFile] = rendered.source
                                changes += Change(secFile, 1, "Update detached mixin interface reference",
                                    secBefore, rendered.source, Confidence.MEDIUM, "neo2612-detached-mixin-interface")
                            }
                        }
                    } catch (failure: Exception) {
                        errors += "Cannot update detached mixin interface reference in $secFile: ${failure.message}"
                    }
                }
            }
        }
        val controlsLang = Neo2612InputContracts.englishLangPath(project)
        if (errors.isEmpty() && controlsLang != null) try {
            val before = controlsLang.readText()
            val after = Neo2612InputContracts.categoryLanguage(project, before)
            if (before != after) {
                updates[controlsLang] = after
                changes += Change(controlsLang, 1, "Preserve the controls category label", before, after,
                    Confidence.HIGH, "neo2612-key-mapping-category")
            }
        } catch (failure: Exception) {
            errors += "Cannot migrate the controls category label: ${failure.message}"
        }
        if (errors.isEmpty() && patternRenames.isNotEmpty()) errors += "Not every deferred pattern type migration reached its final source reprint"
        if (errors.isEmpty() && patternOperandGetters.isNotEmpty()) errors += "Not every deferred pattern operand migration reached its final source reprint"
        if (errors.isEmpty() && patternOperandReplacements.isNotEmpty()) errors += "Not every deferred pattern operand migration reached its final source reprint"
        if (errors.isEmpty() && sharedVariableTypes.isNotEmpty()) errors += "Not every shared local type migration reached its final source reprint"
        if (errors.isEmpty() && sharedFieldTypes.isNotEmpty()) errors += "Not every shared field type migration reached its final source reprint"
        if (errors.isEmpty() && creationTypeRenames.isNotEmpty()) errors += "Not every constructor type migration reached its final source reprint"
        if (errors.isEmpty() && bakedModels.needsBlockLayers()) layers.requireForBakedModels()
        if (errors.isEmpty()) errors += layers.projectErrors(project)
        if (errors.isEmpty()) errors += clientFluids.projectErrors(project).map { "Cannot prove client fluid contracts: $it" }
        if (errors.isEmpty()) clientFluids.libraryFluids(project)?.let { (types, extensions) -> library.fluids(types, extensions) }
        // The baked model runtime's 1.21.1 Material is the generated LegacyMaterials.Material.
        if (errors.isEmpty() && bakedModels.used) clientFluids.requireMaterials()
        // Lookup sites the data run does not reach fail the pass without hiding its other gates.
        errors += datagenSoftErrors()
        // Generated code calling the 1.21.1 isFoggyAt entry (the RenderFog adapter's LegacyRenderFog) requests LegacyDimensionEffects.
        if (errors.isEmpty() && viewportEvents.generated(project).values.any { "LegacyDimensionEffects.isFoggyAt(" in it }) try {
            dimensionEffects.isFoggyAt(project)
        } catch (failure: IllegalArgumentException) {
            errors += "Cannot prove the 1.21.1 dimension effects: ${failure.message}"
        }
        val serverCommandFiles = if (errors.isEmpty()) (serverCommands.generated(project) + mixins.javaSources(project)).keys else emptySet()
        val villagerTradeFiles = if (errors.isEmpty()) villagerTrades?.generated().orEmpty() else emptyMap()
        if (errors.isEmpty() && blockEntityRenderers.submissionBuffers) entityRendering.requireSubmissions()
        if (errors.isEmpty() && (general.usesRecipeCompat(project) || mixinTargetContracts.usesEmptyIngredient())) {
            emptyIngredients.requireEmpty()
        }
        if (errors.isEmpty()) {
            datagen.legacyItemRendererType = blockEntityRenderers.legacyItemModelType
            recordGeneratedFiles(
            project,
            roots,
            legacyGuiFinish.generated() + legacyGuiVisuals.generated() + legacyScreenInput.generated() + legacyModelPreviews.generated() + legacyEntityHandInteraction.generated() + legacyFakePlayerFood.generated() + curiosSlots.generated() +
                geckoPoses?.generated().orEmpty() + legacyEntityCallbacks.generated() + legacyInteractionPackets.generated() + legacyPersistence.generated() + legacyNeighborOrigins.generated() + legacyBlockParticles.generated() + legacyBlockEntityVisibility.generated() +
                visuals?.generated(project).orEmpty() + layers.generated(project) + blockColors.generated(project, visuals?.needsBlockTints == true) + recipes.generated(project) + serializers.generated() + specialRecipes.generated() + emptyIngredients.generated() + recipeOps.generated() + recipeStacks.generated() + airLoot.generated() + particles.generated() + nbt.generated(project) + datagen.generated(project) + tags.generated(project) + transfers.generated(project) + fluidStorage.generated(project) + storage.generated(project) + outlines.generated(project, renderContracts.generatedLineHelper) + inventories.generated(project) + inventoryTicks.generated() +
                interactions.generated(project) + blockEntities.generated(project) + lifecycle.generated() + blockTooltips.generated() + tooltipAppenders.generated() + blockConstructors.generated() + propertyIdentity.generated(project) + gameTests.generated() + mathContracts.generated() +
                legacyMinecartRails.generated() + screens.generated(project) + guiText.generated(project) + renderState.generated(project) + blockEntityRenderers.generated() + entityRendering.generated() + livingRenderHeads.generated() + datagenRegistries.generated() + bakedModels.generated(layers, visuals?.hasColors == true, blockEntityRenderers.legacyItemModelType != null, blockEntityRenderers.submissionBuffers) + itemRecipes.generated() + repairs.generated() + guiCallsHelper(project, guiCalls, guiTint) + guiTint.generated(project) + commonSetupStacks.generated() + creativeTabDisplay.generated() + dynamicItemAttributes.generated() + general.generated(project) + uiResources.generated(project) +
                serverInternals.generated() + serverCommands.generated(project) + entityDrops.generated() + lootTables.generated() + effectCallbacks.generated() + villagerTradeFiles + tagStrings.generated() + itemCooldowns.generated() + itemComponentApply.generated() + collapsedEnumAnnotations.generated() + attributeComputations.generated() + bookEnchanting.generated() + actualHurt.generated() + clientDamageAmount.generated() + itemHitTransport.generated() + mixins.javaSources(project) + library.generated(project) + armour.generated() + spawnEggs.generated(project) +
                clientFluids.generated(project) + viewportEvents.generated(project) + dimensionEffects.generated(project) + replicas.generated() + gui.generated() + dynamicTileRenderer.generated() + legacyAddresses.generated() + legacyMenuSupport.generated() + legacyCachedBuffers.generated() + legacyAnimationClock.generated() + legacyBufferTransforms.generated() + catnipConfigSpec.generated() + catnipGoggleText.generated() + unitCodecs.generated() +
                legacyFluidRecipes.generated(project) + catnipPlacementHelpers.generated() + catnipSimpleActions.generated() + lightCoords.generated() + legacyTagAppenders.generated() + containerOpeners.generated() + blockCallbacks.generated() + blockClones.generated() + ownership.generated() + renderContracts.generated() + projectileConstructors.generated() + itemInterfaces.generated() + entityQueries.generated() + entityLootQueries.generated() + toolDropQueries.generated() + brushableBlocks.generated() + entityTypeTags.generated() + entityReferences.generated() + notifySounds.generated() + entityAi.generated() + fuseBlockRenderers.generated() + soundConstants.generated() + modFilePacks.generated() + itemBaseDescriptions.generated() + weatherData.generated() + entityMixinContracts.generated() + renderShapeQueries.generated() + recipeBook.generated() + legacyDataAndTags.generated() + legacyClientExtras.generated() + entityWorldContracts.generated() + dynamicVillagerTrades.generated(project) + containerScreenBackground.generated(project) + anvilRepair.generated(project) + mixinTargetContracts.generated() + Neo2612PlayerContracts.generated(project, dynamicPlayerMessages),
            targetParser, serverCommandFiles, villagerTradeFiles, updates, changes
        )
        }
        if (errors.isEmpty()) {
            datagenRegistries.retiredFiles().forEach { (retiredFile, beforeText) ->
                retirements.add(retiredFile)
                changes += Change(
                    retiredFile, 1,
                    "Move static datapack registry JSON out of datagen output directory",
                    beforeText, "", Confidence.MEDIUM, "neo2612-static-datapack-registry"
                )
            }
        }
        if (errors.isEmpty()) {
            for ((file, matches) in characterMatches) {
                val unit = sourceUnits.getValue(file).second
                for ((node, match) in matches) {
                    if (file in updates && Neo2612LegacyScreenInput.isTransportedCharacterInput(node, unit)) continue
                    val reason = "Character input contract produced no verified source output"
                    match.refuse(reason)
                    errors += "$file: $reason"
                }
            }
            if (errors.isEmpty()) {
                Neo2612SourceAssertions.plan(project, targetParser, sourceUnits, updates, changes, delta.targetLoaderVersion)
                val slotIcons = clientFluids.slotIconTextures()
                for ((file, bytes) in slotIcons) {
                    val sha = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
                    changes += Change(file, 1, "Carry the source slot icon into the GUI sprite atlas",
                        "", "sha256=$sha", Confidence.HIGH, "neo2612-gui-slot-icon")
                }
                if (write) {
                    updates.forEach { (file, after) -> file.parent.createDirectories(); file.writeText(after) }
                    slotIcons.forEach { (file, bytes) -> file.parent.createDirectories(); java.nio.file.Files.write(file, bytes) }
                    retirements.forEach { it.deleteExisting() }
                }
                characterMatches.values.forEach { matches -> matches.forEach { (_, match) -> match.accept() } }
            }
        }
        // Resource definitions may name the generated item model only when its source is emitted.
        legacyItemModels?.type = if (errors.isEmpty()) blockEntityRenderers.legacyItemModelType else null
        legacyItemModels?.customRendererItems = if (errors.isEmpty() && blockEntityRenderers.legacyItemModelType != null) customRendererItemNames else emptySet()
        legacyItemModels?.provenRegisteredItems = if (errors.isEmpty() && blockEntityRenderers.legacyItemModelType == null) provenRegisteredItems else null
        legacyItemModels?.provenRegisteredItemsReason = if (errors.isEmpty() && blockEntityRenderers.legacyItemModelType == null) provenRegisteredItemsReason else null
        // The blocks atlas definition names the cutout copy source only when its source is emitted.
        cutoutAtlas.request(project, if (errors.isEmpty()) bakedModels.cutoutSource else null)
        legacyGeometry.request(project, if (errors.isEmpty()) bakedModels.geometrySpec else null)
        // Generated mixins exist only with the Java edits that call into them.
        if (errors.isNotEmpty()) mixins.reset(project)
        // Library datagen contracts report with the other notes (Neo2612LibraryDatagen).
        commentNotes += libraryDatagen.notes() + inventoryTicks.notes() + bookEnchanting.notes() + damageCalls.notes() + mathContracts.notes() + clientDamageAmount.notes() + actualHurt.notes() + villagerTrades?.notes().orEmpty() + effectCallbacks.notes()
        commentNotes += containerOpeners.notes() + blockCallbacks.notes() + blockClones.notes()
        commentNotes += damageDefaults.notes() + entityPhysical.notes() + mixinTargetContracts.notes()
        commentNotes += ownership.notes()
        commentNotes += renderContracts.notes() + projectileConstructors.notes()
        commentNotes += itemInterfaces.notes()
        commentNotes += entityQueries.notes()
        commentNotes += entityLootQueries.notes()
        commentNotes += curioChangeListeners.notes()
        commentNotes += datagenRegistries.notes()
        commentNotes += toolDropQueries.notes()
        commentNotes += toolComponentConstructors.notes()
        commentNotes += brushableBlocks.notes()
        commentNotes += entityTypeTags.notes()
        commentNotes += entityReferences.notes()
        commentNotes += animalVariants.notes()
        commentNotes += soundConstants.notes()
        commentNotes += modFilePacks.notes()
        commentNotes += notifySounds.notes()
        commentNotes += entityAi.notes()
        commentNotes += plainItemHits.notes() + itemHitTransport.notes()
        commentNotes += itemBaseDescriptions.notes()
        commentNotes += weatherData.notes() + entityMixinContracts.notes() + renderShapeQueries.notes()
        commentNotes += guiHeartState.notes { unit -> sourceUnits.entries.first { it.value.second === unit }.key.let { file ->
            runCatching { project.relativize(file) }.getOrDefault(file).toString().replace('\\', '/') } }
        // Withheld render state helpers report beside the moved comments (Neo2612RenderStateHelpers).
        commentNotes += renderState.notes() + mixinTargets.notes() + legacyScreenInput.notes()
        return PassResult(name, if (errors.isEmpty()) changes else emptyList(), errors,
            notes = if (errors.isEmpty()) itemRecipes.notes() + armour.notes() + datagen.notes() + commentNotes + occlusionNotes + serverCommands.notes(project) + nbt.notes(project) + startTick.notes() +
                clientFluids.notes() + viewportEvents.notes() + constructorIds.notes() + replicas.notes() + particles.notes() + gui.notes() + guiTint.notes() + commonSetupStacks.notes() +
                fuseBlockRenderers.notes { unit -> sourceUnits.entries.first { it.value.second === unit }.key.let { file ->
                    runCatching { project.relativize(file) }.getOrDefault(file).toString().replace('\\', '/') } } +
                entityRendering.notes { unit -> sourceUnits.entries.first { it.value.second === unit }.key.let { file ->
                    runCatching { project.relativize(file) }.getOrDefault(file).toString().replace('\\', '/') } } +
                bakedModels.notes { unit -> sourceUnits.entries.first { it.value.second === unit }.key.let { file ->
                    runCatching { project.relativize(file) }.getOrDefault(file).toString().replace('\\', '/') } }
                else emptyList()).also {
            if (errors.isEmpty()) { staticFields.fields += serializers.staticReads; staticFields.sources = sourceUnits.size }
        }
    }

    private fun registerModelMixins(project: Path, layers: Neo2612BlockLayers, datagen: Neo2612Datagen) {
        layers.fluidMixin(project)?.let { mixins.register(project, it) }
        Neo2612OutOfBoundsModelUvs.registerIfNeeded(project, mixins)
        Neo2612BlockModelAtlases.registerStandaloneMixinIfNeeded(project, mixins)
        Neo2612FaceLightMixins.registerIfNeeded(project, mixins, datagen)
    }

    private fun applyDeferredReprints(
        unit: com.github.javaparser.ast.CompilationUnit,
        reprints: List<com.github.javaparser.ast.expr.Expression>,
        targetParser: JavaParser,
        patternRenames: IdentityHashMap<com.github.javaparser.ast.expr.Expression, MutableList<TypeRename>>,
        patternOperandGetters: IdentityHashMap<InstanceOfExpr, String>,
        patternOperandReplacements: IdentityHashMap<InstanceOfExpr, String>,
        sharedVariableTypes: IdentityHashMap<com.github.javaparser.ast.expr.VariableDeclarationExpr, MutableList<VariableTypeProjection>>,
        sharedFieldTypes: IdentityHashMap<FieldDeclaration, MutableList<VariableTypeProjection>>,
        creationTypeRenames: IdentityHashMap<ObjectCreationExpr, List<TypeRename>>
    ): List<FieldDeclaration> {
        val seenReprints = java.util.Collections.newSetFromMap(IdentityHashMap<com.github.javaparser.ast.expr.Expression, Boolean>())
        reprints.filter { seenReprints.add(it) }
            .sortedByDescending { expression -> generateSequence<Node>(expression) { it.parentNode.orElse(null) }.count() }.forEach { creation ->
                val localDeclaration = creation as? com.github.javaparser.ast.expr.VariableDeclarationExpr
                val objectCreation = creation as? ObjectCreationExpr
                val patternTest = creation as? InstanceOfExpr
                val operandGetter = patternTest?.let(patternOperandGetters::get)
                val operandReplacement = patternTest?.let(patternOperandReplacements::get)
                if (creation.findCompilationUnit().orElse(null) !== unit) {
                    check(patternRenames[creation].isNullOrEmpty()) { "A source contract detached a pending pattern type migration: $creation" }
                    check(operandGetter == null && operandReplacement == null) { "A source contract detached a pending pattern operand migration: $creation" }
                    check(localDeclaration == null || sharedVariableTypes[localDeclaration].isNullOrEmpty()) {
                        "A source contract detached a pending local type migration: $creation"
                    }
                    check(objectCreation == null || creationTypeRenames[objectCreation].isNullOrEmpty()) {
                        "A source contract detached a pending constructor type migration: $creation"
                    }
                    return@forEach
                }
                fun parseReprint(text: String): com.github.javaparser.ast.expr.Expression {
                    val parsed = targetParser.parseExpression<com.github.javaparser.ast.expr.Expression>(text)
                    check(parsed.isSuccessful) { "Cannot parse target expression reprint: ${parsed.problems.joinToString()}" }
                    return parsed.result.orElseThrow()
                }
                val sharedTypes = localDeclaration?.let(sharedVariableTypes::remove)
                var planned = if (sharedTypes != null) {
                    val declaration = requireNotNull(localDeclaration)
                    val copy = declaration.clone()
                    projectVariableTypes(declaration.variables, copy.variables, sharedTypes)
                    val parsed = targetParser.parseVariableDeclarationExpr(copy.toString())
                    check(parsed.isSuccessful) { "Cannot reprint shared local type: ${parsed.problems}" }
                    val replacement = parsed.result.orElseThrow()
                    check(replacement.variables.map { it.type } == copy.variables.map { it.type }) {
                        "Shared local declaration cannot express the migrated types: $copy"
                    }
                    LexicalPreservingPrinter.setup(replacement)
                } else if (objectCreation != null && creationTypeRenames.containsKey(objectCreation)) {
                    val renamed = renamedType(objectCreation.type, requireNotNull(creationTypeRenames.remove(objectCreation)))
                    parseReprint(objectCreation.clone().setType(renamed).toString())
                } else if (operandGetter != null) {
                    val copiedTest = requireNotNull(patternTest).clone()
                    val field = copiedTest.expression.asFieldAccessExpr()
                    copiedTest.setExpression(MethodCallExpr(field.scope, operandGetter))
                    parseReprint(copiedTest.toString())
                } else if (operandReplacement != null) {
                    val copiedTest = requireNotNull(patternTest).clone()
                    copiedTest.setExpression(StaticJavaParser.parseExpression(operandReplacement))
                    parseReprint(copiedTest.toString())
                } else Neo2612PrintedSource.anonymousCreation(creation) ?: parseReprint(creation.toString())
                patternRenames[creation]?.let { renames ->
                    val originals = creation.findAll(ClassOrInterfaceType::class.java)
                    val copies = planned.findAll(ClassOrInterfaceType::class.java)
                    check(originals.size == copies.size) { "Pattern reprint changed its type-node layout: $creation" }
                    val targets = renames.map { rename ->
                        val index = originals.indexOfFirst { it === rename.node }
                        check(index >= 0) { "Bound pattern type left its instanceof expression: ${rename.node}" }
                        rename to copies[index]
                    }
                    targets.forEach { (rename, target) -> rename.applyTo(target) }
                    planned = parseReprint(planned.toString())
                }
                if (operandGetter != null || operandReplacement != null || patternRenames.containsKey(creation)) LexicalPreservingPrinter.setup(planned)
                val placeholder = com.github.javaparser.ast.expr.NullLiteralExpr()
                check(creation.replace(placeholder))
                check(placeholder.replace(planned))
                patternRenames.remove(creation)
                if (patternTest != null) {
                    patternOperandGetters.remove(patternTest)
                    patternOperandReplacements.remove(patternTest)
                }
            }
        val fieldsToReprint = sharedFieldTypes.keys.filter { it.findCompilationUnit().orElse(null) === unit }
        for (field in fieldsToReprint) {
            val copy = field.clone()
            projectVariableTypes(field.variables, copy.variables, requireNotNull(sharedFieldTypes.remove(field)))
            val parsed = targetParser.parseBodyDeclaration<com.github.javaparser.ast.body.BodyDeclaration<*>>(copy.toString())
            check(parsed.isSuccessful) { "Cannot reprint shared field type: ${parsed.problems}" }
            val replacement = parsed.result.orElseThrow().asFieldDeclaration()
            check(replacement.variables.map { it.type } == copy.variables.map { it.type }) {
                "Shared field declaration cannot express the migrated types: $copy"
            }
            check(field.replace(LexicalPreservingPrinter.setup(replacement)))
        }
        return fieldsToReprint
    }

    private fun relocateCommonHelpers(
        project: Path,
        roots: List<Path>,
        generatedFiles: Map<Path, String>,
        updates: Map<Path, String>
    ): Map<Path, Path> {
        val projectRoot = project.toAbsolutePath().normalize()
        val projectMain = projectRoot.resolve("src/main/java").normalize()
        val externalRoots = roots.map { it.toAbsolutePath().normalize() }.filter { !it.startsWith(projectRoot) }
        if (externalRoots.isEmpty()) return emptyMap()
        val preferredExternal = externalRoots.firstOrNull {
            it.toString().replace('\\', '/').endsWith("/src/main/java")
        } ?: externalRoots.first()
        val externalTexts = updates.filterKeys { path ->
            val norm = path.toAbsolutePath().normalize()
            externalRoots.any { norm.startsWith(it) }
        }.values.toList()
        if (externalTexts.isEmpty()) return emptyMap()
        data class Candidate(val path: Path, val rel: Path, val pkg: String, val simpleName: String, val fqn: String, val content: String)
        val candidates = generatedFiles.entries.mapNotNull { (file, content) ->
            val norm = file.toAbsolutePath().normalize()
            if (file.extension != "java" || !norm.startsWith(projectMain)) return@mapNotNull null
            if ("net.neoforged." in content || "@Mixin" in content) return@mapNotNull null
            val rel = projectMain.relativize(norm)
            val fqn = rel.toString().replace('\\', '/').removeSuffix(".java").replace('/', '.')
            val pkg = fqn.substringBeforeLast('.', "")
            val simpleName = fqn.substringAfterLast('.')
            if (pkg.isEmpty() || simpleName.isEmpty()) return@mapNotNull null
            Candidate(file, rel, pkg, simpleName, fqn, content)
        }
        if (candidates.isEmpty()) return emptyMap()
        fun references(text: String, c: Candidate, samePkg: Boolean = false): Boolean {
            if (c.fqn in text) return true
            if (samePkg || c.pkg in text) {
                return Regex("""\b${Regex.escape(c.simpleName)}\b""").containsMatchIn(text)
            }
            return false
        }
        val selected = linkedSetOf<Candidate>()
        for (c in candidates) {
            if (externalTexts.any { references(it, c) }) selected += c
        }
        var grew = true
        while (grew) {
            grew = false
            val current = selected.toList()
            for (c in candidates) {
                if (c in selected) continue
                if (current.any { owner -> references(owner.content, c, samePkg = owner.pkg == c.pkg) }) {
                    selected += c
                    grew = true
                }
            }
        }
        return selected.associate { c -> c.path to preferredExternal.resolve(c.rel) }
    }

    private fun recordGeneratedFiles(
        project: Path,
        roots: List<Path>,
        generatedFiles: Map<Path, String>,
        targetParser: JavaParser,
        serverCommandFiles: Set<Path>,
        villagerTradeFiles: Map<Path, String>,
        updates: MutableMap<Path, String>,
        changes: MutableList<Change>
    ) {
        val relocated = relocateCommonHelpers(project, roots, generatedFiles, updates)
        for ((file, content) in generatedFiles) {
            val dest = relocated[file] ?: file
            require(!dest.exists() || dest.readText() == content) { "Generated item visual helper conflicts with an input file: $dest" }
            if (dest.extension == "java") require(targetParser.parse(content).isSuccessful)
            else if (dest.extension == "fsh") require(content.trimStart().startsWith("#version 330")) {
                "Generated fragment shader must target GLSL 330: $dest"
            }
            else require(dest.extension == "json" && runCatching { kotlinx.serialization.json.Json.parseToJsonElement(content) }.isSuccess) {
                "Generated data is not valid JSON: $dest"
            }
            if (!dest.exists()) {
                updates[dest] = content
                changes += Change(dest, 1, "Generate target API compatibility helper", "", content, Confidence.MEDIUM,
                    if (file.name == "LegacyItemVisuals.java") "neo2612-legacy-item-visuals"
                    else if (file.parent.endsWith("mixin") || file.parent.endsWith(Path.of("mixin", "loader"))) "neo2612-generated-mixin"
                    else if (file.name.startsWith("LegacyGameTest")) "neo2612-gametest-registry"
                    else if (file.name == "LegacyMath.java") "neo2612-math-contracts"
                    else if (file.endsWith(ClientContracts.MANIFEST) || file.parent.endsWith("client") && file.name in setOf("LegacyItemColors.java", "LegacyBlockLayers.java") ||
                        Neo2612LibraryClientContracts.isLibrary(project) && file.name == "LegacyBlockTints.java") "neo2612-library-client-contracts"
                    else if (file in serverCommandFiles) "neo2612-server-commands"
                    else if (file.endsWith(WithheldMembers.MANIFEST)) "neo2612-render-state-helpers"
                    else if (file.name in setOf("LegacyArmorMaterial.java", "LegacyArmorItem.java")) "neo2612-armour-materials"
                    else if (file.name in setOf("LegacyClientFluidTypeExtensions.java", "LegacyFluidModels.java", "LegacyFluidType.java", "LegacyAtlases.java", "LegacyMaterials.java", "LegacyFastColor.java")) "neo2612-client-fluids"
                    else if (file.name == "LegacyViewportEvents.java" || file.name == "LegacyRenderFog.java") "neo2612-viewport-events"
                    else if (file.parent.endsWith("model") && file.name.startsWith("Legacy")) "neo2612-legacy-baked-models"
                    else if (file.name in setOf("LegacyGuiScreens.java", "LegacyWidgetTooltips.java", "LegacyGuiBlockBatch.java")) "neo2612-gui-contracts"
                    else if (file in villagerTradeFiles) "neo2612-villager-trades"
                    else if (file.extension == "json") "neo2612-tool-material-repair-tag" else "neo2612-special-recipe")
            }
        }
    }

    /**
     * The numeric value of a source argument that is a literal, or an effectively final local or
     * parameter whose every binding is that literal: a parameter of a static or private project
     * method that every project call (and no method reference) fills with the same literal.
     */
    private fun constantArgument(expression: com.github.javaparser.ast.expr.Expression,
                                 calls: Map<String, List<MethodCallExpr>>, references: Set<String>, depth: Int): Double? {
        if (depth > 6) return null
        return when (expression) {
            is com.github.javaparser.ast.expr.IntegerLiteralExpr -> expression.asNumber().toDouble()
            is com.github.javaparser.ast.expr.DoubleLiteralExpr -> expression.asDouble()
            is com.github.javaparser.ast.expr.EnclosedExpr -> constantArgument(expression.inner, calls, references, depth + 1)
            is com.github.javaparser.ast.expr.UnaryExpr -> when (expression.operator) {
                com.github.javaparser.ast.expr.UnaryExpr.Operator.MINUS ->
                    constantArgument(expression.expression, calls, references, depth + 1)?.let { -it }
                com.github.javaparser.ast.expr.UnaryExpr.Operator.PLUS ->
                    constantArgument(expression.expression, calls, references, depth + 1)
                else -> null
            }
            is com.github.javaparser.ast.expr.CastExpr -> {
                val type = expression.type.asString()
                val value = constantArgument(expression.expression, calls, references, depth + 1) ?: return null
                when (type) {
                    "int", "short", "byte", "long" -> value.toLong().toDouble()
                    "float", "double" -> value
                    else -> null
                }
            }
            is NameExpr -> {
                // A local resolves to its declaration expression; select the named variable.
                val declaration = runCatching { expression.resolve().toAst().orElse(null) }.getOrNull()?.let { node ->
                    (node as? com.github.javaparser.ast.expr.VariableDeclarationExpr)?.variables?.singleOrNull { it.nameAsString == expression.nameAsString } ?: node
                } ?: return null
                val method = declaration.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null) ?: return null
                val reassigned = method.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == expression.nameAsString } ||
                    method.findAll(com.github.javaparser.ast.expr.UnaryExpr::class.java).any { (it.expression as? NameExpr)?.nameAsString == expression.nameAsString &&
                        it.operator.name.contains("CREMENT") }
                if (reassigned) return null
                when (declaration) {
                    is VariableDeclarator -> declaration.takeIf { it.parentNode.orElse(null) is com.github.javaparser.ast.expr.VariableDeclarationExpr }
                        ?.initializer?.orElse(null)?.let { constantArgument(it, calls, references, depth + 1) }
                    is com.github.javaparser.ast.body.Parameter -> {
                        if (!(method.isStatic || method.isPrivate) || declaration.isVarArgs) return null
                        val index = method.parameters.indexOfFirst { it === declaration }
                        val owner = method.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
                        val unique = owner.getMethodsByName(method.nameAsString).count { it.parameters.size == method.parameters.size } == 1
                        val sites = mutableListOf<MethodCallExpr>()
                        // The solver may bind a call in another file to its own parse of the declaration;
                        // compare declarations by qualified signature, not node identity.
                        val signature = runCatching { method.resolve().qualifiedSignature }.getOrNull() ?: return null
                        for (site in calls[method.nameAsString].orEmpty().filter { it.arguments.size == method.parameters.size }) {
                            val bound = runCatching { site.resolve().qualifiedSignature }.getOrNull()
                            when {
                                bound == signature -> sites += site
                                bound != null -> continue
                                // An unresolved argument type still binds a unique static method named
                                // through its declaring type, or a unique method called inside its class.
                                unique && site.scope.map { scope -> method.isStatic && scope.toString() in setOf(owner.nameAsString, owner.fullyQualifiedName.orElse("")) }
                                    .orElse(site.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null) === owner) -> sites += site
                                else -> return null
                            }
                        }
                        if (method.nameAsString in references || sites.isEmpty()) return null
                        val values = sites.map { constantArgument(it.getArgument(index), calls, references, depth + 1) }
                        values.distinct().singleOrNull()
                    }
                    else -> null
                }
            }
            else -> null
        }
    }

    private fun guiCallsHelper(project: Path, used: Boolean, guiTint: Neo2612GuiTintContracts): Map<Path, String> {
        if (!used) return emptyMap()
        val pkg = "com.modporter.generated.${datagen.modId(project)}.v2612.client.gui"
        val tintArg = if (guiTint.tintedProject) ", ${guiTint.tintHelperFqn}.currentColor()" else ""
        val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyGuiCalls.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", pkg)
            .replace("@TINT_COLOR_ARG@", tintArg)
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyGuiCalls.java") to text)
    }

    private fun allowsNegativeBlitOffset(call: MethodCallExpr, owner: String, literal: String, value: Double,
                                         calls: Map<String, List<MethodCallExpr>>, references: Set<String>, types: TypeSolver): Boolean {
        if (owner != "net.minecraft.client.gui.GuiGraphics" || literal != "0" || value >= 0.0) return false
        val stmt = call.findAncestor(com.github.javaparser.ast.stmt.Statement::class.java).orElse(null)
        val block = stmt?.parentNode?.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt
        if (block != null) {
            val idx = block.statements.indexOfFirst { it === stmt }
            var depthDisabled = false
            for (i in 0 until idx) {
                val expr = (block.statements[i] as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? MethodCallExpr ?: continue
                val scopeStr = expr.scope.orElse(null)?.toString()
                if (expr.arguments.isEmpty() && scopeStr in setOf("RenderSystem", "com.mojang.blaze3d.systems.RenderSystem")) {
                    if (expr.nameAsString == "disableDepthTest") depthDisabled = true
                    else if (expr.nameAsString == "enableDepthTest") depthDisabled = false
                }
            }
            if (depthDisabled) return true
        }
        val declaring = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        val isScreen = runCatching {
            declaring.resolve().allAncestors.any { it.qualifiedName == "net.minecraft.client.gui.screens.Screen" }
        }.getOrDefault(true)
        if (isScreen) return false
        val method = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null) ?: return false
        return allPrecedingGuiDrawsAtOrBelow(method, call, value, calls, references, types, 0)
    }

    private fun allPrecedingGuiDrawsAtOrBelow(method: com.github.javaparser.ast.body.MethodDeclaration, stopBefore: Node, limitZ: Double,
                                              calls: Map<String, List<MethodCallExpr>>, references: Set<String>,
                                              types: TypeSolver, depth: Int): Boolean {
        val ownerClass = method.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
            ?: return false
        val inScreen = runCatching {
            ownerClass.resolve().allAncestors.any { it.qualifiedName == "net.minecraft.client.gui.screens.Screen" }
        }.getOrDefault(true)
        if (inScreen) return false
        val stopPos = stopBefore.begin.orElse(null) ?: return false
        for (other in method.findAll(MethodCallExpr::class.java)) {
            if (other === stopBefore) continue
            val otherPos = other.begin.orElse(null) ?: return false
            if (!otherPos.isBefore(stopPos)) continue
            val resolved = runCatching { Neo2612Resolution.method(other, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != "net.minecraft.client.gui.GuiGraphics") continue
            if (other.nameAsString in setOf("pose", "guiWidth", "guiHeight", "flush", "enableScissor", "disableScissor", "containsPointInScissor", "setColor", "bufferSource")) continue
            val offsetIdx = when {
                other.nameAsString == "blit" && other.arguments.size == 6 -> 2
                other.nameAsString == "blit" && other.arguments.size in setOf(10, 11) -> 3
                else -> return false
            }
            val otherZ = constantArgument(other.getArgument(offsetIdx), calls, references, 0) ?: return false
            if (otherZ > limitZ) return false
        }
        val sig = runCatching { method.resolve().qualifiedSignature }.getOrNull() ?: return method.isPrivate
        val callers = calls[method.nameAsString].orEmpty().filter {
            it.arguments.size == method.parameters.size && runCatching { it.resolve().qualifiedSignature }.getOrNull() == sig
        }
        if (callers.isEmpty()) {
            val isListener = method.isPrivate || depth > 0 || method.annotations.any {
                it.nameAsString == "SubscribeEvent" || it.nameAsString == "net.neoforged.bus.api.SubscribeEvent"
            }
            return isListener
        }
        if (depth >= 3) return false
        return callers.all { site ->
            val caller = site.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null) ?: return@all false
            allPrecedingGuiDrawsAtOrBelow(caller, site, limitZ, calls, references, types, depth + 1)
        }
    }

    /** Reads, literals and arithmetic only: no calls, allocations, assignments or increments. */
    private fun effectFree(expression: com.github.javaparser.ast.expr.Expression): Boolean = when (expression) {
        is com.github.javaparser.ast.expr.LiteralExpr, is NameExpr, is com.github.javaparser.ast.expr.ThisExpr, is com.github.javaparser.ast.expr.TypeExpr -> true
        is FieldAccessExpr -> effectFree(expression.scope)
        is com.github.javaparser.ast.expr.EnclosedExpr -> effectFree(expression.inner)
        is com.github.javaparser.ast.expr.CastExpr -> effectFree(expression.expression)
        is com.github.javaparser.ast.expr.UnaryExpr -> !expression.operator.isPostfix && expression.operator !in setOf(
            com.github.javaparser.ast.expr.UnaryExpr.Operator.PREFIX_INCREMENT, com.github.javaparser.ast.expr.UnaryExpr.Operator.PREFIX_DECREMENT) &&
            effectFree(expression.expression)
        is com.github.javaparser.ast.expr.BinaryExpr -> effectFree(expression.left) && effectFree(expression.right)
        is com.github.javaparser.ast.expr.ConditionalExpr -> effectFree(expression.condition) && effectFree(expression.thenExpr) && effectFree(expression.elseExpr)
        else -> false
    }

    private fun targetArguments(rule: TypeDelta, arguments: List<Type>): com.github.javaparser.ast.NodeList<Type> =
        com.github.javaparser.ast.NodeList(rule.targetTypeArguments.map { template ->
            var projectsWildcard = false
            val target = Regex("@(\\d+)@").replace(template) { match ->
                val source = requireNotNull(arguments.getOrNull(match.groupValues[1].toInt())) {
                    "Generic target projection needs a source argument: ${rule.from}"
                }
                projectsWildcard = projectsWildcard || (source.isWildcardType && template != match.value)
                source.toString()
            }
            // ResourceKey<Item> inhabits ? extends ResourceKey<?>, while the invariant ResourceKey<?> does not accept it.
            val argument = if (projectsWildcard) "? extends $target" else target
            StaticJavaParser.parseClassOrInterfaceType("Projection<$argument>").typeArguments.orElseThrow().single()
        })

    /** Project nested source arguments before a specialization creates its new generic containers. */
    /**
     * A `@MODID@` target names this project's generated package, except a model-generator replica in a unit whose classes
     * inherit a linked library's replicas: that unit names the library's ([Neo2612LinkedDatagenTypes]).
     */
    private fun modIdTarget(rule: TypeDelta, project: Path, datagenOwner: Neo2612LinkedDatagenTypes.Owner?, sharedModelBasePackage: String? = null): TypeDelta = when {
        !rule.to.contains("@MODID@") -> rule
        sharedModelBasePackage != null && rule.from in setOf("net.minecraft.client.model.Model", "net.minecraft.client.model.EntityModel") ->
            rule.copy(to = "$sharedModelBasePackage.${rule.to.substringAfterLast('.')}")
        datagenOwner != null && Neo2612LinkedDatagenTypes.retargets(rule.from, rule.to) -> rule.copy(to = linkedDatagen.target(datagenOwner, rule.to))
        else -> rule.copy(to = rule.to.replace("@MODID@", datagen.modId(project)))
    }

    private fun projectTypeArgument(source: Type, project: Path, datagenOwner: Neo2612LinkedDatagenTypes.Owner?, sharedModelBasePackage: String? = null): Type {
        val copy = source.clone()
        val pairs = source.findAll(ClassOrInterfaceType::class.java).zip(copy.findAll(ClassOrInterfaceType::class.java))
        for ((original, target) in pairs.asReversed()) {
            val candidates = delta.types.filter { it.from.substringAfterLast('.') == original.nameAsString }
            if (candidates.isEmpty()) continue
            val resolved = original.resolve()
            if (!resolved.isReferenceType) continue
            val raw = candidates.singleOrNull { it.from == resolved.asReferenceType().qualifiedName } ?: continue
            val rule = modIdTarget(raw, project, datagenOwner, sharedModelBasePackage)
            if (datagenOwner != null && Neo2612LinkedDatagenTypes.retargets(raw.from, raw.to)) linkedDatagen.requireShipped(datagenOwner, rule.to)
            target.setName(rule.to.substringAfterLast('.'))
            target.setScope(StaticJavaParser.parseClassOrInterfaceType(rule.to.substringBeforeLast('.')))
            if (rule.dropTypeArguments) target.removeTypeArguments()
            else if (rule.targetTypeArguments.isNotEmpty()) target.setTypeArguments(targetArguments(rule,
                target.typeArguments.orElseGet { com.github.javaparser.ast.NodeList() }.toList()))
        }
        return copy
    }

    private val mixinPackageMoveDescriptors: Map<String, Pair<String, Set<String>>> by lazy {
        delta.types
            .filter {
                it.from != it.to &&
                    !it.outsideMixins &&
                    "@MODID@" !in it.to &&
                    !it.to.startsWith("com.modporter.") &&
                    '$' !in it.from &&
                    '$' !in it.to &&
                    it.from.substringAfterLast('.') == it.to.substringAfterLast('.')
            }
            .associate { it.from.replace('.', '/') to (it.to.replace('.', '/') to it.keepNested.toSet()) }
    }

    private fun planLateMixinPackageMoveDescriptors(unit: CompilationUnit): List<() -> Unit> {
        if (mixinPackageMoveDescriptors.isEmpty()) return emptyList()
        val mixinClassAnnotation = "org.spongepowered.asm.mixin.Mixin"
        val mixinMemberAnnotationFqns = setOf(
            "org.spongepowered.asm.mixin.injection.Inject",
            "org.spongepowered.asm.mixin.injection.Redirect",
            "org.spongepowered.asm.mixin.injection.ModifyArg",
            "org.spongepowered.asm.mixin.injection.ModifyArgs",
            "org.spongepowered.asm.mixin.injection.ModifyVariable",
            "org.spongepowered.asm.mixin.injection.ModifyConstant",
            "org.spongepowered.asm.mixin.gen.Accessor",
            "org.spongepowered.asm.mixin.gen.Invoker",
            "org.spongepowered.asm.mixin.Overwrite",
            "com.llamalad7.mixinextras.injector.ModifyExpressionValue",
            "com.llamalad7.mixinextras.injector.ModifyReturnValue",
            "com.llamalad7.mixinextras.injector.ModifyReceiver",
            "com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation",
            "com.llamalad7.mixinextras.injector.v2.WrapWithCondition",
            "com.llamalad7.mixinextras.injector.WrapWithCondition",
            "com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod"
        )
        val mixinMemberSimpleNames = mixinMemberAnnotationFqns.mapTo(mutableSetOf()) { it.substringAfterLast('.') }
        fun resolveAnnotationFqn(ann: com.github.javaparser.ast.expr.AnnotationExpr): String? =
            runCatching { ann.resolve().qualifiedName }.getOrNull()
        val descriptorType = Regex("""L([a-z0-9_]+(?:/[a-z0-9_]+)*/[A-Za-z0-9_]+)(\$[A-Za-z0-9_$]+)?;""")
        fun remap(raw: String): String = descriptorType.replace(raw) { m ->
            val owner = m.groupValues[1]
            val nested = m.groupValues[2]
            val (moved, keepNested) = mixinPackageMoveDescriptors[owner] ?: return@replace m.value
            val firstNested = nested.removePrefix("$").substringBefore('$')
            if (nested.isNotEmpty() && firstNested in keepNested) m.value else "L$moved$nested;"
        }
        val targets = mutableListOf<com.github.javaparser.ast.expr.StringLiteralExpr>()
        for (cls in unit.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            if (cls.annotations.none { resolveAnnotationFqn(it) == mixinClassAnnotation }) continue
            val anns = cls.methods.flatMap { it.annotations } + cls.fields.flatMap { it.annotations }
            for (ann in anns) {
                val annFqn = resolveAnnotationFqn(ann)
                if (annFqn != null && annFqn !in mixinMemberAnnotationFqns) continue
                val lits = ann.findAll(com.github.javaparser.ast.expr.StringLiteralExpr::class.java)
                if (annFqn == null) {
                    if (ann.nameAsString.substringAfterLast('.') in mixinMemberSimpleNames) {
                        for (lit in lits) {
                            val raw = lit.asString()
                            if ('L' in raw && ';' in raw && remap(raw) != raw) {
                                throw IllegalArgumentException(
                                    "Unresolved Mixin member annotation '${ann.nameAsString}' on ${cls.nameAsString} contains moved descriptor literal '$raw'"
                                )
                            }
                        }
                    }
                    continue
                }
                for (lit in lits) {
                    val raw = lit.asString()
                    if ('L' in raw && ';' in raw && remap(raw) != raw) {
                        targets.add(lit)
                    }
                }
            }
        }
        if (targets.isEmpty()) return emptyList()
        return listOf {
            for (lit in targets) {
                if (lit.parentNode.isEmpty) continue
                val current = lit.asString()
                val updated = remap(current)
                if (updated != current) lit.setString(updated)
            }
        }
    }

    companion object {
        private fun loadDelta() = Json.decodeFromString<ApiTypes>(requireNotNull(
            Neo2612ApiTypesPass::class.java.getResourceAsStream("/rules/neoforge1211to2612/api-types.json")
        ).bufferedReader().use { it.readText() })

        fun needsSymbols(project: Path, roots: List<Path> = Neo2612SourceSets.conventionalJavaRoots(project)): Boolean {
            val activeRoots = roots.filter { it.isDirectory() }
            if (activeRoots.isEmpty()) return false
            val names = migratedNames()
            return activeRoots.flatMap { Neo2612SourceSets.javaFiles(it) }
                .any { file -> val active = SourceMask.mask(file.readText()); names.any { it.containsMatchIn(active) } }
        }

        /** Simple names of every 1.21.1 API this backend migrates, as word patterns over masked source. */
        fun migratedNames(): List<Regex> {
            val delta = loadDelta()
            return (delta.types.map { it.from } + delta.methods.map { it.owner } + delta.fields.map { it.owner } +
                listOf(Neo2612ScrollbarTargetCollisions.LEGACY, Neo2612ScrollbarTargetCollisions.TARGET,
                    "net.neoforged.neoforge.registries.DeferredRegister", "net.minecraft.client.renderer.item.ItemProperties",
                    Neo2612GeckoLibControllers.SOURCE_CONTROLLER,
                    "vazkii.botania.api.BotaniaForgeCapabilities", "vazkii.botania.api.item.BlockProvider",
                    "net.neoforged.neoforge.items.IItemHandler",
                    "net.neoforged.neoforge.items.ItemStackHandler",
                    Neo2612ItemHandlerProviders.COMBINED,
                    "net.minecraft.client.particle.ParticleProvider", "com.mojang.serialization.Codec",
                    "net.minecraft.client.renderer.blockentity.BlockEntityRenderer",
                    "net.neoforged.neoforge.client.event.RenderHighlightEvent",
                    "net.neoforged.api.distmarker.OnlyIn",
                    "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent", "net.minecraft.world.InteractionResultHolder",
                    "net.minecraft.client.renderer.ItemBlockRenderTypes", "net.minecraft.world.level.block.RenderShape",
                    "net.minecraft.client.renderer.entity.ItemRenderer", "net.minecraft.client.color.item.ItemColors",
                    "net.minecraft.client.model.MinecartModel", "net.minecraft.world.item.UseAnim",
                    "net.neoforged.neoforge.items.VanillaInventoryCodeHooks", "com.mojang.blaze3d.vertex.BufferUploader",
                    // Neo2612BakedModels: the shapes it transports or fails closed
                    Neo2612BakedModels.MODIFY, Neo2612BakedModels.DISPATCHER, Neo2612BakedModels.SHAPER,
                    *Neo2612BakedModels.PENDING_TYPES.keys.toTypedArray(), *Neo2612BakedModels.GEOMETRY_TYPES.toTypedArray(), Neo2612BakedModels.GEOMETRY_EVENT,
                    Neo2612BakedModels.REGISTER_ADDITIONAL, Neo2612BakedModels.MODEL_RENDERER, Neo2612BakedModels.MODEL_MANAGER, Neo2612BakedModels.ITEM_MODEL_SHAPER,
                    "net.minecraft.client.resources.model.ModelBakery", "MODEL_LISTER", "MISSING_MODEL_VARIANT",
                    // Neo2612LibraryClientContracts and Neo2612LinkedClientContracts
                    "net.minecraft.client.color.item.ItemColor", "net.minecraft.client.color.block.BlockColor",
                    // Neo2612ButtonContracts
                    "net.minecraft.client.gui.components.Button", "net.minecraft.client.gui.components.AbstractButton",
                    // Neo2612IntegratedServerStartTick
                    "net.neoforged.neoforge.event.tick.ServerTickEvent", "net.neoforged.neoforge.event.tick.LevelTickEvent",
                    // Neo2612SpawnEggs
                    "net.neoforged.neoforge.common.DeferredSpawnEggItem", "net.minecraft.world.item.SpawnEggItem",
                    "net.minecraft.world.item.Item", "net.minecraft.world.level.Level", "net.minecraft.world.item.crafting.CustomRecipe",
                    "net.minecraft.world.item.crafting.RecipeSerializer",
                    "net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer",
                    // Neo2612ServerInternals and Neo2612InventoryLists
                    "net.minecraft.world.level.storage.WorldData", "net.minecraft.world.level.storage.PrimaryLevelData",
                    "net.minecraft.server.level.ServerLevel", "net.minecraft.world.entity.player.Inventory",
                    // Neo2612InteractionResults, Neo2612BlockEntityContracts, Neo2612BlockLifecycle
                    "net.minecraft.world.InteractionResult", "net.minecraft.world.level.block.entity.BlockEntity",
                    "net.minecraft.world.level.block.entity.BlockEntityType", "net.minecraft.world.level.LevelAccessor",
                    // Neo2612LootTables: inherited calls may name only a dependency's superclass and the compound method.
                    "net.minecraft.world.RandomizableContainer", "tryLoadLootTable", "trySaveLootTable", "ContextNbtProvider",
                    // Split entity damage and mob callbacks can occur through inferred event receiver types.
                    "hurt", "doHurtTarget", "actuallyHurt",
                    "updateInWaterStateAndDoFluidPushing", "getBaseExperienceReward", "canBeCollidedWith",
                    "checkInsideBlocks", "hasImpulse", "inGround", "getBaseDamage", "lavaHurt",
                    "VillagerTradesEvent", "BasicItemListing",
                    "onMobRemoved",
                    "playNotifySound",
                    "getDescription", "getDescriptionId", "getOrCreateDescriptionId",
                    "Equipable", "canPerformAction", "DEFAULT_SWORD_ACTIONS", "DEFAULT_PICKAXE_ACTIONS", "canElytraFly", "elytraFlightTick",
                    "net.minecraft.world.level.block.EntityBlock", "net.minecraft.world.level.block.BaseEntityBlock",
                    "net.neoforged.neoforge.fluids.capability.templates.FluidTank",
                    // Neo2612GameTests
                    "net.minecraft.gametest.framework.GameTest", "net.neoforged.neoforge.gametest.GameTestHolder",
                    "net.minecraft.gametest.framework.GameTestAssertException",
                    "net.minecraft.gametest.framework.GameTestGenerator",
                    "net.minecraft.gametest.framework.TestFunction",
                    "net.neoforged.neoforge.event.RegisterGameTestsEvent",
                    // Neo2612MathContracts
                    "clampedLerp",
                    // Neo2612NbtContracts
                    "net.minecraft.nbt.TagParser", "parseTag",
                    // Neo2612ItemRecipeContracts
                    "net.minecraft.world.item.crafting.RecipeHolder", "net.minecraft.world.item.ItemStack",
                    Neo2612ExactCustomModelData.OWNER,
                    Neo2612ViewportEvents.VIEWPORT, "ComputeFov",
                    "getShoulderEntityLeft", "getShoulderEntityRight", "setShoulderEntityLeft", "setShoulderEntityRight",
                    "RespawnPosAngle", "getRegistryAccess", "canSetSpawn", "startSleepInBed", "JukeboxPlayable",
                    "NativeImage", "DynamicTexture", "takeScreenshot", "getPixelRGBA", "resizeDisplay", "getRecipeBook",
                    "ImmediateWindowHandler", "InputConstants", "ClipboardManager", "com.mojang.blaze3d.audio.Listener",
                    "ObjectSelectionList", "AbstractSelectionList", "CycleButton",
                    "net.minecraft.world.item.crafting.CraftingRecipe",
                    "net.neoforged.neoforge.common.loot.LootModifier", "net.minecraft.world.food.FoodProperties",
                    "net.minecraft.world.item.crafting.Ingredient",
                    // Neo2612ClientFluids and Neo2612LightCoords
                    "net.neoforged.neoforge.fluids.FluidType", "net.minecraft.client.resources.model.Material", "net.minecraft.world.inventory.InventoryMenu",
                    "net.minecraft.client.renderer.texture.TextureAtlas", "net.minecraft.client.renderer.LightTexture", "net.minecraft.data.models.ItemModelGenerators") + Neo2612GeneralContracts.names + Neo2612RenderStateHelpers.names + Neo2612MixinTargetMethods.names + Neo2612ConstantValues.names + Neo2612ArmorMaterials.names +
                    Neo2612EntityRendering.names + Neo2612ServerCommandContracts.names + Neo2612GuiContracts.names +
                    Neo2612ContainerOpenersContracts.names + Neo2612BlockCallbacks.names + Neo2612BlockCloneContracts.names + Neo2612Ownership.names + Neo2612RenderContracts.names + Neo2612GuiTintContracts.names + Neo2612CommonSetupStacks.names + Neo2612CreativeTabDisplay.names + Neo2612DynamicItemAttributes.names + Neo2612EntityQueries.names + Neo2612EntityLootQueries.names + Neo2612ToolDropQueries.names + Neo2612ToolComponentConstructors.names + Neo2612BrushableBlocks.names + Neo2612EntityTypeTags.names + Neo2612EntityReferences.names + Neo2612AnimalVariants.names + Neo2612EntityAiContracts.names + Neo2612SoundConstants.names + Neo2612ModFilePacks.names + Neo2612GuiHeartState.names + Neo2612RecipeBookContracts.names + Neo2612LegacyDataAndTagContracts.names + Neo2612LegacyClientExtras.names + Neo2612EntityWorldContracts.names + Neo2612ItemComponentApply.names + listOf("isRaining", "isThundering", "setRaining", "AbstractCookingRecipe", "SimpleCookingSerializer", "AbstractBlockStateRecipe", "V3818_3")).distinct()
                .map { Regex("\\b${Regex.escape(it.substringAfterLast('.'))}\\b") } +
                // Neo2612BlockLifecycle: a block class may name nothing but its vanilla block superclass.
                Regex("\\b[A-Z]\\w*Block\\b") + Regex("\\bsoftware\\.bernie\\.geckolib\\.") + Regex("\\borg\\.openjdk\\.nashorn\\.")
        }

        private val REMOVED_SINGLE_IMPORTS = setOf(
            "net.minecraft.client.renderer.ItemModelShaper",
            "net.minecraft.client.renderer.entity.ItemRenderer",
            "net.minecraft.client.color.item.ItemColors",
            "net.minecraft.client.renderer.ItemBlockRenderTypes",
            "net.minecraft.client.model.MinecartModel",
            "net.minecraft.world.item.UseAnim",
            "net.neoforged.neoforge.items.VanillaInventoryCodeHooks",
            "com.mojang.blaze3d.vertex.BufferUploader",
            "com.mojang.blaze3d.vertex.VertexBuffer",
            "net.minecraft.client.renderer.PanoramaRenderer"
        )

        internal fun pruneUnusedRemovedImports(unit: CompilationUnit): Boolean {
            val candidates = unit.imports.filter { imp ->
                !imp.isStatic && !imp.isAsterisk &&
                    (imp.nameAsString in REMOVED_SINGLE_IMPORTS || imp.nameAsString.startsWith("org.openjdk.nashorn."))
            }
            if (candidates.isEmpty()) return false
            val usedTypes = unit.types.flatMap { it.findAll(ClassOrInterfaceType::class.java) }.mapTo(hashSetOf()) { it.nameAsString }
            val usedNames = unit.types.flatMap { it.findAll(NameExpr::class.java) }.mapTo(hashSetOf()) { it.nameAsString }
            val usedAnnotations = unit.types.flatMap { it.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java) }
                .flatMapTo(hashSetOf()) { listOf(it.nameAsString, it.nameAsString.substringBefore('.')) }
            val usedTypeExprs = unit.types.flatMap { it.findAll(com.github.javaparser.ast.expr.TypeExpr::class.java) }
                .flatMapTo(hashSetOf()) { te -> te.type.findAll(ClassOrInterfaceType::class.java).map { it.nameAsString } }
            var removed = false
            for (imp in candidates) {
                val simple = imp.name.identifier
                if (simple !in usedTypes && simple !in usedNames && simple !in usedAnnotations && simple !in usedTypeExprs) {
                    if (imp.remove()) removed = true
                }
            }
            return removed
        }

        private val v2612GeneratedPath = Regex("""^com/modporter/generated/[^/]+/v2612/""")

        private fun isV2612GeneratedPath(relative: String): Boolean = v2612GeneratedPath.containsMatchIn(relative)

        /**
         * Already-migrated 26.1.2 reflective GameTest shims under `com/modporter/generated/gametest/` reference
         * `.v2612.gametest.LegacyReflectiveGameTests` or 26.1.2 `GameTestBatch` and stay untouched on idempotent reruns;
         * 1.21.1 Hop-1 shims (which name removed `TestFunction` / `getTestFunction` / `ensureStructureIsPlaced`) must enter
         * `sourceUnits` so `Neo2612ReflectiveGameTests` replaces them.
         */
        private fun isMigrated2612GameTestShim(relative: String, content: String): Boolean =
            relative.startsWith("com/modporter/generated/gametest/") &&
                (content.contains(".v2612.gametest.LegacyReflectiveGameTests") ||
                    content.contains("net.minecraft.gametest.framework.GameTestBatch"))
    }
}

package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.io.path.*

/**
 * 1.21.1 block render layers on 26.1.2, by pipeline state: each quad of a block of this mod is
 * rendered in the 26.1.2 chunk layer whose discard/blend state is the 1.21.1 layer's
 * (cutoutMipped -> CUTOUT, solid -> SOLID, translucent -> TRANSLUCENT; cutout -> CUTOUT only
 * when no texel of any texture of the block has an alpha in 26..127: 1.21.1 cutout keeps alpha >= 26
 * (0.1 * 255) and 26.1.2 CUTOUT keeps alpha >= 128 (0.5 * 255), so the level-0 decisions agree; only the textures element
 * faces draw are scanned). The layer is 1.21.1's, per block state model: the model's NeoForge render_type (inherited from parents,
 * BlockGeometryBakingContext.getRenderTypeHint; per blockstate variant when a block's models disagree), else the LeavesBlock rule, else a constant
 * ItemBlockRenderTypes.setRenderLayer, else solid. A generated client hook re-states the baked
 * quads; ENTITYBLOCK_ANIMATED constant render shapes become MODEL with particle-only models.
 */
class Neo2612BlockLayers {
    private var used = false
    private val animated = linkedSetOf<String>()
    /** Classes whose getRenderShape chose ENTITYBLOCK_ANIMATED by state (binary name), with the canonical owner of their 1.21.1 twin. */
    private val stateShapes = sortedMapOf<String, String>()
    private val cutoutTargets = linkedSetOf<String?>()
    private val nonSolidTargets = linkedSetOf<String?>()
    private var hasNonSolidLinked = false
    private val registeredBlockPaths = linkedSetOf<String>()
    private val maybeLeavesBlockPaths = linkedSetOf<String>()
    /** Block layer tables of linked libraries (Neo2612LinkedClientContracts) the generated hook consults after this mod's own. */
    private val linked = linkedSetOf<String>()
    private val perQuadModels = sortedSetOf<String>()
    /** Library layer tables whose 1.21.1 fluid layer registrations a linked entry point fed this mod's fluids. */
    private val linkedFluids = linkedSetOf<String>()
    /** Null is the main mod; a non-null owner is a library's source-set mod. [fluidOwnerKnown] distinguishes main from unset. */
    private var fluidOwner: Neo2612GeneratedMixins.Owner? = null
    private var fluidOwnerKnown = false
    private var customItemRenderer: Boolean? = null

    private data class LayerMapInfo(
        val ownerQualifiedName: String,
        val field: VariableDeclarator,
        val renderTypeNode: ClassOrInterfaceType,
        val puts: List<Pair<MethodCallExpr, String>>,
        val initValues: List<Pair<Expression, String>>,
        val reads: List<Pair<MethodCallExpr, Boolean>>
    ) {
        val layers: Set<String> get() = (puts.map { it.second } + initValues.map { it.second }).toSet()
        val hasFluidRead: Boolean get() = reads.any { it.second }
    }

    private var analyzedLayerMapsFor: Collection<CompilationUnit>? = null
    private var analyzedLayerMaps: List<LayerMapInfo> = emptyList()

    private fun factoryLayer(expression: Expression): String? {
        val call = expression as? MethodCallExpr ?: return null
        if (call.arguments.isNotEmpty()) return null
        val declaring = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() ?: return null
        if (declaring != RENDER_TYPE) return null
        return FACTORIES[call.nameAsString]
    }

    private fun layerMaps(project: Path, units: Collection<CompilationUnit>, types: TypeSolver): List<LayerMapInfo> {
        if (Neo2612LibraryClientContracts.isLibrary(project) || units.isEmpty()) return emptyList()
        if (analyzedLayerMapsFor === units) return analyzedLayerMaps
        analyzedLayerMapsFor = units
        val candidates = mutableListOf<LayerMapInfo>()
        for (declUnit in units) {
            for (fieldDecl in declUnit.findAll(FieldDeclaration::class.java)) {
                if (!fieldDecl.isFinal || fieldDecl.variables.size != 1) continue
                val variable = fieldDecl.variables.single()
                val owner = fieldDecl.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
                val ownerFqn = owner.fullyQualifiedName.orElse(null) ?: continue
                val fieldType = variable.type as? ClassOrInterfaceType ?: continue
                val typeArgs = fieldType.typeArguments.orElse(null) ?: continue
                if (typeArgs.size != 2) continue
                val resolvedFieldType = runCatching { fieldType.resolve() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType() ?: continue
                if (resolvedFieldType.qualifiedName != "java.util.Map" &&
                    runCatching { resolvedFieldType.allAncestors.none { it.qualifiedName == "java.util.Map" } }.getOrDefault(true)) continue
                val valueTypeNode = typeArgs[1] as? ClassOrInterfaceType ?: continue
                if (valueTypeNode.nameAsString != "RenderType" || ClientContracts.qualified(valueTypeNode) != RENDER_TYPE) continue
                val init = variable.initializer.orElse(null) ?: continue
                val initValues = mutableListOf<Pair<Expression, String>>()
                val validInit = when (init) {
                    is ObjectCreationExpr -> {
                        val initType = runCatching { init.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                        init.anonymousClassBody.isEmpty && initType in setOf(
                            "java.util.EnumMap", "java.util.HashMap", "java.util.IdentityHashMap", "java.util.LinkedHashMap"
                        ) && (init.arguments.isEmpty() || (initType == "java.util.EnumMap" && init.arguments.size == 1 && init.getArgument(0) is ClassExpr))
                    }
                    is MethodCallExpr -> {
                        val initOwner = runCatching { init.resolve().declaringType().qualifiedName }.getOrNull()
                        if (initOwner == "java.util.Map" && init.nameAsString == "of" && init.arguments.size >= 2 && init.arguments.size % 2 == 0) {
                            (1 until init.arguments.size step 2).all { idx ->
                                val layer = factoryLayer(init.getArgument(idx))
                                if (layer != null) { initValues += init.getArgument(idx) to layer; true } else false
                            }
                        } else false
                    }
                    else -> false
                }
                if (!validInit) continue

                val fieldName = variable.nameAsString
                val puts = mutableListOf<Pair<MethodCallExpr, String>>()
                val reads = mutableListOf<Pair<MethodCallExpr, Boolean>>()
                var escaped = false
                outer@ for (scanUnit in units) {
                    val refs = scanUnit.findAll(Expression::class.java).filter { expr ->
                        (expr is NameExpr && expr.nameAsString == fieldName) ||
                            (expr is FieldAccessExpr && expr.nameAsString == fieldName)
                    }
                    for (ref in refs) {
                        val resolved = runCatching {
                            when (ref) {
                                is NameExpr -> ref.resolve()
                                is FieldAccessExpr -> ref.resolve()
                                else -> null
                            }
                        }.getOrNull()
                        if (resolved == null) {
                            val enclosing = ref.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                            val inheritsOwner = enclosing != null && runCatching {
                                val r = enclosing.resolve()
                                r.qualifiedName == ownerFqn || r.allAncestors.any { it.qualifiedName == ownerFqn }
                            }.getOrDefault(false)
                            if (inheritsOwner) { escaped = true; break@outer }
                            continue
                        }
                        if (!resolved.isField) continue
                        val resolvedField = resolved.asField()
                        if (resolvedField.name != fieldName || resolvedField.declaringType().qualifiedName != ownerFqn) continue
                        val parentCall = ref.parentNode.orElse(null) as? MethodCallExpr
                        if (parentCall == null || parentCall.scope.orElse(null) !== ref) {
                            escaped = true; break@outer
                        }
                        when (parentCall.nameAsString) {
                            "put" -> {
                                if (parentCall.arguments.size != 2 || parentCall.parentNode.orElse(null) !is ExpressionStmt) {
                                    escaped = true; break@outer
                                }
                                val layer = factoryLayer(parentCall.getArgument(1))
                                if (layer == null) { escaped = true; break@outer }
                                puts += parentCall to layer
                            }
                            "get" -> {
                                if (parentCall.arguments.size != 1) { escaped = true; break@outer }
                                val setCall = parentCall.parentNode.orElse(null) as? MethodCallExpr
                                val resolvedSet = setCall?.takeIf {
                                    it.nameAsString == "setRenderLayer" && it.arguments.size == 2 && it.getArgument(1) === parentCall
                                }?.let { runCatching { Neo2612Resolution.method(it, types) }.getOrNull() }
                                if (resolvedSet == null || resolvedSet.declaringType().qualifiedName != RENDER_TYPES) {
                                    escaped = true; break@outer
                                }
                                val target = resolvedSet.getParam(0).type.describe()
                                val isFluid = target == FLUID
                                if (target != "net.minecraft.world.level.block.Block" && !isFluid) {
                                    escaped = true; break@outer
                                }
                                reads += setCall to isFluid
                            }
                            else -> { escaped = true; break@outer }
                        }
                    }
                }
                if (escaped || (puts.isEmpty() && initValues.isEmpty()) || reads.isEmpty()) continue
                val info = LayerMapInfo(ownerFqn, variable, valueTypeNode, puts, initValues, reads)
                if (info.hasFluidRead && info.layers.any { it != "SOLID" && it != "TRANSLUCENT" }) continue
                candidates += info
            }
        }
        analyzedLayerMaps = candidates
        return candidates
    }

    /** Chunk RenderType type arguments of proven constant-factory layer map fields claimed by this rule. */
    fun claims(project: Path, unit: CompilationUnit, units: Collection<CompilationUnit>, types: TypeSolver): List<ClassOrInterfaceType> =
        layerMaps(project, units, types).filter { it.field.findCompilationUnit().orElse(null) === unit }.map { it.renderTypeNode }

    private companion object {
        const val RENDER_TYPES = "net.minecraft.client.renderer.ItemBlockRenderTypes"
        const val RENDER_TYPE = "net.minecraft.client.renderer.RenderType"
        const val FLUID = "net.minecraft.world.level.material.Fluid"
        /** sha256 of net/minecraft/client/renderer/block/FluidRenderer.java in minecraft-patched-26.1.2.126-sources.jar (one `model.layer()` read, in tesselate). */
        const val FLUID_RENDERER_SHA256 = "5a272611631a5b247b3cb584135399c8daff35aec70647e7e31e822a4308d217"
        val FACTORIES = mapOf("solid" to "SOLID", "cutoutMipped" to "CUTOUT_MIPPED", "cutout" to "CUTOUT", "translucent" to "TRANSLUCENT")
        /** NeoForge 1.21.1 NamedRenderTypeManager names whose chunk type has a 26.1.2 pipeline counterpart. */
        val HINTS = mapOf("minecraft:solid" to "SOLID", "minecraft:cutout_mipped" to "CUTOUT_MIPPED", "minecraft:cutout_mipped_all" to "CUTOUT_MIPPED",
            "minecraft:cutout" to "CUTOUT", "minecraft:translucent" to "TRANSLUCENT")
        // Both pinned client SDKs retain the empty air geometry and the same three lectern cuboids.
        val PLATFORM_CUTOUT_MODELS = setOf("minecraft:block/air", "minecraft:block/lectern")
        /** 1.21.1 BlockEntityWithoutLevelRenderer.renderByItem drew these block families in entity scenes. */
        val ENTITY_SCENE_BLOCKS = setOf("net.minecraft.world.level.block.AbstractSkullBlock", "net.minecraft.world.level.block.AbstractBannerBlock",
            "net.minecraft.world.level.block.BedBlock", "net.minecraft.world.level.block.ShulkerBoxBlock")
    }

    private fun pkg(project: Path, owner: Neo2612GeneratedMixins.Owner? = null): String {
        val id = owner?.modId ?: requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) {
            "Block render layers need a literal owning mod_id; a library's runtime hook needs a source-set mod owner"
        }
        return "com.modporter.generated.$id.v2612.client.render"
    }

    private fun claimFluidOwner(owner: Neo2612GeneratedMixins.Owner?) {
        if (fluidOwnerKnown) require(fluidOwner == owner) {
            "Fluid layer runtime is owned by both ${fluidOwner ?: "the main mod"} and ${owner ?: "the main mod"}"
        } else {
            fluidOwner = owner
            fluidOwnerKnown = true
        }
    }

    /** Null means the main source set; a library without a main mod must have one validated non-main owner. */
    private fun runtimeOwner(project: Path): Neo2612GeneratedMixins.Owner? {
        if (Neo2612ModMetadata.modIdOrNull(project) != null) {
            require(!fluidOwnerKnown || fluidOwner == null) { "A project's main fluid layer runtime cannot belong to ${fluidOwner}" }
            return null
        }
        require(fluidOwnerKnown) { "A library has no mod to own its block layer runtime" }
        val owner = requireNotNull(fluidOwner) { "A library's fluid layer runtime needs a non-main source-set mod owner" }
        require(Neo2612ModMetadata.sourceSetOwner(project, owner.sourceSet) == owner && Neo2612ModMetadata.namespaceOwner(project, owner.modId) == owner) {
            "Library fluid layer runtime owner ${owner.modId} in src/${owner.sourceSet} is no longer unique"
        }
        return owner
    }

    /** Whether any source draws items with a custom 1.21.1 renderer, which 1.21.1 also used for ENTITYBLOCK_ANIMATED blocks in entity scenes. */
    private fun customItemRenderer(project: Path): Boolean = customItemRenderer ?: Neo2612SourceSets.conventionalJavaRoots(project)
        .flatMap { Neo2612SourceSets.javaFiles(it) }.any { file ->
            val text = file.readText()
            Regex("""\bextends\s+(?:[\w.]+\.)?BlockEntityWithoutLevelRenderer\b""").containsMatchIn(text) || Regex("""\bgetCustomRenderer\s*\(""").containsMatchIn(text)
        }.also { customItemRenderer = it }

    /** The mod sets 1.21.1 fluid layers or builds fluids of its own (1.21.1 solid unless set). */
    var fluids = false
        private set

    /** Whether [unit] declares or constructs a 1.21.1 Fluid. */
    private fun definesFluids(unit: CompilationUnit): Boolean {
        fun fluid(type: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration?) =
            type != null && runCatching { type.qualifiedName == FLUID || type.allAncestors.any { it.qualifiedName == FLUID } }.getOrDefault(false)
        return unit.findAll(ClassOrInterfaceDeclaration::class.java).any { fluid(runCatching { it.resolve() }.getOrNull()) } ||
            unit.findAll(ObjectCreationExpr::class.java).any { creation ->
                fluid(runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull())
            }
    }

    /** The client mixin that reads this mod's 1.21.1 fluid layers at every fluid tesselation, or null. */
    fun fluidMixin(project: Path): Neo2612GeneratedMixins.Mixin? {
        if (!fluids) return null
        val owner = runtimeOwner(project)
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyFluidLayersMixin.java.template"))
            .bufferedReader().use { it.readText() }.replace("@LAYERS@", "${pkg(project, owner)}.LegacyBlockLayers")
        return Neo2612GeneratedMixins.Mixin("LegacyFluidLayersMixin", source, "net.minecraft.client.renderer.block.FluidRenderer",
            "net/minecraft/client/renderer/block/FluidRenderer.java", FLUID_RENDERER_SHA256, Neo2612GeneratedMixins.Side.CLIENT,
            family = "fluid render layer", owner = owner)
    }

    /** A linked library entry point registers this mod's block in a library table with a constant layer. */
    fun link(table: String, layer: String, block: String?) {
        require(layer in FACTORIES.values)
        linked += table
        if (layer == "CUTOUT") cutoutTargets += block
        if (layer != "SOLID") hasNonSolidLinked = true
        used = true
    }

    /** A source-proven model bridge consumes every registered layer of this block. */
    internal fun requirePerQuadModel(id: String) {
        perQuadModels += id
    }

    /** A linked library entry point registers this mod's fluid in a library table with a constant solid or translucent layer. */
    fun linkFluid(table: String, layer: String, owner: Neo2612GeneratedMixins.Owner? = null) {
        // Solid and translucent are the same pipeline state on both sides (as for the mod's own fluid registrations).
        require(layer == "SOLID" || layer == "TRANSLUCENT") { "1.21.1 $layer fluid layer has no proven 26.1.2 pipeline counterpart (cutout alpha 0.1 against 0.5)" }
        claimFluidOwner(owner)
        linkedFluids += table
        fluids = true
        used = true
    }

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver, units: Collection<CompilationUnit> = emptyList()): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val maps = layerMaps(project, units, types)
        val mapSetCalls = java.util.IdentityHashMap<MethodCallExpr, LayerMapInfo>()
        for (info in maps) {
            for ((readCall, _) in info.reads) mapSetCalls[readCall] = info
        }
        var touchedRenderTypes = false
        for (info in maps) {
            if (info.field.findCompilationUnit().orElse(null) === unit) {
                val pkg = pkg(project)
                val allLayers = info.layers
                if (info.hasFluidRead) {
                    claimFluidOwner(null)
                    fluids = true
                }
                if ("CUTOUT" in allLayers) cutoutTargets += null
                if (allLayers.any { it != "SOLID" }) nonSolidTargets += null
                used = true
                touchedRenderTypes = true
                val originalType = ClientContracts.declaredType(info.field)
                actions += { ClientContracts.retype(info.field, "RenderType", "$pkg.LegacyBlockLayers.Layer", originalType) }
                for ((valueExpr, layer) in info.initValues) {
                    actions += { valueExpr.replace(StaticJavaParser.parseExpression("$pkg.LegacyBlockLayers.Layer.$layer")) }
                }
            }
            for ((putCall, layer) in info.puts) {
                if (putCall.findCompilationUnit().orElse(null) !== unit) continue
                val pkg = pkg(project)
                used = true
                touchedRenderTypes = true
                actions += { putCall.setArgument(1, StaticJavaParser.parseExpression("$pkg.LegacyBlockLayers.Layer.$layer")) }
            }
        }
        // A library's own registrations are recorded in its generated table (Neo2612LibraryClientContracts).
        val calls = if (Neo2612LibraryClientContracts.isLibrary(project)) emptyList()
            else unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "setRenderLayer" }
        for (call in calls) {
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != RENDER_TYPES) continue
            val pkg = pkg(project)
            require(call.arguments.size == 2) { "Block render layer registration needs a block and a constant chunk type: $call" }
            val target = resolved.getParam(0).type.describe()
            val fluid = target == FLUID
            require(target == "net.minecraft.world.level.block.Block" || fluid) { "Block render layer registration needs a block and a constant chunk type: $call" }
            val mapped = mapSetCalls[call]
            if (mapped != null) {
                if (fluid) {
                    claimFluidOwner(null)
                    fluids = true
                }
                used = true
                touchedRenderTypes = true
                actions += {
                    call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBlockLayers"))
                    call.setName(if (fluid) "fluid" else "block")
                }
                continue
            }
            val type = call.getArgument(1) as? MethodCallExpr
            val factory = type?.takeIf { it.arguments.isEmpty() && runCatching { it.resolve().declaringType().qualifiedName }.getOrNull() == RENDER_TYPE }?.nameAsString
            val layer = FACTORIES[factory] ?: throw IllegalArgumentException("Block render layer is not a constant chunk type with a 26.1.2 pipeline counterpart: $call")
            if (fluid) {
                // Solid and translucent are the same pipeline state on both sides; 1.21.1 cutout kept texel alpha >= 26
                // and 26.1.2 CUTOUT keeps alpha >= 128, and fluid textures are not scanned.
                require(layer == "SOLID" || layer == "TRANSLUCENT") { "1.21.1 $layer fluid layer has no proven 26.1.2 pipeline counterpart (cutout alpha 0.1 against 0.5): $call" }
                claimFluidOwner(null)
                fluids = true
            } else {
                if (layer == "CUTOUT") cutoutTargets += blockName(call.getArgument(0))
                if (layer != "SOLID") nonSolidTargets += blockName(call.getArgument(0))
            }
            used = true
            actions += {
                call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBlockLayers"))
                call.setName(if (fluid) "fluid" else "block")
                call.setArgument(1, StaticJavaParser.parseExpression("$pkg.LegacyBlockLayers.Layer.$layer"))
            }
        }
        if (calls.isNotEmpty() || touchedRenderTypes) actions += {
            ClientContracts.dropUnused(unit, setOf("ItemBlockRenderTypes", "RenderType"))
        }
        // Scan literal-named block registrations to know which blocks are proven not to extend LeavesBlock.
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.arguments.size < 2) continue
            val literal = call.getArgument(0) as? StringLiteralExpr ?: continue
            val supplier = call.getArgument(1)
            val createdTypes = when (supplier) {
                is LambdaExpr -> supplier.findAll(ObjectCreationExpr::class.java)
                    .filter { it.findAncestor(LambdaExpr::class.java).orElse(null) === supplier }.map { it.type }
                is MethodReferenceExpr -> if (supplier.identifier == "new" && supplier.scope.isTypeExpr) listOf(supplier.scope.asTypeExpr().type) else emptyList()
                else -> emptyList()
            }
            if (createdTypes.isEmpty()) continue
            val resolvedTypes = createdTypes.map { type -> runCatching { type.resolve().asReferenceType() }.getOrNull() }
            if (resolvedTypes.any { rt -> rt != null && (rt.qualifiedName == "net.minecraft.world.level.block.Block" ||
                    runCatching { rt.allAncestors.any { it.qualifiedName == "net.minecraft.world.level.block.Block" } }.getOrDefault(false)) }) {
                val path = literal.asString()
                registeredBlockPaths += path
                if (resolvedTypes.any { rt -> rt == null || rt.qualifiedName == "net.minecraft.world.level.block.LeavesBlock" ||
                        runCatching { rt.allAncestors.any { it.qualifiedName == "net.minecraft.world.level.block.LeavesBlock" } }.getOrDefault(true) }) {
                    maybeLeavesBlockPaths += path
                }
            }
        }
        // A mod's own fluids drew solid in 1.21.1 unless it set their layer; 26.1.2 would choose by texture transparency.
        if (!fluids && !Neo2612LibraryClientContracts.isLibrary(project) && Neo2612ModMetadata.modIdOrNull(project) != null && definesFluids(unit)) {
            claimFluidOwner(null)
            fluids = true
            used = true
        }
        // ENTITYBLOCK_ANIMATED: a constant render shape keeps MODEL and a particle-only model; a shape chosen by the
        // state's own properties and constants keeps its 1.21.1 body as a static twin (Neo2612RenderShapeTwins).
        val twins = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodDeclaration, Boolean>())
        for (access in unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == "ENTITYBLOCK_ANIMATED" }) {
            if (Neo2612RenderShapeQueries.isComparisonOperand(access)) continue
            val declaration = runCatching { access.resolve() }.getOrNull() ?: continue
            if (!declaration.isEnumConstant && !declaration.isField) continue
            val owner = if (declaration.isEnumConstant) declaration.asEnumConstant().type.describe() else declaration.asField().declaringType().qualifiedName
            if (owner != "net.minecraft.world.level.block.RenderShape") continue
            val returned = access.parentNode.orElse(null) as? ReturnStmt
            val found = access.findAncestor(MethodDeclaration::class.java).orElse(null)
            val renderShape = found != null && found.nameAsString == "getRenderShape" && found.parameters.size == 1 && !found.isStatic &&
                runCatching { found.getParameter(0).type.resolve().describe() }.getOrNull() == "net.minecraft.world.level.block.state.BlockState"
            val method = found?.takeIf { renderShape }
            val constant = method != null && returned != null && method.body.orElse(null)?.statements?.singleOrNull() === returned
            val impurity = if (method != null && !constant) Neo2612RenderShapeTwins.impurity(method) else null
            require(method != null && (constant || impurity == null)) {
                "ENTITYBLOCK_ANIMATED needs a getRenderShape(BlockState) returning a constant or reading only its own state's properties and constants " +
                    "to prove its per-state model: ${found?.declarationAsString ?: access}" + (impurity?.let { " (reads `$it`)" } ?: "")
            }
            val type = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
            val resolvedType = type.resolve()
            val ancestors = resolvedType.allAncestors.map { it.qualifiedName }
            require(ancestors.none { it in ENTITY_SCENE_BLOCKS } || entitySceneFamily(type, resolvedType.qualifiedName)) {
                "ENTITYBLOCK_ANIMATED block of a family 1.21.1 drew in entity scenes needs a 26.1.2 block model: ${type.nameAsString}"
            }
            require(entitySceneTransport || !customItemRenderer(project)) {
                "ENTITYBLOCK_ANIMATED block may be drawn in entity scenes by a 1.21.1 custom item renderer; its 26.1.2 block model is unproven: ${type.nameAsString}"
            }
            val pkg = pkg(project)
            check(pkg.isNotEmpty())
            used = true
            if (!constant) {
                if (twins.add(method)) {
                    stateShapes[binaryName(type, resolvedType.qualifiedName)] = Neo2612RenderShapeTwins.canonical(method)
                    actions += Neo2612RenderShapeTwins.plan(method)
                }
                continue
            }
            animated += resolvedType.qualifiedName.let { name -> binaryName(type, name) }
            actions += { access.replace(StaticJavaParser.parseExpression("net.minecraft.world.level.block.RenderShape.MODEL")) }
        }
        // Classes inheriting a vanilla 1.21.1 ENTITYBLOCK_ANIMATED (Neo2612InheritedRenderShapes) take the same model and gates.
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val vanilla = inheritedAnimated[type.fullyQualifiedName.orElse(null) ?: continue] ?: continue
            val resolvedType = type.resolve()
            require(resolvedType.allAncestors.none { it.qualifiedName in ENTITY_SCENE_BLOCKS } || entitySceneFamily(type, resolvedType.qualifiedName)) {
                "ENTITYBLOCK_ANIMATED block (inherited from $vanilla) of a family 1.21.1 drew in entity scenes needs a 26.1.2 block model: ${type.nameAsString}"
            }
            require(entitySceneTransport || !customItemRenderer(project)) {
                "ENTITYBLOCK_ANIMATED block (inherited from $vanilla) may be drawn in entity scenes by a 1.21.1 custom item renderer; its 26.1.2 block " +
                    "model is unproven: ${type.nameAsString}"
            }
            check(pkg(project).isNotEmpty())
            animated += binaryName(type, resolvedType.qualifiedName)
            used = true
        }
        return actions
    }

    /** Topmost project classes inheriting a vanilla 1.21.1 ENTITYBLOCK_ANIMATED (qualified name), with that vanilla class. */
    var inheritedAnimated: Map<String, String> = emptyMap()

    /**
     * Set when the 1.21.1 custom item renderers of this mod are transported (Neo2612BlockEntityRenderers): entity scenes
     * then draw ENTITYBLOCK_ANIMATED states through them as 1.21.1 renderSingleBlock did (Neo2612BakedModels,
     * LegacyEntityBlockModels), so a custom item renderer no longer leaves their 26.1.2 block model unproven.
     */
    var entitySceneTransport = false

    /**
     * Entity-scene family blocks (qualified names) whose every instance's item is proven to supply a custom renderer
     * (Neo2612LibraryReplicas.entitySceneBlocks): 1.21.1 drew them through that renderer, never through the vanilla
     * BlockEntityWithoutLevelRenderer family branch, so they take the same model as other ENTITYBLOCK_ANIMATED blocks.
     */
    var provenEntitySceneBlocks: Set<String> = emptySet()

    /** Binary names of the [provenEntitySceneBlocks] this mod declares; the entity-scene model asserts their custom renderer. */
    val entitySceneFamilies = linkedSetOf<String>()

    internal fun animatedEntries(): String = animated.joinToString(", ") { "\"$it\"" }

    internal fun stateShapeEntries(): String = stateShapes.entries.joinToString(",\n        ") { (binary, canonical) ->
        "Map.entry(\"$binary\", (java.util.function.Function<BlockState, String>) $canonical::${Neo2612RenderShapeTwins.TWIN})"
    }

    private fun entitySceneFamily(type: ClassOrInterfaceDeclaration, qualified: String): Boolean =
        (qualified in provenEntitySceneBlocks).also { if (it) entitySceneFamilies += binaryName(type, qualified) }

    /** Whether some block of this mod has ENTITYBLOCK_ANIMATED states (constant, inherited or by state). */
    val entityBlockAnimated: Boolean get() = animated.isNotEmpty() || stateShapes.isNotEmpty()

    /** Nested classes use `$` in Class.getName(). */
    private fun binaryName(type: ClassOrInterfaceDeclaration, qualified: String): String {
        val nesting = generateSequence(type.parentNode.orElse(null)) { it.parentNode.orElse(null) }.filterIsInstance<ClassOrInterfaceDeclaration>().count()
        var name = qualified
        repeat(nesting) { val index = name.lastIndexOf('.'); name = name.substring(0, index) + "$" + name.substring(index + 1) }
        return name
    }

    /** The registry path of `FIELD.get()` for a field registered with a literal name, or null when the block is not statically known. */
    private fun blockName(expression: Expression): String? {
        val call = expression as? MethodCallExpr ?: return null
        if (call.nameAsString != "get" || call.arguments.isNotEmpty()) return null
        val field = call.scope.orElse(null) ?: return null
        val declaration = runCatching { (field as? NameExpr)?.resolve() ?: (field as? FieldAccessExpr)?.resolve() }.getOrNull() ?: return null
        if (!declaration.isField) return null
        val variable = declaration.asField().toAst().orElse(null)?.let { node ->
            (node as? com.github.javaparser.ast.body.FieldDeclaration)?.variables?.singleOrNull { it.nameAsString == declaration.name } ?: node as? com.github.javaparser.ast.body.VariableDeclarator
        } ?: return null
        val initializer = variable.initializer.orElse(null) as? MethodCallExpr ?: return null
        return (initializer.arguments.firstOrNull() as? StringLiteralExpr)?.asString()
    }

    private val roots = { project: Path -> listOf(project.resolve("src/main/resources"), project.resolve("src/generated/resources")).filter { it.isDirectory() } }

    private fun json(path: Path): JsonObject? = runCatching { Json.parseToJsonElement(path.readText()).jsonObject }.getOrNull()

    private fun asset(project: Path, id: String, folder: String, extension: String): Path? {
        val namespace = id.substringBefore(':', "minecraft"); val path = id.substringAfter(':')
        return roots(project).map { it.resolve("assets/$namespace/$folder/$path.$extension") }.firstOrNull { it.isRegularFile() }
    }

    private fun modelId(id: String, modId: String) = if (':' in id) id else "minecraft:$id"

    private val hintCache = mutableMapOf<String, String?>()

    /** The model's NeoForge 1.21.1 render_type name, inherited through parents (BlockGeometryBakingContext.getRenderTypeHint), or null. */
    private fun hint(project: Path, id: String, modId: String, depth: Int = 0): String? = hintCache.getOrPut(id) {
        require(depth < 64) { "Model parent chain does not end: $id" }
        val file = asset(project, id, "models", "json") ?: return@getOrPut null
        val model = json(file) ?: return@getOrPut null
        model["render_type"]?.jsonPrimitive?.content?.let { name -> return@getOrPut modelId(name, modId) }
        model["parent"]?.jsonPrimitive?.content?.let { hint(project, modelId(it, modId), modId, depth + 1) }
    }

    /** Model id -> the 26.1.2 layer of its 1.21.1 render_type ("" when it has none), for every model a blockstate of this mod names. */
    private val modelHintLayers = linkedMapOf<String, String>()

    private data class MultipartSelectorSpec(val whenJson: String, val layer: String)

    /**
     * Blocks whose multipart selectors use different 1.21.1 render_types across selectors: ordered selector specs
     * (when JSON, or "" when unconditional, plus layer name, or "" when falling back to block's default layer).
     */
    private val multipartLayers = linkedMapOf<String, List<MultipartSelectorSpec>>()

    /**
     * Blocks whose models disagree on their 1.21.1 render_type: blockstate variant key -> the layer of that variant's model
     * ("" when the model has none). NeoForge 1.21.1 chose the chunk layer per baked model: SimpleBakedModel.getRenderTypes
     * returned the model's own render_type and fell back to ItemBlockRenderTypes.getRenderLayers(state) without one, and
     * SectionCompiler drew each block state's model in the layers it returned.
     */
    private val variantLayers = linkedMapOf<String, Map<String, String>>()

    private fun isProvenDefaultSolid(modId: String, blockId: String): Boolean {
        if (!blockId.startsWith("$modId:")) return false
        val path = blockId.substringAfter(':')
        return !hasNonSolidLinked && null !in nonSolidTargets && path !in nonSolidTargets &&
            path in registeredBlockPaths && path !in maybeLeavesBlockPaths
    }

    private fun hasCustomLoader(project: Path, modelId: String, modId: String): Boolean {
        var current: String? = modelId
        var depth = 0
        while (current != null && depth++ < 64) {
            val model = asset(project, current, "models", "json")?.let(::json) ?: return false
            if ("loader" in model) return true
            current = model["parent"]?.jsonPrimitive?.content?.let { modelId(it, modId) }
        }
        return false
    }

    /** Project errors and the block -> layer table of model render_type, resolved as NeoForge 1.21.1 did. */
    private fun modelLayers(project: Path, modId: String, errors: MutableList<String>): Map<String, String> {
        val result = linkedMapOf<String, String>()
        // "?" marks a model whose render_type is unreadable or has no counterpart (already an error).
        fun layerOf(model: String, block: String): String? = modelHintLayers.getOrPut(model) {
            val name = runCatching { hint(project, model, modId) }.getOrElse { failure -> errors += failure.message ?: "$failure"; return@getOrPut "?" }
            if (name == null) "" else HINTS[name] ?: run { errors += "Model render_type $name of $block has no 26.1.2 pipeline counterpart"; "?" }
        }.ifEmpty { null }
        for (block in blockModels(project, modId)) {
            for (model in block.value.distinct()) layerOf(model, block.key)
            val defaultSolid = isProvenDefaultSolid(modId, block.key)
            fun effectiveLayer(model: String): String? = layerOf(model, block.key) ?: if (defaultSolid) "SOLID" else null
            // Unreadable chains are errors from layerOf.
            val effective = block.value.map { effectiveLayer(it) ?: "" }.toSet()
            if (effective.size > 1) {
                variantTable(project, modId, block.key) { model, _ -> effectiveLayer(model) }?.let { variantLayers[block.key] = it }
                    ?: multipartTable(project, modId, block.key) { model, _ -> effectiveLayer(model) }?.let { multipartLayers[block.key] = it }
                    ?: run { errors += "Block models of ${block.key} disagree on their 1.21.1 render_type within one block state (multipart parts, weighted variants or differing blockstate files): ${block.value.map { runCatching { hint(project, it, modId) }.getOrNull() }.toSet().joinToString()}" }
                continue
            }
            val single = effective.singleOrNull() ?: continue
            if (single.isEmpty() || single == "?" || block.value.none { layerOf(it, block.key) != null }) continue
            result[block.key] = single
        }
        return result
    }

    /**
     * Per-selector layer table of a multipart blockstate whose selectors use distinct 1.21.1 render_types while every
     * selector's own models agree on one layer. In 26.1.2 MultiPartModel.collectParts emits one part per matched selector
     * (SingleVariant and WeightedVariants each add one part) so MultipartLayered maps parts 1:1 with matched selectors.
     */
    private fun multipartTable(project: Path, modId: String, block: String, layerOf: (String, String) -> String?): List<MultipartSelectorSpec>? {
        val path = block.substringAfter(':')
        val states = roots(project).mapNotNull { root -> root.resolve("assets/$modId/blockstates/$path.json").takeIf { it.isRegularFile() }?.let(::json) }
        val state = states.distinct().singleOrNull() ?: return null
        if ("variants" in state) return null
        val parts = (state["multipart"] as? JsonArray)?.takeIf { it.isNotEmpty() } ?: return null
        val specs = mutableListOf<MultipartSelectorSpec>()
        for (part in parts) {
            val obj = part as? JsonObject ?: return null
            val apply = obj["apply"] ?: return null
            val models = when (apply) {
                is JsonObject -> listOf(apply)
                is JsonArray -> apply.takeIf { it.isNotEmpty() }?.map { it as? JsonObject ?: return null } ?: return null
                else -> return null
            }.map { modelId(it["model"]?.jsonPrimitive?.content ?: return null, modId) }
            if (models.any { hasCustomLoader(project, it, modId) }) return null
            val singleLayer = models.map { layerOf(it, block) ?: "" }.toSet().singleOrNull() ?: return null
            if (singleLayer == "?") return null
            val whenElem = obj["when"]
            val whenJson = when {
                whenElem == null -> ""
                whenElem is JsonObject -> Json.encodeToString(JsonObject.serializer(), whenElem)
                else -> return null
            }
            specs += MultipartSelectorSpec(whenJson, singleLayer)
        }
        return specs
    }

    /**
     * The variant key -> layer table of a block whose models disagree, or null when one block state can draw models with
     * different 1.21.1 render types (multipart parts or weighted variant lists) or its blockstate files differ between roots.
     * 1.21.1 and 26.1.2 both refuse overlapping variant keys (BlockStateModelLoader, BlockStateModelDispatcher), so every
     * loaded state takes its model from exactly one key; the generated hook matches it with 26.1.2's VariantSelector.
     */
    private fun variantTable(project: Path, modId: String, block: String, layerOf: (String, String) -> String?): Map<String, String>? {
        val path = block.substringAfter(':')
        val states = roots(project).mapNotNull { root -> root.resolve("assets/$modId/blockstates/$path.json").takeIf { it.isRegularFile() }?.let(::json) }
        val state = states.distinct().singleOrNull() ?: return null
        if ("multipart" in state) return null
        val variants = state["variants"] as? JsonObject ?: return null
        val table = linkedMapOf<String, String>()
        for ((key, value) in variants) {
            val models = when (value) {
                is JsonObject -> listOf(value)
                is JsonArray -> value.map { it as? JsonObject ?: return null }
                else -> return null
            }.map { modelId(it["model"]?.jsonPrimitive?.content ?: return null, modId) }
            val layers = models.map { layerOf(it, block) ?: "" }.toSet()
            table[key] = layers.singleOrNull() ?: return null
        }
        return table
    }

    /** Block id -> every model its blockstate file names (variants and multipart). */
    private fun blockModels(project: Path, modId: String): Map<String, List<String>> {
        val result = linkedMapOf<String, MutableList<String>>()
        for (root in roots(project)) {
            val folder = root.resolve("assets/$modId/blockstates")
            if (!folder.isDirectory()) continue
            Files.walk(folder).use { files -> files.filter { it.isRegularFile() && it.extension == "json" }.sorted().toList() }.forEach { file ->
                val id = "$modId:" + folder.relativize(file).toString().replace('\\', '/').removeSuffix(".json")
                val state = json(file) ?: return@forEach
                val models = result.getOrPut(id) { mutableListOf() }
                fun collect(element: JsonElement?) {
                    when (element) {
                        is JsonArray -> element.forEach(::collect)
                        is JsonObject -> element["model"]?.jsonPrimitive?.content?.let { models += modelId(it, modId) }
                        else -> {}
                    }
                }
                state["variants"]?.jsonObject?.values?.forEach(::collect)
                state["multipart"]?.jsonArray?.forEach { part -> collect(part.jsonObject["apply"]) }
            }
        }
        return result
    }

    /** Every texture a model resolves, through parents and #references, as NeoForge 1.21.1 BlockModel did. */
    private fun textures(project: Path, modelId: String, modId: String): Set<String>? {
        val maps = mutableListOf<JsonObject>()
        var current: String? = modelId
        var depth = 0
        while (current != null && depth++ < 64) {
            val file = asset(project, current, "models", "json") ?: return if (maps.isEmpty()) null else resolve(maps, modId)
            val model = json(file) ?: return null
            model["textures"]?.jsonObject?.let { maps += it }
            current = model["parent"]?.jsonPrimitive?.content?.let { modelId(it, modId) }
        }
        return resolve(maps, modId)
    }

    private fun resolve(maps: List<JsonObject>, modId: String): Set<String> = maps.flatMap { it.keys }.toSet().mapNotNull { slot(maps, it, modId) }.toSet()

    /** The texture a slot names through #references (BlockModel.getMaterial / TextureSlots), or null when it resolves to nothing here. */
    private fun slot(maps: List<JsonObject>, key: String, modId: String, depth: Int = 0): String? {
        if (depth > 32) return null
        val raw = maps.firstNotNullOfOrNull { it[key] } ?: return null
        val text = (raw as? JsonPrimitive)?.content ?: (raw as? JsonObject)?.get("sprite")?.jsonPrimitive?.content ?: return null
        return if (text.startsWith("#")) slot(maps, text.substring(1), modId, depth + 1) else modelId(text, modId)
    }

    /**
     * The textures the model's element faces draw into a chunk layer, or every texture of the model ([textures]) when its
     * geometry is not provable from this project's files. 1.21.1 BlockModel.bake baked each face of getElements() (the
     * first model of the parent chain with a non-empty list) with getMaterial(face.texture) and read the particle slot only
     * for SimpleBakedModel's particle icon; 26.1.2 bakes the faces of ResolvedModel.findTopGeometry (the first model with an
     * "elements" key, CuboidModel.Deserializer) through MaterialBaker.resolveSlot(face.texture) and the particle slot only
     * through resolveParticleMaterial. SectionCompiler meshes only quads on both sides, so a slot no face names (the
     * particle slot, unless a face references #particle) never reaches a chunk layer. Both versions' element choices are
     * scanned.
     */
    private fun drawnTexturesFromChain(chain: List<JsonObject>, complete: Boolean, modId: String, fallback: () -> Set<String>?): Set<String>? {
        // NeoForge custom geometry (1.21.1 BlockGeometryBakingContext inherits it through parents) has no element faces to read here.
        if (chain.isEmpty() || chain.any { "loader" in it }) return fallback()
        val legacy = chain.firstOrNull { (it["elements"] as? JsonArray)?.isNotEmpty() == true }
        val target = chain.firstOrNull { "elements" in it }
        if ((legacy == null || target == null) && !complete) return fallback()
        val maps = chain.mapNotNull { it["textures"] as? JsonObject }
        val result = linkedSetOf<String>()
        for (geometry in listOfNotNull(legacy, target).distinct()) {
            val elements = geometry["elements"] as? JsonArray ?: return fallback()
            for (element in elements) {
                val faces = (element as? JsonObject)?.get("faces") as? JsonObject ?: continue
                for (face in faces.values) {
                    val reference = ((face as? JsonObject)?.get("texture") as? JsonPrimitive)?.content ?: return fallback()
                    // An unresolvable slot is the opaque missing sprite on both sides, unless a parent outside this project defines it.
                    result += slot(maps, reference.removePrefix("#"), modId) ?: if (complete) continue else return fallback()
                }
            }
        }
        return result
    }

    private fun vanillaDrawnTextures(modelId: String): Set<String>? {
        val chain = mutableListOf<JsonObject>()
        var current: String? = modelId
        while (current != null && chain.size < 64) {
            val model = Neo2612VanillaModelRoots.lookup(current) ?: break
            chain += model
            current = model["parent"]?.jsonPrimitive?.content?.let { modelId(it, "minecraft") }
        }
        if (chain.isEmpty()) return null
        val maps = chain.mapNotNull { it["textures"] as? JsonObject }
        return drawnTexturesFromChain(chain, current == null, "minecraft") { resolve(maps, "minecraft") }
    }

    private fun drawnTextures(project: Path, modelId: String, modId: String): Set<String>? {
        val chain = mutableListOf<JsonObject>()
        var current: String? = modelId
        while (current != null && chain.size < 64) {
            val model = asset(project, current, "models", "json")?.let { json(it) ?: return null } ?: break
            chain += model
            current = model["parent"]?.jsonPrimitive?.content?.let { modelId(it, modId) }
        }
        if (chain.isEmpty()) return vanillaDrawnTextures(modelId)
        return drawnTexturesFromChain(chain, current == null, modId) { textures(project, modelId, modId) }
    }

    /**
     * Blocks whose every block state variant the legacy baked model family rewrites to 1.21.1 custom geometry
     * (Neo2612BakedModels.geometryBlocks): LegacyBlockModelBridge draws their cutout quads from alpha-binarized sprite
     * copies, so the texture scan does not apply to them.
     */
    var binarizedBlocks: Set<String> = emptySet()
        set(value) {
            if (value != field) analysis = null
            field = value
        }

    /** Native model parts can use the same blocks-atlas coverage copies as custom geometry. */
    var copyNativeCutoutSprites = false
        set(value) {
            if (value != field) analysis = null
            field = value
        }

    /** True when the pipeline wires Neo2612CutoutAtlas so project partial-alpha cutout PNGs can be auto-binarized. */
    var allowNativeCutoutBinarization = false
        set(value) {
            if (value != field) analysis = null
            field = value
        }
    private var autoNativeCutoutSprites = false
    val usesNativeCutoutSprites: Boolean get() = copyNativeCutoutSprites || autoNativeCutoutSprites

    private fun canAttachCutoutAtlas(project: Path): Boolean {
        val main = project.resolve("src/main/resources")
        val shipped = roots(project).distinct().map { it.resolve(Neo2612CutoutAtlas.ATLAS) }.filter { it.isRegularFile() }
        return shipped.isEmpty() || (shipped.size == 1 && shipped.single().toAbsolutePath().normalize() == main.resolve(Neo2612CutoutAtlas.ATLAS).toAbsolutePath().normalize())
    }

    /** 1.21.1 cutout discarded alpha < 0.1 (byte < 26) and 26.1.2 CUTOUT discards alpha < 0.5 (byte < 128): they differ only on 26..127. */
    private fun cutoutErrors(project: Path, modId: String): List<String> {
        val models = blockModels(project, modId)
        val canBinarize = allowNativeCutoutBinarization && canAttachCutoutAtlas(project)
        // A model's own render_type decides its layer; a model without one draws in the block's ItemBlockRenderTypes layer
        // (a constant cutout registration of a named block, or of an unknown block, which may be any of them).
        val targets = cutoutTargets.filterNotNull().map { "$modId:$it" }.toSet()
        val blocks = linkedSetOf<String>().apply { addAll(targets); addAll(models.keys) }
        val errors = mutableListOf<String>()
        for (block in blocks) {
            if (block in binarizedBlocks) continue
            val defaultCutout = null in cutoutTargets || block in targets
            val ids = models[block] ?: run { if (block in targets) errors += "Cutout block $block has no blockstate definition to scan its textures"; null } ?: continue
            for (model in ids.distinct()) {
                val layer = modelHintLayers[model]
                if (!(layer == "CUTOUT" || (layer.isNullOrEmpty() && defaultCutout))) continue
                if (copyNativeCutoutSprites && (model in PLATFORM_CUTOUT_MODELS ||
                        asset(project, model, "models", "json")?.let(::json) != null)) continue
                val textures = drawnTextures(project, model, modId) ?: run { errors += "Cutout block $block uses a model this port cannot read: $model"; null } ?: continue
                for (texture in textures) {
                    val file = asset(project, texture, "textures", "png")
                    if (file == null) {
                        // A vanilla texture is proven by the scan of both client jars (in 26.1.2 under its proven
                        // counterpart when 26.1.2 renamed it, Neo2612VanillaResources); anything else is not.
                        if (texture in vanillaBinary) continue
                        val reason = vanillaExcluded[texture]?.let { "; vanilla scan: $it" }
                            ?: if (texture in Neo2612VanillaResources.textures.absent) "; 26.1.2 has no proven counterpart of this 1.21.1 vanilla texture" else ""
                        errors += "Cutout block $block uses texture $texture outside this project with an alpha in 26..127 or no scan in 1.21.1 and 26.1.2$reason"
                        continue
                    }
                    val image = runCatching { ImageIO.read(file.toFile()) }.getOrNull() ?: run { errors += "Cutout texture $texture cannot be read"; null } ?: continue
                    val alphas = sortedSetOf<Int>()
                    for (y in 0 until image.height) for (x in 0 until image.width) {
                        val alpha = image.getRGB(x, y) ushr 24
                        if (alpha in 26..127) alphas += alpha
                    }
                    if (alphas.isNotEmpty()) {
                        if (canBinarize && asset(project, model, "models", "json")?.let(::json) != null) {
                            autoNativeCutoutSprites = true
                        } else {
                            errors += "Cutout block $block texture $texture has alpha in 26..127 (${alphas.take(8).joinToString()}${if (alphas.size > 8) ", ..." else ""}); 1.21.1 cutout keeps it and 26.1.2 CUTOUT discards it"
                        }
                    }
                }
            }
        }
        return errors.distinct()
    }

    /** Vanilla block textures with no alpha in 26..127 in both the 1.21.1 and the 26.1.2 client jar. */
    private val vanillaScan by lazy {
        Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/vanilla-block-texture-alpha.json"))
            .bufferedReader().use { it.readText() }).jsonObject.also { scan ->
            require(scan["from"]?.jsonPrimitive?.content == "neoforge@1.21.1" && scan["to"]?.jsonPrimitive?.content == "neoforge@26.1.2")
            require(listOf("sourceSha256", "targetSha256").all { scan[it]?.jsonPrimitive?.content?.matches(Regex("[0-9a-f]{64}")) == true })
            require(scan["condition"]?.jsonPrimitive?.content == "no texel alpha in 26..127")
        }
    }
    /** Each scanned id names the 26.1.2 texture its 26.1.2 scan read: itself, or its proven rename (vanilla-resource-renames.json). */
    private val vanillaBinary by lazy {
        require(vanillaScan["sourceSha256"]?.jsonPrimitive?.content == Neo2612VanillaResources.sourceSha256 &&
            vanillaScan["targetSha256"]?.jsonPrimitive?.content == Neo2612VanillaResources.targetSha256) { "Vanilla alpha scan and vanilla rename table read different client jars" }
        val counterparts = vanillaScan["counterparts"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content }.orEmpty()
        vanillaScan["cutoutEquivalent"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet().also { scanned ->
            require(counterparts.keys.all { it in scanned })
            for (id in scanned) require(Neo2612VanillaResources.textures.target(id) == (counterparts[id] ?: id)) {
                "Vanilla alpha scan of $id read ${counterparts[id] ?: id} in 26.1.2, not its proven 26.1.2 texture ${Neo2612VanillaResources.textures.target(id)}"
            }
        }
    }
    private val vanillaExcluded by lazy { vanillaScan["excluded"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content } }

    private var analysis: Pair<Map<String, String>, List<String>>? = null

    private fun analyse(project: Path): Pair<Map<String, String>, List<String>> {
        analysis?.let { return it }
        autoNativeCutoutSprites = false
        val modId = Neo2612ModMetadata.modIdOrNull(project)
        val errors = mutableListOf<String>()
        val layers: Map<String, String> = if (modId == null) emptyMap() else modelLayers(project, modId, errors)
        if (modId != null) errors += cutoutErrors(project, modId)
        val result: Pair<Map<String, String>, List<String>> = layers to errors.toList()
        analysis = result
        return result
    }

    /** Every block of the mod gets its 1.21.1 layer, including the default solid one. */
    private fun hasBlocks(project: Path): Boolean {
        val modId = Neo2612ModMetadata.modIdOrNull(project) ?: return false
        return blockModels(project, modId).isNotEmpty()
    }

    fun projectErrors(project: Path): List<String> = if (used || hasBlocks(project)) analyse(project).second else emptyList()

    /** A non-main source-set mod needs only the fluid hook; it must not re-bake blocks that this library pass did not analyse. */
    private fun ownedFluidSource(pkg: String, modId: String): String {
        val linked = linkedFluids.joinToString("") { table ->
            "\n                    {\n" +
            "                        $table.Layer linked = $table.fluid(fluid);\n" +
            "                        if (linked != null) {\n" +
            "                            if (set != null) throw new IllegalStateException(\"1.21.1 render layer of fluid \" + fluid + \" was set by several library contracts; their order is not recorded\");\n" +
            "                            set = switch (linked) {\n" +
            "                                case SOLID -> ChunkSectionLayer.SOLID;\n" +
            "                                case TRANSLUCENT -> ChunkSectionLayer.TRANSLUCENT;\n" +
            "                                default -> throw new IllegalStateException(\"Unproven 1.21.1 fluid layer from $table: \" + linked);\n" +
            "                            };\n" +
            "                        }\n" +
            "                    }"
        }
        return """
            // SPDX-License-Identifier: Apache-2.0
            package $pkg;

            import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.world.level.material.Fluid;

            /** The 1.21.1 chunk layer of fluids owned by the $modId source-set mod. */
            public final class LegacyBlockLayers {
                private static final String NAMESPACE = "$modId";

                private LegacyBlockLayers() {}

                /**
                 * The layer a library entry point registered for the fluid, else 1.21.1's solid default for this mod's
                 * own fluids; fluids of other namespaces keep the native 26.1.2 layer.
                 */
                public static ChunkSectionLayer fluidLayer(Fluid fluid, ChunkSectionLayer original) {
                    ChunkSectionLayer set = null;$linked
                    if (set != null) return set;
                    return NAMESPACE.equals(BuiltInRegistries.FLUID.getKey(fluid).getNamespace()) ? ChunkSectionLayer.SOLID : original;
                }
            }
        """.trimIndent() + "\n"
    }

    fun requireForBakedModels() { used = true }

    fun generated(project: Path): Map<Path, String> {
        if (!used && !hasBlocks(project)) return emptyMap()
        val owner = runtimeOwner(project)
        val modId = owner?.modId ?: requireNotNull(Neo2612ModMetadata.modIdOrNull(project))
        val pkg = pkg(project, owner)
        val layers = if (owner == null) analyse(project).first else emptyMap()
        if (owner != null) return mapOf(project.resolve("src/${owner.sourceSet}/java/${pkg.replace('.', '/')}/LegacyBlockLayers.java") to ownedFluidSource(pkg, modId))
        val mapBuilders = mutableListOf<String>()
        fun chunkedMap(
            methodSuffix: String,
            valueType: String,
            entries: List<String>,
            maxChars: Int = 16_000,
            maxEntries: Int = 32
        ): String {
            if (entries.isEmpty()) return "Map.of()"
            if (entries.size <= maxEntries && entries.sumOf { it.length } <= maxChars) {
                return "Map.ofEntries(\n        ${entries.joinToString(",\n        ")}\n    )"
            }
            val chunks = mutableListOf<List<String>>()
            var current = mutableListOf<String>()
            var currentChars = 0
            for (entry in entries) {
                if (current.isNotEmpty() && (current.size >= maxEntries || currentChars + entry.length > maxChars)) {
                    chunks += current
                    current = mutableListOf()
                    currentChars = 0
                }
                current += entry
                currentChars += entry.length
            }
            if (current.isNotEmpty()) chunks += current
            val builder = buildString {
                append("\n\n    private static Map<String, ").append(valueType).append("> build").append(methodSuffix).append("() {\n")
                append("        Map<String, ").append(valueType).append("> map = new java.util.HashMap<>();\n")
                for (index in chunks.indices) {
                    append("        populate").append(methodSuffix).append(index).append("(map);\n")
                }
                append("        return Collections.unmodifiableMap(map);\n")
                append("    }")
                for ((index, chunk) in chunks.withIndex()) {
                    append("\n\n    private static void populate").append(methodSuffix).append(index)
                        .append("(Map<String, ").append(valueType).append("> map) {\n")
                    append("        putEntries(map,\n            ")
                    append(chunk.joinToString(",\n            "))
                    append("\n        );\n")
                    append("    }")
                }
            }
            mapBuilders += builder
            return "build$methodSuffix()"
        }
        val modelEntries = layers.entries.map { (block, layer) -> "Map.entry(\"$block\", Layer.$layer)" }
        val variantEntries = variantLayers.entries.map { (block, variants) ->
            "Map.entry(\"$block\", Map.ofEntries(" + variants.entries.joinToString(", ") { (key, layer) ->
                "Map.entry(\"${key.replace("\\", "\\\\").replace("\"", "\\\"")}\", \"$layer\")"
            } + "))"
        }
        val multipartEntries = multipartLayers.entries.map { (block, selectors) ->
            "Map.entry(\"$block\", List.of(" + selectors.joinToString(", ") { sel ->
                "new MultipartSelector(\"${sel.whenJson.replace("\\", "\\\\").replace("\"", "\\\"")}\", \"${sel.layer}\")"
            } + "))"
        }
        val stateShapeEntries = stateShapes.entries.map { (binary, canonical) ->
            "Map.entry(\"$binary\", (java.util.function.Function<BlockState, String>) $canonical::${Neo2612RenderShapeTwins.TWIN})"
        }
        val modelLayersInit = chunkedMap("ModelLayers", "Layer", modelEntries)
        val variantLayersInit = chunkedMap("VariantLayers", "Map<String, String>", variantEntries)
        val multipartLayersInit = chunkedMap("MultipartLayers", "List<MultipartSelector>", multipartEntries)
        val stateShapesInit = chunkedMap("StateShapes", "java.util.function.Function<BlockState, String>", stateShapeEntries)
        val mapBuildersText = if (mapBuilders.isEmpty()) "" else {
            "\n\n    @SafeVarargs\n" +
                "    private static <K, V> void putEntries(Map<K, V> out, Map.Entry<K, V>... entries) {\n" +
                "        for (Map.Entry<K, V> entry : entries) {\n" +
                "            out.put(entry.getKey(), entry.getValue());\n" +
                "        }\n" +
                "    }" + mapBuilders.joinToString("")
        }
        val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyBlockLayers.java.template")).bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", pkg).replace("@MODID@", modId)
            .replace("@COPY_NATIVE_CUTOUT@", if (usesNativeCutoutSprites) "\n                if (layer == Layer.CUTOUT) quad = " +
                "com.modporter.generated.$modId.v2612.client.model.LegacyCutoutSprites.binarized(quad);" else "")
            .replace("@MODEL_LAYERS_INIT@", modelLayersInit)
            .replace("@PER_QUAD_MODELS@", perQuadModels.joinToString(", ") { "\"$it\"" })
            .replace("@VARIANT_LAYERS_INIT@", variantLayersInit)
            .replace("@MULTIPART_LAYERS_INIT@", multipartLayersInit)
            .replace("@ENTITY_BLOCK_ANIMATED@", animated.joinToString(", ") { "\"$it\"" })
            .replace("@STATE_RENDER_SHAPES_INIT@", stateShapesInit)
            .replace("@MAP_BUILDERS@", mapBuildersText)
            .replace("@LINKED_FLUID_LAYER@", linkedFluids.joinToString("") { table ->
                "\n        {\n" +
                "            $table.Layer linked = $table.fluid(fluid);\n" +
                "            if (linked != null) {\n" +
                "                if (set != null) throw new IllegalStateException(\"1.21.1 render layer of fluid \" + fluid + \" was set by this mod and by a linked library; their order is not recorded\");\n" +
                "                set = Layer.valueOf(linked.name());\n" +
                "            }\n" +
                "        }"
            })
            .replace("@LINKED_LAYER@", if (linked.isEmpty()) "" else "\n        Set<? extends Enum<?>> linked = linkedLayers(block, id);\n" +
                "        if (linked != null) {\n" +
                "            if (set != null) throw new IllegalStateException(\"1.21.1 render layer of \" + id + \" was set by this mod and by a linked library; their order is not recorded\");\n" +
                "            if (linked.size() != 1) throw new IllegalStateException(\"Block \" + id + \" requires a per-quad model for layers \" + linked);\n" +
                "            set = Layer.valueOf(linked.iterator().next().name());\n" +
                "        }")
            .replace("@PER_QUAD_LAYERS@", if (perQuadModels.isEmpty()) "" else "\n        if (PER_QUAD_MODELS.contains(id)) {\n" +
                "            Set<? extends Enum<?>> layers = linkedLayers(block, id);\n" +
                "            if (layers == null || layers.size() != Layer.values().length || BLOCKS.containsKey(block) || MODEL_LAYERS.containsKey(id) || VARIANT_LAYERS.containsKey(id) || MULTIPART_LAYERS.containsKey(id)) {\n" +
                "                throw new IllegalStateException(\"Unexpected 1.21.1 model layer registration for \" + id + \": \" + layers);\n" +
                "            }\n" +
                "            Set<Layer> result = java.util.EnumSet.noneOf(Layer.class);\n" +
                "            for (Enum<?> layer : layers) result.add(Layer.valueOf(layer.name()));\n" +
                "            return result;\n" +
                "        }")
            .replace("@LINKED_LAYERS@", if (linked.isEmpty()) "" else "\n\n    /** The layers registered through one linked library's 1.21.1 entry point, or null. */\n" +
                "    private static @Nullable Set<? extends Enum<?>> linkedLayers(Block block, String id) {\n" +
                "        Set<? extends Enum<?>> result = null;\n" +
                linked.joinToString("") { table ->
                    "        {\n" +
                    "            Set<$table.Layer> layers = $table.layers(block);\n" +
                    "            if (layers != null) {\n" +
                    "                if (result != null) {\n" +
                    "                    throw new IllegalStateException(\"Multiple linked libraries registered render layers for \" + id);\n" +
                    "                }\n" +
                    "                result = layers;\n" +
                    "            }\n" +
                    "        }\n"
                } + "        return result;\n" +
                "    }")
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyBlockLayers.java") to text)
    }
}

package com.modporter.rules.forge1165to1182

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayAccessExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.CharLiteralExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.DoubleLiteralExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.LongLiteralExpr
import com.github.javaparser.ast.expr.MemberValuePair
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.stmt.WhileStmt
import com.github.javaparser.ast.type.ArrayType
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.ast.type.VoidType
import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.ConstPool
import javassist.bytecode.Opcode
import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap
import java.util.zip.ZipFile

/**
 * Modular structural & semantic 1.16.5 -> 1.18.2 AST rewriters (zero reflection, zero mod names).
 */
internal object Forge1165SemanticRewriters {
    private val HARVEST_TOOL_MAP = mapOf(
        "PICKAXE" to "pickaxe",
        "AXE" to "axe",
        "SHOVEL" to "shovel",
        "HOE" to "hoe",
    )

    private val CONSTANT_NBT_MAP = mapOf(
        "TAG_END" to "TAG_END",
        "TAG_BYTE" to "TAG_BYTE",
        "TAG_SHORT" to "TAG_SHORT",
        "TAG_INT" to "TAG_INT",
        "TAG_LONG" to "TAG_LONG",
        "TAG_FLOAT" to "TAG_FLOAT",
        "TAG_DOUBLE" to "TAG_DOUBLE",
        "TAG_BYTE_ARRAY" to "TAG_BYTE_ARRAY",
        "TAG_STRING" to "TAG_STRING",
        "TAG_LIST" to "TAG_LIST",
        "TAG_COMPOUND" to "TAG_COMPOUND",
        "TAG_INT_ARRAY" to "TAG_INT_ARRAY",
        "TAG_LONG_ARRAY" to "TAG_LONG_ARRAY",
        "TAG_ANY_NUMERIC" to "TAG_ANY_NUMERIC",
    )

    private val CONSTANT_BLOCK_FLAGS_MAP = mapOf(
        "NOTIFY_NEIGHBORS" to "UPDATE_NEIGHBORS",
        "BLOCK_UPDATE" to "UPDATE_CLIENTS",
        "NO_RERENDER" to "UPDATE_INVISIBLE",
        "RERENDER_MAIN_THREAD" to "UPDATE_IMMEDIATE",
        "UPDATE_NEIGHBORS" to "UPDATE_KNOWN_SHAPE",
        "NO_NEIGHBOR_DROPS" to "UPDATE_SUPPRESS_DROPS",
        "IS_MOVING" to "UPDATE_MOVE_BY_PISTON",
        "DEFAULT" to "UPDATE_ALL",
        "DEFAULT_AND_RERENDER" to "UPDATE_ALL_IMMEDIATE",
    )

    private val OVERLAY_ELEMENT_TO_INGAME = mapOf(
        "HELMET" to "HELMET_ELEMENT",
        "PORTAL" to "PORTAL_ELEMENT",
        "CROSSHAIRS" to "CROSSHAIR_ELEMENT",
        "HOTBAR" to "HOTBAR_ELEMENT",
        "HEALTH" to "PLAYER_HEALTH_ELEMENT",
        "ARMOR" to "ARMOR_LEVEL_ELEMENT",
        "FOOD" to "FOOD_LEVEL_ELEMENT",
        "HEALTHMOUNT" to "MOUNT_HEALTH_ELEMENT",
        "AIR" to "AIR_LEVEL_ELEMENT",
        "JUMPBAR" to "JUMP_BAR_ELEMENT",
        "EXPERIENCE" to "EXPERIENCE_BAR_ELEMENT",
        "VIGNETTE" to "VIGNETTE_ELEMENT",
        "ALL" to "HOTBAR_ELEMENT",
        "BOSSHEALTH" to "BOSS_HEALTH_ELEMENT",
        "CHAT" to "CHAT_PANEL_ELEMENT",
        "PLAYER_LIST" to "PLAYER_LIST_ELEMENT",
        "TEXT" to "HUD_TEXT_ELEMENT",
        "DEBUG" to "HUD_TEXT_ELEMENT",
        "SUBTITLES" to "SUBTITLES_ELEMENT",
        "POTION_ICONS" to "POTION_ICONS_ELEMENT",
        "FPS_GRAPH" to "FPS_GRAPH_ELEMENT",
    )

    private val HUMANOID_MODEL_FINAL_PARTS = setOf(
        "head", "hat", "body", "rightArm", "leftArm", "rightLeg", "leftLeg",
    )

    private val MCP_HUMANOID_PART_TO_MOJ = mapOf(
        "bipedHead" to "head",
        "bipedHeadwear" to "hat",
        "bipedBody" to "body",
        "bipedRightArm" to "rightArm",
        "bipedLeftArm" to "leftArm",
        "bipedRightLeg" to "rightLeg",
        "bipedLeftLeg" to "leftLeg",
    )

    private val BIOME_VALUE_METHODS = setOf(
        "getWaterFogColor", "getWaterColor", "getTemperature", "getBaseTemperature",
        "getBiomeCategory", "getPrecipitation", "getGrassColor", "getFoliageColor",
        "getSkyColor", "getFogColor", "getDownfall", "isHumid", "shouldFreeze",
        "shouldSnow", "warmEnoughToRain", "coldEnoughToSnow",
    )

    private val WILDCARD_PACKAGE_MOVES = mapOf(
        "net.minecraft.advancements.criterion" to "net.minecraft.advancements.critereon",
        "net.minecraft.block" to "net.minecraft.world.level.block",
        "net.minecraft.block.material" to "net.minecraft.world.level.material",
        "net.minecraft.client.gui.screen" to "net.minecraft.client.gui.screens",
        "net.minecraft.client.gui.screen.inventory" to "net.minecraft.client.gui.screens.inventory",
        "net.minecraft.client.gui.widget" to "net.minecraft.client.gui.components",
        "net.minecraft.client.renderer.entity.model" to "net.minecraft.client.model",
        "net.minecraft.client.renderer.model" to "net.minecraft.client.resources.model",
        "net.minecraft.client.settings" to "net.minecraft.client.KeyMapping",
        "net.minecraft.entity" to "net.minecraft.world.entity",
        "net.minecraft.entity.ai.attributes" to "net.minecraft.world.entity.ai.attributes",
        "net.minecraft.entity.ai.brain" to "net.minecraft.world.entity.ai.brain",
        "net.minecraft.entity.ai.brain.task" to "net.minecraft.world.entity.ai.behavior",
        "net.minecraft.entity.ai.goal" to "net.minecraft.world.entity.ai.goal",
        "net.minecraft.entity.item" to "net.minecraft.world.entity.item",
        "net.minecraft.entity.merchant.villager" to "net.minecraft.world.entity.npc",
        "net.minecraft.entity.monster" to "net.minecraft.world.entity.monster",
        "net.minecraft.entity.passive" to "net.minecraft.world.entity.animal",
        "net.minecraft.entity.passive.fish" to "net.minecraft.world.entity.animal",
        "net.minecraft.entity.player" to "net.minecraft.world.entity.player",
        "net.minecraft.entity.projectile" to "net.minecraft.world.entity.projectile",
        "net.minecraft.fluid" to "net.minecraft.world.level.material",
        "net.minecraft.inventory" to "net.minecraft.world",
        "net.minecraft.inventory.container" to "net.minecraft.world.inventory",
        "net.minecraft.item" to "net.minecraft.world.item",
        "net.minecraft.item.crafting" to "net.minecraft.world.item.crafting",
        "net.minecraft.loot" to "net.minecraft.world.level.storage.loot",
        "net.minecraft.nbt" to "net.minecraft.nbt",
        "net.minecraft.network" to "net.minecraft.network.protocol",
        "net.minecraft.network.play.client" to "net.minecraft.network.protocol.game",
        "net.minecraft.network.play.server" to "net.minecraft.network.protocol.game",
        "net.minecraft.particles" to "net.minecraft.core.particles",
        "net.minecraft.potion" to "net.minecraft.world.effect",
        "net.minecraft.state" to "net.minecraft.world.level.block.state",
        "net.minecraft.state.properties" to "net.minecraft.world.level.block.state.properties",
        "net.minecraft.tileentity" to "net.minecraft.world.level.block.entity",
        "net.minecraft.util.math" to "net.minecraft.core",
        "net.minecraft.util.math.shapes" to "net.minecraft.world.phys.shapes",
        "net.minecraft.util.math.vector" to "com.mojang.math",
        "net.minecraft.util.text" to "net.minecraft.network.chat",
        "net.minecraft.world" to "net.minecraft.world.level",
        "net.minecraft.world.biome" to "net.minecraft.world.level.biome",
        "net.minecraft.world.gen" to "net.minecraft.world.level.levelgen",
        "net.minecraft.world.gen.feature" to "net.minecraft.world.level.levelgen.feature",
        "net.minecraft.world.gen.feature.structure" to "net.minecraft.world.level.levelgen.structure",
        "net.minecraft.world.gen.feature.template" to "net.minecraft.world.level.levelgen.structure.templatesystem",
        "net.minecraft.world.gen.placement" to "net.minecraft.world.level.levelgen.placement",
        "net.minecraft.world.gen.surfacebuilders" to "net.minecraft.world.level.levelgen.surfacebuilders",
        "net.minecraft.world.server" to "net.minecraft.server.level",
        "net.minecraft.world.storage" to "net.minecraft.world.level.saveddata",
        "net.minecraftforge.fml.network" to "net.minecraftforge.network",
        "net.minecraftforge.fml.network.simple" to "net.minecraftforge.network.simple",
        "net.minecraftforge.fml.client.registry" to "net.minecraftforge.client",
        "net.minecraftforge.fml.server" to "net.minecraftforge.server",
    )

    internal fun resolveMovedPackageClass(fqn: String, targetIndex: Forge1165SdkIndex): String? {
        var matchedOld: String? = null
        var matchedNew: String? = null
        for ((oldPkg, newPkg) in WILDCARD_PACKAGE_MOVES) {
            if (fqn.startsWith("$oldPkg.") && (matchedOld == null || oldPkg.length > matchedOld.length)) {
                matchedOld = oldPkg
                matchedNew = newPkg
            }
        }
        val oldPrefix = matchedOld ?: return null
        val rest = fqn.removePrefix("$oldPrefix.")
        val candidate = "$matchedNew.$rest"
        if (targetIndex.has(candidate)) return candidate
        if ('.' in rest) {
            val dotCandidate = "$matchedNew.${rest.replace('.', '$')}"
            if (targetIndex.has(dotCandidate)) return dotCandidate
        }
        return null
    }

    data class BlockRegistration(
        val modId: String,
        val registryPath: String,
        val className: String,
    )

    data class OrphanedPacketSpec(
        val simpleName: String,
        val fqn: String,
        val superSimple: String,
        val superImport: String?,
        val isClientToServer: Boolean,
    )

    fun scanOrphanedPackets(
        units: List<CompilationUnit>,
        targetIndex: Forge1165SdkIndex?,
        sourceClassFqns: Set<String>,
    ): Map<String, OrphanedPacketSpec> {
        if (targetIndex == null) return emptyMap()
        val found = LinkedHashMap<String, OrphanedPacketSpec>()
        for (cu in units) {
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val imports = cu.imports.associate { it.nameAsString.substringAfterLast('.') to it.nameAsString }
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val superType = cls.extendedTypes.singleOrNull() ?: continue
                val superSimple = superType.nameAsString
                if (!superSimple.endsWith("ClientPacket") && !superSimple.endsWith("ServerPacket")) continue
                val superFqn = imports[superSimple] ?: if (pkg.isNotEmpty()) "$pkg.$superSimple" else superSimple
                if (targetIndex.has(superFqn) || superFqn in sourceClassFqns) continue
                val handlerCls = cls.members.filterIsInstance<ClassOrInterfaceDeclaration>()
                    .firstOrNull { h ->
                        h.isStatic &&
                            h.methods.any { it.nameAsString == "decode" } &&
                            h.methods.any { it.nameAsString == "encode" } &&
                            h.methods.any { it.nameAsString == "handle" }
                    } ?: continue
                if (handlerCls.nameAsString.isBlank()) continue
                val clsFqn = if (pkg.isNotEmpty()) "$pkg.${cls.nameAsString}" else cls.nameAsString
                found[cls.nameAsString] = OrphanedPacketSpec(
                    simpleName = cls.nameAsString,
                    fqn = clsFqn,
                    superSimple = superSimple,
                    superImport = imports[superSimple],
                    isClientToServer = superSimple.endsWith("ClientPacket"),
                )
            }
        }
        return found
    }

    fun scanBlockRegistrations(
        units: List<CompilationUnit>,
        defaultModId: String?,
    ): Map<String, List<BlockRegistration>> {
        val byClass = HashMap<String, MutableList<BlockRegistration>>()
        for (cu in units) {
            val registerModIds = HashMap<String, String>()
            for (field in cu.findAll(FieldDeclaration::class.java)) {
                val init = field.variables.firstOrNull()?.initializer?.orElse(null) as? MethodCallExpr ?: continue
                if (init.nameAsString == "create" && init.arguments.size == 2) {
                    val modArg = (init.getArgument(1) as? StringLiteralExpr)?.asString() ?: defaultModId
                    if (modArg != null) {
                        registerModIds[field.variables.first().nameAsString] = modArg
                    }
                }
            }
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "register" || call.arguments.size != 2) continue
                val regPath = (call.getArgument(0) as? StringLiteralExpr)?.asString() ?: continue
                val scopeName = (call.scope.orElse(null) as? NameExpr)?.nameAsString
                val modId = scopeName?.let { registerModIds[it] } ?: defaultModId ?: continue
                val creations = call.getArgument(1).findAll(ObjectCreationExpr::class.java)
                val blockCls = creations.firstOrNull()?.type?.nameAsString ?: "Block"
                byClass.getOrPut(blockCls) { mutableListOf() } += BlockRegistration(modId, regPath, blockCls)
            }
        }
        return byClass
    }

    fun collectHeightAccessorHelpers(units: List<CompilationUnit>): Map<Pair<String, String>, Int> {
        val out = linkedMapOf<Pair<String, String>, Int>()
        val mixinInjectAnns = setOf("Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant", "Overwrite")
        for (cu in units) {
            for (method in cu.findAll(MethodDeclaration::class.java)) {
                val cls = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                if (cls.annotations.any { it.nameAsString == "Mixin" || it.nameAsString.endsWith(".Mixin") }) continue
                if (method.annotations.any { it.nameAsString.substringAfterLast('.') in mixinInjectAnns }) continue
                if (!method.isStatic ||
                    method.nameAsString in setOf("generatePieces", "createPiecesGenerator") ||
                    method.parameters.any {
                        val t = it.typeAsString
                        t in setOf(
                            "LevelHeightAccessor", "IBlockReader", "BlockGetter", "WorldGenLevel",
                            "ServerWorld", "ServerLevel", "World", "Level",
                            "LevelReader", "IWorldReader", "LevelAccessor", "IWorld", "ChunkAccess", "IChunk",
                        ) ||
                            t.startsWith("PieceGenerator.Context") ||
                            t.startsWith("PieceGeneratorSupplier.Context")
                    }
                ) continue
                val usesHeightQuery = method.findAll(MethodCallExpr::class.java).any { c ->
                    ((c.nameAsString in setOf("getFirstFreeHeight", "func_217368_b", "getHeight") && c.arguments.size == 3) ||
                        (c.nameAsString in setOf("getMinFirstFreeHeight", "getMaxFirstFreeHeight", "getAverageFirstFreeHeight") && c.arguments.size >= 4)) &&
                        c.arguments.none { it.toString() == "heightAccessor" }
                }
                if (usesHeightQuery) {
                    out[cls.nameAsString to method.nameAsString] = method.parameters.size
                }
            }
        }
        return out
    }

    fun collectBlockEntityFactoryHelpers(
        units: List<CompilationUnit>,
        tileEntityClasses: Set<String>,
    ): Set<Triple<String, String, Int>> {
        if (tileEntityClasses.isEmpty()) return emptySet()
        val classesBySimple = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
            .associateBy { it.nameAsString }
        val result = linkedSetOf<Triple<String, String, Int>>()
        val directSeeds = mutableListOf<Triple<ClassOrInterfaceDeclaration, String, Int>>()
        for (cu in units) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                for (m in cls.methods) {
                    if (m.nameAsString in setOf("createTileEntity", "createNewTileEntity", "newBlockEntity")) continue
                    if (m.parameters.any { it.typeAsString.substringBefore('<').substringAfterLast('.') == "BlockPos" }) continue
                    val body = m.body.orElse(null) ?: continue
                    val createsTe = body.findAll(ObjectCreationExpr::class.java).any { oce ->
                        val teName = oce.type.nameAsString.substringBefore('<').substringAfterLast('.')
                        teName in tileEntityClasses &&
                            oce.arguments.none { arg -> arg.toString() == "pos" || arg.toString() == "BlockPos.ZERO" }
                    }
                    if (createsTe) {
                        result += Triple(cls.nameAsString, m.nameAsString, m.parameters.size)
                        directSeeds += Triple(cls, m.nameAsString, m.parameters.size)
                    }
                }
            }
        }
        // Walk up superclasses to include abstract/base factory declarations
        for ((seedCls, mName, arity) in directSeeds) {
            val queue = ArrayDeque<ClassOrInterfaceDeclaration>()
            queue += seedCls
            val visited = hashSetOf<String>()
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                if (!visited.add(cur.nameAsString)) continue
                for (ext in cur.extendedTypes) {
                    val sup = classesBySimple[ext.nameAsString.substringBefore('<').substringAfterLast('.')] ?: continue
                    if (sup.methods.any { it.nameAsString == mName && it.parameters.size == arity }) {
                        result += Triple(sup.nameAsString, mName, arity)
                    }
                    queue += sup
                }
            }
        }
        // Propagate down to subclasses overriding those helpers
        val snapshot = result.toList()
        for (cu in units) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                var cur: ClassOrInterfaceDeclaration? = cls
                val visited = hashSetOf<String>()
                while (cur != null && visited.add(cur.nameAsString)) {
                    for ((ownerSimple, mName, arity) in snapshot) {
                        if (cur.nameAsString == ownerSimple && cls.methods.any { it.nameAsString == mName && it.parameters.size == arity }) {
                            result += Triple(cls.nameAsString, mName, arity)
                        }
                    }
                    val supSimple = cur.extendedTypes.firstOrNull()?.nameAsString?.substringBefore('<')?.substringAfterLast('.')
                    cur = supSimple?.let { classesBySimple[it] }
                }
            }
        }
        return result
    }

    data class DeferredRegistryPlan(
        val byClassSimple: Map<String, Map<String, Set<String>>> = emptyMap(),
        val deferredEntityTypeClasses: Set<String> = emptySet(),
        val lazyEntityTypeCtors: Map<String, Set<Pair<Int, Int>>> = emptyMap(),
    )

    data class PlacementAndFeaturePlan(
        val placementSuppliers: Map<Pair<String, String>, String> = emptyMap(),
        val placedFeatureFields: Set<Pair<String, String>> = emptySet(),
    )

    fun collectPlacementAndFeaturePlan(
        units: List<CompilationUnit>,
        parsedImportMaps: Map<CompilationUnit, Map<String, String>>,
    ): PlacementAndFeaturePlan {
        val placementSuppliers = linkedMapOf<Pair<String, String>, String>()
        val placedFeatureFields = linkedSetOf<Pair<String, String>>()
        for (cu in units) {
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val importMap = parsedImportMaps[cu].orEmpty()
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val clsSimple = cls.nameAsString
                for (fd in cls.fields) {
                    val rawType = fd.commonType.asString().substringBefore('<').trim()
                    if (rawType == "RegistryObject") {
                        val typeStr = fd.commonType.asString()
                        val isPlacementReg = "<Placement<" in typeStr || "<Placement>" in typeStr ||
                            "<FeatureDecorator<" in typeStr || "<FeatureDecorator>" in typeStr
                        if (isPlacementReg) {
                            for (v in fd.variables) {
                                val init = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                                var targetSimple: String? = null
                                for (arg in init.arguments) {
                                    when (arg) {
                                        is com.github.javaparser.ast.expr.MethodReferenceExpr -> if (arg.identifier == "new") {
                                            targetSimple = arg.scope.toString().substringAfterLast('.')
                                        }
                                        is LambdaExpr -> {
                                            val oce = arg.findFirst(ObjectCreationExpr::class.java).orElse(null)
                                            if (oce != null) targetSimple = oce.type.nameAsString.substringBefore('<')
                                        }
                                    }
                                }
                                if (targetSimple != null) {
                                    val fqn = importMap[targetSimple] ?: if (pkg.isNotEmpty()) "$pkg.$targetSimple" else targetSimple
                                    placementSuppliers[clsSimple to v.nameAsString] = fqn
                                }
                            }
                        }
                    } else if (rawType == "ConfiguredFeature") {
                        for (v in fd.variables) {
                            val init = v.initializer.orElse(null) ?: continue
                            val hasPlacementCall = init.findAll(MethodCallExpr::class.java).any { c ->
                                c.nameAsString in setOf("withPlacement", "decorated", "func_227228_a_")
                            }
                            if (hasPlacementCall) {
                                placedFeatureFields += (clsSimple to v.nameAsString)
                            }
                        }
                    }
                }
            }
        }
        return PlacementAndFeaturePlan(placementSuppliers, placedFeatureFields)
    }

    internal fun shaderGetterForVertexFormat(formatExpr: Expression): String =
        when (formatExpr.toString().substringAfterLast('.')) {
            "POSITION_TEX" -> "getPositionTexShader"
            "POSITION_COLOR_TEX" -> "getPositionColorTexShader"
            "POSITION_TEX_COLOR" -> "getPositionTexColorShader"
            "POSITION_COLOR" -> "getPositionColorShader"
            "POSITION" -> "getPositionShader"
            "POSITION_COLOR_LIGHTMAP" -> "getPositionColorLightmapShader"
            "POSITION_COLOR_TEX_LIGHTMAP" -> "getPositionColorTexLightmapShader"
            "POSITION_TEX_COLOR_NORMAL" -> "getPositionTexColorNormalShader"
            "POSITION_TEX_LIGHTMAP_COLOR" -> "getPositionTexLightmapColorShader"
            "BLOCK" -> "getBlockShader"
            "NEW_ENTITY" -> "getNewEntityShader"
            "PARTICLE" -> "getParticleShader"
            "POSITION_COLOR_NORMAL" -> "getRendertypeLinesShader"
            else -> "getPositionColorTexShader"
        }

    private fun extractRegisterEventKind(method: MethodDeclaration): String? {
        if (!method.isStatic || method.parameters.size != 1) return null
        val pType = method.getParameter(0).type as? ClassOrInterfaceType ?: return null
        if (pType.nameAsString != "Register") return null
        val regArg = pType.typeArguments.orElse(null)?.firstOrNull() ?: return null
        val regBase = when (regArg) {
            is com.github.javaparser.ast.type.WildcardType ->
                regArg.extendedType.orElse(null)?.asString() ?: regArg.superType.orElse(null)?.asString() ?: return null
            else -> regArg.asString()
        }.substringBefore('<').substringBefore('[').substringAfterLast('.').trim()
        return when (regBase) {
            "Block" -> "Block"
            "Item" -> "Item"
            "EntityType" -> "EntityType"
            "Fluid" -> "Fluid"
            "TileEntityType", "BlockEntityType" -> "BlockEntityType"
            "PoiType", "PointOfInterestType" -> "PoiType"
            else -> null
        }
    }

    private fun fieldMatchesRegisterKind(
        kind: String,
        fSimple: String,
        pkg: String,
        importMap: Map<String, String>,
        targetAncestorsOf: (String) -> List<String>,
    ): Boolean {
        val fFqn = importMap[fSimple] ?: if (pkg.isNotEmpty()) "$pkg.$fSimple" else fSimple
        val anc = targetAncestorsOf(fFqn)
        return when (kind) {
            "Block" -> fSimple == "Block" || fSimple.endsWith("Block") || "net.minecraft.world.level.block.Block" in anc
            "Item" -> fSimple == "Item" || fSimple.endsWith("Item") || "net.minecraft.world.item.Item" in anc
            "EntityType" -> fSimple == "EntityType"
            "Fluid" -> fSimple == "Fluid" || fSimple.endsWith("Fluid") || "net.minecraft.world.level.material.Fluid" in anc
            "BlockEntityType" -> fSimple in setOf("TileEntityType", "BlockEntityType")
            "PoiType" -> fSimple in setOf("PoiType", "PointOfInterestType") || "net.minecraft.world.entity.ai.village.poi.PoiType" in anc
            else -> false
        }
    }

    private fun exprReferencesAnyClass(expr: Expression, classNames: Set<String>): Boolean =
        expr.findAll(FieldAccessExpr::class.java).any { fa ->
            fa.scope.toString().substringAfterLast('.') in classNames
        }

    fun collectDeferredRegistries(
        units: List<CompilationUnit>,
        targetAncestorsOf: (String) -> List<String>,
        parsedImportMaps: Map<CompilationUnit, Map<String, String>>,
    ): DeferredRegistryPlan {
        val byClassSimple = linkedMapOf<String, Map<String, Set<String>>>()
        val deferredEntityTypeClasses = linkedSetOf<String>()
        val modClassesBySimple = linkedMapOf<String, ClassOrInterfaceDeclaration>()

        val deferredBlockClasses = linkedSetOf<String>()
        val poiCandidates = mutableListOf<Triple<ClassOrInterfaceDeclaration, String, Map<String, String>>>()

        for (cu in units) {
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val importMap = parsedImportMaps[cu].orEmpty()
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                modClassesBySimple.putIfAbsent(cls.nameAsString, cls)
                val kinds = cls.methods.mapNotNull(::extractRegisterEventKind).distinct()
                if (kinds.isEmpty()) continue
                val clsSimple = cls.nameAsString
                val perKind = linkedMapOf<String, Set<String>>()
                for (kind in kinds) {
                    if (kind == "PoiType") {
                        poiCandidates += Triple(cls, pkg, importMap)
                        continue
                    }
                    val deferredNames = linkedSetOf<String>()
                    for (fd in cls.fields) {
                        if (!fd.isStatic) continue
                        for (v in fd.variables) {
                            val init = v.initializer.orElse(null) ?: continue
                            if (init is NullLiteralExpr) continue
                            val fSimple = v.typeAsString.substringBefore('<').substringBefore('[').substringAfterLast('.').trim()
                            if (fSimple in setOf("DeferredRegister", "RegistryObject", "IForgeRegistry", "ResourceLocation", "ResourceKey", "Tag", "TagKey")) {
                                continue
                            }
                            val matchesKind = fieldMatchesRegisterKind(kind, fSimple, pkg, importMap, targetAncestorsOf)
                            val refsDeferred = deferredNames.isNotEmpty() && (
                                init.findAll(NameExpr::class.java).any { it.nameAsString in deferredNames } ||
                                    init.findAll(FieldAccessExpr::class.java).any {
                                        it.scope.toString() == clsSimple && it.nameAsString in deferredNames
                                    }
                                )
                            if (matchesKind || refsDeferred) {
                                deferredNames += v.nameAsString
                            }
                        }
                    }
                    if (deferredNames.isNotEmpty()) {
                        perKind[kind] = deferredNames
                        if (kind == "Block") deferredBlockClasses += clsSimple
                        if (kind == "EntityType") deferredEntityTypeClasses += clsSimple
                    }
                }
                if (perKind.isNotEmpty()) {
                    byClassSimple[clsSimple] = perKind
                }
            }
        }

        if (deferredBlockClasses.isNotEmpty() && poiCandidates.isNotEmpty()) {
            for ((cls, pkg, importMap) in poiCandidates) {
                val clsSimple = cls.nameAsString
                val candidateFields = mutableListOf<Pair<String, Expression>>()
                val deferredNames = linkedSetOf<String>()
                for (fd in cls.fields) {
                    if (!fd.isStatic) continue
                    for (v in fd.variables) {
                        val init = v.initializer.orElse(null) ?: continue
                        if (init is NullLiteralExpr) continue
                        val fSimple = v.typeAsString.substringBefore('<').substringBefore('[').substringAfterLast('.').trim()
                        if (fSimple in setOf("DeferredRegister", "RegistryObject", "IForgeRegistry", "ResourceLocation", "ResourceKey", "Tag", "TagKey")) {
                            continue
                        }
                        val matchesKind = fieldMatchesRegisterKind("PoiType", fSimple, pkg, importMap, targetAncestorsOf)
                        val refsDeferred = deferredNames.isNotEmpty() && (
                            init.findAll(NameExpr::class.java).any { it.nameAsString in deferredNames } ||
                                init.findAll(FieldAccessExpr::class.java).any {
                                    it.scope.toString() == clsSimple && it.nameAsString in deferredNames
                                }
                            )
                        if (matchesKind || refsDeferred) {
                            deferredNames += v.nameAsString
                            candidateFields += v.nameAsString to init
                        }
                    }
                }
                val refsDeferredBlock = candidateFields.any { (_, init) ->
                    exprReferencesAnyClass(init, deferredBlockClasses)
                } || cls.members.filterIsInstance<InitializerDeclaration>().any { initDecl ->
                    initDecl.isStatic && initDecl.body.findAll(FieldAccessExpr::class.java).any { fa ->
                        fa.scope.toString().substringAfterLast('.') in deferredBlockClasses
                    }
                }
                if (refsDeferredBlock && deferredNames.isNotEmpty()) {
                    val existing = byClassSimple[clsSimple]?.toMutableMap() ?: linkedMapOf()
                    existing["PoiType"] = deferredNames
                    byClassSimple[clsSimple] = existing
                }
            }
        }

        val lazyEntityTypeCtors = linkedMapOf<String, MutableSet<Pair<Int, Int>>>()
        if (deferredEntityTypeClasses.isNotEmpty()) {
            val allExternalFieldAccesses = units.mapNotNull { cu ->
                val primary = cu.types.firstOrNull()?.nameAsString
                primary to cu.findAll(FieldAccessExpr::class.java)
            }
            for (cu in units) {
                for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    if ("Item" !in (byClassSimple[cls.nameAsString]?.keys ?: emptySet())) continue
                    for (oce in cls.findAll(ObjectCreationExpr::class.java)) {
                        val targetSimple = oce.type.nameAsString.substringBefore('<').substringAfterLast('.')
                        if (targetSimple in setOf("SpawnEggItem", "ForgeSpawnEggItem", "MobBucketItem", "FishBucketItem")) continue
                        val targetCls = modClassesBySimple[targetSimple] ?: continue
                        val arity = oce.arguments.size
                        for ((idx, arg) in oce.arguments.withIndex()) {
                            if (arg is LambdaExpr || arg is com.github.javaparser.ast.expr.MethodReferenceExpr) continue
                            if (!exprReferencesAnyClass(arg, deferredEntityTypeClasses)) continue
                            val ctor = targetCls.constructors.singleOrNull { c ->
                                c.parameters.size == arity &&
                                    c.getParameter(idx).typeAsString.substringBefore('<').substringAfterLast('.') == "EntityType"
                            } ?: continue
                            val pName = ctor.getParameter(idx).nameAsString
                            val assignedFields = linkedSetOf<String>()
                            var safeUses = true
                            val ctorBody = ctor.body
                            for (ne in ctorBody.findAll(NameExpr::class.java)) {
                                if (ne.nameAsString != pName) continue
                                val insideLambda = ne.findAncestor(LambdaExpr::class.java).isPresent
                                if (insideLambda) continue
                                val parent = ne.parentNode.orElse(null)
                                if (parent is ExplicitConstructorInvocationStmt && parent.arguments.any { it === ne }) continue
                                if (parent is AssignExpr && parent.value === ne) {
                                    val lhs = parent.target
                                    val lhsName = when {
                                        lhs is NameExpr -> lhs.nameAsString
                                        lhs is FieldAccessExpr && lhs.scope is ThisExpr -> lhs.nameAsString
                                        else -> null
                                    }
                                    if (lhsName != null) {
                                        assignedFields += lhsName
                                        continue
                                    }
                                }
                                safeUses = false
                                break
                            }
                            if (!safeUses) continue
                            val fieldsSafe = assignedFields.all { fName ->
                                val fDecl = targetCls.fields.firstOrNull { fd -> fd.variables.any { it.nameAsString == fName } }
                                val fVar = fDecl?.variables?.firstOrNull { it.nameAsString == fName }
                                val fBase = fVar?.typeAsString?.substringBefore('<')?.substringAfterLast('.')
                                val isPrivate = fDecl?.modifiers?.any { it.keyword == Modifier.Keyword.PRIVATE } == true
                                val usedOutside = !isPrivate && allExternalFieldAccesses.any { (ownerName, fas) ->
                                    ownerName != targetSimple && fas.any { fa -> fa.nameAsString == fName }
                                }
                                fBase == "EntityType" && !usedOutside
                            }
                            if (fieldsSafe) {
                                lazyEntityTypeCtors.getOrPut(targetSimple) { linkedSetOf() } += (arity to idx)
                            }
                        }
                    }
                }
            }
        }
        return DeferredRegistryPlan(byClassSimple, deferredEntityTypeClasses, lazyEntityTypeCtors)
    }

    fun applyStructuralRewrites(
        cu: CompilationUnit,
        project: Path,
        sdkContext: Forge1165SdkContext,
        blockRegsByClass: Map<String, List<BlockRegistration>>,
        tickableBeClasses: Set<String>,
        addImports: MutableSet<String>,
        tileEntityClasses: Set<String> = emptySet(),
        superclassMap: Map<String, String> = emptyMap(),
        targetAncestorsOf: (String) -> List<String> = { emptyList() },
        exprOwnerOf: (Expression) -> String? = { null },
        enclosingClassOf: (com.github.javaparser.ast.Node) -> String? = { null },
        orphanedPackets: Map<String, OrphanedPacketSpec> = emptyMap(),
        fieldTypeLookup: (String, String) -> String? = { _, _ -> null },
        rootSupportPkg: String = "",
        neededSupports: MutableSet<String> = linkedSetOf(),
        registeredCapClasses: MutableSet<String> = linkedSetOf(),
        heightAccessorHelpers: Map<Pair<String, String>, Int> = emptyMap(),
        blockEntityFactoryHelpers: Set<Triple<String, String, Int>> = emptySet(),
        deferredRegistries: DeferredRegistryPlan = DeferredRegistryPlan(),
        placementAndFeaturePlan: PlacementAndFeaturePlan = PlacementAndFeaturePlan(),
        staticGetAttributesClasses: Set<String> = emptySet(),
    ): Boolean {
        var changed = false
        val defaultModId = sdkContext.detectModId(project)
        val mappings = sdkContext.mappings
        val targetIndex = sdkContext.targetIndex
        val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        fun supportImport(clsName: String): String? =
            if (rootSupportPkg.isNotEmpty() && rootSupportPkg != cuPkg) "$rootSupportPkg.$clsName" else null

        // 0. Expand Lombok annotations directly into plain Java constructors/accessors/equals/hashCode/toString
        if (expandLombokAnnotations(cu)) {
            changed = true
        }

        // 1. Strip harvestTool/harvestLevel & record tag intent
        val classHarvest = mutableListOf<Pair<String?, Int?>>()
        val callsToStrip = mutableListOf<MethodCallExpr>()
        var foundTool: String? = null
        var foundLevel: Int? = null
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "harvestTool" && call.arguments.size == 1 && call.scope.isPresent) {
                val arg = call.getArgument(0).toString()
                val toolKey = HARVEST_TOOL_MAP.entries.firstOrNull { arg.endsWith(".${it.key}") || arg == it.key }?.value
                if (toolKey != null) foundTool = toolKey
                callsToStrip += call
            } else if (call.nameAsString == "harvestLevel" && call.arguments.size == 1 && call.scope.isPresent) {
                val lvl = call.getArgument(0).toString().toIntOrNull()
                if (lvl != null) foundLevel = lvl
                callsToStrip += call
            }
        }
        if (callsToStrip.isNotEmpty()) {
            // Walk from leaf to root so chained replacements succeed
            for (call in callsToStrip.reversed()) {
                val scope = call.scope.orElse(null) ?: continue
                if (call.replace(scope)) changed = true
            }
            val primaryCls = cu.types.firstOrNull()?.nameAsString
            val regs = primaryCls?.let { blockRegsByClass[it] }.orEmpty()
            for (reg in regs) {
                if (foundTool != null || foundLevel != null) {
                    sdkContext.recordHarvestIntent(
                        project,
                        Forge1165SdkContext.HarvestIntent(reg.modId, reg.registryPath, foundTool ?: "", foundLevel ?: -1),
                    )
                }
            }
            if (regs.isEmpty() && defaultModId != null) {
                // Also inspect inline register("name", () -> new Block(...harvestTool...))
                for (reg in blockRegsByClass.values.flatten()) {
                    if (cu.findAll(StringLiteralExpr::class.java).any { it.asString() == reg.registryPath }) {
                        sdkContext.recordHarvestIntent(
                            project,
                            Forge1165SdkContext.HarvestIntent(reg.modId, reg.registryPath, foundTool ?: "", foundLevel ?: -1),
                        )
                    }
                }
            }
            classHarvest += foundTool to foundLevel
        }
        cu.imports.removeIf { it.nameAsString == "net.minecraftforge.common.ToolType" }.also { if (it) changed = true }

        // 2. Constants.NBT.TAG_* -> Tag.TAG_*, Constants.BlockFlags.* -> Block.UPDATE_*
        val importedBlockFlags = cu.imports.any { it.nameAsString == "net.minecraftforge.common.util.Constants.BlockFlags" }
        val importedNbtConst = cu.imports.any { it.nameAsString == "net.minecraftforge.common.util.Constants.NBT" }
        for (fa in cu.findAll(FieldAccessExpr::class.java)) {
            val scopeStr = fa.scope.toString()
            if (scopeStr == "Constants.NBT" || scopeStr == "net.minecraftforge.common.util.Constants.NBT" || (importedNbtConst && scopeStr == "NBT")) {
                val mapped = CONSTANT_NBT_MAP[fa.nameAsString] ?: continue
                fa.replace(StaticJavaParser.parseExpression("Tag.$mapped"))
                addImports += "net.minecraft.nbt.Tag"
                changed = true
            } else if (scopeStr == "Constants.BlockFlags" || scopeStr == "net.minecraftforge.common.util.Constants.BlockFlags" || (importedBlockFlags && scopeStr == "BlockFlags")) {
                val mapped = CONSTANT_BLOCK_FLAGS_MAP[fa.nameAsString] ?: continue
                fa.replace(StaticJavaParser.parseExpression("Block.$mapped"))
                addImports += "net.minecraft.world.level.block.Block"
                changed = true
            }
        }
        cu.imports.removeIf {
            it.nameAsString == "net.minecraftforge.common.util.Constants" ||
                it.nameAsString.startsWith("net.minecraftforge.common.util.Constants.")
        }.also { if (it) changed = true }

        // 3. TileEntity / ITickableTileEntity -> BlockEntity & EntityBlock
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val isTe = cls.nameAsString in tileEntityClasses ||
                cls.extendedTypes.any { it.nameAsString in setOf("TileEntity", "BlockEntity") }
            val wasTickable = cls.implementedTypes.any { it.nameAsString == "ITickableTileEntity" }
            if (wasTickable) {
                cls.implementedTypes.removeIf { it.nameAsString == "ITickableTileEntity" }
                cls.methods.filter { it.nameAsString == "tick" && it.parameters.isEmpty() }.forEach { m ->
                    m.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString.endsWith(".Override") }
                }
                changed = true
            }
            if (isTe) {
                val mappedSuper = superclassMap[cls.nameAsString]
                val superPosIndex = mappedSuper?.let { sup ->
                    targetIndex?.constructors(sup)?.firstNotNullOfOrNull { ctor ->
                        val pTypes = parseDescriptorParamTypes(ctor.desc)
                        val pIdx = pTypes.indexOf("net.minecraft.core.BlockPos")
                        if (pIdx >= 0 && pTypes.getOrNull(pIdx + 1) == "net.minecraft.world.level.block.state.BlockState") {
                            pIdx
                        } else {
                            null
                        }
                    }
                }
                for (ctor in cls.constructors) {
                    val hasBlockPos = ctor.parameters.any { it.typeAsString.endsWith("BlockPos") }
                    if (!hasBlockPos) {
                        ctor.addParameter("BlockPos", "pos")
                        ctor.addParameter("BlockState", "state")
                        ctor.body.findFirst(ExplicitConstructorInvocationStmt::class.java).ifPresent { superCall ->
                            if (superPosIndex != null && superPosIndex <= superCall.arguments.size) {
                                superCall.arguments.add(superPosIndex, NameExpr("pos"))
                                superCall.arguments.add(superPosIndex + 1, NameExpr("state"))
                            } else {
                                superCall.addArgument(NameExpr("pos"))
                                superCall.addArgument(NameExpr("state"))
                            }
                        }
                        addImports += "net.minecraft.core.BlockPos"
                        addImports += "net.minecraft.world.level.block.state.BlockState"
                        changed = true
                    }
                }
                for (method in cls.methods.toList()) {
                    // load/read(BlockState, CompoundNBT) -> load(CompoundTag)
                    if ((method.nameAsString == "load" || method.nameAsString == "read") && method.parameters.size == 2 &&
                        method.getParameter(0).typeAsString.endsWith("BlockState")
                    ) {
                        val stateName = method.getParameter(0).nameAsString
                        method.setName("load")
                        method.parameters.removeAt(0)
                        method.body.ifPresent { body ->
                            for (call in body.findAll(MethodCallExpr::class.java)) {
                                if ((call.nameAsString == "load" || call.nameAsString == "read") &&
                                    call.scope.map { it.toString() == "super" }.orElse(false) &&
                                    call.arguments.size == 2 && call.getArgument(0).toString() == stateName
                                ) {
                                    call.setName("load")
                                    call.arguments.removeAt(0)
                                }
                            }
                        }
                        changed = true
                    }
                    // handleUpdateTag(BlockState, CompoundNBT) -> handleUpdateTag(CompoundTag)
                    if (method.nameAsString == "handleUpdateTag" && method.parameters.size == 2 &&
                        method.getParameter(0).typeAsString.substringAfterLast('.') == "BlockState"
                    ) {
                        val stateName = method.getParameter(0).nameAsString
                        method.parameters.removeAt(0)
                        method.body.ifPresent { body ->
                            for (call in body.findAll(MethodCallExpr::class.java)) {
                                if (call.nameAsString == "handleUpdateTag" &&
                                    call.scope.map { it is SuperExpr || it is ThisExpr }.orElse(true) &&
                                    call.arguments.size == 2
                                ) {
                                    call.arguments.removeAt(0)
                                }
                            }
                            if (body.findAll(VariableDeclarator::class.java).none { it.nameAsString == stateName }) {
                                for (ne in body.findAll(NameExpr::class.java).toList()) {
                                    if (ne.nameAsString == stateName) {
                                        ne.replace(StaticJavaParser.parseExpression("this.getBlockState()"))
                                    }
                                }
                            }
                        }
                        changed = true
                    }
                    // save(CompoundNBT) -> saveAdditional(CompoundTag) void
                    if ((method.nameAsString == "save" || method.nameAsString == "write") &&
                        method.parameters.size == 1 &&
                        method.typeAsString.substringAfterLast('.') in setOf("CompoundNBT", "CompoundTag")
                    ) {
                        val paramName = method.getParameter(0).nameAsString
                        method.setName("saveAdditional")
                        method.setType(VoidType())
                        method.annotations.removeIf { it.nameAsString.substringAfterLast('.') in setOf("Nonnull", "NotNull", "Nullable") }
                        method.body.ifPresent { body ->
                            val superAliases = linkedSetOf<String>()
                            for (stmt in body.statements.toList()) {
                                val es = stmt as? ExpressionStmt ?: continue
                                val vde = es.expression as? VariableDeclarationExpr ?: continue
                                val vd = vde.variables.singleOrNull() ?: continue
                                val initCall = vd.initializer.orElse(null) as? MethodCallExpr ?: continue
                                if (initCall.nameAsString in setOf("save", "write", "saveAdditional") &&
                                    initCall.scope.map { it is SuperExpr }.orElse(false) &&
                                    initCall.arguments.size == 1 && initCall.getArgument(0).toString() == paramName
                                ) {
                                    superAliases += vd.nameAsString
                                    stmt.replace(StaticJavaParser.parseStatement("super.saveAdditional($paramName);"))
                                }
                            }
                            if (superAliases.isNotEmpty()) {
                                for (ne in body.findAll(NameExpr::class.java)) {
                                    if (ne.nameAsString in superAliases) {
                                        ne.setName(paramName)
                                    }
                                }
                            }
                            for (ret in body.findAll(ReturnStmt::class.java).toList()) {
                                val expr = ret.expression.orElse(null)
                                if (expr is MethodCallExpr && expr.scope.map { it.toString() == "super" }.orElse(false)) {
                                    expr.setName("saveAdditional")
                                    ret.replace(com.github.javaparser.ast.stmt.ExpressionStmt(expr))
                                } else if (expr is NameExpr && (expr.nameAsString == paramName || expr.nameAsString in superAliases)) {
                                    if (ret === body.statements.lastOrNull()) ret.remove() else ret.setExpression(null)
                                }
                            }
                            for (call in body.findAll(MethodCallExpr::class.java)) {
                                if ((call.nameAsString == "save" || call.nameAsString == "write") &&
                                    call.scope.map { it.toString() == "super" }.orElse(false) &&
                                    call.arguments.size == 1
                                ) {
                                    call.setName("saveAdditional")
                                }
                            }
                        }
                        changed = true
                    }
                    // getUpdatePacket() -> ClientboundBlockEntityDataPacket.create(this)
                    if (method.nameAsString == "getUpdatePacket" && method.parameters.isEmpty() &&
                        method.typeAsString.substringAfterLast('.') in setOf("SUpdateTileEntityPacket", "ClientboundBlockEntityDataPacket")
                    ) {
                        method.setType("ClientboundBlockEntityDataPacket")
                        method.setBody(StaticJavaParser.parseBlock("{ return ClientboundBlockEntityDataPacket.create(this); }"))
                        addImports += "net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket"
                        changed = true
                    }
                }
            }

            // EntityRenderer<T> constructor: EntityRendererManager -> EntityRendererProvider.Context
            val clsAnc = enclosingClassOf(cls)?.let(targetAncestorsOf).orEmpty()
            val clsAncestors = clsAnc
            if ("net.minecraft.client.renderer.entity.EntityRenderer" in clsAncestors) {
                for (ctor in cls.constructors) {
                    for (param in ctor.parameters) {
                        if (param.typeAsString in setOf("EntityRendererManager", "EntityRenderDispatcher")) {
                            param.setType(StaticJavaParser.parseType("EntityRendererProvider.Context"))
                            addImports += "net.minecraft.client.renderer.entity.EntityRendererProvider"
                            changed = true
                        }
                    }
                }
            }

            // BlockEntityRenderer<T> interface & BlockEntityRendererProvider.Context constructor
            if ("net.minecraft.client.renderer.blockentity.BlockEntityRenderer" in clsAnc) {
                val superBer = cls.extendedTypes.firstOrNull { t ->
                    t.nameAsString in setOf("TileEntityRenderer", "BlockEntityRenderer")
                }
                if (superBer != null) {
                    cls.extendedTypes.remove(superBer)
                    val impl = superBer.clone().apply { setName("BlockEntityRenderer") }
                    cls.implementedTypes.add(impl)
                    addImports += "net.minecraft.client.renderer.blockentity.BlockEntityRenderer"
                    changed = true
                }
                for (ctor in cls.constructors) {
                    val dispParam = ctor.parameters.firstOrNull {
                        it.typeAsString in setOf("TileEntityRendererDispatcher", "BlockEntityRenderDispatcher")
                    }
                    if (dispParam != null) {
                        val pName = dispParam.nameAsString
                        dispParam.setType(StaticJavaParser.parseType("BlockEntityRendererProvider.Context"))
                        addImports += "net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider"
                        if (superBer != null) {
                            val superStmts = ctor.body.statements.filterIsInstance<ExplicitConstructorInvocationStmt>()
                                .filter { !it.isThis }
                            superStmts.forEach { it.remove() }
                        }
                        val bodyText = cls.methods.joinToString("\n") { it.toString() }
                        val usesRenderDispatcher = Regex("""\brenderDispatcher\b""").containsMatchIn(bodyText)
                        val usesRenderer = Regex("""\brenderer\b""").containsMatchIn(bodyText)
                        val delegatesThis = ctor.body.statements.filterIsInstance<ExplicitConstructorInvocationStmt>().any { it.isThis }
                        for (fname in listOfNotNull(
                            "renderDispatcher".takeIf { usesRenderDispatcher },
                            "renderer".takeIf { usesRenderer },
                        )) {
                            if (cls.fields.none { f -> f.variables.any { it.nameAsString == fname } }) {
                                cls.addField("BlockEntityRenderDispatcher", fname, Modifier.Keyword.PRIVATE, Modifier.Keyword.FINAL)
                                addImports += "net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher"
                            }
                            if (!delegatesThis && !Regex("""\bthis\.$fname\s*=""").containsMatchIn(ctor.body.toString())) {
                                ctor.body.addStatement(StaticJavaParser.parseStatement("this.$fname = $pName.getBlockEntityRenderDispatcher();"))
                            }
                        }
                        changed = true
                    }
                }
            }

            // BlockEntity subclass methods that dropped leading BlockState param in 1.18.2 (e.g. readNBT / load)
            if ("net.minecraft.world.level.block.entity.BlockEntity" in clsAnc) {
                if (cls.constructors.isEmpty() && !cls.isInterface && !cls.isAbstract) {
                    val clsName = cls.nameAsString
                    cls.addConstructor(Modifier.Keyword.PUBLIC).apply {
                        addParameter("BlockPos", "pos")
                        addParameter("BlockState", "state")
                        setBody(
                            BlockStmt(
                                NodeList(
                                    ExplicitConstructorInvocationStmt(false, null, NodeList(NameExpr("pos"), NameExpr("state")))
                                )
                            )
                        )
                    }
                    addImports += "net.minecraft.core.BlockPos"
                    addImports += "net.minecraft.world.level.block.state.BlockState"
                    changed = true
                }
                for (m in cls.methods) {
                    if (m.nameAsString == "invalidateCaps" && m.parameters.isEmpty() && m.hasModifier(Modifier.Keyword.PROTECTED)) {
                        m.removeModifier(Modifier.Keyword.PROTECTED)
                        m.addModifier(Modifier.Keyword.PUBLIC)
                        changed = true
                    }
                }
            }
            if ("net.minecraft.world.level.block.entity.BlockEntity" in clsAnc && targetIndex != null) {
                for (method in cls.methods) {
                    if (method.parameters.size < 2) continue
                    val p0 = method.getParameter(0)
                    if (p0.typeAsString != "BlockState") continue
                    val mName = method.nameAsString
                    val superCall = method.findAll(MethodCallExpr::class.java).firstOrNull { c ->
                        c.scope.map { it is SuperExpr }.orElse(false) && c.nameAsString == mName && c.arguments.size == method.parameters.size
                    } ?: continue
                    val hasStateSuper = clsAnc.any { anc ->
                        targetIndex.declaredMethods(anc).any { tm ->
                            tm.name == mName && tm.arity == method.parameters.size && "(Lnet/minecraft/world/level/block/state/BlockState;" in tm.desc
                        }
                    }
                    val hasStatelessSuper = clsAnc.any { anc ->
                        targetIndex.declaredMethods(anc).any { tm ->
                            tm.name == mName && tm.arity == method.parameters.size - 1
                        }
                    }
                    if (!hasStateSuper && hasStatelessSuper) {
                        val p0Name = p0.nameAsString
                        superCall.getArgument(0).remove()
                        method.body.ifPresent { body ->
                            for (ne in body.findAll(NameExpr::class.java).toList()) {
                                if (ne.nameAsString == p0Name) {
                                    ne.replace(MethodCallExpr(null, "getBlockState"))
                                }
                            }
                        }
                        p0.remove()
                        changed = true
                    }
                }
            }

            // Block class with hasTileEntity / createTileEntity -> EntityBlock
            val createTeMethod = cls.methods.firstOrNull {
                (it.nameAsString == "createTileEntity" && it.parameters.size == 2) ||
                    (it.nameAsString in setOf("createTileEntity", "createNewTileEntity", "newBlockEntity") && it.parameters.size == 1 &&
                        ("net.minecraft.world.level.block.BaseEntityBlock" in clsAnc ||
                            "net.minecraft.world.level.block.EntityBlock" in clsAnc ||
                            cls.extendedTypes.any { ext -> ext.nameAsString in setOf("ContainerBlock", "BaseEntityBlock") }))
            }
            if (createTeMethod != null) {
                val isTwoArg = createTeMethod.parameters.size == 2
                val oldStateParam = if (isTwoArg) createTeMethod.getParameter(0).nameAsString else ""
                val oldReaderParam = createTeMethod.getParameter(if (isTwoArg) 1 else 0).nameAsString
                cls.methods.filter { it.nameAsString == "hasTileEntity" }.toList().forEach { it.remove() }
                val extendsBaseEntityBlock = "net.minecraft.world.level.block.BaseEntityBlock" in clsAnc ||
                    cls.extendedTypes.any { it.nameAsString in setOf("ContainerBlock", "BaseEntityBlock") }
                val hasEntityBlock = extendsBaseEntityBlock ||
                    "net.minecraft.world.level.block.EntityBlock" in clsAnc ||
                    cls.implementedTypes.any { it.nameAsString == "EntityBlock" }
                if (!hasEntityBlock) {
                    cls.addImplementedType("EntityBlock")
                    addImports += "net.minecraft.world.level.block.EntityBlock"
                }
                createTeMethod.setName("newBlockEntity")
                createTeMethod.setType("BlockEntity")
                createTeMethod.setParameters(
                    NodeList(
                        Parameter(StaticJavaParser.parseType("BlockPos"), "pos"),
                        Parameter(StaticJavaParser.parseType("BlockState"), "state"),
                    )
                )
                addImports += "net.minecraft.core.BlockPos"
                addImports += "net.minecraft.world.level.block.entity.BlockEntity"
                addImports += "net.minecraft.world.level.block.state.BlockState"
                // Align BiFunction<BlockState, IBlockReader/BlockGetter, ...> BlockEntity factory fields & ctors
                fun upgradeBiFunctionType(t: ClassOrInterfaceType) {
                    val args = t.typeArguments.orElse(null) ?: return
                    if (t.nameAsString == "BiFunction" && args.size == 3 &&
                        args[0].asString() == "BlockState" &&
                        args[1].asString() in setOf("IBlockReader", "BlockGetter")
                    ) {
                        t.setTypeArguments(StaticJavaParser.parseType("BlockPos"), StaticJavaParser.parseType("BlockState"), args[2].clone())
                        changed = true
                    }
                }
                cls.fields.forEach { f -> (f.commonType as? ClassOrInterfaceType)?.let(::upgradeBiFunctionType) }
                cls.constructors.forEach { ctor ->
                    ctor.parameters.forEach { p -> (p.type as? ClassOrInterfaceType)?.let(::upgradeBiFunctionType) }
                }
                createTeMethod.body.ifPresent { body ->
                    for (oce in body.findAll(ObjectCreationExpr::class.java).toList()) {
                        if (oce.arguments.isNotEmpty()) continue
                        val tSimple = oce.type.nameAsString
                        val oceAnc = exprOwnerOf(oce)?.let(targetAncestorsOf).orEmpty()
                        if (tSimple in tileEntityClasses ||
                            tSimple.endsWith("TileEntity") ||
                            tSimple.endsWith("BlockEntity") ||
                            "net.minecraft.world.level.block.entity.BlockEntity" in oceAnc
                        ) {
                            oce.addArgument(NameExpr("pos"))
                            oce.addArgument(NameExpr("state"))
                        }
                    }
                    for (call in body.findAll(MethodCallExpr::class.java).toList()) {
                        if (call.nameAsString == "create" && call.arguments.isEmpty() && call.scope.isPresent) {
                            val scAnc = exprOwnerOf(call.scope.get())?.let(targetAncestorsOf).orEmpty()
                            if ("net.minecraft.world.level.block.entity.BlockEntityType" in scAnc ||
                                call.scope.get().toString().let { "TileEntit" in it || "BlockEntit" in it }
                            ) {
                                call.addArgument(NameExpr("pos"))
                                call.addArgument(NameExpr("state"))
                            }
                        }
                        if (isTwoArg && call.nameAsString == "apply" && call.arguments.size == 2 &&
                            call.getArgument(0).toString() == oldStateParam &&
                            call.getArgument(1).toString() == oldReaderParam
                        ) {
                            call.setArgument(0, NameExpr("pos"))
                            call.setArgument(1, NameExpr("state"))
                        }
                    }
                    for (ne in body.findAll(NameExpr::class.java).toList()) {
                        if (isTwoArg && ne.nameAsString == oldStateParam && oldStateParam != "state") {
                            ne.setName("state")
                        } else if (ne.nameAsString == oldReaderParam) {
                            ne.replace(com.github.javaparser.ast.expr.NullLiteralExpr())
                        }
                    }
                }
                val bodyText = createTeMethod.body.map { it.toString() }.orElse("")
                val matchedBeClass = tickableBeClasses.firstOrNull { Regex("""\b$it\b""").containsMatchIn(bodyText) }
                if (matchedBeClass != null && cls.methods.none { it.nameAsString == "getTicker" }) {
                    addImports += "net.minecraft.world.level.Level"
                    addImports += "net.minecraft.world.level.block.entity.BlockEntityTicker"
                    addImports += "net.minecraft.world.level.block.entity.BlockEntityType"
                    val tickerMethod = cls.addMethod("getTicker", Modifier.Keyword.PUBLIC)
                    tickerMethod.addAnnotation("Override")
                    tickerMethod.addParameter("Level", "level")
                    tickerMethod.addParameter("BlockState", "state")
                    tickerMethod.addParameter("BlockEntityType<T>", "type")
                    tickerMethod.addTypeParameter(
                        TypeParameter("T", NodeList(StaticJavaParser.parseClassOrInterfaceType("BlockEntity")))
                    )
                    tickerMethod.setType("BlockEntityTicker<T>")
                    tickerMethod.setBody(
                        StaticJavaParser.parseBlock(
                            "{ return (lvl, pos, st, be) -> { if (be instanceof $matchedBeClass) (($matchedBeClass) be).tick(); }; }"
                        )
                    )
                }
                if (tileEntityClasses.isNotEmpty()) {
                    createTeMethod.body.ifPresent { body ->
                        for (oce in body.findAll(ObjectCreationExpr::class.java)) {
                            if (oce.type.nameAsString in tileEntityClasses &&
                                oce.arguments.none { it.toString() == "pos" }
                            ) {
                                oce.addArgument(NameExpr("pos"))
                                oce.addArgument(NameExpr("state"))
                            }
                        }
                    }
                }
                changed = true
            }
        }
        // 3b. Propagate (BlockPos, BlockState) to BlockEntity factory helpers & callers
        if (blockEntityFactoryHelpers.isNotEmpty()) {
            val helperNames = blockEntityFactoryHelpers.map { it.second }.toSet()
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val clsSimple = cls.nameAsString
                for (m in cls.methods) {
                    if (Triple(clsSimple, m.nameAsString, m.parameters.size) in blockEntityFactoryHelpers) {
                        m.addParameter("BlockPos", "pos")
                        m.addParameter("BlockState", "state")
                        addImports += "net.minecraft.core.BlockPos"
                        addImports += "net.minecraft.world.level.block.state.BlockState"
                        m.body.ifPresent { body ->
                            for (oce in body.findAll(ObjectCreationExpr::class.java)) {
                                val teName = oce.type.nameAsString.substringBefore('<').substringAfterLast('.')
                                if (teName in tileEntityClasses && oce.arguments.none { it.toString() == "pos" }) {
                                    oce.addArgument(NameExpr("pos"))
                                    oce.addArgument(NameExpr("state"))
                                }
                            }
                        }
                        changed = true
                    }
                }
            }
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString !in helperNames) continue
                val encM = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                val posParam = encM.parameters.firstOrNull { it.typeAsString.substringAfterLast('.') == "BlockPos" } ?: continue
                val stateParam = encM.parameters.firstOrNull { it.typeAsString.substringAfterLast('.') == "BlockState" } ?: continue
                val sc = call.scope.orElse(null)
                val matchesHelper = if (sc == null || sc is ThisExpr) {
                    val encCls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.nameAsString
                    encCls != null && Triple(encCls, call.nameAsString, call.arguments.size) in blockEntityFactoryHelpers
                } else if (sc is NameExpr) {
                    Triple(sc.nameAsString, call.nameAsString, call.arguments.size) in blockEntityFactoryHelpers
                } else {
                    false
                }
                if (matchesHelper && call.arguments.none { it.toString() == posParam.nameAsString }) {
                    call.addArgument(NameExpr(posParam.nameAsString))
                    call.addArgument(NameExpr(stateParam.nameAsString))
                    changed = true
                }
            }
        }
        // Anonymous Block subclasses overriding createTileEntity / createNewTileEntity -> newBlockEntity(BlockPos, BlockState)
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            val bodyDecls = oce.anonymousClassBody.orElse(null) ?: continue
            val anonMethods = bodyDecls.filterIsInstance<MethodDeclaration>()
            val teM = anonMethods.firstOrNull {
                (it.nameAsString in setOf("createTileEntity", "createNewTileEntity") && it.parameters.size in 1..2)
            } ?: continue
            val isTwo = teM.parameters.size == 2
            val oldSt = if (isTwo) teM.getParameter(0).nameAsString else ""
            val oldRd = teM.getParameter(if (isTwo) 1 else 0).nameAsString
            bodyDecls.removeIf { it is MethodDeclaration && it.nameAsString == "hasTileEntity" }
            teM.setName("newBlockEntity")
            teM.setType("BlockEntity")
            teM.setParameters(
                NodeList(
                    Parameter(StaticJavaParser.parseType("BlockPos"), "pos"),
                    Parameter(StaticJavaParser.parseType("BlockState"), "state"),
                )
            )
            addImports += "net.minecraft.core.BlockPos"
            addImports += "net.minecraft.world.level.block.entity.BlockEntity"
            addImports += "net.minecraft.world.level.block.state.BlockState"
            teM.body.ifPresent { mBody ->
                for (innerOce in mBody.findAll(ObjectCreationExpr::class.java).toList()) {
                    if (innerOce.arguments.isNotEmpty()) continue
                    val tSimple = innerOce.type.nameAsString
                    if (tSimple in tileEntityClasses || tSimple.endsWith("TileEntity") || tSimple.endsWith("BlockEntity")) {
                        innerOce.addArgument(NameExpr("pos"))
                        innerOce.addArgument(NameExpr("state"))
                    }
                }
                for (call in mBody.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString == "create" && call.arguments.isEmpty() && call.scope.isPresent) {
                        val scs = call.scope.get().toString()
                        if ("TileEntit" in scs || "BlockEntit" in scs) {
                            call.addArgument(NameExpr("pos"))
                            call.addArgument(NameExpr("state"))
                        }
                    }
                }
                for (ne in mBody.findAll(NameExpr::class.java).toList()) {
                    if (isTwo && ne.nameAsString == oldSt && oldSt != "state") ne.setName("state")
                    else if (ne.nameAsString == oldRd) ne.replace(com.github.javaparser.ast.expr.NullLiteralExpr())
                }
            }
            changed = true
        }
        cu.imports.removeIf { it.nameAsString == "net.minecraft.tileentity.ITickableTileEntity" }.also { if (it) changed = true }

        // 4. ITag.INamedTag / Tags.IOptionalNamedTag -> TagKey & makeWrapperTag/createOptional -> create(...)
        for (type in cu.findAll(ClassOrInterfaceType::class.java)) {
            if (type.nameAsString in setOf("INamedTag", "IOptionalNamedTag")) {
                val scopeName = type.scope.map { it.nameAsString }.orElse(null)
                if (scopeName == null || scopeName == "ITag" || scopeName == "Tags") {
                    type.removeScope()
                    type.setName("TagKey")
                    addImports += "net.minecraft.tags.TagKey"
                    changed = true
                }
            }
        }
        if (cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "IOptionalNamedTag" }) {
            cu.imports.removeIf { it.nameAsString == "net.minecraftforge.common.Tags.IOptionalNamedTag" }
        }
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "makeWrapperTag" && call.arguments.size == 1) {
                call.setName("create")
                val arg = call.getArgument(0)
                if (arg is StringLiteralExpr || !arg.toString().contains("ResourceLocation")) {
                    call.setArgument(0, ObjectCreationExpr(null, StaticJavaParser.parseClassOrInterfaceType("ResourceLocation"), NodeList(arg.clone())))
                    addImports += "net.minecraft.resources.ResourceLocation"
                }
                changed = true
            } else if (call.nameAsString == "createOptional" && (call.arguments.size == 1 || call.arguments.size == 2)) {
                call.setName("create")
                if (call.arguments.size == 2) {
                    call.getArgument(1).remove()
                }
                changed = true
            }
        }
        // 4b. WeightedRandom.Item -> WeightedEntry.IntrusiveBase when extended
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            for (ext in cls.extendedTypes.toList()) {
                if (ext.nameAsString == "WeightedEntry" ||
                    (ext.nameAsString == "Item" && ext.scope.map { it.nameAsString in setOf("WeightedRandom", "WeighedRandom") }.orElse(false))
                ) {
                    ext.replace(StaticJavaParser.parseClassOrInterfaceType("WeightedEntry.IntrusiveBase"))
                    addImports += "net.minecraft.util.random.WeightedEntry"
                    changed = true
                }
            }
        }

        // 5. @CapabilityInject -> CapabilityManager.get(new CapabilityToken<>() {})
        for (field in cu.findAll(FieldDeclaration::class.java)) {
            val capAnn = field.annotations.firstOrNull {
                it.nameAsString == "CapabilityInject" || it.nameAsString.endsWith(".CapabilityInject")
            } ?: continue
            val capClassExpr = when (capAnn) {
                is SingleMemberAnnotationExpr -> capAnn.memberValue.toString()
                is NormalAnnotationExpr -> capAnn.pairs.firstOrNull()?.value?.toString()
                else -> null
            } ?: continue
            val targetType = capClassExpr.removeSuffix(".class").trim()
            capAnn.remove()
            val v = field.variables.firstOrNull() ?: continue
            v.setInitializer(StaticJavaParser.parseExpression("CapabilityManager.get(new CapabilityToken<$targetType>() {})"))
            addImports += "net.minecraftforge.common.capabilities.CapabilityManager"
            addImports += "net.minecraftforge.common.capabilities.CapabilityToken"
            changed = true
        }
        cu.imports.removeIf { it.nameAsString == "net.minecraftforge.common.capabilities.CapabilityInject" }.also { if (it) changed = true }

        // 6. ForgeRegistries.TILE_ENTITIES -> BLOCK_ENTITIES, World.OVERWORLD -> Level.OVERWORLD, etc.
        for (fa in cu.findAll(FieldAccessExpr::class.java)) {
            if (fa.scope.toString() == "ForgeRegistries" && fa.nameAsString == "TILE_ENTITIES") {
                fa.setName("BLOCK_ENTITIES")
                changed = true
            } else if (fa.scope.toString() == "ForgeRegistries" && fa.nameAsString == "POTIONS") {
                fa.setName("MOB_EFFECTS")
                changed = true
            } else if (fa.scope.toString() == "ForgeRegistries" && fa.nameAsString == "CONTAINERS") {
                fa.setName("CONTAINERS")
            } else if (fa.scope.toString() == "Registry" && fa.nameAsString == "WORLD_KEY") {
                fa.setName("DIMENSION_REGISTRY")
                changed = true
            } else if (fa.scope.toString() == "Registry" && fa.nameAsString == "ITEM_KEY") {
                fa.setName("ITEM_REGISTRY")
                changed = true
            } else if (fa.scope.toString() == "Registry" && fa.nameAsString == "BLOCK_KEY") {
                fa.setName("BLOCK_REGISTRY")
                changed = true
            } else if (fa.scope.toString() == "Registry" && fa.nameAsString == "FLUID_KEY") {
                fa.setName("FLUID_REGISTRY")
                changed = true
            }
        }

        // 7. ScreenManager.registerFactory -> MenuScreens.register & RenderingRegistry.registerEntityRenderingHandler -> EntityRenderers.register
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            val scope = call.scope.orElse(null)?.toString()
            if (scope == "ScreenManager" && call.nameAsString == "registerFactory") {
                call.setScope(NameExpr("MenuScreens"))
                call.setName("register")
                addImports += "net.minecraft.client.gui.screens.MenuScreens"
                cu.imports.removeIf { it.nameAsString == "net.minecraft.client.gui.ScreenManager" }
                changed = true
            } else if (scope == "RenderingRegistry" && call.nameAsString == "registerEntityRenderingHandler") {
                call.setScope(NameExpr("EntityRenderers"))
                call.setName("register")
                addImports += "net.minecraft.client.renderer.entity.EntityRenderers"
                cu.imports.removeIf { it.nameAsString == "net.minecraftforge.fml.client.registry.RenderingRegistry" }
                changed = true
            } else if (scope == "GlobalEntityTypeAttributes" && call.nameAsString == "put" && call.arguments.size == 2) {
                // Convert GlobalEntityTypeAttributes.put(type, attr.create()) inside event context if already EntityAttributeCreationEvent
                val m = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                val eventParam = m?.parameters?.firstOrNull {
                    it.typeAsString in setOf("EntityAttributeCreationEvent", "FMLCommonSetupEvent")
                }
                if (eventParam != null && eventParam.typeAsString == "EntityAttributeCreationEvent") {
                    call.setScope(NameExpr(eventParam.nameAsString))
                    changed = true
                }
            }
        }

        // 8. World pending tick schedulers -> LevelAccessor.scheduleTick(...)
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            if (call.findCompilationUnit().isEmpty) continue
            val innerScope = call.scope.orElse(null) as? MethodCallExpr ?: continue
            if (call.nameAsString == "scheduleTick" &&
                innerScope.nameAsString in setOf("getPendingFluidTicks", "getPendingBlockTicks", "getLiquidTicks", "getBlockTicks") &&
                innerScope.arguments.isEmpty() && innerScope.scope.isPresent
            ) {
                // Reuse the original scope expression node without cloning so Phase D type/import resolution preserves identity
                val targetWorld = innerScope.scope.get()
                call.setScope(targetWorld)
                changed = true
            }
        }

        // 9. BlockBehaviour.isExceptionForConnection(Block) -> isExceptionForConnection(BlockState)
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString in setOf("cannotAttach", "isExceptionForConnection") && call.arguments.size == 1) {
                val arg = call.getArgument(0)
                val argOwner = exprOwnerOf(arg)
                val mappedArg = argOwner?.let { mappings.mapClassName(it, targetIndex) }
                if (mappedArg == "net.minecraft.world.level.block.Block" || argOwner == "net.minecraft.block.Block") {
                    call.setArgument(0, MethodCallExpr(arg.clone(), "defaultBlockState"))
                    changed = true
                }
            }
        }

        // 10. BlockState.isAir(IBlockReader, BlockPos) -> BlockStateBase.isAir()
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "isAir" && call.arguments.size == 2 && call.scope.isPresent) {
                val scopeExpr = call.scope.get()
                val scopeOwner = exprOwnerOf(scopeExpr)?.let { mappings.mapClassName(it, targetIndex) }
                val looksLikeBlockState = scopeOwner == "net.minecraft.world.level.block.state.BlockState" ||
                    (scopeExpr as? MethodCallExpr)?.nameAsString in setOf("getBlockState", "getDefaultState", "defaultBlockState")
                if (looksLikeBlockState) {
                    call.arguments.clear()
                    changed = true
                }
            }
        }

        // 11. Entity.remove() (0-arg) -> Entity.discard()
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "remove" && call.arguments.isEmpty()) {
                val scopeExpr = call.scope.orElse(null)
                val owner = when (scopeExpr) {
                    null, is ThisExpr, is SuperExpr -> enclosingClassOf(call)
                    else -> exprOwnerOf(scopeExpr)
                }
                val anc = owner?.let(targetAncestorsOf).orEmpty()
                if ("net.minecraft.world.entity.Entity" in anc) {
                    call.setName("discard")
                    changed = true
                }
            }
        }

        // 12. TagKey<Block/Item/Fluid/EntityType>.contains(elem) -> ForgeRegistries.*.tags().getTag(tag).contains(elem)
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "contains" && call.arguments.size == 1 && call.scope.isPresent) {
                val scopeExpr = call.scope.get()
                val scopeTypeStr = resolvedTagTypeParam(scopeExpr, cu, fieldTypeLookup, targetIndex, mappings) ?: continue
                val registryField = when {
                    scopeTypeStr == "Block" || scopeTypeStr.endsWith(".Block") -> "BLOCKS"
                    scopeTypeStr == "Item" || scopeTypeStr.endsWith(".Item") -> "ITEMS"
                    scopeTypeStr == "Fluid" || scopeTypeStr.endsWith(".Fluid") -> "FLUIDS"
                    scopeTypeStr.startsWith("EntityType") -> "ENTITIES"
                    else -> null
                } ?: continue
                val arg = call.getArgument(0)
                val rewrite = StaticJavaParser.parseExpression<Expression>(
                    "ForgeRegistries.$registryField.tags().getTag(${scopeExpr}).contains(${arg})"
                )
                call.replace(rewrite)
                addImports += "net.minecraftforge.registries.ForgeRegistries"
                changed = true
            }
        }

        // 13. RenderSystem legacy GL matrix stack -> RenderSystem.getModelViewStack() + applyModelViewMatrix()
        for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
            val expr = stmt.expression
            if (expr is MethodCallExpr && expr.scope.orElse(null)?.toString() == "RenderSystem") {
                val args = expr.arguments
                val newExpr: Expression? = when {
                    expr.nameAsString == "pushMatrix" && args.isEmpty() ->
                        StaticJavaParser.parseExpression("RenderSystem.getModelViewStack().pushPose()")
                    expr.nameAsString == "popMatrix" && args.isEmpty() ->
                        StaticJavaParser.parseExpression("RenderSystem.getModelViewStack().popPose()")
                    expr.nameAsString in setOf("translatef", "translated") && args.size == 3 ->
                        StaticJavaParser.parseExpression("RenderSystem.getModelViewStack().translate(${args[0]}, ${args[1]}, ${args[2]})")
                    expr.nameAsString in setOf("scalef", "scaled") && args.size == 3 ->
                        StaticJavaParser.parseExpression("RenderSystem.getModelViewStack().scale((float) (${args[0]}), (float) (${args[1]}), (float) (${args[2]}))")
                    expr.nameAsString == "rotatef" && args.size == 4 -> {
                        addImports += "com.mojang.math.Vector3f"
                        StaticJavaParser.parseExpression(
                            "RenderSystem.getModelViewStack().mulPose(new Vector3f((float) (${args[1]}), (float) (${args[2]}), (float) (${args[3]})).rotationDegrees((float) (${args[0]})))"
                        )
                    }
                    else -> null
                }
                if (newExpr != null) {
                    stmt.setExpression(newExpr)
                    val block = stmt.parentNode.orElse(null) as? BlockStmt
                    if (block != null) {
                        val idx = block.statements.indexOf(stmt)
                        if (idx >= 0) {
                            block.statements.add(idx + 1, StaticJavaParser.parseStatement("RenderSystem.applyModelViewMatrix();"))
                        }
                    }
                    changed = true
                }
            }
        }

        // 14. Screen.buttons -> renderables
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val clsAnc = enclosingClassOf(cls)?.let(targetAncestorsOf).orEmpty()
            if ("net.minecraft.client.gui.screens.Screen" !in clsAnc) continue
            for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
                val sc = call.scope.orElse(null)
                val isButtonsRef = (sc is FieldAccessExpr && sc.nameAsString == "buttons" && sc.scope is ThisExpr) ||
                    (sc is NameExpr && sc.nameAsString == "buttons")
                if (!isButtonsRef) continue
                when {
                    call.nameAsString == "clear" && call.arguments.isEmpty() -> {
                        call.replace(StaticJavaParser.parseExpression("this.clearWidgets()"))
                        changed = true
                    }
                    call.nameAsString == "add" && call.arguments.size == 1 -> {
                        call.replace(MethodCallExpr(ThisExpr(), "addRenderableWidget", NodeList(call.getArgument(0).clone())))
                        changed = true
                    }
                }
            }
            for (expr in cls.findAll(Expression::class.java).toList()) {
                val isButtonsField = (expr is FieldAccessExpr && expr.nameAsString == "buttons" && expr.scope is ThisExpr) ||
                    (expr is NameExpr && expr.nameAsString == "buttons" && expr.parentNode.map { it !is FieldAccessExpr || it.scope === expr }.orElse(true))
                if (isButtonsField && expr.parentNode.isPresent) {
                    addImports += "net.minecraft.client.gui.components.AbstractWidget"
                    expr.replace(StaticJavaParser.parseExpression(
                        "this.renderables.stream().filter(AbstractWidget.class::isInstance).map(AbstractWidget.class::cast).toList()"
                    ))
                    changed = true
                }
            }
        }

        // 13b. Blaze3D / OpenGL core-profile migrations: _alphaFunc removal, GlStateManager._color4f/_color3f,
        // TextureManager.bind(loc) -> RenderSystem.setShader/setShaderTexture, and GL11.glBegin(GL_QUADS)..glEnd -> Tesselator
        for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
            val expr = stmt.expression
            if (expr !is MethodCallExpr) continue
            val scStr = expr.scope.orElse(null)?.toString() ?: ""
            when {
                (scStr == "GlStateManager" || scStr == "RenderSystem") &&
                    expr.nameAsString in setOf("_alphaFunc", "alphaFunc", "_enableAlphaTest", "enableAlphaTest", "_disableAlphaTest", "disableAlphaTest") -> {
                    stmt.remove()
                    changed = true
                }
                scStr == "TextureManager" || (expr.nameAsString == "bind" && expr.arguments.size == 1 && expr.scope.map { s ->
                    exprOwnerOf(s)?.let { mappings.mapClassName(it, targetIndex) } == "net.minecraft.client.renderer.texture.TextureManager"
                }.orElse(false)) -> {
                    if (expr.nameAsString == "bind" && expr.arguments.size == 1) {
                        val locArg = expr.getArgument(0).clone()
                        val block = stmt.parentNode.orElse(null) as? BlockStmt
                        if (block != null) {
                            val idx = block.statements.indexOf(stmt)
                            if (idx >= 0) {
                                block.statements[idx] = StaticJavaParser.parseStatement("RenderSystem.setShader(GameRenderer::getPositionTexShader);")
                                block.statements.add(idx + 1, ExpressionStmt(MethodCallExpr(NameExpr("RenderSystem"), "setShaderTexture", NodeList(IntegerLiteralExpr("0"), locArg))))
                                addImports += "com.mojang.blaze3d.systems.RenderSystem"
                                addImports += "net.minecraft.client.renderer.GameRenderer"
                                changed = true
                            }
                        }
                    }
                }
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            val scStr = call.scope.orElse(null)?.toString() ?: continue
            if (scStr == "GlStateManager" && call.nameAsString == "_color4f" && call.arguments.size == 4) {
                call.setScope(NameExpr("RenderSystem"))
                call.setName("setShaderColor")
                addImports += "com.mojang.blaze3d.systems.RenderSystem"
                changed = true
            } else if ((scStr == "GlStateManager" && call.nameAsString == "_color3f" || scStr == "RenderSystem" && call.nameAsString == "color3f") && call.arguments.size == 3) {
                call.setScope(NameExpr("RenderSystem"))
                call.setName("setShaderColor")
                call.addArgument(StaticJavaParser.parseExpression("1.0F"))
                addImports += "com.mojang.blaze3d.systems.RenderSystem"
                changed = true
            }
        }
        for (block in cu.findAll(BlockStmt::class.java).toList()) {
            val stmts = block.statements
            var idx = 0
            while (idx < stmts.size) {
                val startCall = (stmts[idx] as? ExpressionStmt)?.expression as? MethodCallExpr
                val isGlBeginQuads = startCall != null &&
                    startCall.scope.map { it.toString() == "GL11" }.orElse(false) &&
                    startCall.nameAsString == "glBegin" &&
                    startCall.arguments.size == 1 &&
                    startCall.getArgument(0).toString().endsWith("GL_QUADS")
                if (!isGlBeginQuads) {
                    idx++
                    continue
                }
                var endIdx = idx + 1
                val vertices = mutableListOf<String>()
                var pendingUv: Pair<Expression, Expression>? = null
                var valid = true
                while (endIdx < stmts.size) {
                    val c = (stmts[endIdx] as? ExpressionStmt)?.expression as? MethodCallExpr
                    if (c == null || !c.scope.map { it.toString() == "GL11" }.orElse(false)) {
                        valid = false
                        break
                    }
                    if (c.nameAsString == "glEnd" && c.arguments.isEmpty()) break
                    if (c.nameAsString in setOf("glTexCoord2d", "glTexCoord2f") && c.arguments.size == 2) {
                        pendingUv = c.getArgument(0).clone() to c.getArgument(1).clone()
                    } else if (c.nameAsString in setOf("glVertex2d", "glVertex2f") && c.arguments.size == 2 && pendingUv != null) {
                        val (u, v) = pendingUv
                        val x = c.getArgument(0).clone()
                        val y = c.getArgument(1).clone()
                        vertices += "mpBuf.vertex((double) ($x), (double) ($y), 0.0D).uv((float) ($u), (float) ($v)).endVertex();"
                        pendingUv = null
                    } else {
                        valid = false
                        break
                    }
                    endIdx++
                }
                if (valid && endIdx < stmts.size && vertices.isNotEmpty()) {
                    for (rem in endIdx downTo idx) {
                        stmts.removeAt(rem)
                    }
                    val repl = mutableListOf(
                        StaticJavaParser.parseStatement("RenderSystem.setShader(GameRenderer::getPositionTexShader);"),
                        StaticJavaParser.parseStatement("BufferBuilder mpBuf = Tesselator.getInstance().getBuilder();"),
                        StaticJavaParser.parseStatement("mpBuf.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);"),
                    )
                    vertices.forEach { repl += StaticJavaParser.parseStatement(it) }
                    repl += StaticJavaParser.parseStatement("Tesselator.getInstance().end();")
                    stmts.addAll(idx, repl)
                    addImports += "com.mojang.blaze3d.systems.RenderSystem"
                    addImports += "com.mojang.blaze3d.vertex.BufferBuilder"
                    addImports += "com.mojang.blaze3d.vertex.DefaultVertexFormat"
                    addImports += "com.mojang.blaze3d.vertex.Tesselator"
                    addImports += "com.mojang.blaze3d.vertex.VertexFormat"
                    addImports += "net.minecraft.client.renderer.GameRenderer"
                    changed = true
                    idx += repl.size
                } else {
                    idx++
                }
            }
        }

        // 15. Obsolete imperative IDynamicBakedModel.register(...) in ModelBakeEvent listeners
        for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
            val call = stmt.expression as? MethodCallExpr ?: continue
            if (call.nameAsString != "register" || call.arguments.isEmpty()) continue
            val scopeExpr = call.scope.orElse(null) ?: continue
            val owner1165 = exprOwnerOf(scopeExpr) ?: continue
            val mappedOwner = mappings.mapClassName(owner1165, targetIndex)
            if (targetIndex != null && targetIndex.isSubtype(mappedOwner, "net.minecraftforge.client.model.data.IDynamicBakedModel") &&
                targetIndex.findMethodsByName(mappedOwner, "register").isEmpty() &&
                targetIndex.has("$mappedOwner\$Loader")
            ) {
                stmt.remove()
                changed = true
            }
        }

        // 16. Generic orphaned SimpleChannel-wrapper packet migration
        if (orphanedPackets.isNotEmpty()) {
            val modId = defaultModId ?: "modporter"
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val spec = orphanedPackets[cls.nameAsString] ?: continue
                if (cls.extendedTypes.any { it.nameAsString == spec.superSimple }) {
                    cls.extendedTypes.removeIf { it.nameAsString == spec.superSimple }
                    spec.superImport?.let { impFqn -> cu.imports.removeIf { it.nameAsString == impFqn } }
                    val handlerCls = cls.members.filterIsInstance<ClassOrInterfaceDeclaration>()
                        .firstOrNull { h -> h.isStatic && h.methods.any { it.nameAsString == "handle" } }
                    if (handlerCls != null) {
                        handlerCls.extendedTypes.clear()
                        for (m in handlerCls.methods) {
                            m.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString.endsWith(".Override") }
                        }
                    }
                    val pktSlug = cls.nameAsString.lowercase().replace(Regex("[^a-z0-9_]"), "_")
                    if (cls.fields.none { f -> f.variables.any { it.nameAsString == "CHANNEL" } }) {
                        val channelDecl = StaticJavaParser.parseBodyDeclaration(
                            "private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(" +
                                "new ResourceLocation(\"$modId\", \"$pktSlug\"), () -> \"1\", \"1\"::equals, \"1\"::equals);"
                        )
                        cls.members.add(0, channelDecl)
                    }
                    if (cls.methods.none { it.nameAsString == "register" }) {
                        val regMethod = StaticJavaParser.parseBodyDeclaration(
                            "public static void register(Handler handler) { " +
                                "CHANNEL.registerMessage(0, ${cls.nameAsString}.class, handler::encode, handler::decode, handler::handle); }"
                        )
                        cls.addMember(regMethod)
                    }
                    if (cls.methods.none { it.nameAsString == "send" }) {
                        val sendDecl = if (spec.isClientToServer) {
                            StaticJavaParser.parseBodyDeclaration("public void send() { CHANNEL.sendToServer(this); }")
                        } else {
                            addImports += "net.minecraftforge.network.PacketDistributor"
                            StaticJavaParser.parseBodyDeclaration("public void send(PacketDistributor.PacketTarget target) { CHANNEL.send(target, this); }")
                        }
                        cls.addMember(sendDecl)
                    }
                    addImports += "net.minecraft.resources.ResourceLocation"
                    addImports += "net.minecraftforge.network.NetworkRegistry"
                    addImports += "net.minecraftforge.network.simple.SimpleChannel"
                    changed = true
                }
            }
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "register" && call.arguments.size == 2 && call.scope.isPresent) {
                    val classArg = call.getArgument(0).toString().removeSuffix(".class").trim()
                    val spec = orphanedPackets[classArg] ?: continue
                    val scopeIdent = (call.scope.get() as? NameExpr)?.nameAsString ?: continue
                    val scopeImport = cu.imports.firstOrNull { !it.isAsterisk && it.nameAsString.endsWith(".$scopeIdent") }?.nameAsString
                    if (scopeImport != null && targetIndex?.has(scopeImport) == false) {
                        cu.imports.removeIf { it.nameAsString == scopeImport }
                        call.setScope(NameExpr(spec.simpleName))
                        call.setArguments(NodeList(call.getArgument(1).clone()))
                        changed = true
                    }
                }
            }
        }

        // 17. RenderGameOverlayEvent.Pre/Post + moved ElementType -> PreLayer/PostLayer + ForgeIngameGui.*_ELEMENT
        for (method in cu.findAll(MethodDeclaration::class.java)) {
            val evtParam = method.parameters.firstOrNull { p ->
                val t = p.typeAsString
                t == "RenderGameOverlayEvent.Pre" || t == "RenderGameOverlayEvent.Post" ||
                    t == "Pre" || t == "Post"
            } ?: continue
            val isOverlayEvent = cu.imports.any { it.nameAsString.startsWith("net.minecraftforge.client.event.RenderGameOverlayEvent") }
            if (!isOverlayEvent) continue
            val overlayFields = method.findAll(FieldAccessExpr::class.java).filter { fa ->
                (fa.scope.toString() == "ElementType" || fa.scope.toString().endsWith(".ElementType")) &&
                    fa.nameAsString in OVERLAY_ELEMENT_TO_INGAME
            }
            if (overlayFields.isEmpty()) continue
            val isPre = evtParam.typeAsString.endsWith("Pre")
            evtParam.setType(
                StaticJavaParser.parseType(
                    if (isPre) "RenderGameOverlayEvent.PreLayer" else "RenderGameOverlayEvent.PostLayer"
                )
            )
            val evtName = evtParam.nameAsString
            for (call in method.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "getType" && call.arguments.isEmpty() && call.scope.map { it.toString() == evtName }.orElse(false)) {
                    call.setName("getOverlay")
                }
            }
            for (fa in overlayFields) {
                val mappedField = OVERLAY_ELEMENT_TO_INGAME.getValue(fa.nameAsString)
                fa.replace(FieldAccessExpr(NameExpr("ForgeIngameGui"), mappedField))
            }
            addImports += "net.minecraftforge.client.event.RenderGameOverlayEvent"
            addImports += "net.minecraftforge.client.gui.ForgeIngameGui"
            if (cu.findAll(FieldAccessExpr::class.java).none { it.scope.toString() == "ElementType" }) {
                cu.imports.removeIf { it.nameAsString == "net.minecraftforge.client.event.RenderGameOverlayEvent.ElementType" }
            }
            changed = true
        }

        // 18. Normalize inverted literal bounds in 6-arg makeCuboidShape / box / Shapes.create (1.18.2 Shapes.box asserts min <= max)
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.arguments.size == 6 && call.nameAsString in setOf("makeCuboidShape", "box", "create")) {
                val scopeStr = call.scope.map { it.toString() }.orElse("")
                val isShapeFactory = scopeStr in setOf("", "Block", "VoxelShapes", "Shapes") ||
                    scopeStr.endsWith(".Block") || scopeStr.endsWith(".Shapes") || scopeStr.endsWith(".VoxelShapes")
                if (!isShapeFactory) continue
                for (axis in 0..2) {
                    val a = call.getArgument(axis)
                    val b = call.getArgument(axis + 3)
                    val va = parseNumericLiteral(a) ?: continue
                    val vb = parseNumericLiteral(b) ?: continue
                    if (va > vb) {
                        val aClone = a.clone()
                        val bClone = b.clone()
                        call.setArgument(axis, bClone)
                        call.setArgument(axis + 3, aClone)
                        changed = true
                    }
                }
            }
        }

        // 19. Generic BlockItem fallback registration for block-only external module classes
        // When an external module superclass defines factory helpers (e.g. blockProp/itemProp) and a subclass declares
        // Block fields with zero Item fields, Forge's RegistryEvent<Item> listener ensures BlockItems still register.
        if (targetIndex != null) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val mappedSuper = superclassMap[cls.nameAsString] ?: continue
                if (mappedSuper.startsWith("net.minecraft.") || mappedSuper.startsWith("net.minecraftforge.") || mappedSuper == "java.lang.Object") continue
                val isModuleBase = targetIndex.findMethodByArity(mappedSuper, "blockProp", 1).isNotEmpty() &&
                    targetIndex.findMethodByArity(mappedSuper, "itemProp", 0).isNotEmpty()
                if (!isModuleBase) continue
                val blockFields = mutableListOf<Pair<String, Boolean>>()
                var hasItemField = false
                for (fd in cls.fields) {
                    if (!fd.isStatic) continue
                    val typeFqn = runCatching { fd.commonType.resolve().asReferenceType().qualifiedName }.getOrNull()
                        ?: fd.variables.firstOrNull()?.initializer?.orElse(null)?.let(exprOwnerOf)
                        ?: fd.commonType.asString()
                    val anc = targetAncestorsOf(typeFqn)
                    val isBlock = "net.minecraft.world.level.block.Block" in anc
                    val isItem = "net.minecraft.world.item.Item" in anc
                    if (isItem) hasItemField = true
                    if (isBlock) {
                        val noItem = fd.annotations.any { it.nameAsString.substringAfterLast('.') == "NoItem" }
                        if (!noItem) {
                            val hasCreateItem = anc.any { a ->
                                targetIndex.findMethod(a, "createItem", "(Lnet/minecraft/world/item/Item\$Properties;)Lnet/minecraft/world/item/BlockItem;") != null
                            }
                            for (v in fd.variables) {
                                blockFields += v.nameAsString to hasCreateItem
                            }
                        }
                    }
                }
                if (blockFields.isNotEmpty() && !hasItemField) {
                    val regStmts = blockFields.joinToString("\n") { (fname, usesCreateItem) ->
                        val itemExpr = if (usesCreateItem) "$fname.createItem(new Item.Properties())" else "new BlockItem($fname, new Item.Properties())"
                        "    if ($fname.getRegistryName() != null && !ForgeRegistries.ITEMS.containsKey($fname.getRegistryName())) { evt.getRegistry().register($itemExpr.setRegistryName($fname.getRegistryName())); }"
                    }
                    val listenerStmt = StaticJavaParser.parseStatement(
                        "FMLJavaModLoadingContext.get().getModEventBus().addGenericListener(Item.class, (java.util.function.Consumer<RegistryEvent.Register<Item>>) evt -> {\n$regStmts\n});"
                    )
                    val preInitMethod = cls.methods.firstOrNull { it.nameAsString == "preInit" && it.parameters.isEmpty() }
                        ?: cls.addMethod("preInit", Modifier.Keyword.PROTECTED).apply {
                            addAnnotation("Override")
                        }
                    val body = preInitMethod.body.orElseGet { BlockStmt().also { preInitMethod.setBody(it) } }
                    if (body.statements.none { "ForgeRegistries.ITEMS.containsKey" in it.toString() }) {
                        body.addStatement(listenerStmt)
                        addImports += "net.minecraft.world.item.Item"
                        addImports += "net.minecraft.world.item.BlockItem"
                        addImports += "net.minecraftforge.event.RegistryEvent"
                        addImports += "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext"
                        addImports += "net.minecraftforge.registries.ForgeRegistries"
                        changed = true
                    }
                }
            }
        }

        // 20. Forge 1.16.5 ExtensionPoint -> 1.18.2 ConfigGuiHandler.ConfigGuiFactory & IExtensionPoint.DisplayTest
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "registerExtensionPoint" || call.arguments.size != 2) continue
            val arg0 = call.getArgument(0)
            val arg1 = call.getArgument(1)
            val arg0Text = arg0.toString()
            val isConfigGui = arg0Text == "ExtensionPoint.CONFIGGUIFACTORY" ||
                (arg0 is NameExpr && arg0.nameAsString == "CONFIGGUIFACTORY" && cu.imports.any { it.nameAsString.endsWith(".ExtensionPoint.CONFIGGUIFACTORY") })
            val isDisplayTest = arg0Text == "ExtensionPoint.DISPLAYTEST" ||
                (arg0 is NameExpr && arg0.nameAsString == "DISPLAYTEST" && cu.imports.any { it.nameAsString.endsWith(".ExtensionPoint.DISPLAYTEST") })
            if (isConfigGui) {
                call.setArgument(0, StaticJavaParser.parseExpression("ConfigGuiHandler.ConfigGuiFactory.class"))
                val unwrapped = if (arg1 is LambdaExpr && arg1.parameters.isEmpty() && arg1.expressionBody.isPresent) {
                    arg1.expressionBody.get().clone().toString()
                } else {
                    "($arg1).get()"
                }
                call.setArgument(1, StaticJavaParser.parseExpression("() -> new ConfigGuiHandler.ConfigGuiFactory($unwrapped)"))
                addImports += "net.minecraftforge.client.ConfigGuiHandler"
                changed = true
            } else if (isDisplayTest) {
                call.setArgument(0, StaticJavaParser.parseExpression("IExtensionPoint.DisplayTest.class"))
                val lambdaBody = (arg1 as? LambdaExpr)?.takeIf { it.parameters.isEmpty() }?.expressionBody?.orElse(null)
                if (lambdaBody is MethodCallExpr && lambdaBody.nameAsString == "of" && lambdaBody.arguments.size == 2 &&
                    lambdaBody.scope.map { it.toString().endsWith("Pair") }.orElse(false)
                ) {
                    val a = lambdaBody.getArgument(0)
                    val b = lambdaBody.getArgument(1)
                    call.setArgument(1, StaticJavaParser.parseExpression("() -> new IExtensionPoint.DisplayTest($a, $b)"))
                }
                addImports += "net.minecraftforge.fml.IExtensionPoint"
                changed = true
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString == "IGNORESERVERONLY" && fa.scope.toString() == "FMLNetworkConstants") {
                fa.replace(StaticJavaParser.parseExpression("IExtensionPoint.DisplayTest.IGNORESERVERONLY"))
                addImports += "net.minecraftforge.fml.IExtensionPoint"
                changed = true
            }
        }
        if (cu.imports.any { it.nameAsString == "net.minecraftforge.fml.ExtensionPoint" || it.nameAsString.startsWith("net.minecraftforge.fml.ExtensionPoint.") } &&
            cu.findAll(FieldAccessExpr::class.java).none { it.scope.toString() == "ExtensionPoint" } &&
            cu.findAll(NameExpr::class.java).none { it.nameAsString == "ExtensionPoint" }
        ) {
            cu.imports.removeIf { it.nameAsString == "net.minecraftforge.fml.ExtensionPoint" || it.nameAsString.startsWith("net.minecraftforge.fml.ExtensionPoint.") }
            changed = true
        }

        // 21. FMLLoader.getLaunchClassLoader() -> Thread.currentThread().getContextClassLoader()
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString == "getLaunchClassLoader" && call.arguments.isEmpty() &&
                call.scope.map { it.toString() == "FMLLoader" || it.toString().endsWith(".FMLLoader") }.orElse(false)
            ) {
                call.replace(StaticJavaParser.parseExpression("Thread.currentThread().getContextClassLoader()"))
                changed = true
            }
        }

        // 22. Static nested class migration: outerExpr.new Inner(args) -> new Outer.Inner(args)
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty || !oce.scope.isPresent) continue
            val sc = oce.scope.get()
            val outer1165 = exprOwnerOf(sc) ?: continue
            val innerName = oce.type.nameAsString
            val mappedOuter = mappings.mapClassName(outer1165, targetIndex)
            val mappedComposite = mappings.mapClassName("$outer1165\$$innerName", targetIndex)
            val candidateFqn = if (targetIndex != null && targetIndex.has(mappedComposite)) {
                mappedComposite
            } else {
                "$mappedOuter\$$innerName"
            }
            if (targetIndex != null && targetIndex.has(candidateFqn) && targetIndex.classes[candidateFqn]?.outer == null) {
                val outerSimple = candidateFqn.substringBeforeLast('$').substringAfterLast('.')
                val innerSimple = candidateFqn.substringAfterLast('$')
                oce.removeScope()
                oce.setType(StaticJavaParser.parseClassOrInterfaceType("$outerSimple.$innerSimple"))
                changed = true
            }
        }

        // 23. ModFileInfo -> IModFileInfo for ModList.get().getModFileById(...)
        for (vde in cu.findAll(VariableDeclarationExpr::class.java).toList()) {
            val hasGetModFile = vde.variables.any { v ->
                v.typeAsString == "ModFileInfo" && v.initializer.map { init ->
                    init.findAll(MethodCallExpr::class.java).any { it.nameAsString == "getModFileById" }
                }.orElse(false)
            }
            if (hasGetModFile) {
                vde.variables.forEach { v ->
                    if (v.typeAsString == "ModFileInfo") {
                        v.setType(StaticJavaParser.parseClassOrInterfaceType("IModFileInfo"))
                    }
                }
                addImports += "net.minecraftforge.forgespi.language.IModFileInfo"
                changed = true
            }
        }
        if (cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "ModFileInfo" } &&
            cu.imports.removeIf { it.nameAsString.endsWith(".ModFileInfo") }
        ) {
            changed = true
        }

        // 24. new RealmsBridgeScreen().switchToRealms(screen) -> Minecraft.getInstance().setScreen(new RealmsMainScreen(screen))
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString == "switchToRealms" && call.arguments.size == 1 && call.scope.isPresent) {
                val sc = call.scope.get() as? ObjectCreationExpr ?: continue
                if (sc.type.nameAsString == "RealmsBridgeScreen") {
                    val arg0 = call.getArgument(0)
                    val mcGet = MethodCallExpr(NameExpr("Minecraft"), "getInstance")
                    val realmsScreen = ObjectCreationExpr(null, StaticJavaParser.parseClassOrInterfaceType("RealmsMainScreen"), NodeList(arg0))
                    val setScreenCall = MethodCallExpr(mcGet, "setScreen", NodeList(realmsScreen))
                    call.replace(setScreenCall)
                    addImports += "net.minecraft.client.Minecraft"
                    addImports += "com.mojang.realmsclient.RealmsMainScreen"
                    cu.imports.removeIf { it.nameAsString == "net.minecraft.realms.RealmsBridgeScreen" }
                    changed = true
                }
            }
        }

        // 25a. CauldronBlock.LEVEL -> LayeredCauldronBlock.LEVEL (plus WATER_CAULDRON in guarded state check)
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString == "LEVEL" && fa.scope.toString() == "CauldronBlock") {
                val ancestorAnd = fa.findAncestor(BinaryExpr::class.java) { it.operator == BinaryExpr.Operator.AND }.orElse(null)
                if (ancestorAnd != null) {
                    for (otherFa in ancestorAnd.findAll(FieldAccessExpr::class.java).toList()) {
                        if (otherFa.nameAsString == "CAULDRON" && otherFa.scope.toString() == "Blocks") {
                            otherFa.setName("WATER_CAULDRON")
                        }
                    }
                }
                fa.setScope(NameExpr("LayeredCauldronBlock"))
                addImports += "net.minecraft.world.level.block.LayeredCauldronBlock"
                changed = true
            }
        }

        // 25b. Option.NARRATOR / AbstractOption.NARRATOR.func_216722_a(opts, delta) -> NarratorStatus.byId + NarratorChatListener
        for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
            val call = stmt.expression as? MethodCallExpr ?: continue
            if (call.nameAsString == "func_216722_a" && call.arguments.size == 2 &&
                call.scope.map {
                    val s = it.toString()
                    s == "Option.NARRATOR" || s.endsWith(".Option.NARRATOR") ||
                        s == "AbstractOption.NARRATOR" || s.endsWith(".AbstractOption.NARRATOR")
                }.orElse(false)
            ) {
                val optsExpr = call.getArgument(0)
                if (targetIndex != null) {
                    for (fa in optsExpr.findAll(FieldAccessExpr::class.java)) {
                        val scOwner = exprOwnerOf(fa.scope)?.let { mappings.mapClassName(it, targetIndex) } ?: continue
                        val mappedName = mappings.mapField(scOwner, fa.nameAsString, targetIndex)?.mojName ?: continue
                        if (mappedName != fa.nameAsString) fa.setName(mappedName)
                    }
                }
                val opts = optsExpr.toString()
                val delta = call.getArgument(1)
                val block = stmt.parentNode.orElse(null) as? BlockStmt ?: continue
                val idx = block.statements.indexOf(stmt)
                if (idx >= 0) {
                    val s1 = StaticJavaParser.parseStatement("$opts.narratorStatus = NarratorStatus.byId($opts.narratorStatus.getId() + ($delta));")
                    val s2 = StaticJavaParser.parseStatement("NarratorChatListener.INSTANCE.updateNarratorStatus($opts.narratorStatus);")
                    block.statements.removeAt(idx)
                    block.statements.add(idx, s1)
                    block.statements.add(idx + 1, s2)
                    addImports += "net.minecraft.client.NarratorStatus"
                    addImports += "net.minecraft.client.gui.chat.NarratorChatListener"
                    changed = true
                }
            }
        }

        // 25c. save.needsConversion() -> (save.getSummary() != null && save.getSummary().requiresManualConversion())
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "needsConversion" && call.arguments.isEmpty() && call.scope.isPresent) {
                val sc = call.scope.get()
                val owner1165 = exprOwnerOf(sc) ?: continue
                if (mappings.mapClassName(owner1165, targetIndex) == "net.minecraft.world.level.storage.LevelStorageSource\$LevelStorageAccess") {
                    call.replace(StaticJavaParser.parseExpression("($sc.getSummary() != null && $sc.getSummary().requiresManualConversion())"))
                    changed = true
                }
            }
        }

        // 25d. for (ClassInstanceMultiMap<Entity> list : chunk.getEntityLists()) -> Collections.singletonList(level.getEntitiesOfClass(...))
        for (fe in cu.findAll(ForEachStmt::class.java).toList()) {
            val call = fe.iterable as? MethodCallExpr ?: continue
            if (call.nameAsString == "getEntityLists" && call.arguments.isEmpty() && call.scope.isPresent) {
                val sc = call.scope.get()
                val owner1165 = exprOwnerOf(sc) ?: continue
                if (mappings.mapClassName(owner1165, targetIndex) == "net.minecraft.world.level.chunk.LevelChunk") {
                    val vd = fe.variable.variables.firstOrNull() ?: continue
                    vd.setType(StaticJavaParser.parseType("java.util.List<Entity>"))
                    fe.setIterable(
                        StaticJavaParser.parseExpression(
                            "java.util.Collections.singletonList($sc.getLevel().getEntitiesOfClass(Entity.class, " +
                                "new net.minecraft.world.phys.AABB($sc.getPos().getMinBlockX(), $sc.getLevel().getMinBuildHeight(), $sc.getPos().getMinBlockZ(), " +
                                "$sc.getPos().getMaxBlockX() + 1, $sc.getLevel().getMaxBuildHeight(), $sc.getPos().getMaxBlockZ() + 1)))"
                        )
                    )
                    cu.imports.removeIf { it.nameAsString == "net.minecraft.util.ClassInstanceMultiMap" }
                    changed = true
                }
            }
        }

        // 26. Forge 1.18.2 Capability IStorage removal -> CapabilityStorageSupport
        val hasCapIStorageImport = cu.imports.any {
            it.nameAsString == "net.minecraftforge.common.capabilities.Capability.IStorage" ||
                it.nameAsString == "net.minecraftforge.common.capabilities.Capability" ||
                (it.isAsterisk && it.nameAsString == "net.minecraftforge.common.capabilities")
        }
        for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (t.findCompilationUnit().isEmpty) continue
            val baseName = t.nameAsString
            val scopeName = t.scope.map { it.nameWithScope }.orElse(null)
            if (baseName == "IStorage" &&
                (scopeName == "Capability" || scopeName?.endsWith(".Capability") == true || (scopeName == null && hasCapIStorageImport))
            ) {
                val newType = StaticJavaParser.parseClassOrInterfaceType("CapabilityStorageSupport.Storage")
                t.typeArguments.ifPresent { args ->
                    newType.setTypeArguments(NodeList<Type>().apply { args.forEach { add(it.clone()) } })
                }
                t.replace(newType)
                neededSupports += "CapabilityStorageSupport"
                supportImport("CapabilityStorageSupport")?.let { addImports += it }
                changed = true
            }
        }
        cu.imports.removeIf { it.nameAsString == "net.minecraftforge.common.capabilities.Capability.IStorage" }.also { if (it) changed = true }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            val scExpr = call.scope.orElse(null) ?: continue
            val scStr = scExpr.toString()
            if (call.nameAsString == "register" && call.arguments.size == 3 &&
                (scStr == "CapabilityManager.INSTANCE" || scStr.endsWith(".CapabilityManager.INSTANCE"))
            ) {
                val arg0Cls = (call.getArgument(0) as? ClassExpr)?.typeAsString
                if (arg0Cls != null) {
                    val impFqn = cu.imports.firstOrNull { !it.isAsterisk && it.nameAsString.endsWith(".$arg0Cls") }?.nameAsString
                        ?: if ('.' in arg0Cls) arg0Cls else if (cuPkg.isNotEmpty()) "$cuPkg.$arg0Cls" else arg0Cls
                    registeredCapClasses += impFqn
                }
                call.setScope(NameExpr("CapabilityStorageSupport"))
                neededSupports += "CapabilityStorageSupport"
                supportImport("CapabilityStorageSupport")?.let { addImports += it }
                changed = true
                continue
            }
            if (call.nameAsString in setOf("writeNBT", "readNBT", "getStorage")) {
                val scOwner = exprOwnerOf(scExpr)?.let { mappings.mapClassName(it, targetIndex) }
                val isCap = scOwner == "net.minecraftforge.common.capabilities.Capability" ||
                    cu.findAll(FieldDeclaration::class.java).any { fd ->
                        fd.commonType.asString().startsWith("Capability<") &&
                            fd.variables.any { v -> scStr == v.nameAsString || scStr == "this.${v.nameAsString}" }
                    }
                if (isCap) {
                    val newArgs = NodeList<Expression>(scExpr.clone())
                    call.arguments.forEach { newArgs.add(it.clone()) }
                    call.setScope(NameExpr("CapabilityStorageSupport"))
                    call.setArguments(newArgs)
                    neededSupports += "CapabilityStorageSupport"
                    supportImport("CapabilityStorageSupport")?.let { addImports += it }
                    changed = true
                }
            }
        }

        // 27. Entity.removed -> Entity.isRemoved() / discard()
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty || fa.nameAsString != "removed") continue
            val scOwner = when (val sc = fa.scope) {
                is ThisExpr, is SuperExpr -> enclosingClassOf(fa)
                else -> exprOwnerOf(sc)
            }
            val anc = scOwner?.let(targetAncestorsOf).orEmpty()
            if ("net.minecraft.world.entity.Entity" in anc) {
                val parent = fa.parentNode.orElse(null)
                if (parent is AssignExpr && parent.target === fa && parent.value.toString() == "true") {
                    parent.replace(MethodCallExpr(fa.scope.clone(), "discard"))
                } else {
                    fa.replace(MethodCallExpr(fa.scope.clone(), "isRemoved"))
                }
                changed = true
            }
        }

        // 27b. Player.inventory -> Player.getInventory()
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty || fa.nameAsString != "inventory") continue
            val scOwner = when (val sc = fa.scope) {
                is ThisExpr, is SuperExpr -> enclosingClassOf(fa)
                else -> exprOwnerOf(sc)
            }
            val anc = scOwner?.let(targetAncestorsOf).orEmpty()
            if ("net.minecraft.world.entity.player.Player" in anc) {
                fa.replace(MethodCallExpr(fa.scope.clone(), "getInventory"))
                changed = true
            }
        }

        // 28. Camera.getFluidInCamera() -> FogType & Level.getBiome(pos) Holder<Biome> -> .value() + Biome.getTemperature(pos) -> getBaseTemperature()
        fun isCameraFluidInCameraCall(call: MethodCallExpr): Boolean {
            if (!call.arguments.isEmpty()) return false
            if (call.nameAsString == "getFluidInCamera") return true
            if (call.nameAsString != "getFluidState") return false
            val sc = call.scope.orElse(null) ?: return false
            val scOwner = exprOwnerOf(sc)
            if (scOwner != null) {
                return "net.minecraft.client.Camera" in targetAncestorsOf(scOwner)
            }
            return (sc as? MethodCallExpr)?.nameAsString in setOf("getInfo", "getCamera") ||
                (sc as? NameExpr)?.nameAsString in setOf("camera", "activeRenderInfo")
        }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            val scCall = call.scope.orElse(null) as? MethodCallExpr
            if (scCall != null && isCameraFluidInCameraCall(scCall)) {
                val normalizedCall = scCall.clone().apply { setName("getFluidInCamera") }
                when {
                    call.nameAsString in setOf("is", "isTagged") && call.arguments.size == 1 -> {
                        val tagArg = call.getArgument(0).toString()
                        val repl = when {
                            tagArg.endsWith(".WATER") || tagArg == "WATER" -> StaticJavaParser.parseExpression<Expression>("(${normalizedCall} == FogType.WATER)")
                            tagArg.endsWith(".LAVA") || tagArg == "LAVA" -> StaticJavaParser.parseExpression<Expression>("(${normalizedCall} == FogType.LAVA)")
                            else -> StaticJavaParser.parseExpression<Expression>("(${normalizedCall} != FogType.NONE)")
                        }
                        call.replace(repl)
                        addImports += "net.minecraft.world.level.material.FogType"
                        changed = true
                    }
                    call.nameAsString == "isEmpty" && call.arguments.isEmpty() -> {
                        call.replace(StaticJavaParser.parseExpression("(${normalizedCall} == FogType.NONE)"))
                        addImports += "net.minecraft.world.level.material.FogType"
                        changed = true
                    }
                }
            }
        }
        for (vde in cu.findAll(VariableDeclarationExpr::class.java).toList()) {
            for (v in vde.variables) {
                val initCall = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                if (isCameraFluidInCameraCall(initCall) && v.typeAsString == "FluidState") {
                    initCall.setName("getFluidInCamera")
                    v.setType(StaticJavaParser.parseClassOrInterfaceType("FogType"))
                    addImports += "net.minecraft.world.level.material.FogType"
                    val vName = v.nameAsString
                    val scopeMethod = v.findAncestor(MethodDeclaration::class.java).orElse(null)
                    if (scopeMethod != null) {
                        for (c in scopeMethod.findAll(MethodCallExpr::class.java).toList()) {
                            if (c.scope.map { (it as? NameExpr)?.nameAsString == vName }.orElse(false)) {
                                if (c.nameAsString in setOf("is", "isTagged") && c.arguments.size == 1) {
                                    val arg = c.getArgument(0).toString()
                                    val repl = when {
                                        arg.endsWith(".WATER") || arg == "WATER" -> StaticJavaParser.parseExpression<Expression>("($vName == FogType.WATER)")
                                        arg.endsWith(".LAVA") || arg == "LAVA" -> StaticJavaParser.parseExpression<Expression>("($vName == FogType.LAVA)")
                                        else -> StaticJavaParser.parseExpression<Expression>("($vName != FogType.NONE)")
                                    }
                                    c.replace(repl)
                                } else if (c.nameAsString == "isEmpty" && c.arguments.isEmpty()) {
                                    c.replace(StaticJavaParser.parseExpression("($vName == FogType.NONE)"))
                                }
                            }
                        }
                    }
                    changed = true
                }
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "getBiome" && call.arguments.size == 1 && call.scope.isPresent) {
                val scOwner = exprOwnerOf(call.scope.get())
                val scAnc = scOwner?.let(targetAncestorsOf).orEmpty()
                val looksLikeLevel = "net.minecraft.world.level.LevelReader" in scAnc ||
                    "net.minecraft.world.level.Level" in scAnc ||
                    call.scope.get().toString().let { it.endsWith("level") || it.endsWith("world") }
                if (looksLikeLevel) {
                    val parent = call.parentNode.orElse(null)
                    val alreadyVal = parent is MethodCallExpr && parent.scope.orElse(null) === call && parent.nameAsString == "value"
                    val usedInBiomeReturn = parent is ReturnStmt &&
                        parent.findAncestor(MethodDeclaration::class.java).map { it.typeAsString == "Biome" }.orElse(false)
                    val usedInBiomeAssign = parent is AssignExpr && run {
                        val tName = (parent.target as? NameExpr)?.nameAsString
                        if (tName == null) false
                        else {
                            val md = parent.findAncestor(MethodDeclaration::class.java).orElse(null)
                            val localMatch = md?.parameters?.any { it.nameAsString == tName && it.typeAsString == "Biome" } == true ||
                                md?.findAll(VariableDeclarator::class.java)?.any { it.nameAsString == tName && it.typeAsString == "Biome" } == true
                            val fieldMatch = parent.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.fields
                                ?.any { f -> f.commonType.asString() == "Biome" && f.variables.any { it.nameAsString == tName } } == true
                            localMatch || fieldMatch
                        }
                    }
                    val usedAsBiome = (parent is VariableDeclarator && parent.typeAsString == "Biome") ||
                        usedInBiomeReturn || usedInBiomeAssign ||
                        (parent is MethodCallExpr && parent.scope.orElse(null) === call && parent.nameAsString in BIOME_VALUE_METHODS)
                    if (!alreadyVal && usedAsBiome) {
                        val cloned = call.clone()
                        call.replace(MethodCallExpr(cloned, "value"))
                        changed = true
                    }
                }
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "getTemperature" && call.arguments.size == 1 && call.scope.isPresent) {
                val sc = call.scope.get()
                val scOwner = exprOwnerOf(sc)
                val scAnc = scOwner?.let(targetAncestorsOf).orEmpty()
                if ("net.minecraft.world.level.biome.Biome" in scAnc ||
                    (sc is MethodCallExpr && sc.nameAsString == "value" && sc.scope.map { it is MethodCallExpr && it.nameAsString == "getBiome" }.orElse(false))
                ) {
                    call.setName("getBaseTemperature")
                    call.arguments.clear()
                    changed = true
                }
            }
        }

        // 29. Worldgen Feature 1.18.2 contract: Feature.place(FeaturePlaceContext), PlacementModifier, PlacedFeature
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val clsAnc = enclosingClassOf(cls)?.let(targetAncestorsOf).orEmpty()
            if ("net.minecraft.world.level.levelgen.feature.Feature" in clsAnc) {
                for (md in cls.methods) {
                    if (md.nameAsString in setOf("place", "generate") && md.parameters.size == 5 && md.body.isPresent) {
                        val p0 = md.getParameter(0).nameAsString
                        val p1 = md.getParameter(1).nameAsString
                        val p2 = md.getParameter(2).nameAsString
                        val p3 = md.getParameter(3).nameAsString
                        val p4 = md.getParameter(4).nameAsString
                        val cfgType = md.getParameter(4).type.clone()
                        md.setName("place")
                        md.setParameters(NodeList(Parameter(StaticJavaParser.parseType("FeaturePlaceContext<$cfgType>"), "mpContext")))
                        val body = md.body.get()
                        val preamble = listOf(
                            StaticJavaParser.parseStatement("WorldGenLevel $p0 = mpContext.level();"),
                            StaticJavaParser.parseStatement("ChunkGenerator $p1 = mpContext.chunkGenerator();"),
                            StaticJavaParser.parseStatement("Random $p2 = mpContext.random();"),
                            StaticJavaParser.parseStatement("BlockPos $p3 = mpContext.origin();"),
                            StaticJavaParser.parseStatement("$cfgType $p4 = mpContext.config();"),
                        )
                        for (idx in preamble.indices) {
                            body.statements.add(idx, preamble[idx])
                        }
                        addImports += "net.minecraft.world.level.levelgen.feature.FeaturePlaceContext"
                        addImports += "net.minecraft.world.level.WorldGenLevel"
                        addImports += "net.minecraft.world.level.chunk.ChunkGenerator"
                        addImports += "net.minecraft.core.BlockPos"
                        changed = true
                    }
                }
                for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.findCompilationUnit().isEmpty) continue
                    if (call.nameAsString == "isDirt" && call.arguments.size == 1) {
                        val a0 = call.getArgument(0)
                        if (a0 is MethodCallExpr && a0.nameAsString == "getBlock" && a0.arguments.isEmpty() && a0.scope.isPresent) {
                            call.setArgument(0, a0.scope.get().clone())
                            changed = true
                        }
                    }
                }
            }
            val extPlacement = cls.extendedTypes.firstOrNull {
                it.nameAsString.substringBefore('<') in setOf("Placement", "FeatureDecorator")
            }
            if (extPlacement != null) {
                val clsSimple = cls.nameAsString
                extPlacement.removeScope()
                extPlacement.setName("PlacementModifier")
                extPlacement.removeTypeArguments()
                for (ctor in cls.constructors) {
                    val supInv = ctor.body.findFirst(ExplicitConstructorInvocationStmt::class.java).orElse(null)
                    if (supInv != null && !supInv.isThis && supInv.arguments.size == 1) {
                        supInv.arguments.clear()
                    }
                }
                if (cls.fields.none { fd -> fd.variables.any { it.nameAsString == "CODEC" } } &&
                    cls.constructors.any { it.parameters.isEmpty() }
                ) {
                    cls.addMember(StaticJavaParser.parseBodyDeclaration("public static final Codec<$clsSimple> CODEC = Codec.unit($clsSimple::new);"))
                }
                if (cls.fields.none { fd -> fd.variables.any { it.nameAsString == "TYPE" } } &&
                    cls.fields.any { fd -> fd.variables.any { it.nameAsString == "CODEC" } }
                ) {
                    cls.addMember(StaticJavaParser.parseBodyDeclaration("public static final PlacementModifierType<$clsSimple> TYPE = () -> CODEC;"))
                }
                if (cls.methods.none { it.nameAsString == "type" && it.parameters.isEmpty() }) {
                    val retExpr = if (cls.fields.any { fd -> fd.variables.any { it.nameAsString == "TYPE" } }) "TYPE" else "() -> CODEC"
                    cls.addMember(StaticJavaParser.parseBodyDeclaration("@Override public PlacementModifierType<$clsSimple> type() { return $retExpr; }"))
                }
                for (md in cls.methods) {
                    if (md.nameAsString in setOf("getPositions", "func_241857_a") && md.parameters.size == 4) {
                        md.setName("getPositions")
                        md.getParameter(0).setType(StaticJavaParser.parseType("PlacementContext"))
                        md.parameters.removeAt(2)
                    }
                }
                addImports += "net.minecraft.world.level.levelgen.placement.PlacementModifier"
                addImports += "net.minecraft.world.level.levelgen.placement.PlacementModifierType"
                addImports += "net.minecraft.world.level.levelgen.placement.PlacementContext"
                addImports += "com.mojang.serialization.Codec"
                cu.imports.removeIf { imp ->
                    val s = imp.nameAsString
                    s.startsWith("net.minecraft.world.gen.placement.") ||
                        s == "net.minecraft.world.gen.feature.WorldDecoratingHelper" ||
                        s == "net.minecraft.world.level.levelgen.placement.FeatureDecorator" ||
                        s == "net.minecraft.world.level.levelgen.feature.configurations.NoneDecoratorConfiguration"
                }
                changed = true
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "getBaseHeight" && call.arguments.size == 3 && call.scope.isPresent) {
                val scOwner = exprOwnerOf(call.scope.get())
                val scAnc = scOwner?.let(targetAncestorsOf).orEmpty()
                if ("net.minecraft.world.level.chunk.ChunkGenerator" in scAnc) {
                    val scopeMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val heightAccessorName = scopeMethod?.findAll(VariableDeclarator::class.java)
                        ?.firstOrNull { v -> v.typeAsString in setOf("WorldGenLevel", "ISeedReader", "LevelHeightAccessor", "LevelReader", "Level", "ServerLevel") }
                        ?.nameAsString
                        ?: scopeMethod?.parameters?.firstOrNull { p -> p.typeAsString in setOf("WorldGenLevel", "ISeedReader", "LevelHeightAccessor", "LevelReader", "Level", "ServerLevel") }
                            ?.nameAsString
                    if (heightAccessorName != null) {
                        call.addArgument(NameExpr(heightAccessorName))
                        changed = true
                    }
                }
            } else if (call.nameAsString in setOf("configured", "withConfiguration") && call.arguments.size == 1 && call.scope.isPresent) {
                val scOwner = exprOwnerOf(call.scope.get())
                val scAnc = scOwner?.let(targetAncestorsOf).orEmpty()
                if ("net.minecraft.world.level.levelgen.feature.Feature" in scAnc) {
                    val feat = call.scope.get().clone()
                    val cfg = call.getArgument(0).clone()
                    call.replace(StaticJavaParser.parseExpression("new ConfiguredFeature<>($feat, $cfg)"))
                    addImports += "net.minecraft.world.level.levelgen.feature.ConfiguredFeature"
                    changed = true
                }
            } else if (call.nameAsString == "addFeature" && call.arguments.size == 2 && call.scope.isPresent) {
                val arg1 = call.getArgument(1)
                val arg1Owner = exprOwnerOf(arg1)?.let { mappings.mapClassName(it, targetIndex) }
                if (arg1Owner == "net.minecraft.world.level.levelgen.feature.ConfiguredFeature") {
                    call.setArgument(
                        1,
                        StaticJavaParser.parseExpression(
                            "Holder.direct(new PlacedFeature(Holder.direct((ConfiguredFeature<?, ?>) $arg1), java.util.Collections.emptyList()))"
                        )
                    )
                    addImports += "net.minecraft.core.Holder"
                    addImports += "net.minecraft.world.level.levelgen.placement.PlacedFeature"
                    addImports += "net.minecraft.world.level.levelgen.feature.ConfiguredFeature"
                    changed = true
                }
            }
        }

        // 30. Entity/Armor Models (ModelRenderer/BipedModel -> ModelPartSupport) & ArmorItem.getArmorModel -> initializeClient
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val clsFqn = enclosingClassOf(cls)
            val clsAnc = clsFqn?.let(targetAncestorsOf).orEmpty()
            val isModelCls = "net.minecraft.client.model.Model" in clsAnc
            if (isModelCls && "net.minecraft.client.model.HumanoidModel" in clsAnc) {
                val ownFieldNames = cls.fields.flatMap { it.variables }.mapTo(HashSet()) { it.nameAsString }
                for (fa in cls.findAll(FieldAccessExpr::class.java)) {
                    if (fa.scope is ThisExpr || fa.scope is SuperExpr) {
                        val moj = MCP_HUMANOID_PART_TO_MOJ[fa.nameAsString]
                        if (moj != null && fa.nameAsString !in ownFieldNames) {
                            fa.setName(moj)
                            changed = true
                        }
                    }
                }
                for (ne in cls.findAll(NameExpr::class.java)) {
                    val moj = MCP_HUMANOID_PART_TO_MOJ[ne.nameAsString] ?: continue
                    if (ne.nameAsString in ownFieldNames) continue
                    val md = ne.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val ctor = ne.findAncestor(ConstructorDeclaration::class.java).orElse(null)
                    val shadowed = md?.parameters?.any { it.nameAsString == ne.nameAsString } == true ||
                        md?.findAll(VariableDeclarator::class.java)?.any { it.nameAsString == ne.nameAsString } == true ||
                        ctor?.parameters?.any { it.nameAsString == ne.nameAsString } == true
                    if (!shadowed) {
                        ne.setName(moj)
                        changed = true
                    }
                }
            }
            if (isModelCls) {
                val isDirectHumanoidSub = cls.extendedTypes.any {
                    it.nameAsString.substringBefore('<') in setOf(
                        "BipedModel", "HumanoidModel", "SkeletonModel",
                        "PlayerModel", "AbstractZombieModel", "ZombieModel",
                    )
                }
                if (isDirectHumanoidSub) {
                    val isPlayerSuper = cls.extendedTypes.any { it.nameAsString.substringBefore('<') == "PlayerModel" }
                    for (ctor in cls.constructors) {
                        val superInv = ctor.body.findFirst(ExplicitConstructorInvocationStmt::class.java).orElse(null)
                        if (superInv != null && !superInv.isThis && superInv.arguments.size in setOf(1, 2, 4)) {
                            val arg0 = superInv.getArgument(0)
                            val arg0Type = exprOwnerOf(arg0)?.let { mappings.mapClassName(it, targetIndex) }
                            if (arg0Type != "net.minecraft.client.model.geom.ModelPart") {
                                if (superInv.arguments.size == 4) {
                                    val w = superInv.getArgument(2).clone()
                                    val h = superInv.getArgument(3).clone()
                                    superInv.setArguments(NodeList<Expression>(StaticJavaParser.parseExpression<Expression>("ModelPartSupport.createHumanoidRoot($arg0)")))
                                    ctor.body.statements.add(1, StaticJavaParser.parseStatement("ModelPartSupport.setTexSize(this, $w, $h);"))
                                } else if (superInv.arguments.size == 2 && isPlayerSuper) {
                                    val slimArg = superInv.getArgument(1).clone()
                                    superInv.setArguments(
                                        NodeList<Expression>(
                                            StaticJavaParser.parseExpression<Expression>("ModelPartSupport.createPlayerRoot($arg0, $slimArg)"),
                                            slimArg.clone(),
                                        )
                                    )
                                } else {
                                    superInv.setArguments(NodeList<Expression>(StaticJavaParser.parseExpression<Expression>("ModelPartSupport.createHumanoidRoot($arg0)")))
                                }
                                neededSupports += "ModelPartSupport"
                                supportImport("ModelPartSupport")?.let { addImports += it }
                                changed = true
                            }
                        }
                    }
                }
            }
            for (oce in cls.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.findCompilationUnit().isEmpty) continue
                if (oce.type.nameAsString.substringBefore('<') == "PlayerModel" && oce.arguments.size == 2) {
                    val a0 = oce.getArgument(0)
                    val a0Type = exprOwnerOf(a0)?.let { mappings.mapClassName(it, targetIndex) }
                    if (a0Type != "net.minecraft.client.model.geom.ModelPart" && "ModelPartSupport." !in a0.toString()) {
                        val slimArg = oce.getArgument(1).clone()
                        oce.setArgument(0, StaticJavaParser.parseExpression("ModelPartSupport.createPlayerRoot($a0, $slimArg)"))
                        neededSupports += "ModelPartSupport"
                        supportImport("ModelPartSupport")?.let { addImports += it }
                        changed = true
                    }
                }
            }
            fun isModelPartExpr(e: Expression): Boolean {
                val o = exprOwnerOf(e)?.let { mappings.mapClassName(it, targetIndex) }
                if (o == "net.minecraft.client.model.geom.ModelPart" ||
                    (e is MethodCallExpr && e.scope.map { it.toString() == "ModelPartSupport" }.orElse(false))
                ) {
                    return true
                }
                if (isModelCls && "net.minecraft.client.model.HumanoidModel" in clsAnc) {
                    val leaf = when (e) {
                        is NameExpr -> e.nameAsString
                        is FieldAccessExpr -> if (e.scope is ThisExpr || e.scope is SuperExpr) e.nameAsString else ""
                        else -> ""
                    }
                    if (leaf in HUMANOID_MODEL_FINAL_PARTS) return true
                }
                return false
            }
            for (assign in cls.findAll(AssignExpr::class.java).toList()) {
                if (assign.findCompilationUnit().isEmpty) continue
                val targetStr = assign.target.toString()
                if (isModelCls && assign.operator == AssignExpr.Operator.ASSIGN &&
                    (targetStr == "this.texWidth" || targetStr == "texWidth" || targetStr == "this.texHeight" || targetStr == "texHeight" ||
                        targetStr == "this.textureWidth" || targetStr == "textureWidth" || targetStr == "this.textureHeight" || targetStr == "textureHeight")
                ) {
                    val fn = if (targetStr.endsWith("Width")) "setTexWidth" else "setTexHeight"
                    val stmtParent = assign.parentNode.orElse(null)
                    val repl: Expression = StaticJavaParser.parseExpression("ModelPartSupport.$fn(this, ${assign.value})")
                    if (stmtParent is ExpressionStmt) {
                        stmtParent.setExpression(repl)
                    } else {
                        assign.replace(repl)
                    }
                    neededSupports += "ModelPartSupport"
                    supportImport("ModelPartSupport")?.let { addImports += it }
                    changed = true
                    continue
                }
                if (assign.operator == AssignExpr.Operator.ASSIGN && targetStr.endsWith(".mirror")) {
                    val partExpr = (assign.target as? FieldAccessExpr)?.scope?.clone()
                    if (partExpr != null && (isModelCls || isModelPartExpr(partExpr))) {
                        assign.replace(StaticJavaParser.parseExpression("ModelPartSupport.setMirror($partExpr, ${assign.value})"))
                        neededSupports += "ModelPartSupport"
                        supportImport("ModelPartSupport")?.let { addImports += it }
                        changed = true
                        continue
                    }
                }
                val rhs = assign.value as? ObjectCreationExpr ?: continue
                val rhsType = rhs.type.nameAsString
                if ((rhsType == "ModelRenderer" || rhsType == "ModelPart") && rhs.arguments.size in 1..4) {
                    val argsStr = rhs.arguments.joinToString(", ") { it.toString() }
                    val fieldLeaf = targetStr.substringAfterLast('.')
                    val isInheritedFinalHumanoid = isModelCls &&
                        fieldLeaf in HUMANOID_MODEL_FINAL_PARTS &&
                        cls.fields.none { f -> f.variables.any { it.nameAsString == fieldLeaf } } &&
                        "net.minecraft.client.model.HumanoidModel" in clsAnc
                    if (isInheritedFinalHumanoid) {
                        assign.replace(StaticJavaParser.parseExpression("ModelPartSupport.reset(${assign.target}, $argsStr)"))
                    } else {
                        rhs.replace(StaticJavaParser.parseExpression("ModelPartSupport.create($argsStr)"))
                    }
                    neededSupports += "ModelPartSupport"
                    supportImport("ModelPartSupport")?.let { addImports += it }
                    changed = true
                }
            }
            for (oce in cls.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.findCompilationUnit().isEmpty) continue
                val oceType = oce.type.nameAsString
                if ((oceType == "ModelRenderer" || oceType == "ModelPart") && oce.arguments.size in 1..4) {
                    val argsStr = oce.arguments.joinToString(", ") { it.toString() }
                    oce.replace(StaticJavaParser.parseExpression("ModelPartSupport.create($argsStr)"))
                    neededSupports += "ModelPartSupport"
                    supportImport("ModelPartSupport")?.let { addImports += it }
                    changed = true
                }
            }
            for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
                if (call.findCompilationUnit().isEmpty || call.nameAsString !in setOf("texOffs", "setTextureOffset") || call.arguments.size != 2) continue
                val sc = call.scope.orElse(null) ?: continue
                if (isModelPartExpr(sc)) {
                    val newArgs = NodeList<Expression>(sc.clone(), call.getArgument(0).clone(), call.getArgument(1).clone())
                    call.replace(MethodCallExpr(NameExpr("ModelPartSupport"), "texOffs", newArgs))
                    neededSupports += "ModelPartSupport"
                    supportImport("ModelPartSupport")?.let { addImports += it }
                    changed = true
                }
            }
            for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
                if (call.findCompilationUnit().isEmpty) continue
                val sc = call.scope.orElse(null) ?: continue
                if (call.nameAsString == "addBox" && isModelPartExpr(sc)) {
                    val newArgs = NodeList<Expression>(sc.clone())
                    call.arguments.forEach { newArgs.add(it.clone()) }
                    call.replace(MethodCallExpr(NameExpr("ModelPartSupport"), "addBox", newArgs))
                    neededSupports += "ModelPartSupport"
                    supportImport("ModelPartSupport")?.let { addImports += it }
                    changed = true
                } else if (call.nameAsString == "addChild" && call.arguments.size == 1 && isModelPartExpr(sc)) {
                    val newArgs = NodeList<Expression>(sc.clone(), call.getArgument(0).clone())
                    call.replace(MethodCallExpr(NameExpr("ModelPartSupport"), "addChild", newArgs))
                    neededSupports += "ModelPartSupport"
                    supportImport("ModelPartSupport")?.let { addImports += it }
                    changed = true
                } else if (call.nameAsString in setOf("setTexSize", "setTextureSize") && call.arguments.size == 2 && (isModelCls || isModelPartExpr(sc))) {
                    val newArgs = NodeList<Expression>(sc.clone(), call.getArgument(0).clone(), call.getArgument(1).clone())
                    call.replace(MethodCallExpr(NameExpr("ModelPartSupport"), "setTexSize", newArgs))
                    neededSupports += "ModelPartSupport"
                    supportImport("ModelPartSupport")?.let { addImports += it }
                    changed = true
                }
            }

            if ("net.minecraft.world.item.Item" in clsAnc) {
                val armorModelMethod = cls.methods.firstOrNull { m ->
                    m.nameAsString == "getArmorModel" && m.parameters.size == 4
                }
                if (armorModelMethod != null) {
                    armorModelMethod.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString.endsWith(".Override") }
                    if (cls.extendedTypes.firstOrNull()?.nameAsString == "ArmorItem") {
                        armorModelMethod.body.ifPresent { body ->
                            for (c in body.findAll(MethodCallExpr::class.java).toList()) {
                                if (c.nameAsString == "getArmorModel" && c.arguments.size == 4 &&
                                    c.scope.map { it is SuperExpr }.orElse(false)
                                ) {
                                    c.replace(c.getArgument(3).clone())
                                }
                            }
                        }
                    }
                    if (cls.methods.none { it.nameAsString == "initializeClient" }) {
                        val clsName = cls.nameAsString
                        val initMethod = StaticJavaParser.parseMethodDeclaration(
                            """
                            @Override
                            public void initializeClient(java.util.function.Consumer<IItemRenderProperties> consumer) {
                                consumer.accept(new IItemRenderProperties() {
                                    @Override
                                    public HumanoidModel<?> getArmorModel(LivingEntity entityLiving, ItemStack itemStack, EquipmentSlot armorSlot, HumanoidModel<?> _default) {
                                        return $clsName.this.getArmorModel(entityLiving, itemStack, armorSlot, _default);
                                    }
                                });
                            }
                            """.trimIndent()
                        )
                        cls.addMember(initMethod)
                        addImports += "net.minecraftforge.client.IItemRenderProperties"
                        addImports += "net.minecraft.client.model.HumanoidModel"
                        addImports += "net.minecraft.world.entity.EquipmentSlot"
                    }
                    changed = true
                }
            }
        }

        // 31. Remap standalone 1.16.5 SRG string literals outside Mixin annotations (e.g. "func_189749_co" -> "m_6108_")
        val insideMixin = cu.findAll(ClassOrInterfaceDeclaration::class.java).any { c ->
            c.annotations.any { it.nameAsString == "Mixin" || it.nameAsString.endsWith(".Mixin") }
        }
        if (!insideMixin) {
            for (lit in cu.findAll(StringLiteralExpr::class.java)) {
                val parentAnn = lit.findAncestor(AnnotationExpr::class.java).orElse(null)
                if (parentAnn != null) continue
                val s = lit.asString()
                if (Regex("""^func_\d+_[a-zA-Z0-9_]*$""").matches(s)) {
                    mappings.remapSrgMethod(s)?.let { newSrg ->
                        if (newSrg != s) {
                            lit.setString(newSrg)
                            changed = true
                        }
                    }
                } else if (Regex("""^field_\d+_[a-zA-Z0-9_]*$""").matches(s)) {
                    mappings.remapSrgField(s)?.let { newSrg ->
                        if (newSrg != s) {
                            lit.setString(newSrg)
                            changed = true
                        }
                    }
                }
            }
        }

        // 32. Obsolete Block harvest methods, RenderType/AlphaState, BlockEntity factory helpers, and 1.18.2 Worldgen Structures
        if (applyWorldgenRenderAndRegistryRewrites(cu, project, sdkContext, blockRegsByClass, tileEntityClasses, addImports, targetAncestorsOf, enclosingClassOf, exprOwnerOf, heightAccessorHelpers, neededSupports, supportImport("ModelPartSupport"), deferredRegistries, placementAndFeaturePlan, rootSupportPkg)) {
            changed = true
        }

        // 33. Static getAttributes() collisions, AbstractFurnaceBlockEntity, AbstractContainerScreen, and generic 1.16.5->1.18.2 contracts
        if (applyBatch3EntityFurnaceScreenAndApiRewrites(cu, project, sdkContext, addImports, targetAncestorsOf, exprOwnerOf, enclosingClassOf, staticGetAttributesClasses, tileEntityClasses)) {
            changed = true
        }

        return changed
    }

    private fun applyWorldgenRenderAndRegistryRewrites(
        cu: CompilationUnit,
        project: Path,
        sdkContext: Forge1165SdkContext,
        blockRegsByClass: Map<String, List<BlockRegistration>>,
        tileEntityClasses: Set<String>,
        addImports: MutableSet<String>,
        targetAncestorsOf: (String) -> List<String>,
        enclosingClassOf: (com.github.javaparser.ast.Node) -> String?,
        exprOwnerOf: (Expression) -> String?,
        heightAccessorHelpers: Map<Pair<String, String>, Int>,
        neededSupports: MutableSet<String> = linkedSetOf(),
        modelPartSupportImport: String? = null,
        deferredRegistries: DeferredRegistryPlan = DeferredRegistryPlan(),
        placementAndFeaturePlan: PlacementAndFeaturePlan = PlacementAndFeaturePlan(),
        rootSupportPkg: String = "",
    ): Boolean {
        var changed = false
        val targetIndex = sdkContext.targetIndex
        val mappings = sdkContext.mappings
        val importMap = cu.imports.filter { !it.isAsterisk && !it.isStatic }
            .associate { it.nameAsString.substringAfterLast('.') to it.nameAsString }
        val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val defaultModId = sdkContext.detectModId(project) ?: "modid"

        // A. BlockEntity Supplier<Tile> helper -> BiFunction<BlockPos, BlockState, Tile>
        for (method in cu.findAll(MethodDeclaration::class.java)) {
            val supParam = method.parameters.firstOrNull { p ->
                val t = p.type as? ClassOrInterfaceType ?: return@firstOrNull false
                if (t.nameAsString != "Supplier") return@firstOrNull false
                val inner = t.typeArguments.orElse(null)?.firstOrNull()?.asString()?.substringBefore('<') ?: return@firstOrNull false
                inner in tileEntityClasses
            } ?: continue
            val pName = supParam.nameAsString
            val tileType = (supParam.type as ClassOrInterfaceType).typeArguments.get().first().clone()
            val getCalls = method.findAll(MethodCallExpr::class.java).filter { c ->
                c.nameAsString == "get" && c.arguments.isEmpty() && c.scope.map { it.toString() == pName }.orElse(false)
            }
            if (getCalls.isEmpty()) continue
            var updatedLambda = false
            for (gc in getCalls) {
                val lambda = gc.findAncestor(LambdaExpr::class.java).orElse(null) ?: continue
                if (lambda.parameters.size == 2) {
                    val bPos = lambda.parameters[0].nameAsString
                    val bState = lambda.parameters[1].nameAsString
                    gc.replace(StaticJavaParser.parseExpression<Expression>("$pName.apply($bPos, $bState)"))
                    updatedLambda = true
                }
            }
            if (updatedLambda) {
                supParam.setType(ClassOrInterfaceType(null, com.github.javaparser.ast.expr.SimpleName("BiFunction"), NodeList(StaticJavaParser.parseType("BlockPos"), StaticJavaParser.parseType("BlockState"), tileType)))
                addImports += "java.util.function.BiFunction"
                addImports += "net.minecraft.core.BlockPos"
                addImports += "net.minecraft.world.level.block.state.BlockState"
                changed = true
            }
        }

        // B. Remove obsolete Block.getHarvestTool(BlockState) / getHarvestLevel(BlockState) & clean ToolType import
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val clsAnc = enclosingClassOf(cls)?.let(targetAncestorsOf).orEmpty()
            val isBlock = "net.minecraft.world.level.block.Block" in clsAnc ||
                cls.extendedTypes.any { it.nameAsString.endsWith("Block") } ||
                cls.nameAsString in blockRegsByClass
            if (!isBlock) continue
            for (m in cls.methods.toList()) {
                if ((m.nameAsString == "getHarvestTool" && m.parameters.size == 1) ||
                    (m.nameAsString == "getHarvestLevel" && m.parameters.size == 1)
                ) {
                    val toolKey = HARVEST_TOOL_MAP.entries.firstOrNull { (k, _) -> ".${k}" in m.toString() }?.value
                    if (toolKey != null) {
                        for (reg in blockRegsByClass[cls.nameAsString].orEmpty()) {
                            sdkContext.recordHarvestIntent(project, Forge1165SdkContext.HarvestIntent(reg.modId, reg.registryPath, toolKey, -1))
                        }
                    }
                    m.remove()
                    changed = true
                }
            }
        }
        if (changed && cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "ToolType" } &&
            cu.findAll(FieldAccessExpr::class.java).none { it.scope.toString() == "ToolType" }
        ) {
            cu.imports.removeIf { it.nameAsString == "net.minecraftforge.common.ToolType" }
        }

        // C. RenderType constructor int drawMode -> VertexFormat.Mode & strip .setAlphaState(...)
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val clsAnc = enclosingClassOf(cls)?.let(targetAncestorsOf).orEmpty()
            if ("net.minecraft.client.renderer.RenderType" in clsAnc || cls.extendedTypes.any { it.nameAsString == "RenderType" }) {
                for (ctor in cls.constructors) {
                    if (ctor.parameters.size >= 8 && ctor.getParameter(2).typeAsString == "int") {
                        ctor.getParameter(2).setType(StaticJavaParser.parseType("VertexFormat.Mode"))
                        addImports += "com.mojang.blaze3d.vertex.VertexFormat"
                        changed = true
                    }
                }
            }
        }
        var strippedAlpha = true
        while (strippedAlpha) {
            strippedAlpha = false
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.findCompilationUnit().isEmpty) continue
                if (call.nameAsString == "setAlphaState" && call.arguments.size == 1 && call.scope.isPresent) {
                    val scopeExpr = call.scope.get()
                    val parent = call.parentNode.orElse(null)
                    if (parent is ExpressionStmt && parent.parentNode.orElse(null) is BlockStmt && scopeExpr !is MethodCallExpr) {
                        parent.remove()
                    } else {
                        call.replace(scopeExpr.clone())
                    }
                    strippedAlpha = true
                    changed = true
                    break
                }
            }
        }

        // D. BoundingBox(a, b) -> BoundingBox.fromCorners(a, b)
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            if (oce.type.nameAsString in setOf("BoundingBox", "MutableBoundingBox") && oce.arguments.size == 2) {
                oce.replace(MethodCallExpr(NameExpr("BoundingBox"), "fromCorners", NodeList(oce.arguments.map { it.clone() })))
                addImports += "net.minecraft.world.level.levelgen.structure.BoundingBox"
                changed = true
            }
        }

        // E. Removed catalog *TemplateStructurePiece -> TemplateStructurePiece & StructurePiece contract updates
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val ext = cls.extendedTypes.singleOrNull()
            if (ext != null && ext.nameAsString.endsWith("TemplateStructurePiece") && ext.nameAsString != "TemplateStructurePiece") {
                val extFqn = importMap[ext.nameAsString] ?: if (cuPkg.isNotEmpty()) "$cuPkg.${ext.nameAsString}" else ext.nameAsString
                val mappedExt = mappings.mapClassName(extFqn, targetIndex, catalogPrefixes = sdkContext.catalogPackagePrefixes)
                if (sdkContext.isCatalogPackage(extFqn) && (targetIndex == null || !targetIndex.has(mappedExt))) {
                    ext.removeScope()
                    ext.setName("TemplateStructurePiece")
                    addImports += "net.minecraft.world.level.levelgen.structure.TemplateStructurePiece"
                    cu.imports.removeIf { it.nameAsString == extFqn }

                    val makeMethod = cls.methods.firstOrNull { it.nameAsString == "makePlacementSettings" && it.parameters.isEmpty() }
                    if (makeMethod != null) {
                        makeMethod.annotations.removeIf { it.nameAsString == "Override" }
                        if (!makeMethod.isStatic) makeMethod.addModifier(Modifier.Keyword.STATIC)
                        makeMethod.setModifiers(NodeList(makeMethod.modifiers.filter { it.keyword != Modifier.Keyword.PROTECTED && it.keyword != Modifier.Keyword.PUBLIC }))
                        makeMethod.addModifier(Modifier.Keyword.PRIVATE)
                    }

                    for (ctor in cls.constructors) {
                        val supStmt = ctor.body.statements.filterIsInstance<ExplicitConstructorInvocationStmt>().firstOrNull { !it.isThis } ?: continue
                        if (ctor.parameters.size == 3 && supStmt.arguments.size == 4) {
                            val typeArg = supStmt.getArgument(0).clone()
                            val mgrArg = supStmt.getArgument(1).clone()
                            val locArg = supStmt.getArgument(2).clone()
                            val posArg = supStmt.getArgument(3).clone()
                            val tmplNameExpr = MethodCallExpr(locArg.clone(), "toString")
                            val settingsExpr = if (makeMethod != null) MethodCallExpr(null, "makePlacementSettings") else StaticJavaParser.parseExpression("new StructurePlaceSettings()")
                            supStmt.setArguments(NodeList(typeArg, StaticJavaParser.parseExpression("0"), mgrArg, locArg, tmplNameExpr, settingsExpr, posArg))
                        } else if (ctor.parameters.size == 2 && supStmt.arguments.size == 3 &&
                            ctor.getParameter(0).typeAsString in setOf("StructureManager", "TemplateManager")
                        ) {
                            ctor.getParameter(0).setType(StaticJavaParser.parseType("StructurePieceSerializationContext"))
                            ctor.getParameter(0).setName("context")
                            addImports += "net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext"
                            val typeArg = supStmt.getArgument(0).clone()
                            val nbtArg = supStmt.getArgument(2).clone()
                            val settingsLam = if (makeMethod != null) {
                                StaticJavaParser.parseExpression<Expression>("loc -> makePlacementSettings()")
                            } else {
                                StaticJavaParser.parseExpression<Expression>("loc -> new StructurePlaceSettings()")
                            }
                            supStmt.setArguments(NodeList(typeArg, nbtArg, StaticJavaParser.parseExpression("context.structureManager()"), settingsLam))
                        }
                    }

                    if (cls.methods.none { it.nameAsString == "handleDataMarker" }) {
                        addImports += "net.minecraft.world.level.ServerLevelAccessor"
                        addImports += "java.util.Random"
                        addImports += "net.minecraft.world.level.levelgen.structure.BoundingBox"
                        cls.addMember(
                            StaticJavaParser.parseMethodDeclaration(
                                """
                                @Override
                                protected void handleDataMarker(String name, BlockPos pos, ServerLevelAccessor level, Random rand, BoundingBox box) {
                                }
                                """.trimIndent()
                            )
                        )
                    }
                    changed = true
                }
            }

            val declaredClassesInCu = cu.findAll(ClassOrInterfaceDeclaration::class.java).associateBy { it.nameAsString }
            fun isTransitivePiece(c: ClassOrInterfaceDeclaration, seen: MutableSet<String> = HashSet()): Boolean {
                if (!seen.add(c.nameAsString)) return false
                val anc = enclosingClassOf(c)?.let(targetAncestorsOf).orEmpty()
                if ("net.minecraft.world.level.levelgen.structure.StructurePiece" in anc ||
                    c.extendedTypes.any { it.nameAsString in setOf("StructurePiece", "TemplateStructurePiece", "ScatteredFeaturePiece") }
                ) return true
                val extSimple = c.extendedTypes.firstOrNull()?.nameAsString?.substringBefore('<') ?: return false
                return declaredClassesInCu[extSimple]?.let { isTransitivePiece(it, seen) } == true
            }
            val clsAnc = enclosingClassOf(cls)?.let(targetAncestorsOf).orEmpty()
            val isStructurePiece = isTransitivePiece(cls)
            if (isStructurePiece) {
                val isScattered = "net.minecraft.world.level.levelgen.structure.ScatteredFeaturePiece" in clsAnc ||
                    cls.extendedTypes.any { it.nameAsString == "ScatteredFeaturePiece" }
                for (ctor in cls.constructors) {
                    val supStmt = ctor.body.statements.filterIsInstance<ExplicitConstructorInvocationStmt>().firstOrNull { !it.isThis }
                    if (isScattered && supStmt != null && !supStmt.isThis && supStmt.arguments.size == 8) {
                        val a1 = supStmt.getArgument(1)
                        val isRandArg = exprOwnerOf(a1) == "java.util.Random" ||
                            (a1 is NameExpr && ctor.parameters.any { it.nameAsString == a1.nameAsString && it.typeAsString == "Random" })
                        if (isRandArg) {
                            val randExpr = supStmt.arguments.removeAt(1)
                            supStmt.addArgument(StaticJavaParser.parseExpression("Direction.Plane.HORIZONTAL.getRandomDirection($randExpr)"))
                            addImports += "net.minecraft.core.Direction"
                            changed = true
                        }
                    }
                    if (supStmt != null && supStmt.arguments.size == 2 &&
                        !(ctor.parameters.size == 2 && ctor.getParameter(1).typeAsString in setOf("CompoundTag", "CompoundNBT"))
                    ) {
                        var boxExpr: Expression? = null
                        val toRemove = mutableListOf<com.github.javaparser.ast.stmt.Statement>()
                        for (st in ctor.body.statements) {
                            val assign = (st as? ExpressionStmt)?.expression as? AssignExpr ?: continue
                            if (assign.target.toString() == "boundingBox" || assign.target.toString() == "this.boundingBox") {
                                boxExpr = assign.value.clone()
                                toRemove += st
                                break
                            }
                        }
                        toRemove.forEach { it.remove() }
                        supStmt.addArgument(boxExpr ?: StaticJavaParser.parseExpression("new BoundingBox(0, 0, 0, 0, 0, 0)"))
                        addImports += "net.minecraft.world.level.levelgen.structure.BoundingBox"
                        changed = true
                    }
                    if (ctor.parameters.size == 2 && ctor.getParameter(0).typeAsString in setOf("StructureManager", "TemplateManager") &&
                        ctor.getParameter(1).typeAsString in setOf("CompoundTag", "CompoundNBT")
                    ) {
                        val oldMgrName = ctor.getParameter(0).nameAsString
                        ctor.getParameter(0).setType(StaticJavaParser.parseType("StructurePieceSerializationContext"))
                        ctor.getParameter(0).setName("context")
                        addImports += "net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext"
                        ctor.body.findAll(NameExpr::class.java).toList().forEach { ne ->
                            if (ne.nameAsString == oldMgrName) ne.replace(StaticJavaParser.parseExpression("context.structureManager()"))
                        }
                        changed = true
                    }
                }
                for (m in cls.methods) {
                    if (m.nameAsString in setOf("addAdditionalSaveData", "readAdditional") && m.parameters.size == 1 &&
                        m.getParameter(0).typeAsString in setOf("CompoundTag", "CompoundNBT")
                    ) {
                        m.setName("addAdditionalSaveData")
                        val nbtParam = m.getParameter(0).clone()
                        m.setParameters(NodeList(Parameter(StaticJavaParser.parseType("StructurePieceSerializationContext"), "context"), nbtParam))
                        if (m.annotations.none { it.nameAsString == "Override" }) m.addAnnotation("Override")
                        m.body.ifPresent { b ->
                            for (supCall in b.findAll(MethodCallExpr::class.java).toList()) {
                                if (supCall.nameAsString in setOf("readAdditional", "addAdditionalSaveData") &&
                                    supCall.arguments.size == 1 &&
                                    supCall.scope.map { it is SuperExpr }.orElse(false)
                                ) {
                                    supCall.setName("addAdditionalSaveData")
                                    supCall.setArguments(NodeList(NameExpr("context"), supCall.getArgument(0).clone()))
                                }
                            }
                        }
                        addImports += "net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext"
                        changed = true
                    } else if ((m.nameAsString == "postProcess" || m.nameAsString == "func_230383_a_") && m.typeAsString == "boolean") {
                        m.setType(VoidType())
                        m.body.ifPresent { body ->
                            for (ret in body.findAll(ReturnStmt::class.java).toList()) {
                                ret.setExpression(null)
                            }
                            val last = body.statements.lastOrNull()
                            if (last is ReturnStmt && last.expression.isEmpty) last.remove()
                        }
                        changed = true
                    }
                }
            }
        }

        // F. Helper methods requiring LevelHeightAccessor trailing param (cross-unit safe)
        for (method in cu.findAll(MethodDeclaration::class.java)) {
            val cls = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val expectedArity = heightAccessorHelpers[cls.nameAsString to method.nameAsString]
            if (expectedArity != null && method.parameters.size == expectedArity) {
                method.addParameter("LevelHeightAccessor", "heightAccessor")
                addImports += "net.minecraft.world.level.LevelHeightAccessor"
                changed = true
            }
        }
        val heightAccessorParamTypes = setOf(
            "LevelHeightAccessor", "WorldGenLevel", "ISeedReader",
            "LevelReader", "IWorldReader", "LevelAccessor", "IWorld",
            "Level", "World", "ServerLevel", "ServerWorld",
        )
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            val scName = call.scope.map { it.toString().substringAfterLast('.') }.orElse(null) ?: continue
            val expectedArity = heightAccessorHelpers[scName to call.nameAsString] ?: continue
            if (call.arguments.size == expectedArity) {
                val encM = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                val hasHeight = encM?.parameters?.any { it.typeAsString in heightAccessorParamTypes } == true ||
                    encM?.nameAsString == "generatePieces" ||
                    encM?.findAll(VariableDeclarator::class.java)?.any { it.typeAsString in heightAccessorParamTypes } == true
                if (hasHeight) {
                    val heightArg = encM?.parameters?.firstOrNull { it.typeAsString in heightAccessorParamTypes }?.let { NameExpr(it.nameAsString) }
                        ?: NameExpr("heightAccessor")
                    call.addArgument(heightArg)
                    changed = true
                }
            }
        }

        // G. StructureFeature<C> + inner Start extends StructureStart<C> -> 1.18.2 PieceGeneratorSupplier
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val extStruct = cls.extendedTypes.firstOrNull { it.nameAsString in setOf("StructureFeature", "Structure") } ?: continue
            val startCls = cls.members.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull {
                it.nameAsString == "Start" || it.extendedTypes.any { st -> st.nameAsString == "StructureStart" }
            } ?: continue
            val startGen = startCls.methods.firstOrNull { it.nameAsString == "generatePieces" || it.parameters.size == 7 } ?: continue
            val configType = extStruct.typeArguments.orElse(null)?.firstOrNull()?.asString() ?: "NoneFeatureConfiguration"

            val liftedBody = startGen.body.orElse(BlockStmt())
            startGen.setBody(BlockStmt())
            for (fa in liftedBody.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.scope is ThisExpr && fa.nameAsString in setOf("random", "rand")) {
                    fa.replace(NameExpr("random"))
                }
            }
            for (fe in liftedBody.findAll(com.github.javaparser.ast.stmt.ForEachStmt::class.java).toList()) {
                val iterStr = fe.iterable.toString()
                if (iterStr in setOf("components", "this.components", "pieces", "this.pieces")) {
                    val innerStmt = when (val b = fe.body) {
                        is BlockStmt -> b.statements.singleOrNull() as? ExpressionStmt
                        is ExpressionStmt -> b
                        else -> null
                    }
                    val call = innerStmt?.expression as? MethodCallExpr
                    if (call != null && call.nameAsString in setOf("offset", "move") && call.arguments.size == 3 &&
                        call.getArgument(0).toString() == "0" && call.getArgument(2).toString() == "0"
                    ) {
                        fe.replace(StaticJavaParser.parseStatement("piecesBuilder.offsetPiecesVertically(${call.getArgument(1)});"))
                    }
                }
            }
            for (c in liftedBody.findAll(MethodCallExpr::class.java).toList()) {
                val scStr = c.scope.map { it.toString() }.orElse("")
                val isThisComp = scStr in setOf("components", "this.components", "pieces", "this.pieces")
                val isThisBounds = scStr in setOf("bounds", "this.bounds")
                val isThisRecv = scStr.isEmpty() || scStr == "this"
                when {
                    c.nameAsString in setOf("calculateBoundingBox", "recalculateStructureSize") && c.arguments.isEmpty() && isThisRecv -> {
                        c.findAncestor(ExpressionStmt::class.java).ifPresent { it.remove() }
                    }
                    c.nameAsString in setOf("offset", "move") && c.arguments.size == 3 && isThisBounds -> {
                        c.findAncestor(ExpressionStmt::class.java).ifPresent { it.remove() }
                    }
                    c.nameAsString in setOf("func_214628_a", "moveBelowSeaLevel") && c.arguments.size == 3 && isThisRecv -> {
                        val a0 = c.getArgument(0).clone()
                        val a1 = c.getArgument(1).clone()
                        val a2 = c.getArgument(2).clone()
                        c.replace(StaticJavaParser.parseExpression("piecesBuilder.moveBelowSeaLevel($a0, context.chunkGenerator().getMinY(), $a1, $a2)"))
                    }
                    c.nameAsString == "add" && c.arguments.size == 1 && isThisComp -> {
                        c.setScope(NameExpr("piecesBuilder"))
                        c.setName("addPiece")
                    }
                    c.nameAsString == "addAll" && c.arguments.size == 1 && isThisComp -> {
                        val listArg = c.getArgument(0).clone()
                        c.findAncestor(ExpressionStmt::class.java).ifPresent { st ->
                            st.replace(StaticJavaParser.parseStatement("for (StructurePiece _mpPiece : $listArg) { piecesBuilder.addPiece(_mpPiece); }"))
                            addImports += "net.minecraft.world.level.levelgen.structure.StructurePiece"
                        }
                    }
                }
            }
            for (fa in liftedBody.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.scope is ThisExpr) {
                    when (fa.nameAsString) {
                        "components", "pieces" -> fa.replace(NameExpr("piecesBuilder"))
                        "bounds" -> fa.replace(StaticJavaParser.parseExpression("piecesBuilder.getBoundingBox()"))
                    }
                }
            }
            val oldParams = startGen.parameters
            val regAccessParamName = oldParams.getOrNull(0)?.nameAsString ?: "dynamicRegistries"
            val hasJigsawAddPieces = liftedBody.findAll(MethodCallExpr::class.java).any { c ->
                c.nameAsString == "addPieces" && c.arguments.size == 10 &&
                    c.scope.map { it.toString() in setOf("JigsawManager", "JigsawPlacement") }.orElse(false)
            }
            if (hasJigsawAddPieces) {
                for (c in liftedBody.findAll(MethodCallExpr::class.java).toList()) {
                    if (c.nameAsString != "addPieces" || c.arguments.size != 10) continue
                    if (!c.scope.map { it.toString() in setOf("JigsawManager", "JigsawPlacement") }.orElse(false)) continue
                    val enclosingStmt = c.findAncestor(ExpressionStmt::class.java).orElse(null) ?: continue
                    val cfgArg = c.getArgument(1)
                    val factoryArg = c.getArgument(2)
                    val posArg = c.getArgument(5)
                    val expArg = c.getArgument(8)
                    val projArg = c.getArgument(9)
                    val poolLambda = (cfgArg as? ObjectCreationExpr)?.arguments?.getOrNull(0) as? LambdaExpr
                    val maxDepthExpr = (cfgArg as? ObjectCreationExpr)?.arguments?.getOrNull(1)
                    val poolExpr: Expression? = poolLambda?.let { lam ->
                        when (val b = lam.body) {
                            is ExpressionStmt -> b.expression
                            is BlockStmt -> b.statements.filterIsInstance<ReturnStmt>().firstOrNull()?.expression?.orElse(null)
                            else -> null
                        }
                    }
                    val callBlock = if (poolExpr != null && maxDepthExpr != null) {
                        StaticJavaParser.parseBlock(
                            """
                            {
                                StructureTemplatePool mpPool = $poolExpr;
                                if (mpPool != null) {
                                    JigsawConfiguration mpJigsawCfg = new JigsawConfiguration(Holder.direct(mpPool), $maxDepthExpr);
                                    JigsawPlacement.addPieces(
                                        new PieceGeneratorSupplier.Context<>(
                                            supplierContext.chunkGenerator(),
                                            supplierContext.biomeSource(),
                                            supplierContext.seed(),
                                            supplierContext.chunkPos(),
                                            mpJigsawCfg,
                                            supplierContext.heightAccessor(),
                                            supplierContext.validBiome(),
                                            supplierContext.structureManager(),
                                            supplierContext.registryAccess()
                                        ),
                                        $factoryArg,
                                        $posArg,
                                        $expArg,
                                        $projArg
                                    ).ifPresent(mpGen -> mpGen.generatePieces(
                                        piecesBuilder,
                                        new PieceGenerator.Context<>(
                                            mpJigsawCfg,
                                            context.chunkGenerator(),
                                            context.structureManager(),
                                            context.chunkPos(),
                                            context.heightAccessor(),
                                            context.random(),
                                            context.seed()
                                        )
                                    ));
                                }
                            }
                            """.trimIndent()
                        )
                    } else {
                        StaticJavaParser.parseBlock(
                            """
                            {
                                JigsawConfiguration mpJigsawCfg = $cfgArg;
                                JigsawPlacement.addPieces(
                                    new PieceGeneratorSupplier.Context<>(
                                        supplierContext.chunkGenerator(),
                                        supplierContext.biomeSource(),
                                        supplierContext.seed(),
                                        supplierContext.chunkPos(),
                                        mpJigsawCfg,
                                        supplierContext.heightAccessor(),
                                        supplierContext.validBiome(),
                                        supplierContext.structureManager(),
                                        supplierContext.registryAccess()
                                    ),
                                    $factoryArg,
                                    $posArg,
                                    $expArg,
                                    $projArg
                                ).ifPresent(mpGen -> mpGen.generatePieces(
                                    piecesBuilder,
                                    new PieceGenerator.Context<>(
                                        mpJigsawCfg,
                                        context.chunkGenerator(),
                                        context.structureManager(),
                                        context.chunkPos(),
                                        context.heightAccessor(),
                                        context.random(),
                                        context.seed()
                                    )
                                ));
                            }
                            """.trimIndent()
                        )
                    }
                    enclosingStmt.replace(callBlock)
                    addImports += "net.minecraft.core.Holder"
                    addImports += "net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement"
                    addImports += "net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool"
                    addImports += "net.minecraft.world.level.levelgen.feature.configurations.JigsawConfiguration"
                }
            }
            val bodyStr = liftedBody.toString()
            val usesRegAccess = Regex("""\b${Regex.escape(regAccessParamName)}\b""").containsMatchIn(bodyStr)
            val prelude = mutableListOf<com.github.javaparser.ast.stmt.Statement>()
            val generatorParamName = oldParams.getOrNull(1)?.nameAsString ?: "chunkGenerator"
            val templateMgrParamName = oldParams.getOrNull(2)?.nameAsString ?: "templateManager"
            val chunkXParamName = oldParams.getOrNull(3)?.nameAsString ?: "chunkX"
            val chunkZParamName = oldParams.getOrNull(4)?.nameAsString ?: "chunkZ"
            val configParamName = oldParams.getOrNull(6)?.nameAsString ?: "featureConfig"
            if (usesRegAccess) {
                prelude += StaticJavaParser.parseStatement("RegistryAccess $regAccessParamName = supplierContext.registryAccess();")
                addImports += "net.minecraft.core.RegistryAccess"
            }
            if (Regex("""\b${Regex.escape(generatorParamName)}\b""").containsMatchIn(bodyStr)) {
                prelude += StaticJavaParser.parseStatement("ChunkGenerator $generatorParamName = context.chunkGenerator();")
            }
            if (Regex("""\b${Regex.escape(templateMgrParamName)}\b""").containsMatchIn(bodyStr)) {
                prelude += StaticJavaParser.parseStatement("TemplateManager $templateMgrParamName = context.structureManager();")
                addImports += "net.minecraft.world.gen.feature.template.TemplateManager"
            }
            if (Regex("""\b${Regex.escape(chunkXParamName)}\b""").containsMatchIn(bodyStr)) {
                prelude += StaticJavaParser.parseStatement("int $chunkXParamName = context.chunkPos().x;")
            }
            if (Regex("""\b${Regex.escape(chunkZParamName)}\b""").containsMatchIn(bodyStr)) {
                prelude += StaticJavaParser.parseStatement("int $chunkZParamName = context.chunkPos().z;")
            }
            if (Regex("""\b${Regex.escape(configParamName)}\b""").containsMatchIn(bodyStr)) {
                prelude += StaticJavaParser.parseStatement("$configType $configParamName = context.config();")
            }
            prelude += StaticJavaParser.parseStatement("LevelHeightAccessor heightAccessor = context.heightAccessor();")
            if (Regex("""\brandom\b""").containsMatchIn(bodyStr)) {
                prelude += StaticJavaParser.parseStatement("Random random = context.random();")
            }
            for (i in prelude.indices.reversed()) {
                liftedBody.statements.add(0, prelude[i])
            }
            for (c in liftedBody.findAll(MethodCallExpr::class.java)) {
                val scName = c.scope.map { it.toString().substringAfterLast('.') }.orElse(null) ?: continue
                val expectedArity = heightAccessorHelpers[scName to c.nameAsString] ?: continue
                if (c.arguments.size == expectedArity) {
                    c.addArgument(NameExpr("heightAccessor"))
                }
            }

            val clsName = cls.nameAsString
            if (usesRegAccess || hasJigsawAddPieces) {
                val genMethod = cls.addMethod("createPiecesGenerator", Modifier.Keyword.PRIVATE, Modifier.Keyword.STATIC)
                genMethod.setType(StaticJavaParser.parseType("Optional<PieceGenerator<$configType>>"))
                genMethod.addParameter("PieceGeneratorSupplier.Context<$configType>", "supplierContext")
                val wrapperBody = BlockStmt()
                wrapperBody.addStatement(
                    StaticJavaParser.parseStatement(
                        "if (!supplierContext.validBiomeOnTop(Heightmap.Types.WORLD_SURFACE_WG)) { return Optional.empty(); }"
                    )
                )
                val genLambda = LambdaExpr(
                    NodeList(
                        Parameter(com.github.javaparser.ast.type.UnknownType(), "piecesBuilder"),
                        Parameter(com.github.javaparser.ast.type.UnknownType(), "context"),
                    ),
                    liftedBody,
                    true,
                )
                wrapperBody.addStatement(ReturnStmt(MethodCallExpr(NameExpr("Optional"), "of", NodeList<Expression>(genLambda))))
                genMethod.setBody(wrapperBody)
                addImports += "java.util.Optional"
                for (ctor in cls.constructors) {
                    val supStmt = ctor.body.statements.filterIsInstance<ExplicitConstructorInvocationStmt>().firstOrNull { !it.isThis } ?: continue
                    if (supStmt.arguments.size == 1) {
                        supStmt.addArgument(StaticJavaParser.parseExpression("$clsName::createPiecesGenerator"))
                    }
                }
            } else {
                val genMethod = cls.addMethod("generatePieces", Modifier.Keyword.PRIVATE, Modifier.Keyword.STATIC)
                genMethod.addParameter("StructurePiecesBuilder", "piecesBuilder")
                genMethod.addParameter("PieceGenerator.Context<$configType>", "context")
                genMethod.setBody(liftedBody)

                for (ctor in cls.constructors) {
                    val supStmt = ctor.body.statements.filterIsInstance<ExplicitConstructorInvocationStmt>().firstOrNull { !it.isThis } ?: continue
                    if (supStmt.arguments.size == 1) {
                        supStmt.addArgument(
                            StaticJavaParser.parseExpression(
                                "PieceGeneratorSupplier.simple(PieceGeneratorSupplier.checkForBiomeOnTop(Heightmap.Types.WORLD_SURFACE_WG), $clsName::generatePieces)"
                            )
                        )
                    }
                }
            }
            val startSimple = startCls.nameAsString
            cls.methods.filter { it.nameAsString == "getStartFactory" }.toList().forEach { it.remove() }
            startCls.remove()

            var keepsStructureStart = false
            for (inst in cls.findAll(com.github.javaparser.ast.expr.InstanceOfExpr::class.java).toList()) {
                if (inst.type.asString() == startSimple) {
                    inst.setType(StaticJavaParser.parseClassOrInterfaceType("StructureStart"))
                    keepsStructureStart = true
                }
            }
            for (ct in cls.findAll(ClassOrInterfaceType::class.java).toList()) {
                if (ct.scope.isEmpty && ct.nameAsString == startSimple) {
                    ct.setName("StructureStart")
                    ct.removeTypeArguments()
                    keepsStructureStart = true
                }
            }
            if (keepsStructureStart) {
                addImports += "net.minecraft.world.level.levelgen.structure.StructureStart"
            }

            addImports += "net.minecraft.world.level.levelgen.structure.pieces.PieceGenerator"
            addImports += "net.minecraft.world.level.levelgen.structure.pieces.PieceGeneratorSupplier"
            addImports += "net.minecraft.world.level.levelgen.structure.pieces.StructurePiecesBuilder"
            addImports += "net.minecraft.world.level.LevelHeightAccessor"
            addImports += "net.minecraft.world.level.levelgen.Heightmap"
            addImports += "java.util.Random"
            if (!keepsStructureStart) {
                cu.imports.removeIf {
                    it.nameAsString == "net.minecraft.world.level.levelgen.structure.StructureStart" ||
                        it.nameAsString == "net.minecraft.world.gen.feature.structure.StructureStart"
                }
            }
            changed = true
        }

        // H. BiomeSource.getBiomesWithin + Set<Holder<Biome>> + Biome.getBiomeCategory(holder)
        val holderBiomeSets = LinkedHashSet<String>()
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "getBiomesWithin" && call.arguments.size == 4) {
                val encM = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                val chunkGenName = encM?.parameters?.firstOrNull { it.typeAsString == "ChunkGenerator" }?.nameAsString
                    ?: encM?.findAll(VariableDeclarator::class.java)?.firstOrNull { it.typeAsString == "ChunkGenerator" }?.nameAsString
                    ?: "chunkGenerator"
                call.addArgument(StaticJavaParser.parseExpression("$chunkGenName.climateSampler()"))
                val vd = call.findAncestor(VariableDeclarator::class.java).orElse(null)
                if (vd != null) {
                    holderBiomeSets += vd.nameAsString
                    val vt = vd.type as? ClassOrInterfaceType
                    if (vt != null && vt.nameAsString == "Set" && vt.typeArguments.map { it.size == 1 && it[0].asString() == "Biome" }.orElse(false)) {
                        vt.setTypeArguments(StaticJavaParser.parseType("Holder<Biome>"))
                        addImports += "net.minecraft.core.Holder"
                    }
                }
                changed = true
            }
        }
        if (holderBiomeSets.isNotEmpty() || cu.imports.any { it.nameAsString == "net.minecraft.core.Holder" }) {
            val biomeCatNames = setOf("getCategory", "getBiomeCategory", "func_201856_r")
            for (lam in cu.findAll(LambdaExpr::class.java)) {
                val pName = lam.parameters.singleOrNull()?.nameAsString ?: continue
                val inHolderContext = lam.parentNode.map { p -> holderBiomeSets.any { s -> s in p.toString() } }.orElse(false) ||
                    lam.findAll(MethodCallExpr::class.java).any { c -> c.nameAsString in biomeCatNames && c.arguments.isEmpty() && c.scope.map { it.toString() == pName }.orElse(false) }
                if (!inHolderContext) continue
                for (c in lam.findAll(MethodCallExpr::class.java).toList()) {
                    if (c.nameAsString in biomeCatNames && c.arguments.isEmpty() && c.scope.isPresent) {
                        val arg = c.scope.get().clone()
                        c.replace(MethodCallExpr(NameExpr("Biome"), "getBiomeCategory", NodeList(arg)))
                        addImports += "net.minecraft.world.level.biome.Biome"
                        changed = true
                    }
                }
            }
        }

        // I. Removed catalog *StructureRegister / *StructureHolder -> DeferredRegister<StructureFeature<?>>
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            var regFieldName: String? = null
            var modIdExprStr = "\"$defaultModId\""
            for (fd in cls.fields) {
                val tName = fd.commonType.asString().substringBefore('<')
                if (!tName.endsWith("StructureRegister")) continue
                val resolvedFqn = importMap[tName] ?: if (cuPkg.isNotEmpty()) "$cuPkg.$tName" else tName
                val mapped = mappings.mapClassName(resolvedFqn, targetIndex, catalogPrefixes = sdkContext.catalogPackagePrefixes)
                if (!sdkContext.isCatalogPackage(resolvedFqn) || (targetIndex != null && targetIndex.has(mapped))) continue
                val v = fd.variables.firstOrNull() ?: continue
                regFieldName = v.nameAsString
                (v.initializer.orElse(null) as? ObjectCreationExpr)?.arguments?.firstOrNull()?.let { modIdExprStr = it.toString() }
                fd.annotations.removeIf { it.nameAsString == "AutoRegistrable" }
                v.setType(StaticJavaParser.parseType("DeferredRegister<StructureFeature<?>>"))
                v.setInitializer(StaticJavaParser.parseExpression("DeferredRegister.create(ForgeRegistries.STRUCTURE_FEATURES, $modIdExprStr)"))
                addImports += "net.minecraftforge.registries.DeferredRegister"
                addImports += "net.minecraftforge.registries.ForgeRegistries"
                addImports += "net.minecraft.world.level.levelgen.feature.StructureFeature"
                addImports += "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext"
                cu.imports.removeIf { it.nameAsString == resolvedFqn || it.nameAsString.startsWith("$resolvedFqn.") }
                changed = true
            }
            if (regFieldName != null) {
                if (cls.members.none { it is com.github.javaparser.ast.body.InitializerDeclaration && it.isStatic && "$regFieldName.register" in it.toString() }) {
                    cls.addMember(StaticJavaParser.parseBodyDeclaration("static { $regFieldName.register(FMLJavaModLoadingContext.get().getModEventBus()); }"))
                }
                for (fd in cls.fields) {
                    val v = fd.variables.firstOrNull() ?: continue
                    val ct = v.type as? ClassOrInterfaceType ?: continue
                    val tSimple = ct.nameAsString
                    if (!tSimple.endsWith("StructureHolder")) continue
                    val structType = ct.typeArguments.orElse(null)?.lastOrNull()?.asString() ?: "StructureFeature<?>"
                    val regCall = v.findAll(MethodCallExpr::class.java).firstOrNull {
                        it.nameAsString == "register" && it.scope.map { s -> s.toString() == regFieldName }.orElse(false) && it.arguments.size >= 2
                    } ?: continue
                    val nameArg = regCall.getArgument(0).clone()
                    val codecArg = regCall.arguments.firstOrNull { a -> a.toString().endsWith(".CODEC") }?.clone()
                        ?: StaticJavaParser.parseExpression<Expression>("NoneFeatureConfiguration.CODEC")
                    v.setType(StaticJavaParser.parseType("RegistryObject<$structType>"))
                    v.setInitializer(StaticJavaParser.parseExpression("$regFieldName.register($nameArg, () -> new $structType($codecArg))"))
                    addImports += "net.minecraftforge.registries.RegistryObject"
                    cu.imports.removeIf { it.nameAsString.endsWith(".StructureHolder") }
                    changed = true
                }
                if ("@AutoRegistrable" !in cls.toString()) {
                    cu.imports.removeIf { it.nameAsString.endsWith(".AutoRegistrable") }
                }
            }
        }

        // J. MushroomBlock 1-arg super + FeatureUtils.HUGE_*_MUSHROOM -> TreeFeatures.HUGE_*_MUSHROOM.value()
        //    + Block subclasses with non-NONE getOffsetType() require Properties.dynamicShape() in 1.18.2
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val clsAnc = enclosingClassOf(cls)?.let(targetAncestorsOf).orEmpty()
            if ("net.minecraft.world.level.block.MushroomBlock" in clsAnc ||
                cls.extendedTypes.any { it.nameAsString == "MushroomBlock" }
            ) {
                for (ctor in cls.constructors) {
                    val superInv = ctor.body.findFirst(ExplicitConstructorInvocationStmt::class.java).orElse(null)
                    if (superInv != null && !superInv.isThis && superInv.arguments.size == 1) {
                        superInv.addArgument(StaticJavaParser.parseExpression("() -> TreeFeatures.HUGE_RED_MUSHROOM"))
                        addImports += "net.minecraft.data.worldgen.features.TreeFeatures"
                        changed = true
                    }
                }
            }
            val isBlockSubclass = "net.minecraft.world.level.block.Block" in clsAnc ||
                cls.extendedTypes.any { it.nameAsString.endsWith("Block") }
            val hasNonNoneOffset = isBlockSubclass && cls.methods.any { m ->
                m.nameAsString in setOf("getOffsetType", "func_176218_Q") && m.parameters.isEmpty() &&
                    m.body.map { b ->
                        b.findAll(ReturnStmt::class.java).any { ret ->
                            ret.expression.map { !it.toString().endsWith(".NONE") && it.toString() != "NONE" }.orElse(false)
                        }
                    }.orElse(false)
            }
            if (hasNonNoneOffset) {
                for (ctor in cls.constructors) {
                    val supStmt = ctor.body.findFirst(ExplicitConstructorInvocationStmt::class.java).orElse(null)
                    if (supStmt == null || supStmt.isThis || supStmt.arguments.isEmpty()) continue
                    val idx = supStmt.arguments.indices.firstOrNull { i ->
                        val arg = supStmt.getArgument(i)
                        val paramPropMatch = (arg as? NameExpr)?.let { ne ->
                            ctor.parameters.any { p ->
                                p.nameAsString == ne.nameAsString &&
                                    p.typeAsString.substringBefore('<').substringAfterLast('.') == "Properties"
                            }
                        } == true
                        val ownerPropMatch = exprOwnerOf(arg)?.let { o ->
                            o.endsWith("\$Properties") || o.endsWith(".Properties")
                        } == true
                        paramPropMatch || ownerPropMatch
                    } ?: if (supStmt.arguments.size == 1) 0 else null
                    if (idx != null && "dynamicShape(" !in supStmt.getArgument(idx).toString()) {
                        val origArg = supStmt.getArgument(idx)
                        supStmt.setArgument(idx, NameExpr("mpTmp"))
                        supStmt.setArgument(idx, MethodCallExpr(origArg, "dynamicShape"))
                        changed = true
                    }
                }
            }
        }
        val vanillaFeatureRenames = mapOf(
            "SWAMP_TREE" to "SWAMP_OAK",
            "CRIMSON_FUNGI" to "CRIMSON_FUNGUS",
            "CRIMSON_FUNGI_PLANTED" to "CRIMSON_FUNGUS_PLANTED",
            "WARPED_FUNGI" to "WARPED_FUNGUS",
            "WARPED_FUNGI_PLANTED" to "WARPED_FUNGUS_PLANTED",
            "FOSSIL" to "FOSSIL_COAL",
        )
        val vanillaFeatureHolders = listOf(
            "TreeFeatures", "EndFeatures", "CaveFeatures", "VegetationFeatures",
            "NetherFeatures", "OreFeatures", "MiscOverworldFeatures", "AquaticFeatures",
        )
        val hugeFungusConfigAliases = mapOf(
            "HUGE_CRIMSON_FUNGI_NOT_PLANTED_CONFIG" to "CRIMSON_FUNGUS",
            "HUGE_CRIMSON_FUNGI_PLANTED_CONFIG" to "CRIMSON_FUNGUS_PLANTED",
            "HUGE_WARPED_FUNGI_NOT_PLANTED_CONFIG" to "WARPED_FUNGUS",
            "HUGE_WARPED_FUNGI_PLANTED_CONFIG" to "WARPED_FUNGUS_PLANTED",
        )
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val scStr = fa.scope.toString()
            if (scStr in setOf("FeatureUtils", "Features")) {
                val mappedName = vanillaFeatureRenames[fa.nameAsString] ?: fa.nameAsString
                val clsSimple = vanillaFeatureHolders.firstOrNull { cls ->
                    targetIndex?.findField("net.minecraft.data.worldgen.features.$cls", mappedName) != null
                } ?: if (fa.nameAsString in setOf("HUGE_RED_MUSHROOM", "HUGE_BROWN_MUSHROOM")) "TreeFeatures" else null
                if (clsSimple != null) {
                    fa.replace(StaticJavaParser.parseExpression("$clsSimple.$mappedName.value()"))
                    addImports += "net.minecraft.data.worldgen.features.$clsSimple"
                    changed = true
                }
            } else if (scStr == "HugeFungusConfiguration" && fa.nameAsString in hugeFungusConfigAliases) {
                val targetField = hugeFungusConfigAliases.getValue(fa.nameAsString)
                fa.replace(StaticJavaParser.parseExpression("TreeFeatures.$targetField.value().config()"))
                addImports += "net.minecraft.data.worldgen.features.TreeFeatures"
                changed = true
            } else if (fa.nameAsString == "DEFAULT" &&
                scStr in setOf("TargetingConditions", "EntityPredicate")
            ) {
                val scFqn = importMap[scStr]?.let { mappings.mapClassName(it, targetIndex) }
                if (scFqn == "net.minecraft.world.entity.ai.targeting.TargetingConditions" || scStr == "TargetingConditions") {
                    fa.replace(StaticJavaParser.parseExpression("TargetingConditions.forCombat()"))
                    addImports += "net.minecraft.world.entity.ai.targeting.TargetingConditions"
                    changed = true
                }
            }
        }

        // K. LivingEntity.causeFallDamage(float, float) -> causeFallDamage(float, float, DamageSource)
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val clsAnc = enclosingClassOf(cls)?.let(targetAncestorsOf).orEmpty()
            if ("net.minecraft.world.entity.Entity" !in clsAnc) continue
            for (method in cls.methods) {
                if (method.nameAsString in setOf("causeFallDamage", "onLivingFall") &&
                    method.parameters.size == 2 &&
                    method.getParameter(0).typeAsString == "float" &&
                    method.getParameter(1).typeAsString == "float"
                ) {
                    method.setName("causeFallDamage")
                    method.addParameter("DamageSource", "mpDamageSource")
                    addImports += "net.minecraft.world.damagesource.DamageSource"
                    method.body.ifPresent { body ->
                        for (c in body.findAll(MethodCallExpr::class.java)) {
                            if (c.nameAsString in setOf("causeFallDamage", "onLivingFall") &&
                                c.arguments.size == 2 &&
                                c.scope.map { it is SuperExpr || it is ThisExpr }.orElse(true)
                            ) {
                                c.setName("causeFallDamage")
                                c.addArgument(NameExpr("mpDamageSource"))
                            }
                        }
                    }
                    changed = true
                }
            }
        }

        // M. Legacy static-field RegistryEvent deferral & lazy EntityType suppliers
        fun wrapInZeroArgLambdaInPlace(oce: ObjectCreationExpr, idx: Int) {
            val origArg = oce.getArgument(idx)
            oce.setArgument(idx, NameExpr("mpTmp"))
            oce.setArgument(idx, LambdaExpr(NodeList(), ExpressionStmt(origArg), true))
        }
        // M1. Wrap deferred EntityType arguments in item registrations (SpawnEggItem, MobBucketItem, lifted mod ctors)
        if (deferredRegistries.deferredEntityTypeClasses.isNotEmpty()) {
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.findCompilationUnit().isEmpty) continue
                val tSimple = oce.type.nameAsString.substringBefore('<').substringAfterLast('.')
                if (tSimple == "SpawnEggItem" && oce.arguments.size == 4) {
                    val a0 = oce.getArgument(0)
                    if (a0 !is LambdaExpr && a0 !is com.github.javaparser.ast.expr.MethodReferenceExpr &&
                        exprReferencesAnyClass(a0, deferredRegistries.deferredEntityTypeClasses)
                    ) {
                        oce.setType(StaticJavaParser.parseClassOrInterfaceType("ForgeSpawnEggItem"))
                        wrapInZeroArgLambdaInPlace(oce, 0)
                        addImports += "net.minecraftforge.common.ForgeSpawnEggItem"
                        changed = true
                    }
                } else if (tSimple in setOf("MobBucketItem", "FishBucketItem") && oce.arguments.size in setOf(3, 4)) {
                    val a0 = oce.getArgument(0)
                    if (a0 !is LambdaExpr && a0 !is com.github.javaparser.ast.expr.MethodReferenceExpr &&
                        exprReferencesAnyClass(a0, deferredRegistries.deferredEntityTypeClasses)
                    ) {
                        val indices = if (oce.arguments.size == 4) listOf(0, 1, 2) else listOf(0, 1)
                        for (idx in indices) {
                            val arg = oce.getArgument(idx)
                            if (arg !is LambdaExpr && arg !is com.github.javaparser.ast.expr.MethodReferenceExpr) {
                                wrapInZeroArgLambdaInPlace(oce, idx)
                            }
                        }
                        changed = true
                    }
                } else {
                    val ctorSpecs = deferredRegistries.lazyEntityTypeCtors[tSimple]
                    if (ctorSpecs != null) {
                        for ((arity, paramIdx) in ctorSpecs) {
                            if (oce.arguments.size != arity || paramIdx >= oce.arguments.size) continue
                            val arg = oce.getArgument(paramIdx)
                            if (arg !is LambdaExpr && arg !is com.github.javaparser.ast.expr.MethodReferenceExpr &&
                                exprReferencesAnyClass(arg, deferredRegistries.deferredEntityTypeClasses)
                            ) {
                                wrapInZeroArgLambdaInPlace(oce, paramIdx)
                                changed = true
                            }
                        }
                    }
                }
            }
        }
        // M2. Lift EntityType constructor parameters on custom mod Item classes to Supplier<? extends ...> + delegating ctor
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val specs = deferredRegistries.lazyEntityTypeCtors[cls.nameAsString] ?: continue
            val byArity = specs.groupBy({ it.first }, { it.second })
            for ((arity, indicesRaw) in byArity) {
                val ctor = cls.constructors.firstOrNull { c ->
                    c.parameters.size == arity && indicesRaw.all { idx ->
                        idx < c.parameters.size &&
                            c.getParameter(idx).typeAsString.substringBefore('<').substringAfterLast('.') == "EntityType"
                    }
                } ?: continue
                val origParamTypes = ctor.parameters.map { it.type.clone() }
                val origParamNames = ctor.parameters.map { it.nameAsString }
                val paramIndices = indicesRaw.toSet()
                val liftedFields = linkedSetOf<String>()

                for (pIdx in paramIndices) {
                    val param = ctor.getParameter(pIdx)
                    val pName = param.nameAsString
                    val origTypeStr = param.typeAsString
                    for (assign in ctor.body.findAll(AssignExpr::class.java)) {
                        val rhs = assign.value
                        if (rhs is NameExpr && rhs.nameAsString == pName) {
                            val lhs = assign.target
                            val fName = when {
                                lhs is NameExpr -> lhs.nameAsString
                                lhs is FieldAccessExpr && lhs.scope is ThisExpr -> lhs.nameAsString
                                else -> null
                            }
                            if (fName != null) liftedFields += fName
                        }
                    }
                    // Avoid double-wrapping () -> pName -> pName when constructor passes param to an existing Supplier field
                    for (lam in ctor.body.findAll(LambdaExpr::class.java).toList()) {
                        if (lam.parameters.isNotEmpty()) continue
                        val lamBody = lam.body
                        val retName = when (lamBody) {
                            is ExpressionStmt -> (lamBody.expression as? NameExpr)?.nameAsString
                            is BlockStmt -> lamBody.statements.singleOrNull()?.let { st ->
                                (st as? ReturnStmt)?.expression?.orElse(null) as? NameExpr
                            }?.nameAsString
                            else -> null
                        }
                        if (retName == pName) {
                            lam.replace(NameExpr(pName))
                        }
                    }
                    param.setType(StaticJavaParser.parseType("java.util.function.Supplier<? extends $origTypeStr>"))
                }

                for (fName in liftedFields) {
                    val fVar = cls.fields.flatMap { it.variables }.firstOrNull { it.nameAsString == fName } ?: continue
                    val fTypeStr = fVar.typeAsString
                    if (!fTypeStr.startsWith("java.util.function.Supplier") && !fTypeStr.startsWith("Supplier<")) {
                        fVar.setType(StaticJavaParser.parseType("java.util.function.Supplier<? extends $fTypeStr>"))
                    }
                    for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                        if (fa.findCompilationUnit().isEmpty) continue
                        if (fa.scope !is ThisExpr || fa.nameAsString != fName) continue
                        val parentAssign = fa.parentNode.orElse(null) as? AssignExpr
                        if (parentAssign != null && parentAssign.target === fa && fa.findAncestor(ConstructorDeclaration::class.java).orElse(null) === ctor) {
                            continue
                        }
                        val mcParent = fa.parentNode.orElse(null) as? MethodCallExpr
                        if (mcParent != null && mcParent.scope.orElse(null) === fa && mcParent.nameAsString == "get" && mcParent.arguments.isEmpty()) {
                            continue
                        }
                        fa.replace(MethodCallExpr(fa.clone(), "get"))
                    }
                    for (ne in cls.findAll(NameExpr::class.java).toList()) {
                        if (ne.findCompilationUnit().isEmpty) continue
                        if (ne.nameAsString != fName) continue
                        val parentAssign = ne.parentNode.orElse(null) as? AssignExpr
                        if (parentAssign != null && parentAssign.target === ne && ne.findAncestor(ConstructorDeclaration::class.java).orElse(null) === ctor) {
                            continue
                        }
                        val encExec = ne.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
                        val isShadowed = encExec?.parameters?.any { it.nameAsString == fName } == true ||
                            encExec?.findAll(VariableDeclarator::class.java)?.any { it.nameAsString == fName } == true
                        if (isShadowed) continue
                        val mcParent = ne.parentNode.orElse(null) as? MethodCallExpr
                        if (mcParent != null && mcParent.scope.orElse(null) === ne && mcParent.nameAsString == "get" && mcParent.arguments.isEmpty()) {
                            continue
                        }
                        ne.replace(MethodCallExpr(NameExpr(fName), "get"))
                    }
                }

                val hasSameSig = cls.constructors.any { c ->
                    c !== ctor && c.parameters.size == arity &&
                        paramIndices.all { idx -> c.getParameter(idx).typeAsString == origParamTypes[idx].asString() }
                }
                if (!hasSameSig) {
                    val modKeywords = ctor.modifiers.map { it.keyword }.toTypedArray()
                    val delCtor = cls.addConstructor(*modKeywords)
                    ctor.typeParameters.forEach { delCtor.addTypeParameter(it.clone()) }
                    for (i in 0 until arity) {
                        delCtor.addParameter(origParamTypes[i], origParamNames[i])
                    }
                    val thisArgs = NodeList<Expression>()
                    for (i in 0 until arity) {
                        if (i in paramIndices) {
                            thisArgs += LambdaExpr(NodeList(), ExpressionStmt(NameExpr(origParamNames[i])), true)
                        } else {
                            thisArgs += NameExpr(origParamNames[i])
                        }
                    }
                    val delBody = BlockStmt()
                    delBody.addStatement(ExplicitConstructorInvocationStmt(true, null, thisArgs))
                    delCtor.setBody(delBody)
                }
                changed = true
            }
        }
        // M3. Defer static initializers, init() assignments, and dependent static{} blocks in RegistryEvent.Register<T> classes
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val regMap = deferredRegistries.byClassSimple[cls.nameAsString].orEmpty()
            val eventKinds = cls.methods.mapNotNull(::extractRegisterEventKind).distinct()
            if (regMap.isEmpty() && eventKinds.isEmpty()) continue
            val fieldTypeMap = cls.fields.filter { it.isStatic }.flatMap { fd ->
                fd.variables.map { v -> v.nameAsString to v.typeAsString.substringBefore('<').substringBefore('[').substringAfterLast('.').trim() }
            }.toMap()
            for (regKind in (regMap.keys + eventKinds).distinct()) {
                val deferredFields = regMap[regKind].orEmpty()
                val initStmts = mutableListOf<com.github.javaparser.ast.stmt.Statement>()
                val movedNames = LinkedHashSet(deferredFields)
                for (fd in cls.fields) {
                    if (!fd.isStatic) continue
                    var strippedAny = false
                    for (v in fd.variables) {
                        if (v.nameAsString !in deferredFields) continue
                        val initExpr = v.initializer.orElse(null) ?: continue
                        v.removeInitializer()
                        initStmts += ExpressionStmt(AssignExpr(NameExpr(v.nameAsString), initExpr, AssignExpr.Operator.ASSIGN))
                        strippedAny = true
                    }
                    if (strippedAny) {
                        fd.removeModifier(Modifier.Keyword.FINAL)
                    }
                }
                val clsSimple = cls.nameAsString
                for (m in cls.methods) {
                    if (!m.isStatic || m.nameAsString.startsWith("mpInitRegistry") || extractRegisterEventKind(m) != null) continue
                    val mBody = m.body.orElse(null) ?: continue
                    val targetStmts = mutableSetOf<Int>()
                    for ((sIdx, st) in mBody.statements.withIndex()) {
                        val assign = (st as? ExpressionStmt)?.expression as? AssignExpr ?: continue
                        val targetName = when (val lhs = assign.target) {
                            is NameExpr -> lhs.nameAsString
                            is FieldAccessExpr -> if (lhs.scope.toString() == clsSimple) lhs.nameAsString else null
                            else -> null
                        } ?: continue
                        val fSimple = fieldTypeMap[targetName] ?: continue
                        if (fieldMatchesRegisterKind(regKind, fSimple, cuPkg, importMap, targetAncestorsOf)) {
                            targetStmts += sIdx
                            movedNames += targetName
                        }
                    }
                    if (targetStmts.isNotEmpty()) {
                        // Also pull preceding setup static-field assignments ONLY used by targetStmts
                        var addedDep = true
                        while (addedDep) {
                            addedDep = false
                            val depNames = targetStmts.flatMap { i ->
                                mBody.statements[i].findAll(NameExpr::class.java).map { it.nameAsString }
                            }.toSet()
                            for ((sIdx, st) in mBody.statements.withIndex()) {
                                if (sIdx in targetStmts) continue
                                val assign = (st as? ExpressionStmt)?.expression as? AssignExpr ?: continue
                                val targetName = (assign.target as? NameExpr)?.nameAsString ?: continue
                                if (targetName !in fieldTypeMap || targetName !in depNames) continue
                                val usedInRemaining = mBody.statements.withIndex().any { (otherIdx, otherSt) ->
                                    otherIdx !in targetStmts && otherIdx != sIdx &&
                                        otherSt.findAll(NameExpr::class.java).any { it.nameAsString == targetName }
                                }
                                if (!usedInRemaining) {
                                    targetStmts += sIdx
                                    movedNames += targetName
                                    addedDep = true
                                }
                            }
                        }
                        for (sIdx in targetStmts.sorted()) {
                            val st = mBody.statements[sIdx]
                            initStmts += st.clone()
                        }
                        for (sIdx in targetStmts.sortedDescending()) {
                            mBody.statements.removeAt(sIdx)
                        }
                    }
                }
                for (initDecl in cls.members.filterIsInstance<InitializerDeclaration>().filter { it.isStatic }.toList()) {
                    val refsDeferred = initDecl.body.findAll(NameExpr::class.java).any { it.nameAsString in movedNames } ||
                        initDecl.body.findAll(FieldAccessExpr::class.java).any {
                            it.scope.toString() == clsSimple && it.nameAsString in movedNames
                        }
                    if (!refsDeferred) continue
                    for (st in initDecl.body.statements.toList()) {
                        st.remove()
                        initStmts += st
                    }
                    initDecl.remove()
                }
                if (initStmts.isNotEmpty()) {
                    val flagName = "mpRegistryInitialized$regKind"
                    val initMethodName = "mpInitRegistry$regKind"
                    if (cls.fields.none { fd -> fd.variables.any { it.nameAsString == flagName } }) {
                        val flagField = cls.addField("boolean", flagName, Modifier.Keyword.PUBLIC, Modifier.Keyword.STATIC)
                        flagField.getVariable(0).setInitializer(BooleanLiteralExpr(false))
                    }
                    if (cls.methods.none { it.nameAsString == initMethodName }) {
                        val initMethod = cls.addMethod(initMethodName, Modifier.Keyword.PUBLIC, Modifier.Keyword.STATIC)
                        val body = BlockStmt()
                        body.addStatement(StaticJavaParser.parseStatement("if ($flagName) return;"))
                        body.addStatement(StaticJavaParser.parseStatement("$flagName = true;"))
                        for (st in initStmts) {
                            body.addStatement(st)
                        }
                        initMethod.setBody(body)
                    }
                    for (m in cls.methods) {
                        if (extractRegisterEventKind(m) != regKind) continue
                        val mBody = m.body.orElse(null) ?: continue
                        val callExprStr = "$initMethodName()"
                        if (mBody.statements.firstOrNull()?.toString()?.startsWith(callExprStr) != true) {
                            mBody.statements.add(0, ExpressionStmt(MethodCallExpr(null, initMethodName)))
                        }
                    }
                    changed = true
                }
            }
        }

        // L. ObjectCreation rewrites: DustParticleOptions(r,g,b,scale), new TargetingConditions(), HumanoidModel/SkeletonModel
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            val tName = oce.type.nameAsString.substringBefore('<')
            if (tName in setOf("RedstoneParticleData", "DustParticleOptions") && oce.arguments.size == 4) {
                val r = oce.getArgument(0).clone()
                val g = oce.getArgument(1).clone()
                val b = oce.getArgument(2).clone()
                val scale = oce.getArgument(3).clone()
                oce.setArguments(NodeList<Expression>(StaticJavaParser.parseExpression<Expression>("new Vector3f($r, $g, $b)"), scale))
                addImports += "com.mojang.math.Vector3f"
                changed = true
            } else if (tName in setOf("EntityPredicate", "TargetingConditions") && oce.arguments.isEmpty()) {
                val mappedFqn = importMap[tName]?.let { mappings.mapClassName(it, targetIndex) }
                if (tName == "TargetingConditions" || mappedFqn == "net.minecraft.world.entity.ai.targeting.TargetingConditions") {
                    oce.replace(StaticJavaParser.parseExpression("TargetingConditions.forCombat()"))
                    addImports += "net.minecraft.world.entity.ai.targeting.TargetingConditions"
                    changed = true
                }
            } else if (tName in setOf("BipedModel", "HumanoidModel", "SkeletonModel") && oce.arguments.size in setOf(1, 2)) {
                val arg0 = oce.getArgument(0)
                val arg0Type = exprOwnerOf(arg0)?.let { mappings.mapClassName(it, targetIndex) }
                if (arg0Type != "net.minecraft.client.model.geom.ModelPart") {
                    oce.setArguments(NodeList<Expression>(StaticJavaParser.parseExpression<Expression>("ModelPartSupport.createHumanoidRoot($arg0)")))
                    neededSupports += "ModelPartSupport"
                    modelPartSupportImport?.let { addImports += it }
                    changed = true
                }
            } else if (tName in setOf("WorldgenRandom", "SharedSeedRandom") && oce.arguments.isEmpty()) {
                oce.addArgument(StaticJavaParser.parseExpression<Expression>("new LegacyRandomSource(0L)"))
                addImports += "net.minecraft.world.level.levelgen.LegacyRandomSource"
                changed = true
            } else if (tName in setOf("SimpleBlockStateProvider", "SimpleStateProvider") && oce.arguments.size == 1) {
                val stateArg = oce.getArgument(0).clone()
                oce.replace(StaticJavaParser.parseExpression("BlockStateProvider.simple($stateArg)"))
                addImports += "net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider"
                changed = true
            } else if (tName in setOf("ThrownItemRenderer", "SpriteRenderer") && oce.arguments.size in setOf(2, 4)) {
                oce.arguments.removeAt(1)
                changed = true
            } else if (tName in setOf("WalkAndSwimNodeProcessor", "AmphibiousNodeEvaluator") && oce.arguments.isEmpty()) {
                oce.addArgument(com.github.javaparser.ast.expr.BooleanLiteralExpr(false))
                changed = true
            } else if (tName == "StructureSeparationSettings" && oce.arguments.size == 3) {
                val a0 = oce.getArgument(0).clone()
                val a1 = oce.getArgument(1).clone()
                val a2 = oce.getArgument(2).clone()
                oce.replace(StaticJavaParser.parseExpression("new RandomSpreadStructurePlacement($a0, $a1, RandomSpreadType.LINEAR, $a2)"))
                addImports += "net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement"
                addImports += "net.minecraft.world.level.levelgen.structure.placement.RandomSpreadType"
                changed = true
            } else if (tName in setOf("MobBucketItem", "FishBucketItem") && oce.arguments.size == 3) {
                val arg0 = oce.getArgument(0)
                val isSupplier = arg0 is LambdaExpr || arg0 is com.github.javaparser.ast.expr.MethodReferenceExpr ||
                    exprOwnerOf(arg0) == "java.util.function.Supplier"
                val soundExpr = if (isSupplier) {
                    StaticJavaParser.parseExpression<Expression>("() -> SoundEvents.BUCKET_EMPTY_FISH")
                } else {
                    StaticJavaParser.parseExpression<Expression>("SoundEvents.BUCKET_EMPTY_FISH")
                }
                oce.arguments.add(2, soundExpr)
                addImports += "net.minecraft.sounds.SoundEvents"
                changed = true
            } else if (oce.anonymousClassBody.isPresent && targetIndex != null) {
                val rawFqn = importMap[tName] ?: if ('.' in tName) tName else null
                val mappedFqn = rawFqn?.let { mappings.mapClassName(it, targetIndex, catalogPrefixes = sdkContext.catalogPackagePrefixes) }
                if (rawFqn != null && mappedFqn != null && sdkContext.isCatalogPackage(rawFqn) && targetIndex.has(mappedFqn)) {
                    val anonBody = oce.anonymousClassBody.get()
                    val needsGetStack = targetIndex.declaredMethods(mappedFqn).any { m ->
                        m.name == "getStack" && m.arity == 0 && m.returnType == "Lnet/minecraft/world/item/ItemStack;"
                    } && anonBody.none { bd -> bd is MethodDeclaration && bd.nameAsString == "getStack" && bd.parameters.isEmpty() }
                    if (needsGetStack) {
                        val encM = oce.findAncestor(MethodDeclaration::class.java).orElse(null)
                        val stackExpr = encM?.parameters?.firstOrNull { it.typeAsString == "ItemStack" }?.nameAsString
                            ?: encM?.findAll(VariableDeclarator::class.java)?.firstOrNull { it.typeAsString == "ItemStack" }?.nameAsString
                            ?: "ItemStack.EMPTY"
                        anonBody.add(StaticJavaParser.parseBodyDeclaration("@Override public ItemStack getStack() { return $stackExpr; }"))
                        addImports += "net.minecraft.world.item.ItemStack"
                        changed = true
                    }
                }
            } else if (targetIndex != null && tName !in setOf("ModelPart", "HumanoidModel", "BipedModel", "SkeletonModel")) {
                val rawFqn = importMap[tName] ?: if (tName.contains('.')) tName else null
                val mappedFqn = rawFqn?.let { mappings.mapClassName(it, targetIndex) }
                if (mappedFqn != null && mappedFqn.startsWith("net.minecraft.client.model.") && targetIndex.has(mappedFqn)) {
                    val isAlreadyBaked = oce.arguments.size == 1 && (
                        exprOwnerOf(oce.getArgument(0)) == "net.minecraft.client.model.geom.ModelPart" ||
                            "bakeRoot()" in oce.getArgument(0).toString()
                        )
                    val singleCtor = targetIndex.constructors(mappedFqn).singleOrNull()
                    val layerMethod = if (!isAlreadyBaked && singleCtor?.params == "(Lnet/minecraft/client/model/geom/ModelPart;)") {
                        val ms = targetIndex.declaredMethods(mappedFqn).filter { m ->
                            m.isStatic && m.arity == 0 && m.returnType == "Lnet/minecraft/client/model/geom/builders/LayerDefinition;"
                        }
                        ms.firstOrNull { it.name == "createBodyLayer" }
                            ?: ms.firstOrNull { it.name == "createMobHeadLayer" }
                            ?: ms.firstOrNull()
                    } else null
                    if (layerMethod != null) {
                        val simpleModel = mappedFqn.substringAfterLast('.').replace('$', '.')
                        oce.setArguments(NodeList<Expression>(StaticJavaParser.parseExpression<Expression>("$simpleModel.${layerMethod.name}().bakeRoot()")))
                        addImports += mappedFqn.replace('$', '.')
                        changed = true
                    }
                }
            }
        }
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val clsAnc = enclosingClassOf(cls)?.let(targetAncestorsOf).orEmpty()
            // Subclass of vanilla LayerDefinition-backed Model (e.g. IllagerModel, SkullModel, CowModel)
            val extName = cls.extendedTypes.firstOrNull()?.nameAsString?.substringBefore('<')
            val extRawFqn = extName?.let { importMap[it] } ?: extName?.takeIf { '.' in it }
            val extMapped = extRawFqn?.let { mappings.mapClassName(it, targetIndex) }
            if (targetIndex != null && extMapped != null && extMapped.startsWith("net.minecraft.client.model.") &&
                extMapped !in setOf("net.minecraft.client.model.HumanoidModel", "net.minecraft.client.model.SkeletonModel", "net.minecraft.client.model.Model") &&
                targetIndex.has(extMapped) &&
                targetIndex.constructors(extMapped).singleOrNull()?.params == "(Lnet/minecraft/client/model/geom/ModelPart;)"
            ) {
                val ms = targetIndex.declaredMethods(extMapped).filter { m ->
                    m.isStatic && m.arity == 0 && m.returnType == "Lnet/minecraft/client/model/geom/builders/LayerDefinition;"
                }
                val layerMethod = ms.firstOrNull { it.name == "createBodyLayer" }
                    ?: ms.firstOrNull { it.name == "createMobHeadLayer" }
                    ?: ms.firstOrNull()
                if (layerMethod != null) {
                    val simpleModel = extMapped.substringAfterLast('.').replace('$', '.')
                    for (ctor in cls.constructors) {
                        val superInv = ctor.body.findFirst(ExplicitConstructorInvocationStmt::class.java).orElse(null)
                        if (superInv != null && !superInv.isThis) {
                            val alreadyBaked = superInv.arguments.size == 1 && (
                                exprOwnerOf(superInv.getArgument(0)) == "net.minecraft.client.model.geom.ModelPart" ||
                                    "bakeRoot()" in superInv.getArgument(0).toString()
                                )
                            if (!alreadyBaked) {
                                superInv.setArguments(NodeList<Expression>(StaticJavaParser.parseExpression<Expression>("$simpleModel.${layerMethod.name}().bakeRoot()")))
                                addImports += extMapped.replace('$', '.')
                                changed = true
                            }
                        }
                    }
                }
            }
            // HierarchicalModel.parts() -> Collections.singletonList(this.root())
            if ("net.minecraft.client.model.HierarchicalModel" in clsAnc) {
                for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString == "parts" && call.arguments.isEmpty() && call.scope.map { it is SuperExpr }.orElse(false)) {
                        call.replace(StaticJavaParser.parseExpression<Expression>("java.util.Collections.singletonList(this.root())"))
                        changed = true
                    }
                }
            }
            // Item: unqualified `random.nextX()` -> ThreadLocalRandom.current().nextX()
            if ("net.minecraft.world.item.Item" in clsAnc) {
                val declaredRandField = cls.fields.any { f -> f.variables.any { it.nameAsString == "random" } }
                if (!declaredRandField) {
                    for (ne in cls.findAll(NameExpr::class.java).toList()) {
                        if (ne.nameAsString != "random") continue
                        val parent = ne.parentNode.orElse(null)
                        if (parent !is MethodCallExpr || parent.scope.orElse(null) !== ne) continue
                        val encM = ne.findAncestor(MethodDeclaration::class.java).orElse(null)
                        val isLocal = encM?.parameters?.any { it.nameAsString == "random" } == true ||
                            encM?.findAll(VariableDeclarator::class.java)?.any { it.nameAsString == "random" } == true ||
                            ne.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java)
                                .orElse(null)?.parameters?.any { it.nameAsString == "random" } == true ||
                            ne.findAncestor(LambdaExpr::class.java)
                                .orElse(null)?.parameters?.any { it.nameAsString == "random" } == true
                        if (!isLocal) {
                            ne.replace(StaticJavaParser.parseExpression<Expression>("java.util.concurrent.ThreadLocalRandom.current()"))
                            changed = true
                        }
                    }
                }
            }
            // BlockEntityWithoutLevelRenderer / ItemStackTileEntityRenderer constructor alignment
            val isBewlr = "net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer" in clsAnc ||
                cls.extendedTypes.any { it.nameAsString in setOf("BlockEntityWithoutLevelRenderer", "ItemStackTileEntityRenderer") }
            if (isBewlr) {
                val superCall = StaticJavaParser.parseStatement("super(Minecraft.getInstance().getBlockEntityRenderDispatcher(), Minecraft.getInstance().getEntityModels());")
                if (cls.constructors.isEmpty()) {
                    val ctor = cls.addConstructor(com.github.javaparser.ast.Modifier.Keyword.PUBLIC)
                    ctor.body.addStatement(superCall)
                    addImports += "net.minecraft.client.Minecraft"
                    changed = true
                } else {
                    for (ctor in cls.constructors) {
                        val existingSuper = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                        if (existingSuper == null) {
                            ctor.body.statements.add(0, superCall.clone())
                            addImports += "net.minecraft.client.Minecraft"
                            changed = true
                        } else if (!existingSuper.isThis && existingSuper.arguments.size != 2) {
                            existingSuper.replace(superCall.clone())
                            addImports += "net.minecraft.client.Minecraft"
                            changed = true
                        }
                    }
                }
            }
            // Bucketable.getBucketItemStack() must be public
            val isBucketable = "net.minecraft.world.entity.animal.Bucketable" in clsAnc ||
                "net.minecraft.world.entity.animal.AbstractFish" in clsAnc ||
                cls.extendedTypes.any { it.nameAsString in setOf("AbstractFish", "AbstractFishEntity", "AbstractGroupFishEntity", "AbstractSchoolingFish") }
            if (isBucketable) {
                for (m in cls.methods) {
                    if (m.nameAsString in setOf("getBucketItemStack", "getFishBucket") && m.parameters.isEmpty() && !m.isPublic) {
                        m.modifiers.removeIf { it.keyword in setOf(com.github.javaparser.ast.Modifier.Keyword.PROTECTED, com.github.javaparser.ast.Modifier.Keyword.PRIVATE) }
                        m.addModifier(com.github.javaparser.ast.Modifier.Keyword.PUBLIC)
                        changed = true
                    }
                }
            }
            // LivingEntity.addEffect(MobEffectInstance) -> addEffect(MobEffectInstance, Entity)
            if ("net.minecraft.world.entity.LivingEntity" in clsAnc) {
                for (m in cls.methods) {
                    if (m.nameAsString in setOf("addEffect", "addPotionEffect") && m.parameters.size == 1) {
                        m.setName("addEffect")
                        m.addParameter("Entity", "mpEffectSource")
                        addImports += "net.minecraft.world.entity.Entity"
                        m.body.ifPresent { body ->
                            for (c in body.findAll(MethodCallExpr::class.java)) {
                                if (c.nameAsString in setOf("addEffect", "addPotionEffect") &&
                                    c.arguments.size == 1 &&
                                    c.scope.map { it is SuperExpr }.orElse(false)
                                ) {
                                    c.setName("addEffect")
                                    c.addArgument(NameExpr("mpEffectSource"))
                                }
                            }
                        }
                        changed = true
                    }
                }
            }
            // FlyingAnimal concrete class missing isFlying()
            if (!cls.isInterface && !cls.isAbstract &&
                ("net.minecraft.world.entity.animal.FlyingAnimal" in clsAnc ||
                    cls.implementedTypes.any { it.nameAsString in setOf("FlyingAnimal", "IFlyingAnimal") }) &&
                cls.methods.none { it.nameAsString == "isFlying" && it.parameters.isEmpty() }
            ) {
                cls.addMember(StaticJavaParser.parseBodyDeclaration("@Override public boolean isFlying() { return !this.isOnGround(); }"))
                changed = true
            }
        }
        // BlockEntityRenderDispatcher.instance -> BlockEntityRendererProvider.Context or Minecraft.getInstance().getBlockEntityRenderDispatcher()
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            if (fa.nameAsString == "instance" && fa.scope.toString() in setOf("BlockEntityRenderDispatcher", "TileEntityRendererDispatcher")) {
                val parent = fa.parentNode.orElse(null)
                val asRendererArg = parent is ObjectCreationExpr && (
                    parent.type.nameAsString.endsWith("TileEntityRenderer") ||
                        parent.type.nameAsString.endsWith("BlockEntityRenderer") ||
                        "net.minecraft.client.renderer.blockentity.BlockEntityRenderer" in
                        (exprOwnerOf(parent)?.let(targetAncestorsOf).orEmpty())
                    )
                if (asRendererArg) {
                    fa.replace(
                        StaticJavaParser.parseExpression(
                            "new BlockEntityRendererProvider.Context(Minecraft.getInstance().getBlockEntityRenderDispatcher(), Minecraft.getInstance().getBlockRenderer(), Minecraft.getInstance().getEntityModels(), Minecraft.getInstance().font)"
                        )
                    )
                    addImports += "net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider"
                    addImports += "net.minecraft.client.Minecraft"
                } else {
                    fa.replace(StaticJavaParser.parseExpression("Minecraft.getInstance().getBlockEntityRenderDispatcher()"))
                    addImports += "net.minecraft.client.Minecraft"
                }
                changed = true
            } else if (fa.nameAsString == "random" && fa.scope.toString() == "Item") {
                fa.replace(StaticJavaParser.parseExpression<Expression>("java.util.concurrent.ThreadLocalRandom.current()"))
                changed = true
            } else if (fa.nameAsString in setOf("x0", "y0", "z0", "x1", "y1", "z1")) {
                val parent = fa.parentNode.orElse(null)
                if (!(parent is AssignExpr && parent.target === fa) &&
                    "net.minecraft.world.level.levelgen.structure.BoundingBox" in (exprOwnerOf(fa.scope)?.let(targetAncestorsOf).orEmpty())
                ) {
                    val getter = when (fa.nameAsString) {
                        "x0" -> "minX"
                        "y0" -> "minY"
                        "z0" -> "minZ"
                        "x1" -> "maxX"
                        "y1" -> "maxY"
                        else -> "maxZ"
                    }
                    fa.replace(MethodCallExpr(fa.scope.clone(), getter))
                    changed = true
                }
            }
        }
        if (cu.findAll(ObjectCreationExpr::class.java).none { it.type.nameAsString in setOf("SimpleBlockStateProvider", "SimpleStateProvider") }) {
            cu.imports.removeIf { it.nameAsString.endsWith(".SimpleBlockStateProvider") || it.nameAsString.endsWith(".SimpleStateProvider") }
        }

        // M2. DeferredRegister<Placement<?>> / ForgeRegistries.DECORATORS & Placement<...> -> PlacementModifierType<?>
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val clsSimple = cls.nameAsString
            var placementRegChanged = false
            for (fd in cls.fields) {
                val typeStr = fd.commonType.asString()
                if (typeStr.startsWith("DeferredRegister<") && ("Placement<" in typeStr || "Placement>" in typeStr || "FeatureDecorator" in typeStr)) {
                    fd.setAllTypes(StaticJavaParser.parseType("DeferredRegister<PlacementModifierType<?>>"))
                    for (v in fd.variables) {
                        val init = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                        if (init.nameAsString == "create" && init.arguments.size == 2 &&
                            init.getArgument(0).toString().endsWith(".DECORATORS")
                        ) {
                            init.setArgument(0, StaticJavaParser.parseExpression("Registry.PLACEMENT_MODIFIER_REGISTRY"))
                            addImports += "net.minecraft.core.Registry"
                        }
                    }
                    addImports += "net.minecraft.world.level.levelgen.placement.PlacementModifierType"
                    placementRegChanged = true
                } else if (typeStr.startsWith("RegistryObject<") && ("Placement<" in typeStr || "Placement>" in typeStr || "FeatureDecorator" in typeStr)) {
                    for (v in fd.variables) {
                        val placementFqn = placementAndFeaturePlan.placementSuppliers[clsSimple to v.nameAsString] ?: continue
                        val placementSimple = placementFqn.substringAfterLast('.').replace('$', '.')
                        v.setType(StaticJavaParser.parseType("RegistryObject<PlacementModifierType<$placementSimple>>"))
                        val init = v.initializer.orElse(null) as? MethodCallExpr
                        if (init != null && init.arguments.isNotEmpty()) {
                            val lastIdx = init.arguments.size - 1
                            init.setArgument(lastIdx, StaticJavaParser.parseExpression("() -> $placementSimple.TYPE"))
                        }
                        addImports += placementFqn.replace('$', '.')
                        addImports += "net.minecraft.world.level.levelgen.placement.PlacementModifierType"
                        placementRegChanged = true
                    }
                }
            }
            for (md in cls.methods) {
                for (tp in md.typeParameters) {
                    tp.typeBound.filter { b -> b.nameAsString in setOf("Placement", "FeatureDecorator") }.forEach { b ->
                        b.removeScope()
                        b.setName("PlacementModifierType")
                        b.setTypeArguments(com.github.javaparser.ast.type.WildcardType())
                        addImports += "net.minecraft.world.level.levelgen.placement.PlacementModifierType"
                        placementRegChanged = true
                    }
                }
            }
            if (placementRegChanged) {
                cu.imports.removeIf { imp ->
                    val s = imp.nameAsString
                    s.startsWith("net.minecraft.world.gen.placement.") || s == "net.minecraft.world.level.levelgen.placement.FeatureDecorator"
                }
                changed = true
            }
        }

        // M4. ConfiguredFeature.withConfiguration / withPlacement -> ConfiguredFeature / PlacedFeature
        val placementWrapNames = setOf("withPlacement", "decorated", "func_227228_a_")
        val featureCfgNames = setOf("withConfiguration", "configured", "func_225566_b_")
        fun convertPlacementArgToModifiers(argExpr: Expression): List<Expression>? {
            if (argExpr !is MethodCallExpr || argExpr.nameAsString !in setOf("configure", "decorated", "func_227439_a_")) {
                return null
            }
            val sc = argExpr.scope.orElse(null) ?: return null
            if (sc is MethodCallExpr && sc.nameAsString == "get" && sc.arguments.isEmpty() && sc.scope.isPresent) {
                val fa = sc.scope.get() as? FieldAccessExpr
                val declSimple = fa?.scope?.toString()?.substringAfterLast('.')
                val fieldName = fa?.nameAsString
                val placementFqn = if (declSimple != null && fieldName != null) {
                    placementAndFeaturePlan.placementSuppliers[declSimple to fieldName]
                } else null
                if (placementFqn != null) {
                    val placementSimple = placementFqn.substringAfterLast('.').replace('$', '.')
                    addImports += placementFqn.replace('$', '.')
                    return listOf(StaticJavaParser.parseExpression("new $placementSimple()"))
                }
            }
            val scStr = sc.toString()
            val scLeaf = scStr.substringAfterLast('.')
            val cfgArg = argExpr.arguments.firstOrNull()
            fun innerArgExpr(e: Expression?): Expression? = when {
                e == null -> null
                e is ObjectCreationExpr && e.arguments.size == 1 -> e.getArgument(0).clone()
                else -> e.clone()
            }
            return when (scLeaf) {
                "COUNT_MULTILAYER" -> {
                    val countExpr = innerArgExpr(cfgArg) ?: StaticJavaParser.parseExpression("1")
                    addImports += "net.minecraft.world.level.levelgen.placement.CountOnEveryLayerPlacement"
                    listOf(StaticJavaParser.parseExpression("CountOnEveryLayerPlacement.of($countExpr)"))
                }
                "COUNT" -> {
                    val countExpr = innerArgExpr(cfgArg) ?: StaticJavaParser.parseExpression("1")
                    addImports += "net.minecraft.world.level.levelgen.placement.CountPlacement"
                    listOf(StaticJavaParser.parseExpression("CountPlacement.of($countExpr)"))
                }
                "CHANCE" -> {
                    val chanceExpr = innerArgExpr(cfgArg) ?: StaticJavaParser.parseExpression("1")
                    addImports += "net.minecraft.world.level.levelgen.placement.RarityFilter"
                    listOf(StaticJavaParser.parseExpression("RarityFilter.onAverageOnceEvery($chanceExpr)"))
                }
                "SQUARE" -> {
                    addImports += "net.minecraft.world.level.levelgen.placement.InSquarePlacement"
                    listOf(StaticJavaParser.parseExpression("InSquarePlacement.spread()"))
                }
                "HEIGHTMAP" -> {
                    addImports += "net.minecraft.world.level.levelgen.placement.HeightmapPlacement"
                    addImports += "net.minecraft.world.level.levelgen.Heightmap"
                    listOf(StaticJavaParser.parseExpression("HeightmapPlacement.onHeightmap(Heightmap.Types.MOTION_BLOCKING)"))
                }
                "HEIGHTMAP_WORLD_SURFACE" -> {
                    addImports += "net.minecraft.world.level.levelgen.placement.HeightmapPlacement"
                    addImports += "net.minecraft.world.level.levelgen.Heightmap"
                    listOf(StaticJavaParser.parseExpression("HeightmapPlacement.onHeightmap(Heightmap.Types.WORLD_SURFACE_WG)"))
                }
                "RANGE" -> if (cfgArg is ObjectCreationExpr && cfgArg.arguments.size == 3) {
                    val b = cfgArg.getArgument(0)
                    val t = cfgArg.getArgument(1)
                    val m = cfgArg.getArgument(2)
                    addImports += "net.minecraft.world.level.levelgen.placement.HeightRangePlacement"
                    addImports += "net.minecraft.world.level.levelgen.VerticalAnchor"
                    listOf(StaticJavaParser.parseExpression("HeightRangePlacement.uniform(VerticalAnchor.absolute($b), VerticalAnchor.absolute(($m) - ($t)))"))
                } else null
                "NOPE" -> emptyList()
                else -> null
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString !in placementWrapNames || call.scope.isEmpty) continue
            val isOutermost = call.parentNode.map { p ->
                p !is MethodCallExpr || p.scope.orElse(null) !== call || p.nameAsString !in placementWrapNames
            }.orElse(true)
            if (!isOutermost) continue
            val modifiers = mutableListOf<Expression>()
            var root: Expression = call
            var allConverted = true
            while (root is MethodCallExpr && root.nameAsString in placementWrapNames && root.scope.isPresent) {
                val arg = root.arguments.firstOrNull()
                val mods = if (arg != null) convertPlacementArgToModifiers(arg) else null
                if (mods == null) {
                    allConverted = false
                    break
                }
                modifiers.addAll(0, mods)
                root = root.scope.get()
            }
            if (!allConverted) continue
            val baseCfExpr: Expression = if (root is MethodCallExpr && root.nameAsString in featureCfgNames && root.arguments.size == 1 && root.scope.isPresent) {
                val feat = root.scope.get().clone()
                val cfg = root.getArgument(0).clone()
                addImports += "net.minecraft.world.level.levelgen.feature.ConfiguredFeature"
                StaticJavaParser.parseExpression("new ConfiguredFeature<>($feat, $cfg)")
            } else {
                root.clone()
            }
            val modListExpr = if (modifiers.isEmpty()) {
                "java.util.Collections.emptyList()"
            } else {
                "java.util.List.of(${modifiers.joinToString(", ")})"
            }
            val parentNode = call.parentNode.orElse(null)
            val isDirectVarInit = parentNode is VariableDeclarator
            val isDirectRegistryCall = parentNode is MethodCallExpr &&
                parentNode.nameAsString == "register" &&
                parentNode.arguments.size == 3 &&
                parentNode.scope.map { it.toString().substringAfterLast('.') in setOf("Registry", "BuiltinRegistries", "WorldGenRegistries") }.orElse(false)
            if (!isDirectVarInit && !isDirectRegistryCall) continue
            val placedExpr = StaticJavaParser.parseExpression<Expression>("new PlacedFeature(Holder.direct($baseCfExpr), $modListExpr)")
            addImports += "net.minecraft.world.level.levelgen.placement.PlacedFeature"
            addImports += "net.minecraft.core.Holder"
            val parentVd = parentNode as? VariableDeclarator
            call.replace(placedExpr)
            if (parentVd != null && parentVd.typeAsString.substringBefore('<') == "ConfiguredFeature") {
                parentVd.setType(StaticJavaParser.parseType("PlacedFeature"))
            }
            cu.imports.removeIf { imp ->
                val s = imp.nameAsString
                s.startsWith("net.minecraft.world.gen.placement.") ||
                    s == "net.minecraft.world.level.levelgen.feature.configurations.CountConfiguration"
            }
            changed = true
        }
        val currentClsSimple = cu.types.firstOrNull()?.nameAsString ?: ""
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "register" && call.arguments.size == 3 &&
                call.scope.map { it.toString().substringAfterLast('.') == "Registry" }.orElse(false)
            ) {
                val valExpr = call.getArgument(2)
                val valRef = when (valExpr) {
                    is FieldAccessExpr -> valExpr.scope.toString().substringAfterLast('.') to valExpr.nameAsString
                    is NameExpr -> currentClsSimple to valExpr.nameAsString
                    else -> null
                }
                if (valRef != null && valRef in placementAndFeaturePlan.placedFeatureFields) {
                    val regExpr = call.getArgument(0)
                    when (regExpr) {
                        is FieldAccessExpr -> if (regExpr.nameAsString == "CONFIGURED_FEATURE") {
                            regExpr.setName("PLACED_FEATURE")
                            addImports += "net.minecraft.world.level.levelgen.placement.PlacedFeature"
                            changed = true
                        }
                        is NameExpr -> {
                            val encM = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                            val localVd = encM?.findAll(VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == regExpr.nameAsString }
                            if (localVd != null && "ConfiguredFeature" in localVd.typeAsString) {
                                localVd.setType(StaticJavaParser.parseType("Registry<PlacedFeature>"))
                                localVd.setInitializer(StaticJavaParser.parseExpression("BuiltinRegistries.PLACED_FEATURE"))
                                addImports += "net.minecraft.data.BuiltinRegistries"
                                addImports += "net.minecraft.world.level.levelgen.placement.PlacedFeature"
                                changed = true
                            }
                        }
                    }
                }
            } else if (call.nameAsString == "add" && call.arguments.size == 1 &&
                call.scope.map { it is MethodCallExpr && it.nameAsString == "getFeatures" }.orElse(false)
            ) {
                val lam = call.getArgument(0) as? LambdaExpr ?: continue
                if (lam.parameters.isNotEmpty()) continue
                val bodyExpr = when (val b = lam.body) {
                    is ExpressionStmt -> b.expression
                    is BlockStmt -> (b.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                    else -> null
                } ?: continue
                val ref = when (bodyExpr) {
                    is FieldAccessExpr -> bodyExpr.scope.toString().substringAfterLast('.') to bodyExpr.nameAsString
                    is NameExpr -> currentClsSimple to bodyExpr.nameAsString
                    else -> null
                }
                val isPlaced = (ref != null && ref in placementAndFeaturePlan.placedFeatureFields) ||
                    exprOwnerOf(bodyExpr)?.let { mappings.mapClassName(it, targetIndex) } == "net.minecraft.world.level.levelgen.placement.PlacedFeature"
                val holderExpr = if (isPlaced) {
                    StaticJavaParser.parseExpression<Expression>("Holder.direct($bodyExpr)")
                } else {
                    addImports += "net.minecraft.world.level.levelgen.feature.ConfiguredFeature"
                    StaticJavaParser.parseExpression<Expression>("Holder.direct(new PlacedFeature(Holder.direct((ConfiguredFeature<?, ?>) $bodyExpr), java.util.Collections.emptyList()))")
                }
                call.setArgument(0, holderExpr)
                addImports += "net.minecraft.core.Holder"
                addImports += "net.minecraft.world.level.levelgen.placement.PlacedFeature"
                changed = true
            }
        }

        // M. RandomPatchConfiguration.Builder / BlockClusterFeatureConfig.Builder -> RandomPatchConfiguration / FeatureUtils.simplePatchConfiguration
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "build" && call.arguments.isEmpty()) {
                var cur: Expression? = call.scope.orElse(null)
                var triesArg: Expression? = null
                var xSpreadArg: Expression? = null
                var ySpreadArg: Expression? = null
                var zSpreadArg: Expression? = null
                var builderInit: ObjectCreationExpr? = null
                while (cur != null) {
                    when (cur) {
                        is com.github.javaparser.ast.expr.EnclosedExpr -> {
                            cur = cur.inner
                        }
                        is MethodCallExpr -> {
                            when {
                                cur.nameAsString in setOf("tries", "func_227315_a_") && cur.arguments.size == 1 ->
                                    triesArg = cur.getArgument(0).clone()
                                cur.nameAsString in setOf("xSpread", "func_227316_b_") && cur.arguments.size == 1 ->
                                    xSpreadArg = cur.getArgument(0).clone()
                                cur.nameAsString in setOf("ySpread", "func_227317_c_") && cur.arguments.size == 1 ->
                                    ySpreadArg = cur.getArgument(0).clone()
                                cur.nameAsString in setOf("zSpread", "func_227318_d_") && cur.arguments.size == 1 ->
                                    zSpreadArg = cur.getArgument(0).clone()
                            }
                            cur = cur.scope.orElse(null)
                        }
                        is ObjectCreationExpr -> {
                            val tn = cur.type.asString().substringBefore('<')
                            if ((tn.endsWith("BlockClusterFeatureConfig.Builder") ||
                                    tn.endsWith("RandomPatchConfiguration.Builder") ||
                                    tn == "Builder") &&
                                cur.arguments.size >= 1 &&
                                "BlockPlacer" in cur.toString()
                            ) {
                                builderInit = cur
                            }
                            break
                        }
                        else -> break
                    }
                }
                if (builderInit != null) {
                    val providerExpr = builderInit.getArgument(0).clone()
                    val isSimpleDefault = xSpreadArg == null && ySpreadArg == null && zSpreadArg == null && "SimpleBlockPlacer" in builderInit.toString()
                    val repl = if (!isSimpleDefault) {
                        val triesVal = triesArg?.toString() ?: "128"
                        val xzVal = (xSpreadArg ?: zSpreadArg)?.toString() ?: "7"
                        val yVal = ySpreadArg?.toString() ?: "3"
                        addImports += "net.minecraft.world.level.levelgen.feature.configurations.RandomPatchConfiguration"
                        addImports += "net.minecraft.data.worldgen.placement.PlacementUtils"
                        "new RandomPatchConfiguration($triesVal, $xzVal, $yVal, PlacementUtils.onlyWhenEmpty(Feature.SIMPLE_BLOCK, new SimpleBlockConfiguration($providerExpr)))"
                    } else if (triesArg != null) {
                        addImports += "net.minecraft.data.worldgen.features.FeatureUtils"
                        "FeatureUtils.simplePatchConfiguration(Feature.SIMPLE_BLOCK, new SimpleBlockConfiguration($providerExpr), java.util.Collections.emptyList(), $triesArg)"
                    } else {
                        addImports += "net.minecraft.data.worldgen.features.FeatureUtils"
                        "FeatureUtils.simplePatchConfiguration(Feature.SIMPLE_BLOCK, new SimpleBlockConfiguration($providerExpr))"
                    }
                    call.replace(StaticJavaParser.parseExpression<Expression>(repl))
                    addImports += "net.minecraft.world.level.levelgen.feature.Feature"
                    addImports += "net.minecraft.world.level.levelgen.feature.configurations.SimpleBlockConfiguration"
                    cu.imports.removeIf {
                        it.nameAsString.startsWith("net.minecraft.world.gen.blockplacer.") ||
                            it.nameAsString.startsWith("net.minecraft.world.level.levelgen.feature.blockplacers.")
                    }
                    if (cu.findAll(ObjectCreationExpr::class.java).none { "BlockClusterFeatureConfig" in it.type.asString() } &&
                        cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "BlockClusterFeatureConfig" }
                    ) {
                        cu.imports.removeIf { it.nameAsString.endsWith(".BlockClusterFeatureConfig") }
                    }
                    changed = true
                }
            }
        }
        val cfDecoratorMethods = setOf(
            "decorated", "withPlacement", "range", "chance", "count",
            "squared", "square", "countRandom", "func_227228_a_", "func_242731_b",
        )
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString !in cfDecoratorMethods || call.scope.isEmpty) continue
            var root: Expression = call.scope.get()
            while (root is MethodCallExpr && root.nameAsString in cfDecoratorMethods && root.scope.isPresent) {
                root = root.scope.get()
            }
            val isCfRoot = (root is ObjectCreationExpr && root.type.nameAsString.substringBefore('<') == "ConfiguredFeature") ||
                exprOwnerOf(root)?.let { mappings.mapClassName(it, targetIndex) } == "net.minecraft.world.level.levelgen.feature.ConfiguredFeature"
            if (isCfRoot && call.parentNode.map { it !is MethodCallExpr || it.scope.orElse(null) !== call || it.nameAsString !in cfDecoratorMethods }.orElse(true)) {
                call.replace(root.clone())
                cu.imports.removeIf { imp ->
                    val s = imp.nameAsString
                    s.startsWith("net.minecraft.world.gen.placement.") ||
                        s.startsWith("net.minecraft.world.level.levelgen.placement.") &&
                        s.substringAfterLast('.') in setOf("Placement", "IPlacementConfig", "ChanceConfig", "AtSurfaceWithExtraConfig", "DepthAverageConfig", "NoiseDependant", "TopSolidRangeConfig")
                }
                changed = true
            }
        }

        // N. Removed 1.16.5 structure setup helpers & StructureFeature.configured(cfg) -> configured(cfg, BiomeTags.IS_OVERWORLD)
        for (stmt in cu.findAll(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).toList()) {
            if (stmt.findCompilationUnit().isEmpty) continue
            val expr = stmt.expression
            if (expr is MethodCallExpr) {
                val txt = expr.toString()
                if ((expr.nameAsString == "addStructureStart" && expr.arguments.size == 1) ||
                    (".structureSettings()" in txt && ".structureConfig()" in txt) ||
                    "STRUCTURES_REGISTRY.put" in txt ||
                    "NAME_STRUCTURE_BIMAP.put" in txt ||
                    "StructureFeature.STEP.put" in txt ||
                    "Structure.field_236385_u_.put" in txt
                ) {
                    stmt.remove()
                    changed = true
                }
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java).toList().asReversed()) {
            if (call.findCompilationUnit().isEmpty) continue
            val sc = call.scope.orElse(null)
            val scOwner = if (sc != null) exprOwnerOf(sc) else enclosingClassOf(call)
            val scAnc = scOwner?.let(targetAncestorsOf).orEmpty()
            when {
                // StructureFeature.configured(cfg) -> configured(cfg, Tags.Biomes.IS_OVERWORLD)
                call.nameAsString in setOf("configured", "withConfiguration") && call.arguments.size == 1 &&
                    ("net.minecraft.world.level.levelgen.feature.StructureFeature" in scAnc ||
                        (sc is NameExpr && call.findAncestor(MethodDeclaration::class.java).map { md ->
                            md.typeParameters.any { tp -> tp.typeBound.any { b -> b.nameAsString.substringBefore('<') in setOf("Structure", "StructureFeature") } }
                        }.orElse(false))) -> {
                    call.setName("configured")
                    call.addArgument(StaticJavaParser.parseExpression("Tags.Biomes.IS_OVERWORLD"))
                    addImports += "net.minecraftforge.common.Tags"
                    changed = true
                }
                // LivingEntity.causeFallDamage(dist, mult) -> causeFallDamage(dist, mult, DamageSource.FALL)
                call.nameAsString == "causeFallDamage" && call.arguments.size == 2 &&
                    "net.minecraft.world.entity.Entity" in scAnc &&
                    sc !is SuperExpr && sc !is ThisExpr -> {
                    call.addArgument(StaticJavaParser.parseExpression("DamageSource.FALL"))
                    addImports += "net.minecraft.world.damagesource.DamageSource"
                    changed = true
                }
                // Self-getters this.getEntity() / this.getBlock()
                call.nameAsString == "getEntity" && call.arguments.isEmpty() &&
                    "net.minecraft.world.entity.Entity" in scAnc -> {
                    call.replace(sc?.clone() ?: ThisExpr())
                    changed = true
                }
                call.nameAsString == "getBlock" && call.arguments.isEmpty() &&
                    "net.minecraft.world.level.block.Block" in scAnc -> {
                    call.replace(sc?.clone() ?: ThisExpr())
                    changed = true
                }
                // Mth.sqrt(double) -> Mth.sqrt((float) ...)
                call.nameAsString in setOf("sqrt", "func_76133_a") && call.arguments.size == 1 &&
                    (scOwner == "net.minecraft.util.Mth" || scOwner == "net.minecraft.util.math.MathHelper" ||
                        sc?.toString() in setOf("Mth", "MathHelper")) -> {
                    val arg0 = call.getArgument(0)
                    val alreadyFloatCast = arg0 is com.github.javaparser.ast.expr.CastExpr && arg0.type.asString() == "float"
                    val resolvedDouble = runCatching {
                        val rt = arg0.calculateResolvedType()
                        rt.describe() == "double" || rt.describe() == "java.lang.Double"
                    }.getOrDefault(false)
                    val doubleNamesInScope: Set<String> = if (!alreadyFloatCast && !resolvedDouble) {
                        val md = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                        val td = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        buildSet {
                            md?.parameters?.filter { it.typeAsString in setOf("double", "Double") }?.forEach { add(it.nameAsString) }
                            md?.findAll(VariableDeclarator::class.java)?.filter { it.typeAsString in setOf("double", "Double") }?.forEach { add(it.nameAsString) }
                            td?.fields?.filter { it.commonType.asString() in setOf("double", "Double") }?.forEach { f ->
                                f.variables.forEach { add(it.nameAsString) }
                            }
                        }
                    } else emptySet()
                    val syntacticDouble = !alreadyFloatCast && (
                        arg0 is com.github.javaparser.ast.expr.DoubleLiteralExpr && !arg0.value.endsWith("f", ignoreCase = true) ||
                            arg0.findAll(com.github.javaparser.ast.expr.DoubleLiteralExpr::class.java).any { !it.value.endsWith("f", ignoreCase = true) } ||
                            arg0.findAll(NameExpr::class.java).any { it.nameAsString in doubleNamesInScope } ||
                            arg0.findAll(MethodCallExpr::class.java).any { m ->
                                m !== call && (
                                    m.nameAsString in setOf("pow", "nextDouble", "getX", "getY", "getZ", "lengthSqr", "distanceToSqr", "dot", "sin", "cos") ||
                                        (m.nameAsString == "sqrt" && m.scope.map { it.toString() == "Math" }.orElse(false))
                                    )
                            }
                        )
                    if (!alreadyFloatCast && (resolvedDouble || syntacticDouble)) {
                        val wrapped = if (arg0 is BinaryExpr) com.github.javaparser.ast.expr.EnclosedExpr(arg0.clone()) else arg0.clone()
                        call.setArgument(0, com.github.javaparser.ast.expr.CastExpr(PrimitiveType.floatType(), wrapped))
                        changed = true
                    }
                }
                // Entity.hasPassenger(Class) -> getPassengers().stream().anyMatch(...)
                call.nameAsString in setOf("hasPassenger", "func_184202_aF") && call.arguments.size == 1 &&
                    "net.minecraft.world.entity.Entity" in scAnc -> {
                    val arg0 = call.getArgument(0)
                    val isClsArg = arg0 is com.github.javaparser.ast.expr.ClassExpr || exprOwnerOf(arg0) == "java.lang.Class"
                    if (isClsArg && sc != null) {
                        val repl = StaticJavaParser.parseExpression<Expression>("${sc}.getPassengers().stream().anyMatch(mpPassenger -> ${arg0}.isInstance(mpPassenger))")
                        call.replace(repl)
                        changed = true
                    }
                }
                // Vec3i.closerThan(Position, double) -> closerToCenterThan(Position, double)
                call.nameAsString in setOf("closerThan", "withinDistance", "func_218141_a") && call.arguments.size == 2 &&
                    "net.minecraft.core.Vec3i" in scAnc -> {
                    val a0Owner = exprOwnerOf(call.getArgument(0))
                    val a0Anc = a0Owner?.let(targetAncestorsOf).orEmpty()
                    if ("net.minecraft.core.Position" in a0Anc || "net.minecraft.world.phys.Vec3" in a0Anc) {
                        call.setName("closerToCenterThan")
                        changed = true
                    }
                }
                // Item/Block.isIn(Tag) / .is(TagKey) -> ItemStack.is(tag) or .builtInRegistryHolder().is(tag)
                call.nameAsString in setOf("is", "isIn", "func_206844_a") && call.arguments.size == 1 && sc != null &&
                    ("net.minecraft.world.item.Item" in scAnc || "net.minecraft.world.level.block.Block" in scAnc) -> {
                    val tagArg = call.getArgument(0).clone()
                    if (sc is MethodCallExpr && sc.nameAsString == "getItem" && sc.arguments.isEmpty() && sc.scope.isPresent) {
                        val stackExpr = sc.scope.get()
                        val stackAnc = exprOwnerOf(stackExpr)?.let(targetAncestorsOf).orEmpty()
                        if ("net.minecraft.world.item.ItemStack" in stackAnc || "ItemStack" in stackExpr.toString()) {
                            call.replace(MethodCallExpr(stackExpr.clone(), "is", NodeList(tagArg)))
                            changed = true
                            continue
                        }
                    }
                    if (!(sc is MethodCallExpr && sc.nameAsString == "builtInRegistryHolder")) {
                        val holderCall = MethodCallExpr(null, "builtInRegistryHolder")
                        call.setName("is")
                        call.setScope(holderCall)
                        holderCall.setScope(sc)
                        changed = true
                    }
                }
                // External BlockEntity.load(state, tag) / BlockEntity.save(tag) / write(tag)
                call.nameAsString == "load" && call.arguments.size == 2 &&
                    "net.minecraft.world.level.block.entity.BlockEntity" in scAnc -> {
                    call.arguments.removeAt(0)
                    changed = true
                }
                call.nameAsString in setOf("save", "write") && call.arguments.size == 1 && sc != null && sc !is SuperExpr &&
                    "net.minecraft.world.level.block.entity.BlockEntity" in scAnc -> {
                    val tagArg = call.getArgument(0)
                    if (tagArg is ObjectCreationExpr && tagArg.arguments.isEmpty()) {
                        call.replace(MethodCallExpr(sc.clone(), "saveWithoutMetadata"))
                    } else {
                        call.replace(StaticJavaParser.parseExpression("${tagArg}.merge(${sc}.saveWithoutMetadata())"))
                    }
                    changed = true
                }
                // TextureManager.bindTexture(loc) -> RenderSystem.setShaderTexture(0, loc)
                call.nameAsString in setOf("bindTexture", "bind") && call.arguments.size == 1 && sc != null &&
                    ("net.minecraft.client.renderer.texture.TextureManager" in scAnc || "getTextureManager()" in sc.toString()) -> {
                    val locArg = call.getArgument(0).clone()
                    call.replace(StaticJavaParser.parseExpression<Expression>("RenderSystem.setShaderTexture(0, $locArg)"))
                    addImports += "com.mojang.blaze3d.systems.RenderSystem"
                    changed = true
                }
                // BufferBuilder.begin(int glMode, VertexFormat fmt) -> RenderSystem.setShader(...) + begin(VertexFormat.Mode, fmt)
                call.nameAsString == "begin" && call.arguments.size == 2 && sc != null &&
                    ("com.mojang.blaze3d.vertex.BufferBuilder" in scAnc || "getBuilder()" in sc.toString()) -> {
                    val modeArg = call.getArgument(0)
                    val modeName = when (modeArg.toString().trim().substringAfterLast('.')) {
                        "7", "GL_QUADS" -> "QUADS"
                        "4", "GL_TRIANGLES" -> "TRIANGLES"
                        "5", "GL_TRIANGLE_STRIP" -> "TRIANGLE_STRIP"
                        "6", "GL_TRIANGLE_FAN" -> "TRIANGLE_FAN"
                        "1", "GL_LINES" -> "LINES"
                        "3", "GL_LINE_STRIP" -> "LINE_STRIP"
                        else -> null
                    }
                    if (modeName != null) {
                        val fmtArg = call.getArgument(1)
                        val shaderGetter = shaderGetterForVertexFormat(fmtArg)
                        call.setArgument(0, StaticJavaParser.parseExpression("VertexFormat.Mode.$modeName"))
                        addImports += "com.mojang.blaze3d.vertex.VertexFormat"
                        var curNode: com.github.javaparser.ast.Node? = call
                        var stmtInBlock: com.github.javaparser.ast.stmt.Statement? = null
                        var parentBlock: BlockStmt? = null
                        while (curNode != null) {
                            val p = curNode.parentNode.orElse(null)
                            if (curNode is com.github.javaparser.ast.stmt.Statement && p is BlockStmt) {
                                stmtInBlock = curNode
                                parentBlock = p
                                break
                            }
                            curNode = p
                        }
                        if (stmtInBlock != null && parentBlock != null) {
                            val idx = parentBlock.statements.indexOf(stmtInBlock)
                            val prevText = if (idx > 0) parentBlock.statements[idx - 1].toString() else ""
                            if ("RenderSystem.setShader(" !in prevText) {
                                parentBlock.statements.add(idx, StaticJavaParser.parseStatement("RenderSystem.setShader(GameRenderer::$shaderGetter);"))
                                addImports += "com.mojang.blaze3d.systems.RenderSystem"
                                addImports += "net.minecraft.client.renderer.GameRenderer"
                            }
                        }
                        changed = true
                    }
                }
                // RenderBlockOverlayEvent.getMatrixStack() -> getPoseStack()
                call.nameAsString == "getMatrixStack" && call.arguments.isEmpty() && sc != null &&
                    "net.minecraftforge.client.event.RenderBlockOverlayEvent" in scAnc -> {
                    call.setName("getPoseStack")
                    changed = true
                }
                // BlockState.hasTileEntity() -> hasBlockEntity()
                call.nameAsString == "hasTileEntity" && call.arguments.isEmpty() && sc != null &&
                    "net.minecraft.world.level.block.state.BlockBehaviour\$BlockStateBase" in scAnc -> {
                    call.setName("hasBlockEntity")
                    changed = true
                }
                // Redundant FluidState.getFluidState() -> receiver
                call.nameAsString == "getFluidState" && call.arguments.isEmpty() && sc != null &&
                    ("net.minecraft.world.level.material.FluidState" in scAnc ||
                        (sc is MethodCallExpr && sc.nameAsString == "getFluidState" && sc.arguments.size == 1)) -> {
                    call.replace(sc.clone())
                    changed = true
                }
                // WorldGenLevel.startsForFeature / func_241827_a(secPos, sf) -> structureFeatureManager().startsForFeature(...)
                call.nameAsString in setOf("func_241827_a", "startsForFeature") && call.arguments.size == 2 && sc != null &&
                    "net.minecraft.world.level.WorldGenLevel" in scAnc -> {
                    val secPos = call.getArgument(0).clone()
                    val sf = call.getArgument(1).clone()
                    call.replace(
                        StaticJavaParser.parseExpression<Expression>(
                            "($sc instanceof WorldGenRegion ? $sc.getLevel().structureFeatureManager().forWorldGenRegion((WorldGenRegion) $sc) : $sc.getLevel().structureFeatureManager()).startsForFeature($secPos, mpCsf -> mpCsf.feature == $sf).stream()"
                        )
                    )
                    addImports += "net.minecraft.server.level.WorldGenRegion"
                    changed = true
                }
                // Biome.getGenerationSettings().getSurfaceBuilderConfig().getTop()/getUnder() -> default grass/dirt state
                call.nameAsString in setOf("getTop", "getTopMaterial", "getUnder", "getUnderMaterial") && call.arguments.isEmpty() &&
                    sc is MethodCallExpr && sc.nameAsString in setOf("getSurfaceBuilderConfig", "func_242440_e") -> {
                    val fallbackBlk = if (call.nameAsString.startsWith("getUnder")) "DIRT" else "GRASS_BLOCK"
                    call.replace(StaticJavaParser.parseExpression<Expression>("Blocks.$fallbackBlk.defaultBlockState()"))
                    addImports += "net.minecraft.world.level.block.Blocks"
                    changed = true
                }
                // RandomPos.getAboveLandPos / getAirPos / getLandPos
                call.nameAsString in setOf("getAboveLandPos", "func_226338_a_") && call.arguments.size == 7 -> {
                    val a = call.arguments
                    val v = if (a[3] is BinaryExpr || a[3] is MethodCallExpr) "(${a[3]})" else "${a[3]}"
                    call.replace(StaticJavaParser.parseExpression("HoverRandomPos.getPos(${a[0]}, ${a[1]}, ${a[2]}, $v.x, $v.z, ${a[4]}, ${a[5]}, ${a[6]})"))
                    addImports += "net.minecraft.world.entity.ai.util.HoverRandomPos"
                    changed = true
                }
                call.nameAsString in setOf("getAirPos", "func_226340_b_") && call.arguments.size == 6 -> {
                    val a = call.arguments
                    val v = if (a[4] is BinaryExpr || a[4] is MethodCallExpr) "(${a[4]})" else "${a[4]}"
                    call.replace(StaticJavaParser.parseExpression("AirAndWaterRandomPos.getPos(${a[0]}, ${a[1]}, ${a[2]}, ${a[3]}, $v.x, $v.z, ${a[5]})"))
                    addImports += "net.minecraft.world.entity.ai.util.AirAndWaterRandomPos"
                    changed = true
                }
                call.nameAsString in setOf("getLandPos", "func_191377_b") && call.arguments.size == 3 &&
                    sc?.toString() in setOf("RandomPos", "RandomPositionGenerator") -> {
                    val a = call.arguments
                    call.replace(StaticJavaParser.parseExpression("LandRandomPos.getPos(${a[0]}, ${a[1]}, ${a[2]})"))
                    addImports += "net.minecraft.world.entity.ai.util.LandRandomPos"
                    changed = true
                }
                // List<Entity> x = level.getEntitiesOfClass(SubEntity.class, ...) -> new java.util.ArrayList<>(...)
                call.nameAsString == "getEntitiesOfClass" && call.arguments.size >= 2 -> {
                    val clsArg = call.getArgument(0) as? com.github.javaparser.ast.expr.ClassExpr
                    if (clsArg != null && clsArg.type.asString() != "Entity") {
                        val parent = call.parentNode.orElse(null)
                        val lhsType = when (parent) {
                            is VariableDeclarator -> parent.type.asString()
                            is com.github.javaparser.ast.stmt.ReturnStmt -> parent.findAncestor(MethodDeclaration::class.java).orElse(null)?.type?.asString()
                            else -> null
                        }
                        if (lhsType == "List<Entity>" || lhsType == "java.util.List<Entity>") {
                            call.replace(StaticJavaParser.parseExpression("new java.util.ArrayList<>(${call})"))
                            changed = true
                        }
                    }
                }
                // Tag collection lookups: EntityTypeTags/BlockTags/ItemTags/FluidTags.getAllTags().getTag(rl) -> TagKey.create(...)
                call.nameAsString in setOf("getTag", "getTagOrEmpty", "get") && call.arguments.size == 1 &&
                    sc is MethodCallExpr && sc.nameAsString in setOf("getAllTags", "getCollection", "getOrCreateTag") && sc.arguments.isEmpty() -> {
                    val regName = when (sc.scope.map { it.toString() }.orElse("")) {
                        "EntityTypeTags" -> "ENTITY_TYPE_REGISTRY"
                        "BlockTags" -> "BLOCK_REGISTRY"
                        "ItemTags" -> "ITEM_REGISTRY"
                        "FluidTags" -> "FLUID_REGISTRY"
                        else -> null
                    }
                    if (regName != null) {
                        val rlArg = call.getArgument(0)
                        call.replace(StaticJavaParser.parseExpression<Expression>("TagKey.create(Registry.$regName, $rlArg)"))
                        addImports += "net.minecraft.tags.TagKey"
                        addImports += "net.minecraft.core.Registry"
                        changed = true
                    }
                }
                // ClientRegistry.bindTileEntityRenderer -> BlockEntityRenderers.register
                call.nameAsString == "bindTileEntityRenderer" && call.arguments.size == 2 &&
                    sc?.toString() in setOf("ClientRegistry", "net.minecraftforge.client.ClientRegistry") -> {
                    val a0 = call.getArgument(0)
                    val a1 = call.getArgument(1)
                    call.replace(StaticJavaParser.parseExpression<Expression>("BlockEntityRenderers.register($a0, $a1)"))
                    addImports += "net.minecraft.client.renderer.blockentity.BlockEntityRenderers"
                    changed = true
                }
                // ItemProperties.register(item, id, 3-arg lambda) -> 4-arg lambda
                call.nameAsString in setOf("register", "registerProperty") && call.arguments.size == 3 &&
                    sc?.toString() in setOf("ItemProperties", "ItemModelsProperties") -> {
                    val lam = call.getArgument(2)
                    if (lam is LambdaExpr && lam.parameters.size == 3) {
                        lam.addParameter(Parameter(com.github.javaparser.ast.type.UnknownType(), "mpSeed"))
                        changed = true
                    }
                }
                // Item.Properties.setISTER(...) -> strip .setISTER(...)
                call.nameAsString == "setISTER" && call.arguments.size == 1 && sc != null -> {
                    val isProps = scOwner in setOf("net.minecraft.world.item.Item\$Properties", "net.minecraft.world.item.Item.Properties", "Item.Properties") ||
                        "Properties" in (call.findAncestor(MethodDeclaration::class.java).orElse(null)?.parameters?.firstOrNull()?.typeAsString ?: "")
                    if (isProps) {
                        call.replace(sc.clone())
                        changed = true
                    }
                }
                // AbstractFish.checkFishSpawnRules -> WaterAnimal.checkSurfaceWaterAnimalSpawnRules
                call.nameAsString in setOf("checkFishSpawnRules", "func_223363_b") && call.arguments.size == 5 &&
                    (sc == null || sc.toString() in setOf("AbstractFish", "AbstractFishEntity") || "net.minecraft.world.entity.animal.AbstractFish" in scAnc) -> {
                    val a = call.arguments
                    call.replace(StaticJavaParser.parseExpression<Expression>("WaterAnimal.checkSurfaceWaterAnimalSpawnRules(${a[0]}, ${a[1]}, ${a[2]}, ${a[3]}, ${a[4]})"))
                    addImports += "net.minecraft.world.entity.animal.WaterAnimal"
                    changed = true
                }
                // WeightedRandom.getRandomItem -> Optional.orElse(null)
                call.nameAsString in setOf("getRandomItem", "func_180166_a") && call.arguments.size in setOf(1, 2) &&
                    sc?.toString() in setOf("WeightedRandom", "net.minecraft.util.random.WeightedRandom") -> {
                    val parent = call.parentNode.orElse(null)
                    val alreadyUnwrapped = parent is MethodCallExpr && parent.scope.orElse(null) === call &&
                        parent.nameAsString in setOf("orElse", "orElseThrow", "orElseGet", "get", "isPresent", "ifPresent", "map", "flatMap")
                    val needsUnwrap = !alreadyUnwrapped && when (parent) {
                        is com.github.javaparser.ast.expr.CastExpr -> true
                        is VariableDeclarator -> !parent.typeAsString.startsWith("Optional")
                        is AssignExpr -> true
                        is FieldAccessExpr -> parent.scope === call
                        is MethodCallExpr -> parent.scope.orElse(null) === call
                        is ReturnStmt -> parent.findAncestor(MethodDeclaration::class.java).map { !it.typeAsString.startsWith("Optional") }.orElse(false)
                        else -> false
                    }
                    if (needsUnwrap) {
                        call.replace(MethodCallExpr(call.clone(), "orElse", NodeList<Expression>(com.github.javaparser.ast.expr.NullLiteralExpr())))
                        changed = true
                    }
                }
                // Particle.setBaseAirFriction(x) -> this.friction = x
                call.nameAsString in setOf("setBaseAirFriction", "func_239175_a_") && call.arguments.size == 1 &&
                    "net.minecraft.client.particle.Particle" in enclosingClassOf(call)?.let(targetAncestorsOf).orEmpty() -> {
                    val arg0 = call.getArgument(0).clone()
                    call.replace(AssignExpr(FieldAccessExpr(ThisExpr(), "friction"), arg0, AssignExpr.Operator.ASSIGN))
                    changed = true
                }
                // Item.getToolTypes(stack).stream().anyMatch(e -> state.isToolEffective(e)) -> this.isCorrectToolForDrops(stack, state)
                call.nameAsString == "anyMatch" && call.arguments.size == 1 &&
                    sc is MethodCallExpr && sc.nameAsString == "stream" && sc.arguments.isEmpty() && sc.scope.isPresent &&
                    "net.minecraft.world.item.Item" in enclosingClassOf(call)?.let(targetAncestorsOf).orEmpty() -> {
                    val inner = sc.scope.get() as? MethodCallExpr
                    val lam = call.getArgument(0) as? LambdaExpr
                    val effCall = lam?.findAll(MethodCallExpr::class.java)?.firstOrNull {
                        it.nameAsString == "isToolEffective" && it.arguments.size == 1 && it.scope.isPresent
                    }
                    if (inner != null && inner.nameAsString == "getToolTypes" && inner.arguments.size == 1 && effCall != null) {
                        val stackExpr = inner.getArgument(0)
                        val stateExpr = effCall.scope.get()
                        call.replace(StaticJavaParser.parseExpression<Expression>("this.isCorrectToolForDrops($stackExpr, $stateExpr)"))
                        changed = true
                    }
                }
                // BlockState.canBeReplacedByLeaves(level, pos) -> (state.isAir() || state.is(BlockTags.LEAVES))
                call.nameAsString in setOf("canBeReplacedByLeaves", "func_235723_a_") && call.arguments.size == 2 && sc != null &&
                    "net.minecraft.world.level.block.state.BlockBehaviour\$BlockStateBase" in scAnc -> {
                    call.replace(StaticJavaParser.parseExpression<Expression>("(${sc}.isAir() || ${sc}.is(BlockTags.LEAVES))"))
                    addImports += "net.minecraft.tags.BlockTags"
                    changed = true
                }
                // LevelReader.getBiomeName(pos) -> getBiome(pos).unwrapKey()
                call.nameAsString in setOf("getBiomeName", "func_242406_i") && call.arguments.size == 1 && sc != null -> {
                    if ("net.minecraft.world.level.LevelReader" in scAnc || "net.minecraft.world.level.LevelAccessor" in scAnc ||
                        sc.toString().let { it.endsWith("level") || it.endsWith("world") || it.startsWith("p_") }
                    ) {
                        val posArg = call.getArgument(0).clone()
                        call.replace(MethodCallExpr(MethodCallExpr(sc.clone(), "getBiome", NodeList<Expression>(posArg)), "unwrapKey"))
                        changed = true
                    }
                }
            }
        }

        if (applyBiomeChunkWailaAndTagRewrites(cu, rootSupportPkg, neededSupports, addImports)) {
            changed = true
        }

        return changed
    }

    private fun applyBiomeChunkWailaAndTagRewrites(
        cu: CompilationUnit,
        rootSupportPkg: String,
        neededSupports: MutableSet<String>,
        addImports: MutableSet<String>,
    ): Boolean {
        var changed = false

        // (O1) 1.16.5 Biome Layer & Area framework -> zero-reflection BiomeLayerSupport
        val layerTypeNames = setOf(
            "IArea", "IAreaFactory", "INoiseRandom", "IExtendedNoiseRandom", "LazyArea", "LazyAreaLayerContext",
            "Layer", "IDimOffset0Transformer", "IDimOffset1Transformer", "IAreaTransformer0", "IAreaTransformer1",
            "IAreaTransformer2", "IC0Transformer", "IC1Transformer", "ICastleTransformer", "IBishopTransformer",
            "ILayerRepeatable", "IslandLayer", "ZoomLayer", "SmoothLayer", "EdgeLayer", "StartRiverLayer",
            "HillsLayer", "EdgeBiomeLayer", "LayerUtil",
        )
        val hasLayerUsage = cu.imports.any {
            val n = it.nameAsString
            n.startsWith("net.minecraft.world.gen.layer.") ||
                n.startsWith("net.minecraft.world.gen.area.") ||
                n in setOf(
                    "net.minecraft.world.gen.INoiseRandom",
                    "net.minecraft.world.gen.IExtendedNoiseRandom",
                    "net.minecraft.world.gen.LazyAreaLayerContext",
                    "net.minecraft.world.level.newbiome.context.Context",
                )
        } || cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString in layerTypeNames }
        if (hasLayerUsage && rootSupportPkg.isNotEmpty()) {
            neededSupports += "BiomeLayerSupport"
            val supportFqn = "$rootSupportPkg.BiomeLayerSupport"
            if (cu.imports.none { it.isStatic && it.isAsterisk && it.nameAsString == supportFqn }) {
                cu.addImport(supportFqn, true, true)
                changed = true
            }
            if (cu.imports.removeIf {
                    val n = it.nameAsString
                    n.startsWith("net.minecraft.world.gen.layer") ||
                        n.startsWith("net.minecraft.world.gen.area") ||
                        n in setOf(
                            "net.minecraft.world.gen.INoiseRandom",
                            "net.minecraft.world.gen.IExtendedNoiseRandom",
                            "net.minecraft.world.gen.LazyAreaLayerContext",
                        )
                }
            ) {
                changed = true
            }
        }

        // (O2) 1.16.5 SurfaceBuilder -> SurfaceBuilderSupport, ConfiguredSurfaceBuilder registration, & Biome builder cleanup
        val surfaceTypeNames = setOf("SurfaceBuilder", "ConfiguredSurfaceBuilder", "SurfaceBuilderConfig", "ISurfaceBuilderConfig")
        val hasSurfaceUsage = cu.imports.any { it.nameAsString.startsWith("net.minecraft.world.gen.surfacebuilders") } ||
            cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString in surfaceTypeNames }
        if (hasSurfaceUsage && rootSupportPkg.isNotEmpty()) {
            neededSupports += "SurfaceBuilderSupport"
            val supportFqn = "$rootSupportPkg.SurfaceBuilderSupport"
            if (cu.imports.none { it.isStatic && it.isAsterisk && it.nameAsString == supportFqn }) {
                cu.addImport(supportFqn, true, true)
                changed = true
            }
            if (cu.imports.removeIf { it.nameAsString.startsWith("net.minecraft.world.gen.surfacebuilders") }) {
                changed = true
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "register" && call.arguments.size == 3 &&
                "CONFIGURED_SURFACE_BUILDER" in call.getArgument(0).toString()
            ) {
                val csbExpr = call.getArgument(2).clone()
                val parent = call.parentNode.orElse(null)
                if (parent is ExpressionStmt) {
                    parent.remove()
                } else {
                    call.replace(csbExpr)
                }
                changed = true
            }
        }
        if (cu.imports.any { it.nameAsString.endsWith(".WorldGenRegistries") || it.nameAsString.endsWith(".BuiltinRegistries") } &&
            cu.findAll(NameExpr::class.java).none { it.nameAsString in setOf("WorldGenRegistries", "BuiltinRegistries") } &&
            cu.findAll(FieldAccessExpr::class.java).none { "WorldGenRegistries" in it.toString() || "BuiltinRegistries" in it.toString() }
        ) {
            cu.imports.removeIf { it.nameAsString.endsWith(".WorldGenRegistries") || it.nameAsString.endsWith(".BuiltinRegistries") }
        }

        // (O2b) 1.16.5 DimensionStructuresSettings -> StructureSettingsSupport
        val hasStructureSettingsUsage = cu.imports.any { it.nameAsString.endsWith(".DimensionStructuresSettings") } ||
            cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "DimensionStructuresSettings" }
        if (hasStructureSettingsUsage && rootSupportPkg.isNotEmpty()) {
            neededSupports += "StructureSettingsSupport"
            val supportFqn = "$rootSupportPkg.StructureSettingsSupport"
            if (cu.imports.none { it.isStatic && it.isAsterisk && it.nameAsString == supportFqn }) {
                cu.addImport(supportFqn, true, true)
                changed = true
            }
            if (cu.imports.removeIf { it.nameAsString.endsWith(".DimensionStructuresSettings") }) {
                changed = true
            }
        }
        val stripBiomeBuilderMethods = setOf(
            "withSurfaceBuilder", "surfaceBuilder", "depth", "scale",
            "isValidSpawnBiomeForPlayer", "setPlayerCanSpawn", "withStructure", "addStructureStart",
            "func_242456_c", "func_242458_d",
        )
        for (call in cu.findAll(MethodCallExpr::class.java).reversed()) {
            if (call.findCompilationUnit().isEmpty) continue
            val name = call.nameAsString
            when {
                name in stripBiomeBuilderMethods && call.scope.isPresent -> {
                    val parent = call.parentNode.orElse(null)
                    if (parent is ExpressionStmt) {
                        parent.remove()
                    } else {
                        call.replace(call.scope.get().clone())
                    }
                    changed = true
                }
                name == "copy" && call.arguments.isEmpty() && call.scope.isPresent -> {
                    val scStr = call.scope.get().toString()
                    if ("MobSpawnInfo" in scStr || "MobSpawnSettings" in scStr) {
                        call.setName("build")
                        changed = true
                    }
                }
                name in setOf("withFeature", "addFeature") && call.arguments.size == 2 -> {
                    call.setName("addFeature")
                    val feat = call.getArgument(1)
                    val fs = feat.toString()
                    if (!fs.startsWith("Holder.direct(") && !fs.startsWith("PlacementUtils.inlinePlaced(")) {
                        call.setArgument(1, StaticJavaParser.parseExpression("PlacementUtils.inlinePlaced(Holder.direct($fs))"))
                        addImports += "net.minecraft.core.Holder"
                        addImports += "net.minecraft.data.worldgen.placement.PlacementUtils"
                    }
                    changed = true
                }
                name in setOf("withCarver", "addCarver") && call.arguments.size == 2 -> {
                    call.setName("addCarver")
                    val carver = call.getArgument(1)
                    if (!carver.toString().startsWith("Holder.direct(")) {
                        call.setArgument(1, StaticJavaParser.parseExpression("Holder.direct($carver)"))
                        addImports += "net.minecraft.core.Holder"
                    }
                    changed = true
                }
            }
        }

        // (O3) Custom BiomeProvider/BiomeSource -> 1.18.2 Holder<Biome> BiomeSource + RegistryOps.retrieveRegistry
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            val scStr = call.scope.map { it.toString() }.orElse("")
            if (scStr == "RegistryLookupCodec" && call.nameAsString in setOf("getLookUpCodec", "create") && call.arguments.size == 1) {
                call.replace(StaticJavaParser.parseExpression("RegistryOps.retrieveRegistry(${call.getArgument(0)})"))
                addImports += "net.minecraft.resources.RegistryOps"
                changed = true
            }
        }
        cu.imports.removeIf { it.nameAsString.endsWith(".RegistryLookupCodec") }

        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val isBiomeSource = cls.extendedTypes.any { it.nameAsString in setOf("BiomeProvider", "BiomeSource") }
            if (!isBiomeSource) continue
            val regField = cls.fields.firstNotNullOfOrNull { fd ->
                fd.variables.firstOrNull { v ->
                    val ts = v.typeAsString.replace(" ", "")
                    ts.startsWith("Registry<") && "Biome" in ts
                }?.nameAsString
            } ?: "lookupRegistry"

            for (ctor in cls.constructors) {
                val superStmt = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                if (!superStmt.isThis) {
                    for (mref in superStmt.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java)) {
                        if (mref.identifier in setOf("getOrThrow", "get", "getValueForKey")) {
                            mref.setIdentifier("getOrCreateHolder")
                            changed = true
                        }
                    }
                }
            }

            for (m in cls.methods) {
                if (m.nameAsString == "getNoiseBiome" && m.parameters.size == 3) {
                    m.setType(StaticJavaParser.parseType("Holder<Biome>"))
                    m.addParameter(Parameter(StaticJavaParser.parseType("Climate.Sampler"), "sampler"))
                    addImports += "net.minecraft.core.Holder"
                    addImports += "net.minecraft.world.level.biome.Climate"
                    addImports += "net.minecraft.world.level.biome.Biomes"

                    for (call in m.findAll(MethodCallExpr::class.java).toList()) {
                        val sc = call.scope.map { it.toString() }.orElse("")
                        if (call.nameAsString == "getKeyFromID" && sc in setOf("BiomeRegistry", "Biomes")) {
                            call.replace(StaticJavaParser.parseExpression("Biomes.THE_VOID"))
                        }
                    }
                    var tmpIdx = 0
                    for (ret in m.findAll(ReturnStmt::class.java).toList()) {
                        val expr = ret.expression.orElse(null) ?: continue
                        val es = expr.toString().trim()
                        if ("getOrCreateHolder" in es || "Holder.direct" in es || "::getHolder" in es) continue
                        if (es in setOf("BiomeRegistry.THE_VOID", "Biomes.THE_VOID")) {
                            ret.setExpression(StaticJavaParser.parseExpression("this.$regField.getOrCreateHolder(Biomes.THE_VOID)"))
                        } else if (expr is NameExpr) {
                            ret.setExpression(
                                StaticJavaParser.parseExpression(
                                    "this.$regField.getResourceKey($es).flatMap(this.$regField::getHolder).orElse(Holder.direct($es))"
                                )
                            )
                        } else {
                            val v = "__resolvedBiome${tmpIdx++}"
                            val block = ret.findAncestor(BlockStmt::class.java).orElse(null)
                            if (block != null) {
                                val idx = block.statements.indexOf(ret)
                                if (idx >= 0) {
                                    block.addStatement(idx, StaticJavaParser.parseStatement("Biome $v = $es;"))
                                    ret.setExpression(
                                        StaticJavaParser.parseExpression(
                                            "this.$regField.getResourceKey($v).flatMap(this.$regField::getHolder).orElse(Holder.direct($v))"
                                        )
                                    )
                                }
                            }
                        }
                    }
                    changed = true
                }
            }
        }

        // (O4) Copied 1.16.5 NoiseChunkGenerator subclasses -> delegate to 1.18.2 NoiseBasedChunkGenerator
        val noiseMarkers = setOf("surfaceDepthNoise", "verticalNoiseGranularity", "horizontalNoiseGranularity", "generateSurface", "makeBedrock", "func_230352_b_")
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.extendedTypes.none { it.nameAsString == "ChunkGenerator" }) continue
            val hasCodecSettings = cls.fields.any { f ->
                f.variables.any { it.nameAsString == "CODEC" } &&
                    ("DimensionSettings" in f.toString() || "NoiseGeneratorSettings" in f.toString())
            }
            val hasCopiedNoise = cls.fields.any { f -> f.variables.any { it.nameAsString in noiseMarkers } } ||
                cls.methods.any { it.nameAsString in noiseMarkers }
            if (!hasCodecSettings || !hasCopiedNoise) continue

            val clsName = cls.nameAsString
            val codecText = cls.fields.firstOrNull { f -> f.variables.any { it.nameAsString == "CODEC" } }?.toString().orEmpty()
            val seedDefaultMatch = Regex("""Codec\.LONG\.fieldOf\("seed"\)\s*((?:\.orElseGet\([^)]+\)|\.orElse\([^)]+\))?)""").find(codecText)
            val seedDefault = seedDefaultMatch?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: ".orElse(0L)"

            cls.setExtendedTypes(NodeList(StaticJavaParser.parseClassOrInterfaceType("NoiseBasedChunkGenerator")))
            cls.fields.toList().forEach { it.remove() }
            cls.constructors.toList().forEach { it.remove() }
            cls.methods.toList().forEach { it.remove() }

            cls.addMember(
                StaticJavaParser.parseBodyDeclaration(
                    "public static final Codec<$clsName> CODEC = RecordCodecBuilder.create((c) -> " +
                        "ChunkGenerator.commonCodec(c).and(c.group(" +
                        "RegistryOps.retrieveRegistry(Registry.NOISE_REGISTRY).forGetter((chunkGenerator) -> chunkGenerator.noises), " +
                        "BiomeSource.CODEC.fieldOf(\"biome_source\").forGetter((chunkGenerator) -> chunkGenerator.biomeSource), " +
                        "Codec.LONG.fieldOf(\"seed\")$seedDefault.forGetter((chunkGenerator) -> chunkGenerator.seed), " +
                        "NoiseGeneratorSettings.CODEC.fieldOf(\"settings\").forGetter((chunkGenerator) -> chunkGenerator.settings)" +
                        ")).apply(c, c.stable($clsName::new)));"
                )
            )
            cls.addMember(StaticJavaParser.parseBodyDeclaration("private final Registry<NormalNoise.NoiseParameters> noises;"))
            cls.addMember(
                StaticJavaParser.parseBodyDeclaration(
                    "public $clsName(Registry<StructureSet> structureSets, Registry<NormalNoise.NoiseParameters> noises, BiomeSource biomeSource, long seed, Holder<NoiseGeneratorSettings> settings) {\n" +
                        "    super(structureSets, noises, biomeSource, seed, settings);\n" +
                        "    this.noises = noises;\n" +
                        "}"
                )
            )
            cls.addMember(
                StaticJavaParser.parseBodyDeclaration(
                    "@Override\nprotected Codec<? extends ChunkGenerator> codec() {\n    return CODEC;\n}"
                )
            )
            cls.addMember(
                StaticJavaParser.parseBodyDeclaration(
                    "@Override\npublic ChunkGenerator withSeed(long seed) {\n    return new $clsName(this.structureSets, this.noises, this.biomeSource.withSeed(seed), seed, this.settings);\n}"
                )
            )

            addImports += listOf(
                "net.minecraft.core.Holder",
                "net.minecraft.core.Registry",
                "net.minecraft.resources.RegistryOps",
                "net.minecraft.world.level.biome.BiomeSource",
                "net.minecraft.world.level.chunk.ChunkGenerator",
                "net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator",
                "net.minecraft.world.level.levelgen.NoiseGeneratorSettings",
                "net.minecraft.world.level.levelgen.structure.StructureSet",
                "net.minecraft.world.level.levelgen.synth.NormalNoise",
                "com.mojang.serialization.Codec",
                "com.mojang.serialization.codecs.RecordCodecBuilder",
            )
            val typesBodyText = cu.types.joinToString("\n") { it.toString() }
            cu.imports.removeIf { imp ->
                if (imp.isAsterisk) {
                    val pkg = imp.nameAsString
                    pkg.startsWith("net.minecraft.world.gen") ||
                        pkg.startsWith("net.minecraft.util.math") ||
                        pkg.startsWith("net.minecraft.world.chunk") ||
                        pkg.startsWith("it.unimi.dsi.")
                } else {
                    val simple = imp.nameAsString.substringAfterLast('.').substringAfterLast('$')
                    !Regex("""\b${Regex.escape(simple)}\b""").containsMatchIn(typesBodyText)
                }
            }
            changed = true
        }

        // (O5) TagCollectionManager / SerializationTags empty-tag size check -> Iterables.size(Registry.X.getTagOrEmpty(...))
        val tagGetterToRegistryAndTags = mapOf(
            "getItemTags" to ("Registry.ITEM" to "ItemTags"),
            "getItems" to ("Registry.ITEM" to "ItemTags"),
            "getBlockTags" to ("Registry.BLOCK" to "BlockTags"),
            "getBlocks" to ("Registry.BLOCK" to "BlockTags"),
            "getFluidTags" to ("Registry.FLUID" to "FluidTags"),
            "getFluids" to ("Registry.FLUID" to "FluidTags"),
            "getEntityTypeTags" to ("Registry.ENTITY_TYPE" to "EntityTypeTags"),
            "getEntityTypes" to ("Registry.ENTITY_TYPE" to "EntityTypeTags"),
        )
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString in setOf("size", "isEmpty") && call.arguments.isEmpty()) {
                val cText = call.toString()
                if ("TagCollectionManager" in cText || "SerializationTags" in cText) {
                    var getterMatch: Pair<String, String>? = null
                    var tagIdExpr: Expression? = null
                    var cur: Expression? = call.scope.orElse(null)
                    while (cur is MethodCallExpr) {
                        if (cur.nameAsString in setOf("getTagByID", "getTagOrEmpty", "getTag") && cur.arguments.size == 1) {
                            tagIdExpr = cur.getArgument(0).clone()
                        }
                        tagGetterToRegistryAndTags[cur.nameAsString]?.let { getterMatch = it }
                        cur = cur.scope.orElse(null)
                    }
                    if (getterMatch != null && tagIdExpr != null) {
                        val (regField, tagHelper) = getterMatch!!
                        val sizeExpr = "Iterables.size($regField.getTagOrEmpty($tagHelper.create($tagIdExpr)))"
                        val repl = if (call.nameAsString == "isEmpty") "$sizeExpr == 0" else sizeExpr
                        call.replace(StaticJavaParser.parseExpression<Expression>(repl))
                        addImports += "com.google.common.collect.Iterables"
                        addImports += "net.minecraft.core.Registry"
                        addImports += "net.minecraft.tags.$tagHelper"
                        changed = true
                    }
                }
            }
        }
        if (cu.findAll(NameExpr::class.java).none { it.nameAsString in setOf("TagCollectionManager", "SerializationTags") }) {
            if (cu.imports.removeIf { it.nameAsString.endsWith(".TagCollectionManager") || it.nameAsString.endsWith(".SerializationTags") }) {
                changed = true
            }
        }

        // (O6) Waila/Hwyla IComponentProvider -> Jade 1.18.2 (appendTooltip / getIcon)
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.implementedTypes.none { it.nameAsString == "IComponentProvider" }) continue
            val tooltipHelperNames = mutableSetOf<String>()
            for (m in cls.methods) {
                if (m.nameAsString == "appendBody" && m.parameters.size == 3) {
                    val tooltipParamName = m.getParameter(0).nameAsString
                    m.setName("appendTooltip")
                    m.getParameter(0).setType(StaticJavaParser.parseType("ITooltip"))
                    m.getParameter(1).setType(StaticJavaParser.parseType("BlockAccessor"))
                    m.getParameter(2).setType(StaticJavaParser.parseType("IPluginConfig"))
                    for (mc in m.findAll(MethodCallExpr::class.java)) {
                        if (mc.scope.isEmpty && mc.arguments.any { it.toString() == tooltipParamName }) {
                            tooltipHelperNames += mc.nameAsString
                        }
                    }
                    addImports += "mcp.mobius.waila.api.ITooltip"
                    addImports += "mcp.mobius.waila.api.BlockAccessor"
                    addImports += "mcp.mobius.waila.api.config.IPluginConfig"
                    changed = true
                } else if (m.nameAsString == "getStack" && m.parameters.size == 2) {
                    val accName = m.getParameter(0).nameAsString
                    m.setName("getIcon")
                    m.setType(StaticJavaParser.parseType("IElement"))
                    m.getParameter(0).setType(StaticJavaParser.parseType("BlockAccessor"))
                    m.getParameter(1).setType(StaticJavaParser.parseType("IPluginConfig"))
                    m.addParameter(Parameter(StaticJavaParser.parseType("IElement"), "currentIcon"))
                    for (ret in m.findAll(ReturnStmt::class.java).toList()) {
                        val expr = ret.expression.orElse(null) ?: continue
                        val es = expr.toString().trim()
                        if (es == "$accName.getStack()" || es == "$accName.getStack()") {
                            ret.setExpression(NameExpr("currentIcon"))
                        } else {
                            ret.setExpression(StaticJavaParser.parseExpression("ElementHelper.INSTANCE.item($es)"))
                        }
                    }
                    addImports += "mcp.mobius.waila.api.ui.IElement"
                    addImports += "mcp.mobius.waila.impl.ui.ElementHelper"
                    addImports += "mcp.mobius.waila.api.BlockAccessor"
                    addImports += "mcp.mobius.waila.api.config.IPluginConfig"
                    changed = true
                }
            }
            for (m in cls.methods) {
                if (m.nameAsString in tooltipHelperNames && m.parameters.isNotEmpty() &&
                    "List<" in m.getParameter(0).typeAsString
                ) {
                    m.getParameter(0).setType(StaticJavaParser.parseType("ITooltip"))
                    changed = true
                }
            }
            cu.imports.removeIf {
                it.nameAsString == "mcp.mobius.waila.api.IDataAccessor" ||
                    it.nameAsString == "mcp.mobius.waila.api.IPluginConfig"
            }
        }

        // (O7) Removed 1.16.5 net.minecraft.data.BiomeProvider datagen provider
        if (cu.imports.any { it.nameAsString == "net.minecraft.data.BiomeProvider" }) {
            for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
                if (stmt.findAll(ObjectCreationExpr::class.java).any { it.typeAsString == "BiomeProvider" }) {
                    stmt.remove()
                    changed = true
                }
            }
            cu.imports.removeIf { it.nameAsString == "net.minecraft.data.BiomeProvider" }
            changed = true
        }

        return changed
    }

    private fun applyBatch3EntityFurnaceScreenAndApiRewrites(
        cu: CompilationUnit,
        project: Path,
        sdkContext: Forge1165SdkContext,
        addImports: MutableSet<String>,
        targetAncestorsOf: (String) -> List<String>,
        exprOwnerOf: (Expression) -> String?,
        enclosingClassOf: (com.github.javaparser.ast.Node) -> String?,
        staticGetAttributesClasses: Set<String>,
        tileEntityClasses: Set<String> = emptySet(),
    ): Boolean {
        var changed = false
        val mappings = sdkContext.mappings
        val targetIndex = sdkContext.targetIndex
        val staticAttrSimpleNames = staticGetAttributesClasses.mapTo(HashSet()) { it.substringAfterLast('.').substringAfterLast('$') }

        fun recordPublicFieldAt(owner: String, mojName: String) {
            if (targetIndex == null) return
            val member = targetIndex.findField(owner, mojName) ?: return
            if (!member.isVisible) {
                val srg = mappings.srgField(member.owner, mojName, targetIndex) ?: return
                sdkContext.recordAtEntry(project, "public ${member.owner} $srg # $mojName")
            }
        }

        fun recordPublicMethodAt(owner: String, mojName: String, arity: Int) {
            if (targetIndex == null) return
            val member = targetIndex.findMethodByArity(owner, mojName, arity).firstOrNull() ?: return
            if (!member.isVisible) {
                val srg = mappings.srgMethod(member.owner, mojName, member.desc, targetIndex) ?: return
                sdkContext.recordAtEntry(project, "public ${member.owner} $srg${member.desc} # $mojName")
            }
        }

        // 1. Static getAttributes() on LivingEntity subclasses collides with instance LivingEntity.getAttributes()
        if (staticGetAttributesClasses.isNotEmpty()) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val fqn = enclosingClassOf(cls)
                if (fqn != null && fqn in staticGetAttributesClasses) {
                    for (m in cls.methods) {
                        if (m.isStatic && m.nameAsString == "getAttributes" && m.parameters.isEmpty()) {
                            m.setName("createAttributes")
                            changed = true
                        }
                    }
                }
            }
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString == "getAttributes" && call.arguments.isEmpty()) {
                    val sc = call.scope.orElse(null)
                    val targetFqn = if (sc == null) enclosingClassOf(call) else exprOwnerOf(sc)
                    val isStaticRef = (sc == null && call.findAncestor(MethodDeclaration::class.java).map { it.isStatic }.orElse(false)) ||
                        (sc is NameExpr && (sc.nameAsString in staticAttrSimpleNames || targetFqn in staticGetAttributesClasses)) ||
                        (targetFqn in staticGetAttributesClasses && sc is FieldAccessExpr)
                    if (isStaticRef && targetFqn in staticGetAttributesClasses) {
                        call.setName("createAttributes")
                        changed = true
                    }
                }
            }
            for (mref in cu.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).toList()) {
                if (mref.identifier == "getAttributes") {
                    val owner = exprOwnerOf(mref.scope)
                    if (owner in staticGetAttributesClasses || mref.scope.toString().substringAfterLast('.') in staticAttrSimpleNames) {
                        mref.setIdentifier("createAttributes")
                        changed = true
                    }
                }
            }
        }

        // 2. Class-hierarchy specific rewrites: AbstractContainerScreen, AbstractFurnaceBlockEntity, BlockEntity, Block
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val clsFqn = enclosingClassOf(cls)
            val clsAnc = clsFqn?.let(targetAncestorsOf).orEmpty()

            if ("net.minecraft.client.gui.screens.inventory.AbstractContainerScreen" in clsAnc) {
                for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.findCompilationUnit().isEmpty) continue
                    if (call.nameAsString in setOf("getDisplayName", "func_145748_c_") && call.arguments.isEmpty()) {
                        val scText = call.scope.map { it.toString() }.orElse("")
                        if (scText == "playerInventory" || scText == "this.playerInventory") {
                            call.replace(FieldAccessExpr(ThisExpr(), "playerInventoryTitle"))
                            changed = true
                        }
                    }
                }
            }

            val afbe = "net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity"
            if (afbe in clsAnc) {
                recordPublicFieldAt(afbe, "items")
                recordPublicFieldAt(afbe, "litTime")
                recordPublicFieldAt(afbe, "cookingProgress")
                recordPublicFieldAt(afbe, "cookingTotalTime")
                for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.nameAsString == "recipesUsed" && (fa.scope is ThisExpr || fa.scope is SuperExpr)) {
                        fa.setName("litDuration")
                        recordPublicFieldAt(afbe, "litDuration")
                        changed = true
                    }
                }
                for (ne in cls.findAll(NameExpr::class.java).toList()) {
                    if (ne.nameAsString == "recipesUsed") {
                        ne.setName("litDuration")
                        recordPublicFieldAt(afbe, "litDuration")
                        changed = true
                    }
                }
                for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.findCompilationUnit().isEmpty) continue
                    val sc = call.scope.orElse(null)
                    if (sc != null && sc !is ThisExpr && sc !is SuperExpr) continue
                    when {
                        call.nameAsString in setOf("isBurning", "func_214002_u") && call.arguments.isEmpty() -> {
                            call.setName("isLit")
                            recordPublicMethodAt(afbe, "isLit", 0)
                            changed = true
                        }
                        call.nameAsString in setOf("canSmelt", "func_214008_b") && call.arguments.size == 1 -> {
                            call.setName("canBurn")
                            call.addArgument(StaticJavaParser.parseExpression("this.items"))
                            call.addArgument(StaticJavaParser.parseExpression("this.getMaxStackSize()"))
                            recordPublicMethodAt(afbe, "canBurn", 3)
                            changed = true
                        }
                        call.nameAsString in setOf("smelt", "func_214007_c") && call.arguments.size == 1 -> {
                            call.setName("burn")
                            call.addArgument(StaticJavaParser.parseExpression("this.items"))
                            call.addArgument(StaticJavaParser.parseExpression("this.getMaxStackSize()"))
                            recordPublicMethodAt(afbe, "burn", 3)
                            changed = true
                        }
                        call.nameAsString in setOf("getCookTime", "func_214005_h") && call.arguments.isEmpty() -> {
                            call.replace(StaticJavaParser.parseExpression("AbstractFurnaceBlockEntity.getTotalCookTime(this.level, this.recipeType, this)"))
                            addImports += afbe
                            recordPublicFieldAt(afbe, "recipeType")
                            recordPublicMethodAt(afbe, "getTotalCookTime", 3)
                            changed = true
                        }
                    }
                }
            }

            // AbstractArrow$Pickup replacement on Entity/Arrow subtypes (including unqualified PickupStatus.X)
            for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString == "PickupStatus") {
                    fa.replace(FieldAccessExpr(NameExpr("AbstractArrow"), "Pickup"))
                    addImports += "net.minecraft.world.entity.projectile.AbstractArrow"
                    changed = true
                } else if (fa.scope.toString() == "PickupStatus") {
                    fa.setScope(FieldAccessExpr(NameExpr("AbstractArrow"), "Pickup"))
                    addImports += "net.minecraft.world.entity.projectile.AbstractArrow"
                    changed = true
                }
            }

            // Item subclass contracts: removed Item.random, showDurabilityBar/getDurabilityForDisplay/getRGBDurabilityForDisplay, and initializeClient
            if ("net.minecraft.world.item.Item" in clsAnc) {
                val declaredFields = cls.fields.flatMap { it.variables }.mapTo(HashSet()) { it.nameAsString }
                if ("random" !in declaredFields && cls.findAll(NameExpr::class.java).any { ne ->
                        if (ne.nameAsString != "random") return@any false
                        val p = ne.parentNode.orElse(null)
                        if (p is FieldAccessExpr && p.scope !== ne) return@any false
                        val md = ne.findAncestor(MethodDeclaration::class.java).orElse(null)
                        val ctor = ne.findAncestor(ConstructorDeclaration::class.java).orElse(null)
                        val isLocalOrParam = md?.parameters?.any { it.nameAsString == "random" } == true ||
                            md?.findAll(VariableDeclarator::class.java)?.any { it.nameAsString == "random" } == true ||
                            ctor?.parameters?.any { it.nameAsString == "random" } == true
                        !isLocalOrParam
                    }
                ) {
                    cls.addMember(StaticJavaParser.parseBodyDeclaration("private static final Random random = new Random();"))
                    addImports += "java.util.Random"
                    changed = true
                }
                for (m in cls.methods) {
                    when {
                        m.nameAsString == "showDurabilityBar" && m.parameters.size == 1 -> {
                            m.setName("isBarVisible")
                            for (c in m.findAll(MethodCallExpr::class.java).toList()) {
                                if (c.nameAsString == "showDurabilityBar" && c.arguments.size == 1 && c.scope.map { it is SuperExpr }.orElse(false)) {
                                    c.setName("isBarVisible")
                                }
                            }
                            changed = true
                        }
                        m.nameAsString == "getDurabilityForDisplay" && m.parameters.size == 1 -> {
                            m.setName("getBarWidth")
                            m.setType("int")
                            for (c in m.findAll(MethodCallExpr::class.java).toList()) {
                                if (c.nameAsString == "getDurabilityForDisplay" && c.arguments.size == 1 && c.scope.map { it is SuperExpr }.orElse(false)) {
                                    val sArg = c.getArgument(0).clone()
                                    c.replace(StaticJavaParser.parseExpression("(1.0D - (super.getBarWidth($sArg) / 13.0D))"))
                                }
                            }
                            for (ret in m.findAll(ReturnStmt::class.java).toList()) {
                                val e = ret.expression.orElse(null) ?: continue
                                ret.setExpression(StaticJavaParser.parseExpression("(int) Math.round(13.0D * (1.0D - ($e)))"))
                            }
                            changed = true
                        }
                        m.nameAsString == "getRGBDurabilityForDisplay" && m.parameters.size == 1 -> {
                            m.setName("getBarColor")
                            for (c in m.findAll(MethodCallExpr::class.java).toList()) {
                                if (c.nameAsString == "getRGBDurabilityForDisplay" && c.arguments.size == 1 && c.scope.map { it is SuperExpr }.orElse(false)) {
                                    c.setName("getBarColor")
                                }
                            }
                            changed = true
                        }
                    }
                }
            }

            // Entity subclasses: Entity.remove() -> discard() is final in 1.18.2; override remove(RemovalReason) instead
            if ("net.minecraft.world.entity.Entity" in clsAnc) {
                for (m in cls.methods) {
                    if (m.nameAsString == "discard" && m.parameters.isEmpty() &&
                        m.annotations.any { it.nameAsString == "Override" || it.nameAsString.endsWith(".Override") }
                    ) {
                        m.setName("remove")
                        m.addParameter(Parameter(StaticJavaParser.parseType("Entity.RemovalReason"), "reason"))
                        addImports += "net.minecraft.world.entity.Entity"
                        for (c in m.findAll(MethodCallExpr::class.java).toList()) {
                            if (c.nameAsString == "discard" && c.arguments.isEmpty() && c.scope.map { it is SuperExpr }.orElse(false)) {
                                c.setName("remove")
                                c.addArgument(NameExpr("reason"))
                            }
                        }
                        changed = true
                    }
                }
            }

            // AbstractTreeGrower: getConfiguredFeature(Random, boolean) returns Holder<? extends ConfiguredFeature<?, ?>> in 1.18.2
            if ("net.minecraft.world.level.block.grower.AbstractTreeGrower" in clsAnc) {
                for (m in cls.methods) {
                    if (m.nameAsString == "getConfiguredFeature" && m.parameters.size == 2 && "Holder" !in m.typeAsString) {
                        m.setType(StaticJavaParser.parseType("Holder<? extends ConfiguredFeature<?, ?>>"))
                        addImports += "net.minecraft.core.Holder"
                        addImports += "net.minecraft.world.level.levelgen.feature.ConfiguredFeature"
                        for (ret in m.findAll(ReturnStmt::class.java).toList()) {
                            val e = ret.expression.orElse(null) ?: continue
                            if (e !is com.github.javaparser.ast.expr.NullLiteralExpr && "Holder." !in e.toString()) {
                                ret.setExpression(StaticJavaParser.parseExpression("Holder.direct($e)"))
                            }
                        }
                        changed = true
                    }
                }
            }

            // Slot: ItemStack onTake(Player, ItemStack) -> void onTake(Player, ItemStack)
            if ("net.minecraft.world.inventory.Slot" in clsAnc) {
                for (m in cls.methods) {
                    if (m.nameAsString == "onTake" && m.parameters.size == 2 && m.typeAsString != "void") {
                        m.setType("void")
                        m.annotations.removeIf { it.nameAsString in setOf("Nonnull", "NotNull", "Nullable") }
                        val superArg0 = m.getParameter(0).nameAsString
                        val superArg1 = m.getParameter(1).nameAsString
                        for (ret in m.findAll(ReturnStmt::class.java).toList()) {
                            val e = ret.expression.orElse(null)
                            if (e is MethodCallExpr && e.nameAsString == "onTake" && e.scope.map { it is SuperExpr }.orElse(false)) {
                                ret.replace(StaticJavaParser.parseStatement("super.onTake($superArg0, $superArg1);"))
                            } else if (e != null) {
                                val block = ret.findAncestor(BlockStmt::class.java).orElse(null)
                                val idx = block?.statements?.indexOf(ret) ?: -1
                                val isStmtExpr = e is MethodCallExpr ||
                                    e is AssignExpr ||
                                    e is ObjectCreationExpr ||
                                    (e is UnaryExpr && e.operator in setOf(
                                        UnaryExpr.Operator.PREFIX_INCREMENT,
                                        UnaryExpr.Operator.PREFIX_DECREMENT,
                                        UnaryExpr.Operator.POSTFIX_INCREMENT,
                                        UnaryExpr.Operator.POSTFIX_DECREMENT,
                                    ))
                                if (block != null && idx >= 0 && isStmtExpr) {
                                    block.addStatement(idx, ExpressionStmt(e.clone()))
                                }
                                ret.setExpression(null)
                            }
                        }
                        changed = true
                    }
                }
            }

            // ICurio implementation missing getStack()
            if (cls.implementedTypes.any { it.nameAsString == "ICurio" } &&
                !cls.isInterface && !cls.isAbstract &&
                cls.methods.none { it.nameAsString == "getStack" && it.parameters.isEmpty() }
            ) {
                val stackField = cls.fields.firstNotNullOfOrNull { f ->
                    if (f.commonType.asString() == "ItemStack") f.variables.firstOrNull()?.nameAsString else null
                }
                if (stackField != null) {
                    cls.addMember(
                        StaticJavaParser.parseBodyDeclaration("@Override public ItemStack getStack() { return this.$stackField; }")
                    )
                    addImports += "net.minecraft.world.item.ItemStack"
                    changed = true
                }
            }

            // SavedData: clear 1-arg super(id), rename read(CompoundTag) helpers, convert int[] BoundingBox & IntArrayTag
            if ("net.minecraft.world.level.saveddata.SavedData" in clsAnc) {
                for (ctor in cls.constructors) {
                    val sup = ctor.body.findFirst(ExplicitConstructorInvocationStmt::class.java).orElse(null)
                    if (sup != null && !sup.isThis && sup.arguments.size == 1) {
                        sup.arguments.clear()
                        changed = true
                    }
                }
            }

            // Feature<RandomPatchConfiguration> custom subclasses reading 1.16 config.stateProvider / config.blockPlacer
            if ("net.minecraft.world.level.levelgen.feature.Feature" in clsAnc &&
                cls.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "RandomPatchConfiguration" }
            ) {
                for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.nameAsString == "stateProvider") {
                        val cfgExpr = fa.scope.clone()
                        fa.replace(
                            StaticJavaParser.parseExpression(
                                "((SimpleBlockConfiguration) $cfgExpr.feature().value().feature().value().config()).toPlace()"
                            )
                        )
                        addImports += "net.minecraft.world.level.levelgen.feature.configurations.SimpleBlockConfiguration"
                        changed = true
                    }
                }
                for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = call.scope.orElse(null)
                    if (call.nameAsString == "place" && call.arguments.size == 4 &&
                        sc is FieldAccessExpr && sc.nameAsString == "blockPlacer"
                    ) {
                        val lvl = call.getArgument(0).clone()
                        val p = call.getArgument(1).clone()
                        val st = call.getArgument(2).clone()
                        call.replace(StaticJavaParser.parseExpression("$lvl.setBlock($p, $st, 2)"))
                        changed = true
                    }
                }
            }

            // Villager.LOGGER AT when referenced in Villager subclass
            if ("net.minecraft.world.entity.npc.Villager" in clsAnc &&
                (cls.findAll(NameExpr::class.java).any { it.nameAsString == "LOGGER" } ||
                    cls.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any { it.scope.toString() == "LOGGER" })
            ) {
                recordPublicFieldAt("net.minecraft.world.entity.npc.Villager", "LOGGER")
            }

            // Nested inner Builder extends BiomeBuilder: restore BiomeBuilder.<static> when unqualified Builder was mistakenly rewritten
            if (cls.members.filterIsInstance<ClassOrInterfaceDeclaration>().any { it.nameAsString == "Builder" }) {
                for (ne in cls.findAll(NameExpr::class.java).toList()) {
                    if (ne.nameAsString == "BiomeBuilder") {
                        val p = ne.parentNode.orElse(null) as? MethodCallExpr
                        if (p != null && cls.members.filterIsInstance<ClassOrInterfaceDeclaration>().first { it.nameAsString == "Builder" }.methods.any { it.nameAsString == p.nameAsString }) {
                            ne.setName("Builder")
                            changed = true
                        }
                    }
                }
            }
        }

        // 3. Expression-level generic 1.16.5 -> 1.18.2 rewrites
        for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
            if (stmt.findCompilationUnit().isEmpty) continue
            val e = stmt.expression
            if (e is MethodCallExpr) {
                val scText = e.scope.map { it.toString() }.orElse("")
                if ((e.nameAsString in setOf("fogMode", "fogDensity", "matrixMode", "loadIdentity", "ortho") && scText == "RenderSystem") ||
                    (e.nameAsString == "updateContainingBlockInfo" && e.arguments.isEmpty())
                ) {
                    stmt.remove()
                    changed = true
                }
            }
        }

        // GateBehavior enum inner class moves (MultiTask.Ordering / RunType)
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val full = fa.toString()
            when {
                full == "ToolType.AXE" -> {
                    fa.replace(FieldAccessExpr(NameExpr("ToolActions"), "AXE_STRIP"))
                    addImports += "net.minecraftforge.common.ToolActions"
                    changed = true
                }
                full == "ToolType.SHOVEL" -> {
                    fa.replace(FieldAccessExpr(NameExpr("ToolActions"), "SHOVEL_FLATTEN"))
                    addImports += "net.minecraftforge.common.ToolActions"
                    changed = true
                }
                full == "ToolType.HOE" -> {
                    fa.replace(FieldAccessExpr(NameExpr("ToolActions"), "HOE_TILL"))
                    addImports += "net.minecraftforge.common.ToolActions"
                    changed = true
                }
                full == "ToolType.PICKAXE" -> {
                    fa.replace(FieldAccessExpr(NameExpr("ToolActions"), "PICKAXE_DIG"))
                    addImports += "net.minecraftforge.common.ToolActions"
                    changed = true
                }
                full == "Feature.EMERALD_ORE" -> {
                    fa.setName("REPLACE_SINGLE_BLOCK")
                    changed = true
                }
                full == "RenderGameOverlayEvent.ElementType.HELMET" || full.endsWith(".ElementType.HELMET") -> {
                    fa.setName("ALL")
                    changed = true
                }
                full.endsWith(".Ordering") -> {
                    fa.setName("OrderPolicy")
                    changed = true
                }
                full.endsWith(".RunType") -> {
                    fa.setName("RunningPolicy")
                    changed = true
                }
            }
        }
        cu.imports.removeIf { imp ->
            imp.nameAsString in setOf(
                "net.minecraft.world.entity.ai.goal.TemptGoal", // harmless no-op check
            ) && false
        }
        if (cu.findAll(NameExpr::class.java).none { it.nameAsString == "ToolType" }) {
            cu.imports.removeIf { it.nameAsString == "net.minecraftforge.common.ToolType" }
        }

        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            when {
                oce.type.nameAsString == "FallingBlockEntity" && oce.arguments.size == 5 -> {
                    val lvl = oce.getArgument(0).clone()
                    val x = oce.getArgument(1).clone()
                    val y = oce.getArgument(2).clone()
                    val z = oce.getArgument(3).clone()
                    val st = oce.getArgument(4).clone()
                    val fallExpr = StaticJavaParser.parseExpression<Expression>("FallingBlockEntity.fall($lvl, new BlockPos($x, $y, $z), $st)")
                    addImports += "net.minecraft.core.BlockPos"
                    val parentCall = oce.parentNode.orElse(null) as? MethodCallExpr
                    if (parentCall != null && parentCall.nameAsString in setOf("addFreshEntity", "addEntity")) {
                        parentCall.replace(fallExpr)
                    } else {
                        oce.replace(fallExpr)
                    }
                    changed = true
                }
                // Remainder 0-arg TileEntity/BlockEntity creations outside newBlockEntity (e.g. ItemStackRenderer)
                oce.arguments.isEmpty() && oce.type.nameAsString in tileEntityClasses &&
                    oce.findAncestor(MethodDeclaration::class.java).map { it.nameAsString != "newBlockEntity" }.orElse(true) -> {
                    oce.addArgument(StaticJavaParser.parseExpression("BlockPos.ZERO"))
                    oce.addArgument(StaticJavaParser.parseExpression("Blocks.AIR.defaultBlockState()"))
                    addImports += "net.minecraft.core.BlockPos"
                    addImports += "net.minecraft.world.level.block.Blocks"
                    changed = true
                }
                // SpawnEggItem(EntityType<T>, ...) -> cast EntityType to <? extends Mob> when generic
                oce.type.nameAsString == "SpawnEggItem" && oce.arguments.size == 4 -> {
                    val arg0 = oce.getArgument(0)
                    val a0Owner = exprOwnerOf(arg0)
                    val needCast = a0Owner == null || ("Mob" !in a0Owner && arg0 !is com.github.javaparser.ast.expr.CastExpr)
                    if (needCast && "(EntityType<? extends Mob>)" !in arg0.toString()) {
                        oce.setArgument(0, StaticJavaParser.parseExpression("((EntityType<? extends Mob>) $arg0)"))
                        addImports += "net.minecraft.world.entity.Mob"
                        changed = true
                    }
                }
                // TemptGoal 1.16.5 (mob, speed, canScare, items) -> 1.18.2 (mob, speed, items, canScare)
                oce.type.nameAsString == "TemptGoal" && oce.arguments.size == 4 -> {
                    val a2 = oce.getArgument(2)
                    val a3 = oce.getArgument(3)
                    val a2Owner = exprOwnerOf(a2)
                    val a2IsBool = a2 is BooleanLiteralExpr || a2Owner == "boolean" || a2Owner == "java.lang.Boolean"
                    if (a2IsBool) {
                        oce.setArgument(2, a3.clone())
                        oce.setArgument(3, a2.clone())
                        changed = true
                    }
                }
                // TreeConfigurationBuilder(trunkProv, foliageProv, foliagePlacer, trunkPlacer, size) -> reorder (0, 3, 1, 2, 4)
                oce.type.nameAsString.endsWith("TreeConfigurationBuilder") && oce.arguments.size == 5 -> {
                    val a1 = oce.getArgument(1)
                    val a3 = oce.getArgument(3)
                    val a1Owner = exprOwnerOf(a1)?.let { mappings.mapClassName(it, targetIndex) }
                    val a3Anc = exprOwnerOf(a3)?.let(targetAncestorsOf).orEmpty()
                    if (a1Owner == "net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider" ||
                        "Placer" in a3.toString() && "TrunkPlacer" in a3Anc.joinToString()
                    ) {
                        val a2 = oce.getArgument(2).clone()
                        val a1c = a1.clone()
                        val a3c = a3.clone()
                        oce.setArgument(1, a3c)
                        oce.setArgument(2, a1c)
                        oce.setArgument(3, a2)
                        changed = true
                    }
                }
                // SpringConfiguration(fluid, rockGen, rockCnt, holeCnt, ImmutableSet.of(...)) -> HolderSet.direct(Block::builtInRegistryHolder, ...)
                oce.type.nameAsString == "SpringConfiguration" && oce.arguments.size == 5 -> {
                    val a4 = oce.getArgument(4)
                    if (a4 is MethodCallExpr && "ImmutableSet" in a4.toString() && a4.nameAsString == "of") {
                        val argsStr = a4.arguments.joinToString(", ") { it.toString() }
                        oce.setArgument(4, StaticJavaParser.parseExpression("HolderSet.direct(Block::builtInRegistryHolder, $argsStr)"))
                        addImports += "net.minecraft.core.HolderSet"
                        addImports += "net.minecraft.world.level.block.Block"
                        changed = true
                    }
                }
                // BoundingBox(intArray) -> BoundingBox(int[6]) helper via array elements
                oce.type.nameAsString in setOf("BoundingBox", "MutableBoundingBox") && oce.arguments.size == 1 -> {
                    val a0 = oce.getArgument(0).clone()
                    val vName = "_bb"
                    val encStmt = oce.findAncestor(com.github.javaparser.ast.stmt.Statement::class.java).orElse(null)
                    val blk = encStmt?.findAncestor(BlockStmt::class.java)?.orElse(null)
                    val idx = blk?.statements?.indexOf(encStmt) ?: -1
                    if (blk != null && idx >= 0) {
                        val uniq = if (blk.toString().contains("_bb0")) "_bb${idx}" else "_bb0"
                        blk.addStatement(idx, StaticJavaParser.parseStatement("int[] $uniq = $a0;"))
                        oce.setArguments(
                            NodeList(
                                StaticJavaParser.parseExpression("$uniq[0]"),
                                StaticJavaParser.parseExpression("$uniq[1]"),
                                StaticJavaParser.parseExpression("$uniq[2]"),
                                StaticJavaParser.parseExpression("$uniq[3]"),
                                StaticJavaParser.parseExpression("$uniq[4]"),
                                StaticJavaParser.parseExpression("$uniq[5]"),
                            )
                        )
                        changed = true
                    }
                }
            }
        }

        // Item.Properties.addToolType / setISTER
        for (call in cu.findAll(MethodCallExpr::class.java).reversed()) {
            if (call.findCompilationUnit().isEmpty) continue
            val sc = call.scope.orElse(null) ?: continue
            when {
                call.nameAsString == "addToolType" && call.arguments.size == 2 -> {
                    call.replace(sc.clone())
                    changed = true
                }
                call.nameAsString == "setISTER" && call.arguments.size == 1 -> {
                    val isterExpr = call.getArgument(0).clone()
                    val encCtor = call.findAncestor(ConstructorDeclaration::class.java).orElse(null)
                    val encCls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val parentOce = call.findAncestor(ObjectCreationExpr::class.java).orElse(null)
                    val retStmtStr = buildIsterReturnStmt(isterExpr)
                    call.replace(sc.clone())
                    if (parentOce != null && parentOce.type.nameAsString == "BlockItem" && parentOce.anonymousClassBody.isEmpty) {
                        val body = NodeList<com.github.javaparser.ast.body.BodyDeclaration<*>>(
                            StaticJavaParser.parseBodyDeclaration(
                                "@Override public void initializeClient(java.util.function.Consumer<IItemRenderProperties> consumer) { " +
                                    "consumer.accept(new IItemRenderProperties() { " +
                                    "@Override public BlockEntityWithoutLevelRenderer getItemStackRenderer() { " +
                                    "$retStmtStr } }); }"
                            )
                        )
                        parentOce.setAnonymousClassBody(body)
                        addImports += "net.minecraftforge.client.IItemRenderProperties"
                        addImports += "net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer"
                    } else if (encCtor != null && encCls != null &&
                        "net.minecraft.world.item.Item" in (enclosingClassOf(encCls)?.let(targetAncestorsOf).orEmpty()) &&
                        encCls.methods.none { it.nameAsString == "initializeClient" }
                    ) {
                        encCls.addMember(
                            StaticJavaParser.parseBodyDeclaration(
                                "@Override public void initializeClient(java.util.function.Consumer<IItemRenderProperties> consumer) { " +
                                    "consumer.accept(new IItemRenderProperties() { " +
                                    "@Override public BlockEntityWithoutLevelRenderer getItemStackRenderer() { " +
                                    "$retStmtStr } }); }"
                            )
                        )
                        addImports += "net.minecraftforge.client.IItemRenderProperties"
                        addImports += "net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer"
                    }
                    changed = true
                }
            }
        }

        // TargetingConditions obsolete builder methods
        for (call in cu.findAll(MethodCallExpr::class.java).reversed()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString in setOf("allowInvulnerable", "allowFriendlyFire", "setSkipAttackChecks") &&
                call.arguments.isEmpty() && call.scope.isPresent &&
                "TargetingConditions" in call.toString()
            ) {
                call.replace(call.scope.get().clone())
                changed = true
            }
        }

        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            val sc = call.scope.orElse(null)
            val scStr = sc?.toString() ?: ""
            val scOwner = sc?.let(exprOwnerOf)
            val scAnc = scOwner?.let(targetAncestorsOf).orEmpty()
            val mappedOwner = scOwner?.let { mappings.mapClassName(it, targetIndex) }
            when {
                call.nameAsString == "getBurnTime" && call.arguments.size == 1 && scStr == "ForgeHooks" -> {
                    call.addArgument(com.github.javaparser.ast.expr.NullLiteralExpr())
                    changed = true
                }
                call.nameAsString == "isToolEffective" && call.arguments.size == 3 && scStr == "ForgeHooks" -> {
                    val w = call.getArgument(0).clone()
                    val pos = call.getArgument(1).clone()
                    val stack = call.getArgument(2).clone()
                    call.replace(StaticJavaParser.parseExpression("($stack).isCorrectToolForDrops(($w).getBlockState($pos))"))
                    changed = true
                }
                call.nameAsString == "fromTag" && call.arguments.size == 1 && scStr == "Ingredient" -> {
                    call.setName("of")
                    changed = true
                }
                call.nameAsString == "write" && call.arguments.size == 1 &&
                    (mappedOwner == "net.minecraft.world.item.crafting.Ingredient" || ".ingredient" in scStr || scStr.endsWith("input")) -> {
                    call.setName("toNetwork")
                    changed = true
                }
                call.nameAsString in setOf("deserializeItem", "itemFromJson", "func_199798_a") && call.arguments.size == 1 && scStr == "ShapedRecipe" -> {
                    call.setName("itemStackFromJson")
                    changed = true
                }
                call.nameAsString in setOf("clearContainer", "func_217058_a") && call.arguments.size == 3 &&
                    enclosingClassOf(call)?.let(targetAncestorsOf).orEmpty().contains("net.minecraft.world.inventory.AbstractContainerMenu") -> {
                    call.arguments.removeAt(1)
                    changed = true
                }
                call.nameAsString == "getMinecart" && call.arguments.isEmpty() && (sc == null || sc is ThisExpr) &&
                    enclosingClassOf(call)?.let(targetAncestorsOf).orEmpty().contains("net.minecraft.world.entity.vehicle.AbstractMinecart") -> {
                    val parentStmt = call.parentNode.orElse(null) as? ExpressionStmt
                    if (parentStmt != null) {
                        parentStmt.remove()
                    } else {
                        call.replace(ThisExpr())
                    }
                    changed = true
                }
                call.nameAsString == "getLightValue" && call.arguments.size == 3 && sc != null -> {
                    val st = call.getArgument(0).clone()
                    val w = call.getArgument(1).clone()
                    val p = call.getArgument(2).clone()
                    call.replace(StaticJavaParser.parseExpression("($st).getLightEmission($w, $p)"))
                    changed = true
                }
                call.nameAsString == "hasTileEntity" && call.arguments.size == 1 && sc != null -> {
                    if ("net.minecraft.world.level.block.Block" in scAnc || mappedOwner == "net.minecraft.world.level.block.Block" || scStr == "block") {
                        call.replace(StaticJavaParser.parseExpression("($sc instanceof EntityBlock)"))
                        addImports += "net.minecraft.world.level.block.EntityBlock"
                        changed = true
                    }
                }
                call.nameAsString in setOf("createNewTileEntity", "createTileEntity") && call.arguments.size in 1..2 -> {
                    val ownerFqn = scOwner ?: enclosingClassOf(call)
                    val ownerAnc = ownerFqn?.let(targetAncestorsOf).orEmpty()
                    if ("net.minecraft.world.level.block.Block" in ownerAnc) {
                        val recv = if (sc == null || sc is ThisExpr) "this" else "((EntityBlock) $sc)"
                        val stExpr = if (call.arguments.size == 2) call.getArgument(0).toString() else "$recv.defaultBlockState()"
                        val replacement = if (sc == null || sc is ThisExpr) {
                            "this.newBlockEntity(BlockPos.ZERO, this.defaultBlockState())"
                        } else {
                            "((EntityBlock) $sc).newBlockEntity(BlockPos.ZERO, $stExpr)"
                        }
                        call.replace(StaticJavaParser.parseExpression(replacement))
                        addImports += "net.minecraft.core.BlockPos"
                        addImports += "net.minecraft.world.level.block.EntityBlock"
                        changed = true
                    }
                }
                call.nameAsString == "read" && call.arguments.size == 2 && sc != null -> {
                    val isBe = "net.minecraft.world.level.block.entity.BlockEntity" in scAnc ||
                        (sc is ThisExpr && enclosingClassOf(call)?.let(targetAncestorsOf).orEmpty().contains("net.minecraft.world.level.block.entity.BlockEntity"))
                    if (isBe) {
                        val tag = call.getArgument(1).clone()
                        call.setName("load")
                        call.setArguments(NodeList(tag))
                        changed = true
                    }
                }
                call.nameAsString == "onLivingFall" && call.arguments.size == 2 && sc != null -> {
                    call.setName("causeFallDamage")
                    call.addArgument(StaticJavaParser.parseExpression("DamageSource.FALL"))
                    addImports += "net.minecraft.world.damagesource.DamageSource"
                    changed = true
                }
                call.nameAsString == "getSlotForItemStack" && call.arguments.size == 1 && scStr in setOf("Mob", "MobEntity") -> {
                    call.setScope(NameExpr("LivingEntity"))
                    call.setName("getEquipmentSlotForItem")
                    addImports += "net.minecraft.world.entity.LivingEntity"
                    changed = true
                }
                call.nameAsString == "setCallsForHelp" && call.arguments.isEmpty() -> {
                    call.setName("setAlertOthers")
                    changed = true
                }
                call.nameAsString == "getGui" && call.arguments.isEmpty() &&
                    ("GuiOpenEvent" in mappedOwner.orEmpty() || "ScreenOpenEvent" in mappedOwner.orEmpty() || scStr == "event") -> {
                    if ("GuiOpenEvent" in (scOwner ?: "") || "ScreenOpenEvent" in (mappedOwner ?: "")) {
                        call.setName("getScreen")
                        changed = true
                    }
                }
                call.nameAsString == "setGui" && call.arguments.size == 1 &&
                    ("GuiOpenEvent" in mappedOwner.orEmpty() || "ScreenOpenEvent" in mappedOwner.orEmpty() || scStr == "event") -> {
                    if ("GuiOpenEvent" in (scOwner ?: "") || "ScreenOpenEvent" in (mappedOwner ?: "")) {
                        call.setName("setScreen")
                        changed = true
                    }
                }
                call.nameAsString == "isSitting" && call.arguments.isEmpty() && sc is SuperExpr -> {
                    call.setName("isInSittingPose")
                    changed = true
                }
                call.nameAsString == "getRandomWithinRange" && call.arguments.size == 1 -> {
                    call.setName("sample")
                    changed = true
                }
                call.nameAsString == "func_242252_a" && call.arguments.size == 1 && scStr in setOf("FeatureSpread", "UniformInt") -> {
                    val arg0 = call.getArgument(0).clone()
                    call.setScope(NameExpr("UniformInt"))
                    call.setName("of")
                    call.setArguments(NodeList(arg0.clone(), arg0))
                    addImports += "net.minecraft.util.valueproviders.UniformInt"
                    changed = true
                }
                call.nameAsString == "register" && call.arguments.size == 3 && scStr in setOf("BuiltinRegistries", "WorldGenRegistries") -> {
                    val enclosingM = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val enclosingRet = enclosingM?.typeAsString.orEmpty()
                    if ("Holder" !in enclosingRet && "Configured" in enclosingRet) {
                        call.setScope(NameExpr("Registry"))
                        addImports += "net.minecraft.core.Registry"
                        changed = true
                    }
                }
                call.nameAsString == "getResourceKey" && call.arguments.size == 1 &&
                    ("BIOME_REGISTRY" in scStr || "BIOME_KEY" in scStr) -> {
                    val arg0 = call.getArgument(0) as? MethodCallExpr
                    if (arg0 != null && arg0.nameAsString == "getBiome" && arg0.arguments.size == 1) {
                        call.replace(MethodCallExpr(arg0.clone(), "unwrapKey"))
                        changed = true
                    }
                }
                call.nameAsString == "create" && call.arguments.isEmpty() && sc != null &&
                    ("RegistryBuilder" in scStr || "makeRegistry" in scStr || mappedOwner == "net.minecraftforge.registries.RegistryBuilder") -> {
                    sdkContext.recordAtEntry(project, "public net.minecraftforge.registries.RegistryBuilder create()Lnet/minecraftforge/registries/IForgeRegistry; # create")
                }
                call.nameAsString == "isShield" && call.arguments.size == 1 && sc != null -> {
                    val targetExpr = if (sc is MethodCallExpr && sc.nameAsString == "getItem" && sc.scope.isPresent) sc.scope.get().clone() else sc.clone()
                    call.replace(StaticJavaParser.parseExpression("($targetExpr).canPerformAction(ToolActions.SHIELD_BLOCK)"))
                    addImports += "net.minecraftforge.common.ToolActions"
                    changed = true
                }
                call.nameAsString == "isShield" && call.arguments.size == 2 && sc != null -> {
                    val stk = call.getArgument(0).clone()
                    call.replace(StaticJavaParser.parseExpression("($stk).canPerformAction(ToolActions.SHIELD_BLOCK)"))
                    addImports += "net.minecraftforge.common.ToolActions"
                    changed = true
                }
                call.nameAsString == "getTags" && call.arguments.isEmpty() && sc != null &&
                    ("item" in scStr.lowercase() || mappedOwner == "net.minecraft.world.item.Item") -> {
                    val p = call.parentNode.orElse(null)
                    if (p is MethodCallExpr && p.nameAsString == "isEmpty" && p.arguments.isEmpty()) {
                        val neg = p.parentNode.orElse(null) as? com.github.javaparser.ast.expr.UnaryExpr
                        if (neg != null && neg.operator == com.github.javaparser.ast.expr.UnaryExpr.Operator.LOGICAL_COMPLEMENT) {
                            neg.replace(StaticJavaParser.parseExpression("$sc.builtInRegistryHolder().tags().findAny().isPresent()"))
                        } else {
                            p.replace(StaticJavaParser.parseExpression("$sc.builtInRegistryHolder().tags().findAny().isEmpty()"))
                        }
                        changed = true
                    }
                }
                call.nameAsString == "getEntitiesOfClass" && call.arguments.size in 2..3 && sc != null -> {
                    val a0 = call.getArgument(0)
                    val a0Str = a0.toString()
                    if (a0Str.endsWith(".getClass()") || (exprOwnerOf(a0) == "java.lang.Class" && a0 !is com.github.javaparser.ast.expr.ClassExpr && !a0Str.startsWith("((Class"))) {
                        val vd = call.findAncestor(VariableDeclarator::class.java).orElse(null)
                        val elemType = (vd?.type as? ClassOrInterfaceType)?.typeArguments?.orElse(null)?.firstOrNull()?.asString()
                        if (elemType != null) {
                            call.setArgument(0, StaticJavaParser.parseExpression("((Class<$elemType>) $a0)"))
                            changed = true
                        }
                    }
                }
                call.nameAsString == "isInWorldBounds" && call.arguments.size == 1 && scStr in setOf("Level", "World") -> {
                    val encM = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val lvlName = encM?.parameters?.firstOrNull { "Level" in it.typeAsString || "World" in it.typeAsString }?.nameAsString ?: "world"
                    call.setScope(NameExpr(lvlName))
                    changed = true
                }
                call.nameAsString == "toNBTTagIntArray" && call.arguments.isEmpty() && sc != null -> {
                    call.replace(StaticJavaParser.parseExpression("new IntArrayTag(new int[]{$sc.minX(), $sc.minY(), $sc.minZ(), $sc.maxX(), $sc.maxY(), $sc.maxZ()})"))
                    addImports += "net.minecraft.nbt.IntArrayTag"
                    changed = true
                }
                call.nameAsString == "getOrCreate" && call.arguments.size == 2 && sc != null && "DataStorage" in scStr.plus(mappedOwner ?: "") -> {
                    val mref = call.getArgument(0)
                    val nameArg = call.getArgument(1).clone()
                    val encCls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    if (mref is com.github.javaparser.ast.expr.MethodReferenceExpr) {
                        val tName = mref.scope.toString()
                        call.replace(StaticJavaParser.parseExpression("$sc.computeIfAbsent((tag) -> { $tName _d = new $tName(); _d.read(tag); return _d; }, $mref, $nameArg)"))
                        changed = true
                    }
                }
                call.nameAsString == "setWaterLevel" && call.arguments.size == 4 && sc != null -> {
                    val w = call.getArgument(0).clone()
                    val pos = call.getArgument(1).clone()
                    val st = call.getArgument(2).clone()
                    call.replace(StaticJavaParser.parseExpression("LayeredCauldronBlock.lowerFillLevel($st, $w, $pos)"))
                    addImports += "net.minecraft.world.level.block.LayeredCauldronBlock"
                    changed = true
                }
                call.nameAsString == "pickupFluid" && call.arguments.size == 3 && sc != null -> {
                    val w = call.getArgument(0).clone()
                    val pos = call.getArgument(1).clone()
                    val st = call.getArgument(2).clone()
                    call.replace(StaticJavaParser.parseExpression("($sc.pickupBlock($w, $pos, $st).getItem() instanceof BucketItem _bi ? _bi.getFluid() : Fluids.EMPTY)"))
                    addImports += "net.minecraft.world.item.BucketItem"
                    addImports += "net.minecraft.world.level.material.Fluids"
                    changed = true
                }
                call.nameAsString == "renderItem" && call.arguments.size == 6 && sc != null -> {
                    call.setName("renderStatic")
                    call.addArgument(StaticJavaParser.parseExpression("0"))
                    changed = true
                }
                call.nameAsString == "getFontRenderer" && call.arguments.isEmpty() && sc != null -> {
                    call.replace(StaticJavaParser.parseExpression("Minecraft.getInstance().font"))
                    addImports += "net.minecraft.client.Minecraft"
                    changed = true
                }
                call.nameAsString == "horizontalMag" && call.arguments.size == 1 && sc == null -> {
                    val v = call.getArgument(0).clone()
                    call.replace(StaticJavaParser.parseExpression("($v).horizontalDistanceSqr()"))
                    changed = true
                }
                call.nameAsString == "sendContainerToPlayer" && call.arguments.size == 1 -> {
                    val menu = call.getArgument(0).clone()
                    call.replace(StaticJavaParser.parseExpression("($menu).sendAllDataToRemote()"))
                    changed = true
                }
                call.nameAsString == "getWorldServer" && call.arguments.isEmpty() && sc != null -> {
                    call.replace(sc.clone())
                    changed = true
                }
                call.nameAsString == "findNearestMapFeature" && call.arguments.size == 4 && sc != null -> {
                    val a0 = call.getArgument(0).clone()
                    if ("TagKey" !in a0.toString()) {
                        call.setArgument(0, StaticJavaParser.parseExpression("TagKey.create(Registry.CONFIGURED_STRUCTURE_FEATURE_REGISTRY, ($a0).getRegistryName())"))
                        addImports += "net.minecraft.tags.TagKey"
                        addImports += "net.minecraft.core.Registry"
                        changed = true
                    }
                }
                call.nameAsString == "inventoryTrigger" && call.arguments.size == 1 -> {
                    val a0 = call.getArgument(0)
                    if ("Predicate" !in a0.toString() && "ItemPredicate" !in a0.toString()) {
                        call.setName("has")
                        changed = true
                    }
                }
                call.nameAsString == "register" && call.arguments.size == 1 && scStr == "Pools" -> {
                    val parentVd = call.parentNode.orElse(null) as? VariableDeclarator
                    if (parentVd != null && "Holder" !in parentVd.typeAsString) {
                        val cl = call.clone()
                        call.replace(MethodCallExpr(cl, "value"))
                        changed = true
                    }
                }
                call.nameAsString == "get" && call.arguments.size == 1 && sc != null -> {
                    val parentVd = call.parentNode.orElse(null) as? VariableDeclarator
                    if (parentVd != null && parentVd.typeAsString in setOf("StructureTemplate", "Template") &&
                        ("templateManager" in scStr || "manager" in scStr || mappedOwner == "net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager")
                    ) {
                        call.setName("getOrCreate")
                        changed = true
                    }
                }
                call.nameAsString == "getSize" && call.arguments.size == 1 && sc != null -> {
                    val parentVd = call.parentNode.orElse(null) as? VariableDeclarator
                    if (parentVd != null && parentVd.typeAsString == "BlockPos") {
                        val cl = call.clone()
                        call.replace(StaticJavaParser.parseExpression("new BlockPos($cl)"))
                        addImports += "net.minecraft.core.BlockPos"
                        changed = true
                    }
                }
                call.nameAsString == "getNoiseHeightMinusOne" && call.arguments.size == 3 && sc != null -> {
                    val x = call.getArgument(0).clone()
                    val z = call.getArgument(1).clone()
                    val t = call.getArgument(2).clone()
                    val genS = sc.clone()
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "($genS.getBaseHeight($x, $z, $t, LevelHeightAccessor.create($genS.getMinY(), $genS.getGenDepth())) - 1)"
                        )
                    )
                    addImports += "net.minecraft.world.level.LevelHeightAccessor"
                    changed = true
                }
                call.nameAsString == "getTotalWeight" && call.arguments.size == 1 && scStr == "WeightedRandom" -> {
                    val listArg = call.getArgument(0)
                    val isBiomeEntry = call.findAncestor(ClassOrInterfaceDeclaration::class.java)
                        .map { "BiomeEntry" in it.toString() }.orElse(false)
                    if (isBiomeEntry) {
                        call.replace(StaticJavaParser.parseExpression("Math.max(1, ($listArg).size())"))
                        changed = true
                    }
                }
                call.nameAsString in setOf("getWeightedItem", "getRandomItem") && call.arguments.size == 2 && scStr == "WeightedRandom" -> {
                    val listArg = call.getArgument(0).clone()
                    val wArg = call.getArgument(1).clone()
                    val isBiomeEntry = call.findAncestor(ClassOrInterfaceDeclaration::class.java)
                        .map { "BiomeEntry" in it.toString() }.orElse(false)
                    if (isBiomeEntry) {
                        val parentCall = call.parentNode.orElse(null) as? MethodCallExpr
                        val pickExpr = "($listArg).get(Math.floorMod($wArg, ($listArg).size()))"
                        if (parentCall != null && parentCall.nameAsString in setOf("getKey", "func_226259_a_")) {
                            call.replace(StaticJavaParser.parseExpression(pickExpr))
                        } else {
                            call.replace(StaticJavaParser.parseExpression("java.util.Optional.of($pickExpr)"))
                        }
                        changed = true
                    }
                }
            }
        }

        // JigsawFeature 4-arg super(codec, yOffset, doExpansion, project) -> 5-arg super(..., ctx -> true)
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.extendedTypes.any { it.nameAsString == "JigsawFeature" }) {
                for (ctor in cls.constructors) {
                    val sup = ctor.body.findFirst(ExplicitConstructorInvocationStmt::class.java).orElse(null)
                    if (sup != null && !sup.isThis && sup.arguments.size == 4) {
                        sup.addArgument(StaticJavaParser.parseExpression("_ctx -> true"))
                        changed = true
                    }
                }
            }
        }

        return changed
    }

    private fun parseNumericLiteral(expr: Expression): Double? {
        val raw = expr.toString().trim().removeSuffix("d").removeSuffix("D").removeSuffix("f").removeSuffix("F")
        return raw.toDoubleOrNull()
    }

    private fun parseDescriptorParamTypes(desc: String): List<String> {
        val result = mutableListOf<String>()
        val end = desc.indexOf(')')
        if (!desc.startsWith("(") || end < 0) return result
        var i = 1
        while (i < end) {
            when (desc[i]) {
                '[' -> {
                    val start = i
                    while (i < end && desc[i] == '[') i++
                    if (i < end && desc[i] == 'L') {
                        val semi = desc.indexOf(';', i)
                        if (semi < 0) break
                        result += desc.substring(start, semi + 1)
                        i = semi + 1
                    } else if (i < end) {
                        i++
                        result += desc.substring(start, i)
                    }
                }
                'L' -> {
                    val semi = desc.indexOf(';', i)
                    if (semi < 0) break
                    result += desc.substring(i + 1, semi).replace('/', '.').replace('$', '.')
                    i = semi + 1
                }
                else -> {
                    result += desc[i].toString()
                    i++
                }
            }
        }
        return result
    }

    private fun resolvedTagTypeParam(
        expr: Expression,
        cu: CompilationUnit,
        fieldTypeLookup: (String, String) -> String? = { _, _ -> null },
        targetIndex: Forge1165SdkIndex? = null,
        mappings: Forge1165To1182Mappings? = null,
    ): String? {
        val exprStr = expr.toString()
        val decl = if (expr is FieldAccessExpr && expr.scope is NameExpr) {
            val varName = expr.nameAsString
            cu.findAll(FieldDeclaration::class.java).firstOrNull { f ->
                f.variables.any { it.nameAsString == varName }
            }
        } else if (expr is NameExpr) {
            cu.findAll(FieldDeclaration::class.java).firstOrNull { f ->
                f.variables.any { it.nameAsString == exprStr }
            }
        } else {
            null
        }
        val crossFileType = if (decl == null && expr is FieldAccessExpr && expr.scope is NameExpr) {
            fieldTypeLookup((expr.scope as NameExpr).nameAsString, expr.nameAsString)
        } else {
            null
        }
        if (decl == null && crossFileType == null && expr is FieldAccessExpr && targetIndex != null && mappings != null) {
            val segs = mutableListOf<String>()
            var curScope: Expression? = expr.scope
            while (curScope is FieldAccessExpr) {
                segs.add(0, curScope.nameAsString)
                curScope = curScope.scope
            }
            if (curScope is NameExpr) {
                segs.add(0, curScope.nameAsString)
                val impMap = cu.imports.filter { !it.isStatic && !it.isAsterisk }
                    .associate { it.nameAsString.substringAfterLast('.') to it.nameAsString }
                val rootFqn = impMap[segs[0]]
                if (rootFqn != null) {
                    val rawOwner = if (segs.size == 1) rootFqn else "$rootFqn$${segs.drop(1).joinToString("$")}"
                    val mappedOwner = mappings.mapClassName(rawOwner, targetIndex, dotInner = false)
                    val field = targetIndex.findField(mappedOwner, expr.nameAsString)
                    if (field != null && field.desc == "Lnet/minecraft/tags/TagKey;" && field.signature != null) {
                        val sigMatch = Regex("""Lnet/minecraft/tags/TagKey<L([^;<>]+);>;""").find(field.signature)
                        if (sigMatch != null) {
                            return sigMatch.groupValues[1].replace('/', '.').replace('$', '.')
                        }
                    }
                }
            }
        }
        val typeText = decl?.commonType?.asString() ?: crossFileType ?: run {
            runCatching { expr.calculateResolvedType().describe() }.getOrNull()
        } ?: return null
        val match = Regex("""(?:(?:ITag|Tags)\.(?:IOptionalNamedTag|INamedTag)|IOptionalNamedTag|INamedTag|ITag|TagKey)<([^>]+)>""").find(typeText) ?: return null
        return match.groupValues[1].trim()
    }

    fun rewriteMixinAnnotations(
        cu: CompilationUnit,
        mappings: Forge1165To1182Mappings,
        targetIndex: Forge1165SdkIndex,
        targetJar: Path? = null,
        addImports: MutableSet<String> = linkedSetOf(),
    ): Boolean {
        var changed = false
        val mixinAnnNames = setOf("Mixin", "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant", "Overwrite", "Accessor", "Invoker", "At", "Slice")

        // A. Flatten constant StringLiteral `+` concatenations inside Mixin annotations first
        for (ann in cu.findAll(AnnotationExpr::class.java)) {
            if (ann.nameAsString.substringAfterLast('.') !in mixinAnnNames) continue
            for (bin in ann.findAll(BinaryExpr::class.java).toList()) {
                if (bin.parentNode.map { it is BinaryExpr && it.operator == BinaryExpr.Operator.PLUS }.orElse(false)) continue
                val flat = flattenStringLiteralConcat(bin) ?: continue
                bin.replace(StringLiteralExpr(flat))
                changed = true
            }
        }

        val targetsByClass = IdentityHashMap<ClassOrInterfaceDeclaration, MutableList<String>>()
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val targets = targetsByClass.getOrPut(cls) { mutableListOf() }
            for (ann in cls.annotations) {
                if (ann.nameAsString != "Mixin" && !ann.nameAsString.endsWith(".Mixin")) continue
                when (ann) {
                    is SingleMemberAnnotationExpr -> {
                        for (lit in ann.memberValue.findAll(StringLiteralExpr::class.java)) {
                            if (remapMixinTargetClassLiteral(lit, mappings, targetIndex, targets)) changed = true
                        }
                        for (expr in ann.memberValue.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java)) {
                            resolveMixinTargetFqn(cu, expr.typeAsString, mappings, targetIndex)?.let { targets += it }
                        }
                    }
                    is NormalAnnotationExpr -> {
                        for (pair in ann.pairs) {
                            if (pair.nameAsString == "targets") {
                                for (lit in pair.value.findAll(StringLiteralExpr::class.java)) {
                                    if (remapMixinTargetClassLiteral(lit, mappings, targetIndex, targets)) changed = true
                                }
                            } else if (pair.nameAsString == "value") {
                                for (expr in pair.value.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java)) {
                                    resolveMixinTargetFqn(cu, expr.typeAsString, mappings, targetIndex)?.let { targets += it }
                                }
                                if (pair.value !is ArrayInitializerExpr && pair.value !is com.github.javaparser.ast.expr.ClassExpr) {
                                    val raw = pair.value.toString().removeSuffix(".class").trim()
                                    resolveMixinTargetFqn(cu, raw, mappings, targetIndex)?.let { targets += it }
                                }
                            }
                        }
                    }
                }
            }
        }
        val fallbackTarget = targetsByClass.values.firstOrNull { it.isNotEmpty() }?.firstOrNull()

        fun primaryTargetFor(node: com.github.javaparser.ast.Node): String? {
            var cur: ClassOrInterfaceDeclaration? = node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            while (cur != null) {
                targetsByClass[cur]?.firstOrNull()?.let { return it }
                cur = cur.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            }
            return fallbackTarget
        }

        // C. Remap @Shadow fields & methods on @Mixin classes against 1.18.2 target bytecode
        for ((cls, targets) in targetsByClass) {
            val primaryTarget = targets.firstOrNull() ?: continue
            if (!targetIndex.has(primaryTarget)) continue
            if (remapShadowMembers(cls, cu, primaryTarget, mappings, targetIndex)) {
                changed = true
            }
        }

        // D. Rewrite Mixin target strings in @Inject/@Redirect/@ModifyArg/@At/etc.
        for (ann in cu.findAll(AnnotationExpr::class.java)) {
            val simple = ann.nameAsString.substringAfterLast('.')
            if (simple !in setOf("Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant", "Overwrite", "Accessor", "Invoker", "At")) {
                continue
            }
            val primaryTarget = primaryTargetFor(ann)
            val targetLiterals: List<StringLiteralExpr> = when {
                ann is SingleMemberAnnotationExpr -> ann.memberValue.findAll(StringLiteralExpr::class.java)
                ann is NormalAnnotationExpr -> ann.pairs
                    .filter { p -> p.nameAsString in setOf("method", "target") || (simple in setOf("Accessor", "Invoker", "Overwrite") && p.nameAsString == "value") }
                    .flatMap { it.value.findAll(StringLiteralExpr::class.java) }
                else -> emptyList()
            }
            for (lit in targetLiterals) {
                val raw = lit.asString()
                val updated = rewriteMixinTargetString(raw, primaryTarget, mappings, targetIndex)
                if (updated != raw) {
                    lit.setString(updated)
                    changed = true
                }
            }
        }

        // E. Generic bytecode-driven Mixin structural retargeting & dead-target pruning
        for ((cls, targets) in targetsByClass) {
            val primaryTarget = targets.firstOrNull() ?: continue
            if (!targetIndex.has(primaryTarget)) continue
            if (retargetAndPruneMixinMethods(cls, primaryTarget, mappings, targetIndex, targetJar, cu, addImports)) {
                changed = true
            }
        }
        return changed
    }

    private fun resolveMixinTargetFqn(
        cu: CompilationUnit,
        raw: String,
        mappings: Forge1165To1182Mappings,
        targetIndex: Forge1165SdkIndex,
    ): String? {
        val fqn = if ('.' in raw) raw else cu.imports.firstOrNull { !it.isAsterisk && it.nameAsString.endsWith(".$raw") }?.nameAsString ?: return null
        return mappings.mapClassName(fqn, targetIndex)
    }

    private fun flattenStringLiteralConcat(expr: Expression): String? {
        return when (expr) {
            is StringLiteralExpr -> expr.asString()
            is BinaryExpr -> if (expr.operator == BinaryExpr.Operator.PLUS) {
                val left = flattenStringLiteralConcat(expr.left) ?: return null
                val right = flattenStringLiteralConcat(expr.right) ?: return null
                left + right
            } else null
            else -> null
        }
    }

    private fun remapMixinTargetClassLiteral(
        lit: StringLiteralExpr,
        mappings: Forge1165To1182Mappings,
        targetIndex: Forge1165SdkIndex,
        outTargets: MutableList<String>,
    ): Boolean {
        val raw = lit.asString()
        val usesSlash = '/' in raw
        val normalized = raw.replace('/', '.')
        val anonMatch = Regex("""^(.*?)(\$\d+)$""").find(normalized)
        val outerOld = anonMatch?.groupValues?.get(1) ?: normalized
        val anonSuffix = anonMatch?.groupValues?.get(2) ?: ""
        val mappedOuter = mappings.mapClassName(outerOld, targetIndex)
        val mappedFqn = "$mappedOuter$anonSuffix"
        outTargets += mappedFqn
        val finalStr = if (usesSlash) mappedFqn.replace('.', '/') else mappedFqn
        return if (finalStr != raw) {
            lit.setString(finalStr)
            true
        } else false
    }

    private fun resolveTypeDesc1182(
        type: Type,
        cu: CompilationUnit,
        mappings: Forge1165To1182Mappings,
        targetIndex: Forge1165SdkIndex,
    ): String {
        return when (type) {
            is PrimitiveType -> when (type.type) {
                PrimitiveType.Primitive.BOOLEAN -> "Z"
                PrimitiveType.Primitive.BYTE -> "B"
                PrimitiveType.Primitive.SHORT -> "S"
                PrimitiveType.Primitive.CHAR -> "C"
                PrimitiveType.Primitive.INT -> "I"
                PrimitiveType.Primitive.LONG -> "J"
                PrimitiveType.Primitive.FLOAT -> "F"
                PrimitiveType.Primitive.DOUBLE -> "D"
            }
            is VoidType -> "V"
            is ArrayType -> "[" + resolveTypeDesc1182(type.componentType, cu, mappings, targetIndex)
            is ClassOrInterfaceType -> {
                val rawName = type.nameWithScope.substringBefore('<')
                val resolved = if ('.' in rawName) {
                    if (targetIndex.has(rawName) || rawName.startsWith("java.") || rawName.startsWith("net.") || rawName.startsWith("com.") || rawName.startsWith("org.") || rawName.startsWith("io.")) {
                        rawName
                    } else {
                        val first = rawName.substringBefore('.')
                        val imp = cu.imports.firstOrNull { !it.isAsterisk && it.nameAsString.endsWith(".$first") }?.nameAsString
                        if (imp != null) "$imp\$${rawName.substringAfter('.').replace('.', '$')}" else rawName
                    }
                } else {
                    cu.imports.firstOrNull { !it.isAsterisk && it.nameAsString.endsWith(".$rawName") }?.nameAsString
                        ?: cu.imports.filter { it.isAsterisk }
                            .map { "${it.nameAsString}.$rawName" }
                            .firstOrNull { targetIndex.has(it) || targetIndex.has(mappings.mapClassName(it, targetIndex)) }
                        ?: when (rawName) {
                            "String", "Object", "Integer", "Long", "Double", "Float", "Boolean", "Byte", "Short", "Character", "Class", "Runnable", "Throwable" -> "java.lang.$rawName"
                            "List", "Map", "Set", "Collection", "Random", "Optional", "UUID" -> "java.util.$rawName"
                            else -> rawName
                        }
                }
                val mapped = mappings.mapClassName(resolved, targetIndex).replace('.', '/')
                "L$mapped;"
            }
            else -> ""
        }
    }

    private fun remapShadowMembers(
        cls: ClassOrInterfaceDeclaration,
        cu: CompilationUnit,
        primaryTarget: String,
        mappings: Forge1165To1182Mappings,
        targetIndex: Forge1165SdkIndex,
    ): Boolean {
        var changed = false
        val fieldRenames = linkedMapOf<String, String>()
        val claimedFields = mutableSetOf<String>()
        val shadowFieldVars = IdentityHashMap<com.github.javaparser.ast.body.VariableDeclarator, Boolean>()
        val targetDeclaredFields = targetIndex.declaredFields(primaryTarget)

        for (fd in cls.fields) {
            if (fd.annotations.none { it.nameAsString.substringAfterLast('.') == "Shadow" }) continue
            val desc = resolveTypeDesc1182(fd.commonType, cu, mappings, targetIndex)
            for (v in fd.variables) {
                val oldName = v.nameAsString
                shadowFieldVars[v] = true
                val existing = targetIndex.findField(primaryTarget, oldName)
                if (existing != null && (desc.isEmpty() || existing.desc == desc)) {
                    claimedFields += oldName
                    continue
                }
                val mapped = mappings.mapField(primaryTarget, oldName, targetIndex)
                if (mapped != null) {
                    val mTarget = targetIndex.findField(primaryTarget, mapped.mojName)
                    if (mTarget != null && (desc.isEmpty() || mTarget.desc == desc)) {
                        fieldRenames[oldName] = mapped.mojName
                        claimedFields += mapped.mojName
                        continue
                    }
                }
                if (desc.isNotEmpty()) {
                    val uniqueByDesc = targetDeclaredFields.filter { it.desc == desc && it.name !in claimedFields }
                    if (uniqueByDesc.size == 1) {
                        val hit = uniqueByDesc.single().name
                        fieldRenames[oldName] = hit
                        claimedFields += hit
                    }
                }
            }
        }

        val methodRenames = linkedMapOf<Pair<String, Int>, String>()
        val shadowMethodDecls = IdentityHashMap<MethodDeclaration, Boolean>()
        for (md in cls.methods) {
            if (md.annotations.none { it.nameAsString.substringAfterLast('.') == "Shadow" }) continue
            val oldName = md.nameAsString
            val arity = md.parameters.size
            val paramDescs = md.parameters.joinToString("") { p -> resolveTypeDesc1182(p.type, cu, mappings, targetIndex) }
            val paramsStr = "($paramDescs)"
            val existing = if (paramsStr.isNotEmpty()) targetIndex.findMethod(primaryTarget, oldName, paramsStr) else null
            if (existing != null || targetIndex.findMethodByArity(primaryTarget, oldName, arity).isNotEmpty()) continue
            val mappedList = mappings.mapMethod(primaryTarget, oldName, arity, targetIndex)
            val best = mappedList.firstOrNull { it.desc.startsWith(paramsStr) } ?: mappedList.singleOrNull()
            if (best != null && best.mojName != oldName) {
                methodRenames[oldName to arity] = best.mojName
                shadowMethodDecls[md] = true
            }
        }

        // Apply simultaneous field renames so swapped names (message -> description, wrappedText -> message) don't collide
        if (fieldRenames.isNotEmpty()) {
            val neUpdates = mutableListOf<Pair<NameExpr, String>>()
            val faUpdates = mutableListOf<Pair<FieldAccessExpr, String>>()
            for (ne in cls.findAll(NameExpr::class.java)) {
                val targetName = fieldRenames[ne.nameAsString] ?: continue
                val parent = ne.parentNode.orElse(null)
                if (parent is FieldAccessExpr && parent.nameAsString == ne.nameAsString && parent.scope !== ne) continue
                if (isShadowedByLocalOrParam(ne)) continue
                neUpdates += ne to targetName
            }
            for (fa in cls.findAll(FieldAccessExpr::class.java)) {
                if (fa.scope !is ThisExpr) continue
                val targetName = fieldRenames[fa.nameAsString] ?: continue
                faUpdates += fa to targetName
            }
            for (v in shadowFieldVars.keys) {
                val targetName = fieldRenames[v.nameAsString] ?: continue
                if (v.nameAsString != targetName) {
                    v.setName(targetName)
                    changed = true
                }
            }
            for ((ne, targetName) in neUpdates) {
                if (ne.nameAsString != targetName) {
                    ne.setName(targetName)
                    changed = true
                }
            }
            for ((fa, targetName) in faUpdates) {
                if (fa.nameAsString != targetName) {
                    fa.setName(targetName)
                    changed = true
                }
            }
        }

        // Apply simultaneous method renames
        if (methodRenames.isNotEmpty()) {
            val callUpdates = mutableListOf<Pair<MethodCallExpr, String>>()
            for (call in cls.findAll(MethodCallExpr::class.java)) {
                val sc = call.scope.orElse(null)
                if (sc != null && sc !is ThisExpr) continue
                val targetName = methodRenames[call.nameAsString to call.arguments.size] ?: continue
                callUpdates += call to targetName
            }
            for (md in shadowMethodDecls.keys) {
                val targetName = methodRenames[md.nameAsString to md.parameters.size] ?: continue
                if (md.nameAsString != targetName) {
                    md.setName(targetName)
                    changed = true
                }
            }
            for ((call, targetName) in callUpdates) {
                if (call.nameAsString != targetName) {
                    call.setName(targetName)
                    changed = true
                }
            }
        }
        return changed
    }

    private fun isShadowedByLocalOrParam(ne: NameExpr): Boolean {
        val name = ne.nameAsString
        val method = ne.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (method.parameters.any { it.nameAsString == name }) return true
        val lam = ne.findAncestor(LambdaExpr::class.java).orElse(null)
        if (lam != null && lam.parameters.any { it.nameAsString == name }) return true
        return method.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { v ->
            v.nameAsString == name &&
                v.begin.isPresent && ne.begin.isPresent &&
                v.begin.get().line <= ne.begin.get().line &&
                v.findAncestor(MethodDeclaration::class.java).orElse(null) === method
        }
    }

    private fun rewriteMixinTargetString(
        raw: String,
        primaryTarget: String?,
        mappings: Forge1165To1182Mappings,
        targetIndex: Forge1165SdkIndex,
    ): String {
        // Pattern 1: Lpkg/Class;->member or Lpkg/Class;member
        if (raw.startsWith("L")) {
            val semi = raw.indexOf(';')
            if (semi > 1) {
                val oldOwner = raw.substring(1, semi).replace('/', '.')
                val newOwner = mappings.mapClassName(oldOwner, targetIndex)
                val afterSemi = raw.substring(semi + 1)
                val memberPart = if (afterSemi.startsWith("->")) afterSemi.substring(2) else afterSemi
                val rewritten = rewriteMemberPart(newOwner, memberPart, mappings, targetIndex)
                if (rewritten != null) {
                    return "L${newOwner.replace('.', '/')};$rewritten"
                }
            }
        }
        // Pattern 2: pkg/Class.member(desc)ret or pkg/Class.field:Ltype; (dot syntax)
        val parenIdx = raw.indexOf('(')
        val colonIdx = raw.indexOf(':')
        val boundary = listOf(parenIdx, colonIdx).filter { it > 0 }.minOrNull()
        val dotBeforeBoundary = if (boundary != null) raw.lastIndexOf('.', boundary) else -1
        if (dotBeforeBoundary > 0 && '/' in raw.substring(0, dotBeforeBoundary)) {
            val oldOwner = raw.substring(0, dotBeforeBoundary).replace('/', '.')
            val newOwner = mappings.mapClassName(oldOwner, targetIndex)
            val memberPart = raw.substring(dotBeforeBoundary + 1)
            val rewritten = rewriteMemberPart(newOwner, memberPart, mappings, targetIndex)
            if (rewritten != null) {
                return "L${newOwner.replace('.', '/')};$rewritten"
            }
        }
        // Pattern 3: method = "oldMethod(Lold/Type;)V" or "oldMethod"
        if (primaryTarget != null && '(' in raw && raw.indexOf('(') > 0 && ' ' !in raw) {
            val paren = raw.indexOf('(')
            val mName = raw.substring(0, paren)
            val mDesc = remapDescriptor(raw.substring(paren), mappings, targetIndex)
            if (mName == "<init>") return "<init>$mDesc"
            val arity = Forge1165SdkIndex.descriptorArity(mDesc)
            val resolved = mappings.mapMethod(primaryTarget, mName, arity, targetIndex)
            val best = resolved.firstOrNull { it.desc == mDesc } ?: resolved.singleOrNull()
            if (best != null) return "${best.mojName}${best.desc}"
            return "$mName$mDesc"
        }
        if (primaryTarget != null && Regex("""[A-Za-z_][A-Za-z0-9_]*""").matches(raw)) {
            val matches = mappings.mapMethod(primaryTarget, raw, 0, targetIndex)
                .ifEmpty {
                    (0..12).flatMap { ar -> mappings.mapMethod(primaryTarget, raw, ar, targetIndex) }
                }
            val distinctNames = matches.map { it.mojName }.distinct()
            if (distinctNames.size == 1) return distinctNames.single()
        }
        return raw
    }

    private fun rewriteMemberPart(
        newOwner: String,
        memberPart: String,
        mappings: Forge1165To1182Mappings,
        targetIndex: Forge1165SdkIndex,
    ): String? {
        val paren = memberPart.indexOf('(')
        if (paren > 0) {
            val mName = memberPart.substring(0, paren)
            val mDesc = remapDescriptor(memberPart.substring(paren), mappings, targetIndex)
            if (mName == "<init>") return "<init>$mDesc"
            val arity = Forge1165SdkIndex.descriptorArity(mDesc)
            val resolved = mappings.mapMethod(newOwner, mName, arity, targetIndex)
            val best = resolved.firstOrNull { it.desc == mDesc } ?: resolved.singleOrNull()
            val finalName = best?.mojName ?: mName
            val finalDesc = best?.desc ?: mDesc
            val mParams = finalDesc.substring(0, finalDesc.indexOf(')') + 1)
            if (targetIndex.has(newOwner) && targetIndex.findMethod(newOwner, finalName, mParams) == null) {
                val byName = targetIndex.findMethodsByName(newOwner, finalName)
                if (byName.size == 1) {
                    val only = byName.single()
                    return "${only.name}${only.desc}"
                }
                if (!newOwner.startsWith("net.minecraft.") && !newOwner.startsWith("net.minecraftforge.")) {
                    val caseHits = targetIndex.ancestors(newOwner).flatMap { anc ->
                        targetIndex.declaredMethods(anc).filter { m ->
                            m.name.equals(mName, ignoreCase = true) && m.arity == arity
                        }
                    }.distinctBy { it.name to it.desc }
                    if (caseHits.size == 1) {
                        val hit = caseHits.single()
                        return "${hit.name}${hit.desc}"
                    }
                }
            }
            return "$finalName$finalDesc"
        }
        val colon = memberPart.indexOf(':')
        if (colon > 0) {
            val fName = memberPart.substring(0, colon)
            val fType = remapDescriptor(memberPart.substring(colon + 1), mappings, targetIndex)
            val resolved = mappings.mapField(newOwner, fName, targetIndex)
            val finalName = resolved?.mojName ?: fName
            return "$finalName:$fType"
        }
        return null
    }

    private fun retargetAndPruneMixinMethods(
        cls: ClassOrInterfaceDeclaration,
        primaryTarget: String,
        mappings: Forge1165To1182Mappings,
        targetIndex: Forge1165SdkIndex,
        targetJar: Path?,
        cu: CompilationUnit,
        addImports: MutableSet<String>,
    ): Boolean {
        var changed = false
        val injectorNames = setOf("Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant")
        val usedRedirects = mutableSetOf<Triple<String, String, Int>>()

        fun findMatchingTargetMethod(spec: String): Forge1165SdkIndex.Member? {
            val paren = spec.indexOf('(')
            val mName = if (paren > 0) spec.substring(0, paren) else spec
            val mParams = if (paren > 0 && ')' in spec) spec.substring(paren, spec.indexOf(')') + 1) else null
            return if (mName == "<init>") {
                val ctors = targetIndex.constructors(primaryTarget)
                if (mParams != null) ctors.firstOrNull { it.params == mParams } else ctors.singleOrNull()
            } else {
                if (mParams != null) targetIndex.findMethod(primaryTarget, mName, mParams)
                else targetIndex.findMethodsByName(primaryTarget, mName).singleOrNull()
            }
        }

        fun hasTargetMethodInIndex(spec: String): Boolean {
            val paren = spec.indexOf('(')
            val mName = if (paren > 0) spec.substring(0, paren) else spec
            val mParams = if (paren > 0 && ')' in spec) spec.substring(paren, spec.indexOf(')') + 1) else null
            return if (mName == "<init>") {
                val ctors = targetIndex.constructors(primaryTarget)
                if (mParams != null) ctors.any { it.params == mParams } else ctors.isNotEmpty()
            } else {
                if (mParams != null) targetIndex.findMethod(primaryTarget, mName, mParams) != null
                else targetIndex.findMethodsByName(primaryTarget, mName).isNotEmpty()
            }
        }

        fun parseDescriptorDescriptors(desc: String): List<String> {
            val out = mutableListOf<String>()
            val end = desc.indexOf(')')
            if (!desc.startsWith("(") || end < 0) return out
            var i = 1
            while (i < end) {
                when (desc[i]) {
                    '[' -> {
                        val s = i
                        while (i < end && desc[i] == '[') i++
                        if (i < end && desc[i] == 'L') {
                            val semi = desc.indexOf(';', i)
                            if (semi < 0) break
                            out += desc.substring(s, semi + 1)
                            i = semi + 1
                        } else if (i < end) {
                            i++
                            out += desc.substring(s, i)
                        }
                    }
                    'L' -> {
                        val semi = desc.indexOf(';', i)
                        if (semi < 0) break
                        out += desc.substring(i, semi + 1)
                        i = semi + 1
                    }
                    else -> {
                        out += desc[i].toString()
                        i++
                    }
                }
            }
            return out
        }

        fun descToJavaType(desc: String): Pair<Type, String?> {
            return when {
                desc == "Z" -> PrimitiveType.booleanType() to null
                desc == "B" -> PrimitiveType.byteType() to null
                desc == "S" -> PrimitiveType.shortType() to null
                desc == "C" -> PrimitiveType.charType() to null
                desc == "I" -> PrimitiveType.intType() to null
                desc == "J" -> PrimitiveType.longType() to null
                desc == "F" -> PrimitiveType.floatType() to null
                desc == "D" -> PrimitiveType.doubleType() to null
                desc.startsWith("L") && desc.endsWith(";") -> {
                    val fqn = desc.substring(1, desc.length - 1).replace('/', '.').replace('$', '.')
                    val simple = fqn.substringAfterLast('.')
                    val outerSimple = fqn.substringBeforeLast('.').substringAfterLast('.')
                    val display = if ('$' in desc && outerSimple.firstOrNull()?.isUpperCase() == true) {
                        val outerFqn = desc.substring(1, desc.length - 1).substringBeforeLast('$').replace('/', '.').replace('$', '.')
                        "$outerSimple.$simple" to outerFqn
                    } else {
                        simple to fqn
                    }
                    StaticJavaParser.parseType(display.first) to display.second
                }
                else -> StaticJavaParser.parseType("Object") to null
            }
        }

        fun subsequenceMatchIndices(have: List<String>, target: List<String>): List<Int>? {
            val indices = mutableListOf<Int>()
            var h = 0
            for (t in target.indices) {
                if (h < have.size && have[h] == target[t]) {
                    indices += t
                    h++
                }
            }
            return if (h == have.size) indices else null
        }

        for (md in cls.methods.toList()) {
            val injAnn = md.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') in injectorNames } as? NormalAnnotationExpr
                ?: continue
            val injKind = injAnn.nameAsString.substringAfterLast('.')
            val methodPair = injAnn.pairs.firstOrNull { it.nameAsString == "method" } ?: continue
            val lits = methodPair.value.findAll(StringLiteralExpr::class.java)
            if (lits.isEmpty()) continue

            val validSpecs = lits.filter { hasTargetMethodInIndex(it.asString()) }
            if (validSpecs.isNotEmpty()) {
                if (methodPair.value is ArrayInitializerExpr && validSpecs.size < lits.size) {
                    if (validSpecs.size == 1) {
                        methodPair.setValue(StringLiteralExpr(validSpecs.single().asString()))
                    } else {
                        methodPair.setValue(ArrayInitializerExpr(NodeList(validSpecs.map { StringLiteralExpr(it.asString()) })))
                    }
                    changed = true
                }
                val targetSpec = validSpecs.singleOrNull()?.asString()
                if (injKind == "ModifyConstant" &&
                    targetJar != null && Files.isRegularFile(targetJar) &&
                    targetSpec != null
                ) {
                    val intPair = injAnn.pairs.firstOrNull { it.nameAsString == "constant" }
                        ?.value?.findAll(MemberValuePair::class.java)
                        ?.firstOrNull { it.nameAsString == "intValue" }
                    val rawInt = intPair?.value?.toString()?.trim()?.removeSuffix("L")?.removeSuffix("l")
                    val intVal = rawInt?.let { runCatching { Integer.decode(it) }.getOrNull() }
                    if (intVal != null && intVal >= 4096) {
                        val methodInts = findIntConstantsInMethod(targetJar, primaryTarget, targetSpec)
                        if (intVal !in methodInts) {
                            val uniquePow2 = methodInts.filter { it >= 4096 && Integer.bitCount(it) == 1 }.distinct()
                            if (uniquePow2.size == 1) {
                                intPair.setValue(StaticJavaParser.parseExpression("0x" + Integer.toHexString(uniquePow2.single())))
                                changed = true
                            }
                        }
                    }
                }
                // Align @Inject parameter signature when target method gained arguments in 1.18.2
                if (injKind == "Inject" && targetSpec != null) {
                    val targetM = findMatchingTargetMethod(targetSpec)
                    if (targetM != null) {
                        val expectedDescs = parseDescriptorDescriptors(targetM.desc)
                        val ciStart = md.parameters.indexOfFirst {
                            it.typeAsString.startsWith("CallbackInfo")
                        }.let { if (it >= 0) it else md.parameters.size }
                        val prefixParams = md.parameters.subList(0, ciStart)
                        val prefixDescs = prefixParams.map { resolveTypeDesc1182(it.type, cu, mappings, targetIndex) }
                        if (prefixDescs.size < expectedDescs.size) {
                            val matchedPositions = subsequenceMatchIndices(prefixDescs, expectedDescs)
                            if (matchedPositions != null) {
                                val matchedSet = matchedPositions.toSet()
                                val existingNames = md.parameters.map { it.nameAsString }.toMutableSet()
                                val newPrefix = NodeList<Parameter>()
                                var hIdx = 0
                                for (tIdx in expectedDescs.indices) {
                                    if (tIdx in matchedSet) {
                                        newPrefix.add(prefixParams[hIdx++].clone())
                                    } else {
                                        val (pType, imp) = descToJavaType(expectedDescs[tIdx])
                                        var pName = "mpArg$tIdx"
                                        while (!existingNames.add(pName)) pName += "_"
                                        newPrefix.add(Parameter(pType, pName))
                                        if (imp != null && '.' in imp) addImports += imp
                                    }
                                }
                                for (k in ciStart until md.parameters.size) {
                                    newPrefix.add(md.getParameter(k).clone())
                                }
                                md.setParameters(newPrefix)
                                changed = true
                            }
                        } else if (prefixDescs.size > expectedDescs.size) {
                            val matchedPositions = subsequenceMatchIndices(expectedDescs, prefixDescs)
                            if (matchedPositions != null) {
                                val matchedSet = matchedPositions.toSet()
                                val droppedParams = prefixParams.filterIndexed { idx, _ -> idx !in matchedSet }
                                val newParams = NodeList<Parameter>()
                                for (idx in matchedPositions) {
                                    newParams.add(prefixParams[idx].clone())
                                }
                                for (k in ciStart until md.parameters.size) {
                                    newParams.add(md.getParameter(k).clone())
                                }
                                md.body.ifPresent { body ->
                                    val usedNames = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                                    for (dp in droppedParams.reversed()) {
                                        if (dp.nameAsString in usedNames) {
                                            val defVal = when (dp.typeAsString) {
                                                "boolean" -> "false"
                                                "byte", "short", "int", "long", "char" -> "0"
                                                "float" -> "0.0F"
                                                "double" -> "0.0D"
                                                else -> "null"
                                            }
                                            body.addStatement(0, StaticJavaParser.parseStatement("${dp.typeAsString} ${dp.nameAsString} = $defVal;"))
                                        }
                                    }
                                }
                                md.setParameters(newParams)
                                changed = true
                            }
                        }
                    }
                }
                // Align @Redirect parameters & de-collide ordinals when distinct 1.16.5 calls merged in 1.18.2 (e.g. color3f + color4f -> setShaderColor)
                if (injKind == "Redirect" && targetSpec != null) {
                    val atAnn = injAnn.findAll(NormalAnnotationExpr::class.java).firstOrNull { it.nameAsString.substringAfterLast('.') == "At" }
                    val atTarget = atAnn?.pairs?.firstOrNull { it.nameAsString == "target" }?.value?.let { it as? StringLiteralExpr }?.asString()
                    if (atTarget != null && atTarget.startsWith("L") && ";" in atTarget && "(" in atTarget) {
                        val semi = atTarget.indexOf(';')
                        val atOwner = atTarget.substring(1, semi).replace('/', '.')
                        val atMember = atTarget.substring(semi + 1).removePrefix("->")
                        val pIdx = atMember.indexOf('(')
                        if (pIdx > 0) {
                            val atName = atMember.substring(0, pIdx)
                            val atDesc = atMember.substring(pIdx)
                            val atParamsOnly = atDesc.substring(0, atDesc.indexOf(')') + 1)
                            val targetMember = targetIndex.findMethod(atOwner, atName, atParamsOnly)
                            val expectedParamDescs = parseDescriptorDescriptors(atDesc).toMutableList()
                            if (targetMember != null && !targetMember.isStatic) {
                                expectedParamDescs.add(0, "L${atOwner.replace('.', '/')};")
                            }
                            val handlerDescs = md.parameters.map { resolveTypeDesc1182(it.type, cu, mappings, targetIndex) }
                            if (handlerDescs.size < expectedParamDescs.size) {
                                val matchedPositions = subsequenceMatchIndices(handlerDescs, expectedParamDescs)
                                if (matchedPositions != null) {
                                    val matchedSet = matchedPositions.toSet()
                                    val oldParams = md.parameters.map { it.clone() }
                                    val existingNames = oldParams.map { it.nameAsString }.toMutableSet()
                                    val newParams = NodeList<Parameter>()
                                    val insertedNames = mutableListOf<String>()
                                    var hIdx = 0
                                    for (tIdx in expectedParamDescs.indices) {
                                        if (tIdx in matchedSet) {
                                            newParams.add(oldParams[hIdx++])
                                        } else {
                                            val (pType, imp) = descToJavaType(expectedParamDescs[tIdx])
                                            var pName = "mpArg$tIdx"
                                            while (!existingNames.add(pName)) pName += "_"
                                            newParams.add(Parameter(pType, pName))
                                            insertedNames += pName
                                            if (imp != null && '.' in imp) addImports += imp
                                        }
                                    }
                                    md.setParameters(newParams)
                                    val isStaticCall = targetMember?.isStatic == true
                                    val expectedCallArgs = expectedParamDescs.size - (if (isStaticCall) 0 else 1)
                                    if (insertedNames.isNotEmpty()) {
                                        for (bodyCall in md.findAll(MethodCallExpr::class.java)) {
                                            if (bodyCall.nameAsString == atName) {
                                                if (bodyCall.arguments.size < expectedCallArgs) {
                                                    insertedNames.forEach { bodyCall.addArgument(NameExpr(it)) }
                                                } else if (atOwner == "com.mojang.blaze3d.systems.RenderSystem" &&
                                                    atName == "setShaderColor" && bodyCall.arguments.size == 4 &&
                                                    bodyCall.getArgument(3).toString().let { it == "1.0F" || it == "1.0f" }
                                                ) {
                                                    bodyCall.setArgument(3, NameExpr(insertedNames.last()))
                                                }
                                            }
                                        }
                                    }
                                    changed = true
                                }
                            }
                        }
                        val ordPair = atAnn.pairs.firstOrNull { it.nameAsString == "ordinal" }
                        val ordVal = ordPair?.value?.toString()?.toIntOrNull()
                        if (ordVal != null) {
                            val key = Triple(targetSpec.substringBefore('('), atTarget, ordVal)
                            if (!usedRedirects.add(key)) {
                                val count = if (targetJar != null && Files.isRegularFile(targetJar)) {
                                    countBytecodeTargetOccurrences(targetJar, primaryTarget, targetSpec, isField = false, atTarget)
                                } else 0
                                val nextOrd = (0 until count).firstOrNull { cand ->
                                    Triple(targetSpec.substringBefore('('), atTarget, cand) !in usedRedirects
                                }
                                if (nextOrd != null) {
                                    ordPair.setValue(IntegerLiteralExpr(nextOrd.toString()))
                                    usedRedirects.add(Triple(targetSpec.substringBefore('('), atTarget, nextOrd))
                                    changed = true
                                } else {
                                    md.remove()
                                    changed = true
                                    continue
                                }
                            }
                        }
                    }
                }
                continue
            }

            // None of the declared targets exist on primaryTarget; apply generic retarget tiers
            val rawSpecs = lits.map { it.asString() }
            var retargeted: String? = null

            // Tier 1: Packet readPacketData -> <init>(Lnet/minecraft/network/FriendlyByteBuf;)V
            if (rawSpecs.any { it == "readPacketData" || it.startsWith("readPacketData(") } &&
                targetIndex.isSubtype(primaryTarget, "net.minecraft.network.protocol.Packet") &&
                targetIndex.constructors(primaryTarget).any { it.params == "(Lnet/minecraft/network/FriendlyByteBuf;)" }
            ) {
                retargeted = "<init>(Lnet/minecraft/network/FriendlyByteBuf;)V"
            }

            // Tier 2: Model <init> @ModifyConstant -> createBodyModel / createBodyLayer with matching bytecode constant
            if (retargeted == null && injAnn.nameAsString.substringAfterLast('.') == "ModifyConstant" &&
                rawSpecs.any { it == "<init>" || it.startsWith("<init>(") } &&
                targetIndex.isSubtype(primaryTarget, "net.minecraft.client.model.Model") &&
                targetJar != null && Files.isRegularFile(targetJar)
            ) {
                val floatConst = injAnn.pairs.firstOrNull { it.nameAsString == "constant" }
                    ?.value?.findAll(MemberValuePair::class.java)
                    ?.firstOrNull { it.nameAsString == "floatValue" }
                    ?.value?.let { parseNumericLiteral(it)?.toFloat() }
                val hit = findModelStaticFactoryWithConstant(targetJar, primaryTarget, floatConst)
                if (hit != null) {
                    retargeted = hit
                    if (!md.isStatic) md.addModifier(Modifier.Keyword.STATIC)
                }
            }

            // Tier 3: Bytecode call-site / field-site retargeting from @At(INVOKE/FIELD target = "...")
            if (retargeted == null && targetJar != null && Files.isRegularFile(targetJar)) {
                val atAnns = injAnn.findAll(NormalAnnotationExpr::class.java).filter { it.nameAsString.substringAfterLast('.') == "At" }
                for (at in atAnns) {
                    val atType = at.pairs.firstOrNull { it.nameAsString == "value" }?.value?.let { it as? StringLiteralExpr }?.asString() ?: continue
                    val targetStr = at.pairs.firstOrNull { it.nameAsString == "target" }?.value?.let { it as? StringLiteralExpr }?.asString() ?: continue
                    if (atType == "INVOKE" || atType == "FIELD") {
                        val hit = findUniqueMethodWithBytecodeTarget(targetJar, primaryTarget, isField = (atType == "FIELD"), targetStr = targetStr)
                        if (hit != null) {
                            retargeted = hit
                            break
                        }
                    }
                }
            }

            if (retargeted != null) {
                methodPair.setValue(StringLiteralExpr(retargeted))
                changed = true
            } else {
                // Tier 4: Dead vanilla target method no longer exists anywhere on primaryTarget
                md.remove()
                changed = true
            }
        }

        // Prune @Shadow members that do not exist in 1.18.2 target and now have zero references in cls
        if (changed) {
            for (fd in cls.fields.toList()) {
                if (fd.annotations.none { it.nameAsString.substringAfterLast('.') == "Shadow" }) continue
                for (v in fd.variables.toList()) {
                    val name = v.nameAsString
                    if (targetIndex.findField(primaryTarget, name) != null) continue
                    val stillReferenced = cls.methods.any { m ->
                        m.findAll(NameExpr::class.java).any { it.nameAsString == name } ||
                            m.findAll(FieldAccessExpr::class.java).any { it.nameAsString == name }
                    }
                    if (!stillReferenced) {
                        if (fd.variables.size == 1) fd.remove() else v.remove()
                    }
                }
            }
            for (md in cls.methods.toList()) {
                if (md.annotations.none { it.nameAsString.substringAfterLast('.') == "Shadow" }) continue
                val name = md.nameAsString
                val arity = md.parameters.size
                if (targetIndex.findMethodByArity(primaryTarget, name, arity).isNotEmpty()) continue
                val stillCalled = cls.methods.any { other ->
                    other !== md && other.findAll(MethodCallExpr::class.java).any { it.nameAsString == name && it.arguments.size == arity }
                }
                if (!stillCalled) md.remove()
            }
        }
        return changed
    }

    private fun findIntConstantsInMethod(targetJar: Path, className: String, methodSpec: String): Set<Int> = runCatching {
        val paren = methodSpec.indexOf('(')
        val wantName = if (paren > 0) methodSpec.substring(0, paren) else methodSpec
        val wantDesc = if (paren > 0) methodSpec.substring(paren) else null
        ZipFile(targetJar.toFile()).use { zip ->
            val entry = zip.getEntry("${className.replace('.', '/')}.class") ?: return@use emptySet()
            val cf = zip.getInputStream(entry).use { ClassFile(DataInputStream(it)) }
            val cp = cf.constPool
            val out = linkedSetOf<Int>()
            for (m in cf.methods) {
                if (m.name != wantName) continue
                if (wantDesc != null && m.descriptor != wantDesc) continue
                val codeAttr = m.codeAttribute ?: continue
                val iter = codeAttr.iterator()
                while (iter.hasNext()) {
                    val pos = iter.next()
                    when (iter.byteAt(pos)) {
                        Opcode.SIPUSH -> out += iter.s16bitAt(pos + 1)
                        Opcode.LDC -> {
                            val idx = iter.byteAt(pos + 1)
                            if (cp.getTag(idx) == ConstPool.CONST_Integer) out += cp.getIntegerInfo(idx)
                        }
                        Opcode.LDC_W -> {
                            val idx = iter.u16bitAt(pos + 1)
                            if (cp.getTag(idx) == ConstPool.CONST_Integer) out += cp.getIntegerInfo(idx)
                        }
                    }
                }
            }
            out
        }
    }.getOrDefault(emptySet())

    private fun findModelStaticFactoryWithConstant(targetJar: Path, className: String, floatVal: Float?): String? = runCatching {
        ZipFile(targetJar.toFile()).use { zip ->
            val entry = zip.getEntry("${className.replace('.', '/')}.class") ?: return@use null
            val cf = zip.getInputStream(entry).use { ClassFile(DataInputStream(it)) }
            val cp = cf.constPool
            for (m in cf.methods) {
                if ((m.accessFlags and AccessFlag.STATIC) == 0) continue
                if (m.name !in setOf("createBodyModel", "createBodyLayer")) continue
                if (floatVal == null) return@use m.name
                val codeAttr = m.codeAttribute ?: continue
                val iter = codeAttr.iterator()
                while (iter.hasNext()) {
                    val pos = iter.next()
                    val op = iter.byteAt(pos)
                    if (op == Opcode.LDC) {
                        val idx = iter.byteAt(pos + 1)
                        if (cp.getTag(idx) == ConstPool.CONST_Float && cp.getFloatInfo(idx) == floatVal) return@use m.name
                    } else if (op == Opcode.LDC_W) {
                        val idx = iter.u16bitAt(pos + 1)
                        if (cp.getTag(idx) == ConstPool.CONST_Float && cp.getFloatInfo(idx) == floatVal) return@use m.name
                    }
                }
            }
            null
        }
    }.getOrNull()

    private fun findUniqueMethodWithBytecodeTarget(
        targetJar: Path,
        className: String,
        isField: Boolean,
        targetStr: String,
    ): String? = runCatching {
        if (!targetStr.startsWith("L")) return@runCatching null
        val semi = targetStr.indexOf(';')
        if (semi <= 1) return@runCatching null
        val wantOwner = targetStr.substring(1, semi).replace('/', '.')
        val rest = targetStr.substring(semi + 1).removePrefix("->")
        val wantName: String
        val wantDesc: String?
        if (!isField) {
            val p = rest.indexOf('(')
            if (p <= 0) return@runCatching null
            wantName = rest.substring(0, p)
            wantDesc = rest.substring(p)
        } else {
            val c = rest.indexOf(':')
            if (c <= 0) return@runCatching null
            wantName = rest.substring(0, c)
            wantDesc = rest.substring(c + 1)
        }
        ZipFile(targetJar.toFile()).use { zip ->
            val entry = zip.getEntry("${className.replace('.', '/')}.class") ?: return@use null
            val cf = zip.getInputStream(entry).use { ClassFile(DataInputStream(it)) }
            val cp = cf.constPool
            val matched = linkedSetOf<String>()
            for (m in cf.methods) {
                if ((m.accessFlags and (AccessFlag.BRIDGE or AccessFlag.SYNTHETIC)) != 0) continue
                val codeAttr = m.codeAttribute ?: continue
                val iter = codeAttr.iterator()
                while (iter.hasNext()) {
                    val pos = iter.next()
                    val op = iter.byteAt(pos)
                    val hit = when {
                        !isField && op in intArrayOf(Opcode.INVOKEVIRTUAL, Opcode.INVOKESPECIAL, Opcode.INVOKESTATIC) -> {
                            val idx = iter.u16bitAt(pos + 1)
                            cp.getMethodrefClassName(idx) == wantOwner &&
                                cp.getMethodrefName(idx) == wantName &&
                                cp.getMethodrefType(idx) == wantDesc
                        }
                        !isField && op == Opcode.INVOKEINTERFACE -> {
                            val idx = iter.u16bitAt(pos + 1)
                            cp.getInterfaceMethodrefClassName(idx) == wantOwner &&
                                cp.getInterfaceMethodrefName(idx) == wantName &&
                                cp.getInterfaceMethodrefType(idx) == wantDesc
                        }
                        isField && op in intArrayOf(Opcode.GETFIELD, Opcode.PUTFIELD, Opcode.GETSTATIC, Opcode.PUTSTATIC) -> {
                            val idx = iter.u16bitAt(pos + 1)
                            cp.getFieldrefClassName(idx) == wantOwner &&
                                cp.getFieldrefName(idx) == wantName &&
                                cp.getFieldrefType(idx) == wantDesc
                        }
                        else -> false
                    }
                    if (hit) {
                        matched += "${m.name}${m.descriptor}"
                        break
                    }
                }
            }
            if (matched.size == 1) matched.single() else null
        }
    }.getOrNull()

    private fun countBytecodeTargetOccurrences(
        targetJar: Path,
        className: String,
        methodSpec: String,
        isField: Boolean,
        targetStr: String,
    ): Int = runCatching {
        if (!targetStr.startsWith("L")) return@runCatching 0
        val semi = targetStr.indexOf(';')
        if (semi <= 1) return@runCatching 0
        val wantOwner = targetStr.substring(1, semi).replace('/', '.')
        val rest = targetStr.substring(semi + 1).removePrefix("->")
        val wantName: String
        val wantDesc: String?
        if (!isField) {
            val p = rest.indexOf('(')
            if (p <= 0) return@runCatching 0
            wantName = rest.substring(0, p)
            wantDesc = rest.substring(p)
        } else {
            val c = rest.indexOf(':')
            if (c <= 0) return@runCatching 0
            wantName = rest.substring(0, c)
            wantDesc = rest.substring(c + 1)
        }
        val paren = methodSpec.indexOf('(')
        val wantMName = if (paren > 0) methodSpec.substring(0, paren) else methodSpec
        val wantMDesc = if (paren > 0) methodSpec.substring(paren) else null
        ZipFile(targetJar.toFile()).use { zip ->
            val entry = zip.getEntry("${className.replace('.', '/')}.class") ?: return@use 0
            val cf = zip.getInputStream(entry).use { ClassFile(DataInputStream(it)) }
            val cp = cf.constPool
            var count = 0
            for (m in cf.methods) {
                if (m.name != wantMName) continue
                if (wantMDesc != null && m.descriptor != wantMDesc) continue
                val codeAttr = m.codeAttribute ?: continue
                val iter = codeAttr.iterator()
                while (iter.hasNext()) {
                    val pos = iter.next()
                    val op = iter.byteAt(pos)
                    val hit = when {
                        !isField && op in intArrayOf(Opcode.INVOKEVIRTUAL, Opcode.INVOKESPECIAL, Opcode.INVOKESTATIC) -> {
                            val idx = iter.u16bitAt(pos + 1)
                            cp.getMethodrefClassName(idx) == wantOwner &&
                                cp.getMethodrefName(idx) == wantName &&
                                cp.getMethodrefType(idx) == wantDesc
                        }
                        !isField && op == Opcode.INVOKEINTERFACE -> {
                            val idx = iter.u16bitAt(pos + 1)
                            cp.getInterfaceMethodrefClassName(idx) == wantOwner &&
                                cp.getInterfaceMethodrefName(idx) == wantName &&
                                cp.getInterfaceMethodrefType(idx) == wantDesc
                        }
                        isField && op in intArrayOf(Opcode.GETFIELD, Opcode.PUTFIELD, Opcode.GETSTATIC, Opcode.PUTSTATIC) -> {
                            val idx = iter.u16bitAt(pos + 1)
                            cp.getFieldrefClassName(idx) == wantOwner &&
                                cp.getFieldrefName(idx) == wantName &&
                                cp.getFieldrefType(idx) == wantDesc
                        }
                        else -> false
                    }
                    if (hit) count++
                }
            }
            count
        }
    }.getOrDefault(0)

    private fun remapDescriptor(
        desc: String,
        mappings: Forge1165To1182Mappings,
        targetIndex: Forge1165SdkIndex,
    ): String = Regex("""L([^;]+);""").replace(desc) { m ->
        val mapped = mappings.mapClassName(m.groupValues[1].replace('/', '.'), targetIndex).replace('.', '/')
        "L$mapped;"
    }

    fun rewriteWildcardImports(
        cu: CompilationUnit,
        addImports: MutableSet<String>,
        targetIndex: Forge1165SdkIndex? = null,
        mappings: Forge1165To1182Mappings? = null,
    ): Boolean {
        var changed = false
        val simpleRefs = if (targetIndex != null) {
            buildSet {
                for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                    if (t.scope.isEmpty) add(t.nameAsString)
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                    if (fa.scope is NameExpr) add(fa.scope.toString())
                }
                for (mc in cu.findAll(MethodCallExpr::class.java)) {
                    val sc = mc.scope.orElse(null)
                    if (sc is NameExpr) add(sc.nameAsString)
                }
            }
        } else {
            emptySet()
        }
        val explicitSimples = cu.imports.filter { !it.isAsterisk }.mapTo(HashSet()) { it.nameAsString.substringAfterLast('.') }
        for (imp in cu.imports.toList()) {
            if (!imp.isAsterisk) continue
            val pkg = imp.nameAsString
            if (imp.isStatic) {
                if (mappings != null) {
                    var mapped = mappings.mapClassName(pkg, targetIndex, dotInner = true)
                    if (mapped == pkg && '.' in pkg) {
                        val lastDot = pkg.lastIndexOf('.')
                        val asInner = pkg.substring(0, lastDot) + "$" + pkg.substring(lastDot + 1)
                        val innerMapped = mappings.mapClassName(asInner, targetIndex, dotInner = true)
                        if (innerMapped != asInner) mapped = innerMapped
                    }
                    if (mapped != pkg) {
                        imp.setName(mapped)
                        changed = true
                    }
                }
                continue
            }
            val targetPkg = WILDCARD_PACKAGE_MOVES[pkg] ?: continue
            if (targetIndex != null && targetPkg != pkg) {
                for (sym in simpleRefs) {
                    if (sym !in explicitSimples && !targetIndex.has("$targetPkg.$sym") && targetIndex.has("$pkg.$sym")) {
                        addImports += "$pkg.$sym"
                        changed = true
                    }
                }
            }
            if (targetPkg.endsWith(".KeyMapping")) {
                imp.remove()
                addImports += targetPkg
            } else if (targetPkg != pkg) {
                imp.setName(targetPkg)
            }
            changed = true
        }
        return changed
    }

    private fun buildIsterReturnStmt(rawExpr: Expression): String {
        var cur: Expression = rawExpr
        while (cur is com.github.javaparser.ast.expr.EnclosedExpr) cur = cur.inner
        if (cur is LambdaExpr && cur.parameters.isEmpty()) {
            val bodyExpr = when (val b = cur.body) {
                is ExpressionStmt -> b.expression
                is BlockStmt -> (b.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                else -> null
            }
            var inner = bodyExpr
            while (inner is com.github.javaparser.ast.expr.EnclosedExpr) inner = inner.inner
            if (inner is com.github.javaparser.ast.expr.MethodReferenceExpr && inner.identifier == "new") {
                return "return new ${inner.scope}();"
            }
            if (inner is LambdaExpr && inner.parameters.isEmpty()) {
                val innerBodyExpr = when (val ib = inner.body) {
                    is ExpressionStmt -> ib.expression
                    is BlockStmt -> (ib.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                    else -> null
                }
                if (innerBodyExpr != null) {
                    return "return $innerBodyExpr;"
                }
            }
        }
        return "try { return ((java.util.function.Supplier<java.util.concurrent.Callable<BlockEntityWithoutLevelRenderer>>) ($rawExpr)).get().call(); } catch (Exception e) { throw new RuntimeException(e); }"
    }

    /**
     * Phase E: Post-rename contract rewrites running after Phases C/D so rules match
     * canonical 1.18.2 Mojmap type and method names regardless of 1.16.5 MCP vs Official source naming.
     */
    fun applyPostRenameContractRewrites(
        cu: CompilationUnit,
        project: Path,
        sdkContext: Forge1165SdkContext,
        addImports: MutableSet<String>,
        targetAncestorsOf: (String) -> List<String>,
        enclosingClassOf: (com.github.javaparser.ast.Node) -> String?,
        sourceClassFqns: Set<String> = emptySet(),
        rootSupportPkg: String = "",
        neededSupports: MutableSet<String> = LinkedHashSet(),
        fieldTypeLookup: (String, String) -> String? = { _, _ -> null },
        methodReturnTypeLookup: (String, String) -> String? = { _, _ -> null },
        tileEntityClasses: Set<String> = emptySet(),
        sourceCtorParamTypes: Map<String, List<List<String>>> = emptyMap(),
        sourceMethodParamTypes: Map<Pair<String, String>, List<List<String>>> = emptyMap(),
    ): Boolean {
        var changed = false
        val mappings = sdkContext.mappings
        val targetIndex = sdkContext.targetIndex

        fun recordPublicFieldAt(owner: String, mojName: String) {
            if (targetIndex == null) return
            val member = targetIndex.findField(owner, mojName) ?: return
            if (!member.isVisible) {
                val srg = mappings.srgField(member.owner, mojName, targetIndex) ?: return
                sdkContext.recordAtEntry(project, "public ${member.owner} $srg # $mojName")
            }
        }

        val allClasses = cu.findAll(ClassOrInterfaceDeclaration::class.java)
        val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val classesBySimple = allClasses.associateBy { it.nameAsString }
        val pieceCache = HashMap<String, Boolean>()
        val templatePieceCache = HashMap<String, Boolean>()

        // 0. Ensure 1.18.2 vanilla registries are unfrozen during @Mod CONSTRUCT (inside constructors, never touching early Mixin-plugin <clinit>)
        val cuImportMap = cu.imports.filter { !it.isStatic && !it.isAsterisk }
            .associate { it.nameAsString.substringAfterLast('.') to it.nameAsString }
        val intrusiveFieldKinds = setOf("Block", "Item", "EntityType", "Fluid")
        for (cls in allClasses) {
            if (cls.isNestedType) continue
            val isModEntry = cls.annotations.any { it.name.asString() in setOf("Mod", "net.minecraftforge.fml.common.Mod") }
            if (!isModEntry) continue
            var touchedModCls = false
            if (cls.constructors.isEmpty()) {
                val ctor = cls.addConstructor(Modifier.Keyword.PUBLIC)
                ctor.body.addStatement(StaticJavaParser.parseStatement("RegistrySupport.unfreezeRegistries();"))
                touchedModCls = true
            } else {
                for (ctor in cls.constructors) {
                    val firstStmt = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                    if (firstStmt != null && firstStmt.isThis) continue
                    if ("RegistrySupport.unfreezeRegistries" in ctor.body.toString()) continue
                    val insertIdx = if (firstStmt != null) 1 else 0
                    ctor.body.statements.add(insertIdx, StaticJavaParser.parseStatement("RegistrySupport.unfreezeRegistries();"))
                    touchedModCls = true
                }
            }
            val hasStaticIntrusiveField = cls.fields.any { fd ->
                fd.isStatic && fd.variables.any { v ->
                    val init = v.initializer.orElse(null)
                    if (init == null || init is NullLiteralExpr) return@any false
                    val fSimple = v.typeAsString.substringBefore('<').substringBefore('[').substringAfterLast('.').trim()
                    if (fSimple in setOf("DeferredRegister", "RegistryObject", "IForgeRegistry", "ResourceLocation", "ResourceKey", "Tag", "TagKey")) {
                        return@any false
                    }
                    intrusiveFieldKinds.any { kind -> fieldMatchesRegisterKind(kind, fSimple, cuPkg, cuImportMap, targetAncestorsOf) }
                }
            }
            if (hasStaticIntrusiveField) {
                val alreadyStatic = cls.members.filterIsInstance<InitializerDeclaration>().any { initDecl ->
                    initDecl.isStatic && "RegistrySupport.unfreezeRegistries" in initDecl.body.toString()
                }
                if (!alreadyStatic) {
                    cls.members.add(0, InitializerDeclaration(true, StaticJavaParser.parseBlock("{ RegistrySupport.unfreezeRegistries(); }")))
                    touchedModCls = true
                }
            }
            if (touchedModCls) {
                neededSupports += "RegistrySupport"
                if (rootSupportPkg.isNotEmpty() && rootSupportPkg != cuPkg) {
                    addImports += "$rootSupportPkg.RegistrySupport"
                }
                changed = true
            }
        }

        fun isPieceClass(cls: ClassOrInterfaceDeclaration, seen: MutableSet<String> = HashSet()): Boolean =
            pieceCache.getOrPut(cls.nameAsString) {
                if (!seen.add(cls.nameAsString)) return@getOrPut false
                val anc = enclosingClassOf(cls)?.let(targetAncestorsOf).orEmpty()
                if ("net.minecraft.world.level.levelgen.structure.StructurePiece" in anc ||
                    cls.extendedTypes.any { it.nameAsString in setOf("StructurePiece", "TemplateStructurePiece", "ScatteredFeaturePiece") }
                ) return@getOrPut true
                val extSimple = cls.extendedTypes.firstOrNull()?.nameAsString?.substringBefore('<') ?: return@getOrPut false
                classesBySimple[extSimple]?.let { isPieceClass(it, seen) } == true
            }

        fun isTemplatePieceClass(cls: ClassOrInterfaceDeclaration, seen: MutableSet<String> = HashSet()): Boolean =
            templatePieceCache.getOrPut(cls.nameAsString) {
                if (!seen.add(cls.nameAsString)) return@getOrPut false
                val anc = enclosingClassOf(cls)?.let(targetAncestorsOf).orEmpty()
                if ("net.minecraft.world.level.levelgen.structure.TemplateStructurePiece" in anc ||
                    cls.extendedTypes.any { it.nameAsString == "TemplateStructurePiece" }
                ) return@getOrPut true
                val extSimple = cls.extendedTypes.firstOrNull()?.nameAsString?.substringBefore('<') ?: return@getOrPut false
                classesBySimple[extSimple]?.let { isTemplatePieceClass(it, seen) } == true
            }

        // 1. Nested Builder static call restore + Explicit LakeFeature disambiguation + Villager.LOGGER AT + Inner enums
        for (cls in allClasses) {
            val builderInner = cls.members.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull { it.nameAsString == "Builder" }
            if (builderInner != null) {
                val builderMethods = builderInner.methods.mapTo(HashSet()) { it.nameAsString }
                for (ne in cls.findAll(NameExpr::class.java).toList()) {
                    if (ne.nameAsString == "BiomeBuilder") {
                        val mc = ne.parentNode.orElse(null) as? MethodCallExpr
                        if (mc != null && mc.scope.orElse(null) === ne && mc.nameAsString in builderMethods) {
                            ne.setName("Builder")
                            changed = true
                        }
                    }
                }
            }
            val anc = enclosingClassOf(cls)?.let(targetAncestorsOf).orEmpty()
            if ("net.minecraft.world.entity.npc.Villager" in anc &&
                (cls.findAll(NameExpr::class.java).any { it.nameAsString == "LOGGER" } ||
                    cls.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any { it.scope.toString() == "LOGGER" })
            ) {
                recordPublicFieldAt("net.minecraft.world.entity.npc.Villager", "LOGGER")
            }
        }
        // Disambiguate simple type names imported from >= 2 wildcard packages (e.g. mod class colliding with new 1.18.2 vanilla class)
        val wildcardPkgs = cu.imports.filter { it.isAsterisk && !it.isStatic }.map { it.nameAsString }.distinct()
        if (wildcardPkgs.size >= 2 && sourceClassFqns.isNotEmpty()) {
            val explicitSimples = cu.imports.filter { !it.isAsterisk && !it.isStatic }.mapTo(HashSet()) { it.nameAsString.substringAfterLast('.') }
            val referencedSimples = LinkedHashSet<String>()
            cu.findAll(ObjectCreationExpr::class.java).forEach { referencedSimples += it.type.nameAsString }
            cu.findAll(ClassOrInterfaceType::class.java).forEach { if (it.scope.isEmpty) referencedSimples += it.nameAsString }
            cu.findAll(NameExpr::class.java).forEach { ne ->
                val p = ne.parentNode.orElse(null)
                if ((p is MethodCallExpr && p.scope.orElse(null) === ne) || (p is FieldAccessExpr && p.scope === ne)) {
                    if (ne.nameAsString.firstOrNull()?.isUpperCase() == true) referencedSimples += ne.nameAsString
                }
            }
            for (sym in referencedSimples) {
                if (sym in explicitSimples) continue
                val modHits = wildcardPkgs.map { "$it.$sym" }.filter { it in sourceClassFqns }
                if (modHits.size == 1 && targetIndex != null) {
                    val allHits = wildcardPkgs.count { "$it.$sym" in sourceClassFqns || targetIndex.has("$it.$sym") }
                    if (allHits >= 2) {
                        val modFqn = modHits.single()
                        if (cu.imports.none { !it.isAsterisk && it.nameAsString == modFqn }) {
                            cu.imports.add(com.github.javaparser.ast.ImportDeclaration(modFqn, false, false))
                            explicitSimples += sym
                            changed = true
                        }
                    }
                }
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val scStr = fa.scope.toString()
            when {
                fa.nameAsString == "RainType" && (scStr == "Biome" || scStr.endsWith(".Biome")) -> {
                    fa.setName("Precipitation")
                    changed = true
                }
                fa.nameAsString == "Category" && (scStr == "Biome" || scStr.endsWith(".Biome")) -> {
                    fa.setName("BiomeCategory")
                    changed = true
                }
                fa.nameAsString == "Group" && (scStr == "EquipmentSlot" || scStr.endsWith(".EquipmentSlot")) -> {
                    fa.setName("Type")
                    changed = true
                }
            }
        }

        // 2. Tree / Worldgen Feature & Structure Configs + Templates + BiomeSource
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            when {
                oce.type.nameAsString.endsWith("TreeConfigurationBuilder") && oce.arguments.size == 5 -> {
                    val a1Str = oce.getArgument(1).toString()
                    val a3Str = oce.getArgument(3).toString()
                    if (("StateProvider" in a1Str || "BlockStateProvider" in a1Str) && "TrunkPlacer" in a3Str) {
                        val a1 = oce.getArgument(1).clone()
                        val a2 = oce.getArgument(2).clone()
                        val a3 = oce.getArgument(3).clone()
                        oce.setArgument(1, a3)
                        oce.setArgument(2, a1)
                        oce.setArgument(3, a2)
                        changed = true
                    }
                }
                oce.type.nameAsString == "SpringConfiguration" && oce.arguments.size == 5 -> {
                    val a4 = oce.getArgument(4)
                    if (a4 is MethodCallExpr && "ImmutableSet" in a4.toString() && a4.nameAsString == "of") {
                        val argsStr = a4.arguments.joinToString(", ") { it.toString() }
                        oce.setArgument(4, StaticJavaParser.parseExpression("HolderSet.direct(Block::builtInRegistryHolder, $argsStr)"))
                        addImports += "net.minecraft.core.HolderSet"
                        addImports += "net.minecraft.world.level.block.Block"
                        changed = true
                    }
                }
                oce.type.nameAsString == "JigsawConfiguration" && oce.arguments.size == 2 -> {
                    val a0 = oce.getArgument(0)
                    if (a0 is LambdaExpr && a0.parameters.isEmpty()) {
                        fun isHolderFieldOrExpr(expr: Expression): Boolean {
                            val tStr = expr.toString().trim()
                            if ("Holder." in tStr) return true
                            if (targetIndex != null && expr is FieldAccessExpr && expr.scope is NameExpr) {
                                val scName = (expr.scope as NameExpr).nameAsString
                                val curImp = cu.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString.endsWith(".$scName") }?.nameAsString
                                    ?: "net.minecraft.data.worldgen.$scName"
                                val mem = targetIndex.findField(curImp, expr.nameAsString)
                                if (mem != null && mem.desc == "Lnet/minecraft/core/Holder;") return true
                            }
                            return false
                        }
                        val b = a0.body
                        val singleExpr = when (b) {
                            is ExpressionStmt -> b.expression
                            is BlockStmt -> (b.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                            else -> null
                        }
                        if (singleExpr != null) {
                            if (isHolderFieldOrExpr(singleExpr)) {
                                oce.setArgument(0, singleExpr.clone())
                                changed = true
                            } else if ("Holder" !in singleExpr.toString()) {
                                oce.setArgument(0, StaticJavaParser.parseExpression("Holder.direct($singleExpr)"))
                                addImports += "net.minecraft.core.Holder"
                                changed = true
                            }
                        } else if (b is BlockStmt) {
                            val rets = b.findAll(ReturnStmt::class.java).mapNotNull { it.expression.orElse(null) }
                            if (rets.isNotEmpty() && rets.all(::isHolderFieldOrExpr)) {
                                oce.setArgument(0, StaticJavaParser.parseExpression("((java.util.function.Supplier<Holder<StructureTemplatePool>>) ($a0)).get()"))
                                addImports += "net.minecraft.core.Holder"
                                addImports += "net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool"
                                changed = true
                            } else {
                                oce.setArgument(0, StaticJavaParser.parseExpression("Holder.direct(((java.util.function.Supplier<StructureTemplatePool>) ($a0)).get())"))
                                addImports += "net.minecraft.core.Holder"
                                addImports += "net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool"
                                changed = true
                            }
                        }
                    }
                }
            }
        }
        for (cls in allClasses) {
            if (cls.extendedTypes.any { it.nameAsString == "JigsawFeature" }) {
                for (ctor in cls.constructors) {
                    val sup = ctor.body.findFirst(ExplicitConstructorInvocationStmt::class.java).orElse(null)
                    if (sup != null && !sup.isThis && sup.arguments.size == 4) {
                        sup.addArgument(StaticJavaParser.parseExpression("_ctx -> true"))
                        changed = true
                    }
                }
            }
            val clsAnc = enclosingClassOf(cls)?.let(targetAncestorsOf).orEmpty()
            if ("net.minecraft.world.level.levelgen.feature.Feature" in clsAnc &&
                cls.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "RandomPatchConfiguration" }
            ) {
                for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = call.scope.orElse(null)
                    if (call.nameAsString == "place" && call.arguments.size == 4 &&
                        sc is FieldAccessExpr && sc.nameAsString == "blockPlacer"
                    ) {
                        val lvl = call.getArgument(0).clone()
                        val p = call.getArgument(1).clone()
                        val st = call.getArgument(2).clone()
                        call.replace(StaticJavaParser.parseExpression("$lvl.setBlock($p, $st, 2)"))
                        changed = true
                    }
                }
                for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.nameAsString == "stateProvider") {
                        val cfgExpr = fa.scope.clone()
                        fa.replace(
                            StaticJavaParser.parseExpression(
                                "((SimpleBlockConfiguration) $cfgExpr.feature().value().feature().value().config()).toPlace()"
                            )
                        )
                        addImports += "net.minecraft.world.level.levelgen.feature.configurations.SimpleBlockConfiguration"
                        changed = true
                    }
                }
            }
        }

        // Fix StructureFeatureManager local initialized with context.structureManager()
        for (vd in cu.findAll(VariableDeclarator::class.java).toList()) {
            if (vd.typeAsString == "StructureFeatureManager" &&
                vd.initializer.map { "structureManager()" in it.toString() }.orElse(false)
            ) {
                vd.setType(StaticJavaParser.parseType("StructureManager"))
                addImports += "net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager"
                changed = true
            }
        }

        // 3. StructurePiece / TemplateStructurePiece / StructurePieceAccessor
        val hasAddChildrenOverride = allClasses.any { cls ->
            isPieceClass(cls) && cls.methods.any { m ->
                m.nameAsString == "addChildren" && m.parameters.size == 3 &&
                    m.getParameter(1).typeAsString == "StructurePieceAccessor"
            }
        }
        if (hasAddChildrenOverride) {
            val accessorMethodNames = HashSet<String>()
            for (m in cu.findAll(MethodDeclaration::class.java)) {
                val pIdx = m.parameters.indexOfFirst { it.typeAsString == "List<StructurePiece>" }
                if (pIdx < 0) continue
                val pName = m.getParameter(pIdx).nameAsString
                val usesListOnly = m.findAll(MethodCallExpr::class.java).any { c ->
                    c.scope.map { it.toString() == pName }.orElse(false) &&
                        c.nameAsString !in setOf("add", "addPiece")
                } || m.findAll(com.github.javaparser.ast.stmt.ForEachStmt::class.java).any { it.iterable.toString() == pName }
                if (!usesListOnly) {
                    m.getParameter(pIdx).setType(StaticJavaParser.parseType("StructurePieceAccessor"))
                    addImports += "net.minecraft.world.level.levelgen.structure.StructurePieceAccessor"
                    accessorMethodNames += m.nameAsString
                    for (c in m.findAll(MethodCallExpr::class.java).toList()) {
                        if (c.nameAsString == "add" && c.arguments.size == 1 && c.scope.map { it.toString() == pName }.orElse(false)) {
                            c.setName("addPiece")
                        } else if (c.nameAsString == "findCollisionPiece" && c.arguments.size == 2 &&
                            c.scope.map { it.toString() == "StructurePiece" }.orElse(false) &&
                            c.getArgument(0).toString() == pName
                        ) {
                            c.setScope(NameExpr(pName))
                            c.setArguments(NodeList(c.getArgument(1).clone()))
                        }
                    }
                    changed = true
                }
            }
            if (accessorMethodNames.isNotEmpty()) {
                for (m in cu.findAll(MethodDeclaration::class.java)) {
                    val hasAccessor = m.parameters.any { it.typeAsString == "StructurePieceAccessor" }
                    if (!hasAccessor) continue
                    for (c in m.findAll(MethodCallExpr::class.java)) {
                        if (c.nameAsString in accessorMethodNames && c.arguments.any { it.toString() == "pieces" || it.toString() == "list" }) {
                            // already compatible once param changed
                        }
                    }
                }
            }
        }

        val addedLiquidCheckClasses = HashSet<String>()
        for (cls in allClasses) {
            if (!isPieceClass(cls)) continue
            for (m in cls.methods) {
                if (m.nameAsString in setOf("addAdditionalSaveData", "readAdditional") && m.parameters.size == 1 &&
                    m.getParameter(0).typeAsString in setOf("CompoundTag", "CompoundNBT")
                ) {
                    m.setName("addAdditionalSaveData")
                    val nbtParam = m.getParameter(0).clone()
                    m.setParameters(NodeList(Parameter(StaticJavaParser.parseType("StructurePieceSerializationContext"), "context"), nbtParam))
                    if (m.annotations.none { it.nameAsString == "Override" }) m.addAnnotation("Override")
                    m.body.ifPresent { b ->
                        for (supCall in b.findAll(MethodCallExpr::class.java).toList()) {
                            if (supCall.nameAsString in setOf("readAdditional", "addAdditionalSaveData") &&
                                supCall.arguments.size == 1 &&
                                supCall.scope.map { it is SuperExpr }.orElse(false)
                            ) {
                                supCall.setName("addAdditionalSaveData")
                                supCall.setArguments(NodeList(NameExpr("context"), supCall.getArgument(0).clone()))
                            }
                        }
                    }
                    addImports += "net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext"
                    changed = true
                }
            }
            val needsLiquidHelper = cls.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == "isLiquidInStructureBoundingBox" && it.arguments.size == 2
            }
            val hasLiquidHelperInSelfOrAnc = cls.methods.any { it.nameAsString == "isLiquidInStructureBoundingBox" } ||
                cls.extendedTypes.firstOrNull()?.nameAsString?.substringBefore('<')?.let { it in addedLiquidCheckClasses } == true
            if (needsLiquidHelper && !hasLiquidHelperInSelfOrAnc) {
                cls.addMember(
                    StaticJavaParser.parseBodyDeclaration(
                        """
                        protected boolean isLiquidInStructureBoundingBox(BlockGetter level, BoundingBox box) {
                            int minX = Math.max(this.boundingBox.minX() - 1, box.minX());
                            int minY = Math.max(this.boundingBox.minY() - 1, box.minY());
                            int minZ = Math.max(this.boundingBox.minZ() - 1, box.minZ());
                            int maxX = Math.min(this.boundingBox.maxX() + 1, box.maxX());
                            int maxY = Math.min(this.boundingBox.maxY() + 1, box.maxY());
                            int maxZ = Math.min(this.boundingBox.maxZ() + 1, box.maxZ());
                            BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
                            for (int x = minX; x <= maxX; ++x) {
                                for (int z = minZ; z <= maxZ; ++z) {
                                    if (!level.getFluidState(mpos.set(x, minY, z)).isEmpty() || !level.getFluidState(mpos.set(x, maxY, z)).isEmpty()) return true;
                                }
                            }
                            for (int x = minX; x <= maxX; ++x) {
                                for (int y = minY; y <= maxY; ++y) {
                                    if (!level.getFluidState(mpos.set(x, y, minZ)).isEmpty() || !level.getFluidState(mpos.set(x, y, maxZ)).isEmpty()) return true;
                                }
                            }
                            for (int z = minZ; z <= maxZ; ++z) {
                                for (int y = minY; y <= maxY; ++y) {
                                    if (!level.getFluidState(mpos.set(minX, y, z)).isEmpty() || !level.getFluidState(mpos.set(maxX, y, z)).isEmpty()) return true;
                                }
                            }
                            return false;
                        }
                        """.trimIndent()
                    )
                )
                addedLiquidCheckClasses += cls.nameAsString
                addImports += "net.minecraft.world.level.BlockGetter"
                addImports += "net.minecraft.core.BlockPos"
                addImports += "net.minecraft.world.level.levelgen.structure.BoundingBox"
                changed = true
            }

            if (isTemplatePieceClass(cls)) {
                val callsSetup = cls.findAll(MethodCallExpr::class.java).any { it.nameAsString == "setup" && it.arguments.size == 3 }
                if (callsSetup && cls.methods.none { it.nameAsString == "setup" && it.parameters.size == 3 }) {
                    cls.addMember(
                        StaticJavaParser.parseBodyDeclaration(
                            """
                            private void setup(StructureTemplate template, BlockPos pos, StructurePlaceSettings settings) {
                                this.template = template;
                                this.templatePosition = pos;
                                this.placeSettings = settings;
                                this.boundingBox = template.getBoundingBox(settings, pos);
                            }
                            """.trimIndent()
                        )
                    )
                    addImports += "net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate"
                    addImports += "net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings"
                    addImports += "net.minecraft.core.BlockPos"
                    changed = true
                }
                for (ctor in cls.constructors) {
                    val sup = ctor.body.statements.filterIsInstance<ExplicitConstructorInvocationStmt>().firstOrNull { !it.isThis } ?: continue
                    if (sup.arguments.size in 2..3) {
                        val typeArg = sup.getArgument(0).clone()
                        val ctxParam = ctor.parameters.firstOrNull { it.typeAsString == "StructurePieceSerializationContext" }
                        val nbtParam = ctor.parameters.firstOrNull { it.typeAsString == "CompoundTag" }
                        if (sup.arguments.size == 2 && ctxParam != null && nbtParam != null) {
                            sup.setArguments(
                                NodeList(
                                    typeArg,
                                    sup.getArgument(1).clone(),
                                    StaticJavaParser.parseExpression("${ctxParam.nameAsString}.structureManager()"),
                                    StaticJavaParser.parseExpression("_loc -> new StructurePlaceSettings()"),
                                )
                            )
                            addImports += "net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings"
                            changed = true
                        } else {
                            val mgrName = ctor.parameters.firstOrNull { it.typeAsString == "StructureManager" }?.nameAsString ?: "manager"
                            val posName = ctor.parameters.firstOrNull { it.typeAsString == "BlockPos" }?.nameAsString ?: "pos"
                            val genDepthExpr = sup.getArgument(1).clone()
                            sup.setArguments(
                                NodeList(
                                    typeArg,
                                    genDepthExpr,
                                    NameExpr(mgrName),
                                    StaticJavaParser.parseExpression("new ResourceLocation(\"empty\")"),
                                    StaticJavaParser.parseExpression("\"empty\""),
                                    StaticJavaParser.parseExpression("new StructurePlaceSettings()"),
                                    NameExpr(posName),
                                )
                            )
                            addImports += "net.minecraft.resources.ResourceLocation"
                            addImports += "net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings"
                            changed = true
                        }
                    }
                }
            } else {
                for (ctor in cls.constructors) {
                    val sup = ctor.body.statements.filterIsInstance<ExplicitConstructorInvocationStmt>().firstOrNull { !it.isThis } ?: continue
                    if (sup.arguments.size == 2 && !(ctor.parameters.size == 2 && ctor.getParameter(1).typeAsString == "CompoundTag")) {
                        val bbParam = ctor.parameters.firstOrNull { it.typeAsString == "BoundingBox" }
                        var boxExpr: Expression? = null
                        for (st in ctor.body.statements.toList()) {
                            val assign = (st as? ExpressionStmt)?.expression as? AssignExpr ?: continue
                            if (assign.target.toString() in setOf("boundingBox", "this.boundingBox")) {
                                boxExpr = assign.value.clone()
                                st.remove()
                                break
                            }
                        }
                        sup.addArgument(boxExpr ?: bbParam?.let { NameExpr(it.nameAsString) } ?: StaticJavaParser.parseExpression("new BoundingBox(0, 0, 0, 0, 0, 0)"))
                        addImports += "net.minecraft.world.level.levelgen.structure.BoundingBox"
                        changed = true
                    }
                }
            }
        }

        // 4. WorldCarver & CarverConfiguration
        val hasCarverContext = allClasses.any { cls ->
            cls.extendedTypes.any { it.nameAsString == "WorldCarver" || it.nameAsString.endsWith("Carver") }
        } || cu.imports.any { it.nameAsString.endsWith(".ConfiguredWorldCarver") || it.nameAsString.endsWith(".WorldCarver") }
        if (hasCarverContext) {
            for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                if (t.nameAsString == "ProbabilityFeatureConfiguration") {
                    t.setName("CarverConfiguration")
                    addImports += "net.minecraft.world.level.levelgen.carver.CarverConfiguration"
                    changed = true
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString == "CODEC" && fa.scope.toString() == "ProbabilityFeatureConfiguration") {
                    fa.replace(StaticJavaParser.parseExpression("CarverConfiguration.CODEC.codec()"))
                    addImports += "net.minecraft.world.level.levelgen.carver.CarverConfiguration"
                    changed = true
                }
            }
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.type.nameAsString in setOf("ProbabilityFeatureConfiguration", "CarverConfiguration") && oce.arguments.size == 1) {
                    val pArg = oce.getArgument(0).clone()
                    oce.replace(
                        StaticJavaParser.parseExpression(
                            "new CarverConfiguration($pArg, ConstantHeight.of(VerticalAnchor.absolute(0)), ConstantFloat.of(1.0F), VerticalAnchor.aboveBottom(10), CarverDebugSettings.DEFAULT)"
                        )
                    )
                    addImports += "net.minecraft.world.level.levelgen.carver.CarverConfiguration"
                    addImports += "net.minecraft.world.level.levelgen.heightproviders.ConstantHeight"
                    addImports += "net.minecraft.world.level.levelgen.VerticalAnchor"
                    addImports += "net.minecraft.util.valueproviders.ConstantFloat"
                    addImports += "net.minecraft.world.level.levelgen.carver.CarverDebugSettings"
                    changed = true
                }
            }
        }
        val carverCache = HashMap<String, Boolean>()
        fun isCarverClass(cls: ClassOrInterfaceDeclaration, seen: MutableSet<String> = HashSet()): Boolean =
            carverCache.getOrPut(cls.nameAsString) {
                if (!seen.add(cls.nameAsString)) return@getOrPut false
                val anc = enclosingClassOf(cls)?.let(targetAncestorsOf).orEmpty()
                if ("net.minecraft.world.level.levelgen.carver.WorldCarver" in anc ||
                    cls.extendedTypes.any { it.nameAsString == "WorldCarver" }
                ) return@getOrPut true
                val extSimple = cls.extendedTypes.firstOrNull()?.nameAsString?.substringBefore('<') ?: return@getOrPut false
                classesBySimple[extSimple]?.let { isCarverClass(it, seen) } == true
            }
        for (cls in allClasses) {
            if (!isCarverClass(cls)) continue
            if (cls.extendedTypes.any { it.nameAsString == "WorldCarver" }) {
                for (ctor in cls.constructors) {
                    val sup = ctor.body.statements.filterIsInstance<ExplicitConstructorInvocationStmt>().firstOrNull { !it.isThis }
                    if (sup != null && sup.arguments.size == 2) {
                        sup.arguments.removeAt(1)
                        changed = true
                    }
                }
                if (cls.methods.any { it.nameAsString == "carveBlock" && it.parameters.size == 16 } &&
                    cls.methods.none { it.nameAsString == "func_227208_a_" }
                ) {
                    cls.addMember(
                        StaticJavaParser.parseBodyDeclaration(
                            "protected boolean func_222708_a(double rx, double ry, double rz, int y) { return false; }"
                        )
                    )
                    cls.addMember(
                        StaticJavaParser.parseBodyDeclaration(
                            """
                            protected boolean func_227208_a_(ChunkAccess chunk, Function<BlockPos, Biome> biomePos, long seed, int seaLevel, int chunkX, int chunkZ, double x, double y, double z, double horizRadius, double vertRadius, BitSet bitSet) {
                                int minX = Math.max(chunkX * 16, Mth.floor(x - horizRadius) - 1);
                                int maxX = Math.min(chunkX * 16 + 15, Mth.floor(x + horizRadius) + 1);
                                int minY = Math.max(1, Mth.floor(y - vertRadius) - 1);
                                int maxY = Math.min(chunk.getMaxBuildHeight() - 8, Mth.floor(y + vertRadius) + 1);
                                int minZ = Math.max(chunkZ * 16, Mth.floor(z - horizRadius) - 1);
                                int maxZ = Math.min(chunkZ * 16 + 15, Mth.floor(z + horizRadius) + 1);
                                boolean carvedAny = false;
                                BlockPos.MutableBlockPos p0 = new BlockPos.MutableBlockPos();
                                BlockPos.MutableBlockPos p1 = new BlockPos.MutableBlockPos();
                                BlockPos.MutableBlockPos p2 = new BlockPos.MutableBlockPos();
                                Random r = new Random(seed);
                                for (int wx = minX; wx <= maxX; ++wx) {
                                    int lx = wx & 15;
                                    double dx = ((double) wx + 0.5D - x) / horizRadius;
                                    for (int wz = minZ; wz <= maxZ; ++wz) {
                                        int lz = wz & 15;
                                        double dz = ((double) wz + 0.5D - z) / horizRadius;
                                        if (dx * dx + dz * dz < 1.0D) {
                                            MutableBoolean carved = new MutableBoolean(false);
                                            for (int wy = maxY; wy > minY; --wy) {
                                                double dy = ((double) wy - 0.5D - y) / vertRadius;
                                                if (!this.func_222708_a(dx, dy, dz, wy)) {
                                                    carvedAny |= this.carveBlock(chunk, biomePos, bitSet, r, p0, p1, p2, seaLevel, chunkX, chunkZ, wx, wz, lx, wy, lz, carved);
                                                }
                                            }
                                        }
                                    }
                                }
                                return carvedAny;
                            }
                            """.trimIndent()
                        )
                    )
                    addImports += "net.minecraft.util.Mth"
                    addImports += "org.apache.commons.lang3.mutable.MutableBoolean"
                    changed = true
                }
            }
            for (c in cls.findAll(MethodCallExpr::class.java).toList()) {
                if (c.nameAsString == "func_222702_a" && c.arguments.size == 7) {
                    val cx = c.getArgument(0).clone()
                    val cz = c.getArgument(1).clone()
                    val x = c.getArgument(2).clone()
                    val z = c.getArgument(3).clone()
                    val step = c.getArgument(4).clone()
                    val maxSteps = c.getArgument(5).clone()
                    val rad = c.getArgument(6).clone()
                    c.replace(StaticJavaParser.parseExpression("WorldCarver.canReach(new ChunkPos($cx, $cz), $x, $z, $step, $maxSteps, $rad)"))
                    addImports += "net.minecraft.world.level.levelgen.carver.WorldCarver"
                    addImports += "net.minecraft.world.level.ChunkPos"
                    changed = true
                }
            }
            if (!cls.isAbstract) {
                if (cls.methods.any { it.nameAsString == "shouldCarve" && it.parameters.size == 4 } &&
                    cls.methods.none { it.nameAsString == "isStartChunk" && it.parameters.size == 2 }
                ) {
                    cls.addMember(
                        StaticJavaParser.parseBodyDeclaration(
                            "@Override public boolean isStartChunk(CarverConfiguration config, Random rand) { return this.shouldCarve(rand, 0, 0, config); }"
                        )
                    )
                    changed = true
                }
                if (cls.methods.any { it.nameAsString == "carveRegion" && it.parameters.size == 10 } &&
                    cls.methods.none { it.nameAsString == "carve" && it.parameters.size == 8 }
                ) {
                    cls.addMember(
                        StaticJavaParser.parseBodyDeclaration(
                            "@Override public boolean carve(CarvingContext ctx, CarverConfiguration config, ChunkAccess chunk, Function<BlockPos, Holder<Biome>> biomeAccessor, Random rand, Aquifer aquifer, ChunkPos chunkPos, CarvingMask carvingMask) { return this.carveRegion(chunk, pos -> biomeAccessor.apply(pos).value(), rand, ctx.getMinGenY() + 63, chunkPos.x, chunkPos.z, chunkPos.x, chunkPos.z, new BitSet(65536), config); }"
                        )
                    )
                    addImports += "net.minecraft.world.level.levelgen.carver.CarvingContext"
                    addImports += "net.minecraft.core.Holder"
                    addImports += "net.minecraft.world.level.levelgen.Aquifer"
                    addImports += "net.minecraft.world.level.ChunkPos"
                    addImports += "net.minecraft.world.level.chunk.CarvingMask"
                    changed = true
                }
            }
        }

        // 5. TreeFeature, TrunkPlacer, FoliagePlacer, AbstractTreeGrower
        for (cls in allClasses) {
            val anc = enclosingClassOf(cls)?.let(targetAncestorsOf).orEmpty()
            val isTreeGrower = "net.minecraft.world.level.block.grower.AbstractTreeGrower" in anc ||
                cls.extendedTypes.any { it.nameAsString == "AbstractTreeGrower" }
            if (isTreeGrower) {
                for (m in cls.methods) {
                    if (m.nameAsString == "getConfiguredFeature" && m.parameters.size == 2 && "Holder" !in m.typeAsString) {
                        m.setType(StaticJavaParser.parseType("Holder<? extends ConfiguredFeature<?, ?>>"))
                        if (m.annotations.none { it.nameAsString == "Override" }) m.addAnnotation("Override")
                        addImports += "net.minecraft.core.Holder"
                        addImports += "net.minecraft.world.level.levelgen.feature.ConfiguredFeature"
                        for (ret in m.findAll(ReturnStmt::class.java).toList()) {
                            val e = ret.expression.orElse(null) ?: continue
                            if (e !is com.github.javaparser.ast.expr.NullLiteralExpr && "Holder." !in e.toString()) {
                                ret.setExpression(StaticJavaParser.parseExpression("Holder.direct($e)"))
                            }
                        }
                        changed = true
                    }
                }
            }
            val isTrunk = "net.minecraft.world.level.levelgen.feature.trunkplacers.TrunkPlacer" in anc ||
                cls.extendedTypes.any { it.nameAsString == "TrunkPlacer" }
            if (isTrunk) {
                for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                    when (fa.nameAsString) {
                        "field_236906_d_" -> {
                            fa.setName("baseHeight")
                            changed = true
                        }
                        "field_236907_e_" -> {
                            fa.setName("heightRandA")
                            changed = true
                        }
                        "field_236908_f_" -> {
                            fa.setName("heightRandB")
                            changed = true
                        }
                    }
                }
                for (c in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (c.nameAsString == "func_236913_a_" && c.arguments.size == 4) {
                        val lvl = c.getArgument(0).clone()
                        val pos = c.getArgument(1).clone()
                        val st = c.getArgument(2).clone()
                        val box = c.getArgument(3).clone()
                        val est = c.findAncestor(ExpressionStmt::class.java).orElse(null)
                        if (est != null) {
                            est.replace(StaticJavaParser.parseBlock("{ $lvl.setBlock($pos, $st, 19); $box.encapsulate(new BoundingBox($pos)); }"))
                        } else {
                            c.replace(StaticJavaParser.parseExpression("$lvl.setBlock($pos, $st, 19)"))
                        }
                        changed = true
                    }
                }
                if (cls.methods.any { it.nameAsString == "func_230382_a_" && it.parameters.size == 7 } &&
                    cls.methods.none { it.nameAsString == "placeTrunk" && it.parameters.size == 6 }
                ) {
                    cls.addMember(
                        StaticJavaParser.parseBodyDeclaration(
                            """
                            @Override
                            public List<FoliagePlacer.FoliageAttachment> placeTrunk(LevelSimulatedReader level, BiConsumer<BlockPos, BlockState> blockSetter, Random rand, int freeTreeHeight, BlockPos pos, TreeConfiguration config) {
                                Set<BlockPos> _logs = new java.util.HashSet<>();
                                List<FoliagePlacer.FoliageAttachment> _res = this.func_230382_a_((LevelSimulatedRW) level, rand, freeTreeHeight, pos, _logs, new BoundingBox(pos), config);
                                for (BlockPos _p : _logs) { blockSetter.accept(_p, config.trunkProvider.getState(rand, _p)); }
                                return _res;
                            }
                            """.trimIndent()
                        )
                    )
                    addImports += "java.util.function.BiConsumer"
                    addImports += "net.minecraft.world.level.LevelSimulatedReader"
                    addImports += "net.minecraft.world.level.block.state.BlockState"
                    changed = true
                }
            }
            val isFoliage = "net.minecraft.world.level.levelgen.feature.foliageplacers.FoliagePlacer" in anc ||
                cls.extendedTypes.any { it.nameAsString == "FoliagePlacer" }
            if (isFoliage && cls.methods.any { it.nameAsString == "func_230372_a_" && it.parameters.size == 10 } &&
                cls.methods.none { it.nameAsString == "createFoliage" && it.parameters.size == 9 }
            ) {
                cls.addMember(
                    StaticJavaParser.parseBodyDeclaration(
                        """
                        @Override
                        protected void createFoliage(LevelSimulatedReader level, BiConsumer<BlockPos, BlockState> blockSetter, Random rand, TreeConfiguration config, int maxFreeTreeHeight, FoliagePlacer.FoliageAttachment attachment, int foliageHeight, int foliageRadius, int offset) {
                            this.func_230372_a_((LevelSimulatedRW) level, rand, config, maxFreeTreeHeight, attachment, foliageHeight, foliageRadius, new java.util.HashSet<>(), offset, new BoundingBox(attachment.pos()));
                        }
                        """.trimIndent()
                    )
                )
                addImports += "java.util.function.BiConsumer"
                addImports += "net.minecraft.world.level.LevelSimulatedReader"
                addImports += "net.minecraft.world.level.block.state.BlockState"
                changed = true
            }
            val isTreeFeature = "net.minecraft.world.level.levelgen.feature.TreeFeature" in anc ||
                cls.extendedTypes.any { it.nameAsString == "TreeFeature" }
            if (isTreeFeature) {
                for (m in cls.methods) {
                    if (m.nameAsString == "place" && m.parameters.size == 7) {
                        if (m.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString.endsWith(".Override") }) {
                            changed = true
                        }
                    }
                }
                for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                    when (fa.nameAsString) {
                        "maxWaterDepth" -> {
                            fa.replace(StaticJavaParser.parseExpression("0"))
                            changed = true
                        }
                        "field_236682_l_" -> {
                            fa.replace(StaticJavaParser.parseExpression("Heightmap.Types.OCEAN_FLOOR"))
                            addImports += "net.minecraft.world.level.levelgen.Heightmap"
                            changed = true
                        }
                    }
                }
                for (c in cls.findAll(MethodCallExpr::class.java).toList()) {
                    when {
                        c.nameAsString == "func_230382_a_" && c.arguments.size == 7 -> {
                            val sc = c.scope.orElse(null) ?: continue
                            val lvl = c.getArgument(0).clone()
                            val rand = c.getArgument(1).clone()
                            val h = c.getArgument(2).clone()
                            val bp = c.getArgument(3).clone()
                            val logs = c.getArgument(4).clone()
                            val cfg = c.getArgument(6).clone()
                            c.replace(StaticJavaParser.parseExpression("$sc.placeTrunk($lvl, (_p, _s) -> { $lvl.setBlock(_p, _s, 19); $logs.add(_p.immutable()); }, $rand, $h, $bp, $cfg)"))
                            changed = true
                        }
                        c.nameAsString == "createFoliage" && c.arguments.size == 9 -> {
                            val sc = c.scope.orElse(null) ?: continue
                            val lvl = c.getArgument(0).clone()
                            val rand = c.getArgument(1).clone()
                            val cfg = c.getArgument(2).clone()
                            val h = c.getArgument(3).clone()
                            val att = c.getArgument(4).clone()
                            val fh = c.getArgument(5).clone()
                            val r = c.getArgument(6).clone()
                            val leaves = c.getArgument(7).clone()
                            c.replace(StaticJavaParser.parseExpression("$sc.createFoliage($lvl, (_p, _s) -> { $lvl.setBlock(_p, _s, 19); $leaves.add(_p.immutable()); }, $rand, $cfg, $h, $att, $fh, $r)"))
                            changed = true
                        }
                        c.nameAsString == "isDirt" && c.arguments.size == 1 && c.scope.isEmpty -> {
                            val a0 = c.getArgument(0)
                            val md = c.findAncestor(MethodDeclaration::class.java).orElse(null)
                            val isBlockVar = md?.findAll(VariableDeclarator::class.java)?.any { it.nameAsString == a0.toString() && it.typeAsString == "Block" } == true
                            if (isBlockVar) {
                                c.setArgument(0, MethodCallExpr(a0.clone(), "defaultBlockState"))
                                changed = true
                            }
                        }
                    }
                }
            }
        }

        // 6. Entity / Block / Item / Method-Level Post-Rename Contracts
        for (cls in allClasses) {
            val anc = enclosingClassOf(cls)?.let(targetAncestorsOf).orEmpty()
            for (m in cls.methods) {
                if (m.isStatic && m.typeAsString == "boolean" && m.parameters.size == 5 &&
                    m.getParameter(0).typeAsString.startsWith("EntityType") &&
                    m.getParameter(1).typeAsString == "LevelAccessor"
                ) {
                    m.getParameter(1).setType(StaticJavaParser.parseType("ServerLevelAccessor"))
                    addImports += "net.minecraft.world.level.ServerLevelAccessor"
                    changed = true
                }
            }
            if ("net.minecraft.world.entity.Entity" in anc) {
                for (m in cls.methods) {
                    if (m.nameAsString == "discard" && m.parameters.isEmpty() &&
                        m.annotations.any { it.nameAsString == "Override" || it.nameAsString.endsWith(".Override") }
                    ) {
                        m.setName("remove")
                        m.addParameter(Parameter(StaticJavaParser.parseType("Entity.RemovalReason"), "reason"))
                        addImports += "net.minecraft.world.entity.Entity"
                        for (c in m.findAll(MethodCallExpr::class.java).toList()) {
                            if (c.nameAsString == "discard" && c.arguments.isEmpty() && c.scope.map { it is SuperExpr }.orElse(false)) {
                                c.setName("remove")
                                c.addArgument(NameExpr("reason"))
                            }
                        }
                        changed = true
                    } else if (m.nameAsString == "remove" && m.parameters.size == 1 && m.getParameter(0).typeAsString == "boolean") {
                        val origParam = m.getParameter(0).nameAsString
                        m.setParameter(0, Parameter(StaticJavaParser.parseType("Entity.RemovalReason"), "_removalReason"))
                        addImports += "net.minecraft.world.entity.Entity"
                        for (c in m.findAll(MethodCallExpr::class.java).toList()) {
                            if (c.nameAsString == "remove" && c.arguments.size == 1 && c.scope.map { it is SuperExpr }.orElse(false)) {
                                c.setArgument(0, NameExpr("_removalReason"))
                            }
                        }
                        m.body.ifPresent { body ->
                            body.statements.add(0, StaticJavaParser.parseStatement("boolean $origParam = !_removalReason.shouldDestroy();"))
                        }
                        changed = true
                    }
                }
            }
            if ("net.minecraft.client.renderer.entity.MinecartRenderer" in anc) {
                for (ctor in cls.constructors) {
                    val sup = ctor.body.statements.filterIsInstance<ExplicitConstructorInvocationStmt>()
                        .firstOrNull { !it.isThis && it.arguments.size == 1 } ?: continue
                    sup.addArgument(StaticJavaParser.parseExpression("ModelLayers.MINECART"))
                    addImports += "net.minecraft.client.model.geom.ModelLayers"
                    changed = true
                }
            }
            if ("net.minecraftforge.energy.EnergyStorage" in anc) {
                val hadInbt = cls.implementedTypes.removeIf { it.nameAsString == "INBTSerializable" && "Compound" in it.asString() }
                if (hadInbt) {
                    for (m in cls.methods) {
                        if (m.nameAsString == "deserializeNBT" && m.parameters.size == 1 && m.getParameter(0).typeAsString.endsWith("CompoundTag")) {
                            m.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString.endsWith(".Override") }
                        }
                    }
                    if (cls.methods.none { it.nameAsString == "deserializeNBT" && it.parameters.size == 1 && it.getParameter(0).typeAsString.substringAfterLast('.') == "Tag" }) {
                        cls.addMember(
                            StaticJavaParser.parseBodyDeclaration(
                                "@Override public void deserializeNBT(Tag rawNbt) { if (rawNbt instanceof CompoundTag) { this.deserializeNBT((CompoundTag) rawNbt); } else { super.deserializeNBT(rawNbt); } }"
                            )
                        )
                        addImports += "net.minecraft.nbt.Tag"
                        addImports += "net.minecraft.nbt.CompoundTag"
                    }
                    if (cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "INBTSerializable" }) {
                        cu.imports.removeIf { it.nameAsString == "net.minecraftforge.common.util.INBTSerializable" }
                    }
                    changed = true
                }
            }
            val isSpawnerSub = "net.minecraft.world.level.BaseSpawner" in anc ||
                cls.extendedTypes.any { it.nameAsString in setOf("BaseSpawner", "AbstractSpawner") }
            if (isSpawnerSub) {
                val worldGetter = cls.methods.firstOrNull { m ->
                    m.parameters.isEmpty() && m.typeAsString.substringBefore('<').substringAfterLast('.') in setOf("Level", "World")
                }?.nameAsString
                val posGetter = cls.methods.firstOrNull { m ->
                    m.parameters.isEmpty() && m.typeAsString.substringAfterLast('.') == "BlockPos"
                }?.nameAsString
                for (m in cls.methods) {
                    if (m.nameAsString == "broadcastEvent" && m.parameters.size == 1) {
                        val idParam = m.getParameter(0).clone()
                        m.setParameters(
                            NodeList(
                                Parameter(StaticJavaParser.parseType("Level"), "_level"),
                                Parameter(StaticJavaParser.parseType("BlockPos"), "_pos"),
                                idParam,
                            )
                        )
                        addImports += "net.minecraft.world.level.Level"
                        addImports += "net.minecraft.core.BlockPos"
                        changed = true
                    } else if (m.nameAsString == "setNextSpawnData" && m.parameters.size == 1) {
                        val sdParam = m.getParameter(0).clone()
                        m.setParameters(
                            NodeList(
                                Parameter(StaticJavaParser.parseType("Level"), "_level"),
                                Parameter(StaticJavaParser.parseType("BlockPos"), "_pos"),
                                sdParam,
                            )
                        )
                        addImports += "net.minecraft.world.level.Level"
                        addImports += "net.minecraft.core.BlockPos"
                        for (c in m.findAll(MethodCallExpr::class.java).toList()) {
                            if (c.nameAsString == "setNextSpawnData" && c.arguments.size == 1 && c.scope.map { it is SuperExpr }.orElse(false)) {
                                val arg0 = c.getArgument(0).clone()
                                c.setArguments(NodeList(NameExpr("_level"), NameExpr("_pos"), arg0))
                            }
                        }
                        changed = true
                    }
                }
                if (worldGetter != null && posGetter != null) {
                    if (cls.methods.none { it.nameAsString == "tick" && it.parameters.isEmpty() }) {
                        cls.addMember(
                            StaticJavaParser.parseBodyDeclaration(
                                "public void tick() { Level _w = this.$worldGetter(); if (_w instanceof ServerLevel) { this.serverTick((ServerLevel) _w, this.$posGetter()); } else if (_w != null) { this.clientTick(_w, this.$posGetter()); } }"
                            )
                        )
                        addImports += "net.minecraft.world.level.Level"
                        addImports += "net.minecraft.server.level.ServerLevel"
                    }
                    if (cls.methods.none { it.nameAsString == "read" && it.parameters.size == 1 }) {
                        cls.addMember(
                            StaticJavaParser.parseBodyDeclaration(
                                "public void read(CompoundTag _nbt) { this.load(this.$worldGetter(), this.$posGetter(), _nbt); }"
                            )
                        )
                        addImports += "net.minecraft.nbt.CompoundTag"
                    }
                    if (cls.methods.none { it.nameAsString == "setDelayToMin" && it.parameters.size == 1 }) {
                        cls.addMember(
                            StaticJavaParser.parseBodyDeclaration(
                                "public boolean setDelayToMin(int _id) { return this.onEventTriggered(this.$worldGetter(), _id); }"
                            )
                        )
                    }
                    changed = true
                }
            }
            val isLootSerializerSub = "net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer\$Serializer" in anc ||
                cls.extendedTypes.any { it.asString().endsWith("LootPoolSingletonContainer.Serializer") }
            if (isLootSerializerSub) {
                for (m in cls.methods) {
                    if (m.nameAsString == "deserializeCustom" && m.parameters.size == 6) {
                        m.setName("deserialize")
                        changed = true
                    }
                }
            }
            if ("net.minecraft.world.entity.LivingEntity" in anc) {
                for (m in cls.methods) {
                    if (m.nameAsString == "knockback" && m.parameters.size == 3 && m.getParameter(0).typeAsString == "float") {
                        m.getParameter(0).setType(com.github.javaparser.ast.type.PrimitiveType.doubleType())
                        changed = true
                    } else if (m.nameAsString == "getFallDamageSound" && m.parameters.size == 1) {
                        if (m.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString.endsWith(".Override") }) {
                            changed = true
                        }
                    }
                }
            }
            if ("net.minecraft.world.level.block.Block" in anc) {
                for (c in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (c.nameAsString == "onPlantGrow" && c.scope.map { it is SuperExpr }.orElse(false)) {
                        c.findAncestor(ExpressionStmt::class.java).ifPresent {
                            it.remove()
                            changed = true
                        }
                    }
                }
            }
            if ("net.minecraft.world.level.block.BaseRailBlock" in anc && !cls.isInterface) {
                val createDef = cls.methods.firstOrNull { it.nameAsString == "createBlockStateDefinition" && it.parameters.size == 1 }
                val defBody = createDef?.body?.orElse(null)
                if (createDef != null && defBody != null) {
                    val callsSuperDef = defBody.findAll(MethodCallExpr::class.java).any {
                        it.nameAsString == "createBlockStateDefinition" && it.scope.map { sc -> sc is SuperExpr }.orElse(false)
                    }
                    if (!callsSuperDef && "WATERLOGGED" !in defBody.toString()) {
                        val bName = createDef.getParameter(0).nameAsString
                        defBody.addStatement(StaticJavaParser.parseStatement("$bName.add(BaseRailBlock.WATERLOGGED);"))
                        addImports += "net.minecraft.world.level.block.BaseRailBlock"
                        changed = true
                        for (ctor in cls.constructors) {
                            val callsThis = ctor.body.statements.firstOrNull()
                                ?.let { it as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt }
                                ?.isThis == true
                            if (callsThis) continue
                            val regCalls = ctor.body.findAll(MethodCallExpr::class.java).filter {
                                it.nameAsString == "registerDefaultState" && it.arguments.size == 1
                            }
                            if (regCalls.isNotEmpty()) {
                                for (rc in regCalls) {
                                    val a0 = rc.getArgument(0)
                                    if ("WATERLOGGED" !in a0.toString()) {
                                        rc.setArgument(0, StaticJavaParser.parseExpression("(${a0.clone()}).setValue(BaseRailBlock.WATERLOGGED, false)"))
                                        addImports += "net.minecraft.world.level.block.BaseRailBlock"
                                        changed = true
                                    }
                                }
                            } else if (!cls.isAbstract) {
                                ctor.body.addStatement(StaticJavaParser.parseStatement("this.registerDefaultState(this.defaultBlockState().setValue(BaseRailBlock.WATERLOGGED, false));"))
                                addImports += "net.minecraft.world.level.block.BaseRailBlock"
                                changed = true
                            }
                        }
                    }
                }
            }
            if ("net.minecraft.world.level.biome.BiomeSource" in anc || cls.extendedTypes.any { it.nameAsString == "BiomeSource" }) {
                for (m in cls.methods) {
                    if (m.nameAsString == "withSeed" && m.parameters.size == 1) {
                        if (m.annotations.removeIf { it.nameAsString == "OnlyIn" || it.nameAsString.endsWith(".OnlyIn") }) {
                            changed = true
                        }
                    }
                }
            }
            if ("net.minecraft.world.item.Item" in anc) {
                val hasShieldMethod = cls.methods.any { m ->
                    m.nameAsString == "isShield" && m.parameters.size == 2
                }
                if (hasShieldMethod) {
                    for (m in cls.methods) {
                        if (m.nameAsString == "isShield" && m.parameters.size == 2) {
                            m.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString.endsWith(".Override") }
                            changed = true
                        }
                    }
                    if (cls.methods.none { it.nameAsString == "canPerformAction" && it.parameters.size == 2 }) {
                        cls.addMember(
                            StaticJavaParser.parseBodyDeclaration(
                                "@Override public boolean canPerformAction(ItemStack stack, ToolAction toolAction) { return toolAction == ToolActions.SHIELD_BLOCK ? this.isShield(stack, null) : super.canPerformAction(stack, toolAction); }"
                            )
                        )
                        addImports += "net.minecraftforge.common.ToolAction"
                        addImports += "net.minecraftforge.common.ToolActions"
                        changed = true
                    }
                }
            }
            if ("net.minecraft.data.recipes.RecipeProvider" in anc) {
                for (m in cls.methods) {
                    if (m.nameAsString == "registerRecipes" && m.parameters.size == 1 && "Consumer" in m.getParameter(0).typeAsString) {
                        m.setName("buildCraftingRecipes")
                        changed = true
                    }
                }
            }
            fun targetSuperAncestorsOf(startCls: ClassOrInterfaceDeclaration): Set<String> {
                val out = LinkedHashSet<String>()
                val visited = HashSet<ClassOrInterfaceDeclaration>()
                var curCls: ClassOrInterfaceDeclaration? = startCls
                while (curCls != null && visited.add(curCls)) {
                    val ext = curCls.extendedTypes.firstOrNull() ?: break
                    val raw = ext.nameWithScope.substringBefore('<').trim()
                    val fqn = if ('.' in raw) {
                        val head = raw.substringBefore('.')
                        val tail = raw.substringAfter('.')
                        val impHead = cuImportMap[head]
                        val cand = if (impHead != null) "$impHead$${tail.replace('.', '$')}" else raw
                        mappings.mapClassName(cand, targetIndex, dotInner = false)
                    } else {
                        val base = cuImportMap[raw] ?: if (cuPkg.isNotEmpty() && "$cuPkg.$raw" in sourceClassFqns) "$cuPkg.$raw" else raw
                        mappings.mapClassName(base, targetIndex, dotInner = false)
                    }
                    out += fqn
                    if (targetIndex != null && targetIndex.has(fqn)) {
                        out += targetIndex.ancestors(fqn)
                        break
                    }
                    curCls = classesBySimple[raw.substringAfterLast('.')]
                }
                return out
            }
            val targetSuperAnc = targetSuperAncestorsOf(cls)
            if ("net.minecraft.client.gui.components.AbstractWidget" in targetSuperAnc &&
                "net.minecraft.client.gui.screens.Screen" !in targetSuperAnc &&
                !cls.isInterface && !cls.isAbstract
            ) {
                val hasNarrationInSuper = cls.methods.any { it.nameAsString == "updateNarration" && it.parameters.size == 1 } ||
                    targetSuperAnc.any { a ->
                        targetIndex?.findMethodByArity(a, "updateNarration", 1)?.any { it.isVisible && !it.isAbstract } == true
                    }
                if (!hasNarrationInSuper) {
                    cls.addMember(
                        StaticJavaParser.parseBodyDeclaration(
                            "@Override public void updateNarration(NarrationElementOutput narrationElementOutput) { this.defaultButtonNarrationText(narrationElementOutput); }"
                        )
                    )
                    addImports += "net.minecraft.client.gui.narration.NarrationElementOutput"
                    changed = true
                }
            }
            if ("net.minecraft.client.gui.components.ObjectSelectionList\$Entry" in targetSuperAnc &&
                !cls.isInterface && !cls.isAbstract
            ) {
                val hasGetNarration = cls.methods.any { it.nameAsString == "getNarration" && it.parameters.isEmpty() } ||
                    targetSuperAnc.any { a ->
                        targetIndex?.findMethodByArity(a, "getNarration", 0)?.any { it.isVisible && !it.isAbstract } == true
                    }
                if (!hasGetNarration) {
                    cls.addMember(
                        StaticJavaParser.parseBodyDeclaration(
                            "@Override public Component getNarration() { return TextComponent.EMPTY; }"
                        )
                    )
                    addImports += "net.minecraft.network.chat.Component"
                    addImports += "net.minecraft.network.chat.TextComponent"
                    changed = true
                }
            }
        }
        val spawnerSubSimpleNames = allClasses.filter { cls ->
            val clsAnc = enclosingClassOf(cls)?.let(targetAncestorsOf).orEmpty()
            ("net.minecraft.world.level.BaseSpawner" in clsAnc ||
                cls.extendedTypes.any { it.nameAsString in setOf("BaseSpawner", "AbstractSpawner") }) &&
                cls.methods.any { it.nameAsString == "tick" && it.parameters.isEmpty() } &&
                cls.methods.any { it.nameAsString == "read" && it.parameters.size == 1 }
        }.map { it.nameAsString }.toSet()
        if (spawnerSubSimpleNames.isNotEmpty()) {
            val allOces = cu.findAll(ObjectCreationExpr::class.java)
            val allAssigns = cu.findAll(AssignExpr::class.java)
            for (fd in cu.findAll(FieldDeclaration::class.java)) {
                val ft = fd.commonType.asString().substringBefore('<').substringAfterLast('.')
                if (ft !in setOf("BaseSpawner", "AbstractSpawner")) continue
                for (v in fd.variables) {
                    val vName = v.nameAsString
                    val matchedSubs = linkedSetOf<String>()
                    (v.initializer.orElse(null) as? ObjectCreationExpr)?.type?.nameAsString?.substringBefore('<')
                        ?.takeIf { it in spawnerSubSimpleNames }?.let { matchedSubs += it }
                    for (assign in allAssigns) {
                        val tgtStr = assign.target.toString()
                        if (tgtStr == vName || tgtStr == "this.$vName") {
                            val rhs = assign.value as? ObjectCreationExpr ?: continue
                            val rSimple = rhs.type.nameAsString.substringBefore('<')
                            if (rSimple in spawnerSubSimpleNames) matchedSubs += rSimple
                        }
                    }
                    if (matchedSubs.size == 1 && allOces.none { it.type.nameAsString.substringBefore('<') in spawnerSubSimpleNames && it.type.nameAsString.substringBefore('<') != matchedSubs.single() }) {
                        v.setType(StaticJavaParser.parseType(matchedSubs.single()))
                        changed = true
                    }
                }
            }
        }

        // 6b. Removed catalog *ArmorModelWrapper -> HumanoidModel<T> & custom buffer/base/renderToBuffer bridge
        for (cls in allClasses) {
            val ext = cls.extendedTypes.firstOrNull() ?: continue
            val extSimple = ext.nameAsString.substringBefore('<')
            if (!extSimple.endsWith("ArmorModelWrapper")) continue
            val impNow = cu.imports.filter { !it.isStatic && !it.isAsterisk }
                .associate { it.nameAsString.substringAfterLast('.') to it.nameAsString }
            val extFqn = ext.scope.map { sc -> "${sc.asString()}.$extSimple" }.orElse(impNow[extSimple] ?: extSimple)
            if ('.' !in extFqn || !sdkContext.isCatalogPackage(extFqn) || targetIndex?.has(extFqn) == true || extFqn in sourceClassFqns) continue
            val preservedArgs = ext.typeArguments.map { NodeList(it.map { t -> t.clone() }) }.orElse(null)
            ext.removeScope()
            ext.setName("HumanoidModel")
            if (preservedArgs != null) ext.setTypeArguments(preservedArgs) else ext.removeTypeArguments()
            cu.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == extFqn }
            addImports += "net.minecraft.client.model.HumanoidModel"
            addImports += "net.minecraft.client.model.geom.builders.CubeDeformation"
            addImports += "net.minecraft.client.renderer.MultiBufferSource"
            addImports += "net.minecraftforge.common.MinecraftForge"
            addImports += "net.minecraftforge.eventbus.api.EventPriority"
            addImports += "net.minecraftforge.client.event.RenderLivingEvent"
            if (cls.constructors.isEmpty()) {
                val ctor = cls.addConstructor(Modifier.Keyword.PUBLIC)
                ctor.body.addStatement(StaticJavaParser.parseStatement("super(HumanoidModel.createMesh(CubeDeformation.NONE, 0.0F).getRoot().bake(64, 32));"))
            }
            if (cls.fields.none { fd -> fd.variables.any { it.nameAsString == "base" } }) {
                cls.members.add(0, StaticJavaParser.parseBodyDeclaration("protected HumanoidModel<?> base;"))
            }
            if (cls.fields.none { fd -> fd.variables.any { it.nameAsString == "buffer" } }) {
                cls.members.add(0, StaticJavaParser.parseBodyDeclaration("protected static MultiBufferSource buffer;"))
                cls.members.add(
                    1,
                    InitializerDeclaration(
                        true,
                        StaticJavaParser.parseBlock(
                            """{
                                MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, RenderLivingEvent.Pre.class, e -> buffer = e.getMultiBufferSource());
                                MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, RenderLivingEvent.Post.class, e -> buffer = null);
                            }"""
                        )
                    )
                )
            }
            if (cls.methods.none { it.nameAsString == "copyToBase" }) {
                val castTarget = cls.typeParameters.firstOrNull()?.let { "HumanoidModel<${it.nameAsString}>" } ?: "HumanoidModel"
                cls.addMember(
                    StaticJavaParser.parseBodyDeclaration(
                        "@SuppressWarnings(\"unchecked\") protected void copyToBase() { if (this.base != null) { this.copyPropertiesTo(($castTarget) this.base); } }"
                    )
                )
            }
            for (m in cls.methods) {
                if (m.nameAsString == "render" && m.parameters.size == 8) {
                    m.setName("renderToBuffer")
                }
            }
            for (c in cls.findAll(MethodCallExpr::class.java)) {
                if (c.nameAsString == "render" && c.arguments.size == 8 && c.scope.map { it.toString() in setOf("base", "this.base") }.orElse(false)) {
                    c.setName("renderToBuffer")
                }
            }
            changed = true
        }

        // 6c. Catalog superclass constructor leading-int drop & non-IForgeRegistryEntry DeferredRegister migration
        for (cls in allClasses) {
            val impNow = cu.imports.filter { !it.isStatic && !it.isAsterisk }
                .associate { it.nameAsString.substringAfterLast('.') to it.nameAsString }
            val extType = cls.extendedTypes.firstOrNull()
            if (extType != null && targetIndex != null) {
                val rawExt = extType.nameAsString.substringBefore('<')
                val extFqn = extType.scope.map { "${it.asString()}.$rawExt" }.orElse(impNow[rawExt] ?: "$cuPkg.$rawExt")
                val mappedExtFqn = mappings.mapClassName(extFqn, targetIndex, dotInner = false)
                if (sdkContext.isCatalogPackage(mappedExtFqn) && targetIndex.has(mappedExtFqn)) {
                    val ctors = targetIndex.constructors(mappedExtFqn).filter { it.isVisible }
                    for (ctor in cls.constructors) {
                        val first = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                        if (first.isThis || first.arguments.isEmpty()) continue
                        val a0 = first.arguments[0]
                        val a0IsInt = a0 is IntegerLiteralExpr ||
                            (a0 is UnaryExpr && a0.expression is IntegerLiteralExpr) ||
                            (a0 is NameExpr && (ctor.parameters.any { it.nameAsString == a0.nameAsString && it.typeAsString == "int" } ||
                                cls.fields.any { fd -> fd.commonType.asString() == "int" && fd.variables.any { it.nameAsString == a0.nameAsString } }))
                        if (!a0IsInt) continue
                        val hasWithInt = ctors.any { it.arity == first.arguments.size && parseDescriptorParamTypes(it.desc).firstOrNull() == "I" }
                        val hasWithoutInt = ctors.any { it.arity == first.arguments.size - 1 }
                        if (!hasWithInt && hasWithoutInt) {
                            first.arguments.removeAt(0)
                            changed = true
                        }
                    }
                }
            }

            if (targetIndex != null) {
                for (fd in cls.fields) {
                    val drType = fd.commonType as? ClassOrInterfaceType ?: continue
                    if (drType.nameAsString.substringBefore('<') != "DeferredRegister") continue
                    val drArgType = drType.typeArguments.orElse(null)?.firstOrNull()?.asString()?.substringBefore('<')?.trim() ?: continue
                    val eRaw = impNow[drArgType] ?: if ('.' in drArgType) drArgType else "$cuPkg.$drArgType"
                    val eFqn = mappings.mapClassName(eRaw, targetIndex, dotInner = false)
                    if (!targetIndex.has(eFqn) || "net.minecraftforge.registries.IForgeRegistryEntry" in targetIndex.ancestors(eFqn)) continue
                    val eParts = eFqn.split('.')
                    if (eParts.size < 2) continue
                    val libPrefix = "${eParts[0]}.${eParts[1]}."
                    val candidates = targetIndex.classesUnderPrefix(libPrefix).filter { c ->
                        '$' !in c && c.endsWith("DeferredRegister") &&
                            targetIndex.declaredMethods(c).any { it.isStatic && it.isVisible && it.name == "create" && it.desc.startsWith("(Ljava/lang/String;)") && !it.returnType.startsWith("V") } &&
                            targetIndex.declaredMethods(c).any { !it.isStatic && it.isVisible && it.name == "register" && it.desc == "(Lnet/minecraftforge/eventbus/api/IEventBus;)V" } &&
                            targetIndex.declaredMethods(c).any { !it.isStatic && it.isVisible && it.name == "register" && it.desc.startsWith("(Ljava/lang/String;Ljava/util/function/Supplier;)") && it.returnType.startsWith("L") }
                    }
                    val regFqn = candidates.singleOrNull() ?: continue
                    val regMethod = targetIndex.declaredMethods(regFqn).first {
                        !it.isStatic && it.isVisible && it.name == "register" && it.desc.startsWith("(Ljava/lang/String;Ljava/util/function/Supplier;)") && it.returnType.startsWith("L")
                    }
                    val wrapperFqn = regMethod.returnType.substring(1, regMethod.returnType.length - 1).replace('/', '.')
                    val regSimple = regFqn.substringAfterLast('.')
                    val wrapperSimple = wrapperFqn.substringAfterLast('.')
                    val eSimple = eFqn.substringAfterLast('.').replace('$', '.')
                    val eCanInstantiate = !targetIndex.classes[eFqn]?.isAbstract.let { it == true } &&
                        targetIndex.constructors(eFqn).any { it.isPublic && it.desc == "()V" }

                    val drVarNames = mutableSetOf<String>()
                    for (v in fd.variables) {
                        val initCall = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                        if (initCall.nameAsString == "create" && initCall.arguments.size == 2 &&
                            initCall.getArgument(0) is ClassExpr &&
                            initCall.scope.map { it.toString().substringAfterLast('.') == "DeferredRegister" }.orElse(false)
                        ) {
                            drVarNames += v.nameAsString
                            initCall.setScope(NameExpr(regSimple))
                            initCall.arguments.removeAt(0)
                            changed = true
                        }
                    }
                    if (drVarNames.isEmpty()) continue
                    drType.removeScope()
                    drType.setName(regSimple)
                    drType.removeTypeArguments()
                    addImports += regFqn

                    val removedDeadImports = mutableSetOf<String>()
                    for (otherFd in cls.fields) {
                        val roType = otherFd.commonType as? ClassOrInterfaceType ?: continue
                        if (roType.nameAsString.substringBefore('<') != "RegistryObject") continue
                        val usesReg = otherFd.variables.any { v ->
                            val mc = v.initializer.orElse(null) as? MethodCallExpr ?: return@any false
                            mc.nameAsString == "register" && mc.scope.map { it.toString() in drVarNames }.orElse(false)
                        }
                        if (!usesReg) continue
                        roType.removeScope()
                        roType.setName(wrapperSimple)
                        addImports += wrapperFqn
                        changed = true
                        val roArg = roType.typeArguments.orElse(null)?.firstOrNull() as? ClassOrInterfaceType ?: continue
                        val tSimple = roArg.nameAsString.substringBefore('<')
                        val tRaw = impNow[tSimple] ?: tSimple
                        val tFqn = mappings.mapClassName(tRaw, targetIndex, dotInner = false)
                        if (sdkContext.isCatalogPackage(tFqn) && !targetIndex.has(tFqn) && tFqn !in sourceClassFqns && eCanInstantiate) {
                            roArg.removeScope()
                            roArg.setName(eSimple)
                            roArg.removeTypeArguments()
                            addImports += eFqn
                            removedDeadImports += tFqn
                            for (v in otherFd.variables) {
                                val init = v.initializer.orElse(null) ?: continue
                                for (mref in init.findAll(MethodReferenceExpr::class.java)) {
                                    if (mref.identifier == "new" && mref.scope.toString().substringAfterLast('.') == tSimple) {
                                        mref.setScope(TypeExpr(StaticJavaParser.parseClassOrInterfaceType(eSimple)))
                                    }
                                }
                                for (oce in init.findAll(ObjectCreationExpr::class.java)) {
                                    if (oce.type.nameAsString.substringBefore('<') == tSimple) {
                                        oce.setType(StaticJavaParser.parseClassOrInterfaceType(eSimple))
                                        oce.arguments.clear()
                                    }
                                }
                            }
                        }
                    }
                    for (dead in removedDeadImports) {
                        cu.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == dead }
                    }
                    if (cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "DeferredRegister" }) {
                        cu.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraftforge.registries.DeferredRegister" }
                    }
                    if (cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "RegistryObject" }) {
                        cu.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraftforge.registries.RegistryObject" }
                    }
                }
            }
        }

        // Shared post-rename 1.18.2 type resolver helper for Phase E expression rewrites
        fun descToFqn(desc: String): String? =
            if (desc.startsWith("L") && desc.endsWith(";")) desc.substring(1, desc.length - 1).replace('/', '.') else null

        fun currentImports(): Map<String, String> = cu.imports
            .filter { !it.isStatic && !it.isAsterisk }
            .associate { it.nameAsString.substringAfterLast('.') to it.nameAsString }

        fun resolveTypeStr(rawType: String, curImps: Map<String, String>): String {
            val erased = rawType.substringBefore('<').substringBefore('[').trim()
            if (erased in setOf("int", "long", "float", "double", "boolean", "byte", "short", "char", "void")) return erased
            if ('.' in erased) {
                val head = erased.substringBefore('.')
                val tail = erased.substringAfter('.')
                val impHead = curImps[head]
                if (impHead != null) {
                    val nested = "$impHead$${tail.replace('.', '$')}"
                    val mappedNested = mappings.mapClassName(nested, targetIndex, dotInner = false)
                    if (targetIndex?.has(mappedNested) == true) return mappedNested
                }
                return mappings.mapClassName(erased, targetIndex, dotInner = false)
            }
            curImps[erased]?.let { return mappings.mapClassName(it, targetIndex, dotInner = false) }
            if (cuPkg.isNotEmpty() && "$cuPkg.$erased" in sourceClassFqns) return "$cuPkg.$erased"
            cu.findAll(ClassOrInterfaceDeclaration::class.java).firstOrNull { it.nameAsString == erased }
                ?.let { enclosingClassOf(it) }?.let { return it }
            if (erased == "String" || erased == "Object") return "java.lang.$erased"
            return mappings.mapClassName(erased, targetIndex, dotInner = false)
        }

        fun resolveExprType(expr: Expression): String? {
            val curImps = currentImports()
            return when (expr) {
                is ThisExpr -> enclosingClassOf(expr)?.let { mappings.mapClassName(it, targetIndex, dotInner = false) }
                is SuperExpr -> enclosingClassOf(expr)
                    ?.let { mappings.mapClassName(it, targetIndex, dotInner = false) }
                    ?.let { targetIndex?.superclassOf(it) }
                is CastExpr -> resolveTypeStr(expr.type.asString(), curImps)
                is com.github.javaparser.ast.expr.EnclosedExpr -> resolveExprType(expr.inner)
                is ObjectCreationExpr -> resolveTypeStr(expr.type.asString(), curImps)
                is StringLiteralExpr -> "java.lang.String"
                is IntegerLiteralExpr -> "int"
                is DoubleLiteralExpr -> if (expr.value.endsWith("f", ignoreCase = true)) "float" else "double"
                is LongLiteralExpr -> "long"
                is CharLiteralExpr -> "char"
                is BooleanLiteralExpr -> "boolean"
                is UnaryExpr -> resolveExprType(expr.expression)
                is NullLiteralExpr -> "<NULL>"
                is NameExpr -> {
                    val n = expr.nameAsString
                    var lamCur: com.github.javaparser.ast.Node? = expr
                    while (lamCur != null) {
                        if (lamCur is LambdaExpr) {
                            val paramIdx = lamCur.parameters.indexOfFirst { it.nameAsString == n }
                            if (paramIdx >= 0) {
                                val declaredType = lamCur.parameters[paramIdx].type
                                if (declaredType !is com.github.javaparser.ast.type.UnknownType) {
                                    return resolveTypeStr(declaredType.asString(), curImps)
                                }
                                var pNode = lamCur.parentNode.orElse(null)
                                var argNode: com.github.javaparser.ast.Node = lamCur
                                while (pNode is com.github.javaparser.ast.expr.EnclosedExpr) {
                                    argNode = pNode
                                    pNode = pNode.parentNode.orElse(null)
                                }
                                if (pNode is MethodCallExpr && pNode.nameAsString == "withStyle") {
                                    return "net.minecraft.network.chat.Style"
                                }
                                if (lamCur.parameters.size == 1 && pNode is MethodCallExpr && pNode.nameAsString in setOf("forEach", "removeIf")) {
                                    val recScope = pNode.scope.orElse(null)
                                    val recType = when (recScope) {
                                        is NameExpr -> {
                                            val recName = recScope.nameAsString
                                            val encM = recScope.findAncestor(MethodDeclaration::class.java).orElse(null)
                                            val encCls = recScope.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                                            encM?.parameters?.firstOrNull { it.nameAsString == recName }?.type
                                                ?: encM?.findAll(VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == recName }?.type
                                                ?: encCls?.fields?.firstNotNullOfOrNull { fd -> fd.variables.firstOrNull { it.nameAsString == recName }?.type }
                                        }
                                        else -> null
                                    } as? ClassOrInterfaceType
                                    val recSimple = recType?.nameAsString?.substringAfterLast('.')
                                    if (recType != null && recSimple in setOf("List", "ArrayList", "LinkedList", "Set", "HashSet", "LinkedHashSet", "Collection", "Iterable")) {
                                        val elemType = recType.typeArguments.orElse(null)?.firstOrNull()
                                        if (elemType != null) {
                                            return resolveTypeStr(elemType.asString(), curImps)
                                        }
                                    }
                                }
                                val (pMembers, pArgs) = if (targetIndex != null && pNode is MethodCallExpr) {
                                    val pOwner = pNode.scope.orElse(null)?.let(::resolveExprType)
                                        ?: enclosingClassOf(pNode)?.let { mappings.mapClassName(it, targetIndex, dotInner = false) }
                                    val mems = if (pOwner != null) {
                                        val pAncs = if (targetIndex.has(pOwner)) listOf(pOwner) else targetAncestorsOf(pOwner).filter { targetIndex.has(it) }
                                        pAncs.flatMap { anc -> targetIndex.findMethodByArity(anc, pNode.nameAsString, pNode.arguments.size) }
                                    } else emptyList()
                                    mems to pNode.arguments
                                } else if (targetIndex != null && pNode is ObjectCreationExpr) {
                                    val pOwner = resolveTypeStr(pNode.type.asString(), curImps)
                                    val mems = targetIndex.constructors(pOwner).filter { it.arity == pNode.arguments.size }
                                    mems to pNode.arguments
                                } else emptyList<Forge1165SdkIndex.Member>() to NodeList<Expression>()
                                val argIdx = pArgs.indexOfFirst { it === argNode }
                                if (argIdx >= 0 && pMembers.isNotEmpty()) {
                                    val resolvedCands = linkedSetOf<String>()
                                    for (m in pMembers) {
                                        if (!m.isVisible || m.signature.isNullOrBlank()) continue
                                        val pSigs = parseGenericMethodParamSigs(m.signature!!)
                                        val argSig = pSigs.getOrNull(argIdx) ?: continue
                                        val typeArgs = extractClassTypeArgFqns(argSig)
                                        val rawTokens = extractClassTypeArgTokens(argSig)
                                        var cand = when {
                                            typeArgs.size >= lamCur.parameters.size -> typeArgs.getOrNull(paramIdx)
                                            lamCur.parameters.size == 2 && typeArgs.size == 1 && ("Operator" in argSig || "Comparator" in argSig) -> typeArgs[0]
                                            else -> null
                                        }
                                        if (cand == null && paramIdx < rawTokens.size) {
                                            val rawTok = rawTokens[paramIdx]
                                            if (rawTok.startsWith("T") && rawTok.endsWith(";")) {
                                                val siblingMatch = pSigs.withIndex().firstNotNullOfOrNull { (j, sibSig) ->
                                                    if (j == argIdx || j >= pArgs.size) null
                                                    else {
                                                        val sibIdx = extractClassTypeArgTokens(sibSig).indexOf(rawTok)
                                                        if (sibIdx < 0) null
                                                        else {
                                                            val sibExpr = pArgs[j]
                                                            when (sibExpr) {
                                                                is FieldAccessExpr -> {
                                                                    val sibOwner = resolveExprType(sibExpr.scope)
                                                                    val fSig = if (sibOwner != null && targetIndex != null) {
                                                                        targetAncestorsOf(sibOwner).filter { targetIndex.has(it) }
                                                                            .firstNotNullOfOrNull { anc -> targetIndex.findField(anc, sibExpr.nameAsString)?.signature }
                                                                    } else null
                                                                    fSig?.let { extractClassTypeArgFqns(it).getOrNull(sibIdx) }
                                                                }
                                                                is NameExpr -> {
                                                                    val encM = sibExpr.findAncestor(MethodDeclaration::class.java).orElse(null)
                                                                    val declT = encM?.parameters?.firstOrNull { it.nameAsString == sibExpr.nameAsString }?.type
                                                                        ?: encM?.findAll(VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == sibExpr.nameAsString }?.type
                                                                    val ta = (declT as? ClassOrInterfaceType)?.typeArguments?.orElse(null)?.getOrNull(sibIdx)
                                                                    ta?.let { resolveTypeStr(it.asString(), curImps) }
                                                                }
                                                                else -> null
                                                            }
                                                        }
                                                    }
                                                }
                                                if (siblingMatch != null) cand = siblingMatch
                                            }
                                        }
                                        if (cand != null) resolvedCands += cand
                                    }
                                    if (resolvedCands.size == 1) return resolvedCands.single()
                                }
                            }
                        }
                        if (lamCur is ForEachStmt && lamCur.variable.variables.any { it.nameAsString == n }) {
                            return resolveTypeStr(lamCur.variable.commonType.asString(), curImps)
                        }
                        lamCur = lamCur.parentNode.orElse(null)
                    }
                    val cd = expr.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
                    cd?.parameters?.firstOrNull { it.nameAsString == n }?.let { return resolveTypeStr(it.typeAsString, curImps) }
                    cd?.findAll(VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == n }?.let { return resolveTypeStr(it.typeAsString, curImps) }
                    val encCls = expr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    encCls?.fields?.firstNotNullOfOrNull { fd ->
                        fd.variables.firstOrNull { it.nameAsString == n }?.let { resolveTypeStr(fd.commonType.asString(), curImps) }
                    }?.let { return it }
                    val encFqn = encCls?.let { enclosingClassOf(it) }?.let { mappings.mapClassName(it, targetIndex, dotInner = false) }
                    if (encFqn != null && targetIndex != null) {
                        for (anc in targetAncestorsOf(encFqn)) {
                            targetIndex.findField(anc, n)?.let { return descToFqn(it.desc) }
                        }
                    }
                    curImps[n]?.let { return mappings.mapClassName(it, targetIndex, dotInner = false) }
                    if (cuPkg.isNotEmpty() && "$cuPkg.$n" in sourceClassFqns) "$cuPkg.$n" else null
                }
                is FieldAccessExpr -> {
                    val scFqn = resolveExprType(expr.scope)
                    if (scFqn != null) {
                        val scSimple = scFqn.substringAfterLast('.').substringAfterLast('$')
                        val fLookup = fieldTypeLookup(scFqn, expr.nameAsString) ?: fieldTypeLookup(scSimple, expr.nameAsString)
                        if (fLookup != null) return resolveTypeStr(fLookup, curImps)
                        val nested = "$scFqn$${expr.nameAsString}"
                        if (targetIndex?.has(nested) == true) return nested
                        if (targetIndex != null) {
                            targetIndex.findField(scFqn, expr.nameAsString)?.let { return descToFqn(it.desc) }
                            targetAncestorsOf(scFqn)
                                .filter { targetIndex.has(it) }
                                .firstNotNullOfOrNull { anc -> targetIndex.findField(anc, expr.nameAsString)?.let { descToFqn(it.desc) } }
                                ?.let { return it }
                        }
                        val sameCls = classesBySimple[scSimple]
                        sameCls?.fields?.firstNotNullOfOrNull { fd ->
                            fd.variables.firstOrNull { it.nameAsString == expr.nameAsString }?.let { resolveTypeStr(fd.commonType.asString(), curImps) }
                        }?.let { return it }
                    }
                    null
                }
                is MethodCallExpr -> {
                    val sc = expr.scope.orElse(null)
                    if (expr.nameAsString == "get" && expr.arguments.isEmpty() && sc is FieldAccessExpr) {
                        val scOwnerFqn = resolveExprType(sc.scope)
                        val scOwner = scOwnerFqn?.substringAfterLast('.') ?: sc.scope.toString()
                        val resolvedArg0 = fieldTypeLookup("${scOwnerFqn ?: scOwner}#${sc.nameAsString}", "<arg0>")
                            ?: fieldTypeLookup("$scOwner#${sc.nameAsString}", "<arg0>")
                        if (resolvedArg0 != null) {
                            return mappings.mapClassName(resolvedArg0, targetIndex, dotInner = false)
                        }
                        val rawF = fieldTypeLookup(scOwner, sc.nameAsString)
                            ?: classesBySimple[scOwner]?.fields?.firstNotNullOfOrNull { fd ->
                                fd.variables.firstOrNull { it.nameAsString == sc.nameAsString }?.let { fd.commonType.asString() }
                            }
                        if (rawF != null && '<' in rawF) {
                            val inner = rawF.substringAfter('<').substringBeforeLast('>').substringBefore(',').trim()
                            return resolveTypeStr(inner, curImps)
                        }
                    }
                    val ownerFqn = if (sc != null) resolveExprType(sc) else enclosingClassOf(expr)?.let { mappings.mapClassName(it, targetIndex, dotInner = false) }
                    if (ownerFqn != null && targetIndex != null) {
                        val ancs = if (targetIndex.has(ownerFqn)) listOf(ownerFqn) else targetAncestorsOf(ownerFqn).filter { targetIndex.has(it) }
                        val effectiveSpecific = linkedSetOf<String>()
                        val effectiveAny = linkedSetOf<String>()
                        val typeVarRetParams = linkedSetOf<String>()
                        for (anc in ancs) {
                            val cands = targetIndex.findMethodByArity(anc, expr.nameAsString, expr.arguments.size).filter { it.isVisible }
                            for (m in cands) {
                                val erasedRet = descToFqn(m.returnType)
                                val retSig = m.signature?.substringAfter(')', "")?.substringBefore('^').orEmpty()
                                val effRet = if (retSig.startsWith("T") && retSig.endsWith(";") &&
                                    erasedRet != null && erasedRet != "java.lang.Object" &&
                                    erasedRet in targetAncestorsOf(ownerFqn)
                                ) {
                                    ownerFqn
                                } else {
                                    erasedRet
                                }
                                if (effRet != null) {
                                    effectiveAny += effRet
                                    if (effRet != "java.lang.Object") {
                                        effectiveSpecific += effRet
                                    } else if (retSig.startsWith("T") && retSig.endsWith(";")) {
                                        typeVarRetParams += retSig.substring(1, retSig.length - 1)
                                    }
                                }
                            }
                        }
                        if (effectiveSpecific.size == 1) return effectiveSpecific.single()
                        if (effectiveSpecific.size > 1) {
                            val best = effectiveSpecific.filter { cand ->
                                effectiveSpecific.all { other -> other == cand || other in targetAncestorsOf(cand) }
                            }
                            if (best.size == 1) return best.single()
                        }
                        if (effectiveSpecific.isEmpty() && typeVarRetParams.size == 1 && sc != null) {
                            val paramName = typeVarRetParams.single()
                            val pIdx = findClassTypeParamIndex(targetIndex.classes[ownerFqn]?.signature, paramName)
                            if (pIdx >= 0) {
                                var cur: Expression? = sc
                                var hops = 0
                                while (cur is MethodCallExpr && hops < 16) {
                                    val curSc = cur.scope.orElse(null) ?: break
                                    val curScType = resolveExprType(curSc)
                                    if (curScType == ownerFqn) {
                                        cur = curSc
                                        hops++
                                    } else {
                                        break
                                    }
                                }
                                val producerResolved = when (cur) {
                                    is MethodCallExpr -> {
                                        val curSc = cur.scope.orElse(null)
                                        val curOwner = if (curSc != null) resolveExprType(curSc)
                                        else enclosingClassOf(cur)?.let { mappings.mapClassName(it, targetIndex, dotInner = false) }
                                        var foundType: String? = null
                                        if (curOwner != null) {
                                            val cAncs = if (targetIndex.has(curOwner)) listOf(curOwner) else targetAncestorsOf(curOwner).filter { targetIndex.has(it) }
                                            val fromIdx = cAncs.flatMap { anc ->
                                                targetIndex.findMethodByArity(anc, cur.nameAsString, cur.arguments.size)
                                                    .filter { it.isVisible && !it.signature.isNullOrBlank() }
                                                    .mapNotNull { m ->
                                                        val rSig = m.signature!!.substringAfter(')', "").substringBefore('^')
                                                        extractClassTypeArgFqns(rSig).getOrNull(pIdx)
                                                    }
                                            }.distinct()
                                            if (fromIdx.size == 1) {
                                                foundType = fromIdx.single()
                                            } else {
                                                val cSimple = curOwner.substringAfterLast('.').substringAfterLast('$')
                                                val clsDecl = classesBySimple[cSimple] ?: expr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                                                val astMd = clsDecl?.methods?.firstOrNull { it.nameAsString == cur.nameAsString && it.parameters.size == cur.arguments.size }
                                                val astArg = (astMd?.type as? ClassOrInterfaceType)?.typeArguments?.orElse(null)?.getOrNull(pIdx)
                                                if (astArg != null) {
                                                    foundType = resolveTypeStr(astArg.asString(), curImps)
                                                }
                                            }
                                        }
                                        foundType
                                    }
                                    is NameExpr -> {
                                        val encM = cur.findAncestor(MethodDeclaration::class.java).orElse(null)
                                        val encCls = cur.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                                        val declT = encM?.parameters?.firstOrNull { it.nameAsString == cur.nameAsString }?.type
                                            ?: encM?.findAll(VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == cur.nameAsString }?.type
                                            ?: encCls?.fields?.firstNotNullOfOrNull { fd ->
                                                fd.variables.firstOrNull { it.nameAsString == cur.nameAsString }?.let { fd.commonType }
                                            }
                                        val astArg = (declT as? ClassOrInterfaceType)?.typeArguments?.orElse(null)?.getOrNull(pIdx)
                                        astArg?.let { resolveTypeStr(it.asString(), curImps) }
                                    }
                                    else -> null
                                }
                                if (producerResolved != null) return producerResolved
                            }
                        }
                        if (effectiveAny.size == 1) return effectiveAny.single()
                    }
                    if (ownerFqn != null) {
                        methodReturnTypeLookup(ownerFqn, expr.nameAsString)?.let { rawRet ->
                            return resolveTypeStr(rawRet, curImps)
                        }
                        targetAncestorsOf(ownerFqn).firstNotNullOfOrNull { anc ->
                            methodReturnTypeLookup(anc, expr.nameAsString)
                        }?.let { rawRet ->
                            return resolveTypeStr(rawRet, curImps)
                        }
                    }
                    val ownerSimple = ownerFqn?.substringAfterLast('.')?.substringAfterLast('$')
                    val targetClsDecl = (ownerSimple?.let { classesBySimple[it] }
                        ?: expr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null))
                    targetClsDecl?.methods?.firstOrNull { it.nameAsString == expr.nameAsString && it.parameters.size == expr.arguments.size }
                        ?.let { return resolveTypeStr(it.typeAsString, curImps) }
                    null
                }
                else -> null
            }
        }

        // 7. Expression / Statement-level post-rename rewrites
        for (mref in cu.findAll(MethodReferenceExpr::class.java).toList()) {
            if (mref.identifier == "func_227552_a_") {
                mref.setIdentifier("copy")
                changed = true
            } else if (mref.identifier == "getEntityWorld") {
                val mrefScFqn = resolveExprType(mref.scope)
                val isEntityRef = mrefScFqn != null && targetIndex != null && (
                    "net.minecraft.world.entity.Entity" in targetAncestorsOf(mrefScFqn) ||
                        mrefScFqn == "net.minecraft.world.entity.Entity" ||
                        mrefScFqn == "net.minecraft.world.entity.player.Player"
                    )
                if (isEntityRef || "player" in mref.scope.toString().lowercase()) {
                    mref.setIdentifier("getLevel")
                    changed = true
                }
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.toString() == "CopyNbtFunction.Source.BLOCK_ENTITY" ||
                fa.toString() == "net.minecraft.world.level.storage.loot.functions.CopyNbtFunction.Source.BLOCK_ENTITY"
            ) {
                fa.replace(StaticJavaParser.parseExpression("ContextNbtProvider.BLOCK_ENTITY"))
                addImports += "net.minecraft.world.level.storage.loot.providers.nbt.ContextNbtProvider"
                changed = true
            }
        }
        for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (t.nameAsString == "StructureStart" && t.typeArguments.isPresent) {
                t.removeTypeArguments()
                changed = true
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            val sc = call.scope.orElse(null)
            val scStr = sc?.toString() ?: ""
            when {
                call.nameAsString == "showDurabilityBar" && call.arguments.size == 1 && sc is SuperExpr -> {
                    call.setName("isBarVisible")
                    changed = true
                }
                call.nameAsString == "getRGBDurabilityForDisplay" && call.arguments.size == 1 && sc is SuperExpr -> {
                    call.setName("getBarColor")
                    changed = true
                }
                call.nameAsString == "register" && call.arguments.size == 1 && scStr == "Pools" -> {
                    val vd = call.parentNode.orElse(null) as? VariableDeclarator
                    if (vd != null && "Holder" !in vd.typeAsString) {
                        call.replace(MethodCallExpr(call.clone(), "value"))
                        changed = true
                    }
                }
                call.nameAsString == "register" && call.arguments.size == 3 && scStr == "BuiltinRegistries" -> {
                    val encRet = call.findAncestor(MethodDeclaration::class.java).map { it.typeAsString }.orElse("")
                    if ("Holder" !in encRet && ("Configured" in encRet || "CONFIGURED_" in call.getArgument(0).toString())) {
                        call.setScope(NameExpr("Registry"))
                        addImports += "net.minecraft.core.Registry"
                        changed = true
                    }
                }
                call.nameAsString == "register" && call.arguments.size == 3 &&
                    scStr in setOf("Registry", "net.minecraft.core.Registry") &&
                    (call.getArgument(0).toString().startsWith("Registry.") || call.getArgument(0).toString().startsWith("net.minecraft.core.Registry.")) -> {
                    call.setScope(NameExpr("RegistrySupport"))
                    neededSupports += "RegistrySupport"
                    if (rootSupportPkg.isNotEmpty()) {
                        addImports += "$rootSupportPkg.RegistrySupport"
                    }
                    changed = true
                }
                call.nameAsString == "get" && call.arguments.size == 1 && sc != null -> {
                    val vd = call.parentNode.orElse(null) as? VariableDeclarator
                    if (vd != null && vd.typeAsString == "StructureTemplate") {
                        call.setName("getOrCreate")
                        changed = true
                    }
                }
                call.nameAsString == "getSize" && call.arguments.size == 1 && sc != null -> {
                    val vd = call.parentNode.orElse(null) as? VariableDeclarator
                    if (vd != null && vd.typeAsString == "BlockPos") {
                        call.replace(StaticJavaParser.parseExpression("new BlockPos(${call.clone()})"))
                        addImports += "net.minecraft.core.BlockPos"
                        changed = true
                    }
                }
                call.nameAsString == "getResourceKey" && call.arguments.size == 1 && ("BIOME_REGISTRY" in scStr || "BIOME_KEY" in scStr) -> {
                    val a0 = call.getArgument(0) as? MethodCallExpr
                    if (a0 != null && a0.nameAsString == "getBiome" && a0.arguments.size == 1) {
                        call.replace(MethodCallExpr(a0.clone(), "unwrapKey"))
                        changed = true
                    }
                }
                call.nameAsString == "findNearestMapFeature" && call.arguments.size == 4 && sc != null -> {
                    val a0 = call.getArgument(0).clone()
                    if ("TagKey" !in a0.toString()) {
                        call.setArgument(0, StaticJavaParser.parseExpression("TagKey.create(Registry.CONFIGURED_STRUCTURE_FEATURE_REGISTRY, ($a0).getRegistryName())"))
                        addImports += "net.minecraft.tags.TagKey"
                        addImports += "net.minecraft.core.Registry"
                        changed = true
                    }
                }
                call.nameAsString == "getStructureName" && call.arguments.isEmpty() && sc != null -> {
                    call.replace(StaticJavaParser.parseExpression("String.valueOf(($sc).getRegistryName())"))
                    changed = true
                }
                call.nameAsString == "getStartForFeature" && call.arguments.size == 3 && sc != null -> {
                    val a0 = call.getArgument(0).clone()
                    val a1 = call.getArgument(1).clone()
                    val a2 = call.getArgument(2).clone()
                    if ("SectionPos" !in a0.toString()) {
                        call.replace(
                            StaticJavaParser.parseExpression(
                                "ChunkGenerator.allConfigurations(($sc).registryAccess().registryOrThrow(Registry.CONFIGURED_STRUCTURE_FEATURE_REGISTRY), $a2).map(_csf -> ($a1) ? ($sc).getStructureWithPieceAt($a0, _csf) : ($sc).getStructureAt($a0, _csf)).filter(StructureStart::isValid).findFirst().orElse(StructureStart.INVALID_START)"
                            )
                        )
                        addImports += "net.minecraft.world.level.chunk.ChunkGenerator"
                        addImports += "net.minecraft.core.Registry"
                        addImports += "net.minecraft.world.level.levelgen.structure.StructureStart"
                        changed = true
                    }
                }
                call.nameAsString == "getBiomes" && call.arguments.size == 4 && sc != null -> {
                    val encM = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val genName = encM?.parameters?.firstOrNull { it.typeAsString == "ChunkGenerator" }?.nameAsString
                        ?: encM?.findAll(VariableDeclarator::class.java)?.firstOrNull { it.typeAsString == "ChunkGenerator" }?.nameAsString
                        ?: "chunkGenerator"
                    call.setName("getBiomesWithin")
                    call.addArgument(StaticJavaParser.parseExpression("$genName.climateSampler()"))
                    val fe = call.findAncestor(com.github.javaparser.ast.stmt.ForEachStmt::class.java).orElse(null)
                    if (fe != null && fe.variable.commonType.asString() == "Biome") {
                        val bVar = fe.variable.variables.first().nameAsString
                        val holderVar = "_mpBiomeHolder"
                        fe.setVariable(StaticJavaParser.parseVariableDeclarationExpr("Holder<Biome> $holderVar"))
                        val blk = fe.body as? BlockStmt ?: BlockStmt().also { b -> b.addStatement(fe.body.clone()); fe.setBody(b) }
                        blk.statements.add(0, StaticJavaParser.parseStatement("Biome $bVar = $holderVar.value();"))
                        addImports += "net.minecraft.core.Holder"
                    }
                    changed = true
                }
                call.nameAsString == "hasStructure" && call.arguments.size == 1 && "getGenerationSettings()" in scStr -> {
                    call.replace(BooleanLiteralExpr(true))
                    changed = true
                }
                call.nameAsString == "createProper" && call.arguments.size == 6 && scStr == "BoundingBox" -> {
                    val a = call.arguments
                    call.replace(StaticJavaParser.parseExpression("BoundingBox.fromCorners(new Vec3i(${a[0]}, ${a[1]}, ${a[2]}), new Vec3i(${a[3]}, ${a[4]}, ${a[5]}))"))
                    addImports += "net.minecraft.core.Vec3i"
                    changed = true
                }
                call.nameAsString == "inventoryTrigger" && call.arguments.size == 1 -> {
                    val a0 = call.getArgument(0)
                    if ("Predicate" !in a0.toString() && "ItemPredicate" !in a0.toString()) {
                        call.setName("has")
                        changed = true
                    }
                }
                call.nameAsString == "isOutsideSpawningRadius" && call.arguments.size == 1 && sc != null -> {
                    call.setName("getPlayersCloseForSpawning")
                    call.replace(MethodCallExpr(call.clone(), "isEmpty"))
                    changed = true
                }
                call.nameAsString == "isInWorldBounds" && call.arguments.size == 1 && scStr in setOf("Level", "World") -> {
                    val encM = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val lvlName = encM?.parameters?.firstOrNull { "Level" in it.typeAsString || "World" in it.typeAsString }?.nameAsString ?: "world"
                    call.setScope(NameExpr(lvlName))
                    changed = true
                }
                call.nameAsString == "getEntitiesOfClass" && call.arguments.size in 2..3 && sc != null -> {
                    val a0 = call.getArgument(0)
                    val a0Str = a0.toString()
                    val md = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val a0IsWildcardClass = a0Str.endsWith(".getClass()") ||
                        (a0 is NameExpr && md?.findAll(VariableDeclarator::class.java)?.any {
                            it.nameAsString == a0.nameAsString && it.typeAsString.startsWith("Class<?")
                        } == true)
                    if (a0IsWildcardClass && a0 !is com.github.javaparser.ast.expr.ClassExpr && !a0Str.startsWith("((Class")) {
                        val vd = call.findAncestor(VariableDeclarator::class.java).orElse(null)
                        val elemType = (vd?.type as? ClassOrInterfaceType)?.typeArguments?.orElse(null)?.firstOrNull()?.asString()
                        if (elemType != null) {
                            call.setArgument(0, StaticJavaParser.parseExpression("((Class<$elemType>) $a0)"))
                            changed = true
                        }
                    }
                }
                call.nameAsString == "getCreatureAttribute" && call.arguments.isEmpty() && sc != null -> {
                    call.setName("getMobType")
                    changed = true
                }
                call.nameAsString == "getHeldItemOffhand" && call.arguments.isEmpty() && sc != null -> {
                    call.setName("getOffhandItem")
                    changed = true
                }
                call.nameAsString == "getHeldItemMainhand" && call.arguments.isEmpty() && sc != null -> {
                    call.setName("getMainHandItem")
                    changed = true
                }
                call.nameAsString == "getEntitiesWithinAABB" && call.arguments.size in 2..3 && sc != null -> {
                    call.setName("getEntitiesOfClass")
                    changed = true
                }
                call.nameAsString == "isEntityEqual" && call.arguments.size == 1 && sc != null -> {
                    call.setName("is")
                    changed = true
                }
                call.nameAsString == "bucket" && call.arguments.size in 0..1 && sc != null -> {
                    val scFqn = resolveExprType(sc)
                    val hasFluidSourceMethod = scFqn != null && targetIndex != null && targetIndex.has(scFqn) &&
                        targetIndex.findMethodByArity(scFqn, "source", 1).any {
                            it.isVisible && it.signature?.contains("ForgeFlowingFluid\$Properties") == true
                        }
                    if (hasFluidSourceMethod) {
                        val hasUpstreamSource = generateSequence<Expression>(sc) { (it as? MethodCallExpr)?.scope?.orElse(null) }
                            .any { (it as? MethodCallExpr)?.nameAsString == "source" }
                        if (!hasUpstreamSource) {
                            call.setScope(
                                MethodCallExpr(sc.clone(), "source").apply {
                                    addArgument(StaticJavaParser.parseExpression<Expression>("ForgeFlowingFluid.Source::new"))
                                }
                            )
                            addImports += "net.minecraftforge.fluids.ForgeFlowingFluid"
                            changed = true
                        }
                    }
                }
                call.nameAsString == "getHeight" && call.arguments.size == 2 && sc != null &&
                    ("Heightmap" in call.getArgument(0).toString() || "Types" in call.getArgument(0).toString()) -> {
                    call.setName("getHeightmapPos")
                    changed = true
                }
                call.nameAsString == "getTranslationKey" && call.arguments.isEmpty() && sc != null -> {
                    val scFqn = resolveExprType(sc)
                    val resolvedAncs = scFqn?.let(targetAncestorsOf)?.filter { targetIndex != null && targetIndex.has(it) }.orEmpty()
                    val hasDescriptionId = targetIndex != null && resolvedAncs.any { anc ->
                        targetIndex.findMethodByArity(anc, "getDescriptionId", 0).any { it.isVisible }
                    }
                    if (hasDescriptionId) {
                        call.setName("getDescriptionId")
                        changed = true
                    }
                }
                call.nameAsString == "getName" && call.arguments.isEmpty() && sc != null -> {
                    if (resolveExprType(sc) == "net.minecraft.tags.TagKey") {
                        call.setName("location")
                        changed = true
                    }
                }
                call.nameAsString == "getEntity" && call.arguments.isEmpty() && sc != null -> {
                    if (resolveExprType(sc) == "net.minecraft.world.phys.shapes.CollisionContext") {
                        val scClone = sc.clone()
                        call.replace(StaticJavaParser.parseExpression("($scClone instanceof EntityCollisionContext ? ((EntityCollisionContext) $scClone).getEntity() : null)"))
                        addImports += "net.minecraft.world.phys.shapes.EntityCollisionContext"
                        changed = true
                    }
                }
                call.nameAsString == "removedByPlayer" && call.arguments.size == 5 && sc != null -> {
                    if (resolveExprType(sc) == "net.minecraft.world.level.block.state.BlockState") {
                        call.setName("onDestroyedByPlayer")
                        changed = true
                    }
                }
                call.nameAsString == "isIn" && call.arguments.size == 1 && sc != null -> {
                    val scFqn = resolveExprType(sc)
                    if (scFqn != null && targetIndex != null &&
                        (scFqn == "net.minecraft.world.level.material.Fluid" || "net.minecraft.world.level.material.Fluid" in targetAncestorsOf(scFqn))
                    ) {
                        call.setName("is")
                        changed = true
                    }
                }
                call.nameAsString == "isGlowing" && call.arguments.isEmpty() -> {
                    val scFqn = sc?.let(::resolveExprType) ?: enclosingClassOf(call)?.let { mappings.mapClassName(it, targetIndex, dotInner = false) }
                    if (scFqn != null && targetIndex != null &&
                        (scFqn == "net.minecraft.world.entity.Entity" || "net.minecraft.world.entity.Entity" in targetAncestorsOf(scFqn))
                    ) {
                        call.setName("isCurrentlyGlowing")
                        changed = true
                    }
                }
                call.nameAsString == "handleUpdateTag" && call.arguments.size == 2 -> {
                    val scFqn = sc?.let(::resolveExprType) ?: enclosingClassOf(call)?.let { mappings.mapClassName(it, targetIndex, dotInner = false) }
                    if (scFqn != null && targetIndex != null && "net.minecraft.world.level.block.entity.BlockEntity" in targetAncestorsOf(scFqn)) {
                        call.arguments.removeAt(0)
                        changed = true
                    }
                }
                call.nameAsString in setOf("getGui", "getGuiContainer", "getMatrixStack") && call.arguments.isEmpty() && sc != null -> {
                    val scFqn = resolveExprType(sc)
                    val ancs = scFqn?.let(targetAncestorsOf).orEmpty()
                    when {
                        call.nameAsString == "getGui" && "net.minecraftforge.client.event.ScreenEvent" in ancs -> {
                            call.setName("getScreen"); changed = true
                        }
                        call.nameAsString == "getGuiContainer" && "net.minecraftforge.client.event.ContainerScreenEvent" in ancs -> {
                            call.setName("getContainerScreen"); changed = true
                        }
                        call.nameAsString == "getMatrixStack" && "net.minecraftforge.client.event.ContainerScreenEvent\$DrawBackground" in ancs -> {
                            call.setName("getPoseStack"); changed = true
                        }
                    }
                }
                call.nameAsString == "enableRescaleNormal" && call.arguments.isEmpty() && scStr == "RenderSystem" -> {
                    (call.parentNode.orElse(null) as? ExpressionStmt)?.remove()
                    changed = true
                }
                call.nameAsString in setOf("simpleBuilder", "builder") && call.arguments.size == 1 && scStr in setOf("CopyNbtFunction", "net.minecraft.world.level.storage.loot.functions.CopyNbtFunction") -> {
                    call.setName("copyData")
                    changed = true
                }
                call.nameAsString == "of" && call.arguments.size == 1 && scStr == "ConstantRange" -> {
                    call.setScope(NameExpr("ConstantValue"))
                    call.setName("exactly")
                    addImports += "net.minecraft.world.level.storage.loot.providers.number.ConstantValue"
                    cu.imports.removeIf { it.nameAsString == "net.minecraft.loot.ConstantRange" }
                    changed = true
                }
                call.nameAsString == "of" && call.arguments.size == 2 && scStr == "RandomValueRange" -> {
                    call.setScope(NameExpr("UniformGenerator"))
                    call.setName("between")
                    addImports += "net.minecraft.world.level.storage.loot.providers.number.UniformGenerator"
                    cu.imports.removeIf { it.nameAsString == "net.minecraft.loot.RandomValueRange" }
                    changed = true
                }
                call.nameAsString == "getCachedEntity" && call.arguments.isEmpty() && sc != null -> {
                    val scFqn = resolveExprType(sc)
                    if (scFqn != null && targetIndex != null &&
                        (scFqn == "net.minecraft.world.level.BaseSpawner" || "net.minecraft.world.level.BaseSpawner" in targetAncestorsOf(scFqn))
                    ) {
                        call.setName("getOrCreateDisplayEntity")
                        call.addArgument(StaticJavaParser.parseExpression("Minecraft.getInstance().level"))
                        addImports += "net.minecraft.client.Minecraft"
                        changed = true
                    }
                }
                call.nameAsString == "isChunkLoaded" && call.arguments.size == 1 && sc != null -> {
                    val scFqn = resolveExprType(sc)
                    val argFqn = resolveExprType(call.getArgument(0))
                    if (scFqn != null && targetIndex != null &&
                        (scFqn == "net.minecraft.world.level.chunk.ChunkSource" || "net.minecraft.world.level.chunk.ChunkSource" in targetAncestorsOf(scFqn)) &&
                        (argFqn == "net.minecraft.world.level.ChunkPos" || call.getArgument(0).toString() == "pos")
                    ) {
                        val a0 = call.getArgument(0).clone()
                        call.setName("hasChunk")
                        call.setArguments(
                            NodeList(
                                StaticJavaParser.parseExpression("($a0).x"),
                                StaticJavaParser.parseExpression("($a0).z"),
                            )
                        )
                        changed = true
                    }
                }
                call.nameAsString == "find" && call.arguments.size == 1 && sc is ArrayAccessExpr -> {
                    val arrCall = sc.name as? MethodCallExpr
                    val encM = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val worldParam = encM?.parameters?.firstOrNull { p ->
                        p.typeAsString.substringBefore('<').substringAfterLast('.') in setOf("LevelAccessor", "Level", "ServerLevel", "EntityGetter", "LevelReader")
                    }?.nameAsString
                    if (arrCall != null && arrCall.nameAsString == "getEntityLists" && arrCall.arguments.isEmpty() && arrCall.scope.isPresent && worldParam != null) {
                        val chunkExpr = arrCall.scope.get().clone()
                        val yExpr = sc.index.clone()
                        val clazzExpr = call.getArgument(0).clone()
                        call.replace(
                            StaticJavaParser.parseExpression(
                                "$worldParam.getEntitiesOfClass($clazzExpr, new AABB(($chunkExpr).getPos().getMinBlockX(), ($yExpr) << 4, ($chunkExpr).getPos().getMinBlockZ(), ($chunkExpr).getPos().getMaxBlockX() + 1, (($yExpr) << 4) + 16, ($chunkExpr).getPos().getMaxBlockZ() + 1))"
                            )
                        )
                        addImports += "net.minecraft.world.phys.AABB"
                        changed = true
                    }
                }
                call.nameAsString == "register" && call.arguments.size == 2 && sc != null -> {
                    if (resolveExprType(sc) == "net.minecraft.client.renderer.entity.EntityRenderDispatcher") {
                        val rendererArg = call.getArgument(1)
                        val mgrStr = sc.toString()
                        if (rendererArg is ObjectCreationExpr) {
                            val oce = rendererArg.clone()
                            for (idx in oce.arguments.indices) {
                                val arg = oce.getArgument(idx)
                                if (arg.toString() == mgrStr) {
                                    oce.setArgument(idx, NameExpr("_ctx"))
                                }
                            }
                            call.setScope(NameExpr("EntityRenderers"))
                            call.setArgument(1, StaticJavaParser.parseExpression<Expression>("_ctx -> $oce"))
                            addImports += "net.minecraft.client.renderer.entity.EntityRenderers"
                            changed = true
                        }
                    }
                }
                call.nameAsString == "drawHoveringText" && call.arguments.size == 8 && scStr == "GuiUtils" -> {
                    val poseArg = call.getArgument(0).clone()
                    val linesArg = call.getArgument(1).clone()
                    val mxArg = call.getArgument(2).clone()
                    val myArg = call.getArgument(3).clone()
                    val fontArg = call.getArgument(7).clone()
                    val encCls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val encAnc = encCls?.let { enclosingClassOf(it) }?.let(targetAncestorsOf).orEmpty()
                    val es = call.parentNode.orElse(null) as? ExpressionStmt
                    if ("net.minecraft.client.gui.screens.Screen" in encAnc) {
                        call.replace(StaticJavaParser.parseExpression("this.renderComponentTooltip($poseArg, $linesArg, $mxArg, $myArg, $fontArg)"))
                        changed = true
                    } else if (es != null) {
                        es.replace(StaticJavaParser.parseStatement("if (Minecraft.getInstance().screen != null) { Minecraft.getInstance().screen.renderComponentTooltip($poseArg, $linesArg, $mxArg, $myArg, $fontArg); }"))
                        addImports += "net.minecraft.client.Minecraft"
                        changed = true
                    }
                }
                call.nameAsString == "setColor" && call.arguments.size == 1 && sc != null -> {
                    if (resolveExprType(sc) == "net.minecraft.network.chat.Style") {
                        call.setName("withColor")
                        changed = true
                    }
                }
                call.nameAsString == "notInRaid" && call.arguments.isEmpty() && sc != null -> {
                    call.setName("canJoinPatrol")
                    changed = true
                }
            }
        }

        if (cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraftforge.client.gui.GuiUtils" } &&
            cu.findAll(NameExpr::class.java).none { it.nameAsString == "GuiUtils" }
        ) {
            if (cu.imports.removeIf { it.nameAsString == "net.minecraftforge.client.gui.GuiUtils" }) {
                changed = true
            }
        }

        if (targetIndex != null) {
            // 7b. Generic catalog evolved-method renames & 2->3 arg FriendlyByteBuf decoder injection
            val hasCatalogBuilderImports = cu.imports.any { imp ->
                sdkContext.isCatalogPackage(imp.nameAsString) && ("Builder" in imp.nameAsString || "Registrate" in imp.nameAsString)
            }
            for (call in cu.findAll(MethodCallExpr::class.java).reversed()) {
                if (call.findCompilationUnit().isEmpty) continue
                val sc = call.scope.orElse(null) ?: continue
                val rawOwnerFqn = resolveExprType(sc)
                val ownerFqn = when {
                    rawOwnerFqn == null -> null
                    sdkContext.isCatalogPackage(rawOwnerFqn) && targetIndex.has(rawOwnerFqn) -> rawOwnerFqn
                    else -> targetAncestorsOf(rawOwnerFqn).firstOrNull { sdkContext.isCatalogPackage(it) && targetIndex.has(it) }
                }
                val arity = call.arguments.size
                if (ownerFqn == null) {
                    if (rawOwnerFqn == "java.lang.Object" && hasCatalogBuilderImports) {
                        val termTarget = mapOf(
                            "tileEntity" to "blockEntity",
                            "simpleTileEntity" to "simpleBlockEntity",
                            "container" to "menu",
                            "itemGroup" to "creativeModeTab",
                        )[call.nameAsString]
                        if (termTarget != null) {
                            call.setName(termTarget)
                            changed = true
                        }
                    }
                    continue
                }
                if (targetIndex.findMethodByArity(ownerFqn, call.nameAsString, arity).any { it.isVisible }) continue
                val ownerAncs = targetAncestorsOf(ownerFqn)
                when {
                    call.nameAsString == "itemGroup" && arity in 1..2 && targetIndex.findMethodByArity(ownerFqn, "creativeModeTab", arity).any { it.isVisible } -> {
                        call.setName("creativeModeTab"); changed = true
                    }
                    call.nameAsString == "container" && arity in 2..4 && targetIndex.findMethodByArity(ownerFqn, "menu", arity).any { it.isVisible } -> {
                        call.setName("menu"); changed = true
                    }
                    call.nameAsString == "tileEntity" && arity in 1..3 && targetIndex.findMethodByArity(ownerFqn, "blockEntity", arity).any { it.isVisible } -> {
                        call.setName("blockEntity"); changed = true
                    }
                    call.nameAsString == "simpleTileEntity" && arity in 1..3 && targetIndex.findMethodByArity(ownerFqn, "simpleBlockEntity", arity).any { it.isVisible } -> {
                        call.setName("simpleBlockEntity"); changed = true
                    }
                    call.nameAsString == "registerLootTable" && arity == 2 && "net.minecraft.data.loot.BlockLoot" in ownerAncs -> {
                        call.setName("add"); changed = true
                    }
                    call.nameAsString == "getOrCreateBuilder" && arity == 1 && "net.minecraft.data.tags.TagsProvider" in ownerAncs -> {
                        call.setName("tag"); changed = true
                    }
                    call.nameAsString == "getFloat" && arity == 1 && targetIndex.findMethodByArity(ownerFqn, "get", 1).any { it.isVisible } -> {
                        call.setName("get"); changed = true
                    }
                    call.nameAsString == "getModifier" && arity == 1 && targetIndex.findMethodByArity(ownerFqn, "getMultiplier", 1).any { it.isVisible } -> {
                        call.setName("getMultiplier"); changed = true
                    }
                    call.nameAsString == "getBonus" && arity == 1 && targetIndex.findMethodByArity(ownerFqn, "getBaseStat", 1).any { it.isVisible } -> {
                        call.setName("getBaseStat"); changed = true
                    }
                    call.nameAsString == "stat" && arity == 2 && targetIndex.findMethodByArity(ownerFqn, "statAll", 2).any { it.isVisible } -> {
                        call.setName("statAll"); changed = true
                    }
                    arity == 2 && call.getArgument(1) is ClassExpr -> {
                        val hasThreeArgBufDecoder = targetIndex.findMethodByArity(ownerFqn, call.nameAsString, 3).any { m ->
                            m.isVisible &&
                                parseDescriptorParamTypes(m.desc).getOrNull(2) == "java.util.function.Function" &&
                                m.signature?.contains("FriendlyByteBuf") == true
                        }
                        if (hasThreeArgBufDecoder) {
                            val clsSimple = (call.getArgument(1) as ClassExpr).type.asString().substringBefore('<').trim()
                            if (clsSimple.matches(Regex("""[A-Za-z_][A-Za-z0-9_.$]*"""))) {
                                call.addArgument(StaticJavaParser.parseExpression<Expression>("_buf -> { $clsSimple _s = new $clsSimple(); _s.decode(_buf); return _s; }"))
                                changed = true
                            }
                        }
                    }
                }
            }

            // 7c. Generic catalog ID-unwrapping .getId() on mismatched argument types (targetIndex & local overloads)
            val primitiveTypeSet = setOf("int", "long", "float", "double", "boolean", "byte", "short", "char", "I", "J", "F", "D", "Z", "B", "S", "C")
            val jvmToPrimitive = mapOf(
                "I" to "int", "J" to "long", "F" to "float", "D" to "double",
                "Z" to "boolean", "B" to "byte", "S" to "short", "C" to "char",
            )
            val numericWideningRank = mapOf(
                "byte" to 1, "short" to 2, "int" to 3, "long" to 4, "float" to 5, "double" to 6,
            )
            val charWidensTo = setOf("int", "long", "float", "double")
            fun isAssignableFqn(argFqn: String?, expectedFqn: String): Boolean {
                if (argFqn == null) return expectedFqn !in primitiveTypeSet
                if (argFqn == "<NULL>") return expectedFqn !in primitiveTypeSet
                if (sdkContext.isCatalogPackage(argFqn) && !targetIndex.has(argFqn) && argFqn !in sourceClassFqns) {
                    return expectedFqn !in primitiveTypeSet
                }
                val normArg = jvmToPrimitive[argFqn] ?: argFqn
                val normExp = jvmToPrimitive[expectedFqn] ?: expectedFqn
                if (normArg == normExp || normExp == "java.lang.Object") return true
                val argRank = numericWideningRank[normArg]
                val expRank = numericWideningRank[normExp]
                if (argRank != null && expRank != null && argRank <= expRank) return true
                if (normArg == "char" && normExp in charWidensTo) return true
                if (normExp in targetAncestorsOf(normArg)) return true
                return targetIndex.has(normArg) && targetIndex.isSubtype(normArg, normExp)
            }

            fun expectedTypesForCandidate(paramFQNs: List<String>, hasTrailingArray: Boolean, argCount: Int): List<List<String>> {
                val out = mutableListOf<List<String>>()
                if (paramFQNs.size == argCount) out += paramFQNs
                val last = paramFQNs.lastOrNull()
                if (hasTrailingArray && last != null && last.startsWith("[") && argCount >= paramFQNs.size - 1) {
                    val elemFqn = if (last.startsWith("[L") && last.endsWith(";")) last.substring(2, last.length - 1).replace('/', '.') else last
                    val expanded = ArrayList<String>(argCount)
                    for (i in 0 until paramFQNs.size - 1) expanded += paramFQNs[i]
                    while (expanded.size < argCount) expanded += elemFqn
                    out += expanded
                }
                return out
            }

            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.findCompilationUnit().isEmpty || call.arguments.isEmpty()) continue
                val sc = call.scope.orElse(null)
                val encCls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val encFqn = enclosingClassOf(call)?.let { mappings.mapClassName(it, targetIndex, dotInner = false) }
                val ownerFqn = if (sc != null) resolveExprType(sc) else encFqn
                if (ownerFqn == null) continue

                val candidates = mutableListOf<Pair<List<String>, Boolean>>()
                if ((sc == null || sc is ThisExpr) && encCls != null) {
                    val curImps = currentImports()
                    for (md in encCls.methods) {
                        if (md.nameAsString == call.nameAsString) {
                            val pFqns = md.parameters.map { p ->
                                val base = resolveTypeStr(p.typeAsString, curImps)
                                if (p.isVarArgs) "[L${base.replace('.', '/')};" else base
                            }
                            candidates += (pFqns to (md.parameters.lastOrNull()?.isVarArgs == true))
                        }
                    }
                }
                for (anc in targetAncestorsOf(ownerFqn).filter { targetIndex.has(it) }) {
                    for (m in targetIndex.findMethodsByName(anc, call.nameAsString)) {
                        if (!m.isVisible) continue
                        val rawDescs = Regex("""L[^;]+;|\[+L[^;]+;|\[+[ZBCSIFJD]|[ZBCSIFJD]""").findAll(m.params).map { mr ->
                            val tok = mr.value
                            if (tok.startsWith("L") && tok.endsWith(";")) tok.substring(1, tok.length - 1).replace('/', '.') else tok
                        }.toList()
                        val isVarargs = (m.flags and javassist.bytecode.AccessFlag.VARARGS != 0) || rawDescs.lastOrNull()?.startsWith("[") == true
                        candidates += (rawDescs to isVarargs)
                    }
                }
                val matchingShape = candidates.flatMap { (pf, varArg) -> expectedTypesForCandidate(pf, varArg, call.arguments.size) }
                if (matchingShape.isEmpty()) continue

                val argTypes = call.arguments.map { arg -> resolveExprType(arg) }

                val alreadyMatches = matchingShape.any { expected ->
                    expected.indices.all { i -> isAssignableFqn(argTypes[i], expected[i]) }
                }
                if (alreadyMatches) continue

                val getIdReturnByArg = argTypes.map { argFqn ->
                    if (argFqn == null || argFqn == "<NULL>") {
                        null
                    } else if (!sdkContext.isCatalogPackage(argFqn) && targetAncestorsOf(argFqn).none { sdkContext.isCatalogPackage(it) }) {
                        null
                    } else {
                        targetAncestorsOf(argFqn)
                            .filter { targetIndex.has(it) }
                            .firstNotNullOfOrNull { anc ->
                                targetIndex.findMethodByArity(anc, "getId", 0)
                                    .firstNotNullOfOrNull { if (it.isVisible) descToFqn(it.returnType) else null }
                            }
                    }
                }
                val fixIndices = matchingShape.firstNotNullOfOrNull { expected ->
                    val edits = mutableListOf<Int>()
                    var ok = true
                    for (i in expected.indices) {
                        val aFqn = argTypes[i]
                        val eFqn = expected[i]
                        if (isAssignableFqn(aFqn, eFqn)) continue
                        val idRet = getIdReturnByArg[i]
                        if (idRet != null && isAssignableFqn(idRet, eFqn)) {
                            edits += i
                        } else {
                            ok = false; break
                        }
                    }
                    if (ok && edits.isNotEmpty()) edits else null
                }
                if (fixIndices != null) {
                    for (idx in fixIndices) {
                        call.setArgument(idx, MethodCallExpr(call.getArgument(idx).clone(), "getId"))
                    }
                    changed = true
                }
            }

            // 7d. ForEachStmt loop variable supertype widening against generic collection return signature
            for (fe in cu.findAll(ForEachStmt::class.java).toList()) {
                val iterCall = fe.iterable as? MethodCallExpr ?: continue
                val ownerFqn = iterCall.scope.orElse(null)?.let(::resolveExprType) ?: continue
                if (!targetIndex.has(ownerFqn)) continue
                val curImps = currentImports()
                val elemFqn = resolveTypeStr(fe.variable.commonType.asString(), curImps)
                val sigs = targetIndex.findMethodByArity(ownerFqn, iterCall.nameAsString, iterCall.arguments.size)
                    .filter { it.isVisible && it.signature != null }
                val actualElemFqn = sigs.firstNotNullOfOrNull { tm ->
                    Regex("""\)Ljava/util/(?:List|Collection|Set|Iterable)<L([^;<>]+);>;""").find(tm.signature!!)?.groupValues?.get(1)?.replace('/', '.')
                } ?: continue
                if (actualElemFqn != elemFqn && actualElemFqn in targetIndex.ancestors(elemFqn)) {
                    val actualSimple = actualElemFqn.substringAfterLast('.').replace('$', '.')
                    fe.variable.getVariable(0).setType(StaticJavaParser.parseClassOrInterfaceType(actualSimple))
                    addImports += if ('$' in actualElemFqn) actualElemFqn.substringBefore('$') else actualElemFqn
                    changed = true
                }
            }

            // 7e. Project-internal helper List<X> -> catalog wrapper parameter propagation
            for (cls in allClasses) {
                val curImps = currentImports()
                for (md in cls.methods) {
                    if (md.annotations.any { it.nameAsString == "Override" || it.nameAsString.endsWith(".Override") }) continue
                    val body = md.body.orElse(null) ?: continue
                    for (p in md.parameters) {
                        if (!p.typeAsString.startsWith("List<")) continue
                        val pName = p.nameAsString
                        val wrapperCands = LinkedHashSet<String>()
                        for (mc in body.findAll(MethodCallExpr::class.java)) {
                            val idx = mc.arguments.indexOfFirst { it is NameExpr && it.nameAsString == pName }
                            if (idx < 0) continue
                            val mcOwner = mc.scope.orElse(null)?.let(::resolveExprType)
                                ?: enclosingClassOf(mc)?.let { mappings.mapClassName(it, targetIndex, dotInner = false) }
                                ?: continue
                            val paramSets = targetAncestorsOf(mcOwner)
                                .filter { targetIndex.has(it) }
                                .flatMap { anc -> targetIndex.findMethodByArity(anc, mc.nameAsString, mc.arguments.size) }
                                .filter { it.isVisible }
                                .mapNotNull { parseDescriptorParamTypes(it.desc).getOrNull(idx) }
                                .distinct()
                            if (paramSets.size == 1) {
                                val candW = paramSets.single()
                                if (sdkContext.isCatalogPackage(candW) && !candW.startsWith("java.util.")) {
                                    wrapperCands += candW
                                }
                            }
                        }
                        if (wrapperCands.size != 1) continue
                        val wFqn = wrapperCands.single()
                        val methodsOk = body.findAll(MethodCallExpr::class.java)
                            .filter { it.scope.map { sc -> sc is NameExpr && sc.nameAsString == pName }.orElse(false) }
                            .all { mc -> targetIndex.findMethodByArity(wFqn, mc.nameAsString, mc.arguments.size).any { it.isVisible } }
                        if (methodsOk && resolveTypeStr(p.typeAsString, curImps) != wFqn) {
                            p.setType(StaticJavaParser.parseClassOrInterfaceType(wFqn.substringAfterLast('.').replace('$', '.')))
                            addImports += if ('$' in wFqn) wFqn.substringBefore('$') else wFqn
                            changed = true
                        }
                    }
                }
            }

            // 7f. Unannotated lambda parameter Vanilla builder methods (BlockBehaviour.Properties, Item.Properties, EntityType.Builder)
            val lambdaBuilderRenames = mapOf(
                ("hardnessAndResistance" to 1) to "strength",
                ("hardnessAndResistance" to 2) to "strength",
                ("doesNotBlockMovement" to 0) to "noCollission",
                ("notSolid" to 0) to "noOcclusion",
                ("variableOpacity" to 0) to "dynamicShape",
                ("tickRandomly" to 0) to "randomTicks",
                ("setLightLevel" to 1) to "lightLevel",
                ("setRequiresTool" to 0) to "requiresCorrectToolForDrops",
                ("trackingRange" to 1) to "clientTrackingRange",
                ("containerItem" to 1) to "craftRemainder",
                ("maxStackSize" to 1) to "stacksTo",
            )
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                val rootSc = generateSequence<Expression>(call) { (it as? MethodCallExpr)?.scope?.orElse(null) }.lastOrNull() as? NameExpr ?: continue
                var lam: LambdaExpr? = null
                var nodeCur: com.github.javaparser.ast.Node? = rootSc
                while (nodeCur != null) {
                    if (nodeCur is LambdaExpr && nodeCur.parameters.any { it.nameAsString == rootSc.nameAsString && it.type is com.github.javaparser.ast.type.UnknownType }) {
                        lam = nodeCur
                        break
                    }
                    nodeCur = nodeCur.parentNode.orElse(null)
                }
                if (lam == null) continue
                val rootType = resolveExprType(rootSc)
                if (rootType != null && rootType !in setOf(
                        "net.minecraft.world.level.block.state.BlockBehaviour\$Properties",
                        "net.minecraft.world.item.Item\$Properties",
                        "net.minecraft.world.entity.EntityType\$Builder",
                    )
                ) continue
                val newName = lambdaBuilderRenames[call.nameAsString to call.arguments.size] ?: if (
                    call.nameAsString == "size" && call.arguments.size == 2 &&
                    ("trackingRange" in lam.body.toString() || "clientTrackingRange" in lam.body.toString() ||
                        lam.findAncestor(MethodCallExpr::class.java).map { "entity" in it.toString() }.orElse(false))
                ) {
                    "sized"
                } else {
                    null
                }
                if (newName != null) {
                    call.setName(newName)
                    changed = true
                }
            }

            // 7g. EnergyStorage INBTSerializable<Tag> caller adapters
            for (ret in cu.findAll(ReturnStmt::class.java).toList()) {
                val rawExpr = ret.expression.orElse(null)
                val expr = ((rawExpr as? CastExpr)?.expression ?: rawExpr) as? MethodCallExpr ?: continue
                if (expr.nameAsString != "serializeNBT" || expr.arguments.isNotEmpty()) continue
                val encM = ret.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                if (!encM.typeAsString.endsWith("CompoundTag")) continue
                val sc = expr.scope.orElse(null) ?: continue
                val scFqn = resolveExprType(sc) ?: continue
                val scAncs = targetAncestorsOf(scFqn)
                if ("net.minecraftforge.energy.EnergyStorage" !in scAncs) continue
                if (scFqn in sourceClassFqns && scAncs.none { sdkContext.isCatalogPackage(it) }) continue
                val hasCompoundSerialize = scAncs.any { anc ->
                    anc != "net.minecraftforge.energy.EnergyStorage" && (
                        targetIndex.declaredMethods(anc).any { it.name == "serializeNBT" && it.arity == 0 && it.returnType == "Lnet/minecraft/nbt/CompoundTag;" } ||
                            classesBySimple[anc.substringAfterLast('.').substringAfterLast('$')]?.methods?.any {
                                it.nameAsString == "serializeNBT" && it.parameters.isEmpty() && it.typeAsString.substringAfterLast('.') == "CompoundTag"
                            } == true
                        )
                }
                if (!hasCompoundSerialize && ret.findAncestor(BlockStmt::class.java).isPresent) {
                    val block = ret.findAncestor(BlockStmt::class.java).get()
                    val idx = block.statements.indexOf(ret)
                    if (idx >= 0) {
                        val callStr = expr.toString()
                        block.statements[idx] = StaticJavaParser.parseStatement("Tag _nbtTag = $callStr;")
                        block.statements.add(idx + 1, StaticJavaParser.parseStatement("if (_nbtTag instanceof CompoundTag) { return (CompoundTag) _nbtTag; }"))
                        block.statements.add(idx + 2, StaticJavaParser.parseStatement("CompoundTag _nbtOut = new CompoundTag();"))
                        block.statements.add(idx + 3, StaticJavaParser.parseStatement("if (_nbtTag != null) { _nbtOut.put(\"energy\", _nbtTag); }"))
                        block.statements.add(idx + 4, StaticJavaParser.parseStatement("return _nbtOut;"))
                        addImports += "net.minecraft.nbt.Tag"
                        addImports += "net.minecraft.nbt.CompoundTag"
                        changed = true
                    }
                }
            }
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString != "deserializeNBT" || call.arguments.size != 1) continue
                val encM = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                if (encM?.nameAsString == "deserializeNBT" && encM.parameters.size == 1 && encM.getParameter(0).typeAsString.substringAfterLast('.') == "Tag") continue
                val sc = call.scope.orElse(null) ?: continue
                val scFqn = resolveExprType(sc) ?: continue
                val scAncs = targetAncestorsOf(scFqn)
                if ("net.minecraftforge.energy.EnergyStorage" !in scAncs) continue
                if (scFqn in sourceClassFqns && scAncs.none { sdkContext.isCatalogPackage(it) }) continue
                val hasCompoundDeserialize = scAncs.any { anc ->
                    anc != "net.minecraftforge.energy.EnergyStorage" && (
                        targetIndex.declaredMethods(anc).any { it.name == "deserializeNBT" && it.arity == 1 && it.desc.startsWith("(Lnet/minecraft/nbt/CompoundTag;)") } ||
                            classesBySimple[anc.substringAfterLast('.').substringAfterLast('$')]?.methods?.any {
                                it.nameAsString == "deserializeNBT" && it.parameters.size == 1 && it.getParameter(0).typeAsString.substringAfterLast('.') == "CompoundTag"
                            } == true
                        )
                }
                if (hasCompoundDeserialize) continue
                val arg0 = call.getArgument(0)
                if (resolveExprType(arg0) == "net.minecraft.nbt.CompoundTag") {
                    val argClone = arg0.clone()
                    call.setArgument(0, StaticJavaParser.parseExpression("(($argClone).contains(\"energy\") ? ($argClone).get(\"energy\") : IntTag.valueOf(0))"))
                    addImports += "net.minecraft.nbt.IntTag"
                    changed = true
                }
            }

            // 7i. WorldPreset, ForgeWorldPreset, DimensionType, BiomeLoadingEvent, OverworldBiomeProvider, RegistryAccess, & StructureSettings contracts
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.findCompilationUnit().isEmpty) continue
                val tSimple = oce.type.nameAsString
                when {
                    tSimple == "BiomeLoadingEvent" && oce.arguments.size == 8 -> {
                        oce.arguments.removeAt(4)
                        oce.arguments.removeAt(3)
                        changed = true
                    }
                    tSimple in setOf("OverworldBiomeProvider", "OverworldBiomeSource") && oce.arguments.size == 4 -> {
                        val biomesArg = oce.getArgument(3).clone()
                        oce.replace(StaticJavaParser.parseExpression("MultiNoiseBiomeSource.Preset.OVERWORLD.biomeSource($biomesArg)"))
                        addImports += "net.minecraft.world.level.biome.MultiNoiseBiomeSource"
                        changed = true
                    }
                }
            }

            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.findCompilationUnit().isEmpty) continue
                val sc = call.scope.orElse(null)
                if (sc is FieldAccessExpr &&
                    sc.scope.toString() == "ForgeRegistries" &&
                    sc.nameAsString in setOf("WORLD_TYPES", "DATA_SERIALIZERS", "LOOT_MODIFIER_SERIALIZERS") &&
                    call.nameAsString != "get"
                ) {
                    call.setScope(StaticJavaParser.parseExpression("ForgeRegistries.${sc.nameAsString}.get()"))
                    changed = true
                } else if (sc != null && sc.toString() == "RegistryAccess" && call.nameAsString == "builtin" && call.arguments.isEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("RegistryAccess.BUILTIN.get()"))
                    changed = true
                } else if (call.nameAsString == "getPotentialFeatureChunk" && call.arguments.size == 5) {
                    val a0 = call.getArgument(0).clone()
                    val a1 = call.getArgument(1).clone()
                    val a3 = call.getArgument(3).clone()
                    val a4 = call.getArgument(4).clone()
                    call.replace(StaticJavaParser.parseExpression("($a0).getPotentialFeatureChunk($a1, $a3, $a4)"))
                    changed = true
                }
            }

            fun adaptChunkGeneratorMethod(m: MethodDeclaration, expectedParams: Int) {
                if (m.parameters.size != expectedParams) return
                val p0Type = m.getParameter(0).type.asString().replace(" ", "")
                val p1Type = m.getParameter(1).type.asString().replace(" ", "")
                if (!p0Type.startsWith("Registry<") || "Biome" !in p0Type) return
                if (!p1Type.startsWith("Registry<") || "NoiseGeneratorSettings" !in p1Type) return
                val p0Name = m.getParameter(0).nameAsString
                val p1Name = m.getParameter(1).nameAsString
                val keepParams = m.parameters.drop(2).map { it.clone() }
                val newParams = NodeList<Parameter>()
                newParams.add(Parameter(StaticJavaParser.parseType("RegistryAccess"), "mpRegistryAccess"))
                keepParams.forEach { newParams.add(it) }
                m.parameters = newParams
                m.body.ifPresent { body ->
                    val bodyNames = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                    if (p1Name in bodyNames) {
                        body.statements.add(0, StaticJavaParser.parseStatement("Registry<NoiseGeneratorSettings> $p1Name = mpRegistryAccess.registryOrThrow(Registry.NOISE_GENERATOR_SETTINGS_REGISTRY);"))
                    }
                    if (p0Name in bodyNames) {
                        body.statements.add(0, StaticJavaParser.parseStatement("Registry<Biome> $p0Name = mpRegistryAccess.registryOrThrow(Registry.BIOME_REGISTRY);"))
                    }
                }
                addImports += "net.minecraft.core.RegistryAccess"
                addImports += "net.minecraft.core.Registry"
                changed = true
            }

            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val implNames = cls.implementedTypes.map { it.nameAsString }.toSet()
                val extNames = cls.extendedTypes.map { it.nameAsString }.toSet()
                if ("IChunkGeneratorFactory" in implNames || "ForgeWorldPreset.IChunkGeneratorFactory" in implNames) {
                    cls.methods.filter { it.nameAsString == "createChunkGenerator" }.forEach { adaptChunkGeneratorMethod(it, 4) }
                }
                if ("WorldPreset" in extNames) {
                    cls.methods.filter { it.nameAsString == "generator" }.forEach { adaptChunkGeneratorMethod(it, 3) }
                }
            }
            for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                val tName = oce.type.nameAsString
                val anonBody = oce.anonymousClassBody.orElse(null) ?: continue
                if (tName == "WorldPreset") {
                    anonBody.filterIsInstance<MethodDeclaration>().filter { it.nameAsString == "generator" }.forEach { adaptChunkGeneratorMethod(it, 3) }
                } else if (tName == "IChunkGeneratorFactory" || tName.endsWith(".IChunkGeneratorFactory")) {
                    anonBody.filterIsInstance<MethodDeclaration>().filter { it.nameAsString == "createChunkGenerator" }.forEach { adaptChunkGeneratorMethod(it, 4) }
                }
            }

            fun transformDimensionTypeArgs1182(rawArgs: List<Expression>): NodeList<Expression>? {
                if (rawArgs.size !in setOf(15, 16)) return null
                val args = rawArgs.map { it.clone() }.toMutableList()
                if (args.size == 15) {
                    args.add(6, BooleanLiteralExpr(false))
                }
                args.removeAt(12) // removed IBiomeMagnifier / biomeZoomer
                val logicalExpr = args[11].clone()
                val infiniburn = args[12]
                val infStr = infiniburn.toString().trim()
                if ("TagKey.create" !in infStr && "BlockTags." !in infStr) {
                    args[12] = StaticJavaParser.parseExpression("TagKey.create(Registry.BLOCK_REGISTRY, $infStr)")
                }
                args.add(11, IntegerLiteralExpr("0"))
                args.add(12, StaticJavaParser.parseExpression("Math.max(256, (($logicalExpr + 15) & ~15))"))
                val out = NodeList<Expression>()
                args.forEach { out.add(it) }
                return out
            }

            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (cls.extendedTypes.none { it.nameAsString == "DimensionType" }) continue
                for (ctor in cls.constructors) {
                    if (ctor.parameters.size == 16 &&
                        ctor.getParameter(12).type.asString().substringAfterLast('.') in setOf("IBiomeMagnifier", "BiomeZoomer")
                    ) {
                        ctor.parameters.removeAt(12)
                        changed = true
                    }
                    val superStmt = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                    if (superStmt != null && !superStmt.isThis && superStmt.arguments.size in setOf(15, 16)) {
                        transformDimensionTypeArgs1182(superStmt.arguments)?.let { mappedArgs ->
                            superStmt.arguments = mappedArgs
                            sdkContext.recordAtEntry(
                                project,
                                "public net.minecraft.world.level.dimension.DimensionType <init>(Ljava/util/OptionalLong;ZZZZDZZZZZIIILnet/minecraft/tags/TagKey;Lnet/minecraft/resources/ResourceLocation;F)V # DimensionType"
                            )
                            addImports += "net.minecraft.tags.TagKey"
                            addImports += "net.minecraft.core.Registry"
                            changed = true
                        }
                    }
                }
            }
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.findCompilationUnit().isEmpty) continue
                if (oce.type.nameAsString == "DimensionType" && oce.arguments.size in setOf(15, 16)) {
                    transformDimensionTypeArgs1182(oce.arguments)?.let { mappedArgs ->
                        val argsStr = mappedArgs.joinToString(", ") { it.toString() }
                        oce.replace(StaticJavaParser.parseExpression("DimensionType.create($argsStr)"))
                        addImports += "net.minecraft.tags.TagKey"
                        addImports += "net.minecraft.core.Registry"
                        changed = true
                    }
                }
            }

            for (v in cu.findAll(VariableDeclarator::class.java)) {
                val tStr = v.typeAsString.substringBefore('<').trim()
                if (tStr == "RegistryAccess.Frozen" || tStr.endsWith(".RegistryAccess.Frozen") || tStr == "Frozen") {
                    val init = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                    if (init.nameAsString == "registryHolder" && init.arguments.isEmpty() && init.parentNode.orElse(null) === v) {
                        v.setInitializer(StaticJavaParser.parseExpression("$init.freeze()"))
                        changed = true
                    }
                }
            }

            for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
                if (stmt.findCompilationUnit().isEmpty) continue
                val assign = stmt.expression as? com.github.javaparser.ast.expr.AssignExpr ?: continue
                val fa = assign.target as? FieldAccessExpr ?: continue
                if (fa.nameAsString != "structureSettings") continue
                val scType = resolveExprType(fa.scope)
                if (scType == "net.minecraft.world.level.levelgen.NoiseGeneratorSettings") {
                    stmt.remove()
                    changed = true
                }
            }

            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.findCompilationUnit().isEmpty) continue
                if (call.nameAsString != "getSettings" || call.arguments.isNotEmpty()) continue
                val sc = call.scope.orElse(null)
                val isChunkGen = if (sc == null || sc is ThisExpr) {
                    val encFqn = enclosingClassOf(call)?.let { mappings.mapClassName(it, targetIndex, dotInner = false) }
                    val encTd = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    (encFqn != null && "net.minecraft.world.level.chunk.ChunkGenerator" in targetAncestorsOf(encFqn)) ||
                        encTd?.extendedTypes?.any { it.nameAsString in setOf("ChunkGenerator", "NoiseBasedChunkGenerator") } == true
                } else {
                    val scFqn = resolveExprType(sc)
                    scFqn != null && "net.minecraft.world.level.chunk.ChunkGenerator" in targetAncestorsOf(scFqn)
                }
                if (isChunkGen) {
                    val argExpr = sc?.clone()?.toString() ?: "this"
                    call.replace(StaticJavaParser.parseExpression("StructureSettingsSupport.fromChunkGenerator($argExpr)"))
                    neededSupports += "StructureSettingsSupport"
                    if (rootSupportPkg.isNotEmpty() && rootSupportPkg != cuPkg) {
                        addImports += "$rootSupportPkg.StructureSettingsSupport"
                    }
                    changed = true
                }
            }

            val removedBiomeHelperImports = setOf(
                "net.minecraft.world.biome.IBiomeMagnifier",
                "net.minecraft.world.biome.ColumnFuzzedBiomeMagnifier",
                "net.minecraft.world.biome.FuzzedBiomeMagnifier",
                "net.minecraft.world.biome.DefaultBiomeMagnifier",
                "net.minecraft.world.biome.provider.OverworldBiomeProvider",
            )
            val liveTypesText = cu.types.joinToString("\n") { it.toString() }
            if (cu.imports.removeIf { imp ->
                imp.nameAsString in removedBiomeHelperImports &&
                    !Regex("""\b${Regex.escape(imp.nameAsString.substringAfterLast('.' ))}\b""").containsMatchIn(liveTypesText)
            }) {
                changed = true
            }

            // 7j. Batch 3: ServerChunkCache, BiomeSource, Features/Carvers, NoiseBasedChunkGenerator, ProtoChunk, & MobSpawnSettings
            fun isAlreadyHolderExpr(expr: Expression): Boolean {
                val t = resolveExprType(expr)
                if (t == "net.minecraft.core.Holder") return true
                if (expr is FieldAccessExpr) {
                    val scFqn = resolveExprType(expr.scope)
                    if (scFqn != null) {
                        val mem = targetIndex.findField(scFqn, expr.nameAsString)
                        if (mem != null && mem.desc == "Lnet/minecraft/core/Holder;") return true
                    }
                }
                return false
            }

            // 7j.1 Unwrap Holder.direct(alreadyHolder) and retry FeatureUtils.* -> *Features.<NAME>.value()
            val vFeatureRenames = mapOf(
                "SWAMP_TREE" to "SWAMP_OAK",
                "CRIMSON_FUNGI" to "CRIMSON_FUNGUS",
                "CRIMSON_FUNGI_PLANTED" to "CRIMSON_FUNGUS_PLANTED",
                "WARPED_FUNGI" to "WARPED_FUNGUS",
                "WARPED_FUNGI_PLANTED" to "WARPED_FUNGUS_PLANTED",
                "FOSSIL" to "FOSSIL_COAL",
            )
            val vFeatureClasses = listOf(
                "TreeFeatures", "EndFeatures", "CaveFeatures", "VegetationFeatures",
                "NetherFeatures", "OreFeatures", "MiscOverworldFeatures", "AquaticFeatures",
            )
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.findCompilationUnit().isEmpty) continue
                val scStr = fa.scope.toString()
                if (scStr in setOf("FeatureUtils", "Features")) {
                    val mapped = vFeatureRenames[fa.nameAsString] ?: fa.nameAsString
                    val clsSimple = vFeatureClasses.firstOrNull { cls ->
                        targetIndex.findField("net.minecraft.data.worldgen.features.$cls", mapped) != null
                    }
                    if (clsSimple != null) {
                        fa.replace(StaticJavaParser.parseExpression("$clsSimple.$mapped.value()"))
                        addImports += "net.minecraft.data.worldgen.features.$clsSimple"
                        changed = true
                    }
                }
            }
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.findCompilationUnit().isEmpty) continue
                val sc = call.scope.orElse(null)
                if (sc != null && sc.toString() == "Holder" && call.nameAsString == "direct" && call.arguments.size == 1) {
                    val arg0 = call.getArgument(0)
                    if (isAlreadyHolderExpr(arg0)) {
                        call.replace(arg0.clone())
                        changed = true
                    }
                }
            }

            // 7j.2 VariableDeclarator: ConfiguredFeature<FeatureConfiguration, ?> -> ConfiguredFeature<?, ?>, List<Supplier<ConfiguredWorldCarver>>, BitSet from CarvingMask
            for (v in cu.findAll(VariableDeclarator::class.java)) {
                val tNoSpace = v.typeAsString.replace(" ", "")
                val init = v.initializer.orElse(null)
                if (tNoSpace == "ConfiguredFeature<FeatureConfiguration,?>") {
                    if (init is CastExpr) {
                        v.setType(StaticJavaParser.parseType("ConfiguredFeature<?, ?>"))
                        v.setInitializer(init.expression.clone())
                        changed = true
                    } else if (init != null && "Features." in init.toString() && init.toString().endsWith(".value()")) {
                        v.setType(StaticJavaParser.parseType("ConfiguredFeature<?, ?>"))
                        changed = true
                    }
                } else if (tNoSpace.startsWith("List<Supplier<ConfiguredWorldCarver") &&
                    init is MethodCallExpr && init.nameAsString == "getCarvers" && init.arguments.size == 1 &&
                    init.scope.orElse(null)?.let { resolveExprType(it) == "net.minecraft.world.level.biome.BiomeGenerationSettings" } == true
                ) {
                    val initClone = init.clone()
                    v.setInitializer(
                        StaticJavaParser.parseExpression(
                            "java.util.stream.StreamSupport.stream(($initClone).spliterator(), false).map(mpH -> (java.util.function.Supplier<ConfiguredWorldCarver<?>>) mpH::value).collect(java.util.stream.Collectors.toList())"
                        )
                    )
                    changed = true
                } else if (v.typeAsString.substringAfterLast('.').trim() == "BitSet" &&
                    init is MethodCallExpr && init.nameAsString in setOf("getOrCreateCarvingMask", "getCarvingMask") &&
                    init.arguments.size == 1 &&
                    init.scope.orElse(null)?.let { sc ->
                        val st = resolveExprType(sc)
                        st == "net.minecraft.world.level.chunk.ProtoChunk" || st == "net.minecraft.world.level.chunk.ChunkAccess"
                    } == true
                ) {
                    val initClone = init.clone()
                    v.setInitializer(StaticJavaParser.parseExpression("($initClone).mask"))
                    sdkContext.recordAtEntry(project, "public net.minecraft.world.level.chunk.CarvingMask f_187577_ # mask")
                    changed = true
                }
            }

            // 7j.3 FieldAccessExpr: ServerChunkCache.generator -> .getGenerator(), WeightedEntry.IntrusiveBase.weight -> .getWeight().asInt(), StructureFeature.NOISE_AFFECTING_FEATURES, AssignExpr ATs
            for (assign in cu.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java)) {
                val fa = assign.target as? FieldAccessExpr ?: continue
                val scFqn = resolveExprType(fa.scope) ?: continue
                if (!scFqn.startsWith("net.minecraft.") && !scFqn.startsWith("net.minecraftforge.")) continue
                val mem = targetIndex.findField(scFqn, fa.nameAsString) ?: continue
                if (!mem.isVisible || mem.isFinal) {
                    val srg = mappings.srgField(mem.owner, fa.nameAsString, targetIndex)
                    if (srg != null) {
                        val mod = if (mem.isFinal) "public-f" else "public"
                        sdkContext.recordAtEntry(project, "$mod ${mem.owner} $srg # ${fa.nameAsString}")
                    }
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.findCompilationUnit().isEmpty) continue
                val faName = fa.nameAsString
                val sc = fa.scope
                if (faName == "generator") {
                    val scFqn = resolveExprType(sc)
                    if (scFqn == "net.minecraft.server.level.ServerChunkCache") {
                        fa.replace(MethodCallExpr(sc.clone(), "getGenerator"))
                        changed = true
                        continue
                    }
                } else if (faName == "weight") {
                    val scFqn = resolveExprType(sc)
                    if (scFqn != null && "net.minecraft.util.random.WeightedEntry${'$'}IntrusiveBase" in targetAncestorsOf(scFqn)) {
                        fa.replace(StaticJavaParser.parseExpression("(${sc.clone()}).getWeight().asInt()"))
                        changed = true
                        continue
                    }
                } else if (faName == "NOISE_AFFECTING_FEATURES" && sc.toString() == "StructureFeature") {
                    fa.replace(
                        StaticJavaParser.parseExpression(
                            "java.util.Arrays.asList(StructureFeature.PILLAGER_OUTPOST, StructureFeature.VILLAGE, StructureFeature.NETHER_FOSSIL, StructureFeature.BASTION_REMNANT)"
                        )
                    )
                    changed = true
                    continue
                } else if (faName in setOf("sections", "heightmaps", "lights")) {
                    val scFqn = resolveExprType(sc)
                    if (scFqn in setOf("net.minecraft.world.level.chunk.ProtoChunk", "net.minecraft.world.level.chunk.ChunkAccess")) {
                        recordPublicFieldAt(scFqn!!, faName)
                    }
                }
            }

            // 7j.4 ObjectCreationExpr: new NoiseBasedChunkGenerator (3 args), new ConfiguredFeature<>(FOSSIL), new NoiseColumn (1 arg), new ProtoChunk (2 args)
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.findCompilationUnit().isEmpty) continue
                val tSimple = oce.type.nameAsString
                when {
                    tSimple == "NoiseBasedChunkGenerator" && oce.arguments.size == 3 -> {
                        val bArg = oce.getArgument(0).clone()
                        val seedArg = oce.getArgument(1).clone()
                        val supArg = oce.getArgument(2)
                        val holderExpr = run {
                            val innerBody = if (supArg is LambdaExpr && supArg.parameters.isEmpty()) {
                                when (val bd = supArg.body) {
                                    is ExpressionStmt -> bd.expression
                                    is BlockStmt -> (bd.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                                    else -> null
                                }
                            } else null
                            if (innerBody is MethodCallExpr && innerBody.nameAsString in setOf("getOrThrow", "get") &&
                                innerBody.arguments.size == 1 && innerBody.scope.isPresent
                            ) {
                                "${innerBody.scope.get()}.getOrCreateHolder(${innerBody.getArgument(0)})"
                            } else if (isAlreadyHolderExpr(supArg)) {
                                supArg.toString()
                            } else {
                                "Holder.direct(((java.util.function.Supplier<NoiseGeneratorSettings>) ($supArg)).get())"
                            }
                        }
                        oce.replace(StaticJavaParser.parseExpression("new NoiseBasedChunkGenerator(BuiltinRegistries.STRUCTURE_SETS, BuiltinRegistries.NOISE, $bArg, $seedArg, $holderExpr)"))
                        addImports += "net.minecraft.data.BuiltinRegistries"
                        addImports += "net.minecraft.core.Holder"
                        addImports += "net.minecraft.world.level.levelgen.NoiseGeneratorSettings"
                        changed = true
                    }
                    tSimple == "ConfiguredFeature" && oce.arguments.size == 2 &&
                        oce.getArgument(0).toString().trim() in setOf("Feature.FOSSIL", "net.minecraft.world.level.levelgen.feature.Feature.FOSSIL") &&
                        oce.getArgument(1).toString().trim() in setOf("FeatureConfiguration.NONE", "NoneFeatureConfiguration.INSTANCE") -> {
                        oce.replace(StaticJavaParser.parseExpression("CaveFeatures.FOSSIL_COAL.value()"))
                        addImports += "net.minecraft.data.worldgen.features.CaveFeatures"
                        changed = true
                    }
                    tSimple == "NoiseColumn" && oce.arguments.size == 1 -> {
                        val encCls = oce.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        val isChunkGen = encCls?.extendedTypes?.any { it.nameAsString in setOf("ChunkGenerator", "NoiseBasedChunkGenerator") } == true
                        oce.arguments.add(0, StaticJavaParser.parseExpression(if (isChunkGen) "this.getMinY()" else "0"))
                        changed = true
                    }
                    tSimple == "ProtoChunk" && oce.arguments.size == 2 -> {
                        val posArg = oce.getArgument(0).clone()
                        val upRaw = oce.getArgument(1)
                        val upArg = if (upRaw is NullLiteralExpr) "UpgradeData.EMPTY" else "($upRaw) != null ? ($upRaw) : UpgradeData.EMPTY"
                        oce.replace(StaticJavaParser.parseExpression("new ProtoChunk($posArg, $upArg, LevelHeightAccessor.create(0, 256), BuiltinRegistries.BIOME, null)"))
                        addImports += "net.minecraft.world.level.chunk.UpgradeData"
                        addImports += "net.minecraft.world.level.LevelHeightAccessor"
                        addImports += "net.minecraft.data.BuiltinRegistries"
                        changed = true
                    }
                }
            }

            // 7j.5 ExpressionStmt removals/replacements: Biome.buildSurfaceAt, Biome.generate
            for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
                if (stmt.findCompilationUnit().isEmpty) continue
                val call = stmt.expression as? MethodCallExpr ?: continue
                val sc = call.scope.orElse(null) ?: continue
                if (call.nameAsString == "buildSurfaceAt" && call.arguments.size == 10 &&
                    resolveExprType(sc) == "net.minecraft.world.level.biome.Biome"
                ) {
                    stmt.remove()
                    changed = true
                } else if (call.nameAsString == "generate" && call.arguments.size == 6 &&
                    resolveExprType(sc) == "net.minecraft.world.level.biome.Biome"
                ) {
                    val a1 = call.getArgument(1).clone()
                    val a2 = call.getArgument(2).clone()
                    val a4 = call.getArgument(4).clone()
                    val a5 = call.getArgument(5).clone()
                    stmt.replace(
                        StaticJavaParser.parseBlock(
                            "{ for (HolderSet<PlacedFeature> mpStep : (${sc.clone()}).getGenerationSettings().features()) { for (Holder<PlacedFeature> mpPf : mpStep) { mpPf.value().placeWithBiomeCheck($a2, $a1, $a4, $a5); } } }"
                        )
                    )
                    addImports += "net.minecraft.core.Holder"
                    addImports += "net.minecraft.core.HolderSet"
                    addImports += "net.minecraft.world.level.levelgen.placement.PlacedFeature"
                    changed = true
                }
            }

            // 7j.6 MethodCallExpr rewrites: getMobs().unwrap(), WorldGenRegion.getCenterX/Z, deserializeNBT(state, nms), place(5), startsForFeature, setBaseChunkSeed, isStartChunk, carve, withDifferentSource, surfaceNoise, generateBaseState
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.findCompilationUnit().isEmpty) continue
                val sc = call.scope.orElse(null)
                val name = call.nameAsString
                when {
                    name == "getMobs" && call.arguments.size == 1 && sc != null &&
                        resolveExprType(sc) == "net.minecraft.world.level.biome.MobSpawnSettings" -> {
                        val p = call.parentNode.orElse(null)
                        val alreadyUnwrapped = p is MethodCallExpr && p.scope.orElse(null) === call &&
                            p.nameAsString in setOf("unwrap", "isEmpty", "getRandom")
                        val expectsWrl = (p is VariableDeclarator && "WeightedRandomList" in p.typeAsString) ||
                            (p is ReturnStmt && call.findAncestor(MethodDeclaration::class.java).map { "WeightedRandomList" in it.typeAsString }.orElse(false))
                        if (!alreadyUnwrapped && !expectsWrl) {
                            call.replace(MethodCallExpr(call.clone(), "unwrap"))
                            changed = true
                        }
                    }
                    name in setOf("getCenterX", "getCenterZ") && call.arguments.isEmpty() && sc != null &&
                        resolveExprType(sc) == "net.minecraft.server.level.WorldGenRegion" -> {
                        val axis = if (name == "getCenterX") "x" else "z"
                        call.replace(StaticJavaParser.parseExpression("(${sc.clone()}).getCenter().$axis"))
                        changed = true
                    }
                    name == "deserializeNBT" && call.arguments.size == 2 && sc != null -> {
                        val scFqn = resolveExprType(sc)
                        if (scFqn != null && "net.minecraft.world.level.block.entity.BlockEntity" in targetAncestorsOf(scFqn) &&
                            resolveExprType(call.getArgument(0)) == "net.minecraft.world.level.block.state.BlockState"
                        ) {
                            call.arguments.removeAt(0)
                            changed = true
                        }
                    }
                    name == "place" && call.arguments.size == 5 && sc != null -> {
                        val a0 = call.getArgument(0).clone()
                        val a1 = call.getArgument(1).clone()
                        val a2 = call.getArgument(2).clone()
                        val a3 = call.getArgument(3).clone()
                        val a4 = call.getArgument(4).clone()
                        if (sc is FieldAccessExpr && sc.nameAsString == "feature" &&
                            a4 is FieldAccessExpr && a4.nameAsString == "config" &&
                            sc.scope.toString() == a4.scope.toString()
                        ) {
                            call.replace(StaticJavaParser.parseExpression("(${sc.scope.clone()}).place($a0, $a1, $a2, $a3)"))
                            changed = true
                        } else {
                            val scFqn = resolveExprType(sc)
                            val isConfiguredFeatureField = sc is FieldAccessExpr && sc.nameAsString == "feature" &&
                                resolveExprType(sc.scope) == "net.minecraft.world.level.levelgen.feature.ConfiguredFeature"
                            if (isConfiguredFeatureField || (scFqn != null && "net.minecraft.world.level.levelgen.feature.Feature" in targetAncestorsOf(scFqn))) {
                                val featScope = if (isConfiguredFeatureField) {
                                    "(${(sc as FieldAccessExpr).scope.clone()}).feature()"
                                } else {
                                    sc.clone().toString()
                                }
                                call.replace(StaticJavaParser.parseExpression("$featScope.place($a4, $a0, $a1, $a2, $a3)"))
                                changed = true
                            }
                        }
                    }
                    name == "startsForFeature" && call.arguments.size == 2 && sc != null &&
                        resolveExprType(sc) == "net.minecraft.world.level.StructureFeatureManager" -> {
                        val arg1 = call.getArgument(1)
                        val arg1Fqn = resolveExprType(arg1)
                        if (arg1Fqn != null && "net.minecraft.world.level.levelgen.feature.StructureFeature" in targetAncestorsOf(arg1Fqn)) {
                            call.setArgument(1, StaticJavaParser.parseExpression("mpCsf -> mpCsf.feature == ${arg1.clone()}"))
                            changed = true
                        }
                    }
                    name == "setBaseChunkSeed" && call.arguments.size == 2 && sc != null &&
                        resolveExprType(sc) == "net.minecraft.world.level.levelgen.WorldgenRandom" -> {
                        val a0 = call.getArgument(0).clone()
                        val a1 = call.getArgument(1).clone()
                        if (call.parentNode.orElse(null) is ExpressionStmt) {
                            call.replace(StaticJavaParser.parseExpression("(${sc.clone()}).setSeed((long) ($a0) * 341873128712L + (long) ($a1) * 132897987541L)"))
                        } else {
                            call.replace(StaticJavaParser.parseExpression("(${sc.clone()}).setDecorationSeed(0L, $a0, $a1)"))
                        }
                        changed = true
                    }
                    name == "withDifferentSource" && call.arguments.size == 1 && sc != null &&
                        resolveExprType(sc) == "net.minecraft.world.level.biome.BiomeManager" -> {
                        val arg0 = call.getArgument(0)
                        val arg0Fqn = resolveExprType(arg0)
                        if (arg0Fqn != null && "net.minecraft.world.level.biome.BiomeSource" in targetAncestorsOf(arg0Fqn)) {
                            call.setArgument(0, StaticJavaParser.parseExpression("(mpBx, mpBy, mpBz) -> (${arg0.clone()}).getNoiseBiome(mpBx, mpBy, mpBz, Climate.empty())"))
                            addImports += "net.minecraft.world.level.biome.Climate"
                            changed = true
                        }
                    }
                    name == "isStartChunk" && call.arguments.size == 3 && sc != null &&
                        resolveExprType(sc) == "net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver" -> {
                        val a0 = call.getArgument(0).clone()
                        call.arguments.clear()
                        call.arguments.add(a0)
                        changed = true
                    }
                    name == "carve" && call.arguments.size == 9 && sc != null &&
                        resolveExprType(sc) == "net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver" -> {
                        val a0 = call.getArgument(0).clone()
                        val a1 = call.getArgument(1).clone()
                        val a2 = call.getArgument(2).clone()
                        val a3 = call.getArgument(3).clone()
                        val a4 = call.getArgument(4).clone()
                        val a5 = call.getArgument(5).clone()
                        val encCls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        val genCtxArg = if (encCls?.extendedTypes?.any { it.nameAsString == "NoiseBasedChunkGenerator" } == true) "this" else "null"
                        val encM = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                        val stageParam = encM?.parameters?.firstOrNull { it.typeAsString.endsWith("Carving") }
                        val maskArg = if (stageParam != null) {
                            "((ProtoChunk) ($a0)).getOrCreateCarvingMask(${stageParam.nameAsString})"
                        } else {
                            "new CarvingMask(($a0).getHeight(), ($a0).getMinBuildHeight())"
                        }
                        call.replace(
                            StaticJavaParser.parseExpression(
                                "(${sc.clone()}).carve(new CarvingContext($genCtxArg, BuiltinRegistries.ACCESS, $a0, null), $a0, $a1, $a2, Aquifer.createDisabled((mpAx, mpAy, mpAz) -> new Aquifer.FluidStatus($a3, Blocks.WATER.defaultBlockState())), new ChunkPos($a4, $a5), $maskArg)"
                            )
                        )
                        addImports += listOf(
                            "net.minecraft.world.level.levelgen.carver.CarvingContext",
                            "net.minecraft.data.BuiltinRegistries",
                            "net.minecraft.world.level.levelgen.Aquifer",
                            "net.minecraft.world.level.block.Blocks",
                            "net.minecraft.world.level.ChunkPos",
                            "net.minecraft.world.level.chunk.ProtoChunk",
                            "net.minecraft.world.level.chunk.CarvingMask",
                        )
                        changed = true
                    }
                    name == "getSurfaceNoiseValue" && sc is FieldAccessExpr &&
                        sc.nameAsString == "surfaceNoise" && sc.scope is ThisExpr -> {
                        call.replace(StaticJavaParser.parseExpression("0.0D"))
                        changed = true
                    }
                    name == "generateBaseState" && call.arguments.size == 2 && (sc == null || sc is ThisExpr) -> {
                        val encCls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        if (encCls?.extendedTypes?.any { it.nameAsString == "NoiseBasedChunkGenerator" } == true) {
                            val dArg = call.getArgument(0).clone()
                            val yArg = call.getArgument(1).clone()
                            call.replace(
                                StaticJavaParser.parseExpression(
                                    "(($dArg) > 0.0D ? this.defaultBlock : (($yArg) < this.getSeaLevel() ? this.settings.value().defaultFluid() : Blocks.AIR.defaultBlockState()))"
                                )
                            )
                            addImports += "net.minecraft.world.level.block.Blocks"
                            changed = true
                        }
                    }
                }
            }

            // 7j.7 Class declarations: BiomeSource helpers + getSurfaceBlocks(), NoiseBasedChunkGenerator ctors + Holder<NoiseGeneratorSettings> overloads
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val extNames = cls.extendedTypes.map { it.nameAsString }.toSet()
                if ("BiomeSource" in extNames) {
                    val superHelperNames = cls.constructors.flatMap { ctor ->
                        val sup = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                        if (sup != null && !sup.isThis) sup.findAll(MethodCallExpr::class.java).filter { it.scope.isEmpty }.map { it.nameAsString } else emptyList()
                    }.toSet()
                    for (m in cls.methods) {
                        if (m.nameAsString in superHelperNames && m.typeAsString.replace(" ", "") == "Stream<Supplier<Biome>>") {
                            m.setType(StaticJavaParser.parseType("Stream<Holder<Biome>>"))
                            addImports += "net.minecraft.core.Holder"
                            m.body.ifPresent { body ->
                                for (innerLam in body.findAll(LambdaExpr::class.java).toList()) {
                                    if (innerLam.parameters.isNotEmpty()) continue
                                    val bExpr = when (val b = innerLam.body) {
                                        is ExpressionStmt -> b.expression
                                        is BlockStmt -> (b.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                                        else -> null
                                    }
                                    if (bExpr is MethodCallExpr && bExpr.nameAsString in setOf("getOrThrow", "get") &&
                                        bExpr.arguments.size == 1 && bExpr.scope.isPresent
                                    ) {
                                        innerLam.replace(StaticJavaParser.parseExpression("${bExpr.scope.get()}.getOrCreateHolder(${bExpr.getArgument(0)})"))
                                    }
                                }
                                for (ret in body.findAll(ReturnStmt::class.java).toList()) {
                                    val rExpr = ret.expression.orElse(null) ?: continue
                                    val rs = rExpr.toString()
                                    if ("getOrCreateHolder" !in rs && "Holder.direct" !in rs) {
                                        ret.setExpression(StaticJavaParser.parseExpression("($rExpr).map(mpSup -> Holder.direct(mpSup.get()))"))
                                    }
                                }
                            }
                            changed = true
                        } else if (m.nameAsString == "getSurfaceBlocks" && m.parameters.isEmpty()) {
                            m.annotations.removeIf { it.nameAsString == "Override" }
                            m.body.ifPresent { body ->
                                for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                                    if (mc.nameAsString == "getSurfaceBlocks" && mc.scope.orElse(null) is SuperExpr) {
                                        mc.replace(StaticJavaParser.parseExpression("java.util.Collections.emptySet()"))
                                    }
                                }
                            }
                            changed = true
                        }
                    }
                }
                if ("NoiseBasedChunkGenerator" in extNames) {
                    val ctorsSnapshot = cls.constructors.toList()
                    for (ctor in ctorsSnapshot) {
                        val firstStmt = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                        if (firstStmt != null && !firstStmt.isThis && firstStmt.arguments.size in setOf(3, 4)) {
                            val args = firstStmt.arguments
                            val b1 = args[0].clone()
                            val seedArg = (if (args.size == 4) args[2] else args[1]).clone()
                            val settingsArg = (if (args.size == 4) args[3] else args[2]).clone()
                            val holderExpr = if (isAlreadyHolderExpr(settingsArg)) settingsArg.toString() else "Holder.direct(($settingsArg).get())"
                            firstStmt.replace(
                                StaticJavaParser.parseStatement(
                                    "super(BuiltinRegistries.STRUCTURE_SETS, BuiltinRegistries.NOISE, $b1, $seedArg, $holderExpr);"
                                )
                            )
                            addImports += "net.minecraft.data.BuiltinRegistries"
                            addImports += "net.minecraft.core.Holder"
                            changed = true
                        }
                    }
                    for (ctor in ctorsSnapshot) {
                        if (ctor.parameters.isEmpty()) continue
                        val lastIdx = ctor.parameters.size - 1
                        val lastParam = ctor.getParameter(lastIdx)
                        if (lastParam.typeAsString.replace(" ", "") != "Supplier<NoiseGeneratorSettings>") continue
                        val alreadyHasHolderCtor = cls.constructors.any { other ->
                            other.parameters.size == ctor.parameters.size &&
                                other.getParameter(lastIdx).typeAsString.replace(" ", "") == "Holder<NoiseGeneratorSettings>" &&
                                other.parameters.dropLast(1).map { it.typeAsString.replace(" ", "") } ==
                                ctor.parameters.dropLast(1).map { it.typeAsString.replace(" ", "") }
                        }
                        if (!alreadyHasHolderCtor) {
                            val vis = when {
                                ctor.isPublic -> "public "
                                ctor.isProtected -> "protected "
                                ctor.isPrivate -> "private "
                                else -> ""
                            }
                            val paramsDecl = ctor.parameters.mapIndexed { idx, p ->
                                if (idx == lastIdx) "Holder<NoiseGeneratorSettings> ${p.nameAsString}" else "${p.typeAsString} ${p.nameAsString}"
                            }.joinToString(", ")
                            val delegateArgs = ctor.parameters.mapIndexed { idx, p ->
                                if (idx == lastIdx) "() -> ${p.nameAsString}.value()" else p.nameAsString
                            }.joinToString(", ")
                            cls.addMember(
                                StaticJavaParser.parseBodyDeclaration(
                                    "${vis}${cls.nameAsString}($paramsDecl) { this($delegateArgs); }"
                                )
                            )
                            addImports += "net.minecraft.core.Holder"
                            changed = true
                        }
                    }
                }
            }

            if (applyBatch4DimensionAndScreenRewrites(
                    cu = cu,
                    mappings = mappings,
                    targetIndex = targetIndex,
                    addImports = addImports,
                    targetAncestorsOf = targetAncestorsOf,
                    enclosingClassOf = enclosingClassOf,
                    currentImports = ::currentImports,
                    resolveTypeStr = ::resolveTypeStr,
                    resolveExprType = ::resolveExprType,
                    isAlreadyHolderExpr = ::isAlreadyHolderExpr,
                )
            ) {
                changed = true
            }
            if (applyGeneralizationApiRewrites(
                    cu = cu,
                    targetIndex = targetIndex,
                    addImports = addImports,
                    targetAncestorsOf = targetAncestorsOf,
                    enclosingClassOf = enclosingClassOf,
                    currentImports = ::currentImports,
                    resolveTypeStr = ::resolveTypeStr,
                    resolveExprType = ::resolveExprType,
                    tileEntityClasses = tileEntityClasses,
                    sourceCtorParamTypes = sourceCtorParamTypes,
                    sourceMethodParamTypes = sourceMethodParamTypes,
                )
            ) {
                changed = true
            }

            // 7h. Removed external catalog class static calls & dead catalog imports
            val missingCatalogImports = cu.imports
                .filter { !it.isAsterisk && !it.isStatic }
                .filter { imp ->
                    val impFqn = imp.nameAsString
                    sdkContext.isCatalogPackage(impFqn) && !targetIndex.hasSourceOrBinary(impFqn) && impFqn !in sourceClassFqns
                }
            if (missingCatalogImports.isNotEmpty()) {
                val missingSimples = missingCatalogImports.map { it.nameAsString.substringAfterLast('.') }.toSet()
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val scName = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: continue
                    if (scName !in missingSimples) continue
                    val p = call.parentNode.orElse(null)
                    val encM = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val isBoolCtx = (p is IfStmt && p.condition === call) ||
                        (p is WhileStmt && p.condition === call) ||
                        (p is ConditionalExpr && p.condition === call) ||
                        (p is BinaryExpr && p.operator in setOf(BinaryExpr.Operator.AND, BinaryExpr.Operator.OR)) ||
                        (p is UnaryExpr && p.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT) ||
                        (p is ReturnStmt && encM?.typeAsString == "boolean")
                    val isNumCtx = (p is ReturnStmt && encM?.typeAsString in setOf("int", "long", "float", "double")) ||
                        (p is BinaryExpr && p.operator !in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS, BinaryExpr.Operator.AND, BinaryExpr.Operator.OR))
                    val fallbackExpr: Expression = when {
                        isBoolCtx -> BooleanLiteralExpr(false)
                        isNumCtx -> IntegerLiteralExpr("0")
                        else -> NullLiteralExpr()
                    }
                    if (p is ExpressionStmt) {
                        p.remove()
                    } else {
                        call.replace(fallbackExpr)
                    }
                    changed = true
                }
                for (imp in missingCatalogImports) {
                    val impSimple = imp.nameAsString.substringAfterLast('.')
                    val stillReferenced = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == impSimple } ||
                        cu.findAll(NameExpr::class.java).any { it.nameAsString == impSimple } ||
                        cu.findAll(AnnotationExpr::class.java).any {
                            val n = it.nameAsString
                            n == impSimple || n.startsWith("$impSimple.")
                        } ||
                        cu.findAll(MethodReferenceExpr::class.java).any {
                            val s = it.scope.toString()
                            s == impSimple || s.startsWith("$impSimple.")
                        } ||
                        cu.findAll(FieldAccessExpr::class.java).any { it.scope.toString() == impSimple }
                    if (!stillReferenced) {
                        imp.remove()
                        changed = true
                    }
                }
            }
        }
        return changed
    }

    private fun applyBatch4DimensionAndScreenRewrites(
        cu: CompilationUnit,
        mappings: Forge1165To1182Mappings,
        targetIndex: Forge1165SdkIndex,
        addImports: MutableSet<String>,
        targetAncestorsOf: (String) -> List<String>,
        enclosingClassOf: (com.github.javaparser.ast.Node) -> String?,
        currentImports: () -> Map<String, String>,
        resolveTypeStr: (String, Map<String, String>) -> String,
        resolveExprType: (Expression) -> String?,
        isAlreadyHolderExpr: (Expression) -> Boolean,
    ): Boolean {
        var changed = false

        // 7k. Batch 4: HugeFungusConfiguration presets, Dimensions/LevelStem/WorldGenSettings, BiomeGenerationSettings.structures, ServerLevel.findNearestBiome, BlockTags, Difficulties, CreateWorldScreen/Screen bounds
        val hugeFungusPresetAliases = mapOf(
            "HUGE_CRIMSON_FUNGI_CONFIG" to "CRIMSON_FUNGUS",
            "HUGE_CRIMSON_FUNGI_NOT_PLANTED_CONFIG" to "CRIMSON_FUNGUS",
            "CRIMSON_FUNGUS_CONFIG" to "CRIMSON_FUNGUS",
            "HUGE_CRIMSON_FUNGI_PLANTED_CONFIG" to "CRIMSON_FUNGUS_PLANTED",
            "HUGE_WARPED_FUNGI_CONFIG" to "WARPED_FUNGUS",
            "HUGE_WARPED_FUNGI_NOT_PLANTED_CONFIG" to "WARPED_FUNGUS",
            "WARPED_FUNGUS_CONFIG" to "WARPED_FUNGUS",
            "HUGE_WARPED_FUNGI_PLANTED_CONFIG" to "WARPED_FUNGUS_PLANTED",
        )
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            if (fa.scope.toString() in setOf("HugeFungusConfiguration", "HugeFungusConfig")) {
                val treeField = hugeFungusPresetAliases[fa.nameAsString]
                if (treeField != null) {
                    fa.replace(StaticJavaParser.parseExpression("TreeFeatures.$treeField.value().config()"))
                    addImports += "net.minecraft.data.worldgen.features.TreeFeatures"
                    changed = true
                }
            }
        }

        fun isRegistryAccessType(rawType: String): Boolean {
            val curImps = currentImports()
            val fqn = resolveTypeStr(rawType, curImps)
            return "net.minecraft.core.RegistryAccess" in targetAncestorsOf(fqn) ||
                fqn.substringAfterLast('.').substringBefore('$') == "RegistryAccess"
        }

        fun findInScopeRegistryAccess(node: com.github.javaparser.ast.Node): String {
            var lam: com.github.javaparser.ast.Node? = node
            while (lam != null) {
                val curLam = lam ?: break
                if (curLam is LambdaExpr) {
                    curLam.parameters.firstOrNull { p ->
                        p.type !is com.github.javaparser.ast.type.UnknownType && isRegistryAccessType(p.typeAsString)
                    }?.let { return it.nameAsString }
                }
                lam = curLam.parentNode.orElse(null)
            }
            val encCd = node.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
            encCd?.parameters?.firstOrNull { isRegistryAccessType(it.typeAsString) }?.let { return it.nameAsString }
            encCd?.findAll(VariableDeclarator::class.java)?.firstOrNull { isRegistryAccessType(it.typeAsString) }?.let { return it.nameAsString }
            val encCls = node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            encCls?.fields?.forEach { fd ->
                if (isRegistryAccessType(fd.commonType.asString())) {
                    fd.variables.firstOrNull()?.let { return it.nameAsString }
                }
            }
            addImports += "net.minecraft.data.BuiltinRegistries"
            return "BuiltinRegistries.ACCESS"
        }

        fun isHeightAccessorType(rawType: String): Boolean {
            val curImps = currentImports()
            val fqn = resolveTypeStr(rawType, curImps)
            return "net.minecraft.world.level.LevelHeightAccessor" in targetAncestorsOf(fqn)
        }

        fun findInScopeHeightAccessor(node: com.github.javaparser.ast.Node, chunkGenScope: Expression): String {
            if (chunkGenScope is MethodCallExpr && chunkGenScope.nameAsString in setOf("getGenerator", "generator")) {
                val cacheSc = chunkGenScope.scope.orElse(null)
                if (cacheSc is MethodCallExpr && cacheSc.nameAsString in setOf("getChunkSource", "chunkSource")) {
                    val lvlSc = cacheSc.scope.orElse(null)
                    if (lvlSc != null) {
                        val lvlFqn = resolveExprType(lvlSc)
                        if (lvlFqn != null && "net.minecraft.world.level.LevelHeightAccessor" in targetAncestorsOf(lvlFqn)) {
                            return lvlSc.clone().toString()
                        }
                    }
                }
            }
            val encCd = node.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
            encCd?.parameters?.firstOrNull { isHeightAccessorType(it.typeAsString) }?.let { return it.nameAsString }
            encCd?.findAll(VariableDeclarator::class.java)?.firstOrNull { isHeightAccessorType(it.typeAsString) }?.let { return it.nameAsString }
            addImports += "net.minecraft.world.level.LevelHeightAccessor"
            return "LevelHeightAccessor.create((${chunkGenScope.clone()}).getMinY(), (${chunkGenScope.clone()}).getGenDepth())"
        }

        // 7k.1 VariableDeclarator & MethodDeclaration parameter Registry<LevelStem> / WritableRegistry casts
        for (v in cu.findAll(VariableDeclarator::class.java)) {
            val tNoSpace = v.typeAsString.replace(" ", "")
            val init = v.initializer.orElse(null)
            if (tNoSpace.startsWith("WritableRegistry") && init is MethodCallExpr &&
                init.nameAsString in setOf("registryOrThrow", "ownedRegistryOrThrow") &&
                init.arguments.size == 1 && init.scope.isPresent
            ) {
                val scFqn = resolveExprType(init.scope.get())
                if (scFqn == null || "net.minecraft.core.RegistryAccess" in targetAncestorsOf(scFqn)) {
                    v.setInitializer(StaticJavaParser.parseExpression("(${v.typeAsString}) (${init.clone()})"))
                    changed = true
                }
            } else if (tNoSpace == "MappedRegistry<LevelStem>" && init !is ObjectCreationExpr) {
                v.setType(StaticJavaParser.parseType("Registry<LevelStem>"))
                addImports += "net.minecraft.core.Registry"
                val scopeNode: com.github.javaparser.ast.Node? =
                    v.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
                        ?: v.findAncestor(LambdaExpr::class.java).orElse(null)
                        ?: cu
                val vName = v.nameAsString
                scopeNode?.findAll(MethodCallExpr::class.java)?.forEach { mc ->
                    val sc = mc.scope.orElse(null)
                    if (sc is NameExpr && sc.nameAsString == vName &&
                        mc.nameAsString in setOf("register", "registerOrOverride", "registerMapping")
                    ) {
                        mc.setScope(StaticJavaParser.parseExpression("((WritableRegistry<LevelStem>) $vName)"))
                        addImports += "net.minecraft.core.WritableRegistry"
                    }
                }
                changed = true
            }
        }
        for (md in cu.findAll(MethodDeclaration::class.java)) {
            val body = md.body.orElse(null)
            for (p in md.parameters) {
                if (p.typeAsString.replace(" ", "") == "MappedRegistry<LevelStem>") {
                    val pName = p.nameAsString
                    val mutatesRegistry = body?.findAll(MethodCallExpr::class.java)?.any { mc ->
                        val sc = mc.scope.orElse(null)
                        sc is NameExpr && sc.nameAsString == pName &&
                            mc.nameAsString in setOf("register", "registerOrOverride", "registerMapping")
                    } == true
                    if (!mutatesRegistry) {
                        p.setType(StaticJavaParser.parseType("Registry<LevelStem>"))
                        addImports += "net.minecraft.core.Registry"
                        changed = true
                    }
                }
            }
        }

        // 7k.2 Remove Button.queueNarration(int)
        for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
            if (stmt.findCompilationUnit().isEmpty) continue
            val call = stmt.expression as? MethodCallExpr ?: continue
            if (call.nameAsString == "queueNarration" && call.arguments.size == 1) {
                val sc = call.scope.orElse(null)
                val isWidget = if (sc == null || sc is ThisExpr) {
                    val encFqn = enclosingClassOf(call)?.let { mappings.mapClassName(it, targetIndex, dotInner = false) }
                    encFqn != null && "net.minecraft.client.gui.components.AbstractWidget" in targetAncestorsOf(encFqn)
                } else {
                    val scFqn = resolveExprType(sc)
                    (scFqn != null && "net.minecraft.client.gui.components.AbstractWidget" in targetAncestorsOf(scFqn)) ||
                        (sc is NameExpr && call.findAncestor(ObjectCreationExpr::class.java).map { oce ->
                            oce.type.nameAsString == "Button" && oce.arguments.any { a ->
                                a is LambdaExpr && a.parameters.any { lp -> lp.nameAsString == sc.nameAsString }
                            }
                        }.orElse(false))
                }
                if (isWidget) {
                    stmt.remove()
                    changed = true
                }
            }
        }

        // 7k.3 Expression-level MethodCallExpr rewrites
        val tagClassToForgeReg = mapOf(
            "BlockTags" to "BLOCKS",
            "ItemTags" to "ITEMS",
            "FluidTags" to "FLUIDS",
            "EntityTypeTags" to "ENTITIES",
        )
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            val sc = call.scope.orElse(null)
            val name = call.nameAsString
            when {
                sc != null && (sc.toString() == "ForgeHooksClient" || sc.toString() == "net.minecraftforge.client.ForgeHooksClient") -> {
                    val renamed = when {
                        name == "getDefaultWorldType" && call.arguments.isEmpty() -> "getDefaultWorldPreset"
                        name == "getBiomeGeneratorTypeScreenFactory" && call.arguments.size == 2 -> "getPresetEditor"
                        name == "hasBiomeGeneratorSettingsOptionsScreen" && call.arguments.size == 1 -> "hasPresetEditor"
                        name == "getBiomeGeneratorTypeFromGenerator" && call.arguments.size == 1 -> "getWorldPresetFromGenerator"
                        else -> null
                    }
                    if (renamed != null) {
                        call.setName(renamed)
                        changed = true
                    }
                }
                name == "updateDisplayOptions" && call.arguments.isEmpty() -> {
                    val isCreateWorldScreen = if (sc == null || sc is ThisExpr) {
                        val encFqn = enclosingClassOf(call)?.let { mappings.mapClassName(it, targetIndex, dotInner = false) }
                        encFqn != null && "net.minecraft.client.gui.screens.worldselection.CreateWorldScreen" in targetAncestorsOf(encFqn)
                    } else {
                        val scFqn = resolveExprType(sc)
                        scFqn != null && "net.minecraft.client.gui.screens.worldselection.CreateWorldScreen" in targetAncestorsOf(scFqn)
                    }
                    if (isCreateWorldScreen) {
                        call.setName("refreshWorldGenSettingsVisibility")
                        changed = true
                    }
                }
                name == "structures" && call.arguments.isEmpty() && sc != null &&
                    resolveExprType(sc) == "net.minecraft.world.level.biome.BiomeGenerationSettings" -> {
                    val replacement = if (sc is MethodCallExpr && sc.nameAsString == "getGenerationSettings" && sc.scope.isPresent) {
                        val biomeExpr = sc.scope.get().clone()
                        "((java.util.function.Function<Biome, java.util.List<java.util.function.Supplier<ConfiguredStructureFeature<?, ?>>>>) mpBiome -> BuiltinRegistries.CONFIGURED_STRUCTURE_FEATURE.stream().filter(mpCsf -> mpCsf.biomes().stream().anyMatch(mpBh -> mpBh.value() == mpBiome)).map(mpCsf -> (java.util.function.Supplier<ConfiguredStructureFeature<?, ?>>) () -> mpCsf).collect(java.util.stream.Collectors.toList())).apply($biomeExpr)"
                    } else {
                        "BuiltinRegistries.CONFIGURED_STRUCTURE_FEATURE.stream().map(mpCsf -> (java.util.function.Supplier<ConfiguredStructureFeature<?, ?>>) () -> mpCsf).collect(java.util.stream.Collectors.toList())"
                    }
                    call.replace(StaticJavaParser.parseExpression(replacement))
                    addImports += "net.minecraft.world.level.biome.Biome"
                    addImports += "net.minecraft.data.BuiltinRegistries"
                    addImports += "net.minecraft.world.level.levelgen.feature.ConfiguredStructureFeature"
                    changed = true
                }
                name == "findNearestBiome" && call.arguments.size == 4 && sc != null &&
                    resolveExprType(sc) == "net.minecraft.server.level.ServerLevel" -> {
                    val a0 = call.getArgument(0)
                    val a0Fqn = resolveExprType(a0)
                    if (a0 !is LambdaExpr && a0 !is MethodReferenceExpr &&
                        (a0Fqn == "net.minecraft.world.level.biome.Biome" || a0Fqn == null || "Predicate" !in a0Fqn)
                    ) {
                        val a0c = a0.clone()
                        val a1c = call.getArgument(1).clone()
                        val a2c = call.getArgument(2).clone()
                        val a3c = call.getArgument(3).clone()
                        call.replace(
                            StaticJavaParser.parseExpression(
                                "java.util.Optional.ofNullable((${sc.clone()}).findNearestBiome(((java.util.function.Function<Biome, java.util.function.Predicate<Holder<Biome>>>) mpTargetB -> (mpBh -> mpBh.value() == mpTargetB)).apply($a0c), $a1c, $a2c, $a3c)).map(com.mojang.datafixers.util.Pair::getFirst).orElse(null)"
                            )
                        )
                        addImports += "net.minecraft.world.level.biome.Biome"
                        addImports += "net.minecraft.core.Holder"
                        changed = true
                    }
                }
                name == "getBaseHeight" && call.arguments.size == 3 && sc != null &&
                    resolveExprType(sc)?.let { "net.minecraft.world.level.chunk.ChunkGenerator" in targetAncestorsOf(it) } == true -> {
                    val hExpr = findInScopeHeightAccessor(call, sc)
                    call.addArgument(StaticJavaParser.parseExpression(hExpr))
                    changed = true
                }
                name == "getBaseColumn" && call.arguments.size == 2 && sc != null &&
                    resolveExprType(sc)?.let { "net.minecraft.world.level.chunk.ChunkGenerator" in targetAncestorsOf(it) } == true -> {
                    val hExpr = findInScopeHeightAccessor(call, sc)
                    call.addArgument(StaticJavaParser.parseExpression(hExpr))
                    changed = true
                }
                name == "defaultDimensions" && call.arguments.size == 4 && sc?.toString() == "DimensionType" -> {
                    val regExpr = findInScopeRegistryAccess(call)
                    val seedExpr = call.getArgument(3).clone()
                    call.replace(StaticJavaParser.parseExpression("DimensionType.defaultDimensions($regExpr, $seedExpr)"))
                    changed = true
                }
                name == "makeDefaultOverworld" && call.arguments.size == 3 && sc?.toString() == "WorldGenSettings" -> {
                    val a0Fqn = resolveExprType(call.getArgument(0))
                    if (a0Fqn != "net.minecraft.core.RegistryAccess") {
                        val regExpr = findInScopeRegistryAccess(call)
                        val seedExpr = call.getArgument(2).clone()
                        call.replace(StaticJavaParser.parseExpression("WorldGenSettings.makeDefaultOverworld($regExpr, $seedExpr)"))
                        changed = true
                    }
                }
                name == "makeDefault" && call.arguments.size == 3 && sc?.toString() == "WorldGenSettings" -> {
                    val a0 = call.getArgument(0)
                    val regExpr = if (a0 is MethodCallExpr && a0.nameAsString in setOf("registryOrThrow", "ownedRegistryOrThrow") && a0.scope.isPresent) {
                        a0.scope.get().clone().toString()
                    } else {
                        findInScopeRegistryAccess(call)
                    }
                    call.replace(StaticJavaParser.parseExpression("WorldGenSettings.makeDefault($regExpr)"))
                    changed = true
                }
                name == "getDefault" && call.arguments.size == 1 && sc?.toString() == "FlatLevelGeneratorSettings" -> {
                    call.addArgument(StaticJavaParser.parseExpression("BuiltinRegistries.STRUCTURE_SETS"))
                    addImports += "net.minecraft.data.BuiltinRegistries"
                    changed = true
                }
                name == "type" && call.arguments.isEmpty() && sc != null &&
                    resolveExprType(sc) == "net.minecraft.world.level.dimension.LevelStem" -> {
                    call.replace(StaticJavaParser.parseExpression("(${sc.clone()}).typeHolder().value()"))
                    changed = true
                }
                name in setOf("getKey", "getId", "getResourceKey") && call.arguments.size == 1 && sc != null &&
                    resolveExprType(sc)?.let { "net.minecraft.core.Registry" in targetAncestorsOf(it) } == true -> {
                    val a0 = call.getArgument(0)
                    val alreadyUnwrapped = a0 is MethodCallExpr && a0.nameAsString == "value"
                    val isHolderBiome = !alreadyUnwrapped && (
                        resolveExprType(a0) == "net.minecraft.core.Holder" ||
                            (a0 is MethodCallExpr && a0.nameAsString in setOf("getBiome", "getNoiseBiome", "getUncachedNoiseBiome"))
                        )
                    if (isHolderBiome) {
                        call.setArgument(0, StaticJavaParser.parseExpression("(${a0.clone()}).value()"))
                        changed = true
                    }
                }
                name == "nextById" && call.arguments.isEmpty() && sc != null &&
                    resolveExprType(sc) == "net.minecraft.world.Difficulty" -> {
                    call.replace(StaticJavaParser.parseExpression("Difficulty.byId(((${sc.clone()}).getId() + 1) % Difficulty.values().length)"))
                    addImports += "net.minecraft.world.Difficulty"
                    changed = true
                }
                name == "getWrappers" && call.arguments.isEmpty() && sc?.toString() in tagClassToForgeReg -> {
                    val regField = tagClassToForgeReg[sc.toString()]!!
                    addImports += "net.minecraftforge.registries.ForgeRegistries"
                    val parent = call.parentNode.orElse(null)
                    if (parent is MethodCallExpr && parent.scope.orElse(null) === call &&
                        parent.nameAsString == "stream" && parent.arguments.isEmpty()
                    ) {
                        var chain: com.github.javaparser.ast.Node? = parent.parentNode.orElse(null)
                        while (chain is MethodCallExpr) {
                            chain.arguments.filterIsInstance<LambdaExpr>().forEach { lam ->
                                val pNames = lam.parameters.map { it.nameAsString }.toSet()
                                lam.findAll(MethodCallExpr::class.java).forEach { innerCall ->
                                    if (innerCall.nameAsString == "getName" && innerCall.arguments.isEmpty() &&
                                        innerCall.scope.map { s -> s is NameExpr && s.nameAsString in pNames }.orElse(false)
                                    ) {
                                        innerCall.setName("location")
                                    }
                                }
                            }
                            chain = chain.parentNode.orElse(null)
                        }
                        parent.replace(StaticJavaParser.parseExpression("ForgeRegistries.$regField.tags().getTagNames()"))
                    } else {
                        call.replace(StaticJavaParser.parseExpression("ForgeRegistries.$regField.tags().getTagNames().collect(java.util.stream.Collectors.toList())"))
                    }
                    changed = true
                }
                name == "getName" && call.arguments.isEmpty() && sc != null &&
                    resolveExprType(sc) == "net.minecraft.tags.TagKey" -> {
                    call.setName("location")
                    changed = true
                }
                name == "getType" && call.arguments.isEmpty() && sc != null &&
                    resolveExprType(sc) == "net.minecraftforge.client.event.EntityViewRenderEvent\$RenderFogEvent" -> {
                    call.setName("getMode")
                    changed = true
                }
                name == "registryHolder" && call.arguments.isEmpty() && sc != null &&
                    resolveExprType(sc)?.let { "net.minecraft.client.gui.screens.worldselection.WorldGenSettingsComponent" in targetAncestorsOf(it) } == true -> {
                    val p = call.parentNode.orElse(null)
                    val alreadyFrozen = p is MethodCallExpr && p.scope.orElse(null) === call && p.nameAsString == "freeze"
                    if (!alreadyFrozen) {
                        val expectsFrozen = when (p) {
                            is ObjectCreationExpr -> {
                                val argIdx = p.arguments.indexOfFirst { it === call }
                                val oceFqn = resolveTypeStr(p.typeAsString, currentImports())
                                val hasWgsAnc = "net.minecraft.client.gui.screens.worldselection.WorldGenSettingsComponent" in targetAncestorsOf(oceFqn)
                                val descFrozen = argIdx >= 0 && targetIndex.constructors(oceFqn).any { m ->
                                    m.arity == p.arguments.size &&
                                        parseDescriptorParamTypes(m.desc).getOrNull(argIdx) == "net.minecraft.core.RegistryAccess\$Frozen"
                                }
                                descFrozen || (hasWgsAnc && argIdx == 0)
                            }
                            else -> false
                        }
                        if (expectsFrozen) {
                            call.replace(StaticJavaParser.parseExpression("(${call.clone()}).freeze()"))
                            changed = true
                        }
                    }
                }
            }
        }

        // 7k.4 ObjectCreationExpr: MappedRegistry (2->3), FlatLevelSource (1->2), DebugLevelSource (1->2), LevelStem(Supplier, ...)
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            val tSimple = oce.type.nameAsString
            when {
                tSimple == "MappedRegistry" && oce.arguments.size == 2 -> {
                    oce.addArgument(NullLiteralExpr())
                    changed = true
                }
                tSimple == "FlatLevelSource" && oce.arguments.size == 1 -> {
                    val a0 = oce.getArgument(0).clone()
                    oce.setArguments(NodeList(StaticJavaParser.parseExpression("BuiltinRegistries.STRUCTURE_SETS"), a0))
                    addImports += "net.minecraft.data.BuiltinRegistries"
                    changed = true
                }
                tSimple == "DebugLevelSource" && oce.arguments.size == 1 -> {
                    val a0 = oce.getArgument(0).clone()
                    oce.setArguments(NodeList(StaticJavaParser.parseExpression("BuiltinRegistries.STRUCTURE_SETS"), a0))
                    addImports += "net.minecraft.data.BuiltinRegistries"
                    changed = true
                }
                tSimple == "LevelStem" && oce.arguments.size in setOf(2, 3) && !isAlreadyHolderExpr(oce.getArgument(0)) -> {
                    val a0 = oce.getArgument(0)
                    var convertedSupVar = false
                    if (a0 is NameExpr) {
                        val encCd = oce.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
                        val supVar = encCd?.findAll(VariableDeclarator::class.java)?.firstOrNull {
                            it.nameAsString == a0.nameAsString &&
                                it.typeAsString.replace(" ", "") == "Supplier<DimensionType>"
                        }
                        val supInit = supVar?.initializer?.orElse(null) as? LambdaExpr
                        val refCount = encCd?.findAll(NameExpr::class.java)?.count { it.nameAsString == a0.nameAsString } ?: 0
                        if (supVar != null && supInit != null && supInit.parameters.isEmpty() && refCount == 1) {
                            val rawRet = when (val bd = supInit.body) {
                                is ExpressionStmt -> bd.expression.clone()
                                is BlockStmt -> (bd.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)?.clone()
                                else -> null
                            }
                            if (rawRet != null) {
                                supVar.setType(StaticJavaParser.parseType("Holder<DimensionType>"))
                                supVar.setInitializer(rawRet)
                                val attachedRet = supVar.initializer.get()
                                attachedRet.findAll(MethodCallExpr::class.java).toList().forEach { mc ->
                                    if (mc.findCompilationUnit().isEmpty) return@forEach
                                    val mSc = mc.scope.orElse(null)
                                    when {
                                        mc.nameAsString in setOf("getOrThrow", "get") && mc.arguments.size == 1 && mSc != null &&
                                            resolveExprType(mSc)?.let { "net.minecraft.core.Registry" in targetAncestorsOf(it) } == true -> {
                                            mc.setName("getOrCreateHolder")
                                        }
                                        mc.nameAsString == "value" && mc.arguments.isEmpty() && mSc is MethodCallExpr && mSc.nameAsString == "typeHolder" -> {
                                            mc.replace(mSc.clone())
                                        }
                                        mc.nameAsString == "type" && mc.arguments.isEmpty() && mSc != null -> {
                                            mc.setName("typeHolder")
                                        }
                                    }
                                }
                                addImports += "net.minecraft.core.Holder"
                                convertedSupVar = true
                                changed = true
                            }
                        }
                    }
                    if (!convertedSupVar) {
                        val a0Clone = a0.clone()
                        val a0Str = if (a0 is LambdaExpr || a0 is MethodReferenceExpr) {
                            "((java.util.function.Supplier<DimensionType>) ($a0Clone))"
                        } else {
                            "($a0Clone)"
                        }
                        oce.setArgument(0, StaticJavaParser.parseExpression("Holder.direct($a0Str.get())"))
                        addImports += "net.minecraft.core.Holder"
                        changed = true
                    }
                }
            }
        }

        // 7k.5 Class declaration rewrites: ChunkGenerator.getBaseColumn -> NoiseColumn, CreateWorldScreen, Screen addWidget/addRenderableWidget
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val anc = enclosingClassOf(cls)?.let(targetAncestorsOf).orEmpty()
            if ("net.minecraft.world.level.chunk.ChunkGenerator" in anc ||
                cls.extendedTypes.any { it.nameAsString in setOf("ChunkGenerator", "NoiseBasedChunkGenerator") }
            ) {
                for (m in cls.methods) {
                    if (m.nameAsString == "getBaseColumn" &&
                        m.typeAsString.substringAfterLast('.') in setOf("BlockGetter", "IBlockReader") &&
                        m.body.map { "NoiseColumn" in it.toString() }.orElse(false)
                    ) {
                        m.setType(StaticJavaParser.parseType("NoiseColumn"))
                        addImports += "net.minecraft.world.level.NoiseColumn"
                        changed = true
                    }
                }
            }
            if ("net.minecraft.client.gui.screens.worldselection.CreateWorldScreen" in anc) {
                for (m in cls.methods) {
                    if (m.nameAsString == "updateDisplayOptions" && m.parameters.isEmpty()) {
                        m.setName("refreshWorldGenSettingsVisibility")
                        changed = true
                    }
                }
                val refsEffectiveDiff = cls.findAll(FieldAccessExpr::class.java).any { it.nameAsString == "effectiveDifficulty" } ||
                    cls.findAll(NameExpr::class.java).any { it.nameAsString == "effectiveDifficulty" }
                val hasField = cls.fields.any { fd -> fd.variables.any { it.nameAsString == "effectiveDifficulty" } }
                if (refsEffectiveDiff && !hasField) {
                    cls.addFieldWithInitializer("Difficulty", "effectiveDifficulty", StaticJavaParser.parseExpression("Difficulty.NORMAL"), Modifier.Keyword.PRIVATE)
                    addImports += "net.minecraft.world.Difficulty"
                    changed = true
                }
            }
            if ("net.minecraft.client.gui.screens.Screen" in anc) {
                for (m in cls.methods) {
                    if (m.nameAsString == "addWidget" && m.parameters.size == 1 && m.typeParameters.size == 1) {
                        val tp = m.typeParameters[0]
                        if (tp.typeBound.none { it.nameAsString == "NarratableEntry" }) {
                            tp.setTypeBound(
                                NodeList(
                                    StaticJavaParser.parseClassOrInterfaceType("GuiEventListener"),
                                    StaticJavaParser.parseClassOrInterfaceType("NarratableEntry"),
                                )
                            )
                            addImports += "net.minecraft.client.gui.components.events.GuiEventListener"
                            addImports += "net.minecraft.client.gui.narration.NarratableEntry"
                            changed = true
                        }
                    } else if (m.nameAsString == "addRenderableWidget" && m.parameters.size == 1 && m.typeParameters.size == 1) {
                        val tp = m.typeParameters[0]
                        if (tp.typeBound.none { it.nameAsString == "NarratableEntry" }) {
                            tp.setTypeBound(
                                NodeList(
                                    StaticJavaParser.parseClassOrInterfaceType("GuiEventListener"),
                                    StaticJavaParser.parseClassOrInterfaceType("Widget"),
                                    StaticJavaParser.parseClassOrInterfaceType("NarratableEntry"),
                                )
                            )
                            addImports += "net.minecraft.client.gui.components.events.GuiEventListener"
                            addImports += "net.minecraft.client.gui.components.Widget"
                            addImports += "net.minecraft.client.gui.narration.NarratableEntry"
                            changed = true
                        }
                    }
                }
            }
        }
        return changed
    }

    private fun applyGeneralizationApiRewrites(
        cu: CompilationUnit,
        targetIndex: Forge1165SdkIndex,
        addImports: MutableSet<String>,
        targetAncestorsOf: (String) -> List<String>,
        enclosingClassOf: (com.github.javaparser.ast.Node) -> String?,
        currentImports: () -> Map<String, String>,
        resolveTypeStr: (String, Map<String, String>) -> String,
        resolveExprType: (Expression) -> String?,
        tileEntityClasses: Set<String>,
        sourceCtorParamTypes: Map<String, List<List<String>>>,
        sourceMethodParamTypes: Map<Pair<String, String>, List<List<String>>>,
    ): Boolean {
        var changed = false

        // 1. net.minecraftforge.fml.loading.LogMarkers.FORGEMOD -> MarkerManager.getMarker("FORGEMOD")
        val hasStaticForgemodImport = cu.imports.any { imp ->
            imp.isStatic && (
                imp.nameAsString == "net.minecraftforge.fml.loading.LogMarkers.FORGEMOD" ||
                    (imp.isAsterisk && imp.nameAsString == "net.minecraftforge.fml.loading.LogMarkers")
                )
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val full = fa.toString()
            if (full == "LogMarkers.FORGEMOD" || full == "net.minecraftforge.fml.loading.LogMarkers.FORGEMOD") {
                fa.replace(StaticJavaParser.parseExpression("MarkerManager.getMarker(\"FORGEMOD\")"))
                addImports += "org.apache.logging.log4j.MarkerManager"
                changed = true
            } else if (full == "DoubleBlockCombiner.Type" || full.endsWith(".DoubleBlockCombiner.Type")) {
                fa.setName("BlockType")
                changed = true
            }
        }
        if (hasStaticForgemodImport) {
            cu.imports.removeIf { imp ->
                imp.isStatic && imp.nameAsString == "net.minecraftforge.fml.loading.LogMarkers.FORGEMOD"
            }
            for (ne in cu.findAll(NameExpr::class.java).toList()) {
                if (ne.findCompilationUnit().isEmpty || ne.nameAsString != "FORGEMOD") continue
                val parent = ne.parentNode.orElse(null)
                if (parent is FieldAccessExpr && parent.nameAsString == "FORGEMOD" && parent.scope !== ne) continue
                val isDeclaredLocally = ne.findAncestor(MethodDeclaration::class.java).map { m ->
                    m.parameters.any { it.nameAsString == "FORGEMOD" } ||
                        m.findAll(VariableDeclarator::class.java).any { it.nameAsString == "FORGEMOD" }
                }.orElse(false) || ne.findAncestor(ClassOrInterfaceDeclaration::class.java).map { cls ->
                    cls.fields.any { fd -> fd.variables.any { it.nameAsString == "FORGEMOD" } }
                }.orElse(false)
                if (!isDeclaredLocally) {
                    ne.replace(StaticJavaParser.parseExpression("MarkerManager.getMarker(\"FORGEMOD\")"))
                    addImports += "org.apache.logging.log4j.MarkerManager"
                    changed = true
                }
            }
            changed = true
        }
        if (cu.findAll(NameExpr::class.java).none { it.nameAsString == "LogMarkers" }) {
            cu.imports.removeIf { imp ->
                imp.nameAsString == "net.minecraftforge.fml.loading.LogMarkers" && (!imp.isStatic || imp.isAsterisk)
            }
        }

        // 2. FMLClientSetupEvent.getMinecraftSupplier() & Level.setTileEntity(BlockPos, BlockEntity)
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            val sc = call.scope.orElse(null) ?: continue
            val mName = call.nameAsString
            when {
                mName == "getMinecraftSupplier" && call.arguments.isEmpty() -> {
                    val scFqn = resolveExprType(sc)
                    if (scFqn == "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent") {
                        val parent = call.parentNode.orElse(null)
                        if (parent is MethodCallExpr && parent.scope.orElse(null) === call &&
                            parent.nameAsString == "get" && parent.arguments.isEmpty()
                        ) {
                            parent.replace(StaticJavaParser.parseExpression("Minecraft.getInstance()"))
                        } else {
                            call.replace(StaticJavaParser.parseExpression("((java.util.function.Supplier<Minecraft>) Minecraft::getInstance)"))
                        }
                        addImports += "net.minecraft.client.Minecraft"
                        changed = true
                    }
                }
                mName == "setTileEntity" && call.arguments.size == 2 -> {
                    val scFqn = resolveExprType(sc)
                    if (scFqn != null && "net.minecraft.world.level.Level" in targetAncestorsOf(scFqn)) {
                        call.setName("setBlockEntity")
                        call.getArgument(0).remove()
                        changed = true
                    }
                }
            }
        }

        // 3. BlockEntity::new in 0-arg Supplier/NonNullSupplier context -> () -> new Type(BlockPos.ZERO, Blocks.AIR.defaultBlockState())
        if (tileEntityClasses.isNotEmpty()) {
            val supplierSimpleNames = setOf("Supplier", "NonNullSupplier")
            val supplierFqns = setOf("java.util.function.Supplier", "net.minecraftforge.common.util.NonNullSupplier")
            for (mref in cu.findAll(MethodReferenceExpr::class.java).toList()) {
                if (mref.findCompilationUnit().isEmpty || mref.identifier != "new") continue
                val typeSimple = mref.scope.toString().substringAfterLast('.')
                if (typeSimple !in tileEntityClasses) continue
                val parent = mref.parentNode.orElse(null)
                val expectsZeroArgSupplier = when (parent) {
                    is ObjectCreationExpr -> {
                        val ownerRaw = parent.type.nameAsString
                        val ownerFull = parent.type.asString().substringBefore('<')
                        if ("BlockEntityType" in ownerFull || "TileEntityType" in ownerFull) {
                            false
                        } else {
                            val argIdx = parent.arguments.indexOfFirst { it === mref }
                            if (argIdx < 0) false
                            else {
                                val liveCtors = cu.findAll(com.github.javaparser.ast.body.ConstructorDeclaration::class.java)
                                    .filter { it.nameAsString == ownerRaw && it.parameters.size == parent.arguments.size }
                                val matchInSource = if (liveCtors.isNotEmpty()) {
                                    liveCtors.any { cd ->
                                        cd.parameters.getOrNull(argIdx)?.typeAsString
                                            ?.substringBefore('<')?.substringAfterLast('.') in supplierSimpleNames
                                    }
                                } else {
                                    val matchingCtors = sourceCtorParamTypes[ownerRaw].orEmpty()
                                        .filter { it.size == parent.arguments.size }
                                    matchingCtors.any { it.getOrNull(argIdx) in supplierSimpleNames }
                                }
                                val matchInTarget = if (!matchInSource && liveCtors.isEmpty()) {
                                    val ownerFqn = resolveTypeStr(ownerFull, currentImports())
                                    targetIndex.constructors(ownerFqn)
                                        .filter { it.arity == parent.arguments.size }
                                        .any { parseDescriptorParamTypes(it.desc).getOrNull(argIdx) in supplierFqns }
                                } else false
                                matchInSource || matchInTarget
                            }
                        }
                    }
                    is MethodCallExpr -> {
                        val scopeStr = parent.scope.map { it.toString() }.orElse("")
                        if (parent.nameAsString in setOf("of", "create") &&
                            ("BlockEntityType" in scopeStr || "TileEntityType" in scopeStr)
                        ) {
                            false
                        } else {
                            val argIdx = parent.arguments.indexOfFirst { it === mref }
                            if (argIdx < 0) false
                            else {
                                val ownerFqn = parent.scope.orElse(null)?.let(resolveExprType) ?: enclosingClassOf(parent)
                                val ownerSimple = ownerFqn?.substringAfterLast('.')?.substringAfterLast('$')
                                val liveMethods = cu.findAll(MethodDeclaration::class.java).filter { m ->
                                    if (m.nameAsString != parent.nameAsString || m.parameters.size != parent.arguments.size) return@filter false
                                    if (ownerSimple == null || parent.scope.isEmpty) true
                                    else {
                                        val mCls = m.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.nameAsString
                                        mCls == null || mCls == ownerSimple
                                    }
                                }
                                val matchInSource = if (liveMethods.isNotEmpty()) {
                                    liveMethods.any { m ->
                                        m.parameters.getOrNull(argIdx)?.typeAsString
                                            ?.substringBefore('<')?.substringAfterLast('.') in supplierSimpleNames
                                    }
                                } else {
                                    val srcParams = sourceMethodParamTypes.entries
                                        .filter { (k, _) ->
                                            k.second == parent.nameAsString &&
                                                (k.first == ownerFqn || (ownerSimple != null && k.first.substringAfterLast('.').substringAfterLast('$') == ownerSimple))
                                        }
                                        .flatMap { it.value }
                                        .filter { it.size == parent.arguments.size }
                                    srcParams.any { it.getOrNull(argIdx) in supplierSimpleNames }
                                }
                                val matchInTarget = if (!matchInSource && liveMethods.isEmpty() && ownerFqn != null) {
                                    targetAncestorsOf(ownerFqn).any { anc ->
                                        targetIndex.findMethodByArity(anc, parent.nameAsString, parent.arguments.size)
                                            .any { parseDescriptorParamTypes(it.desc).getOrNull(argIdx) in supplierFqns }
                                    }
                                } else false
                                matchInSource || matchInTarget
                            }
                        }
                    }
                    is VariableDeclarator -> {
                        parent.typeAsString.substringBefore('<').substringAfterLast('.').trim() in supplierSimpleNames
                    }
                    is CastExpr -> {
                        parent.typeAsString.substringBefore('<').substringAfterLast('.').trim() in supplierSimpleNames
                    }
                    else -> false
                }
                if (expectsZeroArgSupplier) {
                    mref.replace(StaticJavaParser.parseExpression("() -> new $typeSimple(BlockPos.ZERO, Blocks.AIR.defaultBlockState())"))
                    addImports += "net.minecraft.core.BlockPos"
                    addImports += "net.minecraft.world.level.block.Blocks"
                    changed = true
                }
            }
        }

        return changed
    }

    private fun expandLombokAnnotations(cu: CompilationUnit): Boolean {
        val lombokAnnNames = setOf(
            "NoArgsConstructor", "AllArgsConstructor", "RequiredArgsConstructor",
            "Getter", "Setter", "With", "EqualsAndHashCode", "ToString", "Value", "Data",
        )
        val hasLombokImport = cu.imports.any { it.nameAsString.startsWith("lombok.") }
        val hasLombokAnn = cu.findAll(AnnotationExpr::class.java).any { ann ->
            val raw = ann.name.asString()
            raw.startsWith("lombok.") || (hasLombokImport && raw.substringAfterLast('.') in lombokAnnNames)
        }
        if (!hasLombokImport && !hasLombokAnn) return false

        var changed = false

        fun parseAccessKeyword(ann: AnnotationExpr): Pair<Boolean, Modifier.Keyword?> {
            val exprText = when (ann) {
                is SingleMemberAnnotationExpr -> ann.memberValue.toString()
                is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "access" || it.nameAsString == "value" }?.value?.toString()
                else -> null
            }?.trim().orEmpty()
            return when {
                exprText.endsWith("NONE") -> false to null
                exprText.endsWith("PRIVATE") -> true to Modifier.Keyword.PRIVATE
                exprText.endsWith("PROTECTED") -> true to Modifier.Keyword.PROTECTED
                exprText.endsWith("PACKAGE") -> true to null
                else -> true to Modifier.Keyword.PUBLIC
            }
        }

        fun findLombokAnn(anns: NodeList<AnnotationExpr>, simpleName: String): AnnotationExpr? =
            anns.firstOrNull { ann ->
                val n = ann.name.asString()
                n == simpleName || n == "lombok.$simpleName"
            }

        fun hasPairTrue(ann: AnnotationExpr, key: String): Boolean =
            (ann as? NormalAnnotationExpr)?.pairs?.any { it.nameAsString == key && it.value.toString().trim() == "true" } == true

        fun accessorSuffix(fieldName: String): String =
            fieldName.replaceFirstChar { if (it.isLowerCase()) it.titlecaseChar() else it }

        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val instanceFields = cls.fields.filter { !it.isStatic }.flatMap { fd -> fd.variables.map { fd to it } }
            val clsName = cls.nameAsString

            findLombokAnn(cls.annotations, "NoArgsConstructor")?.let { ann ->
                val (enabled, kw) = parseAccessKeyword(ann)
                if (enabled && cls.constructors.none { it.parameters.isEmpty() }) {
                    val ctor = if (kw != null) cls.addConstructor(kw) else cls.addConstructor()
                    ctor.setBody(BlockStmt())
                    changed = true
                }
            }

            findLombokAnn(cls.annotations, "AllArgsConstructor")?.let { ann ->
                val (enabled, kw) = parseAccessKeyword(ann)
                if (enabled && instanceFields.isNotEmpty() && cls.constructors.none { it.parameters.size == instanceFields.size }) {
                    val ctor = if (kw != null) cls.addConstructor(kw) else cls.addConstructor()
                    val body = BlockStmt()
                    for ((_, v) in instanceFields) {
                        ctor.addParameter(v.type.clone(), v.nameAsString)
                        body.addStatement("this.${v.nameAsString} = ${v.nameAsString};")
                    }
                    ctor.setBody(body)
                    changed = true
                }
            }

            findLombokAnn(cls.annotations, "RequiredArgsConstructor")?.let { ann ->
                val (enabled, kw) = parseAccessKeyword(ann)
                val requiredFields = instanceFields.filter { (fd, v) -> fd.isFinal && v.initializer.isEmpty }
                if (enabled && requiredFields.isNotEmpty() && cls.constructors.none { it.parameters.size == requiredFields.size }) {
                    val ctor = if (kw != null) cls.addConstructor(kw) else cls.addConstructor()
                    val body = BlockStmt()
                    for ((_, v) in requiredFields) {
                        ctor.addParameter(v.type.clone(), v.nameAsString)
                        body.addStatement("this.${v.nameAsString} = ${v.nameAsString};")
                    }
                    ctor.setBody(body)
                    changed = true
                }
            }

            val clsGetter = findLombokAnn(cls.annotations, "Getter")
            val clsSetter = findLombokAnn(cls.annotations, "Setter")
            val clsWith = findLombokAnn(cls.annotations, "With")

            for ((idx, pair) in instanceFields.withIndex()) {
                val (fd, v) = pair
                val fName = v.nameAsString
                val fType = v.type
                val cap = accessorSuffix(fName)

                val fieldGetter = findLombokAnn(fd.annotations, "Getter") ?: clsGetter
                if (fieldGetter != null) {
                    val (enabled, kw) = parseAccessKeyword(fieldGetter)
                    if (enabled) {
                        val mName = if (fType.asString() == "boolean") "is$cap" else "get$cap"
                        if (cls.methods.none { it.nameAsString == mName && it.parameters.isEmpty() }) {
                            val m = if (kw != null) cls.addMethod(mName, kw) else cls.addMethod(mName)
                            m.setType(fType.clone())
                            m.setBody(StaticJavaParser.parseBlock("{ return this.$fName; }"))
                            changed = true
                        }
                    }
                }

                val fieldSetter = findLombokAnn(fd.annotations, "Setter") ?: clsSetter
                if (fieldSetter != null && !fd.isFinal) {
                    val (enabled, kw) = parseAccessKeyword(fieldSetter)
                    if (enabled) {
                        val mName = "set$cap"
                        if (cls.methods.none { it.nameAsString == mName && it.parameters.size == 1 }) {
                            val m = if (kw != null) cls.addMethod(mName, kw) else cls.addMethod(mName)
                            m.setType(VoidType())
                            m.addParameter(fType.clone(), fName)
                            m.setBody(StaticJavaParser.parseBlock("{ this.$fName = $fName; }"))
                            changed = true
                        }
                    }
                }

                val fieldWith = findLombokAnn(fd.annotations, "With") ?: clsWith
                if (fieldWith != null) {
                    val (enabled, kw) = parseAccessKeyword(fieldWith)
                    if (enabled) {
                        val mName = "with$cap"
                        if (cls.methods.none { it.nameAsString == mName && it.parameters.size == 1 }) {
                            val m = if (kw != null) cls.addMethod(mName, kw) else cls.addMethod(mName)
                            val retType = if (cls.typeParameters.isNotEmpty()) {
                                val tpArgs = cls.typeParameters.joinToString(", ") { it.nameAsString }
                                StaticJavaParser.parseType("$clsName<$tpArgs>")
                            } else {
                                StaticJavaParser.parseType(clsName)
                            }
                            m.setType(retType)
                            m.addParameter(fType.clone(), fName)
                            val ctorArgs = instanceFields.mapIndexed { j, (_, fv) ->
                                if (j == idx) fName else "this.${fv.nameAsString}"
                            }.joinToString(", ")
                            val diamond = if (cls.typeParameters.isNotEmpty()) "<>" else ""
                            m.setBody(StaticJavaParser.parseBlock("{ return this.$fName == $fName ? this : new $clsName$diamond($ctorArgs); }"))
                            changed = true
                        }
                    }
                }
            }

            findLombokAnn(cls.annotations, "EqualsAndHashCode")?.let { ann ->
                val callSuper = hasPairTrue(ann, "callSuper")
                if (cls.methods.none { it.nameAsString == "equals" && it.parameters.size == 1 }) {
                    val m = cls.addMethod("equals", Modifier.Keyword.PUBLIC)
                    m.setType(PrimitiveType.booleanType())
                    m.addParameter(StaticJavaParser.parseType("Object"), "o")
                    m.addAnnotation(StaticJavaParser.parseAnnotation("@Override"))
                    val eqChecks = buildList {
                        if (callSuper) add("if (!super.equals(o)) return false;")
                        for ((_, v) in instanceFields) {
                            val fn = v.nameAsString
                            val cond = when (v.typeAsString) {
                                "boolean", "byte", "short", "char", "int", "long" -> "this.$fn == other.$fn"
                                "float" -> "Float.compare(this.$fn, other.$fn) == 0"
                                "double" -> "Double.compare(this.$fn, other.$fn) == 0"
                                else -> "java.util.Objects.equals(this.$fn, other.$fn)"
                            }
                            add("if (!($cond)) return false;")
                        }
                    }.joinToString("\n")
                    m.setBody(
                        StaticJavaParser.parseBlock(
                            "{\n" +
                                "    if (o == this) return true;\n" +
                                "    if (!(o instanceof $clsName)) return false;\n" +
                                "    $clsName other = ($clsName) o;\n" +
                                (if (eqChecks.isNotEmpty()) "    $eqChecks\n" else "") +
                                "    return true;\n" +
                                "}"
                        )
                    )
                    changed = true
                }
                if (cls.methods.none { it.nameAsString == "hashCode" && it.parameters.isEmpty() }) {
                    val m = cls.addMethod("hashCode", Modifier.Keyword.PUBLIC)
                    m.setType(PrimitiveType.intType())
                    m.addAnnotation(StaticJavaParser.parseAnnotation("@Override"))
                    val hashArgs = buildList {
                        if (callSuper) add("super.hashCode()")
                        for ((_, v) in instanceFields) add("this.${v.nameAsString}")
                    }.joinToString(", ")
                    m.setBody(StaticJavaParser.parseBlock("{ return java.util.Objects.hash($hashArgs); }"))
                    changed = true
                }
            }

            findLombokAnn(cls.annotations, "ToString")?.let {
                if (cls.methods.none { m -> m.nameAsString == "toString" && m.parameters.isEmpty() }) {
                    val m = cls.addMethod("toString", Modifier.Keyword.PUBLIC)
                    m.setType(StaticJavaParser.parseType("String"))
                    m.addAnnotation(StaticJavaParser.parseAnnotation("@Override"))
                    val bodyExpr = if (instanceFields.isEmpty()) {
                        "\"$clsName()\""
                    } else {
                        val parts = instanceFields.mapIndexed { idx, (_, v) ->
                            val prefix = if (idx == 0) "$clsName(${v.nameAsString}=" else ", ${v.nameAsString}="
                            "\"$prefix\" + this.${v.nameAsString}"
                        }.joinToString(" + ")
                        "$parts + \")\""
                    }
                    m.setBody(StaticJavaParser.parseBlock("{ return $bodyExpr; }"))
                    changed = true
                }
            }
        }

        // Strip all Lombok annotations and imports
        for (ann in cu.findAll(AnnotationExpr::class.java).toList()) {
            val n = ann.name.asString()
            if (n.startsWith("lombok.") || n in lombokAnnNames) {
                ann.remove()
                changed = true
            }
        }
        val remImports = cu.imports.filter { !it.nameAsString.startsWith("lombok.") }
        if (remImports.size != cu.imports.size) {
            cu.setImports(NodeList(remImports))
            changed = true
        }
        return changed
    }

    private fun parseGenericMethodParamSigs(sig: String): List<String> {
        var i = 0
        if (sig.startsWith("<")) {
            var depth = 0
            while (i < sig.length) {
                when (sig[i]) {
                    '<' -> depth++
                    '>' -> {
                        depth--
                        if (depth == 0) {
                            i++
                            break
                        }
                    }
                }
                i++
            }
        }
        if (i >= sig.length || sig[i] != '(') return emptyList()
        i++
        val params = mutableListOf<String>()
        while (i < sig.length && sig[i] != ')') {
            val start = i
            when (sig[i]) {
                'B', 'C', 'D', 'F', 'I', 'J', 'S', 'Z' -> i++
                '[' -> {
                    while (i < sig.length && sig[i] == '[') i++
                    if (i < sig.length && (sig[i] == 'L' || sig[i] == 'T')) {
                        var angle = 0
                        while (i < sig.length) {
                            when (sig[i]) {
                                '<' -> angle++
                                '>' -> if (angle > 0) angle--
                                ';' -> if (angle == 0) {
                                    i++
                                    break
                                }
                            }
                            i++
                        }
                    } else if (i < sig.length) {
                        i++
                    }
                }
                'L', 'T' -> {
                    var angle = 0
                    while (i < sig.length) {
                        when (sig[i]) {
                            '<' -> angle++
                            '>' -> if (angle > 0) angle--
                            ';' -> if (angle == 0) {
                                i++
                                break
                            }
                        }
                        i++
                    }
                }
                else -> break
            }
            params += sig.substring(start, i.coerceAtMost(sig.length))
        }
        return params
    }

    private fun extractClassTypeArgFqns(typeSig: String): List<String?> =
        extractClassTypeArgTokens(typeSig).map { tok ->
            if (tok.startsWith("L") && tok.endsWith(";")) {
                tok.substring(1, tok.length - 1).substringBefore('<').replace('/', '.')
            } else {
                null
            }
        }

    private fun extractClassTypeArgTokens(typeSig: String): List<String> {
        if (!typeSig.startsWith("L")) return emptyList()
        val ltIdx = typeSig.indexOf('<')
        if (ltIdx < 0) return emptyList()
        var depth = 0
        var gtIdx = -1
        for (k in ltIdx until typeSig.length) {
            when (typeSig[k]) {
                '<' -> depth++
                '>' -> {
                    depth--
                    if (depth == 0) {
                        gtIdx = k
                        break
                    }
                }
            }
        }
        if (gtIdx <= ltIdx + 1) return emptyList()
        val inner = typeSig.substring(ltIdx + 1, gtIdx)
        val out = mutableListOf<String>()
        var i = 0
        while (i < inner.length) {
            when (inner[i]) {
                '*' -> {
                    i++
                    out += "*"
                }
                '+', '-' -> {
                    i++
                    val bodyStart = i
                    if (i < inner.length && (inner[i] == 'L' || inner[i] == 'T')) {
                        var angle = 0
                        while (i < inner.length) {
                            when (inner[i]) {
                                '<' -> angle++
                                '>' -> if (angle > 0) angle--
                                ';' -> if (angle == 0) {
                                    i++
                                    break
                                }
                            }
                            i++
                        }
                        out += inner.substring(bodyStart, i.coerceAtMost(inner.length))
                    } else if (i < inner.length && inner[i] == '[') {
                        while (i < inner.length && inner[i] == '[') i++
                        if (i < inner.length && (inner[i] == 'L' || inner[i] == 'T')) {
                            var angle = 0
                            while (i < inner.length) {
                                when (inner[i]) {
                                    '<' -> angle++
                                    '>' -> if (angle > 0) angle--
                                    ';' -> if (angle == 0) {
                                        i++
                                        break
                                    }
                                }
                                i++
                            }
                        } else if (i < inner.length) {
                            i++
                        }
                        out += inner.substring(bodyStart, i.coerceAtMost(inner.length))
                    } else {
                        break
                    }
                }
                'L', 'T' -> {
                    val start = i
                    var angle = 0
                    while (i < inner.length) {
                        when (inner[i]) {
                            '<' -> angle++
                            '>' -> if (angle > 0) angle--
                            ';' -> if (angle == 0) {
                                i++
                                break
                            }
                        }
                        i++
                    }
                    out += inner.substring(start, i.coerceAtMost(inner.length))
                }
                '[' -> {
                    val start = i
                    while (i < inner.length && inner[i] == '[') i++
                    if (i < inner.length && (inner[i] == 'L' || inner[i] == 'T')) {
                        var angle = 0
                        while (i < inner.length) {
                            when (inner[i]) {
                                '<' -> angle++
                                '>' -> if (angle > 0) angle--
                                ';' -> if (angle == 0) {
                                    i++
                                    break
                                }
                            }
                            i++
                        }
                    } else if (i < inner.length) {
                        i++
                    }
                    out += inner.substring(start, i.coerceAtMost(inner.length))
                }
                else -> break
            }
        }
        return out
    }

    private fun findClassTypeParamIndex(classSig: String?, paramName: String): Int {
        if (classSig == null || !classSig.startsWith("<")) return -1
        var depth = 0
        var gtIdx = -1
        for (k in classSig.indices) {
            when (classSig[k]) {
                '<' -> depth++
                '>' -> {
                    depth--
                    if (depth == 0) {
                        gtIdx = k
                        break
                    }
                }
            }
        }
        if (gtIdx <= 1) return -1
        var i = 1
        var idx = 0
        while (i < gtIdx) {
            val colon = classSig.indexOf(':', i)
            if (colon < 0 || colon >= gtIdx) break
            val pName = classSig.substring(i, colon)
            if (pName == paramName) return idx
            i = colon + 1
            while (i < gtIdx) {
                if (classSig[i] == ':') {
                    i++
                    continue
                }
                if (classSig[i] == 'L' || classSig[i] == 'T' || classSig[i] == '[') {
                    while (i < gtIdx && classSig[i] == '[') i++
                    if (i < gtIdx && (classSig[i] == 'L' || classSig[i] == 'T')) {
                        var angle = 0
                        while (i < gtIdx) {
                            when (classSig[i]) {
                                '<' -> angle++
                                '>' -> if (angle > 0) angle--
                                ';' -> if (angle == 0) {
                                    i++
                                    break
                                }
                            }
                            i++
                        }
                    } else if (i < gtIdx) {
                        i++
                    }
                }
                if (i >= gtIdx || classSig[i] != ':') break
            }
            idx++
        }
        return -1
    }
}

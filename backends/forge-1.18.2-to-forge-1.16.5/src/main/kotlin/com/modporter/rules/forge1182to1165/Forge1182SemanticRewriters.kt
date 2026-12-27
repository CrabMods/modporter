package com.modporter.rules.forge1182to1165

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.resolution.types.ResolvedReferenceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import javassist.bytecode.AccessFlag
import java.nio.file.Path

/**
 * Modular, SDK-verified semantic backport rewriters for Forge 1.18.2 (JDK 17 Mojang)
 * -> Forge 1.16.5 (JDK 8 MCP/SRG). Zero mod-name hardcoding, zero silent soft-degrades.
 */
internal object Forge1182SemanticRewriters {
    const val RULE_LOGGING = "forge1182-1165.api.logging-log4j2"
    const val RULE_CONSTANTS = "forge1182-1165.api.block-nbt-constants"
    const val RULE_BLOCK_ENTITY = "forge1182-1165.api.block-entity-backport"
    const val RULE_COMMON_IDIOMS = "forge1182-1165.api.common-backport-idioms"
    const val RULE_BLAZE3D = "forge1182-1165.api.blaze3d-rendersystem"
    const val RULE_ENTITY_REMOVAL = "forge1182-1165.api.entity-removal"
    const val RULE_ENTITY_RENDERER = "forge1182-1165.api.entity-renderer-backport"
    const val RULE_BLOCK_ENTITY_RENDERER = "forge1182-1165.api.block-entity-renderer-backport"
    const val RULE_EXTENSION_POINT = "forge1182-1165.api.extension-point"
    const val RULE_IMC_MESSAGE = "forge1182-1165.api.imc-message"
    const val RULE_PLAYER_REACH = "forge1182-1165.api.forge-player-reach"
    const val RULE_ITEM_DURABILITY_BAR = "forge1182-1165.api.item-durability-bar"
    const val RULE_BLOCK_ENTITY_VALID = "forge1182-1165.api.block-entity-type-valid"
    const val RULE_FORGE_LOG_MARKER = "forge1182-1165.api.forge-logging-marker"
    const val RULE_JETBRAINS_NULLABILITY = "forge1182-1165.api.jetbrains-nullability"
    const val RULE_ENTITY_FIELD_GETTERS = "forge1182-1165.api.entity-field-getters"
    const val RULE_CHECK_RESULT = "forge1182-1165.api.version-check-result"
    const val RULE_WORLD_BUILD_HEIGHT = "forge1182-1165.api.world-build-height"
    const val RULE_REGISTRY_UNFREEZE = "forge1182-1165.api.registry-unfreeze-backport"
    const val RULE_OVERLAY_ELEMENT = "forge1182-1165.api.render-game-overlay-element"
    const val RULE_SRG_REFLECTION = "forge1182-1165.api.srg-reflection-backport"
    const val RULE_CONTAINER_BACKPORT = "forge1182-1165.api.container-menu-backport"
    const val RULE_JAVA8_STDLIB = "forge1182-1165.java8.stdlib-downlevel"

    private val FIXED_FUNCTION_TEXTURE_SHADERS = setOf(
        "getPositionTexShader",
        "getPositionColorTexShader",
        "getPositionTexColorShader",
    )
    private val FIXED_FUNCTION_NO_TEXTURE_SHADERS = setOf(
        "getPositionColorShader",
        "getPositionShader",
    )

    private val SRG_1182_FIELD_LIT_RE = Regex("""^f_\d+_$""")
    private val SRG_1182_METHOD_LIT_RE = Regex("""^m_\d+_$""")

    private val OVERLAY_ELEMENT_TO_1165 = mapOf(
        "VIGNETTE_ELEMENT" to "VIGNETTE",
        "HELMET_ELEMENT" to "HELMET",
        "PORTAL_ELEMENT" to "PORTAL",
        "HOTBAR_ELEMENT" to "HOTBAR",
        "CROSSHAIR_ELEMENT" to "CROSSHAIRS",
        "BOSS_HEALTH_ELEMENT" to "BOSSHEALTH",
        "PLAYER_HEALTH_ELEMENT" to "HEALTH",
        "ARMOR_LEVEL_ELEMENT" to "ARMOR",
        "FOOD_LEVEL_ELEMENT" to "FOOD",
        "MOUNT_HEALTH_ELEMENT" to "HEALTHMOUNT",
        "AIR_LEVEL_ELEMENT" to "AIR",
        "JUMP_BAR_ELEMENT" to "JUMPBAR",
        "EXPERIENCE_BAR_ELEMENT" to "EXPERIENCE",
        "HUD_TEXT_ELEMENT" to "TEXT",
        "FPS_GRAPH_ELEMENT" to "FPS_GRAPH",
        "POTION_ICONS_ELEMENT" to "POTION_ICONS",
        "SUBTITLES_ELEMENT" to "SUBTITLES",
        "CHAT_PANEL_ELEMENT" to "CHAT",
        "PLAYER_LIST_ELEMENT" to "PLAYER_LIST",
    )

    internal const val CHECK_RESULT = "net.minecraftforge.fml.VersionChecker\$CheckResult"
    internal val checkResultComponents = mapOf(
        "status" to "Lnet/minecraftforge/fml/VersionChecker\$Status;",
        "target" to "Lorg/apache/maven/artifact/versioning/ComparableVersion;",
        "changes" to "Ljava/util/Map;",
        "url" to "Ljava/lang/String;",
    )

    private val IMC_RECORD_TO_GETTER = mapOf(
        "messageSupplier" to "getMessageSupplier",
        "senderModId" to "getSenderModId",
        "modId" to "getModId",
        "method" to "getMethod",
    )

    internal val REMOVED_SEMANTIC_IMPORTS = setOf(
        "net.minecraftforge.fml.IExtensionPoint",
        "net.minecraftforge.fml.IExtensionPoint.DisplayTest",
        "net.minecraftforge.client.event.EntityRenderersEvent",
        "net.minecraftforge.client.event.EntityRenderersEvent.RegisterRenderers",
        "net.minecraft.client.renderer.entity.EntityRenderers",
        "net.minecraft.client.renderer.entity.EntityRendererProvider",
        "net.minecraft.client.renderer.entity.EntityRendererProvider.Context",
        "net.minecraft.client.renderer.blockentity.BlockEntityRenderers",
        "net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider",
        "net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider.Context",
        "net.minecraftforge.registries.GameData",
        "net.minecraft.core.MappedRegistry",
        "net.minecraft.world.entity.Entity.RemovalReason",
    )

    private val BLOCK_FLAG_RENAMES = mapOf(
        "UPDATE_NEIGHBORS" to "NOTIFY_NEIGHBORS",
        "UPDATE_CLIENTS" to "BLOCK_UPDATE",
        "UPDATE_INVISIBLE" to "NO_RERENDER",
        "UPDATE_IMMEDIATE" to "RERENDER_MAIN_THREAD",
        "UPDATE_KNOWN_SHAPE" to "UPDATE_NEIGHBORS",
        "UPDATE_SUPPRESS_DROPS" to "NO_NEIGHBOR_DROPS",
        "UPDATE_MOVE_BY_PISTON" to "IS_MOVING",
        "UPDATE_ALL" to "DEFAULT",
        "UPDATE_ALL_IMMEDIATE" to "DEFAULT_AND_RERENDER",
    )

    private val NBT_TAG_CONSTANTS = setOf(
        "TAG_END", "TAG_BYTE", "TAG_SHORT", "TAG_INT", "TAG_LONG",
        "TAG_FLOAT", "TAG_DOUBLE", "TAG_BYTE_ARRAY", "TAG_STRING",
        "TAG_LIST", "TAG_COMPOUND", "TAG_INT_ARRAY", "TAG_LONG_ARRAY",
        "TAG_ANY_NUMERIC",
    )

    private val LOGGING_IMP_RENAMES = mapOf(
        "com.mojang.logging.LogUtils" to "org.apache.logging.log4j.LogManager",
        "org.slf4j.Logger" to "org.apache.logging.log4j.Logger",
        "org.slf4j.LoggerFactory" to "org.apache.logging.log4j.LogManager",
    )

    /**
     * Phase 0 helper: identifies BlockEntity subclasses whose constructors end with `(..., BlockPos, BlockState)`
     * and only forward those trailing `pos` and `state` parameters verbatim to `super(...)` (or `this(...)`)
     * without reading them in the constructor body — supporting both direct `BlockEntity` subclasses,
     * 1.16.5 SDK 0-arg subclasses (e.g. `SignTileEntity`), and multi-level mod-defined `BlockEntity` hierarchies.
     * Returns a map of `classFqn -> set of original constructor arities` eligible to drop trailing `(BlockPos, BlockState)`.
     */
    fun findTrailingPosStateBlockEntities(
        units: List<CompilationUnit>,
        ancestorsOf: (String) -> List<String>,
        directSuperOf: (String) -> String?,
        mappings: Forge1182ToForge1165Mappings,
        targetIndex: Forge1182BackportSdkIndex,
        typeFqn: (CompilationUnit, ClassOrInterfaceDeclaration) -> String,
    ): Map<String, Set<Int>> {
        val candidates = LinkedHashMap<String, MutableSet<Int>>()
        var changed = true
        while (changed) {
            changed = false
            for (cu in units) {
                for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val fqn = typeFqn(cu, cls)
                    if ("net.minecraft.world.level.block.entity.BlockEntity" !in ancestorsOf(fqn)) continue
                    val directSuper = directSuperOf(fqn)
                    for (ctor in cls.constructors) {
                        val arity = ctor.parameters.size
                        if (candidates[fqn]?.contains(arity) == true) continue
                        if (isTrailingPosStateBlockEntityCtor(ctor, fqn, directSuper, candidates, mappings, targetIndex)) {
                            candidates.getOrPut(fqn) { LinkedHashSet() } += arity
                            changed = true
                        }
                    }
                }
            }
        }
        return candidates
    }

    internal fun isTrailingPosStateBlockEntityCtor(
        ctor: ConstructorDeclaration,
        selfFqn: String? = null,
        directSuper1182: String? = null,
        knownModCtors: Map<String, Set<Int>> = emptyMap(),
        mappings: Forge1182ToForge1165Mappings? = null,
        targetIndex: Forge1182BackportSdkIndex? = null,
    ): Boolean {
        val n = ctor.parameters.size
        if (n < 2) return false
        val pPosType = ctor.parameters[n - 2].typeAsString.substringAfterLast('.')
        val pStateType = ctor.parameters[n - 1].typeAsString.substringAfterLast('.')
        if (pPosType != "BlockPos" || pStateType != "BlockState") return false
        val pPosName = ctor.parameters[n - 2].nameAsString
        val pStateName = ctor.parameters[n - 1].nameAsString
        val stmts = ctor.body.statements
        val firstCall = stmts.firstOrNull() as? ExplicitConstructorInvocationStmt ?: return false
        val argCount = firstCall.arguments.size
        if (argCount < 2) return false
        if (firstCall.arguments[argCount - 2].toString() != pPosName ||
            firstCall.arguments[argCount - 1].toString() != pStateName
        ) {
            return false
        }
        val validChain = if (firstCall.isThis) {
            selfFqn != null && argCount in knownModCtors[selfFqn].orEmpty()
        } else {
            when {
                directSuper1182 == "net.minecraft.world.level.block.entity.BlockEntity" && argCount == 3 -> true
                directSuper1182 != null && argCount in knownModCtors[directSuper1182].orEmpty() -> true
                directSuper1182 != null && argCount == 2 && mappings != null && targetIndex != null -> {
                    val targetSuper = mappings.mapClassName(directSuper1182, targetIndex)
                    targetSuper != null && targetIndex.declaredMethods(targetSuper).any { it.name == "<init>" && it.arity == 0 }
                }
                else -> false
            }
        }
        if (!validChain) return false
        // Ensure pos and state are NOT referenced anywhere else in the super/this prefix args or constructor body
        for (i in 0 until argCount - 2) {
            val usedInArg = firstCall.arguments[i].findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
            if (pPosName in usedInArg || pStateName in usedInArg) return false
        }
        for (i in 1 until stmts.size) {
            val usedNames = stmts[i].findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
            if (pPosName in usedNames || pStateName in usedNames) return false
        }
        return true
    }

    /**
     * Runs semantic rewrites BEFORE import/type mutation (while 1.18.2 AST & symbol solver are intact).
     * Returns newly required 1.16.5 imports to be added after the main import rewrite step.
     */
    fun applyPreImportRewrites(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        ancestorsOf: (String) -> List<String>,
        directSuperOf: (String) -> String?,
        typeFqn: (CompilationUnit, ClassOrInterfaceDeclaration) -> String,
        trailingPosStateBlockEntities: Map<String, Set<Int>>,
        resolveOwner: (Expression) -> String?,
        resolveTypeFqn: (ClassOrInterfaceType?) -> String?,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ): Set<String> {
        val neededImports = LinkedHashSet<String>()

        rewriteLoggingCalls(cu, rel, simpleToOldFqn, changes)
        rewriteJetbrainsNullability(cu, rel, targetIndex, neededImports, changes)
        rewriteForgeLogMarkers(cu, rel, simpleToOldFqn, targetIndex, neededImports, changes)
        rewriteOverlayElements(cu, rel, simpleToOldFqn, targetIndex, resolveOwner, neededImports, changes, errors)
        rewriteSrgStringLiterals(cu, rel, sourceIndex, targetIndex, mappings, resolveTypeFqn, changes, errors)
        rewriteBlockAndNbtConstants(cu, rel, simpleToOldFqn, sourceIndex, targetIndex, resolveOwner, neededImports, changes, errors)
        rewriteCommonIdioms(cu, rel, simpleToOldFqn, sourceIndex, targetIndex, ancestorsOf, resolveOwner, neededImports, changes, errors)
        rewriteContainerAndRecipeBookBackports(cu, rel, simpleToOldFqn, sourceIndex, targetIndex, ancestorsOf, typeFqn, resolveOwner, resolveTypeFqn, neededImports, changes, errors)
        rewriteItemDurabilityBar(cu, rel, simpleToOldFqn, sourceIndex, targetIndex, ancestorsOf, typeFqn, resolveOwner, changes, errors)
        rewriteBlockEntityTypeValid(cu, rel, sourceIndex, targetIndex, resolveOwner, changes)
        rewriteEntityRemovalAndRenderers(cu, rel, simpleToOldFqn, sourceIndex, targetIndex, ancestorsOf, typeFqn, resolveOwner, neededImports, changes, errors)
        rewriteBlockEntityRenderers(cu, rel, simpleToOldFqn, sourceIndex, targetIndex, ancestorsOf, typeFqn, resolveOwner, resolveTypeFqn, neededImports, changes, errors)
        rewriteExtensionPointsAndImc(cu, rel, simpleToOldFqn, sourceIndex, targetIndex, resolveOwner, neededImports, changes, errors)
        rewriteRegistryUnfreezeAndKeys(cu, rel, simpleToOldFqn, sourceIndex, targetIndex, resolveOwner, changes)
        rewriteBlockFallOn(cu, rel, sourceIndex, targetIndex, ancestorsOf, directSuperOf, typeFqn, resolveOwner, resolveTypeFqn, changes, errors)
        rewriteScreenRenderComponentTooltip(cu, rel, sourceIndex, targetIndex, ancestorsOf, typeFqn, resolveOwner, changes, errors)
        rewriteBlockEntityMembers(cu, rel, simpleToOldFqn, targetIndex, mappings, ancestorsOf, directSuperOf, typeFqn, trailingPosStateBlockEntities, neededImports, changes, errors)
        rewriteJava8StdlibCalls(cu, rel, simpleToOldFqn, neededImports, changes)

        return neededImports
    }

    /**
     * Rewrites SLF4J / LogUtils imports to Log4j2 (called during import phase).
     */
    fun rewriteLoggingImport(fqn: String): String? = LOGGING_IMP_RENAMES[fqn]

    private fun rewriteLoggingCalls(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        changes: MutableList<Change>,
    ) {
        val hasLogUtils = simpleToOldFqn["LogUtils"] == "com.mojang.logging.LogUtils"
        val hasLoggerFactory = simpleToOldFqn["LoggerFactory"] == "org.slf4j.LoggerFactory"
        if (!hasLogUtils && !hasLoggerFactory) return
        for (mc in cu.findAll(MethodCallExpr::class.java)) {
            val scope = mc.scope.orElse(null) as? NameExpr ?: continue
            if (mc.nameAsString != "getLogger") continue
            val isLogUtils = hasLogUtils && scope.nameAsString == "LogUtils"
            val isLoggerFactory = hasLoggerFactory && scope.nameAsString == "LoggerFactory"
            if (isLogUtils || isLoggerFactory) {
                val line = mc.begin.map { it.line }.orElse(1)
                val oldScope = scope.nameAsString
                scope.setName("LogManager")
                changes += Change(
                    rel,
                    line,
                    "Backport $oldScope.getLogger() to Log4j2 LogManager.getLogger()",
                    "$oldScope.getLogger",
                    "LogManager.getLogger",
                    Confidence.HIGH,
                    RULE_LOGGING,
                )
            }
        }
    }

    private fun rewriteJetbrainsNullability(
        cu: CompilationUnit,
        rel: Path,
        targetIndex: Forge1182BackportSdkIndex,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
    ) {
        if (!targetIndex.has("javax.annotation.Nonnull")) return
        var hasJbNotNull = false
        var hasJavaxNonnull = false
        var hasJavaxNullable = false
        for (imp in cu.imports) {
            if (imp.isStatic || imp.isAsterisk) continue
            when (imp.nameAsString) {
                "javax.annotation.Nonnull" -> hasJavaxNonnull = true
                "javax.annotation.Nullable" -> hasJavaxNullable = true
            }
        }
        for (imp in cu.imports.toList()) {
            if (imp.isStatic || imp.isAsterisk) continue
            val line = imp.begin.map { it.line }.orElse(1)
            when (imp.nameAsString) {
                "org.jetbrains.annotations.NotNull" -> {
                    hasJbNotNull = true
                    if (hasJavaxNonnull) {
                        imp.remove()
                    } else {
                        imp.setName("javax.annotation.Nonnull")
                        hasJavaxNonnull = true
                    }
                    changes += Change(rel, line, "Backport org.jetbrains.annotations.NotNull to javax.annotation.Nonnull", "org.jetbrains.annotations.NotNull", "javax.annotation.Nonnull", Confidence.HIGH, RULE_JETBRAINS_NULLABILITY)
                }
                "org.jetbrains.annotations.Nullable" -> {
                    if (hasJavaxNullable) {
                        imp.remove()
                    } else {
                        imp.setName("javax.annotation.Nullable")
                        hasJavaxNullable = true
                    }
                    changes += Change(rel, line, "Backport org.jetbrains.annotations.Nullable to javax.annotation.Nullable", "org.jetbrains.annotations.Nullable", "javax.annotation.Nullable", Confidence.HIGH, RULE_JETBRAINS_NULLABILITY)
                }
            }
        }
        for (ann in cu.findAll(AnnotationExpr::class.java)) {
            val line = ann.begin.map { it.line }.orElse(1)
            val name = ann.nameAsString
            if ((hasJbNotNull && name == "NotNull") || name == "org.jetbrains.annotations.NotNull") {
                ann.setName(if (name.contains('.')) "javax.annotation.Nonnull" else "Nonnull")
                if (!hasJavaxNonnull && !name.contains('.')) neededImports += "javax.annotation.Nonnull"
                changes += Change(rel, line, "Backport @$name to @Nonnull", "@$name", "@Nonnull", Confidence.HIGH, RULE_JETBRAINS_NULLABILITY)
            } else if (name == "org.jetbrains.annotations.Nullable") {
                ann.setName("javax.annotation.Nullable")
                changes += Change(rel, line, "Backport @$name to @javax.annotation.Nullable", "@$name", "@javax.annotation.Nullable", Confidence.HIGH, RULE_JETBRAINS_NULLABILITY)
            }
        }
    }

    private fun rewriteForgeLogMarkers(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        targetIndex: Forge1182BackportSdkIndex,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
    ) {
        if (!targetIndex.has("org.apache.logging.log4j.MarkerManager")) return
        if (targetIndex.findField("net.minecraftforge.fml.Logging", "FORGEMOD") != null) return

        var staticForgemodImported = false
        for (imp in cu.imports.toList()) {
            if (imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraftforge.fml.Logging.FORGEMOD") {
                val line = imp.begin.map { it.line }.orElse(1)
                imp.remove()
                staticForgemodImported = true
                neededImports += "org.apache.logging.log4j.MarkerManager"
                changes += Change(rel, line, "Remove 1.18.2 static import net.minecraftforge.fml.Logging.FORGEMOD (replaced by MarkerManager.getMarker(\"FORGEMOD\"))", "net.minecraftforge.fml.Logging.FORGEMOD", "org.apache.logging.log4j.MarkerManager", Confidence.HIGH, RULE_FORGE_LOG_MARKER)
            }
        }

        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString != "FORGEMOD") continue
            val scopeStr = fa.scope.toString()
            val isLogging = scopeStr == "net.minecraftforge.fml.Logging" ||
                (scopeStr == "Logging" && simpleToOldFqn["Logging"] == "net.minecraftforge.fml.Logging")
            if (isLogging) {
                val line = fa.begin.map { it.line }.orElse(1)
                fa.replace(StaticJavaParser.parseExpression<Expression>("MarkerManager.getMarker(\"FORGEMOD\")"))
                neededImports += "org.apache.logging.log4j.MarkerManager"
                changes += Change(rel, line, "Backport Logging.FORGEMOD to MarkerManager.getMarker(\"FORGEMOD\")", "$scopeStr.FORGEMOD", "MarkerManager.getMarker(\"FORGEMOD\")", Confidence.HIGH, RULE_FORGE_LOG_MARKER)
            }
        }

        if (staticForgemodImported) {
            for (ne in cu.findAll(NameExpr::class.java).toList()) {
                if (ne.findCompilationUnit().isEmpty || ne.nameAsString != "FORGEMOD") continue
                val parent = ne.parentNode.orElse(null)
                if (parent is FieldAccessExpr && parent.nameAsString == "FORGEMOD" && parent.scope !== ne) continue
                val enclMethod = ne.findAncestor(MethodDeclaration::class.java).orElse(null)
                val shadowedLocal = enclMethod != null && (
                    enclMethod.parameters.any { it.nameAsString == "FORGEMOD" } ||
                        enclMethod.findAll(VariableDeclarator::class.java).any { it.nameAsString == "FORGEMOD" }
                    )
                val enclClass = ne.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val shadowedField = enclClass != null && enclClass.fields.any { f -> f.variables.any { it.nameAsString == "FORGEMOD" } }
                if (!shadowedLocal && !shadowedField) {
                    val line = ne.begin.map { it.line }.orElse(1)
                    ne.replace(StaticJavaParser.parseExpression<Expression>("MarkerManager.getMarker(\"FORGEMOD\")"))
                    changes += Change(rel, line, "Backport static FORGEMOD to MarkerManager.getMarker(\"FORGEMOD\")", "FORGEMOD", "MarkerManager.getMarker(\"FORGEMOD\")", Confidence.HIGH, RULE_FORGE_LOG_MARKER)
                }
            }
        }
    }

    private fun rewriteOverlayElements(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        targetIndex: Forge1182BackportSdkIndex,
        resolveOwner: (Expression) -> String?,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        val elemTypeCls = "net.minecraftforge.client.event.RenderGameOverlayEvent\$ElementType"
        if (!targetIndex.has(elemTypeCls)) return

        val staticElementImports = LinkedHashSet<String>()
        for (imp in cu.imports.toList()) {
            if (!imp.isStatic || imp.isAsterisk) continue
            val impName = imp.nameAsString
            if (!impName.startsWith("net.minecraftforge.client.gui.ForgeIngameGui.")) continue
            val fieldName = impName.substringAfterLast('.')
            if (!fieldName.endsWith("_ELEMENT")) continue
            val line = imp.begin.map { it.line }.orElse(1)
            val mapped = OVERLAY_ELEMENT_TO_1165[fieldName]
            if (mapped == null || targetIndex.findField(elemTypeCls, mapped) == null) {
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] ForgeIngameGui.$fieldName has no 1-to-1 RenderGameOverlayEvent.ElementType equivalent in Forge 1.16.5"
                continue
            }
            imp.remove()
            staticElementImports += fieldName
            neededImports += "net.minecraftforge.client.event.RenderGameOverlayEvent"
            changes += Change(
                rel,
                line,
                "Remove static import ForgeIngameGui.$fieldName (replaced by RenderGameOverlayEvent.ElementType.$mapped)",
                impName,
                "RenderGameOverlayEvent.ElementType.$mapped",
                Confidence.HIGH,
                RULE_OVERLAY_ELEMENT,
            )
        }

        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val fieldName = fa.nameAsString
            if (!fieldName.endsWith("_ELEMENT")) continue
            val scopeStr = fa.scope.toString()
            val owner = resolveOwner(fa.scope)
            val isForgeIngameGui = owner == "net.minecraftforge.client.gui.ForgeIngameGui" ||
                scopeStr == "net.minecraftforge.client.gui.ForgeIngameGui" ||
                (scopeStr == "ForgeIngameGui" && simpleToOldFqn["ForgeIngameGui"] == "net.minecraftforge.client.gui.ForgeIngameGui")
            if (!isForgeIngameGui) continue
            val line = fa.begin.map { it.line }.orElse(1)
            val mapped = OVERLAY_ELEMENT_TO_1165[fieldName]
            if (mapped == null || targetIndex.findField(elemTypeCls, mapped) == null) {
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] ForgeIngameGui.$fieldName has no 1-to-1 RenderGameOverlayEvent.ElementType equivalent in Forge 1.16.5"
                continue
            }
            fa.replace(StaticJavaParser.parseExpression<Expression>("RenderGameOverlayEvent.ElementType.$mapped"))
            neededImports += "net.minecraftforge.client.event.RenderGameOverlayEvent"
            changes += Change(
                rel,
                line,
                "Backport ForgeIngameGui.$fieldName to RenderGameOverlayEvent.ElementType.$mapped",
                "$scopeStr.$fieldName",
                "RenderGameOverlayEvent.ElementType.$mapped",
                Confidence.HIGH,
                RULE_OVERLAY_ELEMENT,
            )
        }

        if (staticElementImports.isNotEmpty()) {
            for (ne in cu.findAll(NameExpr::class.java).toList()) {
                if (ne.findCompilationUnit().isEmpty) continue
                val fieldName = ne.nameAsString
                if (fieldName !in staticElementImports) continue
                val parent = ne.parentNode.orElse(null)
                if (parent is FieldAccessExpr && parent.nameAsString == fieldName && parent.scope !== ne) continue
                val enclMethod = ne.findAncestor(MethodDeclaration::class.java).orElse(null)
                val shadowedLocal = enclMethod != null && (
                    enclMethod.parameters.any { it.nameAsString == fieldName } ||
                        enclMethod.findAll(VariableDeclarator::class.java).any { it.nameAsString == fieldName }
                    )
                val enclClass = ne.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val shadowedField = enclClass != null && enclClass.fields.any { f -> f.variables.any { it.nameAsString == fieldName } }
                if (!shadowedLocal && !shadowedField) {
                    val mapped = OVERLAY_ELEMENT_TO_1165.getValue(fieldName)
                    val line = ne.begin.map { it.line }.orElse(1)
                    ne.replace(StaticJavaParser.parseExpression<Expression>("RenderGameOverlayEvent.ElementType.$mapped"))
                    changes += Change(
                        rel,
                        line,
                        "Backport static ForgeIngameGui.$fieldName to RenderGameOverlayEvent.ElementType.$mapped",
                        fieldName,
                        "RenderGameOverlayEvent.ElementType.$mapped",
                        Confidence.HIGH,
                        RULE_OVERLAY_ELEMENT,
                    )
                }
            }
        }
    }

    private fun rewriteSrgStringLiterals(
        cu: CompilationUnit,
        rel: Path,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        resolveTypeFqn: (ClassOrInterfaceType?) -> String?,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        for (lit in cu.findAll(StringLiteralExpr::class.java)) {
            val raw = lit.value
            val isField = SRG_1182_FIELD_LIT_RE.matches(raw)
            val isMethod = !isField && SRG_1182_METHOD_LIT_RE.matches(raw)
            if (!isField && !isMethod) continue
            val line = lit.begin.map { it.line }.orElse(1)

            // Infer optional owner hint from an enclosing call's ClassExpr receiver or argument (e.g. LivingEntity.class.getDeclaredField("f_20962_") or findField(FoodData.class, "f_38698_"))
            val ownerHint: String? = lit.findAncestor(MethodCallExpr::class.java).orElse(null)?.let { mc ->
                val classExpr = (mc.scope.orElse(null) as? ClassExpr)
                    ?: mc.arguments.filterIsInstance<ClassExpr>().firstOrNull()
                resolveTypeFqn(classExpr?.type as? ClassOrInterfaceType)
            }
            val lookup = if (isField) {
                mappings.lookupSrgField(raw, ownerHint, sourceIndex)
            } else {
                mappings.lookupSrgMethod(raw, ownerHint, null, sourceIndex)
            }
            when (lookup.status) {
                Forge1182ToForge1165Mappings.SrgLookupStatus.AMBIGUOUS -> {
                    errors += "$rel:$line: [AMBIGUOUS_TARGET] 1.18.2 SRG identifier '$raw' has ambiguous 1.16.5 SRG targets: ${lookup.candidates}"
                }
                Forge1182ToForge1165Mappings.SrgLookupStatus.MISSING -> {
                    errors += "$rel:$line: [MISSING_TARGET_SDK] 1.18.2 SRG identifier '$raw' has no verified 1.16.5 SRG mapping"
                }
                Forge1182ToForge1165Mappings.SrgLookupStatus.FOUND -> {
                    val entry = lookup.entry!!
                    val tgtOwner = mappings.mapClassName(entry.owner1182, targetIndex, dotInner = false)
                        ?: entry.owner1182.takeIf { targetIndex.has(it) }
                    val mcpCand = entry.mcp1165.ifEmpty { entry.mojName }
                    val verified = tgtOwner != null && if (isField) {
                        targetIndex.findField(tgtOwner, mcpCand) != null || targetIndex.findField(tgtOwner, entry.srg1165) != null
                    } else {
                        targetIndex.findMethodsByName(tgtOwner, mcpCand).isNotEmpty() || targetIndex.findMethodsByName(tgtOwner, entry.srg1165).isNotEmpty()
                    }
                    if (!verified) {
                        errors += "$rel:$line: [MISSING_TARGET_SDK] 1.18.2 SRG identifier '$raw' mapped to '${entry.srg1165}' is missing on 1.16.5 target '${tgtOwner ?: entry.owner1182}'"
                        continue
                    }
                    lit.setString(entry.srg1165)
                    changes += Change(
                        rel,
                        line,
                        "Backport 1.18.2 SRG reflection literal '$raw' -> '${entry.srg1165}' (${entry.owner1182}#${entry.mojName})",
                        raw,
                        entry.srg1165,
                        Confidence.HIGH,
                        RULE_SRG_REFLECTION,
                    )
                }
            }
        }

        // Also backport Mojmap field/method reflection literals in `<McClass>.class.getDeclaredField("MOJ_NAME")` / `getField` / `getDeclaredMethod` / `getMethod`
        for (mc in cu.findAll(MethodCallExpr::class.java)) {
            val callName = mc.nameAsString
            if (callName !in setOf("getDeclaredField", "getField", "getDeclaredMethod", "getMethod")) continue
            if (mc.arguments.isEmpty()) continue
            val classExpr = mc.scope.orElse(null) as? ClassExpr ?: continue
            val owner1182 = resolveTypeFqn(classExpr.type as? ClassOrInterfaceType) ?: continue
            val ownerBin = sourceIndex.resolveBinaryName(owner1182) ?: continue
            val lit = mc.arguments[0] as? StringLiteralExpr ?: continue
            val raw = lit.value
            if (raw.isEmpty() || SRG_1182_FIELD_LIT_RE.matches(raw) || SRG_1182_METHOD_LIT_RE.matches(raw)) continue
            val line = lit.begin.map { it.line }.orElse(1)

            if (callName == "getDeclaredField" || callName == "getField") {
                if (mc.arguments.size != 1) continue
                if (sourceIndex.findField(ownerBin, raw) == null) continue
                val excl = mappings.fieldExclusion(ownerBin, raw)
                if (excl != null) {
                    errors += "$rel:$line: [AMBIGUOUS_TARGET] reflection field '$ownerBin#$raw' has ambiguous 1.16.5 target (${excl.candidates})"
                    continue
                }
                val mapped = mappings.mapField(ownerBin, raw, sourceIndex, targetIndex)
                if (mapped != null && mapped != raw) {
                    lit.setString(mapped)
                    changes += Change(
                        rel,
                        line,
                        "Backport 1.18.2 Mojmap reflection field literal '$ownerBin#$raw' -> '$mapped'",
                        raw,
                        mapped,
                        Confidence.HIGH,
                        RULE_SRG_REFLECTION,
                    )
                }
            } else {
                if (sourceIndex.findMethodsByName(ownerBin, raw).isEmpty()) continue
                val trailingArgs = mc.arguments.drop(1)
                val paramHints = if (trailingArgs.all { it is ClassExpr }) {
                    trailingArgs.map { arg ->
                        val t = (arg as ClassExpr).type
                        when (t) {
                            is PrimitiveType -> t.asString()
                            is ClassOrInterfaceType -> resolveTypeFqn(t) ?: t.nameAsString
                            else -> null
                        }
                    }
                } else {
                    null
                }
                val mapped = if (paramHints != null) {
                    mappings.mapMethodByArity(ownerBin, raw, trailingArgs.size, sourceIndex, targetIndex, paramHints)
                } else {
                    mappings.mapMethodAnyArity(ownerBin, raw, sourceIndex, targetIndex)
                }
                if (mapped != null && mapped != raw) {
                    lit.setString(mapped)
                    changes += Change(
                        rel,
                        line,
                        "Backport 1.18.2 Mojmap reflection method literal '$ownerBin#$raw' -> '$mapped'",
                        raw,
                        mapped,
                        Confidence.HIGH,
                        RULE_SRG_REFLECTION,
                    )
                }
            }
        }
    }

    private fun rewriteContainerAndRecipeBookBackports(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        ancestorsOf: (String) -> List<String>,
        typeFqn: (CompilationUnit, ClassOrInterfaceDeclaration) -> String,
        resolveOwner: (Expression) -> String?,
        resolveTypeFqn: (ClassOrInterfaceType?) -> String?,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        // 1. LivingEntity.getEquipmentSlotForItem(stack) / Mob.getEquipmentSlotForItem(stack) -> MobEntity.getSlotForItemStack(stack)
        if (targetIndex.findMethodByArity("net.minecraft.entity.MobEntity", "getSlotForItemStack", 1).isNotEmpty()) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "getEquipmentSlotForItem" || mc.arguments.size != 1) continue
                val scope = mc.scope.orElse(null) ?: continue
                val owner = resolveOwner(scope)
                val isLivingOrMob = owner == "net.minecraft.world.entity.LivingEntity" ||
                    owner == "net.minecraft.world.entity.Mob" ||
                    ((scope as? NameExpr)?.nameAsString == "LivingEntity" && simpleToOldFqn["LivingEntity"] == "net.minecraft.world.entity.LivingEntity") ||
                    ((scope as? NameExpr)?.nameAsString == "Mob" && simpleToOldFqn["Mob"] == "net.minecraft.world.entity.Mob")
                if (!isLivingOrMob) continue
                val line = mc.begin.map { it.line }.orElse(1)
                val arg = mc.arguments[0].clone()
                mc.replace(MethodCallExpr(NameExpr("MobEntity"), "getSlotForItemStack", NodeList.nodeList(arg)))
                neededImports += "net.minecraft.entity.MobEntity"
                changes += Change(rel, line, "Backport ${scope}.getEquipmentSlotForItem(...) to MobEntity.getSlotForItemStack(...)", "${scope}.getEquipmentSlotForItem(...)", "MobEntity.getSlotForItemStack(...)", Confidence.HIGH, RULE_CONTAINER_BACKPORT)
            }
        }

        // 2. AbstractContainerMenu#clearContainer(player, container) -> Container#clearContainer(player, player.world, container)
        val hasClearContainer3 = targetIndex.findMethodByArity("net.minecraft.inventory.container.Container", "clearContainer", 3).isNotEmpty()
        val hasEntityWorld = targetIndex.findField("net.minecraft.entity.Entity", "world") != null
        if (hasClearContainer3 && hasEntityWorld) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "clearContainer" || mc.arguments.size != 2) continue
                val scope = mc.scope.orElse(null)
                val isContainerMenu = if (scope != null) {
                    val owner = resolveOwner(scope)
                    owner != null && (
                        owner == "net.minecraft.world.inventory.AbstractContainerMenu" ||
                            "net.minecraft.world.inventory.AbstractContainerMenu" in ancestorsOf(owner) ||
                            sourceIndex.isSubtype(owner, "net.minecraft.world.inventory.AbstractContainerMenu")
                        )
                } else {
                    val encl = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    encl != null && "net.minecraft.world.inventory.AbstractContainerMenu" in ancestorsOf(typeFqn(cu, encl))
                }
                if (!isContainerMenu) continue
                val line = mc.begin.map { it.line }.orElse(1)
                val playerArg = mc.arguments[0]
                if (!isSideEffectFreeRef(playerArg)) {
                    errors += "$rel:$line: [EVALUATION_ORDER_UNSAFE] clearContainer player argument '$playerArg' may have side effects; cannot safely pass '$playerArg.world' in 1.16.5"
                    continue
                }
                mc.arguments.add(1, FieldAccessExpr(playerArg.clone(), "world"))
                changes += Change(rel, line, "Backport AbstractContainerMenu#clearContainer(player, container) to 1.16.5 Container#clearContainer(player, player.world, container)", "clearContainer(player, container)", "clearContainer(player, player.world, container)", Confidence.HIGH, RULE_CONTAINER_BACKPORT)
            }
        }

        // 3. new ClientboundContainerSetSlotPacket(windowId, stateId, slot, stack) -> new SSetSlotPacket(windowId, slot, stack)
        val hasSetSlot3 = targetIndex.declaredMethods("net.minecraft.network.play.server.SSetSlotPacket").any { it.name == "<init>" && it.arity == 3 }
        val hasSetSlot4 = targetIndex.declaredMethods("net.minecraft.network.play.server.SSetSlotPacket").any { it.name == "<init>" && it.arity == 4 }
        if (hasSetSlot3 && !hasSetSlot4) {
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.arguments.size != 4) continue
                val fqn = resolveTypeFqn(oce.type) ?: continue
                if (fqn != "net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket") continue
                val line = oce.begin.map { it.line }.orElse(1)
                val stateIdArg = oce.arguments[1]
                val stateIdCall = stateIdArg as? MethodCallExpr
                val isStateIdGetter = stateIdCall != null && stateIdCall.arguments.isEmpty() &&
                    (stateIdCall.nameAsString == "incrementStateId" || stateIdCall.nameAsString == "getStateId")
                val isPureStateId = (isStateIdGetter && stateIdCall!!.scope.map(::isSideEffectFreeRef).orElse(true)) ||
                    (stateIdArg is IntegerLiteralExpr && stateIdArg.value == "0")
                if (!isPureStateId) {
                    val tag = if (isStateIdGetter) "[EVALUATION_ORDER_UNSAFE]" else "[NON_LOSSLESS_FEATURE]"
                    errors += "$rel:$line: $tag 4-arg ClientboundContainerSetSlotPacket stateId argument '$stateIdArg' cannot be losslessly dropped for 1.16.5 SSetSlotPacket"
                    continue
                }
                oce.arguments.removeAt(1)
                changes += Change(rel, line, "Backport 4-arg ClientboundContainerSetSlotPacket(..., $stateIdArg, ...) to 3-arg 1.16.5 SSetSlotPacket", "new ClientboundContainerSetSlotPacket(id, $stateIdArg, slot, stack)", "new SSetSlotPacket(id, slot, stack)", Confidence.HIGH, RULE_CONTAINER_BACKPORT)
            }
        }

        // 4. RecipeBookMenu#shouldMoveToInventory(int slotIndex) (added in 1.17; 1.16.5 ServerRecipePlacer implicitly skips getOutputSlot())
        if (targetIndex.has("net.minecraft.inventory.container.RecipeBookContainer") &&
            targetIndex.findMethodByArity("net.minecraft.inventory.container.RecipeBookContainer", "shouldMoveToInventory", 1).isEmpty()
        ) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val fqn = typeFqn(cu, cls)
                if ("net.minecraft.world.inventory.RecipeBookMenu" !in ancestorsOf(fqn)) continue
                for (md in cls.methods) {
                    if (md.nameAsString != "shouldMoveToInventory" || md.parameters.size != 1) continue
                    val overrideAnn = md.annotations.firstOrNull { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" } ?: continue
                    val line = md.begin.map { it.line }.orElse(1)
                    val paramName = md.parameters[0].nameAsString
                    val singleRet = md.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt
                    val bin = singleRet?.expression?.orElse(null) as? BinaryExpr
                    val isVanillaDefault = bin != null && bin.operator == BinaryExpr.Operator.NOT_EQUALS && (
                        (bin.left.toString() == paramName && bin.right.toString() in setOf("getResultSlotIndex()", "this.getResultSlotIndex()", "getOutputSlot()", "this.getOutputSlot()")) ||
                            (bin.right.toString() == paramName && bin.left.toString() in setOf("getResultSlotIndex()", "this.getResultSlotIndex()", "getOutputSlot()", "this.getOutputSlot()"))
                        )
                    if (isVanillaDefault) {
                        overrideAnn.remove()
                        changes += Change(rel, line, "Remove @Override from vanilla-default RecipeBookMenu#shouldMoveToInventory(int) (implicit in 1.16.5 RecipeBookContainer)", "@Override shouldMoveToInventory", "shouldMoveToInventory", Confidence.HIGH, RULE_CONTAINER_BACKPORT)
                    } else {
                        errors += "$rel:$line: [NON_LOSSLESS_FEATURE] custom RecipeBookMenu#shouldMoveToInventory(int) predicate has no 1.16.5 RecipeBookContainer equivalent"
                    }
                }
            }
        }

        // 5. RecipeBookComponent#updateScreenPosition(width, imageWidth) -> RecipeBookGui#updateScreenPosition(widthTooNarrow, width, xSize)
        val hasUpdatePos3 = targetIndex.findMethodByArity("net.minecraft.client.gui.recipebook.RecipeBookGui", "updateScreenPosition", 3).isNotEmpty()
        val hasUpdatePos2 = targetIndex.findMethodByArity("net.minecraft.client.gui.recipebook.RecipeBookGui", "updateScreenPosition", 2).isNotEmpty()
        if (hasUpdatePos3 && !hasUpdatePos2) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "updateScreenPosition" || mc.arguments.size != 2) continue
                val scope = mc.scope.orElse(null) ?: continue
                val owner = resolveOwner(scope)
                val isRecipeBook = owner != null && (
                    owner == "net.minecraft.client.gui.screens.recipebook.RecipeBookComponent" ||
                        "net.minecraft.client.gui.screens.recipebook.RecipeBookComponent" in ancestorsOf(owner) ||
                        sourceIndex.isSubtype(owner, "net.minecraft.client.gui.screens.recipebook.RecipeBookComponent")
                    )
                if (!isRecipeBook) continue
                val line = mc.begin.map { it.line }.orElse(1)
                val enclCls = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val scopeText = scope.toString()
                val enclFieldNames = enclCls?.fields?.flatMap { fd -> fd.variables.map { it.nameAsString } }?.toSet().orEmpty()
                val narrowExpr = enclCls?.findAll(MethodCallExpr::class.java)?.firstOrNull { initCall ->
                    initCall.nameAsString == "init" &&
                        initCall.arguments.size == 5 &&
                        initCall.scope.map { it.toString() == scopeText }.orElse(false)
                }?.arguments?.get(3)?.takeIf { expr ->
                    expr is BooleanLiteralExpr ||
                        (expr is NameExpr && expr.nameAsString in enclFieldNames) ||
                        (expr is FieldAccessExpr && expr.scope is ThisExpr && expr.nameAsString in enclFieldNames)
                }
                if (narrowExpr == null) {
                    errors += "$rel:$line: [NON_LOSSLESS_FEATURE] RecipeBookComponent#updateScreenPosition(width, imageWidth) requires 'widthTooNarrow' boolean in 1.16.5 RecipeBookGui, not provably available from a matching init(..., widthTooNarrow, ...) call"
                    continue
                }
                mc.arguments.add(0, narrowExpr.clone())
                changes += Change(rel, line, "Backport RecipeBookComponent#updateScreenPosition(width, imageWidth) to 1.16.5 RecipeBookGui#updateScreenPosition($narrowExpr, width, imageWidth)", "updateScreenPosition(width, imageWidth)", "updateScreenPosition($narrowExpr, width, imageWidth)", Confidence.HIGH, RULE_CONTAINER_BACKPORT)
            }
        }
    }

    private fun rewriteItemDurabilityBar(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        ancestorsOf: (String) -> List<String>,
        typeFqn: (CompilationUnit, ClassOrInterfaceDeclaration) -> String,
        resolveOwner: (Expression) -> String?,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        val hasShowBar = targetIndex.findMethodByArity("net.minecraft.item.Item", "showDurabilityBar", 1).isNotEmpty() ||
            targetIndex.findMethodByArity("net.minecraftforge.common.extensions.IForgeItem", "showDurabilityBar", 1).isNotEmpty()
        val hasDurDisplay = targetIndex.findMethodByArity("net.minecraft.item.Item", "getDurabilityForDisplay", 1).isNotEmpty() ||
            targetIndex.findMethodByArity("net.minecraftforge.common.extensions.IForgeItem", "getDurabilityForDisplay", 1).isNotEmpty()
        val hasRgbDisplay = targetIndex.findMethodByArity("net.minecraft.item.Item", "getRGBDurabilityForDisplay", 1).isNotEmpty() ||
            targetIndex.findMethodByArity("net.minecraftforge.common.extensions.IForgeItem", "getRGBDurabilityForDisplay", 1).isNotEmpty()
        if (!hasShowBar && !hasDurDisplay && !hasRgbDisplay) return

        // Item.MAX_BAR_WIDTH -> 13 (1.18.2 constant value)
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString != "MAX_BAR_WIDTH") continue
            val owner = resolveOwner(fa.scope)
            val isItem = owner == "net.minecraft.world.item.Item" ||
                (owner != null && sourceIndex.isSubtype(owner, "net.minecraft.world.item.Item")) ||
                ((fa.scope as? NameExpr)?.nameAsString == "Item" && simpleToOldFqn["Item"] == "net.minecraft.world.item.Item")
            if (isItem) {
                val line = fa.begin.map { it.line }.orElse(1)
                fa.replace(IntegerLiteralExpr("13"))
                changes += Change(rel, line, "Backport Item.MAX_BAR_WIDTH constant to 13", "${fa.scope}.MAX_BAR_WIDTH", "13", Confidence.HIGH, RULE_ITEM_DURABILITY_BAR)
            }
        }

        // Item subclass overrides & unqualified MAX_BAR_WIDTH
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if ("net.minecraft.world.item.Item" !in ancestorsOf(typeFqn(cu, cls))) continue
            val hasOwnMaxBarField = cls.fields.any { f -> f.variables.any { it.nameAsString == "MAX_BAR_WIDTH" } }
            if (!hasOwnMaxBarField) {
                for (ne in cls.findAll(NameExpr::class.java).toList()) {
                    if (ne.nameAsString != "MAX_BAR_WIDTH") continue
                    val parent = ne.parentNode.orElse(null)
                    if (parent is FieldAccessExpr && parent.nameAsString == "MAX_BAR_WIDTH" && parent.scope !== ne) continue
                    val md = ne.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val shadowed = md != null && (
                        md.parameters.any { it.nameAsString == "MAX_BAR_WIDTH" } ||
                            md.findAll(VariableDeclarator::class.java).any { it.nameAsString == "MAX_BAR_WIDTH" }
                        )
                    if (!shadowed) {
                        val line = ne.begin.map { it.line }.orElse(1)
                        ne.replace(IntegerLiteralExpr("13"))
                        changes += Change(rel, line, "Backport inherited Item.MAX_BAR_WIDTH constant to 13", "MAX_BAR_WIDTH", "13", Confidence.HIGH, RULE_ITEM_DURABILITY_BAR)
                    }
                }
            }

            val methodsToAdd = mutableListOf<MethodDeclaration>()
            for (md in cls.methods.toList()) {
                if (md.isStatic || md.parameters.size != 1) continue
                val pType = md.parameters[0].typeAsString.substringAfterLast('.')
                if (pType != "ItemStack") continue
                val line = md.begin.map { it.line }.orElse(1)
                when (md.nameAsString) {
                    "isBarVisible" -> if (hasShowBar && md.type.asString() == "boolean") {
                        md.setName("showDurabilityBar")
                        md.body.ifPresent { body ->
                            for (sc in body.findAll(MethodCallExpr::class.java)) {
                                if (sc.nameAsString == "isBarVisible" && sc.scope.orElse(null) is SuperExpr && sc.arguments.size == 1) {
                                    sc.setName("showDurabilityBar")
                                }
                            }
                        }
                        changes += Change(rel, line, "Backport Item#isBarVisible(ItemStack) to IForgeItem#showDurabilityBar(ItemStack)", "isBarVisible", "showDurabilityBar", Confidence.HIGH, RULE_ITEM_DURABILITY_BAR)
                    }
                    "getBarColor" -> if (hasRgbDisplay && md.type.asString() == "int") {
                        md.setName("getRGBDurabilityForDisplay")
                        md.body.ifPresent { body ->
                            for (sc in body.findAll(MethodCallExpr::class.java)) {
                                if (sc.nameAsString == "getBarColor" && sc.scope.orElse(null) is SuperExpr && sc.arguments.size == 1) {
                                    sc.setName("getRGBDurabilityForDisplay")
                                }
                            }
                        }
                        changes += Change(rel, line, "Backport Item#getBarColor(ItemStack) to IForgeItem#getRGBDurabilityForDisplay(ItemStack)", "getBarColor", "getRGBDurabilityForDisplay", Confidence.HIGH, RULE_ITEM_DURABILITY_BAR)
                    }
                    "getBarWidth" -> if (hasDurDisplay && md.type.asString() == "int") {
                        if (cls.methods.any { it.nameAsString == "getDurabilityForDisplay" && it.parameters.size == 1 }) {
                            errors += "$rel:$line: [NON_LOSSLESS_FEATURE] Item subclass already declares getDurabilityForDisplay(ItemStack); cannot also backport getBarWidth(ItemStack)"
                            continue
                        }
                        var helperName = "mpGetBarWidth1182"
                        var idx = 1
                        while (cls.methods.any { it.nameAsString == helperName }) {
                            helperName = "mpGetBarWidth1182_${idx++}"
                        }
                        md.setName(helperName)
                        md.annotations.removeIf { it.nameAsString == "Override" }
                        md.body.ifPresent { body ->
                            for (sc in body.findAll(MethodCallExpr::class.java).toList()) {
                                if (sc.nameAsString == "getBarWidth" && sc.scope.orElse(null) is SuperExpr && sc.arguments.size == 1) {
                                    val arg = sc.arguments[0].clone()
                                    sc.replace(StaticJavaParser.parseExpression<Expression>("(int) Math.round(13.0D * (1.0D - super.getDurabilityForDisplay($arg)))"))
                                }
                            }
                        }
                        val paramName = md.parameters[0].nameAsString
                        val wrapper = MethodDeclaration(
                            NodeList.nodeList(Modifier.publicModifier()),
                            PrimitiveType.doubleType(),
                            "getDurabilityForDisplay",
                        )
                        wrapper.addMarkerAnnotation("Override")
                        wrapper.addParameter(md.parameters[0].clone())
                        wrapper.setBody(
                            BlockStmt(
                                NodeList.nodeList(
                                    ReturnStmt(
                                        StaticJavaParser.parseExpression<Expression>("1.0D - (this.$helperName($paramName) / 13.0D)"),
                                    ),
                                ),
                            ),
                        )
                        methodsToAdd += wrapper
                        changes += Change(rel, line, "Backport Item#getBarWidth(ItemStack) to IForgeItem#getDurabilityForDisplay(ItemStack)", "getBarWidth", "getDurabilityForDisplay", Confidence.HIGH, RULE_ITEM_DURABILITY_BAR)
                    }
                }
            }
            for (w in methodsToAdd) cls.addMember(w)
        }

        // Qualified call sites on Item receivers
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.arguments.size != 1) continue
            val name = mc.nameAsString
            if (name != "isBarVisible" && name != "getBarColor" && name != "getBarWidth") continue
            val scope = mc.scope.orElse(null) ?: continue
            if (scope is SuperExpr) continue
            val owner = resolveOwner(scope) ?: continue
            if (owner != "net.minecraft.world.item.Item" && !sourceIndex.isSubtype(owner, "net.minecraft.world.item.Item")) continue
            val line = mc.begin.map { it.line }.orElse(1)
            when (name) {
                "isBarVisible" -> if (hasShowBar) {
                    mc.setName("showDurabilityBar")
                    changes += Change(rel, line, "Backport Item#isBarVisible call to IForgeItem#showDurabilityBar", "isBarVisible", "showDurabilityBar", Confidence.HIGH, RULE_ITEM_DURABILITY_BAR)
                }
                "getBarColor" -> if (hasRgbDisplay) {
                    mc.setName("getRGBDurabilityForDisplay")
                    changes += Change(rel, line, "Backport Item#getBarColor call to IForgeItem#getRGBDurabilityForDisplay", "getBarColor", "getRGBDurabilityForDisplay", Confidence.HIGH, RULE_ITEM_DURABILITY_BAR)
                }
                "getBarWidth" -> if (hasDurDisplay) {
                    val arg = mc.arguments[0].clone()
                    mc.replace(StaticJavaParser.parseExpression<Expression>("(int) Math.round(13.0D * (1.0D - ${scope}.getDurabilityForDisplay($arg)))"))
                    changes += Change(rel, line, "Backport Item#getBarWidth call to 1.16.5 getDurabilityForDisplay pixel width", "getBarWidth", "getDurabilityForDisplay", Confidence.HIGH, RULE_ITEM_DURABILITY_BAR)
                }
            }
        }
    }

    private fun rewriteBlockEntityTypeValid(
        cu: CompilationUnit,
        rel: Path,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        resolveOwner: (Expression) -> String?,
        changes: MutableList<Change>,
    ) {
        val hasIsValidBlock = targetIndex.findMethodByArity("net.minecraft.tileentity.TileEntityType", "isValidBlock", 1)
            .any { it.desc == "(Lnet/minecraft/block/Block;)Z" }
        if (!hasIsValidBlock) return
        for (mc in cu.findAll(MethodCallExpr::class.java)) {
            if (mc.nameAsString != "isValid" || mc.arguments.size != 1) continue
            val scope = mc.scope.orElse(null) ?: continue
            val owner = resolveOwner(scope) ?: continue
            if (owner != "net.minecraft.world.level.block.entity.BlockEntityType" &&
                !sourceIndex.isSubtype(owner, "net.minecraft.world.level.block.entity.BlockEntityType")
            ) {
                continue
            }
            val line = mc.begin.map { it.line }.orElse(1)
            val arg = mc.arguments[0]
            val argScope: Expression = if (arg is NameExpr || arg is FieldAccessExpr || arg is MethodCallExpr || arg is EnclosedExpr) {
                arg.clone()
            } else {
                EnclosedExpr(arg.clone())
            }
            mc.setName("isValidBlock")
            mc.setArgument(0, MethodCallExpr(argScope, "getBlock"))
            changes += Change(rel, line, "Backport BlockEntityType#isValid(BlockState) to TileEntityType#isValidBlock(Block)", "isValid(state)", "isValidBlock(state.getBlock())", Confidence.HIGH, RULE_BLOCK_ENTITY_VALID)
        }
    }

    private fun rewriteBlockAndNbtConstants(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        resolveOwner: (Expression) -> String?,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        val hasConstantsBlockFlags = targetIndex.has("net.minecraftforge.common.util.Constants\$BlockFlags")
        val hasConstantsNbt = targetIndex.has("net.minecraftforge.common.util.Constants\$NBT")

        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val fieldName = fa.nameAsString
            val line = fa.begin.map { it.line }.orElse(1)
            val owner = resolveOwner(fa.scope)
            val scopeSimple = (fa.scope as? NameExpr)?.nameAsString

            if (hasConstantsBlockFlags && fieldName in BLOCK_FLAG_RENAMES) {
                val isBlock = owner == "net.minecraft.world.level.block.Block" ||
                    (scopeSimple == "Block" && simpleToOldFqn["Block"] == "net.minecraft.world.level.block.Block")
                if (isBlock) {
                    val mapped = BLOCK_FLAG_RENAMES.getValue(fieldName)
                    if (targetIndex.findField("net.minecraftforge.common.util.Constants\$BlockFlags", mapped) != null) {
                        fa.replace(StaticJavaParser.parseExpression("Constants.BlockFlags.$mapped"))
                        neededImports += "net.minecraftforge.common.util.Constants"
                        changes += Change(
                            rel,
                            line,
                            "Backport Block.$fieldName to Constants.BlockFlags.$mapped",
                            "Block.$fieldName",
                            "Constants.BlockFlags.$mapped",
                            Confidence.HIGH,
                            RULE_CONSTANTS,
                        )
                        continue
                    }
                }
            }

            // A subtype may inherit Tag's byte constant. A field with the same name
            // declared on the subtype, or a receiver with side effects, is not that access.
            if (owner != null && owner != "net.minecraft.nbt.Tag" && fieldName in NBT_TAG_CONSTANTS &&
                sourceIndex.isSubtype(owner, "net.minecraft.nbt.Tag")
            ) {
                val src = sourceIndex.findField(owner, fieldName)
                if (src?.owner != "net.minecraft.nbt.Tag") continue
                val dst = targetIndex.findField("net.minecraftforge.common.util.Constants\$NBT", fieldName)
                if (scopeSimple == null || simpleToOldFqn[scopeSimple] != owner) {
                    errors += "$rel:$line: [EVALUATION_ORDER_UNSAFE] cannot discard receiver of $owner.$fieldName"
                } else if (!src.isStatic || !src.isPublic || src.desc != "B" || src.intConstant == null ||
                    dst == null || !dst.isPublic || !dst.isStatic || dst.desc != "I" || dst.intConstant != src.intConstant
                ) {
                    errors += "$rel:$line: [MISSING_TARGET_SDK] unequal or missing NBT constant for $owner.$fieldName"
                } else {
                    val replacement = "(byte) net.minecraftforge.common.util.Constants.NBT.$fieldName"
                    fa.replace(StaticJavaParser.parseExpression(replacement))
                    changes += Change(rel, line, "Backport inherited NBT tag id", "$scopeSimple.$fieldName",
                        replacement, Confidence.HIGH, RULE_CONSTANTS)
                }
                continue
            }

            if (hasConstantsNbt && fieldName in NBT_TAG_CONSTANTS) {
                val isTag = owner == "net.minecraft.nbt.Tag" ||
                    (scopeSimple == "Tag" && simpleToOldFqn["Tag"] == "net.minecraft.nbt.Tag")
                if (isTag && targetIndex.findField("net.minecraftforge.common.util.Constants\$NBT", fieldName) != null) {
                    fa.replace(StaticJavaParser.parseExpression("Constants.NBT.$fieldName"))
                    neededImports += "net.minecraftforge.common.util.Constants"
                    changes += Change(
                        rel,
                        line,
                        "Backport Tag.$fieldName to Constants.NBT.$fieldName",
                        "Tag.$fieldName",
                        "Constants.NBT.$fieldName",
                        Confidence.HIGH,
                        RULE_CONSTANTS,
                    )
                }
            }
        }
    }

    private fun rewriteCommonIdioms(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        ancestorsOf: (String) -> List<String>,
        resolveOwner: (Expression) -> String?,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        // Util.NIL_UUID -> Util.DUMMY_UUID
        if (targetIndex.findField("net.minecraft.util.Util", "DUMMY_UUID") != null) {
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                if (fa.nameAsString != "NIL_UUID") continue
                val owner = resolveOwner(fa.scope)
                val isUtil = owner == "net.minecraft.Util" ||
                    ((fa.scope as? NameExpr)?.nameAsString == "Util" && simpleToOldFqn["Util"] == "net.minecraft.Util")
                if (isUtil) {
                    val line = fa.begin.map { it.line }.orElse(1)
                    fa.setName("DUMMY_UUID")
                    changes += Change(rel, line, "Backport Util.NIL_UUID to Util.DUMMY_UUID", "NIL_UUID", "DUMMY_UUID", Confidence.HIGH, RULE_COMMON_IDIOMS)
                }
            }
        }

        // Blaze3D RenderSystem backports:
        // - setShaderColor -> color4f
        // - setShaderTexture(0, loc) -> Minecraft.getInstance().getTextureManager().bindTexture(loc)
        // - setShader(GameRenderer::getPosition*Shader) -> enableTexture() / disableTexture() (strictly fixed-function built-ins; custom shaders refuse!)
        val hasColor4f = targetIndex.findMethodByArity("com.mojang.blaze3d.systems.RenderSystem", "color4f", 4).isNotEmpty()
        val hasBindTexture = targetIndex.findMethodByArity("net.minecraft.client.renderer.texture.TextureManager", "bindTexture", 1).isNotEmpty()
        val hasEnableTexture = targetIndex.findMethodByArity("com.mojang.blaze3d.systems.RenderSystem", "enableTexture", 0).isNotEmpty()
        val hasDisableTexture = targetIndex.findMethodByArity("com.mojang.blaze3d.systems.RenderSystem", "disableTexture", 0).isNotEmpty()
        if (hasColor4f || hasBindTexture || hasEnableTexture || hasDisableTexture) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scope = mc.scope.orElse(null) ?: continue
                val owner = resolveOwner(scope)
                val isRenderSystem = owner == "com.mojang.blaze3d.systems.RenderSystem" ||
                    ((scope as? NameExpr)?.nameAsString == "RenderSystem" && simpleToOldFqn["RenderSystem"] == "com.mojang.blaze3d.systems.RenderSystem")
                if (!isRenderSystem) continue
                val line = mc.begin.map { it.line }.orElse(1)
                if (hasColor4f && mc.nameAsString == "setShaderColor" && mc.arguments.size == 4) {
                    mc.setName("color4f")
                    changes += Change(rel, line, "Backport RenderSystem.setShaderColor to RenderSystem.color4f", "setShaderColor", "color4f", Confidence.HIGH, RULE_BLAZE3D)
                } else if (hasBindTexture && (mc.nameAsString == "setShaderTexture" || mc.nameAsString == "_setShaderTexture") && mc.arguments.size == 2) {
                    val unit = mc.arguments[0].toString().trim()
                    if (unit == "0") {
                        val locExpr = mc.arguments[1].clone()
                        val oldName = mc.nameAsString
                        mc.replace(StaticJavaParser.parseExpression<Expression>("Minecraft.getInstance().getTextureManager().bindTexture($locExpr)"))
                        neededImports += "net.minecraft.client.Minecraft"
                        changes += Change(rel, line, "Backport RenderSystem.$oldName(0, ...) to TextureManager#bindTexture", oldName, "bindTexture", Confidence.HIGH, RULE_BLAZE3D)
                    } else {
                        errors += "$rel:$line: [NON_LOSSLESS_FEATURE] RenderSystem.${mc.nameAsString} with non-zero texture unit '$unit' has no lossless 1.16.5 bindTexture equivalent"
                    }
                } else if (mc.nameAsString == "setShader" && mc.arguments.size == 1) {
                    val arg = mc.arguments[0]
                    val mr = arg as? MethodReferenceExpr
                    val mrScope = mr?.scope?.toString()
                    val isGameRendererRef = mr != null && (
                        mrScope == "net.minecraft.client.renderer.GameRenderer" ||
                            (mrScope == "GameRenderer" && simpleToOldFqn["GameRenderer"] == "net.minecraft.client.renderer.GameRenderer")
                        )
                    if (isGameRendererRef && mr != null && mr.identifier in FIXED_FUNCTION_TEXTURE_SHADERS && hasEnableTexture) {
                        mc.setName("enableTexture")
                        mc.arguments.clear()
                        changes += Change(rel, line, "Backport RenderSystem.setShader(GameRenderer::${mr.identifier}) to RenderSystem.enableTexture()", "setShader(GameRenderer::${mr.identifier})", "enableTexture()", Confidence.HIGH, RULE_BLAZE3D)
                    } else if (isGameRendererRef && mr != null && mr.identifier in FIXED_FUNCTION_NO_TEXTURE_SHADERS && hasDisableTexture) {
                        mc.setName("disableTexture")
                        mc.arguments.clear()
                        changes += Change(rel, line, "Backport RenderSystem.setShader(GameRenderer::${mr.identifier}) to RenderSystem.disableTexture()", "setShader(GameRenderer::${mr.identifier})", "disableTexture()", Confidence.HIGH, RULE_BLAZE3D)
                    } else {
                        errors += "$rel:$line: [NON_LOSSLESS_FEATURE] RenderSystem.setShader($arg) has no fixed-function equivalent in Forge 1.16.5"
                    }
                }
            }
        }

        // LevelAccessor#scheduleTick(BlockPos, Block|Fluid, int[, TickPriority]) -> IWorld#getPendingBlockTicks()|getPendingFluidTicks().scheduleTick(...)
        val hasPendingBlockTicks = targetIndex.findMethodByArity("net.minecraft.world.IWorld", "getPendingBlockTicks", 0).isNotEmpty()
        val hasPendingFluidTicks = targetIndex.findMethodByArity("net.minecraft.world.IWorld", "getPendingFluidTicks", 0).isNotEmpty()
        if (hasPendingBlockTicks && hasPendingFluidTicks) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "scheduleTick" || (mc.arguments.size != 3 && mc.arguments.size != 4)) continue
                val scope = mc.scope.orElse(null) ?: continue
                val owner = resolveOwner(scope) ?: continue
                val isLevelAccessor = owner == "net.minecraft.world.level.LevelAccessor" ||
                    "net.minecraft.world.level.LevelAccessor" in ancestorsOf(owner) ||
                    sourceIndex.isSubtype(owner, "net.minecraft.world.level.LevelAccessor")
                if (!isLevelAccessor) continue
                val line = mc.begin.map { it.line }.orElse(1)
                val targetOwner = resolveOwner(mc.arguments[1])
                val isFluid = targetOwner != null && (
                    targetOwner == "net.minecraft.world.level.material.Fluid" ||
                        "net.minecraft.world.level.material.Fluid" in ancestorsOf(targetOwner) ||
                        sourceIndex.isSubtype(targetOwner, "net.minecraft.world.level.material.Fluid")
                    )
                val isBlock = targetOwner != null && (
                    targetOwner == "net.minecraft.world.level.block.Block" ||
                        "net.minecraft.world.level.block.Block" in ancestorsOf(targetOwner) ||
                        sourceIndex.isSubtype(targetOwner, "net.minecraft.world.level.block.Block")
                    )
                when {
                    isFluid && !isBlock -> {
                        mc.setScope(MethodCallExpr(scope.clone(), "getPendingFluidTicks"))
                        changes += Change(rel, line, "Backport LevelAccessor#scheduleTick(pos, Fluid, ...) to IWorld#getPendingFluidTicks().scheduleTick(...)", "scheduleTick", "getPendingFluidTicks().scheduleTick", Confidence.HIGH, RULE_COMMON_IDIOMS)
                    }
                    isBlock && !isFluid -> {
                        mc.setScope(MethodCallExpr(scope.clone(), "getPendingBlockTicks"))
                        changes += Change(rel, line, "Backport LevelAccessor#scheduleTick(pos, Block, ...) to IWorld#getPendingBlockTicks().scheduleTick(...)", "scheduleTick", "getPendingBlockTicks().scheduleTick", Confidence.HIGH, RULE_COMMON_IDIOMS)
                    }
                    else -> {
                        errors += "$rel:$line: [AMBIGUOUS_TARGET] LevelAccessor#scheduleTick target argument '${mc.arguments[1]}' cannot be proven to be Block or Fluid for 1.16.5 IWorld pending ticks"
                    }
                }
            }
        }

        // ClientboundBlockEntityDataPacket.create(be[, fn]) -> new SUpdateTileEntityPacket(be.getPos(), -1, tagExpr)
        if (targetIndex.has("net.minecraft.network.play.server.SUpdateTileEntityPacket")) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "create" || (mc.arguments.size != 1 && mc.arguments.size != 2)) continue
                val scope = mc.scope.orElse(null) ?: continue
                val owner = resolveOwner(scope)
                val isPacket = owner == "net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket" ||
                    ((scope as? NameExpr)?.nameAsString == "ClientboundBlockEntityDataPacket" &&
                        simpleToOldFqn["ClientboundBlockEntityDataPacket"] == "net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket")
                if (!isPacket) continue
                val line = mc.begin.map { it.line }.orElse(1)
                val arg = mc.arguments[0]
                if (arg !is ThisExpr && arg !is NameExpr) {
                    errors += "$rel:$line: [EVALUATION_ORDER_UNSAFE] ClientboundBlockEntityDataPacket.create(${arg}) cannot be safely expanded without evaluating argument twice"
                    continue
                }
                val tagExpr: Expression = if (mc.arguments.size == 1) {
                    MethodCallExpr(arg.clone(), "getUpdateTag")
                } else {
                    when (val fn = mc.arguments[1]) {
                        is LambdaExpr -> {
                            val body = fn.expressionBody.orElse(null)
                            if (body == null || fn.parameters.size != 1) {
                                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] ClientboundBlockEntityDataPacket.create with block lambda cannot be safely backported to SUpdateTileEntityPacket"
                                continue
                            }
                            val cloned = body.clone()
                            val pName = fn.parameters[0].nameAsString
                            for (ne in cloned.findAll(NameExpr::class.java).toList()) {
                                if (ne.nameAsString == pName) {
                                    val parent = ne.parentNode.orElse(null)
                                    if (parent is FieldAccessExpr && parent.nameAsString == pName && parent.scope !== ne) continue
                                    ne.replace(arg.clone())
                                }
                            }
                            cloned
                        }
                        is MethodReferenceExpr -> {
                            if (fn.identifier == "new") {
                                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] ClientboundBlockEntityDataPacket.create with constructor reference cannot be backported"
                                continue
                            }
                            MethodCallExpr(arg.clone(), fn.identifier)
                        }
                        else -> {
                            errors += "$rel:$line: [NON_LOSSLESS_FEATURE] ClientboundBlockEntityDataPacket.create with non-lambda tag function '$fn' cannot be backported to SUpdateTileEntityPacket"
                            continue
                        }
                    }
                }
                val packetCtor = ObjectCreationExpr(
                    null,
                    ClassOrInterfaceType(null, "SUpdateTileEntityPacket"),
                    NodeList.nodeList(
                        MethodCallExpr(arg.clone(), "getPos"),
                        StaticJavaParser.parseExpression<Expression>("-1"),
                        tagExpr,
                    ),
                )
                mc.replace(packetCtor)
                neededImports += "net.minecraft.network.play.server.SUpdateTileEntityPacket"
                changes += Change(
                    rel,
                    line,
                    "Backport ClientboundBlockEntityDataPacket.create($arg) to SUpdateTileEntityPacket",
                    "ClientboundBlockEntityDataPacket.create(...)",
                    "new SUpdateTileEntityPacket($arg.getPos(), -1, ...)",
                    Confidence.HIGH,
                    RULE_BLOCK_ENTITY,
                )
            }
        }
    }

    private fun rewriteEntityRemovalAndRenderers(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        ancestorsOf: (String) -> List<String>,
        typeFqn: (CompilationUnit, ClassOrInterfaceDeclaration) -> String,
        resolveOwner: (Expression) -> String?,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        val hasEntityRemove = targetIndex.findMethodByArity("net.minecraft.entity.Entity", "remove", 0).isNotEmpty()
        if (hasEntityRemove) {
            // @Override public void remove(RemovalReason reason) -> public void remove() (only if reason is only forwarded to super.remove(reason))
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if ("net.minecraft.world.entity.Entity" !in ancestorsOf(typeFqn(cu, cls))) continue
                for (md in cls.methods) {
                    if (md.nameAsString != "remove" || md.parameters.size != 1) continue
                    val pType = md.parameters[0].typeAsString.substringAfterLast('.')
                    if (pType != "RemovalReason") continue
                    val line = md.begin.map { it.line }.orElse(1)
                    val pName = md.parameters[0].nameAsString
                    val body = md.body.orElse(null) ?: continue
                    val superRemoveCalls = body.findAll(MethodCallExpr::class.java).filter {
                        it.nameAsString == "remove" && it.scope.orElse(null) is SuperExpr && it.arguments.size == 1 && it.arguments[0].toString() == pName
                    }
                    val totalParamUses = body.findAll(NameExpr::class.java).count { it.nameAsString == pName }
                    if (totalParamUses > superRemoveCalls.size) {
                        errors += "$rel:$line: [NON_LOSSLESS_FEATURE] Entity#remove(RemovalReason) inspects '$pName' beyond super.remove($pName); 1.16.5 Entity#remove() has no RemovalReason"
                        continue
                    }
                    md.parameters.clear()
                    for (sc in superRemoveCalls) sc.arguments.clear()
                    changes += Change(rel, line, "Backport Entity#remove(RemovalReason) to 1.16.5 Entity#remove()", "remove(RemovalReason)", "remove()", Confidence.HIGH, RULE_ENTITY_REMOVAL)
                }
            }

            // Call sites: entity.remove(Entity.RemovalReason.DISCARDED) -> entity.remove(); refuse other RemovalReasons
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString != "remove" || mc.arguments.size != 1) continue
                val scope = mc.scope.orElse(null)
                if (scope is SuperExpr) continue
                val owner = if (scope != null) {
                    resolveOwner(scope)
                } else {
                    mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { typeFqn(cu, it) }
                } ?: continue
                val isEntity = owner == "net.minecraft.world.entity.Entity" ||
                    sourceIndex.resolveBinaryName(owner)?.let { sourceIndex.isSubtype(it, "net.minecraft.world.entity.Entity") } == true ||
                    "net.minecraft.world.entity.Entity" in ancestorsOf(owner)
                if (!isEntity) continue
                val arg = mc.arguments[0]
                val argStr = arg.toString().trim()
                val isRemovalReasonArg = argStr.startsWith("Entity.RemovalReason.") ||
                    argStr.startsWith("RemovalReason.") ||
                    resolveOwner(arg) == "net.minecraft.world.entity.Entity\$RemovalReason"
                if (!isRemovalReasonArg) continue
                val line = mc.begin.map { it.line }.orElse(1)
                if (argStr == "Entity.RemovalReason.DISCARDED" || argStr == "RemovalReason.DISCARDED") {
                    mc.arguments.clear()
                    changes += Change(rel, line, "Backport Entity#remove(RemovalReason.DISCARDED) to 1.16.5 Entity#remove()", "remove($argStr)", "remove()", Confidence.HIGH, RULE_ENTITY_REMOVAL)
                } else {
                    errors += "$rel:$line: [NON_LOSSLESS_FEATURE] Entity#remove($argStr) cannot be losslessly mapped to 1.16.5 Entity#remove() (only RemovalReason.DISCARDED matches remove())"
                }
            }
        }

        // EntityRenderersEvent.RegisterRenderers -> FMLClientSetupEvent + RenderingRegistry / ClientRegistry
        val hasClientSetup = targetIndex.has("net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent")
        val hasRenderReg = targetIndex.has("net.minecraftforge.fml.client.registry.RenderingRegistry")
        val hasClientReg = targetIndex.has("net.minecraftforge.fml.client.registry.ClientRegistry")
        if (hasClientSetup) {
            for (md in cu.findAll(MethodDeclaration::class.java)) {
                if (md.parameters.size != 1) continue
                val param = md.parameters[0]
                val pTypeStr = param.typeAsString
                val isRegRenderers = pTypeStr == "EntityRenderersEvent.RegisterRenderers" ||
                    (pTypeStr == "RegisterRenderers" && simpleToOldFqn["RegisterRenderers"] == "net.minecraftforge.client.event.EntityRenderersEvent.RegisterRenderers")
                if (!isRegRenderers) continue
                val line = md.begin.map { it.line }.orElse(1)
                val pName = param.nameAsString
                val body = md.body.orElse(null) ?: continue
                val eventCalls = body.findAll(MethodCallExpr::class.java).filter {
                    (it.scope.orElse(null) as? NameExpr)?.nameAsString == pName
                }
                val unsupported = eventCalls.firstOrNull {
                    it.nameAsString != "registerEntityRenderer" && it.nameAsString != "registerBlockEntityRenderer"
                }
                if (unsupported != null) {
                    errors += "$rel:$line: [NON_LOSSLESS_FEATURE] EntityRenderersEvent.RegisterRenderers#${unsupported.nameAsString} has no lossless 1.16.5 equivalent"
                    continue
                }
                var allSupported = true
                for (ec in eventCalls) {
                    if (ec.nameAsString == "registerEntityRenderer" && ec.arguments.size == 2 && hasRenderReg) {
                        ec.setScope(NameExpr("RenderingRegistry"))
                        ec.setName("registerEntityRenderingHandler")
                        neededImports += "net.minecraftforge.fml.client.registry.RenderingRegistry"
                    } else if (ec.nameAsString == "registerBlockEntityRenderer" && ec.arguments.size == 2 && hasClientReg) {
                        ec.setScope(NameExpr("ClientRegistry"))
                        ec.setName("bindTileEntityRenderer")
                        neededImports += "net.minecraftforge.fml.client.registry.ClientRegistry"
                    } else {
                        allSupported = false
                    }
                }
                if (allSupported) {
                    param.setType(ClassOrInterfaceType(null, "FMLClientSetupEvent"))
                    neededImports += "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent"
                    changes += Change(rel, line, "Backport EntityRenderersEvent.RegisterRenderers to FMLClientSetupEvent + RenderingRegistry/ClientRegistry", pTypeStr, "FMLClientSetupEvent", Confidence.HIGH, RULE_ENTITY_RENDERER)
                }
            }
        }

        // EntityRenderers.register(type, provider) -> RenderingRegistry.registerEntityRenderingHandler(type, provider)
        if (hasRenderReg) {
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString != "register" || mc.arguments.size != 2) continue
                val scope = mc.scope.orElse(null) ?: continue
                val scopeStr = scope.toString()
                val isEntityRenderers = scopeStr == "net.minecraft.client.renderer.entity.EntityRenderers" ||
                    (scopeStr == "EntityRenderers" && simpleToOldFqn["EntityRenderers"] == "net.minecraft.client.renderer.entity.EntityRenderers")
                if (isEntityRenderers) {
                    val line = mc.begin.map { it.line }.orElse(1)
                    mc.setScope(NameExpr("RenderingRegistry"))
                    mc.setName("registerEntityRenderingHandler")
                    neededImports += "net.minecraftforge.fml.client.registry.RenderingRegistry"
                    changes += Change(rel, line, "Backport EntityRenderers.register(...) to RenderingRegistry.registerEntityRenderingHandler(...)", "EntityRenderers.register", "RenderingRegistry.registerEntityRenderingHandler", Confidence.HIGH, RULE_ENTITY_RENDERER)
                }
            }
        }

        // EntityRendererProvider.Context -> EntityRendererManager (only when ctx is only passed to super(ctx))
        if (targetIndex.has("net.minecraft.client.renderer.entity.EntityRendererManager")) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if ("net.minecraft.client.renderer.entity.EntityRenderer" !in ancestorsOf(typeFqn(cu, cls))) continue
                for (ctor in cls.constructors) {
                    if (ctor.parameters.size != 1) continue
                    val p = ctor.parameters[0]
                    val pTypeStr = p.typeAsString
                    val isProviderCtx = pTypeStr == "EntityRendererProvider.Context" ||
                        (pTypeStr == "Context" && simpleToOldFqn["Context"] == "net.minecraft.client.renderer.entity.EntityRendererProvider.Context")
                    if (!isProviderCtx) continue
                    val line = ctor.begin.map { it.line }.orElse(1)
                    val pName = p.nameAsString
                    val superCalls = ctor.body.findAll(ExplicitConstructorInvocationStmt::class.java)
                        .filter { !it.isThis && it.arguments.size == 1 && it.arguments[0].toString() == pName }
                    val uses = ctor.body.findAll(NameExpr::class.java).count { it.nameAsString == pName }
                    if (uses > superCalls.size) {
                        errors += "$rel:$line: [NON_LOSSLESS_FEATURE] EntityRendererProvider.Context parameter '$pName' is used beyond super($pName); 1.16.5 EntityRendererManager lacks 1.17+ model layer/context APIs"
                        continue
                    }
                    p.setType(ClassOrInterfaceType(null, "EntityRendererManager"))
                    neededImports += "net.minecraft.client.renderer.entity.EntityRendererManager"
                    changes += Change(rel, line, "Backport EntityRendererProvider.Context to 1.16.5 EntityRendererManager", pTypeStr, "EntityRendererManager", Confidence.HIGH, RULE_ENTITY_RENDERER)
                }
            }
        }
    }

    private fun rewriteBlockEntityRenderers(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        ancestorsOf: (String) -> List<String>,
        typeFqn: (CompilationUnit, ClassOrInterfaceDeclaration) -> String,
        resolveOwner: (Expression) -> String?,
        resolveTypeFqn: (ClassOrInterfaceType?) -> String?,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        val hasClientRegBind = targetIndex.findMethodByArity("net.minecraftforge.fml.client.registry.ClientRegistry", "bindTileEntityRenderer", 2).isNotEmpty()
        val hasTerd = targetIndex.has("net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher")
        val hasTerdFont = targetIndex.findField("net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher", "fontRenderer") != null
        val hasMcBlockRen = targetIndex.findMethodByArity("net.minecraft.client.Minecraft", "getBlockRendererDispatcher", 0).isNotEmpty()
        val hasItemModel3 = targetIndex.findMethodByArity("net.minecraft.client.renderer.ItemRenderer", "getItemModelWithOverrides", 3).isNotEmpty()

        // 1. BlockEntityRenderers.register(type, provider) -> ClientRegistry.bindTileEntityRenderer(type, provider)
        if (hasClientRegBind) {
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString != "register" || mc.arguments.size != 2) continue
                val scopeStr = mc.scope.map { it.toString() }.orElse("")
                val isBeRenderers = scopeStr == "net.minecraft.client.renderer.blockentity.BlockEntityRenderers" ||
                    (scopeStr == "BlockEntityRenderers" && simpleToOldFqn["BlockEntityRenderers"] == "net.minecraft.client.renderer.blockentity.BlockEntityRenderers")
                if (isBeRenderers) {
                    val line = mc.begin.map { it.line }.orElse(1)
                    mc.setScope(NameExpr("ClientRegistry"))
                    mc.setName("bindTileEntityRenderer")
                    neededImports += "net.minecraftforge.fml.client.registry.ClientRegistry"
                    changes += Change(rel, line, "Backport BlockEntityRenderers.register(...) to ClientRegistry.bindTileEntityRenderer(...)", "BlockEntityRenderers.register", "ClientRegistry.bindTileEntityRenderer", Confidence.HIGH, RULE_BLOCK_ENTITY_RENDERER)
                }
            }
        }

        // 2. ItemRenderer#getModel(stack, level, entity, 0) -> ItemRenderer#getItemModelWithOverrides(stack, world, entity)
        if (hasItemModel3) {
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString != "getModel" || mc.arguments.size != 4) continue
                val scope = mc.scope.orElse(null) ?: continue
                val owner = resolveOwner(scope)?.let { sourceIndex.resolveBinaryName(it) ?: it }
                if (owner != "net.minecraft.client.renderer.entity.ItemRenderer") continue
                val line = mc.begin.map { it.line }.orElse(1)
                val seedArg = mc.arguments[3]
                if (seedArg is IntegerLiteralExpr && seedArg.value == "0") {
                    mc.arguments.removeAt(3)
                    mc.setName("getItemModelWithOverrides")
                    changes += Change(rel, line, "Backport ItemRenderer#getModel(stack, level, entity, 0) to 1.16.5 ItemRenderer#getItemModelWithOverrides(stack, world, entity)", "getModel(..., 0)", "getItemModelWithOverrides(...)", Confidence.HIGH, RULE_BLOCK_ENTITY_RENDERER)
                } else {
                    errors += "$rel:$line: [NON_LOSSLESS_FEATURE] ItemRenderer#getModel with non-zero/dynamic seed '$seedArg' has no lossless 1.16.5 getItemModelWithOverrides equivalent"
                }
            }
        }

        // 3. BlockEntityRenderer<T> (interface in 1.18.2) -> TileEntityRenderer<T> (abstract class in 1.16.5) + lossless BlockEntityRendererProvider.Context
        if (hasTerd) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val fqn = typeFqn(cu, cls)
                if ("net.minecraft.client.renderer.blockentity.BlockEntityRenderer" !in ancestorsOf(fqn)) continue
                val clsLine = cls.begin.map { it.line }.orElse(1)

                val implBer = cls.implementedTypes.firstOrNull { resolveTypeFqn(it) == "net.minecraft.client.renderer.blockentity.BlockEntityRenderer" }
                    ?: continue
                if (cls.extendedTypes.isNonEmpty) {
                    errors += "$rel:$clsLine: [NON_LOSSLESS_FEATURE] class '${cls.nameAsString}' both extends '${cls.extendedTypes[0]}' and implements BlockEntityRenderer; 1.16.5 TileEntityRenderer is an abstract class"
                    continue
                }
                val dispatcherCtor = targetIndex.declaredMethods("net.minecraft.client.renderer.tileentity.TileEntityRenderer").any {
                    it.name == "<init>" && it.isVisible &&
                        it.desc == "(Lnet/minecraft/client/renderer/tileentity/TileEntityRendererDispatcher;)V"
                }
                // An implicit default constructor and a this(...) chain have no proven dispatcher path.
                if (!dispatcherCtor || cls.constructors.isEmpty() || cls.constructors.any { ctor ->
                        val param = ctor.parameters.singleOrNull()
                        val first = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                        param == null || param.isVarArgs ||
                            resolveTypeFqn(param.type as? ClassOrInterfaceType) !=
                            "net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider\$Context" ||
                            (first != null && (first.isThis || first.expression.isPresent || first.arguments.isNotEmpty() ||
                                first.typeArguments.isPresent))
                    }
                ) {
                    errors += "$rel:$clsLine: [NON_LOSSLESS_FEATURE] BlockEntityRenderer requires a proven dispatcher constructor on every path"
                    continue
                }
                val constructorEdits = mutableListOf<() -> Unit>()
                val beforeErrors = errors.size

                // Refuse 1.17+ BlockEntityRenderer overrides absent from 1.16.5 TileEntityRenderer
                for (md in cls.methods) {
                    val mLine = md.begin.map { it.line }.orElse(clsLine)
                    if ((md.nameAsString == "getViewDistance" && md.parameters.isEmpty()) ||
                        (md.nameAsString == "shouldRender" && md.parameters.size == 2)
                    ) {
                        errors += "$rel:$mLine: [NON_LOSSLESS_FEATURE] BlockEntityRenderer#${md.nameAsString}/${md.parameters.size} has no equivalent on 1.16.5 TileEntityRenderer"
                    }
                }

                // Rewrite constructors taking BlockEntityRendererProvider.Context when all usages are provably lossless
                for (ctor in cls.constructors) {
                    val p = ctor.parameters.single()
                    val pTypeStr = p.typeAsString
                    val line = ctor.begin.map { it.line }.orElse(clsLine)
                    val pName = p.nameAsString
                    val nameRefs = ctor.body.findAll(NameExpr::class.java).filter { it.nameAsString == pName }
                    val plannedRewrites = mutableListOf<Pair<MethodCallExpr, () -> Expression>>()
                    var hasUnsupported = false
                    for (ref in nameRefs) {
                        val parentCall = ref.parentNode.orElse(null) as? MethodCallExpr
                        if (parentCall == null || parentCall.scope.orElse(null) !== ref || parentCall.arguments.isNotEmpty()) {
                            hasUnsupported = true
                            break
                        }
                        when (parentCall.nameAsString) {
                            "getBlockEntityRenderDispatcher" -> plannedRewrites += parentCall to { NameExpr(pName) }
                            "getFont" -> if (hasTerdFont) {
                                plannedRewrites += parentCall to { FieldAccessExpr(NameExpr(pName), "fontRenderer") }
                            } else {
                                hasUnsupported = true
                            }
                            "getBlockRenderDispatcher" -> if (hasMcBlockRen) {
                                neededImports += "net.minecraft.client.Minecraft"
                                plannedRewrites += parentCall to {
                                    MethodCallExpr(MethodCallExpr(NameExpr("Minecraft"), "getInstance"), "getBlockRendererDispatcher")
                                }
                            } else {
                                hasUnsupported = true
                            }
                            else -> hasUnsupported = true
                        }
                        if (hasUnsupported) break
                    }
                    if (hasUnsupported) {
                        errors += "$rel:$line: [NON_LOSSLESS_FEATURE] BlockEntityRendererProvider.Context parameter '$pName' uses unsupported 1.17+ API (such as bakeLayer/getModelSet) with no lossless 1.16.5 TileEntityRendererDispatcher equivalent"
                        continue
                    }
                    constructorEdits += {
                        for ((mc, buildExpr) in plannedRewrites) mc.replace(buildExpr())
                        p.setType(ClassOrInterfaceType(null, "TileEntityRendererDispatcher"))
                        neededImports += "net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher"
                        val first = ctor.body.statements.firstOrNull()
                        if (first is ExplicitConstructorInvocationStmt) {
                            first.addArgument(NameExpr(pName))
                        } else {
                            ctor.body.statements.add(0, ExplicitConstructorInvocationStmt(false, null, NodeList.nodeList(NameExpr(pName))))
                        }
                        changes += Change(rel, line, "Backport BlockEntityRendererProvider.Context constructor to 1.16.5 TileEntityRenderer(TileEntityRendererDispatcher)", pTypeStr, "TileEntityRendererDispatcher", Confidence.HIGH, RULE_BLOCK_ENTITY_RENDERER)
                    }
                }
                if (errors.size != beforeErrors) continue
                cls.implementedTypes.remove(implBer)
                cls.extendedTypes.add(implBer)
                changes += Change(rel, clsLine, "Convert implements BlockEntityRenderer<T> to extends TileEntityRenderer<T> for 1.16.5", "implements BlockEntityRenderer", "extends TileEntityRenderer", Confidence.HIGH, RULE_BLOCK_ENTITY_RENDERER)
                constructorEdits.forEach { it() }
            }
        }
    }

    // JavaParser may erase the element type in a chained map. Prove it from the two
    // SDK signatures and the direct lambda binding, without inferring from a parameter name.
    private fun rewriteImcStreamSuppliers(
        cu: CompilationUnit,
        rel: Path,
        source: Forge1182BackportSdkIndex,
        target: Forge1182BackportSdkIndex,
        resolveOwner: (Expression) -> String?,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        val event = "net.minecraftforge.fml.event.lifecycle.InterModProcessEvent"
        val message = "net.minecraftforge.fml.InterModComms\$IMCMessage"
        val signature = "()Ljava/util/stream/Stream<L${message.replace('.', '/')};>;"
        fun verified(index: Forge1182BackportSdkIndex, accessor: String): Boolean {
            val stream = index.findMethodByArity(event, "getIMCStream", 0).singleOrNull() ?: return false
            val getter = index.declaredMethods(message).singleOrNull { it.name == accessor } ?: return false
            val supplierSignature = if (accessor == "messageSupplier") "()Ljava/util/function/Supplier<*>;"
                else "<T:Ljava/lang/Object;>()Ljava/util/function/Supplier<TT;>;"
            return stream.isPublic && !stream.isStatic && stream.desc == "()Ljava/util/stream/Stream;" &&
                stream.signature == signature && getter.isPublic && !getter.isStatic &&
                getter.desc == "()Ljava/util/function/Supplier;" && getter.signature == supplierSignature
        }
        for (map in cu.findAll(MethodCallExpr::class.java)) {
            if (map.nameAsString != "map") continue
            val lambda = map.arguments.singleOrNull() as? LambdaExpr ?: continue
            val param = lambda.parameters.singleOrNull() ?: continue
            if (!param.type.isUnknownType) continue
            val body = lambda.expressionBody.orElse(null) as? MethodCallExpr ?: continue
            if (body.nameAsString != "get" || body.arguments.isNotEmpty() || body.typeArguments.isPresent) continue
            val call = body.scope.orElse(null) as? MethodCallExpr ?: continue
            if (call.nameAsString != "messageSupplier" || call.arguments.isNotEmpty()) continue
            val receiver = call.scope.orElse(null) as? NameExpr ?: continue
            if (receiver.nameAsString != param.nameAsString) continue
            val stream = map.scope.orElse(null) as? MethodCallExpr ?: continue
            if (stream.nameAsString != "getIMCStream" || stream.arguments.isNotEmpty()) continue
            val scope = stream.scope.orElse(null) ?: continue
            if (resolveOwner(scope) != event) continue
            val line = call.begin.map { it.line }.orElse(1)
            if (call.typeArguments.isPresent || !verified(source, "messageSupplier") || !verified(target, "getMessageSupplier")) {
                errors += "$rel:$line: [MISSING_TARGET_SDK] cannot verify paired getIMCStream element and IMCMessage supplier"
                continue
            }
            call.setName("getMessageSupplier")
            changes += Change(
                rel, line, "Backport Forge IMC stream message supplier", "messageSupplier", "getMessageSupplier",
                Confidence.HIGH, RULE_IMC_MESSAGE,
            )
        }
    }

    private fun rewriteExtensionPointsAndImc(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        resolveOwner: (Expression) -> String?,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        // IExtensionPoint.DisplayTest.IGNORESERVERONLY / DisplayTest.IGNORESERVERONLY -> FMLNetworkConstants.IGNORESERVERONLY
        if (targetIndex.findField("net.minecraftforge.fml.network.FMLNetworkConstants", "IGNORESERVERONLY") != null) {
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "IGNORESERVERONLY") continue
                val scopeStr = fa.scope.toString()
                val isDisplayTest = scopeStr == "IExtensionPoint.DisplayTest" ||
                    scopeStr == "net.minecraftforge.fml.IExtensionPoint.DisplayTest" ||
                    (scopeStr == "DisplayTest" && simpleToOldFqn["DisplayTest"] == "net.minecraftforge.fml.IExtensionPoint.DisplayTest")
                if (isDisplayTest) {
                    val line = fa.begin.map { it.line }.orElse(1)
                    fa.replace(StaticJavaParser.parseExpression<Expression>("FMLNetworkConstants.IGNORESERVERONLY"))
                    neededImports += "net.minecraftforge.fml.network.FMLNetworkConstants"
                    changes += Change(rel, line, "Backport $scopeStr.IGNORESERVERONLY to FMLNetworkConstants.IGNORESERVERONLY", "$scopeStr.IGNORESERVERONLY", "FMLNetworkConstants.IGNORESERVERONLY", Confidence.HIGH, RULE_EXTENSION_POINT)
                }
            }
        }

        // ModLoadingContext.get().registerExtensionPoint(DisplayTest.class, () -> new DisplayTest(a, b))
        // -> ModLoadingContext.get().registerExtensionPoint(ExtensionPoint.DISPLAYTEST, () -> Pair.of(a, b))
        if (targetIndex.findField("net.minecraftforge.fml.ExtensionPoint", "DISPLAYTEST") != null) {
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString != "registerExtensionPoint" || mc.arguments.size != 2) continue
                val arg0 = mc.arguments[0].toString().trim()
                if (arg0 != "DisplayTest.class" && arg0 != "IExtensionPoint.DisplayTest.class") continue
                val lambda = mc.arguments[1] as? LambdaExpr ?: continue
                val bodyExpr = lambda.expressionBody.orElse(null) as? ObjectCreationExpr ?: continue
                val ctorType = bodyExpr.type.asString()
                if ((ctorType == "DisplayTest" || ctorType == "IExtensionPoint.DisplayTest") && bodyExpr.arguments.size == 2) {
                    val line = mc.begin.map { it.line }.orElse(1)
                    val a = bodyExpr.arguments[0].clone()
                    val b = bodyExpr.arguments[1].clone()
                    mc.setArgument(0, StaticJavaParser.parseExpression("ExtensionPoint.DISPLAYTEST"))
                    val existingPair = simpleToOldFqn["Pair"]
                    val pairTarget = if (existingPair != null && existingPair != "org.apache.commons.lang3.tuple.Pair") {
                        "org.apache.commons.lang3.tuple.Pair"
                    } else {
                        neededImports += "org.apache.commons.lang3.tuple.Pair"
                        "Pair"
                    }
                    bodyExpr.replace(StaticJavaParser.parseExpression<Expression>("$pairTarget.of($a, $b)"))
                    neededImports += "net.minecraftforge.fml.ExtensionPoint"
                    changes += Change(rel, line, "Backport IExtensionPoint.DisplayTest to 1.16.5 ExtensionPoint.DISPLAYTEST", arg0, "ExtensionPoint.DISPLAYTEST", Confidence.HIGH, RULE_EXTENSION_POINT)
                }
            }
        }

        // InterModComms.IMCMessage record accessors -> 1.16.5 get*()
        val errorsBeforeImc = errors.size
        rewriteImcStreamSuppliers(cu, rel, sourceIndex, targetIndex, resolveOwner, changes, errors)
        if (errors.size != errorsBeforeImc) return
        val imcCls = "net.minecraftforge.fml.InterModComms\$IMCMessage"
        if (targetIndex.has(imcCls)) {
            for (mr in cu.findAll(MethodReferenceExpr::class.java)) {
                val mapped = IMC_RECORD_TO_GETTER[mr.identifier] ?: continue
                val scopeStr = mr.scope.toString()
                val isImc = scopeStr == "InterModComms.IMCMessage" ||
                    (scopeStr == "IMCMessage" && simpleToOldFqn["IMCMessage"] == "net.minecraftforge.fml.InterModComms.IMCMessage")
                if (isImc && targetIndex.findMethodByArity(imcCls, mapped, 0).isNotEmpty()) {
                    val line = mr.begin.map { it.line }.orElse(1)
                    val old = mr.identifier
                    mr.setIdentifier(mapped)
                    changes += Change(rel, line, "Backport IMCMessage::$old to IMCMessage::$mapped", old, mapped, Confidence.HIGH, RULE_IMC_MESSAGE)
                }
            }
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc.arguments.isNotEmpty()) continue
                val mapped = IMC_RECORD_TO_GETTER[mc.nameAsString] ?: continue
                val scope = mc.scope.orElse(null) ?: continue
                val owner = resolveOwner(scope)
                if (owner == imcCls && targetIndex.findMethodByArity(imcCls, mapped, 0).isNotEmpty()) {
                    val line = mc.begin.map { it.line }.orElse(1)
                    val old = mc.nameAsString
                    mc.setName(mapped)
                    changes += Change(rel, line, "Backport IMCMessage#$old() to IMCMessage#$mapped()", old, mapped, Confidence.HIGH, RULE_IMC_MESSAGE)
                }
            }
        }

        // Forge 1.18.2 IForgePlayer#getReachDistance() / getAttackRange()
        val hasForgeReach = targetIndex.findField("net.minecraftforge.common.ForgeMod", "REACH_DISTANCE") != null &&
            targetIndex.findMethodByArity("net.minecraft.entity.LivingEntity", "getAttributeValue", 1).isNotEmpty()
        if (hasForgeReach) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.arguments.isNotEmpty()) continue
                val name = mc.nameAsString
                if (name != "getReachDistance" && name != "getAttackRange") continue
                val scope = mc.scope.orElse(null) ?: continue
                val owner = resolveOwner(scope) ?: continue
                if (owner != "net.minecraft.world.entity.player.Player" && !sourceIndex.isSubtype(owner, "net.minecraft.world.entity.player.Player")) continue
                val line = mc.begin.map { it.line }.orElse(1)
                if (name == "getReachDistance") {
                    mc.replace(StaticJavaParser.parseExpression<Expression>("${scope}.getAttributeValue(ForgeMod.REACH_DISTANCE.get())"))
                    neededImports += "net.minecraftforge.common.ForgeMod"
                    changes += Change(rel, line, "Backport Player#getReachDistance() to ForgeMod.REACH_DISTANCE attribute value", "getReachDistance()", "getAttributeValue(ForgeMod.REACH_DISTANCE.get())", Confidence.HIGH, RULE_PLAYER_REACH)
                } else {
                    if (scope !is NameExpr) {
                        errors += "$rel:$line: [EVALUATION_ORDER_UNSAFE] Player#getAttackRange() on non-simple receiver '$scope' cannot preserve single evaluation"
                        continue
                    }
                    mc.replace(StaticJavaParser.parseExpression<Expression>("(${scope}.isCreative() ? 5.0D : 3.0D)"))
                    changes += Change(rel, line, "Backport Player#getAttackRange() to 1.16.5 vanilla player attack reach (5.0D creative / 3.0D survival)", "getAttackRange()", "(isCreative() ? 5.0D : 3.0D)", Confidence.HIGH, RULE_PLAYER_REACH)
                }
            }
        }
    }

    private fun rewriteRegistryUnfreezeAndKeys(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        resolveOwner: (Expression) -> String?,
        changes: MutableList<Change>,
    ) {
        // 1. GameData.unfreezeData(); -> no-op on 1.16.5 (Forge 1.16.5 registries are never frozen)
        val noGameDataUnfreeze = targetIndex.has("net.minecraftforge.registries.GameData") &&
            targetIndex.findMethodByArity("net.minecraftforge.registries.GameData", "unfreezeData", 0).isEmpty()
        if (noGameDataUnfreeze) {
            for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
                val mc = stmt.expression as? MethodCallExpr ?: continue
                if (mc.nameAsString != "unfreezeData" || mc.arguments.isNotEmpty()) continue
                val scopeStr = mc.scope.map { it.toString() }.orElse("")
                val isGameData = scopeStr == "net.minecraftforge.registries.GameData" ||
                    (scopeStr == "GameData" && simpleToOldFqn["GameData"] == "net.minecraftforge.registries.GameData")
                if (isGameData) {
                    val line = stmt.begin.map { it.line }.orElse(1)
                    stmt.remove()
                    changes += Change(rel, line, "Remove 1.18.2 GameData.unfreezeData() (1.16.5 registries are unfrozen)", "GameData.unfreezeData();", "", Confidence.HIGH, RULE_REGISTRY_UNFREEZE)
                }
            }
        }

        // 2. mapped.unfreeze(); on MappedRegistry -> no-op on 1.16.5 SimpleRegistry (also remove empty enclosing `if (reg instanceof MappedRegistry<?> mapped) {}`)
        val noSimpleRegUnfreeze = targetIndex.has("net.minecraft.util.registry.SimpleRegistry") &&
            targetIndex.findMethodByArity("net.minecraft.util.registry.SimpleRegistry", "unfreeze", 0).isEmpty()
        if (noSimpleRegUnfreeze) {
            for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
                val mc = stmt.expression as? MethodCallExpr ?: continue
                if (mc.nameAsString != "unfreeze" || mc.arguments.isNotEmpty()) continue
                val scope = mc.scope.orElse(null) ?: continue
                val owner = resolveOwner(scope)
                val isMappedReg = owner == "net.minecraft.core.MappedRegistry" ||
                    (owner != null && sourceIndex.isSubtype(owner, "net.minecraft.core.MappedRegistry")) ||
                    (scope is NameExpr && stmt.findAncestor(IfStmt::class.java).map { it.condition.toString().contains("MappedRegistry") }.orElse(false))
                if (isMappedReg) {
                    val line = stmt.begin.map { it.line }.orElse(1)
                    val parentBlock = stmt.parentNode.orElse(null) as? BlockStmt
                    val parentIf = parentBlock?.parentNode?.orElse(null) as? IfStmt
                    stmt.remove()
                    if (parentIf != null && !parentIf.elseStmt.isPresent && parentBlock.statements.isEmpty() && parentIf.condition.toString().contains("MappedRegistry")) {
                        parentIf.remove()
                    }
                    changes += Change(rel, line, "Remove 1.18.2 MappedRegistry#unfreeze() (1.16.5 SimpleRegistry is never frozen)", "$scope.unfreeze();", "", Confidence.HIGH, RULE_REGISTRY_UNFREEZE)
                }
            }
        }

        // 3. Registry.register(registry, resourceKey, value) -> Registry.register(registry, resourceKey.getLocation(), value)
        val hasRegKeyGetLoc = targetIndex.findMethodByArity("net.minecraft.util.RegistryKey", "getLocation", 0).isNotEmpty()
        if (hasRegKeyGetLoc) {
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString != "register" || mc.arguments.size != 3) continue
                val scopeStr = mc.scope.map { it.toString() }.orElse("")
                val isRegistry = scopeStr == "net.minecraft.core.Registry" ||
                    (scopeStr == "Registry" && simpleToOldFqn["Registry"] == "net.minecraft.core.Registry")
                if (!isRegistry) continue
                val keyArg = mc.arguments[1]
                val keyOwner = resolveOwner(keyArg)
                if (keyOwner == "net.minecraft.resources.ResourceKey") {
                    val line = mc.begin.map { it.line }.orElse(1)
                    mc.setArgument(1, MethodCallExpr(keyArg.clone(), "getLocation"))
                    changes += Change(rel, line, "Backport Registry.register(reg, ResourceKey, val) to Registry.register(reg, key.getLocation(), val)", "Registry.register(reg, key, val)", "Registry.register(reg, key.getLocation(), val)", Confidence.HIGH, RULE_REGISTRY_UNFREEZE)
                }
            }
        }
    }

    private fun rewriteBlockEntityMembers(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        ancestorsOf: (String) -> List<String>,
        directSuperOf: (String) -> String?,
        typeFqn: (CompilationUnit, ClassOrInterfaceDeclaration) -> String,
        trailingPosStateBlockEntities: Map<String, Set<Int>>,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        val hasTileEntity = targetIndex.has("net.minecraft.tileentity.TileEntity")
        if (!hasTileEntity) return

        // Rewrite `new MyBE(..., pos, state)` -> `new MyBE(...)` for BlockEntities whose trailing (BlockPos, BlockState) ctor params were dropped
        if (trailingPosStateBlockEntities.isNotEmpty()) {
            val simpleToFqn = trailingPosStateBlockEntities.keys.associateBy { it.substringAfterLast('.').substringAfterLast('$') }
            for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                val nArgs = oce.arguments.size
                if (nArgs < 2) continue
                val simple = oce.type.nameAsString
                val fqn = runCatching { oce.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                    ?: simpleToOldFqn[simple]
                    ?: simpleToFqn[simple]?.takeIf {
                        val pkg = cu.packageDeclaration.map { p -> p.nameAsString }.orElse("")
                        it == "$pkg.$simple"
                    }
                val eligibleArities = fqn?.let { trailingPosStateBlockEntities[it] } ?: continue
                if (nArgs !in eligibleArities) continue
                val line = oce.begin.map { it.line }.orElse(1)
                val posArg = oce.arguments[nArgs - 2]
                val stateArg = oce.arguments[nArgs - 1]
                if (!isSideEffectFreeRef(posArg) || !isSideEffectFreeRef(stateArg)) {
                    errors += "$rel:$line: [EVALUATION_ORDER_UNSAFE] new $simple(..., $posArg, $stateArg) has non-trivial trailing BlockPos/BlockState arguments; cannot safely drop for 1.16.5 TileEntity constructor"
                    continue
                }
                oce.arguments.removeAt(nArgs - 1)
                oce.arguments.removeAt(nArgs - 2)
                changes += Change(rel, line, "Backport new $simple(..., pos, state) to 1.16.5 TileEntity constructor", "new $simple(..., pos, state)", "new $simple(...)", Confidence.HIGH, RULE_BLOCK_ENTITY)
            }
        }

        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val fqn = typeFqn(cu, cls)
            val ancs = ancestorsOf(fqn)

            if ("net.minecraft.world.level.block.entity.BlockEntity" in ancs) {
                val directSuper = directSuperOf(fqn)
                val eligibleArities = trailingPosStateBlockEntities[fqn].orEmpty()
                // Call sites are indexed by arity. Reject ambiguous overloads and signature collisions.
                val counts = cls.constructors.groupingBy { it.parameters.size }.eachCount()
                if (eligibleArities.any { counts[it] != 1 || (it - 2 in counts && it - 2 !in eligibleArities) }) {
                    errors += "$rel: [AMBIGUOUS_TARGET] conflicting BlockEntity constructors on $fqn"
                    continue
                }
                for (ctor in cls.constructors) {
                    val firstStmt = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                    val nParams = ctor.parameters.size
                    if (firstStmt != null && nParams in eligibleArities &&
                        isTrailingPosStateBlockEntityCtor(ctor, fqn, directSuper, trailingPosStateBlockEntities, mappings, targetIndex)
                    ) {
                        val line = firstStmt.begin.map { it.line }.orElse(1)
                        val nSuperArgs = firstStmt.arguments.size
                        firstStmt.arguments.removeAt(nSuperArgs - 1)
                        firstStmt.arguments.removeAt(nSuperArgs - 2)
                        ctor.parameters.removeAt(nParams - 1)
                        ctor.parameters.removeAt(nParams - 2)
                        changes += Change(rel, line, "Backport BlockEntity trailing (BlockPos, BlockState) constructor to 1.16.5 TileEntity", "super(..., pos, state)", "super(...)", Confidence.HIGH, RULE_BLOCK_ENTITY)
                    } else if (firstStmt != null && !firstStmt.isThis && firstStmt.arguments.size == 3 &&
                        directSuper == "net.minecraft.world.level.block.entity.BlockEntity"
                    ) {
                        val line = firstStmt.begin.map { it.line }.orElse(1)
                        if (firstStmt.arguments.drop(1).any { !isSideEffectFreeRef(it) }) {
                            errors += "$rel:$line: [EVALUATION_ORDER_UNSAFE] cannot discard computed BlockEntity super arguments"
                            continue
                        }
                        val typeArg = firstStmt.arguments[0].clone()
                        firstStmt.arguments.clear()
                        firstStmt.arguments.add(typeArg)
                        changes += Change(rel, line, "Backport super(type, pos, state) to 1.16.5 TileEntity super(type)", "super(type, pos, state)", "super(type)", Confidence.HIGH, RULE_BLOCK_ENTITY)
                    }
                }

                for (md in cls.methods) {
                    val line = md.begin.map { it.line }.orElse(1)
                    // protected void saveAdditional(CompoundTag tag) -> public CompoundNBT write(CompoundNBT tag)
                    if (md.nameAsString == "saveAdditional" && md.parameters.size == 1 && md.type.isVoidType) {
                        val tagParam = md.parameters[0].nameAsString
                        md.setName("write")
                        if ("CompoundTag" in simpleToOldFqn) {
                            md.setType(ClassOrInterfaceType(null, "CompoundTag"))
                        } else {
                            md.setType(ClassOrInterfaceType(null, "CompoundNBT"))
                            neededImports += "net.minecraft.nbt.CompoundNBT"
                        }
                        md.removeModifier(Modifier.Keyword.PROTECTED)
                        if (!md.isPublic) md.addModifier(Modifier.Keyword.PUBLIC)
                        md.body.ifPresent { body ->
                            for (mc in body.findAll(MethodCallExpr::class.java)) {
                                if (mc.nameAsString == "saveAdditional" && mc.scope.orElse(null) is SuperExpr && mc.arguments.size == 1) {
                                    mc.setName("write")
                                }
                            }
                            if (body.statements.lastOrNull() !is ReturnStmt) {
                                body.addStatement(ReturnStmt(NameExpr(tagParam)))
                            }
                        }
                        changes += Change(rel, line, "Backport BlockEntity#saveAdditional(CompoundTag) to TileEntity#write(CompoundNBT)", "saveAdditional", "write", Confidence.HIGH, RULE_BLOCK_ENTITY)
                    }

                    // public void load(CompoundTag tag) -> public void read(BlockState state, CompoundNBT tag)
                    if (md.nameAsString == "load" && md.parameters.size == 1 && md.type.isVoidType) {
                        val pType = md.parameters[0].typeAsString.substringAfterLast('.')
                        if (pType == "CompoundTag" || pType == "CompoundNBT") {
                            md.setName("read")
                            val stateParamName = if (md.parameters[0].nameAsString == "state") "mpBlockState" else "state"
                            val existingParam = md.parameters[0].clone()
                            md.parameters.clear()
                            md.parameters.add(Parameter(ClassOrInterfaceType(null, "BlockState"), stateParamName))
                            md.parameters.add(existingParam)
                            neededImports += "net.minecraft.block.BlockState"
                            md.body.ifPresent { body ->
                                for (mc in body.findAll(MethodCallExpr::class.java)) {
                                    if (mc.nameAsString == "load" && mc.scope.orElse(null) is SuperExpr && mc.arguments.size == 1) {
                                        mc.setName("read")
                                        val arg0 = mc.arguments[0].clone()
                                        mc.arguments.clear()
                                        mc.arguments.add(NameExpr(stateParamName))
                                        mc.arguments.add(arg0)
                                    }
                                }
                            }
                            changes += Change(rel, line, "Backport BlockEntity#load(CompoundTag) to TileEntity#read(BlockState, CompoundNBT)", "load", "read", Confidence.HIGH, RULE_BLOCK_ENTITY)
                        }
                    }

                    // public void handleUpdateTag(CompoundTag tag) -> public void handleUpdateTag(BlockState state, CompoundNBT tag)
                    if (md.nameAsString == "handleUpdateTag" && md.parameters.size == 1 && md.type.isVoidType &&
                        targetIndex.findMethodByArity("net.minecraftforge.common.extensions.IForgeTileEntity", "handleUpdateTag", 2).isNotEmpty()
                    ) {
                        val pType = md.parameters[0].typeAsString.substringAfterLast('.')
                        if (pType == "CompoundTag" || pType == "CompoundNBT") {
                            val stateParamName = if (md.parameters[0].nameAsString == "state") "mpBlockState" else "state"
                            val existingParam = md.parameters[0].clone()
                            md.parameters.clear()
                            md.parameters.add(Parameter(ClassOrInterfaceType(null, "BlockState"), stateParamName))
                            md.parameters.add(existingParam)
                            neededImports += "net.minecraft.block.BlockState"
                            md.body.ifPresent { body ->
                                for (mc in body.findAll(MethodCallExpr::class.java)) {
                                    if (mc.nameAsString == "handleUpdateTag" && mc.scope.orElse(null) is SuperExpr && mc.arguments.size == 1) {
                                        val arg0 = mc.arguments[0].clone()
                                        mc.arguments.clear()
                                        mc.arguments.add(NameExpr(stateParamName))
                                        mc.arguments.add(arg0)
                                    }
                                }
                            }
                            changes += Change(rel, line, "Backport IForgeBlockEntity#handleUpdateTag(CompoundTag) to IForgeTileEntity#handleUpdateTag(BlockState, CompoundNBT)", "handleUpdateTag(CompoundTag)", "handleUpdateTag(BlockState, CompoundNBT)", Confidence.HIGH, RULE_BLOCK_ENTITY)
                        }
                    }

                    // public Packet<ClientGamePacketListener> getUpdatePacket() -> public SUpdateTileEntityPacket getUpdatePacket()
                    if (md.nameAsString == "getUpdatePacket" && md.parameters.isEmpty() &&
                        targetIndex.has("net.minecraft.network.play.server.SUpdateTileEntityPacket")
                    ) {
                        val rtStr = md.typeAsString
                        if (rtStr.startsWith("Packet<") || rtStr == "Packet" || rtStr.endsWith(".Packet")) {
                            md.setType(ClassOrInterfaceType(null, "SUpdateTileEntityPacket"))
                            neededImports += "net.minecraft.network.play.server.SUpdateTileEntityPacket"
                            changes += Change(rel, line, "Backport BlockEntity#getUpdatePacket() return type to SUpdateTileEntityPacket", rtStr, "SUpdateTileEntityPacket", Confidence.HIGH, RULE_BLOCK_ENTITY)
                        }
                    }
                }

                // Rewrite internal 1-arg handleUpdateTag(tag) -> handleUpdateTag(getBlockState(), tag) and saveWithId() -> write(new CompoundNBT())
                val hasHandleUpdateTag2 = targetIndex.findMethodByArity("net.minecraftforge.common.extensions.IForgeTileEntity", "handleUpdateTag", 2).isNotEmpty()
                val hasTileWrite = targetIndex.findMethodByArity("net.minecraft.tileentity.TileEntity", "write", 1).isNotEmpty()
                val nbtTypeName = if ("CompoundTag" in simpleToOldFqn) "CompoundTag" else "CompoundNBT"
                for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null)
                    val isSelf = sc == null || sc is ThisExpr
                    if (!isSelf) continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    if (hasHandleUpdateTag2 && mc.nameAsString == "handleUpdateTag" && mc.arguments.size == 1) {
                        val arg0 = mc.arguments[0].clone()
                        mc.arguments.clear()
                        mc.arguments.add(MethodCallExpr(sc?.clone(), "getBlockState"))
                        mc.arguments.add(arg0)
                        changes += Change(rel, line, "Backport handleUpdateTag(tag) call to handleUpdateTag(getBlockState(), tag)", "handleUpdateTag(tag)", "handleUpdateTag(getBlockState(), tag)", Confidence.HIGH, RULE_BLOCK_ENTITY)
                    } else if (hasTileWrite && (mc.nameAsString == "saveWithId" || mc.nameAsString == "saveWithFullMetadata") && mc.arguments.isEmpty()) {
                        val oldName = mc.nameAsString
                        mc.setName("write")
                        mc.arguments.add(ObjectCreationExpr(null, ClassOrInterfaceType(null, nbtTypeName), NodeList()))
                        if (nbtTypeName == "CompoundNBT") neededImports += "net.minecraft.nbt.CompoundNBT"
                        changes += Change(rel, line, "Backport BlockEntity#$oldName() to TileEntity#write(new CompoundNBT())", "$oldName()", "write(new CompoundNBT())", Confidence.HIGH, RULE_BLOCK_ENTITY)
                    } else if (hasTileWrite && mc.nameAsString == "saveWithoutMetadata" && mc.arguments.isEmpty()) {
                        val enclosingMd = mc.findAncestor(MethodDeclaration::class.java).orElse(null)
                        if (enclosingMd != null && enclosingMd.nameAsString == "getUpdateTag" && enclosingMd.parameters.isEmpty()) {
                            mc.setName("write")
                            mc.arguments.add(ObjectCreationExpr(null, ClassOrInterfaceType(null, nbtTypeName), NodeList()))
                            if (nbtTypeName == "CompoundNBT") neededImports += "net.minecraft.nbt.CompoundNBT"
                            changes += Change(rel, line, "Backport BlockEntity#getUpdateTag() saveWithoutMetadata() to TileEntity#write(new CompoundNBT())", "saveWithoutMetadata()", "write(new CompoundNBT())", Confidence.HIGH, RULE_BLOCK_ENTITY)
                        } else {
                            errors += "$rel:$line: [NON_LOSSLESS_FEATURE] BlockEntity#saveWithoutMetadata() outside getUpdateTag() omits id/x/y/z metadata which 1.16.5 TileEntity#write(CompoundNBT) includes"
                        }
                    }
                }
            }

            // EntityBlock / BaseEntityBlock: newBlockEntity(BlockPos pos, BlockState state) -> createNewTileEntity(IBlockReader worldIn)
            val isEntityBlock = "net.minecraft.world.level.block.EntityBlock" in ancs ||
                "net.minecraft.world.level.block.BaseEntityBlock" in ancs
            if (isEntityBlock && targetIndex.has("net.minecraft.world.IBlockReader")) {
                for (md in cls.methods) {
                    if (md.nameAsString != "newBlockEntity" || md.parameters.size != 2) continue
                    val p0 = md.parameters[0].nameAsString
                    val p1 = md.parameters[1].nameAsString
                    val line = md.begin.map { it.line }.orElse(1)
                    val bodyNames = md.body.map { b -> b.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() }.orElse(emptySet())
                    if (p0 in bodyNames || p1 in bodyNames) {
                        errors += "$rel:$line: [NON_LOSSLESS_FEATURE] EntityBlock#newBlockEntity uses BlockPos/BlockState directly in body; cannot losslessly map to 1.16.5 ITileEntityProvider#createNewTileEntity(IBlockReader)"
                        continue
                    }
                    md.setName("createNewTileEntity")
                    md.parameters.clear()
                    md.parameters.add(Parameter(ClassOrInterfaceType(null, "IBlockReader"), "worldIn"))
                    neededImports += "net.minecraft.world.IBlockReader"
                    changes += Change(rel, line, "Backport EntityBlock#newBlockEntity(BlockPos, BlockState) to ITileEntityProvider#createNewTileEntity(IBlockReader)", "newBlockEntity", "createNewTileEntity", Confidence.HIGH, RULE_BLOCK_ENTITY)
                }
            }
        }
    }

    private fun rewriteJava8StdlibCalls(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
    ) {
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val line = mc.begin.map { it.line }.orElse(1)
            val scope = mc.scope.orElse(null) ?: continue
            val name = mc.nameAsString

            // Java 16 Stream#toList() -> Collections.unmodifiableList(stream.collect(Collectors.toList()))
            if (name == "toList" && mc.arguments.isEmpty()) {
                val scopeType = runCatching { scope.calculateResolvedType() }.getOrNull()
                if (scopeType is ResolvedReferenceType && scopeType.qualifiedName == "java.util.stream.Stream") {
                    val replacement = StaticJavaParser.parseExpression<Expression>(
                        "Collections.unmodifiableList(${scope}.collect(Collectors.toList()))",
                    )
                    mc.replace(replacement)
                    neededImports += "java.util.Collections"
                    neededImports += "java.util.stream.Collectors"
                    changes += Change(rel, line, "Downlevel Java 16 Stream#toList() to Java 8 Collections.unmodifiableList(collect(Collectors.toList()))", ".toList()", "Collections.unmodifiableList(...collect(Collectors.toList()))", Confidence.HIGH, RULE_JAVA8_STDLIB)
                    continue
                }
            }

            // Java 11 String#isBlank() -> str.trim().isEmpty()
            if (name == "isBlank" && mc.arguments.isEmpty()) {
                val scopeType = runCatching { scope.calculateResolvedType() }.getOrNull()
                if (scopeType is ResolvedReferenceType && scopeType.qualifiedName == "java.lang.String") {
                    val replacement = StaticJavaParser.parseExpression<Expression>("(${scope}).trim().isEmpty()")
                    mc.replace(replacement)
                    changes += Change(rel, line, "Downlevel Java 11 String#isBlank() to Java 8 trim().isEmpty()", ".isBlank()", ".trim().isEmpty()", Confidence.HIGH, RULE_JAVA8_STDLIB)
                    continue
                }
            }

            // Java 11 Optional#isEmpty() -> !opt.isPresent()
            if (name == "isEmpty" && mc.arguments.isEmpty()) {
                val scopeType = runCatching { scope.calculateResolvedType() }.getOrNull()
                if (scopeType is ResolvedReferenceType && scopeType.qualifiedName == "java.util.Optional") {
                    val presentCall = MethodCallExpr(scope.clone(), "isPresent")
                    mc.replace(UnaryExpr(presentCall, UnaryExpr.Operator.LOGICAL_COMPLEMENT))
                    changes += Change(rel, line, "Downlevel Java 11 Optional#isEmpty() to Java 8 !isPresent()", ".isEmpty()", "!.isPresent()", Confidence.HIGH, RULE_JAVA8_STDLIB)
                    continue
                }
            }

            // Java 9 List.of(...) / Set.of(...)
            if (name == "of" && scope is NameExpr) {
                val scopeFqn = simpleToOldFqn[scope.nameAsString]
                if (scope.nameAsString == "List" && (scopeFqn == null || scopeFqn == "java.util.List")) {
                    val args = mc.arguments
                    val exprStr = when (args.size) {
                        0 -> "Collections.emptyList()"
                        1 -> "Collections.singletonList(${args[0]})"
                        else -> "Collections.unmodifiableList(Arrays.asList(${args.joinToString(", ")}))"
                    }
                    mc.replace(StaticJavaParser.parseExpression<Expression>(exprStr))
                    neededImports += "java.util.Collections"
                    if (args.size > 1) neededImports += "java.util.Arrays"
                    changes += Change(rel, line, "Downlevel Java 9 List.of(...) to Java 8 unmodifiable list", "List.of(...)", exprStr, Confidence.HIGH, RULE_JAVA8_STDLIB)
                    continue
                }
                if (scope.nameAsString == "Set" && (scopeFqn == null || scopeFqn == "java.util.Set")) {
                    val args = mc.arguments
                    val exprStr = when (args.size) {
                        0 -> "Collections.emptySet()"
                        1 -> "Collections.singleton(${args[0]})"
                        else -> "Collections.unmodifiableSet(new HashSet<>(Arrays.asList(${args.joinToString(", ")})))"
                    }
                    mc.replace(StaticJavaParser.parseExpression<Expression>(exprStr))
                    neededImports += "java.util.Collections"
                    if (args.size > 1) {
                        neededImports += "java.util.Arrays"
                        neededImports += "java.util.HashSet"
                    }
                    changes += Change(rel, line, "Downlevel Java 9 Set.of(...) to Java 8 unmodifiable set", "Set.of(...)", exprStr, Confidence.HIGH, RULE_JAVA8_STDLIB)
                    continue
                }
                if (scope.nameAsString == "Path" && scopeFqn == "java.nio.file.Path") {
                    val exprStr = "Paths.get(${mc.arguments.joinToString(", ")})"
                    mc.replace(StaticJavaParser.parseExpression<Expression>(exprStr))
                    neededImports += "java.nio.file.Paths"
                    changes += Change(rel, line, "Downlevel Java 11 Path.of(...) to Java 8 Paths.get(...)", "Path.of(...)", exprStr, Confidence.HIGH, RULE_JAVA8_STDLIB)
                    continue
                }
            }
        }
    }

    internal data class PostResolveExprEdit(
        val call: MethodCallExpr,
        val buildReplacement: () -> Expression,
        val description: String,
        val before: String,
        val after: String,
        val ruleId: String,
    )

    /**
     * Plans expression rewrites AFTER step 3/4 field & method planning (against intact 1.18.2 AST)
     * and applies them in step 6 AFTER field/method renames so chained accesses like
     * `player.getAbilities().instabuild` resolve `instabuild -> isCreativeMode` cleanly.
     */
    fun planPostResolveExprRewrites(
        cu: CompilationUnit,
        rel: Path,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        ancestorsOf: (String) -> List<String>,
        typeFqn: (CompilationUnit, ClassOrInterfaceDeclaration) -> String,
        resolveOwner: (Expression) -> String?,
        neededImports: MutableSet<String>,
        errors: MutableList<String>,
        refusals: MutableList<RuleRefusal>,
    ): List<PostResolveExprEdit> {
        val edits = mutableListOf<PostResolveExprEdit>()
        val hasRotYaw = targetIndex.findField("net.minecraft.entity.Entity", "rotationYaw") != null
        val hasRotPitch = targetIndex.findField("net.minecraft.entity.Entity", "rotationPitch") != null
        val hasRemoved = targetIndex.findField("net.minecraft.entity.Entity", "removed") != null
        val hasAbilities = targetIndex.findField("net.minecraft.entity.player.PlayerEntity", "abilities") != null
        val hasInventory = targetIndex.findField("net.minecraft.entity.player.PlayerEntity", "inventory") != null
        val hasOutsideBuildHeight = targetIndex.findMethodByArity("net.minecraft.world.World", "isOutsideBuildHeight", 1)
            .any { it.desc == "(Lnet/minecraft/util/math/BlockPos;)Z" }

        for (mc in cu.findAll(MethodCallExpr::class.java)) {
            val name = mc.nameAsString
            val arity = mc.arguments.size
            val scope = mc.scope.orElse(null)
            val line = mc.begin.map { it.line }.orElse(1)

            // LevelHeightAccessor#isOutsideBuildHeight(BlockPos) -> static World.isOutsideBuildHeight(BlockPos)
            if (hasOutsideBuildHeight && name == "isOutsideBuildHeight" && arity == 1 && scope != null) {
                val owner = resolveOwner(scope)
                val binOwner = owner?.let { sourceIndex.resolveBinaryName(it) ?: it }
                if (binOwner != null && (binOwner == "net.minecraft.world.level.LevelHeightAccessor" || sourceIndex.isSubtype(binOwner, "net.minecraft.world.level.LevelHeightAccessor"))) {
                    if (scope !is NameExpr && scope !is FieldAccessExpr && scope !is ThisExpr) {
                        errors += "$rel:$line: [EVALUATION_ORDER_UNSAFE] isOutsideBuildHeight receiver '$scope' may have side effects; cannot safely drop receiver for static World.isOutsideBuildHeight(pos)"
                        continue
                    }
                    neededImports += "net.minecraft.world.World"
                    edits += PostResolveExprEdit(
                        mc,
                        { MethodCallExpr(NameExpr("World"), "isOutsideBuildHeight", NodeList.nodeList(mc.arguments[0].clone())) },
                        "Backport LevelHeightAccessor#isOutsideBuildHeight(BlockPos) to static World.isOutsideBuildHeight(BlockPos)",
                        "$scope.isOutsideBuildHeight(...)",
                        "World.isOutsideBuildHeight(...)",
                        RULE_WORLD_BUILD_HEIGHT,
                    )
                    continue
                }
            }

            // Forge 40 exposes a record where Forge 36 had immutable public fields.
            // Only a value read survives this change of expression category.
            val descriptor = checkResultComponents[name]
            if (descriptor != null && scope != null) {
                val selected = runCatching { mc.resolve().declaringType().qualifiedName }.getOrNull()
                val owner = selected?.let { sourceIndex.resolveBinaryName(it) ?: it }
                if (owner != null && owner != CHECK_RESULT) continue
                if (resolveOwner(scope) != CHECK_RESULT) continue
                fun refuse(reason: String) {
                    refusals += RuleRefusal(RULE_CHECK_RESULT, rel, line, reason)
                }
                val method = sourceIndex.declaredMethods(CHECK_RESULT).singleOrNull { it.name == name }
                val field = targetIndex.declaredFields(CHECK_RESULT).singleOrNull { it.name == name }
                if (sourceIndex.classes[CHECK_RESULT]?.superName != "java.lang.Record" ||
                    method == null || !method.isPublic || method.isStatic || method.desc != "()$descriptor" ||
                    targetIndex.classes[CHECK_RESULT]?.isPublic != true ||
                    field == null || !field.isPublic || field.isStatic || field.flags and AccessFlag.FINAL == 0 ||
                    field.desc != descriptor || method.signature?.removePrefix("()") != field.signature ||
                    targetIndex.findMethodsByName(CHECK_RESULT, name).isNotEmpty()
                ) {
                    refuse("[MISSING_TARGET_SDK] cannot verify Forge CheckResult.$name() -> $name field")
                    continue
                }
                val valueRead = when (val parent = mc.parentNode.orElse(null)) {
                    is VariableDeclarator, is ReturnStmt, is BinaryExpr, is FieldAccessExpr,
                    is MethodCallExpr, is ObjectCreationExpr -> true
                    is AssignExpr -> parent.value === mc
                    else -> false
                }
                if (!valueRead || arity != 0 || mc.typeArguments.isPresent ||
                    mc.comment.isPresent || mc.allContainedComments.isNotEmpty()
                ) {
                    refuse("[NON_LOSSLESS_FEATURE] expected a simple value read of Forge CheckResult.$name()")
                    continue
                }
                edits += PostResolveExprEdit(
                    mc, { FieldAccessExpr(mc.scope.get().clone(), name) },
                    "Read Forge version-check result from its 1.16.5 field", "$name()", name, RULE_CHECK_RESULT,
                )
                continue
            }

            // Entity / Player getter-to-field backports
            if (name !in setOf("getYRot", "getXRot", "setYRot", "setXRot", "isRemoved", "getAbilities", "getInventory")) continue
            val owner: String? = if (scope != null) {
                resolveOwner(scope)
            } else {
                val encl = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                encl?.let { typeFqn(cu, it) }
            }
            if (owner == null) continue
            val ancs = ancestorsOf(owner)
            val isPlayer = owner == "net.minecraft.world.entity.player.Player" ||
                "net.minecraft.world.entity.player.Player" in ancs ||
                sourceIndex.isSubtype(owner, "net.minecraft.world.entity.player.Player")
            val isEntity = isPlayer || owner == "net.minecraft.world.entity.Entity" ||
                "net.minecraft.world.entity.Entity" in ancs ||
                sourceIndex.isSubtype(owner, "net.minecraft.world.entity.Entity")
            if (!isEntity) continue

            fun fieldAccessBuilder(fieldName: String): () -> Expression = {
                val curScope = mc.scope.orElse(null)
                if (curScope != null) FieldAccessExpr(curScope.clone(), fieldName) else NameExpr(fieldName)
            }

            when {
                name == "getYRot" && arity == 0 && hasRotYaw -> edits += PostResolveExprEdit(
                    mc, fieldAccessBuilder("rotationYaw"), "Backport Entity#getYRot() to Entity#rotationYaw", "getYRot()", "rotationYaw", RULE_ENTITY_FIELD_GETTERS,
                )
                name == "getXRot" && arity == 0 && hasRotPitch -> edits += PostResolveExprEdit(
                    mc, fieldAccessBuilder("rotationPitch"), "Backport Entity#getXRot() to Entity#rotationPitch", "getXRot()", "rotationPitch", RULE_ENTITY_FIELD_GETTERS,
                )
                name == "isRemoved" && arity == 0 && hasRemoved -> edits += PostResolveExprEdit(
                    mc, fieldAccessBuilder("removed"), "Backport Entity#isRemoved() to Entity#removed", "isRemoved()", "removed", RULE_ENTITY_FIELD_GETTERS,
                )
                name == "getAbilities" && arity == 0 && isPlayer && hasAbilities -> edits += PostResolveExprEdit(
                    mc, fieldAccessBuilder("abilities"), "Backport Player#getAbilities() to PlayerEntity#abilities", "getAbilities()", "abilities", RULE_ENTITY_FIELD_GETTERS,
                )
                name == "getInventory" && arity == 0 && isPlayer && hasInventory -> edits += PostResolveExprEdit(
                    mc, fieldAccessBuilder("inventory"), "Backport Player#getInventory() to PlayerEntity#inventory", "getInventory()", "inventory", RULE_ENTITY_FIELD_GETTERS,
                )
                name == "setYRot" && arity == 1 && hasRotYaw && mc.parentNode.orElse(null) is ExpressionStmt -> edits += PostResolveExprEdit(
                    mc, { AssignExpr(fieldAccessBuilder("rotationYaw")(), mc.arguments[0].clone(), AssignExpr.Operator.ASSIGN) }, "Backport Entity#setYRot(float) to Entity#rotationYaw =", "setYRot(...)", "rotationYaw = ...", RULE_ENTITY_FIELD_GETTERS,
                )
                name == "setXRot" && arity == 1 && hasRotPitch && mc.parentNode.orElse(null) is ExpressionStmt -> edits += PostResolveExprEdit(
                    mc, { AssignExpr(fieldAccessBuilder("rotationPitch")(), mc.arguments[0].clone(), AssignExpr.Operator.ASSIGN) }, "Backport Entity#setXRot(float) to Entity#rotationPitch =", "setXRot(...)", "rotationPitch = ...", RULE_ENTITY_FIELD_GETTERS,
                )
            }
        }
        return edits
    }

    /** Only the vanilla super dispatch can discard an unobserved, forwarded state parameter. */
    private fun rewriteBlockFallOn(
        cu: CompilationUnit,
        rel: Path,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        ancestorsOf: (String) -> List<String>,
        directSuperOf: (String) -> String?,
        typeFqn: (CompilationUnit, ClassOrInterfaceDeclaration) -> String,
        resolveOwner: (Expression) -> String?,
        resolveTypeFqn: (ClassOrInterfaceType?) -> String?,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        if (targetIndex.findMethodByArity("net.minecraft.block.Block", "onFallenUpon", 4).isEmpty()) return

        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val fqn = typeFqn(cu, cls)
            if ("net.minecraft.world.level.block.Block" !in ancestorsOf(fqn)) continue
            for (md in cls.methods) {
                if (md.isStatic || md.nameAsString != "fallOn" || md.parameters.size != 5) continue
                val p0Fqn = resolveTypeFqn(md.parameters[0].type as? ClassOrInterfaceType)
                val p1Fqn = resolveTypeFqn(md.parameters[1].type as? ClassOrInterfaceType)
                val p2Fqn = resolveTypeFqn(md.parameters[2].type as? ClassOrInterfaceType)
                val p3Fqn = resolveTypeFqn(md.parameters[3].type as? ClassOrInterfaceType)
                val p4Prim = md.parameters[4].type.asString()
                if (p0Fqn != "net.minecraft.world.level.Level" ||
                    p1Fqn != "net.minecraft.world.level.block.state.BlockState" ||
                    p2Fqn != "net.minecraft.core.BlockPos" ||
                    p3Fqn != "net.minecraft.world.entity.Entity" ||
                    p4Prim != "float"
                ) continue

                val line = md.begin.map { it.line }.orElse(1)
                val stateName = md.parameters[1].nameAsString
                val body = md.body.orElse(null)
                val superTarget = directSuperOf(fqn)?.let { parent ->
                    sourceIndex.findMethod(parent, "fallOn",
                        "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/state/BlockState;" +
                            "Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;F)")
                }
                val forwarded = body?.findAll(MethodCallExpr::class.java).orEmpty().filter { call ->
                    call.nameAsString == "fallOn" && call.arguments.size == 5 &&
                        call.scope.orElse(null) is SuperExpr && superTarget?.owner == "net.minecraft.world.level.block.Block" &&
                        superTarget.desc.endsWith(")V") && !superTarget.isStatic &&
                        call.findAncestor(MethodDeclaration::class.java).orElse(null) === md &&
                        (call.arguments[1] as? NameExpr)?.nameAsString == stateName
                }
                if (body == null || body.findAll(NameExpr::class.java).any { ref ->
                        ref.nameAsString == stateName && forwarded.none { it.arguments[1] === ref }
                    }
                ) {
                    errors += "$rel:$line: [NON_LOSSLESS_FEATURE] fallOn observes supplied BlockState; a fresh world lookup is not equivalent"
                    continue
                }
                for (call in forwarded) {
                    call.setName("onFallenUpon")
                    call.arguments.removeAt(1)
                }

                md.parameters.removeAt(1)
                md.setName("onFallenUpon")
                changes += Change(
                    rel,
                    line,
                    "Backport Block#fallOn(Level, BlockState, BlockPos, Entity, float) to Block#onFallenUpon(World, BlockPos, Entity, float)",
                    "fallOn(Level, BlockState, BlockPos, Entity, float)",
                    "onFallenUpon(World, BlockPos, Entity, float)",
                    Confidence.HIGH,
                    RULE_COMMON_IDIOMS,
                )
            }
        }

        // Even a side-effect-free name can hold a pre-mutation snapshot.
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "fallOn" || mc.arguments.size != 5) continue
            val scope = mc.scope.orElse(null)
            val owner = if (scope != null) resolveOwner(scope)?.let { sourceIndex.resolveBinaryName(it) ?: it }
            else mc.findAncestor(ClassOrInterfaceDeclaration::class.java).map { typeFqn(cu, it) }.orElse(null)
            if (owner == null) continue
            val isBlock = owner == "net.minecraft.world.level.block.Block" ||
                "net.minecraft.world.level.block.Block" in ancestorsOf(owner) ||
                sourceIndex.isSubtype(owner, "net.minecraft.world.level.block.Block")
            if (!isBlock) continue
            val line = mc.begin.map { it.line }.orElse(1)
            val stArg = mc.arguments[1]
            if (!isSideEffectFreeRef(stArg)) {
                errors += "$rel:$line: [EVALUATION_ORDER_UNSAFE] Block#fallOn(...) BlockState argument '$stArg' may have side effects"
                continue
            }
            errors += "$rel:$line: [NON_LOSSLESS_FEATURE] explicit Block#fallOn cannot preserve supplied BlockState '$stArg' on 1.16.5"
        }
    }

    private fun isSideEffectFreeRef(expr: Expression): Boolean = when (expr) {
        is NameExpr, is ThisExpr, is BooleanLiteralExpr -> true
        is FieldAccessExpr -> isSideEffectFreeRef(expr.scope)
        is EnclosedExpr -> isSideEffectFreeRef(expr.inner)
        else -> false
    }

    /**
     * Losslessly backports 5-arg Forge 1.18.2 `Screen#renderComponentTooltip(PoseStack, List<Component>, int, int, Font)`
     * to 4-arg 1.16.5 `Screen#func_243308_b(MatrixStack, List<ITextComponent>, int, int)` ONLY when the 5th `Font`
     * argument is provably the default `Minecraft#font` or `Screen#font` (preserving exact rendering); fails closed
     * for custom or side-effectful `Font` arguments.
     */
    private fun rewriteScreenRenderComponentTooltip(
        cu: CompilationUnit,
        rel: Path,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        ancestorsOf: (String) -> List<String>,
        typeFqn: (CompilationUnit, ClassOrInterfaceDeclaration) -> String,
        resolveOwner: (Expression) -> String?,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        val hasTarget4Arg = targetIndex.findMethodByArity("net.minecraft.client.gui.screen.Screen", "func_243308_b", 4).isNotEmpty()

        fun isMinecraftInstance(expr: Expression): Boolean {
            val call = expr as? MethodCallExpr ?: return false
            if (call.nameAsString != "getInstance" || call.arguments.isNotEmpty()) return false
            return runCatching {
                val method = call.resolve()
                method.isStatic && method.declaringType().qualifiedName == "net.minecraft.client.Minecraft" &&
                    method.returnType.asReferenceType().qualifiedName == "net.minecraft.client.Minecraft"
            }.getOrDefault(false)
        }

        fun isSingletonLocal(name: NameExpr): Boolean {
            val declaration = runCatching { name.resolve().toAst().orElse(null) }.getOrNull()
            val variable = when (declaration) {
                is VariableDeclarator -> declaration
                is com.github.javaparser.ast.expr.VariableDeclarationExpr ->
                    declaration.variables.singleOrNull { it.nameAsString == name.nameAsString }
                else -> null
            } ?: return false
            val local = variable.parentNode.orElse(null) as? com.github.javaparser.ast.expr.VariableDeclarationExpr
                ?: return false
            val initializer = variable.initializer.orElse(null) ?: return false
            val method = local.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
            val stable = local.isFinal || method.findAll(AssignExpr::class.java).none {
                (it.target as? NameExpr)?.nameAsString == name.nameAsString
            }
            return stable && isMinecraftInstance(initializer)
        }
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "renderComponentTooltip" || mc.arguments.size != 5) continue
            val scope = mc.scope.orElse(null)
            val owner = if (scope != null) {
                resolveOwner(scope)?.let { sourceIndex.resolveBinaryName(it) ?: it }
            } else {
                mc.findAncestor(ClassOrInterfaceDeclaration::class.java).map { typeFqn(cu, it) }.orElse(null)
            }
            val isScreen = owner != null && (
                owner == "net.minecraft.client.gui.screens.Screen" ||
                    "net.minecraft.client.gui.screens.Screen" in ancestorsOf(owner) ||
                    sourceIndex.isSubtype(owner, "net.minecraft.client.gui.screens.Screen")
                )
            if (!isScreen) continue

            val fontArg = mc.arguments[4]
            val line = mc.begin.map { it.line }.orElse(1)
            val field = runCatching {
                when (fontArg) {
                    is NameExpr -> fontArg.resolve()
                    is FieldAccessExpr -> fontArg.resolve()
                    else -> null
                }?.asField()
            }.getOrNull()
            val fieldOwner = field?.let { runCatching { it.declaringType().qualifiedName }.getOrNull() }
            val receiver = (fontArg as? FieldAccessExpr)?.scope
            val isDefaultFont = field?.name == "font" && fieldOwner != null &&
                sourceIndex.declaredFields(fieldOwner).any { it.name == "font" && !it.isStatic && it.desc == "Lnet/minecraft/client/gui/Font;" } &&
                when (fieldOwner) {
                    "net.minecraft.client.gui.screens.Screen" ->
                        ((receiver == null || receiver is ThisExpr && !receiver.typeName.isPresent) &&
                            (scope == null || scope is ThisExpr && !scope.typeName.isPresent)) ||
                            (receiver is NameExpr && receiver == scope)
                    "net.minecraft.client.Minecraft" ->
                        receiver is NameExpr && scope is FieldAccessExpr &&
                            (scope.scope == receiver || (isMinecraftInstance(scope.scope) && isSingletonLocal(receiver))) &&
                            scope.nameAsString == "screen" && runCatching {
                                scope.resolve().asField().declaringType().qualifiedName == fieldOwner
                            }.getOrDefault(false)
                    else -> false
                }
            if (!isDefaultFont) {
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] 5-arg Screen#renderComponentTooltip with custom/non-default Font '$fontArg' has no single-eval drop-in on 1.16.5 Screen"
                continue
            }
            if (!hasTarget4Arg) {
                errors += "$rel:$line: [MISSING_TARGET_SDK] Screen#func_243308_b/4 missing in 1.16.5 target SDK"
                continue
            }
            mc.setName("func_243308_b")
            mc.arguments.removeAt(4)
            changes += Change(
                rel,
                line,
                "Backport 5-arg Screen#renderComponentTooltip(..., defaultFont) to 4-arg Screen#func_243308_b(...)",
                "renderComponentTooltip(..., $fontArg)",
                "func_243308_b(...)",
                Confidence.HIGH,
                RULE_COMMON_IDIOMS,
            )
        }
    }
}

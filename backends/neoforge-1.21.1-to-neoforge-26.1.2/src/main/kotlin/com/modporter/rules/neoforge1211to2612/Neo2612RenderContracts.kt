package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import kotlin.io.path.isRegularFile

/**
 * Source-bound rendering contracts removed between NeoForge 21.1 and 26.1.2.
 *
 * This collaborator intentionally runs before broad type/member renames. It accepts only the old API owners and the
 * complete source shapes whose draw topology and pipeline state can be carried to 26.1.2 without guessing:
 *
 *  * AFTER_PARTICLES immediate POSITION_COLOR meshes become the concrete AfterTranslucentParticles event and draw
 *    through registered QUADS / TRIANGLE_STRIP pipelines. The pipeline owns the old defaultBlendFunc factors, disabled
 *    cull and read-only LEQUAL depth, uses the current model-view/projection, and selects the particles target with the
 *    target OutputTarget main-target fallback. RenderType#draw owns and closes each MeshData exactly once.
 *  * RenderType#lineStrip buffers become a fresh LegacyLineStrips adapter per getBuffer call. Adjacent completed source
 *    vertices are replayed as two logical LINES vertices; target BufferBuilder duplicates those to four physical
 *    vertices and six indices. A fresh adapter prevents strips from joining across getBuffer calls.
 *  * Camera#getNearPlane() retains the source window aspect, option FOV and fixed near distance independently of the
 *    target camera projection. Its compatible result can only be consumed through proven point methods or discarded.
 *  * DustParticleOptions(Vector3f,float) and Mth#color(float,float,float) evaluate each source argument once in generated
 *    helpers and preserve their distinct RGB / alpha-zero packing contracts.
 */
internal class Neo2612RenderContracts(
    private val project: Path,
    private val units: Collection<CompilationUnit>,
    private val types: TypeSolver,
    private val widenings: Neo2612AccessWidenings = Neo2612AccessWidenings(),
    private val mixins: Neo2612GeneratedMixins = Neo2612GeneratedMixins(),
    private val claimedMirrorEffects: (CompilationUnit) -> Boolean = { false }
) {
    companion object {
        private const val RENDER_STAGE = "net.neoforged.neoforge.client.event.RenderLevelStageEvent"
        private const val RENDER_SYSTEM = "com.mojang.blaze3d.systems.RenderSystem"
        private const val TESSELATOR = "com.mojang.blaze3d.vertex.Tesselator"
        private const val BUFFER_UPLOADER = "com.mojang.blaze3d.vertex.BufferUploader"
        private const val VERTEX_MODE = "com.mojang.blaze3d.vertex.VertexFormat.Mode"
        private const val DEFAULT_VERTEX_FORMAT = "com.mojang.blaze3d.vertex.DefaultVertexFormat"
        private const val CAMERA = "net.minecraft.client.Camera"
        private const val DISPATCHER = "net.minecraft.client.renderer.entity.EntityRenderDispatcher"
        private const val MULTI_BUFFER = "net.minecraft.client.renderer.MultiBufferSource"
        private const val OLD_RENDER_TYPE = "net.minecraft.client.renderer.RenderType"
        private const val LEVEL_RENDERER = "net.minecraft.client.renderer.LevelRenderer"
        private const val VERTEX_BUFFER = "com.mojang.blaze3d.vertex.VertexBuffer"
        private const val DUST = "net.minecraft.core.particles.DustParticleOptions"
        private const val DUST_TRANSITION = "net.minecraft.core.particles.DustColorTransitionOptions"
        private const val CATNIP_COLOR = "net.createmod.catnip.theme.Color"
        private const val MTH = "net.minecraft.util.Mth"
        private const val SKY_RENDERER_AT = "public net.minecraft.client.renderer.LevelRenderer skyRenderer"
        private const val WEATHER_RENDERER_AT = "public net.minecraft.client.renderer.LevelRenderer weatherEffectRenderer"
        private const val RAIN_SOUND_TIME_AT = "public net.minecraft.client.renderer.WeatherEffectRenderer rainSoundTime"
        private val STAGE_SUBCLASSES = mapOf(
            "AFTER_SKY" to "AfterSky",
            "AFTER_SOLID_BLOCKS" to "AfterOpaqueBlocks",
            "AFTER_CUTOUT_MIPPED_BLOCKS_BLOCKS" to "AfterOpaqueBlocks",
            "AFTER_CUTOUT_BLOCKS" to "AfterOpaqueBlocks",
            "AFTER_ENTITIES" to "AfterOpaqueFeatures",
            "AFTER_BLOCK_ENTITIES" to "AfterOpaqueBlocks",
            "AFTER_TRANSLUCENT_BLOCKS" to "AfterTranslucentBlocks",
            "AFTER_TRIPWIRE_BLOCKS" to "AfterTranslucentBlocks",
            "AFTER_PARTICLES" to "AfterTranslucentParticles",
            "AFTER_WEATHER" to "AfterWeather",
            "AFTER_LEVEL" to "AfterLevel"
        )
        val names = listOf(RENDER_STAGE, BUFFER_UPLOADER, OLD_RENDER_TYPE, CAMERA, DUST, DUST_TRANSITION, MTH,
            LEVEL_RENDERER, VERTEX_BUFFER,
            "getNearPlane", "lineStrip", "drawWithShader", "skyBuffer", "darkBuffer", "rainSoundTime",
            "starBuffer", "cloudBuffer", "prevCloudsType", "generateClouds", "callBuildClouds", "buildClouds",
            "useFancyGraphics", "ON_OSX", "renderLineBox", "resetProjectionMatrix", "lightTexture",
            "setShaderTexture", "Minecraft", "GameRenderer", "RenderSystem",
            "ShaderInstance", "RegisterShadersEvent", "Uniform", "RenderStateShard",
            "DimensionSpecialEffects", "RegisterDimensionSpecialEffectsEvent", "DimensionSpecialEffectsManager",
            "FogRenderer", "GlStateManager", "_setShaderTexture", "useShaderTransparency",
            "getRenderDistance", "getSkyColor", "effects", "setTextureMatrix", "NEW_ENTITY",
            "RegisterGuiLayersEvent", "getPositionShader", "getShader", "setShader", "setShaderColor",
            "CubicSampler", "getCloudsType", "getDarkenWorldAmount", "clouds", "cloudsDepthOnly",
            "setupRenderState", "clearRenderState", "getSunAngle", "getStarBrightness", "getBrightness",
            "depthMask", "disableCull", "enableCull", "enableDepthTest", "disableDepthTest", "cutout",
            "getBlockPosition", "fromRGB24", "getCloudColor")
    }

    private val owner by lazy { requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
        "Render contracts need a literal mod_id or rootProject.name"
    } }
    private val modId = Neo2612ModMetadata.modIdOrNull(project)
    private val hasLegacyCustomRenderTypes by lazy { Neo2612LegacyRenderTypes.cutoutPipeline(project, units.toList()) != null }
    private val pkg by lazy { "com.modporter.generated.$owner.v2612.client" }
    private val worldHelper by lazy { "$pkg.LegacyWorldGeometry" }
    private val lineHelper by lazy { "$pkg.LegacyLineStrips" }
    private val colorHelper by lazy { "$pkg.LegacyRenderColors" }
    private val cameraHelper by lazy { "$pkg.LegacyCameraPlane" }
    private val vboHelper by lazy { "$pkg.LegacyVertexBuffer" }
    private val lightTextureHelper by lazy { "$pkg.LegacyLightTexture" }
    private val customDimEffectsHelper by lazy { "$pkg.LegacyCustomDimensionEffects" }
    private val skyCloudsHelper by lazy { "$pkg.LegacySkyCloudsCompat" }
    private val rgbHelper by lazy { "com.modporter.generated.$owner.v2612.PackedRgb" }
    private val shaderHelper by lazy { "$pkg.LegacyShaderInstance" }
    private val uniformHelper by lazy { "$pkg.LegacyUniform" }
    private val registerShadersHelper by lazy { "$pkg.LegacyRegisterShadersEvent" }
    private val renderStateHelper by lazy { "$pkg.LegacyRenderStateShard" }
    private var worldUsed = false
    private var lineUsed = false
    internal val generatedLineHelper: String? get() = if (lineUsed) lineHelper else null
    private var colorUsed = false
    private var cameraUsed = false
    private var vboUsed = false
    private var lightTextureUsed = false
    internal fun markLightTextureUsed() { lightTextureUsed = true }
    private var customDimEffectsUsed = false
    private var skyCloudsUsed = false
    private var rgbUsed = false
    private var shaderUsed = false
    internal fun markShaderUsed() { shaderUsed = true }
    internal fun markVboAndSkyCloudsUsed() {
        vboUsed = true
        skyCloudsUsed = true
    }
    private var uniformUsed = false
    private var registerShadersUsed = false
    private var renderStateShardUsed = false
    private val worldHandled = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodDeclaration, Boolean>())
    private val stageHandledCalls = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Node, Boolean>())
    private val touchedUnits = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CompilationUnit, Boolean>())
    private val lateSkyTexUnits = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CompilationUnit, Boolean>())
    private val lateFieldRemovals = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<FieldDeclaration, Boolean>())
    private val lateCustomRenderTypeClasses = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
    private val lateRenderStateShardUnits = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CompilationUnit, Boolean>())
    private val report = mutableListOf<ReportNote>()

    private data class LevelRendererAccMember(
        val ifaceFqn: String?,
        val ifaceSimpleName: String,
        val methodName: String,
        val paramCount: Int,
        val helperMethod: String,
        val isSetter: Boolean,
        val isBuildClouds: Boolean
    )

    private val levelRendererAccMembers: List<LevelRendererAccMember> by lazy { collectLevelRendererAccMembers() }

    private fun collectLevelRendererAccMembers(): List<LevelRendererAccMember> {
        val lrAccTargets = mapOf(
            "skyBuffer" to "getSkyBuffer",
            "darkBuffer" to "getDarkBuffer",
            "starBuffer" to "getStarBuffer",
            "cloudBuffer" to "CloudBuffer",
            "prevCloudsType" to "PrevCloudsType",
            "generateClouds" to "GenerateClouds"
        )
        val out = mutableListOf<LevelRendererAccMember>()
        for (u in units) {
            for (iface in u.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (!iface.isInterface) continue
                val mixin = iface.annotations.firstOrNull { it.nameAsString.endsWith("Mixin") } ?: continue
                val targetsLevelRenderer = mixin.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).any {
                    runCatching { it.type.resolve().describe() }.getOrNull() == LEVEL_RENDERER || it.type.asString() == "LevelRenderer"
                }
                if (!targetsLevelRenderer) continue
                val ifaceFqn = iface.fullyQualifiedName.orElse(null)
                val ifaceSimple = iface.nameAsString
                for (m in iface.methods) {
                    val accAnn = m.annotations.firstOrNull { it.nameAsString.endsWith("Accessor") }
                    val invAnn = m.annotations.firstOrNull { it.nameAsString.endsWith("Invoker") }
                    if (accAnn != null) {
                        val accTarget = when (accAnn) {
                            is com.github.javaparser.ast.expr.SingleMemberAnnotationExpr ->
                                (accAnn.memberValue as? com.github.javaparser.ast.expr.StringLiteralExpr)?.asString()
                            is com.github.javaparser.ast.expr.NormalAnnotationExpr ->
                                accAnn.pairs.firstOrNull { it.nameAsString == "value" }?.value?.let {
                                    (it as? com.github.javaparser.ast.expr.StringLiteralExpr)?.asString()
                                }
                            else -> null
                        }
                        val helperBase = lrAccTargets[accTarget] ?: continue
                        val isSetter = m.type.isVoidType && m.parameters.size == 1
                        if (!m.type.isVoidType && m.parameters.isNotEmpty()) continue
                        val helperMethod = when (accTarget) {
                            "skyBuffer", "darkBuffer", "starBuffer" -> if (isSetter) null else helperBase
                            "generateClouds" -> if (isSetter) "setGenerateClouds" else "isGenerateClouds"
                            else -> if (isSetter) "set$helperBase" else "get$helperBase"
                        } ?: continue
                        out += LevelRendererAccMember(
                            ifaceFqn = ifaceFqn,
                            ifaceSimpleName = ifaceSimple,
                            methodName = m.nameAsString,
                            paramCount = m.parameters.size,
                            helperMethod = helperMethod,
                            isSetter = isSetter,
                            isBuildClouds = false
                        )
                    } else if (invAnn != null && (m.nameAsString == "callBuildClouds" || m.nameAsString == "buildClouds") && m.parameters.size == 5) {
                        out += LevelRendererAccMember(
                            ifaceFqn = ifaceFqn,
                            ifaceSimpleName = ifaceSimple,
                            methodName = m.nameAsString,
                            paramCount = 5,
                            helperMethod = "buildClouds",
                            isSetter = false,
                            isBuildClouds = true
                        )
                    }
                }
            }
        }
        return out
    }

    fun plan(unit: CompilationUnit, reprints: MutableList<Expression> = mutableListOf()): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        planWorld(unit, actions)
        Neo2612BlockQuadSubmissions.plan(unit)?.let { actions += it; touchedUnits += unit }
        val primitives = Neo2612GuiPrimitives.plan(unit)
        if (primitives.isNotEmpty()) {
            actions += primitives
            touchedUnits += unit
        }
        planGuiTextureInputs(unit, actions)
        planWeatherAndMultiStageEvents(unit, actions)
        planStageEvents(unit, actions)
        planWorldUtilities(unit, actions)
        planLineAndCamera(unit, actions)
        planColors(unit, actions)
        planLevelRendererAndVertexBuffers(unit, actions)
        planCelestialMoonPhases(unit, actions)
        planBatchA26RenderContracts(unit, reprints, actions)
        planItemFrustum(unit, actions)
        return actions
    }

    fun retires(unit: CompilationUnit): Boolean {
        val type = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (!type.isInterface) return false
        if (type.getAnnotationByName("Mixin").orElse(null)?.toString() != "@Mixin(LevelRenderer.class)") return false
        if (type.methods.isEmpty() || type.methods.any { m ->
                m.typeAsString != "Frustum" || m.parameters.isNotEmpty() ||
                    m.getAnnotationByName("Accessor").orElse(null)?.toString() !in setOf("@Accessor(\"cullingFrustum\")", "@Accessor(\"capturedFrustum\")")
            }) return false
        val fqn = type.fullyQualifiedName.orElse(null) ?: return false
        mixins.retireMainRegistration(project, fqn)
        return true
    }

    private fun planItemFrustum(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val frustumAccessors = units.mapNotNull { u ->
            val type = u.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return@mapNotNull null
            if (!type.isInterface || type.getAnnotationByName("Mixin").orElse(null)?.toString() != "@Mixin(LevelRenderer.class)") return@mapNotNull null
            val byTarget = type.methods.associate { m ->
                m.getAnnotationByName("Accessor").orElse(null)?.toString() to m.nameAsString
            }
            val culling = byTarget["@Accessor(\"cullingFrustum\")"] ?: return@mapNotNull null
            val captured = byTarget["@Accessor(\"capturedFrustum\")"] ?: return@mapNotNull null
            if (byTarget.size != type.methods.size || type.methods.any { it.typeAsString != "Frustum" || it.parameters.isNotEmpty() }) return@mapNotNull null
            type.nameAsString to Triple(type.fullyQualifiedName.orElseThrow(), captured, culling)
        }.toMap()
        if (frustumAccessors.isEmpty()) return
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            val stmts = method.body.orElse(null)?.statements ?: continue
            for (i in 0 until stmts.size - 1) {
                val stmt1 = stmts[i]
                val exprStmt = stmt1 as? ExpressionStmt ?: continue
                val varDecl = (exprStmt.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr)?.variables?.singleOrNull() ?: continue
                val accInfo = frustumAccessors[varDecl.typeAsString] ?: continue
                val cast = varDecl.initializer.orElse(null) as? CastExpr ?: continue
                if (cast.expression.toString() != "Minecraft.getInstance().levelRenderer") continue
                val (_, capturedGetter, cullingGetter) = accInfo
                val varName = varDecl.nameAsString
                val stmt2 = stmts[i + 1]
                if (stmt2.toString() != "Frustum frustum = $varName.$capturedGetter() != null ? $varName.$capturedGetter() : $varName.$cullingGetter();") continue
                val accFqn = accInfo.first
                actions += {
                    val body = method.body.orElseThrow()
                    body.setStatement(i, StaticJavaParser.parseStatement("var camera = Minecraft.getInstance().gameRenderer.getMainCamera();"))
                    body.setStatement(i + 1, StaticJavaParser.parseStatement(
                        "Frustum frustum = camera.getCapturedFrustum() != null ? camera.getCapturedFrustum() : camera.getCullFrustum();"
                    ))
                    unit.imports.removeIf { it.nameAsString == accFqn }
                }
            }
        }
    }

    fun lateActions(unit: CompilationUnit): List<() -> Unit> {
        val actions = unit.findAll(FieldDeclaration::class.java)
            .filter { it in lateFieldRemovals }
            .map { field -> { field.remove(); Unit } }
            .toMutableList()
        if (unit in lateSkyTexUnits) {
            actions += {
                for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString == "setShaderTexture" && call.arguments.size == 2 &&
                        isDimensionEffectsClass(call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null))
                    ) {
                        val scopeText = call.scope.orElse(null)?.toString() ?: continue
                        if (scopeText == "RenderSystem" || scopeText == RENDER_SYSTEM) {
                            skyCloudsUsed = true
                            call.setScope(StaticJavaParser.parseExpression(skyCloudsHelper))
                        }
                    }
                }
            }
        }
        val staleStageOrRenderImports = setOf(
            BUFFER_UPLOADER,
            "net.minecraft.client.renderer.entity.player.PlayerRenderer",
            "$RENDER_STAGE.Stage",
            RENDER_SYSTEM,
            "net.minecraft.util.CubicSampler",
            "net.minecraft.client.renderer.FogRenderer",
            "com.mojang.blaze3d.platform.GlStateManager",
            "net.neoforged.neoforge.client.DimensionSpecialEffectsManager"
        )
        if (unit in touchedUnits || unit.imports.any { !it.isStatic && it.nameAsString in staleStageOrRenderImports }) {
            actions += {
                unit.imports.removeIf { imp ->
                    if (imp.isStatic || imp.isAsterisk || imp.nameAsString !in staleStageOrRenderImports) return@removeIf false
                    val simple = imp.nameAsString.substringAfterLast('.')
                    unit.findAll(NameExpr::class.java).none { it.nameAsString == simple } &&
                        unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).none { it.nameAsString == simple }
                }
            }
        }
        if (unit in lateRenderStateShardUnits) {
            for (cls in lateCustomRenderTypeClasses) {
                if (cls.findCompilationUnit().orElse(null) !== unit) continue
                for (ext in cls.extendedTypes.toList()) {
                    if (ext.nameAsString == "RenderType") {
                        actions += {
                            if (ext.parentNode.isPresent) {
                                ext.replace(StaticJavaParser.parseClassOrInterfaceType(renderStateHelper))
                            }
                        }
                    }
                }
            }
            for (t in unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)) {
                if (t.nameAsString == "CompositeState" &&
                    t.scope.orElse(null)?.let { it.nameAsString == "RenderType" } == true
                ) {
                    actions += { t.setScope(StaticJavaParser.parseClassOrInterfaceType(renderStateHelper)) }
                }
            }
            for (fa in unit.findAll(FieldAccessExpr::class.java)) {
                if (fa.nameAsString == "CompositeState") {
                    val sc = fa.scope
                    if ((sc as? NameExpr)?.nameAsString == "RenderType" ||
                        (sc as? FieldAccessExpr)?.nameAsString == "RenderType"
                    ) {
                        actions += { sc.replace(StaticJavaParser.parseExpression(renderStateHelper)) }
                    }
                }
            }
        }
        return actions
    }

    private fun methodOwner(call: MethodCallExpr): String? =
        runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()

    private fun fieldOwner(field: FieldAccessExpr): Pair<String, String>? = runCatching {
        val resolved = field.resolve()
        when {
            resolved.isField -> resolved.asField().declaringType().qualifiedName to resolved.name
            resolved.isEnumConstant -> resolved.asEnumConstant().type.describe() to resolved.name
            else -> null
        }
    }.getOrNull()

    private fun ordered(nodes: Collection<out Node>): List<Node> = nodes.sortedWith(compareBy(
        { it.range.map { r -> r.begin.line }.orElse(Int.MAX_VALUE) },
        { it.range.map { r -> r.begin.column }.orElse(Int.MAX_VALUE) }
    ))

    private fun planWorld(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            val event = method.parameters.singleOrNull { parameter ->
                parameter.type.asString().endsWith("RenderLevelStageEvent") &&
                    runCatching { parameter.type.resolve().describe() }.getOrNull() == RENDER_STAGE
            } ?: continue
            val body = method.body.orElse(null) ?: continue
            val first = body.statements.firstOrNull() as? IfStmt ?: continue
            if (first.elseStmt.isPresent || first.thenStmt !is ReturnStmt) continue

            val stageCall = first.condition.findAll(MethodCallExpr::class.java).singleOrNull {
                it.nameAsString == "getStage" && it.arguments.isEmpty() && methodOwner(it) == RENDER_STAGE
            } ?: continue
            val stageScope = stageCall.scope.orElse(null) as? NameExpr ?: continue
            if (stageScope.nameAsString != event.nameAsString) continue
            val after = first.condition.findAll(FieldAccessExpr::class.java).singleOrNull {
                fieldOwner(it) == ("$RENDER_STAGE.Stage" to "AFTER_PARTICLES")
            } ?: continue
            if (after.nameAsString != "AFTER_PARTICLES") continue

            val cameraInitializer = body.findAll(MethodCallExpr::class.java).singleOrNull {
                it.nameAsString == "getCamera" && it.arguments.isEmpty() && methodOwner(it) == RENDER_STAGE &&
                    (it.scope.orElse(null) as? NameExpr)?.nameAsString == event.nameAsString
            } ?: continue
            val camera = cameraInitializer.parentNode.orElse(null) as? VariableDeclarator ?: continue
            if (camera.initializer.orElse(null) !== cameraInitializer || (camera.parentNode.orElse(null) as? VariableDeclarationExpr)?.variables?.size != 1) continue
            val cameraStatement = camera.findAncestor(ExpressionStmt::class.java).orElse(null) ?: continue
            val cameraReads = body.findAll(NameExpr::class.java).filter { it.nameAsString == camera.nameAsString }
            val positionCall = cameraReads.mapNotNull { it.parentNode.orElse(null) as? MethodCallExpr }
                .singleOrNull { it.scope.orElse(null) in cameraReads && it.nameAsString in setOf("getPosition", "position") && methodOwner(it) == CAMERA }
                ?: continue
            if (cameraReads.size != 1) continue

            val stateCalls = ordered(body.findAll(MethodCallExpr::class.java).filter { methodOwner(it) == RENDER_SYSTEM })
                .map { it as MethodCallExpr }
            val stateNames = stateCalls.map { it.nameAsString }
            val expected = listOf("enableBlend", "defaultBlendFunc", "disableCull", "depthMask", "setShader", "depthMask", "enableCull", "disableBlend")
            if (stateNames != expected) continue
            if (stateCalls[3].arguments.singleOrNull()?.toString() != "false" || stateCalls[5].arguments.singleOrNull()?.toString() != "true") continue
            if (stateCalls.any { it.findAncestor(ExpressionStmt::class.java).isEmpty }) continue

            val draws = mutableListOf<Pair<MethodCallExpr, String>>()
            var refused = false
            for (helperMethod in unit.findAll(MethodDeclaration::class.java)) {
                val begins = helperMethod.findAll(MethodCallExpr::class.java).filter {
                    it.nameAsString == "begin" && methodOwner(it) == TESSELATOR
                }
                val uploads = helperMethod.findAll(MethodCallExpr::class.java).filter {
                    it.nameAsString == "drawWithShader" && methodOwner(it) == BUFFER_UPLOADER
                }
                if (begins.isEmpty() && uploads.isEmpty()) continue
                if (begins.size != 1 || uploads.size != 1 || begins.single().arguments.size != 2 || uploads.single().arguments.size != 1) {
                    refused = true; break
                }
                val mode = (begins.single().getArgument(0) as? FieldAccessExpr)?.let(::fieldOwner)
                val format = (begins.single().getArgument(1) as? FieldAccessExpr)?.let(::fieldOwner)
                if (format != (DEFAULT_VERTEX_FORMAT to "POSITION_COLOR") || mode?.first != VERTEX_MODE || mode?.second !in setOf("QUADS", "TRIANGLE_STRIP")) {
                    refused = true; break
                }
                val built = uploads.single().getArgument(0) as? MethodCallExpr
                if (built == null || built.nameAsString != "buildOrThrow" || built.arguments.isNotEmpty()) { refused = true; break }
                draws += uploads.single() to mode!!.second
            }
            if (refused || draws.none { it.second == "QUADS" }) continue
            val renderHelperNames = draws.map { it.first.findAncestor(MethodDeclaration::class.java).orElseThrow().nameAsString }.toSet()
            val reachable = body.findAll(MethodCallExpr::class.java).any { it.nameAsString in renderHelperNames }
            if (!reachable) continue
            val uploaderReceivers = draws.mapNotNull { it.first.scope.orElse(null) }
            val uploaderNames = unit.findAll(NameExpr::class.java).filter { it.nameAsString == "BufferUploader" }
            val uploaderTypes = unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).filter { it.nameAsString == "BufferUploader" }
            val uploaderCalls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "drawWithShader" && methodOwner(it) == BUFFER_UPLOADER }
            val removableImports = unit.imports.filter { imported ->
                if (!imported.isStatic) imported.nameAsString == BUFFER_UPLOADER && uploaderTypes.isEmpty() &&
                    uploaderNames.all { name -> uploaderReceivers.any { it === name } }
                else imported.nameAsString == "$BUFFER_UPLOADER.drawWithShader" && uploaderCalls.all { call -> draws.any { it.first === call } }
            }

            worldUsed = true
            worldHandled += method
            report += ReportNote("Render geometry", "${unit.storage.map { it.path.toString() }.orElse("source")}: AFTER_PARTICLES POSITION_COLOR geometry uses registered 26.1.2 immediate pipelines on the particles target; QUADS remains reachable and TRIANGLE_STRIP is retained when present")
            actions += {
                event.setType(StaticJavaParser.parseClassOrInterfaceType("$RENDER_STAGE.AfterTranslucentParticles"))
                first.remove()
                positionCall.replace(StaticJavaParser.parseExpression<Expression>("${event.nameAsString}.getLevelRenderState().cameraRenderState.pos"))
                cameraStatement.remove()
                stateCalls.forEach { it.findAncestor(ExpressionStmt::class.java).orElseThrow().remove() }
                removableImports.forEach { it.remove() }
                for ((draw, mode) in draws) {
                    val methodName = if (mode == "QUADS") "drawQuads" else "drawTriangleStrip"
                    draw.setScope(StaticJavaParser.parseExpression(worldHelper))
                    draw.setName(methodName)
                }
            }
        }
    }

    private fun isBareReturn(stmt: com.github.javaparser.ast.stmt.Statement): Boolean =
        stmt is ReturnStmt ||
            (stmt as? BlockStmt)?.statements?.singleOrNull()?.let { it is ReturnStmt && it.expression.isEmpty } == true

    private fun intArgValue(expr: Expression): Int? = when (expr) {
        is IntegerLiteralExpr -> expr.asNumber().toInt()
        is EnclosedExpr -> intArgValue(expr.inner)
        else -> null
    }

    private fun stageAccess(expr: Expression): String? {
        val field = expr as? FieldAccessExpr ?: return null
        val owner = fieldOwner(field) ?: return null
        return if (owner.first == "$RENDER_STAGE.Stage") owner.second else null
    }

    private fun stageEventMethods(method: MethodDeclaration, eventParam: String, name: String): List<MethodCallExpr> =
        method.body.orElse(null)?.findAll(MethodCallExpr::class.java)?.filter {
            it.nameAsString == name && it.arguments.isEmpty() && methodOwner(it) == RENDER_STAGE &&
                (it.scope.orElse(null) as? NameExpr)?.nameAsString == eventParam
        }.orEmpty()

    private fun planWeatherAndMultiStageEvents(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val strippedWeatherCalls = setOf(
            "disableCull", "enableBlend", "enableDepthTest", "enableCull", "disableBlend", "defaultBlendFunc"
        )
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method in worldHandled) continue
            val event = method.parameters.singleOrNull { parameter ->
                parameter.type.asString().endsWith("RenderLevelStageEvent") &&
                    runCatching { parameter.type.resolve().describe() }.getOrNull() == RENDER_STAGE
            } ?: continue
            val body = method.body.orElse(null) ?: continue

            val first = body.statements.firstOrNull() as? IfStmt
            val leadingGuard = first != null && !first.elseStmt.isPresent && isBareReturn(first.thenStmt)
            if (leadingGuard) {
                val cond = first!!.condition as? BinaryExpr
                val sides = cond?.takeIf { it.operator == BinaryExpr.Operator.NOT_EQUALS }?.let { listOf(it.left, it.right) }
                val stageCall = sides?.filterIsInstance<MethodCallExpr>()?.singleOrNull {
                    it.nameAsString == "getStage" && it.arguments.isEmpty() && methodOwner(it) == RENDER_STAGE &&
                        (it.scope.orElse(null) as? NameExpr)?.nameAsString == event.nameAsString
                }
                val guardStage = sides?.firstNotNullOfOrNull(::stageAccess)
                if (stageCall != null && guardStage == "AFTER_WEATHER") {
                    val begins = body.findAll(MethodCallExpr::class.java).filter {
                        it.nameAsString == "begin" && methodOwner(it) == TESSELATOR
                    }
                    val uploads = body.findAll(MethodCallExpr::class.java).filter {
                        it.nameAsString == "drawWithShader" && methodOwner(it) == BUFFER_UPLOADER && it.arguments.size == 1
                    }
                    val validBegins = begins.isNotEmpty() && begins.all { b ->
                        b.arguments.size == 2 &&
                            (b.getArgument(0) as? FieldAccessExpr)?.let(::fieldOwner) == (VERTEX_MODE to "QUADS") &&
                            (b.getArgument(1) as? FieldAccessExpr)?.let(::fieldOwner) == (DEFAULT_VERTEX_FORMAT to "PARTICLE")
                    }
                    val setShaders = body.findAll(MethodCallExpr::class.java).filter {
                        it.nameAsString == "setShader" && it.arguments.size == 1 && methodOwner(it) == RENDER_SYSTEM &&
                            (it.getArgument(0) as? MethodReferenceExpr)?.identifier == "getParticleShader"
                    }
                    val validUploads = uploads.isNotEmpty() && uploads.all { u ->
                        val built = u.getArgument(0) as? MethodCallExpr
                        built != null && built.nameAsString == "buildOrThrow" && built.arguments.isEmpty()
                    }
                    if (validBegins && validUploads && setShaders.size == 1 &&
                        setShaders.single().findAncestor(ExpressionStmt::class.java).isPresent
                    ) {
                        val shaderStmt = setShaders.single().findAncestor(ExpressionStmt::class.java).orElseThrow()
                        val cameraCalls = stageEventMethods(method, event.nameAsString, "getCamera")
                        val partialCalls = stageEventMethods(method, event.nameAsString, "getPartialTick")
                        val removeStmts = body.findAll(ExpressionStmt::class.java).filter { st ->
                            val c = st.expression as? MethodCallExpr ?: return@filter false
                            val owner = methodOwner(c)
                            (owner == RENDER_SYSTEM && c.arguments.isEmpty() && c.nameAsString in strippedWeatherCalls) ||
                                (owner == "net.minecraft.client.renderer.LightTexture" && c.arguments.isEmpty() &&
                                    c.nameAsString in setOf("turnOnLightLayer", "turnOffLightLayer"))
                        }
                        val depthMaskStmts = body.findAll(ExpressionStmt::class.java).mapNotNull { st ->
                            val c = st.expression as? MethodCallExpr ?: return@mapNotNull null
                            if (c.nameAsString == "depthMask" && c.arguments.size == 1 && methodOwner(c) == RENDER_SYSTEM) {
                                st to c.getArgument(0)
                            } else null
                        }
                        val texStmts = body.findAll(ExpressionStmt::class.java).mapNotNull { st ->
                            val c = st.expression as? MethodCallExpr ?: return@mapNotNull null
                            if (c.nameAsString in setOf("setShaderTexture", "_setShaderTexture") && c.arguments.size == 2 &&
                                intArgValue(c.getArgument(0)) == 0 && methodOwner(c) == RENDER_SYSTEM
                            ) st to c.getArgument(1) else null
                        }
                        val useShaderTrans = body.findAll(MethodCallExpr::class.java).filter {
                            it.nameAsString == "useShaderTransparency" && it.arguments.isEmpty() && methodOwner(it) == "net.minecraft.client.Minecraft"
                        }
                        val lightTexGetters = body.findAll(MethodCallExpr::class.java).filter {
                            it.nameAsString == "lightTexture" && it.arguments.isEmpty() && methodOwner(it) == "net.minecraft.client.renderer.GameRenderer"
                        }
                        worldUsed = true
                        worldHandled += method
                        touchedUnits += unit
                        report += ReportNote(
                            "Weather stage",
                            "${unit.storage.map { it.path.toString() }.orElse("source")}: AFTER_WEATHER particle QUADS draw uses 26.1.2 RenderPipelines.WEATHER_* and OutputTarget.WEATHER_TARGET"
                        )
                        actions += {
                            if (first.parentNode.isPresent) {
                                event.setType(StaticJavaParser.parseClassOrInterfaceType("$RENDER_STAGE.AfterWeather"))
                                check(first.remove())
                                body.addStatement(0, StaticJavaParser.parseStatement("net.minecraft.resources.Identifier modporterWeatherTex = null;"))
                                body.addStatement(0, StaticJavaParser.parseStatement("boolean modporterWeatherDepth = true;"))
                                cameraCalls.forEach { call ->
                                    if (call.parentNode.isPresent) {
                                        call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera()"))
                                    }
                                }
                                partialCalls.forEach { call ->
                                    if (call.parentNode.isPresent) {
                                        call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getDeltaTracker()"))
                                    }
                                }
                                shaderStmt.remove()
                                removeStmts.forEach { st -> if (st.parentNode.isPresent) st.remove() }
                                depthMaskStmts.forEach { (st, arg) ->
                                    if (st.parentNode.isPresent) {
                                        st.replace(StaticJavaParser.parseStatement("modporterWeatherDepth = ${arg.clone()};"))
                                    }
                                }
                                texStmts.forEach { (st, tex) ->
                                    if (st.parentNode.isPresent) {
                                        st.replace(StaticJavaParser.parseStatement("modporterWeatherTex = ${tex.clone()};"))
                                    }
                                }
                                useShaderTrans.forEach { call ->
                                    if (call.parentNode.isPresent) {
                                        call.replace(StaticJavaParser.parseExpression("(net.minecraft.client.Minecraft.getInstance().levelRenderer.getWeatherTarget() != null)"))
                                    }
                                }
                                lightTexGetters.forEach { call ->
                                    lightTextureUsed = true
                                    if (call.parentNode.isPresent) {
                                        call.replace(StaticJavaParser.parseExpression("$lightTextureHelper.INSTANCE"))
                                    }
                                }
                                uploads.forEach { upload ->
                                    if (upload.parentNode.isPresent) {
                                        val mesh = upload.getArgument(0).clone()
                                        upload.replace(
                                            MethodCallExpr(
                                                StaticJavaParser.parseExpression(worldHelper),
                                                "drawWeatherQuads",
                                                com.github.javaparser.ast.NodeList(
                                                    mesh,
                                                    NameExpr("modporterWeatherTex"),
                                                    NameExpr("modporterWeatherDepth")
                                                )
                                            )
                                        )
                                    }
                                }
                            }
                        }
                        continue
                    }
                }
            }

            if (!leadingGuard && body.statements.size == 1 && first != null && !first.elseStmt.isPresent) {
                fun splitAfterWeather(cond: Expression): Pair<Boolean, Expression?> {
                    if (cond is BinaryExpr && cond.operator == BinaryExpr.Operator.EQUALS) {
                        val sides = listOf(cond.left, cond.right)
                        val stageCall = sides.filterIsInstance<MethodCallExpr>().singleOrNull {
                            it.nameAsString == "getStage" && it.arguments.isEmpty() && methodOwner(it) == RENDER_STAGE &&
                                (it.scope.orElse(null) as? NameExpr)?.nameAsString == event.nameAsString
                        }
                        if (stageCall != null && sides.firstNotNullOfOrNull(::stageAccess) == "AFTER_WEATHER") {
                            return true to null
                        }
                    }
                    if (cond is BinaryExpr && cond.operator == BinaryExpr.Operator.AND) {
                        val (foundL, remL) = splitAfterWeather(cond.left)
                        if (foundL) {
                            val rest = if (remL == null) cond.right.clone() else BinaryExpr(remL, cond.right.clone(), BinaryExpr.Operator.AND)
                            return true to rest
                        }
                        val (foundR, remR) = splitAfterWeather(cond.right)
                        if (foundR) {
                            val rest = if (remR == null) cond.left.clone() else BinaryExpr(cond.left.clone(), remR, BinaryExpr.Operator.AND)
                            return true to rest
                        }
                    }
                    return false to cond
                }
                val (hasAfterWeather, remainingCond) = splitAfterWeather(first.condition)
                val begins = body.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "begin" && methodOwner(it) == TESSELATOR }
                val uploads = body.findAll(MethodCallExpr::class.java).filter {
                    it.nameAsString == "drawWithShader" && methodOwner(it) == BUFFER_UPLOADER && it.arguments.size == 1
                }
                val validBegins = begins.isNotEmpty() && begins.all { b ->
                    b.arguments.size == 2 &&
                        (b.getArgument(0) as? FieldAccessExpr)?.let(::fieldOwner) == (VERTEX_MODE to "QUADS") &&
                        (b.getArgument(1) as? FieldAccessExpr)?.let(::fieldOwner) == (DEFAULT_VERTEX_FORMAT to "PARTICLE")
                }
                val validUploads = uploads.isNotEmpty() && uploads.all { u ->
                    val built = u.getArgument(0) as? MethodCallExpr
                    built != null && built.nameAsString == "buildOrThrow" && built.arguments.isEmpty()
                }
                val setShaders = body.findAll(MethodCallExpr::class.java).filter {
                    it.nameAsString == "setShader" && it.arguments.size == 1 && methodOwner(it) == RENDER_SYSTEM &&
                        (it.getArgument(0) as? MethodReferenceExpr)?.identifier == "getParticleShader"
                }
                if (hasAfterWeather && validBegins && validUploads && setShaders.size <= 1) {
                    val shaderStmt = setShaders.singleOrNull()?.findAncestor(ExpressionStmt::class.java)?.orElse(null)
                    val cameraCalls = stageEventMethods(method, event.nameAsString, "getCamera")
                    val partialCalls = stageEventMethods(method, event.nameAsString, "getPartialTick")
                    val removeStmts = body.findAll(ExpressionStmt::class.java).filter { st ->
                        val c = st.expression as? MethodCallExpr ?: return@filter false
                        val owner = methodOwner(c)
                        (owner == RENDER_SYSTEM && c.arguments.isEmpty() && c.nameAsString in strippedWeatherCalls) ||
                            (owner == "net.minecraft.client.renderer.LightTexture" && c.arguments.isEmpty() &&
                                c.nameAsString in setOf("turnOnLightLayer", "turnOffLightLayer"))
                    }
                    val depthMaskStmts = body.findAll(ExpressionStmt::class.java).mapNotNull { st ->
                        val c = st.expression as? MethodCallExpr ?: return@mapNotNull null
                        if (c.nameAsString == "depthMask" && c.arguments.size == 1 && methodOwner(c) == RENDER_SYSTEM) st to c.getArgument(0) else null
                    }
                    val texStmts = body.findAll(ExpressionStmt::class.java).mapNotNull { st ->
                        val c = st.expression as? MethodCallExpr ?: return@mapNotNull null
                        if (c.nameAsString in setOf("setShaderTexture", "_setShaderTexture") && c.arguments.size == 2 &&
                            intArgValue(c.getArgument(0)) == 0 && methodOwner(c) == RENDER_SYSTEM
                        ) st to c.getArgument(1) else null
                    }
                    val useShaderTrans = body.findAll(MethodCallExpr::class.java).filter {
                        it.nameAsString == "useShaderTransparency" && it.arguments.isEmpty() && methodOwner(it) == "net.minecraft.client.Minecraft"
                    }
                    val lightTexGetters = body.findAll(MethodCallExpr::class.java).filter {
                        it.nameAsString == "lightTexture" && it.arguments.isEmpty() && methodOwner(it) == "net.minecraft.client.renderer.GameRenderer"
                    }
                    worldUsed = true
                    lightTextureUsed = true
                    worldHandled += method
                    touchedUnits += unit
                    actions += {
                        if (first.parentNode.isPresent) {
                            event.setType(StaticJavaParser.parseClassOrInterfaceType("$RENDER_STAGE.AfterWeather"))
                            first.setCondition(remainingCond ?: BooleanLiteralExpr(true))
                            cameraCalls.forEach { call ->
                                if (call.parentNode.isPresent) {
                                    call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera()"))
                                }
                            }
                            partialCalls.forEach { call ->
                                if (call.parentNode.isPresent) {
                                    call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getDeltaTracker()"))
                                }
                            }
                            shaderStmt?.let { if (it.parentNode.isPresent) it.remove() }
                            removeStmts.forEach { st -> if (st.parentNode.isPresent) st.remove() }
                            val thenBlock = first.thenStmt as? BlockStmt ?: BlockStmt(com.github.javaparser.ast.NodeList(first.thenStmt)).also { first.setThenStmt(it) }
                            thenBlock.addStatement(0, StaticJavaParser.parseStatement("net.minecraft.resources.Identifier modporterWeatherTex = null;"))
                            thenBlock.addStatement(0, StaticJavaParser.parseStatement("boolean modporterWeatherDepth = true;"))
                            depthMaskStmts.forEach { (st, arg) ->
                                if (st.parentNode.isPresent) st.replace(StaticJavaParser.parseStatement("modporterWeatherDepth = ${arg.clone()};"))
                            }
                            texStmts.forEach { (st, tex) ->
                                if (st.parentNode.isPresent) st.replace(StaticJavaParser.parseStatement("modporterWeatherTex = ${tex.clone()};"))
                            }
                            useShaderTrans.forEach { call ->
                                if (call.parentNode.isPresent) {
                                    call.replace(StaticJavaParser.parseExpression("(net.minecraft.client.Minecraft.getInstance().levelRenderer.getWeatherTarget() != null)"))
                                }
                            }
                            lightTexGetters.forEach { call ->
                                if (call.parentNode.isPresent) call.replace(StaticJavaParser.parseExpression("$lightTextureHelper.INSTANCE"))
                            }
                            uploads.forEach { upload ->
                                if (upload.parentNode.isPresent) {
                                    val mesh = upload.getArgument(0).clone()
                                    upload.replace(
                                        MethodCallExpr(
                                            StaticJavaParser.parseExpression(worldHelper),
                                            "drawWeatherQuads",
                                            com.github.javaparser.ast.NodeList(mesh, NameExpr("modporterWeatherTex"), NameExpr("modporterWeatherDepth"))
                                        )
                                    )
                                }
                            }
                        }
                    }
                    continue
                }
            }

            val subscribeAnn = method.annotations.firstOrNull { it.nameAsString.endsWith("SubscribeEvent") } ?: continue
            if (body.findAll(MethodCallExpr::class.java).any { methodOwner(it) == BUFFER_UPLOADER }) continue
            val stageCalls = stageEventMethods(method, event.nameAsString, "getStage")
            if (stageCalls.isEmpty()) continue
            data class StageCheck(val expr: BinaryExpr, val stageName: String)
            val checks = stageCalls.map { call ->
                val bin = call.parentNode.orElse(null) as? BinaryExpr ?: return@map null
                if (bin.operator !in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS)) return@map null
                val other = if (bin.left === call) bin.right else bin.left
                val stageName = stageAccess(other)?.takeIf { it in STAGE_SUBCLASSES } ?: return@map null
                StageCheck(bin, stageName)
            }
            if (checks.any { it == null }) continue
            val validChecks = checks.filterNotNull()
            val subClasses = validChecks.map { STAGE_SUBCLASSES.getValue(it.stageName) }.distinct()
            val ownerType = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val cameraCalls = stageEventMethods(method, event.nameAsString, "getCamera")
            val frustumCalls = stageEventMethods(method, event.nameAsString, "getFrustum")
            val partialCalls = stageEventMethods(method, event.nameAsString, "getPartialTick")
            if (frustumCalls.isNotEmpty()) skyCloudsUsed = true
            worldHandled += method
            touchedUnits += unit
            val staticPrefix = if (method.isStatic) "static " else ""
            val recvPrefix = if (method.isStatic) "" else "this."
            val annCopy = subscribeAnn.clone()
            actions += {
                if (method.parentNode.isPresent && subscribeAnn.parentNode.isPresent) {
                    subscribeAnn.remove()
                    method.addParameter(Parameter(StaticJavaParser.parseType("Class<?>"), "modporterStage"))
                    validChecks.forEach { check ->
                        val sub = STAGE_SUBCLASSES.getValue(check.stageName)
                        val op = if (check.expr.operator == BinaryExpr.Operator.EQUALS) "==" else "!="
                        if (check.expr.parentNode.isPresent) {
                            check.expr.replace(StaticJavaParser.parseExpression("modporterStage $op $RENDER_STAGE.$sub.class"))
                        }
                    }
                    cameraCalls.forEach { call ->
                        if (call.parentNode.isPresent) {
                            call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera()"))
                        }
                    }
                    frustumCalls.forEach { call ->
                        if (call.parentNode.isPresent) {
                            call.replace(StaticJavaParser.parseExpression("$skyCloudsHelper.frustum(${event.nameAsString})"))
                        }
                    }
                    partialCalls.forEach { call ->
                        if (call.parentNode.isPresent) {
                            call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getDeltaTracker()"))
                        }
                    }
                    for (sub in subClasses) {
                        val fwd = StaticJavaParser.parseBodyDeclaration(
                            "$annCopy\npublic ${staticPrefix}void modporter\$${method.nameAsString}_$sub($RENDER_STAGE.$sub modporterEvent) { " +
                                "${recvPrefix}${method.nameAsString}(modporterEvent, $RENDER_STAGE.$sub.class); }"
                        )
                        ownerType.addMember(fwd)
                    }
                }
            }
        }

        // Standalone particle-quad weather helpers (no RenderLevelStageEvent parameter).
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method in worldHandled || method.isAbstract) continue
            if (method.parameters.any { parameter ->
                    parameter.type.asString().endsWith("RenderLevelStageEvent") &&
                        runCatching { parameter.type.resolve().describe() }.getOrNull() == RENDER_STAGE
                }
            ) continue
            val body = method.body.orElse(null) ?: continue
            val begins = body.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "begin" && methodOwner(it) == TESSELATOR }
            val uploads = body.findAll(MethodCallExpr::class.java).filter {
                it.nameAsString == "drawWithShader" && methodOwner(it) == BUFFER_UPLOADER && it.arguments.size == 1
            }
            if (begins.isEmpty() || uploads.isEmpty()) continue
            val validBegins = begins.all { b ->
                b.arguments.size == 2 &&
                    (b.getArgument(0) as? FieldAccessExpr)?.let(::fieldOwner) == (VERTEX_MODE to "QUADS") &&
                    (b.getArgument(1) as? FieldAccessExpr)?.let(::fieldOwner) == (DEFAULT_VERTEX_FORMAT to "PARTICLE")
            }
            val validUploads = uploads.all { u ->
                val built = u.getArgument(0) as? MethodCallExpr
                built != null && built.nameAsString == "buildOrThrow" && built.arguments.isEmpty()
            }
            val setShaders = body.findAll(MethodCallExpr::class.java).filter {
                it.nameAsString == "setShader" && it.arguments.size == 1 && methodOwner(it) == RENDER_SYSTEM &&
                    (it.getArgument(0) as? MethodReferenceExpr)?.identifier == "getParticleShader"
            }
            if (!validBegins || !validUploads || setShaders.size > 1) continue
            val shaderStmt = setShaders.singleOrNull()?.findAncestor(ExpressionStmt::class.java)?.orElse(null)
            val removeStmts = body.findAll(ExpressionStmt::class.java).filter { st ->
                val c = st.expression as? MethodCallExpr ?: return@filter false
                val owner = methodOwner(c)
                (owner == RENDER_SYSTEM && c.arguments.isEmpty() && c.nameAsString in strippedWeatherCalls) ||
                    (owner == "net.minecraft.client.renderer.LightTexture" && c.arguments.isEmpty() &&
                        c.nameAsString in setOf("turnOnLightLayer", "turnOffLightLayer"))
            }
            val depthMaskStmts = body.findAll(ExpressionStmt::class.java).mapNotNull { st ->
                val c = st.expression as? MethodCallExpr ?: return@mapNotNull null
                if (c.nameAsString == "depthMask" && c.arguments.size == 1 && methodOwner(c) == RENDER_SYSTEM) st to c.getArgument(0) else null
            }
            val texStmts = body.findAll(ExpressionStmt::class.java).mapNotNull { st ->
                val c = st.expression as? MethodCallExpr ?: return@mapNotNull null
                if (c.nameAsString in setOf("setShaderTexture", "_setShaderTexture") && c.arguments.size == 2 &&
                    intArgValue(c.getArgument(0)) == 0 && methodOwner(c) == RENDER_SYSTEM
                ) st to c.getArgument(1) else null
            }
            val useShaderTrans = body.findAll(MethodCallExpr::class.java).filter {
                it.nameAsString == "useShaderTransparency" && it.arguments.isEmpty() && methodOwner(it) == "net.minecraft.client.Minecraft"
            }
            val setColorColors = body.findAll(ExpressionStmt::class.java).filter { st ->
                val c = st.expression as? MethodCallExpr ?: return@filter false
                c.nameAsString == "setShaderColor" && c.arguments.size == 4 && methodOwner(c) == RENDER_SYSTEM
            }
            worldUsed = true
            worldHandled += method
            touchedUnits += unit
            actions += {
                if (body.statements.isNotEmpty()) {
                    body.addStatement(0, StaticJavaParser.parseStatement("net.minecraft.resources.Identifier modporterWeatherTex = null;"))
                    body.addStatement(0, StaticJavaParser.parseStatement("boolean modporterWeatherDepth = true;"))
                }
                shaderStmt?.let { if (it.parentNode.isPresent) it.remove() }
                removeStmts.forEach { st -> if (st.parentNode.isPresent) st.remove() }
                setColorColors.forEach { st -> if (st.parentNode.isPresent) st.remove() }
                depthMaskStmts.forEach { (st, arg) ->
                    if (st.parentNode.isPresent) st.replace(StaticJavaParser.parseStatement("modporterWeatherDepth = ${arg.clone()};"))
                }
                texStmts.forEach { (st, tex) ->
                    if (st.parentNode.isPresent) st.replace(StaticJavaParser.parseStatement("modporterWeatherTex = ${tex.clone()};"))
                }
                useShaderTrans.forEach { call ->
                    if (call.parentNode.isPresent) {
                        call.replace(StaticJavaParser.parseExpression("(net.minecraft.client.Minecraft.getInstance().levelRenderer.getWeatherTarget() != null)"))
                    }
                }
                uploads.forEach { upload ->
                    if (upload.parentNode.isPresent) {
                        val mesh = upload.getArgument(0).clone()
                        upload.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(worldHelper),
                                "drawWeatherQuads",
                                com.github.javaparser.ast.NodeList(mesh, NameExpr("modporterWeatherTex"), NameExpr("modporterWeatherDepth"))
                            )
                        )
                    }
                }
            }
        }
    }

    private fun planStageEvents(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val localStageHandled = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodDeclaration, Boolean>())
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method in worldHandled) continue
            val event = method.parameters.singleOrNull { parameter ->
                parameter.type.asString().endsWith("RenderLevelStageEvent") &&
                    runCatching { parameter.type.resolve().describe() }.getOrNull() == RENDER_STAGE
            } ?: continue
            val body = method.body.orElse(null) ?: continue
            if (body.findAll(MethodCallExpr::class.java).any { methodOwner(it) in setOf(BUFFER_UPLOADER, RENDER_SYSTEM, TESSELATOR) }) continue
            val first = body.statements.firstOrNull() as? IfStmt ?: continue
            if (first.elseStmt.isPresent || !isBareReturn(first.thenStmt)) continue
            val cond = first.condition as? BinaryExpr ?: continue
            if (cond.operator != BinaryExpr.Operator.NOT_EQUALS) continue
            val sides = listOf(cond.left, cond.right)
            val stageCall = sides.filterIsInstance<MethodCallExpr>().singleOrNull {
                it.nameAsString == "getStage" && it.arguments.isEmpty() && methodOwner(it) == RENDER_STAGE &&
                    (it.scope.orElse(null) as? NameExpr)?.nameAsString == event.nameAsString
            } ?: continue
            val stageField = sides.filterIsInstance<FieldAccessExpr>().singleOrNull {
                fieldOwner(it)?.first == "$RENDER_STAGE.Stage"
            } ?: continue
            val subClass = STAGE_SUBCLASSES[stageField.nameAsString] ?: continue
            val cameraCalls = stageEventMethods(method, event.nameAsString, "getCamera")
            val partialCalls = stageEventMethods(method, event.nameAsString, "getPartialTick")
            val stageImports = unit.imports.filter { it.nameAsString == "$RENDER_STAGE.Stage" && !it.isStatic }
            localStageHandled += method
            stageHandledCalls += stageCall
            stageHandledCalls += stageField
            actions += {
                if (first.parentNode.isPresent) {
                    event.setType("$RENDER_STAGE.$subClass")
                    check(first.remove())
                    cameraCalls.forEach { call ->
                        if (call.parentNode.isPresent) {
                            call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera()"))
                        }
                    }
                    partialCalls.forEach { call ->
                        if (call.parentNode.isPresent) {
                            call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getDeltaTracker()"))
                        }
                    }
                    stageImports.forEach { imp ->
                        if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "Stage" } &&
                            unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).none { it.nameAsString == "Stage" }
                        ) {
                            imp.remove()
                        }
                    }
                }
            }
        }

        // Listener methods delegating RenderLevelStageEvent.Stage / Camera / Frustum to helper hooks.
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method in worldHandled || method in localStageHandled) continue
            val event = method.parameters.singleOrNull { parameter ->
                parameter.type.asString().endsWith("RenderLevelStageEvent") &&
                    runCatching { parameter.type.resolve().describe() }.getOrNull() == RENDER_STAGE
            } ?: continue
            val firstStmt = method.body.orElse(null)?.statements?.firstOrNull() as? IfStmt
            if (firstStmt != null && !firstStmt.elseStmt.isPresent && isBareReturn(firstStmt.thenStmt) &&
                firstStmt.condition.toString() == "${event.nameAsString}.getStage() != Stage.AFTER_PARTICLES"
            ) continue
            val subscribeAnn = method.annotations.firstOrNull { it.nameAsString.endsWith("SubscribeEvent") } ?: continue
            val ownerType = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val stageCalls = stageEventMethods(method, event.nameAsString, "getStage")
            val cameraCalls = stageEventMethods(method, event.nameAsString, "getCamera")
            val frustumCalls = stageEventMethods(method, event.nameAsString, "getFrustum")
            val partialCalls = stageEventMethods(method, event.nameAsString, "getPartialTick")
            if (stageCalls.isEmpty() && cameraCalls.isEmpty() && frustumCalls.isEmpty() && partialCalls.isEmpty()) continue
            skyCloudsUsed = true
            touchedUnits += unit
            worldHandled += method
            stageCalls.forEach { stageHandledCalls += it }
            val staticPrefix = if (method.isStatic) "static " else ""
            val recvPrefix = if (method.isStatic) "" else "this."
            val annCopy = subscribeAnn.clone()
            val stageMappings = listOf(
                "AfterSky" to "AFTER_SKY",
                "AfterOpaqueBlocks" to "AFTER_SOLID_BLOCKS",
                "AfterOpaqueFeatures" to "AFTER_ENTITIES",
                "AfterTranslucentBlocks" to "AFTER_TRANSLUCENT_BLOCKS",
                "AfterTranslucentParticles" to "AFTER_PARTICLES",
                "AfterWeather" to "AFTER_WEATHER",
                "AfterLevel" to "AFTER_LEVEL"
            )
            actions += {
                if (method.parentNode.isPresent && subscribeAnn.parentNode.isPresent) {
                    subscribeAnn.remove()
                    method.addParameter(Parameter(StaticJavaParser.parseType("$skyCloudsHelper.Stage"), "modporterStage"))
                    stageCalls.forEach { call ->
                        if (call.parentNode.isPresent) call.replace(NameExpr("modporterStage"))
                    }
                    cameraCalls.forEach { call ->
                        if (call.parentNode.isPresent) {
                            call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera()"))
                        }
                    }
                    frustumCalls.forEach { call ->
                        if (call.parentNode.isPresent) {
                            call.replace(StaticJavaParser.parseExpression("$skyCloudsHelper.frustum(${event.nameAsString})"))
                        }
                    }
                    partialCalls.forEach { call ->
                        if (call.parentNode.isPresent) {
                            call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getDeltaTracker()"))
                        }
                    }
                    for ((sub, enumConst) in stageMappings) {
                        val fwd = StaticJavaParser.parseBodyDeclaration(
                            "$annCopy\npublic ${staticPrefix}void modporter\$${method.nameAsString}_$sub($RENDER_STAGE.$sub modporterEvent) { " +
                                "${recvPrefix}${method.nameAsString}(modporterEvent, $skyCloudsHelper.Stage.$enumConst); }"
                        )
                        ownerType.addMember(fwd)
                    }
                }
            }
        }

        // Remaining Stage type and enum constant references -> LegacySkyCloudsCompat.Stage
        fun isRefusedImmediateStageMethod(node: Node): Boolean {
            val enc = node.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
            if (enc in worldHandled || enc in localStageHandled) return false
            return enc.parameters.any { it.type.asString().endsWith("RenderLevelStageEvent") } &&
                enc.findAll(MethodCallExpr::class.java).any { methodOwner(it) in setOf(BUFFER_UPLOADER, RENDER_SYSTEM, TESSELATOR) }
        }
        val stageTypeFqn = "$RENDER_STAGE.Stage"
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            if (fa in stageHandledCalls || isRefusedImmediateStageMethod(fa)) continue
            val enclosingMethod = fa.findAncestor(MethodDeclaration::class.java).orElse(null)
            if (enclosingMethod != null && (enclosingMethod in worldHandled || enclosingMethod in localStageHandled)) continue
            if (fieldOwner(fa)?.first == stageTypeFqn || fa.scope.toString() == "RenderLevelStageEvent.Stage") {
                skyCloudsUsed = true
                touchedUnits += unit
                val scopeExpr = fa.scope
                actions += {
                    if (scopeExpr.parentNode.isPresent) {
                        scopeExpr.replace(StaticJavaParser.parseExpression("$skyCloudsHelper.Stage"))
                    }
                }
            }
        }
        for (t in unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)) {
            if (t.nameAsString != "Stage" || isRefusedImmediateStageMethod(t)) continue
            val scopeStr = t.scope.orElse(null)?.asString()
            val qn = runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()
            val isStage = qn == stageTypeFqn || scopeStr == "RenderLevelStageEvent" || scopeStr == RENDER_STAGE
            if (!isStage) continue
            skyCloudsUsed = true
            touchedUnits += unit
            actions += {
                if (t.parentNode.isPresent) {
                    t.replace(StaticJavaParser.parseClassOrInterfaceType("$skyCloudsHelper.Stage"))
                }
            }
        }
    }

    private fun planWorldUtilities(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val multiBufferMethods by lazy {
            unit.findAll(MethodDeclaration::class.java).filter { method ->
                method !in worldHandled &&
                    method.findAll(MethodCallExpr::class.java).any { it.nameAsString == "getBuffer" && methodOwner(it) == MULTI_BUFFER } &&
                    method.findAll(MethodCallExpr::class.java).none {
                        it.nameAsString in setOf("begin", "drawWithShader", "draw", "getInstance") &&
                            methodOwner(it) in setOf(TESSELATOR, BUFFER_UPLOADER)
                    }
            }.toSet()
        }

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val matchUtil = when (call.nameAsString) {
                "clear", "setShaderTexture" -> call.arguments.size == 2
                "useFancyGraphics", "turnOnLightLayer", "turnOffLightLayer" -> call.arguments.isEmpty()
                "resetProjectionMatrix" -> call.arguments.size == 1
                "renderLineBox" -> call.arguments.size in setOf(7, 12, 15)
                else -> false
            }
            if (!matchUtil) continue
            val owner = methodOwner(call) ?: continue
            when {
                owner == RENDER_SYSTEM && call.nameAsString == "clear" && call.arguments.size == 2 &&
                    intArgValue(call.getArgument(0)) == 256 -> {
                    worldUsed = true
                    touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) {
                            call.replace(MethodCallExpr(StaticJavaParser.parseExpression(worldHelper), "clearDepth"))
                        }
                    }
                }
                owner == "net.minecraft.client.Minecraft" && call.nameAsString == "useFancyGraphics" && call.arguments.isEmpty() -> {
                    val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    if (enclosing != null && enclosing.nameAsString == "getRenderTypes" && enclosing.parameters.size == 3 &&
                        enclosing.getParameter(0).type.asString().endsWith("BlockState")
                    ) continue
                    touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) {
                            call.replace(StaticJavaParser.parseExpression("(net.minecraft.client.Minecraft.getInstance().options.weatherRadius().get() >= 10)"))
                        }
                    }
                }
                owner == "net.minecraft.client.renderer.GameRenderer" && call.nameAsString == "resetProjectionMatrix" &&
                    call.arguments.size == 1 -> {
                    val inner = call.getArgument(0) as? MethodCallExpr ?: continue
                    if (inner.nameAsString != "getProjectionMatrix" || inner.arguments.size != 1 ||
                        methodOwner(inner) != "net.minecraft.client.renderer.GameRenderer"
                    ) continue
                    worldUsed = true
                    touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) {
                            call.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression(worldHelper),
                                    "resetProjectionMatrix",
                                    com.github.javaparser.ast.NodeList(inner.getArgument(0).clone())
                                )
                            )
                        }
                    }
                }
                owner == "net.minecraft.client.renderer.LightTexture" && call.arguments.isEmpty() &&
                    call.nameAsString in setOf("turnOnLightLayer", "turnOffLightLayer") -> {
                    val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    if (enclosing != null && enclosing in worldHandled) continue
                    val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
                    touchedUnits += unit
                    actions += { if (stmt.parentNode.isPresent) stmt.remove() }
                }
                owner == RENDER_SYSTEM && call.nameAsString == "setShaderTexture" && call.arguments.size == 2 &&
                    intArgValue(call.getArgument(0)) == 0 -> {
                    val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                    if (enclosing !in multiBufferMethods) continue
                    val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
                    touchedUnits += unit
                    actions += { if (stmt.parentNode.isPresent) stmt.remove() }
                }
                owner == LEVEL_RENDERER && call.nameAsString == "renderLineBox" && call.arguments.size in setOf(7, 12, 15) -> {
                    worldUsed = true
                    touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) {
                            call.setScope(StaticJavaParser.parseExpression(worldHelper))
                        }
                    }
                }
            }
        }
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (access.nameAsString != "ON_OSX") continue
            if (fieldOwner(access) != ("net.minecraft.client.Minecraft" to "ON_OSX")) continue
            touchedUnits += unit
            actions += {
                if (access.parentNode.isPresent) {
                    access.replace(StaticJavaParser.parseExpression("(net.minecraft.util.Util.getPlatform() == net.minecraft.util.Util.OS.OSX)"))
                }
            }
        }
    }

    private fun planGuiTextureInputs(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        fun field(expression: Expression) = runCatching {
            when (expression) {
                is NameExpr -> expression.resolve()
                is FieldAccessExpr -> if (expression.scope is ThisExpr) expression.resolve() else null
                else -> null
            }?.takeIf { it.isField }?.asField()?.let { it.declaringType().qualifiedName to it.name }
        }.getOrNull()
        for (bind in unit.findAll(MethodCallExpr::class.java)) {
            if (bind.nameAsString != "setShaderTexture" || bind.arguments.size != 2 ||
                bind.getArgument(0).toString() != "0" || methodOwner(bind) != RENDER_SYSTEM) continue
            val texture = field(bind.getArgument(1)) ?: continue
            val stmt = bind.parentNode.orElse(null) as? ExpressionStmt ?: continue
            val method = bind.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            val body = method.body.orElse(null) ?: continue
            if (method.nameAsString != "renderWidget" || body.statements.firstOrNull() !== stmt) continue
            val blit = (body.statements.lastOrNull() as? ExpressionStmt)?.expression as? MethodCallExpr ?: continue
            if (blit.nameAsString != "blit" || blit.arguments.isEmpty() || field(blit.getArgument(0)) != texture ||
                methodOwner(blit) != "net.minecraft.client.gui.GuiGraphics" ||
                body.findAll(MethodCallExpr::class.java).any { it !== bind && it !== blit &&
                    it.nameAsString !in setOf("isActive", "getX", "getY", "floor") }) continue
            // The target blit carries the same texture field as an explicit pipeline argument.
            actions += { stmt.remove() }
            touchedUnits += unit
        }
    }

    private fun planLineAndCamera(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        var connectedStrip = false
        val cameraBefore = cameraUsed
        for (buffer in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getBuffer" && it.arguments.size == 1 }) {
            val layer = buffer.getArgument(0)
            val lines = layer is MethodCallExpr && layer.nameAsString == "lines" && layer.arguments.isEmpty() &&
                methodOwner(layer) == OLD_RENDER_TYPE || layer is FieldAccessExpr && layer.nameAsString == "LINES" &&
                fieldOwner(layer)?.first == OLD_RENDER_TYPE
            if (lines &&
                buffer.parentNode.orElse(null) is VariableDeclarator &&
                methodOwner(buffer) in setOf(MULTI_BUFFER, "$MULTI_BUFFER.BufferSource") &&
                unit.findAll(MethodCallExpr::class.java).any { terminal ->
                    val color = terminal.scope.orElse(null) as? MethodCallExpr
                    terminal.nameAsString == "setNormal" && color?.nameAsString == "setColor" &&
                        (color.scope.orElse(null) as? MethodCallExpr)?.nameAsString == "addVertex"
                }) {
                // Width belongs to the selected buffer, not to every call of a shared vertex helper.
                Neo2612LineStripUses.requireSupported(unit, buffer, types, segments = true)
                val receiver = requireNotNull(buffer.scope.orElse(null)) { "A lines buffer needs an explicit receiver: $buffer" }
                // This immediate shader selection has no effect on buffered lines. The
                // target render type selects the line shader at submission time.
                val stmt = buffer.findAncestor(ExpressionStmt::class.java).orElse(null)
                val block = stmt?.parentNode?.orElse(null) as? BlockStmt
                val index = block?.statements?.indexOfFirst { it === stmt } ?: -1
                val immediate = block?.statements?.getOrNull(index - 1) as? ExpressionStmt
                val reset = immediate?.expression as? MethodCallExpr
                val neutral = reset != null && reset.nameAsString == "setShaderColor" && reset.arguments.size == 4 &&
                    reset.arguments.all { it is DoubleLiteralExpr && it.asDouble() == 1.0 } && methodOwner(reset) == RENDER_SYSTEM
                val previous = if (neutral) block?.statements?.getOrNull(index - 2) as? ExpressionStmt else immediate
                val shader = previous?.expression as? MethodCallExpr
                if (block != null && previous != null && shader != null && shader.nameAsString == "setShader" &&
                    shader.arguments.singleOrNull()?.toString() == "GameRenderer::getPositionColorShader" &&
                    methodOwner(shader) == RENDER_SYSTEM &&
                    block.findAll(MethodCallExpr::class.java).none { it.nameAsString == "drawWithShader" }) {
                    actions += { previous.remove() }
                }
                lineUsed = true
                touchedUnits += unit
                actions += {
                    buffer.setScope(StaticJavaParser.parseExpression(lineHelper))
                    buffer.setName("segments")
                    buffer.arguments.clear()
                    buffer.addArgument(receiver)
                }
                report += ReportNote("Line segments", "Preserve independent RenderType.lines endpoints with the native window-scaled vertex width")
                continue
            }
            val lineStrip = layer as? MethodCallExpr ?: continue
            if (methodOwner(buffer) != MULTI_BUFFER) continue
            if (lineStrip.nameAsString != "lineStrip" || lineStrip.arguments.isNotEmpty() || methodOwner(lineStrip) != OLD_RENDER_TYPE) continue
            Neo2612LineStripUses.requireSupported(unit, buffer, types)
            connectedStrip = true
            val receiver = buffer.scope.orElse(null) ?: throw IllegalArgumentException("RenderType.lineStrip buffer has no MultiBufferSource receiver: $buffer")
            lineUsed = true
            actions += {
                buffer.setScope(StaticJavaParser.parseExpression(lineHelper))
                buffer.setName("begin")
                buffer.arguments.clear()
                buffer.addArgument(receiver)
            }
        }
        for (camera in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getNearPlane" && it.arguments.isEmpty() }) {
            if (methodOwner(camera) != CAMERA) continue
            Neo2612CameraNearPlaneContracts.requireSupported(unit, camera, types, units)
            val cameraField = camera.scope.orElse(null) as? FieldAccessExpr
                ?: throw IllegalArgumentException("Camera#getNearPlane needs the source dispatcher field receiver: $camera")
            if (fieldOwner(cameraField) != (DISPATCHER to "camera")) {
                throw IllegalArgumentException("Camera#getNearPlane is not the source EntityRenderDispatcher camera: $camera")
            }
            val dispatcher = cameraField.scope
            cameraUsed = true
            actions += {
                camera.setScope(StaticJavaParser.parseExpression(cameraHelper))
                camera.setName("nearPlane")
                cameraField.setScope(NameExpr("modporterDetachedDispatcher"))
                camera.addArgument(dispatcher)
            }
        }
        if (connectedStrip) report += ReportNote("Fishing lines", "1.21.1 lineStrip vertices become adjacent target LINES segments with exact window-scaled width; target BufferBuilder expands each logical endpoint pair to four physical vertices")
        if (!cameraBefore && cameraUsed) report += ReportNote("Camera near plane",
            "The legacy point query retains the source window aspect, global option FOV, fixed 0.05F distance and evaluation order; it does not use the target projection size or near distance. " +
                "Result identity escapes and project camera callback collisions refuse. Source Camera.java sha256 3f3d37289e5cef1cf23f6c913f13a381fd478bae2fab71f2bba38d5c6690187e; " +
                "target 26.1.2.126 Camera.java sha256 7cdf0c619b91061bb72dda1e79546b741183d1189fa92a204c1a18e46aab7395.")
    }

    private fun planColors(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val usedBefore = colorUsed
        for (creation in unit.findAll(ObjectCreationExpr::class.java).filter { it.arguments.size == 2 && it.type.nameAsString == "DustParticleOptions" }) {
            val constructor = runCatching { creation.resolve() }.getOrNull() ?: continue
            if (constructor.declaringType().qualifiedName != DUST || constructor.numberOfParams != 2 ||
                constructor.getParam(0).type.describe() != "org.joml.Vector3f" || constructor.getParam(1).type.describe() != "float") continue
            require(freshDustColor(unit, creation.getArgument(0))) {
                "Dust RGB24 conversion needs a non-null fresh vector with no retained aliases: ${creation.getArgument(0)}"
            }
            require(units.none { source -> source.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == "getColor" && methodOwner(it) == DUST
            } }) { "Source Dust#getColor exposes the mutable float vector; RGB24 needs a separate value contract" }
            colorUsed = true
            actions += {
                val arguments = creation.arguments.toList()
                val call = MethodCallExpr(StaticJavaParser.parseExpression(colorHelper), "dust")
                creation.comment.ifPresent { call.setComment(it.clone()) }
                check(creation.replace(call)) { "Dust construction left its bound source unit: $creation" }
                creation.arguments.clear()
                arguments.forEach { call.addArgument(it) }
            }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java).filter { it.arguments.size == 3 && it.type.nameAsString == "DustColorTransitionOptions" }) {
            val constructor = runCatching { creation.resolve() }.getOrNull() ?: continue
            if (constructor.declaringType().qualifiedName != DUST_TRANSITION || constructor.numberOfParams != 3 ||
                constructor.getParam(0).type.describe() != "org.joml.Vector3f" ||
                constructor.getParam(1).type.describe() != "org.joml.Vector3f" ||
                constructor.getParam(2).type.describe() != "float"
            ) continue
            val allowed = listOf(creation.getArgument(0), creation.getArgument(1))
            require(freshDustColor(unit, creation.getArgument(0), allowed) && freshDustColor(unit, creation.getArgument(1), allowed)) {
                "Dust transition RGB24 conversion needs non-null fresh vectors with no retained aliases: $creation"
            }
            require(units.none { source -> source.findAll(MethodCallExpr::class.java).any {
                it.nameAsString in setOf("getFromColor", "getToColor") && methodOwner(it) == DUST_TRANSITION
            } }) { "Source DustColorTransitionOptions getter exposes mutable float vector; RGB24 needs a separate value contract" }
            colorUsed = true
            actions += {
                val arguments = creation.arguments.toList()
                val call = MethodCallExpr(StaticJavaParser.parseExpression(colorHelper), "dustTransition")
                creation.comment.ifPresent { call.setComment(it.clone()) }
                check(creation.replace(call)) { "Dust transition construction left its bound source unit: $creation" }
                creation.arguments.clear()
                arguments.forEach { call.addArgument(it) }
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "color" && it.arguments.size == 3 }) {
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (method.declaringType().qualifiedName != MTH || method.numberOfParams != 3 ||
                (0 until 3).any { method.getParam(it).type.describe() != "float" }) continue
            require(call.scope.isPresent) { "Mth.color needs its resolved source type qualifier: $call" }
            colorUsed = true
            actions += { call.setScope(StaticJavaParser.parseExpression(colorHelper)); call.setName("mthColor") }
        }
        if (!usedBefore && colorUsed) report += ReportNote("Render colors", "LegacyRenderColors evaluates source components once and preserves the removed Mth.color alpha-zero integer contract. " +
            "Native 26.1.2 Dust colors use RGB24 precision; only fresh non-null, unaliased source vectors enter that platform conversion.")
    }

    /** Local reassignment to fresh vectors is allowed, but the vector cannot escape or be mutated through another read. */
    private fun freshDustColor(unit: CompilationUnit, expression: Expression, allowedReads: Collection<Expression> = listOf(expression)): Boolean {
        fun creates(value: Expression?, type: String): Boolean = value is ObjectCreationExpr && value.anonymousClassBody.isEmpty &&
            runCatching { value.type.resolve().asReferenceType().qualifiedName }.getOrNull() == type
        fun local(reference: NameExpr): VariableDeclarator? = runCatching {
            when (val declaration = reference.resolve().toAst().orElse(null)) {
                is VariableDeclarator -> declaration
                is VariableDeclarationExpr -> declaration.variables.singleOrNull { it.nameAsString == reference.nameAsString }
                else -> null
            }
        }.getOrNull()
        fun plainColor(value: Expression): Boolean {
            if (creates(value, CATNIP_COLOR)) return true
            val name = value as? NameExpr ?: return false
            val variable = local(name) ?: return false
            if (variable.parentNode.orElse(null) !is VariableDeclarationExpr || !creates(variable.initializer.orElse(null), CATNIP_COLOR)) return false
            val method = variable.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
            return method.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.let(::local) === variable }
        }
        fun plainVec3(value: Expression): Boolean {
            if (creates(value, "net.minecraft.world.phys.Vec3")) return true
            val name = value as? NameExpr ?: return false
            val variable = local(name) ?: return false
            if (variable.parentNode.orElse(null) !is VariableDeclarationExpr || !creates(variable.initializer.orElse(null), "net.minecraft.world.phys.Vec3")) return false
            val method = variable.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
            return method.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.let(::local) === variable }
        }
        fun parameterColor(value: Expression): Boolean {
            val name = value as? NameExpr ?: return false
            val parameter = runCatching { name.resolve().toAst().orElse(null) as? Parameter }.getOrNull() ?: return false
            val method = parameter.parentNode.orElse(null) as? MethodDeclaration ?: return false
            if (!method.isStatic || method.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == parameter.nameAsString }) return false
            val index = method.parameters.indexOfFirst { it === parameter }
            if (index < 0) return false
            val target = runCatching { method.resolve().qualifiedSignature }.getOrNull() ?: return false
            if (units.any { source -> source.findAll(MethodReferenceExpr::class.java).any { it.identifier == method.nameAsString } }) return false
            var found = false
            for (source in units) for (call in source.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != method.nameAsString || call.arguments.size != method.parameters.size) continue
                val resolved = runCatching { Neo2612Resolution.method(call, types).qualifiedSignature }.getOrNull() ?: return false
                if (resolved != target) continue
                if (!plainColor(call.getArgument(index))) return false
                found = true
            }
            return found
        }
        // Catnip Color.asVectorF (Ponder 1.0.87+mc1.21.1) allocates a Vector3f from the current RGB channels.
        // Vec3.toVector3f() allocates a fresh Vector3f((float) x, (float) y, (float) z) from a non-null Vec3.
        fun fresh(value: Expression): Boolean = creates(value, "org.joml.Vector3f") ||
            value is MethodCallExpr && value.nameAsString == "asVectorF" && value.arguments.isEmpty() &&
            methodOwner(value) == CATNIP_COLOR && value.scope.orElse(null)?.let { plainColor(it) || parameterColor(it) } == true ||
            value is MethodCallExpr && value.nameAsString == "toVector3f" && value.arguments.isEmpty() &&
            methodOwner(value) == "net.minecraft.world.phys.Vec3" && value.scope.orElse(null)?.let(::plainVec3) == true
        if (fresh(expression)) return true
        val name = expression as? NameExpr ?: return false
        val variable = local(name) ?: return false
        if (variable.parentNode.orElse(null) !is VariableDeclarationExpr || variable.initializer.orElse(null)?.let(::fresh) != true) return false
        if (variable.findCompilationUnit().orElse(null) !== unit) return false
        val references = unit.findAll(NameExpr::class.java).filter {
            it.nameAsString == name.nameAsString && local(it) === variable
        }
        return references.any { it === name } && references.all { reference ->
            if (allowedReads.any { it === reference }) true else {
                val assignment = reference.parentNode.orElse(null) as? AssignExpr
                assignment != null && assignment.target === reference && assignment.operator == AssignExpr.Operator.ASSIGN && fresh(assignment.value)
            }
        }
    }

    private fun planLevelRendererAndVertexBuffers(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        fun isWrittenField(access: FieldAccessExpr): Boolean = when (val parent = access.parentNode.orElse(null)) {
            is AssignExpr -> parent.target === access
            is UnaryExpr -> parent.expression === access && parent.operator in setOf(
                UnaryExpr.Operator.PREFIX_INCREMENT,
                UnaryExpr.Operator.PREFIX_DECREMENT,
                UnaryExpr.Operator.POSTFIX_INCREMENT,
                UnaryExpr.Operator.POSTFIX_DECREMENT
            )
            else -> false
        }

        val rainSoundAccesses = unit.findAll(FieldAccessExpr::class.java).filter {
            it.nameAsString == "rainSoundTime" && fieldOwner(it) == (LEVEL_RENDERER to "rainSoundTime")
        }
        if (rainSoundAccesses.isNotEmpty()) {
            widenings.record(project, Neo2612AccessWidenings.Entry(
                WEATHER_RENDERER_AT, "LevelRenderer.weatherEffectRenderer holds 26.1.2 rainSoundTime"))
            widenings.record(project, Neo2612AccessWidenings.Entry(
                RAIN_SOUND_TIME_AT, "1.21.1 LevelRenderer.rainSoundTime moved to WeatherEffectRenderer"))
            for (access in rainSoundAccesses) actions += {
                access.setScope(FieldAccessExpr(access.scope.clone(), "weatherEffectRenderer"))
            }
        }

        val skyDarkAccesses = unit.findAll(FieldAccessExpr::class.java).filter {
            it.nameAsString in setOf("skyBuffer", "darkBuffer") && fieldOwner(it)?.let { (owner, name) ->
                owner == LEVEL_RENDERER && name == it.nameAsString
            } == true
        }
        if (skyDarkAccesses.isNotEmpty()) {
            widenings.record(project, Neo2612AccessWidenings.Entry(
                SKY_RENDERER_AT, "1.21.1 LevelRenderer.skyBuffer/darkBuffer draw via SkyRenderer"))
            for (access in skyDarkAccesses) {
                require(!isWrittenField(access)) {
                    "LevelRenderer#${access.nameAsString} is read-only under LegacyVertexBuffer: $access"
                }
                actions += {
                    val helperMethod = if (access.nameAsString == "skyBuffer") "sky" else "dark"
                    access.replace(MethodCallExpr(
                        StaticJavaParser.parseExpression(vboHelper),
                        helperMethod,
                        com.github.javaparser.ast.NodeList(access.scope.clone())
                    ))
                }
            }
        }

        val usesVertexBuffer = skyDarkAccesses.isNotEmpty() ||
            unit.imports.any { it.nameAsString == VERTEX_BUFFER || it.nameAsString.startsWith("$VERTEX_BUFFER.") } ||
            unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any { type ->
                type.nameAsString in setOf("VertexBuffer", "Usage") &&
                    runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()?.let {
                        it == VERTEX_BUFFER || it.startsWith("$VERTEX_BUFFER.")
                    } == true
            } ||
            unit.findAll(MethodCallExpr::class.java).any { call ->
                call.nameAsString in setOf("bind", "unbind", "upload", "draw", "drawWithShader", "close", "isInvalid", "getFormat") &&
                    methodOwner(call) == VERTEX_BUFFER
            }
        if (usesVertexBuffer) {
            vboUsed = true
            touchedUnits += unit
            widenings.record(project, Neo2612AccessWidenings.Entry(
                SKY_RENDERER_AT, "1.21.1 LevelRenderer.skyBuffer/darkBuffer draw via SkyRenderer"))
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (methodOwner(call) != RENDER_SYSTEM) continue
                when {
                    call.nameAsString == "setShaderColor" && call.arguments.size == 4 -> {
                        actions += { call.setScope(StaticJavaParser.parseExpression(vboHelper)) }
                    }
                    call.nameAsString in setOf("depthMask", "enableBlend", "disableBlend", "defaultBlendFunc", "blendFuncSeparate") ||
                        (call.nameAsString == "setShader" && call.arguments.size == 1 &&
                            (call.getArgument(0) as? MethodReferenceExpr)?.identifier?.startsWith("get") == true) -> {
                        val encMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                        if (encMethod in worldHandled) continue
                        val st = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
                        actions += { if (st.parentNode.isPresent) st.remove() }
                    }
                }
            }
        }
    }

    /**
     * Migrates a 1.21.1 sky-renderer 4x2 moon-phase sheet slice (`textures/environment/moon_phases.png`) into the 26.1.2
     * per-phase celestial atlas textures (`textures/environment/celestial/moon/<phase>.png`) with [0..1] quad UVs.
     */
    private fun planCelestialMoonPhases(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        if (listOf("src/main/resources", "src/generated/resources").any {
                project.resolve(it).resolve("assets/minecraft/textures/environment/moon_phases.png").isRegularFile()
            }) return
        fun unwrap(e: Expression): Expression = if (e is EnclosedExpr) unwrap(e.inner) else e
        fun isMoonSheetFactory(init: Expression): Boolean {
            val call = init as? MethodCallExpr ?: return false
            val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                ?: call.scope.orElse(null)?.toString()?.substringAfterLast('.')?.let {
                    if (it == "ResourceLocation") "net.minecraft.resources.ResourceLocation" else if (it == "Identifier") "net.minecraft.resources.Identifier" else null
                }
            if (owner !in setOf("net.minecraft.resources.ResourceLocation", "net.minecraft.resources.Identifier")) return false
            val args = call.arguments.mapNotNull { (unwrap(it) as? StringLiteralExpr)?.asString() }
            if (args.size != call.arguments.size) return false
            return when (call.nameAsString) {
                "parse", "tryParse" -> args.size == 1 && args[0] in setOf("textures/environment/moon_phases.png", "minecraft:textures/environment/moon_phases.png")
                "withDefaultNamespace" -> args.size == 1 && args[0] == "textures/environment/moon_phases.png"
                "fromNamespaceAndPath", "tryBuild" -> args.size == 2 && args[0] == "minecraft" && args[1] == "textures/environment/moon_phases.png"
                else -> false
            }
        }
        fun intLit(e: Expression): Int? = (unwrap(e) as? IntegerLiteralExpr)?.asNumber()?.toInt()
        fun floatLit(e: Expression): Double? = when (val u = unwrap(e)) {
            is DoubleLiteralExpr -> u.value.replace("_", "").trimEnd('f', 'F', 'd', 'D').toDoubleOrNull()
            is IntegerLiteralExpr -> u.asNumber().toDouble()
            else -> null
        }
        fun singleVarDecl(stmt: com.github.javaparser.ast.stmt.Statement, typeName: String): VariableDeclarator? {
            val es = stmt as? ExpressionStmt ?: return null
            val vde = es.expression as? VariableDeclarationExpr ?: return null
            val v = vde.variables.singleOrNull() ?: return null
            return v.takeIf { v.typeAsString == typeName && v.initializer.isPresent }
        }
        fun isMod(e: Expression, varName: String, divisor: Int): Boolean {
            val bin = unwrap(e) as? BinaryExpr ?: return false
            return bin.operator == BinaryExpr.Operator.REMAINDER &&
                (unwrap(bin.left) as? NameExpr)?.nameAsString == varName &&
                intLit(bin.right) == divisor
        }
        fun isDiv4Mod2(e: Expression, varName: String): Boolean {
            val bin = unwrap(e) as? BinaryExpr ?: return false
            if (bin.operator != BinaryExpr.Operator.REMAINDER || intLit(bin.right) != 2) return false
            val left = unwrap(bin.left) as? BinaryExpr ?: return false
            return left.operator == BinaryExpr.Operator.DIVIDE &&
                (unwrap(left.left) as? NameExpr)?.nameAsString == varName &&
                intLit(left.right) == 4
        }
        fun uvSliceValue(init: Expression, txVar: String, tyVar: String): String? {
            var cur = unwrap(init)
            if (cur is CastExpr && cur.type.asString() in setOf("float", "double")) cur = unwrap(cur.expression)
            val div = cur as? BinaryExpr ?: return null
            if (div.operator != BinaryExpr.Operator.DIVIDE) return null
            val denom = floatLit(div.right) ?: return null
            var num = unwrap(div.left)
            if (num is CastExpr && num.type.asString() in setOf("float", "double")) num = unwrap(num.expression)
            val targetVar = when (denom) {
                4.0 -> txVar
                2.0 -> tyVar
                else -> return null
            }
            if ((num as? NameExpr)?.nameAsString == targetVar) return "0.0F"
            val plus = num as? BinaryExpr ?: return null
            if (plus.operator != BinaryExpr.Operator.PLUS) return null
            val l = unwrap(plus.left)
            val r = unwrap(plus.right)
            return if (((l as? NameExpr)?.nameAsString == targetVar && intLit(r) == 1) ||
                ((r as? NameExpr)?.nameAsString == targetVar && intLit(l) == 1)
            ) "1.0F" else null
        }

        val unitFile = unit.storage.map { project.relativize(it.path).toString().replace('\\', '/') }.orElse("<source>")
        for (field in unit.findAll(FieldDeclaration::class.java)) {
            if (!field.isPrivate || !field.isStatic || !field.isFinal || field.variables.size != 1) continue
            val varDecl = field.variables.single()
            val init = varDecl.initializer.orElse(null) ?: continue
            if (!isMoonSheetFactory(init)) continue
            val fieldName = varDecl.nameAsString
            val ownerType = field.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.nameAsString
            val fieldUses = unit.findAll(Expression::class.java).filter { expr ->
                when (expr) {
                    is NameExpr -> expr.nameAsString == fieldName && expr !== varDecl.nameAsExpression &&
                        (expr.parentNode.orElse(null) as? FieldAccessExpr)?.let { it.scope !== expr } != false &&
                        generateSequence(expr.parentNode.orElse(null)) { it.parentNode.orElse(null) }.none { anc ->
                            (anc is MethodDeclaration && anc.parameters.any { it.nameAsString == fieldName }) ||
                                (anc is com.github.javaparser.ast.body.ConstructorDeclaration && anc.parameters.any { it.nameAsString == fieldName }) ||
                                (anc is BlockStmt && anc.statements.any { st ->
                                    ((st as? ExpressionStmt)?.expression as? VariableDeclarationExpr)?.variables?.any { it.nameAsString == fieldName } == true
                                })
                        }
                    is FieldAccessExpr -> expr.nameAsString == fieldName &&
                        (expr.scope is ThisExpr || (expr.scope as? NameExpr)?.nameAsString == ownerType)
                    else -> false
                }
            }
            if (fieldUses.isEmpty()) continue
            data class SliceSite(
                val texStmt: ExpressionStmt,
                val texCall: MethodCallExpr,
                val block: BlockStmt,
                val phaseStmt: ExpressionStmt,
                val phaseVar: String,
                val txStmt: ExpressionStmt,
                val tyStmt: ExpressionStmt,
                val uvEdits: List<Pair<VariableDeclarator, String>>
            )
            val sites = mutableListOf<SliceSite>()
            var valid = true
            for (use in fieldUses) {
                val call = use.parentNode.orElse(null) as? MethodCallExpr
                val stmt = call?.parentNode?.orElse(null) as? ExpressionStmt
                val block = stmt?.parentNode?.orElse(null) as? BlockStmt
                if (call == null || stmt == null || block == null ||
                    call.nameAsString != "setShaderTexture" || call.arguments.size != 2 ||
                    call.getArgument(1) !== use || intLit(call.getArgument(0)) != 0 ||
                    methodOwner(call).let { it != RENDER_SYSTEM && call.scope.orElse(null)?.toString()?.substringAfterLast('.') != "RenderSystem" }
                ) { valid = false; break }
                val idx = block.statements.indexOfFirst { it === stmt }
                if (idx < 0 || idx + 8 > block.statements.size) { valid = false; break }
                val phaseDecl = singleVarDecl(block.statements[idx + 1], "int")
                val txDecl = singleVarDecl(block.statements[idx + 2], "int")
                val tyDecl = singleVarDecl(block.statements[idx + 3], "int")
                if (phaseDecl == null || txDecl == null || tyDecl == null) { valid = false; break }
                val phaseVar = phaseDecl.nameAsString
                val txVar = txDecl.nameAsString
                val tyVar = tyDecl.nameAsString
                if (!isMod(txDecl.initializer.get(), phaseVar, 4) || !isDiv4Mod2(tyDecl.initializer.get(), phaseVar)) {
                    valid = false; break
                }
                val uvStmts = (idx + 4..idx + 7).map { block.statements[it] }
                val uvDecls = uvStmts.mapNotNull { singleVarDecl(it, "float") }
                if (uvDecls.size != 4) { valid = false; break }
                val uvEdits = uvDecls.mapNotNull { decl ->
                    uvSliceValue(decl.initializer.get(), txVar, tyVar)?.let { decl to it }
                }
                if (uvEdits.size != 4) { valid = false; break }
                val txUses = block.findAll(NameExpr::class.java).filter { it.nameAsString == txVar && it !== txDecl.nameAsExpression }
                val tyUses = block.findAll(NameExpr::class.java).filter { it.nameAsString == tyVar && it !== tyDecl.nameAsExpression }
                if (txUses.size != 2 || tyUses.size != 2 ||
                    txUses.any { u -> uvStmts.none { it.isAncestorOf(u) } } ||
                    tyUses.any { u -> uvStmts.none { it.isAncestorOf(u) } }
                ) { valid = false; break }
                sites += SliceSite(
                    texStmt = stmt,
                    texCall = call,
                    block = block,
                    phaseStmt = block.statements[idx + 1] as ExpressionStmt,
                    phaseVar = phaseVar,
                    txStmt = block.statements[idx + 2] as ExpressionStmt,
                    tyStmt = block.statements[idx + 3] as ExpressionStmt,
                    uvEdits = uvEdits
                )
            }
            if (!valid || sites.isEmpty()) continue
            report += ReportNote(
                "Vanilla resources",
                "`$unitFile`: replaced 1.21.1 celestial moon sheet `textures/environment/moon_phases.png` with 26.1.2 SkyRenderer#buildMoonPhases per-phase atlas textures `textures/environment/celestial/moon/<phase>.png` (pixel-identical 32x32 slices, [0..1] UVs)"
            )
            lateFieldRemovals += field
            actions += {
                for (site in sites) {
                    val expr = StaticJavaParser.parseExpression<Expression>(
                        "net.minecraft.resources.Identifier.withDefaultNamespace(\"textures/environment/celestial/moon/\" + " +
                            "net.minecraft.world.level.MoonPhase.values()[Math.floorMod(${site.phaseVar}, net.minecraft.world.level.MoonPhase.COUNT)].getSerializedName() + \".png\")"
                    )
                    site.texCall.setArgument(1, expr)
                    val moved = site.texStmt.clone()
                    site.texStmt.remove()
                    site.txStmt.remove()
                    site.tyStmt.remove()
                    val anchor = site.block.statements.indexOfFirst { it === site.phaseStmt }
                    if (anchor >= 0) {
                        site.block.addStatement(anchor + 1, moved)
                    }
                    for ((uvDecl, uvLit) in site.uvEdits) {
                        uvDecl.setInitializer(StaticJavaParser.parseExpression(uvLit))
                    }
                }
            }
        }
    }

    private fun planBatchA26RenderContracts(
        unit: CompilationUnit,
        reprints: MutableList<Expression>,
        actions: MutableList<() -> Unit>
    ) {
        fun resolveTypeFqn(t: com.github.javaparser.ast.type.ClassOrInterfaceType): String? = runCatching {
            val r = t.resolve()
            if (r.isReferenceType) r.asReferenceType().qualifiedName else null
        }.getOrNull()

        fun resolveExprFqn(e: Expression): String? = runCatching {
            val r = e.calculateResolvedType()
            if (r.isReferenceType) r.asReferenceType().qualifiedName else null
        }.getOrNull()

        // DefaultVertexFormat.NEW_ENTITY -> ENTITY
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            if (fa.nameAsString == "NEW_ENTITY" && fieldOwner(fa) == (DEFAULT_VERTEX_FORMAT to "NEW_ENTITY")) {
                touchedUnits += unit
                actions += { fa.setName("ENTITY") }
            }
        }

        // FogRenderer.levelFogColor() / setupNoFog()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString in setOf("levelFogColor", "setupNoFog") && call.arguments.isEmpty() &&
                methodOwner(call) == "net.minecraft.client.renderer.FogRenderer"
            ) {
                val st = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
                touchedUnits += unit
                actions += { if (st.parentNode.isPresent) st.remove() }
            }
        }

        // GameRenderer.getPositionShader() / getParticleShader() args -> null, getRenderDistance(), lightTexture()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.arguments.isNotEmpty() || call.nameAsString !in setOf("getPositionShader", "getParticleShader", "getRenderDistance", "lightTexture")) continue
            val owner = methodOwner(call) ?: continue
            when {
                owner == "net.minecraft.client.renderer.GameRenderer" && call.nameAsString in setOf("getPositionShader", "getParticleShader") && call.arguments.isEmpty() -> {
                    if (call.parentNode.orElse(null) !is ExpressionStmt) {
                        touchedUnits += unit
                        actions += { if (call.parentNode.isPresent) call.replace(NullLiteralExpr()) }
                    }
                }
                owner == "net.minecraft.client.renderer.GameRenderer" && call.nameAsString == "getRenderDistance" && call.arguments.isEmpty() -> {
                    touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) {
                            call.replace(StaticJavaParser.parseExpression("(net.minecraft.client.Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0F)"))
                        }
                    }
                }
                owner == "net.minecraft.client.renderer.GameRenderer" && call.nameAsString == "lightTexture" && call.arguments.isEmpty() -> {
                    lightTextureUsed = true
                    touchedUnits += unit
                    actions += { if (call.parentNode.isPresent) call.replace(StaticJavaParser.parseExpression("$lightTextureHelper.INSTANCE")) }
                }
            }
        }

        // LightTexture types & imports in custom effects / weather renderers
        val hasLightTextureTypeOrImport = unit.imports.any { !it.isStatic && it.nameAsString == "net.minecraft.client.renderer.LightTexture" } ||
            unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any {
                it.nameAsString == "LightTexture" && resolveTypeFqn(it) == "net.minecraft.client.renderer.LightTexture"
            }
        if (hasLightTextureTypeOrImport && (
                unit.findAll(MethodDeclaration::class.java).any { m -> m.parameters.any { p -> p.type.asString() == "LightTexture" } } ||
                    unit.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { v -> v.type.asString() == "LightTexture" } ||
                    unit.findAll(MethodCallExpr::class.java).any {
                        it.nameAsString in setOf("turnOnLightLayer", "turnOffLightLayer", "lightTexture") &&
                            methodOwner(it) in setOf("net.minecraft.client.renderer.LightTexture", "net.minecraft.client.renderer.GameRenderer")
                    }
                )
        ) {
            lightTextureUsed = true
            touchedUnits += unit
            for (imp in unit.imports.toList()) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraft.client.renderer.LightTexture") {
                    actions += { imp.setName(lightTextureHelper) }
                }
            }
            for (t in unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)) {
                if (t.nameAsString == "LightTexture" && resolveTypeFqn(t) == "net.minecraft.client.renderer.LightTexture") {
                    actions += {
                        if (t.scope.isPresent) t.setScope(StaticJavaParser.parseClassOrInterfaceType(pkg))
                        else if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == "LegacyLightTexture" } &&
                            unit.types.none { td -> td.nameAsString == "LegacyLightTexture" }) unit.addImport(lightTextureHelper)
                        t.setName("LegacyLightTexture")
                    }
                }
            }
        }

        val skipMirrorEffects = claimedMirrorEffects(unit)
        // DimensionSpecialEffects / RegisterDimensionSpecialEffectsEvent / DimensionSpecialEffectsManager / ClientLevel#effects/getSkyColor
        val dimEffectsFqn = "net.minecraft.client.renderer.DimensionSpecialEffects"
        val regDimEffectsFqn = "net.neoforged.neoforge.client.event.RegisterDimensionSpecialEffectsEvent"
        val regCustomEnvFqn = "net.neoforged.neoforge.client.event.RegisterCustomEnvironmentEffectRendererEvent"
        val dimManagerFqn = "net.neoforged.neoforge.client.DimensionSpecialEffectsManager"
        val clientLevelFqn = "net.minecraft.client.multiplayer.ClientLevel"

        if (!skipMirrorEffects) {
        for (imp in unit.imports.toList()) {
            if (!imp.isStatic && !imp.isAsterisk) {
                when (imp.nameAsString) {
                    dimEffectsFqn -> { customDimEffectsUsed = true; touchedUnits += unit; actions += { imp.setName(customDimEffectsHelper) } }
                    "$dimEffectsFqn.SkyType" -> { customDimEffectsUsed = true; touchedUnits += unit; actions += { imp.setName("$customDimEffectsHelper.SkyType") } }
                    regDimEffectsFqn -> { touchedUnits += unit; actions += { imp.setName(regCustomEnvFqn) } }
                }
            }
        }
        for (t in unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)) {
            if (t.nameAsString != "DimensionSpecialEffects" && t.nameAsString != "RegisterDimensionSpecialEffectsEvent") continue
            val qn = resolveTypeFqn(t)
            when {
                t.nameAsString == "DimensionSpecialEffects" && qn == dimEffectsFqn -> {
                    customDimEffectsUsed = true; touchedUnits += unit
                    actions += {
                        if (t.scope.isPresent) t.setScope(StaticJavaParser.parseClassOrInterfaceType(pkg))
                        else if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == "LegacyCustomDimensionEffects" } &&
                            unit.types.none { td -> td.nameAsString == "LegacyCustomDimensionEffects" }) unit.addImport(customDimEffectsHelper)
                        t.setName("LegacyCustomDimensionEffects")
                    }
                }
                t.nameAsString == "RegisterDimensionSpecialEffectsEvent" && qn == regDimEffectsFqn -> {
                    customDimEffectsUsed = true; touchedUnits += unit
                    actions += {
                        if (t.scope.isPresent) t.setScope(StaticJavaParser.parseClassOrInterfaceType("net.neoforged.neoforge.client.event"))
                        else if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == "RegisterCustomEnvironmentEffectRendererEvent" } &&
                            unit.types.none { td -> td.nameAsString == "RegisterCustomEnvironmentEffectRendererEvent" }) unit.addImport(regCustomEnvFqn)
                        t.setName("RegisterCustomEnvironmentEffectRendererEvent")
                    }
                }
            }
        }
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            val sc = fa.scope as? NameExpr ?: continue
            if (sc.nameAsString == "DimensionSpecialEffects") {
                customDimEffectsUsed = true; touchedUnits += unit
                actions += { sc.replace(StaticJavaParser.parseExpression(customDimEffectsHelper)) }
            }
        }
        val hasRegDimEffects = unit.imports.any { it.nameAsString == regDimEffectsFqn } ||
            unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any { it.nameAsString == "RegisterDimensionSpecialEffectsEvent" }
        val hasDimManager = unit.imports.any { it.nameAsString == dimManagerFqn } ||
            unit.findAll(NameExpr::class.java).any { it.nameAsString == "DimensionSpecialEffectsManager" }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val matchDim = when (call.nameAsString) {
                "register" -> hasRegDimEffects && call.arguments.size == 2
                "getSkyColor" -> call.arguments.size == 2
                "getForType" -> hasDimManager && call.arguments.size == 1
                "effects" -> call.arguments.isEmpty()
                else -> false
            }
            if (!matchDim) continue
            val owner = methodOwner(call) ?: continue
            when {
                owner == regDimEffectsFqn && call.nameAsString == "register" && call.arguments.size == 2 -> {
                    val ev = call.scope.orElse(null) ?: continue
                    customDimEffectsUsed = true; touchedUnits += unit
                    actions += {
                        val arg0 = call.getArgument(0).clone()
                        for (mc in arg0.findAll(MethodCallExpr::class.java)) {
                            if (mc.nameAsString == "location" && mc.arguments.isEmpty()) {
                                mc.setName("identifier")
                            }
                        }
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(customDimEffectsHelper),
                                "register",
                                com.github.javaparser.ast.NodeList(ev.clone(), arg0, call.getArgument(1).clone())
                            )
                        )
                    }
                }
                owner == dimManagerFqn && call.nameAsString == "getForType" && call.arguments.size == 1 -> {
                    customDimEffectsUsed = true; touchedUnits += unit
                    actions += {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(customDimEffectsHelper),
                                "getForType",
                                com.github.javaparser.ast.NodeList(call.getArgument(0).clone())
                            )
                        )
                    }
                }
                owner == clientLevelFqn && call.nameAsString == "effects" && call.arguments.isEmpty() -> {
                    val parent = call.parentNode.orElse(null) as? MethodCallExpr
                    if (parent?.nameAsString == "isFoggyAt") continue
                    val lvl = call.scope.orElse(null) ?: continue
                    customDimEffectsUsed = true; touchedUnits += unit
                    actions += {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(customDimEffectsHelper),
                                "forLevel",
                                com.github.javaparser.ast.NodeList(lvl.clone())
                            )
                        )
                    }
                }
                owner == clientLevelFqn && call.nameAsString == "getSkyColor" && call.arguments.size == 2 -> {
                    val lvl = call.scope.orElse(null) ?: continue
                    customDimEffectsUsed = true; touchedUnits += unit
                    actions += {
                        call.setScope(StaticJavaParser.parseExpression(customDimEffectsHelper))
                        call.setName("skyColor")
                        call.arguments.add(0, lvl.clone())
                    }
                }
            }
        }
        } else {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "getSkyColor" || call.arguments.size != 2) continue
                val owner = methodOwner(call) ?: continue
                if (owner != clientLevelFqn) continue
                val lvl = call.scope.orElse(null) ?: continue
                customDimEffectsUsed = true; touchedUnits += unit
                actions += {
                    call.setScope(StaticJavaParser.parseExpression(customDimEffectsHelper))
                    call.setName("skyColor")
                    call.arguments.add(0, lvl.clone())
                }
            }
        }

        // ShaderInstance / Uniform / RegisterShadersEvent + RenderSystem getShader/setShader + AFTER_WEATHER multi-stage cleanup
        val shaderInstanceFqn = "net.minecraft.client.renderer.ShaderInstance"
        val uniformFqn = "com.mojang.blaze3d.shaders.Uniform"
        val regShadersFqn = "net.neoforged.neoforge.client.event.RegisterShadersEvent"

        for (imp in unit.imports.toList()) {
            if (!imp.isStatic && !imp.isAsterisk) {
                when (imp.nameAsString) {
                    shaderInstanceFqn -> { shaderUsed = true; touchedUnits += unit; actions += { imp.setName(shaderHelper) } }
                    uniformFqn -> { uniformUsed = true; touchedUnits += unit; actions += { imp.setName(uniformHelper) } }
                    regShadersFqn -> { registerShadersUsed = true; shaderUsed = true; uniformUsed = true; worldUsed = true; touchedUnits += unit; actions += { imp.setName(registerShadersHelper) } }
                }
            }
        }
        for (t in unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)) {
            if (t.nameAsString !in setOf("ShaderInstance", "Uniform", "RegisterShadersEvent")) continue
            val qn = resolveTypeFqn(t)
            when {
                t.nameAsString == "ShaderInstance" && qn == shaderInstanceFqn -> {
                    shaderUsed = true; touchedUnits += unit
                    actions += {
                        if (t.scope.isPresent) t.setScope(StaticJavaParser.parseClassOrInterfaceType(pkg))
                        else if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == "LegacyShaderInstance" } &&
                            unit.types.none { td -> td.nameAsString == "LegacyShaderInstance" }) unit.addImport(shaderHelper)
                        t.setName("LegacyShaderInstance")
                    }
                }
                t.nameAsString == "Uniform" && qn == uniformFqn -> {
                    uniformUsed = true; touchedUnits += unit
                    actions += {
                        if (t.scope.isPresent) t.setScope(StaticJavaParser.parseClassOrInterfaceType(pkg))
                        else if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == "LegacyUniform" } &&
                            unit.types.none { td -> td.nameAsString == "LegacyUniform" }) unit.addImport(uniformHelper)
                        t.setName("LegacyUniform")
                    }
                }
                t.nameAsString == "RegisterShadersEvent" && qn == regShadersFqn -> {
                    registerShadersUsed = true; shaderUsed = true; uniformUsed = true; worldUsed = true; touchedUnits += unit
                    actions += {
                        if (t.scope.isPresent) t.setScope(StaticJavaParser.parseClassOrInterfaceType(pkg))
                        else if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == "LegacyRegisterShadersEvent" } &&
                            unit.types.none { td -> td.nameAsString == "LegacyRegisterShadersEvent" }) unit.addImport(registerShadersHelper)
                        t.setName("LegacyRegisterShadersEvent")
                    }
                }
            }
        }

        val shaderSubclasses = unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { cls ->
            if (cls.extendedTypes.isEmpty()) return@filter false
            val r = runCatching { cls.resolve() }.getOrNull() ?: return@filter false
            r.qualifiedName == shaderInstanceFqn || runCatching { r.allAncestors.any { it.qualifiedName == shaderInstanceFqn } }.getOrDefault(false)
        }.toSet()

        val hasRenderSystem = unit.imports.any { it.nameAsString == RENDER_SYSTEM } ||
            unit.findAll(NameExpr::class.java).any { it.nameAsString == "RenderSystem" }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val matchShader = (hasRenderSystem && call.nameAsString == "getShader" && call.arguments.isEmpty()) ||
                (hasRenderSystem && call.nameAsString == "setShader" && call.arguments.size == 1) ||
                (call.nameAsString == "drawWithShader" && call.arguments.size == 1 && shaderSubclasses.isNotEmpty())
            if (!matchShader) continue
            val owner = methodOwner(call) ?: continue
            when {
                owner == RENDER_SYSTEM && call.nameAsString == "getShader" && call.arguments.isEmpty() -> {
                    shaderUsed = true; touchedUnits += unit
                    actions += { if (call.parentNode.isPresent) call.replace(StaticJavaParser.parseExpression("$shaderHelper.current()")) }
                }
                owner == RENDER_SYSTEM && call.nameAsString == "setShader" && call.arguments.size == 1 -> {
                    val arg = call.getArgument(0)
                    if (arg is MethodReferenceExpr && arg.identifier.startsWith("get") &&
                        (arg.scope as? com.github.javaparser.ast.expr.TypeExpr)?.type?.asString()?.endsWith("GameRenderer") == true
                    ) continue
                    shaderUsed = true; touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) {
                            call.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression(shaderHelper),
                                    "setCurrent",
                                    com.github.javaparser.ast.NodeList(arg.clone())
                                )
                            )
                        }
                    }
                }
                owner == BUFFER_UPLOADER && call.nameAsString == "drawWithShader" && call.arguments.size == 1 &&
                    call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) in shaderSubclasses -> {
                    shaderUsed = true; worldUsed = true; uniformUsed = true; touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) {
                            call.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression(shaderHelper),
                                    "drawMesh",
                                    com.github.javaparser.ast.NodeList(call.getArgument(0).clone())
                                )
                            )
                        }
                    }
                }
            }
        }

        // Clean RenderSystem blend/depth/setShaderColor inside multi-stage RenderLevelStageEvent methods (AFTER_WEATHER + ShaderInstance)
        for (method in worldHandled) {
            if (method.findCompilationUnit().orElse(null) !== unit) continue
            val body = method.body.orElse(null) ?: continue
            for (st in body.findAll(ExpressionStmt::class.java)) {
                val c = st.expression as? MethodCallExpr ?: continue
                if (c.nameAsString !in setOf("enableBlend", "disableBlend", "enableDepthTest", "disableDepthTest", "setShaderColor")) continue
                if (methodOwner(c) != RENDER_SYSTEM) continue
                when {
                    c.nameAsString in setOf("enableBlend", "disableBlend", "enableDepthTest", "disableDepthTest") && c.arguments.isEmpty() -> {
                        touchedUnits += unit
                        actions += { if (st.parentNode.isPresent) st.remove() }
                    }
                    c.nameAsString == "setShaderColor" && c.arguments.size == 4 -> {
                        worldUsed = true; touchedUnits += unit
                        actions += { if (c.parentNode.isPresent) c.setScope(StaticJavaParser.parseExpression(worldHelper)) }
                    }
                }
            }
        }

        // The type move covers imports and access transformers. JavaParser represents
        // RenderType.OutlineProperty.IS_OUTLINE in an expression as field accesses.
        for (constant in unit.findAll(FieldAccessExpr::class.java)) {
            if (constant.nameAsString !in setOf("IS_OUTLINE", "AFFECTS_OUTLINE", "NONE")) continue
            if (fieldOwner(constant)?.first != "$OLD_RENDER_TYPE.OutlineProperty") continue
            if (constant.scope.toString() !in setOf("OutlineProperty", "RenderType.OutlineProperty",
                    "$OLD_RENDER_TYPE.OutlineProperty")) continue
            touchedUnits += unit
            actions += {
                constant.setScope(StaticJavaParser.parseExpression(
                    "net.minecraft.client.renderer.rendertype.RenderSetup.OutlineProperty"))
            }
        }

        // RenderStateShard & custom RenderType subclasses / 7-arg create(..., CompositeState)
        val renderStateShardFqn = "net.minecraft.client.renderer.RenderStateShard"
        val customRenderTypeClasses = unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { cls ->
            cls.extendedTypes.any { ext -> ext.nameAsString == "RenderType" && resolveTypeFqn(ext) == OLD_RENDER_TYPE }
        }
        val usesRenderStateShard = customRenderTypeClasses.isNotEmpty() ||
            unit.imports.any { it.nameAsString == renderStateShardFqn || it.nameAsString.startsWith("$renderStateShardFqn.") } ||
            unit.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == "create" && it.arguments.size == 7 &&
                    (methodOwner(it) == OLD_RENDER_TYPE || it.getArgument(6).let { a -> resolveExprFqn(a)?.contains("CompositeState") == true || a.toString().contains("CompositeState") })
            }
        if (usesRenderStateShard) {
            renderStateShardUsed = true; shaderUsed = true; touchedUnits += unit
            lateRenderStateShardUnits += unit
            lateCustomRenderTypeClasses += customRenderTypeClasses
            for (imp in unit.imports.toList()) {
                if (imp.nameAsString == renderStateShardFqn) {
                    actions += { imp.setName(renderStateHelper) }
                } else if (imp.nameAsString.startsWith("$renderStateShardFqn.")) {
                    val suffix = imp.nameAsString.removePrefix(renderStateShardFqn)
                    actions += { imp.setName(renderStateHelper + suffix) }
                }
            }
            // DepthTestStateShard subclasses that assign setupState using removed RenderSystem.enableDepthTest/depthFunc
            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val extendsDepth = cls.extendedTypes.any { ext ->
                    ext.nameAsString == "DepthTestStateShard" &&
                        (resolveTypeFqn(ext) == "$renderStateShardFqn.DepthTestStateShard" ||
                            unit.imports.any { it.nameAsString == "$renderStateShardFqn.DepthTestStateShard" || it.nameAsString == renderStateShardFqn })
                }
                if (!extendsDepth) continue
                for (stmt in cls.findAll(ExpressionStmt::class.java)) {
                    val mc = stmt.expression as? MethodCallExpr ?: continue
                    val sc = (mc.scope.orElse(null) as? NameExpr)?.nameAsString
                    if (sc != "RenderSystem" && methodOwner(mc) != RENDER_SYSTEM) continue
                    when {
                        mc.nameAsString in setOf("enableDepthTest", "disableDepthTest") && mc.arguments.isEmpty() -> {
                            actions += { if (stmt.parentNode.isPresent) stmt.remove() }
                        }
                        mc.nameAsString == "depthFunc" && mc.arguments.size == 1 -> {
                            val arg = mc.getArgument(0)
                            actions += {
                                if (stmt.parentNode.isPresent) {
                                    stmt.replace(StaticJavaParser.parseStatement("this.func = ${arg.clone()};"))
                                }
                            }
                        }
                    }
                }
            }
            for (t in unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)) {
                if (t.nameAsString != "RenderStateShard") continue
                val qn = resolveTypeFqn(t)
                if (t.nameAsString == "RenderStateShard" && qn == renderStateShardFqn) {
                    actions += {
                        if (t.scope.isPresent) t.setScope(StaticJavaParser.parseClassOrInterfaceType(pkg))
                        t.setName("LegacyRenderStateShard")
                    }
                }
            }
            for (fa in unit.findAll(FieldAccessExpr::class.java)) {
                val sc = fa.scope as? NameExpr ?: continue
                if (sc.nameAsString == "RenderStateShard") {
                    actions += { sc.replace(StaticJavaParser.parseExpression(renderStateHelper)) }
                }
            }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (!((call.nameAsString == "create" && call.arguments.size == 7) ||
                        call.nameAsString in setOf("setTextureMatrix", "resetTextureMatrix"))
                ) continue
                val owner = methodOwner(call)
                when {
                    call.nameAsString == "create" && call.arguments.size == 7 &&
                        (owner == OLD_RENDER_TYPE || call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) in customRenderTypeClasses) -> {
                        actions += {
                            call.setScope(StaticJavaParser.parseExpression(renderStateHelper))
                            reprints += call
                        }
                    }
                    owner == RENDER_SYSTEM && call.nameAsString in setOf("setTextureMatrix", "resetTextureMatrix") -> {
                        actions += { call.setScope(StaticJavaParser.parseExpression(renderStateHelper)) }
                    }
                }
            }
            for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
                if (ref.identifier in setOf("setTextureMatrix", "resetTextureMatrix") &&
                    (ref.scope as? TypeExpr)?.type?.asString()?.endsWith("RenderSystem") == true
                ) {
                    actions += {
                        ref.setScope(TypeExpr(StaticJavaParser.parseClassOrInterfaceType(renderStateHelper)))
                        reprints += ref
                    }
                }
            }
        }

        // HUD overlay listeners (RegisterGuiLayersEvent / helpers using ONE_MINUS_DST_COLOR crosshair blend)
        val regGuiLayersFqn = "net.neoforged.neoforge.client.event.RegisterGuiLayersEvent"
        val hasGuiLayers = unit.imports.any { it.nameAsString == regGuiLayersFqn } ||
            unit.findAll(MethodDeclaration::class.java).any { m -> m.parameters.any { p -> p.type.asString().endsWith("RegisterGuiLayersEvent") } }
        if (hasGuiLayers) {
            val blitCrosshair = unit.findAll(MethodCallExpr::class.java).any { c ->
                c.nameAsString == "blendFuncSeparate" && c.arguments.size == 4 && methodOwner(c) == RENDER_SYSTEM &&
                    c.getArgument(0).toString().contains("ONE_MINUS_DST_COLOR")
            }
            for (st in unit.findAll(ExpressionStmt::class.java)) {
                val c = st.expression as? MethodCallExpr ?: continue
                if (c.nameAsString !in setOf("enableBlend", "disableBlend", "blendFuncSeparate")) continue
                if (methodOwner(c) != RENDER_SYSTEM) continue
                if (c.nameAsString in setOf("enableBlend", "disableBlend", "blendFuncSeparate")) {
                    touchedUnits += unit
                    actions += { if (st.parentNode.isPresent) st.remove() }
                }
            }
            if (blitCrosshair) {
                for (c in unit.findAll(MethodCallExpr::class.java)) {
                    if (c.nameAsString == "blit" && c.arguments.isNotEmpty() && c.getArgument(0).toString().contains("GUI_TEXTURED")) {
                        touchedUnits += unit
                        actions += {
                            c.setArgument(0, StaticJavaParser.parseExpression("net.minecraft.client.renderer.RenderPipelines.CROSSHAIR"))
                            reprints += c
                        }
                    }
                }
            }
        }

        // Batch A27.4B: Sky / Clouds / CubicSampler / LightTexture.getBrightness / LevelRenderer#tick / LevelRendererAccessor
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val encMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            val encClass = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            val isDimEffects = isDimensionEffectsClass(encClass)
            val isLevelRendererMixinClass = encClass?.annotations?.any { ann ->
                ann.nameAsString.substringAfterLast('.') == "Mixin" &&
                    ann.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).any { ce ->
                        runCatching { ce.type.resolve().asReferenceType().qualifiedName }.getOrNull() == LEVEL_RENDERER ||
                            ce.type.asString().substringAfterLast('.') == "LevelRenderer"
                    }
            } == true
            val isGuiOverlay = isDimEffects ||
                (encClass?.implementedTypes?.any { it.nameAsString in setOf("Layer", "LayeredDraw.Layer") } == true) ||
                (encMethod?.parameters?.any { p ->
                    p.type.asString().substringAfterLast('.') in setOf("GuiGraphics", "GuiGraphicsExtractor", "DeltaTracker", "RenderGuiLayerEvent")
                } == true)
            when (call.nameAsString) {
                "getBrightness" -> if (call.arguments.size == 2 &&
                    !(hasLegacyCustomRenderTypes && unit.findAll(MethodCallExpr::class.java).any {
                        it.nameAsString == "entityNoOutline" && methodOwner(it) == OLD_RENDER_TYPE
                    })
                ) {
                    val owner = methodOwner(call)
                    val scText = call.scope.orElse(null)?.toString()
                    if (owner == "net.minecraft.client.renderer.LightTexture" || scText == "LightTexture") {
                        lightTextureUsed = true; touchedUnits += unit
                        actions += {
                            if (call.parentNode.isPresent) call.setScope(StaticJavaParser.parseExpression(lightTextureHelper))
                        }
                    }
                }
                "getDarkenWorldAmount" -> if (call.arguments.size == 1 &&
                    (methodOwner(call) == "net.minecraft.client.renderer.GameRenderer" || call.scope.orElse(null)?.toString()?.contains("gameRenderer") == true)
                ) {
                    touchedUnits += unit
                    actions += { if (call.parentNode.isPresent) call.setName("getBossOverlayWorldDarkening") }
                }
                "getCloudsType" -> if (call.arguments.isEmpty() && methodOwner(call) == "net.minecraft.client.Options") {
                    touchedUnits += unit
                    actions += { if (call.parentNode.isPresent) call.setName("getCloudStatus") }
                }
                "clouds", "cloudsDepthOnly" -> if (call.arguments.isEmpty() &&
                    (methodOwner(call) in setOf(OLD_RENDER_TYPE, "net.minecraft.client.renderer.rendertype.RenderType") ||
                        call.scope.orElse(null)?.toString() == "RenderType")
                ) {
                    skyCloudsUsed = true; touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) call.setScope(StaticJavaParser.parseExpression(skyCloudsHelper))
                    }
                }
                "cutout" -> if (!hasLegacyCustomRenderTypes && call.arguments.isEmpty() &&
                    (methodOwner(call) in setOf(OLD_RENDER_TYPE, "net.minecraft.client.renderer.rendertype.RenderType") ||
                        call.scope.orElse(null)?.toString() == "RenderType") &&
                    (call.parentNode.orElse(null) as? MethodCallExpr)?.let {
                        it.nameAsString == "getBuffer" && it.arguments.size == 1 && it.getArgument(0) === call
                    } == true
                ) {
                    touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) call.replace(StaticJavaParser.parseExpression("net.minecraft.client.renderer.Sheets.cutoutBlockSheet()"))
                    }
                }
                "setupRenderState", "clearRenderState" -> if (call.arguments.isEmpty() && (isDimEffects || isLevelRendererMixinClass) &&
                    methodOwner(call) in setOf(
                        OLD_RENDER_TYPE,
                        "net.minecraft.client.renderer.rendertype.RenderType",
                        "net.minecraft.client.renderer.RenderStateShard",
                        "net.minecraft.client.renderer.rendertype.RenderStateShard"
                    )
                ) {
                    val st = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
                    touchedUnits += unit
                    actions += { if (st.parentNode.isPresent) st.remove() }
                }
                "disableCull", "enableCull", "enableDepthTest", "disableDepthTest",
                "enableBlend", "disableBlend", "defaultBlendFunc", "blendFuncSeparate" -> {
                    if (!isDimEffects || methodOwner(call) != RENDER_SYSTEM) continue
                    if (encMethod in worldHandled) continue
                    val st = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
                    touchedUnits += unit
                    actions += { if (st.parentNode.isPresent) st.remove() }
                }
                "depthMask" -> {
                    if (!isGuiOverlay || methodOwner(call) != RENDER_SYSTEM) continue
                    if (encMethod in worldHandled) continue
                    val st = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
                    touchedUnits += unit
                    actions += { if (st.parentNode.isPresent) st.remove() }
                }
                "setShaderTexture", "_setShaderTexture" -> if (call.arguments.size == 2 && isDimEffects && methodOwner(call) == RENDER_SYSTEM &&
                    intArgValue(call.getArgument(0)) == 0 && encMethod !in worldHandled
                ) {
                    skyCloudsUsed = true; touchedUnits += unit
                    lateSkyTexUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) {
                            call.setName("setShaderTexture")
                            call.setScope(StaticJavaParser.parseExpression(skyCloudsHelper))
                        }
                    }
                }
                "drawWithShader" -> if (call.arguments.size == 1 && isDimEffects && methodOwner(call) == BUFFER_UPLOADER &&
                    encMethod !in worldHandled &&
                    call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) !in shaderSubclasses
                ) {
                    skyCloudsUsed = true; touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) call.setScope(StaticJavaParser.parseExpression(skyCloudsHelper))
                    }
                }
                "gaussianSampleVec3" -> if (call.arguments.size == 2 &&
                    (methodOwner(call) == "net.minecraft.util.CubicSampler" || call.scope.orElse(null)?.toString() == "CubicSampler")
                ) {
                    skyCloudsUsed = true; touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) call.setScope(StaticJavaParser.parseExpression(skyCloudsHelper))
                    }
                }
                "getSunAngle" -> if (call.arguments.size == 1 &&
                    methodOwner(call) in setOf(clientLevelFqn, "net.minecraft.world.level.Level", "net.minecraft.world.level.LevelTimeAccess") &&
                    call.scope.orElse(null)?.let { sc ->
                        runCatching { Neo2612Resolution.type(sc, types) }.getOrNull()?.let { rt ->
                            rt.isReferenceType && (
                                rt.asReferenceType().qualifiedName in setOf(clientLevelFqn, "net.minecraft.world.level.Level") ||
                                    rt.asReferenceType().allAncestors.any { anc -> anc.qualifiedName == "net.minecraft.world.level.Level" }
                            )
                        }
                    } != false
                ) {
                    val sc = call.scope.orElse(null) ?: continue
                    skyCloudsUsed = true; touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) {
                            call.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression(skyCloudsHelper),
                                    "getSunAngle",
                                    com.github.javaparser.ast.NodeList(sc.clone(), call.getArgument(0).clone())
                                )
                            )
                        }
                    }
                }
                "getSkyColor" -> if (call.arguments.isEmpty() && methodOwner(call) == "net.minecraft.world.level.biome.Biome") {
                    val sc = call.scope.orElse(null) ?: continue
                    skyCloudsUsed = true; touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) {
                            call.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression(skyCloudsHelper),
                                    "getSkyColor",
                                    com.github.javaparser.ast.NodeList(sc.clone())
                                )
                            )
                        }
                    }
                }
                "getBlockPosition" -> if (call.arguments.isEmpty() && methodOwner(call) == CAMERA) {
                    touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) call.setName("blockPosition")
                    }
                }
                "fromRGB24" -> if (call.arguments.size == 1 && methodOwner(call) == "net.minecraft.world.phys.Vec3") {
                    // Registry codecs also decode colours on the dedicated server.
                    rgbUsed = true; touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) call.setScope(StaticJavaParser.parseExpression(rgbHelper))
                    }
                }
                "getStarBrightness" -> if (call.arguments.size == 1 && methodOwner(call) == clientLevelFqn) {
                    val sc = call.scope.orElse(null) ?: continue
                    skyCloudsUsed = true; touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) {
                            call.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression(skyCloudsHelper),
                                    "getStarBrightness",
                                    com.github.javaparser.ast.NodeList(sc.clone(), call.getArgument(0).clone())
                                )
                            )
                        }
                    }
                }
                "getCloudColor" -> if (call.arguments.size == 1 && methodOwner(call) == clientLevelFqn) {
                    val sc = call.scope.orElse(null) ?: continue
                    skyCloudsUsed = true; touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) {
                            call.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression(skyCloudsHelper),
                                    "getCloudColor",
                                    com.github.javaparser.ast.NodeList(sc.clone(), call.getArgument(0).clone())
                                )
                            )
                        }
                    }
                }
                "tick" -> if (call.arguments.isEmpty() && methodOwner(call) == LEVEL_RENDERER) {
                    touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) {
                            call.addArgument(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera()"))
                        }
                    }
                }
            }
        }

        // Rewrite calls to @Mixin(LevelRenderer.class) accessors/invokers directly onto LegacySkyCloudsCompat
        if (levelRendererAccMembers.isNotEmpty()) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                val candidates = levelRendererAccMembers.filter {
                    it.methodName == call.nameAsString && it.paramCount == call.arguments.size
                }
                if (candidates.isEmpty()) continue
                val sc = call.scope.orElse(null) ?: continue
                val owner = methodOwner(call) ?: resolveExprFqn(sc)
                var unwrapped: Expression = sc
                while (unwrapped is EnclosedExpr) unwrapped = unwrapped.inner
                val castTypeName = (unwrapped as? CastExpr)?.type?.asString()
                val matched = candidates.firstOrNull { cand ->
                    (owner != null && owner == cand.ifaceFqn) ||
                        (castTypeName != null && (castTypeName == cand.ifaceSimpleName || castTypeName == cand.ifaceFqn))
                } ?: continue
                if (matched.isBuildClouds) {
                    skyCloudsUsed = true; touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) {
                            call.setScope(StaticJavaParser.parseExpression<Expression>(skyCloudsHelper))
                            call.setName("buildClouds")
                        }
                    }
                } else {
                    vboUsed = true; skyCloudsUsed = true; touchedUnits += unit
                    actions += {
                        if (call.parentNode.isPresent) {
                            val recvExpr: Expression = if (unwrapped is CastExpr &&
                                (unwrapped.type.asString() == matched.ifaceSimpleName || unwrapped.type.asString() == matched.ifaceFqn)
                            ) {
                                unwrapped.expression
                            } else {
                                StaticJavaParser.parseExpression<Expression>("($LEVEL_RENDERER) (Object) (${sc})")
                            }
                            call.setScope(StaticJavaParser.parseExpression<Expression>(skyCloudsHelper))
                            call.setName(matched.helperMethod)
                            // Keep the original arguments attached for the source-bound type and member edits.
                            call.arguments.addFirst(recvExpr)
                            reprints += call
                        }
                    }
                }
            }
        }

        // @Mixin(LevelRenderer.class) accessor interfaces: strip rewritten @Accessor/@Invoker methods so SpongeMixin stays Variant.ACCESSOR
        for (iface in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (!iface.isInterface) continue
            val mixin = iface.annotations.firstOrNull { it.nameAsString.endsWith("Mixin") } ?: continue
            val targetsLevelRenderer = mixin.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).any {
                runCatching { it.type.resolve().describe() }.getOrNull() == LEVEL_RENDERER || it.type.asString() == "LevelRenderer"
            }
            if (!targetsLevelRenderer) continue
            val lrAccTargets = setOf("skyBuffer", "darkBuffer", "starBuffer", "cloudBuffer", "prevCloudsType", "generateClouds")
            var ifaceTouched = false
            for (m in iface.methods) {
                val accAnn = m.annotations.firstOrNull { it.nameAsString.endsWith("Accessor") }
                val invAnn = m.annotations.firstOrNull { it.nameAsString.endsWith("Invoker") }
                if (accAnn != null) {
                    val accTarget = when (accAnn) {
                        is com.github.javaparser.ast.expr.SingleMemberAnnotationExpr -> (accAnn.memberValue as? com.github.javaparser.ast.expr.StringLiteralExpr)?.asString()
                        is com.github.javaparser.ast.expr.NormalAnnotationExpr -> accAnn.pairs.firstOrNull { it.nameAsString == "value" }?.value?.let { (it as? com.github.javaparser.ast.expr.StringLiteralExpr)?.asString() }
                        else -> null
                    }
                    if (accTarget in lrAccTargets && (m.parameters.isEmpty() || (m.type.isVoidType && m.parameters.size == 1))) {
                        ifaceTouched = true
                        actions += { if (m.parentNode.isPresent) m.remove() }
                    }
                } else if (invAnn != null && (m.nameAsString == "callBuildClouds" || m.nameAsString == "buildClouds") && m.parameters.size == 5) {
                    ifaceTouched = true
                    actions += { if (m.parentNode.isPresent) m.remove() }
                }
            }
            if (ifaceTouched) {
                vboUsed = true; skyCloudsUsed = true; touchedUnits += unit
                actions += {
                    // Mixin classifies an interface with no accessor methods as an interface mixin.
                    // All of this interface's hooks now run through the static renderer adapter.
                    if (iface.members.isEmpty() && iface.extendedTypes.isEmpty() &&
                        iface.fullyQualifiedName.map { mixins.retireMainRegistration(project, it) }.orElse(false)) {
                        check(mixin.remove())
                    }
                    val remainingAnns = unit.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java)
                        .map { it.nameAsString.substringAfterLast('.') }.toSet()
                    if ("Mixin" !in remainingAnns) {
                        unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == "org.spongepowered.asm.mixin.Mixin" }
                    }
                    if ("Accessor" !in remainingAnns) {
                        unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == "org.spongepowered.asm.mixin.gen.Accessor" }
                    }
                    if ("Invoker" !in remainingAnns) {
                        unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == "org.spongepowered.asm.mixin.gen.Invoker" }
                    }
                    if ("Mutable" !in remainingAnns) {
                        unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == "org.spongepowered.asm.mixin.Mutable" }
                    }
                    val stillUsesVertexBuffer = unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)
                        .any { it.nameAsString == "VertexBuffer" } ||
                        unit.findAll(NameExpr::class.java).any { it.nameAsString == "VertexBuffer" }
                    if (!stillUsesVertexBuffer) {
                        unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == VERTEX_BUFFER }
                    }
                }
            }
        }
    }

    private fun isDimensionEffectsClass(cls: ClassOrInterfaceDeclaration?): Boolean {
        if (cls == null) return false
        if (cls.extendedTypes.any { t ->
                val n = t.asString().substringAfterLast('.')
                n in setOf("DimensionSpecialEffects", "OverworldEffects", "NetherEffects", "EndEffects", "LegacyCustomDimensionEffects")
            }
        ) return true
        return runCatching {
            val dimFqn = "net.minecraft.client.renderer.DimensionSpecialEffects"
            val r = cls.resolve()
            r.qualifiedName == dimFqn || r.qualifiedName == customDimEffectsHelper ||
                r.allAncestors.any { it.qualifiedName == dimFqn || it.qualifiedName == customDimEffectsHelper }
        }.getOrDefault(false)
    }

    fun generated(): Map<Path, String> {
        if (!worldUsed && !lineUsed && !colorUsed && !cameraUsed && !vboUsed &&
            !lightTextureUsed && !customDimEffectsUsed && !skyCloudsUsed && !shaderUsed && !uniformUsed &&
            !registerShadersUsed && !renderStateShardUsed && !rgbUsed
        ) return emptyMap()
        val result = linkedMapOf<Path, String>()
        fun template(name: String, packageName: String = pkg): String {
            var txt = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", packageName)
            if (modId != null) txt = txt.replace("@MODID@", modId)
            return txt
        }
        val root = project.resolve("src/main/java/${pkg.replace('.', '/')}")
        if (rgbUsed) result[root.parent.resolve("PackedRgb.java")] = template("PackedRgb", rgbHelper.substringBeforeLast('.'))
        if (worldUsed || shaderUsed) {
            val id = requireNotNull(modId) { "Immediate world render pipelines need a literal owning mod_id" }
            result[root.resolve("LegacyWorldGeometry.java")] = template("LegacyWorldGeometry")
                .replace("@MODID@", id)
                .replace("@LINE_CONSUMER@", if (lineUsed) "$lineHelper.nativeSegments(consumer)" else "consumer")
        }
        if (lineUsed) result[root.resolve("LegacyLineStrips.java")] = template("LegacyLineStrips")
        if (colorUsed) result[root.resolve("LegacyRenderColors.java")] = template("LegacyRenderColors")
        if (cameraUsed) result[root.resolve("LegacyCameraPlane.java")] = template("LegacyCameraPlane")
        if (vboUsed || skyCloudsUsed) {
            // The sky/cloud helper itself calls the legacy disc bridge even when no source
            // file names a VertexBuffer. Keep the required access tied to the emitted class.
            widenings.record(project, Neo2612AccessWidenings.Entry(
                SKY_RENDERER_AT, "1.21.1 LevelRenderer.skyBuffer/darkBuffer draw via SkyRenderer"))
            result[root.resolve("LegacyVertexBuffer.java")] = template("LegacyVertexBuffer")
        }
        if (lightTextureUsed || customDimEffectsUsed) result[root.resolve("LegacyLightTexture.java")] = template("LegacyLightTexture")
        if (customDimEffectsUsed) result[root.resolve("LegacyCustomDimensionEffects.java")] = template("LegacyCustomDimensionEffects")
        if (skyCloudsUsed) result[root.resolve("LegacySkyCloudsCompat.java")] = template("LegacySkyCloudsCompat")
        if (uniformUsed || shaderUsed) result[root.resolve("LegacyUniform.java")] = template("LegacyUniform")
        if (shaderUsed) result[root.resolve("LegacyShaderInstance.java")] = template("LegacyShaderInstance")
        if (registerShadersUsed) {
            requireNotNull(modId) { "LegacyRegisterShadersEvent needs a literal owning mod_id" }
            result[root.resolve("LegacyRegisterShadersEvent.java")] = template("LegacyRegisterShadersEvent")
        }
        if (renderStateShardUsed) result[root.resolve("LegacyRenderStateShard.java")] = template("LegacyRenderStateShard")
        return result
    }

    fun notes(): List<ReportNote> = report.toList()
}

package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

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
    private val types: TypeSolver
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
        private const val DUST = "net.minecraft.core.particles.DustParticleOptions"
        private const val CATNIP_COLOR = "net.createmod.catnip.theme.Color"
        private const val MTH = "net.minecraft.util.Mth"
        val names = listOf(RENDER_STAGE, BUFFER_UPLOADER, OLD_RENDER_TYPE, CAMERA, DUST, MTH,
            "getNearPlane", "lineStrip", "drawWithShader")
    }

    private val owner by lazy { requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
        "Render contracts need a literal mod_id or rootProject.name"
    } }
    private val modId = Neo2612ModMetadata.modIdOrNull(project)
    private val pkg by lazy { "com.modporter.generated.$owner.v2612.client" }
    private val worldHelper by lazy { "$pkg.LegacyWorldGeometry" }
    private val lineHelper by lazy { "$pkg.LegacyLineStrips" }
    private val colorHelper by lazy { "$pkg.LegacyRenderColors" }
    private val cameraHelper by lazy { "$pkg.LegacyCameraPlane" }
    private var worldUsed = false
    private var lineUsed = false
    private var colorUsed = false
    private var cameraUsed = false
    private val report = mutableListOf<ReportNote>()

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        planWorld(unit, actions)
        planLineAndCamera(unit, actions)
        planColors(unit, actions)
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

    private fun planLineAndCamera(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val usedBefore = lineUsed
        val cameraBefore = cameraUsed
        for (buffer in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getBuffer" && it.arguments.size == 1 }) {
            if (methodOwner(buffer) != MULTI_BUFFER) continue
            val lineStrip = buffer.getArgument(0) as? MethodCallExpr ?: continue
            if (lineStrip.nameAsString != "lineStrip" || lineStrip.arguments.isNotEmpty() || methodOwner(lineStrip) != OLD_RENDER_TYPE) continue
            Neo2612LineStripUses.requireSupported(unit, buffer, types)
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
        if (!usedBefore && lineUsed) report += ReportNote("Fishing lines", "1.21.1 lineStrip vertices become adjacent target LINES segments with exact window-scaled width; target BufferBuilder expands each logical endpoint pair to four physical vertices")
        if (!cameraBefore && cameraUsed) report += ReportNote("Camera near plane",
            "The legacy point query retains the source window aspect, global option FOV, fixed 0.05F distance and evaluation order; it does not use the target projection size or near distance. " +
                "Result identity escapes and project camera callback collisions refuse. Source Camera.java sha256 3f3d37289e5cef1cf23f6c913f13a381fd478bae2fab71f2bba38d5c6690187e; " +
                "target 26.1.2.126 Camera.java sha256 7cdf0c619b91061bb72dda1e79546b741183d1189fa92a204c1a18e46aab7395.")
    }

    private fun planColors(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val usedBefore = colorUsed
        for (creation in unit.findAll(ObjectCreationExpr::class.java).filter { it.arguments.size == 2 }) {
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
    private fun freshDustColor(unit: CompilationUnit, expression: Expression): Boolean {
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
        // Prove the virtual call uses the concrete Color factory, including a parameter shared by source callers.
        fun fresh(value: Expression): Boolean = creates(value, "org.joml.Vector3f") ||
            value is MethodCallExpr && value.nameAsString == "asVectorF" && value.arguments.isEmpty() &&
            methodOwner(value) == CATNIP_COLOR && value.scope.orElse(null)?.let { plainColor(it) || parameterColor(it) } == true
        if (fresh(expression)) return true
        val name = expression as? NameExpr ?: return false
        val variable = local(name) ?: return false
        if (variable.parentNode.orElse(null) !is VariableDeclarationExpr || variable.initializer.orElse(null)?.let(::fresh) != true) return false
        if (variable.findCompilationUnit().orElse(null) !== unit) return false
        val references = unit.findAll(NameExpr::class.java).filter {
            it.nameAsString == name.nameAsString && local(it) === variable
        }
        return references.any { it === name } && references.all { reference ->
            if (reference === name) true else {
                val assignment = reference.parentNode.orElse(null) as? AssignExpr
                assignment != null && assignment.target === reference && assignment.operator == AssignExpr.Operator.ASSIGN && fresh(assignment.value)
            }
        }
    }

    fun generated(): Map<Path, String> {
        if (!worldUsed && !lineUsed && !colorUsed && !cameraUsed) return emptyMap()
        val result = linkedMapOf<Path, String>()
        fun template(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
        val root = project.resolve("src/main/java/${pkg.replace('.', '/')}")
        if (worldUsed) {
            val id = requireNotNull(modId) { "Immediate world render pipelines need a literal owning mod_id" }
            result[root.resolve("LegacyWorldGeometry.java")] = template("LegacyWorldGeometry").replace("@MODID@", id)
        }
        if (lineUsed) result[root.resolve("LegacyLineStrips.java")] = template("LegacyLineStrips")
        if (colorUsed) result[root.resolve("LegacyRenderColors.java")] = template("LegacyRenderColors")
        if (cameraUsed) result[root.resolve("LegacyCameraPlane.java")] = template("LegacyCameraPlane")
        return result
    }

    fun notes(): List<ReportNote> = report.toList()
}

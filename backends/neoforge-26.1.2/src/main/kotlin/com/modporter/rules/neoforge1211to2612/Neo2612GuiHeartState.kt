package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserFieldDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserParameterDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserVariableDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Removes the closed 1.21.1 global render-state envelope around StarMeowCraft's custom health
 * hearts only after the ordinary API migration has carried every source `GuiGraphics#blit`
 * node onto 26.1.2 `RenderPipelines.GUI_TEXTURED` with the same texture and source arguments.
 *
 * 26.1.2 `GUI_TEXTURED` owns `BlendFunction.TRANSLUCENT` (`RenderPipelines.java:138-144,
 * :664`) and `GuiGraphicsExtractor#blit` resolves the supplied texture and submits it as
 * `TextureSetup.singleTexture` on a `BlitRenderState` (`GuiGraphicsExtractor.java:299-365,
 * :749-787). The old `enableBlend`, `disableBlend`, and `setShaderTexture` statements therefore
 * have no independent target operation for this admitted draw set. This collaborator does not
 * generalize that conclusion to another GUI method or another RenderSystem consumer.
 */
class Neo2612GuiHeartState(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val types: TypeSolver
) {
    companion object {
        private const val RENDER_SYSTEM = "com.mojang.blaze3d.systems.RenderSystem"
        private const val GUI_GRAPHICS = "net.minecraft.client.gui.GuiGraphics"
        private const val RESOURCE_LOCATION = "net.minecraft.resources.ResourceLocation"
        private const val RENDER_EVENT_PRE = "net.neoforged.neoforge.client.event.RenderGuiLayerEvent.Pre"
        private const val SUBSCRIBE_EVENT = "net.neoforged.bus.api.SubscribeEvent"
        private const val GUI_TEXTURED = "net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED"
        private const val HEART_PATH = "textures/gui/smc_effect_heart.png"
        private const val REFERENCE_SOURCE = "src/main/java/com/starmeow/smc/events/ClientForgeEvents.java"
        private const val REFERENCE_SOURCE_SHA256 = "9236b8deba995e1eaeafc219c65f778b2e19fde8c13ef9bcfbf28d357d3e0589"
        private const val TARGET_GUI_SOURCE = "net/minecraft/client/gui/GuiGraphicsExtractor.java"
        private const val TARGET_GUI_SHA256 = "5dc724e2ba65106e86634276c20da932a6b33a9aa59c31a59069d5981fe453cc"
        private const val TARGET_PIPELINES_SOURCE = "net/minecraft/client/renderer/RenderPipelines.java"
        private const val TARGET_PIPELINES_SHA256 = "e00b547f6b83a290f4cba40df4d007cd5a0b5f9588acb7de8d44b3fee53ed75a"
        private val STATE_NAMES = listOf("enableBlend", "setShaderTexture", "enableBlend", "disableBlend", "setShaderTexture")
        private val STATE_METHODS = setOf("enableBlend", "disableBlend", "setShaderTexture")

        /** Source APIs this family needs available before any ordinary API action mutates its nodes. */
        val names = listOf(RENDER_SYSTEM, GUI_GRAPHICS, RENDER_EVENT_PRE)
    }

    private data class CallSpec(
        val owners: Set<String>,
        val name: String,
        val arguments: Int,
        val count: Int
    ) {
        fun accepts(owner: String, call: MethodCallExpr): Boolean =
            owner in owners && call.nameAsString == name && call.arguments.size == arguments
    }

    /**
     * The exact resolved API surface present in the admitted source helper. Exact counts close the
     * state scope: another platform renderer, event callback, helper, or even another admitted call
     * cannot be inserted without invalidating the proof.
     */
    private val closedCalls = listOf(
        CallSpec(setOf("net.minecraft.client.Minecraft"), "getInstance", 0, 2),
        CallSpec(setOf("net.minecraft.world.entity.Entity"), "getRandom", 0, 1),
        CallSpec(setOf("net.neoforged.neoforge.client.event.RenderGuiLayerEvent"), "getGuiGraphics", 0, 3),
        CallSpec(setOf(RENDER_SYSTEM), "enableBlend", 0, 2),
        CallSpec(setOf(GUI_GRAPHICS), "guiWidth", 0, 1),
        CallSpec(setOf(GUI_GRAPHICS), "guiHeight", 0, 1),
        CallSpec(setOf("net.neoforged.bus.api.ICancellableEvent"), "setCanceled", 1, 1),
        CallSpec(setOf(RENDER_SYSTEM), "setShaderTexture", 2, 2),
        CallSpec(setOf("net.minecraft.util.Mth"), "ceil", 1, 6),
        CallSpec(setOf("net.minecraft.world.entity.LivingEntity"), "getHealth", 0, 1),
        CallSpec(setOf("net.minecraft.client.gui.Gui"), "getGuiTicks", 0, 1),
        CallSpec(setOf("net.minecraft.Util"), "getMillis", 0, 4),
        CallSpec(setOf("net.minecraft.world.entity.LivingEntity"), "getAttribute", 1, 1),
        CallSpec(setOf("net.minecraft.world.entity.ai.attributes.AttributeInstance"), "getValue", 0, 1),
        CallSpec(setOf("net.minecraft.world.entity.player.Player"), "getAbsorptionAmount", 0, 1),
        CallSpec(setOf("java.lang.Math"), "max", 2, 1),
        CallSpec(setOf("net.minecraft.util.RandomSource"), "setSeed", 1, 1),
        CallSpec(setOf("net.minecraft.world.entity.LivingEntity"), "hasEffect", 1, 1),
        CallSpec(setOf("net.minecraft.world.entity.Entity"), "level", 0, 1),
        CallSpec(setOf("net.minecraft.world.level.Level"), "getLevelData", 0, 1),
        CallSpec(setOf("net.minecraft.world.level.storage.LevelData"), "isHardcore", 0, 1),
        CallSpec(setOf("net.minecraft.util.RandomSource"), "nextInt", 1, 1),
        CallSpec(setOf(GUI_GRAPHICS), "blit", 7, 7),
        CallSpec(setOf(RENDER_SYSTEM), "disableBlend", 0, 1)
    )

    /** Source ownership is resolved before type moves; late checks retain that proof through exact node/shape checks. */
    private data class CallShape(
        val call: MethodCallExpr,
        val name: String,
        val scope: Expression?,
        val scopeText: String?,
        val arguments: List<Expression>,
        val argumentTexts: List<String>,
        val parent: Node
    )

    private data class Contract(
        val unit: CompilationUnit,
        val method: MethodDeclaration,
        val caller: MethodCallExpr,
        val graphics: VariableDeclarator,
        val texture: VariableDeclarator,
        val states: List<MethodCallExpr>,
        val stateStatements: List<ExpressionStmt>,
        val draws: List<MethodCallExpr>,
        val drawScopes: List<Expression>,
        val drawParents: List<Node>,
        val sourceArguments: List<List<Expression>>,
        val sourceCalls: List<MethodCallExpr>,
        val closedShapes: List<CallShape>,
        val textureInitializer: MethodCallExpr,
        val textureArguments: List<Expression>,
        val textureArgumentTexts: List<String>,
        var pipelineVerified: Boolean = false
    )

    private val contracts = mutableListOf<Contract>()
    private val plans = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val late = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()

    init {
        units.forEach(::inspect)
    }

    val used: Boolean get() = contracts.isNotEmpty()

    internal fun ownsRenderState(call: MethodCallExpr): Boolean =
        contracts.any { contract -> contract.states.any { it === call } }

    /** Runs after ordinary API actions; it proves their exact per-draw pipeline and node transport. */
    fun plan(unit: CompilationUnit): List<() -> Unit> = plans[unit].orEmpty()

    /** Deletes only the five bound source statements after [plan] proved every target draw. */
    fun late(unit: CompilationUnit): List<() -> Unit> = late[unit].orEmpty()

    fun generated(): Map<Path, String> = emptyMap()

    fun notes(fileOf: (CompilationUnit) -> String): List<ReportNote> = contracts.map { contract ->
        ReportNote(
            "GUI heart render state",
            "`${fileOf(contract.unit)}` keeps all seven custom-heart draw nodes, their texture, coordinates, UVs, sizes, branches and submission order. " +
                "The ordinary API mapping moved each seven-argument GuiGraphics.blit to 26.1.2 `$GUI_TEXTURED`; `$TARGET_GUI_SOURCE` sha256 " +
                "`$TARGET_GUI_SHA256` binds the supplied texture to each BlitRenderState, and `$TARGET_PIPELINES_SOURCE` sha256 `$TARGET_PIPELINES_SHA256` " +
                "defines translucent blending on that pipeline. The five 1.21.1 process-global RenderSystem statements were then removed from the closed " +
                "heart method. Reference input `$REFERENCE_SOURCE` sha256 `$REFERENCE_SOURCE_SHA256` in project `${project.fileName}`. Native visual output is not established by this source proof."
        )
    }

    private fun inspect(unit: CompilationUnit) {
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            val lexicalStates = ordered(method.findAll(MethodCallExpr::class.java).filter(::lexicalState))
            val lexicalDraws = ordered(method.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "blit" && it.arguments.size == 7 })
            // This collaborator is intentionally source-bound: another state envelope remains for its own family.
            if (lexicalStates.map { it.nameAsString } != STATE_NAMES || lexicalDraws.size != 7) continue
            val contract = inspect(unit, method, lexicalStates)
            contracts += contract
            plans.getOrPut(unit) { mutableListOf() } += {
                verifyPipeline(contract)
                contract.pipelineVerified = true
            }
            late.getOrPut(unit) { mutableListOf() } += { applyLate(contract) }
        }
    }

    private fun inspect(unit: CompilationUnit, method: MethodDeclaration, lexicalStates: List<MethodCallExpr>): Contract {
        require(method.isPrivate && method.isStatic && method.type.isVoidType && method.parameters.size == 2) {
            "The custom-heart state envelope must remain one private static void helper with two parameters: ${method.declarationAsString}"
        }
        val event = method.getParameter(0)
        require(type(event) == RENDER_EVENT_PRE && type(method.getParameter(1)) == "int") {
            "The custom-heart helper needs RenderGuiLayerEvent.Pre and int parameters: ${method.declarationAsString}"
        }

        val renderCalls = ordered(method.findAll(MethodCallExpr::class.java).filter { call ->
            lexicalRenderSystem(call) || owner(call) == RENDER_SYSTEM
        })
        require(renderCalls.all { owner(it) == RENDER_SYSTEM } && renderCalls.map { it.nameAsString } == STATE_NAMES) {
            "The custom-heart helper has a RenderSystem consumer outside its five-call source envelope: ${renderCalls.joinToString()}"
        }
        require(renderCalls.size == lexicalStates.size && renderCalls.indices.all { renderCalls[it] === lexicalStates[it] }) {
            "The custom-heart RenderSystem envelope did not bind the same source calls"
        }
        val stateStatements = renderCalls.map { call ->
            val statement = call.parentNode.orElse(null) as? ExpressionStmt
                ?: throw IllegalArgumentException("A custom-heart RenderSystem call is not its own statement: $call")
            require(statement.expression === call) { "A custom-heart RenderSystem call is nested in another expression: $call" }
            require(statement.comment.isEmpty && statement.allContainedComments.isEmpty()) {
                "A custom-heart RenderSystem statement owns a source comment and cannot be deleted: $statement"
            }
            require(statement.parentNode.orElse(null) === method.body.orElseThrow()) {
                "A custom-heart RenderSystem statement is conditional or nested: $statement"
            }
            statement
        }
        proveRenderSystemReferences(unit, method, renderCalls)
        renderCalls.forEachIndexed { index, call ->
            val resolved = requiredMethod(call)
            val parameters = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
            when (STATE_NAMES[index]) {
                "enableBlend", "disableBlend" -> require(call.arguments.isEmpty() && parameters.isEmpty()) {
                    "RenderSystem#${call.nameAsString} must remain its zero-argument source API: $call"
                }
                "setShaderTexture" -> require(
                    call.arguments.size == 2 && call.getArgument(0).toString() == "0" &&
                        parameters == listOf("int", RESOURCE_LOCATION)
                ) {
                    "The custom-heart texture state must remain RenderSystem#setShaderTexture(int, ResourceLocation) on slot zero: $call"
                }
            }
        }

        val texture = resolvedVariable(renderCalls[1].getArgument(1))
            ?: throw IllegalArgumentException("The custom-heart shader texture is not a source field: ${renderCalls[1]}")
        require(resolvedVariable(renderCalls[4].getArgument(1)) === texture) {
            "The trailing custom-heart texture state names a different source texture: ${renderCalls[4]}"
        }
        proveTexture(texture)

        val draws = ordered(method.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "blit" })
        require(draws.size == 7) { "The custom-heart helper must retain its seven source blits: ${draws.joinToString()}" }
        val expectedParameters = listOf(RESOURCE_LOCATION, "int", "int", "int", "int", "int", "int")
        require(draws.all { call ->
            val resolved = requiredMethod(call)
            resolved.declaringType().qualifiedName == GUI_GRAPHICS &&
                (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() } == expectedParameters
        }) { "Every custom-heart draw must be the seven-argument 1.21.1 GuiGraphics#blit overload: ${draws.joinToString()}" }
        require(draws.all { resolvedVariable(it.getArgument(0)) === texture }) {
            "Every custom-heart draw must use the same source texture as setShaderTexture: ${draws.joinToString()}"
        }
        val expectedDrawArguments = listOf(
            listOf("x", "y", "BACKGROUND", "TOP", "9", "9"),
            listOf("x", "y", "margin", "TOP", "9", "9"),
            listOf("x", "y", "margin + 9", "TOP", "9", "9"),
            listOf("x", "y", "margin + 9", "TOP", "9", "9"),
            listOf("x", "y", "margin", "TOP", "9", "9"),
            listOf("x", "y", "margin", "TOP", "9", "9"),
            listOf("x", "y", "margin + 9", "TOP", "9", "9")
        )
        require(draws.map { draw -> draw.arguments.drop(1).map(Expression::toString) } == expectedDrawArguments) {
            "The custom-heart background/full/half-heart source selections changed: ${draws.joinToString()}"
        }
        val loop = draws.first().findAncestor(ForStmt::class.java).orElse(null)
            ?: throw IllegalArgumentException("The custom-heart draws are no longer inside their health loop")
        require(draws.all { it.findAncestor(ForStmt::class.java).orElse(null) === loop }) {
            "The custom-heart draws no longer share one source health loop"
        }
        require(end(renderCalls[2]) < begin(draws.first()) && end(draws.last()) < begin(renderCalls[3])) {
            "The custom-heart RenderSystem envelope no longer surrounds every source draw"
        }

        val scope = draws.first().scope.orElse(null) as? NameExpr
            ?: throw IllegalArgumentException("The custom-heart draw receiver is not a source local: ${draws.first()}")
        val graphics = resolvedVariable(scope)
            ?: throw IllegalArgumentException("The custom-heart draw receiver cannot be bound: $scope")
        require(graphics.parentNode.orElse(null) is VariableDeclarationExpr && type(graphics) == GUI_GRAPHICS) {
            "The custom-heart receiver must be one local 1.21.1 GuiGraphics: $graphics"
        }
        val drawScopes = draws.map { draw ->
            val candidate = draw.scope.orElse(null) as? NameExpr
                ?: throw IllegalArgumentException("A custom-heart draw receiver is not the bound local: $draw")
            require(resolvedVariable(candidate) === graphics) { "A custom-heart draw uses another GUI receiver: $draw" }
            candidate as Expression
        }
        val graphicsReads = method.findAll(NameExpr::class.java).filter { it.nameAsString == graphics.nameAsString && resolvedVariable(it) === graphics }
        require(graphicsReads.size == drawScopes.size && graphicsReads.all { read -> drawScopes.any { it === read } }) {
            "The custom-heart GuiGraphics local escapes its seven draws: ${graphicsReads.filterNot { read -> drawScopes.any { it === read } }}"
        }
        val initializer = graphics.initializer.orElse(null) as? MethodCallExpr
            ?: throw IllegalArgumentException("The custom-heart GuiGraphics local has no getGuiGraphics initializer: $graphics")
        require(initializer.nameAsString == "getGuiGraphics" && initializer.arguments.isEmpty() &&
            requiredMethod(initializer).returnType.describe() == GUI_GRAPHICS && initializer.scope.map { own(it, event) }.orElse(false)) {
            "The custom-heart GuiGraphics local must come directly from its RenderGuiLayerEvent.Pre parameter: $initializer"
        }

        val permittedTextureReads = draws.map { it.getArgument(0) } + listOf(renderCalls[1].getArgument(1), renderCalls[4].getArgument(1))
        val textureReads = method.findAll(NameExpr::class.java).filter { it.nameAsString == texture.nameAsString && resolvedVariable(it) === texture }
        require(textureReads.size == permittedTextureReads.size && textureReads.all { read -> permittedTextureReads.any { it === read } }) {
            "The custom-heart texture is observed outside its seven draws and two obsolete state calls: ${textureReads.filterNot { read -> permittedTextureReads.any { it === read } }}"
        }

        require(method.findAll(LambdaExpr::class.java).isEmpty() && method.findAll(MethodReferenceExpr::class.java).isEmpty() &&
            method.findAll(ObjectCreationExpr::class.java).isEmpty()) {
            "The custom-heart state scope contains a callback or allocation whose observation of global render state is unproven"
        }
        val sourceCalls = proveClosedCalls(method)
        val caller = proveCaller(unit, method)
        val textureInitializer = texture.initializer.orElseThrow().asMethodCallExpr()
        return Contract(
            unit, method, caller, graphics, texture, renderCalls, stateStatements, draws,
            drawScopes, draws.map { it.parentNode.orElseThrow() }, draws.map { it.arguments.toList() }, sourceCalls,
            sourceCalls.filter { call -> draws.none { it === call } }.map { call ->
                CallShape(call, call.nameAsString, call.scope.orElse(null), call.scope.map { it.toString() }.orElse(null),
                    call.arguments.toList(), call.arguments.map { it.toString() }, call.parentNode.orElseThrow())
            }, textureInitializer, textureInitializer.arguments.toList(), textureInitializer.arguments.map { it.toString() }
        )
    }

    private fun proveRenderSystemReferences(
        unit: CompilationUnit,
        method: MethodDeclaration,
        states: List<MethodCallExpr>
    ) {
        require(unit.imports.none { it.isStatic && it.nameAsString.startsWith(RENDER_SYSTEM) }) {
            "The custom-heart source imports RenderSystem state statically"
        }
        val scopes = states.map { call ->
            val scope = call.scope.orElse(null) as? NameExpr
                ?: throw IllegalArgumentException("A custom-heart RenderSystem call lost its direct source scope: $call")
            require(scope.nameAsString == "RenderSystem") { "A custom-heart RenderSystem call changed source owner: $call" }
            scope
        }
        val mentions = method.findAll(NameExpr::class.java).filter { it.nameAsString == "RenderSystem" }
        require(mentions.size == scopes.size && mentions.all { mention -> scopes.any { it === mention } }) {
            "The custom-heart helper observes RenderSystem outside its five bound calls"
        }
        require(method.findAll(FieldAccessExpr::class.java).none { it.toString().startsWith("$RENDER_SYSTEM.") }) {
            "The custom-heart helper contains a fully-qualified RenderSystem field observation"
        }
    }

    private fun proveClosedCalls(method: MethodDeclaration): List<MethodCallExpr> {
        val calls = ordered(method.findAll(MethodCallExpr::class.java))
        val resolved = calls.map { call ->
            call to (owner(call) ?: throw IllegalArgumentException("Cannot resolve a call inside the custom-heart state scope: $call"))
        }
        val unexpected = resolved.filter { (call, owner) -> closedCalls.none { it.accepts(owner, call) } }
        require(unexpected.isEmpty()) {
            "The custom-heart closed call set contains an unproved helper, renderer, or callback: " +
                unexpected.joinToString { (call, owner) -> "`$call` owned by $owner" }
        }
        for (spec in closedCalls) {
            val matches = resolved.filter { (call, owner) -> spec.accepts(owner, call) }
            require(matches.size == spec.count) {
                "The custom-heart closed call set changed for ${spec.owners.joinToString("|")}#${spec.name}/${spec.arguments}: " +
                    "expected ${spec.count}, found ${matches.size} (${matches.joinToString { it.first.toString() }})"
            }
        }
        require(calls.size == closedCalls.sumOf { it.count }) {
            "The custom-heart closed call set has ${calls.size} calls instead of ${closedCalls.sumOf { it.count }}"
        }
        return calls
    }

    private fun verifyClosedCallsAfterMigration(contract: Contract) {
        val calls = ordered(contract.method.findAll(MethodCallExpr::class.java))
            .filterNot { call -> contract.draws.any { it === call } }
        check(calls.size == contract.closedShapes.size && calls.indices.all { calls[it] === contract.closedShapes[it].call }) {
            "The custom-heart closed call set gained or replaced a helper, renderer, or callback after ordinary migration"
        }
        // The legacy solver intentionally has no target Identifier, GuiGraphicsExtractor or util.Util. Re-resolving
        // these already-proved calls after their imports move would discard the source proof. Preserve the original
        // receiver/argument/parent nodes and executable shape instead; the imported Util type's package may move.
        for (shape in contract.closedShapes) {
            val call = shape.call
            val scope = call.scope.orElse(null)
            check(call.nameAsString == shape.name && scope === shape.scope && scope?.toString() == shape.scopeText &&
                call.parentNode.orElse(null) === shape.parent && call.arguments.size == shape.arguments.size &&
                call.arguments.indices.all { call.arguments[it] === shape.arguments[it] && call.arguments[it].toString() == shape.argumentTexts[it] }) {
                "The source-proved custom-heart call set changed receiver, arguments, dispatch or placement: $call"
            }
        }
    }

    private fun verifyTextureAfterMigration(contract: Contract) {
        val texture = contract.texture
        val declaration = texture.parentNode.orElse(null) as? FieldDeclaration
        check(declaration != null && declaration.variables.size == 1 && declaration.isPrivate && declaration.isStatic && declaration.isFinal &&
            texture.type.toString() in setOf("ResourceLocation", RESOURCE_LOCATION, "Identifier", "net.minecraft.resources.Identifier")) {
            "The bound custom-heart texture field changed outside the ResourceLocation to Identifier type move"
        }
        val initializer = contract.textureInitializer
        check(texture.initializer.orElse(null) === initializer && initializer.nameAsString == "fromNamespaceAndPath" &&
            initializer.scope.map { it.toString() }.orElse("") in setOf("ResourceLocation", RESOURCE_LOCATION, "Identifier", "net.minecraft.resources.Identifier") &&
            initializer.arguments.size == contract.textureArguments.size && initializer.arguments.indices.all {
                initializer.arguments[it] === contract.textureArguments[it] && initializer.arguments[it].toString() == contract.textureArgumentTexts[it]
            }) { "The bound custom-heart texture initializer changed outside its exact Identifier transport" }
    }

    private fun proveTexture(texture: VariableDeclarator) {
        val declaration = texture.parentNode.orElse(null) as? FieldDeclaration
            ?: throw IllegalArgumentException("The custom-heart texture is not a field declaration: $texture")
        require(declaration.variables.size == 1 && declaration.isPrivate && declaration.isStatic && declaration.isFinal && type(texture) == RESOURCE_LOCATION) {
            "The custom-heart texture must remain one private static final ResourceLocation: $declaration"
        }
        val initializer = texture.initializer.orElse(null) as? MethodCallExpr
            ?: throw IllegalArgumentException("The custom-heart texture has no ResourceLocation initializer: $texture")
        require(initializer.nameAsString == "fromNamespaceAndPath" && requiredMethod(initializer).declaringType().qualifiedName == RESOURCE_LOCATION &&
            initializer.arguments.size == 2 && (initializer.getArgument(1) as? StringLiteralExpr)?.value == HEART_PATH) {
            "The custom-heart texture must remain the source `$HEART_PATH` resource: $initializer"
        }
    }

    private fun proveCaller(unit: CompilationUnit, method: MethodDeclaration): MethodCallExpr {
        require(method.nameAsString == "CustomHealth") {
            "The source-bound custom-heart method name changed: ${method.nameAsString}"
        }
        require(units.flatMap { it.findAll(MethodReferenceExpr::class.java) }.none { it.identifier == method.nameAsString }) {
            "The custom-heart helper escapes through a method reference"
        }
        val calls = units.flatMap { it.findAll(MethodCallExpr::class.java) }.filter { call ->
            runCatching { current(requiredMethod(call).toAst().orElse(null) as? MethodDeclaration) === method }.getOrDefault(false)
        }
        require(calls.size == 1) { "The private custom-heart helper must have one direct source call: ${calls.joinToString()}" }
        val call = calls.single()
        require(call.findCompilationUnit().orElse(null) === unit && call.scope.isEmpty && call.arguments.size == 2 &&
            call.getArgument(1).toString() == "25") {
            "The custom-heart helper must retain its local `CustomHealth(event, 25)` call: $call"
        }
        val caller = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            ?: throw IllegalArgumentException("The custom-heart call has no source method: $call")
        val callerEvent = caller.parameters.singleOrNull { type(it) == RENDER_EVENT_PRE }
            ?: throw IllegalArgumentException("The custom-heart caller must receive one RenderGuiLayerEvent.Pre: ${caller.declarationAsString}")
        require(own(call.getArgument(0), callerEvent) && caller.isPublic && caller.isStatic && caller.type.isVoidType &&
            caller.annotations.any { annotation ->
                annotation.nameAsString == SUBSCRIBE_EVENT.substringAfterLast('.') &&
                    unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == SUBSCRIBE_EVENT }
            }) {
            "The custom-heart helper must be called with the subscribed RenderGuiLayerEvent.Pre parameter: $call"
        }
        return call
    }

    private fun verifyPipeline(contract: Contract) {
        check(contract.method.findCompilationUnit().orElse(null) === contract.unit) {
            "The custom-heart method left its bound source unit"
        }
        check(contract.caller.findCompilationUnit().orElse(null) === contract.unit) {
            "The custom-heart caller left its bound source unit"
        }
        val currentCalls = ordered(contract.method.findAll(MethodCallExpr::class.java))
        check(currentCalls.size == contract.sourceCalls.size && currentCalls.indices.all { currentCalls[it] === contract.sourceCalls[it] }) {
            "The custom-heart closed call set changed after source binding"
        }
        verifyClosedCallsAfterMigration(contract)
        proveRenderSystemReferences(contract.unit, contract.method, contract.states)
        contract.states.forEachIndexed { index, call ->
            check(call.nameAsString == STATE_NAMES[index]) {
                "A bound custom-heart RenderSystem call changed before late deletion: $call"
            }
            when (STATE_NAMES[index]) {
                "enableBlend", "disableBlend" -> check(call.arguments.isEmpty()) {
                    "A bound custom-heart blend call gained source arguments: $call"
                }
                "setShaderTexture" -> check(
                    call.arguments.size == 2 && call.getArgument(0).toString() == "0" &&
                        resolvedVariable(call.getArgument(1)) === contract.texture
                ) {
                    "A bound custom-heart texture call changed its slot or source texture: $call"
                }
            }
        }
        verifyTextureAfterMigration(contract)
        val currentDraws = ordered(contract.method.findAll(MethodCallExpr::class.java).filter { call -> contract.draws.any { it === call } })
        check(currentDraws.size == contract.draws.size && currentDraws.indices.all { currentDraws[it] === contract.draws[it] }) {
            "The ordinary GUI migration reordered or replaced a custom-heart draw node"
        }
        contract.draws.forEachIndexed { index, draw ->
            check(draw.findAncestor(MethodDeclaration::class.java).orElse(null) === contract.method &&
                draw.parentNode.orElse(null) === contract.drawParents[index] && draw.scope.orElse(null) === contract.drawScopes[index]) {
                "The ordinary GUI migration moved custom-heart draw ${index + 1}: $draw"
            }
            val sources = contract.sourceArguments[index]
            check(draw.nameAsString == "blit" && draw.arguments.size == 10 && draw.getArgument(0).toString() == GUI_TEXTURED &&
                sources.indices.all { source -> draw.getArgument(source + 1) === sources[source] } &&
                draw.getArgument(8).toString() == "256" && draw.getArgument(9).toString() == "256") {
                "Custom-heart draw ${index + 1} did not enter the exact 26.1.2 GUI_TEXTURED transport with its source nodes: $draw"
            }
        }
    }

    private fun applyLate(contract: Contract) {
        check(contract.pipelineVerified) { "Custom-heart state cannot be deleted before every GUI_TEXTURED draw is proved" }
        verifyPipeline(contract)
        contract.states.forEachIndexed { index, call ->
            val statement = contract.stateStatements[index]
            check(call.findAncestor(MethodDeclaration::class.java).orElse(null) === contract.method &&
                call.parentNode.orElse(null) === statement && statement.expression === call) {
                "A bound custom-heart RenderSystem statement changed before late deletion: $call"
            }
        }
        contract.stateStatements.forEach { check(it.remove()) { "Cannot remove the proved obsolete custom-heart state statement: $it" } }
        ClientContracts.dropUnused(contract.unit, setOf("RenderSystem"))
    }

    private fun lexicalState(call: MethodCallExpr): Boolean = call.nameAsString in STATE_METHODS && lexicalRenderSystem(call)

    private fun lexicalRenderSystem(call: MethodCallExpr): Boolean = call.scope.map { scope ->
        scope.toString() == "RenderSystem" || scope.toString() == RENDER_SYSTEM
    }.orElse(false)

    private fun requiredMethod(call: MethodCallExpr) = runCatching { Neo2612Resolution.method(call, types) }.getOrElse { failure ->
        throw IllegalArgumentException("Cannot resolve source method `$call`: ${failure.message}", failure)
    }

    private fun owner(call: MethodCallExpr): String? = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()

    private fun type(parameter: Parameter): String? = runCatching { parameter.type.resolve().describe() }.getOrNull()
    private fun type(variable: VariableDeclarator): String? = runCatching { variable.type.resolve().describe() }.getOrNull()

    private fun own(expression: Expression, parameter: Parameter): Boolean {
        val name = expression as? NameExpr ?: return false
        if (name.nameAsString != parameter.nameAsString) return false
        val resolved = runCatching { name.resolve() }.getOrNull() ?: return false
        val source = when (resolved) {
            is JavaParserParameterDeclaration -> resolved.wrappedNode
            else -> resolved.toAst().orElse(null) as? Parameter
        }
        return current(source) === parameter
    }

    private fun resolvedVariable(expression: Expression): VariableDeclarator? {
        val resolved = runCatching {
            when (expression) {
                is NameExpr -> expression.resolve()
                is FieldAccessExpr -> Neo2612Resolution.field(expression, types)
                else -> null
            }
        }.getOrNull() ?: return null
        val source = when (resolved) {
            is JavaParserVariableDeclaration -> resolved.variableDeclarator
            is JavaParserFieldDeclaration -> resolved.variableDeclarator
            else -> resolved.toAst().orElse(null)
        }
        return current(variable(source, resolved.name))
    }

    private fun variable(node: Node?, name: String): VariableDeclarator? = when (node) {
        is VariableDeclarator -> node.takeIf { it.nameAsString == name }
        is VariableDeclarationExpr -> node.variables.singleOrNull { it.nameAsString == name }
        is FieldDeclaration -> node.variables.singleOrNull { it.nameAsString == name }
        else -> null
    }

    private fun inCurrentUnit(node: Node): Boolean =
        node.findCompilationUnit().orElse(null).let { unit -> unit != null && units.any { it === unit } }

    /** Rebind a symbol-solver copy to the exact source node used by every migration family. */
    private fun <T : Node> current(node: T?): T? {
        if (node == null) return null
        if (inCurrentUnit(node)) return node
        val type = generateSequence(node as Node) { it.parentNode.orElse(null) }.filterIsInstance<TypeDeclaration<*>>().firstOrNull()
            ?.fullyQualifiedName?.orElse(null) ?: return null
        val range = node.range.orElse(null) ?: return null
        val owner = units.flatMap { unit -> unit.findAll(TypeDeclaration::class.java) }
            .firstOrNull { it.fullyQualifiedName.orElse(null) == type } ?: return null
        @Suppress("UNCHECKED_CAST")
        return owner.findAll(node.javaClass).firstOrNull { it.range.orElse(null) == range } as T?
    }

    private fun <T : Node> ordered(nodes: List<T>): List<T> = nodes.sortedWith(compareBy({ begin(it) }, { end(it) }))
    private fun begin(node: Node): Long = node.range.map { it.begin.line.toLong() * 1_000_000L + it.begin.column }.orElse(Long.MAX_VALUE)
    private fun end(node: Node): Long = node.range.map { it.end.line.toLong() * 1_000_000L + it.end.column }.orElse(Long.MAX_VALUE)
}

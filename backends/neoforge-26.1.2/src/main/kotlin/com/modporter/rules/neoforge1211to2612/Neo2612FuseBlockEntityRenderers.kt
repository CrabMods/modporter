package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserFieldDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserParameterDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserVariableDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * The 1.21.1 primed-TNT-style renderer that owns a BlockRenderDispatcher field on the 26.1.2
 * extract/submit renderer.
 *
 * The admitted source shape snapshots the exact integer returned by PrimedTnt#getFuse and the
 * source block state during extraction. Submission executes the original scale and flash body,
 * but its fuse local reads that integer snapshot and its old renderWhiteSolidBlock call becomes
 * the native 26.1.2 BlockModelRenderState submission. The source MethodCallExpr and block-state
 * Expression are moved, rather than cloned, so every family plans against the same bound nodes.
 */
class Neo2612FuseBlockEntityRenderers(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val types: TypeSolver
) {
    private data class Contract(
        val unit: CompilationUnit,
        val renderer: ClassOrInterfaceDeclaration,
        val field: VariableDeclarator,
        val fieldType: ClassOrInterfaceType,
        val dispatcherImport: com.github.javaparser.ast.ImportDeclaration?,
        val contextGetters: List<MethodCallExpr>,
        val render: MethodDeclaration,
        val fuseCalls: List<MethodCallExpr>,
        val helper: MethodCallExpr,
        val blockState: Expression
    )

    private val modId by lazy { Neo2612Datagen().modId(project) }
    private val clientPackage by lazy { "com.modporter.generated.$modId.v2612.client.entity" }
    private val contracts = mutableListOf<Contract>()
    private val plans = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val late = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()

    init {
        units.forEach(::inspect)
    }

    val used: Boolean get() = contracts.isNotEmpty()

    fun plan(unit: CompilationUnit): List<() -> Unit> = plans[unit].orEmpty()

    /** Actions that move source nodes run after every ordinary API/type action has consumed them. */
    fun late(unit: CompilationUnit): List<() -> Unit> = late[unit].orEmpty()

    /** The shared LegacyEntityRenderer template carries the two hooks and optional model snapshot. */
    fun generated(): Map<Path, String> = emptyMap()

    fun notes(fileOf: (CompilationUnit) -> String): List<ReportNote> = contracts.map { contract ->
        ReportNote(
            "Raw fuse block entity renderer",
            "`${fileOf(contract.unit)}` snapshots the raw integer fuse and `${contract.blockState}` during extraction, then submits the " +
                "resolved block model with the original scale expression and integer `fuse / 5 % 2 == 0` white-overlay predicate. " +
                "1.21.1 `$OLD_TNT_MINECART_SOURCE` sha256 `$OLD_TNT_MINECART_SHA256` packs the white overlay and calls " +
                "BlockRenderDispatcher#renderSingleBlock; 26.1.2 `$TARGET_TNT_MINECART_SOURCE` sha256 `$TARGET_TNT_MINECART_SHA256` " +
                "packs the same overlay and submits BlockModelRenderState. The pinned target sources jar sha256 is `$TARGET_SOURCES_JAR_SHA256`. " +
                "Native visual output is not established by this source transport."
        )
    }

    private fun inspect(unit: CompilationUnit) {
        for (renderer in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (renderer.isInterface || !inherits(renderer, ENTITY_RENDERER)) continue
            val candidates = renderer.methods.filter(::legacyRender).mapNotNull { method ->
                val helpers = method.findAll(MethodCallExpr::class.java).filter { call ->
                    call.nameAsString == OLD_HELPER && call.arguments.size == 6 && owner(call) == TNT_MINECART_RENDERER
                }
                if (helpers.isEmpty()) null else method to helpers
            }
            if (candidates.isEmpty()) continue
            require(candidates.size == 1 && candidates.single().second.size == 1) {
                "A raw-fuse block renderer needs one 1.21.1 TntMinecartRenderer#$OLD_HELPER call: ${renderer.nameAsString}"
            }
            val (render, helpers) = candidates.single()
            val helper = helpers.single()
            val entity = render.getParameter(0)
            val pose = render.getParameter(3)
            val buffers = render.getParameter(4)
            val light = render.getParameter(5)
            require(own(helper.getArgument(2), pose) && own(helper.getArgument(3), buffers) && own(helper.getArgument(4), light)) {
                "The TNT block submission must use the render body's own pose, buffers and light: $helper"
            }
            val baseRenders = render.findAll(MethodCallExpr::class.java).filter { call ->
                call.nameAsString == "render" && call.scope.orElse(null) is SuperExpr && call.arguments.size == 6 &&
                    render.parameters.indices.all { index -> own(call.getArgument(index), render.getParameter(index)) }
            }
            require(baseRenders.size == 1) {
                "The raw-fuse renderer must retain exactly one super.render call with its six original parameters: ${renderer.nameAsString}.${render.nameAsString}"
            }

            val fuseVariables = render.findAll(VariableDeclarator::class.java).filter { variable ->
                val call = variable.initializer.orElse(null) as? MethodCallExpr ?: return@filter false
                variable.type.isPrimitiveType && variable.type.asPrimitiveType().type.name == "INT" &&
                    call.nameAsString == "getFuse" && call.arguments.isEmpty() && call.scope.map { own(it, entity) }.orElse(false)
            }
            val directFuseCalls = if (fuseVariables.isEmpty()) {
                render.findAll(MethodCallExpr::class.java).filter { call ->
                    call.nameAsString == "getFuse" && call.arguments.isEmpty() &&
                        call.parentNode.orElse(null) !is VariableDeclarator &&
                        call.scope.map { own(it, entity) }.orElse(false) &&
                        runCatching { call.calculateResolvedType().describe() == "int" }.getOrDefault(true)
                }
            } else {
                emptyList()
            }
            require(fuseVariables.size == 1 || (fuseVariables.isEmpty() && directFuseCalls.isNotEmpty())) {
                "A raw-fuse block renderer needs one int local initialized by getFuse() or direct entity.getFuse() reads: ${renderer.nameAsString}.${render.nameAsString}"
            }
            val fuseVariable = fuseVariables.singleOrNull()
            val fuseCalls = if (fuseVariable != null) {
                listOf(fuseVariable.initializer.orElseThrow() as MethodCallExpr)
            } else {
                directFuseCalls
            }
            require(rawFuseFlash(helper.getArgument(5), fuseVariable, entity)) {
                "The TNT white-overlay predicate must be exactly `<fuse> / 5 % 2 == 0`: $helper"
            }
            val permittedEntityReads = fuseCalls.map { it.scope.orElseThrow() } + baseRenders.single().getArgument(0)
            val entityReads = render.findAll(NameExpr::class.java).filter { own(it, entity) }
            require(entityReads.all { read -> permittedEntityReads.any { it === read } }) {
                "The raw-fuse render body has a live entity read outside getFuse and the base render: " +
                    entityReads.filterNot { read -> permittedEntityReads.any { it === read } }
            }
            val directCalls = units.flatMap { it.findAll(MethodCallExpr::class.java) }.filter { call ->
                call.scope.orElse(null) !is SuperExpr &&
                    runCatching { current(Neo2612Resolution.method(call, types).toAst().orElse(null) as? MethodDeclaration) === render }.getOrDefault(false)
            }
            require(directCalls.isEmpty()) {
                "Renaming ${renderer.nameAsString}.render needs every direct source call to have an independently proven submit bridge: ${directCalls.joinToString()}"
            }
            val rendererName = runCatching { renderer.resolve().qualifiedName }.getOrNull()
                ?: throw IllegalArgumentException("Cannot resolve the raw-fuse renderer ${renderer.nameAsString}")
            val sourceSubtypes = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.filter { candidate ->
                candidate !== renderer && runCatching { candidate.resolve().allAncestors.any { it.qualifiedName == rendererName } }.getOrDefault(false)
            }
            require(sourceSubtypes.isEmpty()) {
                "Renaming $rendererName.render would change source subtype overrides: ${sourceSubtypes.joinToString { it.nameAsString }}"
            }

            val fieldName = (helper.getArgument(0) as? FieldAccessExpr)?.takeIf { it.scope is ThisExpr }?.nameAsString
                ?: throw IllegalArgumentException("The old TNT helper must receive this renderer's dispatcher field: $helper")
            val field = renderer.fields.flatMap { it.variables }.singleOrNull { it.nameAsString == fieldName }
                ?: throw IllegalArgumentException("No single renderer field `$fieldName` supplies the old TNT helper: $helper")
            val fieldType = field.type as? ClassOrInterfaceType
                ?: throw IllegalArgumentException("The dispatcher field `$fieldName` has no reference type: ${field.type}")
            require(runCatching { fieldType.resolve().asReferenceType().qualifiedName }.getOrNull() == BLOCK_RENDER_DISPATCHER) {
                "The old TNT helper field must be Minecraft's 1.21.1 BlockRenderDispatcher: ${field.type}"
            }
            val fieldDeclaration = field.parentNode.orElse(null) as? FieldDeclaration
                ?: throw IllegalArgumentException("The dispatcher field `$fieldName` has no field declaration")
            require(fieldDeclaration.isFinal) { "The dispatcher field `$fieldName` must be final before its type and getter can be retargeted" }
            val constructorAssignments = renderer.constructors.map { constructor ->
                val matches = constructor.findAll(AssignExpr::class.java).filter { assignment ->
                    assignment.target.toString() == "this.$fieldName" && (assignment.value as? MethodCallExpr)?.let { call ->
                        call.nameAsString == OLD_CONTEXT_GETTER && call.arguments.isEmpty() && owner(call) == ENTITY_RENDERER_CONTEXT &&
                            call.scope.map { scope -> scope is NameExpr && constructor.parameters.any { own(scope, it) } }.orElse(false)
                    } == true
                }
                require(matches.size == 1) {
                    "Every ${renderer.nameAsString} constructor must assign this.$fieldName from EntityRendererProvider.Context#$OLD_CONTEXT_GETTER exactly once"
                }
                matches.single()
            }
            require(constructorAssignments.isNotEmpty()) { "The raw-fuse renderer needs a constructor-owned dispatcher field: ${renderer.nameAsString}" }
            val getters = constructorAssignments.map { it.value as MethodCallExpr }
            val writes = constructorAssignments.map { it.target }
            val qualified = renderer.findAll(FieldAccessExpr::class.java).filter { it.scope is ThisExpr && it.nameAsString == fieldName }
            require(qualified.all { reference -> reference === helper.getArgument(0) || writes.any { it === reference } }) {
                "The old dispatcher field `$fieldName` has a qualified reference outside its constructor writes and TNT helper: ${qualified.joinToString()}"
            }
            val unqualified = renderer.findAll(NameExpr::class.java).filter { name ->
                name.nameAsString == fieldName && resolvedVariable(name) === field
            }
            require(unqualified.isEmpty()) {
                "The old dispatcher field `$fieldName` has unqualified references that cannot be retargeted as one closed contract: ${unqualified.joinToString()}"
            }
            val blockState = helper.getArgument(1)
            require(stableDefaultBlockState(blockState)) {
                "Moving the TNT block model to extraction needs a static-final deferred block's get().defaultBlockState(): $blockState"
            }

            val oldImport = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == BLOCK_RENDER_DISPATCHER }
            val contract = Contract(unit, renderer, field, fieldType, oldImport, getters, render, fuseCalls, helper, blockState)
            contracts += contract
            plans.getOrPut(unit) { mutableListOf() } += { applyPlan(contract) }
            late.getOrPut(unit) { mutableListOf() } += { applyLate(contract) }
        }
    }
    private fun applyPlan(contract: Contract) {
        contract.dispatcherImport?.setName(BLOCK_MODEL_RESOLVER)
        // A field VariableDeclarator may expose a lexical phantom of its declaration's type. Mutating its SimpleName
        // changes the AST while leaving the printed field token stale. Replace the owning TYPE, as ordinary type moves do.
        val replacement = contract.fieldType.clone()
        replacement.setName(BLOCK_MODEL_RESOLVER.substringAfterLast('.'))
        if (contract.dispatcherImport == null)
            replacement.setScope(StaticJavaParser.parseClassOrInterfaceType(BLOCK_MODEL_RESOLVER.substringBeforeLast('.')))
        contract.field.setType(replacement)
        contract.contextGetters.forEach { it.setName(TARGET_CONTEXT_GETTER) }
    }

    private fun applyLate(contract: Contract) {
        val render = contract.render
        check(render.findCompilationUnit().orElse(null) === contract.unit) { "Raw-fuse render body left its bound unit: $render" }
        require(contract.renderer.methods.none { it !== render && it.nameAsString == SUBMIT_HOOK }) {
            "${contract.renderer.nameAsString} already declares the generated raw-fuse submit hook"
        }
        require(contract.renderer.methods.none { it.nameAsString == EXTRACT_HOOK }) {
            "${contract.renderer.nameAsString} already declares the generated raw-fuse extraction hook"
        }

        val stateName = fresh(contract.renderer, "modporterState")
        val collectorName = fresh(contract.renderer, "modporterCollector")
        val modelName = fresh(contract.renderer, "modporterBlockModel")
        val entityName = render.getParameter(0).nameAsString
        val entityType = render.getParameter(0).type.clone()
        val stateType = StaticJavaParser.parseType("$clientPackage.LegacyEntityRenderer.State<$entityType>")

        render.setName(SUBMIT_HOOK)
        render.addParameter(stateType.clone(), stateName)
        render.addParameter(StaticJavaParser.parseType(SUBMIT_NODE_COLLECTOR), collectorName)
        val primaryFuse = contract.fuseCalls.first()
        for (fuseCall in contract.fuseCalls) {
            check(fuseCall.replace(StaticJavaParser.parseExpression<Expression>("$stateName.modporterRawFuse"))) {
                "Cannot replace the bound getFuse() read"
            }
        }
        primaryFuse.setParentNode(null)

        val poseArgument = contract.helper.getArgument(2)
        val lightArgument = contract.helper.getArgument(4)
        val whiteArgument = contract.helper.getArgument(5)
        contract.helper.arguments.clear()
        contract.helper.setName(TARGET_HELPER)
        contract.helper.arguments = NodeList<Expression>().apply {
            add(StaticJavaParser.parseExpression("$stateName.modporterFuseBlockModel"))
            add(poseArgument)
            add(NameExpr(collectorName))
            add(lightArgument)
            add(whiteArgument)
            add(StaticJavaParser.parseExpression("$stateName.outlineColor"))
        }

        val extraction = StaticJavaParser.parseBodyDeclaration(
            """
            @Override
            protected void $EXTRACT_HOOK($entityType $entityName, $stateType $stateName, float partialTicks) {
                $stateName.modporterRawFuse = $entityName.__modporterFuseSource();
                $BLOCK_MODEL_RENDER_STATE $modelName = $stateName.modporterFuseBlockModel;
                if ($modelName == null) {
                    $modelName = new $BLOCK_MODEL_RENDER_STATE();
                    $stateName.modporterFuseBlockModel = $modelName;
                }
                this.${contract.field.nameAsString}.update(
                    $modelName,
                    $entityName.__modporterBlockSource(),
                    $TNT_RENDERER.BLOCK_DISPLAY_CONTEXT
                );
            }
            """.trimIndent()
        ).asMethodDeclaration()
        val fusePlaceholder = extraction.findAll(MethodCallExpr::class.java).single { it.nameAsString == "__modporterFuseSource" }
        val blockPlaceholder = extraction.findAll(MethodCallExpr::class.java).single { it.nameAsString == "__modporterBlockSource" }
        check(fusePlaceholder.replace(primaryFuse)) { "Cannot move the bound fuse read into extraction" }
        check(blockPlaceholder.replace(contract.blockState)) { "Cannot move the bound block state into extraction" }
        contract.renderer.addMember(extraction)
    }

    private fun legacyRender(method: MethodDeclaration): Boolean {
        if (method.nameAsString != "render" || method.parameters.size != 6 || !method.type.isVoidType || method.isStatic) return false
        val descriptions = method.parameters.map { parameter -> runCatching { parameter.type.resolve().describe() }.getOrNull() }
        if (descriptions[1] != "float" || descriptions[2] != "float" || descriptions[3] != POSE_STACK ||
            descriptions[4] != MULTI_BUFFER_SOURCE || descriptions[5] != "int") return false
        val entity = runCatching { method.getParameter(0).type.resolve().asReferenceType() }.getOrNull() ?: return false
        return entity.qualifiedName == ENTITY || entity.allAncestors.any { it.qualifiedName == ENTITY }
    }

    private fun inherits(renderer: ClassOrInterfaceDeclaration, type: String): Boolean = runCatching {
        val resolved = renderer.resolve()
        resolved.qualifiedName == type || resolved.allAncestors.any { it.qualifiedName == type }
    }.getOrDefault(false)

    private fun owner(call: MethodCallExpr): String? = runCatching {
        Neo2612Resolution.method(call, types).declaringType().qualifiedName
    }.getOrNull()

    private fun own(expression: Expression, parameter: Parameter): Boolean {
        val name = expression as? NameExpr ?: return false
        if (name.nameAsString != parameter.nameAsString) return false
        val resolved = runCatching { name.resolve() }.getOrNull() ?: return false
        val declaration = when (resolved) {
            is JavaParserParameterDeclaration -> resolved.wrappedNode
            else -> resolved.toAst().orElse(null) as? Parameter
        }
        return current(declaration) === parameter
    }

    private fun local(name: NameExpr): VariableDeclarator? =
        resolvedVariable(name)?.takeIf { it.parentNode.orElse(null) is VariableDeclarationExpr }

    /** A value declaration normalized to its named variable and then rebound to this rule's current source unit. */
    private fun resolvedVariable(name: NameExpr): VariableDeclarator? {
        val resolved = runCatching { name.resolve() }.getOrNull() ?: return null
        val source = when (resolved) {
            is JavaParserVariableDeclaration -> resolved.variableDeclarator
            is JavaParserFieldDeclaration -> resolved.variableDeclarator
            else -> resolved.toAst().orElse(null)
        }
        return current(variable(source, name.nameAsString))
    }

    private fun variable(node: Node?, name: String): VariableDeclarator? = when (node) {
        is VariableDeclarator -> node.takeIf { it.nameAsString == name }
        is VariableDeclarationExpr -> node.variables.singleOrNull { it.nameAsString == name }
        is FieldDeclaration -> node.variables.singleOrNull { it.nameAsString == name }
        else -> null
    }

    private fun inCurrentUnit(node: Node): Boolean =
        node.findCompilationUnit().orElse(null).let { unit -> unit != null && units.any { it === unit } }

    /**
     * Symbol solving may parse a project source again. Bind that typed declaration back to the exact node in [units]
     * by its enclosing source type and range; never admit a same-named declaration without that source identity.
     */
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

    private fun rawFuseFlash(expression: Expression, variable: VariableDeclarator?, entity: Parameter): Boolean {
        val equals = expression as? BinaryExpr ?: return false
        if (equals.operator != BinaryExpr.Operator.EQUALS || equals.right.toString() != "0") return false
        val modulo = equals.left as? BinaryExpr ?: return false
        if (modulo.operator != BinaryExpr.Operator.REMAINDER || modulo.right.toString() != "2") return false
        val division = modulo.left as? BinaryExpr ?: return false
        if (division.operator != BinaryExpr.Operator.DIVIDE || division.right.toString() != "5") return false
        return when (val target = division.left) {
            is NameExpr -> variable != null && local(target) === variable
            is MethodCallExpr -> variable == null && target.nameAsString == "getFuse" &&
                target.arguments.isEmpty() && target.scope.map { own(it, entity) }.orElse(false)
            else -> false
        }
    }

    private fun stableDefaultBlockState(expression: Expression): Boolean {
        val defaultState = expression as? MethodCallExpr ?: return false
        if (defaultState.nameAsString != "defaultBlockState" || defaultState.arguments.isNotEmpty()) return false
        val get = defaultState.scope.orElse(null) as? MethodCallExpr ?: return false
        if (get.nameAsString != "get" || get.arguments.isNotEmpty()) return false
        val root = get.scope.orElse(null) ?: return false
        val resolved = runCatching {
            when (root) {
                is FieldAccessExpr -> Neo2612Resolution.field(root, types)
                is NameExpr -> root.resolve()
                else -> null
            }
        }.getOrNull() ?: return false
        if (!resolved.isField) return false
        val field = resolved.asField()
        if (!field.isStatic) return false
        val source = (field as? JavaParserFieldDeclaration)?.variableDeclarator ?: field.toAst().orElse(null)
        val variable = variable(source, field.name) ?: return false
        val declaration = variable.parentNode.orElse(null) as? FieldDeclaration ?: return false
        return declaration.isStatic && declaration.isFinal
    }

    private fun fresh(owner: Node, base: String): String {
        val names = owner.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).map { it.identifier }.toSet()
        if (base !in names) return base
        var index = 2
        while ("$base$index" in names) index++
        return "$base$index"
    }

    companion object {
        const val ENTITY = "net.minecraft.world.entity.Entity"
        const val ENTITY_RENDERER = "net.minecraft.client.renderer.entity.EntityRenderer"
        const val ENTITY_RENDERER_CONTEXT = "net.minecraft.client.renderer.entity.EntityRendererProvider.Context"
        const val PRIMED_TNT = "net.minecraft.world.entity.item.PrimedTnt"
        const val POSE_STACK = "com.mojang.blaze3d.vertex.PoseStack"
        const val MULTI_BUFFER_SOURCE = "net.minecraft.client.renderer.MultiBufferSource"
        const val BLOCK_RENDER_DISPATCHER = "net.minecraft.client.renderer.block.BlockRenderDispatcher"
        const val BLOCK_MODEL_RESOLVER = "net.minecraft.client.renderer.block.BlockModelResolver"
        const val BLOCK_MODEL_RENDER_STATE = "net.minecraft.client.renderer.block.BlockModelRenderState"
        const val SUBMIT_NODE_COLLECTOR = "net.minecraft.client.renderer.SubmitNodeCollector"
        const val TNT_MINECART_RENDERER = "net.minecraft.client.renderer.entity.TntMinecartRenderer"
        const val TNT_RENDERER = "net.minecraft.client.renderer.entity.TntRenderer"
        const val OLD_CONTEXT_GETTER = "getBlockRenderDispatcher"
        const val TARGET_CONTEXT_GETTER = "getBlockModelResolver"
        const val OLD_HELPER = "renderWhiteSolidBlock"
        const val TARGET_HELPER = "submitWhiteSolidBlock"
        const val EXTRACT_HOOK = "modporterExtractRenderState"
        const val SUBMIT_HOOK = "modporterSubmitRenderState"

        const val OLD_TNT_MINECART_SOURCE = "net/minecraft/client/renderer/entity/TntMinecartRenderer.java"
        const val OLD_TNT_MINECART_SHA256 = "1378674c6c8196e8c98e21d4300595f8ff63d43456869e12adbaf48f4e9ade5c"
        const val TARGET_TNT_MINECART_SOURCE = "net/minecraft/client/renderer/entity/TntMinecartRenderer.java"
        const val TARGET_TNT_MINECART_SHA256 = "ad40585b50fb0aba85ad86ec1c058c5530af05e0dd5b773717581ff4a832783d"
        const val OLD_TNT_RENDERER_SHA256 = "d76ef61f77c18c8c374087e8b1986e419aaf8f4e7f02bc56d62320b4d39aa98a"
        const val TARGET_TNT_RENDERER_SHA256 = "7e38040f74ab595dba0c10ec66fdf64f3bd359bbce8a63acd38668b18232d362"
        const val OLD_PRIMED_TNT_SHA256 = "f5a370bb0ecffeee54f81f62f2599a88cb8bfa6909a52eae6d2a926bc1532e04"
        const val TARGET_PRIMED_TNT_SHA256 = "60d1d1bf3bb5e4628c814567be0bf40e4a3d088ac81b2157f79e215ef5a976eb"
        const val OLD_ENTITY_RENDERER_PROVIDER_SHA256 = "e9bab9f942b5fc265d5e12b374ecfa3498fba50554cd12d8e2a3856c0b4f8395"
        const val TARGET_ENTITY_RENDERER_PROVIDER_SHA256 = "19a2be697d1c5fe47cb2fcd0ec1b5568a0e0975b1342ce459269002496e2d7ea"
        const val OLD_BLOCK_RENDER_DISPATCHER_SHA256 = "45ad84cba42a2be4a4bc55f99e805ab60a041d8240c34865f3efe865cd6ad786"
        const val TARGET_BLOCK_MODEL_RESOLVER_SHA256 = "396fcde2c25a453f8a0a4352316a8921e1283887259adde5a4f69d55f8c779aa"
        const val TARGET_BLOCK_MODEL_RENDER_STATE_SHA256 = "e36bf243ee6be21da7effe41a93846add0668b251571825a9f4854040fefe04e"
        const val TARGET_TNT_RENDER_STATE_SHA256 = "80d7be854e6c151677ce758a54798469096b7eff57638bd7e488f9c591d2212e"
        const val TARGET_BLOCK_DISPLAY_CONTEXT_SHA256 = "2bca91d77ddd24e6ddeb12d14c5ccbad48ee68cdeba13f8541d13a2665d3deac"
        const val TARGET_SOURCES_JAR_SHA256 = "63098392c95d86eba2dd9a3fc03030555f2c8e0ed11057d7b7659b24b5ff67a9"
    }
}

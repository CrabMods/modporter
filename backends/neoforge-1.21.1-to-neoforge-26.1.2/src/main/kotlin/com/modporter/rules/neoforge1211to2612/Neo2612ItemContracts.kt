package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** Signature changes whose bodies need semantic transport, rather than a name substitution. */
internal object Neo2612ItemContracts {
    private const val ITEM = "net.minecraft.world.item.Item"
    private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
    private const val HOLDER = "net.minecraft.world.InteractionResultHolder"
    private const val HOLDER_STACK = "net.minecraft.world.InteractionResultHolder<net.minecraft.world.item.ItemStack>"
    private val INTERACTION = listOf("net.minecraft.world.level.Level", "net.minecraft.world.entity.player.Player", "net.minecraft.world.InteractionHand")
    val EQUIPMENT_SWAP_ARGUMENTS = listOf(ITEM) + INTERACTION

    private fun interactionParameters(method: MethodDeclaration): Boolean {
        if (method.parameters.size != 3) return false
        val resolved = runCatching { method.resolve() }.getOrNull() ?: return false
        return (0 until 3).map { resolved.getParam(it).type.describe() } == INTERACTION && resolved.returnType.describe() == HOLDER_STACK
    }

    private fun itemUse(method: MethodDeclaration): Boolean = method.nameAsString == "use" && interactionParameters(method) &&
        method.resolve().declaringType().allAncestors.any { it.qualifiedName == ITEM }

    /** ItemStack#getTags queried the Item's registry holder, including for an empty stack. */
    private fun stackTags(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> =
        unit.findAll(MethodCallExpr::class.java).filter { call ->
            call.nameAsString == "getTags" && call.arguments.isEmpty() &&
                runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() == ITEM_STACK
        }.map { call ->
            {
                val receiver = call.scope.orElseThrow()
                call.removeScope()
                val holder = MethodCallExpr(MethodCallExpr(receiver, "getItem"), "builtInRegistryHolder")
                call.setName("tags").setScope(holder)
                Unit
            }
        }

    /** BlockStateBase#getTags queried getBlock().builtInRegistryHolder().tags(), identical to typeHolder().tags() in 26.1.2. */
    private fun blockStateTags(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> =
        unit.findAll(MethodCallExpr::class.java).filter { call ->
            call.nameAsString == "getTags" && call.arguments.isEmpty() && call.scope.isPresent &&
                runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() in
                    setOf("net.minecraft.world.level.block.state.BlockBehaviour.BlockStateBase", "net.minecraft.world.level.block.state.BlockState")
        }.map { call ->
            {
                val receiver = call.scope.orElseThrow()
                call.removeScope()
                call.setName("tags").setScope(MethodCallExpr(receiver, "typeHolder"))
                Unit
            }
        }

    /** Helpers returning a holder to use() while also exposing getResult() / getObject() reads on callers. */
    fun retainedProducers(units: List<CompilationUnit>): Set<String> {
        val autoProducers = producers(units)
        val candidates = linkedMapOf<String, MethodDeclaration>()
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.body.isEmpty || method.nameAsString == "use") continue
            if (!method.type.toString().contains("InteractionResultHolder")) continue
            val resolved = runCatching { method.resolve() }.getOrNull() ?: continue
            if (resolved.returnType.describe() != HOLDER_STACK) continue
            val sig = resolved.qualifiedSignature
            if (sig in autoProducers) continue
            val returns = method.findAll(ReturnStmt::class.java)
            if (returns.isEmpty()) continue
            val allDirectRetainedCalls = returns.all { ret ->
                when (val expr = ret.expression.orElse(null)) {
                    is MethodCallExpr -> expr.nameAsString in setOf("success", "consume", "sidedSuccess") &&
                        runCatching { expr.resolve().declaringType().qualifiedName }.getOrNull() == HOLDER
                    is ObjectCreationExpr -> holderConstant(expr) in setOf("SUCCESS", "CONSUME")
                    else -> false
                }
            }
            if (!allDirectRetainedCalls) continue
            candidates[sig] = method
        }
        if (candidates.isEmpty()) return emptySet()
        val names = candidates.values.map { it.nameAsString }.toSet()
        for (unit in units) for (ref in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier in names }) {
            val sig = runCatching { ref.resolve().qualifiedSignature }.getOrNull()
            if (sig != null) candidates.remove(sig)
        }
        val used = mutableSetOf<String>()
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in names }) {
            val sig = runCatching { call.resolve().qualifiedSignature }.getOrNull() ?: continue
            if (sig !in candidates) continue
            val parent = call.parentNode.orElse(null)
            val readsResult = parent is MethodCallExpr && parent.scope.orElse(null) === call && parent.nameAsString == "getResult" && parent.arguments.isEmpty()
            val returnsFromUse = parent is ReturnStmt &&
                (parent.findAncestor(MethodDeclaration::class.java).orElse(null)?.let(::itemUse) == true)
            if (parent is ExpressionStmt || readsResult || returnsFromUse) {
                used += sig
            } else {
                candidates.remove(sig)
            }
        }
        return used.intersect(candidates.keys)
    }

    /** Resolve the project-wide producer/consumer relation once, before modifying any source unit.
     * Unit keys use identity because JavaParser nodes have mutable structural equality. */
    fun retainedStaticHolders(
        units: List<CompilationUnit>,
        types: TypeSolver,
        results: Neo2612ItemUseResults
    ): Map<CompilationUnit, List<() -> Unit>> {
        val staticCandidates = linkedMapOf<String, MethodDeclaration>()
        for (u in units) for (method in u.findAll(MethodDeclaration::class.java)) {
            if (!method.isStatic || method.body.isEmpty || method.nameAsString == "use") continue
            if (!method.type.toString().contains("InteractionResultHolder")) continue
            val resolved = runCatching { method.resolve() }.getOrNull() ?: continue
            if (resolved.returnType.describe() != HOLDER_STACK) continue
            val returns = method.findAll(ReturnStmt::class.java)
            if (returns.isEmpty()) continue
            val allHolderFactories = returns.all { ret ->
                val call = ret.expression.orElse(null) as? MethodCallExpr ?: return@all false
                call.arguments.size == 1 && call.nameAsString in setOf("success", "fail", "consume", "pass") &&
                    runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() == HOLDER
            }
            if (!allHolderFactories) continue
            staticCandidates[resolved.qualifiedSignature] = method
        }
        if (staticCandidates.isEmpty()) return emptyMap()
        val names = staticCandidates.values.map { it.nameAsString }.toSet()
        val matchedSignatures = linkedSetOf<String>()
        val callers = mutableListOf<Pair<CompilationUnit, VariableDeclarator>>()
        for (u in units) for (variable in u.findAll(VariableDeclarator::class.java)) {
            val call = variable.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (call.nameAsString !in names) continue
            if (runCatching { variable.type.resolve().describe() }.getOrNull() != HOLDER_STACK) continue
            val sig = runCatching { Neo2612Resolution.method(call, types).qualifiedSignature }.getOrNull() ?: continue
            if (sig in staticCandidates) {
                matchedSignatures += sig
                callers += u to variable
            }
        }
        if (matchedSignatures.isEmpty()) return emptyMap()

        val byUnit = java.util.IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
        val holder = results.retainHolder()
        for ((unit, variable) in callers) {
            val actions = byUnit.getOrPut(unit) { mutableListOf() }
            actions += { variable.setType(holder); Unit }
        }
        for (sig in matchedSignatures) {
            val method = staticCandidates.getValue(sig)
            val actions = byUnit.getOrPut(method.findCompilationUnit().orElseThrow()) { mutableListOf() }
            val returns = method.findAll(ReturnStmt::class.java).map { it.expression.orElseThrow() }
            for (expr in returns) {
                if (expr is ObjectCreationExpr) {
                    actions += {
                        val replacement = ObjectCreationExpr().setType(holder)
                            .addArgument(expr.getArgument(0).clone()).addArgument(expr.getArgument(1).clone())
                        check(expr.replace(replacement)) { "Static holder constructor was detached: $expr" }
                    }
                    continue
                }
                val call = expr.asMethodCallExpr()
                val result = when (call.nameAsString) {
                    "success" -> "SUCCESS"
                    "fail" -> "FAIL"
                    "consume" -> "CONSUME"
                    "pass" -> "PASS"
                    else -> error("Unexpected holder factory result: $call")
                }
                actions += {
                    val replacement = ObjectCreationExpr().setType(holder)
                        .addArgument("net.minecraft.world.InteractionResult.$result").addArgument(call.getArgument(0).clone())
                    check(call.replace(replacement)) { "Static holder result was detached: $call" }
                }
            }
            actions += { method.setType(holder); Unit }
        }
        for ((unit, actions) in byUnit) {
            unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == HOLDER }.forEach { imported ->
                actions += { imported.remove(); Unit }
            }
        }
        return byUnit
    }

    /**
     * Source helpers that produce an item-use holder: a non-overridable method with exactly the interaction's
     * (Level, Player, InteractionHand), whose every call either is returned from a converted item use or producer
     * with that caller's own unreassigned interaction parameters, or is discarded. Their holders are consumed by
     * the item use they return from, so the same per-side transport applies to them.
     */
    fun producers(units: List<CompilationUnit>): Set<String> {
        val candidates = linkedMapOf<String, MethodDeclaration>()
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.body.isEmpty || !(method.isStatic || method.isPrivate || method.isFinal) || method.nameAsString == "use") continue
            if (!method.type.toString().contains("InteractionResultHolder") || !interactionParameters(method)) continue
            candidates[method.resolve().qualifiedSignature] = method
        }
        if (candidates.isEmpty()) return emptySet()
        val names = candidates.values.map { it.nameAsString }.toSet()
        for (unit in units) for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier in names }) {
            val signature = runCatching { reference.resolve().qualifiedSignature }.getOrNull()
            require(signature == null || signature !in candidates) { "Interaction holder helper reference needs explicit result transport: $reference" }
        }
        val accepted = candidates.keys.toMutableSet()
        var changed = true
        while (changed) {
            changed = false
            for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in names && it.arguments.size == 3 }) {
                val signature = runCatching { call.resolve().qualifiedSignature }.getOrNull() ?: continue
                if (signature !in accepted) continue
                if (call.parentNode.orElse(null) is ExpressionStmt) continue
                val statement = call.parentNode.orElse(null) as? ReturnStmt
                val caller = statement?.findAncestor(MethodDeclaration::class.java)?.orElse(null)
                val bound = caller != null && statement.findAncestor(LambdaExpr::class.java).isEmpty &&
                    (itemUse(caller) || runCatching { caller.resolve().qualifiedSignature }.getOrNull() in accepted) &&
                    call.arguments.withIndex().all { (index, argument) ->
                        val parameter = caller.parameters.singleOrNull { it.nameAsString == (argument as? NameExpr)?.nameAsString }
                        parameter != null && parameter.type.resolve().describe() == INTERACTION[index] &&
                            caller.findAll(AssignExpr::class.java).none { it.target.isNameExpr && it.target.asNameExpr().nameAsString == parameter.nameAsString }
                    }
                if (!bound) { accepted -= signature; changed = true }
            }
        }
        return accepted
    }

    /**
     * Project mixins hooking a use path (Item, ItemStack or a game mode's use): project code that could replace an item
     * use's result or record another object between the converted use's return and the game mode's hand read
     * ([Neo2612ItemUseResults]).
     */
    class UseExits(val reasons: List<String>)

    private val USE_PATHS = Regex("""\b(Item|ItemStack|ServerPlayerGameMode|MultiPlayerGameMode)\.class|"net\.minecraft\.(world\.item\.ItemStack?|server\.level\.ServerPlayerGameMode|client\.multiplayer\.MultiPlayerGameMode)"""")

    fun useExits(units: List<CompilationUnit>): UseExits {
        val reasons = mutableListOf<String>()
        for (unit in units) {
            for (type in unit.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                val mixin = type.getAnnotationByName("Mixin").orElse(null) ?: continue
                if (!USE_PATHS.containsMatchIn(mixin.toString())) continue
                val hooks = type.methods.filter { method -> method.annotations.any { Regex("""method\s*=\s*\{?\s*"use(Item)?\b""").containsMatchIn(it.toString()) } }
                hooks.forEach { reasons += "project mixin ${type.nameAsString}#${it.nameAsString} hooks a use path" }
            }
        }
        return UseExits(reasons)
    }

    /**
     * Whether [node] lies in the try block or a catch clause of a try statement with a finally block or resources, inside
     * its method: that code runs after [node]'s value is computed and before the method returns.
     */
    private fun exitGuarded(node: com.github.javaparser.ast.Node): Boolean {
        var child = node
        var parent = node.parentNode.orElse(null)
        while (parent != null && parent !is MethodDeclaration && parent !is LambdaExpr && parent !is com.github.javaparser.ast.body.ConstructorDeclaration) {
            if (parent is com.github.javaparser.ast.stmt.TryStmt && (parent.finallyBlock.isPresent || parent.resources.isNonEmpty) &&
                parent.finallyBlock.orElse(null) !== child) return true
            child = parent
            parent = parent.parentNode.orElse(null)
        }
        return false
    }

    /** The nearest method, constructor, lambda or initializer around [node]: the scope its local variables live in. */
    private fun callable(node: com.github.javaparser.ast.Node): com.github.javaparser.ast.Node? {
        var parent = node.parentNode.orElse(null)
        while (parent != null && parent !is MethodDeclaration && parent !is com.github.javaparser.ast.body.ConstructorDeclaration &&
            parent !is LambdaExpr && parent !is com.github.javaparser.ast.body.InitializerDeclaration) parent = parent.parentNode.orElse(null)
        return parent
    }

    /** Whether [call] is (through parentheses and conditional branches) returned from an item use or holder producer. */
    private fun returnedFromUse(call: Expression, producers: Set<String>): Boolean {
        var node: com.github.javaparser.ast.Node = call
        var parent = node.parentNode.orElse(null)
        while (parent is EnclosedExpr || parent is ConditionalExpr && (parent.thenExpr === node || parent.elseExpr === node)) {
            node = parent
            parent = parent.parentNode.orElse(null)
        }
        val method = (parent as? ReturnStmt)?.let { callable(it) } as? MethodDeclaration ?: return false
        return itemUse(method) || runCatching { method.resolve().qualifiedSignature }.getOrNull() in producers
    }

    /**
     * Project consumers of an item use's holder: a 1.21.1 `Item#use` (or an item class's override) or `ItemStack#use`
     * call whose InteractionResultHolder<ItemStack> the code reads itself. `.getResult()` of the call is the 26.1.2 result
     * itself (Neo2612ServerCommandContracts), a discarded call needs nothing, and a call returned from an item use or holder
     * producer is that method's return ([plan]). `.getObject()` of the call, and a local holder variable read only through
     * `getResult()`/`getObject()`, read the generated `LegacyItemUseResults.use(receiver,
     * level, player, hand)` ([Neo2612ItemUseResults]): it evaluates the receiver and the arguments in the same order, opens
     * the game modes' frame around the same call and returns the 1.21.1-shaped holder. Any other reading fails closed.
     */
    private fun consumers(unit: CompilationUnit, producers: Set<String>, results: Neo2612ItemUseResults,
                          actions: MutableList<() -> Unit>, replaced: MutableSet<com.github.javaparser.ast.Node>) {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "use" || call.arguments.size != 3) continue
            val target = runCatching { call.resolve() }.getOrNull() ?: continue
            if (target.numberOfParams != 3 || (0 until 3).map { target.getParam(it).type.describe() } != INTERACTION) continue
            val owner = target.declaringType()
            val user = owner.qualifiedName == ITEM_STACK || owner.qualifiedName == ITEM ||
                runCatching { owner.allAncestors.any { it.qualifiedName == ITEM } }.getOrDefault(false)
            if (!user || runCatching { target.returnType.describe() }.getOrNull() != HOLDER_STACK) continue
            val parent = call.parentNode.orElse(null)
            fun read(name: String) = parent is MethodCallExpr && parent.scope.orElse(null) === call && parent.arguments.isEmpty() && parent.nameAsString == name
            if (parent is ExpressionStmt || read("getResult") || returnedFromUse(call, producers)) continue
            // `receiver.use(level, player, hand)` becomes `LegacyItemUseResults.use(receiver, level, player, hand)` in place, so
            // the receiver and argument nodes other contracts planned against stay in the tree.
            val transport: () -> Unit = {
                val receiver = call.scope.orElseThrow()
                call.setScope(StaticJavaParser.parseExpression(results.helper))
                call.arguments.addFirst(receiver)
            }
            require(call.scope.isPresent && call.scope.get() !is SuperExpr) { "Item use holder read needs an explicit receiver to transport: $call" }
            if (read("getObject")) {
                results.consumer(unit, call)
                actions += transport
                continue
            }
            val declarator = parent as? VariableDeclarator
            require(declarator != null && declarator.initializer.orElse(null) === call) {
                "Item use holder is read other than through getResult()/getObject() of the call or of a local variable: $parent"
            }
            val declaration = declarator.parentNode.orElse(null) as? VariableDeclarationExpr
            val scope = callable(declarator)
            require(declaration != null && declaration.variables.size == 1 && scope != null) { "Item use holder is not a single local variable: $declaration" }
            val name = declarator.nameAsString
            require(scope.findAll(VariableDeclarator::class.java).none { it !== declarator && it.nameAsString == name } &&
                scope.findAll(Parameter::class.java).none { it.nameAsString == name }) { "Item use holder variable is shadowed: $name" }
            for (use in scope.findAll(NameExpr::class.java).filter { it.nameAsString == name }) {
                val reading = use.parentNode.orElse(null) as? MethodCallExpr
                require(reading != null && reading.scope.orElse(null) === use && reading.arguments.isEmpty() && reading.nameAsString in setOf("getResult", "getObject")) {
                    "Item use holder variable is read other than through getResult()/getObject(): ${reading ?: use.parentNode.orElse(use)}"
                }
            }
            val type = declarator.type
            val holderType = type is com.github.javaparser.ast.type.ClassOrInterfaceType && type.nameAsString == "InteractionResultHolder"
            require(holderType || type is com.github.javaparser.ast.type.VarType) { "Item use holder variable has no holder type: $declaration" }
            val helper = results.consumer(unit, call)
            if (holderType) replaced += type
            actions += {
                transport()
                if (holderType) declarator.setType(StaticJavaParser.parseClassOrInterfaceType("$helper.Holder"))
            }
        }
    }

    fun plan(unit: CompilationUnit, types: TypeSolver, sides: Neo2612InteractionResults.ItemUse, producers: Set<String>,
             retainedProducers: Set<String>, exits: UseExits, results: Neo2612ItemUseResults,
             appenders: Neo2612TooltipAppenders): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        /** Holder type references that the planned actions replace (return types, creations, consumer variables). */
        val replaced: MutableSet<com.github.javaparser.ast.Node> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
        consumers(unit, producers, results, actions, replaced)
        actions += stackTags(unit, types)
        actions += blockStateTags(unit, types)
        actions += results.portedLocals(unit)
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString !in setOf("use", "appendHoverText") &&
                !(method.type.toString().contains("InteractionResultHolder") && (producers.isNotEmpty() || retainedProducers.isNotEmpty()))) continue
            val resolved = method.resolve()
            val producer = resolved.qualifiedSignature in producers
            val retained = resolved.qualifiedSignature in retainedProducers
            if (!producer && !retained && resolved.declaringType().allAncestors.none { it.qualifiedName == ITEM }) continue
            val parameters = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
            if (producer || retained || method.nameAsString == "use" && parameters == INTERACTION && resolved.returnType.describe() == HOLDER_STACK) {
                val retainedType = if (retained) results.retainHolder() else null
                var currentReturn: ReturnStmt? = null
                val savedHolders = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<VariableDeclarator, Boolean>())
                /** Whether this method returns a result that may not succeed, whose holder object the game mode takes. */
                var nonSuccess = false
                /**
                 * A return that may not succeed: a 1.21.1 `fail`/`pass` holder records its object as its last step
                 * ([Neo2612ItemUseResults]), an inherited use or a holder producer ends with its own record. A finally
                 * block or resources around the return would run after that record, and a project mixin hooking a use
                 * path could replace the result.
                 */
                fun recordable(expression: Expression): String {
                    val statement = requireNotNull(currentReturn)
                    require(!exitGuarded(statement)) {
                        "Non-success interaction holder `$expression` returns inside a try with a finally block or resources: that code runs after its object is recorded"
                    }
                    require(exits.reasons.isEmpty()) {
                        "Non-success interaction holder object cannot be recorded exactly: $expression" + exits.reasons.take(3).joinToString("") { "; $it" }
                    }
                    nonSuccess = true
                    return results.use()
                }
                /** A flag that may be read before the held-stack operand: a variable, field or client-side flag read. */
                fun readOnly(flag: Expression): Boolean = when (flag) {
                    is NameExpr, is ThisExpr -> true
                    is EnclosedExpr -> readOnly(flag.inner)
                    is FieldAccessExpr -> readOnly(flag.scope)
                    is MethodCallExpr -> flag.nameAsString == "isClientSide" && flag.arguments.isEmpty() && flag.scope.map { readOnly(it) }.orElse(false)
                    else -> false
                }
                /** The 26.1.2 result of the 1.21.1 holder factory [name] at [expression] holding [stack] ([flag]: sidedSuccess). */
                fun factory(expression: Expression, name: String, stack: Expression, flag: Expression?) {
                            require(!retained || name in setOf("success", "consume", "sidedSuccess")) {
                                "A retained holder needs a proven consuming result: $expression"
                            }
                            val stackIndex = arguments(expression).indexOfFirst { it === stack }
                            val flagIndex = arguments(expression).indexOfFirst { it === flag }
                            // `held(FAIL|PASS, object)` reads the constant, then the object, as `fail(object)` and
                            // `new InteractionResultHolder<>(InteractionResult.FAIL, object)` did, and records that object.
                            val helper = if (name in setOf("pass", "fail")) recordable(expression) else null
                            // 1.21.1 swings a SUCCESS on the side that returned it; 26.1.2 reads Success#swingSource.
                            val success = if (name == "success") sides.success(expression) else null
                            val sided = if (name == "sidedSuccess") {
                                // `(flag ? A : B).heldItemTransformedTo(stack)` reads the flag first; the source read it second.
                                requireNotNull(flag)
                                require(readOnly(flag) && stack.findAll(AssignExpr::class.java).isEmpty() &&
                                    stack.findAll(UnaryExpr::class.java).none { it.operator in setOf(UnaryExpr.Operator.PREFIX_INCREMENT,
                                        UnaryExpr.Operator.PREFIX_DECREMENT, UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT) }) {
                                    "Sided interaction flag cannot move ahead of its held-stack operand: $expression"
                                }
                                sides.sided(expression, flag)
                            } else null
                            actions += {
                                val result: Expression = when {
                                    success != null -> StaticJavaParser.parseExpression(success)
                                    // Operands are read when the action runs: other contracts may have replaced them since.
                                    sided != null -> sided(arguments(expression)[flagIndex])
                                    else -> StaticJavaParser.parseExpression("net.minecraft.world.InteractionResult.${name.uppercase()}")
                                }
                                val objectStack = arguments(expression)[stackIndex].clone()
                                val replacement = when {
                                    retainedType != null -> ObjectCreationExpr().setType(retainedType).addArgument(result).addArgument(objectStack)
                                    helper != null -> MethodCallExpr(StaticJavaParser.parseExpression(helper), "held").addArgument(result).addArgument(objectStack)
                                    else -> MethodCallExpr(result, "heldItemTransformedTo").addArgument(objectStack)
                                }
                                expression.replace(replacement)
                            }
                }
                fun returns(expression: Expression) {
                    when (expression) {
                        is EnclosedExpr -> returns(expression.inner)
                        is ConditionalExpr -> { returns(expression.thenExpr); returns(expression.elseExpr) }
                        is MethodCallExpr -> {
                            val target = expression.resolve()
                            // An inherited item use returns the target result: a source superclass override converted by
                            // this same contract ends with its own record; Item#use itself, a platform or another mod's
                            // override returns the 26.1.2 result, whose non-Success the game mode reads from the hand
                            // right after this return, so it clears any record made earlier in this use.
                            if (expression.scope.orElse(null) is SuperExpr && target.name == "use" && target.numberOfParams == 3 &&
                                (0 until 3).map { target.getParam(it).type.describe() } == INTERACTION &&
                                target.declaringType().let { it.qualifiedName == ITEM || it.allAncestors.any { ancestor -> ancestor.qualifiedName == ITEM } }) {
                                val helper = recordable(expression)
                                if (!results.projectType(target.declaringType().qualifiedName)) actions += {
                                    val cleared = MethodCallExpr(StaticJavaParser.parseExpression(helper), "cleared")
                                    expression.replace(cleared)
                                    cleared.addArgument(expression)
                                }
                                return
                            }
                            // A converted holder producer already returns the target result and ends with its own record.
                            if (target.qualifiedSignature in producers) { recordable(expression); return }
                            if (target.qualifiedSignature in retainedProducers) {
                                require(!retained) { "Unexpected delegation between retained interaction holders: $expression" }
                                actions += {
                                    check(expression.replace(MethodCallExpr(expression.clone(), "asUseResult")))
                                }
                                return
                            }
                            // 1.21.1 ItemUtils#startUsingInstantly starts using the hand and returns consume(held stack);
                            // 26.1.2 ItemUtils#startUsingInstantly (same parameters) starts using it and returns CONSUME,
                            // whose default item context leaves the held stack in place.
                            if (target.declaringType().qualifiedName == "net.minecraft.world.item.ItemUtils" && target.name == "startUsingInstantly" &&
                                (0 until target.numberOfParams).map { target.getParam(it).type.describe() } == INTERACTION) return
                            if (target.declaringType().qualifiedName == "net.minecraft.world.item.Equipable" && target.name == "swapWithEquipmentSlot" &&
                                (0 until target.numberOfParams).map { target.getParam(it).type.describe() } == EQUIPMENT_SWAP_ARGUMENTS) {
                                val receiver = expression.scope.orElse(null)
                                require(receiver == null || receiver is ThisExpr && receiver.typeName.isEmpty) {
                                    "Legacy equipment swap needs an unchanged self receiver: $expression"
                                }
                                recordable(expression)
                                val swap = results.equipmentSwap()
                                actions += {
                                    val replacement = MethodCallExpr(StaticJavaParser.parseExpression(swap), "swap")
                                    expression.arguments.forEach { replacement.addArgument(it.clone()) }
                                    check(expression.replace(replacement)) { "Legacy equipment swap left its return: $expression" }
                                }
                                return
                            }
                            if (!retained && isArrowNock(expression)) {
                                val helper = recordable(expression)
                                actions += {
                                    val cleared = MethodCallExpr(StaticJavaParser.parseExpression(helper), "cleared")
                                    expression.replace(cleared)
                                    cleared.addArgument(expression)
                                }
                                return
                            }
                            val name = expression.nameAsString
                            val arity = if (name == "sidedSuccess") 2 else 1
                            require(target.declaringType().qualifiedName == HOLDER && expression.arguments.size == arity) {
                                "Item interaction return needs an explicit holder transport contract: $expression"
                            }
                            require(name in setOf("success", "consume", "pass", "fail", "sidedSuccess")) { "Unsupported interaction holder factory: $expression" }
                            factory(expression, name, expression.getArgument(0), if (name == "sidedSuccess") expression.getArgument(1) else null)
                        }
                        is ObjectCreationExpr -> {
                            // 1.21.1 InteractionResultHolder#success/#consume/#pass/#fail (InteractionResultHolder.java:21-35) each
                            // return exactly `new InteractionResultHolder<>(InteractionResult.X, value)` for X = SUCCESS, CONSUME,
                            // PASS, FAIL; the creation is that factory call (the constant read evaluates nothing).
                            val constant = holderConstant(expression)
                            replaced += expression
                            if (constant != null) factory(expression, constant.lowercase(), expression.getArgument(1), null)
                            else {
                                // `new InteractionResultHolder<>(result, object)` with a computed result (a 26.1.2
                                // InteractionResult once ported): `holder(result, object)` reads both operands in the same
                                // order and gives a Success the object as its transformed stack, which the game modes take
                                // as 1.21.1 took the holder object; any other result records it ([Neo2612ItemUseResults]).
                                require(!retained && plainHolder(expression)) { "Indirect interaction holder return needs source dataflow transport: $expression" }
                                val helper = recordable(expression)
                                actions += {
                                    expression.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper), "holder")
                                        .addArgument(expression.getArgument(0).clone()).addArgument(expression.getArgument(1).clone()))
                                }
                            }
                        }
                        is NameExpr -> {
                            require(!retained) { "Indirect retained interaction holder: $expression" }
                            val holderLocal = returnedHolderLocal(expression, method)
                            if (holderLocal != null) {
                                val (local, initializer) = holderLocal
                                val helper = recordable(expression)
                                if (savedHolders.add(local)) {
                                    replaced += local.type
                                    replaced += initializer
                                    actions += {
                                        local.setType(StaticJavaParser.parseClassOrInterfaceType("$helper.Holder"))
                                        val snapshot = ObjectCreationExpr().setType("$helper.Holder")
                                        initializer.arguments.forEach { snapshot.addArgument(it.clone()) }
                                        initializer.comment.ifPresent { snapshot.setComment(it.clone()) }
                                        check(initializer.replace(snapshot)) { "Saved interaction holder left its initializer: $local" }
                                    }
                                }
                                actions += {
                                    expression.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper), "held")
                                        .addArgument(MethodCallExpr(expression.clone(), "getResult"))
                                        .addArgument(MethodCallExpr(expression.clone(), "getObject")))
                                }
                            } else {
                                val directLocal = returnedDirectResultLocal(expression, method)
                                    ?: throw IllegalArgumentException("Indirect interaction holder return needs source dataflow transport: $expression")
                                val helper = recordable(expression)
                                if (savedHolders.add(directLocal)) {
                                    replaced += directLocal.type
                                    actions += {
                                        directLocal.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.InteractionResult"))
                                    }
                                }
                                actions += {
                                    val cleared = MethodCallExpr(StaticJavaParser.parseExpression(helper), "cleared")
                                    check(expression.replace(cleared)) { "Returned arrow-nock result left its return: $expression" }
                                    cleared.addArgument(expression.clone())
                                }
                            }
                        }
                        else -> throw IllegalArgumentException("Indirect interaction holder return needs source dataflow transport: $expression")
                    }
                }
                // The method's own returns: not those of a lambda or a class body inside it. A lambda around the whole
                // declaration (an anonymous item class created in a registry supplier) does not make them a lambda's.
                method.findAll(ReturnStmt::class.java).filter { statement ->
                    statement.findAncestor(MethodDeclaration::class.java).orElse(null) === method &&
                        statement.findAncestor(LambdaExpr::class.java).map { !method.isAncestorOf(it) }.orElse(true)
                }.forEach { currentReturn = it; returns(it.expression.orElseThrow()); currentReturn = null }
                // A class whose converted use may not succeed enters the port's table, so the game mode can tell its use
                // from an override below it ([Neo2612ItemUseResults.converted]).
                if (nonSuccess && !producer) {
                    val registration = results.converted(method.parentNode.orElse(null))
                        ?: throw IllegalArgumentException("Converted item use is not declared in a class body that can register it: ${method.declarationAsString}")
                    registration.action?.let { actions += it }
                }
                actions += { method.setType(retainedType ?: "net.minecraft.world.InteractionResult") }
                replaced += method.type
                continue
            }
            if (method.nameAsString == "appendHoverText" && parameters == TOOLTIP) {
                actions += tooltipOutput(method, types, appenders) { call, display ->
                    // Every 26.1.2 appendHoverText override shares Item's (stack, context, display, consumer, flag)
                    // signature, and a source superclass override is migrated by this same contract.
                    val declaring = call.resolve().declaringType()
                    require(declaring.qualifiedName == ITEM || declaring.allAncestors.any { it.qualifiedName == ITEM }) {
                        "Tooltip super call does not reach an Item tooltip contract: $call"
                    }
                    listOf { call.arguments.add(2, NameExpr(display)) }
                }
            }
        }
        actions += useMixinHooks(unit, types, sides, replaced)
        val holderImports = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.world.InteractionResultHolder" }
        if (holderImports.isNotEmpty()) {
            actions += {
                val remainingType = unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)
                    .any { it.nameAsString == "InteractionResultHolder" }
                val remainingName = unit.findAll(NameExpr::class.java)
                    .any { it.nameAsString == "InteractionResultHolder" }
                if (!remainingType && !remainingName) holderImports.forEach { it.remove() }
            }
        }
        return actions
    }

    /** `@Inject(method = "use", cancellable = true)` on `Item` subclasses: `CallbackInfoReturnable<InteractionResultHolder<ItemStack>>` -> `InteractionResult`. */
    private fun useMixinHooks(unit: CompilationUnit, types: TypeSolver, sides: Neo2612InteractionResults.ItemUse,
                              replaced: MutableSet<com.github.javaparser.ast.Node>): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (type in unit.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            val mixin = type.getAnnotationByName("Mixin").orElse(null) ?: continue
            val targetDecls = mixin.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).mapNotNull { expr ->
                runCatching { expr.type.resolve() }.getOrNull()
                    ?.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
            } + mixin.findAll(com.github.javaparser.ast.expr.StringLiteralExpr::class.java).mapNotNull { expr ->
                runCatching { types.solveType(expr.value.replace('$', '.')) }.getOrNull()
            }
            val targetsItem = targetDecls.any { decl -> decl.qualifiedName == ITEM || decl.allAncestors.any { it.qualifiedName == ITEM } }
            if (!targetsItem) continue
            for (method in type.methods) {
                val inject = method.getAnnotationByName("Inject").orElse(null) ?: continue
                if (!Regex("""method\s*=\s*\{?\s*"use\b""").containsMatchIn(inject.toString())) continue
                val cir = method.parameters.firstOrNull { param ->
                    val t = param.type as? com.github.javaparser.ast.type.ClassOrInterfaceType ?: return@firstOrNull false
                    t.nameAsString == "CallbackInfoReturnable" &&
                        t.typeArguments.orElse(null)?.firstOrNull()?.let { arg ->
                            arg is com.github.javaparser.ast.type.ClassOrInterfaceType && arg.nameAsString == "InteractionResultHolder"
                        } == true
                } ?: continue
                val holderType = (cir.type as com.github.javaparser.ast.type.ClassOrInterfaceType).typeArguments.get()[0]
                replaced += holderType
                val resultNode = StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.InteractionResult")
                actions += { check(holderType.replace(resultNode)) { "Mixin Item#use CallbackInfoReturnable lost its holder type: $holderType" } }
                val paramName = cir.nameAsString
                for (call in method.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != "setReturnValue" || call.arguments.size != 1) continue
                    if (call.scope.orElse(null)?.toString() != paramName) continue
                    val value = call.getArgument(0) as? MethodCallExpr ?: continue
                    val scopeName = (value.scope.orElse(null) as? NameExpr)?.nameAsString
                        ?: (value.scope.orElse(null) as? FieldAccessExpr)?.toString()
                    if (scopeName != "InteractionResultHolder" && scopeName != "net.minecraft.world.InteractionResultHolder") continue
                    val name = value.nameAsString
                    val arity = if (name == "sidedSuccess") 2 else 1
                    if (name !in setOf("pass", "fail", "consume", "success", "sidedSuccess") || value.arguments.size != arity) continue
                    replaced += value
                    when (name) {
                        "pass" -> actions += { check(value.replace(StaticJavaParser.parseExpression("net.minecraft.world.InteractionResult.PASS"))) { "Mixin setReturnValue lost its holder factory: $value" } }
                        "fail" -> actions += { check(value.replace(StaticJavaParser.parseExpression("net.minecraft.world.InteractionResult.FAIL"))) { "Mixin setReturnValue lost its holder factory: $value" } }
                        "consume" -> actions += {
                            val replacement = MethodCallExpr(StaticJavaParser.parseExpression("net.minecraft.world.InteractionResult.CONSUME"), "heldItemTransformedTo")
                                .addArgument(value.getArgument(0).clone())
                            check(value.replace(replacement)) { "Mixin setReturnValue lost its holder factory: $value" }
                        }
                        "success" -> {
                            val success = sides.success(value)
                            actions += {
                                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(success), "heldItemTransformedTo")
                                    .addArgument(value.getArgument(0).clone())
                                check(value.replace(replacement)) { "Mixin setReturnValue lost its holder factory: $value" }
                            }
                        }
                        "sidedSuccess" -> {
                            val sided = sides.sided(value, value.getArgument(1))
                            actions += {
                                val replacement = MethodCallExpr(sided(value.getArgument(1)), "heldItemTransformedTo")
                                    .addArgument(value.getArgument(0).clone())
                                check(value.replace(replacement)) { "Mixin setReturnValue lost its holder factory: $value" }
                            }
                        }
                    }
                }
            }
        }
        return actions
    }

    /** A local PASS/FAIL holder only returned by this method. Keep its creation where it captures the stack. */
    private fun returnedHolderLocal(read: NameExpr, method: MethodDeclaration): Pair<VariableDeclarator, ObjectCreationExpr>? {
        val variable = when (val declaration = runCatching { read.resolve().toAst().orElse(null) }.getOrNull()) {
            is VariableDeclarator -> declaration
            is VariableDeclarationExpr -> declaration.variables.singleOrNull()
            else -> null
        } ?: return null
        val declaration = variable.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
        if (declaration.variables.size != 1 || declaration.parentNode.orElse(null) !is ExpressionStmt ||
            variable.findAncestor(MethodDeclaration::class.java).orElse(null) !== method ||
            runCatching { read.calculateResolvedType().describe() }.getOrNull() != HOLDER_STACK) return null
        val initializer = variable.initializer.orElse(null) as? ObjectCreationExpr ?: return null
        if (holderConstant(initializer) !in setOf("PASS", "FAIL")) return null
        val escapes = method.findAll(NameExpr::class.java).filter { it.nameAsString == variable.nameAsString }.any { use ->
            val result = generateSequence<Expression>(use) { value ->
                when (val parent = value.parentNode.orElse(null)) {
                    is EnclosedExpr -> parent.takeIf { it.inner === value }
                    is ConditionalExpr -> parent.takeIf { it.thenExpr === value || it.elseExpr === value }
                    else -> null
                }
            }.last()
            val ret = result.parentNode.orElse(null) as? ReturnStmt
            ret == null || ret.expression.orElse(null) !== result ||
                ret.findAncestor(MethodDeclaration::class.java).orElse(null) !== method ||
                ret.findAncestor(LambdaExpr::class.java).map { method.isAncestorOf(it) }.orElse(false)
        }
        return if (escapes) null else variable to initializer
    }

    private fun isArrowNock(call: MethodCallExpr): Boolean =
        call.nameAsString == "onArrowNock" && call.arguments.size == 5 &&
            runCatching { call.resolve() }.getOrNull()?.let {
                it.isStatic && it.declaringType().qualifiedName == "net.neoforged.neoforge.event.EventHooks"
            } == true

    private fun returnedDirectResultLocal(read: NameExpr, method: MethodDeclaration): VariableDeclarator? {
        val variable = when (val declaration = runCatching { read.resolve().toAst().orElse(null) }.getOrNull()) {
            is VariableDeclarator -> declaration
            is VariableDeclarationExpr -> declaration.variables.singleOrNull()
            else -> null
        } ?: return null
        val declaration = variable.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
        if (declaration.variables.size != 1 || declaration.parentNode.orElse(null) !is ExpressionStmt ||
            variable.findAncestor(MethodDeclaration::class.java).orElse(null) !== method ||
            runCatching { read.calculateResolvedType().describe() }.getOrNull() != HOLDER_STACK) return null
        val initializer = variable.initializer.orElse(null) as? MethodCallExpr ?: return null
        if (!isArrowNock(initializer)) return null
        val reassigned = method.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any {
            (it.target as? NameExpr)?.nameAsString == variable.nameAsString
        } || method.findAll(com.github.javaparser.ast.expr.UnaryExpr::class.java).any {
            (it.expression as? NameExpr)?.nameAsString == variable.nameAsString
        }
        if (reassigned) return null
        val escapes = method.findAll(NameExpr::class.java).filter { it.nameAsString == variable.nameAsString }.any { use ->
            if (use.findAncestor(LambdaExpr::class.java).map { method.isAncestorOf(it) }.orElse(false)) return@any true
            val directParent = use.parentNode.orElse(null)
            if (directParent is BinaryExpr &&
                directParent.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS) &&
                ((directParent.left === use && directParent.right is com.github.javaparser.ast.expr.NullLiteralExpr) ||
                    (directParent.right === use && directParent.left is com.github.javaparser.ast.expr.NullLiteralExpr))) {
                return@any false
            }
            val result = generateSequence<Expression>(use) { value ->
                when (val parent = value.parentNode.orElse(null)) {
                    is EnclosedExpr -> parent.takeIf { it.inner === value }
                    is ConditionalExpr -> parent.takeIf { it.thenExpr === value || it.elseExpr === value }
                    else -> null
                }
            }.last()
            val ret = result.parentNode.orElse(null) as? ReturnStmt
            ret == null || ret.expression.orElse(null) !== result ||
                ret.findAncestor(MethodDeclaration::class.java).orElse(null) !== method
        }
        return if (escapes) null else variable
    }

    /**
     * The InteractionResult constant of `new InteractionResultHolder<>(InteractionResult.X, value)` when X is SUCCESS,
     * CONSUME, PASS or FAIL (the four 1.21.1 factories); null for any other shape or constant.
     */
    private fun arguments(call: Expression) =
        (call as? com.github.javaparser.ast.nodeTypes.NodeWithArguments<*>)?.arguments ?: error("Holder factory has no arguments: $call")

    /** `new InteractionResultHolder<>(result, value)`: no outer instance, no class body, the holder's two operands. */
    private fun plainHolder(creation: ObjectCreationExpr): Boolean =
        !creation.scope.isPresent && !creation.anonymousClassBody.isPresent && creation.arguments.size == 2 &&
            runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() == HOLDER

    private fun holderConstant(creation: ObjectCreationExpr): String? {
        if (!plainHolder(creation)) return null
        val result = creation.getArgument(0)
        val constant = runCatching { when (result) { is FieldAccessExpr -> result.resolve(); is NameExpr -> result.resolve(); else -> null } }.getOrNull() ?: return null
        // The source names the 1.21.1 enum constant; the 26.1.2 solver binds the same name to InteractionResult's static field.
        val owner = runCatching { if (constant.isEnumConstant) constant.asEnumConstant().type.describe()
            else if (constant.isField && constant.asField().isStatic) constant.asField().declaringType().qualifiedName else null }.getOrNull()
        if (owner != "net.minecraft.world.InteractionResult") return null
        return constant.name.takeIf { it in setOf("SUCCESS", "CONSUME", "PASS", "FAIL") }
    }

    /** The 1.21.1 tooltip parameters (ItemStack, Item.TooltipContext, List<Component>, TooltipFlag) of Item and Block. */
    val TOOLTIP = listOf("net.minecraft.world.item.ItemStack", "net.minecraft.world.item.Item.TooltipContext",
        "java.util.List<net.minecraft.network.chat.Component>", "net.minecraft.world.item.TooltipFlag")

    /**
     * A 1.21.1 tooltip method's append-only `List<Component>` output (third parameter) becomes the 26.1.2
     * `Consumer<Component>` (`add` is `accept`, `addAll(c)` is `c.forEach(consumer)`, both in list order) and a
     * `TooltipDisplay` parameter is inserted before it, as in 26.1.2 Item#appendHoverText(ItemStack, TooltipContext,
     * TooltipDisplay, Consumer<Component>, TooltipFlag) (Item.java:342). Every `super.appendHoverText` call passing the
     * output on is planned by [superCall] (with the display parameter's name). Catnip LangBuilder's direct append
     * selects its 26.1.2 Consumer overload, which emits the same component at the same position. Reads and unproven
     * calls passing the output on fail closed.
     */
    fun tooltipOutput(method: MethodDeclaration, types: TypeSolver, appenders: Neo2612TooltipAppenders,
                      superCall: (MethodCallExpr, String) -> List<() -> Unit>): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val output = method.getParameter(2)
        val outputName = output.nameAsString
        val display = unique(method, "modporterTooltipDisplay")
        val usages = method.findAll(NameExpr::class.java).filter { it.nameAsString == outputName }
        require(method.findAll(Parameter::class.java).none { it !== output && it.nameAsString == outputName }) { "Tooltip output parameter is shadowed" }
        require(method.findAll(VariableDeclarator::class.java).none { it.nameAsString == outputName }) { "Tooltip output parameter is shadowed" }
        val supers = method.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null) is SuperExpr && it.nameAsString == "appendHoverText" }
        for (call in supers) require(call.arguments.size == 4 && (call.getArgument(2) as? NameExpr)?.nameAsString == outputName) {
            "Tooltip super call does not pass the tooltip output on unchanged: $call"
        }
        for (mref in method.findAll(MethodReferenceExpr::class.java)) {
            if (mref.identifier == "add" && (mref.scope as? com.github.javaparser.ast.expr.TypeExpr)?.type?.asString() == outputName) {
                actions += { mref.replace(NameExpr(outputName)) }
            }
        }
        for (use in usages) {
            val mref = use.parentNode.orElse(null) as? MethodReferenceExpr
            if (mref != null && mref.scope === use && mref.identifier == "add") {
                actions += { mref.replace(NameExpr(outputName)) }
                continue
            }
            val call = use.parentNode.orElse(null) as? MethodCallExpr
                ?: throw IllegalArgumentException("Tooltip output is read or escapes its append-only contract: $use")
            if (call.scope.orElse(null) === use && call.nameAsString in setOf("add", "addAll") && call.arguments.size == 1 && call.parentNode.orElse(null) is ExpressionStmt) {
                // The receiver is the output parameter itself: with one argument, `add`/`addAll` on its declared List or
                // Collection type can only be List#add(E) / #addAll(Collection). Resolving the call also types its argument,
                // which JavaParser cannot do for some conditional string concatenations (a null operand type).
                val owner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
                    ?: runCatching { output.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                require(owner in setOf("java.util.List", "java.util.Collection")) {
                    "Tooltip output append is not a List/Collection append: $call"
                }
                actions += {
                    if (call.nameAsString == "add") call.setName("accept")
                    else call.replace(MethodCallExpr(call.getArgument(0).clone(), "forEach").addArgument(NameExpr(outputName)))
                }
            } else if (supers.any { it === call } && call.getArgument(2) === use) {
                actions += superCall(call, display)
            } else if (!catnipAppend(call, use, types)) {
                actions += appenders.plan(call, use)
                    ?: throw IllegalArgumentException("Tooltip output reads existing lines or needs interprocedural consumer transport: $call")
            }
        }
        actions += {
            output.setType("java.util.function.Consumer<net.minecraft.network.chat.Component>")
            method.parameters.add(2, Parameter(StaticJavaParser.parseType("net.minecraft.world.item.component.TooltipDisplay"), display))
        }
        return actions
    }

    fun catnipAppend(call: MethodCallExpr, output: NameExpr, types: TypeSolver): Boolean {
        if (call.nameAsString != "addTo" || call.arguments.singleOrNull() !== output ||
            call.parentNode.orElse(null) !is ExpressionStmt) return false
        val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return false
        return method.declaringType().qualifiedName == "net.createmod.catnip.lang.LangBuilder" && !method.isStatic &&
            method.returnType.isVoid && method.getParam(0).type.describe() == "java.util.List<? super net.minecraft.network.chat.MutableComponent>"
    }

    private fun unique(method: MethodDeclaration, base: String): String {
        val names = method.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() + method.parameters.map { it.nameAsString }
        var candidate = base
        var index = 0
        while (candidate in names) candidate = base + ++index
        return candidate
    }
}

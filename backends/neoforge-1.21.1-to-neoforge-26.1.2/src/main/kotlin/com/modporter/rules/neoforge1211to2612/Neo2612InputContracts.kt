package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.AnnotationDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap
import java.util.Properties
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/** Preserve the source window object when the native key API stops accepting its handle. */
internal object Neo2612InputContracts {
    private const val WINDOW = "com.mojang.blaze3d.platform.Window"
    private const val SCREEN = "net.minecraft.client.gui.screens.Screen"
    private const val MINECRAFT = "net.minecraft.client.Minecraft"
    private const val OPTIONS = "net.minecraft.client.Options"
    private const val CLIENT = "net.minecraft.client.Minecraft.getInstance()"
    private val MODIFIER_QUERIES = setOf("hasControlDown", "hasAltDown")

    private data class CachedClientField(
        val ownerFqn: String,
        val field: FieldDeclaration,
        val variable: VariableDeclarator,
        val unit: CompilationUnit,
        val isStatic: Boolean,
        val liveExpression: String,
        val safeInitializer: String?,
        val kind: Int, // 0 = Minecraft, 1 = Options, 2 = Options.<member>
        val ctorAssigns: List<AssignExpr> = emptyList(),
        val ctorAssignStmts: List<ExpressionStmt> = emptyList()
    )

    /**
     * In 1.21.1, {@code Minecraft.<init>} assigned {@code Minecraft.instance} and {@code this.options} before
     * mod classes loaded or {@code RegisterKeyMappingsEvent} fired. In 26.1.2, FML constructs mods before
     * {@code Minecraft.<init>} runs and {@code Options.<init>} dispatches {@code RegisterKeyMappingsEvent} before
     * {@code Minecraft.options} is assigned, so static or instance fields caching {@code Minecraft.getInstance()}
     * or {@code mc.options} (inline or unconditionally assigned in every non-delegating constructor) capture
     * {@code null} (or throw NPE) during mod construction.
     *
     * Rewrites reads of immutable static fields and self-referenced immutable instance fields caching
     * {@code Minecraft.getInstance()}, {@code mc.options}, or {@code mc.options.<field>} to evaluate live through
     * {@code Minecraft.getInstance()}, removing private caches (and their constructor assignments) and null-guarding
     * non-private cache initializers/assignments.
     */
    fun planClientSingletonCaches(units: List<CompilationUnit>, types: TypeSolver): Map<CompilationUnit, List<() -> Unit>> {
        val discovered = linkedMapOf<Pair<String, String>, CachedClientField>()
        fun unwrap(expr: Expression): Expression = if (expr is EnclosedExpr) unwrap(expr.inner) else expr
        fun isMinecraftGetInstance(expr: Expression): Boolean {
            val call = unwrap(expr) as? MethodCallExpr ?: return false
            if (call.nameAsString != "getInstance" || call.arguments.isNotEmpty()) return false
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return false
            return resolved.isStatic && resolved.declaringType().qualifiedName == MINECRAFT
        }
        fun enclosingAssign(node: Node): AssignExpr? {
            var cur = node
            var parent = cur.parentNode.orElse(null)
            while (parent is EnclosedExpr) {
                cur = parent
                parent = cur.parentNode.orElse(null)
            }
            return if (parent is AssignExpr && parent.target === cur) parent else null
        }
        fun isFieldWrite(node: Node): Boolean {
            var cur = node
            var parent = cur.parentNode.orElse(null)
            while (parent is EnclosedExpr) {
                cur = parent
                parent = cur.parentNode.orElse(null)
            }
            return when (val p = parent) {
                is AssignExpr -> p.target === cur
                is UnaryExpr -> p.expression === cur && p.operator.name.contains("CREMENT")
                else -> false
            }
        }
        fun resolvesToField(expr: Expression): Pair<String, String>? {
            val resolved = when (expr) {
                is NameExpr -> runCatching { expr.resolve() }.getOrNull()
                is FieldAccessExpr -> runCatching { expr.resolve() }.getOrNull()
                else -> null
            } ?: return null
            if (!resolved.isField) return null
            val field = resolved.asField()
            return field.declaringType().qualifiedName to field.name
        }
        fun isSelfFieldRef(expr: Expression): Boolean = when (expr) {
            is NameExpr -> true
            is FieldAccessExpr -> {
                val scope = unwrap(expr.scope)
                scope is ThisExpr || scope is SuperExpr
            }
            else -> false
        }
        fun isCtorTargetRef(expr: Expression, typeName: String, ownerFqn: String, fieldName: String): Boolean {
            val u = unwrap(expr)
            val shapeMatches = (u is NameExpr && u.nameAsString == fieldName) ||
                (u is FieldAccessExpr && u.nameAsString == fieldName &&
                    unwrap(u.scope).let { it is ThisExpr && (it.typeName.isEmpty || it.typeName.get().identifier == typeName) })
            return shapeMatches && resolvesToField(u) == (ownerFqn to fieldName)
        }
        fun containsEarlyReturn(node: Node): Boolean = when (node) {
            is ReturnStmt -> true
            is LambdaExpr, is ClassOrInterfaceDeclaration, is MethodDeclaration,
            is ConstructorDeclaration, is EnumDeclaration -> false
            is ObjectCreationExpr ->
                node.arguments.any { containsEarlyReturn(it) } ||
                    node.scope.map { containsEarlyReturn(it) }.orElse(false)
            else -> node.childNodes.any { containsEarlyReturn(it) }
        }
        fun containsFieldRef(node: Node, ownerFqn: String, fieldName: String): Boolean {
            val target = ownerFqn to fieldName
            if (node.findAll(NameExpr::class.java).any { it.nameAsString == fieldName && resolvesToField(it) == target }) return true
            return node.findAll(FieldAccessExpr::class.java).any { it.nameAsString == fieldName && resolvesToField(it) == target }
        }
        fun identitySetOf(assigns: List<AssignExpr>): Set<AssignExpr> =
            java.util.Collections.newSetFromMap(IdentityHashMap<AssignExpr, Boolean>()).apply { addAll(assigns) }
        fun isMutable(
            type: TypeDeclaration<*>,
            field: FieldDeclaration,
            ownerFqn: String,
            fieldName: String,
            allowedAssigns: Set<AssignExpr> = emptySet()
        ): Boolean {
            if (field.isFinal && allowedAssigns.isEmpty()) return false
            val searchUnits = if (field.isPrivate) listOfNotNull(type.findCompilationUnit().orElse(null)) else units
            val target = ownerFqn to fieldName
            for (u in searchUnits) {
                for (ref in u.findAll(NameExpr::class.java).filter { it.nameAsString == fieldName } +
                    u.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == fieldName }) {
                    if (isFieldWrite(ref) && resolvesToField(ref) == target) {
                        val assign = enclosingAssign(ref)
                        if (assign == null || assign !in allowedAssigns) return true
                    }
                }
            }
            return false
        }
        fun hasNonSelfRead(
            unit: CompilationUnit,
            ownerFqn: String,
            fieldName: String,
            allowedAssigns: Set<AssignExpr>
        ): Boolean {
            val target = ownerFqn to fieldName
            for (ref in unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == fieldName }) {
                if (resolvesToField(ref) != target) continue
                if (isFieldWrite(ref) && enclosingAssign(ref) in allowedAssigns) continue
                if (!isSelfFieldRef(ref)) return true
            }
            return false
        }
        fun classifyInit(
            initExpr: Expression,
            declaredType: String,
            ownerFqn: String,
            fieldIsStatic: Boolean,
            isInlineInit: Boolean
        ): Triple<String, String?, Int>? {
            fun cachedMatch(expr: Expression, requiredKind: Int): Boolean {
                val u = unwrap(expr)
                val entry = resolvesToField(u)?.let { discovered[it] } ?: return false
                if (entry.kind != requiredKind) return false
                if (isInlineInit && entry.ctorAssigns.isNotEmpty()) return false
                return entry.isStatic || (!fieldIsStatic && entry.ownerFqn == ownerFqn && isSelfFieldRef(u))
            }
            val init = unwrap(initExpr)
            return when {
                declaredType == MINECRAFT && isMinecraftGetInstance(init) ->
                    Triple(CLIENT, null, 0)
                declaredType == OPTIONS && init is FieldAccessExpr && init.nameAsString == "options" -> {
                    val scope = unwrap(init.scope)
                    if (isMinecraftGetInstance(scope) || cachedMatch(scope, 0)) {
                        Triple("$CLIENT.options", "($CLIENT != null ? $CLIENT.options : null)", 1)
                    } else null
                }
                init is FieldAccessExpr -> {
                    val resolvedField = runCatching { init.resolve() }.getOrNull()?.takeIf { it.isField }?.asField()
                        ?: return null
                    if (resolvedField.declaringType().qualifiedName != OPTIONS) return null
                    val scope = unwrap(init.scope)
                    val fromOptions = (scope is FieldAccessExpr && scope.nameAsString == "options" &&
                        (isMinecraftGetInstance(unwrap(scope.scope)) || cachedMatch(scope.scope, 0))) ||
                        cachedMatch(scope, 1)
                    if (fromOptions) {
                        val member = init.nameAsString
                        Triple(
                            "$CLIENT.options.$member",
                            "($CLIENT != null && $CLIENT.options != null ? $CLIENT.options.$member : null)",
                            2
                        )
                    } else null
                }
                else -> null
            }
        }

        val candidates = mutableListOf<Triple<CompilationUnit, TypeDeclaration<*>, FieldDeclaration>>()
        for (unit in units) {
            if (Neo2612EntityRendering.isMixinUnit(unit)) continue
            val text = unit.toString()
            if (!text.contains("Minecraft") && !text.contains("Options")) continue
            for (type in unit.findAll(TypeDeclaration::class.java)) {
                if (type is ClassOrInterfaceDeclaration && type.isInterface) continue
                if (type is AnnotationDeclaration) continue
                for (field in type.fields) {
                    if (field.variables.size != 1) continue
                    val hasInit = field.variables[0].initializer.isPresent
                    if (field.isStatic) {
                        if (!hasInit) continue
                    } else {
                        if (!field.isPrivate && !field.isFinal) continue
                        if (!hasInit && type.constructors.isEmpty()) continue
                    }
                    candidates += Triple(unit, type, field)
                }
            }
        }
        if (candidates.isEmpty()) return emptyMap()

        repeat(3) {
            var changed = false
            for ((unit, type, field) in candidates) {
                val ownerFqn = type.fullyQualifiedName.orElse(null) ?: continue
                val variable = field.variables[0]
                val fieldName = variable.nameAsString
                val key = ownerFqn to fieldName
                if (key in discovered) continue
                val declaredType = runCatching { variable.type.resolve().describe() }.getOrNull() ?: continue
                if (variable.initializer.isPresent) {
                    if (isMutable(type, field, ownerFqn, fieldName)) continue
                    if (!field.isStatic && field.isPrivate && hasNonSelfRead(unit, ownerFqn, fieldName, emptySet())) continue
                    val classified = classifyInit(
                        variable.initializer.get(),
                        declaredType,
                        ownerFqn,
                        field.isStatic,
                        isInlineInit = true
                    ) ?: continue
                    discovered[key] = CachedClientField(
                        ownerFqn, field, variable, unit, field.isStatic,
                        classified.first, classified.second, classified.third
                    )
                    changed = true
                } else if (!field.isStatic) {
                    val nonDelegating = type.constructors.filter { ctor ->
                        val first = ctor.body.statements.firstOrNull()
                        !(first is ExplicitConstructorInvocationStmt && first.isThis)
                    }
                    if (nonDelegating.isEmpty()) continue
                    val matchedAssigns = mutableListOf<AssignExpr>()
                    val matchedStmts = mutableListOf<ExpressionStmt>()
                    var commonClassification: Triple<String, String?, Int>? = null
                    var allValid = true
                    for (ctor in nonDelegating) {
                        val bodyStmts = ctor.body.statements
                        val hits = bodyStmts.withIndex().mapNotNull { (idx, stmt) ->
                            val exprStmt = stmt as? ExpressionStmt ?: return@mapNotNull null
                            val assign = exprStmt.expression as? AssignExpr ?: return@mapNotNull null
                            if (assign.operator != AssignExpr.Operator.ASSIGN) return@mapNotNull null
                            if (!isCtorTargetRef(assign.target, type.nameAsString, ownerFqn, fieldName)) return@mapNotNull null
                            Triple(idx, exprStmt, assign)
                        }
                        if (hits.size != 1) {
                            allValid = false
                            break
                        }
                        val (idx, exprStmt, assign) = hits[0]
                        if ((0 until idx).any { i ->
                                containsEarlyReturn(bodyStmts[i]) || containsFieldRef(bodyStmts[i], ownerFqn, fieldName)
                            }) {
                            allValid = false
                            break
                        }
                        val classified = classifyInit(
                            assign.value,
                            declaredType,
                            ownerFqn,
                            fieldIsStatic = false,
                            isInlineInit = false
                        )
                        if (classified == null) {
                            allValid = false
                            break
                        }
                        if (commonClassification == null) {
                            commonClassification = classified
                        } else if (commonClassification != classified) {
                            allValid = false
                            break
                        }
                        matchedAssigns += assign
                        matchedStmts += exprStmt
                    }
                    if (!allValid || commonClassification == null) continue
                    val allowedAssigns = identitySetOf(matchedAssigns)
                    if (isMutable(type, field, ownerFqn, fieldName, allowedAssigns)) continue
                    if (field.isPrivate && hasNonSelfRead(unit, ownerFqn, fieldName, allowedAssigns)) continue
                    discovered[key] = CachedClientField(
                        ownerFqn, field, variable, unit, false,
                        commonClassification.first, commonClassification.second, commonClassification.third,
                        matchedAssigns, matchedStmts
                    )
                    changed = true
                }
            }
            if (!changed) return@repeat
        }
        if (discovered.isEmpty()) return emptyMap()

        val removedNodes = java.util.Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
        val ownerFields = java.util.Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
        val ownerAssigns = java.util.Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
        for (entry in discovered.values) {
            ownerFields += entry.field
            ownerAssigns.addAll(entry.ctorAssigns)
            if (entry.field.isPrivate) {
                removedNodes += entry.field
                removedNodes.addAll(entry.ctorAssignStmts)
            }
        }
        fun insideAny(node: Node, set: Set<Node>): Boolean =
            generateSequence(node) { it.parentNode.orElse(null) }.any { it in set }

        val plans = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
        val targetNames = discovered.keys.map { it.second }.toSet()
        for (unit in units) {
            val refs = (unit.findAll(NameExpr::class.java).filter { it.nameAsString in targetNames } +
                unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString in targetNames })
                .filter { !isFieldWrite(it) && !insideAny(it, removedNodes) && !insideAny(it, ownerFields) && !insideAny(it, ownerAssigns) }
            for (ref in refs) {
                val key = resolvesToField(ref) ?: continue
                val cached = discovered[key] ?: continue
                if (cached.field.isPrivate && ref.findCompilationUnit().orElse(null) !== cached.unit) continue
                if (!cached.isStatic && !isSelfFieldRef(ref)) continue
                plans.getOrPut(unit) { mutableListOf() } += {
                    ref.replace(StaticJavaParser.parseExpression(cached.liveExpression))
                }
            }
        }
        for (cached in discovered.values) {
            plans.getOrPut(cached.unit) { mutableListOf() } += {
                if (cached.field.isPrivate) {
                    cached.field.remove()
                    cached.ctorAssignStmts.forEach { it.remove() }
                } else if (cached.safeInitializer != null) {
                    if (cached.ctorAssigns.isEmpty()) {
                        cached.variable.setInitializer(StaticJavaParser.parseExpression(cached.safeInitializer))
                    } else {
                        cached.ctorAssigns.forEach {
                            it.setValue(StaticJavaParser.parseExpression(cached.safeInitializer))
                        }
                    }
                }
            }
        }
        return plans
    }

    fun englishLangPath(project: Path): Path? {
        val modId = Neo2612ModMetadata.modIdOrNull(project) ?: return null
        return project.resolve("src/generated/resources/assets/$modId/lang/en_us.json")
            .takeIf { Files.isRegularFile(it) }
    }

    fun planKeyCategories(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val modId = Neo2612ModMetadata.modIdOrNull(project) ?: return emptyList()
        val owner = unit.types.singleOrNull() ?: return emptyList()
        val register = owner.getMethodsByName("register").singleOrNull() ?: return emptyList()
        if (register.parameters.size != 1) return emptyList()
        val eventType = runCatching { register.getParameter(0).type.resolve().describe() }.getOrNull()
        if (eventType != null && eventType != "net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent") return emptyList()
        val constructor = register.findAll(ObjectCreationExpr::class.java).singleOrNull {
            it.type.nameAsString == "KeyMapping" && it.arguments.size == 3
        } ?: return emptyList()
        val eventName = register.getParameter(0).nameAsString
        val categoryExpr = constructor.getArgument(2).clone()
        val categoryKey = "key.category.$modId.controls"
        val active = owner.getMethodsByName("doesModifierAndCodeMatch").singleOrNull()
            ?.findAll(MethodCallExpr::class.java)
            ?.singleOrNull {
                it.nameAsString == "getActiveModifier" && it.scope.orElse(null)?.toString() == "KeyModifier" && it.arguments.isEmpty()
            }
        val lang = owner.getMethodsByName("provideLang").singleOrNull()?.takeIf { it.parameters.size == 1 }
        return listOf({
            val body = register.body.orElseThrow()
            body.addStatement(0, StaticJavaParser.parseStatement(
                """net.minecraft.client.KeyMapping.Category category = new net.minecraft.client.KeyMapping.Category(net.minecraft.resources.Identifier.fromNamespaceAndPath("$modId", "controls"));"""))
            body.addStatement(1, StaticJavaParser.parseStatement("$eventName.registerCategory(category);"))
            constructor.setArgument(2, NameExpr("category"))
            active?.let {
                check(it.replace(StaticJavaParser.parseExpression(
                    "KeyModifier.getActiveModifiers().stream().findFirst().orElse(KeyModifier.NONE)")))
            }
            lang?.let { provideLang ->
                val consumerName = provideLang.getParameter(0).nameAsString
                provideLang.body.orElseThrow().addStatement(0, StaticJavaParser.parseStatement(
                    """$consumerName.accept("$categoryKey", $categoryExpr);"""))
            }
        })
    }

    fun categoryLanguage(project: Path, before: String): String {
        val modId = requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) {
            "Key category language update needs a literal mod_id or neoforge.mods.toml modId"
        }
        val displayName = displayName(project, modId)
        val key = "key.category.$modId.controls"
        val existing = Json.parseToJsonElement(before).jsonObject[key]
        if (existing != null) {
            require(existing == JsonPrimitive(displayName)) { "Key category $key already has a different English label" }
            return before
        }
        val firstProperty = before.indexOf('"')
        require(firstProperty >= 0) { "Generated English language file has no entries" }
        val lineEnding = if ("\r\n" in before) "\r\n" else "\n"
        return before.substring(0, firstProperty) + "${JsonPrimitive(key)}: ${JsonPrimitive(displayName)},$lineEnding  " +
            before.substring(firstProperty)
    }

    private fun displayName(project: Path, modId: String): String {
        val toml = project.resolve("src/main/resources/META-INF/neoforge.mods.toml")
        if (toml.isRegularFile()) {
            val raw = Regex("""(?m)^\s*displayName\s*=\s*"([^"]+)"""").find(toml.readText())?.groupValues?.get(1)
            if (raw != null && !raw.contains("\${")) return raw
        }
        var directory: Path? = project.toAbsolutePath().normalize()
        while (directory != null) {
            val propsFile = directory.resolve("gradle.properties")
            if (propsFile.isRegularFile()) {
                val props = Properties().apply { propsFile.toFile().inputStream().use { load(it) } }
                val name = props.getProperty("mod_name")?.trim()
                if (!name.isNullOrEmpty()) return name
            }
            if (listOf("settings.gradle", "settings.gradle.kts").any { directory!!.resolve(it).isRegularFile() }) break
            directory = directory.parent
        }
        return modId.replaceFirstChar { it.uppercaseChar() }
    }

    private fun windowHandle(expression: Expression): MethodCallExpr? = (expression as? MethodCallExpr)?.takeIf { handle ->
        handle.nameAsString == "getWindow" && handle.arguments.isEmpty() && handle.scope.isPresent &&
            handle.resolve().declaringType().qualifiedName == WINDOW
    }

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        // A handle held in a local keeps its single source evaluation: the window object is
        // captured once in a fresh local declared right before it, and key queries use that.
        val captured = IdentityHashMap<VariableDeclarator, String>()
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "isKeyDown" && it.arguments.size == 2 }) {
            if (call.resolve().declaringType().qualifiedName != "com.mojang.blaze3d.platform.InputConstants") continue
            val argument = call.getArgument(0)
            val direct = windowHandle(argument)
            if (direct != null) {
                val window = direct.scope.orElseThrow()
                actions += { call.setArgument(0, window.clone()) }
                continue
            }
            if (argument is MethodCallExpr) throw IllegalArgumentException("Key query uses a computed native handle without its window contract: $call")
            val variable = (argument as? NameExpr)?.let { name -> runCatching { name.resolve().toAst().orElse(null) }.getOrNull() }?.let { node ->
                (node as? VariableDeclarationExpr)?.variables?.singleOrNull { it.nameAsString == argument.nameAsString } ?: node as? VariableDeclarator
            } ?: throw IllegalArgumentException("Key query needs a source-bound window object: $call")
            val declaration = variable.parentNode.orElse(null) as? VariableDeclarationExpr
            val statement = declaration?.parentNode?.orElse(null) as? ExpressionStmt
            val block = statement?.parentNode?.orElse(null) as? BlockStmt
            val handle = variable.initializer.orElse(null)?.let(::windowHandle)
            val scope = generateSequence(block as Node?) { it.parentNode.orElse(null) }.firstOrNull { it is com.github.javaparser.ast.body.CallableDeclaration<*> || it is com.github.javaparser.ast.expr.LambdaExpr }
            require(handle != null && declaration?.variables?.size == 1 && block != null && scope != null &&
                scope.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == variable.nameAsString } &&
                scope.findAll(UnaryExpr::class.java).none { (it.expression as? NameExpr)?.nameAsString == variable.nameAsString }) {
                "Key query needs a source-bound window object: $call"
            }
            val local = captured.getOrPut(variable) {
                val names = scope!!.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() +
                    scope.findAll(VariableDeclarator::class.java).map { it.nameAsString }
                var fresh = "modporterWindow"
                while (fresh in names) fresh += "_"
                val windowExpression = handle!!.scope.orElseThrow()
                actions += {
                    block!!.statements.addBefore(StaticJavaParser.parseStatement("$WINDOW $fresh = ${windowExpression};"), statement)
                    handle.setScope(NameExpr(fresh))
                }
                fresh
            }
            actions += { call.setArgument(0, NameExpr(local)) }
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.arguments.isEmpty() && it.nameAsString in MODIFIER_QUERIES }) {
            val resolved = try {
                Neo2612Resolution.method(call, types)
            } catch (failure: RuntimeException) {
                if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(SCREEN), types)) continue
                throw failure
            }
            if (!resolved.isStatic || resolved.declaringType().qualifiedName != SCREEN) continue
            call.scope.ifPresent { qualifier ->
                val name = qualifier.toString()
                require(name in setOf("Screen", SCREEN) &&
                    !JavaParserFactory.getContext(qualifier, types).solveSymbol(name.substringBefore('.')).isSolved) {
                    "Legacy screen modifier query has an evaluated receiver: $call"
                }
            }
            val target = if (call.nameAsString == "hasControlDown") {
                // 1.21.1 checked Command on macOS. Minecraft#hasControlDown in 26.1.2 checks literal Ctrl.
                val glfw = "org.lwjgl.glfw.GLFW"
                val input = "com.mojang.blaze3d.platform.InputConstants"
                "net.minecraft.client.input.InputQuirks.REPLACE_CTRL_KEY_WITH_CMD_KEY ? " +
                    "$input.isKeyDown($CLIENT.getWindow(), $glfw.GLFW_KEY_LEFT_SUPER) || " +
                    "$input.isKeyDown($CLIENT.getWindow(), $glfw.GLFW_KEY_RIGHT_SUPER) : $CLIENT.hasControlDown()"
            } else "$CLIENT.hasAltDown()"
            val replacement = EnclosedExpr(StaticJavaParser.parseExpression(target))
            actions += { check(call.replace(replacement)) { "Screen modifier query left its source expression: $call" } }
        }
        for (imported in unit.imports.filter {
            it.isStatic && !it.isAsterisk && it.nameAsString.substringBeforeLast('.') == SCREEN &&
                it.nameAsString.substringAfterLast('.') in MODIFIER_QUERIES
        }) {
            actions += { imported.remove() }
        }
        return actions
    }
}

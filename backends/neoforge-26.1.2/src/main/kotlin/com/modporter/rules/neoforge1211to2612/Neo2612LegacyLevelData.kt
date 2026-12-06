package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.declarations.ResolvedValueDeclaration
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Project level data over the overworld's data: a 1.21.1 class `extends DerivedLevelData` that a project installs on its levels
 * through accessor mixins of `Level#levelData` and `ServerLevel#serverLevelData` (round 14 task 3; the Aether's AetherLevelData
 * shape). Evidence is the NeoForge-patched sources of both versions.
 *
 * - 1.21.1 `Level#getGameRules()` read the level data's rules (Level.java:982-983). The proven data class returns, from its
 *   `getGameRules()` override, a blacklist wrapper over the world rules (a project `GameRules` subclass whose `getBoolean` is
 *   `!blacklist.contains(key) && getRule(key).get()` and whose `getRule` delegates), so in a level holding it doWeatherCycle read
 *   false at ServerLevel.java:353 (sleep reset) and :653 (weather cycle) and doFireTick read false at FireBlock.java:160,
 *   LightningBolt.java:182 and LavaFluid.java:76. 26.1.2 levels read the server's rules (ServerLevel.java:1857): ADVANCE_WEATHER at
 *   :378 and :723, fire spread through `canSpreadFireAround` (:1833-1836, read only by FireBlock.java:143, LightningBolt.java:182
 *   and LavaFluid.java:82, which guard the same blocks). The generated `LegacyLevelRulesMixin` answers false there again for levels
 *   holding the data. The wrapper class and the data class's rules field, its construction and `getGameRules()` have no 26.1.2
 *   reader left: the wrapper becomes an empty class and the three members are removed.
 * - 1.21.1 weather setters of level data (ServerLevelData.java; `setRaining` LevelData's) reached the receiver's own class: the
 *   primary data's weather (26.1.2: the server-wide `WeatherData`, MinecraftServer.java:1830), nothing for a vanilla
 *   `DerivedLevelData` (DerivedLevelData.java:54-108), or the proven data class's own override. Calls on a server level data
 *   receiver become `LegacyServerApis` dispatches doing exactly that; the overrides stay as plain methods.
 * - The data's other rules: a `getGameRules()` read on a server level data receiver of a rule outside every proven blacklist reads
 *   the server's rules (the world rules of the primary and derived data, PrimaryLevelData.java:427 and DerivedLevelData.java:134,
 *   and of the proven wrapper, whose delegate is `<server>.getWorldData().getGameRules()`).
 * - With doWeatherCycle blacklisted the level's weather cycle and sleep reset never wrote any data in 1.21.1, so 26.1.2's shared
 *   weather writes from those paths (ServerLevel.java:719-761, :811-817) are suppressed with them; a data class without that entry
 *   fails closed.
 *
 * Fails closed: any other `DerivedLevelData` subclass shape, overrides of other removed level data members, a data class built over
 * anything but `<server>.getWorldData()` and `.overworldData()`, wrappers with other members or keys, and accessor setters given
 * anything but a new instance of the data class.
 */
internal class Neo2612LegacyLevelData(private val units: List<CompilationUnit>) {
    /** A proven project level data class ([failure] null) or the reason it is not proven. */
    class Shape(
        val name: String,
        val declaration: ClassOrInterfaceDeclaration,
        val failure: String?,
        /** The 1.21.1 vanilla `GameRules.RULE_*` keys its wrapper blacklists. */
        val keys: Set<String> = emptySet(),
        /** Whether it overrides `getDayTime()`/`setDayTime(long)`: a day time of its own (round 14 design D). */
        val dayTime: Boolean = false,
        /** The weather setters it overrides. */
        val setters: Set<String> = emptySet(),
        /** `@Override` annotations of removed members that stay as plain methods. */
        val overrides: List<AnnotationExpr> = emptyList(),
        /** The rules field, its constructor assignments and `getGameRules()`, removed. */
        val removed: List<Node> = emptyList(),
        val wrapper: ClassOrInterfaceDeclaration? = null,
        /** `@Override` annotations of its `getDayTime()`/`setDayTime(long)`, removed by the legacy clock transport ([Neo2612LegacyClock]). */
        val dayOverrides: List<AnnotationExpr> = emptyList()
    )

    /** An accessor setter call installing a new data class instance on a level's `levelData` or `serverLevelData` field. */
    class Install(val call: MethodCallExpr, val field: String, val data: String)

    private var scanned: List<Shape>? = null
    private val accessorLiterals: MutableSet<StringLiteralExpr> = Collections.newSetFromMap(IdentityHashMap())
    private val installCalls = mutableListOf<Install>()

    /** The accessor setter calls that install proven data classes. */
    fun installs(): List<Install> { shapes(); return installCalls.toList() }

    private val levelDataGetters = mutableSetOf<String>()

    /** Whether [call] is a proven `@Accessor("levelData")` getter of a `@Mixin(Level.class)` interface. */
    fun levelDataGetter(call: MethodCallExpr): Boolean {
        shapes()
        val resolved = runCatching { call.resolve() }.getOrNull() ?: return false
        return "${resolved.declaringType().qualifiedName}#${resolved.name}" in levelDataGetters
    }

    /** Every project class extending the 1.21.1 `DerivedLevelData`, proven or with its failure. */
    fun shapes(): List<Shape> = scanned ?: scan().also { scanned = it }

    /** The proven shapes; empty when any shape failed. */
    fun proven(): List<Shape> = shapes().takeIf { all -> all.all { it.failure == null } }.orEmpty()

    /** The first failure of a project level data class, or null. */
    fun failure(): String? = shapes().firstNotNullOfOrNull { it.failure }

    /** Whether [type] is a proven project level data class. */
    fun isShape(type: ResolvedReferenceTypeDeclaration): Boolean = proven().any { it.name == type.qualifiedName }

    /** Whether [literal] is the field name of a proven `Level#levelData` / `ServerLevel#serverLevelData` accessor. */
    fun accessorLiteral(literal: StringLiteralExpr): Boolean { shapes(); return literal in accessorLiterals }

    /** Nodes this family removes or rewrites as a whole: the game rule gates of [Neo2612GameRules] skip them. */
    fun transported(node: Node): Boolean {
        val shapes = proven()
        if (shapes.isEmpty()) return false
        return shapes.any { shape -> (shape.removed + listOfNotNull(shape.wrapper)).any { it === node || it.isAncestorOf(node) } }
    }

    // ---- proof ----

    private fun scan(): List<Shape> {
        val shapes = mutableListOf<Shape>()
        for (unit in units) for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (declaration.isInterface) continue
            val extended = declaration.extendedTypes.firstOrNull() ?: continue
            val superName = runCatching { extended.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            val resolved = runCatching { declaration.resolve() }.getOrNull() ?: continue
            if (superName != DERIVED_LEVEL_DATA) {
                if (runCatching { resolved.allAncestors.any { it.qualifiedName == DERIVED_LEVEL_DATA } }.getOrDefault(false))
                    shapes += Shape(resolved.qualifiedName, declaration, "${resolved.qualifiedName} extends a project level data class; only a direct DerivedLevelData subclass is proven")
                continue
            }
            shapes += prove(declaration, resolved.qualifiedName)
        }
        if (shapes.any { it.failure == null }) accessors(shapes)?.let { failure ->
            return shapes.map { if (it.failure == null) Shape(it.name, it.declaration, failure) else it }
        }
        return shapes
    }

    private fun prove(declaration: ClassOrInterfaceDeclaration, name: String): Shape {
        fun fail(reason: String) = Shape(name, declaration, "$name: $reason")
        if (declaration.isAbstract || declaration.typeParameters.isNonEmpty || declaration.isLocalClassDeclaration ||
            (declaration.isNestedType && !declaration.isStatic)) return fail("only a concrete, non-generic top-level or static nested class is proven")
        // super(worldData, overworldData) of every constructor names two of its own parameters.
        val superParameters = IdentityHashMap<ConstructorDeclaration, Pair<Int, Int>>()
        if (declaration.constructors.isEmpty()) return fail("it has no constructor naming its DerivedLevelData arguments")
        for (constructor in declaration.constructors) {
            val first = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
            val names = constructor.parameters.map { it.nameAsString }
            val arguments = first?.takeIf { !it.isThis && it.arguments.size == 2 }?.arguments?.map { (it as? NameExpr)?.nameAsString }
            val world = arguments?.get(0)?.let { names.indexOf(it) } ?: -1
            val wrapped = arguments?.get(1)?.let { names.indexOf(it) } ?: -1
            if (world < 0 || wrapped < 0) return fail("constructor ${constructor.declarationAsString} must start with super(<WorldData parameter>, <ServerLevelData parameter>)")
            if (constructor.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString in setOf(names[world], names[wrapped]) })
                return fail("constructor ${constructor.declarationAsString} reassigns a DerivedLevelData argument")
            superParameters[constructor] = world to wrapped
        }
        // Every construction passes the server's world data and its overworld data, as 1.21.1 MinecraftServer#createLevels.
        for (unit in units) for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.type.nameAsString != declaration.nameAsString) continue
            val constructor = runCatching { creation.resolve() }.getOrNull() ?: continue
            if (constructor.declaringType().qualifiedName != name) continue
            if (creation.anonymousClassBody.isPresent) return fail("an anonymous subclass is built: $creation")
            // The solver binds its own parse of the class: match the constructor by its parameter types as written.
            val ast = runCatching { constructor.toAst().orElse(null) }.getOrNull() as? ConstructorDeclaration
            val written = ast?.parameters?.map { it.typeAsString }
            val (world, wrapped) = superParameters.entries.singleOrNull { (own, _) -> own.parameters.map { it.typeAsString } == written }?.value
                ?: return fail("cannot bind the constructor of $creation")
            if (!worldData(creation.getArgument(world)) || !overworldData(creation.getArgument(wrapped)))
                return fail("$creation must pass <server>.getWorldData() and <server>.getWorldData().overworldData(), the data 1.21.1 MinecraftServer#createLevels " +
                    "gave its levels (MinecraftServer.java:357-368, :408)")
        }
        var dayTime = false
        val setters = linkedSetOf<String>()
        val overrides = mutableListOf<AnnotationExpr>()
        val dayOverrides = mutableListOf<AnnotationExpr>()
        var rules: MethodDeclaration? = null
        for (method in declaration.methods) {
            if (method.isStatic) continue
            val signature = "${method.nameAsString}/${method.parameters.size}"
            when {
                signature in DAY_TIME -> {
                    dayTime = true
                    method.getAnnotationByName("Override").ifPresent { dayOverrides += it }
                }
                signature in WEATHER_SETTERS.map { "$it/1" } -> {
                    setters += method.nameAsString
                    method.getAnnotationByName("Override").ifPresent { overrides += it }
                }
                signature == "getGameRules/0" -> rules = method
                signature in REMOVED_MEMBERS -> return fail("it overrides 1.21.1 ${method.nameAsString}, which 26.1.2 level data removed and no transport reaches: " +
                    method.declarationAsString)
            }
        }
        val rulesMethod = rules ?: return fail("it does not override getGameRules() with a doWeatherCycle blacklist, so the weather cycle and sleep reset of its levels " +
            "wrote its own weather setters in 1.21.1 (ServerLevel.java:653-691, :742-745), which no 26.1.2 path reaches")
        val wrapper = rulesWrapper(declaration, name, rulesMethod, superParameters) ?: return fail(rulesFailure)
        val (keys, removed, wrapperDeclaration) = wrapper
        val unsupported = keys - SUPPORTED_KEYS
        if (unsupported.isNotEmpty()) return fail("its game rule blacklist names ${unsupported.joinToString()}, whose 1.21.1 readers have no proven 26.1.2 hook")
        if ("RULE_WEATHER_CYCLE" !in keys) return fail("its game rule blacklist lacks RULE_WEATHER_CYCLE, so the weather cycle and sleep reset of its levels wrote its " +
            "own weather setters in 1.21.1 (ServerLevel.java:653-691, :742-745), which no 26.1.2 path reaches")
        // The removed getGameRules() has no project caller left: a call bound to the class would dispatch to it.
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getGameRules" || call.arguments.isNonEmpty) continue
            val owner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() ?: continue
            if (owner == name) return fail("its getGameRules() is called directly: $call")
        }
        if (dayTime && DAY_TIME.any { signature -> declaration.methods.none { !it.isStatic && "${it.nameAsString}/${it.parameters.size}" == signature } })
            return fail("it overrides only one of getDayTime() and setDayTime(long), so its levels read and wrote different day times")
        return Shape(name, declaration, null, keys, dayTime, setters, overrides, removed + rulesMethod, wrapperDeclaration, dayOverrides)
    }

    private var rulesFailure = ""

    /**
     * The blacklist wrapper returned by [rulesMethod]: `return this.F;` of a private final field F assigned once in every
     * constructor with `new W(<world data parameter>.getGameRules(), ImmutableSet.of(GameRules.RULE_*...))` (or `Set.of`), W the
     * proven wrapper class. Returns the keys, the removed field and assignment nodes, and W.
     */
    private fun rulesWrapper(declaration: ClassOrInterfaceDeclaration, name: String, rulesMethod: MethodDeclaration,
                             superParameters: Map<ConstructorDeclaration, Pair<Int, Int>>): Triple<Set<String>, List<Node>, ClassOrInterfaceDeclaration>? {
        fun fail(reason: String): Nothing? { rulesFailure = "$name#getGameRules() $reason"; return null }
        val returned = (rulesMethod.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
        val fieldName = when (returned) {
            is FieldAccessExpr -> returned.nameAsString.takeIf { returned.scope is ThisExpr }
            is NameExpr -> returned.nameAsString
            else -> null
        } ?: return fail("must return a field of its own")
        val field = declaration.fields.singleOrNull { f -> f.variables.any { it.nameAsString == fieldName } }
            ?: return fail("returns $fieldName, which is not a field of $name")
        if (field.variables.size != 1 || !field.isPrivate || !field.isFinal || field.isStatic || field.variables[0].initializer.isPresent)
            return fail("must return a private final instance field assigned by the constructors: $field")
        val assignments = mutableListOf<Node>()
        var keys: Set<String>? = null
        var wrapperName: String? = null
        for (constructor in declaration.constructors) {
            val world = constructor.parameters[superParameters.getValue(constructor).first].nameAsString
            val statements = constructor.body.statements.filter { statement ->
                statement.findAll(AssignExpr::class.java).any { assigned(it.target, fieldName) }
            }
            val statement = statements.singleOrNull() as? ExpressionStmt ?: return fail("$fieldName must be assigned by exactly one statement of each constructor")
            val assignment = statement.expression as? AssignExpr ?: return fail("$fieldName must be assigned by a plain assignment: $statement")
            val creation = assignment.value as? ObjectCreationExpr
            if (assignment.operator != AssignExpr.Operator.ASSIGN || !assigned(assignment.target, fieldName) || creation == null ||
                creation.anonymousClassBody.isPresent || creation.arguments.size != 2) return fail("$fieldName must be assigned a new wrapper(rules, keys): $statement")
            val rules = creation.getArgument(0) as? MethodCallExpr
            if (rules == null || rules.nameAsString != "getGameRules" || rules.arguments.isNonEmpty || (rules.scope.orElse(null) as? NameExpr)?.nameAsString != world)
                return fail("must wrap $world.getGameRules(), the world rules of its own DerivedLevelData: $creation")
            val set = creation.getArgument(1) as? MethodCallExpr
            if (set == null || set.nameAsString != "of" || set.scope.orElse(null)?.toString() !in SET_FACTORIES)
                return fail("must blacklist an ImmutableSet.of or Set.of of vanilla rule keys: $creation")
            val found = set.arguments.map { key -> ruleKey(key) ?: return fail("blacklists $key, which is not a vanilla 1.21.1 GameRules.RULE_* key") }.toSet()
            if (found.size != set.arguments.size || (keys != null && keys != found)) return fail("must blacklist the same distinct keys in every constructor: $creation")
            keys = found
            val wrapper = runCatching { creation.resolve().declaringType().qualifiedName }.getOrNull() ?: return fail("cannot bind $creation")
            if (wrapperName != null && wrapperName != wrapper) return fail("must build one wrapper class: $creation")
            wrapperName = wrapper
            assignments += statement
        }
        // The field is read only by getGameRules() and written only by those assignments.
        for (use in declaration.findAll(NameExpr::class.java).filter { it.nameAsString == fieldName } +
            declaration.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == fieldName && it.scope is ThisExpr }) {
            if (use === returned || assignments.any { it.isAncestorOf(use) }) continue
            return fail("$fieldName is used outside getGameRules() and its assignments: ${use.parentNode.orElse(use)}")
        }
        val wrapper = wrapperClass(wrapperName!!, name) ?: return null
        return Triple(keys!!, listOf<Node>(field) + assignments, wrapper)
    }

    private fun assigned(target: Expression, field: String) =
        (target is NameExpr && target.nameAsString == field) || (target is FieldAccessExpr && target.nameAsString == field && target.scope is ThisExpr)

    /** A vanilla `GameRules.RULE_*` key read as a static field of the 1.21.1 GameRules. */
    private fun ruleKey(expression: Expression): String? {
        if (expression !is FieldAccessExpr && expression !is NameExpr) return null
        val value = runCatching { (expression as com.github.javaparser.resolution.Resolvable<*>).resolve() as ResolvedValueDeclaration }.getOrNull() ?: return null
        val field = runCatching { value.asField() }.getOrNull() ?: return null
        return field.name.takeIf { field.isStatic && field.declaringType().qualifiedName == GAME_RULES && it.startsWith("RULE_") }
    }

    /**
     * The wrapper class: `extends GameRules` (1.21.1) with exactly a private final GameRules and a private final Set field, one
     * constructor assigning them from its two parameters, `getRule(key)` returning the delegate's `getRule(key)` and
     * `getBoolean(key)` returning `!blacklist.contains(key) && getRule(key).get()`, and no other member or use outside [owner].
     */
    private fun wrapperClass(qualified: String, owner: String): ClassOrInterfaceDeclaration? {
        fun fail(reason: String): Nothing? { rulesFailure = "$owner#getGameRules() wraps $qualified, which $reason"; return null }
        val declaration = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.singleOrNull { it.fullyQualifiedName.orElse(null) == qualified }
            ?: return fail("is not a project class")
        val extended = declaration.extendedTypes.singleOrNull()?.let { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
        if (declaration.isInterface || declaration.isAbstract || extended != GAME_RULES || declaration.implementedTypes.isNonEmpty || declaration.typeParameters.isNonEmpty)
            return fail("must be a concrete class extending the 1.21.1 GameRules only")
        val fields = declaration.fields
        if (fields.size != 2 || fields.any { it.variables.size != 1 || !it.isPrivate || !it.isFinal || it.isStatic || it.variables[0].initializer.isPresent })
            return fail("must hold exactly two private final instance fields")
        val delegate = fields.singleOrNull { it.variables[0].typeAsString.substringAfterLast('.') == "GameRules" }?.variables?.get(0)?.nameAsString
        val blacklist = fields.singleOrNull { it.variables[0].typeAsString.substringBefore('<').substringAfterLast('.') == "Set" }?.variables?.get(0)?.nameAsString
        if (delegate == null || blacklist == null) return fail("must hold a GameRules delegate and a Set blacklist")
        val constructor = declaration.constructors.singleOrNull() ?: return fail("must have one constructor")
        val parameters = constructor.parameters.map { it.nameAsString }
        val statements = constructor.body.statements
        val assigned = statements.mapNotNull { ((it as? ExpressionStmt)?.expression as? AssignExpr) }
            .filter { it.operator == AssignExpr.Operator.ASSIGN && it.value is NameExpr }
            .associate { ((it.target as? FieldAccessExpr)?.takeIf { t -> t.scope is ThisExpr }?.nameAsString ?: (it.target as? NameExpr)?.nameAsString) to (it.value as NameExpr).nameAsString }
        if (parameters.size != 2 || statements.size != 2 || assigned.keys != setOf(delegate, blacklist) || assigned.values.toSet() != parameters.toSet())
            return fail("must only assign its two fields from its two constructor parameters")
        if (declaration.members.size != 5 || declaration.methods.size != 2) return fail("must declare only its fields, constructor, getRule and getBoolean")
        val getRule = declaration.methods.singleOrNull { it.nameAsString == "getRule" && it.parameters.size == 1 }
        val getBoolean = declaration.methods.singleOrNull { it.nameAsString == "getBoolean" && it.parameters.size == 1 }
        if (getRule == null || getBoolean == null) return fail("must declare getRule(key) and getBoolean(key)")
        val ruleKey = getRule.getParameter(0).nameAsString
        val ruleBody = (getRule.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)?.toString()
        if (ruleBody !in setOf("this.$delegate.getRule($ruleKey)", "$delegate.getRule($ruleKey)")) return fail("getRule must return $delegate.getRule($ruleKey)")
        val booleanKey = getBoolean.getParameter(0).nameAsString
        val booleanBody = (getBoolean.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)?.toString()
        val contains = listOf("!this.$blacklist.contains($booleanKey)", "!$blacklist.contains($booleanKey)")
        val read = listOf("this.getRule($booleanKey).get()", "getRule($booleanKey).get()", "this.$delegate.getRule($booleanKey).get()", "$delegate.getRule($booleanKey).get()")
        if (booleanBody !in contains.flatMap { c -> read.map { "$c && $it" } }) return fail("getBoolean must return !$blacklist.contains($booleanKey) && getRule($booleanKey).get()")
        // No other project code names the wrapper.
        val simple = declaration.nameAsString
        val ownerDeclaration = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.single { it.fullyQualifiedName.orElse(null) == owner }
        for (unit in units) for (type in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (type.nameAsString != simple || declaration.isAncestorOf(type) || ownerDeclaration.isAncestorOf(type)) continue
            if (runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() == qualified) return fail("is also used outside $owner: ${type.parentNode.orElse(type)}")
        }
        return declaration
    }

    /** `<expr>.getWorldData()` with no arguments: the server's world data. */
    private fun worldData(expression: Expression): Boolean {
        val call = expression as? MethodCallExpr ?: return false
        return call.nameAsString == "getWorldData" && call.arguments.isEmpty() && call.scope.isPresent
    }

    /** `<server>.getWorldData().overworldData()`: the primary level data of 1.21.1 `MinecraftServer#createLevels`. */
    private fun overworldData(expression: Expression): Boolean {
        val call = expression as? MethodCallExpr ?: return false
        if (call.nameAsString != "overworldData" || call.arguments.isNonEmpty) return false
        return worldData(call.scope.orElse(null) ?: return false)
    }

    /**
     * The accessor mixins that install the data: `@Accessor("levelData")` on an interface `@Mixin(Level.class)` and
     * `@Accessor("serverLevelData")` on an interface `@Mixin(ServerLevel.class)` (both fields kept by 26.1.2, Level.java:125 and
     * ServerLevel.java:197); a setter (with `@Mutable`) may only be given a new instance of a proven data class, directly or
     * through an unchanged local. Returns the failure, or null; the proven literals are remembered.
     */
    private fun accessors(shapes: List<Shape>): String? {
        val names = shapes.filter { it.failure == null }.map { it.name }.toSet()
        val setters = mutableMapOf<String, MethodDeclaration>()
        for (unit in units) for (literal in unit.findAll(StringLiteralExpr::class.java)) {
            val field = literal.value
            if (field != "levelData" && field != "serverLevelData") continue
            val annotation = literal.parentNode.orElse(null) as? AnnotationExpr ?: return "a reflective level data field name outside an accessor: ${literal.parentNode.orElse(literal)}"
            val method = annotation.parentNode.orElse(null) as? MethodDeclaration
            val mixin = method?.parentNode?.orElse(null) as? ClassOrInterfaceDeclaration
            val target = mixin?.getAnnotationByName("Mixin")?.orElse(null)?.let { mixinTarget(it) }
            val expected = if (field == "levelData") LEVEL else SERVER_LEVEL
            if (annotation.nameAsString.substringAfterLast('.') != "Accessor" || mixin == null || !mixin.isInterface || target != expected)
                return "the level data field $field is named outside an @Accessor of an interface @Mixin(${expected.substringAfterLast('.')}.class): $annotation"
            when {
                method.parameters.isEmpty() && !method.type.isVoidType -> if (field == "levelData") levelDataGetters += "${mixin.fullyQualifiedName.orElse(mixin.nameAsString)}#${method.nameAsString}"
                method.parameters.size == 1 && method.type.isVoidType && method.getAnnotationByName("Mutable").isPresent ->
                    setters["${mixin.fullyQualifiedName.orElse(mixin.nameAsString)}#${method.nameAsString}"] = method
                else -> return "the $field accessor must be a getter or a @Mutable setter: ${method.declarationAsString}"
            }
            accessorLiterals += literal
        }
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.arguments.size != 1 || setters.values.none { it.nameAsString == call.nameAsString }) continue
            val resolved = runCatching { call.resolve() }.getOrNull() ?: continue
            val key = "${resolved.declaringType().qualifiedName}#${resolved.name}"
            if (key !in setters) continue
            val value = installed(call.getArgument(0))
            if (value == null || value !in names) return "a level data accessor setter is given something other than a new proven level data: $call"
            val field = setters.getValue(key).annotations.firstNotNullOf { annotation ->
                annotation.findFirst(StringLiteralExpr::class.java).map { it.value }.orElse(null)?.takeIf { it == "levelData" || it == "serverLevelData" }
            }
            installCalls += Install(call, field, value)
        }
        return null
    }

    /** The class of `new C(...)` or of an unchanged local initialised with it. */
    private fun installed(expression: Expression): String? {
        val creation = when (expression) {
            is ObjectCreationExpr -> expression
            is NameExpr -> runCatching {
                val variable = when (val node = expression.resolve().toAst().orElse(null)) {
                    is com.github.javaparser.ast.body.VariableDeclarator -> node
                    is VariableDeclarationExpr -> node.variables.singleOrNull { it.nameAsString == expression.nameAsString }
                    else -> null
                }
                val body = variable?.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java)?.orElse(null)
                if (variable == null || body == null || body.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == expression.nameAsString }) null
                else variable.initializer.orElse(null) as? ObjectCreationExpr
            }.getOrNull()
            else -> null
        } ?: return null
        if (creation.anonymousClassBody.isPresent) return null
        return runCatching { creation.resolve().declaringType().qualifiedName }.getOrNull()
    }

    private fun mixinTarget(annotation: AnnotationExpr): String? {
        val value = when (annotation) {
            is SingleMemberAnnotationExpr -> annotation.memberValue
            is NormalAnnotationExpr -> annotation.pairs.singleOrNull { it.nameAsString == "value" }?.value
            else -> null
        }
        val type = (value as? ClassExpr)?.type ?: ((value as? ArrayInitializerExpr)?.values?.singleOrNull() as? ClassExpr)?.type ?: return null
        return runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()
    }

    // ---- transport ----

    /** Read-only admission for weather setter calls owned by [plan], shared with [Neo2612WeatherData]. */
    fun ownsWeatherSetterCall(call: MethodCallExpr, types: TypeSolver): Boolean {
        if (failure() != null) return false
        val shapes = proven()
        if (call.nameAsString !in WEATHER_SETTERS || call.arguments.size != 1) return false
        val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return false
        val owner = resolved.declaringType()
        val dataOwner = owner.qualifiedName in DATA_TYPES || shapes.any { it.name == owner.qualifiedName }
        if (!dataOwner) return false
        val scope = call.scope.orElse(null) ?: return false
        if (scope is SuperExpr || levelDataRead(scope)) return false
        return serverData(scope, types, shapes)
    }

    /**
     * The weather setter calls on server level data receivers, the proven data classes' removed members and wrapper class, and
     * the generated rules mixin of [unit]. [helper] names `LegacyServerApis`.
     */
    fun plan(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>, helper: () -> String, use: () -> Unit,
             note: (Node, String, String) -> Unit) {
        shapes().firstOrNull { it.failure != null && it.declaration.findCompilationUnit().orElse(null) === unit }?.let { throw IllegalArgumentException(it.failure) }
        val shapes = proven()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in WEATHER_SETTERS || call.arguments.size != 1) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val owner = resolved.declaringType()
            val dataOwner = owner.qualifiedName in DATA_TYPES || shapes.any { it.name == owner.qualifiedName }
            if (!dataOwner) continue
            val scope = call.scope.orElse(null) ?: continue
            if (scope is SuperExpr) throw IllegalArgumentException("$WEATHER_EVIDENCE; a super call of a removed weather setter needs explicit transport: $call")
            // `level.getLevelData()` receivers are the general level data contracts' (Neo2612LevelDataContracts), which treat every
            // DerivedLevelData as vanilla: with a project data class they could reach its override.
            if (levelDataRead(scope)) {
                require(shapes.isEmpty()) { "$WEATHER_EVIDENCE; with the project level data ${shapes.joinToString { it.name }} a level's own data may be it, whose " +
                    "override the level data weather adapter does not reach: $call" }
                continue
            }
            if (!serverData(scope, types, shapes)) continue
            use()
            note(call, SECTION, "writes the weather through LegacyServerApis.${call.nameAsString}: the primary data's into the server-wide WeatherData " +
                "(MinecraftServer.java:1830), nothing for a vanilla DerivedLevelData (DerivedLevelData.java:54-108)" +
                (if (shapes.isEmpty()) "" else ", and the override of the project level data ${shapes.joinToString { it.name }}") + ", as the 1.21.1 call dispatched")
            actions += call to {
                call.setScope(StaticJavaParser.parseExpression(helper()))
                call.arguments.add(0, scope)
            }
        }
        for (shape in shapes) {
            if (shape.declaration.findCompilationUnit().orElse(null) === unit) {
                note(shape.declaration, SECTION, "keeps its 1.21.1 weather setter overrides (${shape.setters.joinToString()}) as methods the weather dispatch of " +
                    "LegacyServerApis calls, and drops getGameRules(), its rules field and that field's construction: 26.1.2 levels read the server's rules " +
                    "(ServerLevel.java:1857), and the generated LegacyLevelRulesMixin makes the blacklisted ${shape.keys.joinToString { KEY_NAMES.getValue(it) }} " +
                    "reads answer false in levels holding it (round 14 task 3)")
                for (annotation in shape.overrides) actions += annotation to { annotation.remove() }
                for (node in shape.removed) actions += node to { node.remove() }
            }
            val wrapper = shape.wrapper ?: continue
            if (wrapper.findCompilationUnit().orElse(null) !== unit) continue
            note(wrapper, SECTION, "is no game rule set in 26.1.2 (no 26.1.2 level reads level data rules, ServerLevel.java:1857): its 1.21.1 blacklist " +
                "(${shape.keys.joinToString { KEY_NAMES.getValue(it) }} answer false in levels holding ${shape.name}) is the generated LegacyLevelRulesMixin's, " +
                "and the class is kept empty, with no members or uses")
            actions += wrapper to {
                wrapper.extendedTypes.clear()
                wrapper.members.clear()
                wrapper.addMember(ConstructorDeclaration().setName(wrapper.nameAsString).setModifiers(Modifier.Keyword.PRIVATE).setBody(BlockStmt()))
            }
        }
    }

    /**
     * A `getGameRules()` call on a server level data receiver that reads, through `getBoolean`/`getInt`/`getRule(...).get()`,
     * a vanilla rule outside every proven blacklist: the world rules, which 26.1.2 keeps on the server ([Neo2612GameRules] replaces
     * the call with `LegacyServerApis.levelDataRules(receiver)`).
     */
    fun serverDataRules(call: MethodCallExpr, types: TypeSolver): Boolean {
        if (call.nameAsString != "getGameRules" || call.arguments.isNonEmpty) return false
        val scope = call.scope.orElse(null) ?: return false
        if (scope is SuperExpr || failure() != null) return false
        val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() ?: return false
        if (owner !in DATA_TYPES && owner != WRITABLE_LEVEL_DATA) return false
        if (!serverData(scope, types, proven())) return false
        val parent = call.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (parent.scope.orElse(null) !== call || parent.arguments.size != 1 || parent.nameAsString !in setOf("getBoolean", "getInt", "getRule")) return false
        if (parent.nameAsString == "getRule" && (parent.parentNode.orElse(null) as? MethodCallExpr)?.let { it.nameAsString == "get" && it.arguments.isEmpty() } != true) return false
        val key = ruleKey(parent.getArgument(0)) ?: return false
        return proven().none { key in it.keys }
    }

    /** Whether [scope] is statically a server level data: a 1.21.1 `ServerLevelData` (no client data implements it) or a proven data class. */
    private fun serverData(scope: Expression, types: TypeSolver, shapes: List<Shape>): Boolean {
        val type = runCatching { Neo2612Resolution.type(scope, types) }.getOrNull()?.takeIf { it.isReferenceType } ?: return false
        val declaration = type.asReferenceType().typeDeclaration.orElse(null) ?: return false
        return isA(declaration, SERVER_LEVEL_DATA) || shapes.any { it.name == declaration.qualifiedName }
    }

    /** `<level>.getLevelData()` under casts and parentheses, or an unchanged local initialised with one (Neo2612LevelDataContracts' receivers). */
    private fun levelDataRead(expression: Expression): Boolean = when (expression) {
        is EnclosedExpr -> levelDataRead(expression.inner)
        is CastExpr -> levelDataRead(expression.expression)
        is MethodCallExpr -> expression.nameAsString == "getLevelData" && expression.arguments.isEmpty()
        is NameExpr -> runCatching {
            val variable = when (val node = expression.resolve().toAst().orElse(null)) {
                is com.github.javaparser.ast.body.VariableDeclarator -> node
                is VariableDeclarationExpr -> node.variables.singleOrNull { it.nameAsString == expression.nameAsString }
                else -> null
            }
            variable?.initializer?.orElse(null)?.let { levelDataRead(it) } ?: false
        }.getOrDefault(false)
        else -> false
    }

    /** `LegacyLevelRulesMixin` for the proven data classes, or null. */
    fun mixin(template: (String) -> String): Neo2612GeneratedMixins.Mixin? {
        val shapes = proven().takeIf { it.isNotEmpty() } ?: return null
        fun holding(key: String) = shapes.filter { key in it.keys }.joinToString(" || ") { "data instanceof ${it.name}" }.ifEmpty { "false" }
        return Neo2612GeneratedMixins.Mixin(RULES_MIXIN, template(RULES_MIXIN).replace("@WEATHER_CYCLE@", holding("RULE_WEATHER_CYCLE"))
            .replace("@FIRE_TICK@", holding("RULE_DOFIRETICK")), SERVER_LEVEL, "net/minecraft/server/level/ServerLevel.java", SERVER_LEVEL_SHA256,
            family = "project level data rules")
    }

    /** The `LegacyServerApis` placeholders: per weather setter, the dispatch to the proven data classes' overrides; the rules types. */
    fun apiPlaceholders(): Map<String, String> {
        val shapes = proven()
        val values = linkedMapOf<String, String>()
        for (setter in WEATHER_SETTERS) {
            values["@DATA_${setter.uppercase()}@"] = shapes.joinToString("") { shape ->
                if (setter in shape.setters) "if (data instanceof ${shape.name} legacy) {\n            legacy.$setter(value);\n            return;\n        }\n        "
                else "if (data instanceof ${shape.name}) {\n            return;\n        }\n        "
            }
        }
        values["@DATA_RULES_TYPES@"] = shapes.joinToString("") { " || data instanceof ${it.name}" }
        // A data class without a day time of its own read and ignored it as its DerivedLevelData did (DerivedLevelData.java:39, :87).
        values["@DATA_DERIVED_TYPES@"] = shapes.filter { !it.dayTime }.joinToString("") { " || data instanceof ${it.name}" }
        return values
    }

    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || runCatching { type.allAncestors.any { it.qualifiedName == qualified } }.getOrDefault(false)

    companion object {
        const val SECTION = "26.1.2 project level data"
        const val RULES_MIXIN = "LegacyLevelRulesMixin"
        private const val LEVEL = "net.minecraft.world.level.Level"
        private const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
        /** sha256 of net/minecraft/server/level/ServerLevel.java in minecraft-patched-26.1.2.126-sources.jar. */
        private const val SERVER_LEVEL_SHA256 = "96e00acaf9e3e25ec9077da433cfc9b225238cd7a6af50721ab56c6a46f49c9e"
        private const val DERIVED_LEVEL_DATA = "net.minecraft.world.level.storage.DerivedLevelData"
        private const val SERVER_LEVEL_DATA = "net.minecraft.world.level.storage.ServerLevelData"
        private const val WRITABLE_LEVEL_DATA = "net.minecraft.world.level.storage.WritableLevelData"
        private const val GAME_RULES = "net.minecraft.world.level.GameRules"
        /** 1.21.1 declaring types of the level data weather setters and `getGameRules()`. */
        private val DATA_TYPES = setOf("net.minecraft.world.level.storage.LevelData", SERVER_LEVEL_DATA, DERIVED_LEVEL_DATA,
            "net.minecraft.world.level.storage.PrimaryLevelData")
        val WEATHER_SETTERS = listOf("setClearWeatherTime", "setRaining", "setRainTime", "setThundering", "setThunderTime")
        private val DAY_TIME = setOf("getDayTime/0", "setDayTime/1")
        /** 1.21.1 LevelData/ServerLevelData/WritableLevelData members 26.1.2 removed without a transport here (name/arity). */
        private val REMOVED_MEMBERS = setOf("getSpawnPos/0", "getSpawnAngle/0", "isThundering/0", "isRaining/0", "getRainTime/0", "getThunderTime/0",
            "getClearWeatherTime/0", "getWanderingTraderSpawnDelay/0", "setWanderingTraderSpawnDelay/1", "getWanderingTraderSpawnChance/0",
            "setWanderingTraderSpawnChance/1", "getWanderingTraderId/0", "setWanderingTraderId/1", "setWorldBorder/1", "getWorldBorder/0",
            "getScheduledEvents/0", "setSpawn/2")
        private val SUPPORTED_KEYS = setOf("RULE_WEATHER_CYCLE", "RULE_DOFIRETICK")
        private val KEY_NAMES = mapOf("RULE_WEATHER_CYCLE" to "doWeatherCycle (ADVANCE_WEATHER at ServerLevel.java:378 and :723)",
            "RULE_DOFIRETICK" to "doFireTick (ServerLevel#canSpreadFireAround)")
        /** Set factory scopes as written (an imported Guava ImmutableSet or java.util.Set; a fully qualified Guava name fails closed). */
        private val SET_FACTORIES = setOf("ImmutableSet", "Set", "java.util.Set")
        private const val WEATHER_EVIDENCE = "1.21.1 level data weather setters (ServerLevelData.java, LevelData#setRaining) wrote the receiver's own weather; " +
            "26.1.2 level data has none (the server-wide WeatherData, MinecraftServer.java:1830)"
    }
}

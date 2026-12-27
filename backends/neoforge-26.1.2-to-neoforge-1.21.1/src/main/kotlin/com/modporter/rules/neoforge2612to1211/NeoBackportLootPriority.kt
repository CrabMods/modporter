package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.modporter.rules.neoforge2612to1211.NeoBackportItemPredicateOwner.Edit
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.readText

/** 26.1.2 adds a second codec field and sorts by priority. 1.21.1 has no
 * such ordering hook. Accept the default tier only, including at reload. */
internal object NeoBackportLootPriority {
    const val SECTION = "backport-default-loot-priority"
    private const val OWNER = "net.neoforged.neoforge.common.loot.LootModifier"
    private const val CONDITION = "net.minecraft.world.level.storage.loot.predicates.LootItemCondition"
    private const val SERIAL = "com.mojang.serialization"
    private const val DEFAULT = 1000
    private val resource = Regex("src/[^/]+/resources/data/[^/]+/loot_modifiers/.+[.]json")

    fun edits(
        project: Path, source: String, unit: CompilationUnit, starts: List<Int>, resolved: Boolean,
        otherSources: () -> Collection<CompilationUnit> = { emptyList() }
    ): List<Edit> {
        if ("LootModifier" !in source || "codecStart" !in source) return emptyList()
        fun offset(n: Node) = n.begin.orElseThrow().let { starts[it.line - 1] + it.column - 1 }
        fun raw(n: Node) = n.end.orElseThrow().let { source.substring(offset(n), starts[it.line - 1] + it.column) }
        val edits = mutableListOf<Edit>()
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val parent = type.extendedTypes.singleOrNull() ?: continue
            if (parent.nameAsString != "LootModifier") continue
            require(resolved) { "Source classpath required for loot modifier priority" }
            if (parent.resolve().asReferenceType().qualifiedName != OWNER) continue
            val ctor = requireNotNull(type.constructors.singleOrNull()) { "Ambiguous loot modifier constructor" }
            val name = type.nameAsString
            require(ctor.parameters.size == 2 && ctor.getParameter(0).type.resolve().describe() == "$CONDITION[]" &&
                ctor.getParameter(1).type.asString() == "int" && !ctor.getParameter(1).isVarArgs &&
                ctor.body.statements.size == 1 && type.typeParameters.isEmpty()) { "Unproved loot priority constructor" }
            val conditions = ctor.getParameter(0).nameAsString
            val priority = ctor.getParameter(1).nameAsString
            val call = ctor.body.statements.single()
            require(call.isExplicitConstructorInvocationStmt && raw(call) == "super($conditions, $priority);" &&
                type.findAll(SimpleName::class.java).none {
                    it.identifier == "priority" && it !== ctor.getParameter(1).name && !call.isAncestorOf(it)
                }) { "Unproved use of loot modifier priority" }

            val field = requireNotNull(type.fields.singleOrNull { it.variables.singleOrNull()?.nameAsString == "CODEC" })
            val codec = field.variables.single()
            val init = codec.initializer.orElseThrow()
            require(field.isStatic && field.isFinal && raw(codec.type) == "MapCodec<$name>" &&
                codec.type.resolve().asReferenceType().qualifiedName == "$SERIAL.MapCodec") { "Unproved loot codec field" }
            require(init.isMethodCallExpr && type.methods.none { it.nameAsString == "codecStart" } &&
                unit.imports.none { it.isStatic } && "\\u" !in source) { "Ambiguous loot codec initializer" }
            // RecordCodecBuilder<O, F> is generic. Check the declaration, independent
            // of the solver's display spelling for the two type parameters.
            val builder = init.asMethodCallExpr().scope.orElseThrow().calculateResolvedType()
            require(builder.isReferenceType && builder.asReferenceType().qualifiedName == "$SERIAL.codecs.RecordCodecBuilder") {
                "Unproved loot modifier codec owner"
            }
            val lambda = init.asMethodCallExpr().arguments.singleOrNull()
            require(lambda != null && lambda.isLambdaExpr && lambda.asLambdaExpr().parameters.size == 1)
            val instance = lambda.asLambdaExpr().parameters.single().nameAsString
            val start = "codecStart($instance)"
            val expected = "RecordCodecBuilder.mapCodec($instance->$start.apply($instance,$name::new))"
            require(raw(init).filterNot { it.isWhitespace() } == expected && raw(init).contains(start) &&
                instance != "modporterLoot" && type.findAll(SimpleName::class.java).none { it.identifier == "modporterLoot" }) {
                "Unproved loot modifier codec shape"
            }
            require(type.isTopLevelType && unit.findAll(SimpleName::class.java).none {
                it.identifier in setOf("com", "java")
            } && unit.imports.none { it.name.identifier in setOf("com", "java") }) {
                "Ambiguous generated loot package root"
            }
            checkCallers(unit, init, type, otherSources())
            checkResources(project)
            // Keep the constructor signature and guard direct callers too. The codec
            // uses a strict optional field so external data cannot silently lose order.
            val extra = "$SERIAL.Codec.intRange($DEFAULT, $DEFAULT).optionalFieldOf(\"priority\", $DEFAULT)" +
                ".<$name>forGetter(modporterLoot -> $DEFAULT)"
            edits += Edit(offset(init) + raw(init).indexOf(start), start, "$start.and($extra)")
            edits += Edit(offset(call), raw(call), "super($conditions); if ($priority != $DEFAULT) " +
                "throw new java.lang.IllegalArgumentException(\"Unsupported loot modifier priority\");")
        }
        return edits
    }

    private fun checkCallers(
        unit: CompilationUnit, init: Node, type: ClassOrInterfaceDeclaration, others: Collection<CompilationUnit>
    ) {
        val name = type.nameAsString
        val owner = type.fullyQualifiedName.orElseThrow()
        for (source in listOf(unit) + others) {
            for (call in source.findAll(ObjectCreationExpr::class.java)) {
                if (call.type.nameAsString != name) continue
                val target = call.resolve().declaringType().qualifiedName
                if (target != owner) continue
                val priority = call.arguments.getOrNull(1)
                require(call.arguments.size == 2 && priority != null && priority.isIntegerLiteralExpr &&
                    priority.asIntegerLiteralExpr().value == DEFAULT.toString() && call.anonymousClassBody.isEmpty) {
                    "Nondefault or unproved loot modifier constructor priority"
                }
            }
            for (ref in source.findAll(MethodReferenceExpr::class.java)) {
                if (ref.identifier != "new" || ref.scope.toString().substringAfterLast('.') != name) continue
                require(source === unit && init.isAncestorOf(ref)) { "Unproved loot modifier constructor reference" }
            }
            require(source.findAll(ClassOrInterfaceDeclaration::class.java).none { cls ->
                cls.extendedTypes.any { it.nameAsString == name && it.resolve().asReferenceType().qualifiedName == owner }
            }) { "Unproved loot modifier subclass constructor" }
        }
    }

    /** Bind the newly introduced expression on the reparsed projection, not a detached snippet. */
    fun verifyGenerated(unit: CompilationUnit, expected: Int) {
        val getters = unit.findAll(MethodCallExpr::class.java).filter { method ->
            method.nameAsString == "forGetter" && method.arguments.singleOrNull()?.let {
                it.isLambdaExpr && it.asLambdaExpr().parameters.singleOrNull()?.nameAsString == "modporterLoot"
            } == true
        }
        require(getters.size == expected) { "Missing generated loot codec" }
        for (getter in getters) {
            val optional = getter.scope.orElseThrow().asMethodCallExpr()
            val range = optional.scope.orElseThrow().asMethodCallExpr()
            val declaration = range.resolve()
            require(range.scope.orElseThrow().toString() == "$SERIAL.Codec" &&
                declaration.declaringType().qualifiedName == "$SERIAL.Codec" && declaration.isStatic &&
                declaration.name == "intRange" && declaration.numberOfParams == 2 &&
                (0..1).all { declaration.getParam(it).type.describe() == "int" } &&
                optional.nameAsString == "optionalFieldOf" && optional.resolve().declaringType().qualifiedName == "$SERIAL.Codec" &&
                getter.parentNode.orElseThrow().let { it is MethodCallExpr && it.nameAsString == "and" }) {
                "Unbound generated loot codec"
            }
        }
    }

    private fun checkResources(project: Path) {
        try {
            Files.walk(project.resolve("src")).use { paths ->
                paths.forEach { file ->
                    val id = project.relativize(file).invariantSeparatorsPathString
                    if (!resource.matches(id)) return@forEach
                    require(!Files.isSymbolicLink(file) && Files.isRegularFile(file) && Files.size(file) <= 1_048_576)
                    val obj = NeoBackportRecipeIngredients.readDocument(file.readText(), false).asJsonObject
                    val priority = obj["priority"] ?: return@forEach
                    require(priority.isJsonPrimitive && priority.asJsonPrimitive.isNumber &&
                        priority.asString == DEFAULT.toString()) { "$id: Unsupported loot modifier priority" }
                }
            }
        } catch (e: IOException) {
            throw IllegalArgumentException("Unreadable loot modifier data", e)
        }
    }
}

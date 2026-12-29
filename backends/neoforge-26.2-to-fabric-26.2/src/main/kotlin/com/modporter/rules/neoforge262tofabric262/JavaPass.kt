package com.modporter.rules.neoforge262tofabric262

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter

internal const val MOD = "net.neoforged.fml.common.Mod"
internal const val SUBSCRIBER = "net.neoforged.fml.common.EventBusSubscriber"
internal const val SUBSCRIBE = "net.neoforged.bus.api.SubscribeEvent"
internal const val DIST = "net.neoforged.api.distmarker.Dist"

internal tailrec fun Expression.unwrap(): Expression = if (this is EnclosedExpr) inner.unwrap() else this

internal fun MethodCallExpr.requireValueContext() {
    var value: Node = this
    while (value.parentNode.orElse(null) is EnclosedExpr) value = value.parentNode.get()
    val parent = value.parentNode.orElse(null)
    require(parent !is ExpressionStmt && !(parent is ForStmt &&
        (parent.initialization.any { it === value } || parent.update.any { it === value }))) {
        "Getter cannot become a bare statement or expression lambda"
    }
}

private fun parse(text: String): CompilationUnit {
    require(!Regex("""\\u+[0-9a-fA-F]{4}""").containsMatchIn(text) && '\r' !in text.replace("\r\n", "")) {
        "Ambiguous Java escape or line boundaries"
    }
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25).setTabSize(1))
    val result = parser.parse(text)
    require(result.isSuccessful) { "Java parse failed: ${result.problems.firstOrNull()}" }
    return result.result.get()
}

internal class JavaSource(val plan: Plan, val path: String) {
    private val text = plan.read(path)
    val unit = parse(text)
    val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
    val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk }.groupBy { it.name.identifier }
    val active = unit.imports.any { it.nameAsString.startsWith("net.neoforged.") }
    private val used = mutableSetOf<String>()
    private val edits = mutableListOf<Pair<IntRange, String>>()
    private val starts = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
    val owner: ClassOrInterfaceDeclaration by lazy {
        val type = unit.types.single() as? ClassOrInterfaceDeclaration
        require(type != null && !type.isInterface && type.isPublic && !type.isAbstract &&
            type.typeParameters.isEmpty() && type.extendedTypes.isEmpty() && type.implementedTypes.isEmpty() &&
            pkg.isNotEmpty() && path == JAVA + pkg.replace('.', '/') + "/${type.nameAsString}.java") {
            "Expected one public, top-level, concrete class matching its Java path"
        }
        type
    }

    fun locate(rule: Rule, node: Node) = plan.at(rule, path, node.range.get().begin.line)

    fun edit(node: Node, replacement: String, rule: Rule) {
        locate(rule, node)
        val r = node.range.get()
        val span = (starts[r.begin.line - 1] + r.begin.column - 1)..(starts[r.end.line - 1] + r.end.column - 1)
        val old = text.substring(span)
        require(!old.contains("/*") && !old.contains("//") && edits.none { (s, _) ->
            s.first <= span.last && span.first <= s.last
        }) { "Overlapping rewrite or comment inside $old" }
        edits.add(span to replacement)
        // The source slice may contain literals, paths or credentials.
        plan.change(rule, path, r.begin.line, "Migrate ${rule.suffix}", node.javaClass.simpleName,
            if (replacement.isEmpty()) "(removed)" else "(rewritten)")
    }

    fun bind(fqn: String, anchor: Node) {
        locate(Rule.SCOPE, anchor)
        val simple = fqn.substringAfterLast('.')
        require(imports[simple]?.singleOrNull()?.nameAsString == fqn) { "Missing unique explicit import for $fqn" }
        // An inherited member, a type parameter, a block-local class, pattern or
        // lambda binding must never be guessed to mean the imported owner.
        require(unit.findAll(TypeDeclaration::class.java).none { it.nameAsString == simple } &&
            unit.findAll(TypeParameter::class.java).none { it.nameAsString == simple }) { "Shadowed type $simple" }
        unshadowed(simple, anchor)
        if (fqn.startsWith("net.neoforged.") && used.add(fqn)) {
            locate(Rule.SDK, anchor)
            plan.sdk.source(fqn)
        }
    }

    fun unshadowed(name: String, anchor: Node, declaration: Node? = null) {
        locate(Rule.SCOPE, anchor)
        // Reject even a conditionally live binding if its flow scope is uncertain.
        val candidates: List<Node> = unit.findAll(VariableDeclarator::class.java) + unit.findAll(Parameter::class.java) +
            unit.findAll(TypePatternExpr::class.java)
        for (candidate in candidates) {
            val symbol = when (candidate) {
                is VariableDeclarator -> candidate.nameAsString
                is Parameter -> candidate.nameAsString
                is TypePatternExpr -> candidate.nameAsString
                else -> continue
            }
            if (symbol != name || candidate === declaration) continue
            val method = candidate.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
            if (method != null && !method.isAncestorOf(anchor)) continue
            error("Shadowed or ambiguous lexical owner $name")
        }
    }

    fun id(expression: Expression): String {
        val value = expression.unwrap()
        if (value is StringLiteralExpr) return value.asString()
        val fieldName = when (value) {
            is NameExpr -> value.nameAsString
            is FieldAccessExpr -> {
                require(value.scope.toString() == owner.nameAsString)
                unshadowed(owner.nameAsString, value)
                value.nameAsString
            }
            else -> error("Non-constant mod id")
        }
        val field = owner.fields.single { it.variables.any { variable -> variable.nameAsString == fieldName } }
        val variable = field.variables.single()
        unshadowed(fieldName, expression, variable)
        require(field.isStatic && field.isFinal && variable.typeAsString == "String")
        return variable.initializer.get().unwrap().asStringLiteralExpr().asString()
    }

    fun guard() {
        plan.at(Rule.REFLECTION, path)
        val lookups = setOf("forName", "loadClass", "findClass", "getMethod", "getDeclaredMethod",
            "getField", "getDeclaredField", "getConstructor", "getDeclaredConstructor", "findStatic",
            "findVirtual", "findConstructor", "findSpecial", "findGetter", "findSetter", "findStaticGetter",
            "findStaticSetter", "findVarHandle", "findStaticVarHandle", "getDeclaredMethods", "getDeclaredFields",
            "getMethods", "getFields", "getConstructors", "getDeclaredConstructors")
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in lookups }) {
            locate(Rule.REFLECTION, call)
            val literal = call.arguments.firstOrNull()?.unwrap() as? StringLiteralExpr
            require(call.nameAsString in setOf("forName", "loadClass", "findClass") &&
                literal != null && literal.asString().startsWith("java.")) {
                "Unproven reflective lookup $call"
            }
        }
        require(unit.findAll(MethodReferenceExpr::class.java).none { it.identifier in lookups }) {
            "Unresolved reflective method reference"
        }
        plan.at(Rule.SCOPE, path)
        val unsupported = listOf("org.spongepowered.asm.mixin.", "com.llamalad7.mixinextras.",
            "net.neoforged.neoforge.data.", "net.minecraft.data.", "net.fabricmc.fabric.api.datagen.")
        require(unit.findAll(Name::class.java).none { name -> unsupported.any { name.asString().startsWith(it) } } &&
            unit.findAll(ClassOrInterfaceType::class.java).none { type -> unsupported.any { type.nameWithScope.startsWith(it) } } &&
            unit.findAll(FieldAccessExpr::class.java).none { expr -> unsupported.any { expr.toString().startsWith(it) } }) {
            "Mixin or data generator needs a separate registration and build contract"
        }
        require(unit.imports.none { it.nameAsString.startsWith("net.neoforged.") && (it.isAsterisk || it.isStatic) } &&
            (!active || unit.imports.none { it.isAsterisk || it.isStatic })) { "Ambiguous wildcard or static import" }
        require(!pkg.startsWith("net.neoforged") && !pkg.startsWith("net.fabricmc") &&
            pkg != "net.minecraft" && !pkg.startsWith("net.minecraft.")) {
            "Project declares SDK classes"
        }
        if (active) {
            require(unit.imports.all { imports[it.name.identifier]?.size == 1 } &&
                unit.findAll(SimpleName::class.java).none { it.identifier == "net" || it.identifier == "com" }) {
                "Conflicting imports or shadowed generated package root"
            }
        }
    }

    fun finish() {
        plan.at(Rule.VALIDATE, path)
        val neo = unit.imports.filter { it.nameAsString.startsWith("net.neoforged.") }
        for (imp in neo) {
            require(imp.nameAsString in used) { "Unconsumed NeoForge import ${imp.nameAsString}" }
            edit(imp, "", Rule.ENTRY)
        }
        val output = StringBuilder(text)
        for ((span, value) in edits.sortedByDescending { it.first.first }) output.replace(span.first, span.last + 1, value)
        plan.at(Rule.VALIDATE, path)
        val checked = if (edits.isEmpty()) unit else parse(output.toString())
        val removed = neo.map { it.name.identifier }.toSet()
        val forbidden = listOf("net.neoforged.", "net.minecraftforge.", "org.spongepowered.asm.mixin.")
        fun residual(name: String) = forbidden.any { name.startsWith(it) }
        fun unresolved(name: SimpleName): Boolean {
            if (name.identifier !in removed) return false
            val parent = name.parentNode.orElse(null)
            // A parameter in another callable may share an imported owner's
            // spelling. Its declaration and lexical uses survive byte for byte.
            if (parent is Parameter && parent.name === name) return false
            if (parent is NameExpr) {
                val method = parent.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
                if (method != null && method.parameters.any { it.nameAsString == name.identifier }) return false
            }
            return true
        }
        require(checked.findAll(Name::class.java).none { residual(it.asString()) || it.identifier in removed } &&
            checked.findAll(ClassOrInterfaceType::class.java).none { residual(it.nameWithScope) } &&
            checked.findAll(FieldAccessExpr::class.java).none { residual(it.toString().filterNot(Char::isWhitespace)) } &&
            checked.findAll(SimpleName::class.java).none(::unresolved)) {
            "Unconsumed loader symbol after migration"
        }
        if (edits.isNotEmpty()) plan.stage(path, output.toString(), Rule.ENTRY, "Apply verified Java edits")
    }
}

internal class JavaPass(private val plan: Plan, private val mod: ModInfo) {
    private val entries = linkedMapOf<String, MutableList<String>>()
    private val events = EventPass()
    private val constructors = mutableSetOf<String>()
    private val modSides = mutableSetOf<String>()

    fun migrate(): Map<String, List<String>> {
        val sources = plan.files.filter { it.startsWith(JAVA) }.map {
            plan.at(Rule.SCOPE, it)
            JavaSource(plan, it).also { file -> file.guard() }
        }
        val declared = mutableSetOf<String>()
        for (file in sources) for (type in file.unit.types) {
            plan.at(Rule.SCOPE, file.path)
            require(declared.add("${file.pkg}.${type.nameAsString}")) { "Duplicate project type" }
        }
        for (file in sources) {
            for (annotation in file.unit.findAll(AnnotationExpr::class.java)) {
                val name = annotation.nameAsString
                if (name !in setOf("Mod", "SubscribeEvent", "EventBusSubscriber")) continue
                file.locate(Rule.SCOPE, annotation)
                require(file.imports[name]?.size == 1 || "${file.pkg}.$name" in declared) {
                    "Unresolved loader annotation owner $name"
                }
            }
        }
        for (file in sources.filter { it.active }) {
            plan.at(Rule.ENTRY, file.path)
            val owner = file.owner
            require((file.imports.keys + setOf("net", "com")).none { "${file.pkg}.$it" in declared }) {
                "Same-package type shadows an import or generated package"
            }
            val entry = owner.annotations.singleOrNull { it.nameAsString in setOf("Mod", "EventBusSubscriber") }
            require(entry != null) { "Missing or ambiguous NeoForge entrypoint" }
            val subscriber = entry.nameAsString == "EventBusSubscriber"
            file.bind(if (subscriber) SUBSCRIBER else MOD, entry)
            val args = arguments(entry)
            val key = if (subscriber) "modid" else "value"
            val side = if (subscriber) "value" else "dist"
            file.locate(Rule.ENTRY, entry)
            require(args.keys.all { it == key || it == side } && file.id(args.getValue(key)) == mod.id) {
                "Missing or conflicting mod id or unsupported annotation argument"
            }
            val client = args[side]?.let {
                file.bind(DIST, it)
                file.locate(Rule.CLIENT, it)
                val dist = it.unwrap()
                require(dist is FieldAccessExpr && dist.nameAsString == "CLIENT" &&
                    dist.scope is NameExpr && dist.scope.asNameExpr().nameAsString == "Dist") { "Unsupported distribution" }
                true
            } ?: false
            val rule = if (client) Rule.CLIENT else Rule.ENTRY
            if (!client) {
                file.locate(Rule.CLIENT, entry)
                require(file.unit.imports.none { it.nameAsString.startsWith("net.minecraft.client.") } &&
                    file.unit.findAll(ClassOrInterfaceType::class.java).none { it.nameWithScope.startsWith("net.minecraft.client.") } &&
                    file.unit.findAll(FieldAccessExpr::class.java).none { it.toString().startsWith("net.minecraft.client.") }) {
                    "Common entrypoint directly references client classes"
                }
            }
            file.edit(entry, "", rule)
            val calls = if (subscriber) {
                // Subscribers are class registrations. Never instantiate them, even
                // if they have a public constructor that unconditionally throws.
                events.subscriber(file, client)
            } else {
                configureMod(file, client)
                listOf("new ${owner.nameAsString}();")
            }
            emit(file, calls, client, subscriber, declared)
        }
        plan.at(Rule.ENTRY, TOML)
        require("main" in modSides) {
            "Expected exactly one common @Mod"
        }
        for (file in sources) {
            plan.at(Rule.SCOPE, file.path)
            require(file.unit.findAll(ObjectCreationExpr::class.java).none { it.type.nameAsString in constructors } &&
                file.unit.findAll(ClassOrInterfaceDeclaration::class.java).none { type ->
                    type.extendedTypes.any { it.nameAsString in constructors }
                } &&
                file.unit.findAll(MethodReferenceExpr::class.java).none { it.identifier == "new" &&
                    it.scope.toString().substringAfterLast('.') in constructors }) { "External caller of rewritten constructor" }
            events.checkReferences(file, sources)
            file.finish()
        }
        return entries
    }

    private fun arguments(annotation: AnnotationExpr): Map<String, Expression> = when (annotation) {
        is SingleMemberAnnotationExpr -> mapOf("value" to annotation.memberValue)
        is NormalAnnotationExpr -> annotation.pairs.associate { it.nameAsString to it.value }.also {
            require(it.size == annotation.pairs.size) { "Duplicate annotation argument" }
        }
        else -> error("Missing explicit mod identity")
    }

    private fun configureMod(file: JavaSource, client: Boolean) {
        val owner = file.owner
        val ctors = owner.constructors
        if (ctors.isEmpty()) return
        val ctor: ConstructorDeclaration = ctors.single()
        require(ctor.isPublic && ctor.thrownExceptions.isEmpty() && ctor.typeParameters.isEmpty() &&
            ctor.parameters.size <= 1) { "Unsupported @Mod constructor" }
        val listeners = events.listeners(file, ctor, client)
        if (ctor.parameters.isNotEmpty()) {
            val bus = ctor.parameters.single()
            require(!client && bus.typeAsString == "IEventBus" && !bus.isVarArgs && bus.annotations.isEmpty()) {
                "Only the common mod bus can be consumed"
            }
            file.bind("net.neoforged.bus.api.IEventBus", bus)
            RegistryPass(file, mod).migrate(ctor, bus, listeners)
            file.edit(bus, "", Rule.REGISTRY)
            constructors.add(owner.nameAsString)
        }
    }

    private fun emit(file: JavaSource, calls: List<String>, client: Boolean, subscriber: Boolean, declared: Set<String>) {
        val side = if (client) "client" else "main"
        val rule = if (client) Rule.CLIENT else Rule.ENTRY
        if (!subscriber) require(modSides.add(side)) { "Multiple @Mod entries for $side" }
        val api = if (client) "ClientModInitializer" else "ModInitializer"
        val method = if (client) "onInitializeClient" else "onInitialize"
        val suffix = if (subscriber) "FabricSubscriber" else "FabricModInitializer"
        val name = file.owner.nameAsString + suffix
        val dest = file.path.removeSuffix(".java") + suffix + ".java"
        plan.at(Rule.SDK, file.path)
        plan.sdk.target("net.fabricmc.api.$api", method, "()V")
        val output = """
            package ${file.pkg};

            public final class $name implements net.fabricmc.api.$api {
                @Override
                public void $method() {
                    ${calls.joinToString("\n                    ")}
                }
            }
        """.trimIndent() + "\n"
        plan.at(rule, dest)
        require("${file.pkg}.$name" !in declared) { "Generated initializer name already declared: $name" }
        parse(output)
        plan.stage(dest, output, rule, "Generate $side initializer for ${file.owner.nameAsString}", create = true)
        val names = entries.getOrPut(side) { mutableListOf() }
        if (subscriber) names.add("${file.pkg}.$name") else names.add(0, "${file.pkg}.$name")
    }
}

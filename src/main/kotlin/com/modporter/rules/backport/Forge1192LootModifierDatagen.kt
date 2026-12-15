package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.PlannedChangesAwarePass
import java.nio.file.Path

/** Advance only the genuine Forge GlobalLootModifierProvider constructor and registration pair. */
internal object Forge1192LootModifierDatagen : Forge1192DatagenSourcePass, PlannedChangesAwarePass {
    override val name = "Forge 1.19.2 native loot modifier provider ownership"
    override val order = 28
    private const val pack = "net.minecraft.data.PackOutput"
    private const val generator = "net.minecraft.data.DataGenerator"
    private const val event = "net.minecraftforge.data.event.GatherDataEvent"
    private const val provider = "net.minecraftforge.common.data.GlobalLootModifierProvider"

    private data class Unit(val path: Path, val text: String, val ast: CompilationUnit, val owner: ClassOrInterfaceDeclaration) {
        val pkg get() = ast.packageDeclaration.orElseThrow().nameAsString
        val name get() = owner.nameAsString
        val fqn get() = "$pkg.$name"
        fun import(fqn: String) = ast.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }
    }
    private data class Edit(val first: Int, val last: Int, val after: String)
    private data class Binding(
        val unit: Unit, val output: VariableDeclarator, val argument: NameExpr, val generator: NameExpr,
        val guarded: Boolean
    )

    // The two native providers invoke start() but their run contracts differ.
    // Do not translate an authored scheduler, cache key or constructor factory.
    private fun inferredWriter(p: Unit, call: ExplicitConstructorInvocationStmt): Boolean {
        val type = p.owner
        val domain = call.arguments[1]
        val start = type.getMethodsByName("start").singleOrNull() ?: return false
        if (!type.isFinal || !domain.isStringLiteralExpr || !domain.asStringLiteralExpr().value.matches(Regex("[a-z0-9_.-]+")) ||
            type.getMethodsByName("run").isNotEmpty() || type.getMethodsByName("getName").isNotEmpty() ||
            start.isStatic || !start.type.isVoidType || start.parameters.isNotEmpty() || start.body.isEmpty ||
            (!start.isProtected && !start.isPublic)) return false
        return p.ast.findAll(ObjectCreationExpr::class.java).none { it.type.nameAsString == p.name } &&
            p.ast.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).none {
                it.identifier == "new" && it.scope.toString().substringAfterLast('.') == p.name
            }
    }

    override fun analyze(projectDir: Path, precedingResults: List<PassResult>): PassResult =
        stage(projectDir, Forge1192DatagenSourcePass.readSources(projectDir), precedingResults, null)

    override fun stage(root: Path, content: Map<Path, String>, publish: (Map<Path, String>) -> kotlin.Unit): PassResult =
        stage(root, content, emptyList(), publish)

    internal fun stage(
        root: Path, content: Map<Path, String>, buildPlans: List<PassResult>,
        publish: ((Map<Path, String>) -> kotlin.Unit)?
    ): PassResult {
        val main = root.resolve("src/main/java")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val units = linkedMapOf<Path, Unit>()
        val edits = linkedMapOf<Path, MutableList<Edit>>()
        val changes = mutableListOf<Change>()
        fun reject(file: Path, why: String) = PassResult(name, emptyList(), errors = listOf("Unproved loot modifier datagen ($why): $file"))
        fun parse(path: Path, source: String): Unit? {
            val result = parser.parse(source)
            val ast = result.result.orElse(null) ?: return null
            if (!result.isSuccessful || ast.packageDeclaration.isEmpty) return null
            val cls = ast.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
            val entry = Unit(path, source, ast, cls)
            return entry.takeIf { main.relativize(path).toString().replace('\\', '/') == entry.fqn.replace('.', '/') + ".java" }
        }
        fun edit(u: Unit, node: Node, after: String, expected: String): Boolean {
            val range = node.range.orElse(null) ?: return false
            val lines = u.text.split('\n')
            val from = lines.take(range.begin.line - 1).sumOf { it.length + 1 } + range.begin.column - 1
            val to = lines.take(range.end.line - 1).sumOf { it.length + 1 } + range.end.column
            if (from !in 0 until to || to > u.text.length || u.text.substring(from, to).replace("\r\n", "\n") != expected)
                return false
            edits.getOrPut(u.path) { mutableListOf() } += Edit(from, to, after)
            return true
        }
        val providers = mutableListOf<Unit>()
        for ((file, text) in content) {
            if (provider !in text || pack !in text) continue
            val src = parse(file, text) ?: return reject(file, "owned Java file")
            if (src.import(provider) == null || src.owner.extendedTypes.singleOrNull()?.asString() != "GlobalLootModifierProvider") continue
            if (src.import(pack) == null) return reject(file, "actual vanilla owner")
            providers += src
            units[file] = src
        }
        if (providers.isEmpty()) return PassResult(name, emptyList())
        if (providers.groupBy { it.name }.values.any { it.size != 1 }) return reject(main, "ambiguous provider names")
        val sourcePackages = content.keys.map { main.relativize(it.parent).toString().replace('\\', '/').replace('/', '.') }.toSet()
        fun resolves(u: Unit, p: Unit, creation: ObjectCreationExpr): Boolean {
            val type = creation.type.nameWithScope
            if (type == p.fqn) return true
            if (type != p.name) return false
            val explicit = u.ast.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == p.name }
            if (explicit.isNotEmpty()) return explicit.singleOrNull()?.nameAsString == p.fqn
            if (u.pkg == p.pkg) return true
            val wildcard = u.ast.imports.filter { !it.isStatic && it.isAsterisk }.map { it.nameAsString }
            return p.pkg in wildcard && wildcard.all { it in sourcePackages } &&
                content.keys.count { it.fileName.toString() == "${p.name}.java" } == 1
        }
        val bindings = mutableListOf<Binding>()
        for (p in providers) {
            val ctor = p.owner.constructors.singleOrNull() ?: return reject(p.path, "one constructor")
            val arg = ctor.parameters.singleOrNull()?.takeIf { it.type.asString() == "PackOutput" } ?: return reject(p.path, "one PackOutput argument")
            val superCall = ctor.body.statements.singleOrNull() as? ExplicitConstructorInvocationStmt ?: return reject(p.path, "only a native super forward")
            if (superCall.isThis || superCall.expression.isPresent || superCall.arguments.size != 2 ||
                (superCall.arguments[0] as? NameExpr)?.nameAsString != arg.nameAsString ||
                p.ast.findAll(NameExpr::class.java).count { it.nameAsString == arg.nameAsString } != 1 ||
                p.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "PackOutput" } != 1 ||
                p.ast.imports.any { it.name.identifier == "DataGenerator" }) return reject(p.path, "closed native owner")
            if (!Forge1192DatagenOutputBinding.introducesGeneratorSafely(p.ast, p.text))
                return reject(p.path, "preserve existing DataGenerator bindings")
            val localBindings = mutableListOf<Binding>()
            for ((file, text) in content) {
                if (p.name !in text || file == p.path) continue
                val u = units[file] ?: (parse(file, text) ?: return reject(file, "prove provider references")).also { units[file] = it }
                if (u.ast.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any {
                        it.identifier == "new" && it.scope.toString().substringAfterLast('.') == p.name
                    }) return reject(file, "unknown constructor reference")
                for (creation in u.ast.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == p.name }) {
                    if (!resolves(u, p, creation)) return reject(file, "actual provider class owner")
                    val inferred = u.import(pack) == null
                    if (u.import(event) == null || (!inferred && u.import(generator) == null) ||
                        creation.anonymousClassBody.isPresent) return reject(file, "actual launcher owners")
                    val contained = creation.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                        ?: return reject(file, "one event handler")
                    val eventParameter = contained.parameters.singleOrNull()?.takeIf { it.type.asString() == "GatherDataEvent" }
                        ?: return reject(file, "actual Forge event")
                    val register = creation.parentNode.orElse(null) as? MethodCallExpr ?: return reject(file, "registered directly")
                    val gen = register.scope.orElse(null) as? NameExpr ?: return reject(file, "actual DataGenerator receiver")
                    val flag = register.arguments.firstOrNull()
                    val guard = flag is BooleanLiteralExpr || (flag as? MethodCallExpr)?.let {
                        it.scope.orElse(null)?.toString() == eventParameter.nameAsString && it.arguments.isEmpty() &&
                            it.nameAsString in setOf("includeClient", "includeServer")
                    } == true
                    if ((!guard && flag !is NameExpr) || register.nameAsString != "addProvider" ||
                        register.arguments.size != 2 ||
                        register.arguments[1] !== creation || (register.parentNode.orElse(null) !is ExpressionStmt))
                        return reject(file, "preserve native include gate")
                    val argUse = creation.arguments.singleOrNull() as? NameExpr ?: return reject(file, "one owned PackOutput variable")
                    val body = contained.body.orElse(null) ?: return reject(file, "event handler body")
                    val server = Forge1192DatagenOutputBinding.wholeSingleOutputArm(contained, creation)
                    val scope = server ?: body
                    val local = scope.statements.filterIsInstance<ExpressionStmt>().map { it.expression }
                        .filter { it.isVariableDeclarationExpr }.flatMap { it.asVariableDeclarationExpr().variables }
                    val generatorDecl = Forge1192DatagenOutputBinding.launcherLocal(u.ast, local, gen, generator, inferred)
                    val output = local.singleOrNull { it.nameAsString == argUse.nameAsString &&
                        (if (inferred) it.type.isVarType else it.type.asString() == "PackOutput") }
                    if (generatorDecl?.initializer?.orElse(null)?.toString() != "${eventParameter.nameAsString}.getGenerator()" ||
                        output?.initializer?.orElse(null)?.toString() != "${gen.nameAsString}.getPackOutput()")
                        return reject(file, "owned Forge launcher locals")
                    if (flag is NameExpr && Forge1192DatagenOutputBinding.sampledArgument(
                            body, requireNotNull(generatorDecl), requireNotNull(output),
                            eventParameter.nameAsString, u.text) !== flag)
                        return reject(file, "preserve native include gate")
                    // This constructor has the same single-output shape as LanguageProvider.
                    val stable = if (server != null)
                        Forge1192DatagenOutputBinding.stableSingleOutputArm(contained, creation, generatorDecl, output, server)
                    else if (inferred)
                        Forge1192DatagenOutputBinding.stableInferredLanguage(contained, creation, generatorDecl, output)
                    else Forge1192DatagenOutputBinding.stable(contained, creation, generatorDecl, output)
                    if (!stable) return Forge1192DatagenOutputBinding.refuse(name, "forge1192-loot-modifier-provider", file, creation)
                    if (Forge1192DatagenOutputBinding.referencesOutputGetter(root, contained, gen, u.import(generator) != null))
                        return reject(file, "unmigrated getPackOutput method reference")
                    if (!inferred && Forge1192DatagenOutputBinding.extraOutputInvocation(
                            root, contained, requireNotNull(generatorDecl), requireNotNull(output), scope))
                        return reject(file, "unmigrated getPackOutput invocation")
                    if (inferred || flag is NameExpr || server != null) {
                        val sdk = setOf(generator, pack, event, provider)
                        val reason = when {
                            server != null -> "closed native owners and one guarded loot output"
                            flag is NameExpr -> "closed native owners and one direct sampled loot output"
                            else -> "closed native owners and one direct inferred loot output"
                        }
                        if (providers.size != 1 || arg.isVarArgs || !inferredWriter(p, superCall)) return reject(file, reason)
                        val closed = if (server != null || flag is NameExpr)
                            Forge1192DatagenOutputBinding.closedSingleOutput(
                                root, p.ast, u.ast, creation, sdk, scope, requireNotNull(output), argUse, buildPlans)
                        else Forge1192DatagenOutputBinding.closedInferredLauncher(
                            root, p.ast, u.ast, creation, sdk, buildPlans) &&
                            Forge1192DatagenOutputBinding.onlyInferredReads(u.ast, requireNotNull(output), listOf(argUse))
                        if (!closed) return reject(file, reason)
                    }
                    localBindings += Binding(u, requireNotNull(output), argUse, gen, guarded = server != null)
                }
            }
            if (localBindings.size != 1) return reject(p.path, "unique incoming provider construction")
            bindings += localBindings
            if (!edit(p, p.import(pack)!!.name, generator, pack) || !edit(p, arg.type, "DataGenerator", "PackOutput"))
                return reject(p.path, "exact constructor edits")
            changes += Change(p.path, arg.range.orElseThrow().begin.line, "Transfer a genuine Forge loot modifier provider to native DataGenerator",
                "PackOutput", "DataGenerator", Confidence.HIGH, "forge1192-loot-modifier-provider")
        }
        // The original output read can fail before includeServer, or dispatch
        // to an override. Check it even when another provider owns the last
        // use of the local, before publishing either side of the registration.
        val dispatch = Forge1192DatagenOutputBinding.outputConflict(root, providers.singleOrNull()?.name,
            bindings.singleOrNull()?.unit?.ast, buildPlans)
        if (dispatch != null) return reject(bindings.first().unit.path, "preserve generator dispatch: $dispatch")
        for ((u, grouped) in bindings.groupBy { it.unit }) {
            for ((_, output, argument, gen) in grouped) {
                if (!edit(u, argument, gen.nameAsString, output.nameAsString)) return reject(u.path, "exact constructor argument")
                changes += Change(u.path, argument.range.orElseThrow().begin.line, "Keep the original addProvider gate and native output root",
                    output.nameAsString, gen.nameAsString, Confidence.HIGH, "forge1192-loot-modifier-provider")
            }
            val localOutputs = grouped.groupBy { it.output }
            if (localOutputs.size == 1) {
                val (out, uses) = localOutputs.entries.single()
                if (out.type.isVarType) {
                    val declaration = out.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt
                        ?: return reject(u.path, "standalone inferred output")
                    // The closed arm owns this exact, single declaration. Keep the generator,
                    // including its own modifiers, on the original true edge. Never consume a
                    // prefix outside the statement or opt an eager registration into this rule.
                    val use = uses.singleOrNull() ?: return reject(u.path, "one inferred output consumer")
                    val prefix = if (use.guarded && declaration.expression.asVariableDeclarationExpr().isFinal)
                        "final var" else "var"
                    val expected = "$prefix ${out.nameAsString} = ${use.generator.nameAsString}.getPackOutput();"
                    if (!edit(u, declaration, "", expected)) return reject(u.path, "exact inferred output declaration")
                    continue
                }
                if (Forge1192DatagenOutputBinding.onlyPlainReads(u.ast, out.nameAsString, uses.size) &&
                    u.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "PackOutput" } == 1) {
                    val declaration = out.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt
                        ?: return reject(u.path, "exact PackOutput declaration")
                    val import = u.import(pack) ?: return reject(u.path, "one PackOutput import")
                    if (!edit(u, declaration, "", declaration.toString()) ||
                        !edit(u, import, "", "import $pack;")) return reject(u.path, "exact unused output edits")
                }
            }
        }
        val output = linkedMapOf<Path, String>()
        for ((file, replacements) in edits) {
            val before = content.getValue(file)
            val ordered = replacements.sortedByDescending { it.first }
            if (ordered.zipWithNext().any { (a, b) -> b.last > a.first }) return reject(file, "overlapping owner edits")
            var updated = before
            for ((from, to, value) in ordered) updated = updated.replaceRange(from, to, value)
            if (parse(file, updated) == null) return reject(file, "generated Java parse")
            output[file] = updated
        }
        publish?.invoke(output)
        return PassResult(name, changes)
    }
}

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

/** Advance only the genuine Forge SoundDefinitionsProvider constructor and registration pair. */
internal object Forge1192SoundDefinitionsDatagen : Forge1192DatagenSourcePass, PlannedChangesAwarePass {
    override val name = "Forge 1.19.2 native sound definitions provider ownership"
    override val order = 24
    private const val pack = "net.minecraft.data.PackOutput"
    private const val generator = "net.minecraft.data.DataGenerator"
    private const val event = "net.minecraftforge.data.event.GatherDataEvent"
    private const val helper = "net.minecraftforge.common.data.ExistingFileHelper"
    private const val provider = "net.minecraftforge.common.data.SoundDefinitionsProvider"

    private data class Unit(val path: Path, val text: String, val ast: CompilationUnit, val owner: ClassOrInterfaceDeclaration) {
        val pkg get() = ast.packageDeclaration.orElseThrow().nameAsString
        val name get() = owner.nameAsString
        val fqn get() = "$pkg.$name"
        fun import(fqn: String) = ast.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }
    }
    private data class Edit(val first: Int, val last: Int, val after: String)
    private data class Binding(
        val unit: Unit, val output: VariableDeclarator, val argument: NameExpr,
        val generator: NameExpr, val captured: NameExpr?
    )

    // Model precedes Sound at the same priority. Replay a real prior plan
    // against the unchanged sources, never discount an argument by name.
    override fun analyze(projectDir: Path, precedingResults: List<PassResult>): PassResult {
        val raw = Forge1192DatagenSourcePass.readSources(projectDir)
        val plans = precedingResults.filter { it.passName == Forge1192ModelProvidersDatagen.name }
        if (plans.all { it.changes.isEmpty() } || raw.values.none { provider in it && pack in it })
            return stage(projectDir, raw, precedingResults) {}
        val projected = Forge1192DatagenSourcePass.project(projectDir, raw, plans, precedingResults)
            ?: return PassResult(name, emptyList(), errors = listOf("Stale or overlapping model plans before sound definitions"))
        return stage(projectDir, projected, precedingResults) {}
    }

    override fun stage(root: Path, content: Map<Path, String>, publish: (Map<Path, String>) -> kotlin.Unit): PassResult =
        stage(root, content, emptyList(), publish)

    internal fun stage(
        root: Path, content: Map<Path, String>, prior: List<PassResult>,
        publish: (Map<Path, String>) -> kotlin.Unit
    ): PassResult {
        val main = root.resolve("src/main/java")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val units = linkedMapOf<Path, Unit>()
        val edits = linkedMapOf<Path, MutableList<Edit>>()
        val changes = mutableListOf<Change>()
        fun reject(file: Path, why: String) = PassResult(name, emptyList(), errors = listOf("Unproved sound definitions datagen ($why): $file"))
        fun parse(path: Path, source: String): Unit? {
            val result = parser.parse(source)
            val ast = result.result.orElse(null) ?: return null
            if (!result.isSuccessful || ast.packageDeclaration.isEmpty) return null
            val cls = ast.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
            val entry = Unit(path, source, ast, cls)
            return entry.takeIf { main.relativize(path).toString().replace('\\', '/') == entry.fqn.replace('.', '/') + ".java" }
        }
        fun edit(u: Unit, node: Node, after: String, expected: String, flexibleWhitespace: Boolean = false): Boolean {
            val range = node.range.orElse(null) ?: return false
            val lines = u.text.split('\n')
            val from = lines.take(range.begin.line - 1).sumOf { it.length + 1 } + range.begin.column - 1
            val to = lines.take(range.end.line - 1).sumOf { it.length + 1 } + range.end.column
            if (from !in 0 until to || to > u.text.length) return false
            val token = u.text.substring(from, to).replace("\r\n", "\n")
            if (token != expected && (!flexibleWhitespace ||
                        token.filterNot(Char::isWhitespace) != expected.filterNot(Char::isWhitespace))) return false
            edits.getOrPut(u.path) { mutableListOf() } += Edit(from, to, after)
            return true
        }
        val providers = mutableListOf<Unit>()
        for ((file, text) in content) {
            if (provider !in text || pack !in text) continue
            val src = parse(file, text) ?: return reject(file, "owned Java file")
            if (src.import(provider) == null || src.owner.extendedTypes.singleOrNull()?.asString() != "SoundDefinitionsProvider") continue
            if (src.import(pack) == null || src.import(helper) == null) return reject(file, "actual native owners")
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
            if (ctor.parameters.map { it.type.asString() }!=listOf("PackOutput","ExistingFileHelper"))
                return reject(p.path,"exact native SoundDefinitionsProvider constructor")
            val (arg,help)=ctor.parameters
            val definitions=p.owner.getMethodsByName("registerSounds").singleOrNull()
            if(definitions==null || definitions.isStatic || definitions.parameters.isNotEmpty() ||
                !definitions.type.isVoidType || definitions.body.isEmpty || definitions.annotations.none { it.nameAsString=="Override" } ||
                p.owner.getMethodsByName("run").isNotEmpty() || p.owner.getMethodsByName("getName").isNotEmpty())
                return reject(p.path,"preserve exact native validation and output writer")
            if(p.ast.findAll(ObjectCreationExpr::class.java).any { it.type.nameAsString==p.name } ||
                p.ast.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any {
                    it.identifier=="new" && it.scope.toString().substringAfterLast('.')==p.name
                }) return reject(p.path,"unproved local construction")
            val superCall = ctor.body.statements.singleOrNull() as? ExplicitConstructorInvocationStmt ?: return reject(p.path, "only a native super forward")
            if (superCall.isThis || superCall.expression.isPresent || superCall.arguments.size != 3 ||
                (superCall.arguments[0] as? NameExpr)?.nameAsString != arg.nameAsString ||
                (superCall.arguments[2] as? NameExpr)?.nameAsString != help.nameAsString ||
                p.ast.findAll(NameExpr::class.java).count { it.nameAsString==help.nameAsString }!=1 ||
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
                    if (inferred && (providers.size != 1 || !p.owner.isFinal || !superCall.arguments[1].isStringLiteralExpr))
                        return reject(file, "one final sound writer with a literal namespace")
                    if ((inferred && u.ast.findAll(VariableDeclarator::class.java).none { it.type.isVarType }) ||
                        u.import(event) == null || (!inferred && (u.import(generator) == null || u.import(helper) == null)) ||
                        creation.anonymousClassBody.isPresent) return reject(file, "actual launcher owners")
                    val contained = creation.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                        ?: return reject(file, "one event handler")
                    val eventParameter = contained.parameters.singleOrNull()?.takeIf { it.type.asString() == "GatherDataEvent" }
                        ?: return reject(file, "actual Forge event")
                    val register = creation.parentNode.orElse(null) as? MethodCallExpr ?: return reject(file, "registered directly")
                    val gen = register.scope.orElse(null) as? NameExpr ?: return reject(file, "actual DataGenerator receiver")
                    // Always use the supplied projection, not the unmodified files on disk.
                    val projection: (String) -> CompilationUnit? = { type ->
                        val peer = u.path.resolveSibling("$type.java")
                        content[peer]?.let { parse(peer, it)?.ast }
                    }
                    val flag = register.arguments.firstOrNull()
                    val guard = flag is BooleanLiteralExpr || (flag as? MethodCallExpr)?.let {
                        it.scope.orElse(null)?.toString() == eventParameter.nameAsString && it.arguments.isEmpty() &&
                            it.nameAsString in setOf("includeClient", "includeServer")
                    } == true || (flag is NameExpr && providers.size == 1 &&
                        (Forge1192DatagenOutputBinding.capturedClientFlag(
                            root, p.ast, u.ast, creation, flag, setOf(p.name), plans = prior) ||
                            Forge1192DatagenOutputBinding.capturedClientFlag(
                                root, p.ast, u.ast, creation, flag, setOf(p.name), handoff = true,
                                projection = projection, plans = prior)))
                    if (!guard || register.nameAsString != "addProvider" || register.arguments.size != 2 ||
                        register.arguments[1] !== creation || (register.parentNode.orElse(null) !is ExpressionStmt))
                        return reject(file, "preserve native include gate")
                    if(creation.arguments.size!=2) return reject(file,"two native provider inputs")
                    val argUse = creation.arguments[0] as? NameExpr ?: return reject(file,"owned PackOutput variable")
                    val helperUse = creation.arguments[1] as? NameExpr ?: return reject(file,"owned ExistingFileHelper variable")
                    val arm = Forge1192DatagenOutputBinding.wholeClientArm(contained, creation)
                    val body = arm ?: contained.body.orElse(null) ?: return reject(file, "event handler body")
                    val local = body.statements.filterIsInstance<ExpressionStmt>().map { it.expression }
                        .filter { it.isVariableDeclarationExpr }.flatMap { it.asVariableDeclarationExpr().variables }
                    val generatorDecl = Forge1192DatagenOutputBinding.launcherLocal(u.ast, local, gen, generator, inferred)
                    val output = local.singleOrNull { it.nameAsString == argUse.nameAsString &&
                        (if (inferred) it.type.isVarType else it.type.asString() == "PackOutput") }
                    val helperDecl = Forge1192DatagenOutputBinding.launcherLocal(u.ast, local, helperUse, helper, inferred)
                    if (generatorDecl?.initializer?.orElse(null)?.toString() != "${eventParameter.nameAsString}.getGenerator()" ||
                        output?.initializer?.orElse(null)?.toString() != "${gen.nameAsString}.getPackOutput()" ||
                        helperDecl?.initializer?.orElse(null)?.toString()!="${eventParameter.nameAsString}.getExistingFileHelper()")
                        return reject(file, "owned Forge launcher locals")
                    val stable = when {
                        arm != null -> Forge1192DatagenOutputBinding.stableClientArm(
                            contained, creation, generatorDecl, output, helperDecl, arm)
                        inferred -> Forge1192DatagenOutputBinding.stableInferredModel(
                            contained, creation, generatorDecl, output, helperDecl)
                        else -> Forge1192DatagenOutputBinding.stable(contained, creation, generatorDecl, output, helperDecl)
                    }
                    if (!stable) return Forge1192DatagenOutputBinding.refuse(name, "forge1192-sound-definitions-provider", file, creation)
                    if (Forge1192DatagenOutputBinding.referencesOutputGetter(root, contained, gen, u.import(generator) != null))
                        return reject(file, "unmigrated getPackOutput method reference")
                    if (!inferred && Forge1192DatagenOutputBinding.extraOutputInvocation(
                            root, contained, requireNotNull(generatorDecl), requireNotNull(output), body))
                        return reject(file, "unmigrated getPackOutput invocation")
                    if (arm != null) {
                        if (providers.size != 1 || !superCall.arguments[1].isStringLiteralExpr ||
                            !Forge1192DatagenOutputBinding.closedClientArm(
                                root, p.ast, u.ast, creation, requireNotNull(output), arm, projection, prior))
                            return reject(file, "closed client sound registration and local output")
                    } else if (inferred) {
                        val sdk = setOf(generator, pack, event, helper, provider)
                        val closed = Forge1192DatagenOutputBinding.closedInferredSoundLauncher(
                            root, p.ast, u.ast, creation, sdk, projection, prior)
                        if (!closed || !Forge1192DatagenOutputBinding.onlyInferredReads(
                                u.ast, requireNotNull(output), listOf(argUse)))
                            return reject(file, "closed native owners and one direct inferred sound output")
                    }
                    // Only capturedClientFlag admits a named guard above.
                    localBindings += Binding(u, requireNotNull(output), argUse, gen, flag as? NameExpr)
                }
            }
            if (localBindings.size != 1) return reject(p.path, "unique incoming provider construction")
            bindings += localBindings
            if (!edit(p, p.import(pack)!!.name, generator, pack) || !edit(p, arg.type, "DataGenerator", "PackOutput"))
                return reject(p.path, "exact constructor edits")
            changes += Change(p.path, arg.range.orElseThrow().begin.line, "Transfer the genuine sound validator to native DataGenerator with the same ExistingFileHelper",
                "PackOutput", "DataGenerator", Confidence.HIGH, "forge1192-sound-definitions-provider")
        }
        // Also check the original root when a sibling owns the last read.
        // Never publish just one side of a shared client registration.
        val dispatch = Forge1192DatagenOutputBinding.outputConflict(root, providers.singleOrNull()?.name,
            bindings.singleOrNull()?.unit?.ast, prior)
        if (dispatch != null) return reject(bindings.first().unit.path, "preserve generator dispatch: $dispatch")
        for ((u, grouped) in bindings.groupBy { it.unit }) {
            for ((_, output, argument, gen) in grouped) {
                if (!edit(u, argument, gen.nameAsString, output.nameAsString)) return reject(u.path, "exact constructor argument")
                changes += Change(u.path, argument.range.orElseThrow().begin.line, "Keep the original addProvider gate and native output root",
                    output.nameAsString, gen.nameAsString, Confidence.HIGH, "forge1192-sound-definitions-provider")
            }
            val inferred = grouped.singleOrNull()?.takeIf { it.output.type.isVarType }
            if (inferred != null) {
                val declaration = inferred.output.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt
                    ?: return reject(u.path, "standalone inferred sound output")
                val expected = Forge1192DatagenOutputBinding.inferredClientDeclaration(
                    inferred.output, inferred.generator, inferred.argument, inferred.captured)
                    ?: return reject(u.path, "exact inferred sound output declaration")
                if (!edit(u, declaration, "", expected, flexibleWhitespace = true))
                    return reject(u.path, "exact inferred sound output declaration")
                continue
            }
            val localOutputs = grouped.groupBy { it.output }
            if (localOutputs.size == 1) {
                val (out, uses) = localOutputs.entries.single()
                if (Forge1192DatagenOutputBinding.onlyPlainReads(u.ast, out.nameAsString, uses.size) &&
                    u.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "PackOutput" } == 1) {
                    val declaration = out.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt
                        ?: return reject(u.path, "exact PackOutput declaration")
                    val import = u.import(pack) ?: return reject(u.path, "one PackOutput import")
                    if (!edit(u, declaration, "", declaration.toString(), flexibleWhitespace = true) ||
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
        publish(output)
        return PassResult(name, changes)
    }
}

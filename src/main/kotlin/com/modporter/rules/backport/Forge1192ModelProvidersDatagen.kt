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
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.PlannedChangesAwarePass
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/** Advance only the genuine direct Forge item-model, block-state and language constructor and registration pairs. */
internal object Forge1192ModelProvidersDatagen : Forge1192DatagenSourcePass, PlannedChangesAwarePass {
    override val name = "Forge 1.19.2 native model provider ownership"
    override val order = 24
    private const val pack = "net.minecraft.data.PackOutput"
    private const val generator = "net.minecraft.data.DataGenerator"
    private const val event = "net.minecraftforge.data.event.GatherDataEvent"
    private const val helper = "net.minecraftforge.common.data.ExistingFileHelper"
    private val providersToHook = mapOf(
        "net.minecraftforge.client.model.generators.ItemModelProvider" to "registerModels",
        "net.minecraftforge.client.model.generators.BlockStateProvider" to "registerStatesAndModels",
        "net.minecraftforge.common.data.LanguageProvider" to "addTranslations",
    )

    private data class Unit(val path: Path, val text: String, val ast: CompilationUnit, val owner: ClassOrInterfaceDeclaration) {
        val pkg get() = ast.packageDeclaration.orElseThrow().nameAsString
        val name get() = owner.nameAsString
        val fqn get() = "$pkg.$name"
        fun import(fqn: String) = ast.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }
    }
    private fun nativeOwner(u: Unit) = providersToHook.entries.singleOrNull { (fqn, _) ->
        u.import(fqn) != null && u.owner.extendedTypes.singleOrNull()?.asString() == fqn.substringAfterLast('.') &&
            u.ast.findAll(ClassOrInterfaceDeclaration::class.java).none { it.nameAsString == fqn.substringAfterLast('.') }
    }
    private data class Edit(val first: Int, val last: Int, val after: String)
    private data class Binding(
        val unit: Unit, val output: VariableDeclarator, val argument: NameExpr, val generator: NameExpr,
        val typedClientPair: Boolean, val modelArm: BlockStmt?, val captured: NameExpr?
    )

    private fun closedInferredModel(root: Path, provider: Unit, launcher: Unit, creation: ObjectCreationExpr,
        prior: List<PassResult>): Boolean {
        val ancestor = nativeOwner(provider) ?: return false
        val sdk = when (ancestor.value) {
            "registerModels", "registerStatesAndModels" -> setOf(generator, pack, event, helper, ancestor.key)
            "addTranslations" -> setOf(generator, pack, event, ancestor.key)
            else -> return false
        }
        return Forge1192DatagenOutputBinding.closedInferredLauncher(root, provider.ast, launcher.ast, creation, sdk, prior)
    }

    // A final reader belongs to the next pass only when it is the first
    // constructor argument and every other occurrence is already accounted for.
    // The Sound planner still has to prove that reader before publication.
    private fun oneRemainingInput(binding: Binding, inputs: List<NameExpr>): Boolean {
        val use = binding.unit.ast.findAll(NameExpr::class.java).singleOrNull { node ->
            node.nameAsString == binding.output.nameAsString && inputs.none { it === node }
        } ?: return false
        val other = use.parentNode.orElse(null) as? ObjectCreationExpr ?: return false
        return other.arguments.size == 2 && other.arguments[0] === use &&
            Forge1192DatagenOutputBinding.onlyInferredReads(binding.unit.ast, binding.output, inputs + use)
    }

    private fun completesWithSound(root: Path, projected: Map<Path, String>, binding: Binding,
        prior: List<PassResult>): Boolean {
        var post: Map<Path, String> = emptyMap()
        val checked = Forge1192SoundDefinitionsDatagen.stage(root, projected, prior) { post = it }
        val call = checked.changes.singleOrNull { it.file == binding.unit.path } ?: return false
        return checked.errorCount == 0 && checked.skipped.isEmpty() && checked.fallbacks.isEmpty() &&
            checked.changeCount == 2 && checked.changes.all { it.ruleId == "forge1192-sound-definitions-provider" } &&
            post.keys == checked.changes.map { it.file }.toSet() &&
            call.before == binding.output.nameAsString && call.after == binding.generator.nameAsString
    }

    override fun analyze(projectDir: Path, precedingResults: List<PassResult>): PassResult =
        stage(projectDir, Forge1192DatagenSourcePass.readSources(projectDir), precedingResults, null)

    override fun stage(root: Path, content: Map<Path, String>, publish: (Map<Path, String>) -> kotlin.Unit): PassResult =
        stage(root, content, emptyList(), publish)

    internal fun stage(
        root: Path, content: Map<Path, String>, prior: List<PassResult>,
        publish: ((Map<Path, String>) -> kotlin.Unit)?
    ): PassResult {
        val main = root.resolve("src/main/java")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val units = linkedMapOf<Path, Unit>()
        val edits = linkedMapOf<Path, MutableList<Edit>>()
        val changes = mutableListOf<Change>()
        fun reject(file: Path, why: String) = PassResult(name, emptyList(), errors = listOf("Unproved native model datagen ($why): $file"))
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
            if (providersToHook.keys.none { it in text } || pack !in text) continue
            val src = parse(file, text) ?: return reject(file, "owned Java file")
            if (nativeOwner(src) == null) continue
            if (src.import(pack) == null || (nativeOwner(src)?.value != "addTranslations" && src.import(helper) == null)) return reject(file, "actual native owners")
            providers += src
            units[file] = src
        }
        if (providers.isEmpty()) return PassResult(name, emptyList())
        if (providers.groupBy { it.name }.values.any { it.size != 1 }) return reject(main, "ambiguous provider names")
        val itemModels = providers.filter { nativeOwner(it)?.value == "registerModels" }
        val audited = itemModels.size > 1 || itemModels.any { it.owner.getMethodsByName("getName").isNotEmpty() }
        fun refuseKey(p: Unit, reason: String) = PassResult(name, emptyList(),
            registeredRuleIds = setOf(Forge1192ItemModelNames.ID), refusals = listOf(RuleRefusal(
                Forge1192ItemModelNames.ID, p.path, p.owner.name.begin.orElseThrow().line, reason)))
        if (itemModels.size > 1) {
            val domains = mutableSetOf<String>()
            for (p in itemModels) {
                val id = Forge1192ItemModelNames.defaultNamespace(p.owner)
                if (p.owner.getMethodsByName("getName").isNotEmpty() || id == null || !domains.add(id))
                    return refuseKey(p, "One ItemModelProvider name must own one cache. Duplicate or unproved namespace")
            }
        }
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
        // Do not infer cache/name independence for writers of the same kind.
        val distinctWriters = providers.map { checkNotNull(nativeOwner(it)).key }.toSet().size == providers.size
        val inferredProof = if (providers.size == 1) "closed native owners and one direct inferred PackOutput use"
            else "closed native owners and one inferred root shared only by direct provider inputs"
        // A registration count alone gives no evidence of the native roles.
        val hooks = providers.map { checkNotNull(nativeOwner(it)).value }.toSet()
        val roles = if (!distinctWriters) null else when (hooks) {
            setOf("registerStatesAndModels", "addTranslations") -> "state and language"
            setOf("registerModels", "addTranslations") -> "item and language"
            setOf("registerStatesAndModels", "registerModels") -> "state and item"
            setOf("registerStatesAndModels", "registerModels", "addTranslations") -> "state, item and language"
            else -> null
        }
        val bindings = mutableListOf<Binding>()
        for (p in providers) {
            val ctor = p.owner.constructors.singleOrNull() ?: return reject(p.path, "one constructor")
            val (_, hook) = checkNotNull(nativeOwner(p))
            val language = hook == "addTranslations"
            val inputs = if (language) listOf("PackOutput") else listOf("PackOutput", "ExistingFileHelper")
            if (ctor.parameters.map { it.type.asString() } != inputs)
                return reject(p.path,"exact native datagen provider constructor")
            val arg = ctor.parameters.first()
            val help = ctor.parameters.getOrNull(1)
            val named = hook == "registerModels" && p.owner.getMethodsByName("getName").isNotEmpty()
            val definitions=p.owner.getMethodsByName(hook).singleOrNull()
            if(definitions==null || definitions.isStatic || definitions.parameters.isNotEmpty() ||
                !definitions.type.isVoidType || definitions.body.isEmpty || definitions.annotations.none { it.nameAsString=="Override" } ||
                (!language && p.owner.getMethodsByName("run").isNotEmpty()) ||
                (!named && (p.owner.getMethodsByName("getName").isNotEmpty() || !p.owner.isFinal)) ||
                p.ast.findAll(NameExpr::class.java).any { it.nameAsString in setOf("generator", "output") && it.nameAsString != arg.nameAsString } ||
                p.ast.findAll(com.github.javaparser.ast.expr.FieldAccessExpr::class.java).any { it.nameAsString in setOf("generator", "output") })
                return reject(p.path,"preserve exact native validation and output writer")
            if(p.ast.findAll(ObjectCreationExpr::class.java).any { it.type.nameAsString==p.name } ||
                p.ast.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any {
                    it.identifier=="new" && it.scope.toString().substringAfterLast('.')==p.name
                }) return reject(p.path,"unproved local construction")
            val superCall = ctor.body.statements.singleOrNull() as? ExplicitConstructorInvocationStmt ?: return reject(p.path, "only a native super forward")
            if (superCall.isThis || superCall.expression.isPresent || superCall.arguments.size != 3 ||
                (superCall.arguments[0] as? NameExpr)?.nameAsString != arg.nameAsString ||
                (!language && ((superCall.arguments[2] as? NameExpr)?.nameAsString != help?.nameAsString ||
                    p.ast.findAll(NameExpr::class.java).count { it.nameAsString==help?.nameAsString }!=1)) ||
                (language && (!superCall.arguments[1].isStringLiteralExpr || !superCall.arguments[2].isStringLiteralExpr)) ||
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
                    // Do not extend the synchronous run bridge or evaluate a custom
                    // namespace expression when transferring an inferred root.
                    if (inferred && ((language && p.owner.getMethodsByName("run").isNotEmpty()) ||
                            ((providers.size > 1 || hook == "registerStatesAndModels") && !superCall.arguments[1].isStringLiteralExpr)))
                        return reject(file, "direct native provider constructor")
                    if ((inferred && (audited || !distinctWriters ||
                            u.ast.findAll(VariableDeclarator::class.java).none { it.type.isVarType })) ||
                        u.import(event) == null || (!inferred && (u.import(generator) == null || (!language && u.import(helper) == null))) ||
                        creation.anonymousClassBody.isPresent) return reject(file, "actual launcher owners")
                    val contained = creation.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                        ?: return reject(file, "one event handler")
                    val eventParameter = contained.parameters.singleOrNull()?.takeIf { it.type.asString() == "GatherDataEvent" }
                        ?: return reject(file, "actual Forge event")
                    val register = creation.parentNode.orElse(null) as? MethodCallExpr ?: return reject(file, "registered directly")
                    val gen = register.scope.orElse(null) as? NameExpr ?: return reject(file, "actual DataGenerator receiver")
                    val flag = register.arguments.firstOrNull()
                    val handoff = flag is NameExpr && language && providers.size == 1 &&
                        Forge1192DatagenOutputBinding.capturedClientFlag(
                            root, p.ast, u.ast, creation, flag, setOf(p.name), handoff = true, plans = prior)
                    val guard = handoff || flag is BooleanLiteralExpr || (flag as? MethodCallExpr)?.let {
                        it.scope.orElse(null)?.toString() == eventParameter.nameAsString && it.arguments.isEmpty() &&
                            it.nameAsString in setOf("includeClient", "includeServer")
                    } == true || (flag is NameExpr && distinctWriters &&
                        // Only one authenticated writer or a complete combination
                        // already proved by this planner may use a saved decision.
                        (roles != null || providers.size == 1) &&
                        Forge1192DatagenOutputBinding.capturedClientFlag(
                            root, p.ast, u.ast, creation, flag, providers.map { it.name }.toSet(), plans = prior))
                    if (!guard || register.nameAsString != "addProvider" || register.arguments.size != 2 ||
                        register.arguments[1] !== creation || (register.parentNode.orElse(null) !is ExpressionStmt))
                        return reject(file, "preserve native include gate")
                    if (creation.arguments.size != inputs.size) return reject(file,"exact native provider inputs")
                    val argUse = creation.arguments[0] as? NameExpr ?: return reject(file,"owned PackOutput variable")
                    val helperUse = if (language) null else (creation.arguments[1] as? NameExpr ?: return reject(file,"owned ExistingFileHelper variable"))
                    // Each supported model family must prove its own SDK
                    // owner and hook before the shared scoped-arm check.
                    val arm = Forge1192DatagenOutputBinding.wholeClientArm(contained, creation)
                    val body = arm ?: contained.body.orElse(null) ?: return reject(file, "event handler body")
                    val local = body.statements.filterIsInstance<ExpressionStmt>().map { it.expression }
                        .filter { it.isVariableDeclarationExpr }.flatMap { it.asVariableDeclarationExpr().variables }
                    val generatorDecl = Forge1192DatagenOutputBinding.launcherLocal(u.ast, local, gen, generator, inferred)
                    val output = local.singleOrNull { it.nameAsString == argUse.nameAsString &&
                        (if (inferred) it.type.isVarType else it.type.asString() == "PackOutput") }
                    val helperDecl = helperUse?.let {
                        Forge1192DatagenOutputBinding.launcherLocal(u.ast, local, it, helper, inferred)
                    }
                    if (generatorDecl?.initializer?.orElse(null)?.toString() != "${eventParameter.nameAsString}.getGenerator()" ||
                        output?.initializer?.orElse(null)?.toString() != "${gen.nameAsString}.getPackOutput()" ||
                        (!language && helperDecl?.initializer?.orElse(null)?.toString()!="${eventParameter.nameAsString}.getExistingFileHelper()"))
                        return reject(file, "owned Forge launcher locals")
                    val helpers = if (language) emptyArray() else arrayOf(helperDecl)
                    val stable = when {
                        arm != null -> Forge1192DatagenOutputBinding.stableClientArm(
                            contained, creation, generatorDecl, output, helperDecl, arm)
                        !inferred -> Forge1192DatagenOutputBinding.stable(contained, creation, generatorDecl, output, *helpers)
                        language -> Forge1192DatagenOutputBinding.stableInferredLanguage(contained, creation, generatorDecl, output)
                        else -> Forge1192DatagenOutputBinding.stableInferredModel(contained, creation, generatorDecl, output, helperDecl)
                    }
                    if (!stable) return Forge1192DatagenOutputBinding.refuse(name, "forge1192-native-model-provider", file, creation)
                    if (Forge1192DatagenOutputBinding.referencesOutputGetter(root, contained, gen, u.import(generator) != null))
                        return reject(file, "unmigrated getPackOutput method reference")
                    if (!inferred && Forge1192DatagenOutputBinding.extraOutputInvocation(
                            root, contained, requireNotNull(generatorDecl), requireNotNull(output), body))
                        return reject(file, "unmigrated getPackOutput invocation")
                    // Leave existing explicitly typed, method-local captures on
                    // their original path. Never hoist a declaration out of an arm.
                    val group = if (arm != null || inferred)
                        Forge1192DatagenOutputBinding.clientGroup(register, arm) else null
                    val modelArm = group?.takeIf { roles != null && it.second == providers.size }?.first
                    if (arm != null) {
                        // Language with a separate sound writer is still a
                        // cross-pass transaction, never a stand-in for models.
                        val shape = modelArm != null || (providers.size == 1 &&
                            (group == null || (language && group.second == 2)))
                        if (!shape || !Forge1192DatagenOutputBinding.closedClientArm(
                                root, p.ast, u.ast, creation, requireNotNull(output), arm, plans = prior))
                            return reject(file, when (hook) {
                                "addTranslations" -> "closed client language registration and local output"
                                "registerStatesAndModels" -> "closed client block-state registration and local output"
                                else -> "closed client item registration and local output"
                            })
                    } else if (inferred && ((group != null && modelArm == null && (!language || group.second != 2)) ||
                            !closedInferredModel(root, p, u, creation, prior)))
                        return reject(file, inferredProof)
                    if (named && !Forge1192ItemModelNames.closed(root, content, p.ast, u.ast, superCall.arguments[1], register))
                        return refuseKey(p, "Keep the provider name, class hierarchy, registration count and cache key closed; a dynamic name changes read timing")
                    val typedPair = !inferred && (handoff || (group != null && modelArm == null))
                    // Only capturedClientFlag admits a named guard above.
                    localBindings += Binding(u, requireNotNull(output), argUse, gen, typedPair, modelArm, flag as? NameExpr)
                }
            }
            if (localBindings.size != 1) return reject(p.path, "unique incoming provider construction")
            bindings += localBindings
            if (!edit(p, p.import(pack)!!.name, generator, pack) || !edit(p, arg.type, "DataGenerator", "PackOutput"))
                return reject(p.path, "exact constructor edits")
            changes += Change(p.path, arg.range.orElseThrow().begin.line, if (language) "Transfer the genuine language writer to native DataGenerator with the same namespace and locale"
                else "Transfer the genuine model writer to native DataGenerator with the same ExistingFileHelper",
                "PackOutput", "DataGenerator", Confidence.HIGH, "forge1192-native-model-provider")
        }
        // The actual constructors must be all the proved reads of the very
        // same declaration. Separate handlers may use identical spellings.
        val model = bindings.firstOrNull { it.modelArm != null }
        if (model != null && (bindings.size != providers.size || bindings.any {
                it.modelArm !== model.modelArm || it.unit !== model.unit || it.output !== model.output ||
                    it.generator.nameAsString != model.generator.nameAsString
            } || !Forge1192DatagenOutputBinding.onlyTagOutputReads(
                model.unit.ast, model.output, bindings.map { it.argument })))
            return reject(model.unit.path, "one scoped $roles output declaration")

        val shared = bindings.firstOrNull { it.output.type.isVarType }
        // Only the language/sound handoff needs a cross-pass proof. In that
        // case a declared output needs the same check as an inferred output.
        val paired = bindings.singleOrNull()?.takeIf { it.typedClientPair } ?: shared?.let { rootBinding ->
            if (bindings.any { it.unit !== rootBinding.unit || it.output !== rootBinding.output ||
                    it.generator.nameAsString != rootBinding.generator.nameAsString })
                return reject(rootBinding.unit.path, inferredProof)
            val inputs = bindings.map { it.argument }
            when {
                Forge1192DatagenOutputBinding.onlyInferredReads(rootBinding.unit.ast, rootBinding.output, inputs) -> null
                itemModels.any { Forge1192ItemModelNames.defaultNamespace(it.owner) == null } ||
                    !oneRemainingInput(rootBinding, inputs) -> return reject(rootBinding.unit.path, inferredProof)
                else -> rootBinding
            }
        }
        // Also check the original root when a sibling owns the last read.
        // Never publish just one side of a shared client registration.
        val dispatch = Forge1192DatagenOutputBinding.outputConflict(root, providers.singleOrNull()?.name,
            bindings.singleOrNull()?.takeUnless { it.output.type.isVarType }?.unit?.ast, prior)
        if (dispatch != null) return reject(bindings.first().unit.path, "preserve generator dispatch: $dispatch")
        for ((u, grouped) in bindings.groupBy { it.unit }) {
            for ((_, output, argument, gen) in grouped) {
                if (!edit(u, argument, gen.nameAsString, output.nameAsString)) return reject(u.path, "exact constructor argument")
                changes += Change(u.path, argument.range.orElseThrow().begin.line, "Keep the original addProvider gate and native output root",
                    output.nameAsString, gen.nameAsString, Confidence.HIGH, "forge1192-native-model-provider")
            }
            // Preserve the initializer until SoundDefinitions owns its last read.
            if (paired != null) continue
            if (shared != null) {
                val declaration = shared.output.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt
                    ?: return reject(u.path, "standalone inferred output")
                val expected = Forge1192DatagenOutputBinding.inferredClientDeclaration(
                    shared.output, shared.generator, shared.argument, shared.captured)
                    ?: return reject(u.path, "exact inferred output declaration")
                if (!edit(u, declaration, "", expected, flexibleWhitespace = true))
                    return reject(u.path, "exact inferred output declaration")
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
            val updatedUnit = parse(file, updated) ?: return reject(file, "generated Java parse")
            val verifiedOwner = nativeOwner(updatedUnit)?.key
            if (verifiedOwner == "net.minecraftforge.common.data.LanguageProvider") {
                val run = updatedUnit.owner.getMethodsByName("run")
                if (run.isNotEmpty()) {
                    updated = Forge1192SynchronousDatagenEnvelope.rewrite(updated, verifiedOwner)
                        ?: return reject(file, "synchronous native LanguageProvider override")
                    changes += Change(file, run.first().range.orElseThrow().begin.line,
                        "Use the native synchronous provider callback while preserving its authored body",
                        run.first().typeAsString, "void", Confidence.HIGH, "forge1192-native-language-datagen-envelope")
                }
            }
            output[file] = updated
        }
        if (paired != null && !completesWithSound(root, content + output, paired, prior))
            return reject(paired.unit.path, if (paired.argument.findAncestor(MethodCallExpr::class.java)
                .orElse(null)?.arguments?.firstOrNull() is NameExpr) "complete native sound projection for a saved client decision"
                else inferredProof)
        publish?.invoke(output)
        return PassResult(name, changes, registeredRuleIds = if (audited)
            setOf(Forge1192ItemModelNames.ID, "forge1192-native-model-provider") else emptySet(),
            acceptedMatches = if (audited) List(itemModels.size) { Forge1192ItemModelNames.ID } else emptyList())
    }
}

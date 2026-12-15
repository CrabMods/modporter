package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Read the existing model from the same pre-cache callback map.
 * Do not reproduce the historical post-bake fallback, change the map, or infer loader identity. */
internal class ForgeBakedModelReads private constructor(private val output: ForwardOutput) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeBakedModelReads? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeBakedModelReads(output)
        }
    }

    override val name = "Forge mod-owned baked model reads"
    override val order = 15
    private val rule = "forge-owned-baked-model-read"
    override val registeredRuleIds = setOf(rule)
    private val oldType = "ModelBakeEvent"
    private val newType = "ModelEvent"
    private val old = "net.minecraftforge.client.event.$oldType"
    private val target = "net.minecraftforge.client.event.$newType"
    private val baked = "net.minecraft.client.resources.model.BakedModel"
    private val keyType = "net.minecraft.client.resources.model.ModelResourceLocation"
    private val item = "net.minecraft.world.item.Item"
    private val mod = "net.minecraftforge.fml.common.Mod"
    private val dist = "net.minecraftforge.api.distmarker.Dist"
    private val subscribe = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private val loading = "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext"
    private val deferred = "net.minecraftforge.registries.DeferredRegister"
    private val holder = "net.minecraftforge.registries.RegistryObject"
    private val registries = "net.minecraftforge.registries.ForgeRegistries"
    private val roles = setOf(old, target, "$target.BakingCompleted", item, baked, keyType,
        mod, dist, subscribe, loading, deferred, holder, registries, "net.minecraftforge.eventbus.api.Event",
        "net.minecraftforge.fml.event.IModBusEvent", "net.minecraft.client.resources.model.ModelManager")
    private val identifier = Regex("[A-Za-z_][A-Za-z_0-9]*")
    private val modId = Regex("[a-z][a-z0-9_]{1,63}")
    private val itemPath = Regex("[a-z0-9_-]+(?:/[a-z0-9_-]+)*")
    private val inventoryKey = Regex("([a-z][a-z0-9_]{1,63}):([a-z0-9_-]+(?:/[a-z0-9_-]+)*)#inventory")
    // One ordinary single-layer vanilla item model, not a generated/custom geometry result.
    private val parentMember = "\"parent\"\\s*:\\s*\"minecraft:item/(?:generated|handheld)\""
    private val textureMember = "\"textures\"\\s*:\\s*\\{\\s*\"layer0\"\\s*:\\s*\"[a-z0-9_]+:[a-z0-9_/-]+\"\\s*\\}"
    private val simpleModel = Regex("""\s*\{\s*(?:$parentMember\s*,\s*$textureMember|$textureMember\s*,\s*$parentMember)\s*\}\s*""")
    private val buildSyntax = Regex("""\b(?:include|includeBuild|sourceSets|sourceDirectorySet|setSrcDirs|srcDirs|srcDir)\b|\bapply[ \t]+from[ \t]*:""")
    private val mdkRun = Regex("""source[ \t]+sourceSets[ \t]*\.[ \t]*main[ \t]*;?""")
    private val generatedResources = Regex("""sourceSets[ \t]*\.[ \t]*main[ \t]*\.[ \t]*resources[ \t]*\{[ \t]*srcDir[ \t]+(['"])src/generated/resources/?\1[ \t]*}[ \t]*;?""")

    private class Hold : IllegalArgumentException()
    private fun requireProof(condition: Boolean) { if (!condition) throw Hold() }
    private data class Edit(val start: Int, val end: Int, val change: Change)
    private data class Census(val units: List<CompilationUnit>, val owners: Set<String>)
    private data class Read(val path: String, val getter: MethodCallExpr)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val src = project.resolve("src")
        val main = src.resolve("main/java")
        if (listOf(src, main.parent, main).any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(main, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val custody by lazy { census(project, src, main) }
        val changes = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        Files.walk(main).use { paths ->
            for (file in paths.sorted().toList()) {
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.fileName.toString().endsWith(".java")) continue
                val input = Files.readString(file)
                if (old !in input || "SubscribeEvent" !in input) continue
                val edits = try {
                    val parsed = parser.parse(input)
                    requireProof(parsed.isSuccessful && !Regex("\\r(?!\\n)").containsMatchIn(input))
                    val unit = parsed.result.orElseThrow { Hold() }
                    if (unit.imports.none { it.nameAsString == old }) continue
                    requireProof(ForgeJavaLexicalLayout.stableEscapeLayout(input, unit))
                    prove(project, main, file, input, unit, custody ?: throw Hold(), parser)
                } catch (_: Hold) {
                    skipped += "${project.relativize(file)}: unproved read-only client MOD model bake callback; event left unchanged"
                    continue
                }
                if (apply) {
                    val out = StringBuilder(input)
                    for (edit in edits.asReversed()) out.replace(edit.start, edit.end, edit.change.after)
                    output.writeString(file, out.toString())
                }
                changes += edits.map { it.change }
            }
        }
        return PassResult(name, changes, skipped = skipped, acceptedMatches = changes.map { it.ruleId })
    }

    private fun census(project: Path, src: Path, main: Path): Census? {
        if (Files.exists(project.resolve("src/main/resources/META-INF/coremods.json"), NOFOLLOW_LINKS)) return null
        val generated = src.resolve("generated/java")
        val extras = try {
            Files.walk(src).use { paths -> paths.anyMatch {
                if (it.startsWith(src.resolve("main/resources")) || it.startsWith(src.resolve("generated/resources")))
                    return@anyMatch false
                Files.isSymbolicLink(it) || when (it.fileName.toString().substringAfterLast('.', "")) {
                    "java" -> !it.startsWith(main) && !it.startsWith(generated)
                    "kt", "kts", "scala", "groovy", "class" -> true
                    else -> false
                }
            } }
        } catch (_: Exception) { return null }
        if (extras) return null
        for (cfg in listOf("settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts").map(project::resolve)) {
            if (Files.isSymbolicLink(cfg)) return null
            if (!Files.exists(cfg, NOFOLLOW_LINKS)) continue
            if (!Files.isRegularFile(cfg, NOFOLLOW_LINKS) || Files.size(cfg) > 262_144 ||
                Files.readString(cfg).lineSequence().map { it.trim() }.any {
                    !it.startsWith("//") && buildSyntax.containsMatchIn(it) &&
                        !mdkRun.matches(it) && !generatedResources.matches(it)
                }) return null
        }
        val units = mutableListOf<CompilationUnit>()
        val owners = sourceOwnersWithCallbackUses(project, main, null, mutableSetOf()) { units += it } ?: return null
        if (units.any { unit ->
            unit.findAll(AnnotationExpr::class.java).any { it.name.identifier.javaLookupKey() == "Mixin" }
        }) return null
        return Census(units, owners.mapTo(mutableSetOf()) { it.javaLookupKey() })
    }

    private fun prove(project: Path, main: Path, file: Path, input: String, u: CompilationUnit,
                      c: Census, parser: JavaParser): List<Edit> {
        val cls = plainClass(u)
        imports(u, setOf(old, baked, keyType, mod, dist, subscribe))
        requireProof(roles.none { sourceOwnsQualifiedType(c.owners, it) })
        val declaring = fqn(u, cls)
        requireProof(c.units.sumOf { d -> d.types.count { fqn(d, it) == declaring } } == 1)
        val namespace = namespace(cls)
        val callback = cls.methods.singleOrNull { m -> m.parameters.singleOrNull()?.type.plain(oldType) } ?: throw Hold()
        val field = cls.fields.singleOrNull() ?: throw Hold()
        val sink = field.variables.singleOrNull() ?: throw Hold()
        val readers = cls.methods.filterNot { it === callback }
        requireProof(readers.size <= 1 && readers.all { exposesExistingField(it, sink.nameAsString) })
        requireProof(field.isPrivate && field.isStatic && !field.isFinal && sink.type.plain("BakedModel") &&
            identifier.matches(sink.nameAsString) && sink.initializer.isEmpty &&
            cls.members.all { it === callback || it === field || readers.any { read -> read === it } ||
                it is ConstructorDeclaration && it.isPrivate && it.parameters.isEmpty() && it.body.statements.isEmpty() })
        requireProof(callback.isPublic && callback.isStatic && !callback.isNative && !callback.isSynchronized &&
            callback.type.isVoidType && callback.typeParameters.isEmpty() && callback.receiverParameter.isEmpty)
        val ann = callback.annotations.singleOrNull()?.takeIf { it.isNormalAnnotationExpr } ?: throw Hold()
        val flag = ann.asNormalAnnotationExpr().pairs.singleOrNull() ?: throw Hold()
        requireProof(ann.nameAsString == "SubscribeEvent" && flag.nameAsString == "receiveCanceled" &&
            flag.value.isBooleanLiteralExpr && flag.value.asBooleanLiteralExpr().value)
        val event = callback.parameters.singleOrNull() ?: throw Hold()
        requireProof(!event.isVarArgs && event.annotations.isEmpty() && event.type.plain(oldType) &&
            identifier.matches(event.nameAsString) && event.nameAsString != sink.nameAsString)
        val read = lookup(callback, event.nameAsString, sink.nameAsString, namespace)

        val method = callback.nameAsString
        requireProof(identifier.matches(method) && c.units.sumOf { d ->
            d.findAll(MethodDeclaration::class.java).count { it.nameAsString.javaLookupKey() == method }
        } == 1 && c.units.sumOf { d -> d.imports.count { it.name.identifier.javaLookupKey() == oldType } } == 1 &&
            c.units.sumOf { d -> d.findAll(SimpleName::class.java).count { it.identifier.javaLookupKey() == oldType } } == 1)
        requireProof(c.units.none { d ->
            d.findAll(MethodReferenceExpr::class.java).any { it.identifier.javaLookupKey() == method } ||
                d.findAll(MethodCallExpr::class.java).any { it.nameAsString.javaLookupKey() == method }
        } && u.imports.none { it.name.identifier.javaLookupKey() == newType } &&
            u.findAll(SimpleName::class.java).none { it.identifier.javaLookupKey() == newType })

        val registry = c.units.flatMap { d -> d.types.mapNotNull { t ->
            val marker = t.annotations.singleOrNull { it.nameAsString == "Mod" || it.nameAsString == mod }
            if (marker != null) d to t else null
        } }.singleOrNull() ?: throw Hold()
        val (ownerUnit, ownerType) = registry
        val registered = fqn(ownerUnit, ownerType).split('.')
        requireProof(registered.size >= 2 && registered.all(identifier::matches))
        val sourceName = registered.dropLast(1) + (registered.last() + ".java")
        val real = closedPath(main, sourceName)
        requireProof(Files.isRegularFile(real, NOFOLLOW_LINKS))
        val ownerSource = Files.readString(real)
        val parsed = parser.parse(ownerSource)
        requireProof(parsed.isSuccessful)
        val bound = parsed.result.orElseThrow { Hold() }
        requireProof(ForgeJavaLexicalLayout.stableEscapeLayout(ownerSource, bound) && bound.toString() == ownerUnit.toString() &&
            c.units.sumOf { d -> d.types.count { fqn(d, it) == registered.joinToString(".") } } == 1)
        requireProof(read.path in registeredKeys(bound, namespace))
        asset(project, namespace, read.path)

        val imp = u.imports.singleOrNull { it.nameAsString == old }?.name ?: throw Hold()
        val edits = listOf(edit(file, input, imp, old, target), edit(file, input, event.type, oldType, "ModelEvent.BakingCompleted"),
            edit(file, input, read.getter.name, "getModelRegistry", "getModels")).sortedBy { it.start }
        requireProof(edits.zipWithNext().all { (first, second) -> first.end <= second.start })
        return edits
    }

    private fun exposesExistingField(m: MethodDeclaration, name: String): Boolean {
        if (!m.isPublic || !m.isStatic || m.isNative || m.isSynchronized || m.parameters.isNotEmpty() ||
            m.annotations.isNotEmpty() || m.typeParameters.isNotEmpty() || !m.type.plain("BakedModel")) return false
        val single = m.body.orElse(null)?.statements?.singleOrNull()?.takeIf { it.isReturnStmt } ?: return false
        val value = single.asReturnStmt().expression.orElse(null) ?: return false
        return nameIs(value, name)
    }

    private fun lookup(method: MethodDeclaration, event: String, field: String, ns: String): Read {
        val body = method.body.orElseThrow { Hold() }.statements
        requireProof(body.size == 2)
        val decl = body[0].takeIf { it.isExpressionStmt }?.asExpressionStmt()?.expression as? VariableDeclarationExpr ?: throw Hold()
        val local = decl.variables.singleOrNull() ?: throw Hold()
        requireProof(decl.isFinal && decl.annotations.isEmpty() && local.type.plain("ModelResourceLocation") &&
            identifier.matches(local.nameAsString) && local.nameAsString !in setOf(event, field))
        val init = local.initializer.orElse(null)?.takeIf { it.isObjectCreationExpr }?.asObjectCreationExpr() ?: throw Hold()
        requireProof(init.type.plain("ModelResourceLocation") && init.scope.isEmpty && init.anonymousClassBody.isEmpty &&
            init.typeArguments.isEmpty && init.arguments.size == 1)
        val key = inventoryKey.matchEntire(literal(init.arguments.single())) ?: throw Hold()
        requireProof(key.groupValues[1] == ns)
        val assign = body[1].takeIf { it.isExpressionStmt }?.asExpressionStmt()?.expression as? AssignExpr ?: throw Hold()
        requireProof(assign.operator == AssignExpr.Operator.ASSIGN && nameIs(assign.target, field))
        val read = assign.value.call("get", 1)
        val getter = read.scope.orElseThrow { Hold() }.call("getModelRegistry", 0)
        requireProof(nameIs(read.arguments.single(), local.nameAsString) && nameIs(getter.scope.orElseThrow { Hold() }, event))
        return Read(key.groupValues[2], getter)
    }

    private fun registeredKeys(u: CompilationUnit, namespace: String): Set<String> {
        imports(u, setOf(item, mod, loading, deferred, holder, registries))
        val cls = plainClass(u)
        val marker = cls.annotations.singleOrNull()?.takeIf { it.isSingleMemberAnnotationExpr } ?: throw Hold()
        requireProof(marker.nameAsString == "Mod" && literal(marker.asSingleMemberAnnotationExpr().memberValue) == namespace)
        val constructor = cls.constructors.singleOrNull() ?: throw Hold()
        requireProof(constructor.isPublic && constructor.parameters.isEmpty() && constructor.annotations.isEmpty() &&
            cls.members.all { it is FieldDeclaration || it === constructor })
        val fields = cls.fields.map { it to (it.variables.singleOrNull() ?: throw Hold()) }
        val registrar = fields.singleOrNull { (_, v) -> v.type.generic("DeferredRegister", "Item") } ?: throw Hold()
        val (decl, handle) = registrar
        requireProof(decl.isStatic && decl.isPrivate && decl.isFinal && identifier.matches(handle.nameAsString))
        val create = handle.initializer.orElseThrow { Hold() }.call("create", 2)
        requireProof(nameIs(create.scope.orElseThrow { Hold() }, "DeferredRegister") &&
            fieldIs(create.arguments[0], "ForgeRegistries", "ITEMS") && literal(create.arguments[1]) == namespace)
        val attach = constructor.body.statements.singleOrNull()?.takeIf { it.isExpressionStmt }?.asExpressionStmt()?.expression
            ?.call("register", 1) ?: throw Hold()
        val bus = attach.arguments.single().call("getModEventBus", 0)
        val context = bus.scope.orElseThrow { Hold() }.call("get", 0)
        requireProof(nameIs(attach.scope.orElseThrow { Hold() }, handle.nameAsString) &&
            nameIs(context.scope.orElseThrow { Hold() }, "FMLJavaModLoadingContext"))
        val keys = fields.filterNot { it.second === handle }.map { (field, v) ->
            requireProof(field.isPublic && field.isStatic && field.isFinal && identifier.matches(v.nameAsString) &&
                v.type.generic("RegistryObject", "Item"))
            val register = v.initializer.orElseThrow { Hold() }.call("register", 2)
            requireProof(nameIs(register.scope.orElseThrow { Hold() }, handle.nameAsString))
            val supplier = register.arguments[1].takeIf { it.isLambdaExpr }?.asLambdaExpr() ?: throw Hold()
            val made = supplier.expressionBody.orElse(null)?.takeIf { it.isObjectCreationExpr }?.asObjectCreationExpr() ?: throw Hold()
            requireProof(supplier.parameters.isEmpty() && made.type.plain("Item") && made.scope.isEmpty &&
                made.anonymousClassBody.isEmpty && made.typeArguments.isEmpty && made.arguments.size == 1)
            literal(register.arguments[0]).also { requireProof(itemPath.matches(it)) }
        }
        requireProof(keys.isNotEmpty() && keys.toSet().size == keys.size)
        return keys.toSet()
    }

    private fun closedPath(root: Path, parts: List<String>): Path {
        var result = root
        requireProof(!Files.isSymbolicLink(result))
        for (part in parts) {
            result = result.resolve(part)
            requireProof(!Files.isSymbolicLink(result))
        }
        return result
    }

    private fun asset(project: Path, ns: String, path: String) {
        val parts = listOf("assets", ns, "models", "item") + ("$path.json").split('/')
        val current = closedPath(project, listOf("src", "main", "resources") + parts)
        val generated = closedPath(project, listOf("src", "generated", "resources") + parts)
        requireProof(!Files.exists(generated, NOFOLLOW_LINKS) && Files.isRegularFile(current, NOFOLLOW_LINKS) &&
            Files.size(current) <= 8192 && simpleModel.matches(Files.readString(current)))
    }

    private fun namespace(cls: ClassOrInterfaceDeclaration): String {
        val ann = cls.annotations.singleOrNull()?.takeIf { it.isNormalAnnotationExpr } ?: throw Hold()
        val args = ann.asNormalAnnotationExpr().pairs
        val values = args.associate { it.nameAsString to it.value }
        requireProof(ann.nameAsString == "Mod.EventBusSubscriber" && args.size == 3 &&
            values.keys == setOf("modid", "value", "bus") && values.getValue("bus").toString() == "Mod.EventBusSubscriber.Bus.MOD")
        val side = values.getValue("value")
        val only = if (side.isArrayInitializerExpr) side.asArrayInitializerExpr().values.singleOrNull() else side
        requireProof(only != null && fieldIs(only, "Dist", "CLIENT"))
        return literal(values.getValue("modid")).also { requireProof(modId.matches(it)) }
    }

    private fun plainClass(u: CompilationUnit): ClassOrInterfaceDeclaration {
        val c = u.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: throw Hold()
        requireProof(u.packageDeclaration.isPresent && identifier.matches(c.nameAsString) &&
            c.isPublic && c.isFinal && !c.isInterface && c.extendedTypes.isEmpty() &&
            c.implementedTypes.isEmpty() && c.typeParameters.isEmpty())
        return c
    }

    private fun fqn(unit: CompilationUnit, declaration: TypeDeclaration<*>): String =
        (unit.packageDeclaration.orElse(null)?.nameAsString?.let { "$it." } ?: "") + declaration.nameAsString

    private fun imports(u: CompilationUnit, needed: Set<String>) {
        val byName = u.imports.groupBy { it.name.identifier.javaLookupKey() }
        val names = roles.mapTo(mutableSetOf()) { it.substringAfterLast('.') }
        requireProof(u.imports.none { it.isStatic || it.isAsterisk } && byName.values.none { it.size > 1 } &&
            needed.all { byName[it.substringAfterLast('.')]?.singleOrNull()?.nameAsString == it } &&
            u.findAll(TypeDeclaration::class.java).none { it.nameAsString.javaLookupKey() in names } &&
            u.findAll(TypeParameter::class.java).none { it.nameAsString.javaLookupKey() in names } &&
            u.findAll(VariableDeclarator::class.java).none { it.nameAsString.javaLookupKey() in names } &&
            u.findAll(Parameter::class.java).none { it.nameAsString.javaLookupKey() in names })
    }

    private fun nameIs(e: Expression, n: String): Boolean = (e as? NameExpr)?.nameAsString == n

    private fun fieldIs(e: Expression, n: String, f: String): Boolean =
        e is FieldAccessExpr && e.nameAsString == f && nameIs(e.scope, n)

    private fun literal(e: Expression): String {
        val value = e.takeIf { it.isStringLiteralExpr }?.asStringLiteralExpr()?.asString() ?: throw Hold()
        requireProof(e.toString() == "\"$value\"")
        return value
    }

    private fun Expression.call(n: String, count: Int): MethodCallExpr {
        val call = this as? MethodCallExpr ?: throw Hold()
        requireProof(call.nameAsString == n && call.typeArguments.isEmpty && call.arguments.size == count)
        return call
    }

    private fun Type?.plain(n: String): Boolean = this is ClassOrInterfaceType && nameAsString == n &&
        scope.isEmpty && typeArguments.isEmpty && annotations.isEmpty()

    private fun Type.generic(n: String, arg: String): Boolean = this is ClassOrInterfaceType && nameAsString == n &&
        scope.isEmpty && annotations.isEmpty() && typeArguments.orElse(null)?.singleOrNull().plain(arg)

    private fun edit(file: Path, source: String, node: Node, from: String, to: String): Edit {
        val r = node.range.orElseThrow { Hold() }
        fun offset(line: Int, col: Int): Int {
            var start = 0
            repeat(line - 1) { start = source.indexOf('\n', start) + 1 }
            return start + col - 1
        }
        val start = offset(r.begin.line, r.begin.column)
        val end = offset(r.end.line, r.end.column) + 1
        requireProof(start >= 0 && end in start..source.length && source.substring(start, end) == from)
        return Edit(start, end, Change(file, r.begin.line, "Keep the read-only lookup of the same owned baked model",
            from, to, Confidence.HIGH, rule))
    }
}

package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.Statement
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

/** The static Forge hook, unlike the ItemStack getter, also checks broken
 * remainders and reports them in the current crafting-player context. */
internal class ForgeStaticCraftRemainder private constructor(private val output: ForwardOutput) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeStaticCraftRemainder? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeStaticCraftRemainder(output)
        }
    }

    override val name = "Forge static crafting remainder calls"
    override val order = 15
    private val rule = "forge-static-stock-crafting-remainder"
    override val registeredRuleIds = setOf(rule)
    private val old = "getContainerItem"
    private val target = "getCraftingRemainingItem"
    private val forgeHooks = "net.minecraftforge.common.ForgeHooks"
    private val item = "net.minecraft.world.item.Item"
    private val stack = "net.minecraft.world.item.ItemStack"
    private val mod = "net.minecraftforge.fml.common.Mod"
    private val deferred = "net.minecraftforge.registries.DeferredRegister"
    private val holder = "net.minecraftforge.registries.RegistryObject"
    private val registries = "net.minecraftforge.registries.ForgeRegistries"
    private val loading = "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext"
    private val roles = setOf(forgeHooks, item, stack, mod, deferred, holder, registries, loading,
        "net.minecraftforge.common.extensions.IForgeItem", "net.minecraftforge.common.extensions.IForgeItemStack",
        "net.minecraftforge.event.ForgeEventFactory")
    private val identifier = Regex("[A-Za-z_][A-Za-z_0-9]*")
    private val modId = Regex("[a-z][a-z0-9_]{1,63}")
    private val key = Regex("[a-z0-9_-]+(?:/[a-z0-9_-]+)*")
    private val buildSyntax = Regex("""\b(?:include|includeBuild|sourceSets|sourceDirectorySet|setSrcDirs|srcDirs|srcDir)\b|\bapply[ \t]+from[ \t]*:""")
    private val mdkRun = Regex("""source[ \t]+sourceSets[ \t]*\.[ \t]*main[ \t]*;?""")
    private val resourcesOnly = Regex("""sourceSets[ \t]*\.[ \t]*main[ \t]*\.[ \t]*resources[ \t]*\{[ \t]*srcDir[ \t]+(['"])src/generated/resources/?\1[ \t]*}[ \t]*;?""")

    private class Hold : IllegalArgumentException()
    private fun requireProof(condition: Boolean) { if (!condition) throw Hold() }
    private data class Edit(val start: Int, val end: Int, val change: Change)
    private data class Census(val units: List<CompilationUnit>, val owners: Set<String>)
    private data class RegisteredField(val sourceType: String, val field: String)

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
                if (old !in input || forgeHooks !in input) continue
                val edits = try {
                    val parsed = parser.parse(input)
                    requireProof(parsed.isSuccessful && !Regex("\\r(?!\\n)").containsMatchIn(input))
                    val unit = parsed.result.orElseThrow { Hold() }
                    val imported = unit.imports.any { it.nameAsString == forgeHooks && !it.isStatic && !it.isAsterisk }
                    val staticImport = unit.imports.any { it.isStatic &&
                        (it.isAsterisk && it.nameAsString == forgeHooks || it.nameAsString == "$forgeHooks.$old") }
                    fun qualifier(text: String?) = text == "ForgeHooks" && imported || text == forgeHooks
                    val calls = unit.findAll(MethodCallExpr::class.java).filter { c ->
                        c.nameAsString.javaLookupKey() == old && (qualifier(c.scope.orElse(null)?.toString()?.javaLookupKey()) ||
                            staticImport && c.scope.isEmpty)
                    }
                    val refs = unit.findAll(MethodReferenceExpr::class.java).any {
                        it.identifier.javaLookupKey() == old && qualifier(it.scope.toString().javaLookupKey())
                    }
                    if (calls.isEmpty() && !refs && !staticImport) continue
                    requireProof(imported && !staticImport && !refs && ForgeJavaLexicalLayout.stableEscapeLayout(input, unit))
                    prove(main, file, input, unit, calls, custody ?: throw Hold(), parser)
                } catch (_: Hold) {
                    skipped += "${project.relativize(file)}: unproved static Forge crafting remainder input; calls left unchanged"
                    continue
                }
                if (apply) {
                    val out = StringBuilder(input)
                    for (e in edits.asReversed()) out.replace(e.start, e.end, e.change.after)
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
                        !mdkRun.matches(it) && !resourcesOnly.matches(it)
                }) return null
        }
        val units = mutableListOf<CompilationUnit>()
        val owners = sourceOwnersWithCallbackUses(project, main, null, mutableSetOf()) { units += it } ?: return null
        if (units.any { u -> u.findAll(AnnotationExpr::class.java).any { it.name.identifier.javaLookupKey() == "Mixin" } })
            return null
        return Census(units, owners.mapTo(mutableSetOf()) { it.javaLookupKey() })
    }

    private fun prove(main: Path, file: Path, input: String, u: CompilationUnit, calls: List<MethodCallExpr>,
                      c: Census, parser: JavaParser): List<Edit> {
        val cls = topClass(u, mustBeFinal = false)
        val pkg = u.packageDeclaration.orElseThrow { Hold() }.nameAsString
        val imports = imports(u, setOf(forgeHooks, stack))
        requireProof(roles.none { sourceOwnsQualifiedType(c.owners, it) } && calls.isNotEmpty())
        val proved = mutableSetOf<RegisteredField>()
        val edits = calls.map { call ->
            requireProof(call.nameAsString == old && call.typeArguments.isEmpty && call.arguments.size == 1 &&
                nameIs(call.scope.orElseThrow { Hold() }, "ForgeHooks"))
            val method = call.findAncestor(MethodDeclaration::class.java).orElseThrow { Hold() }
            requireProof(method.parentNode.orElse(null) === cls && inside(call, method))
            val raw = call.arguments.single()
            val expr = if (raw is NameExpr) soleLocalInput(method, call, raw) else raw
            val allocation = expr as? ObjectCreationExpr ?: throw Hold()
            requireProof(allocation.type.plain("ItemStack") && allocation.scope.isEmpty && allocation.anonymousClassBody.isEmpty &&
                allocation.typeArguments.isEmpty && allocation.arguments.size == 1)
            val retrieval = allocation.arguments.single().call("get", 0)
            val access = retrieval.scope.orElse(null) as? FieldAccessExpr ?: throw Hold()
            val sourceName = (access.scope as? NameExpr)?.nameAsString ?: throw Hold()
            requireProof(identifier.matches(sourceName) && identifier.matches(access.nameAsString) &&
                u.findAll(VariableDeclarator::class.java).none { it.nameAsString.javaLookupKey() == sourceName } &&
                u.findAll(Parameter::class.java).none { it.nameAsString.javaLookupKey() == sourceName } &&
                u.findAll(TypeDeclaration::class.java).none { it.nameAsString.javaLookupKey() == sourceName } &&
                u.findAll(TypeParameter::class.java).none { it.nameAsString.javaLookupKey() == sourceName })
            val full = imports[sourceName]?.singleOrNull()?.nameAsString ?: "$pkg.$sourceName"
            val field = RegisteredField(full, access.nameAsString)
            if (proved.add(field)) verifyRegistry(main, c, field, parser)
            edit(file, input, call.name)
        }.sortedBy { it.start }
        requireProof(edits.zipWithNext().all { (a, b) -> a.end <= b.start })
        return edits
    }

    private fun soleLocalInput(method: MethodDeclaration, call: MethodCallExpr, argument: NameExpr): Expression {
        val name = argument.nameAsString
        requireProof(identifier.matches(name) && name.javaLookupKey() == name)
        val block = method.body.orElseThrow { Hold() }
        val local = method.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString.javaLookupKey() == name } ?: throw Hold()
        val declaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: throw Hold()
        val anchor = declaration.parentNode.orElse(null) as? Statement ?: throw Hold()
        requireProof(declaration.isFinal && declaration.annotations.isEmpty() && declaration.variables.singleOrNull() === local &&
            local.nameAsString == name && local.type.plain("ItemStack") &&
            anchor.isExpressionStmt && anchor.parentNode.orElse(null) === block)
        var use: Node? = call
        while (use != null && use.parentNode.orElse(null) !== block) use = use.parentNode.orElse(null)
        val declaredAt = block.statements.indexOfFirst { it === anchor }
        requireProof(declaredAt >= 0 && block.statements.indexOfFirst { it === use } > declaredAt)
        val spellings = method.findAll(SimpleName::class.java).filter { it.identifier.javaLookupKey() == name }
        requireProof(spellings.size == 2 && spellings.any { it === local.name } && spellings.any { it === argument.name })
        return local.initializer.orElseThrow { Hold() }
    }

    private fun verifyRegistry(main: Path, c: Census, field: RegisteredField, parser: JavaParser) {
        val declared = c.units.flatMap { u -> u.types.filter { fqn(u, it) == field.sourceType }.map { u to it } }
            .singleOrNull() ?: throw Hold()
        val names = field.sourceType.split('.')
        requireProof(names.size >= 2 && names.all(identifier::matches))
        var path = main
        for (part in names.dropLast(1) + (names.last() + ".java")) {
            path = path.resolve(part)
            requireProof(!Files.isSymbolicLink(path))
        }
        requireProof(Files.isRegularFile(path, NOFOLLOW_LINKS))
        val source = Files.readString(path)
        val parsed = parser.parse(source)
        requireProof(parsed.isSuccessful)
        val owning = parsed.result.orElseThrow { Hold() }
        requireProof(ForgeJavaLexicalLayout.stableEscapeLayout(source, owning) && owning.toString() == declared.first.toString())
        val cls = topClass(owning, mustBeFinal = true)
        requireProof(cls.isPublic)
        imports(owning, setOf(item, mod, deferred, holder, registries, loading))
        // Do not infer the supplying registration when another visible item
        // registrar or the legacy direct registry route can compete.
        requireProof(c.units.sumOf { d ->
            d.findAll(VariableDeclarator::class.java).count { it.type.generic("DeferredRegister", "Item") }
        } == 1 && c.units.none { d ->
            d.findAll(ClassOrInterfaceType::class.java).any { type ->
                type.nameWithScope in setOf("RegistryEvent.Register", "Register", "IForgeRegistry") &&
                    type.typeArguments.orElse(null)?.singleOrNull().plain("Item")
            }
        })
        val modMarker = cls.annotations.singleOrNull()?.takeIf { it.isSingleMemberAnnotationExpr } ?: throw Hold()
        requireProof(modMarker.nameAsString == "Mod")
        val ns = literal(modMarker.asSingleMemberAnnotationExpr().memberValue)
        requireProof(modId.matches(ns) && c.units.sumOf { d -> d.types.sumOf { t ->
            t.annotations.count { it.nameAsString == "Mod" || it.nameAsString == mod }
        } } == 1)
        val constructor = cls.constructors.singleOrNull() ?: throw Hold()
        requireProof(constructor.isPublic && constructor.parameters.isEmpty() && constructor.annotations.isEmpty() &&
            cls.members.all { it is FieldDeclaration || it === constructor })
        val fields = cls.fields.map { it to (it.variables.singleOrNull() ?: throw Hold()) }
        val (regField, registrar) = fields.singleOrNull { (_, v) -> v.type.generic("DeferredRegister", "Item") } ?: throw Hold()
        requireProof(regField.isPrivate && regField.isStatic && regField.isFinal && identifier.matches(registrar.nameAsString))
        val create = registrar.initializer.orElseThrow { Hold() }.call("create", 2)
        val owner = create.arguments[0] as? FieldAccessExpr ?: throw Hold()
        requireProof(nameIs(create.scope.orElseThrow { Hold() }, "DeferredRegister") &&
            nameIs(owner.scope, "ForgeRegistries") && owner.nameAsString == "ITEMS" && literal(create.arguments[1]) == ns)
        val attach = constructor.body.statements.singleOrNull()?.takeIf { it.isExpressionStmt }?.asExpressionStmt()?.expression
            ?.call("register", 1) ?: throw Hold()
        val bus = attach.arguments.single().call("getModEventBus", 0)
        val context = bus.scope.orElseThrow { Hold() }.call("get", 0)
        requireProof(nameIs(attach.scope.orElseThrow { Hold() }, registrar.nameAsString) &&
            nameIs(context.scope.orElseThrow { Hold() }, "FMLJavaModLoadingContext"))
        var selected = false
        val keys = fields.filterNot { it.second === registrar }.map { (declaration, v) ->
            requireProof(declaration.isPublic && declaration.isStatic && declaration.isFinal && identifier.matches(v.nameAsString) &&
                v.type.generic("RegistryObject", "Item"))
            val register = v.initializer.orElseThrow { Hold() }.call("register", 2)
            requireProof(nameIs(register.scope.orElseThrow { Hold() }, registrar.nameAsString))
            if (v.nameAsString == field.field) {
                requireProof(!selected)
                val supplier = register.arguments[1] as? LambdaExpr ?: throw Hold()
                val made = supplier.expressionBody.orElse(null) as? ObjectCreationExpr ?: throw Hold()
                requireProof(supplier.parameters.isEmpty() && made.type.plain("Item") && made.scope.isEmpty &&
                    made.anonymousClassBody.isEmpty && made.typeArguments.isEmpty && made.arguments.size == 1)
                selected = true
            }
            literal(register.arguments[0]).also { requireProof(key.matches(it)) }
        }
        requireProof(selected && keys.toSet().size == keys.size)
    }

    private fun topClass(u: CompilationUnit, mustBeFinal: Boolean): ClassOrInterfaceDeclaration {
        val c = u.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: throw Hold()
        requireProof(u.packageDeclaration.isPresent && identifier.matches(c.nameAsString) &&
            !c.isInterface && (!mustBeFinal || c.isFinal) && c.extendedTypes.isEmpty() &&
            c.implementedTypes.isEmpty() && c.typeParameters.isEmpty())
        return c
    }

    private fun fqn(u: CompilationUnit, d: TypeDeclaration<*>): String =
        (u.packageDeclaration.orElse(null)?.nameAsString?.let { "$it." } ?: "") + d.nameAsString

    private fun imports(u: CompilationUnit, required: Set<String>): Map<String, List<ImportDeclaration>> {
        val names = roles.mapTo(mutableSetOf()) { it.substringAfterLast('.') }
        val byName = u.imports.groupBy { it.name.identifier.javaLookupKey() }
        requireProof(u.imports.none { it.isStatic || it.isAsterisk } && byName.values.none { it.size > 1 } &&
            required.all { byName[it.substringAfterLast('.')]?.singleOrNull()?.nameAsString == it } &&
            u.findAll(TypeDeclaration::class.java).none { it.nameAsString.javaLookupKey() in names } &&
            u.findAll(TypeParameter::class.java).none { it.nameAsString.javaLookupKey() in names } &&
            u.findAll(VariableDeclarator::class.java).none { it.nameAsString.javaLookupKey() in names } &&
            u.findAll(Parameter::class.java).none { it.nameAsString.javaLookupKey() in names })
        return byName
    }

    private fun inside(call: MethodCallExpr, method: MethodDeclaration): Boolean {
        var n = call.parentNode.orElse(null)
        while (n != null && n !== method) {
            if (n is TypeDeclaration<*> || n is LambdaExpr || n is MethodDeclaration ||
                n is ObjectCreationExpr && n.anonymousClassBody.isPresent) return false
            n = n.parentNode.orElse(null)
        }
        return n === method
    }

    private fun literal(e: Expression): String {
        val value = e.takeIf { it.isStringLiteralExpr }?.asStringLiteralExpr()?.asString() ?: throw Hold()
        requireProof(e.toString() == "\"$value\"")
        return value
    }

    private fun nameIs(e: Expression, n: String): Boolean = (e as? NameExpr)?.nameAsString == n

    private fun Expression.call(n: String, count: Int): MethodCallExpr {
        val c = this as? MethodCallExpr ?: throw Hold()
        requireProof(c.nameAsString == n && c.typeArguments.isEmpty && c.arguments.size == count)
        return c
    }

    private fun Type?.plain(n: String): Boolean = this is ClassOrInterfaceType && nameAsString == n &&
        scope.isEmpty && annotations.isEmpty() && typeArguments.isEmpty()

    private fun Type.generic(n: String, arg: String): Boolean = this is ClassOrInterfaceType && nameAsString == n &&
        scope.isEmpty && annotations.isEmpty() && typeArguments.orElse(null)?.singleOrNull().plain(arg)

    private fun edit(file: Path, source: String, node: Node): Edit {
        val r = node.range.orElseThrow { Hold() }
        var base = 0
        repeat(r.begin.line - 1) { base = source.indexOf('\n', base) + 1 }
        val start = base + r.begin.column - 1
        val end = base + r.end.column
        requireProof(start >= 0 && end in start..source.length && r.begin.line == r.end.line && source.substring(start, end) == old)
        return Edit(start, end, Change(file, r.begin.line, "Keep the native Forge crafting remainder policy and original stack input",
            old, target, Confidence.HIGH, rule))
    }
}

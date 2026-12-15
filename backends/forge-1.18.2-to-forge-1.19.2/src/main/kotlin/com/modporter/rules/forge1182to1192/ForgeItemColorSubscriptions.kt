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
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SimpleName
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

/** Keep the same item tint arguments and registered Items at the original MOD event.
 * The stock target wrapper forwards to its final ItemColors reference. */
internal class ForgeItemColorSubscriptions private constructor(private val output: ForwardOutput) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeItemColorSubscriptions? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeItemColorSubscriptions(output)
        }
    }

    override val name = "Forge mod-owned client item color subscriptions"
    override val order = 15
    private val rule = "forge-mod-owned-item-color-event"
    override val registeredRuleIds = setOf(rule)
    private val oldType = "ColorHandlerEvent"
    private val newType = "RegisterColorHandlersEvent"
    private val old = "net.minecraftforge.client.event.$oldType"
    private val target = "net.minecraftforge.client.event.$newType"
    private val oldMember = "$old.Item"
    private val targetMember = "$target.Item"
    private val mod = "net.minecraftforge.fml.common.Mod"
    private val subscribe = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private val dist = "net.minecraftforge.api.distmarker.Dist"
    private val item = "net.minecraft.world.item.Item"
    private val loading = "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext"
    private val deferred = "net.minecraftforge.registries.DeferredRegister"
    private val holder = "net.minecraftforge.registries.RegistryObject"
    private val registries = "net.minecraftforge.registries.ForgeRegistries"
    private val stock = setOf(old, target, oldMember, targetMember, mod, subscribe, dist, item, loading, deferred, holder, registries,
        "net.minecraft.client.color.item.ItemColors", "net.minecraft.client.color.item.ItemColor",
        "net.minecraft.client.color.block.BlockColors", "net.minecraft.world.level.ItemLike",
        "net.minecraftforge.client.ForgeHooksClient", "net.minecraftforge.eventbus.api.Event",
        "net.minecraftforge.eventbus.api.IEventBus", "net.minecraftforge.fml.event.IModBusEvent",
        "net.minecraftforge.registries.IRegistryDelegate", "net.minecraftforge.registries.IForgeRegistry",
        "net.minecraftforge.common.extensions.IForgeItem")
    private val symbol = Regex("[A-Za-z_][A-Za-z_0-9]*")
    private val modId = Regex("[a-z][a-z0-9_]{1,63}")
    private val key = Regex("[a-z0-9_./-]+")
    private val unsafeBuildSyntax = Regex("""\b(?:include|includeBuild|sourceSets|sourceDirectorySet|setSrcDirs|srcDirs|srcDir)\b|\bapply[ \t]+from[ \t]*:""")
    private val mainRunSource = Regex("""source[ \t]+sourceSets[ \t]*\.[ \t]*main[ \t]*;?""")
    private val generatedResources = Regex("""sourceSets[ \t]*\.[ \t]*main[ \t]*\.[ \t]*resources[ \t]*\{[ \t]*srcDir[ \t]+(['"])src/generated/resources/?\1[ \t]*}[ \t]*;?""")

    private class Hold : IllegalArgumentException()
    private fun requireProof(proof: Boolean) { if (!proof) throw Hold() }
    private data class Edit(val start: Int, val end: Int, val change: Change)
    private data class Census(val units: List<CompilationUnit>, val owners: Set<String>)
    private data class ItemBinding(val owner: String, val fields: List<String>, val getter: MethodCallExpr, val event: NameExpr)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val src = project.resolve("src")
        val main = src.resolve("main/java")
        if (listOf(src, main.parent, main).any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(main, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val projectScope by lazy { census(project, src, main) }
        val changes = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        Files.walk(main).use { paths ->
            for (file in paths.sorted().toList()) {
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.fileName.toString().endsWith(".java")) continue
                val input = Files.readString(file)
                if (old !in input || "SubscribeEvent" !in input) continue
                val edits = try {
                    val result = parser.parse(input)
                    requireProof(result.isSuccessful && !Regex("\\r(?!\\n)").containsMatchIn(input))
                    val unit = result.result.orElseThrow { Hold() }
                    val bindings = unit.imports.filter { it.nameAsString == old || it.nameAsString == oldMember }
                    if (bindings.isEmpty() || !unit.findAll(ClassOrInterfaceType::class.java).any {
                            itemTypeUse(unit, it) }) continue
                    requireProof(bindings.size == 1)
                    requireProof(ForgeJavaLexicalLayout.stableEscapeLayout(input, unit))
                    prove(file, input, unit, projectScope ?: throw Hold(), parser)
                } catch (_: Hold) {
                    skipped += "${project.relativize(file)}: unproved client MOD item color subscription; event left unchanged"
                    continue
                }
                if (apply) {
                    val out = StringBuilder(input)
                    for (edit in edits.sortedByDescending { it.start }) out.replace(edit.start, edit.end, edit.change.after)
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
                    "kt", "kts", "groovy", "scala", "class" -> true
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
                    !it.startsWith("//") && unsafeBuildSyntax.containsMatchIn(it) &&
                        !mainRunSource.matches(it) && !generatedResources.matches(it)
                }) return null
        }
        val units = mutableListOf<CompilationUnit>()
        val owners = sourceOwnersWithCallbackUses(project, main, null, mutableSetOf()) { units += it } ?: return null
        if (units.any { unit -> unit.findAll(AnnotationExpr::class.java).any { ann ->
            ann.name.identifier.javaLookupKey() == "Mixin"
        } }) return null
        return Census(units, owners.mapTo(mutableSetOf()) { it.javaLookupKey() })
    }

    private fun prove(file: Path, input: String, u: CompilationUnit, c: Census, parser: JavaParser): List<Edit> {
        val callback = plainClass(u)
        requireProof(stock.none { sourceOwnsQualifiedType(c.owners, it) })
        val binding = u.imports.singleOrNull { it.nameAsString == old || it.nameAsString == oldMember } ?: throw Hold()
        val direct = binding.nameAsString == oldMember
        imports(u, setOf(binding.nameAsString, mod, subscribe, dist))
        val pkg = u.packageDeclaration.orElseThrow { Hold() }.nameAsString
        val full = "$pkg.${callback.nameAsString}"
        requireProof(c.units.sumOf { d -> declared(d).count { it == full } } == 1)
        val namespace = documentedSubscriber(callback)
        val callbackMethod = callback.methods.singleOrNull() ?: throw Hold()
        requireProof(callback.members.all { it === callbackMethod ||
            it is ConstructorDeclaration && it.isPrivate && it.parameters.isEmpty() && it.body.statements.isEmpty() })
        requireProof(callbackMethod.isPublic && callbackMethod.isStatic && callbackMethod.type.isVoidType &&
            !callbackMethod.isSynchronized && !callbackMethod.isNative &&
            callbackMethod.typeParameters.isEmpty() && callbackMethod.receiverParameter.isEmpty)
        val marker = callbackMethod.annotations.singleOrNull()?.takeIf { it.isNormalAnnotationExpr } ?: throw Hold()
        val flag = marker.asNormalAnnotationExpr().pairs.singleOrNull() ?: throw Hold()
        requireProof(marker.nameAsString == "SubscribeEvent" && flag.nameAsString == "receiveCanceled" &&
            flag.value.isBooleanLiteralExpr && flag.value.asBooleanLiteralExpr().value)
        val param = callbackMethod.parameters.singleOrNull() ?: throw Hold()
        val event = param.type as? ClassOrInterfaceType ?: throw Hold()
        val qualifier = event.scope.orElse(null)
        requireProof(param.annotations.isEmpty() && !param.isVarArgs && symbol.matches(param.nameAsString) &&
            event.nameAsString == "Item" && (if (direct) qualifier == null else qualifier.plain(oldType)) &&
            event.annotations.isEmpty() && event.typeArguments.isEmpty)
        val body = callbackMethod.body.orElseThrow { Hold() }
        val bound = bindItems(body.statements.singleOrNull()?.takeIf { it.isExpressionStmt }
            ?.asExpressionStmt()?.expression ?: throw Hold(), param.nameAsString)
        val names = callbackMethod.findAll(SimpleName::class.java).filter { it.identifier.javaLookupKey() == param.nameAsString }
        requireProof(names.size == 2 && names.all { it === param.name || it === bound.event.name })
        requireProof(bound.owner != callback.nameAsString && bound.owner != param.nameAsString &&
            u.imports.none { it.name.identifier.javaLookupKey() == bound.owner })

        val registeredFile = c.units.singleOrNull { "$pkg.${bound.owner}" in declared(it) } ?: throw Hold()
        // Generated sources participate in the collision census, but a holder
        // only seen there does not establish a registered default-main input.
        val ownerPath = file.resolveSibling("${bound.owner}.java")
        requireProof(Files.isRegularFile(ownerPath, NOFOLLOW_LINKS))
        val ownerSource = Files.readString(ownerPath)
        val ownerRead = parser.parse(ownerSource)
        requireProof(ownerRead.isSuccessful)
        val ownerUnit = ownerRead.result.orElseThrow { Hold() }
        requireProof(ForgeJavaLexicalLayout.stableEscapeLayout(ownerSource, ownerUnit) &&
            ownerUnit.toString() == registeredFile.toString())
        ownsItems(ownerUnit, bound, namespace)
        requireProof(c.units.sumOf { x -> x.types.count { t ->
            t.annotations.any { it.nameAsString == "Mod" || it.nameAsString == mod }
        } } == 1)
        // Replacing a callback signature is not safe with an unproved manual
        // listener, direct call, null overload, or another old/new event use.
        val method = callbackMethod.nameAsString
        requireProof(symbol.matches(method) && c.units.sumOf { x ->
            x.findAll(MethodDeclaration::class.java).count { it.nameAsString.javaLookupKey() == method }
        } == 1)
        requireProof(c.units.none { x -> x.findAll(MethodReferenceExpr::class.java).any { it.identifier.javaLookupKey() == method } ||
            x.findAll(MethodCallExpr::class.java).any { it.nameAsString.javaLookupKey() == method } })
        requireProof(c.units.sumOf { x -> x.imports.count { it.nameAsString.javaLookupKey() in setOf(old, oldMember) } } == 1 &&
            c.units.sumOf { x -> x.findAll(ClassOrInterfaceType::class.java).count { itemTypeUse(x, it) } } == 1 &&
            c.units.none { x -> x.imports.any { a ->
                val n = a.nameAsString.javaLookupKey()
                n == target || n.startsWith("$target.") || n.startsWith("$old.") && n != oldMember
            } || x.findAll(ClassOrInterfaceType::class.java).any { t ->
                val type = t.nameWithScope.javaLookupKey()
                val parent = t.parentNode.orElse(null) as? ClassOrInterfaceType
                val outer = t.scope.isEmpty && type == oldType && x.imports.any { it.nameAsString.javaLookupKey() == old }
                type == target || type.startsWith("$target.") ||
                    type.startsWith("$old.") && type != oldMember ||
                    (type == old || outer) && (parent?.scope?.orElse(null) !== t || !itemTypeUse(x, parent))
            } || x.findAll(MethodCallExpr::class.java).any { it.nameAsString.javaLookupKey() == "onItemColorsInit" } })
        val handlerUses = c.units.flatMap { x -> x.findAll(MethodCallExpr::class.java) }.filter {
            it.nameAsString.javaLookupKey() == "register"
        }
        requireProof(bound.fields.all { field -> handlerUses.count { call ->
            call.arguments.drop(1).any { arg -> arg.findAll(SimpleName::class.java).any { it.identifier.javaLookupKey() == field } }
        } == 1 })

        // The stock getter reads the same final, non-null ItemColors used by the
        // target wrapper. Its pure field read can move across the unchanged call
        // arguments. Java still evaluates all argument expressions in place.
        val edits = mutableListOf(edit(file, input, binding.name,
            if (direct) oldMember else old, if (direct) targetMember else target))
        if (qualifier != null) edits += edit(file, input, qualifier.name, oldType, newType)
        edits += edit(file, input, bound.getter, "${param.nameAsString}.getItemColors()", param.nameAsString)
        val ordered = edits.sortedBy { it.start }
        requireProof(ordered.zipWithNext().all { (a, b) -> a.end <= b.start })
        return ordered
    }

    private fun itemTypeUse(u: CompilationUnit, t: ClassOrInterfaceType?): Boolean {
        val n = t?.nameWithScope?.javaLookupKey()
        return n == oldMember || n == "$oldType.Item" && u.imports.any { it.nameAsString.javaLookupKey() == old } ||
            n == "Item" && u.imports.any { it.nameAsString.javaLookupKey() == oldMember }
    }

    private fun bindItems(expr: Expression, param: String): ItemBinding {
        val register = expr as? MethodCallExpr ?: throw Hold()
        requireProof(register.nameAsString == "register" && register.typeArguments.isEmpty() && register.arguments.size >= 2)
        val getColors = register.scope.orElseThrow { Hold() }.call("getItemColors", 0)
        val event = getColors.scope.orElse(null) as? NameExpr ?: throw Hold()
        requireProof(event.nameAsString == param)
        val color = register.arguments[0].takeIf { it.isLambdaExpr }?.asLambdaExpr() ?: throw Hold()
        requireProof(color.parameters.size == 2 && color.parameters.all { it.type.isUnknownType && !it.isVarArgs &&
            it.annotations.isEmpty() && symbol.matches(it.nameAsString) } &&
            color.parameters.map { it.nameAsString }.toSet().size == 2 &&
            color.parameters.none { it.nameAsString == param })
        val members = register.arguments.drop(1).map { argument ->
            val retrieval = argument.call("get", 0)
            val member = retrieval.scope.orElse(null) as? FieldAccessExpr ?: throw Hold()
            val owner = (member.scope as? NameExpr)?.nameAsString ?: throw Hold()
            requireProof(symbol.matches(owner) && symbol.matches(member.nameAsString) && member.typeArguments.isEmpty())
            owner to member.nameAsString
        }
        val owner = members.map { it.first }.distinct().singleOrNull() ?: throw Hold()
        val fields = members.map { it.second }
        requireProof(fields.toSet().size == fields.size)
        return ItemBinding(owner, fields, getColors, event)
    }

    private fun ownsItems(u: CompilationUnit, site: ItemBinding, ns: String) {
        imports(u, setOf(item, mod, loading, deferred, holder, registries))
        val owner = plainClass(u)
        val marker = owner.annotations.singleOrNull()?.takeIf { it.isSingleMemberAnnotationExpr } ?: throw Hold()
        requireProof(owner.nameAsString == site.owner && marker.nameAsString == "Mod" &&
            string(marker.asSingleMemberAnnotationExpr().memberValue) == ns)
        val ctor = owner.constructors.singleOrNull() ?: throw Hold()
        requireProof(ctor.isPublic && ctor.parameters.isEmpty() && ctor.annotations.isEmpty() &&
            owner.members.all { it is FieldDeclaration || it === ctor })
        val fields = owner.fields.map { it to (it.variables.singleOrNull() ?: throw Hold()) }
        val pair = fields.singleOrNull { (_, v) -> v.type.generic("DeferredRegister", "Item") } ?: throw Hold()
        val (regDecl, reg) = pair
        requireProof(regDecl.isPrivate && regDecl.isStatic && regDecl.isFinal && symbol.matches(reg.nameAsString))
        val init = reg.initializer.orElseThrow { Hold() }.call("create", 2)
        requireProof((init.scope.orElse(null) as? NameExpr)?.nameAsString == "DeferredRegister" &&
            fieldOf(init.arguments[0], "ForgeRegistries", "ITEMS") && string(init.arguments[1]) == ns)
        val attach = ctor.body.statements.singleOrNull()?.takeIf { it.isExpressionStmt }?.asExpressionStmt()?.expression
            ?.call("register", 1) ?: throw Hold()
        val bus = attach.arguments[0].call("getModEventBus", 0)
        val context = bus.scope.orElseThrow { Hold() }.call("get", 0)
        requireProof((attach.scope.orElse(null) as? NameExpr)?.nameAsString == reg.nameAsString &&
            (context.scope.orElse(null) as? NameExpr)?.nameAsString == "FMLJavaModLoadingContext")
        val keys = fields.filterNot { it.second === reg }.map { (decl, v) ->
            requireProof(decl.isPublic && decl.isStatic && decl.isFinal && symbol.matches(v.nameAsString) &&
                v.type.generic("RegistryObject", "Item"))
            val register = v.initializer.orElseThrow { Hold() }.call("register", 2)
            requireProof((register.scope.orElse(null) as? NameExpr)?.nameAsString == reg.nameAsString)
            val factory = register.arguments[1].takeIf { it.isLambdaExpr }?.asLambdaExpr() ?: throw Hold()
            requireProof(factory.parameters.isEmpty())
            if (v.nameAsString in site.fields) {
                val newItem = factory.expressionBody.orElse(null)?.takeIf { it.isObjectCreationExpr }
                    ?.asObjectCreationExpr() ?: throw Hold()
                requireProof(newItem.type.plain("Item") && newItem.arguments.size == 1 &&
                    newItem.anonymousClassBody.isEmpty() && newItem.scope.isEmpty() && newItem.typeArguments.isEmpty())
            }
            v.nameAsString to string(register.arguments[0])
        }
        requireProof(keys.map { it.first }.toSet().size == keys.size && keys.map { it.second }.toSet().size == keys.size &&
            site.fields.all { field -> keys.any { it.first == field } })
    }

    private fun documentedSubscriber(c: ClassOrInterfaceDeclaration): String {
        val marker = c.annotations.singleOrNull()?.takeIf { it.isNormalAnnotationExpr } ?: throw Hold()
        val entries = marker.asNormalAnnotationExpr().pairs
        val values = entries.associate { it.nameAsString to it.value }
        requireProof(marker.nameAsString == "Mod.EventBusSubscriber" && entries.size == 3 &&
            values.keys == setOf("modid", "bus", "value") && values.getValue("bus").toString() == "Mod.EventBusSubscriber.Bus.MOD")
        val side = values.getValue("value")
        val only = if (side.isArrayInitializerExpr) side.asArrayInitializerExpr().values.singleOrNull() else side
        requireProof(only != null && fieldOf(only, "Dist", "CLIENT"))
        return string(values.getValue("modid")).also { requireProof(modId.matches(it)) }
    }

    private fun plainClass(u: CompilationUnit): ClassOrInterfaceDeclaration {
        val c = u.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: throw Hold()
        requireProof(u.packageDeclaration.isPresent && symbol.matches(c.nameAsString) &&
            c.isPublic && c.isFinal && !c.isInterface && c.extendedTypes.isEmpty() &&
            c.implementedTypes.isEmpty() && c.typeParameters.isEmpty())
        return c
    }

    private fun declared(u: CompilationUnit): List<String> {
        val pkg = u.packageDeclaration.orElse(null)?.nameAsString ?: return emptyList()
        return u.types.map { "$pkg.${it.nameAsString}" }
    }

    private fun imports(u: CompilationUnit, needed: Set<String>) {
        val byName = u.imports.groupBy { it.name.identifier.javaLookupKey() }
        val reserved = stock.mapTo(mutableSetOf()) { it.substringAfterLast('.') }
        requireProof(u.imports.none { it.isStatic || it.isAsterisk } && byName.values.none { it.size > 1 } &&
            needed.all { byName[it.substringAfterLast('.')]?.singleOrNull()?.nameAsString == it } &&
            u.findAll(TypeDeclaration::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            u.findAll(TypeParameter::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            u.findAll(VariableDeclarator::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            u.findAll(Parameter::class.java).none { it.nameAsString.javaLookupKey() in reserved })
    }

    private fun fieldOf(e: Expression, owner: String, field: String): Boolean =
        e is FieldAccessExpr && e.nameAsString == field && (e.scope as? NameExpr)?.nameAsString == owner

    private fun string(e: Expression): String {
        val s = e.takeIf { it.isStringLiteralExpr }?.asStringLiteralExpr()?.asString() ?: throw Hold()
        requireProof(key.matches(s) && e.toString() == "\"$s\"")
        return s
    }

    private fun Expression.call(name: String, args: Int): MethodCallExpr {
        val call = this as? MethodCallExpr ?: throw Hold()
        requireProof(call.nameAsString == name && call.typeArguments.isEmpty && call.arguments.size == args)
        return call
    }

    private fun Type?.plain(name: String): Boolean = this is ClassOrInterfaceType && nameAsString == name &&
        scope.isEmpty && typeArguments.isEmpty && annotations.isEmpty()

    private fun Type.generic(name: String, param: String): Boolean = this is ClassOrInterfaceType && nameAsString == name &&
        scope.isEmpty && annotations.isEmpty() && typeArguments.orElse(null)?.singleOrNull().plain(param)

    private fun edit(file: Path, input: String, node: Node, old: String, next: String): Edit {
        val range = node.range.orElseThrow { Hold() }
        fun offset(line: Int, col: Int): Int {
            var start = 0
            repeat(line - 1) { start = input.indexOf('\n', start) + 1 }
            return start + col - 1
        }
        val start = offset(range.begin.line, range.begin.column)
        val end = offset(range.end.line, range.end.column) + 1
        requireProof(start >= 0 && end in start..input.length && input.substring(start, end) == old)
        return Edit(start, end, Change(file, range.begin.line, "Keep the original color registration for its mod-owned items",
            old, next, Confidence.HIGH, rule))
    }
}

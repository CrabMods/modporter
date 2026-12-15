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

/** Retains the direct, stock BlockColors registration on the same mod-owned block.
 * No item-color, manually posted event, alternate subscriber or mod-order inference. */
internal class ForgeBlockColorSubscriptions private constructor(private val output: ForwardOutput) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeBlockColorSubscriptions? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeBlockColorSubscriptions(output)
        }
    }

    override val name = "Forge mod-owned client block color subscriptions"
    override val order = 15
    private val rule = "forge-mod-owned-block-color-event"
    override val registeredRuleIds = setOf(rule)
    private val oldType = "ColorHandlerEvent"
    private val newType = "RegisterColorHandlersEvent"
    private val old = "net.minecraftforge.client.event.$oldType"
    private val target = "net.minecraftforge.client.event.$newType"
    private val mod = "net.minecraftforge.fml.common.Mod"
    private val subscribe = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private val dist = "net.minecraftforge.api.distmarker.Dist"
    private val block = "net.minecraft.world.level.block.Block"
    private val loading = "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext"
    private val deferred = "net.minecraftforge.registries.DeferredRegister"
    private val holder = "net.minecraftforge.registries.RegistryObject"
    private val registries = "net.minecraftforge.registries.ForgeRegistries"
    private val stock = setOf(old, target, mod, subscribe, dist, block, loading, deferred, holder, registries,
        "net.minecraft.client.color.block.BlockColors", "net.minecraft.client.color.block.BlockColor",
        "net.minecraftforge.eventbus.api.Event", "net.minecraftforge.fml.event.IModBusEvent")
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
    private data class BlockBinding(val owner: String, val field: String)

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
                    if (unit.imports.none { it.nameAsString == old }) continue
                    val blockSites = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameWithScope == "$oldType.Block" }
                    if (!blockSites) continue
                    requireProof(ForgeJavaLexicalLayout.stableEscapeLayout(input, unit))
                    prove(file, input, unit, projectScope ?: throw Hold(), parser)
                } catch (_: Hold) {
                    skipped += "${project.relativize(file)}: unproved client MOD block color subscription; event left unchanged"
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
        val engineTypes = stock.mapTo(mutableSetOf()) { it.substringAfterLast('.') }
        if (units.any { unit -> unit.findAll(AnnotationExpr::class.java).any { ann ->
            ann.name.identifier.javaLookupKey() == "Mixin" && engineTypes.any { it in ann.toString() }
        } }) return null
        return Census(units, owners.mapTo(mutableSetOf()) { it.javaLookupKey() })
    }

    private fun prove(file: Path, input: String, u: CompilationUnit, c: Census, parser: JavaParser): List<Edit> {
        val callback = plainClass(u)
        requireProof(stock.none { sourceOwnsQualifiedType(c.owners, it) })
        imports(u, setOf(old, mod, subscribe, dist))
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
        requireProof(param.annotations.isEmpty() && !param.isVarArgs && symbol.matches(param.nameAsString) &&
            event.nameAsString == "Block" && event.scope.orElse(null).plain(oldType) &&
            event.annotations.isEmpty() && event.typeArguments.isEmpty)
        val body = callbackMethod.body.orElseThrow { Hold() }
        val site = bindBlock(body.statements.singleOrNull()?.takeIf { it.isExpressionStmt }
            ?.asExpressionStmt()?.expression ?: throw Hold(), param.nameAsString)
        requireProof(body.findAll(NameExpr::class.java).count { it.nameAsString.javaLookupKey() == param.nameAsString } == 1)
        requireProof(site.owner != callback.nameAsString && site.owner != param.nameAsString &&
            u.imports.none { it.name.identifier.javaLookupKey() == site.owner })

        val registeredFile = c.units.singleOrNull { "$pkg.${site.owner}" in declared(it) } ?: throw Hold()
        // Generated sources participate in the collision census, but a holder
        // only seen there does not establish a registered default-main input.
        val ownerPath = file.resolveSibling("${site.owner}.java")
        requireProof(Files.isRegularFile(ownerPath, NOFOLLOW_LINKS))
        val ownerSource = Files.readString(ownerPath)
        val ownerRead = parser.parse(ownerSource)
        requireProof(ownerRead.isSuccessful)
        val ownerUnit = ownerRead.result.orElseThrow { Hold() }
        requireProof(ForgeJavaLexicalLayout.stableEscapeLayout(ownerSource, ownerUnit) &&
            ownerUnit.toString() == registeredFile.toString())
        ownsBlock(ownerUnit, site, namespace)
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
        requireProof(c.units.sumOf { x -> x.imports.count { it.name.identifier.javaLookupKey() == oldType } } == 1 &&
            c.units.sumOf { x -> x.findAll(SimpleName::class.java).count { it.identifier.javaLookupKey() == oldType } } == 1 &&
            c.units.none { x -> x.imports.any { it.name.identifier.javaLookupKey() == newType } ||
                x.findAll(SimpleName::class.java).any { it.identifier.javaLookupKey() == newType } })

        // Never call the color hook or directly instantiate/dispatch the event.
        // Also do not move one registration past another visible color registration of this holder.
        val uses = c.units.sumOf { x -> x.findAll(MethodCallExpr::class.java).count { call ->
            call.nameAsString.javaLookupKey() == "register" && call.arguments.drop(1).any { arg ->
                arg.findAll(SimpleName::class.java).any { it.identifier.javaLookupKey() == site.field }
            }
        } }
        requireProof(uses == 1)
        val mainImport = u.imports.singleOrNull { it.nameAsString == old }?.name ?: throw Hold()
        val outer = event.scope.orElseThrow { Hold() }.name
        val edits = listOf(edit(file, input, mainImport, old, target), edit(file, input, outer, oldType, newType))
        requireProof(edits[0].end <= edits[1].start)
        return edits
    }

    private fun bindBlock(expr: Expression, param: String): BlockBinding {
        val register = expr.call("register", 2)
        val getColors = register.scope.orElseThrow { Hold() }.call("getBlockColors", 0)
        requireProof((getColors.scope.orElse(null) as? NameExpr)?.nameAsString == param)
        val color = register.arguments[0].takeIf { it.isLambdaExpr }?.asLambdaExpr() ?: throw Hold()
        requireProof(color.parameters.size == 4 && color.parameters.all { it.type.isUnknownType && !it.isVarArgs &&
            it.annotations.isEmpty() && symbol.matches(it.nameAsString) } &&
            color.parameters.map { it.nameAsString }.toSet().size == 4 &&
            color.parameters.none { it.nameAsString == param })
        val retrieval = register.arguments[1].call("get", 0)
        val member = retrieval.scope.orElse(null) as? FieldAccessExpr ?: throw Hold()
        val owner = (member.scope as? NameExpr)?.nameAsString ?: throw Hold()
        requireProof(symbol.matches(owner) && symbol.matches(member.nameAsString))
        return BlockBinding(owner, member.nameAsString)
    }

    private fun ownsBlock(u: CompilationUnit, site: BlockBinding, ns: String) {
        imports(u, setOf(block, mod, loading, deferred, holder, registries))
        val owner = plainClass(u)
        val marker = owner.annotations.singleOrNull()?.takeIf { it.isSingleMemberAnnotationExpr } ?: throw Hold()
        requireProof(owner.nameAsString == site.owner && marker.nameAsString == "Mod" &&
            string(marker.asSingleMemberAnnotationExpr().memberValue) == ns)
        val ctor = owner.constructors.singleOrNull() ?: throw Hold()
        requireProof(ctor.isPublic && ctor.parameters.isEmpty() && ctor.annotations.isEmpty() &&
            owner.members.all { it is FieldDeclaration || it === ctor })
        val fields = owner.fields.map { it to (it.variables.singleOrNull() ?: throw Hold()) }
        val pair = fields.singleOrNull { (_, v) -> v.type.generic("DeferredRegister", "Block") } ?: throw Hold()
        val (regDecl, reg) = pair
        requireProof(regDecl.isPrivate && regDecl.isStatic && regDecl.isFinal && symbol.matches(reg.nameAsString))
        val init = reg.initializer.orElseThrow { Hold() }.call("create", 2)
        requireProof((init.scope.orElse(null) as? NameExpr)?.nameAsString == "DeferredRegister" &&
            fieldOf(init.arguments[0], "ForgeRegistries", "BLOCKS") && string(init.arguments[1]) == ns)
        val attach = ctor.body.statements.singleOrNull()?.takeIf { it.isExpressionStmt }?.asExpressionStmt()?.expression
            ?.call("register", 1) ?: throw Hold()
        val bus = attach.arguments[0].call("getModEventBus", 0)
        val context = bus.scope.orElseThrow { Hold() }.call("get", 0)
        requireProof((attach.scope.orElse(null) as? NameExpr)?.nameAsString == reg.nameAsString &&
            (context.scope.orElse(null) as? NameExpr)?.nameAsString == "FMLJavaModLoadingContext")
        val keys = fields.filterNot { it.second === reg }.map { (decl, v) ->
            requireProof(decl.isPublic && decl.isStatic && decl.isFinal && symbol.matches(v.nameAsString) &&
                v.type.generic("RegistryObject", "Block"))
            val register = v.initializer.orElseThrow { Hold() }.call("register", 2)
            requireProof((register.scope.orElse(null) as? NameExpr)?.nameAsString == reg.nameAsString)
            val initBlock = register.arguments[1].takeIf { it.isLambdaExpr }?.asLambdaExpr() ?: throw Hold()
            val new = initBlock.expressionBody.orElse(null)?.takeIf { it.isObjectCreationExpr }?.asObjectCreationExpr() ?: throw Hold()
            requireProof(initBlock.parameters.isEmpty() && new.type.plain("Block") && new.arguments.size == 1 &&
                new.anonymousClassBody.isEmpty && new.scope.isEmpty && new.typeArguments.isEmpty)
            v.nameAsString to string(register.arguments[0])
        }
        requireProof(keys.map { it.first }.toSet().size == keys.size && keys.map { it.second }.toSet().size == keys.size &&
            keys.any { it.first == site.field })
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
        return Edit(start, end, Change(file, range.begin.line, "Keep the existing color registration for its mod-owned block",
            old, next, Confidence.HIGH, rule))
    }
}

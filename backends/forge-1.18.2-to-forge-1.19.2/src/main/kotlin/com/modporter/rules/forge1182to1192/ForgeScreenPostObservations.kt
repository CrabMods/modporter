package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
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

/** Keep scalar observations at the same native after-screen callback.
 * This does not move Pre, change delivery flags or interpret the rendering stack. */
internal class ForgeScreenPostObservations private constructor(private val output: ForwardOutput) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeScreenPostObservations? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeScreenPostObservations(output)
        }
    }

    override val name = "Forge client screen Post observations"
    override val order = 15
    private val rule = "forge-client-screen-post-scalar"
    override val registeredRuleIds = setOf(rule)
    private val screenEvent = "net.minecraftforge.client.event.ScreenEvent"
    private val legacy = "DrawScreenEvent"
    private val target = "Render"
    private val subscribe = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private val mod = "net.minecraftforge.fml.common.Mod"
    private val dist = "net.minecraftforge.api.distmarker.Dist"
    private val roles = setOf(screenEvent, "$screenEvent.$legacy", "$screenEvent.$legacy.Post", "$screenEvent.$target",
        "$screenEvent.$target.Post", subscribe, mod, dist, "net.minecraftforge.client.ForgeHooksClient",
        "net.minecraftforge.common.MinecraftForge", "net.minecraftforge.eventbus.api.Event")
    private val scalarNames = setOf("getMouseX", "getMouseY", "getPartialTicks")
    private val ident = Regex("[A-Za-z_][A-Za-z_0-9]*")
    private val modId = Regex("[a-z][a-z0-9_]{1,63}")
    private val buildSyntax = Regex("""\b(?:include|includeBuild|sourceSets|sourceDirectorySet|setSrcDirs|srcDirs|srcDir)\b|\bapply[ \t]+from[ \t]*:""")
    private val mdkRun = Regex("""source[ \t]+sourceSets[ \t]*\.[ \t]*main[ \t]*;?""")
    private val resourcesOnly = Regex("""sourceSets[ \t]*\.[ \t]*main[ \t]*\.[ \t]*resources[ \t]*\{[ \t]*srcDir[ \t]+(['"])src/generated/resources/?\1[ \t]*}[ \t]*;?""")

    private class Hold : IllegalArgumentException()
    private fun requireProof(condition: Boolean) { if (!condition) throw Hold() }
    private data class Edit(val start: Int, val end: Int, val change: Change)
    private data class Census(val units: List<CompilationUnit>, val owners: Set<String>, val namespace: String)
    private data class Plan(val file: Path, val source: String, val edits: List<Edit>, val callbacks: List<String>)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val src = project.resolve("src")
        val main = src.resolve("main/java")
        if (listOf(src, main.parent, main).any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(main, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val scope by lazy { census(project, src, main, parser) }
        val candidates = linkedSetOf<Path>()
        val plans = mutableListOf<Plan>()
        Files.walk(main).use { paths ->
            for (file in paths.sorted().toList()) {
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.fileName.toString().endsWith(".java")) continue
                val input = Files.readString(file)
                if (legacy !in input || screenEvent !in input) continue
                val parsed = parser.parse(input)
                if (!parsed.isSuccessful || Regex("\\r(?!\\n)").containsMatchIn(input)) {
                    candidates.add(file)
                    continue
                }
                val unit = parsed.result.orElseThrow()
                if (unit.imports.none { it.nameAsString == screenEvent || it.nameAsString.startsWith("$screenEvent.") } &&
                    "$screenEvent.$legacy" !in input) continue
                candidates.add(file)
                try {
                    requireProof(ForgeJavaLexicalLayout.stableEscapeLayout(input, unit))
                    plans += prove(file, input, unit, scope ?: throw Hold())
                } catch (_: Hold) {
                    // A mixed family cannot move only the easy Post declarations.
                }
            }
        }
        if (candidates.isEmpty()) return PassResult(name, emptyList())
        fun hold(): PassResult = PassResult(name, emptyList(), skipped = candidates.map {
            "${project.relativize(it)}: unproved scalar client screen Post group; observers left unchanged"
        })
        if (plans.size != candidates.size) return hold()
        val all = scope ?: return hold()
        val names = plans.flatMap { it.callbacks }
        val boundLegacy = all.units.sumOf { u -> u.findAll(SimpleName::class.java).count { it.identifier.javaLookupKey() == legacy } }
        if (boundLegacy != names.size || names.toSet().size != names.size ||
            all.units.any { u -> u.imports.any { it.nameAsString.startsWith("$screenEvent.$legacy") ||
                it.nameAsString.startsWith("$screenEvent.$target") } ||
                u.findAll(ClassOrInterfaceType::class.java).any { t ->
                    t.nameAsString.javaLookupKey() == target && t.scope.orElse(null).plain("ScreenEvent")
                } }) return hold()
        for (n in names) {
            if (all.units.sumOf { u -> u.findAll(MethodDeclaration::class.java).count { it.nameAsString.javaLookupKey() == n } } != 1 ||
                all.units.any { u ->
                    u.findAll(MethodReferenceExpr::class.java).any { it.identifier.javaLookupKey() == n } ||
                        u.findAll(MethodCallExpr::class.java).any { it.nameAsString.javaLookupKey() == n }
                }) return hold()
        }
        if (apply && plans.any { Files.isSymbolicLink(it.file) || Files.readString(it.file) != it.source }) return hold()
        if (apply) for (p in plans) {
            val out = StringBuilder(p.source)
            for (e in p.edits.asReversed()) out.replace(e.start, e.end, e.change.after)
            output.writeString(p.file, out.toString())
        }
        val changes = plans.flatMap { p -> p.edits.map { it.change } }
        return PassResult(name, changes, acceptedMatches = changes.map { it.ruleId })
    }

    private fun census(project: Path, src: Path, main: Path, parser: JavaParser): Census? {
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
        val projectOwners = sourceOwnersWithCallbackUses(project, main, null, mutableSetOf()) { units += it } ?: return null
        val owners = projectOwners.mapTo(mutableSetOf()) { it.javaLookupKey() }
        if (roles.any { sourceOwnsQualifiedType(owners, it) } ||
            units.any { u -> u.findAll(AnnotationExpr::class.java).any { it.name.identifier.javaLookupKey() == "Mixin" } }) return null
        val mods = units.flatMap { u -> u.types.flatMap { t -> t.annotations.filter { a ->
            a.nameAsString == "Mod" || a.nameAsString == mod
        }.map { a -> Triple(u, t, a) } } }
        val (u, t, m) = mods.singleOrNull() ?: return null
        val full = fqn(u, t)
        val names = full.split('.')
        if (names.size < 2 || !names.all(ident::matches) || !m.isSingleMemberAnnotationExpr ||
            m.nameAsString != "Mod" || u.imports.count { !it.isStatic && !it.isAsterisk && it.nameAsString == mod } != 1 ||
            units.sumOf { v -> v.types.count { fqn(v, it) == full } } != 1) return null
        var physical = main
        for (part in names.dropLast(1) + (names.last() + ".java")) {
            physical = physical.resolve(part)
            if (Files.isSymbolicLink(physical)) return null
        }
        if (!Files.isRegularFile(physical, NOFOLLOW_LINKS)) return null
        val parsed = parser.parse(Files.readString(physical))
        if (!parsed.isSuccessful || parsed.result.orElse(null)?.toString() != u.toString()) return null
        val value = m.asSingleMemberAnnotationExpr().memberValue
        val namespace = value.takeIf { it.isStringLiteralExpr }?.asStringLiteralExpr()?.asString() ?: return null
        if (!modId.matches(namespace) || value.toString() != "\"$namespace\"") return null
        return Census(units, owners, namespace)
    }

    private fun prove(file: Path, input: String, unit: CompilationUnit, c: Census): Plan {
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: throw Hold()
        val ownerKey = fqn(unit, owner)
        requireProof(unit.packageDeclaration.isPresent && owner.isFinal && !owner.isInterface &&
            owner.extendedTypes.isEmpty() && owner.implementedTypes.isEmpty() && owner.typeParameters.isEmpty() &&
            sourceOwnsQualifiedType(c.owners, ownerKey) && c.units.sumOf { u -> u.types.count { fqn(u, it) == ownerKey } } == 1)
        val imports = unit.imports.groupBy { it.name.identifier.javaLookupKey() }
        val reserved = setOf("ScreenEvent", "Dist", "Mod", "SubscribeEvent")
        requireProof(unit.imports.none { it.isStatic || it.isAsterisk } && imports.values.none { it.size > 1 } &&
            setOf(screenEvent, mod, dist, subscribe).all { x ->
                imports[x.substringAfterLast('.')]?.singleOrNull()?.nameAsString == x
            } && unit.findAll(TypeDeclaration::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            unit.findAll(TypeParameter::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            unit.findAll(Parameter::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            unit.findAll(VariableDeclarator::class.java).none { it.nameAsString.javaLookupKey() in reserved })
        subscriber(owner, c.namespace)
        val methods = owner.methods.filter { m ->
            m.parameters.any { p -> p.type.findAll(SimpleName::class.java).any { it.identifier.javaLookupKey() == legacy } }
        }
        requireProof(methods.isNotEmpty())
        val edits = mutableListOf<Edit>()
        val callbacks = mutableListOf<String>()
        for (method in methods) {
            val a = method.annotations.singleOrNull()?.takeIf { it.isNormalAnnotationExpr } ?: throw Hold()
            val flag = a.asNormalAnnotationExpr().pairs.singleOrNull() ?: throw Hold()
            requireProof(method.isPublic && method.isStatic && !method.isNative && !method.isSynchronized &&
                method.type.isVoidType && method.typeParameters.isEmpty() && method.receiverParameter.isEmpty &&
                method.body.isPresent && ident.matches(method.nameAsString) && a.nameAsString == "SubscribeEvent" &&
                flag.nameAsString == "receiveCanceled" && flag.value.isBooleanLiteralExpr && flag.value.asBooleanLiteralExpr().value)
            val param = method.parameters.singleOrNull() ?: throw Hold()
            val post = param.type as? ClassOrInterfaceType ?: throw Hold()
            val family = post.scope.orElseThrow { Hold() }
            requireProof(!param.isVarArgs && param.annotations.isEmpty() && ident.matches(param.nameAsString) &&
                post.nameAsString == "Post" && post.typeArguments.isEmpty && post.annotations.isEmpty() &&
                family.nameAsString == legacy && family.typeArguments.isEmpty && family.annotations.isEmpty() &&
                family.scope.orElse(null).plain("ScreenEvent"))
            callbacks += method.nameAsString
            edits += edit(file, input, family.name, legacy, target)

            val event = param.nameAsString
            val used = method.findAll(NameExpr::class.java).filter { it.nameAsString.javaLookupKey() == event }
            requireProof(used.isNotEmpty())
            for (u in used) {
                val read = u.parentNode.orElse(null) as? MethodCallExpr ?: throw Hold()
                requireProof(u.nameAsString == event && read.scope.orElse(null) === u && read.arguments.isEmpty() &&
                    read.typeArguments.isEmpty && read.nameAsString in scalarNames && inside(read, method))
                if (read.nameAsString == "getPartialTicks")
                    edits += edit(file, input, read.name, "getPartialTicks", "getPartialTick")
            }
            val spellings = method.findAll(SimpleName::class.java).filter { it.identifier.javaLookupKey() == event }
            requireProof(spellings.size == used.size + 1 &&
                spellings.all { s -> s === param.name || used.count { it.name === s } == 1 })
        }
        val ordered = edits.sortedBy { it.start }
        requireProof(ordered.zipWithNext().all { (a, b) -> a.end <= b.start })
        return Plan(file, input, ordered, callbacks)
    }

    private fun subscriber(c: ClassOrInterfaceDeclaration, expected: String) {
        val a = c.annotations.singleOrNull()?.takeIf { it.isNormalAnnotationExpr } ?: throw Hold()
        val args = a.asNormalAnnotationExpr().pairs
        val values = args.associate { it.nameAsString to it.value }
        requireProof(a.nameAsString == "Mod.EventBusSubscriber" && args.size == 3 && values.keys == setOf("modid", "bus", "value") &&
            values.getValue("bus").toString() == "Mod.EventBusSubscriber.Bus.FORGE")
        val side = values.getValue("value")
        val only = if (side.isArrayInitializerExpr) side.asArrayInitializerExpr().values.singleOrNull() else side
        val holder = only as? FieldAccessExpr ?: throw Hold()
        val id = values.getValue("modid")
        requireProof(holder.nameAsString == "CLIENT" && (holder.scope as? NameExpr)?.nameAsString == "Dist" &&
            id.isStringLiteralExpr && id.asStringLiteralExpr().asString() == expected && id.toString() == "\"$expected\"")
    }

    private fun inside(read: MethodCallExpr, method: MethodDeclaration): Boolean {
        var n = read.parentNode.orElse(null)
        while (n != null && n !== method) {
            if (n is TypeDeclaration<*> || n is LambdaExpr || n is MethodDeclaration ||
                n is ObjectCreationExpr && n.anonymousClassBody.isPresent) return false
            n = n.parentNode.orElse(null)
        }
        return n === method
    }

    private fun fqn(unit: CompilationUnit, d: TypeDeclaration<*>): String =
        (unit.packageDeclaration.orElse(null)?.nameAsString?.let { "$it." } ?: "") + d.nameAsString

    private fun Type?.plain(name: String): Boolean = this is ClassOrInterfaceType && nameAsString == name &&
        scope.isEmpty && annotations.isEmpty() && typeArguments.isEmpty()

    private fun edit(file: Path, source: String, node: Node, before: String, after: String): Edit {
        val r = node.range.orElseThrow { Hold() }
        var base = 0
        repeat(r.begin.line - 1) { base = source.indexOf('\n', base) + 1 }
        val start = base + r.begin.column - 1
        val end = base + r.end.column
        requireProof(start >= 0 && end in start..source.length && r.begin.line == r.end.line && source.substring(start, end) == before)
        return Edit(start, end, Change(file, r.begin.line, "Keep the same scalar observations of the native after-screen event",
            before, after, Confidence.HIGH, rule))
    }
}

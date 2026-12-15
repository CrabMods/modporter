package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.stmt.IfStmt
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

/** The target also posts CLIENT level ticks. Move only an existing FORGE
 * subscriber whose first statement already returns for any non-SERVER event. */
internal class ForgeServerLevelTickReads private constructor(private val output: ForwardOutput) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeServerLevelTickReads? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeServerLevelTickReads(output)
        }
    }

    override val name = "Forge server-guarded level tick observations"
    override val order = 15
    private val rule = "forge-server-level-tick-observations"
    override val registeredRuleIds = setOf(rule)
    private val pkg = "net.minecraftforge.event"
    private val outerName = "TickEvent"
    private val fromLeaf = "WorldTickEvent"
    private val toLeaf = "LevelTickEvent"
    private val family = "$pkg.$outerName"
    private val fromType = "$family.$fromLeaf"
    private val toType = "$family.$toLeaf"
    private val subscribe = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private val mod = "net.minecraftforge.fml.common.Mod"
    private val sideType = "net.minecraftforge.fml.LogicalSide"
    private val roles = setOf(family, fromType, toType, "$family.Phase", "$family.Type", sideType,
        subscribe, "net.minecraftforge.eventbus.api.Event", mod, "$mod.EventBusSubscriber",
        "net.minecraftforge.common.MinecraftForge", "net.minecraftforge.event.ForgeEventFactory",
        "net.minecraft.world.level.Level", "net.minecraft.server.level.ServerLevel")
    private val ident = Regex("[A-Za-z_][A-Za-z_0-9]*")
    private val modId = Regex("[a-z][a-z0-9_]{1,63}")
    private val cr = Regex("\\r(?!\\n)")
    private val buildSyntax = Regex("""\b(?:include|includeBuild|sourceSets|sourceDirectorySet|setSrcDirs|srcDirs|srcDir)\b|\bapply[ \t]+from[ \t]*:""")
    private val stockRun = Regex("""source[ \t]+sourceSets[ \t]*\.[ \t]*main[ \t]*;?""")
    private val resourcesOnly = Regex("""sourceSets[ \t]*\.[ \t]*main[ \t]*\.[ \t]*resources[ \t]*\{[ \t]*srcDir[ \t]+(['"])src/generated/resources/?\1[ \t]*}[ \t]*;?""")

    private class Hold : IllegalArgumentException()
    private fun requireProof(ok: Boolean) { if (!ok) throw Hold() }
    private data class Edit(val start: Int, val end: Int, val change: Change)
    private data class Census(val units: List<CompilationUnit>, val owners: Set<String>, val namespace: String)
    private data class Plan(val file: Path, val input: String, val edits: List<Edit>, val callbacks: List<String>)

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
        val candidates = mutableListOf<Path>()
        val plans = mutableListOf<Plan>()
        Files.walk(main).use { paths ->
            for (file in paths.sorted().toList()) {
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.fileName.toString().endsWith(".java")) continue
                val input = Files.readString(file)
                if (fromLeaf !in input || pkg !in input) continue
                val parsed = parser.parse(input)
                if (!parsed.isSuccessful || cr.containsMatchIn(input)) {
                    candidates.add(file)
                    continue
                }
                val unit = parsed.result.orElseThrow()
                if (!hasStockSpelling(unit)) continue
                candidates.add(file)
                try {
                    requireProof(ForgeJavaLexicalLayout.stableEscapeLayout(input, unit))
                    plans += prove(file, input, unit, scope ?: throw Hold())
                } catch (_: Hold) {
                    // Do not split a file or project-level stock event cohort.
                }
            }
        }
        if (candidates.isEmpty()) return PassResult(name, emptyList())
        fun hold() = PassResult(name, emptyList(), skipped = candidates.map {
            "${project.relativize(it)}: unproved server-only level tick group; callbacks left unchanged"
        })
        val c = scope ?: return hold()
        if (plans.size != candidates.size) return hold()
        val callbacks = plans.flatMap { it.callbacks }
        val bound = c.units.sumOf { u -> u.findAll(ClassOrInterfaceType::class.java).count { t ->
            stockLeafSpelling(u, t) } }
        if (bound != callbacks.size || callbacks.toSet().size != callbacks.size) return hold()
        for (callback in callbacks) {
            // A manual use (including an overload family) is not the proved stock subscriber.
            if (c.units.sumOf { u -> u.findAll(MethodDeclaration::class.java).count {
                    it.nameAsString.javaLookupKey() == callback } } != 1 ||
                c.units.any { u ->
                    u.findAll(MethodReferenceExpr::class.java).any { it.identifier.javaLookupKey() == callback } ||
                        u.findAll(MethodCallExpr::class.java).any { it.nameAsString.javaLookupKey() == callback }
                }) return hold()
        }
        if (apply && plans.any { Files.isSymbolicLink(it.file) || Files.readString(it.file) != it.input }) return hold()
        if (apply) for (p in plans) {
            val target = StringBuilder(p.input)
            for (e in p.edits.asReversed()) target.replace(e.start, e.end, e.change.after)
            output.writeString(p.file, target.toString())
        }
        val changes = plans.flatMap { p -> p.edits.map { it.change } }
        return PassResult(name, changes, acceptedMatches = changes.map { it.ruleId })
    }

    private fun stockLeafSpelling(u: CompilationUnit, t: ClassOrInterfaceType): Boolean {
        val spelling = t.nameWithScope.javaLookupKey()
        if (spelling == fromType) return true
        if (spelling != fromLeaf && spelling != "$outerName.$fromLeaf") return false
        return u.packageDeclaration.orElse(null)?.nameAsString?.javaLookupKey() == pkg || u.imports.any { a ->
            val key = a.nameAsString.javaLookupKey()
            if (spelling == fromLeaf) key == fromType || key == family && a.isAsterisk
            else key == family || key == pkg && a.isAsterisk
        }
    }

    private fun hasStockSpelling(u: CompilationUnit): Boolean =
        u.imports.any { it.nameAsString.javaLookupKey() == fromType } ||
            u.findAll(MethodDeclaration::class.java).any { m -> m.parameters.any { param ->
                param.type.findAll(ClassOrInterfaceType::class.java).any { stockLeafSpelling(u, it) }
            } }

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
        for (file in listOf("settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts").map(project::resolve)) {
            if (Files.isSymbolicLink(file)) return null
            if (!Files.exists(file, NOFOLLOW_LINKS)) continue
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > 262_144 ||
                Files.readString(file).lineSequence().map { it.trim() }.any {
                    !it.startsWith("//") && buildSyntax.containsMatchIn(it) &&
                        !stockRun.matches(it) && !resourcesOnly.matches(it)
                }) return null
        }
        val units = mutableListOf<CompilationUnit>()
        val decoded = sourceOwnersWithCallbackUses(project, main, null, mutableSetOf()) { units += it } ?: return null
        val owners = decoded.mapTo(mutableSetOf()) { it.javaLookupKey() }
        if (roles.any { sourceOwnsQualifiedType(owners, it) } ||
            units.any { u -> u.findAll(AnnotationExpr::class.java).any { it.name.identifier.javaLookupKey() == "Mixin" } }) return null
        val modClasses = units.flatMap { u -> u.types.flatMap { t -> t.annotations.filter { a ->
            a.name.identifier.javaLookupKey() == "Mod"
        }.map { a -> Triple(u, t, a) } } }
        val (u, t, annotation) = modClasses.singleOrNull() ?: return null
        val full = fqn(u, t)
        val segments = full.split('.')
        if (segments.size < 2 || !segments.all(ident::matches) ||
            !annotation.isSingleMemberAnnotationExpr || annotation.nameAsString != "Mod" ||
            u.imports.count { !it.isStatic && !it.isAsterisk && it.nameAsString == mod } != 1 ||
            u.imports.count { it.name.identifier.javaLookupKey() == "Mod" } != 1 ||
            u.findAll(TypeDeclaration::class.java).any { it.nameAsString.javaLookupKey() == "Mod" } ||
            units.sumOf { v -> v.types.count { fqn(v, it) == full } } != 1) return null
        var physical = main
        for (part in segments.dropLast(1) + (segments.last() + ".java")) {
            physical = physical.resolve(part)
            if (Files.isSymbolicLink(physical)) return null
        }
        if (!Files.isRegularFile(physical, NOFOLLOW_LINKS)) return null
        val same = parser.parse(Files.readString(physical))
        if (!same.isSuccessful || same.result.orElse(null)?.toString() != u.toString()) return null
        val value = annotation.asSingleMemberAnnotationExpr().memberValue
        val namespace = value.takeIf { it.isStringLiteralExpr }?.asStringLiteralExpr()?.asString() ?: return null
        if (!modId.matches(namespace) || value.toString() != "\"$namespace\"") return null
        return Census(units, owners, namespace)
    }

    private fun prove(file: Path, input: String, u: CompilationUnit, c: Census): Plan {
        val owner = u.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: throw Hold()
        val key = fqn(u, owner)
        requireProof(u.packageDeclaration.isPresent && owner.isPublic && owner.isFinal && !owner.isInterface &&
            owner.extendedTypes.isEmpty() && owner.implementedTypes.isEmpty() && owner.typeParameters.isEmpty() &&
            sourceOwnsQualifiedType(c.owners, key.javaLookupKey()) && c.units.sumOf { v -> v.types.count {
                fqn(v, it).javaLookupKey() == key.javaLookupKey()
            } } == 1)
        val imports = u.imports.groupBy { it.name.identifier.javaLookupKey() }
        requireProof(u.imports.none { it.isStatic || it.isAsterisk } && imports.values.none { it.size > 1 } &&
            imports["Mod"]?.singleOrNull()?.nameAsString == mod &&
            imports["SubscribeEvent"]?.singleOrNull()?.nameAsString == subscribe)
        val direct = imports[fromLeaf]?.singleOrNull()?.takeIf { it.nameAsString == fromType }
        val binding = direct ?: imports[outerName]?.singleOrNull()?.takeIf { it.nameAsString == family } ?: throw Hold()
        val outer = direct == null
        val reserved = setOf(toLeaf, "Mod", "SubscribeEvent", "LogicalSide", outerName, fromLeaf)
        requireProof(imports["LogicalSide"]?.singleOrNull()?.nameAsString == sideType &&
            u.findAll(TypeDeclaration::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            u.findAll(TypeParameter::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            u.findAll(Parameter::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            u.findAll(VariableDeclarator::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            !imports.containsKey(toLeaf) &&
            !sourceOwnsQualifiedType(c.owners, key.substringBeforeLast('.') + "." + toLeaf))
        val marker = owner.annotations.singleOrNull()?.takeIf { it.isNormalAnnotationExpr } ?: throw Hold()
        val elements = marker.asNormalAnnotationExpr().pairs
        val v = elements.associate { it.nameAsString to it.value }
        requireProof(marker.nameAsString == "Mod.EventBusSubscriber" && elements.size == 2 &&
            v.keys == setOf("modid", "bus") && v.getValue("bus").toString() == "Mod.EventBusSubscriber.Bus.FORGE" &&
            v.getValue("modid").isStringLiteralExpr && v.getValue("modid").toString() == "\"${c.namespace}\"")
        val edits = mutableListOf<Edit>()
        if (direct != null) edits += edit(file, input, direct.name, fromType, toType)
        val callbacks = mutableListOf<String>()
        val recognized = mutableListOf<SimpleName>()
        for (method in owner.methods) {
            if (method.parameters.none { p -> p.type.findAll(SimpleName::class.java).any {
                    it.identifier.javaLookupKey() == fromLeaf } }) continue
            val a = method.annotations.singleOrNull()?.takeIf { it.isNormalAnnotationExpr } ?: throw Hold()
            val flag = a.asNormalAnnotationExpr().pairs.singleOrNull() ?: throw Hold()
            requireProof(a.nameAsString == "SubscribeEvent" && flag.nameAsString == "receiveCanceled" &&
                flag.value.isBooleanLiteralExpr && flag.value.asBooleanLiteralExpr().value &&
                method.isPublic && method.isStatic && !method.isNative && !method.isSynchronized && method.type.isVoidType &&
                method.body.isPresent && method.typeParameters.isEmpty() && method.receiverParameter.isEmpty &&
                ident.matches(method.nameAsString))
            val param = method.parameters.singleOrNull() ?: throw Hold()
            val type = param.type as? ClassOrInterfaceType ?: throw Hold()
            val qualifier = type.scope.orElse(null)
            requireProof(!param.isVarArgs && param.annotations.isEmpty() && ident.matches(param.nameAsString) &&
                type.nameAsString == fromLeaf && type.typeArguments.isEmpty() && type.annotations.isEmpty() &&
                (if (outer) qualifier.plain(outerName) else qualifier == null))
            recognized += type.name
            edits += edit(file, input, type.name, fromLeaf, toLeaf)
            callbacks += method.nameAsString

            val receiver = param.nameAsString
            requireProof(startsWithServerGuard(method, receiver))
            val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString.javaLookupKey() == receiver }
            for (use in uses) {
                val read = use.parentNode.orElse(null) ?: throw Hold()
                requireProof(use.nameAsString == receiver && inside(read, method))
                when (read) {
                    is FieldAccessExpr -> {
                        requireProof(read.scope === use && read.typeArguments.isEmpty() &&
                            read.nameAsString in setOf("side", "phase", "world"))
                        val raw = read.parentNode.orElse(null)
                        requireProof(raw !is AssignExpr || raw.target !== read)
                        if (read.nameAsString == "world") edits += edit(file, input, read.name, "world", "level")
                    }
                    is MethodCallExpr -> requireProof(read.scope.orElse(null) === use && read.nameAsString == "haveTime" &&
                        read.arguments.isEmpty() && read.typeArguments.isEmpty())
                    else -> throw Hold()
                }
            }
            val names = method.findAll(SimpleName::class.java).filter { it.identifier.javaLookupKey() == receiver }
            requireProof(names.size == uses.size + 1 &&
                names.all { n -> n === param.name || uses.count { it.name === n } == 1 })
        }
        requireProof(callbacks.isNotEmpty() && u.findAll(SimpleName::class.java).all { n ->
            val word = n.identifier.javaLookupKey()
            n.findAncestor(ImportDeclaration::class.java).orElse(null) === binding ||
                (word != toLeaf && (word != fromLeaf || recognized.any { it === n }))
        })
        val ordered = edits.sortedBy { it.start }
        requireProof(ordered.zipWithNext().all { (a, b) -> a.end <= b.start })
        return Plan(file, input, ordered, callbacks)
    }

    private fun startsWithServerGuard(m: MethodDeclaration, receiver: String): Boolean {
        val guard = m.body.orElse(null)?.statements?.firstOrNull() as? IfStmt ?: return false
        if (guard.elseStmt.isPresent) return false
        val out = guard.thenStmt.let { if (it.isBlockStmt) it.asBlockStmt().statements.singleOrNull() else it }
            ?: return false
        if (!out.isReturnStmt || out.asReturnStmt().expression.isPresent) return false
        val test = unparen(guard.condition) as? BinaryExpr ?: return false
        if (test.operator != BinaryExpr.Operator.NOT_EQUALS) return false
        fun from(e: Expression, name: String, field: String): Boolean {
            val select = unparen(e) as? FieldAccessExpr ?: return false
            return select.nameAsString == field && select.typeArguments.isEmpty() &&
                (unparen(select.scope) as? NameExpr)?.nameAsString == name
        }
        fun pair(left: Expression, right: Expression) =
            from(left, receiver, "side") && from(right, "LogicalSide", "SERVER")
        return pair(test.left, test.right) || pair(test.right, test.left)
    }

    private fun unparen(expr: Expression): Expression {
        var current = expr
        while (current.isEnclosedExpr) current = current.asEnclosedExpr().inner
        return current
    }

    private fun inside(call: Node, method: MethodDeclaration): Boolean {
        var n = call.parentNode.orElse(null)
        while (n != null && n !== method) {
            if (n is TypeDeclaration<*> || n is LambdaExpr || n is MethodDeclaration ||
                n is ObjectCreationExpr && n.anonymousClassBody.isPresent) return false
            n = n.parentNode.orElse(null)
        }
        return n === method
    }

    private fun fqn(u: CompilationUnit, d: TypeDeclaration<*>): String =
        (u.packageDeclaration.orElse(null)?.nameAsString?.let { "$it." } ?: "") + d.nameAsString

    private fun Type?.plain(name: String): Boolean = this is ClassOrInterfaceType && nameAsString == name &&
        scope.isEmpty() && annotations.isEmpty() && typeArguments.isEmpty()

    private fun edit(file: Path, input: String, node: Node, before: String, after: String): Edit {
        val range = node.range.orElseThrow { Hold() }
        var line = 0
        repeat(range.begin.line - 1) { line = input.indexOf('\n', line) + 1 }
        val start = line + range.begin.column - 1
        val end = line + range.end.column
        requireProof(start >= 0 && end in start..input.length && range.begin.line == range.end.line &&
            input.substring(start, end) == before)
        return Edit(start, end, Change(file, range.begin.line, "Keep the existing server-only tick observations",
            before, after, Confidence.HIGH, rule))
    }
}

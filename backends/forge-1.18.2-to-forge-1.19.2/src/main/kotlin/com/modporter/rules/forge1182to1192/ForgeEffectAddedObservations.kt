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

/** Preserve selected stock effect-added observations at the existing Forge-bus callback.
 * The stock post still occurs before the insertion/update. No other effect family is inferred. */
internal class ForgeEffectAddedObservations private constructor(private val output: ForwardOutput) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeEffectAddedObservations? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeEffectAddedObservations(output)
        }
    }

    override val name = "Forge native effect-added observations"
    override val order = 15
    private val rule = "forge-native-effect-added-observations"
    override val registeredRuleIds = setOf(rule)
    private val pkg = "net.minecraftforge.event.entity.living"
    private val fromOuter = "PotionEvent"
    private val fromLeaf = "PotionAddedEvent"
    private val toOuter = "MobEffectEvent"
    private val toLeaf = "Added"
    private val fromFamily = "$pkg.$fromOuter"
    private val fromType = "$fromFamily.$fromLeaf"
    private val toFamily = "$pkg.$toOuter"
    private val toType = "$toFamily.$toLeaf"
    private val subscribe = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private val mod = "net.minecraftforge.fml.common.Mod"
    private val roles = setOf(fromFamily, fromType, toFamily, toType, "$pkg.LivingEvent",
        "net.minecraftforge.event.entity.EntityEvent", subscribe, "net.minecraftforge.eventbus.api.Event",
        mod, "$mod.EventBusSubscriber", "net.minecraftforge.common.MinecraftForge",
        "net.minecraft.world.entity.Entity", "net.minecraft.world.entity.LivingEntity",
        "net.minecraft.world.effect.MobEffectInstance")
    // The old inherited getEntity() is deliberately omitted: its old declared result
    // is Entity, whereas the target override is covariant and can change overload selection.
    private val getters = mapOf("getEntityLiving" to "getEntity", "getPotionEffect" to "getEffectInstance",
        "getOldPotionEffect" to "getOldEffectInstance", "getPotionSource" to "getEffectSource")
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
            "${project.relativize(it)}: unproved stock effect-added event group; callbacks left unchanged"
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
        if (spelling != fromLeaf && spelling != "$fromOuter.$fromLeaf") return false
        return u.packageDeclaration.orElse(null)?.nameAsString?.javaLookupKey() == pkg || u.imports.any { a ->
            val key = a.nameAsString.javaLookupKey()
            if (spelling == fromLeaf) key == fromType || key == fromFamily && a.isAsterisk
            else key == fromFamily || key == pkg && a.isAsterisk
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
        val binding = u.imports.singleOrNull { it.nameAsString == fromType || it.nameAsString == fromFamily } ?: throw Hold()
        val outer = binding.nameAsString == fromFamily
        val newImport = if (outer) toFamily else toType
        val introduced = if (outer) setOf(toOuter, toLeaf) else setOf(toLeaf)
        val reserved = introduced + setOf("Mod", "SubscribeEvent", fromOuter, fromLeaf)
        requireProof(u.findAll(TypeDeclaration::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            u.findAll(TypeParameter::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            u.findAll(Parameter::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            u.findAll(VariableDeclarator::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            introduced.none { imports.containsKey(it) } &&
            introduced.none { sourceOwnsQualifiedType(c.owners, key.substringBeforeLast('.') + "." + it) })
        val marker = owner.annotations.singleOrNull()?.takeIf { it.isNormalAnnotationExpr } ?: throw Hold()
        val elements = marker.asNormalAnnotationExpr().pairs
        val v = elements.associate { it.nameAsString to it.value }
        requireProof(marker.nameAsString == "Mod.EventBusSubscriber" && elements.size == 2 &&
            v.keys == setOf("modid", "bus") && v.getValue("bus").toString() == "Mod.EventBusSubscriber.Bus.FORGE" &&
            v.getValue("modid").isStringLiteralExpr && v.getValue("modid").toString() == "\"${c.namespace}\"")
        val edits = mutableListOf(edit(file, input, binding.name, binding.nameAsString, newImport))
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
                (if (outer) qualifier.plain(fromOuter) else qualifier == null))
            if (qualifier != null) {
                recognized += qualifier.name
                edits += edit(file, input, qualifier.name, fromOuter, toOuter)
            }
            recognized += type.name
            edits += edit(file, input, type.name, fromLeaf, toLeaf)
            callbacks += method.nameAsString

            val receiver = param.nameAsString
            val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString.javaLookupKey() == receiver }
            requireProof(uses.isNotEmpty())
            for (use in uses) {
                val read = use.parentNode.orElse(null) as? MethodCallExpr ?: throw Hold()
                requireProof(use.nameAsString == receiver && read.scope.orElse(null) === use &&
                    read.arguments.isEmpty() && read.typeArguments.isEmpty && inside(read, method))
                val after = getters[read.nameAsString] ?: throw Hold()
                edits += edit(file, input, read.name, read.nameAsString, after)
            }
            val names = method.findAll(SimpleName::class.java).filter { it.identifier.javaLookupKey() == receiver }
            requireProof(names.size == uses.size + 1 &&
                names.all { n -> n === param.name || uses.count { it.name === n } == 1 })
        }
        requireProof(callbacks.isNotEmpty() && u.findAll(SimpleName::class.java).all { n ->
            val word = n.identifier.javaLookupKey()
            n.findAncestor(ImportDeclaration::class.java).orElse(null) === binding ||
                (word !in introduced && (word != fromLeaf && (!outer || word != fromOuter) ||
                    recognized.any { it === n }))
        })
        val ordered = edits.sortedBy { it.start }
        requireProof(ordered.zipWithNext().all { (a, b) -> a.end <= b.start })
        return Plan(file, input, ordered, callbacks)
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
        return Edit(start, end, Change(file, range.begin.line, "Observe the same fields at the native effect-added post",
            before, after, Confidence.HIGH, rule))
    }
}

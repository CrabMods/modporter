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

/** Rename the typed entity read in the same stock crop growth observation. */
internal class ForgeCropGrowthPostReads private constructor(private val output: ForwardOutput, private val pre: Boolean) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeCropGrowthPostReads? =
            choose(context, output, claimed, pre = false)

        fun selectPre(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeCropGrowthPostReads? =
            choose(context, output, claimed, pre = true)

        private fun choose(context: MigrationContext, output: ForwardOutput, claimed: Boolean, pre: Boolean): ForgeCropGrowthPostReads? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeCropGrowthPostReads(output, pre)
        }
    }

    private val phase = if (pre) "pre" else "post"
    override val name = "Forge stock crop growth $phase callbacks"
    override val order = 15
    private val rule = "forge-native-crop-growth-$phase"
    override val registeredRuleIds = setOf(rule)
    private val leaf = if (pre) "Pre" else "Post"
    private val sibling = if (pre) "Post" else "Pre"
    private val sourceType = "net.minecraftforge.event.world.BlockEvent.CropGrowEvent.$leaf"
    private val targetType = "net.minecraftforge.event.level.BlockEvent.CropGrowEvent.$leaf"
    private val subscribe = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private val mod = "net.minecraftforge.fml.common.Mod"
    private val roles = setOf(sourceType, targetType, "net.minecraftforge.event.world.BlockEvent",
        "net.minecraftforge.event.world.BlockEvent.CropGrowEvent", "net.minecraftforge.event.level.BlockEvent",
        "net.minecraftforge.event.level.BlockEvent.CropGrowEvent", "net.minecraftforge.common.ForgeHooks",
        "net.minecraftforge.common.MinecraftForge", "net.minecraftforge.eventbus.api.Event",
        "net.minecraftforge.eventbus.api.Event.HasResult", "net.minecraftforge.eventbus.api.Cancelable",
        subscribe, "$mod.EventBusSubscriber", "net.minecraft.world.level.Level", "net.minecraft.world.level.LevelAccessor",
        "net.minecraft.world.level.block.CropBlock", "net.minecraft.world.level.block.state.BlockState", "net.minecraft.core.BlockPos")
    private val renames = mapOf("getWorld" to "getLevel")
    private val reads = if (pre) setOf("getPos", "getState", "getResult") else setOf("getPos", "getOriginalState", "getState")
    private val controls = emptySet<String>()
    private val ident = Regex("[A-Za-z_][A-Za-z_0-9]*")
    private val cr = Regex("\\r(?!\\n)")

    private class Hold : IllegalArgumentException()
    private fun requireProof(ok: Boolean) { if (!ok) throw Hold() }
    private data class Edit(val start: Int, val end: Int, val change: Change)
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
        val scope by lazy { ForgeStockObserverCensus.inspect(project, src, main, parser, roles) }
        val candidates = mutableListOf<Path>()
        val plans = mutableListOf<Plan>()
        Files.walk(main).use { paths ->
            for (file in paths.sorted().toList()) {
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.fileName.toString().endsWith(".java")) continue
                val input = Files.readString(file)
                if (leaf !in input || sourceType !in input || renames.keys.none { it in input }) continue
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
            "${project.relativize(it)}: unproved stock crop growth $phase subscriber; source retained"
        })
        val c = scope ?: return hold()
        if (plans.size != candidates.size) return hold()
        val callbacks = plans.flatMap { it.callbacks }
        if (callbacks.toSet().size != callbacks.size || c.units.any { hasAuthoredSource(it) }) return hold()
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
        val n = t.nameWithScope.javaLookupKey()
        if (n == sourceType) return true
        val owner = sourceType.substringBeforeLast('.')
        return n == leaf && (u.packageDeclaration.orElse(null)?.nameAsString?.javaLookupKey() == owner ||
            u.imports.any { a ->
                val key = a.nameAsString.javaLookupKey()
                key == sourceType && !a.isAsterisk || key == owner && a.isAsterisk
            })
    }

    private fun hasStockSpelling(u: CompilationUnit): Boolean =
        u.imports.any { it.nameAsString.javaLookupKey() == sourceType } ||
            u.findAll(MethodDeclaration::class.java).any { m -> m.parameters.any { param ->
                param.type.findAll(ClassOrInterfaceType::class.java).any { stockLeafSpelling(u, it) }
            } }

    private fun hasAuthoredSource(u: CompilationUnit): Boolean {
        if (u.findAll(ObjectCreationExpr::class.java).any { stockLeafSpelling(u, it.type) } ||
            u.findAll(ClassOrInterfaceDeclaration::class.java).any { c -> c.extendedTypes.any { stockLeafSpelling(u, it) } } ||
            u.findAll(MethodReferenceExpr::class.java).any { ref ->
                ref.identifier == "new" && ref.scope.findAll(ClassOrInterfaceType::class.java).any { stockLeafSpelling(u, it) }
            }) return true
        return u.findAll(ClassOrInterfaceType::class.java).any { stockLeafSpelling(u, it) } &&
            u.findAll(MethodCallExpr::class.java).any { it.nameAsString.javaLookupKey() == "post" }
    }


    private fun prove(file: Path, input: String, u: CompilationUnit, c: ForgeStockObserverCensus.Census): Plan {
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
        val postImport = imports[leaf]?.singleOrNull() ?: throw Hold()
        requireProof(postImport.nameAsString == sourceType &&
            u.imports.none { it.nameAsString.javaLookupKey().startsWith("net.minecraftforge.event.world.BlockEvent") && it !== postImport })
        // Keep a file mixing observer phases or legacy family members together.
        requireProof(u.findAll(ClassOrInterfaceType::class.java).none {
            it.nameWithScope.javaLookupKey() in setOf(sibling, "CropGrowEvent", "BlockEvent") ||
                it.nameWithScope.javaLookupKey().endsWith(".CropGrowEvent.$sibling")
        })
        val reserved = setOf("Mod", "SubscribeEvent", leaf)
        requireProof(u.findAll(TypeDeclaration::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            u.findAll(TypeParameter::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            u.findAll(Parameter::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            u.findAll(VariableDeclarator::class.java).none { it.nameAsString.javaLookupKey() in reserved })
        val marker = owner.annotations.singleOrNull()?.takeIf { it.isNormalAnnotationExpr } ?: throw Hold()
        val elements = marker.asNormalAnnotationExpr().pairs
        val v = elements.associate { it.nameAsString to it.value }
        requireProof(marker.nameAsString == "Mod.EventBusSubscriber" && elements.size == 2 &&
            v.keys == setOf("modid", "bus") && v.getValue("bus").toString() == "Mod.EventBusSubscriber.Bus.FORGE" &&
            v.getValue("modid").isStringLiteralExpr && v.getValue("modid").toString() == "\"${c.namespace}\"")
        val edits = mutableListOf<Edit>()
        val callbacks = mutableListOf<String>()
        val recognized = mutableListOf<SimpleName>()
        for (method in owner.methods) {
            if (method.parameters.none { p -> p.type.findAll(SimpleName::class.java).any {
                    it.identifier.javaLookupKey() == leaf } }) continue
            val a = method.annotations.singleOrNull() ?: throw Hold()
            val flag = if (a.isNormalAnnotationExpr) a.asNormalAnnotationExpr().pairs.singleOrNull() else null
            requireProof(a.nameAsString == "SubscribeEvent" &&
                (a.isMarkerAnnotationExpr || flag != null && flag.nameAsString == "receiveCanceled" && flag.value.isBooleanLiteralExpr) &&
                method.isPublic && method.isStatic && !method.isNative && !method.isSynchronized && method.type.isVoidType &&
                method.body.isPresent && method.typeParameters.isEmpty() && method.receiverParameter.isEmpty &&
                ident.matches(method.nameAsString))
            val param = method.parameters.singleOrNull() ?: throw Hold()
            val type = param.type as? ClassOrInterfaceType ?: throw Hold()
            requireProof(!param.isVarArgs && param.annotations.isEmpty() && ident.matches(param.nameAsString) &&
                type.plain(leaf))
            recognized += type.name
            callbacks += method.nameAsString

            val receiver = param.nameAsString
            val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString.javaLookupKey() == receiver }
            requireProof(uses.isNotEmpty())
            for (use in uses) {
                val read = use.parentNode.orElse(null) as? MethodCallExpr ?: throw Hold()
                requireProof(use.nameAsString == receiver && read.scope.orElse(null) === use &&
                    read.typeArguments.isEmpty() && inside(read, method))
                val member = read.nameAsString
                val modern = renames[member]
                requireProof((modern != null || member in reads) && read.arguments.isEmpty() ||
                    member in controls && read.arguments.size == 1)
                if (modern != null) edits += edit(file, input, read.name, member, modern)
            }
            val names = method.findAll(SimpleName::class.java).filter { it.identifier.javaLookupKey() == receiver }
            requireProof(names.size == uses.size + 1 &&
                names.all { n -> n === param.name || uses.count { it.name === n } == 1 })
        }
        requireProof(edits.isNotEmpty() && callbacks.isNotEmpty() && u.findAll(SimpleName::class.java).all { n ->
            val word = n.identifier.javaLookupKey()
            n.findAncestor(ImportDeclaration::class.java).isPresent ||
                (word != leaf || recognized.any { it === n })
        })
        edits += edit(file, input, postImport.name, sourceType, targetType)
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
        return Edit(start, end, Change(file, range.begin.line, "Read the same native crop growth $phase observer",
            before, after, Confidence.HIGH, rule))
    }
}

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

/** Rename the typed entity read in the same stock block highlight callback. */
internal class ForgeBlockHighlightReads private constructor(private val output: ForwardOutput) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeBlockHighlightReads? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeBlockHighlightReads(output)
        }
    }

    override val name = "Forge stock block highlight callbacks"
    override val order = 15
    private val rule = "forge-native-block-highlight"
    override val registeredRuleIds = setOf(rule)
    private val leaf = "HighlightBlock"
    private val sourceOuter = "net.minecraftforge.client.event.DrawSelectionEvent"
    private val targetOuter = "net.minecraftforge.client.event.RenderHighlightEvent"
    private val dist = "net.minecraftforge.api.distmarker.Dist"
    private val sourceNested = "DrawSelectionEvent.HighlightBlock"
    private val targetNested = "RenderHighlightEvent.Block"
    private val sourceType = "$sourceOuter.$leaf"
    private val subscribe = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private val mod = "net.minecraftforge.fml.common.Mod"
    private val roles = setOf(sourceType, sourceOuter, targetOuter, "$targetOuter.Block", dist,
        "net.minecraftforge.client.ForgeHooksClient", "net.minecraftforge.common.MinecraftForge",
        "net.minecraft.client.renderer.LevelRenderer", "net.minecraft.client.Camera", "net.minecraft.world.phys.BlockHitResult",
        "net.minecraft.client.renderer.MultiBufferSource", "com.mojang.blaze3d.vertex.PoseStack",
        "net.minecraftforge.eventbus.api.Event", "net.minecraftforge.eventbus.api.Cancelable", subscribe, "$mod.EventBusSubscriber")
    private val renames = mapOf("getPartialTicks" to "getPartialTick")
    private val reads = setOf("getPoseStack", "getMultiBufferSource", "getTarget", "isCanceled")
    private val ident = Regex("[A-Za-z_][A-Za-z_0-9]*")
    private val cr = Regex("\\r(?!\\n)")

    private class Hold : IllegalArgumentException()
    private fun requireProof(ok: Boolean) { if (!ok) throw Hold() }
    private data class Edit(val start: Int, val end: Int, val change: Change)
    private data class Plan(val file: Path, val input: String, val edits: List<Edit>, val callbacks: List<String>, val owner: String)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val src = project.resolve("src")
        val main = src.resolve("main/java")
        if (listOf(src, main.parent, main).any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(main, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val scope by lazy { ForgeStockObserverCensus.inspect(project, src, main, parser, roles, highlight = true) }
        val candidates = mutableListOf<Path>()
        val plans = mutableListOf<Plan>()
        Files.walk(main).use { paths ->
            for (file in paths.sorted().toList()) {
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.fileName.toString().endsWith(".java")) continue
                val input = Files.readString(file)
                if (sourceNested !in input || sourceOuter !in input || renames.keys.none { it in input }) continue
                val parsed = parser.parse(input)
                if (!parsed.isSuccessful || cr.containsMatchIn(input)) {
                    candidates.add(file)
                    continue
                }
                val unit = parsed.result.orElseThrow()
                if (unit.imports.none { !it.isAsterisk && !it.isStatic && it.nameAsString == sourceOuter }) continue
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
            "${project.relativize(it)}: unproved stock block highlight subscriber; source retained"
        })
        val c = scope ?: return hold()
        if (plans.size != candidates.size) return hold()
        val callbacks = plans.flatMap { it.callbacks }
        if (callbacks.toSet().size != callbacks.size || c.units.any { hasAuthoredSource(it) }) return hold()
        for (plan in plans) for (callback in plan.callbacks) {
            if (c.units.any { u ->
                u.findAll(ClassOrInterfaceDeclaration::class.java).any { type ->
                    type.extendedTypes.any { it.nameAsString == plan.owner.substringAfterLast('.') }
                } ||
                u.findAll(MethodReferenceExpr::class.java).any { it.identifier.javaLookupKey() == callback } ||
                u.findAll(MethodCallExpr::class.java).any { call ->
                    call.nameAsString.javaLookupKey() == callback && !distinctHelper(c, u, call, plan.owner)
                }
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
        if (n == sourceNested && u.imports.any { !it.isAsterisk && !it.isStatic && it.nameAsString == sourceOuter })
            return true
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
        requireProof(u.packageDeclaration.isPresent && owner.isPublic && !owner.isInterface &&
            owner.extendedTypes.isEmpty() && owner.implementedTypes.isEmpty() && owner.typeParameters.isEmpty() &&
            sourceOwnsQualifiedType(c.owners, key.javaLookupKey()) && c.units.sumOf { v -> v.types.count {
                fqn(v, it).javaLookupKey() == key.javaLookupKey()
            } } == 1)
        val imports = u.imports.groupBy { it.name.identifier.javaLookupKey() }
        requireProof(u.imports.none { it.isStatic || it.isAsterisk } && imports.values.none { it.size > 1 } &&
            imports["Mod"]?.singleOrNull()?.nameAsString == mod &&
            imports["SubscribeEvent"]?.singleOrNull()?.nameAsString == subscribe)
        val eventImport = imports["DrawSelectionEvent"]?.singleOrNull() ?: throw Hold()
        requireProof(eventImport.nameAsString == sourceOuter && imports["Dist"]?.singleOrNull()?.nameAsString == dist &&
            imports["RenderHighlightEvent"] == null && "RenderHighlightEvent" !in input)
        val reserved = setOf("Mod", "SubscribeEvent", "Dist", "DrawSelectionEvent", "RenderHighlightEvent", leaf)
        requireProof(u.findAll(TypeDeclaration::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            u.findAll(TypeParameter::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            u.findAll(Parameter::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            u.findAll(VariableDeclarator::class.java).none { it.nameAsString.javaLookupKey() in reserved })
        val marker = owner.annotations.singleOrNull()?.takeIf { it.isNormalAnnotationExpr } ?: throw Hold()
        val elements = marker.asNormalAnnotationExpr().pairs
        val v = elements.associate { it.nameAsString to it.value }
        requireProof(marker.nameAsString == "Mod.EventBusSubscriber" && elements.size == 3 &&
            v.keys == setOf("modid", "bus", "value") && v.getValue("bus").toString() == "Mod.EventBusSubscriber.Bus.FORGE" &&
            v.getValue("value").toString() == "Dist.CLIENT" &&
            ForgeStockObserverCensus.matchesNamespace(c, u, v.getValue("modid")))
        val edits = mutableListOf<Edit>()
        val callbacks = mutableListOf<String>()
        val recognized = mutableListOf<ClassOrInterfaceType>()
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
                type.toString() == sourceNested)
            recognized += type
            edits += edit(file, input, type, sourceNested, targetNested)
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
                // Old inherited getEntity() returned Entity. The modern
                // PlayerEvent override returns Player, which can change overload selection.
                requireProof((modern != null || member in reads) && read.arguments.isEmpty() ||
                    member == "setCanceled" && read.arguments.singleOrNull()?.toString() == "true")
                if (modern != null) edits += edit(file, input, read.name, member, modern)
            }
            val names = method.findAll(SimpleName::class.java).filter { it.identifier.javaLookupKey() == receiver }
            requireProof(names.size == uses.size + 1 &&
                names.all { n -> n === param.name || uses.count { it.name === n } == 1 })
        }
        requireProof(edits.isNotEmpty() && callbacks.isNotEmpty() && u.findAll(SimpleName::class.java).all { n ->
            val word = n.identifier.javaLookupKey()
            n.findAncestor(ImportDeclaration::class.java).isPresent ||
                (word !in setOf(leaf, "DrawSelectionEvent") ||
                    recognized.any { it.name === n || it.scope.orElse(null)?.name === n })
        })
        edits += edit(file, input, eventImport.name, sourceOuter, targetOuter)
        val ordered = edits.sortedBy { it.start }
        requireProof(ordered.zipWithNext().all { (a, b) -> a.end <= b.start })
        return Plan(file, input, ordered, callbacks, fqn(u, owner))
    }

    private fun distinctHelper(c: ForgeStockObserverCensus.Census, u: CompilationUnit, call: MethodCallExpr, owner: String): Boolean {
        val q = call.scope.orElse(null) as? NameExpr ?: return false
        val (v, helper) = ForgeStockObserverCensus.topLevelFromQualifier(c, u, q) ?: return false
        if (fqn(v, helper) == owner || call.typeArguments.isPresent || helper.isInterface ||
            helper.extendedTypes.isNotEmpty() || helper.implementedTypes.isNotEmpty()) return false
        val method = helper.methods.filter { it.nameAsString.javaLookupKey() == call.nameAsString.javaLookupKey() }
            .singleOrNull() ?: return false
        return method.isStatic && method.parameters.size == call.arguments.size &&
            method.parameters.all { !it.isVarArgs && it.type.findAll(SimpleName::class.java).none { n ->
                n.identifier.javaLookupKey() in setOf(leaf, "DrawSelectionEvent", "RenderHighlightEvent")
            } }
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
        return Edit(start, end, Change(file, range.begin.line, "Read the same native block highlight callback",
            before, after, Confidence.HIGH, rule))
    }
}

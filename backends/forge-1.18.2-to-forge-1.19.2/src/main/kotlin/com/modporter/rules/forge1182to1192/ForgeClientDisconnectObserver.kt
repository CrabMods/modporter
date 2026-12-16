package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Position
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** The stock non-cancellable client disconnect notification, not the server player logout event. */
internal class ForgeClientDisconnectObserver private constructor(private val output: ForwardOutput) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeClientDisconnectObserver? =
            if (!claimed && context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
                "forge1182-forge1192" in context.route.rulePacks && context.source.platform == "forge@1.18.2" &&
                context.target.platform == "forge@1.19.2") ForgeClientDisconnectObserver(output) else null
    }

    override val name = "Forge stock client disconnect observers"
    override val order = 15
    private val rule = "forge-native-client-disconnect-observer"
    override val registeredRuleIds = setOf(rule)
    private val outer = "net.minecraftforge.client.event.ClientPlayerNetworkEvent"
    private val old = "LoggedOutEvent"
    private val target = "LoggingOut"
    private val mod = "net.minecraftforge.fml.common.Mod"
    private val dist = "net.minecraftforge.api.distmarker.Dist"
    private val subscribe = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private val roles = setOf(outer, "$outer.$old", "$outer.$target", mod, "$mod.EventBusSubscriber", dist, subscribe,
        "net.minecraftforge.eventbus.api.Event", "net.minecraftforge.common.MinecraftForge",
        "net.minecraftforge.client.ForgeHooksClient", "net.minecraft.client.Minecraft")
    private val cr = Regex("\\r(?!\\n)")

    private data class Edit(val from: Int, val until: Int, val change: Change)
    private data class Plan(val path: Path, val before: String, val callback: String, val edits: List<Edit>)
    private enum class NamespaceProof { LEGACY, SYMBOLIC_MANIFEST }
    private data class ResolvedCensus(val census: ForgeStockObserverCensus.Census, val proof: NamespaceProof)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val src = project.resolve("src")
        val main = src.resolve("main/java")
        if (listOf(src, main.parent, main).any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(main, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val census by lazy {
            ForgeStockObserverCensus.inspect(project, src, main, parser, roles)?.let { ResolvedCensus(it, NamespaceProof.LEGACY) } ?:
                ForgeStockObserverCensus.inspectImportedNamespace(project, src, main, parser, roles)
                    ?.let { ResolvedCensus(it, NamespaceProof.SYMBOLIC_MANIFEST) }
        }
        val candidates = mutableListOf<Path>()
        val plans = mutableListOf<Plan>()
        Files.walk(main).use { paths ->
            for (file in paths.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val source = Files.readString(file)
                if ("$outer.$old" !in source) continue
                val parsed = parser.parse(source)
                if (!parsed.isSuccessful || cr.containsMatchIn(source)) {
                    candidates.add(file)
                    continue
                }
                val unit = parsed.result.orElseThrow()
                if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == "$outer.$old" }) continue
                candidates.add(file)
                val scope = census ?: continue
                prove(file, source, unit, scope)?.let(plans::add)
            }
        }
        if (candidates.isEmpty()) return PassResult(name, emptyList())
        fun hold() = PassResult(name, emptyList(), skipped = candidates.map {
            "${project.relativize(it)}: unproved stock client disconnect subscriber; source retained"
        })
        val scope = census ?: return hold()
        val projectUnits = scope.census.units
        if (plans.size != candidates.size ||
            projectUnits.sumOf { u -> u.findAll(SimpleName::class.java).count { it.identifier.javaLookupKey() == old } } != plans.size ||
            projectUnits.sumOf { u -> u.imports.count { !it.isStatic && !it.isAsterisk && it.nameAsString == "$outer.$old" } } != plans.size ||
            projectUnits.any { u -> u.imports.any { i -> i.isAsterisk && i.nameAsString == outer } }) return hold()
        for (callback in plans.map(Plan::callback)) {
            if (projectUnits.sumOf { u -> u.findAll(MethodDeclaration::class.java).count {
                    it.nameAsString.javaLookupKey() == callback
                } } != 1 || projectUnits.any { u ->
                    u.findAll(MethodReferenceExpr::class.java).any { it.identifier.javaLookupKey() == callback } ||
                        u.findAll(MethodCallExpr::class.java).any { it.nameAsString.javaLookupKey() == callback }
                }) return hold()
        }
        if (apply && plans.any { Files.isSymbolicLink(it.path) || Files.readString(it.path) != it.before }) return hold()
        if (apply) for (plan in plans) {
            val after = StringBuilder(plan.before)
            for (e in plan.edits.asReversed()) after.replace(e.from, e.until, e.change.after)
            output.writeString(plan.path, after.toString())
        }
        val edits = plans.flatMap { p -> p.edits.map(Edit::change) }
        return PassResult(name, edits, acceptedMatches = edits.map { it.ruleId })
    }

    private fun prove(file: Path, source: String, unit: CompilationUnit, resolved: ResolvedCensus): Plan? {
        val c = resolved.census
        val importedMarker = unit.types.singleOrNull()?.annotations?.singleOrNull()?.nameAsString == "EventBusSubscriber"
        if (importedMarker && resolved.proof != NamespaceProof.SYMBOLIC_MANIFEST) return null
        if (!ForgeJavaLexicalLayout.stableEscapeLayout(source, unit) ||
            unit.imports.any { it.isAsterisk || (it.isStatic && !importedMarker) } ||
            unit.findAll(TypeDeclaration::class.java).size != 1) return null
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (!owner.isPublic || owner.isInterface || owner.extendedTypes.isNotEmpty() ||
            owner.implementedTypes.isNotEmpty() || owner.typeParameters.isNotEmpty()) return null
        fun explicit(fqn: String): Boolean {
            val simple = fqn.substringAfterLast('.')
            return unit.imports.singleOrNull { it.name.identifier.javaLookupKey() == simple }?.nameAsString == fqn &&
                unambiguousRoot(unit, source, c.owners, simple, false)
        }
        if (!listOf("$outer.$old", subscribe).all(::explicit) ||
            !unambiguousRoot(unit, source, c.owners, target, true) ||
            unit.findAll(SimpleName::class.java).any { it.identifier.javaLookupKey() == target }) return null
        val marker = owner.annotations.singleOrNull()?.takeIf { it.isNormalAnnotationExpr }
            ?.asNormalAnnotationExpr() ?: return null
        val values = marker.pairs.associate { it.nameAsString to it.value }
        if (importedMarker) {
            if (marker.nameAsString != "EventBusSubscriber" || !explicit("$mod.EventBusSubscriber") ||
                marker.pairs.size != 2 || values.keys != setOf("modid", "value")) return null
            val id = values["modid"] as? NameExpr ?: return null
            val side = values["value"] as? NameExpr ?: return null
            if (id.nameAsString != c.namespaceField || side.nameAsString != "CLIENT" ||
                ForgeStockObserverCensus.shadowsQualifier(unit, id.nameAsString) ||
                ForgeStockObserverCensus.shadowsQualifier(unit, side.nameAsString)) return null
            val normalized = unit.imports.filter { it.isStatic }.map { it.nameAsString }
            if (normalized.size != 2 || normalized.toSet() != setOf("${c.modOwner}.${c.namespaceField}", "$dist.CLIENT")) return null
            // Both released stock nested annotations default to the FORGE bus.
        } else {
            if (!listOf(mod, dist).all(::explicit) || marker.nameAsString != "Mod.EventBusSubscriber") return null
            val id = values["modid"] as? StringLiteralExpr ?: return null
            if (marker.pairs.size != 3 || values.size != 3 || id.asString() != c.namespace ||
                values["bus"]?.toString() != "Mod.EventBusSubscriber.Bus.FORGE" ||
                values["value"]?.toString() != "Dist.CLIENT") return null
        }
        val types = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString.javaLookupKey() == old }
        val leaf = types.singleOrNull() ?: return null
        val method = owner.methods.singleOrNull { m -> m.parameters.any { it.type === leaf } } ?: return null
        val param = method.parameters.singleOrNull() ?: return null
        val body = method.body.orElse(null) ?: return null
        if (!method.isPublic || !method.isStatic || !method.type.isVoidType || method.typeParameters.isNotEmpty() ||
            method.receiverParameter.isPresent || method.thrownExceptions.isNotEmpty() ||
            method.annotations.singleOrNull()?.let { it.isMarkerAnnotationExpr && it.nameAsString == "SubscribeEvent" } != true ||
            leaf.scope.isPresent || leaf.typeArguments.isPresent || leaf.annotations.isNotEmpty() ||
            param.isVarArgs || param.annotations.isNotEmpty() || param.type !== leaf ||
            body.findAll(NameExpr::class.java).any { it.nameAsString.javaLookupKey() == param.nameAsString.javaLookupKey() })
            return null
        val import = unit.imports.single { it.nameAsString == "$outer.$old" }
        fun offset(p: Position): Int {
            var start = 0
            repeat(p.line - 1) { start = source.indexOf('\n', start) + 1 }
            return start + p.column - 1
        }
        fun edit(end: Position): Edit? {
            val until = offset(end) + 1
            val from = until - old.length
            if (from < 0 || !source.startsWith(old, from)) return null
            return Edit(from, until, Change(file, end.line, "Use the renamed stock client disconnect event",
                old, target, Confidence.HIGH, rule))
        }
        val a = edit(import.name.end.orElse(null) ?: return null) ?: return null
        val b = edit(leaf.name.end.orElse(null) ?: return null) ?: return null
        if (a.until > b.from) return null
        return Plan(file, source, method.nameAsString.javaLookupKey(), listOf(a, b))
    }
}

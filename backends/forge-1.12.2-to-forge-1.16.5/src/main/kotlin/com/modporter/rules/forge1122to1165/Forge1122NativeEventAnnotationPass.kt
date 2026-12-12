package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MemberValuePair
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.core.pipeline.*
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Native EventBus annotation/priority ABI relocation, not event payload or registration migration. */
internal class Forge1122NativeEventAnnotationPass(
    private val source: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val eventbus: String? = System.getenv(EVENTBUS_ABI_ENV),
    private val subscriberTarget: String? = System.getenv(AutomaticSubscriberRoutes.TARGET),
    private val subscriberMarkers: String? = System.getenv(AutomaticSubscriberRoutes.MARKERS),
    private val registrationOwned: Boolean = false,
    private val jointRegistryOwned: Boolean = false,
): ProjectScopedPass, OutcomeGatePass {
    override val name="Forge 1.12.2 typed EventBus subscription annotations"
    override val order=98
    internal val enabled get() = source != null && eventbus != null ||
        subscriberTarget != null || subscriberMarkers != null
    override val registeredRuleIds get() = if (enabled) setOf(RULE) else emptySet()
    override fun analyze(projectDir: Path)=rewrite(projectDir,false)
    override fun apply(projectDir: Path)=rewrite(projectDir,true)
    override fun analyze(projectDir: Path, precedingResults: List<PassResult>) =
        afterPrior(projectDir, precedingResults, false)
    override fun apply(projectDir: Path, precedingResults: List<PassResult>) =
        afterPrior(projectDir, precedingResults, true)
    override fun finishProject(projectDir: Path)=Unit

    private fun afterPrior(project: Path, prior: List<PassResult>, write: Boolean): PassResult {
        if (enabled && prior.any { it.errorCount != 0 || it.skipped.isNotEmpty() }) {
            return PassResult(name, emptyList(), notes = listOf(ReportNote("Subscription annotations",
                "Not run: an earlier source role has unresolved inputs or skipped occurrences.")))
        }
        return rewrite(project, write)
    }

    private fun rewrite(projectDir: Path, write: Boolean): PassResult {
        if (!enabled) return PassResult(name, emptyList())
        val execution = RuleExecution()
        val root = projectDir.resolve("src/main/java")
        return try {
            val batch = prepare(projectDir)
            if (batch.held.isNotEmpty()) {
                execution.match(RULE, root, 1).refuse(batch.held.joinToString("; "))
                execution.recordIn(PassResult(name, emptyList(), skipped = batch.held))
            } else {
                if (write && batch.changes.isNotEmpty()) batch.install {}
                if (batch.changes.isNotEmpty()) execution.match(RULE, root, 1).accept()
                execution.recordIn(PassResult(name, batch.changes))
            }
        } catch (failure: Exception) {
            val reason = failure.message?.takeIf { it.isNotBlank() } ?: "Subscription proof failed"
            execution.match(RULE, root, 1).refuse(reason)
            execution.recordIn(PassResult(name, emptyList(), errors = listOf(reason)))
        }
    }

    internal fun prepare(projectDir: Path): NativeSubscriptionCohort {
        require(enabled)
        require(source != null && eventbus != null) { "Automatic subscribers require both source and target EventBus inputs" }
        val old=Forge1122StatePropertiesPass.verifyAbi(source)
        val next=Path.of(requireNotNull(eventbus))
        require(next.isAbsolute && next.toRealPath()==next && Files.isRegularFile(next,NOFOLLOW_LINKS))
        require(sha(next)==EVENT_BUS_SHA) { "Target EventBus ABI identity not published/proved" }
        NativeSubscriptionAbi.verify(old, SOURCE)
        NativeSubscriptionAbi.verify(next, DESTINATION)
        val root=projectDir.toRealPath().resolve("src/main/java")
        require(root.toRealPath()==root)
        fun config()=ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
        val parser=JavaParser(config().setSymbolResolver(JavaSymbolSolver(CombinedTypeSolver(
            JarTypeSolver(old),JavaParserTypeSolver(root,config()),JdkClassFileTypeSolver()))))
        val syntax=JavaParser(config())
        val automaticPins = NativeSubscriberRouteAbi.Pins(old, subscriberTarget, subscriberMarkers)
        var needsDispatch = false
        val batch = NativeSubscriptionCohort(root) {
            if (needsDispatch) automaticPins.verify()
            require(Forge1122StatePropertiesPass.verifyAbi(source) == old &&
                next.toRealPath() == next && Files.isRegularFile(next, NOFOLLOW_LINKS) &&
                sha(next) == EVENT_BUS_SHA) { "Subscription ABI changed during planning" }
        }
        val held = batch.held
        Forge1122NativeOwnerSourceGuard.check(root, mapOf(
            SOURCE to setOf("SubscribeEvent","EventPriority"),
            DESTINATION to setOf("SubscribeEvent","EventPriority"),
        ))
        batch.paths.forEach { file ->
            val bytes=batch.read(file)
            val before=bytes.decodeToString(throwOnInvalidSequence=true)
            if (Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(before)) {
                if (SOURCE in before || Forge1122NativeOwnerSourceGuard.referencesPackage(before,SOURCE))
                    held += "$file: native EventBus token ranges contain Java unicode escapes"
                return@forEach
            }
            // A specialized role owns the original input in Analyze and its own
            // transformed output in Apply. Do not issue a second, contradictory plan.
            if ((jointRegistryOwned && Forge1122NativeEventInjectedRegistryPass.owns(before)) ||
                (registrationOwned && Forge1122NativeRegistrationBusPass.candidate(before))) return@forEach
            if (!before.contains(SOURCE) && !before.contains("SubscribeEvent") && !before.contains("EventPriority")) return@forEach
            val parsed=parser.parse(before)
            if (!parsed.isSuccessful || parsed.result.isEmpty) {
                held += "$file: subscription attribution source did not parse";return@forEach
            }
            val u=parsed.result.get()
            val imports=u.imports.filter { it.nameAsString in map.keys && !it.isStatic && !it.isAsterisk }
            if (SOURCE !in before && u.imports.any { it.nameAsString.startsWith("$SOURCE.") }) {
                held += "$file: noncanonical source spelling needs exact native token ranges";return@forEach
            }
            val annotation=u.findAll(AnnotationExpr::class.java).filter {
                it.nameAsString in setOf("SubscribeEvent","$SOURCE.SubscribeEvent")
            }
            if (u.findAll(FieldAccessExpr::class.java).any { it.toString()=="$SOURCE.EventPriority" } ||
                u.findAll(ClassOrInterfaceType::class.java).any { it.toString()=="$SOURCE.EventPriority" }) {
                held += "$file: fully qualified EventPriority requires whole-use attribution";return@forEach
            }
            // A wildcard or static import can be the *only* spelling of the old
            // owner. Check it before deciding that a unit has no candidate.
            if (u.imports.any { it.isAsterisk && it.nameAsString == SOURCE ||
                    it.isStatic && it.nameAsString.startsWith("$SOURCE.EventPriority.") }) {
                held += "$file: wildcard or static subscription ownership requires a closed import proof"
                return@forEach
            }
            if (imports.isEmpty() && annotation.none {it.nameAsString.startsWith(SOURCE)}) return@forEach
            if (u.imports.any { it.nameAsString in map.values }) {
                held += "$file: mixed subscription owners in the same source"
                return@forEach
            }
            if (u.findAll(TypeDeclaration::class.java).any { it.nameAsString in setOf("SubscribeEvent","EventPriority") } ||
                u.findAll(StringLiteralExpr::class.java).any { it.asString().startsWith("$SOURCE.") }) {
                held += "$file: authored shadow, wildcard or reflective event annotation use";return@forEach
            }
            if (annotation.any { runCatching { it.resolve().qualifiedName }.getOrNull()!="$SOURCE.SubscribeEvent" }) {
                held += "$file: actual native subscription annotation owner could not be proved";return@forEach
            }
            if (u.findAll(ClassOrInterfaceType::class.java).any {
                    it.nameAsString=="SubscribeEvent" &&
                        (it.scope.map { scope -> scope.toString()==SOURCE }.orElse(false) ||
                            imports.any { entry -> entry.nameAsString=="$SOURCE.SubscribeEvent" })
                }) {
                held += "$file: subscription annotation type is used outside a native annotation occurrence";return@forEach
            }
            if (imports.any { it.nameAsString=="$SOURCE.EventPriority" }) {
                val priorityType = u.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "EventPriority" }
                val nonAnnotationQualifier = u.findAll(NameExpr::class.java).filter { it.nameAsString == "EventPriority" }.any { q ->
                    val field = q.parentNode.orElse(null) as? FieldAccessExpr
                    val pair = field?.parentNode?.orElse(null) as? MemberValuePair
                    val parent = pair?.parentNode?.orElse(null) as? AnnotationExpr
                    field == null || pair == null || field.scope !== q || field.nameAsString !in NativeSubscriptionAbi.priorities || pair.value !== field ||
                        pair.nameAsString != "priority" || parent == null ||
                        runCatching { q.resolve() }.isSuccess ||
                        runCatching { parent.resolve().qualifiedName }.getOrNull() != "$SOURCE.SubscribeEvent"
                }
                if (priorityType || nonAnnotationQualifier) {
                    held += "$file: EventPriority used outside a native subscription annotation priority constant";return@forEach
                }
            }
            val dispatch = try {
                AutomaticSubscriberRoutes.inspect(u, annotation, root) { events ->
                    require(System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV) == null) {
                        "External sources require an automatic subscriber owner proof"
                    }
                    automaticPins.bus(events).also { needsDispatch = true }
                }
            } catch (failure: Exception) {
                held += "$file: automatic subscriber held: " +
                    (failure.message ?: "cannot prove the target event bus and physical distribution")
                return@forEach
            }
            val tokens=dispatch + imports.map {
                Forge1122NativePlayerPositionAlias.Rename(it.name.range.orElseThrow(),it.nameAsString,map.getValue(it.nameAsString))
            }+annotation.filter {it.nameAsString.startsWith(SOURCE)}.map {
                Forge1122NativePlayerPositionAlias.Rename(it.name.range.orElseThrow(),it.nameAsString,map.getValue(it.nameAsString))
            }
            if (tokens.isEmpty()) return@forEach
            val after=EntityPositionTokenEdits.apply(before,emptyList(),tokens)
            require(syntax.parse(after).isSuccessful)
            batch.stage(file, bytes, after, tokens.map {
                Change(file, it.span.begin.line, if (it in dispatch) "Native automatic subscriber distribution and bus"
                    else "Native subscription annotation and priority package",
                    it.old, it.target, Confidence.HIGH, RULE)
            })
        }
        batch.verify(false)
        return batch
    }

    private fun sha(p:Path)=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)))
    companion object {
        const val RULE = "forge1122-1165.native-event-annotation"
        const val EVENTBUS_ABI_ENV="MODPORTER_FORGE1165_EVENTBUS_ABI"
        private const val SOURCE="net.minecraftforge.fml.common.eventhandler"
        private const val DESTINATION="net.minecraftforge.eventbus.api"
        private const val EVENT_BUS_SHA="8754a57ff4d15dffcab15f50b691f4a9c1108b057fbcfff5c915ce928c41f84e"
        private val map=listOf("SubscribeEvent","EventPriority").associate { "$SOURCE.$it" to "$DESTINATION.$it" }
    }
}

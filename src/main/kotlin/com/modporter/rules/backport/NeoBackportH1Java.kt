package com.modporter.rules.backport

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.SourceMask
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/** Use only on H1's private stage after metadata has independently admitted the JavaFML owner. */
internal object NeoBackportH1Java {
    private const val ROUTE = "neoforge-26.1.2-to-neoforge-1.21.1"
    private const val OWNER = "Backport bound Java Identifiers, FML distribution and ordinary item factories"
    private const val MAX_FILES = 4096
    private const val MAX_FILE = 1_048_576L

    internal data class DeveloperPlan(
        val java: PassResult,
        val recipeResultIdentity: NeoBackportStaticItemFactories.RecipeResultIdentity? = null,
    )

    fun plan(root: Path, route: String, identifier: PassResult, metadata: PassResult): PassResult =
        developerPlan(root, route, identifier, metadata).java

    fun developerPlan(root: Path, route: String, identifier: PassResult, metadata: PassResult): DeveloperPlan {
        require(route == ROUTE) { "Java H1 composition is not applicable to $route" }
        if (identifier.errors.isEmpty() && identifier.skipped.isEmpty()) {
            return planOnInput(root, route, identifier, metadata)
        }
        // A refused token plan has no canonical projected tree. Run the independent analyses
        // on the unedited input for additional blockers only; their edits can never enter this result.
        val rawInput = PassResult(identifier.passName, emptyList())
        val diagnostic = planOnInput(root, route, rawInput, metadata)
        fun independent(finding: String) = "Independent FML/item check on unedited source: $finding"
        return DeveloperPlan(identifier.copy(
            errors = identifier.errors + diagnostic.java.errors.map(::independent),
            skipped = identifier.skipped + diagnostic.java.skipped.map(::independent)
        ))
    }

    private fun planOnInput(root: Path, route: String, identifier: PassResult, metadata: PassResult): DeveloperPlan {
        fun report(message: String) = DeveloperPlan(PassResult(OWNER, emptyList(), errors = listOf(message)))
        val javaRoot = root.resolve("src/main/java")
        if (!Files.exists(javaRoot, NOFOLLOW_LINKS)) return DeveloperPlan(identifier)
        if (!Files.isDirectory(javaRoot, NOFOLLOW_LINKS) || Files.isSymbolicLink(root.resolve("src")) ||
            Files.isSymbolicLink(root.resolve("src/main"))) return report("Nonordinary shipping Java source root")
        return try {
            val edits = identifier.changes.associateBy { it.file }.toMutableMap()
            require(edits.size == identifier.changes.size) { "Conflicting Identifier plans" }
            val sourceFiles = Files.walk(javaRoot).use { paths ->
                paths.limit(MAX_FILES.toLong() + 1).sorted().toList()
            }
            require(sourceFiles.size <= MAX_FILES && sourceFiles.none(Files::isSymbolicLink)) {
                "Unbounded or linked shipping Java source tree"
            }
            val sources = sourceFiles.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java") }
                .associateWith {
                    require(Files.size(it) <= MAX_FILE) { "Unbounded Java source file" }; Files.readString(it)
                }
            val candidates = sources.filter { (_, before) ->
                if ("getCurrent" !in before || "FMLLoader" !in before) false else {
                    val active = SourceMask.mask(before)
                    "getCurrent" in active && "FMLLoader" in active && "net.neoforged.fml" in active
                }
            }
            val itemCandidates = sources.filterValues { NeoBackportStaticItemFactories.mayHaveFactories(SourceMask.mask(it)) }
            if (candidates.isEmpty() && itemCandidates.isEmpty()) return DeveloperPlan(identifier)
            require(metadata.errors.isEmpty() && metadata.notes.size == 1 && metadata.skipped.all {
                it.matches(Regex(
                    Regex.escape("src/main/resources/META-INF/neoforge.mods.toml: " +
                        BackportMetadataPass.EXTERNAL_BINDING_PENDING) + " [a-z][a-z0-9_]{1,63}"
                ))
            }) { "No unique analyzed JavaFML owner" }
            val owner = metadata.notes.single()
            require(owner.section == "backport-javafml-owner" && owner.text.matches(Regex("[a-z][a-z0-9_]{1,63}"))) {
                "Invalid JavaFML ownership receipt"
            }
            // This limited route does not execute arbitrary Gradle to discover alternate source and classloader scopes.
            val build = listOf("build.gradle", "build.gradle.kts").map(root::resolve).singleOrNull { Files.isRegularFile(it, NOFOLLOW_LINKS) }
            require(build != null && Files.size(build) <= MAX_FILE) { "Unknown Java source ownership" }
            val code = SourceMask.mask(Files.readString(build))
            require(!Regex("""\b(?:compileJava|annotationProcessor|srcDirs|sourceDirectories|JavaPluginExtension|SourceDirectorySet)\b|sourceSets\s*(?:\.\s*main\s*)?\.\s*java\b""")
                .containsMatchIn(code)) { "Alternate or generated Java roots require a complete ownership proof" }
            require(Files.list(root.resolve("src")).use { sets ->
                sets.noneMatch { it != javaRoot.parent && (Files.exists(it.resolve("java"), NOFOLLOW_LINKS) ||
                    Files.exists(it.resolve("resources/META-INF/neoforge.mods.toml"), NOFOLLOW_LINKS)) }
            }) { "Additional Java or JavaFML source sets need ownership proof" }
            // Resolve FML owners on a Java 21 syntax view, never on a partially
            // recovered Java 25 tree. The transaction itself retains raw sources.
            val facts = sources.mapValues { (path, value) ->
                val syntax = NeoBackportUnnamedLambda.lower(value)
                if (syntax != value) {
                    val prior = edits[path]
                    require(prior != null && prior.before == value && prior.ruleId == "backport-identifier" &&
                        prior.confidence == Confidence.HIGH &&
                        NeoBackportUnnamedLambda.lower(prior.after) == prior.after) {
                        "Missing prior Java binding preimage"
                    }
                }
                NeoBackportLoadedDist.facts(syntax)
            }
            require(facts.values.none { it.pkg() == "net.neoforged" || it.pkg().startsWith("net.neoforged.") }) {
                "Project sources declare NeoForge-owned packages; native FML ownership cannot be established"
            }
            // A declared third-party compile dependency may own a same-package type or callbacks.
            // It does not make this review-grade preview a complete classpath admission.
            val dependencyDeclarations = metadata.skipped.isNotEmpty() ||
                Regex("""\b(?:implementation|api|compileOnly|runtimeOnly|annotationProcessor|localRuntime)\b""")
                    .containsMatchIn(code)
            val entries = facts.values.flatMap { it.entryTypes() }
            require(entries.size == 1) { "Ambiguous or absent native Java mod entrypoint" }
            require(facts.values.none { it.unscopedLifecycle() }) { "Reflection or explicit loader lifecycle requires independent ownership" }
            require(facts.values.none { entries.single() in it.constructedTypes() }) {
                "The mod entrypoint also has explicit non-FML constructors or method references"
            }
            val errors = mutableListOf<String>()
            var recipeResultIdentity: NeoBackportStaticItemFactories.RecipeResultIdentity? = null
            for ((path, before) in candidates) {
                try {
                    val earlier = edits[path]
                    require(earlier == null || (earlier.before == before && earlier.confidence == Confidence.HIGH &&
                        earlier.ruleId == "backport-identifier")) { "Noncanonical Java preimage or conflicting Identifier edit" }
                    val mid = earlier?.after ?: before
                    val ownerFacts = facts.getValue(path)
                    val others = facts.filter { (p, f) -> p != path && f.pkg() == ownerFacts.pkg() }
                        .values.flatMap { it.topLevelTypes() }.toSet()
                    val projected = NeoBackportLoadedDist.project(mid, route, owner.text, others)
                    if (projected.edits() != 0) {
                        edits[path] = Change(path, 1, "Preserve the bound FML loaded side using the native 1.21.1 API",
                            before, projected.source(), Confidence.HIGH,
                            if (earlier == null) "backport-fml-loaded-dist" else "backport-identifier+fml-loaded-dist")
                    }
                } catch (e: IllegalArgumentException) {
                    errors += root.relativize(path).invariantSeparatorsPathString + ": " + e.message
                }
            }
            if (itemCandidates.isNotEmpty()) {
                try {
                    // Each earlier proof consumes the exact bytes we hand to the next. Publish only original -> final.
                    val rawTree = sources.mapKeys { (path, _) -> root.relativize(path).invariantSeparatorsPathString }
                    val postEarlier = rawTree.mapValues { (rel, original) ->
                            val previous = edits[root.resolve(rel)]
                            require(previous == null || (previous.before == original && previous.confidence == Confidence.HIGH &&
                                previous.ruleId in setOf("backport-identifier", "backport-fml-loaded-dist", "backport-identifier+fml-loaded-dist"))) {
                                "Noncanonical Java preimage or competing item factory edit: $rel"
                            }
                            previous?.after ?: original
                        }
                    val itemPlan = NeoBackportStaticItemFactories.project(
                        postEarlier, route, owner.text, root.takeIf { errors.isEmpty() && !dependencyDeclarations }, rawTree
                    )
                    val path = root.resolve(itemPlan.file())
                    val original = requireNotNull(sources[path]) { "Item factory is outside the admitted source set" }
                    val previous = edits[path]
                    require(itemPlan.before() == (previous?.after ?: original)) { "Intermediate item factory preimage changed" }
                    if (itemPlan.admitted().isNotEmpty()) {
                        val id = (previous?.ruleId?.plus("+") ?: "backport-") + "stock-direct-item-factory"
                        edits[path] = Change(path, 1, "Retain native deferred ITEM keys and ordinary properties", original,
                            itemPlan.after(), Confidence.HIGH, id)
                        itemPlan.resultIdentity()?.checkPlannedEdit(path, original, itemPlan.after())
                        recipeResultIdentity = itemPlan.resultIdentity()
                    }
                    if (itemPlan.held().isNotEmpty()) {
                        errors += itemPlan.file() + ": item factories require a separate material or constructor proof: " +
                            itemPlan.held().joinToString()
                    }
                } catch (e: IllegalArgumentException) {
                    errors += e.message ?: "Cannot establish project-owned item factory"
                }
            }
            if (dependencyDeclarations && edits.values.any { it.ruleId.split("+").any { token ->
                    token == "fml-loaded-dist" || token == "backport-fml-loaded-dist" ||
                        token == "stock-direct-item-factory" || token == "backport-stock-direct-item-factory"
                } }) {
                errors += "External Gradle dependencies require the actual classpath and FML entrypoint ownership before a composed edit advances"
            }
            DeveloperPlan(
                PassResult(OWNER, edits.values.sortedBy { root.relativize(it.file).invariantSeparatorsPathString }, errors,
                    notes = identifier.notes),
                recipeResultIdentity.takeIf { errors.isEmpty() }
            )
        } catch (e: Exception) {
            report(e.message ?: "Cannot establish loaded FML Java ownership")
        }
    }
}

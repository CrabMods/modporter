package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** One separately pinned owner; never embeds a runtime or translates event dispatch. */
internal class ForgeDirectBiomeDictionary(
    private val immutableOriginalGraph: String? = null,
    private val verifiedProvider: () -> Boolean = { SharedLegacyBiomeOwner.check() },
) : ProjectScopedPass {
    constructor(verifiedProvider: () -> Boolean) : this(null, verifiedProvider)

    private val originalInput = System.getProperty(SharedLegacyBiomeOwner.sourceProperty)
    private val originalOwner = System.getProperty(SharedLegacyBiomeOwner.ownerProperty)
    override val registeredRuleIds = setOf(SharedLegacyBiomeOwner.rule)
    override fun finishProject(projectDir: Path) = Unit
    override val name = "Forge shared legacy biome dictionary"
    override val order = 0 // Attribute the untouched old ABI before any source-redirection passes.
    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private val old = "net.minecraftforge.common.BiomeDictionary"
    private val modern = "com.modporter.compat.forge1182.BiomeDictionary"
    private val event = "net.minecraftforge.event.world.BiomeLoadingEvent"
    private val dictionary = "BiomeDictionary"
    private val staticCalls = setOf("getTypes", "hasType", "getBiomes", "addTypes", "hasAnyType")
    private val typeCalls = setOf("getType", "hasType", "getAll")
    private val typeFields = LegacyDictionaryAbi.TYPE_FIELDS
    private fun isScope(owner: Node, child: Node): Boolean = when (owner) {
        is FieldAccessExpr -> owner.scope === child
        is MethodCallExpr -> owner.scope.orElse(null) === child
        else -> false
    }
    private fun migrate(project: Path, write: Boolean): PassResult {
        val root = project.resolve("src/main/java")
        if (listOf(project.resolve("src"), root.parent, root).any(Files::isSymbolicLink) ||
            !Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val files = Files.walk(root).use { it.sorted().toList() }
        if (files.any(Files::isSymbolicLink) || files.size > 12000) return PassResult(name, emptyList())
        // No source shadow of the authenticated owner and no custom project-owned relocated provider.
        if (files.any { it.endsWith("net/minecraftforge/common/BiomeDictionary.java") ||
                       it.endsWith("com/modporter/compat/forge1182/BiomeDictionary.java") })
            return PassResult(name, emptyList(), skipped = listOf("Legacy biome dictionary owner shadowed"))
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val notes = mutableListOf<String>()
        val edits = mutableListOf<Change>()
        var proofFailure: String? = null
        val bound by lazy {
            try {
                check(originalInput != null && originalInput == System.getProperty(SharedLegacyBiomeOwner.sourceProperty)
                    && originalOwner == System.getProperty(SharedLegacyBiomeOwner.ownerProperty) && verifiedProvider())
                TypedDictionaryProof.prove(root, Path.of(originalInput), immutableOriginalGraph)
                    .associateBy { root.resolve(it.file()).normalize() }
            } catch (failure: Exception) {
                // A composite must reject all of its dependent edits together.
                if (immutableOriginalGraph != null) throw failure
                if (originalOwner != null && !originalInput.isNullOrBlank()) {
                    proofFailure = "Cannot attribute this project against the pinned original Forge classpath and owner"
                }
                emptyMap<Path, TypedDictionaryProof.Edit>()
            }
        }
        for (file in files.filter { it.fileName.toString().endsWith(".java") && Files.isRegularFile(it, NOFOLLOW_LINKS) }) {
            val before = Files.readString(file)
            if (event in before) notes += "${root.relativize(file)}: LEGACY_BIOME_EVENT_UNCHANGED_NO_EQUIVALENT_SOURCE"
            if (old !in before) continue
            val parsed = parser.parse(before)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElseThrow()
            val imp = unit.imports.singleOrNull { it.nameAsString == old && !it.isStatic && !it.isAsterisk } ?: continue
            if (unit.imports.any { it !== imp && (it.name.identifier == dictionary || it.isStatic && it.isAsterisk ||
                    it.nameAsString.startsWith("$old.")) }) continue
            if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == dictionary } ||
                unit.findAll(TypeParameter::class.java).any { it.nameAsString == dictionary } ||
                unit.findAll(VariableDeclarator::class.java).any { it.nameAsString == dictionary } ||
                unit.findAll(Parameter::class.java).any { it.nameAsString == dictionary } ||
                unit.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).any { dictionary in it.type.asString() } ||
                unit.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any {
                    dictionary in it.scope.toString() && !(it.scope.toString() == "BiomeDictionary.Type" &&
                        it.identifier == "getType" && it.typeArguments.isEmpty)
                } ||
                unit.findAll(FieldAccessExpr::class.java).any { it.nameAsString == dictionary }) continue
            val types = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == dictionary }
            if (types.any { t ->
                val parent = t.parentNode.orElse(null) as? ClassOrInterfaceType
                t.scope.isPresent || parent?.scope?.orElse(null) !== t || parent?.nameAsString != "Type"
            }) continue
            if (unit.findAll(NameExpr::class.java).filter { it.nameAsString == dictionary }.any { n ->
                val p = n.parentNode.orElse(null)
                when (p) {
                    is MethodCallExpr -> !isScope(p, n) || p.nameAsString !in staticCalls
                    is FieldAccessExpr -> {
                        val top = p.parentNode.orElse(null)
                        p.nameAsString != "Type" || !isScope(p, n) || when (top) {
                            is FieldAccessExpr -> !isScope(top, p) || top.nameAsString !in typeFields
                            is MethodCallExpr -> !isScope(top, p) || top.nameAsString !in typeCalls
                            else -> true
                        }
                    }
                    else -> true
                }
            }) continue
            val fact = bound[file.normalize()]
            proofFailure?.let { reason ->
                // A failed project attribution yields no facts, hence no edits before this point.
                return PassResult(name, emptyList(), skipped = notes, refusals = listOf(
                    RuleRefusal(SharedLegacyBiomeOwner.rule, file, imp.begin.get().line, reason)))
            }
            if (fact == null ||
                fact.begin() < 0 || fact.end() < fact.begin() || fact.end() > before.length ||
                fact.replacement() != modern || fact.sourceSha() != TypedDictionaryProof.textSha(before)) {
                notes += "${root.relativize(file)}: one approved shared provider and fresh original compiler facts are required"
                continue
            }
            val begin = fact.begin().toInt()
            val end = fact.end().toInt()
            if (before.substring(begin, end) != old) {
                notes += "${root.relativize(file)}: exact attributed import span changed after verification"
                continue
            }
            val after = before.replaceRange(begin, end, fact.replacement())
            if (write) {
                if (Files.readString(file) != before) {
                    notes += "${root.relativize(file)}: original source changed before writing attributed edit"
                    continue
                }
                Files.writeString(file, after)
            }
            edits += Change(file, imp.begin.get().line, "Use the single pinned Forge legacy biome dictionary owner",
                before, after, Confidence.HIGH, SharedLegacyBiomeOwner.rule)
        }
        return PassResult(name, edits, skipped = notes, acceptedMatches = edits.map { it.ruleId })
    }
}

/** The operator still supplies the reviewed artifact pin. Never derive one from the project. */
internal object SharedLegacyBiomeOwner {
    const val rule = "forge-direct-legacy-biome-dictionary"
    const val sourceProperty = "modporter.forge1182.originalDictionaryClasspath"
    const val ownerProperty = "modporter.forge1182.sharedBiomeOwner"

    fun check(): Boolean = LegacyDictionaryArchive.accepts(System.getProperty(ownerProperty))

    /** Preserve non-opted-in behavior, but do not silently discard a requested, broken owner. */
    fun rejection(): ProjectScopedPass? {
        if (System.getProperty(sourceProperty).isNullOrBlank() || System.getProperty(ownerProperty) == null || check())
            return null
        return object : ProjectScopedPass {
            override val order = Int.MIN_VALUE + 1
            override val name = "Verify shared legacy biome owner"
            override val registeredRuleIds = setOf(rule)
            override val migratesBuildRoot = true
            override fun apply(projectDir: Path) = analyze(projectDir)
            override fun finishProject(projectDir: Path) = Unit
            override fun analyze(projectDir: Path) = PassResult(name, emptyList(), refusals = listOf(
                RuleRefusal(rule, projectDir.resolve("src/main/java"), 1,
                    "The pinned dictionary owner is missing its complete archive, API or JavaFML initialization edge")))
        }
    }
}

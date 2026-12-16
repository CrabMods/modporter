package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Migrate only explicitly imported, unshadowed and reviewed built-in registry fields. */
internal object Forge1192RegistryOwners : Pass {
    override val name = "Forge 1.19.2 built-in registry owners"
    override val order = 31
    private const val FIELD = "forge1192-registry-owner"
    private const val KEY = "forge1192-native-tag-key-owner"
    private const val TYPE_KEY = "forge1192-native-entity-type-key"
    private const val SCOPED_READ = "forge1192-lexical-registry-read"
    override val registeredRuleIds = setOf(FIELD, KEY, TYPE_KEY, SCOPED_READ, Forge1192WorldRegistryKeys.ID, Forge1192WorldRegistryKeys.LIVE, Forge1192RegistryIdentifiers.ID)
    private const val old = "net.minecraft.core.registries.BuiltInRegistries"
    private const val target = "net.minecraft.core.Registry"
    private const val oldSimple = "BuiltInRegistries"
    private const val newSimple = "Registry"
    // Verified 1.19.2 ABI: FLUID/ITEM are DefaultedRegistry, MOB_EFFECT/CUSTOM_STAT
    // and SOUND_EVENT remain Registry, all keep the exact original element type.
    private val supported = mapOf("CUSTOM_STAT" to "CUSTOM_STAT", "FLUID" to "FLUID", "ITEM" to "ITEM",
        "MOB_EFFECT" to "MOB_EFFECT", "SOUND_EVENT" to "SOUND_EVENT", "BLOCK" to "BLOCK",
        "PLACEMENT_MODIFIER_TYPE" to "PLACEMENT_MODIFIERS", "POS_RULE_TEST" to "POS_RULE_TEST")
    private val oldPattern = Regex("""\bBuiltInRegistries\b""")

    // Keep the original registry read before argument evaluation. Changing
    // this to EntityType.getKey(value) would move the read after value, and
    // ForgeRegistries has its own bootstrap order. In both SDKs a missing
    // entity type defaults to pig; a missing block entity type has no key.
    private data class Lookup(val receiver: String, val entry: String)
    private val lookups = mapOf(
        "ENTITY_TYPE" to Lookup("net.minecraft.world.entity.Entity", "net.minecraft.world.entity.EntityType"),
        "BLOCK_ENTITY_TYPE" to Lookup("net.minecraft.world.level.block.entity.BlockEntity", "net.minecraft.world.level.block.entity.BlockEntityType"),
    )
    private const val location = "net.minecraft.resources.ResourceLocation"

    private fun exactLookup(unit: CompilationUnit, field: FieldAccessExpr, family: Lookup): Boolean {
        val call = field.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (call.scope.orElse(null) !== field || call.nameAsString != "getKey" || call.typeArguments.isPresent ||
            call.arguments.size != 1) return false
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (!method.isStatic || method.typeParameters.isNotEmpty() || unit.imports.any { it.isStatic || it.isAsterisk }) return false
        if (call.findAncestor(TypeDeclaration::class.java).orElse(null) !== method.parentNode.orElse(null)) return false
        val reserved = setOf("net", "Registry", "BuiltInRegistries", family.entry.substringAfterLast('.'),
            family.receiver.substringAfterLast('.'), "ResourceLocation")
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in reserved } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in reserved } ||
            unit.imports.any { it.name.identifier == "net" }) return false
        fun exact(type: String, expected: String, suffix: String = ""): Boolean {
            if (type == expected + suffix) return true
            val name = expected.substringAfterLast('.')
            return type == name + suffix && unit.imports.singleOrNull { it.name.identifier == name }?.nameAsString == expected
        }
        when (val result = call.parentNode.orElse(null)) {
            is ReturnStmt -> if (!exact(method.type.toString(), location)) return false
            is VariableDeclarator -> if (result.initializer.orElse(null) !== call || !exact(result.type.toString(), location)) return false
            else -> return false
        }
        val arg = call.arguments.single()
        val variable = when (arg) {
            is MethodCallExpr -> {
                if (arg.nameAsString != "getType" || arg.arguments.isNotEmpty() || arg.typeArguments.isPresent) return false
                arg.scope.orElse(null) as? NameExpr ?: return false
            }
            is NameExpr -> arg
            else -> return false
        }
        val name = variable.nameAsString
        val parameter = method.parameters.singleOrNull { it.nameAsString == name } ?: return false
        if (parameter.isVarArgs || method.findAll(Parameter::class.java).any { it !== parameter && it.nameAsString == name } ||
            method.findAll(VariableDeclarator::class.java).any { it.nameAsString == name } ||
            method.findAll(TypePatternExpr::class.java).any { it.nameAsString == name }) return false
        val type = parameter.type.toString()
        return if (arg is NameExpr) exact(type, family.entry, "<?>") else exact(type, family.receiver)
    }

    private const val sourceKeys = "net.minecraft.core.registries.Registries"
    private const val nativeTagKey = "net.minecraft.tags.TagKey"
    // The old and modern registries have the identical ResourceKey IDs and
    // element types. This bridge is only for verified TagKey.create sites,
    // not CreativeModeTab or other newly registry-backed systems.
    private val tagKeyOwners = mapOf("ENTITY_TYPE" to "ENTITY_TYPE_REGISTRY", "FLUID" to "FLUID_REGISTRY",
        "SOUND_EVENT" to "SOUND_EVENT_REGISTRY")

    private fun adaptTagKeyOwners(unit: CompilationUnit, file: Path): Pair<String, List<Change>>? {
        val sourceImport = unit.imports.singleOrNull {
            it.nameAsString == sourceKeys && !it.isStatic && !it.isAsterisk
        } ?: return null
        val names = setOf("Registry", "Registries", "TagKey")
        if (unit.imports.any {
                it.isStatic || (!it.isAsterisk && it.nameAsString.substringAfterLast('.') in names &&
                    it.nameAsString !in setOf(sourceKeys, target, nativeTagKey))
            } || unit.imports.count { !it.isAsterisk && it.nameAsString == nativeTagKey } != 1) return null
        if (unit.findAll(TypeDeclaration::class.java).any {
                it.nameAsString in names || it !is ClassOrInterfaceDeclaration ||
                    it.extendedTypes.isNotEmpty() || it.implementedTypes.isNotEmpty()
            } || unit.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString in names } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString in names } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in names } ||
            unit.findAll(TypePatternExpr::class.java).any { it.nameAsString in names }) return null
        val targetImported = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == target }
        if (unit.findAll(ClassOrInterfaceType::class.java).any {
                it.nameAsString == "Registries" || (targetImported == null && it.nameAsString == "Registry")
            } || (targetImported == null && unit.findAll(NameExpr::class.java).any { it.nameAsString == "Registry" })) return null

        val accesses = unit.findAll(FieldAccessExpr::class.java).filter { (it.scope as? NameExpr)?.nameAsString == "Registries" }
        if (accesses.isEmpty() ||
            unit.findAll(NameExpr::class.java).count { it.nameAsString == "Registries" } != accesses.size) return null
        if (accesses.any { field ->
                val constructor = field.parentNode.orElse(null) as? MethodCallExpr
                field.nameAsString !in tagKeyOwners || constructor == null ||
                    constructor.nameAsString != "create" || (constructor.scope.orElse(null) as? NameExpr)?.nameAsString != "TagKey" ||
                    constructor.arguments.size != 2 || constructor.arguments.first() !== field
            }) return null

        LexicalPreservingPrinter.setup(unit)
        val changes = accesses.map { field ->
            val before = field.toString()
            val line = field.begin.orElse(null)?.line ?: return null
            val selectedKey = tagKeyOwners.getValue(field.nameAsString)
            field.setScope(NameExpr(newSimple))
            field.setName(selectedKey)
            Change(file, line, "Keep the exact native registry key when constructing a tag", before, field.toString(),
                Confidence.HIGH, KEY)
        }
        if (targetImported == null) sourceImport.setName(target) else sourceImport.remove()
        return LexicalPreservingPrinter.print(unit) to changes
    }

    // A single-type import establishes neither side of an expression-name lookup.
    // Inherited members and anonymous receiver bodies can hide an SDK type just
    // as a local variable can. Inspect enclosing scopes, not unrelated siblings.
    private fun openReceiver(field: FieldAccessExpr): Boolean {
        var scope: Node? = field.parentNode.orElse(null)
        while (scope != null) {
            when (scope) {
                is ClassOrInterfaceDeclaration ->
                    if (scope.extendedTypes.isNotEmpty() || scope.implementedTypes.isNotEmpty()) return true
                is TypeDeclaration<*> -> return true
                is ObjectCreationExpr -> if (scope.anonymousClassBody.isPresent) return true
            }
            scope = scope.parentNode.orElse(null)
        }
        return false
    }

    private fun refuse(file: Path, line: Int, reason: String, id: String = FIELD) =
        PassResult(name, emptyList(), refusals = listOf(RuleRefusal(id, file, line, reason)))

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    /** Share exactly the text of a successful analysis, never intermediate edits. */
    internal fun preview(projectDir: Path): Pair<PassResult, Map<Path, String>> {
        val staged = linkedMapOf<Path, String>()
        val result = run(projectDir, false, staged)
        return result to staged.toMap()
    }

    private class Replay(val input: Map<Path, String>) {
        var completed: Map<Path, String>? = null
    }

    /**
     * Only a complete, rederived result may project the files that ordinary apply
     * would write beside held world-key units. The ordinary preview above stays
     * all-or-nothing. Early refusals never reach complete(), even with zero edits.
     */
    internal fun replay(
        root: Path, view: Map<Path, String>, approved: PassResult
    ): Map<Path, String> {
        val frame = Replay(view)
        val observed = run(root, false, replay = frame)
        require(approved == observed.copy(registeredRuleIds = registeredRuleIds))
        val outputs = requireNotNull(frame.completed)
        require(observed.refusals.all {
            it.ruleId == Forge1192WorldRegistryKeys.ID && it.file in view && it.file !in outputs
        })
        return outputs
    }

    private fun run(
        projectDir: Path, write: Boolean, preview: MutableMap<Path, String>? = null, replay: Replay? = null
    ): PassResult {
        require(!write || (preview == null && replay == null))
        val source = projectDir.resolve("src/main/java")
        if (!Files.isDirectory(source)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val changes = mutableListOf<Change>()
        val outputs = linkedMapOf<Path, String>()
        val originals = linkedMapOf<Path, String>()
        val owners = linkedSetOf<String>()
        val graph = linkedMapOf<Path, String>()
        val scopedOwners = linkedSetOf<String>()
        val worldHolds = mutableListOf<RuleRefusal>()
        fun complete(): PassResult {
            if (worldHolds.isEmpty()) preview?.putAll(outputs)
            replay?.completed = outputs.toMap()
            return PassResult(name, changes, refusals = worldHolds)
        }
        Files.walk(source).use { paths ->
            for (file in paths.filter { Files.isRegularFile(it, java.nio.file.LinkOption.NOFOLLOW_LINKS) && it.toString().endsWith(".java") }.sorted().toList()) {
                val initial = replay?.input?.getValue(file) ?: file.readText()
                graph[file] = initial
                var before = initial
                if (sourceKeys in before) {
                    val p = parser.parse(before)
                    if (!p.isSuccessful || p.result.isEmpty) {
                        return PassResult(name, emptyList(), errors = listOf("Cannot safely parse native tag keys in $file"))
                    }
                    val world = Forge1192WorldRegistryKeys.stage(p.result.get(), file, initial)
                    if (world != null) {
                        val issue = world.reason
                        if (issue != null) {
                            if (!world.mixed || oldPattern.containsMatchIn(initial))
                                return refuse(file, world.line, issue, Forge1192WorldRegistryKeys.ID)
                            worldHolds += RuleRefusal(Forge1192WorldRegistryKeys.ID, file, world.line, issue)
                            continue
                        }
                        scopedOwners += Forge1192WorldRegistryKeys.owners
                        if (world.palette) scopedOwners += Forge1192WorldRegistryKeys.paletteOwners
                        if (world.changes.any { it.ruleId == Forge1192WorldRegistryKeys.LIVE })
                            scopedOwners += setOf(Forge1192WorldRegistryKeys.WORLD_DATA, Forge1192WorldRegistryKeys.WORLD_GEN)
                        originals[file] = initial
                        before = world.text
                        outputs[file] = before
                        changes += world.changes
                    } else adaptTagKeyOwners(p.result.get(), file)?.let { (updated, changesForTags) ->
                        if ("\\u" in initial) return refuse(file, changesForTags.first().line,
                            "Unicode escapes prevent a lexical tag-owner proof", KEY)
                        owners += setOf(sourceKeys, nativeTagKey, target)
                        originals[file] = initial
                        before = updated
                        outputs[file] = updated
                        changes += changesForTags
                    }
                }
                if (!oldPattern.containsMatchIn(before)) continue
                val parsed = parser.parse(before)
                if (!parsed.isSuccessful || parsed.result.isEmpty) return PassResult(name, emptyList(), errors = listOf("Cannot safely parse $file"))
                val unit = parsed.result.get()
                val imported = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == old }
                val oldAccesses = unit.findAll(FieldAccessExpr::class.java).filter {
                    it.scope.toString() == oldSimple || it.scope.toString() == old
                }
                if (imported.isEmpty() && oldAccesses.isEmpty() && unit.imports.none { it.nameAsString.startsWith("$old.") }) continue
                fun fail() = PassResult(name, emptyList(), errors = listOf("Unproved built-in registry owner in $file"))
                // Equal root registry descriptors do not imply equal members. In particular the
                // native 1.20.1 root includes creative, decorated-pot and rule-modifier keys absent in 1.19.2.
                val usesWholeRoot = oldAccesses.any {
                    it.nameAsString == "REGISTRY" && (it.scope.toString() == old || imported.isNotEmpty())
                } || unit.imports.any { it.isStatic && it.nameAsString == "$old.REGISTRY" }
                if (usesWholeRoot) return PassResult(name, emptyList(), errors = listOf(
                    "Unproved whole built-in registry graph in $file: native root membership differs between Forge 1.20.1 and 1.19.2; cannot substitute Registry.REGISTRY"
                ))
                val simpleAccesses = oldAccesses.filter { it.scope.toString() == oldSimple }
                val qualifiedAccesses = oldAccesses.size != simpleAccesses.size
                if (imported.size > 1 || oldAccesses.isEmpty() || oldAccesses.any { it.nameAsString !in supported && it.nameAsString !in lookups } ||
                    simpleAccesses.isNotEmpty() && imported.size != 1) return fail()
                if (unit.imports.any { it.nameAsString.startsWith("$old.") || it.nameAsString.substringAfterLast('.') == newSimple && it.nameAsString != target }) return fail()
                val blocked = setOf(oldSimple, newSimple) + if (qualifiedAccesses) setOf("net") else emptySet()
                val line = oldAccesses.first().begin.map { it.line }.orElse(1)
                if ("\\u" in initial ||
                    // Even a non-static wildcard can import a nested type named net.
                    // A dotted expression alone does not prove a package root.
                    unit.imports.any {
                        it.isStatic && (it.isAsterisk || it.name.identifier in blocked) ||
                            qualifiedAccesses && (it.isAsterisk || it.name.identifier == "net")
                    } ||
                    unit.findAll(TypeParameter::class.java).any { it.nameAsString in blocked } ||
                    unit.findAll(TypePatternExpr::class.java).any { it.nameAsString in blocked })
                    return refuse(file, line, "Unproved registry expression binding: import, type, pattern or escaped identifier")
                val scoped = oldAccesses.filter(::openReceiver)
                for (access in scoped) {
                    val verified = Forge1192RegistryReadContext.prove(unit, access)
                        ?: return refuse(file, access.begin.map { it.line }.orElse(line),
                            "An inherited member or anonymous receiver can hide the source or target registry owner")
                    scopedOwners += verified
                }
                if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in blocked } ||
                    unit.findAll(VariableDeclarator::class.java).any { it.nameAsString in blocked } ||
                    unit.findAll(Parameter::class.java).any { it.nameAsString in blocked }) return fail()
                if (unit.findAll(NameExpr::class.java).count { it.nameAsString == oldSimple } != simpleAccesses.size) return fail()
                val targetImported = unit.imports.any { it.nameAsString == target && !it.isStatic && !it.isAsterisk }
                if (unit.findAll(ClassOrInterfaceType::class.java).any {
                    it.nameAsString == oldSimple || !targetImported && it.nameAsString == newSimple
                }) return fail()
                if (!targetImported && unit.findAll(NameExpr::class.java).any { it.nameAsString == newSimple }) return fail()
                for (field in oldAccesses) {
                    val family = lookups[field.nameAsString] ?: continue
                    if (!exactLookup(unit, field, family)) return refuse(file, field.begin.map { it.line }.orElse(line),
                        "An entity type registry must be an exact getKey read on a native value", TYPE_KEY)
                    owners += setOf(family.receiver, family.entry, location, "net.minecraft.core.DefaultedRegistry")
                }
                LexicalPreservingPrinter.setup(unit)
                for (field in oldAccesses) {
                    val src = field.toString()
                    val scope = if (field.scope.toString() == old) {
                        parser.parseExpression<Expression>(target).result.orElseThrow()
                    } else NameExpr(newSimple)
                    val lookup = field.nameAsString in lookups
                    field.setScope(scope)
                    if (!lookup) field.setName(supported.getValue(field.nameAsString))
                    changes += Change(file, field.begin.map { it.line }.orElse(1),
                        if (lookup) "Preserve native entity type key lookup and default" else "Retarget an actual 1.19.2 built-in registry field",
                        src, field.toString(), Confidence.HIGH, when {
                            lookup -> TYPE_KEY
                            scoped.any { it === field } -> SCOPED_READ
                            else -> FIELD
                        })
                }
                imported.singleOrNull()?.let { oldImport ->
                    if (targetImported || simpleAccesses.isEmpty()) oldImport.remove()
                    else oldImport.setName(target)
                }
                owners += setOf(old, target)
                originals[file] = initial
                outputs[file] = LexicalPreservingPrinter.print(unit)
            }
        }
        if (outputs.isEmpty()) {
            replay?.completed = emptyMap()
            return PassResult(name, emptyList(), refusals = worldHolds)
        }
        val identityFailure = Forge1192RegistryIdentifiers.stage(source, originals, outputs, changes)
        if (identityFailure != null) return PassResult(name, emptyList(), refusals = listOf(identityFailure))
        if (changes.any { it.ruleId == Forge1192RegistryIdentifiers.ID }) owners += Forge1192RegistryIdentifiers.OWNER
        val peers = if (scopedOwners.isEmpty()) null
            else replay?.input ?: Forge1192JavaSources.snapshotWithPeers(projectDir)
        val conflict = Forge1192NativeOwnerCensus.conflict(projectDir, owners + scopedOwners)
        if (conflict != null) {
            val first = changes.first()
            return refuse(first.file, first.line, "Registry declaration not owned by the SDK: $conflict", first.ruleId)
        }
        val lookup = changes.firstOrNull { it.ruleId == TYPE_KEY }
        val scoped = changes.firstOrNull { it.ruleId == SCOPED_READ || it.ruleId == Forge1192WorldRegistryKeys.ID ||
                it.ruleId == Forge1192WorldRegistryKeys.LIVE }
        if (scoped != null) {
            fun hold(reason: String) = refuse(scoped.file, scoped.line, reason, scoped.ruleId)
            val all = peers ?: return hold("Registry reads require an unlinked Java-only source graph")
            if (all.filterKeys { it.startsWith(source) } != graph || originals.any { (file, text) -> graph[file] != text })
                return hold("Registry subject changed before publication")
            if (lookup != null && !Forge1192JavaSources.closedRoot(projectDir))
                return hold("Entity lookup still requires a closed main source set")
            Forge1192RegistryReadContext.conflict(all, scopedOwners)?.let { return hold(it) }
            if (write && !Forge1192JavaSources.publishMainWithPeers(projectDir, all, outputs))
                return hold("Registry owner source graph changed during publication")
            return complete()
        }
        if (lookup != null) {
            if (!Forge1192JavaSources.closedRoot(projectDir) || originals.any { (file, text) -> graph[file] != text } ||
                write && !Forge1192JavaSources.publish(projectDir, graph, outputs))
                return refuse(lookup.file, lookup.line, "Entity lookup needs a stable, closed Java source graph", TYPE_KEY)
            return complete()
        }
        if (write) for ((file, original) in originals) {
            if (file.readText() != original) return refuse(file, 1, "Registry source changed before publication")
        }
        if (write) outputs.forEach { (file, output) -> file.writeText(output) }
        return complete()
    }
}

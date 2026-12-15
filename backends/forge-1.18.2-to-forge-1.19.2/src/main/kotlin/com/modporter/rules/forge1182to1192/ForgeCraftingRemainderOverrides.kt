package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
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

/** The stock recipe still asks the same stack for presence before getting its remainder.
 * Move the authored Item overloads and proved same-stack super calls, without
 * changing their short circuit, result, callback arguments or zero-argument fallback. */
internal class ForgeCraftingRemainderOverrides private constructor(private val output: ForwardOutput) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeCraftingRemainderOverrides? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeCraftingRemainderOverrides(output)
        }
    }

    override val name = "Forge direct item crafting remainder overrides"
    override val order = 15
    private val rule = "forge-native-crafting-remainder-override"
    override val registeredRuleIds = setOf(rule)
    private val renames = mapOf(
        "hasContainerItem" to "hasCraftingRemainingItem",
        "getContainerItem" to "getCraftingRemainingItem",
    )
    private val item = "net.minecraft.world.item.Item"
    private val stack = "net.minecraft.world.item.ItemStack"
    private val cr = Regex("\\r(?!\\n)")
    private val standardOverride = "java.lang.Override"
    private val roles = setOf(item, stack, standardOverride, "net.minecraftforge.common.extensions.IForgeItem",
        "net.minecraftforge.common.extensions.IForgeItemStack", "net.minecraftforge.registries.ForgeRegistryEntry",
        "net.minecraftforge.common.capabilities.CapabilityProvider", "net.minecraft.world.level.ItemLike",
        "net.minecraft.world.item.crafting.Recipe")
    private val unknownBuild = Regex("""\b(?:include|includeBuild|sourceSets|sourceDirectorySet|setSrcDirs|srcDirs|srcDir)\b|\bapply[ \t]+from[ \t]*:""")
    private val mdkRun = Regex("""source[ \t]+sourceSets[ \t]*\.[ \t]*main[ \t]*;?""")
    private val resourceOnly = Regex("""sourceSets[ \t]*\.[ \t]*main[ \t]*\.[ \t]*resources[ \t]*\{[ \t]*srcDir[ \t]+(['"])src/generated/resources/?\1[ \t]*}[ \t]*;?""")

    private class Hold : IllegalArgumentException()
    private fun requireProof(condition: Boolean) { if (!condition) throw Hold() }
    private data class Edit(val start: Int, val end: Int, val change: Change)
    private data class Census(val units: List<CompilationUnit>, val owners: Set<String>)
    private data class Plan(val file: Path, val source: String, val owner: String, val edits: List<Edit>)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val src = project.resolve("src")
        val main = src.resolve("main/java")
        if (listOf(src, main.parent, main).any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(main, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val scope by lazy { census(project, src, main) }
        val plans = mutableListOf<Plan>()
        val candidates = mutableListOf<Path>()
        Files.walk(main).use { paths ->
            for (file in paths.sorted().toList()) {
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.fileName.toString().endsWith(".java")) continue
                val source = Files.readString(file)
                if (renames.keys.none { it in source } || stack !in source || "Override" !in source) continue
                val parsed = parser.parse(source)
                if (!parsed.isSuccessful || cr.containsMatchIn(source)) {
                    candidates.add(file)
                    continue
                }
                val unit = parsed.result.orElseThrow()
                val hooks = legacyDeclarations(unit)
                if (hooks.isEmpty() || unit.imports.none { it.nameAsString == stack }) continue
                candidates.add(file)
                try {
                    requireProof(ForgeJavaLexicalLayout.stableEscapeLayout(source, unit))
                    plans += prove(file, source, unit, hooks, scope ?: throw Hold())
                } catch (_: Hold) {
                    // A second unsupported declaration or manual caller holds the cohort.
                }
            }
        }
        if (candidates.isEmpty()) return PassResult(name, emptyList())
        fun hold() = PassResult(name, emptyList(), skipped = candidates.map {
            "${project.relativize(it)}: unproved direct crafting remainder override cohort; declarations left unchanged"
        })
        val c = scope ?: return hold()
        if (plans.size != candidates.size || plans.map { it.owner }.toSet().size != plans.size) return hold()
        try {
            proveClosedUses(c, plans)
        } catch (_: Hold) {
            return hold()
        }
        if (apply && plans.any { Files.isSymbolicLink(it.file) || Files.readString(it.file) != it.source }) return hold()
        if (apply) for (p in plans) {
            val fresh = StringBuilder(p.source)
            for (e in p.edits.asReversed()) fresh.replace(e.start, e.end, e.change.after)
            output.writeString(p.file, fresh.toString())
        }
        val changes = plans.flatMap { p -> p.edits.map { it.change } }
        return PassResult(name, changes, acceptedMatches = changes.map { it.ruleId })
    }

    private fun legacyDeclarations(unit: CompilationUnit) =
        unit.findAll(MethodDeclaration::class.java).filter { it.nameAsString.javaLookupKey() in renames }

    private fun fqn(unit: CompilationUnit, t: TypeDeclaration<*>): String =
        (unit.packageDeclaration.orElse(null)?.nameAsString?.let { "$it." } ?: "") + t.nameAsString

    private fun proveClosedUses(c: Census, plans: List<Plan>) {
        val byOwner = plans.associateBy { it.owner }
        val found = mutableSetOf<String>()
        for (u in c.units) {
            requireProof(u.findAll(MethodReferenceExpr::class.java).none {
                it.identifier.javaLookupKey() in renames || it.identifier.javaLookupKey() in renames.values })
            // The native zero-argument getters are different methods, and remain callable.
            requireProof(u.findAll(MethodCallExpr::class.java).none {
                it.nameAsString.javaLookupKey() in renames.values && it.arguments.isNotEmpty() })
            val hooks = legacyDeclarations(u)
            val allCalls = oldCalls(u)
            if (hooks.isEmpty()) {
                requireProof(allCalls.isEmpty())
                continue
            }
            val cls = u.types.singleOrNull() ?: throw Hold()
            val id = fqn(u, cls).javaLookupKey()
            val plan = byOwner[id] ?: throw Hold()
            requireProof(found.add(id) && hooks.all { it.parentNode.orElse(null) === cls })
            val calls = hooks.flatMap { superCalls(it) }
            requireProof(calls.size + hooks.size == plan.edits.size && allCalls.size == calls.size &&
                allCalls.all { call -> calls.any { it === call } })
        }
        requireProof(found == byOwner.keys)
    }

    private fun census(project: Path, src: Path, main: Path): Census? {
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
                    !it.startsWith("//") && unknownBuild.containsMatchIn(it) && !mdkRun.matches(it) && !resourceOnly.matches(it)
                }) return null
        }
        val units = mutableListOf<CompilationUnit>()
        val owners = sourceOwnersWithCallbackUses(project, main, null, mutableSetOf()) { units += it } ?: return null
        // A transformed stock or authored callback is not the proved nominal virtual dispatch.
        if (units.any { unit ->
            unit.findAll(AnnotationExpr::class.java).any { it.name.identifier.javaLookupKey() == "Mixin" }
        }) return null
        return Census(units, owners.mapTo(mutableSetOf()) { it.javaLookupKey() })
    }

    private fun prove(file: Path, source: String, unit: CompilationUnit, hooks: List<MethodDeclaration>, c: Census): Plan {
        val cls = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: throw Hold()
        val namespace = unit.packageDeclaration.orElseThrow { Hold() }.nameAsString
        val id = fqn(unit, cls).javaLookupKey()
        requireProof(!cls.isInterface && cls.isFinal && cls.implementedTypes.isEmpty() && cls.typeParameters.isEmpty() &&
            hooks.isNotEmpty() && hooks.map { it.nameAsString }.toSet().size == hooks.size &&
            hooks.all { it.parentNode.orElse(null) === cls } && cls.extendedTypes.singleOrNull().plain("Item") &&
            c.units.sumOf { u -> u.types.count { fqn(u, it).javaLookupKey() == id } } == 1)
        requireProof(roles.none { sourceOwnsQualifiedType(c.owners, it) })
        val imports = unit.imports.groupBy { it.name.identifier.javaLookupKey() }
        requireProof(unit.imports.none { it.isStatic || it.isAsterisk } && imports.values.none { it.size > 1 } &&
            imports["Item"]?.singleOrNull()?.nameAsString == item && imports["ItemStack"]?.singleOrNull()?.nameAsString == stack &&
            (imports["Override"]?.singleOrNull()?.nameAsString ?: standardOverride) == standardOverride &&
            (imports["Override"] != null || !sourceOwnsQualifiedType(c.owners, "$namespace.Override")))
        val reserved = setOf("Item", "ItemStack", "Override")
        requireProof(unit.findAll(TypeDeclaration::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            unit.findAll(TypeParameter::class.java).none { it.nameAsString.javaLookupKey() in reserved })
        requireProof(cls.methods.none { it.nameAsString.javaLookupKey() in renames.values && it.parameters.isNotEmpty() })
        val edits = hooks.flatMap { m ->
            val annotation = m.annotations.singleOrNull() ?: throw Hold()
            val parameter = m.parameters.singleOrNull() ?: throw Hold()
            requireProof(m.nameAsString in renames && exactOverride(m) && annotation.isMarkerAnnotationExpr &&
                annotation.nameAsString in setOf("Override", standardOverride) && !parameter.isVarArgs &&
                parameter.annotations.isEmpty() && parameter.type.plain("ItemStack") &&
                parameter.nameAsString == parameter.nameAsString.javaLookupKey())
            listOf(edit(file, source, m.name, m.nameAsString)) + superCalls(m).map { edit(file, source, it.name, it.nameAsString) }
        }.sortedBy { it.start }
        requireProof(edits.zipWithNext().all { (first, second) -> first.end <= second.start })
        return Plan(file, source, id, edits)
    }

    private fun oldCalls(n: Node) = n.findAll(MethodCallExpr::class.java)
        .filter { it.nameAsString.javaLookupKey() in renames }

    private fun superCalls(m: MethodDeclaration): List<MethodCallExpr> {
        val parameter = m.parameters.singleOrNull()?.nameAsString ?: throw Hold()
        val calls = oldCalls(m)
        for (call in calls) {
            val scope = call.scope.orElse(null) as? SuperExpr ?: throw Hold()
            val arg = call.arguments.singleOrNull() as? NameExpr ?: throw Hold()
            requireProof(call.nameAsString in renames && scope.typeName.isEmpty() &&
                call.typeArguments.isEmpty() && arg.nameAsString == parameter && directBody(call, m))
        }
        return calls
    }

    private fun directBody(call: MethodCallExpr, m: MethodDeclaration): Boolean {
        var n = call.parentNode.orElse(null)
        while (n != null && n !== m) {
            if (n is TypeDeclaration<*> || n is LambdaExpr || n is MethodDeclaration ||
                n is ObjectCreationExpr && n.anonymousClassBody.isPresent) return false
            n = n.parentNode.orElse(null)
        }
        return n === m
    }

    private fun edit(file: Path, source: String, name: Node, old: String): Edit {
        val target = renames[old] ?: throw Hold()
        val r = name.range.orElseThrow { Hold() }
        var base = 0
        repeat(r.begin.line - 1) { base = source.indexOf('\n', base) + 1 }
        val start = base + r.begin.column - 1
        val end = base + r.end.column
        requireProof(start >= 0 && end in start..source.length && r.begin.line == r.end.line && source.substring(start, end) == old)
        return Edit(start, end, Change(file, r.begin.line, "Keep the native stack-sensitive crafting remainder override",
            old, target, Confidence.HIGH, rule))
    }

    private fun exactOverride(m: MethodDeclaration): Boolean = m.isPublic && !m.isStatic && !m.isAbstract && !m.isNative &&
        m.typeParameters.isEmpty() && m.receiverParameter.isEmpty && m.thrownExceptions.isEmpty() && m.body.isPresent &&
        when (m.nameAsString) {
            "hasContainerItem" -> (m.type as? PrimitiveType)?.type == PrimitiveType.Primitive.BOOLEAN &&
                m.type.annotations.isEmpty()
            "getContainerItem" -> m.type.plain("ItemStack")
            else -> false
        }

    private fun Type?.plain(name: String): Boolean = this is ClassOrInterfaceType && nameAsString == name &&
        scope.isEmpty && typeArguments.isEmpty && annotations.isEmpty()
}

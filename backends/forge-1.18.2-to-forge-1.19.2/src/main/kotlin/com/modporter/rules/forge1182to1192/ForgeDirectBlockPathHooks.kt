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

/** Keep the nullable native block hook and its exact default fallback.
 * The corresponding BlockState and new adjacent/fluid hooks are separate APIs. */
internal class ForgeDirectBlockPathHooks private constructor(private val output: ForwardOutput) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeDirectBlockPathHooks? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeDirectBlockPathHooks(output)
        }
    }

    override val name = "Forge direct block path overrides"
    override val order = 15
    private val rule = "forge-native-direct-block-path-override"
    override val registeredRuleIds = setOf(rule)
    private val old = "getAiPathNodeType"
    private val target = "getBlockPathType"
    private val block = "net.minecraft.world.level.block.Block"
    private val state = "net.minecraft.world.level.block.state.BlockState"
    private val result = "net.minecraft.world.level.pathfinder.BlockPathTypes"
    private val parameterTypes = listOf(state, "net.minecraft.world.level.BlockGetter", "net.minecraft.core.BlockPos",
        "net.minecraft.world.entity.Mob")
    private val nativeOverride = "java.lang.Override"
    private val nativeNullable = "javax.annotation.Nullable"
    private val roles = parameterTypes.toSet() + setOf(block, result, nativeOverride, nativeNullable,
        "net.minecraftforge.common.extensions.IForgeBlock", "net.minecraftforge.common.extensions.IForgeBlockState")
    private val buildLayout = Regex("""\b(?:include|includeBuild|sourceSets|sourceDirectorySet|setSrcDirs|srcDirs|srcDir)\b|\bapply[ \t]+from[ \t]*:""")
    private val defaultRuns = Regex("""source[ \t]+sourceSets[ \t]*\.[ \t]*main[ \t]*;?""")
    private val generatedResources = Regex("""sourceSets[ \t]*\.[ \t]*main[ \t]*\.[ \t]*resources[ \t]*\{[ \t]*srcDir[ \t]+(['"])src/generated/resources/?\1[ \t]*}[ \t]*;?""")

    private class Hold : IllegalArgumentException()
    private fun requireProof(condition: Boolean) { if (!condition) throw Hold() }
    private data class Edit(val start: Int, val end: Int, val change: Change)
    private data class Census(val units: List<CompilationUnit>, val owners: Set<String>)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val src = project.resolve("src")
        val main = src.resolve("main/java")
        if (listOf(src, main.parent, main).any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(main, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val custody by lazy { census(project, src, main) }
        val changes = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        Files.walk(main).use { paths ->
            for (file in paths.sorted().toList()) {
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.fileName.toString().endsWith(".java")) continue
                val source = Files.readString(file)
                if (old !in source || state !in source || "Override" !in source) continue
                val edits = try {
                    val parsed = parser.parse(source)
                    requireProof(parsed.isSuccessful && !Regex("\\r(?!\\n)").containsMatchIn(source))
                    val unit = parsed.result.orElseThrow { Hold() }
                    if (unit.imports.none { it.nameAsString == state }) continue
                    val members = unit.findAll(MethodDeclaration::class.java).filter { it.nameAsString.javaLookupKey() == old }
                    if (members.isEmpty()) continue
                    requireProof(ForgeJavaLexicalLayout.stableEscapeLayout(source, unit))
                    prove(file, source, unit, members.singleOrNull() ?: throw Hold(), custody ?: throw Hold())
                } catch (_: Hold) {
                    skipped += "${project.relativize(file)}: unproved direct native block path override; declaration left unchanged"
                    continue
                }
                if (apply) {
                    val revised = StringBuilder(source)
                    for (edit in edits.asReversed()) revised.replace(edit.start, edit.end, edit.change.after)
                    output.writeString(file, revised.toString())
                }
                changes += edits.map { it.change }
            }
        }
        return PassResult(name, changes, skipped = skipped, acceptedMatches = changes.map { it.ruleId })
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
                    !it.startsWith("//") && buildLayout.containsMatchIn(it) &&
                        !defaultRuns.matches(it) && !generatedResources.matches(it)
                }) return null
        }
        val units = mutableListOf<CompilationUnit>()
        val owners = sourceOwnersWithCallbackUses(project, main, null, mutableSetOf()) { units += it } ?: return null
        if (units.any { unit ->
            unit.findAll(AnnotationExpr::class.java).any { it.name.identifier.javaLookupKey() == "Mixin" }
        }) return null
        return Census(units, owners.mapTo(mutableSetOf()) { it.javaLookupKey() })
    }

    private fun prove(file: Path, source: String, unit: CompilationUnit, m: MethodDeclaration, c: Census): List<Edit> {
        val cls = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: throw Hold()
        val namespace = unit.packageDeclaration.orElseThrow { Hold() }.nameAsString
        val owner = "$namespace.${cls.nameAsString}".javaLookupKey()
        requireProof(!cls.isInterface && cls.isFinal && cls.implementedTypes.isEmpty() && cls.typeParameters.isEmpty() &&
            m.parentNode.orElse(null) === cls && cls.extendedTypes.singleOrNull().plain("Block") &&
            c.units.sumOf { d ->
                val pkg = d.packageDeclaration.orElse(null)?.nameAsString
                d.types.count { type -> "$pkg.${type.nameAsString}".javaLookupKey() == owner }
            } == 1)
        requireProof(roles.none { sourceOwnsQualifiedType(c.owners, it) })
        val imports = unit.imports.groupBy { it.name.identifier.javaLookupKey() }
        val names = roles.mapTo(mutableSetOf()) { it.substringAfterLast('.') }
        requireProof(unit.imports.none { it.isStatic || it.isAsterisk } && imports.values.none { it.size > 1 } &&
            (parameterTypes + listOf(block, result)).all { type ->
                imports[type.substringAfterLast('.')]?.singleOrNull()?.nameAsString == type
            } && unit.findAll(TypeDeclaration::class.java).none { it.nameAsString.javaLookupKey() in names } &&
            unit.findAll(TypeParameter::class.java).none { it.nameAsString.javaLookupKey() in names })

        fun annotationIs(a: AnnotationExpr, role: String): Boolean {
            if (!a.isMarkerAnnotationExpr) return false
            val short = role.substringAfterLast('.')
            if (a.nameAsString != short) return false
            val imported = imports[short]?.singleOrNull()?.nameAsString
            return if (imported != null) imported == role
            else role == nativeOverride && !sourceOwnsQualifiedType(c.owners, "$namespace.$short")
        }

        requireProof(m.nameAsString == old && m.isPublic && !m.isStatic && !m.isAbstract && !m.isNative &&
            m.typeParameters.isEmpty() && m.receiverParameter.isEmpty && m.thrownExceptions.isEmpty() &&
            m.body.isPresent && m.type.plain(result.substringAfterLast('.')) && m.parameters.size == parameterTypes.size &&
            m.annotations.count { annotationIs(it, nativeOverride) } == 1 &&
            m.annotations.count { annotationIs(it, nativeNullable) } <= 1 &&
            m.annotations.all { annotationIs(it, nativeOverride) || annotationIs(it, nativeNullable) })
        for ((i, param) in m.parameters.withIndex()) {
            requireProof(!param.isVarArgs && param.type.plain(parameterTypes[i].substringAfterLast('.')) &&
                param.nameAsString.javaLookupKey() == param.nameAsString &&
                (param.annotations.isEmpty() || i == 3 && param.annotations.size == 1 &&
                    annotationIs(param.annotations.single(), nativeNullable)))
        }
        requireProof(cls.methods.none { it.nameAsString.javaLookupKey() == target })
        val fallbacks = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString.javaLookupKey() == old }
        for (call in fallbacks) {
            val receiver = call.scope.orElse(null) as? SuperExpr ?: throw Hold()
            requireProof(call.nameAsString == old && receiver.typeName.isEmpty && call.typeArguments.isEmpty &&
                inMethod(call, m) && call.arguments.size == parameterTypes.size &&
                call.arguments.zip(m.parameters).all { (a, p) -> (a as? NameExpr)?.nameAsString == p.nameAsString })
        }

        // Keep manual or other owners untouched. A separate BlockState hook has
        // three parameters; a two-argument occurrence still needs its own proof.
        requireProof(c.units.sumOf { d -> d.findAll(MethodDeclaration::class.java).count { it.nameAsString.javaLookupKey() == old } } == 1 &&
            c.units.sumOf { d -> d.findAll(MethodCallExpr::class.java).count { it.nameAsString.javaLookupKey() == old } } == fallbacks.size)
        for (d in c.units) {
            requireProof(d.findAll(MethodReferenceExpr::class.java).none { it.identifier.javaLookupKey() in setOf(old, target) } &&
                d.findAll(MethodCallExpr::class.java).none {
                    it.nameAsString.javaLookupKey() == target && it.arguments.size != 3
                })
        }
        return (listOf(m.name) + fallbacks.map { it.name }).map { edit(file, source, it) }.sortedBy { it.start }.also {
            requireProof(it.zipWithNext().all { (first, second) -> first.end <= second.start })
        }
    }

    private fun inMethod(call: Node, m: MethodDeclaration): Boolean {
        var node = call.parentNode.orElse(null)
        while (node != null && node !== m) {
            if (node is TypeDeclaration<*> || node is MethodDeclaration || node is LambdaExpr ||
                node is ObjectCreationExpr && node.anonymousClassBody.isPresent) return false
            node = node.parentNode.orElse(null)
        }
        return node === m
    }

    private fun Type?.plain(name: String): Boolean = this is ClassOrInterfaceType && nameAsString == name &&
        scope.isEmpty && typeArguments.isEmpty && annotations.isEmpty()

    private fun edit(file: Path, source: String, node: Node): Edit {
        val r = node.range.orElseThrow { Hold() }
        var base = 0
        repeat(r.begin.line - 1) { base = source.indexOf('\n', base) + 1 }
        val start = base + r.begin.column - 1
        val end = base + r.end.column
        requireProof(start >= 0 && end in start..source.length && r.begin.line == r.end.line && source.substring(start, end) == old)
        return Edit(start, end, Change(file, r.begin.line, "Keep the native nullable block path hook and exact default fallback",
            old, target, Confidence.HIGH, rule))
    }
}

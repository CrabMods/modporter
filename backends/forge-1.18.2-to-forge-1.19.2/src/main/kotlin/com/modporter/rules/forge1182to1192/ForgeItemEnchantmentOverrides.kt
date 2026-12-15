package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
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

/** The stock ItemStack hook still delegates to the same Item with the same stack.
 * Keep the authored one-argument virtual declaration, not the zero-argument fallback. */
internal class ForgeItemEnchantmentOverrides private constructor(private val output: ForwardOutput) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeItemEnchantmentOverrides? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeItemEnchantmentOverrides(output)
        }
    }

    override val name = "Forge direct item stack-sensitive enchantment overrides"
    override val order = 15
    private val rule = "forge-native-item-enchantment-override"
    override val registeredRuleIds = setOf(rule)
    private val old = "getItemEnchantability"
    private val target = "getEnchantmentValue"
    private val item = "net.minecraft.world.item.Item"
    private val stack = "net.minecraft.world.item.ItemStack"
    private val standardOverride = "java.lang.Override"
    private val roles = setOf(item, stack, standardOverride, "net.minecraftforge.common.extensions.IForgeItem",
        "net.minecraftforge.common.extensions.IForgeItemStack")
    private val unknownBuild = Regex("""\b(?:include|includeBuild|sourceSets|sourceDirectorySet|setSrcDirs|srcDirs|srcDir)\b|\bapply[ \t]+from[ \t]*:""")
    private val mdkRun = Regex("""source[ \t]+sourceSets[ \t]*\.[ \t]*main[ \t]*;?""")
    private val resourceOnly = Regex("""sourceSets[ \t]*\.[ \t]*main[ \t]*\.[ \t]*resources[ \t]*\{[ \t]*srcDir[ \t]+(['"])src/generated/resources/?\1[ \t]*}[ \t]*;?""")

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
        val scope by lazy { census(project, src, main) }
        val changes = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        Files.walk(main).use { paths ->
            for (file in paths.sorted().toList()) {
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.fileName.toString().endsWith(".java")) continue
                val source = Files.readString(file)
                if (old !in source || stack !in source || "Override" !in source) continue
                val edit = try {
                    val parsed = parser.parse(source)
                    requireProof(parsed.isSuccessful && !Regex("\\r(?!\\n)").containsMatchIn(source))
                    val unit = parsed.result.orElseThrow { Hold() }
                    val members = unit.findAll(MethodDeclaration::class.java).filter { it.nameAsString.javaLookupKey() == old }
                    // The independent stack-read rule still owns zero-argument callers.
                    if (members.isEmpty() || unit.imports.none { it.nameAsString == stack }) continue
                    val member = members.singleOrNull() ?: throw Hold()
                    requireProof(ForgeJavaLexicalLayout.stableEscapeLayout(source, unit))
                    prove(file, source, unit, member, scope ?: throw Hold())
                } catch (_: Hold) {
                    skipped += "${project.relativize(file)}: unproved native item enchantment override; declaration left unchanged"
                    continue
                }
                if (apply) output.writeString(file, source.replaceRange(edit.start, edit.end, edit.change.after))
                changes += edit.change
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

    private fun prove(file: Path, source: String, unit: CompilationUnit, m: MethodDeclaration, c: Census): Edit {
        val cls = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: throw Hold()
        val namespace = unit.packageDeclaration.orElseThrow { Hold() }.nameAsString
        val fqn = "$namespace.${cls.nameAsString}"
        requireProof(!cls.isInterface && cls.isFinal && cls.implementedTypes.isEmpty() && cls.typeParameters.isEmpty() &&
            m.parentNode.orElse(null) === cls && cls.extendedTypes.singleOrNull().plain("Item") &&
            c.units.sumOf { d ->
                val pkg = d.packageDeclaration.orElse(null)?.nameAsString
                d.types.count { type -> "$pkg.${type.nameAsString}".javaLookupKey() == fqn.javaLookupKey() }
            } == 1)
        requireProof(roles.none { sourceOwnsQualifiedType(c.owners, it) })
        val annotation = m.annotations.singleOrNull() ?: throw Hold()
        val imports = unit.imports.groupBy { it.name.identifier.javaLookupKey() }
        requireProof(unit.imports.none { it.isStatic || it.isAsterisk } && imports.values.none { it.size > 1 } &&
            imports["Item"]?.singleOrNull()?.nameAsString == item && imports["ItemStack"]?.singleOrNull()?.nameAsString == stack &&
            (imports["Override"]?.singleOrNull()?.nameAsString ?: standardOverride) == standardOverride &&
            (imports["Override"] != null || !sourceOwnsQualifiedType(c.owners, "$namespace.Override")))
        val reserved = setOf("Item", "ItemStack", "Override")
        requireProof(unit.findAll(TypeDeclaration::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            unit.findAll(TypeParameter::class.java).none { it.nameAsString.javaLookupKey() in reserved })
        val p = m.parameters.singleOrNull() ?: throw Hold()
        requireProof(m.nameAsString == old && exactOverride(m) && annotation.isMarkerAnnotationExpr &&
            annotation.nameAsString in setOf("Override", standardOverride) && !p.isVarArgs && p.annotations.isEmpty() &&
            p.type.plain("ItemStack"))
        val sameName = cls.methods.filter { it.nameAsString.javaLookupKey() == target }
        requireProof(sameName.size <= 1 && sameName.all {
            it.nameAsString == target && it.parameters.isEmpty() && exactOverride(it) &&
                it.annotations.singleOrNull()?.let { a -> a.isMarkerAnnotationExpr && a.nameAsString in setOf("Override", standardOverride) } == true
        })
        // Do not leave behind any manual use or make a new method reference or
        // nonzero-arity call bind to a different overload. Old no-argument
        // Item#getEnchantmentValue() calls cannot bind to the new one-argument hook.
        requireProof(c.units.sumOf { d -> d.findAll(MethodDeclaration::class.java).count { it.nameAsString.javaLookupKey() == old } } == 1)
        for (d in c.units) {
            requireProof(d.findAll(MethodReferenceExpr::class.java).none { it.identifier.javaLookupKey() in setOf(old, target) })
            requireProof(d.findAll(MethodCallExpr::class.java).none { call ->
                val name = call.nameAsString.javaLookupKey()
                name == old || name == target && call.arguments.isNotEmpty()
            })
        }
        val r = m.name.range.orElseThrow { Hold() }
        var base = 0
        repeat(r.begin.line - 1) { base = source.indexOf('\n', base) + 1 }
        val start = base + r.begin.column - 1
        val end = base + r.end.column
        requireProof(start >= 0 && end in start..source.length && r.begin.line == r.end.line && source.substring(start, end) == old)
        return Edit(start, end, Change(file, r.begin.line, "Keep the native stack-sensitive item enchantment override",
            old, target, Confidence.HIGH, rule))
    }

    private fun exactOverride(m: MethodDeclaration): Boolean = m.isPublic && !m.isStatic && !m.isAbstract && !m.isNative &&
        m.typeParameters.isEmpty() && m.receiverParameter.isEmpty && m.body.isPresent &&
        (m.type as? PrimitiveType)?.type == PrimitiveType.Primitive.INT && m.type.annotations.isEmpty()

    private fun Type?.plain(name: String): Boolean = this is ClassOrInterfaceType && nameAsString == name &&
        scope.isEmpty && typeArguments.isEmpty && annotations.isEmpty()
}

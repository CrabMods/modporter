package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Preserves the old Forge per-ore-block Java RNG instead of adopting the target world's RNG. */
internal class ForgeOreExperienceCompat : Pass {
    override val name = "Forge ore per-block experience sampling"
    override val order = 19
    private val legacyPackage = "net.minecraft.world.level.block"
    private val legacy = "$legacyPackage.OreBlock"
    private val replacement = "com.modporter.compat.forge1192.LegacyOreBlock"
    private val next = "LegacyOreBlock"
    private class Refusal : IllegalArgumentException()
    private fun ensure(ok: Boolean) { if (!ok) throw Refusal() }
    private data class Edit(val from: Int, val until: Int, val value: String)
    private data class Planned(val file: Path, val text: String, val changes: List<Change>)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val roots = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val java = roots.last()
        if (roots.any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val target = java.resolve(replacement.replace('.', '/') + ".java")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val plans = mutableListOf<Planned>()
        try {
            Files.walk(java).use { files ->
                for (file in files.sorted().toList()) {
                    if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                    val text = Files.readString(file)
                    if (legacy !in text && ("$legacyPackage.*" !in text || !Regex("\\bOreBlock\\b").containsMatchIn(text))) continue
                    plan(file, text, java, parser)?.let(plans::add)
                }
            }
            if (plans.isEmpty()) return PassResult(name, emptyList())
            ensure(java.relativize(target).toList().runningFold(java) { path, component -> path.resolve(component) }.none(Files::isSymbolicLink))
            ensure(!Files.exists(target, NOFOLLOW_LINKS) || Files.isRegularFile(target, NOFOLLOW_LINKS) && Files.readString(target) == helper)
        } catch (_: Refusal) {
            return PassResult(name, emptyList(), skipped = listOf("Original OreBlock uses an unproven constructor, subclass or identity; no partial ore conversion"))
        }
        val alreadyPresent = Files.isRegularFile(target, NOFOLLOW_LINKS)
        if (apply) {
            if (!alreadyPresent) {
                Files.createDirectories(target.parent)
                Files.writeString(target, helper)
            }
            for (p in plans) Files.writeString(p.file, p.text)
        }
        val changes = plans.flatMap(Planned::changes) + if (alreadyPresent) emptyList() else listOf(
            Change(target, 1, "Generate the shared old ore experience implementation", "", replacement,
                Confidence.MEDIUM, "forge-ore-experience-compat-source"))
        return PassResult(name, changes)
    }

    private fun localPackageCannotShadow(java: Path, pkg: String, parser: JavaParser): Boolean {
        val folder = java.resolve(pkg.replace('.', '/'))
        if (!Files.isDirectory(folder, NOFOLLOW_LINKS) ||
            java.relativize(folder).toList().runningFold(java) { dir, name -> dir.resolve(name) }.any(Files::isSymbolicLink))
            return false
        return Files.list(folder).use { members ->
            val sources = members.filter { it.fileName.toString().endsWith(".java") }.sorted().toList()
            sources.isNotEmpty() && sources.all { file ->
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return@all false
                val parsed = parser.parse(Files.readString(file))
                parsed.isSuccessful && parsed.result.orElseThrow().let { ast ->
                    ast.packageDeclaration.orElse(null)?.nameAsString == pkg &&
                        ast.types.none { it.nameAsString == "OreBlock" || it.nameAsString == next }
                }
            }
        }
    }

    private fun plan(file: Path, text: String, java: Path, parser: JavaParser): Planned? {
        ensure(!Regex("\\r(?!\\n)").containsMatchIn(text))
        val result = parser.parse(text)
        ensure(result.isSuccessful)
        val ast = result.result.orElseThrow()
        ensure(ast.findAll(StringLiteralExpr::class.java).none { it.asString() == legacy })
        val imports = ast.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == "OreBlock" }
        val typeUses = ast.findAll(ClassOrInterfaceType::class.java).filter { it.nameWithScope == "OreBlock" || it.nameWithScope == legacy }
        if (typeUses.isEmpty()) return null
        val named = imports.singleOrNull()?.takeIf { it.nameAsString == legacy }
        val wildcards = ast.imports.filter { !it.isStatic && it.isAsterisk }
        val wildcardNative = wildcards.singleOrNull { it.nameAsString == legacyPackage }
        if (named == null) {
            ensure(!text.contains("$legacy(") && ast.findAll(ClassOrInterfaceType::class.java).none { it.nameWithScope == legacy })
            if (imports.isNotEmpty() || wildcardNative == null) return null
            // A native star import alone does not prove the simple name: verify every competing
            // source package, including the current package. Unknown externals remain untouched.
            val ownPackage = ast.packageDeclaration.orElse(null)?.nameAsString ?: throw Refusal()
            ensure((wildcards.filter { it !== wildcardNative }.map { it.nameAsString } + ownPackage).toSet()
                .all { localPackageCannotShadow(java, it, parser) })
        }
        val types = ast.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
            ast.findAll(TypeParameter::class.java).map { it.nameAsString }
        val symbols = ast.findAll(SimpleName::class.java)
        ensure("OreBlock" !in types && symbols.none { it.identifier == next } &&
            ast.imports.none { !it.isAsterisk && it.name.identifier == next } &&
            ast.findAll(MethodCallExpr::class.java).none { it.nameAsString in setOf("getClass", "getExpDrop", "spawnAfterBreak") })
        fun offset(line: Int, column: Int): Int {
            var from = 0
            repeat(line - 1) { from = text.indexOf('\n', from) + 1 }
            return from + column - 1
        }
        fun edit(node: Node, textOut: String): Edit {
            val range = node.range.orElseThrow()
            val from = offset(range.begin.line, range.begin.column)
            val until = offset(range.end.line, range.end.column) + 1
            ensure("/*" !in text.substring(from, until) && "//" !in text.substring(from, until))
            return Edit(from, until, textOut)
        }
        val firstEdit = if (named != null) edit(named.name, replacement) else {
            val before = wildcardNative!!.begin.orElseThrow()
            val start = offset(before.line, before.column)
            val eol = if ("\r\n" in text) "\r\n" else "\n"
            Edit(start, start, "import $replacement;$eol")
        }
        val edits = mutableListOf(firstEdit)
        val receipts = mutableListOf<Change>()
        for (type in typeUses) {
            ensure(type.nameWithScope == "OreBlock" && type.typeArguments.isEmpty && type.annotations.isEmpty())
            val parent = type.parentNode.orElse(null)
            val supported = when (parent) {
                is ObjectCreationExpr -> parent.type === type && parent.arguments.size in 1..2 &&
                    parent.anonymousClassBody.isEmpty && parent.typeArguments.isEmpty
                is ClassOrInterfaceType -> parent.typeArguments.orElse(null)?.any { it === type } == true
                is TypeExpr -> (parent.parentNode.orElse(null) as? MethodReferenceExpr)?.let {
                    it.scope === parent && it.identifier == "new" && it.typeArguments.isEmpty
                } == true
                is VariableDeclarator -> (parent.initializer.orElse(null) as? ObjectCreationExpr)?.type?.nameWithScope == "OreBlock"
                else -> false
            }
            ensure(supported)
            edits += edit(type.name, next)
            receipts += Change(file, type.begin.orElseThrow().line, "Preserve old per-instance ore XP and Silk Touch rules",
                "OreBlock", next, Confidence.MEDIUM, "forge-ore-experience-compat")
        }
        if (receipts.isEmpty()) return null
        ensure(symbols.filter { it.identifier == "OreBlock" }.all { token ->
            val begin = token.begin.orElseThrow()
            val at = offset(begin.line, begin.column)
            edits.any { at in it.from until it.until }
        })
        val out = edits.sortedByDescending(Edit::from).fold(text) { source, edit ->
            source.replaceRange(edit.from, edit.until, edit.value)
        }
        return Planned(file, out, receipts)
    }

    private val helper = """
        package com.modporter.compat.forge1192;

        import java.util.Random;
        import net.minecraft.core.BlockPos;
        import net.minecraft.util.RandomSource;
        import net.minecraft.util.valueproviders.UniformInt;
        import net.minecraft.world.level.LevelReader;
        import net.minecraft.world.level.block.DropExperienceBlock;
        import net.minecraft.world.level.block.state.BlockState;

        /**
         * Forge 1.18.2 OreBlock used each block's own java.util.Random, including
         * a draw for its default UniformInt(0, 0). A Silk Touch break skipped the draw.
         */
        public final class LegacyOreBlock extends DropExperienceBlock {
            private final Random legacyExperienceRandom = new Random();
            private final UniformInt legacyRange;

            public LegacyOreBlock(Properties properties) {
                this(properties, UniformInt.of(0, 0));
            }

            public LegacyOreBlock(Properties properties, UniformInt xpRange) {
                super(properties, xpRange);
                this.legacyRange = xpRange;
            }

            @Override
            public int getExpDrop(BlockState state, LevelReader level, RandomSource callerRandom,
                                  BlockPos position, int fortune, int silkTouch) {
                if (silkTouch != 0) return 0;
                int min = legacyRange.getMinValue();
                return min + legacyExperienceRandom.nextInt(legacyRange.getMaxValue() - min + 1);
            }
        }
    """.trimIndent() + "\n"
}

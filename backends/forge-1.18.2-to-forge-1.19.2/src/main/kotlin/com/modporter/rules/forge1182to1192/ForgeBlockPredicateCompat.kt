package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Keeps the legacy argument order, then invokes the same native singleton HolderSet path. */
internal class ForgeBlockPredicateCompat : Pass {
    override val name = "Forge singleton native block predicate"
    override val order = 20
    private val native = "net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate"
    private val shim = "com.modporter.compat.forge1192.LegacyBlockPredicates"
    private data class Edit(val from: Int, val until: Int, val line: Int, val before: String)
    private data class Plan(val path: Path, val contents: String, val changes: List<Change>)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val roots = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val java = roots.last()
        if (roots.any(Files::isSymbolicLink)) return refusal("Java root is a symbolic link")
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val helper = java.resolve(shim.replace('.', '/') + ".java")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val plans = mutableListOf<Plan>()
        Files.walk(java).use { files ->
            for (file in files.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val text = Files.readString(file)
                if (native !in text || "matchesBlock" !in text || Regex("\\r(?!\\n)").containsMatchIn(text)) continue
                val parsed = parser.parse(text)
                if (!parsed.isSuccessful) continue
                val unit = parsed.result.orElseThrow()
                val bare = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == native }
                val names = unit.findAll(VariableDeclarator::class.java).map { it.nameAsString } +
                    unit.findAll(Parameter::class.java).map { it.nameAsString } +
                    unit.findAll(TypeDeclaration::class.java).map { it.nameAsString } +
                    unit.findAll(TypeParameter::class.java).map { it.nameAsString } +
                    unit.imports.filter { !it.isAsterisk }.map { it.name.identifier }
                        .filter { it != "BlockPredicate" || !bare }
                if (names.any { it in setOf("BlockPredicate", "com", "net", "LegacyBlockPredicates") }) continue
                if (unit.imports.any { it.isAsterisk && (it.isStatic || it.nameAsString != "net.minecraft.world.level.levelgen.placement") }) continue
                fun offset(line: Int, column: Int): Int {
                    var begin = 0
                    repeat(line - 1) { begin = text.indexOf('\n', begin) + 1 }
                    return begin + column - 1
                }
                val edits = unit.findAll(MethodCallExpr::class.java).mapNotNull { call ->
                    if (call.nameAsString != "matchesBlock" || call.arguments.size != 2 || call.typeArguments.isPresent)
                        return@mapNotNull null
                    val scope = call.scope.orElse(null) ?: return@mapNotNull null
                    val owner = scope.toString()
                    if (owner != native && (!bare || owner != "BlockPredicate")) return@mapNotNull null
                    if (generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }.any {
                            it is TypeDeclaration<*> && (it !is ClassOrInterfaceDeclaration || it.isInterface ||
                                it.extendedTypes.isNotEmpty() || it.implementedTypes.isNotEmpty()) ||
                                it is ObjectCreationExpr && it.anonymousClassBody.isPresent ||
                                it is EnumConstantDeclaration
                        }) return@mapNotNull null
                    val start = scope.range.orElseThrow().begin
                    val end = scope.range.orElseThrow().end
                    val from = offset(start.line, start.column)
                    val until = offset(end.line, end.column) + 1
                    val token = text.substring(from, until)
                    if (token != owner) return@mapNotNull null
                    Edit(from, until, start.line, token)
                }.sortedByDescending(Edit::from)
                if (edits.isEmpty()) continue
                plans += Plan(file, edits.fold(text) { source, edit -> source.replaceRange(edit.from, edit.until, shim) },
                    edits.map { Change(file, it.line, "Preserve singleton predicate with old argument evaluation order",
                        it.before, shim, Confidence.MEDIUM, "forge-native-singleton-block-predicate") })
            }
        }
        if (plans.isEmpty()) return PassResult(name, emptyList())
        if (java.relativize(helper).toList().runningFold(java) { dir, name -> dir.resolve(name) }.any(Files::isSymbolicLink))
            return refusal("Predicate compatibility path is a symbolic link")
        val exists = Files.exists(helper, NOFOLLOW_LINKS)
        if (exists && (!Files.isRegularFile(helper, NOFOLLOW_LINKS) || Files.readString(helper) != source))
            return refusal("Predicate compatibility source is already occupied")
        if (apply) {
            if (!exists) {
                Files.createDirectories(helper.parent)
                Files.writeString(helper, source)
            }
            for (plan in plans) Files.writeString(plan.path, plan.contents)
        }
        val generated = if (exists) emptyList() else listOf(
            Change(helper, 1, "Generate shared singleton predicate bridge", "", shim,
                Confidence.MEDIUM, "forge-native-singleton-block-predicate-source"))
        return PassResult(name, plans.flatMap(Plan::changes) + generated)
    }

    private fun refusal(message: String) = PassResult(name, emptyList(), skipped = listOf(message))

    private val source = """
        package com.modporter.compat.forge1192;

        import net.minecraft.core.Vec3i;
        import net.minecraft.world.level.block.Block;
        import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate;

        public final class LegacyBlockPredicates {
            private LegacyBlockPredicates() {}

            public static BlockPredicate matchesBlock(Block block, Vec3i offset) {
                return BlockPredicate.matchesBlocks(offset, block);
            }
        }
    """.trimIndent() + "\n"
}

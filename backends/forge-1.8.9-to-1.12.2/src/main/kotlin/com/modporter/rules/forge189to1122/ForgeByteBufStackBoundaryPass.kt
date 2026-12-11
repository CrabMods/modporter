package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/**
 * Blocks apparent legacy wire calls rather than declaring an unchanged packet body safe.
 * The default backend has no pinned author compiler graph; explicit Java ownership cues are
 * demand-for-proof evidence, not claims about an external or inherited binding.
 */
internal class ForgeByteBufStackBoundaryPass : Pass {
    override val name = "Forge legacy nullable item stack wire hold"
    override val order = 1
    override val registeredRuleIds = setOf(rule)

    override fun analyze(projectDir: Path) = inspect(projectDir)
    override fun apply(projectDir: Path) = inspect(projectDir)

    private data class Input(val file: Path, val unit: CompilationUnit)
    private data class Site(val line: Int, val name: String)

    private fun inspect(project: Path): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val candidates = mutableListOf<Input>()
        try {
            Files.walk(project).use { files ->
                files.filter { file -> Files.isRegularFile(file, NOFOLLOW_LINKS) &&
                    file.fileName.toString().endsWith(".java") &&
                    project.relativize(file).none { it.toString() in ignored } }
                    .sorted().forEach { file ->
                        val bytes = try {
                            Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readNBytes(maxBytes + 1) }
                        } catch (_: java.io.IOException) {
                            return@forEach
                        }
                        if (bytes.size > maxBytes) return@forEach
                        val text = bytes.toString(UTF_8)
                        if ('\uFFFD' in text) return@forEach
                        val ownerDeclaration = text.contains(packageName) && text.contains(shortName)
                        val possibleCall = text.contains(shortName) && methods.any(text::contains)
                        if (!ownerDeclaration && !possibleCall) return@forEach
                        val parsed = parser.parse(text)
                        if (parsed.isSuccessful) parsed.result.ifPresent { candidates += Input(file,it) }
                    }
            }
        } catch (err: java.io.IOException) {
            return PassResult(name, emptyList(), errors = listOf("Could not inspect potential legacy wire calls: ${err.javaClass.simpleName}"))
        }
        if (candidates.any { (_,u) -> u.packageDeclaration.orElse(null)?.nameAsString == packageName &&
                u.types.any { it.nameAsString == shortName } })
            return PassResult(name, emptyList())

        val decisions = RuleExecution()
        for ((file,unit) in candidates) {
            for (site in sites(unit)) {
                val reason = if (site.name == "readItemStack")
                    "Possible native Forge stack wire read: 2318 returns null for negative item IDs, 2859 returns EMPTY; verify the owner and protocol before accepting."
                else "Possible native Forge stack wire write: 2318 emits a null sentinel, 2859 rejects a null input; verify the owner and protocol before accepting."
                decisions.match(rule,file,site.line).refuse(reason)
            }
        }
        return decisions.recordIn(PassResult(name, emptyList()))
    }

    private fun sites(unit: CompilationUnit): List<Site> {
        val typeNames = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString } +
            unit.findAll(TypeParameter::class.java).map { it.nameAsString }
        val valueNames = unit.findAll(VariableDeclarator::class.java).map { it.nameAsString } +
            unit.findAll(Parameter::class.java).map { it.nameAsString } +
            unit.findAll(EnumConstantDeclaration::class.java).map { it.nameAsString }
        val imported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == owner }
        val staticImports = unit.imports.filter { it.isStatic &&
            (it.isAsterisk && it.nameAsString == owner ||
                !it.isAsterisk && it.nameAsString.substringBeforeLast('.') == owner) }
        val localMethods = unit.findAll(MethodDeclaration::class.java).map { it.nameAsString }.toSet()
        fun ownerCue(spelling: String): Boolean = when (spelling) {
            owner -> "net" !in valueNames && "net" !in typeNames
            shortName -> imported && shortName !in valueNames && shortName !in typeNames
            else -> false
        }
        val calls = unit.findAll(MethodCallExpr::class.java).mapNotNull { call ->
            val method = call.nameAsString
            if (method !in methods || call.arguments.size != (if (method == "readItemStack") 1 else 2)) return@mapNotNull null
            val scope = call.scope.orElse(null)
            val explicit = if (scope != null) ownerCue(scope.toString()) else
                method !in localMethods && staticImports.any { it.isAsterisk || it.name.identifier == method } &&
                    unit.imports.none { it.isStatic && it !in staticImports && (it.isAsterisk || it.name.identifier == method) }
            if (!explicit) null else call.begin.orElse(null)?.let { Site(it.line,method) }
        }
        val references = unit.findAll(MethodReferenceExpr::class.java).mapNotNull { ref ->
            if (ref.identifier !in methods || !ownerCue(ref.scope.toString())) null
            else ref.begin.orElse(null)?.let { Site(it.line,ref.identifier) }
        }
        return (calls + references).sortedBy(Site::line)
    }

    companion object {
        const val rule = "forge189-bytebuf-item-stack-wire-hold"
        private const val packageName = "net.minecraftforge.fml.common.network"
        private const val shortName = "ByteBufUtils"
        private const val owner = "$packageName.$shortName"
        private const val maxBytes = 1_048_576
        private val methods = setOf("readItemStack","writeItemStack")
        private val ignored = setOf(".git",".gradle","build","out")
    }
}

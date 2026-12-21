package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleExecution
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/**
 * Narrow read-only guard. Matching a direct native constructor shape is sufficient to HOLD;
 * this is not a compiler/serializer proof and can never authorize a write.
 */
internal class Forge1122PacketTextWireGuard : ProjectScopedPass {
    override val name = "Forge 1.12.2 native PacketBuffer text wire boundary"
    override val order = 41
    override val registeredRuleIds = setOf(RULE)
    override fun analyze(projectDir: Path) = scan(projectDir)
    override fun apply(projectDir: Path) = scan(projectDir)
    override fun finishProject(projectDir: Path) = Unit

    private fun scan(project: Path): PassResult {
        val notes = RuleExecution()
        val errors = mutableListOf<String>()
        try {
            val root = project.toRealPath().resolve("src/main/java")
            if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
            require(root.toRealPath() == root)
            val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
            val paths = Files.walk(root).use { it.filter { f ->
                Files.isRegularFile(f, NOFOLLOW_LINKS) && f.fileName.toString().endsWith(".java")
            }.sorted().toList() }
            for (file in paths) {
                val raw = Files.readString(file)
                if ("PacketBuffer" !in raw || METHODS.keys.none(raw::contains)) continue
                val parsed = parser.parse(raw)
                // The feature never treats an unparsed text match as an attributed native invocation.
                val unit = parsed.result.orElse(null) ?: continue
                if (!parsed.isSuccessful) continue
                val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic }.map { it.nameAsString }
                val nativeImport = OWNER in imports && imports.none { it.endsWith(".PacketBuffer") && it != OWNER }
                val nested = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
                for (call in unit.findAll(MethodCallExpr::class.java)) {
                    val arity = METHODS[call.nameAsString] ?: continue
                    if (call.arguments.size != arity || call.typeArguments.isPresent) continue
                    var operand = call.scope.orElse(null)
                    while (operand is EnclosedExpr) operand = operand.inner
                    val ctor = operand as? ObjectCreationExpr ?: continue
                    if (ctor.arguments.size != 1 || ctor.scope.isPresent || ctor.anonymousClassBody.isPresent ||
                        ctor.type.typeArguments.isPresent || ctor.typeArguments.isPresent) continue
                    val name = ctor.type.nameWithScope
                    if (!(name == OWNER && "net" !in nested && imports.none { it.endsWith(".net") } ||
                            name == "PacketBuffer" && nativeImport && "PacketBuffer" !in nested)) continue
                    val line = call.begin.map { it.line }.orElse(1)
                    notes.match(RULE, file, line).refuse(
                        "Native PacketBuffer.${call.nameAsString} requires a shared legacy text wire proof: " +
                            "Forge 1.12.2 used a 32767 limit, but 1.16.5 uses 262144; preserve framing, exceptions and serializer semantics."
                    )
                }
            }
        } catch (error: Exception) {
            errors += error.message ?: error.javaClass.simpleName
        }
        return notes.recordIn(PassResult(name, emptyList(), errors = errors))
    }

    companion object {
        const val RULE = "forge1122-1165.native-packet-text-wire-boundary"
        private const val OWNER = "net.minecraft.network.PacketBuffer"
        private val METHODS = mapOf("readTextComponent" to 0, "writeTextComponent" to 1)
    }
}

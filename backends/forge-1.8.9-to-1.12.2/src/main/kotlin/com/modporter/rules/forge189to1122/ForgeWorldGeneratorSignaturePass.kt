package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.Type
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

internal class ForgeWorldGeneratorSignaturePass : Pass {
    override val name = "Forge world generator signature"
    override val order = 2

    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)

    private data class Source(val file: Path, val text: String, val unit: CompilationUnit) {
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
    }
    private data class Edit(val offset: Int, val change: Change)

    private fun run(projectDir: Path, applyEdits: Boolean): PassResult {
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
            .setTabSize(1)
        val parser = JavaParser(config)
        val sources = mutableListOf<Source>()
        val skipped = mutableListOf<String>()
        val errors = mutableListOf<String>()
        try {
            Files.walk(projectDir).use { walk ->
                walk.filter { file ->
                    Files.isRegularFile(file, NOFOLLOW_LINKS) && file.fileName.toString().endsWith(".java") &&
                        projectDir.relativize(file).none { it.toString() in ignoredDirectories }
                }.sorted().forEach { file ->
                    val text = Files.readString(file)
                    val parsed = parser.parse(text)
                    val unit = parsed.result.orElse(null)
                    if (parsed.isSuccessful && unit != null) {
                        sources += Source(file, text, unit)
                    } else {
                        skipped += "Unparsed Java source prevents safe world-generator signature migration: $file"
                    }
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java sources: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)
        // If a direct caller or method reference might target this old ABI, do not
        // change dispatch without attribution. Three-argument terrain helpers are unaffected.
        if (sources.any { source ->
                source.unit.findAll(MethodCallExpr::class.java).any { it.nameAsString == "generate" && it.arguments.size == 6 } ||
                    source.unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == "generate" }
            }) {
            return PassResult(name, emptyList(), skipped = listOf("Possible direct call or method reference to the old generate contract"))
        }
        val topLevelByPackage = sources.groupBy { it.pkg }.mapValues { (_, group) ->
            group.flatMap { source -> source.unit.types.map { it.nameAsString } }.toSet()
        }
        val changes = mutableListOf<Change>()
        for (source in sources) {
            val shadowed = topLevelByPackage.getValue(source.pkg) +
                source.unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }
            val rows = mutableListOf<Edit>()
            for (decl in source.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()) {
                if (decl.isInterface || decl.typeParameters.isNotEmpty() || decl.extendedTypes.isNotEmpty() ||
                    decl.implementedTypes.size != 1 || !boundType(decl.implementedTypes[0], generator, source.unit, shadowed)) continue
                val named = decl.getMethodsByName("generate")
                if (named.size != 1) continue
                val method = named.single()
                if (!method.isPublic || method.isStatic || !method.type.isVoidType ||
                    method.typeParameters.isNotEmpty() || method.parameters.size != 6 ||
                    method.parameters.any { it.isVarArgs } ||
                    !method.annotations.any { boundName(it.nameAsString, "java.lang.Override", source.unit, shadowed, implicit = true) }) continue
                val p = method.parameters
                val body = method.body.orElse(null) ?: continue
                if (!boundType(p[0].type, "java.util.Random", source.unit, shadowed) ||
                    (1..2).any { !p[it].type.isPrimitiveType || p[it].type.asPrimitiveType().type != PrimitiveType.Primitive.INT } ||
                    !boundType(p[3].type, "net.minecraft.world.World", source.unit, shadowed) ||
                    !boundType(p[4].type, provider, source.unit, shadowed) ||
                    !boundType(p[5].type, provider, source.unit, shadowed)) continue
                if (p[4].annotations.isNotEmpty() || p[4].type.annotations.isNotEmpty() ||
                    body.findAll(SimpleName::class.java).any { it.identifier == p[4].nameAsString }) {
                    skipped += "Used or annotated legacy generator parameter needs migration review: ${source.file}"
                    continue
                }
                val range = p[4].type.range.orElse(null) ?: continue
                val token = p[4].type.asClassOrInterfaceType().nameWithScope
                if (range.begin.line != range.end.line || range.end.column - range.begin.column + 1 != token.length) continue
                val lines = lineStarts(source.text)
                val offset = lines.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1) ?: continue
                // Lexical edit rather than AST pretty-print: comments, CRLF and untouched bytes stay exact.
                if (!source.text.startsWith(token, offset)) continue
                rows += Edit(offset, Change(source.file, range.begin.line,
                    "Migrate the unused fifth parameter of the Forge IWorldGenerator override",
                    token, target, Confidence.HIGH, "forge189-world-generator-signature"))
            }
            if (applyEdits && rows.isNotEmpty()) {
                try {
                    var next = source.text
                    for ((offset, change) in rows.sortedByDescending { it.offset }) {
                        next = next.replaceRange(offset, offset + change.before.length, change.after)
                    }
                    Files.writeString(source.file, next)
                } catch (failure: Exception) {
                    errors += "Could not update ${source.file}: ${failure.message}"
                    continue
                }
            }
            changes += rows.map { it.change }
        }
        return PassResult(name, changes, errors, skipped)
    }

    private fun boundType(type: Type, fq: String, unit: CompilationUnit, shadowed: Set<String>): Boolean {
        val node = type as? ClassOrInterfaceType ?: return false
        if (node.findAll(ClassOrInterfaceType::class.java).any {
                it.annotations.isNotEmpty() || it.typeArguments.isPresent
            }) return false
        return boundName(node.nameWithScope, fq, unit, shadowed)
    }

    private fun boundName(name: String, fq: String, unit: CompilationUnit, shadowed: Set<String>, implicit: Boolean = false): Boolean {
        if (name == fq) return fq.substringBefore('.') !in shadowed
        if (name != fq.substringAfterLast('.') || name in shadowed) return false
        val explicit = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == name }
        return when {
            explicit.isNotEmpty() -> explicit.size == 1 && explicit[0].nameAsString == fq
            implicit -> unit.imports.none { it.isAsterisk || it.isStatic && it.name.identifier == name }
            else -> false
        }
    }

    private fun lineStarts(text: String): List<Int> =
        listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()

    private companion object {
        const val generator = "net.minecraftforge.fml.common.IWorldGenerator"
        const val provider = "net.minecraft.world.chunk.IChunkProvider"
        const val target = "net.minecraft.world.gen.IChunkGenerator"
        val ignoredDirectories = setOf(".git", ".gradle", "build", "target")
    }
}

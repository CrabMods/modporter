package com.modporter.rules.legacy

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.Path

internal class Forge1710To189BlockMetadataPass : Pass {
    override val name = "Forge legacy block metadata state"
    override val order = 168

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val writes = linkedMapOf<Path, String>()
        Forge1710To189JavaLayout.javaFiles(project).forEach { file ->
            val source = Files.readString(file)
            if ("damageDropped" !in source && "getIcon" !in source) return@forEach
            val relative = project.relativize(file)
            val result = try {
                Forge1710To189BlockMetadata.rewrite(source)
            } catch (e: IllegalArgumentException) {
                errors += "$relative: ${e.message}"
                return@forEach
            }
            for (edit in result.edits) {
                changes += Change(relative, edit.line, "Preserve the legacy metadata nibble in block state",
                    edit.owner, edit.property, Confidence.HIGH, "forge1710-forge189-block-metadata")
            }
            if (result.source != source) writes[file] = result.source
        }
        if (apply && errors.isEmpty()) writes.forEach { (file, source) -> Files.writeString(file, source) }
        return PassResult(name, if (apply && errors.isNotEmpty()) emptyList() else changes, errors)
    }
}

/** Retain all sixteen stored values for direct vanilla blocks with checked metadata callbacks. */
internal object Forge1710To189BlockMetadata {
    private val blockBases = setOf("net.minecraft.block.Block", "net.minecraft.block.BlockContainer")
    private const val icon = "net.minecraft.util.IIcon"
    private const val state = "net.minecraft.block.state.IBlockState"
    private const val blockState = "net.minecraft.block.state.BlockState"
    private const val propertyInteger = "net.minecraft.block.properties.PropertyInteger"
    private val authoredStateMethods = setOf("createBlockState", "getStateFromMeta", "getMetaFromState")

    data class Edit(val line: Int, val owner: String, val property: String)
    data class Result(val source: String, val edits: List<Edit>)

    fun rewrite(source: String): Result {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val parsed = parser.parse(source)
        require(parsed.isSuccessful) { "Cannot parse Java 8 source: ${parsed.problems.joinToString()}" }
        val unit = parsed.result.orElseThrow()
        val imports = unit.imports.filterNot { it.isStatic || it.isAsterisk }.map { it.nameAsString }
        val localTypes = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
            unit.findAll(TypeParameter::class.java).map { it.nameAsString }
        fun exact(type: String, fq: String): Boolean {
            val simple = fq.substringAfterLast('.')
            return type == fq || (type == simple && fq in imports && simple !in localTypes &&
                imports.count { it.substringAfterLast('.') == simple } == 1)
        }

        fun legacyCallback(method: MethodDeclaration, arguments: Int): Boolean =
            method.isPublic && !method.isStatic && method.isAnnotationPresent("Override") &&
                method.parameters.size == arguments &&
                method.parameters.all { !it.isVarArgs && it.typeAsString == "int" }

        val blocks = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().mapNotNull { owner ->
            val base = owner.extendedTypes.singleOrNull()?.nameWithScope ?: return@mapNotNull null
            if (owner.isInterface || blockBases.none { exact(base, it) } ||
                owner.methods.any { it.nameAsString in authoredStateMethods }) return@mapNotNull null
            val drop = owner.getMethodsByName("damageDropped").singleOrNull()?.takeIf {
                legacyCallback(it, 1) && it.typeAsString == "int"
            }
            val iconReader = owner.getMethodsByName("getIcon").any { method ->
                if (!legacyCallback(method, 2) || !exact(method.typeAsString, icon)) return@any false
                val metadata = method.parameters[1].nameAsString
                method.findAll(NameExpr::class.java).any { it.nameAsString == metadata }
            }
            if (drop == null && !iconReader) return@mapNotNull null
            owner to drop
        }
        if (blocks.isEmpty()) return Result(source, emptyList())

        val edits = mutableListOf<Edit>()
        val occupied = Regex("[A-Za-z_$][A-Za-z0-9_$]*").findAll(source).map { it.value }.toMutableSet()
        LexicalPreservingPrinter.setup(unit)
        for ((owner, drop) in blocks) {
            val property = generateSequence(0) { it + 1 }
                .map { if (it == 0) "MODPORTER_LEGACY_METADATA" else "MODPORTER_LEGACY_METADATA_$it" }
                .first { occupied.add(it) }

            val field = parser.parseBodyDeclaration<FieldDeclaration>(
                "private static final $propertyInteger $property = $propertyInteger.create(\"legacy_metadata\", 0, 15);"
            )
            require(field.isSuccessful) { "Cannot parse the legacy metadata property" }
            owner.members.add(0, field.result.orElseThrow())
            val declarations = mutableListOf(
                """
                    @Override protected $blockState createBlockState() {
                        return new $blockState(this, $property);
                    }
                """.trimIndent(),
                """
                    @Override public $state getStateFromMeta(int metadata) {
                        return getDefaultState().withProperty($property, metadata & 15);
                    }
                """.trimIndent(),
                """
                    @Override public int getMetaFromState($state state) {
                        return state.getValue($property);
                    }
                """.trimIndent()
            )
            if (drop != null) {
                check(drop.annotations.single { it.name.identifier == "Override" }.remove())
                declarations += """
                    @Override public int damageDropped($state state) {
                        return damageDropped(getMetaFromState(state));
                    }
                """.trimIndent()
            }
            for (declaration in declarations) {
                val method = parser.parseBodyDeclaration<MethodDeclaration>(declaration)
                require(method.isSuccessful) { "Cannot parse a generated legacy block state method" }
                owner.members.add(method.result.orElseThrow())
            }
            edits += Edit(owner.begin.orElseThrow().line, owner.nameAsString, property)
        }
        val output = LexicalPreservingPrinter.print(unit)
        require(parser.parse(output).isSuccessful) { "Generated legacy block state did not reparse" }
        require(output != source && edits.all { "withProperty(${it.property}, metadata & 15)" in output }) {
            "Printed source did not retain the legacy block metadata state"
        }
        return Result(output, edits)
    }
}

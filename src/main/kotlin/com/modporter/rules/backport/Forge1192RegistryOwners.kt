package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Migrate only explicitly imported, unshadowed and reviewed built-in registry fields. */
internal object Forge1192RegistryOwners : Pass {
    override val name = "Forge 1.19.2 built-in registry owners"
    override val order = 31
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
                Confidence.HIGH, "forge1192-native-tag-key-owner")
        }
        if (targetImported == null) sourceImport.setName(target) else sourceImport.remove()
        return LexicalPreservingPrinter.print(unit) to changes
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val source = projectDir.resolve("src/main/java")
        if (!Files.isDirectory(source)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val changes = mutableListOf<Change>()
        val outputs = linkedMapOf<Path, String>()
        Files.walk(source).use { paths ->
            for (file in paths.filter { Files.isRegularFile(it, java.nio.file.LinkOption.NOFOLLOW_LINKS) && it.toString().endsWith(".java") }.sorted().toList()) {
                var before = file.readText()
                if (sourceKeys in before) {
                    val p = parser.parse(before)
                    if (!p.isSuccessful || p.result.isEmpty) {
                        return PassResult(name, emptyList(), errors = listOf("Cannot safely parse native tag keys in $file"))
                    }
                    adaptTagKeyOwners(p.result.get(), file)?.let { (updated, changesForTags) ->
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
                if (imported.size > 1 || oldAccesses.isEmpty() || oldAccesses.any { it.nameAsString !in supported } ||
                    simpleAccesses.isNotEmpty() && imported.size != 1) return fail()
                // The package-qualified spelling is verified only when no inherited or
                // imported declaration can shadow the leading package in expression syntax.
                if (qualifiedAccesses && (unit.imports.any { it.isStatic || it.nameAsString.substringAfterLast('.') == "net" } ||
                    unit.findAll(TypeDeclaration::class.java).any {
                        it !is ClassOrInterfaceDeclaration || it.extendedTypes.isNotEmpty() || it.implementedTypes.isNotEmpty()
                    } || unit.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent })) return fail()
                if (unit.imports.any { it.nameAsString.startsWith("$old.") || it.nameAsString.substringAfterLast('.') == newSimple && it.nameAsString != target }) return fail()
                val blocked = setOf(oldSimple, newSimple) + if (qualifiedAccesses) setOf("net") else emptySet()
                if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in blocked } ||
                    unit.findAll(VariableDeclarator::class.java).any { it.nameAsString in blocked } ||
                    unit.findAll(Parameter::class.java).any { it.nameAsString in blocked }) return fail()
                if (unit.findAll(NameExpr::class.java).count { it.nameAsString == oldSimple } != simpleAccesses.size) return fail()
                val targetImported = unit.imports.any { it.nameAsString == target && !it.isStatic && !it.isAsterisk }
                if (unit.findAll(ClassOrInterfaceType::class.java).any {
                    it.nameAsString == oldSimple || !targetImported && it.nameAsString == newSimple
                }) return fail()
                if (!targetImported && unit.findAll(NameExpr::class.java).any { it.nameAsString == newSimple }) return fail()
                LexicalPreservingPrinter.setup(unit)
                for (field in oldAccesses) {
                    val src = field.toString()
                    val scope = if (field.scope.toString() == old) {
                        parser.parseExpression<Expression>(target).result.orElseThrow()
                    } else NameExpr(newSimple)
                    field.setScope(scope)
                    field.setName(supported.getValue(field.nameAsString))
                    changes += Change(file, field.begin.map { it.line }.orElse(1),
                        "Retarget an actual 1.19.2 built-in registry field", src, field.toString(), Confidence.HIGH, "forge1192-registry-owner")
                }
                imported.singleOrNull()?.let { oldImport ->
                    if (targetImported || simpleAccesses.isEmpty()) oldImport.remove()
                    else oldImport.setName(target)
                }
                outputs[file] = LexicalPreservingPrinter.print(unit)
            }
        }
        if (write) outputs.forEach { (file, output) -> file.writeText(output) }
        return PassResult(name, changes)
    }
}

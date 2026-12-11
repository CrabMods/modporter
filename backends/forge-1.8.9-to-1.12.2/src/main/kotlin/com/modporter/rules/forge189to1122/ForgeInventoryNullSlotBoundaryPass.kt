package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** A default warning-as-refusal for an explicit legacy null clear, not compiler attribution or an EMPTY substitution. */
internal class ForgeInventoryNullSlotBoundaryPass : Pass {
    override val name = "Forge legacy nullable inventory slot write hold"
    override val order = 1
    override val registeredRuleIds = setOf(rule)
    override fun apply(projectDir: Path) = analyze(projectDir)

    override fun analyze(projectDir: Path): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val inputs = mutableListOf<Pair<Path, CompilationUnit>>()
        try {
            Files.walk(projectDir).use { entries ->
                entries.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) &&
                    it.fileName.toString().endsWith(".java") &&
                    projectDir.relativize(it).none { part -> part.toString() in ignored }
                }.sorted().forEach { file ->
                    val bytes = Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readNBytes(1_048_577) }
                    if (bytes.size > 1_048_576) return@forEach
                    val source = bytes.toString(Charsets.UTF_8)
                    if ('\uFFFD' in source || !source.contains(method) && owners.keys.none(source::contains)) return@forEach
                    val parsed = parser.parse(source)
                    if (parsed.isSuccessful) parsed.result.ifPresent { inputs += file to it }
                }
            }
        } catch (e: IOException) {
            return PassResult(name, emptyList(), errors = listOf("Could not inspect possible legacy inventory slot writes: ${e.javaClass.simpleName}"))
        }
        val shadows = inputs.flatMap { (_, unit) ->
            unit.types.mapNotNull { declared ->
                unit.packageDeclaration.orElse(null)?.nameAsString?.let { "$it.${declared.nameAsString}" }
            }
        }.toSet()
        val decisions = RuleExecution()
        for ((file, unit) in inputs) {
            val shadowNames = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
                unit.findAll(TypeParameter::class.java).map { it.nameAsString }
            val imported = unit.imports.filter { !it.isStatic && !it.isAsterisk }.map { it.nameAsString }.toSet()
            fun authority(spelling: String): String? {
                val short = spelling.substringAfterLast('.')
                val fq = owners[short] ?: return null
                if (spelling == fq && "net" in shadowNames) return null
                if (fq in shadows || short in shadowNames) return null
                return short.takeIf { spelling == fq || spelling == short && fq in imported }
            }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != method || call.arguments.size != 2) continue
                var second = call.arguments[1]
                while (second is EnclosedExpr) second = second.inner
                if (second !is NullLiteralExpr) continue
                val receiver = call.scope.orElse(null) ?: continue
                val throughPlayer = receiver is FieldAccessExpr && receiver.nameAsString == "inventory"
                val base = if (throughPlayer) (receiver as FieldAccessExpr).scope else receiver
                if (base !is NameExpr) continue
                val callable = call.findAncestor(CallableDeclaration::class.java).orElse(null) ?: continue
                val variables = callable.findAll(VariableDeclarator::class.java)
                    .filter { it.nameAsString == base.nameAsString }
                val params = callable.findAll(Parameter::class.java).filter { it.nameAsString == base.nameAsString }
                if (variables.size + params.size != 1) continue
                val declaration = variables.singleOrNull() ?: params.singleOrNull() ?: continue
                if (declaration.findAncestor(TypeDeclaration::class.java).orElse(null) !==
                    call.findAncestor(TypeDeclaration::class.java).orElse(null)) continue
                if (call.findAncestor(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).orElse(null)
                        ?.anonymousClassBody?.isPresent == true) continue
                if (declaration.findAncestor(CallableDeclaration::class.java).orElse(null) !== callable ||
                    !declaration.begin.isPresent || !call.begin.isPresent || !declaration.begin.get().isBefore(call.begin.get())) continue
                // A local must belong to a block that also encloses the call; sibling or loop-local names
                // provide no owner cue. A parameter must belong directly to this callable, not a lambda/catch.
                if (declaration is Parameter && declaration.parentNode.orElse(null) !== callable) continue
                if (declaration is VariableDeclarator) {
                    val explicitAllocation = declaration.initializer.orElse(null) as? com.github.javaparser.ast.expr.ObjectCreationExpr
                    if (explicitAllocation != null && (explicitAllocation.anonymousClassBody.isPresent ||
                            authority(explicitAllocation.type.asString()) == null)) continue
                    val statement = declaration.parentNode.orElse(null)?.parentNode?.orElse(null)
                    if (statement !is com.github.javaparser.ast.stmt.ExpressionStmt) continue
                    val block = statement.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt ?: continue
                    if (!block.isAncestorOf(call)) continue
                }
                val type = if (declaration is VariableDeclarator) declaration.type else (declaration as Parameter).type
                val owner = authority(type.asString()) ?: continue
                if ((owner == "EntityPlayer") != throughPlayer) continue
                decisions.match(rule, file, call.begin.get().line).refuse(
                    "Possible native inventory null clear: Forge 2318 stock inventory permits null; " +
                        "Forge 2859 stock storage rejects null before replacing a valid slot. " +
                        "Prove the actual receiver and empty-slot protocol; no automatic EMPTY substitution.")
            }
        }
        return decisions.recordIn(PassResult(name, emptyList()))
    }

    companion object {
        const val rule = "forge189-inventory-null-slot-write-hold"
        private const val method = "setInventorySlotContents"
        private val ignored = setOf(".git", ".gradle", "build", "out")
        private val owners = mapOf(
            "InventoryCrafting" to "net.minecraft.inventory.InventoryCrafting",
            "InventoryBasic" to "net.minecraft.inventory.InventoryBasic",
            "InventoryPlayer" to "net.minecraft.entity.player.InventoryPlayer",
            "EntityPlayer" to "net.minecraft.entity.player.EntityPlayer",
        )
    }
}

package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ThisExpr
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
    override val registeredRuleIds = setOf(rule, slotWriteRule, slotPresenceRule)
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
                    if ('\uFFFD' in source || listOf(method, slotWriteMethod, "getHasStack").none(source::contains) && owners.values.none { source.contains(it.substringBeforeLast('.')) && source.contains(it.substringAfterLast('.')) }) return@forEach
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
                val slot = call.nameAsString == slotWriteMethod && call.arguments.size == 1
                val inventory = call.nameAsString == method && call.arguments.size == 2
                if (!slot && !inventory) continue
                val argument = unwrap(call.arguments.last())
                val stockNullCast = argument is CastExpr && authority(argument.type.asString()) == "ItemStack" &&
                    unwrap(argument.expression) is NullLiteralExpr
                if (argument !is NullLiteralExpr && !stockNullCast) continue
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
                if (slot) {
                    if (throughPlayer || owner != "Slot") continue
                    decisions.match(slotWriteRule, file, call.begin.get().line).refuse(
                        "Possible native Slot.putStack(null): target stock storage can reject null before the slot callback. " +
                            "Prove the underlying inventory and override; no automatic EMPTY substitution.")
                    continue
                }
                if (owner == "Slot" || owner == "ItemStack" || (owner == "EntityPlayer") != throughPlayer) continue
                decisions.match(rule, file, call.begin.get().line).refuse(
                    "Possible native inventory null clear: Forge 2318 stock inventory permits null; " +
                        "Forge 2859 stock storage rejects null before replacing a valid slot. " +
                        "Prove the actual receiver and empty-slot protocol; no automatic EMPTY substitution.")
            }
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (type.extendedTypes.singleOrNull()?.asString()?.let(::authority) != "Slot") continue
                // Only warn on an explicit route from this override back to the built-in Slot
                // inventory member. A custom independent slot protocol is not ours to reinterpret.
                if (type.fields.any { f -> f.variables.any { it.nameAsString == "inventory" } }) continue
                val delegatedStack = type.methods.any { getter ->
                    getter.nameAsString == "getStack" && getter.parameters.isEmpty() && !getter.isStatic &&
                        getter.findAll(MethodCallExpr::class.java).any { call ->
                            val field = call.scope.orElse(null) as? FieldAccessExpr
                            val receiver = field?.scope as? ThisExpr
                            call.nameAsString == "getStackInSlot" && call.arguments.size == 1 &&
                                field?.nameAsString == "inventory" && receiver != null && !receiver.typeName.isPresent &&
                                call.findAncestor(CallableDeclaration::class.java).orElse(null) === getter &&
                                call.findAncestor(TypeDeclaration::class.java).orElse(null) === type
                        }
                }
                if (!delegatedStack) continue
                for (override in type.methods.filter {
                    it.nameAsString == "getHasStack" && it.parameters.isEmpty() && !it.isStatic &&
                        it.type.asString() == "boolean" && it.annotations.any { a ->
                            a.nameAsString in setOf("Override", "java.lang.Override")
                        }
                }) {
                    for (comparison in override.findAll(BinaryExpr::class.java)) {
                        if (comparison.operator !in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS) ||
                            comparison.findAncestor(CallableDeclaration::class.java).orElse(null) !== override ||
                            comparison.findAncestor(TypeDeclaration::class.java).orElse(null) !== type) continue
                        if (comparison.findAncestor(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java)
                                .orElse(null)?.anonymousClassBody?.isPresent == true) continue
                        val left = unwrap(comparison.left)
                        val right = unwrap(comparison.right)
                        val read = (when {
                            left is NullLiteralExpr -> right
                            right is NullLiteralExpr -> left
                            else -> null
                        }) as? MethodCallExpr ?: continue
                        if (read.nameAsString != "getStack" || read.arguments.isNotEmpty()) continue
                        val receiver = read.scope.orElse(null)
                        if (receiver != null && (receiver !is ThisExpr || receiver.typeName.isPresent)) continue
                        val line = comparison.begin.orElse(null)?.line ?: continue
                        decisions.match(slotPresenceRule, file, line).refuse(
                            "Slot.getHasStack override compares its virtual getStack result to Java null. " +
                                "Forge 2859 stock empty slots return EMPTY; prove the override and inventory sentinel " +
                                "before accepting. No stack read or dispatch has been changed.")
                    }
                }
            }
        }
        return decisions.recordIn(PassResult(name, emptyList()))
    }

    private fun unwrap(expr: com.github.javaparser.ast.expr.Expression): com.github.javaparser.ast.expr.Expression {
        var value = expr
        while (value is EnclosedExpr) value = value.inner
        return value
    }

    companion object {
        const val slotWriteRule = "forge189-slot-null-write-hold"
        const val slotPresenceRule = "forge189-slot-override-null-presence-hold"
        private const val slotWriteMethod = "putStack"
        const val rule = "forge189-inventory-null-slot-write-hold"
        private const val method = "setInventorySlotContents"
        private val ignored = setOf(".git", ".gradle", "build", "out")
        private val owners = mapOf(
            "Slot" to "net.minecraft.inventory.Slot",
            "ItemStack" to "net.minecraft.item.ItemStack",
            "InventoryCrafting" to "net.minecraft.inventory.InventoryCrafting",
            "InventoryBasic" to "net.minecraft.inventory.InventoryBasic",
            "InventoryPlayer" to "net.minecraft.entity.player.InventoryPlayer",
            "EntityPlayer" to "net.minecraft.entity.player.EntityPlayer",
        )
    }
}

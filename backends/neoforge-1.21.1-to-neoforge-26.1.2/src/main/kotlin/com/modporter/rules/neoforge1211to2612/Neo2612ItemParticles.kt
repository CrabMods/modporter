package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/**
 * 1.21.1 `new ItemParticleOption(type, ItemStack)` (ItemParticleOption 1.21.1:32-39): an empty stack throws
 * IllegalArgumentException("Empty stacks are not allowed"), otherwise the option keeps `stack.copy()` (item, count and
 * component patch). It is sent with ItemStack.STREAM_CODEC (item, count, patch) and drawn from that stack. 26.1.2 keeps an
 * ItemStackTemplate(item holder, count, component patch) (ItemParticleOption 26.1.2:32-35, ItemStackTemplate 19, 72-88):
 * ItemStackTemplate.fromNonEmptyStack takes exactly the stack's item, count and patch (ItemStack#getComponentsPatch marks
 * the stack copy-on-write, so later edits of the stack do not reach it, as with the 1.21.1 copy), and its STREAM_CODEC
 * carries item, count and patch. The generated LegacyItemParticles throws the 1.21.1 exception for an empty stack (the
 * template cannot be AIR). `new ItemStack(item[, count])` arguments become the template of that item and count directly,
 * so no stack is built (the empty case again throws as 1.21.1 did). Platform difference, noted per site: the persistent
 * map codec of the option (commands, saved particles) wrote item and components without the count in 1.21.1
 * (ItemStack.SINGLE_ITEM_CODEC first), and 26.1.2 ItemStackTemplate.CODEC writes the count when it is not 1, as for every
 * vanilla item particle.
 */
internal class Neo2612ItemParticles(private val helperPackage: String) {
    private val notes = mutableListOf<ReportNote>()
    private var used = false
    private val helper get() = "$helperPackage.LegacyItemParticles"

    fun notes(): List<ReportNote> = notes.toList()

    fun plan(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.arguments.size != 2) continue
            if (runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() != OPTION) continue
            val argument = creation.getArgument(1)
            val type = runCatching { argument.calculateResolvedType().describe() }.getOrNull()
                ?: runCatching { creation.resolve().getParam(1).type.describe() }.getOrNull()
            if (type == "net.minecraft.world.item.Item") continue
            require(creation.anonymousClassBody.isEmpty) { "1.21.1 ItemParticleOption subclass has no 26.1.2 template transport: $creation" }
            require(type == ITEM_STACK) { "1.21.1 ItemParticleOption argument is not a typed ItemStack: $creation" }
            used = true
            val owner = creation.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse("?")
            notes += ReportNote("Platform semantics", "$owner:${creation.range.map { it.begin.line }.orElse(0)} `$creation`: the item particle " +
                "keeps the stack's item, count and components as an ItemStackTemplate; its persistent codec writes the count, which the " +
                "1.21.1 codec dropped (network and drawing carry item, count and components in both)")
            val stackArgs = stackCreationArgs(argument)
            actions += {
                val wrapped = MethodCallExpr(StaticJavaParser.parseExpression(helper), "template")
                argument.replace(wrapped)
                if (stackArgs != null) {
                    wrapped.addArgument(stackArgs.first)
                    wrapped.addArgument(stackArgs.second ?: IntegerLiteralExpr("1"))
                } else {
                    wrapped.addArgument(argument)
                }
            }
        }
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            require(type.extendedTypes.none { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == OPTION }) {
                "1.21.1 ItemParticleOption subclass has no 26.1.2 template transport: ${type.nameAsString}"
            }
        }
    }

    /** `new ItemStack(itemLike[, count])` argument nodes moved directly so later contracts keep reaching their descendants. */
    private fun stackCreationArgs(argument: Expression): Pair<Expression, Expression?>? {
        val creation = argument as? ObjectCreationExpr ?: return null
        if (creation.anonymousClassBody.isPresent || creation.arguments.size !in 1..2) return null
        val constructor = runCatching { creation.resolve() }.getOrNull() ?: return null
        if (constructor.declaringType().qualifiedName != ITEM_STACK) return null
        val parameters = (0 until constructor.numberOfParams).map { constructor.getParam(it).type.describe() }
        if (parameters != listOf(ITEM_LIKE) && parameters != listOf(ITEM_LIKE, "int")) return null
        return creation.getArgument(0) to creation.arguments.getOrNull(1)
    }

    fun generated(project: Path): Map<Path, String> {
        if (!used) return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyItemParticles.java.template")) { "Missing LegacyItemParticles template" }
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", helperPackage)
        return mapOf(project.resolve("src/main/java/${helperPackage.replace('.', '/')}/LegacyItemParticles.java") to source)
    }

    private companion object {
        const val OPTION = "net.minecraft.core.particles.ItemParticleOption"
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        const val ITEM_LIKE = "net.minecraft.world.level.ItemLike"
    }
}

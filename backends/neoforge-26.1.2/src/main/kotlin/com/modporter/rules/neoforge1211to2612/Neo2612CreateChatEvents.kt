package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr

/** Preserve the action payload in Create's chat and checklist events on the 26.1.2 records. */
internal class Neo2612CreateChatEvents(private val enabled: Boolean) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)
        val expected = SITES[owner] ?: return emptyList()
        val actions = mutableListOf<() -> Unit>()
        for (event in unit.findAll(ObjectCreationExpr::class.java)) {
            if (event.type.nameAsString !in setOf("ClickEvent", "HoverEvent") || event.arguments.size != 2) continue
            val source = event.type.resolve().asReferenceType().qualifiedName
            if (source !in setOf(CLICK, HOVER)) continue
            val action = event.getArgument(0) as? FieldAccessExpr ?: error("Unexpected Create chat action: $event")
            val declaration = action.resolve()
            val actionOwner = when {
                declaration.isEnumConstant -> declaration.type.describe()
                declaration.isField && declaration.asField().isStatic -> declaration.asField().declaringType().qualifiedName
                else -> null
            }
            require(actionOwner == "$source.Action" &&
                action.scope.toString() in setOf("$source.Action", "${event.type.nameAsString}.Action")) {
                "Create chat action is no longer a static platform field: $event"
            }
            val target = when (source to action.nameAsString) {
                CLICK to "RUN_COMMAND" -> "$CLICK.RunCommand"
                HOVER to "SHOW_TEXT" -> "$HOVER.ShowText"
                HOVER to "SHOW_ITEM" -> "$HOVER.ShowItem"
                else -> throw IllegalArgumentException("Create chat action has no payload contract: $event")
            }
            val stackInfo = if (target == "$HOVER.ShowItem") {
                // The pinned private entry receives new stacks from the checklist's non-air requirement keys.
                val info = event.getArgument(1) as? ObjectCreationExpr
                require(owner == CHECKLIST && info != null &&
                    info.resolve().let { it.declaringType().qualifiedName == "$HOVER.ItemStackInfo" &&
                        it.numberOfParams == 1 && it.getParam(0).type.describe() == "net.minecraft.world.item.ItemStack" }) {
                    "Create's checklist hover no longer snapshots a required item stack: $event"
                }
                info
            } else null
            actions += {
                event.setType(target)
                event.arguments.removeFirst()
                if (stackInfo != null) {
                    val template = MethodCallExpr(StaticJavaParser.parseExpression("net.minecraft.world.item.ItemStackTemplate"), "fromNonEmptyStack")
                    template.addArgument(stackInfo.getArgument(0).clone())
                    event.setArgument(0, template)
                }
            }
        }
        require(actions.size == expected) { "Create chat event sites changed in $owner" }
        return actions
    }

    private companion object {
        const val CLICK = "net.minecraft.network.chat.ClickEvent"
        const val HOVER = "net.minecraft.network.chat.HoverEvent"
        const val CHECKLIST = "com.simibubi.create.content.schematics.cannon.MaterialChecklist"
        val SITES = mapOf(
            "com.simibubi.create.CreateClient" to 2,
            "com.simibubi.create.infrastructure.command.DumpRailwaysCommand" to 4,
            CHECKLIST to 1
        )
    }
}

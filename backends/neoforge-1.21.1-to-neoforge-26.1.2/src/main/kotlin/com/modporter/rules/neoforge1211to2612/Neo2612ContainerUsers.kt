package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration

/** Preserve the Player overload when 26.1.2 dispatches container lifecycle callbacks through ContainerUser. */
internal object Neo2612ContainerUsers {
    val names = listOf("startOpen", "stopOpen")
    private const val CONTAINER = "net.minecraft.world.Container"
    private const val PLAYER = "net.minecraft.world.entity.player.Player"
    private const val USER = "net.minecraft.world.entity.ContainerUser"

    fun plan(unit: CompilationUnit): List<Pair<Node, () -> Unit>> = buildList {
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString !in names || method.parameters.size != 1 || method.isStatic || !method.type.isVoidType || method.getParameter(0).isVarArgs) continue
            if (runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() != PLAYER) continue
            val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
            if (!method.isPublic && (!owner.isInterface || method.isPrivate)) continue
            if (owner.resolve().allAncestors.none { it.qualifiedName == CONTAINER }) continue
            require(owner.methods.none { other -> other.nameAsString == method.nameAsString && other.parameters.size == 1 &&
                runCatching { other.getParameter(0).type.resolve().describe() }.getOrNull() == USER }) {
                "Container lifecycle callback already has a ContainerUser overload: $method"
            }
            val override = method.annotations.firstOrNull { it.name.identifier == "Override" &&
                runCatching { it.resolve().qualifiedName }.getOrNull() == "java.lang.Override" }
            val kind = if (owner.isInterface) "default" else "public"
            add(method to {
                override?.remove()
                owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                    @Override $kind void ${method.nameAsString}($USER containerUser) {
                        if (containerUser instanceof $PLAYER) this.${method.nameAsString}(($PLAYER) containerUser);
                    }
                """.trimIndent()))
            })
        }
    }
}

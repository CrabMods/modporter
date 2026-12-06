package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import java.nio.file.Path

/** Curios 15 consumes slot definitions as data. The old Create message registered the global HEAD preset. */
internal class Neo2612CreateCuriosSlots(private val project: Path, private val enabled: Boolean) {
    private var used = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (owner.fullyQualifiedName.orElse("") != "com.simibubi.create.compat.curios.Curios") return emptyList()
        val listener = owner.getMethodsByName("onInterModEnqueue").single()
        require(listener.parameters.single().typeAsString == "InterModEnqueueEvent" &&
            listener.body.orElseThrow().statements.single().toString() ==
            "InterModComms.sendTo(\"curios\", SlotTypeMessage.REGISTER_TYPE, () -> SlotTypePreset.HEAD.getMessageBuilder().build());")
        val registration = owner.getMethodsByName("init").single().body.orElseThrow().statements.single {
            it.toString() == "modEventBus.addListener(Curios::onInterModEnqueue);"
        }
        used = true
        return listOf({
            check(registration.remove())
            check(listener.remove())
            unit.imports.removeIf { it.nameAsString in LEGACY_IMPORTS }
        })
    }

    fun generated(): Map<Path, String> = if (used) mapOf(
        project.resolve("src/main/resources/data/create/curios/slots/head.json") to """
            {
              "order": 40,
              "icon": "curios:slot/empty_head_slot"
            }
        """.trimIndent() + "\n"
    ) else emptyMap()

    private companion object {
        val LEGACY_IMPORTS = setOf(
            "net.neoforged.fml.InterModComms", "net.neoforged.fml.event.lifecycle.InterModEnqueueEvent",
            "top.theillusivec4.curios.api.SlotTypeMessage", "top.theillusivec4.curios.api.SlotTypePreset"
        )
    }
}

package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.*
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/**
 * Project mixin invokers of LivingEntity#spawnItemParticles(ItemStack, int). 1.21.1 bound them to the private method
 * (1.21.1 LivingEntity.java:3181-3193); 26.1.2 declares a public method of the same name and descriptor (26.1.2
 * LivingEntity.java:3585-3601) with another body: it skips an empty stack, draws the second offset from the entity's
 * random where 1.21.1 called Math.random(), and builds one particle option before the loop. Bound by name, an invoker
 * would silently run that body.
 *
 * The generated LegacyItemParticlesMixin adds the 1.21.1 body to LivingEntity under [METHOD] (same loop, arithmetic and
 * draw order; the 1.21.1 ItemParticleOption constructor's empty-stack refusal and copy at its evaluation point), and the
 * invoker is retargeted to it. sponge-mixin 0.17.4 locates invoker targets in its ACCESSOR pass
 * (MixinTargetContext#generateAccessors -> AccessorInfo#locate), after the MAIN pass merged every mixin's methods into the
 * target class (MixinApplicatorStandard.ApplicatorPass MAIN before ACCESSOR, each run over all mixins of the target), so
 * the invoker binds the merged replica. A shadow of, or an injector into, the 1.21.1 method fails closed: it would bind the
 * 26.1.2 body.
 */
internal class Neo2612ItemParticleInvokers(private val project: Path, private val mixins: Neo2612GeneratedMixins) {
    private val notes = linkedSetOf<ReportNote>()

    fun notes(): List<ReportNote> = notes.toList()

    fun plan(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val mixin = type.getAnnotationByName("Mixin").orElse(null) ?: continue
            if (runCatching { mixin.resolve().qualifiedName }.getOrNull()?.let { it == MIXIN } == false) continue
            if (LIVING_ENTITY !in targets(mixin)) continue
            for (method in type.methods) {
                val where = "${type.nameAsString}#${method.nameAsString}"
                for (annotation in method.annotations) {
                    val simple = annotation.nameAsString.substringAfterLast('.')
                    if (simple == "Shadow") require(method.nameAsString != NAME) {
                        "@Shadow $where binds the 26.1.2 public LivingEntity#$NAME, whose body differs from the private 1.21.1 one"
                    }
                    if (simple in setOf("Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant", "WrapOperation",
                            "WrapWithCondition", "ModifyExpressionValue", "ModifyReturnValue", "Overwrite")) {
                        require(strings(member(annotation, "method")).none { it.substringBefore('(') == NAME } && !(simple == "Overwrite" && method.nameAsString == NAME)) {
                            "@$simple $where hooks LivingEntity#$NAME, whose 26.1.2 public body differs from the private 1.21.1 one"
                        }
                    }
                }
                val invoker = method.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Invoker" } ?: continue
                val explicit = strings(member(invoker, "value")).singleOrNull()
                // Without a value, Mixin takes the target from the method name after a `call`/`invoke` prefix.
                val target = explicit ?: Regex("^(call|invoke)([A-Z].*)$").find(method.nameAsString)?.groupValues?.get(2)?.replaceFirstChar { it.lowercase() }
                if (target?.substringBefore('(') != NAME) continue
                require(target == NAME || target == "$NAME$DESCRIPTOR") { "@Invoker $where names LivingEntity#$NAME with another descriptor: $target" }
                val parameters = method.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() }
                require(!method.isStatic && method.type.isVoidType && parameters == listOf(ITEM_STACK, "int")) {
                    "@Invoker $where does not take LivingEntity#$NAME's (ItemStack, int) and return void"
                }
                mixins.register(project, Neo2612GeneratedMixins.Mixin("LegacyItemParticlesMixin", template(), LIVING_ENTITY,
                    "net/minecraft/world/entity/LivingEntity.java", LIVING_ENTITY_SHA256, family = "item particles"))
                notes += ReportNote("Mixin invoker retargeted", "$where: @Invoker of the private 1.21.1 LivingEntity#$NAME now invokes the " +
                    "generated 1.21.1 replica `$METHOD` (LegacyItemParticlesMixin); the 26.1.2 public method of that name has another body " +
                    "(empty-stack skip, entity random instead of Math.random(), LivingEntity.java:3585-3601)")
                actions += {
                    val literal = StringLiteralExpr(METHOD)
                    when (invoker) {
                        is SingleMemberAnnotationExpr -> invoker.setMemberValue(literal)
                        is NormalAnnotationExpr -> invoker.pairs.firstOrNull { it.nameAsString == "value" }?.setValue(literal) ?: invoker.addPair("value", literal)
                        else -> invoker.replace(SingleMemberAnnotationExpr(invoker.name.clone(), literal))
                    }
                }
            }
        }
    }

    private fun targets(mixin: AnnotationExpr): List<String> =
        values(member(mixin, "value")).mapNotNull { (it as? ClassExpr)?.type?.let { type -> runCatching { type.resolve().describe() }.getOrNull() } } +
            strings(member(mixin, "targets")).map { it.replace('/', '.').replace('$', '.') }

    private fun member(annotation: AnnotationExpr, name: String): Expression? = when (annotation) {
        is SingleMemberAnnotationExpr -> if (name == "value") annotation.memberValue else null
        is NormalAnnotationExpr -> annotation.pairs.firstOrNull { it.nameAsString == name }?.value
        else -> null
    }

    private fun values(expression: Expression?): List<Expression> = when (expression) {
        null -> emptyList()
        is ArrayInitializerExpr -> expression.values.toList()
        else -> listOf(expression)
    }

    private fun strings(expression: Expression?): List<String> = values(expression).mapNotNull { (it as? StringLiteralExpr)?.asString() }

    private fun template(): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyItemParticlesMixin.java.template")) {
        "Missing LegacyItemParticlesMixin template"
    }.bufferedReader().use { it.readText() }.replace("@METHOD@", METHOD)

    companion object {
        const val NAME = "spawnItemParticles"
        const val DESCRIPTOR = "(Lnet/minecraft/world/item/ItemStack;I)V"
        const val METHOD = "modporter\$spawnItemParticles1211"
        private const val MIXIN = "org.spongepowered.asm.mixin.Mixin"
        private const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        // minecraft-patched-26.1.2.126-sources.jar net/minecraft/world/entity/LivingEntity.java
        private const val LIVING_ENTITY_SHA256 = "5d7c1918f6471c88535d518b1406330f3f11be6a75678b83052ff5cd5c714357"
    }
}

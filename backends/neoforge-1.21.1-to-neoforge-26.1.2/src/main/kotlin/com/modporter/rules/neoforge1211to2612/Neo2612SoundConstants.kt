package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedFieldDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * 1.21.1 SoundEvents fields whose 26.1.2 representation is no longer a SoundEvent field.
 *
 * The animal ambient fields moved into the CLASSIC target sound-variant maps. Generated LegacySoundEvents accepts an
 * adult CLASSIC value only when its holder and SoundEvent are the current canonical entries for the exact 1.21.1
 * registry id, then caches the object once. Missing or registry-disagreed pre-initialization entries fail closed; after successful
 * initialization the cached final fields remain stable even if a map is later changed.
 *
 * GENERIC_EAT and ITEM_BREAK keep their registry ids and field names as Holder.Reference<SoundEvent> in the target.
 * Unwrap only reads of source fields declared as SoundEvent.
 */
internal class Neo2612SoundConstants(private val project: Path, units: List<CompilationUnit>, private val types: TypeSolver) {
    companion object {
        private const val SOUND_EVENTS = "net.minecraft.sounds.SoundEvents"
        private const val SOUND_EVENT = "net.minecraft.sounds.SoundEvent"
        private const val NOTES = "Sound constants"

        private data class Variant(val classicEntry: String, val holderPath: String, val id: String)
        private val variants = linkedMapOf(
            "CAT_AMBIENT" to Variant(
                "net.minecraft.sounds.SoundEvents.CAT_SOUNDS.get(net.minecraft.world.entity.animal.feline.CatSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().ambientSound()",
                "minecraft:entity.cat.ambient"
            ),
            "CAT_STRAY_AMBIENT" to Variant(
                "net.minecraft.sounds.SoundEvents.CAT_SOUNDS.get(net.minecraft.world.entity.animal.feline.CatSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().strayAmbientSound()",
                "minecraft:entity.cat.stray_ambient"
            ),
            "CAT_HISS" to Variant(
                "net.minecraft.sounds.SoundEvents.CAT_SOUNDS.get(net.minecraft.world.entity.animal.feline.CatSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().hissSound()",
                "minecraft:entity.cat.hiss"
            ),
            "CAT_HURT" to Variant(
                "net.minecraft.sounds.SoundEvents.CAT_SOUNDS.get(net.minecraft.world.entity.animal.feline.CatSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().hurtSound()",
                "minecraft:entity.cat.hurt"
            ),
            "CAT_DEATH" to Variant(
                "net.minecraft.sounds.SoundEvents.CAT_SOUNDS.get(net.minecraft.world.entity.animal.feline.CatSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().deathSound()",
                "minecraft:entity.cat.death"
            ),
            "CAT_EAT" to Variant(
                "net.minecraft.sounds.SoundEvents.CAT_SOUNDS.get(net.minecraft.world.entity.animal.feline.CatSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().eatSound()",
                "minecraft:entity.cat.eat"
            ),
            "CAT_BEG_FOR_FOOD" to Variant(
                "net.minecraft.sounds.SoundEvents.CAT_SOUNDS.get(net.minecraft.world.entity.animal.feline.CatSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().begForFoodSound()",
                "minecraft:entity.cat.beg_for_food"
            ),
            "CAT_PURR" to Variant(
                "net.minecraft.sounds.SoundEvents.CAT_SOUNDS.get(net.minecraft.world.entity.animal.feline.CatSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().purrSound()",
                "minecraft:entity.cat.purr"
            ),
            "CAT_PURREOW" to Variant(
                "net.minecraft.sounds.SoundEvents.CAT_SOUNDS.get(net.minecraft.world.entity.animal.feline.CatSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().purreowSound()",
                "minecraft:entity.cat.purreow"
            ),
            "WOLF_AMBIENT" to Variant(
                "net.minecraft.sounds.SoundEvents.WOLF_SOUNDS.get(net.minecraft.world.entity.animal.wolf.WolfSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().ambientSound()",
                "minecraft:entity.wolf.ambient"
            ),
            "WOLF_DEATH" to Variant(
                "net.minecraft.sounds.SoundEvents.WOLF_SOUNDS.get(net.minecraft.world.entity.animal.wolf.WolfSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().deathSound()",
                "minecraft:entity.wolf.death"
            ),
            "WOLF_GROWL" to Variant(
                "net.minecraft.sounds.SoundEvents.WOLF_SOUNDS.get(net.minecraft.world.entity.animal.wolf.WolfSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().growlSound()",
                "minecraft:entity.wolf.growl"
            ),
            "WOLF_HURT" to Variant(
                "net.minecraft.sounds.SoundEvents.WOLF_SOUNDS.get(net.minecraft.world.entity.animal.wolf.WolfSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().hurtSound()",
                "minecraft:entity.wolf.hurt"
            ),
            "WOLF_PANT" to Variant(
                "net.minecraft.sounds.SoundEvents.WOLF_SOUNDS.get(net.minecraft.world.entity.animal.wolf.WolfSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().pantSound()",
                "minecraft:entity.wolf.pant"
            ),
            "WOLF_WHINE" to Variant(
                "net.minecraft.sounds.SoundEvents.WOLF_SOUNDS.get(net.minecraft.world.entity.animal.wolf.WolfSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().whineSound()",
                "minecraft:entity.wolf.whine"
            ),
            "CHICKEN_AMBIENT" to Variant(
                "net.minecraft.sounds.SoundEvents.CHICKEN_SOUNDS.get(net.minecraft.world.entity.animal.chicken.ChickenSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().ambientSound()",
                "minecraft:entity.chicken.ambient"
            ),
            "CHICKEN_HURT" to Variant(
                "net.minecraft.sounds.SoundEvents.CHICKEN_SOUNDS.get(net.minecraft.world.entity.animal.chicken.ChickenSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().hurtSound()",
                "minecraft:entity.chicken.hurt"
            ),
            "CHICKEN_DEATH" to Variant(
                "net.minecraft.sounds.SoundEvents.CHICKEN_SOUNDS.get(net.minecraft.world.entity.animal.chicken.ChickenSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().deathSound()",
                "minecraft:entity.chicken.death"
            ),
            "PIG_AMBIENT" to Variant(
                "net.minecraft.sounds.SoundEvents.PIG_SOUNDS.get(net.minecraft.world.entity.animal.pig.PigSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().ambientSound()",
                "minecraft:entity.pig.ambient"
            ),
            "PIG_HURT" to Variant(
                "net.minecraft.sounds.SoundEvents.PIG_SOUNDS.get(net.minecraft.world.entity.animal.pig.PigSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().hurtSound()",
                "minecraft:entity.pig.hurt"
            ),
            "PIG_DEATH" to Variant(
                "net.minecraft.sounds.SoundEvents.PIG_SOUNDS.get(net.minecraft.world.entity.animal.pig.PigSoundVariants.SoundSet.CLASSIC)",
                ".adultSounds().deathSound()",
                "minecraft:entity.pig.death"
            ),
            "COW_AMBIENT" to Variant(
                "net.minecraft.sounds.SoundEvents.COW_SOUNDS.get(net.minecraft.world.entity.animal.cow.CowSoundVariants.SoundSet.CLASSIC)",
                ".ambientSound()",
                "minecraft:entity.cow.ambient"
            ),
            "COW_HURT" to Variant(
                "net.minecraft.sounds.SoundEvents.COW_SOUNDS.get(net.minecraft.world.entity.animal.cow.CowSoundVariants.SoundSet.CLASSIC)",
                ".hurtSound()",
                "minecraft:entity.cow.hurt"
            ),
            "COW_DEATH" to Variant(
                "net.minecraft.sounds.SoundEvents.COW_SOUNDS.get(net.minecraft.world.entity.animal.cow.CowSoundVariants.SoundSet.CLASSIC)",
                ".deathSound()",
                "minecraft:entity.cow.death"
            ),
            "COW_STEP" to Variant(
                "net.minecraft.sounds.SoundEvents.COW_SOUNDS.get(net.minecraft.world.entity.animal.cow.CowSoundVariants.SoundSet.CLASSIC)",
                ".stepSound()",
                "minecraft:entity.cow.step"
            )
        )
        private val holders = mapOf(
            "GENERIC_EAT" to "minecraft:entity.generic.eat",
            "ITEM_BREAK" to "minecraft:entity.item.break",
            "CHICKEN_STEP" to "minecraft:entity.chicken.step",
            "PIG_STEP" to "minecraft:entity.pig.step",
            "PIG_SADDLE" to "minecraft:entity.pig.saddle",
            "WOLF_STEP" to "minecraft:entity.wolf.step",
            "WOLF_ARMOR_BREAK" to "minecraft:item.wolf_armor.break",
            "SHIELD_BLOCK" to "minecraft:item.shield.block",
            "SHIELD_BREAK" to "minecraft:item.shield.break",
            "GENERIC_EXPLODE" to "minecraft:entity.generic.explode",
            "HONEY_DRINK" to "minecraft:item.honey_bottle.drink",
            "OMINOUS_BOTTLE_DISPOSE" to "minecraft:item.ominous_bottle.dispose",
            "HORSE_ARMOR" to "minecraft:entity.horse.armor",
            "HORSE_SADDLE" to "minecraft:entity.horse.saddle",
            "STRIDER_SADDLE" to "minecraft:entity.strider.saddle",
            "CAMEL_SADDLE" to "minecraft:entity.camel.saddle",
            "LLAMA_SWAG" to "minecraft:entity.llama.swag",
            "SOUL_ESCAPE" to "minecraft:particle.soul_escape",
            "UI_BUTTON_CLICK" to "minecraft:ui.button.click",
            "WIND_CHARGE_BURST" to "minecraft:entity.wind_charge.wind_burst",
            "BREEZE_WIND_CHARGE_BURST" to "minecraft:entity.breeze.wind_burst",
            "RAID_HORN" to "minecraft:event.raid.horn",
            "RESPAWN_ANCHOR_DEPLETE" to "minecraft:block.respawn_anchor.deplete"
        )

        private val directRenames = mapOf(
            "LEASH_KNOT_PLACE" to "LEAD_TIED",
            "LEASH_KNOT_BREAK" to "LEAD_BREAK",
            // 1.21.1 SoundEvents.PUFFER_FISH_AMBIENT was removed in 26.1.2; map to intentionally_empty.
            "PUFFER_FISH_AMBIENT" to "EMPTY"
        )

        /** Exact source field names used by the pass's textual prefilter. */
        val names: List<String> = (variants.keys + holders.keys + directRenames.keys).map { "$SOUND_EVENTS.$it" }
    }

    private val helperPackage by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.sounds" }
    private val helper get() = "$helperPackage.LegacySoundEvents"
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val failures = IdentityHashMap<CompilationUnit, String>()
    private val report = mutableListOf<ReportNote>()
    private var generated = false
    private val usedVariants = linkedSetOf<String>()

    init {
        for (unit in units) {
            val reportSize = report.size
            val generatedBefore = generated
            val variantsBefore = usedVariants.toSet()
            try {
                bind(unit)
            } catch (failure: RuntimeException) {
                while (report.size > reportSize) report.removeAt(report.lastIndex)
                generated = generatedBefore
                usedVariants.clear()
                usedVariants.addAll(variantsBefore)
                failures[unit] = failure.message ?: failure.toString()
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        failures[unit]?.let { throw IllegalArgumentException(it) }
        return actions[unit].orEmpty()
    }

    fun generated(): Map<Path, String> {
        if (!generated) return emptyMap()
        val emittedVariants = variants.entries.filter { it.key in usedVariants }
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacySoundEvents.java.template")) {
            "no template LegacySoundEvents"
        }.bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", helperPackage)
            .replace("@FIELDS@", emittedVariants.joinToString("\n\n") { (name, value) ->
                "    /** 1.21.1 ${value.id}; accepted only from the canonical 26.1.2 adult CLASSIC registry holder. */\n" +
                    "    public static final SoundEvent $name = requireCanonical(\"$name\", \"${value.id}\", " +
                    "requireClassicEntry(\"$name\", ${value.classicEntry})${value.holderPath});"
            })
        return mapOf(project.resolve("src/main/java/${helper.replace('.', '/')}.java") to source)
    }

    fun notes(): List<ReportNote> = report.toList() + if (!generated) emptyList() else listOf(ReportNote(
        "Classic sound identity",
        "Animal sound constants cache only adult CLASSIC holders/objects that are canonical for their exact legacy registry ids. " +
            "Missing entries and registry/map identity disagreement refuse at initialization; later map mutations do not change cached values. " +
            "The public API exposes current canonical identity, not an immutable bootstrap anchor: coordinated same-key registry/map replacement " +
            "before initialization follows that target canonical pair. SoundEvents.java source sha256 9b2d2d05c594e8525a4c7cc3d538e92de02f5055000f3eb25c83fc9de7059e26; " +
            "target 9480b80556b32eb7652f3a7ffac44a914ac51b0bf910304fc1692be0e5fcf4d7."
    ))

    private fun bind(unit: CompilationUnit) {
        val unitActions = actions.getOrPut(unit) { mutableListOf() }
        val rewrittenImports = java.util.Collections.newSetFromMap(IdentityHashMap<ImportDeclaration, Boolean>())
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (access.nameAsString !in variants && access.nameAsString !in holders && access.nameAsString !in directRenames) continue
            val field = resolvedSourceField(access) ?: continue
            requireTypeScope(access)
            bindAccess(unit, unitActions, access, field)
        }
        for (name in unit.findAll(NameExpr::class.java)) {
            if (name.nameAsString !in variants && name.nameAsString !in holders && name.nameAsString !in directRenames) continue
            val field = resolvedSourceField(name) ?: continue
            bindName(unit, unitActions, name, field, rewrittenImports)
        }
    }

    /** Exact owner, field declaration and source value type prevent methods/types and old Holder fields from being changed. */
    private fun resolvedSourceField(expression: Expression): ResolvedFieldDeclaration? {
        val resolved = runCatching {
            when (expression) {
                is FieldAccessExpr -> Neo2612Resolution.field(expression, types)
                is NameExpr -> expression.resolve()
                else -> null
            }
        }.getOrElse { failure ->
            throw IllegalArgumentException("Cannot prove the owner of a changed 1.21.1 sound field: $expression", failure)
        } ?: return null
        if (!resolved.isField) return null
        val field = resolved.asField()
        if (field.declaringType().qualifiedName != SOUND_EVENTS ||
            (field.name !in variants && field.name !in holders && field.name !in directRenames)) return null
        val sourceType = field.type
        // A source Holder field is already a holder contract. In particular, never append value() merely because its name matches.
        if (!sourceType.isReferenceType || sourceType.asReferenceType().qualifiedName != SOUND_EVENT) return null
        return field
    }

    /** A static field read through a value would evaluate that value; replacing its scope would drop the evaluation. */
    private fun requireTypeScope(access: FieldAccessExpr) {
        val scope = access.scope
        val context = JavaParserFactory.getContext(scope, types)
        val text = scope.toString()
        val typeScope = (scope is NameExpr || scope is FieldAccessExpr) &&
            !context.solveSymbol(text.substringBefore('.')).isSolved && context.solveType(text).isSolved
        require(typeScope && context.solveType(text).correspondingDeclaration.qualifiedName == SOUND_EVENTS) {
            "A changed 1.21.1 sound field is read through a value expression whose evaluation cannot be dropped: $access"
        }
    }

    private fun bindAccess(unit: CompilationUnit, unitActions: MutableList<() -> Unit>, access: FieldAccessExpr,
                           field: ResolvedFieldDeclaration) {
        if (field.name in directRenames) {
            val next = directRenames.getValue(field.name)
            note(unit, access, field.name, next, "renamed 26.1.2 SoundEvents constant")
            unitActions += { access.setName(next) }
            return
        }
        if (field.name in variants) {
            generated = true
            usedVariants.add(field.name)
            note(unit, access, field.name, variants.getValue(field.name).id, "canonical cached adult CLASSIC sound")
            val scopeComment = access.scope.comment.map { it.clone() }.orElse(null)
            unitActions += {
                val replacementScope = StaticJavaParser.parseExpression<Expression>(helper)
                scopeComment?.let(replacementScope::setComment)
                access.setScope(replacementScope)
            }
        } else {
            note(unit, access, field.name, holders.getValue(field.name), "SoundEvent value of the target holder")
            unitActions += { wrapValue(access) }
        }
    }

    private fun bindName(unit: CompilationUnit, unitActions: MutableList<() -> Unit>, name: NameExpr,
                         field: ResolvedFieldDeclaration, rewrittenImports: MutableSet<ImportDeclaration>) {
        if (field.name in directRenames) {
            val next = directRenames.getValue(field.name)
            val imported = unit.imports.firstOrNull { it.isStatic && !it.isAsterisk && it.nameAsString == "$SOUND_EVENTS.${field.name}" }
            if (imported != null) {
                if (rewrittenImports.add(imported)) unitActions += { imported.setName("$SOUND_EVENTS.$next") }
            }
            unitActions += { name.setName(next) }
            note(unit, name, field.name, next, "renamed 26.1.2 SoundEvents constant")
            return
        }
        if (field.name in variants) {
            generated = true
            usedVariants.add(field.name)
            val imported = unit.imports.firstOrNull { it.isStatic && !it.isAsterisk && it.nameAsString == "$SOUND_EVENTS.${field.name}" }
            if (imported != null) {
                if (rewrittenImports.add(imported)) unitActions += { imported.setName("$helper.${field.name}") }
            } else {
                unitActions += {
                    val replacement = FieldAccessExpr(StaticJavaParser.parseExpression(helper), field.name)
                    name.comment.ifPresent { replacement.setComment(it.clone()) }
                    name.replace(replacement)
                }
            }
            note(unit, name, field.name, variants.getValue(field.name).id, "canonical cached adult CLASSIC sound")
        } else {
            unitActions += { wrapValue(name) }
            note(unit, name, field.name, holders.getValue(field.name), "SoundEvent value of the target holder")
        }
    }

    private fun wrapValue(expression: Expression) {
        val receiver = expression.clone().also { it.removeComment() }
        val replacement = MethodCallExpr(receiver, "value")
        expression.comment.ifPresent { replacement.setComment(it.clone()) }
        check(expression.replace(replacement)) { "Changed sound field cannot be unwrapped: $expression" }
    }

    private fun note(unit: CompilationUnit, expression: Expression, field: String, id: String, target: String) {
        val file = unit.storage.map { storage ->
            runCatching { project.relativize(storage.path) }.getOrDefault(storage.path).toString().replace('\\', '/')
        }.orElse("<source>")
        val line = expression.begin.map { it.line }.orElse(0)
        report += ReportNote(NOTES, "$file:$line: 1.21.1 SoundEvents.$field ($id) is the 26.1.2 $target")
    }
}

package com.modporter.rules.forge189to1122

import com.github.javaparser.Position
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr

/** Plans native loader dependency + synchronous ABI assertion; never installs a runtime by itself. */
internal object Forge189LegacyRuntimeBootstrap {
    private const val modOwner = "net.minecraftforge.fml.common.Mod"
    private const val eventOwner = "net.minecraftforge.fml.common.event.FMLPreInitializationEvent"
    private const val runtimeId = "modporter_legacy_runtime_1122"
    private const val capability = "forge1122-legacy-world-difficulty/1"
    private const val apiOwner = "com.modporter.runtime.forge1122.legacy.LegacyRuntimeAbi"
    data class Edit(val offset: Int, val before: String, val after: String)

    fun plan(unit: CompilationUnit, source: String,
        profile: Forge189LegacyRuntimePin.Profile = Forge189LegacyRuntimePin.difficultyOnly): List<Edit>? {
        val runtimeDependency = "required-after:$runtimeId@[${profile.version}]"
        val cls = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (cls.isInterface || unit.imports.any { it.isStatic || it.isAsterisk }) return null
        val protectedNames = setOf("Mod", "EventHandler", "FMLPreInitializationEvent")
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in protectedNames } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in protectedNames }) return null
        val modImport = unit.imports.filter { it.name.identifier == "Mod" }.singleOrNull()
        if (modImport?.nameAsString != modOwner) return null
        val ann = cls.annotations.filter { it.nameAsString == "Mod" }.singleOrNull() as? NormalAnnotationExpr
            ?: return null
        if (ann.pairs.none { it.nameAsString == "modid" }) return null
        if (ann.pairs.map { it.nameAsString }.distinct().size != ann.pairs.size) return null
        if (ann.pairs.any { it.nameAsString == "useMetadata" }) return null
        val e = cls.methods.filter { matchesPreInit(unit, it) }.singleOrNull() ?: return null
        val eventBody = e.body.orElse(null) ?: return null
        val annRange = ann.range.orElse(null) ?: return null
        val bodyRange = eventBody.range.orElse(null) ?: return null
        val lineStarts = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(source).map { it.range.last + 1 }.toList()
        fun offset(p: Position) = lineStarts.getOrNull(p.line - 1)?.plus(p.column - 1)
            ?.takeIf { it in source.indices }
        val annEnd = offset(annRange.end) ?: return null
        val bodyStart = offset(bodyRange.begin) ?: return null
        if (source[annEnd] != ')' || source[bodyStart] != '{') return null
        val old = ann.pairs.singleOrNull { it.nameAsString == "dependencies" }
        val loader = if (old == null) {
            Edit(annEnd, "", ", dependencies = \"$runtimeDependency\"")
        } else {
            val literal = old.value as? StringLiteralExpr ?: return null
            val value = literal.asString()
            if (value.contains(runtimeId)) return null  // Already present or competing dependency, not a rewrite.
            if (value.any { it == '\n' || it == '\r' }) return null
            val range = literal.range.orElse(null) ?: return null
            val tokenEnd = offset(range.end) ?: return null
            if (source[tokenEnd] != '"') return null
            Edit(tokenEnd, "", (if (value.isEmpty() || value.endsWith(';')) "" else ";") + runtimeDependency)
        }
        if (source.contains("$apiOwner.requireWorldDifficulty")) return null
        val newline = if (source.contains("\r\n")) "\r\n" else if (source.contains("\r")) "\r" else "\n"
        val braceIndent = source.substring(lineStarts[bodyRange.begin.line - 1], bodyStart)
            .takeWhile { it == ' ' || it == '\t' }
        val worldCheck = "$apiOwner.requireWorldDifficulty(\"$capability\");"
        val rangedCheck = if (!profile.ranged) "" else "$newline$braceIndent\ttry { " +
            "$apiOwner.requireLegacyRangedTask(\"${Forge189LegacyRuntimePin.rangedAbi}\"); " +
            "} catch (java.lang.NoSuchMethodError modporterMissingRangedAbi) { " +
            "throw new java.lang.LinkageError(\"MODPORTER_ABI_MISMATCH: legacy ranged task capability is absent\", " +
            "modporterMissingRangedAbi); }"
        val meleeCheck = if (!profile.melee) "" else "$newline$braceIndent\ttry { " +
            "com.modporter.runtime.forge1122.legacy.LegacyMeleeRuntimeAbi.requireMeleeTask(\"${Forge189LegacyRuntimePin.meleeAbi}\"); " +
            "} catch (java.lang.LinkageError modporterMeleeLinkage) { " +
            "throw new java.lang.LinkageError(\"MODPORTER_ABI_MISMATCH: legacy melee task capability failed\", " +
            "modporterMeleeLinkage); }"
        val blockCheck = if (!profile.blockRead) "" else "$newline$braceIndent\ttry { " +
            "com.modporter.runtime.forge1122.legacy.LegacyWorldBlockState.requireBlockRead(\"${ForgeLegacyWorldBlockReadClosurePass.abi}\"); " +
            "} catch (java.lang.LinkageError modporterBlockReadLinkage) { " +
            "throw new java.lang.LinkageError(\"MODPORTER_ABI_MISMATCH: legacy world block read capability failed\", " +
            "modporterBlockReadLinkage); }"
        val rayCheck = if (!profile.ray) "" else "$newline$braceIndent\ttry { " +
            "com.modporter.runtime.forge1122.legacy.LegacyWorldRayTrace.requireRay(\"${ForgeLegacyWorldRayClosurePass.abi}\"); " +
            "} catch (java.lang.LinkageError modporterRayLinkage) { " +
            "throw new java.lang.LinkageError(\"MODPORTER_ABI_MISMATCH: legacy ray capability failed\", modporterRayLinkage); }"
        val nbtCheck = "$newline$braceIndent\ttry { " +
            "com.modporter.runtime.forge1122.legacy.LegacyNbtPredicate.requirePredicate(\"${ForgeTypedLegacyNbtRuntime.abi}\"); " +
            "} catch (java.lang.LinkageError modporterNbtLinkage) { " +
            "throw new java.lang.LinkageError(\"MODPORTER_ABI_MISMATCH: legacy NBT predicate capability failed\", modporterNbtLinkage); }"
        val hurtCheck = "$newline$braceIndent\ttry { " +
            "${ForgeTypedLegacyHurtRuntime.runtime}.requireHurtAmount(\"${ForgeTypedLegacyHurtRuntime.abi}\"); " +
            "} catch (java.lang.LinkageError modporterHurtLinkage) { " +
            "throw new java.lang.LinkageError(\"MODPORTER_ABI_MISMATCH: legacy hurt amount capability failed\", modporterHurtLinkage); }"
        val worldEventCheck = "$newline$braceIndent\ttry { " +
            "${ForgeTypedLegacyWorldEventRuntime.runtime}.requireWorldEventSlot(\"${ForgeTypedLegacyWorldEventRuntime.abi}\"); " +
            "} catch (java.lang.LinkageError modporterWorldEventLinkage) { " +
            "throw new java.lang.LinkageError(\"MODPORTER_ABI_MISMATCH: legacy world event slot capability failed\", modporterWorldEventLinkage); }"
        val entityEventCheck = "$newline$braceIndent\ttry { " +
            "${ForgeTypedLegacyEntityEventRuntime.runtime}.requireEntityEventSlots(\"${ForgeTypedLegacyEntityEventRuntime.abi}\"); " +
            "} catch (java.lang.LinkageError modporterEntityEventLinkage) { " +
            "throw new java.lang.LinkageError(\"MODPORTER_ABI_MISMATCH: legacy entity event slots capability failed\", modporterEntityEventLinkage); }"
        val playerEventCheck = "$newline$braceIndent	try { " +
            "${ForgeTypedLegacyPlayerEventRuntime.runtime}.requirePlayerEventSlot(\"${ForgeTypedLegacyPlayerEventRuntime.abi}\"); " +
            "} catch (java.lang.LinkageError modporterPlayerEventLinkage) { " +
            "throw new java.lang.LinkageError(\"MODPORTER_ABI_MISMATCH: legacy player event slot capability failed\", modporterPlayerEventLinkage); }"
        val playerCloneCheck = "$newline$braceIndent	try { " +
            "${ForgeTypedLegacyPlayerCloneRuntime.runtime}.requirePlayerCloneSlot(\"${ForgeTypedLegacyPlayerCloneRuntime.abi}\"); " +
            "} catch (java.lang.LinkageError modporterPlayerCloneLinkage) { " +
            "throw new java.lang.LinkageError(\"MODPORTER_ABI_MISMATCH: legacy player clone slot capability failed\", modporterPlayerCloneLinkage); }"
        val livingAttackCheck = "$newline$braceIndent	try { " +
            "${ForgeTypedLegacyLivingAttackRuntime.runtime}.requireLivingAttackSlots(\"${ForgeTypedLegacyLivingAttackRuntime.abi}\"); " +
            "} catch (java.lang.LinkageError modporterLivingAttackLinkage) { " +
            "throw new java.lang.LinkageError(\"MODPORTER_ABI_MISMATCH: legacy living attack slots capability failed\", modporterLivingAttackLinkage); }"
        val livingDropsCheck = "$newline$braceIndent	try { " +
            "${ForgeTypedLegacyLivingDropsRuntime.runtime}.requireLivingDropsSlot(\"${ForgeTypedLegacyLivingDropsRuntime.abi}\"); " +
            "} catch (java.lang.LinkageError modporterLivingDropsLinkage) { " +
            "throw new java.lang.LinkageError(\"MODPORTER_ABI_MISMATCH: legacy living drops slot capability failed\", modporterLivingDropsLinkage); }"
        val enchantmentLevelCheck = "$newline$braceIndent	try { " +
            "${ForgeTypedLegacyEnchantmentRuntime.runtime}.requireEnchantmentLevel(\"${ForgeTypedLegacyEnchantmentRuntime.abi}\"); " +
            "} catch (java.lang.LinkageError modporterEnchantmentLinkage) { " +
            "throw new java.lang.LinkageError(\"MODPORTER_ABI_MISMATCH: legacy enchantment level capability failed\", modporterEnchantmentLinkage); }"
        val stackTagsCheck = "$newline$braceIndent	try { " +
            "${ForgeTypedLegacyStackTagEqualityRuntime.runtime}.requireStackTagEquality(\"${ForgeTypedLegacyStackTagEqualityRuntime.abi}\"); " +
            "} catch (java.lang.LinkageError modporterStackTagsLinkage) { " +
            "throw new java.lang.LinkageError(\"MODPORTER_ABI_MISMATCH: legacy stack tag equality capability failed\", modporterStackTagsLinkage); }"
        val stackItemTagCheck = "$newline$braceIndent	try { " +
            "${ForgeTypedLegacyStackItemTagRuntime.runtime}.requireStackItemTagComparison(\"${ForgeTypedLegacyStackItemTagRuntime.abi}\"); " +
            "} catch (java.lang.LinkageError modporterStackItemTagLinkage) { " +
            "throw new java.lang.LinkageError(\"MODPORTER_ABI_MISMATCH: legacy stack item/tag comparison failed\", modporterStackItemTagLinkage); }"
        val nativeEventCheck = "$newline$braceIndent\ttry { " +
            "${ForgeNativeEventSlots.runtime}.requireNativeEventSlots(\"${ForgeNativeEventSlots.token}\"); " +
            "} catch (java.lang.LinkageError modporterEventSlotLinkage) { " +
            "throw new java.lang.LinkageError(\"MODPORTER_ABI_MISMATCH: required native event fields unavailable\", modporterEventSlotLinkage); }"
        val nativeStackCheck = "$newline$braceIndent\ttry { " +
            "${ForgeNativeEventSlots.stackRuntime}.requireStackItemTagComparison(\"${ForgeNativeEventSlots.stackToken}\"); " +
            "} catch (java.lang.LinkageError modporterStackSlotLinkage) { " +
            "throw new java.lang.LinkageError(\"MODPORTER_ABI_MISMATCH: required native event and stack fields unavailable\", modporterStackSlotLinkage); }"
        val checks = when {
            profile == Forge189LegacyRuntimePin.nativeEventStackSlots -> nativeStackCheck
            profile == Forge189LegacyRuntimePin.nativeEventSlots -> nativeEventCheck
            profile.stackItemTagComparison -> stackItemTagCheck
            profile.stackTagEquality -> stackTagsCheck
            profile.enchantmentLevel -> enchantmentLevelCheck
            profile.livingDrops -> livingDropsCheck
            profile.livingAttack -> livingAttackCheck
            profile.playerClone -> playerCloneCheck
            profile.playerEvent -> playerEventCheck
            profile.entityEvent -> entityEventCheck
            profile.worldEvent -> worldEventCheck
            profile.nbt -> nbtCheck
            profile.hurt -> hurtCheck
            else -> "$worldCheck$rangedCheck$meleeCheck$blockCheck$rayCheck"
        }
        val check = Edit(bodyStart + 1, "", "$newline$braceIndent\t$checks$newline$braceIndent")
        return listOf(loader, check)
    }

    private fun matchesPreInit(unit: CompilationUnit, method: MethodDeclaration): Boolean {
        val formal = method.parameters.singleOrNull() ?: return false
        if (!method.isPublic || method.isStatic || !method.type.isVoidType ||
            method.typeParameters.isNotEmpty() || method.thrownExceptions.isNotEmpty() ||
            !method.body.isPresent) return false
        if (method.annotations.none { it.nameAsString == "Mod.EventHandler" } &&
            !(method.isAnnotationPresent("EventHandler") &&
                unit.imports.filter { it.name.identifier == "EventHandler" }.singleOrNull()?.nameAsString == "$modOwner.EventHandler"))
            return false
        return Forge189TypedCallbackScope.bindsNativeFormal(unit, method, NameExpr(formal.nameAsString), eventOwner)
    }
}

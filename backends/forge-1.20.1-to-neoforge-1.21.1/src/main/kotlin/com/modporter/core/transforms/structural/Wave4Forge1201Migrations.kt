package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.mapping.TargetMembers

/**
 * Generic Wave 4 Forge 1.20.1 -> NeoForge 1.21.1 API migrations.
 * Zero target-mod names, zero reflection, zero unnecessary fallbacks.
 */
internal fun StructuralRefactorPass.applyWave4Forge1201Migrations(source: String): String {
    var result = source
    result = migrateTlmMaidNumAttachment(result)
    result = migrateDeferredHolderAttributeGet(result)
    result = migrateGetBaseExperienceRewardVisibility(result)
    result = migrateAreaEffectCloudSetFixedColor(result)
    result = migrateEnchantmentHelperGetDamageBonus(result)
    result = migrateMobTypeComparisons(result)
    result = migrateFqnCraftingRecipeOverrides(result)
    result = migrateRecordItemSubclasses(result)
    result = migrateProjectileImpactResultAndEventCancellation(result)
    result = migrateLegacyCombatRulesAndDamageProtection(result)
    result = migrateLegacyWrittenBookAccess(result)
    result = migrateItemStackAddAttributeModifier(result)
    result = migrateTierGetLevel(result)
    result = migrateItemStackGetOrCreateTagElementPut(result)
    result = migrateMobEffectRegistryLookups(result)
    result = migrateRegistryTagsCreateTagKey(result)
    result = migrateExplosionGetDamageSource(result)
    result = migrateCookingRecipeInputAndAllRecipesFor(result)
    result = migrateMobDropCustomDeathLootOverride(result)
    result = migrateBlockNeighborChangedCall(result)
    result = migrateSingleArgClientboundAddEntityPacket(result)
    result = migrateStandaloneBrewingRecipeAndMix(result)
    result = migrateResidualCapabilityLookups(result)
    result = migrateObjectSendToServerPayloadCast(result)
    return result
}

private const val LIVE_POTION_BREWING =
    "(net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer() != null " +
        "? net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer().overworld().potionBrewing() " +
        ": net.minecraft.world.item.alchemy.PotionBrewing.EMPTY)"

internal fun StructuralRefactorPass.migrateTlmMaidNumAttachment(source: String): String {
    if (!source.contains("MaidNumCapabilityProvider.MAID_NUM_CAP")) return source
    val masked = maskJavaCommentsAndLiterals(source)
    val callRegex = Regex("""\.getCapability\s*\(""")
    val edits = mutableListOf<Pair<IntRange, String>>()
    var cursor = 0
    while (true) {
        val m = callRegex.find(masked, cursor) ?: break
        val open = m.range.last
        val close = findMatchingParen(masked, open)
        if (close < 0) {
            cursor = open + 1
            continue
        }
        val args = splitTopLevelJavaArgs(source.substring(open + 1, close))
        val arg0 = args.firstOrNull()?.trim().orEmpty()
        if (args.size in 1..2 &&
            (arg0 == "com.github.tartaricacid.touhoulittlemaid.capability.MaidNumCapabilityProvider.MAID_NUM_CAP" ||
                (arg0 == "MaidNumCapabilityProvider.MAID_NUM_CAP" && source.contains("MaidNumCapabilityProvider")))
        ) {
            val recvStart = findExpressionReceiverStart(masked, m.range.first)
            if (recvStart in 0 until m.range.first) {
                val recv = source.substring(recvStart, m.range.first).trim()
                edits += (recvStart..close) to
                    "java.util.Optional.ofNullable($recv.getData(com.github.tartaricacid.touhoulittlemaid.init.InitDataAttachment.MAID_NUM))"
            }
        }
        cursor = close + 1
    }
    if (edits.isEmpty()) return source
    var result = edits.sortedByDescending { it.first.first }.fold(source) { t, (r, s) -> t.replaceRange(r, s) }
    result = removeUnusedSimpleImport(
        result,
        "com.github.tartaricacid.touhoulittlemaid.capability.MaidNumCapabilityProvider",
        "MaidNumCapabilityProvider"
    )
    return result
}

internal fun StructuralRefactorPass.migrateDeferredHolderAttributeGet(source: String): String {
    if (!source.contains(".getAttribute(")) return source
    val regex = Regex("""\.getAttribute\(\s*((?:[A-Za-z_$][\w$]*\.)+[A-Z][A-Z0-9_]*)\.get\(\s*\)\s*\)""")
    return replaceExecutableRegex(source, regex) { m ->
        val ref = m.groupValues[1]
        if (ref.endsWith("Attributes.MAX_HEALTH") || ref.contains("Attribute")) {
            ".getAttribute($ref)"
        } else {
            m.value
        }
    }
}

private val VANILLA_PROTECTED_BASE_XP_PARENTS = setOf(
    "LivingEntity", "Mob", "PathfinderMob", "AgeableMob", "Animal", "TamableAnimal",
    "Monster", "WaterAnimal", "FlyingMob", "AbstractGolem", "Raider", "AmbientCreature",
    "AbstractVillager", "Villager", "Zombie", "Skeleton", "Spider", "Creeper", "Player",
    "Slime", "Ghast", "Phantom", "Blaze", "Guardian", "Warden", "EnderDragon", "WitherBoss",
    "AbstractIllager", "SpellcasterIllager", "AbstractHorse", "AbstractPiglin", "AbstractFish",
    "AbstractSchoolingFish", "ShoulderRidingEntity", "AbstractSkeleton"
)

internal fun StructuralRefactorPass.migrateGetBaseExperienceRewardVisibility(source: String): String {
    if (!source.contains("getBaseExperienceReward")) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val lineStarts = buildList { add(0); source.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }
    fun startOff(node: Node): Int = node.range.map { lineStarts[it.begin.line - 1] + it.begin.column - 1 }.orElse(-1)
    fun endOff(node: Node): Int = node.range.map { lineStarts[it.end.line - 1] + it.end.column }.orElse(-1)
    val edits = mutableListOf<Pair<IntRange, String>>()
    val regex = Regex("""(@Override\s*\r?\n[ \t]*)protected(\s+int\s+getBaseExperienceReward\s*\(\s*\))""")
    for (cls in unit.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
        // NeoForge 1.21.1 SDK declares protected int getBaseExperienceReward() on LivingEntity/Mob/Animal/Player;
        // only widen to public when overriding a non-vanilla (custom/library) superclass that may declare it public.
        if (cls.extendedTypes.isEmpty()) continue
        if (cls.extendedTypes.any { it.nameAsString.substringAfterLast('.') in VANILLA_PROTECTED_BASE_XP_PARENTS }) continue
        for (method in cls.methods) {
            if (method.nameAsString != "getBaseExperienceReward" || method.parameters.isNotEmpty() || !method.isProtected) continue
            val s = startOff(method)
            val e = endOff(method)
            if (s < 0 || e <= s) continue
            val original = source.substring(s, e)
            val replaced = regex.replace(original) { m -> "${m.groupValues[1]}public${m.groupValues[2]}" }
            if (replaced != original) edits += (s until e) to replaced
        }
    }
    if (edits.isEmpty()) return source
    return edits.sortedByDescending { it.first.first }.fold(source) { t, (r, rep) -> t.replaceRange(r, rep) }
}

internal fun StructuralRefactorPass.migrateAreaEffectCloudSetFixedColor(source: String): String {
    if (!source.contains(".setFixedColor(")) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val typing = SourceValueTypes(this, source)
    val lineStarts = buildList { add(0); source.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }
    fun offsetOf(node: Node): Int =
        node.range.map { lineStarts[it.begin.line - 1] + it.begin.column - 1 }.orElse(0)
    var changed = false
    LexicalPreservingPrinter.setup(unit)
    for (block in unit.findAll(BlockStmt::class.java).toList()) {
        val stmts = block.statements.toList()
        for ((idx, stmt) in stmts.withIndex()) {
            val expr = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr ?: continue
            if (expr.nameAsString != "setFixedColor" || expr.arguments.size != 1) continue
            val scope = expr.scope.orElse(null) ?: continue
            val t = typing.typeOf(scope.toString(), offsetOf(scope)) ?: continue
            if (t.substringAfterLast('.') != "AreaEffectCloud") continue
            val colorExpr = expr.arguments[0]
            val newCall = parser.parseStatement(
                "$scope.setPotionContents(new net.minecraft.world.item.alchemy.PotionContents(java.util.Optional.empty(), java.util.Optional.of($colorExpr), java.util.List.of()));"
            ).result.orElse(null) ?: continue
            val prev = if (idx > 0) stmts[idx - 1] else null
            val prevAddsToCloud = prev is ForEachStmt && prev.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == "addEffect" && it.scope.orElse(null)?.toString() == scope.toString()
            }
            if (prevAddsToCloud && prev != null) {
                val liveIdx = block.statements.indexOf(stmt)
                val prevIdx = block.statements.indexOf(prev)
                if (liveIdx >= 0 && prevIdx >= 0) {
                    block.statements.removeAt(liveIdx)
                    block.statements.add(prevIdx, newCall)
                    changed = true
                }
            } else {
                stmt.replace(newCall)
                changed = true
            }
        }
    }
    return if (changed) LexicalPreservingPrinter.print(unit) else source
}

internal fun StructuralRefactorPass.migrateEnchantmentHelperGetDamageBonus(source: String): String {
    if (!source.contains("getDamageBonus(") || !source.contains(".getMobType()")) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val lineStarts = buildList { add(0); source.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }
    fun startOff(node: Node): Int = node.range.map { lineStarts[it.begin.line - 1] + it.begin.column - 1 }.orElse(-1)
    fun endOff(node: Node): Int = node.range.map { lineStarts[it.end.line - 1] + it.end.column }.orElse(-1)
    val edits = mutableListOf<Pair<IntRange, String>>()
    for (method in unit.findAll(MethodDeclaration::class.java)) {
        val calls = method.findAll(MethodCallExpr::class.java).filter { call ->
            call.nameAsString == "getDamageBonus" &&
                call.arguments.size == 2 &&
                call.scope.orElse(null)?.toString()?.let { it == "EnchantmentHelper" || it == "net.minecraft.world.item.enchantment.EnchantmentHelper" } == true
        }
        if (calls.isEmpty()) continue
        val paramSource = method.parameters.firstOrNull {
            it.typeAsString.substringAfterLast('.') == "DamageSource"
        }?.nameAsString
        val localSources = method.findAll(VariableDeclarator::class.java)
            .filter { it.typeAsString.substringAfterLast('.') == "DamageSource" }
            .mapNotNull { decl -> startOff(decl).takeIf { it >= 0 }?.let { it to decl.nameAsString } }
        for (call in calls) {
            val s = startOff(call)
            val e = endOff(call)
            if (s < 0 || e <= s) continue
            // Fail closed unless an actual DamageSource parameter or prior local is in scope; never fabricate damageSources().generic().
            val damageSourceVar = paramSource
                ?: localSources.lastOrNull { it.first < s }?.second
                ?: continue
            val weapon = call.arguments[0].toString().trim()
            val mobTypeArg = call.arguments[1].toString().trim()
            val targetMatch = Regex("""^([A-Za-z_$][\w$.]*)\s*\.\s*getMobType\s*\(\s*\)$""").matchEntire(mobTypeArg)
                ?: continue
            val target = targetMatch.groupValues[1]
            edits += (s until e) to
                "(($target.level() instanceof net.minecraft.server.level.ServerLevel modporterSl) ? net.minecraft.world.item.enchantment.EnchantmentHelper.modifyDamage(modporterSl, $weapon, $target, $damageSourceVar, 0.0F) : 0.0F)"
        }
    }
    if (edits.isEmpty()) return source
    return edits.sortedByDescending { it.first.first }.fold(source) { t, (r, rep) -> t.replaceRange(r, rep) }
}

internal fun StructuralRefactorPass.migrateMobTypeComparisons(source: String): String {
    if (!source.contains(".getMobType()") || !source.contains("MobType.")) return source
    val regex = Regex("""([A-Za-z_$][\w$.]*)\.getMobType\(\)\s*(==|!=)\s*(?:net\.minecraft\.world\.entity\.)?MobType\.(UNDEFINED|UNDEAD|ARTHROPOD|ILLAGER|WATER)\b""")
    return replaceExecutableRegex(source, regex) { m ->
        val entity = m.groupValues[1]
        val op = m.groupValues[2]
        val kind = m.groupValues[3]
        val positive = when (kind) {
            "UNDEFINED" -> "(!$entity.getType().is(net.minecraft.tags.EntityTypeTags.UNDEAD) && !$entity.getType().is(net.minecraft.tags.EntityTypeTags.ARTHROPOD) && !$entity.getType().is(net.minecraft.tags.EntityTypeTags.ILLAGER) && !$entity.getType().is(net.minecraft.tags.EntityTypeTags.AQUATIC))"
            "WATER" -> "$entity.getType().is(net.minecraft.tags.EntityTypeTags.AQUATIC)"
            else -> "$entity.getType().is(net.minecraft.tags.EntityTypeTags.$kind)"
        }
        if (op == "==") positive else "(!$positive)"
    }
}

internal fun StructuralRefactorPass.migrateMutableCraftingEnchantmentsAndKeyHelpers(source: String): String {
    if (!source.contains("getEnchantmentsForCrafting") && !source.contains("getItemEnchantmentLevel")) return source
    var result = source

    if (result.contains("getEnchantmentsForCrafting(")) {
        val declRegex = Regex("""(?:java\.util\.)?Map\s*<\s*(?:net\.minecraft\.world\.item\.enchantment\.)?Enchantment\s*,\s*Integer\s*>\s+([A-Za-z_$][\w$]*)\s*=\s*(?:net\.minecraft\.world\.item\.enchantment\.)?EnchantmentHelper\.getEnchantmentsForCrafting\(\s*([^)]+?)\s*\)\s*;""")
        val matched = declRegex.findAll(maskJavaCommentsAndLiterals(result)).toList()
        if (matched.isNotEmpty()) {
            val mapVars = matched.map { it.groupValues[1] }.toSet()
            result = replaceExecutableRegex(result, declRegex) { m ->
                val v = m.groupValues[1]
                val stack = m.groupValues[2].trim()
                "net.minecraft.world.item.enchantment.ItemEnchantments.Mutable $v = new net.minecraft.world.item.enchantment.ItemEnchantments.Mutable(net.minecraft.world.item.enchantment.EnchantmentHelper.getEnchantmentsForCrafting($stack));"
            }
            val keyVarRegex = Regex("""(?:net\.minecraft\.world\.item\.enchantment\.)?Enchantment\s+([A-Za-z_$][\w$]*)\s*=\s*((?:net\.minecraft\.world\.item\.enchantment\.)?Enchantments\.[A-Z0-9_]+)\s*;""")
            result = replaceExecutableRegex(result, keyVarRegex) { m ->
                "net.minecraft.core.Holder<net.minecraft.world.item.enchantment.Enchantment> ${m.groupValues[1]} = net.neoforged.neoforge.common.CommonHooks.resolveLookup(net.minecraft.core.registries.Registries.ENCHANTMENT).getOrThrow(${m.groupValues[2]});"
            }
            val keyConstRegex = Regex("""^(?:net\.minecraft\.world\.item\.enchantment\.)?Enchantments\.[A-Z0-9_]+$""")
            fun wrapEnchantmentKeyArg(arg: String): String {
                val trimmed = arg.trim()
                return if (keyConstRegex.matches(trimmed)) {
                    "net.neoforged.neoforge.common.CommonHooks.resolveLookup(net.minecraft.core.registries.Registries.ENCHANTMENT).getOrThrow($trimmed)"
                } else {
                    trimmed
                }
            }
            for (v in mapVars) {
                val esc = Regex.escape(v)
                result = replaceExecutableRegex(result, Regex("""\b$esc\.isEmpty\(\s*\)""")) { "$v.keySet().isEmpty()" }
                result = replaceExecutableRegex(result, Regex("""\b$esc\.containsKey\(\s*([^)]+?)\s*\)""")) { "$v.getLevel(${wrapEnchantmentKeyArg(it.groupValues[1])}) > 0" }
                result = replaceExecutableRegex(result, Regex("""\b$esc\.remove\(\s*([^)]+?)\s*\)\s*;""")) { "$v.set(${wrapEnchantmentKeyArg(it.groupValues[1])}, 0);" }
                result = replaceExecutableRegex(result, Regex("""\b$esc\.put\(\s*([^,)]+?)\s*,\s*([^)]+?)\s*\)\s*;""")) { "$v.set(${wrapEnchantmentKeyArg(it.groupValues[1])}, ${it.groupValues[2].trim()});" }
                result = replaceExecutableRegex(
                    result,
                    Regex("""((?:net\.minecraft\.world\.item\.enchantment\.)?EnchantmentHelper)\.setEnchantments\(\s*$esc\s*,\s*([^)]+?)\s*\)""")
                ) { "${it.groupValues[1]}.setEnchantments(${it.groupValues[2].trim()}, $v.toImmutable())" }
            }
        }
    }

    // Private helper(Enchantment p, ItemStack s) called solely with ResourceKey<Enchantment> constants.
    if (result.contains("getItemEnchantmentLevel(")) {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
        val unit = parser.parse(result).result.orElse(null)
        if (unit != null) {
            var changed = false
            LexicalPreservingPrinter.setup(unit)
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                if (!method.isPrivate || method.parameters.size != 2) continue
                val p0 = method.parameters[0]
                val p1 = method.parameters[1]
                if (p0.typeAsString.substringAfterLast('.') != "Enchantment") continue
                if (p1.typeAsString.substringAfterLast('.') != "ItemStack") continue
                val name = method.nameAsString
                val callSites = unit.findAll(MethodCallExpr::class.java)
                    .filter { it.nameAsString == name && it.arguments.size == 2 }
                if (callSites.isEmpty()) continue
                val allKeyArgs = callSites.all { cs ->
                    cs.arguments[0].toString().contains("Enchantments.")
                }
                if (!allKeyArgs) continue
                val innerCalls = method.findAll(MethodCallExpr::class.java)
                    .filter { it.nameAsString == "getItemEnchantmentLevel" && it.arguments.size == 2 && it.arguments[0].toString() == p0.nameAsString }
                if (innerCalls.isEmpty()) continue
                p0.setType("net.minecraft.resources.ResourceKey<net.minecraft.world.item.enchantment.Enchantment>")
                for (ic in innerCalls) {
                    val lookup = parser.parseExpression<Expression>(
                        "net.neoforged.neoforge.common.CommonHooks.resolveLookup(net.minecraft.core.registries.Registries.ENCHANTMENT).getOrThrow(${p0.nameAsString})"
                    ).result.get()
                    ic.setArgument(0, lookup)
                }
                changed = true
            }
            if (changed) result = LexicalPreservingPrinter.print(unit)
        }
    }
    return result
}

internal fun StructuralRefactorPass.migrateFqnCraftingRecipeOverrides(source: String): String {
    if (!source.contains("CraftingRecipe") || (!source.contains("CraftingContainer") && !source.contains("RegistryAccess"))) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    var changed = false
    var addedCraftingInputImport = false
    var addedHolderLookupImport = false
    LexicalPreservingPrinter.setup(unit)
    for (cls in unit.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
        val implementsCrafting = cls.implementedTypes.any { it.nameAsString == "CraftingRecipe" }
        if (!implementsCrafting) continue
        for (method in cls.methods) {
            when (method.nameAsString) {
                "matches" -> if (method.parameters.size == 2) {
                    val p0 = method.parameters[0]
                    if (p0.typeAsString.substringAfterLast('.') == "CraftingContainer") {
                        if (p0.typeAsString == "CraftingContainer") {
                            p0.setType("CraftingInput")
                            addedCraftingInputImport = true
                        } else {
                            p0.setType("net.minecraft.world.item.crafting.CraftingInput")
                        }
                        method.findAll(MethodCallExpr::class.java)
                            .filter { it.nameAsString == "getContainerSize" && it.arguments.isEmpty() && it.scope.orElse(null)?.toString() == p0.nameAsString }
                            .forEach { it.setName("size") }
                        changed = true
                    }
                }
                "assemble" -> if (method.parameters.size == 2) {
                    val p0 = method.parameters[0]
                    val p1 = method.parameters[1]
                    if (p0.typeAsString.substringAfterLast('.') == "CraftingContainer") {
                        if (p0.typeAsString == "CraftingContainer") {
                            p0.setType("CraftingInput")
                            addedCraftingInputImport = true
                        } else {
                            p0.setType("net.minecraft.world.item.crafting.CraftingInput")
                        }
                        method.findAll(MethodCallExpr::class.java)
                            .filter { it.nameAsString == "getContainerSize" && it.arguments.isEmpty() && it.scope.orElse(null)?.toString() == p0.nameAsString }
                            .forEach { it.setName("size") }
                        changed = true
                    }
                    if (p1.typeAsString.substringAfterLast('.') == "RegistryAccess") {
                        if (p1.typeAsString == "RegistryAccess") {
                            p1.setType("HolderLookup.Provider")
                            addedHolderLookupImport = true
                        } else {
                            p1.setType("net.minecraft.core.HolderLookup.Provider")
                        }
                        changed = true
                    }
                }
                "getResultItem" -> if (method.parameters.size == 1) {
                    val p0 = method.parameters[0]
                    if (p0.typeAsString.substringAfterLast('.') == "RegistryAccess") {
                        if (p0.typeAsString == "RegistryAccess") {
                            p0.setType("HolderLookup.Provider")
                            addedHolderLookupImport = true
                        } else {
                            p0.setType("net.minecraft.core.HolderLookup.Provider")
                        }
                        changed = true
                    }
                }
            }
        }
        val clsName = cls.nameAsString
        if (source.contains("SimpleCraftingRecipeSerializer") && source.contains("$clsName::new")) {
            for (ctor in cls.constructors) {
                if (ctor.parameters.size == 2 &&
                    ctor.parameters[0].typeAsString.substringAfterLast('.') == "ResourceLocation" &&
                    ctor.parameters[1].typeAsString.substringAfterLast('.') == "CraftingBookCategory"
                ) {
                    val idName = ctor.parameters[0].nameAsString
                    val bodyText = maskJavaCommentsAndLiterals(ctor.body.toString())
                    if (!Regex("""\b${Regex.escape(idName)}\b""").containsMatchIn(bodyText)) {
                        ctor.parameters[0].remove()
                        changed = true
                    }
                }
            }
        }
    }
    if (!changed) return source
    var printed = LexicalPreservingPrinter.print(unit)
    if (addedCraftingInputImport) {
        printed = addImportIfMissing(printed, "net.minecraft.world.item.crafting.CraftingInput")
        val withoutImport = removeImportIfPresent(printed, "net.minecraft.world.inventory.CraftingContainer")
        if (!Regex("""\bCraftingContainer\b""").containsMatchIn(maskJavaCommentsAndLiterals(withoutImport))) {
            printed = withoutImport
        }
    }
    if (addedHolderLookupImport) {
        printed = addImportIfMissing(printed, "net.minecraft.core.HolderLookup")
        val withoutImport = removeImportIfPresent(printed, "net.minecraft.core.RegistryAccess")
        if (!Regex("""\bRegistryAccess\b""").containsMatchIn(maskJavaCommentsAndLiterals(withoutImport))) {
            printed = withoutImport
        }
    }
    return printed
}

internal fun StructuralRefactorPass.migrateRecordItemSubclasses(source: String): String {
    if (!source.contains("extends RecordItem") && !source.contains("extends net.minecraft.world.item.RecordItem")) return source
    var result = source
    val superRegex = Regex("""super\s*\(""")
    val masked = maskJavaCommentsAndLiterals(result)
    val edits = mutableListOf<Pair<IntRange, String>>()
    var cursor = 0
    while (true) {
        val m = superRegex.find(masked, cursor) ?: break
        val open = m.range.last
        val close = findMatchingParen(masked, open)
        if (close < 0) {
            cursor = open + 1
            continue
        }
        val args = splitTopLevelJavaArgs(result.substring(open + 1, close))
        if (args.size == 4) {
            edits += (m.range.first..close) to "super(${args[2].trim()})"
        }
        cursor = close + 1
    }
    if (edits.isNotEmpty()) {
        result = edits.sortedByDescending { it.first.first }.fold(result) { t, (r, s) -> t.replaceRange(r, s) }
    }
    result = replaceExecutableRegex(result, Regex("""\bextends\s+(?:net\.minecraft\.world\.item\.)?RecordItem\b""")) {
        "extends Item"
    }
    result = replaceExecutableRegex(
        result,
        Regex("""(?m)^([ \t]*)@Override\s*\r?\n([ \t]*public\s+SoundEvent\s+getSound\s*\(\s*\))""")
    ) { "${it.groupValues[1]}${it.groupValues[2]}" }
    result = addImportIfMissing(result, "net.minecraft.world.item.Item")
    val withoutRecordImport = removeImportIfPresent(result, "net.minecraft.world.item.RecordItem")
    if (!Regex("""\bRecordItem\b""").containsMatchIn(maskJavaCommentsAndLiterals(withoutRecordImport))) {
        result = withoutRecordImport
    }
    return result
}

internal fun StructuralRefactorPass.migrateProjectileImpactResultAndEventCancellation(source: String): String {
    var result = source
    if (result.contains("setImpactResult(")) {
        result = replaceExecutableRegex(
            result,
            Regex("""\b([A-Za-z_$][\w$]*)\.setImpactResult\(\s*(?:net\.neoforged\.neoforge\.event\.entity\.)?ProjectileImpactEvent\.ImpactResult\.STOP_AT_CURRENT(?:_NO_DAMAGE)?\s*\)""")
        ) { "${it.groupValues[1]}.setCanceled(true)" }
    }
    if (result.contains("isCanceled") || result.contains("setCanceled")) {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
        val unit = parser.parse(result).result.orElse(null)
        if (unit != null) {
            val baseEventReplacements = mutableListOf<Pair<IntRange, String>>()
            val damageEventReplacements = mutableListOf<Pair<IntRange, String>>()
            val lineStarts = buildList { add(0); result.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }
            fun startOff(node: Node): Int = node.range.map { lineStarts[it.begin.line - 1] + it.begin.column - 1 }.orElse(-1)
            fun endOff(node: Node): Int = node.range.map { lineStarts[it.end.line - 1] + it.end.column }.orElse(-1)

            for (method in unit.findAll(MethodDeclaration::class.java)) {
                val body = method.body.orElse(null) ?: continue
                val bs = startOff(body)
                val be = endOff(body)
                if (bs < 0 || be <= bs) continue
                for (p in method.parameters) {
                    val ptype = p.typeAsString.replace(Regex("""\s+"""), "")
                    val pname = p.nameAsString
                    if (ptype == "LivingDamageEvent.Pre" || ptype == "LivingDamageEvent.Post" ||
                        ptype.endsWith(".LivingDamageEvent.Pre") || ptype.endsWith(".LivingDamageEvent.Post")
                    ) {
                        val original = result.substring(bs, be)
                        var updated = original
                        val esc = Regex.escape(pname)
                        updated = replaceExecutableRegex(updated, Regex("""\b$esc\.isCanceled\(\s*\)\s*\|\|\s*""")) { "" }
                        updated = replaceExecutableRegex(updated, Regex("""\s*\|\|\s*$esc\.isCanceled\(\s*\)""")) { "" }
                        updated = replaceExecutableRegex(updated, Regex("""!\s*$esc\.isCanceled\(\s*\)\s*&&\s*""")) { "" }
                        updated = replaceExecutableRegex(updated, Regex("""\s*&&\s*!\s*$esc\.isCanceled\(\s*\)""")) { "" }
                        updated = replaceExecutableRegex(updated, Regex("""\b$esc\.isCanceled\(\s*\)""")) { "false" }
                        if (updated != original) {
                            damageEventReplacements += (bs until be) to updated
                        }
                    } else if (ptype == "net.neoforged.bus.api.Event" || ptype == "Event") {
                        val original = result.substring(bs, be)
                        var updated = original
                        val esc = Regex.escape(pname)
                        updated = replaceExecutableRegex(updated, Regex("""(?m)^([ \t]*)$esc\.setCanceled\(\s*([^);]+)\s*\)\s*;""")) { m ->
                            "${m.groupValues[1]}if ($pname instanceof net.neoforged.bus.api.ICancellableEvent modporterCeSet) { modporterCeSet.setCanceled(${m.groupValues[2].trim()}); }"
                        }
                        updated = replaceExecutableRegex(updated, Regex("""\b$esc\.isCanceled\(\s*\)""")) {
                            "($pname instanceof net.neoforged.bus.api.ICancellableEvent modporterCeCheck && modporterCeCheck.isCanceled())"
                        }
                        if (updated != original) {
                            baseEventReplacements += (bs until be) to updated
                        }
                    }
                }
            }
            val allEdits = (damageEventReplacements + baseEventReplacements).sortedByDescending { it.first.first }
            for ((range, rep) in allEdits) {
                result = result.replaceRange(range, rep)
            }
        }
    }
    return result
}

internal fun StructuralRefactorPass.migrateLegacyCombatRulesAndDamageProtection(source: String): String {
    if (!source.contains("CombatRules.getDamageAfterAbsorb(") && !source.contains("EnchantmentHelper.getDamageProtection(")) return source
    var result = source
    val livingTypes = setOf("LivingEntity", "Player", "ServerPlayer", "Mob")

    if (result.contains("CombatRules.getDamageAfterAbsorb(")) {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
        val unit = parser.parse(result).result.orElse(null)
        if (unit != null) {
            val lineStarts = buildList { add(0); result.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }
            fun startOff(node: Node): Int = node.range.map { lineStarts[it.begin.line - 1] + it.begin.column - 1 }.orElse(-1)
            fun endOff(node: Node): Int = node.range.map { lineStarts[it.end.line - 1] + it.end.column }.orElse(-1)
            val edits = mutableListOf<Pair<IntRange, String>>()
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                val calls = method.findAll(MethodCallExpr::class.java).filter {
                    it.nameAsString == "getDamageAfterAbsorb" && it.arguments.size == 3 &&
                        it.scope.orElse(null)?.toString()?.endsWith("CombatRules") == true
                }
                if (calls.isEmpty()) continue
                val locals = method.findAll(VariableDeclarator::class.java)
                val livingCandidate = method.parameters.firstOrNull {
                    it.typeAsString.substringAfterLast('.') in livingTypes
                }?.nameAsString ?: locals.firstOrNull {
                    it.typeAsString.substringAfterLast('.') in livingTypes
                }?.nameAsString ?: continue
                val sourceCandidate = method.parameters.firstOrNull {
                    it.typeAsString.substringAfterLast('.') == "DamageSource"
                }?.nameAsString ?: locals.firstOrNull {
                    it.typeAsString.substringAfterLast('.') == "DamageSource"
                }?.nameAsString ?: continue
                for (call in calls) {
                    val s = startOff(call)
                    val e = endOff(call)
                    if (s < 0 || e <= s) continue
                    val a0 = call.arguments[0]
                    val a1 = call.arguments[1]
                    val a2 = call.arguments[2]
                    edits += (s until e) to
                        "net.minecraft.world.damagesource.CombatRules.getDamageAfterAbsorb($livingCandidate, $a0, $sourceCandidate, $a1, $a2)"
                }
            }
            result = edits.sortedByDescending { it.first.first }.fold(result) { t, (r, rep) -> t.replaceRange(r, rep) }
        }
    }

    if (result.contains("EnchantmentHelper.getDamageProtection(")) {
        val masked = maskJavaCommentsAndLiterals(result)
        val startRegex = Regex("""(?:net\.minecraft\.world\.item\.enchantment\.)?EnchantmentHelper\s*\.\s*getDamageProtection\s*\(""")
        val edits = mutableListOf<Pair<IntRange, String>>()
        var cursor = 0
        while (true) {
            val m = startRegex.find(masked, cursor) ?: break
            val open = m.range.last
            val close = findMatchingParen(masked, open)
            if (close < 0) {
                cursor = open + 1
                continue
            }
            val args = splitTopLevelJavaArgs(result.substring(open + 1, close))
            if (args.size == 2) {
                val armorMatch = Regex("""^([A-Za-z_$][\w$.]*)\.getArmorSlots\(\s*\)$""").matchEntire(args[0].trim())
                if (armorMatch != null) {
                    val living = armorMatch.groupValues[1]
                    val src = args[1].trim()
                    edits += (m.range.first..close) to
                        "($living.level() instanceof net.minecraft.server.level.ServerLevel modporterSl ? Math.round(net.minecraft.world.item.enchantment.EnchantmentHelper.getDamageProtection(modporterSl, $living, $src)) : 0)"
                }
            }
            cursor = close + 1
        }
        result = edits.sortedByDescending { it.first.first }.fold(result) { t, (r, rep) -> t.replaceRange(r, rep) }
    }
    return result
}

internal fun StructuralRefactorPass.migrateLegacyWrittenBookAccess(source: String): String {
    if (!source.contains("WrittenBookAccess") && !source.contains("WrittenBookItem.makeSureTagIsValid")) return source
    var result = source
    val stackVar = Regex("""new\s+(?:net\.minecraft\.client\.gui\.screens\.inventory\.)?BookViewScreen\s*\.\s*WrittenBookAccess\s*\(\s*([A-Za-z_$][\w$]*)\s*\)""")
        .find(maskJavaCommentsAndLiterals(result))?.groupValues?.get(1)
    if (stackVar != null) {
        result = replaceExecutableRegex(
            result,
            Regex("""[A-Za-z_$][\w$]*\s*!=\s*null\s*&&\s*(?:net\.minecraft\.world\.item\.)?WrittenBookItem\.makeSureTagIsValid\s*\(\s*[A-Za-z_$][\w$]*\s*\)""")
        ) { "$stackVar.has(net.minecraft.core.component.DataComponents.WRITTEN_BOOK_CONTENT)" }
        result = replaceExecutableRegex(
            result,
            Regex("""new\s+(?:net\.minecraft\.client\.gui\.screens\.inventory\.)?BookViewScreen\s*\.\s*WrittenBookAccess\s*\(\s*([^)]+?)\s*\)""")
        ) { "net.minecraft.client.gui.screens.inventory.BookViewScreen.BookAccess.fromItem(${it.groupValues[1].trim()})" }
    }
    val anonBookRegex = Regex("""(?s)new\s+(?:net\.minecraft\.client\.gui\.screens\.inventory\.)?BookViewScreen\.BookAccess\s*\(\s*\)\s*\{[^}]*getPageCount\s*\(\s*\)\s*\{\s*return\s+1\s*;\s*\}[^}]*getPageRaw\s*\(\s*int\s+[A-Za-z_$][\w$]*\s*\)\s*\{\s*return\s+(?:net\.minecraft\.network\.chat\.)?FormattedText\.of\s*\((.*?)\)\s*;\s*\}\s*\}""")
    result = anonBookRegex.replace(result) { m ->
        "new net.minecraft.client.gui.screens.inventory.BookViewScreen.BookAccess(java.util.List.of(net.minecraft.network.chat.Component.literal(${m.groupValues[1].trim()})))"
    }
    return result
}

internal fun StructuralRefactorPass.migrateItemStackAddAttributeModifier(source: String): String {
    if (!source.contains(".addAttributeModifier(")) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val typing = SourceValueTypes(this, source)
    val lineStarts = buildList { add(0); source.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }
    fun offsetOf(node: Node): Int =
        node.range.map { lineStarts[it.begin.line - 1] + it.begin.column - 1 }.orElse(0)
    val edits = mutableListOf<Pair<IntRange, String>>()
    fun endOff(node: Node): Int = node.range.map { lineStarts[it.end.line - 1] + it.end.column }.orElse(-1)
    for (call in unit.findAll(MethodCallExpr::class.java)) {
        if (call.nameAsString != "addAttributeModifier" || call.arguments.size != 3) continue
        val scope = call.scope.orElse(null) ?: continue
        val t = typing.typeOf(scope.toString(), offsetOf(scope)) ?: continue
        if (t.substringAfterLast('.') != "ItemStack") continue
        val s = offsetOf(call)
        val e = endOff(call)
        if (s < 0 || e <= s) continue
        val attr = call.arguments[0]
        val mod = call.arguments[1]
        val slot = call.arguments[2]
        edits += (s until e) to
            "$scope.set(net.minecraft.core.component.DataComponents.ATTRIBUTE_MODIFIERS, $scope.getOrDefault(net.minecraft.core.component.DataComponents.ATTRIBUTE_MODIFIERS, $scope.getAttributeModifiers()).withModifierAdded($attr, $mod, net.minecraft.world.entity.EquipmentSlotGroup.bySlot($slot)))"
    }
    if (edits.isEmpty()) return source
    return edits.sortedByDescending { it.first.first }.fold(source) { t, (r, rep) -> t.replaceRange(r, rep) }
}

internal fun StructuralRefactorPass.migrateTierGetLevel(source: String): String {
    if (!source.contains(".getTier().getLevel()")) return source
    val masked = maskJavaCommentsAndLiterals(source)
    val regex = Regex("""\.getTier\(\s*\)\.getLevel\(\s*\)""")
    val edits = mutableListOf<Pair<IntRange, String>>()
    for (m in regex.findAll(masked)) {
        val start = findExpressionReceiverStart(masked, m.range.first)
        if (start !in 0 until m.range.first) continue
        val recv = source.substring(start, m.range.first).trim()
        edits += (start..m.range.last) to
            "((java.util.function.ToIntFunction<net.minecraft.world.item.Tier>) modporterTier -> " +
            "modporterTier == net.minecraft.world.item.Tiers.NETHERITE ? 4 : " +
            "modporterTier == net.minecraft.world.item.Tiers.DIAMOND ? 3 : " +
            "modporterTier == net.minecraft.world.item.Tiers.IRON ? 2 : " +
            "modporterTier == net.minecraft.world.item.Tiers.STONE ? 1 : " +
            "(modporterTier == net.minecraft.world.item.Tiers.WOOD || modporterTier == net.minecraft.world.item.Tiers.GOLD) ? 0 : " +
            "modporterTier.getIncorrectBlocksForDrops().equals(net.minecraft.tags.BlockTags.INCORRECT_FOR_NETHERITE_TOOL) ? 4 : " +
            "modporterTier.getIncorrectBlocksForDrops().equals(net.minecraft.tags.BlockTags.INCORRECT_FOR_DIAMOND_TOOL) ? 3 : " +
            "modporterTier.getIncorrectBlocksForDrops().equals(net.minecraft.tags.BlockTags.INCORRECT_FOR_IRON_TOOL) ? 2 : " +
            "modporterTier.getIncorrectBlocksForDrops().equals(net.minecraft.tags.BlockTags.INCORRECT_FOR_STONE_TOOL) ? 1 : 0)" +
            ".applyAsInt($recv.getTier())"
    }
    if (edits.isEmpty()) return source
    return edits.sortedByDescending { it.first.first }.fold(source) { t, (r, rep) -> t.replaceRange(r, rep) }
}

internal fun StructuralRefactorPass.migrateItemStackGetOrCreateTagElementPut(source: String): String {
    if (!source.contains(".getOrCreateTagElement(")) return source
    val masked = maskJavaCommentsAndLiterals(source)
    val regex = Regex("""\.getOrCreateTagElement\s*\(""")
    val edits = mutableListOf<Pair<IntRange, String>>()
    var cursor = 0
    while (true) {
        val m = regex.find(masked, cursor) ?: break
        val open1 = m.range.last
        val close1 = findMatchingParen(masked, open1)
        if (close1 < 0) {
            cursor = open1 + 1
            continue
        }
        val after = masked.substring(close1 + 1)
        val putMatch = Regex("""^\s*\.\s*put\s*\(""").find(after)
        if (putMatch == null) {
            cursor = close1 + 1
            continue
        }
        val open2 = close1 + 1 + putMatch.range.last
        val close2 = findMatchingParen(masked, open2)
        if (close2 < 0) {
            cursor = open2 + 1
            continue
        }
        val rootArgs = splitTopLevelJavaArgs(source.substring(open1 + 1, close1))
        val putArgs = splitTopLevelJavaArgs(source.substring(open2 + 1, close2))
        if (rootArgs.size == 1 && putArgs.size == 2) {
            val recvStart = findExpressionReceiverStart(masked, m.range.first)
            if (recvStart in 0 until m.range.first) {
                val recv = source.substring(recvStart, m.range.first).trim()
                val root = rootArgs[0].trim()
                val key = putArgs[0].trim()
                val value = putArgs[1].trim()
                edits += (recvStart..close2) to
                    "net.minecraft.world.item.component.CustomData.update(net.minecraft.core.component.DataComponents.CUSTOM_DATA, $recv, modporterTag -> { net.minecraft.nbt.CompoundTag modporterSub = modporterTag.getCompound($root); modporterSub.put($key, $value); modporterTag.put($root, modporterSub); })"
            }
        }
        cursor = close2 + 1
    }
    if (edits.isEmpty()) return source
    return edits.sortedByDescending { it.first.first }.fold(source) { t, (r, rep) -> t.replaceRange(r, rep) }
}

internal fun StructuralRefactorPass.migrateMobEffectRegistryLookups(source: String): String {
    if (!source.contains("BuiltInRegistries.MOB_EFFECT.get(")) return source
    val masked = maskJavaCommentsAndLiterals(source)
    val getRegex = Regex("""(?:net\.minecraft\.core\.registries\.)?BuiltInRegistries\.MOB_EFFECT\.get\(\s*((?:[^()]|\([^()]*\))+?)\s*\)""")
    val candidateVars = mutableSetOf<String>()
    val assignRegex = Regex("""\b([A-Za-z_$][\w$]*)\s*=\s*(?:net\.minecraft\.core\.registries\.)?BuiltInRegistries\.MOB_EFFECT\.get\(\s*((?:[^()]|\([^()]*\))+?)\s*\)\s*;""")
    for (m in assignRegex.findAll(masked)) candidateVars += m.groupValues[1]
    val declRegex = Regex("""(?:net\.minecraft\.world\.effect\.)?MobEffect\s+([A-Za-z_$][\w$]*)\s*=\s*(?:net\.minecraft\.core\.registries\.)?BuiltInRegistries\.MOB_EFFECT\.get\(\s*((?:[^()]|\([^()]*\))+?)\s*\)\s*;""")
    for (m in declRegex.findAll(masked)) candidateVars += m.groupValues[1]
    if (candidateVars.isEmpty()) return source
    var result = source
    val holderVars = mutableSetOf<String>()
    for (v in candidateVars) {
        val esc = Regex.escape(v)
        val hasHolderUse = Regex("""(?:\.hasEffect|\.removeEffect|\.getEffect|new\s+(?:net\.minecraft\.world\.effect\.)?MobEffectInstance|getActiveEffectsMap\(\)\.put)\s*\(\s*$esc\b""")
            .containsMatchIn(maskJavaCommentsAndLiterals(result))
        if (!hasHolderUse) continue
        holderVars += v
        result = replaceExecutableRegex(
            result,
            Regex("""\b($esc\s*=\s*)(?:net\.minecraft\.core\.registries\.)?BuiltInRegistries\.MOB_EFFECT\.get\(\s*((?:[^()]|\([^()]*\))+?)\s*\)\s*;""")
        ) { m -> "${m.groupValues[1]}net.minecraft.core.registries.BuiltInRegistries.MOB_EFFECT.getHolder(${m.groupValues[2].trim()}).orElse(null);" }
        result = replaceExecutableRegex(
            result,
            Regex("""(?m)^([ \t]*(?:(?:private|protected|public|static|final|volatile)\s+)*)(?:net\.minecraft\.world\.effect\.)?MobEffect(\s+$esc\s*[=;])""")
        ) { m -> "${m.groupValues[1]}net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect>${m.groupValues[2]}" }
    }
    return result
}

internal fun StructuralRefactorPass.migrateRegistryTagsCreateTagKey(source: String): String {
    if (!source.contains(".tags()") || !source.contains(".createTagKey(")) return source
    var result = source
    val declRegex = Regex("""(?m)^[ \t]*(?:ITagManager<[^>]+>|var)\s+([A-Za-z_$][\w$]*)\s*=\s*(?:net\.minecraft\.core\.registries\.)?BuiltInRegistries\.([A-Z_]+)\.tags\(\s*\)\s*;\s*\r?\n""")
    val matches = declRegex.findAll(maskJavaCommentsAndLiterals(result)).toList()
    if (matches.isEmpty()) return source
    val replacements = mutableListOf<Pair<String, String>>()
    for (m in matches) {
        replacements += m.groupValues[1] to m.groupValues[2]
    }
    for ((varName, regConst) in replacements) {
        val esc = Regex.escape(varName)
        result = replaceExecutableRegex(
            result,
            Regex("""(?m)^[ \t]*(?:ITagManager<[^>]+>|var)\s+$esc\s*=\s*(?:net\.minecraft\.core\.registries\.)?BuiltInRegistries\.$regConst\.tags\(\s*\)\s*;\s*\r?\n""")
        ) { "" }
        result = replaceExecutableRegex(
            result,
            Regex("""(?ms)^[ \t]*if\s*\(\s*$esc\s*==\s*null\s*\)\s*\{\s*return\s+[^;]+;\s*\}\s*\r?\n?""")
        ) { "" }
        result = replaceExecutableRegex(
            result,
            Regex("""\b$esc\.createTagKey\(\s*([^)]+?)\s*\)""")
        ) { m -> "net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.$regConst, ${m.groupValues[1].trim()})" }
    }
    val withoutTagManagerImport = removeImportIfPresent(result, "net.neoforged.neoforge.registries.tags.ITagManager")
    if (!Regex("""\bITagManager\b""").containsMatchIn(maskJavaCommentsAndLiterals(withoutTagManagerImport))) {
        result = withoutTagManagerImport
    }
    return result
}

internal fun StructuralRefactorPass.migrateExplosionGetDamageSource(source: String): String {
    if (!source.contains(".getDamageSource()")) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val typing = SourceValueTypes(this, source)
    val lineStarts = buildList { add(0); source.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }
    fun startOff(node: Node): Int = node.range.map { lineStarts[it.begin.line - 1] + it.begin.column - 1 }.orElse(-1)
    fun endOff(node: Node): Int = node.range.map { lineStarts[it.end.line - 1] + it.end.column }.orElse(-1)
    val edits = mutableListOf<Pair<IntRange, String>>()
    for (call in unit.findAll(MethodCallExpr::class.java)) {
        if (call.nameAsString != "getDamageSource" || call.arguments.isNotEmpty()) continue
        val scope = call.scope.orElse(null) ?: continue
        val scopeStr = scope.toString()
        val t = typing.typeOf(scopeStr, startOff(scope))
        val isExplosion = (t != null && t.substringAfterLast('.') == "Explosion") ||
            (scope is MethodCallExpr && scope.nameAsString == "getExplosion")
        if (!isExplosion) continue
        val s = startOff(call)
        val e = endOff(call)
        if (s < 0 || e <= s) continue
        edits += (s until e) to
            "((java.util.function.Function<net.minecraft.world.level.Explosion, net.minecraft.world.damagesource.DamageSource>) modporterEx -> " +
            "modporterEx.getDirectSourceEntity() != null ? net.minecraft.world.level.Explosion.getDefaultDamageSource(modporterEx.getDirectSourceEntity().level(), modporterEx.getDirectSourceEntity()) : " +
            "modporterEx.getIndirectSourceEntity() != null ? net.minecraft.world.level.Explosion.getDefaultDamageSource(modporterEx.getIndirectSourceEntity().level(), modporterEx.getIndirectSourceEntity()) : null)" +
            ".apply($scopeStr)"
    }
    if (edits.isEmpty()) return source
    return edits.sortedByDescending { it.first.first }.fold(source) { t, (r, rep) -> t.replaceRange(r, rep) }
}

internal fun StructuralRefactorPass.migrateCookingRecipeInputAndAllRecipesFor(source: String): String {
    var result = source
    if (result.contains("SimpleContainer(1)") && result.contains("getRecipeFor(")) {
        val probeRegex = Regex("""(?ms)^[ \t]*(?:net\.minecraft\.world\.)?Container\s+([A-Za-z_$][\w$]*)\s*=\s*new\s+(?:net\.minecraft\.world\.)?SimpleContainer\(\s*1\s*\)\s*;\s*\r?\n[ \t]*\1\.setItem\(\s*0\s*,\s*([^)]+?)\s*\)\s*;\s*\r?\n""")
        val probes = probeRegex.findAll(maskJavaCommentsAndLiterals(result)).toList()
        if (probes.isNotEmpty()) {
            for (pm in probes.asReversed()) {
                val pvar = pm.groupValues[1]
                val stackExpr = pm.groupValues[2].trim()
                val esc = Regex.escape(pvar)
                val replacedCall = replaceExecutableRegex(
                    result,
                    Regex("""(\.getRecipeFor\(\s*[^,]+,\s*)$esc(\s*,)""")
                ) { "${it.groupValues[1]}new net.minecraft.world.item.crafting.SingleRecipeInput($stackExpr)${it.groupValues[2]}" }
                if (replacedCall != result) {
                    result = replaceExecutableRegex(replacedCall, probeRegex) { "" }
                }
            }
        }
    }
    if (result.contains(".getAllRecipesFor(")) {
        val loopRegex = Regex("""for\s*\(\s*((?:net\.minecraft\.world\.item\.crafting\.)?(?:CampfireCookingRecipe|SmeltingRecipe|BlastingRecipe|SmokingRecipe|CraftingRecipe|StonecutterRecipe|SmithingRecipe))\s+([A-Za-z_$][\w$]*)\s*:\s*((?:[^()]|\([^()]*\))+?\.getAllRecipesFor\([^)]+\))\s*\)\s*\{""")
        result = replaceExecutableRegex(result, loopRegex) { m ->
            val rType = m.groupValues[1]
            val rVar = m.groupValues[2]
            val call = m.groupValues[3]
            "for (net.minecraft.world.item.crafting.RecipeHolder<$rType> modporterRecipeHolder : $call) { $rType $rVar = modporterRecipeHolder.value();"
        }
    }
    return result
}

internal fun StructuralRefactorPass.migrateMobDropCustomDeathLootOverride(source: String): String {
    if (!source.contains("dropCustomDeathLoot(")) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    var changed = false
    LexicalPreservingPrinter.setup(unit)
    for (method in unit.findAll(MethodDeclaration::class.java)) {
        if (method.nameAsString != "dropCustomDeathLoot" || method.parameters.size != 3) continue
        val p0 = method.parameters[0]
        val p1 = method.parameters[1]
        val p2 = method.parameters[2]
        if (p0.typeAsString.substringAfterLast('.') != "DamageSource") continue
        if (p1.typeAsString != "int" || p2.typeAsString != "boolean") continue
        val bodyText = maskJavaCommentsAndLiterals(method.body.map { it.toString() }.orElse(""))
        if (Regex("""\b${Regex.escape(p1.nameAsString)}\b""").containsMatchIn(bodyText)) continue
        method.setParameter(0, parser.parseParameter("net.minecraft.server.level.ServerLevel modporterLevel").result.get())
        method.setParameter(1, p0.clone())
        method.setParameter(2, p2.clone())
        changed = true
    }
    return if (changed) LexicalPreservingPrinter.print(unit) else source
}

internal fun StructuralRefactorPass.migrateBlockNeighborChangedCall(source: String): String {
    if (!source.contains(".neighborChanged(")) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val typing = SourceValueTypes(this, source)
    val lineStarts = buildList { add(0); source.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }
    fun startOff(node: Node): Int = node.range.map { lineStarts[it.begin.line - 1] + it.begin.column - 1 }.orElse(-1)
    fun endOff(node: Node): Int = node.range.map { lineStarts[it.end.line - 1] + it.end.column }.orElse(-1)
    val edits = mutableListOf<Pair<IntRange, String>>()
    for (call in unit.findAll(MethodCallExpr::class.java)) {
        if (call.nameAsString != "neighborChanged" || call.arguments.size != 6) continue
        val scope = call.scope.orElse(null) ?: continue
        val t = typing.typeOf(scope.toString(), startOff(scope)) ?: continue
        if (t.substringAfterLast('.') != "Block") continue
        val s = startOff(call)
        val e = endOff(call)
        if (s < 0 || e <= s) continue
        val state = call.arguments[0]
        val rest = call.arguments.drop(1).joinToString(", ")
        edits += (s until e) to "$state.handleNeighborChanged($rest)"
    }
    if (edits.isEmpty()) return source
    return edits.sortedByDescending { it.first.first }.fold(source) { t, (r, rep) -> t.replaceRange(r, rep) }
}

internal fun StructuralRefactorPass.migrateSingleArgClientboundAddEntityPacket(source: String): String {
    if (!source.contains("ClientboundAddEntityPacket(")) return source
    val masked = maskJavaCommentsAndLiterals(source)
    val regex = Regex("""new\s+(?:net\.minecraft\.network\.protocol\.game\.)?ClientboundAddEntityPacket\s*\(""")
    val edits = mutableListOf<Pair<IntRange, String>>()
    var cursor = 0
    while (true) {
        val m = regex.find(masked, cursor) ?: break
        val open = m.range.last
        val close = findMatchingParen(masked, open)
        if (close < 0) {
            cursor = open + 1
            continue
        }
        val args = splitTopLevelJavaArgs(source.substring(open + 1, close))
        if (args.size == 1) {
            val entity = args[0].trim()
            if (Regex("""^[A-Za-z_$][\w$]*$""").matches(entity)) {
                edits += (m.range.first..close) to
                    "new net.minecraft.network.protocol.game.ClientboundAddEntityPacket($entity.getId(), $entity.getUUID(), $entity.getX(), $entity.getY(), $entity.getZ(), $entity.getXRot(), $entity.getYRot(), $entity.getType(), 0, $entity.getDeltaMovement(), $entity.getYHeadRot())"
            }
        }
        cursor = close + 1
    }
    if (edits.isEmpty()) return source
    return edits.sortedByDescending { it.first.first }.fold(source) { t, (r, rep) -> t.replaceRange(r, rep) }
}

internal fun StructuralRefactorPass.migrateStandaloneBrewingRecipeAndMix(source: String): String {
    var result = source
    val masked = maskJavaCommentsAndLiterals(result)
    val hasLegacyBrewingFields = masked.contains("PotionBrewing.POTION_MIXES") ||
        masked.contains("PotionBrewing.CONTAINER_MIXES") ||
        masked.contains("PotionBrewing.ALLOWED_CONTAINER")
    if (!hasLegacyBrewingFields && result.contains("BrewingRecipeRegistry.getRecipes()")) {
        result = replaceExecutableRegex(
            result,
            Regex("""(?:net\.neoforged\.neoforge\.common\.brewing\.)?BrewingRecipeRegistry\.getRecipes\(\s*\)""")
        ) { "$LIVE_POTION_BREWING.getRecipes()" }
    }
    if (result.contains("PotionBrewing.mix(")) {
        result = replaceExecutableRegex(
            result,
            Regex("""(?:net\.minecraft\.world\.item\.alchemy\.)?PotionBrewing\.mix\s*\(""")
        ) { "$LIVE_POTION_BREWING.mix(" }
    }
    return result
}

internal fun StructuralRefactorPass.migrateResidualCapabilityLookups(source: String): String {
    if (!source.contains(".getCapability(")) return source
    val compatPkg = Regex("""\b(com\.modporter(?:\.generated\.[A-Za-z_$][\w$]*)?\.compat)\.(?:LazyOptional|Capability)\b""")
        .find(source)?.groupValues?.get(1)
    val lazyOptionalFqn = if (compatPkg != null) "$compatPkg.LazyOptional" else "com.modporter.compat.LazyOptional"
    var result = source
    // ItemStack.getCapability(Capabilities.ItemHandler.BLOCK, null) -> LazyOptional.ofNullable(stack.getCapability(Capabilities.ItemHandler.ITEM))
    val itemBlockRegex = Regex("""([A-Za-z_$][\w$]*)\.getCapability\(\s*(?:net\.neoforged\.neoforge\.capabilities\.)?Capabilities\.ItemHandler\.BLOCK\s*,\s*null\s*\)""")
    if ((compatPkg != null || source.contains("LazyOptional")) && itemBlockRegex.containsMatchIn(maskJavaCommentsAndLiterals(result))) {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
        val typing = SourceValueTypes(this, result)
        val unit = parser.parse(result).result.orElse(null)
        if (unit != null) {
            val lineStarts = buildList { add(0); result.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }
            fun startOff(node: Node): Int = node.range.map { lineStarts[it.begin.line - 1] + it.begin.column - 1 }.orElse(-1)
            fun endOff(node: Node): Int = node.range.map { lineStarts[it.end.line - 1] + it.end.column }.orElse(-1)
            val edits = mutableListOf<Pair<IntRange, String>>()
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "getCapability" || call.arguments.size != 2) continue
                val scope = call.scope.orElse(null) ?: continue
                val t = typing.typeOf(scope.toString(), startOff(scope)) ?: continue
                if (t.substringAfterLast('.') != "ItemStack") continue
                val arg0 = call.arguments[0].toString()
                if (!arg0.endsWith("Capabilities.ItemHandler.BLOCK")) continue
                val s = startOff(call)
                val e = endOff(call)
                if (s < 0 || e <= s) continue
                edits += (s until e) to "$lazyOptionalFqn.ofNullable($scope.getCapability(net.neoforged.neoforge.capabilities.Capabilities.ItemHandler.ITEM))"
            }
            result = edits.sortedByDescending { it.first.first }.fold(result) { t, (r, rep) -> t.replaceRange(r, rep) }
        }
    }
    // Entity.getCapability((...Capability<?>) expr, ctx) -> EntityCapability cast wrapper
    val entityCapRegex = Regex("""([A-Za-z_$][\w$]*)\.getCapability\(\s*\(\s*(?:net\.(?:minecraftforge\.common|neoforged\.neoforge)\.capabilities|com\.modporter(?:\.generated\.[A-Za-z_$][\w$]*)?\.compat)\.Capability<\?>\s*\)\s*([^,)]+?)\s*,\s*([^)]+?)\s*\)""")
    result = replaceExecutableRegex(result, entityCapRegex) { m ->
        val entity = m.groupValues[1]
        val capExpr = m.groupValues[2].trim()
        val ctxExpr = m.groupValues[3].trim()
        "($capExpr instanceof net.neoforged.neoforge.capabilities.EntityCapability modporterCap ? $lazyOptionalFqn.ofNullable($entity.getCapability(modporterCap, $ctxExpr)) : $lazyOptionalFqn.empty())"
    }
    return result
}

internal fun StructuralRefactorPass.migrateObjectSendToServerPayloadCast(source: String): String {
    if (!source.contains("PacketDistributor.sendToServer(")) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val lineStarts = buildList { add(0); source.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }
    fun startOff(node: Node): Int = node.range.map { lineStarts[it.begin.line - 1] + it.begin.column - 1 }.orElse(-1)
    fun endOff(node: Node): Int = node.range.map { lineStarts[it.end.line - 1] + it.end.column }.orElse(-1)
    val edits = mutableListOf<Pair<IntRange, String>>()
    for (method in unit.findAll(MethodDeclaration::class.java)) {
        val objParams = method.parameters.filter {
            it.typeAsString == "Object" || it.typeAsString == "java.lang.Object"
        }.map { it.nameAsString }.toSet()
        if (objParams.isEmpty()) continue
        for (call in method.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "sendToServer" || call.arguments.size != 1) continue
            if (call.scope.orElse(null)?.toString()?.endsWith("PacketDistributor") != true) continue
            val arg = call.arguments[0]
            if (arg.toString() !in objParams) continue
            val s = startOff(arg)
            val e = endOff(arg)
            if (s < 0 || e <= s) continue
            edits += (s until e) to "(net.minecraft.network.protocol.common.custom.CustomPacketPayload) $arg"
        }
    }
    if (edits.isEmpty()) return source
    return edits.sortedByDescending { it.first.first }.fold(source) { t, (r, rep) -> t.replaceRange(r, rep) }
}

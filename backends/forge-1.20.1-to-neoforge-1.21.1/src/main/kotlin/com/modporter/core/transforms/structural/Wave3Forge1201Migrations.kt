package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter

/**
 * Generic Wave 3 Forge 1.20.1 -> NeoForge 1.21.1 API migrations.
 * All rules rely on source-proven types/AST structure with zero target-mod names or reflection.
 */
internal fun StructuralRefactorPass.applyWave3Forge1201Migrations(
    source: String,
    includeItemStackAndItemIsEdible: Boolean = true,
    includeBlockEntityLoad: Boolean = true
): String {
    var result = source
    result = migrateEnchantmentRegistryLookups(result)
    result = migrateStandaloneEnchantmentHelperRiptide(result)
    if (includeItemStackAndItemIsEdible) {
        result = migrateItemStackAndItemIsEdible(result)
    }
    result = migrateFoodPropertiesLegacyApis(result)
    result = migrateNbtIoReadCompressedFile(result)
    result = migrateBufferSourceSubclassSuper(result)
    result = migrateCastIsCorrectToolForDrops(result)
    result = migrateAreaEffectCloudSetPotionContents(result)
    result = migrateRenderGuiPartialTick(result)
    result = migrateDimensionDataStorageComputeIfAbsent(result)
    result = migrateAttributeModifierGetName(result)
    result = migrateNameUuidAttributeModifierIds(result)
    result = migrateLegacyAbstractArrowSetShotFromCrossbow(result)
    result = migrateEntityEffectParticleArg(result)
    result = migrateLegacyItemStackGetUseDuration(result)
    if (includeBlockEntityLoad) {
        result = migrateLegacyBlockEntityLoad(result)
    }
    return result
}

internal fun StructuralRefactorPass.migrateEnchantmentRegistryLookups(source: String): String {
    if (!source.contains("BuiltInRegistries.ENCHANTMENT")) return source
    val getRegex = Regex("""(?:net\.minecraft\.core\.registries\.)?BuiltInRegistries\.ENCHANTMENT\.get\(\s*((?:[^()]|\([^()]*\))+?)\s*\)""")
    if (!getRegex.containsMatchIn(maskJavaCommentsAndLiterals(source))) return source
    var result = source
    val varNames = mutableSetOf<String>()

    val declRegex = Regex("""((?:net\.minecraft\.world\.item\.enchantment\.)?Enchantment)\s+([A-Za-z_$][\w$]*)\s*=\s*(?:net\.minecraft\.core\.registries\.)?BuiltInRegistries\.ENCHANTMENT\.get\(\s*((?:[^()]|\([^()]*\))+?)\s*\)\s*;""")
    result = replaceExecutableRegex(result, declRegex) { match ->
        val name = match.groupValues[2]
        val rlExpr = match.groupValues[3].trim()
        varNames += name
        "net.minecraft.core.Holder<net.minecraft.world.item.enchantment.Enchantment> $name = net.neoforged.neoforge.common.CommonHooks.resolveLookup(net.minecraft.core.registries.Registries.ENCHANTMENT).get(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ENCHANTMENT, $rlExpr)).orElse(null);"
    }

    val assignRegex = Regex("""\b([A-Za-z_$][\w$]*)\s*=\s*(?:net\.minecraft\.core\.registries\.)?BuiltInRegistries\.ENCHANTMENT\.get\(\s*((?:[^()]|\([^()]*\))+?)\s*\)\s*;""")
    result = replaceExecutableRegex(result, assignRegex) { match ->
        val name = match.groupValues[1]
        val rlExpr = match.groupValues[2].trim()
        varNames += name
        "$name = net.neoforged.neoforge.common.CommonHooks.resolveLookup(net.minecraft.core.registries.Registries.ENCHANTMENT).get(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ENCHANTMENT, $rlExpr)).orElse(null);"
    }

    var propagated: Boolean
    do {
        propagated = false
        val snapshot = varNames.toList()
        val maskedExec = maskJavaCommentsAndLiterals(result)
        for (known in snapshot) {
            for (m in Regex("""\b([A-Za-z_$][\w$]*)\s*=\s*${Regex.escape(known)}\s*;""").findAll(maskedExec)) {
                val lhs = m.groupValues[1]
                if (lhs !in varNames) {
                    varNames += lhs
                    propagated = true
                }
            }
        }
    } while (propagated)

    for (name in varNames) {
        result = replaceExecutableRegex(
            result,
            Regex("""(?m)^([ \t]*(?:(?:private|protected|public|static|final|volatile)\s+)*)(?:net\.minecraft\.world\.item\.enchantment\.)?Enchantment(\s+${Regex.escape(name)}\s*[=;])""")
        ) { match ->
            "${match.groupValues[1]}net.minecraft.core.Holder<net.minecraft.world.item.enchantment.Enchantment>${match.groupValues[2]}"
        }
    }
    return result
}

internal fun StructuralRefactorPass.migrateStandaloneEnchantmentHelperRiptide(source: String): String {
    if (!source.contains("EnchantmentHelper.getRiptide(")) return source
    val callRegex = Regex("""(?:net\.minecraft\.world\.item\.enchantment\.)?EnchantmentHelper\.getRiptide\(\s*((?:[^()]|\([^()]*\))+?)\s*\)""")
    return replaceExecutableRegex(source, callRegex) { match ->
        val stack = match.groupValues[1].trim()
        "net.minecraft.world.item.enchantment.EnchantmentHelper.getItemEnchantmentLevel(net.neoforged.neoforge.common.CommonHooks.resolveLookup(net.minecraft.core.registries.Registries.ENCHANTMENT).getOrThrow(net.minecraft.world.item.enchantment.Enchantments.RIPTIDE), $stack)"
    }
}

internal fun StructuralRefactorPass.migrateStandaloneEnchantmentDoPostHurtEffects(source: String): String {
    if (!source.contains("EnchantmentHelper.doPostHurtEffects(")) return source
    if (maskJavaCommentsAndLiterals(source).contains("doPostDamageEffects(")) return source
    val stmtRegex = Regex("""(?m)^([ \t]*)(?:net\.minecraft\.world\.item\.enchantment\.)?EnchantmentHelper\.doPostHurtEffects\(\s*([^,;()]+(?:\([^()]*\))?)\s*,\s*([^,;()]+(?:\([^()]*\))?)\s*\)\s*;""")
    return replaceExecutableRegex(source, stmtRegex) { match ->
        val indent = match.groupValues[1]
        val victim = match.groupValues[2].trim()
        val attacker = match.groupValues[3].trim()
        "${indent}if ($victim.level() instanceof net.minecraft.server.level.ServerLevel modporterPostSl) {\n" +
            "${indent}    net.minecraft.world.item.enchantment.EnchantmentHelper.doPostAttackEffects(modporterPostSl, $victim, $victim.damageSources().mobAttack($attacker));\n" +
            "${indent}}"
    }
}

internal fun StructuralRefactorPass.migrateItemStackAndItemIsEdible(
    source: String,
    itemsConstantsOnly: Boolean = false
): String {
    if (!source.contains(".isEdible()") && !source.contains(".getFoodProperties()")) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val typing = SourceValueTypes(this, source)
    val lineStarts = buildList { add(0); source.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }
    fun offsetOf(node: com.github.javaparser.ast.Node): Int =
        node.range.map { lineStarts[it.begin.line - 1] + it.begin.column - 1 }.orElse(0)
    val itemStackMethods = setOf("getMainHandItem", "getOffhandItem", "getItemBySlot", "getUseItem", "getItemInHand")

    var changed = false
    LexicalPreservingPrinter.setup(unit)
    for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
        if (call.arguments.isNotEmpty()) continue
        val scope = call.scope.orElse(null) ?: continue
        val scopeStr = scope.toString()
        val type = typing.typeOf(scopeStr, offsetOf(scope))
        val simple = type?.substringAfterLast('.')?.substringBefore('<')
        val isItemsConstant = (type != null && type.startsWith("net.minecraft.world.item.Items.")) ||
            (scope is com.github.javaparser.ast.expr.FieldAccessExpr &&
                scope.scope.toString().substringAfterLast('.') == "Items")
        val isStack = !itemsConstantsOnly && (simple == "ItemStack" || (scope is MethodCallExpr && scope.nameAsString in itemStackMethods))
        val isItem = isItemsConstant || (!itemsConstantsOnly && simple == "Item")
        when (call.nameAsString) {
            "isEdible" -> when {
                isStack -> {
                    call.setName("has")
                    call.addArgument(parser.parseExpression<com.github.javaparser.ast.expr.Expression>("net.minecraft.core.component.DataComponents.FOOD").result.get())
                    changed = true
                }
                isItem -> {
                    val componentsCall = MethodCallExpr(scope.clone(), "components")
                    call.setScope(componentsCall)
                    call.setName("has")
                    call.addArgument(parser.parseExpression<com.github.javaparser.ast.expr.Expression>("net.minecraft.core.component.DataComponents.FOOD").result.get())
                    changed = true
                }
            }
            "getFoodProperties" -> if (isItem) {
                val componentsCall = MethodCallExpr(scope.clone(), "components")
                call.setScope(componentsCall)
                call.setName("get")
                call.addArgument(parser.parseExpression<com.github.javaparser.ast.expr.Expression>("net.minecraft.core.component.DataComponents.FOOD").result.get())
                changed = true
            }
        }
    }
    return if (changed) LexicalPreservingPrinter.print(unit) else source
}

internal fun StructuralRefactorPass.migrateFoodPropertiesLegacyApis(source: String): String {
    if (!source.contains("effects()") && !source.contains("getEffects()") && !source.contains("getSaturationModifier()")) return source
    var result = source
    val possibleEffectVars = mutableSetOf<String>()

    val loopRegex = Regex("""for\s*\(\s*(?:com\.mojang\.datafixers\.util\.)?Pair\s*<\s*(?:net\.minecraft\.world\.effect\.)?MobEffectInstance\s*,\s*Float\s*>\s+([A-Za-z_$][\w$]*)\s*:\s*([^)]+?\.(?:effects|getEffects)\(\))\s*\)""")
    result = replaceExecutableRegex(result, loopRegex) { match ->
        val varName = match.groupValues[1]
        possibleEffectVars += varName
        "for (net.minecraft.world.food.FoodProperties.PossibleEffect $varName : ${match.groupValues[2]})"
    }
    val foodPropVars = Regex("""\b(?:net\.minecraft\.world\.food\.)?FoodProperties\s+([A-Za-z_$][\w$]*)\b""")
        .findAll(maskJavaCommentsAndLiterals(result))
        .map { it.groupValues[1] }
        .toSet()
    if (foodPropVars.isNotEmpty()) {
        val fpAlt = foodPropVars.joinToString("|") { Regex.escape(it) }
        val varLoopRegex = Regex("""for\s*\(\s*var\s+([A-Za-z_$][\w$]*)\s*:\s*(?:$fpAlt)\.(?:effects|getEffects)\(\)\s*\)""")
        varLoopRegex.findAll(maskJavaCommentsAndLiterals(result)).forEach { possibleEffectVars += it.groupValues[1] }
    }
    Regex("""\b(?:net\.minecraft\.world\.food\.)?(?:FoodProperties\.)?PossibleEffect\s+([A-Za-z_$][\w$]*)\b""")
        .findAll(maskJavaCommentsAndLiterals(result))
        .map { it.groupValues[1] }
        .forEach { possibleEffectVars += it }
    for (v in possibleEffectVars) {
        val esc = Regex.escape(v)
        result = replaceExecutableRegex(result, Regex("""\b$esc\.getFirst\(\)""")) { "$v.effect()" }
        result = replaceExecutableRegex(result, Regex("""\b$esc\.getSecond\(\)""")) { "$v.probability()" }
    }

    if (result.contains(".getSaturationModifier()")) {
        result = replaceExecutableRegex(result, Regex("""\b([A-Za-z_$][\w$]*)\.getSaturationModifier\(\)""")) { match ->
            val recv = match.groupValues[1]
            "($recv.nutrition() > 0 ? $recv.saturation() / ($recv.nutrition() * 2.0F) : 0.0F)"
        }
    }
    return result
}

internal fun StructuralRefactorPass.migrateNbtIoReadCompressedFile(source: String): String {
    if (!source.contains("readCompressed(")) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val typing = SourceValueTypes(this, source)
    val lineStarts = buildList { add(0); source.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }
    fun offsetOf(node: com.github.javaparser.ast.Node): Int =
        node.range.map { lineStarts[it.begin.line - 1] + it.begin.column - 1 }.orElse(0)

    var changed = false
    LexicalPreservingPrinter.setup(unit)
    for (call in unit.findAll(MethodCallExpr::class.java)) {
        if (call.nameAsString != "readCompressed" || call.arguments.size != 2) continue
        val arg0 = call.arguments[0]
        val type = typing.typeOf(arg0.toString(), offsetOf(arg0)) ?: continue
        if (type == "java.io.File" || type.substringAfterLast('.') == "File") {
            call.setArgument(0, MethodCallExpr(arg0.clone(), "toPath"))
            changed = true
        }
    }
    return if (changed) LexicalPreservingPrinter.print(unit) else source
}

internal fun StructuralRefactorPass.migrateBufferSourceSubclassSuper(source: String): String {
    if (!source.contains("BufferSource") || !source.contains("BufferBuilder(")) return source
    val superRegex = Regex("""super\(\s*new\s+(?:com\.mojang\.blaze3d\.vertex\.)?BufferBuilder\(\s*([^)]+?)\s*\)\s*,\s*new\s+(?:java\.util\.)?HashMap\s*<\s*>\s*\(\s*\)\s*\)\s*;""")
    return replaceExecutableRegex(source, superRegex) { match ->
        "super(new com.mojang.blaze3d.vertex.ByteBufferBuilder(${match.groupValues[1].trim()}), new it.unimi.dsi.fastutil.objects.Object2ObjectLinkedOpenHashMap<>());"
    }
}

internal fun StructuralRefactorPass.migrateCastIsCorrectToolForDrops(source: String): String {
    if (!source.contains("isCorrectToolForDrops(") || !source.contains("instanceof")) return source
    val castRegex = Regex("""(\b[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)*)\.getItem\(\)\s+instanceof\s+((?:net\.minecraft\.world\.item\.)?(?:DiggerItem|TieredItem|PickaxeItem|AxeItem|ShovelItem|HoeItem|SwordItem|ShearsItem))\s*&&\s*\(\(\s*\2\s*\)\s*\1\.getItem\(\)\s*\)\.isCorrectToolForDrops\(\s*([^,)]+?)\s*\)""")
    return replaceExecutableRegex(source, castRegex) { match ->
        val stack = match.groupValues[1]
        val type = match.groupValues[2]
        val state = match.groupValues[3].trim()
        "$stack.getItem() instanceof $type && $stack.isCorrectToolForDrops($state)"
    }
}

internal fun StructuralRefactorPass.migrateAreaEffectCloudSetPotionContents(source: String): String {
    if (!source.contains(".setPotion(") || !source.contains("POTION_CONTENTS")) return source
    val masked = maskJavaCommentsAndLiterals(source)
    val startRegex = Regex("""\.setPotion\s*\(""")
    val contentsPrefix = Regex("""^\s*([A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)*\.getOrDefault\(\s*(?:net\.minecraft\.core\.component\.)?DataComponents\.POTION_CONTENTS\s*,\s*(?:net\.minecraft\.world\.item\.alchemy\.)?PotionContents\.EMPTY\s*\))\s*\.potion\s*\(\s*\)""")
    val edits = mutableListOf<Pair<IntRange, String>>()
    var cursor = 0
    while (true) {
        val match = startRegex.find(masked, cursor) ?: break
        val openParen = match.range.last
        val closeParen = findMatchingParen(masked, openParen)
        if (closeParen < 0) {
            cursor = openParen + 1
            continue
        }
        val inner = source.substring(openParen + 1, closeParen)
        val contentsMatch = contentsPrefix.find(inner)
        if (contentsMatch != null) {
            edits += (match.range.first..closeParen) to ".setPotionContents(${contentsMatch.groupValues[1]})"
        }
        cursor = closeParen + 1
    }
    if (edits.isEmpty()) return source
    return edits.sortedByDescending { it.first.first }.fold(source) { text, (range, rep) -> text.replaceRange(range, rep) }
}

internal fun StructuralRefactorPass.migrateRenderGuiPartialTick(source: String): String {
    if (!source.contains("getPartialTick()") || (!source.contains("RenderGuiEvent") && !source.contains("RenderGuiLayerEvent"))) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val guiEventTypes = setOf(
        "RenderGuiEvent", "RenderGuiEvent.Pre", "RenderGuiEvent.Post",
        "RenderGuiLayerEvent", "RenderGuiLayerEvent.Pre", "RenderGuiLayerEvent.Post"
    )
    fun isGuiEventType(rawType: String): Boolean {
        val clean = rawType.replace(Regex("""\s+"""), "").substringBefore('<')
        if (clean in guiEventTypes) return true
        return guiEventTypes.any { clean.endsWith(".$it") }
    }
    var changed = false
    LexicalPreservingPrinter.setup(unit)
    for (method in unit.findAll(MethodDeclaration::class.java)) {
        val guiVars = mutableSetOf<String>()
        method.parameters.filter { isGuiEventType(it.typeAsString) }.forEach { guiVars += it.nameAsString }
        method.findAll(VariableDeclarator::class.java).filter { isGuiEventType(it.typeAsString) }.forEach { guiVars += it.nameAsString }
        if (guiVars.isEmpty()) continue
        for (call in method.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "getPartialTick" || call.arguments.isNotEmpty()) continue
            val scope = call.scope.orElse(null) ?: continue
            if (scope.toString() !in guiVars) continue
            val parent = call.parentNode.orElse(null)
            if (parent is MethodCallExpr && parent.nameAsString == "getGameTimeDeltaPartialTick") continue
            val wrapped = MethodCallExpr(call.clone(), "getGameTimeDeltaPartialTick")
            wrapped.addArgument(com.github.javaparser.ast.expr.BooleanLiteralExpr(false))
            call.replace(wrapped)
            changed = true
        }
    }
    return if (changed) LexicalPreservingPrinter.print(unit) else source
}

internal fun StructuralRefactorPass.migrateDimensionDataStorageComputeIfAbsent(source: String): String {
    if (!source.contains(".getDataStorage().computeIfAbsent(")) return source
    val regex = Regex("""\.getDataStorage\(\)\.computeIfAbsent\(\s*([A-Za-z_$][\w$.]*)\s*,\s*([A-Za-z_$][\w$.]*)\s*,\s*([^,)]+?)\s*\)""")
    return replaceExecutableRegex(source, regex) { match ->
        val loader = match.groupValues[1].trim()
        val supplier = match.groupValues[2].trim()
        val name = match.groupValues[3].trim()
        ".getDataStorage().computeIfAbsent(new net.minecraft.world.level.saveddata.SavedData.Factory<>($supplier, (tag, provider) -> $loader.apply(tag)), $name)"
    }
}

internal fun StructuralRefactorPass.migrateAttributeModifierGetName(source: String): String {
    if (!source.contains(".getName()") || !source.contains("AttributeModifier")) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val typing = SourceValueTypes(this, source)
    val lineStarts = buildList { add(0); source.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }
    fun offsetOf(node: com.github.javaparser.ast.Node): Int =
        node.range.map { lineStarts[it.begin.line - 1] + it.begin.column - 1 }.orElse(0)

    var changed = false
    LexicalPreservingPrinter.setup(unit)
    for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
        if (call.nameAsString != "getName" || call.arguments.isNotEmpty()) continue
        val scope = call.scope.orElse(null) ?: continue
        val type = typing.typeOf(scope.toString(), offsetOf(scope)) ?: continue
        if (type.substringAfterLast('.') == "AttributeModifier") {
            call.setScope(MethodCallExpr(scope.clone(), "id"))
            call.setName("toString")
            changed = true
        }
    }
    return if (changed) LexicalPreservingPrinter.print(unit) else source
}

internal fun StructuralRefactorPass.migrateNameUuidAttributeModifierIds(source: String): String {
    if (!source.contains("nameUUIDFromBytes(") || !source.contains("AttributeModifier")) return source
    var result = source
    val localRegex = Regex("""(?:java\.util\.)?UUID\s+([A-Za-z_$][\w$]*)\s*=\s*(?:java\.util\.)?UUID\.nameUUIDFromBytes\(\s*([A-Za-z_$][\w$.]*)\.getBytes\([^)]*\)\s*\)\s*;""")
    result = replaceExecutableRegex(result, localRegex) { match ->
        val varName = match.groupValues[1]
        val strExpr = match.groupValues[2]
        "net.minecraft.resources.ResourceLocation $varName = net.minecraft.resources.ResourceLocation.parse($strExpr);"
    }
    val helperRegex = Regex("""((?:public|protected|private)\s+static\s+)(?:java\.util\.)?UUID(\s+([A-Za-z_$][\w$]*)\s*\(\s*\)\s*\{\s*return\s+)(?:java\.util\.)?UUID\.nameUUIDFromBytes\(\s*([A-Za-z_$][\w$.]*)\.getBytes\([^)]*\)\s*\)\s*;""")
    val migratedHelpers = mutableSetOf<String>()
    result = replaceExecutableRegex(result, helperRegex) { match ->
        val fnName = match.groupValues[3]
        val strExpr = match.groupValues[4]
        migratedHelpers += fnName
        "${match.groupValues[1]}net.minecraft.resources.ResourceLocation${match.groupValues[2]}net.minecraft.resources.ResourceLocation.parse($strExpr);"
    }
    for (fn in migratedHelpers) {
        result = replaceExecutableRegex(result, Regex("""(?:java\.util\.)?UUID\s+([A-Za-z_$][\w$]*)\s*=\s*${Regex.escape(fn)}\(\)\s*;""")) { match ->
            "net.minecraft.resources.ResourceLocation ${match.groupValues[1]} = $fn();"
        }
    }
    result = rewriteExecutableJavaNew(result, "AttributeModifier") { args ->
        if (args.size == 4 && !args[1].trim().startsWith("\"")) {
            val id = args[0].trim()
            if (Regex("""\bResourceLocation\s+${Regex.escape(id)}\b""").containsMatchIn(result)) {
                "new AttributeModifier($id, ${args[2].trim()}, ${args[3].trim()})"
            } else null
        } else null
    }
    result = rewriteExecutableJavaNew(result, "net.minecraft.world.entity.ai.attributes.AttributeModifier") { args ->
        if (args.size == 4 && !args[1].trim().startsWith("\"")) {
            val id = args[0].trim()
            if (Regex("""\bResourceLocation\s+${Regex.escape(id)}\b""").containsMatchIn(result)) {
                "new net.minecraft.world.entity.ai.attributes.AttributeModifier($id, ${args[2].trim()}, ${args[3].trim()})"
            } else null
        } else null
    }
    return result
}

internal fun StructuralRefactorPass.migrateLegacyAbstractArrowSetShotFromCrossbow(source: String): String {
    if (!source.contains(".setShotFromCrossbow(")) return source
    return replaceExecutableRegex(source, Regex("""(?m)^[ \t]*[A-Za-z_$][\w$]*\.setShotFromCrossbow\(\s*(?:true|false)\s*\)\s*;\s*\r?\n?""")) { "" }
}

internal fun StructuralRefactorPass.migrateEntityEffectParticleArg(source: String): String {
    if (!source.contains("ParticleTypes.ENTITY_EFFECT")) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val lineStarts = buildList { add(0); source.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }
    val excludedMethods = setOf("equals", "getKey", "getId", "getResourceKey", "register", "registerSpriteSet", "registerSpecial")
    val singleArgAllowedMethods = setOf("setParticle", "setParticleOptions")
    val replacements = mutableListOf<Pair<IntRange, String>>()
    for (fa in unit.findAll(FieldAccessExpr::class.java)) {
        if (fa.nameAsString != "ENTITY_EFFECT") continue
        val scope = fa.scope.toString()
        if (scope != "ParticleTypes" && scope != "net.minecraft.core.particles.ParticleTypes") continue
        val parent = fa.parentNode.orElse(null)
        if (parent is MethodCallExpr) {
            val methodName = parent.nameAsString
            val parentScope = parent.scope.map { it.toString() }.orElse("")
            if (methodName == "create" && parentScope.endsWith("ColorParticleOption")) continue
            if (methodName in excludedMethods) continue
            if (parent.arguments.size == 1 && parent.arguments[0] === fa && methodName !in singleArgAllowedMethods) continue
        }
        if (parent is BinaryExpr && (parent.operator == BinaryExpr.Operator.EQUALS || parent.operator == BinaryExpr.Operator.NOT_EQUALS)) {
            continue
        }
        if (parent is VariableDeclarator && parent.typeAsString.contains("ParticleType")) continue
        val range = fa.range.orElse(null) ?: continue
        val start = lineStarts[range.begin.line - 1] + range.begin.column - 1
        val end = lineStarts[range.end.line - 1] + range.end.column
        if (start < 0 || end > source.length || start >= end) continue
        replacements += (start until end) to "net.minecraft.core.particles.ColorParticleOption.create(${source.substring(start, end)}, -1)"
    }
    if (replacements.isEmpty()) return source
    var result = source
    for ((range, replacement) in replacements.sortedByDescending { it.first.first }) {
        result = result.replaceRange(range, replacement)
    }
    return result
}

internal fun StructuralRefactorPass.migrateLegacyItemStackGetUseDuration(source: String): String {
    if (!source.contains(".getUseDuration()")) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val typing = SourceValueTypes(this, source)
    val lineStarts = buildList { add(0); source.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }
    fun offsetOf(node: com.github.javaparser.ast.Node): Int =
        node.range.map { lineStarts[it.begin.line - 1] + it.begin.column - 1 }.orElse(0)
    val livingTypes = setOf("LivingEntity", "Player", "ServerPlayer", "Mob", "Animal", "Monster", "TamableAnimal", "PathfinderMob")
    val livingCueMethods = setOf("getMainHandItem", "getOffhandItem", "getHealth", "getMaxHealth", "isAlive", "hasEffect", "addEffect")
    fun isLivingType(typeName: String): Boolean {
        val simple = typeName.substringAfterLast('.').substringBefore('<')
        if (simple in livingTypes) return true
        val canonical = typeName.substringBefore('<').trim()
        return com.modporter.mapping.TargetMembers.hasClass(canonical) &&
            com.modporter.mapping.TargetMembers.inheritsFrom(canonical, "net.minecraft.world.entity.LivingEntity")
    }
    var changed = false
    LexicalPreservingPrinter.setup(unit)
    for (method in unit.findAll(MethodDeclaration::class.java)) {
        val calls = method.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getUseDuration" && it.arguments.isEmpty() }
        if (calls.isEmpty()) continue
        val livingParam = method.parameters.firstOrNull { isLivingType(it.typeAsString) }?.nameAsString
        val fileMasked = maskJavaCommentsAndLiterals(source)
        val livingLocal = livingParam
            ?: method.findAll(VariableDeclarator::class.java).firstOrNull { isLivingType(it.typeAsString) }?.nameAsString
            ?: method.parameters.filter { p ->
                val pname = p.nameAsString
                val ptype = p.typeAsString.substringAfterLast('.').substringBefore('<')
                ptype !in setOf("ItemStack", "Item", "Level", "ServerLevel", "BlockPos", "String", "int", "float", "double", "boolean") &&
                    (method.findAll(MethodCallExpr::class.java).any { mc ->
                        mc.scope.orElse(null)?.toString() == pname && mc.nameAsString in livingCueMethods
                    } || unit.findAll(MethodCallExpr::class.java).any { mc ->
                        val sc = mc.scope.orElse(null)?.toString() ?: return@any false
                        mc.nameAsString in livingCueMethods &&
                            Regex("""\b${Regex.escape(ptype)}\s+${Regex.escape(sc)}\b""").containsMatchIn(fileMasked)
                    })
            }.singleOrNull()?.nameAsString
            ?: continue
        for (call in calls) {
            val scope = call.scope.orElse(null) ?: continue
            val t = typing.typeOf(scope.toString(), offsetOf(scope)) ?: continue
            if (t.substringAfterLast('.') == "ItemStack") {
                call.addArgument(NameExpr(livingLocal))
                changed = true
            }
        }
    }
    return if (changed) LexicalPreservingPrinter.print(unit) else source
}

internal fun StructuralRefactorPass.migrateLegacyBlockEntityLoad(source: String): String {
    if (!source.contains(".load(")) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val typing = SourceValueTypes(this, source)
    val lineStarts = buildList { add(0); source.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }
    fun offsetOf(node: com.github.javaparser.ast.Node): Int =
        node.range.map { lineStarts[it.begin.line - 1] + it.begin.column - 1 }.orElse(0)
    var changed = false
    LexicalPreservingPrinter.setup(unit)
    for (call in unit.findAll(MethodCallExpr::class.java)) {
        if (call.nameAsString != "load" || call.arguments.size != 1) continue
        val scope = call.scope.orElse(null) ?: continue
        val t = typing.typeOf(scope.toString(), offsetOf(scope)) ?: continue
        if (t.substringAfterLast('.') != "BlockEntity") continue
        call.setName("loadWithComponents")
        val regExpr = parser.parseExpression<com.github.javaparser.ast.expr.Expression>("${scope}.getLevel() != null ? ${scope}.getLevel().registryAccess() : net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(net.minecraft.core.registries.BuiltInRegistries.REGISTRY)").result.get()
        call.addArgument(regExpr)
        changed = true
    }
    return if (changed) LexicalPreservingPrinter.print(unit) else source
}

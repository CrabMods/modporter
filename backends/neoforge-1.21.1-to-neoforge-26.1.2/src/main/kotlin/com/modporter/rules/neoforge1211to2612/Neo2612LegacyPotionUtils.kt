package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.modporter.core.transforms.build.BuildSystemPass
import java.nio.file.Path

/** Carry the previous route's potion bridge forward, including its legacy tag and registry-name semantics. */
internal object Neo2612LegacyPotionUtils {
    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        if (!pkg.startsWith("com.modporter.generated.") || !pkg.endsWith(".compat")) return emptyList()
        val helper = unit.getClassByName("LegacyPotionUtils").orElse(null) ?: return emptyList()
        require(pkg == "com.modporter.generated.${Neo2612Datagen().modId(project)}.compat") {
            "Legacy potion bridge is outside the owning mod's compatibility package: $pkg"
        }
        val canonical = requireNotNull(BuildSystemPass::class.java.getResourceAsStream("/compat/LegacyPotionUtils.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
        require(unit.toString() == StaticJavaParser.parse(canonical).toString()) {
            "Legacy potion migration requires the canonical 1.21.1 helper: $pkg.LegacyPotionUtils"
        }

        val empty = helper.getFieldByName("EMPTY").orElseThrow().variables.single().initializer.orElseThrow().asObjectCreationExpr()
        val effectsColor = helper.getMethodsByName("getColor").single { it.getParameter(0).typeAsString == "Collection<MobEffectInstance>" }
        val name = helper.getMethodsByName("getName").single()
        val constructors = listOf("setPotion", "setCustomEffects").map { method ->
            helper.getMethodsByName(method).single().findAll(ObjectCreationExpr::class.java).single { it.type.nameAsString == "PotionContents" }
        }
        val stackTooltip = helper.getMethodsByName("addPotionTooltip").single { it.getParameter(0).typeAsString == "ItemStack" }
        val effectsTooltip = helper.getMethodsByName("addPotionTooltip").single { it !== stackTooltip }

        return listOf({
            empty.addArgument(NullLiteralExpr())
            effectsColor.setBody(StaticJavaParser.parseBlock("{ return PotionContents.getColorOptional(effects).orElse(-13083194) & 0xFFFFFF; }"))
            name.setBody(StaticJavaParser.parseBlock("""{
                if (potion == EMPTY) return prefix + "empty";
                Holder<Potion> holder = BuiltInRegistries.POTION.wrapAsHolder(potion);
                String suffix = holder.value().name();
                if (suffix != null) return prefix + suffix;
                return prefix + holder.unwrapKey().map(key -> key.identifier().getPath()).orElse("empty");
            }"""))
            constructors.forEach { it.addArgument("old.customName()") }
            stackTooltip.setBody(StaticJavaParser.parseBlock("""{
                PotionContents contents = stack.getOrDefault(DataComponents.POTION_CONTENTS, PotionContents.EMPTY);
                PotionContents.addPotionTooltip(contents.getAllEffects(), tooltip::add, factor, 20.0F);
            }"""))
            effectsTooltip.setBody(StaticJavaParser.parseBlock("{ PotionContents.addPotionTooltip(effects, tooltip::add, factor, 20.0F); }"))
        })
    }
}

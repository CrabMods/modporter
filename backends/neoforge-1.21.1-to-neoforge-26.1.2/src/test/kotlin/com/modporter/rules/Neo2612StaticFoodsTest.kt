package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612StaticFoodsTest {
    @TempDir lateinit var temp: Path
    private val pkg = "com.modporter.generated.example.v2612.items"
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also {
        it.parent.createDirectories(); it.writeText(value.trimIndent())
    }

    private data class Plan(val root: Path, val units: List<CompilationUnit>, val dynamic: Neo2612DynamicFoods,
        val sounds: Neo2612EntityEatingSounds, val rule: Neo2612StaticFoods)

    private fun plan(label: String, dynamicHook: Boolean = false, directConversion: Boolean = false,
        staleRawEffects: Boolean = false, constructorOwned: Boolean = false, composed: Boolean = false): Plan {
        val root = temp.resolve(label).createDirectories(); put(root, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api-$label")
        mapOf(
            "net/minecraft/world/level/ItemLike.java" to "package net.minecraft.world.level; public interface ItemLike {}",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/world/entity/LivingEntity.java" to """
                package net.minecraft.world.entity;
                import net.minecraft.world.item.ItemStack; import net.minecraft.world.level.Level; import net.minecraft.world.food.FoodProperties;
                public class LivingEntity { public final ItemStack eat(Level level,ItemStack stack){return stack;} protected ItemStack eat(Level l,ItemStack s,FoodProperties f){return s;} }
            """,
            "net/neoforged/neoforge/common/extensions/IItemStackExtension.java" to """
                package net.neoforged.neoforge.common.extensions;
                public interface IItemStackExtension { default net.minecraft.world.food.FoodProperties getFoodProperties(net.minecraft.world.entity.LivingEntity e){
                    net.minecraft.world.item.ItemStack s=(net.minecraft.world.item.ItemStack)this; return s.getItem().getFoodProperties(s,e); } }
            """,
            "net/minecraft/world/item/ItemStack.java" to """
                package net.minecraft.world.item; public class ItemStack implements net.neoforged.neoforge.common.extensions.IItemStackExtension {
                    private final Item item; public ItemStack(){this(null);} public ItemStack(Item i){item=i;} public Item getItem(){return item;} }
            """,
            "net/neoforged/neoforge/common/extensions/IItemExtension.java" to """
                package net.neoforged.neoforge.common.extensions;
                public interface IItemExtension { default net.minecraft.world.food.FoodProperties getFoodProperties(net.minecraft.world.item.ItemStack s,net.minecraft.world.entity.LivingEntity e){return null;} }
            """,
            "net/minecraft/world/item/Item.java" to """
                package net.minecraft.world.item;
                public class Item implements net.minecraft.world.level.ItemLike,net.neoforged.neoforge.common.extensions.IItemExtension {
                    public Item(Properties p){} public static class Properties { public Properties food(net.minecraft.world.food.FoodProperties f){return this;} }
                }
            """,
            "net/minecraft/world/food/FoodProperties.java" to """
                package net.minecraft.world.food;
                public record FoodProperties(int nutrition,float saturation,boolean canAlwaysEat,float eatSeconds,java.util.Optional<net.minecraft.world.level.ItemLike> usingConvertsTo,java.util.List<PossibleEffect> effects) {
                    public static record PossibleEffect(java.util.function.Supplier<net.minecraft.world.effect.MobEffectInstance> effectSupplier,float probability){}
                    public static class Builder { public Builder nutrition(int n){return this;} public Builder saturationModifier(float n){return this;} public Builder alwaysEdible(){return this;}
                        public Builder fast(){return this;} public Builder effect(java.util.function.Supplier<net.minecraft.world.effect.MobEffectInstance> e,float p){return this;}
                        public Builder usingConvertsTo(net.minecraft.world.level.ItemLike i){return this;} public FoodProperties build(){return null;} }
                }
            """,
            "net/minecraft/world/food/Foods.java" to "package net.minecraft.world.food; public class Foods { public static final FoodProperties BEEF=null,COOKED_BEEF=null; }",
            "net/minecraft/world/food/FoodData.java" to "package net.minecraft.world.food; public class FoodData { public void eat(FoodProperties food){} }",
            "net/minecraft/world/entity/player/Player.java" to """
                package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.LivingEntity {
                    private final net.minecraft.world.food.FoodData food=new net.minecraft.world.food.FoodData(); public net.minecraft.world.food.FoodData getFoodData(){return food;} }
            """,
            "net/minecraft/world/effect/MobEffectInstance.java" to "package net.minecraft.world.effect; public class MobEffectInstance {}",
            "test/DeferredRegister.java" to "package test; public class DeferredRegister<T> { public <I extends T> Object register(String n,java.util.function.Supplier<I> s){return null;} }"
        ).forEach { (name, value) -> put(api, name, value) }
        val source = root.resolve("src/main/java")
        put(source, "example/DirectFood.java", """
            package example;
            import net.minecraft.world.entity.LivingEntity; import net.minecraft.world.entity.player.Player; import net.minecraft.world.food.FoodProperties; import net.minecraft.world.item.*; import net.minecraft.world.level.Level;
            public class DirectFood extends Item {
                public DirectFood(Properties p){super(${if (constructorOwned) "p.food(ProjectFoods.DIRECT)" else "p"});} public ItemStack finishUsingItem(ItemStack stack,Level level,LivingEntity user){return ${if (composed) "identity(user)" else "user"}.eat(level,stack);}
                private LivingEntity identity(LivingEntity value){return value;} private ItemStack identity(ItemStack value){return value;}
                public boolean light(ItemStack stack,LivingEntity user){return ${if (composed) "identity(stack)" else "stack"}.getFoodProperties(null)!=null && ${if (composed) "identity(stack)" else "stack"}.getFoodProperties(user).nutrition()>0;}
                public int full(ItemStack stack,Player user){FoodProperties food=stack.getFoodProperties(user);user.getFoodData().eat(food);${if (staleRawEffects) "java.util.Iterator it=food.effects().iterator(); return it.hasNext()?1:0;" else "return food==null?0:food.effects().size();"}}
            }
        """)
        if (dynamicHook) put(source, "example/HookFood.java", """
            package example;
            import net.minecraft.world.entity.LivingEntity; import net.minecraft.world.food.FoodProperties; import net.minecraft.world.item.*;
            public class HookFood extends Item { public HookFood(Properties p){super(p);}
                @Override public FoodProperties getFoodProperties(ItemStack stack,LivingEntity entity){return new FoodProperties.Builder().nutrition(4).build();}
                public int twice(ItemStack stack,LivingEntity entity){return this.getFoodProperties(stack,null).nutrition()+this.getFoodProperties(stack,entity).nutrition();}
            }
        """)
        val conversion = if (directConversion) ".usingConvertsTo(new Item(new Item.Properties()))" else ""
        if (constructorOwned) put(source, "example/ProjectFoods.java", """
            package example; import net.minecraft.world.food.FoodProperties;
            public class ProjectFoods { public static final FoodProperties DIRECT=new FoodProperties.Builder().nutrition(2)$conversion.build(); }
        """)
        val directCreation = if (constructorOwned) "new DirectFood(new Item.Properties())"
            else "new DirectFood(new Item.Properties().food(new FoodProperties.Builder().nutrition(2)$conversion.build()))"
        put(source, "example/Registry.java", """
            package example; import net.minecraft.world.food.FoodProperties; import net.minecraft.world.item.*; import test.DeferredRegister;
            public class Registry { static final DeferredRegister<Item> REG=new DeferredRegister<>();
                static final Object DIRECT=REG.register("direct",()->$directCreation);
                static final Object UNRELATED=REG.register("other",()->new Item(new Item.Properties().food(new FoodProperties.Builder().nutrition(1).usingConvertsTo(new Item(new Item.Properties())).build())));
                ${if (dynamicHook) "static final Object HOOK=REG.register(\"hook\",()->new HookFood(new Item.Properties().food(new FoodProperties.Builder().nutrition(4).build())));" else ""}
            }
        """)
        val solver = CombinedTypeSolver(); val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source, config)); solver.add(ReflectionTypeSolver())
        val parser = JavaParser(config)
        val units = Files.walk(source).use { stream -> stream.filter { it.extension == "java" }.sorted().map {
            LexicalPreservingPrinter.setup(parser.parse(it).result.orElseThrow())
        }.toList() }
        val mixins = Neo2612GeneratedMixins()
        val dynamic = Neo2612DynamicFoods(root, units, mixins, pkg)
        val sounds = Neo2612EntityEatingSounds(pkg) { "example" }
        val rule = Neo2612StaticFoods(root, units, pkg, dynamic, sounds)
        return Plan(root, units, dynamic, sounds, rule)
    }

    private fun apply(plan: Plan): Map<String, String> {
        val result = linkedMapOf<String, String>()
        for (unit in plan.units) {
            plan.dynamic.plan(unit).forEach { it() }
            val soundActions = mutableListOf<() -> Unit>(); plan.sounds.plan(unit, soundActions); soundActions.forEach { it() }
            plan.rule.plan(unit).forEach { it() }
            val name = unit.primaryTypeName.orElse("unit")
            result[name] = LexicalPreservingPrinter.print(unit)
            assertTrue(JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)).parse(result.getValue(name)).isSuccessful,
                result.getValue(name))
        }
        return result
    }

    private fun parsePrinted(source: String): CompilationUnit {
        val parsed = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)).parse(source)
        assertTrue(parsed.isSuccessful, source)
        return parsed.result.orElseThrow()
    }

    private fun calls(unit: CompilationUnit, owner: String, name: String): List<MethodCallExpr> =
        unit.findAll(MethodCallExpr::class.java).filter { call ->
            call.nameAsString == name && call.scope.orElse(null)?.toString() == owner
        }

    private fun uniqueCall(unit: CompilationUnit, owner: String, name: String, source: String): MethodCallExpr {
        val matches = calls(unit, owner, name)
        assertEquals(1, matches.size, source)
        return matches.single()
    }

    private fun assertSimpleNameArgument(call: MethodCallExpr, index: Int, expected: String, source: String) {
        val argument = call.getArgument(index)
        assertTrue(argument.isNameExpr, source)
        assertEquals(expected, argument.asNameExpr().nameAsString, source)
    }

    private fun assertSimpleNameArguments(call: MethodCallExpr, source: String, vararg expected: String) {
        assertEquals(expected.size, call.arguments.size, source)
        expected.forEachIndexed { index, name -> assertSimpleNameArgument(call, index, name, source) }
    }

    private fun assertNestedNameCallArgument(call: MethodCallExpr, index: Int, nestedName: String,
        nestedArgument: String, source: String) {
        val argument = call.getArgument(index)
        assertTrue(argument.isMethodCallExpr, source)
        val nested = argument.asMethodCallExpr()
        assertFalse(nested.scope.isPresent, source)
        assertEquals(nestedName, nested.nameAsString, source)
        assertSimpleNameArguments(nested, source, nestedArgument)
    }

    @Test fun `printed static callers keep independent light full and source order eat paths`() {
        val plan = plan("printed")
        val printed = apply(plan).getValue("DirectFood")
        val parsed = parsePrinted(printed)
        val foodCalls = calls(parsed, "$pkg.LegacyFoodValues", "food")
        assertEquals(2, foodCalls.size, printed)
        foodCalls.forEach { call -> assertEquals(2, call.arguments.size, printed) }
        val nullFood = foodCalls.single { it.getArgument(1).isNullLiteralExpr }
        assertSimpleNameArgument(nullFood, 0, "stack", printed)
        val entityFood = foodCalls.single { call ->
            val argument = call.getArgument(1)
            argument.isNameExpr && argument.asNameExpr().nameAsString == "user"
        }
        assertSimpleNameArguments(entityFood, printed, "stack", "user")
        val full = uniqueCall(parsed, "$pkg.LegacyFoodValues", "full", printed)
        assertSimpleNameArguments(full, printed, "stack", "user")
        val foodVariable = parsed.findAll(VariableDeclarator::class.java).single { it.nameAsString == "food" }
        assertEquals("$pkg.LegacyFoodProperties", foodVariable.type.toString(), printed)
        assertSame(full, foodVariable.initializer.orElseThrow(), printed)
        val foodDataEat = parsed.findAll(MethodCallExpr::class.java).single { call ->
            val scope = call.scope.orElse(null) as? MethodCallExpr
            call.nameAsString == "eat" && scope?.nameAsString == "getFoodData" &&
                scope.arguments.isEmpty() && scope.scope.orElse(null)?.toString() == "user"
        }
        assertEquals(1, foodDataEat.arguments.size, printed)
        val adaptedFood = foodDataEat.getArgument(0)
        assertTrue(adaptedFood.isMethodCallExpr, printed)
        val asFoodProperties = adaptedFood.asMethodCallExpr()
        assertEquals("asFoodProperties", asFoodProperties.nameAsString, printed)
        assertTrue(asFoodProperties.arguments.isEmpty(), printed)
        assertEquals("food", asFoodProperties.scope.orElse(null)?.toString(), printed)
        val eat = uniqueCall(parsed, "$pkg.LegacyEntityEats", "eat", printed)
        assertSimpleNameArguments(eat, printed, "user", "level", "stack")
        val generated = plan.rule.generated()
        val values = generated.entries.single { it.key.fileName.toString() == "LegacyFoodValues.java" }.value
        assertFalse("LegacyFoodItem" in values, values)
        assertTrue(generated.keys.any { it.fileName.toString() == "LegacyFoodProperties.java" })
        val eats = generated.entries.single { it.key.fileName.toString() == "LegacyEntityEats.java" }.value
        assertTrue("level.getRandom().nextFloat() * 0.1F + 0.9F" in eats, eats)
        assertTrue("entity.getRandom().nextFloat() < effect.probability()" in eats, eats)
        assertTrue("stack.has(DataComponents.USE_REMAINDER)" in eats, eats)
        assertTrue(plan.sounds.generated(plan.root).keys.any { it.fileName.toString() == "LegacyEatingSounds.java" })
    }

    @Test fun `nested planned calls survive static replacements in either action order`() {
        fun render(label: String, renameFirst: Boolean): String {
            val plan = plan(label, composed = true)
            val unit = plan.units.single { it.primaryTypeName.orElse("") == "DirectFood" }
            val nested = unit.findAll(MethodCallExpr::class.java).filter { call ->
                call.nameAsString == "identity" && (call.parentNode.orElse(null) as? MethodCallExpr)?.nameAsString in setOf("getFoodProperties", "eat")
            }
            val rename = { nested.forEach { it.setName("renamed") } }
            val actions = plan.rule.plan(unit)
            if (renameFirst) rename()
            actions.forEach { it() }
            if (!renameFirst) rename()
            return LexicalPreservingPrinter.print(unit)
        }
        for (renameFirst in listOf(false, true)) {
            val printed = render("compose-$renameFirst", renameFirst)
            val parsed = parsePrinted(printed)
            assertEquals(3, parsed.findAll(MethodCallExpr::class.java).count { it.nameAsString == "renamed" }, printed)
            val foodCalls = calls(parsed, "$pkg.LegacyFoodValues", "food")
            assertEquals(2, foodCalls.size, printed)
            foodCalls.forEach { call ->
                assertEquals(2, call.arguments.size, printed)
                assertNestedNameCallArgument(call, 0, "renamed", "stack", printed)
            }
            val eat = uniqueCall(parsed, "$pkg.LegacyEntityEats", "eat", printed)
            assertEquals(3, eat.arguments.size, printed)
            assertNestedNameCallArgument(eat, 0, "renamed", "user", printed)
            assertSimpleNameArgument(eat, 1, "level", printed)
            assertSimpleNameArgument(eat, 2, "stack", printed)
        }
    }

    @Test fun `constructor owned project food field is source bound and admitted`() {
        val plan = plan("constructor-food", constructorOwned = true)
        val printed = apply(plan).getValue("DirectFood")
        val eat = uniqueCall(parsePrinted(printed), "$pkg.LegacyEntityEats", "eat", printed)
        assertSimpleNameArguments(eat, printed, "user", "level", "stack")
    }

    @Test fun `constructor owned project food field keeps conversion refusal`() {
        val plan = plan("constructor-conversion", directConversion = true, constructorOwned = true)
        val direct = plan.units.single { it.primaryTypeName.orElse("") == "DirectFood" }
        val failure = assertFailsWith<IllegalArgumentException> { plan.rule.plan(direct) }
        assertContains(failure.message.orEmpty(), "conversion-free food proof")
    }

    @Test fun `only a conversion on the admitted direct owner refuses`() {
        val plan = plan("conversion", directConversion = true)
        val direct = plan.units.single { it.primaryTypeName.orElse("") == "DirectFood" }
        val before = LexicalPreservingPrinter.print(direct)
        val failure = assertFailsWith<IllegalArgumentException> { plan.rule.plan(direct) }
        assertContains(failure.message.orEmpty(), "direct-eat item")
        assertEquals(before, LexicalPreservingPrinter.print(direct))
    }

    @Test fun `stale raw Pair effects input refuses before full value migration`() {
        val plan = plan("stale-effects", staleRawEffects = true)
        val direct = plan.units.single { it.primaryTypeName.orElse("") == "DirectFood" }
        val failure = assertFailsWith<IllegalArgumentException> { plan.rule.plan(direct) }
        assertContains(failure.message.orEmpty(), "regenerate the 1.21.1 input")
    }

    @Test fun `dynamic values stay virtual and each query remains separate`() {
        val plan = plan("dynamic", dynamicHook = true)
        val printed = apply(plan).getValue("HookFood")
        assertEquals(2, Regex("LegacyFoodValues\\.food\\(").findAll(printed).count(), printed)
        val values = plan.rule.generated().entries.single { it.key.fileName.toString() == "LegacyFoodValues.java" }.value
        assertContains(values, "item instanceof LegacyFoodItem dynamic")
        assertContains(values, "dynamic.getFoodProperties(stack, entity)")
    }

    @Test fun `full effects loops and locals rewrite FoodProperties PossibleEffect to LegacyFoodProperties`() {
        val api = temp.resolve("possible-effects-api")
        val source = temp.resolve("possible-effects-src")
        put(source, "src/main/java/example/EffectsUser.java", """
            package example;
            import java.util.List;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.food.FoodProperties;
            import net.minecraft.world.item.ItemStack;
            class EffectsUser {
                void consume(ItemStack stack, LivingEntity user) {
                    for (FoodProperties.PossibleEffect direct : stack.getFoodProperties(user).effects()) {
                        direct.probability();
                    }
                    FoodProperties food = stack.getFoodProperties(null);
                    List<FoodProperties.PossibleEffect> list = food.effects();
                    for (FoodProperties.PossibleEffect effect : list) {
                        effect.probability();
                    }
                }
            }
        """.trimIndent())
        val effectsProj = temp.resolve("possible-effects-e2e")
        put(effectsProj, "gradle.properties", "mod_id=example\n")
        put(effectsProj, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\n[[mods]]\nmodId=\"example\"\n")
        put(effectsProj, "src/main/java/example/EffectsUser.java", source.resolve("src/main/java/example/EffectsUser.java").readText())
        put(api, "net/minecraft/world/food/FoodProperties.java", """
            package net.minecraft.world.food;
            public class FoodProperties {
                public java.util.List<PossibleEffect> effects() { return java.util.List.of(); }
                public record PossibleEffect(Object effect, float probability) {}
            }
        """.trimIndent())
        put(api, "net/minecraft/world/entity/LivingEntity.java", "package net.minecraft.world.entity; public class LivingEntity {}")
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item {}")
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            import net.neoforged.neoforge.common.extensions.IItemStackExtension;
            public class ItemStack implements IItemStackExtension {}
        """.trimIndent())
        put(api, "net/neoforged/neoforge/common/extensions/IItemStackExtension.java", """
            package net.neoforged.neoforge.common.extensions;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.food.FoodProperties;
            public interface IItemStackExtension { default FoodProperties getFoodProperties(LivingEntity e) { return null; } }
        """.trimIndent())
        val e2eSolver = com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver()
        val e2eConfig = com.github.javaparser.ParserConfiguration()
            .setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(com.github.javaparser.symbolsolver.JavaSymbolSolver(e2eSolver))
        e2eSolver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(api, e2eConfig))
        e2eSolver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(effectsProj.resolve("src/main/java"), e2eConfig))
        e2eSolver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver())
        val context = com.modporter.routes.MigrationEngine.context(
            com.modporter.routes.MigrationRoutes.planner.plan(com.modporter.platforms.PlatformCoordinate("neoforge", "1.21.1"), com.modporter.platforms.PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val result = com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass(
            context = context, configuration = { e2eConfig }, types = { e2eSolver }
        ).apply(effectsProj)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = effectsProj.resolve("src/main/java/example/EffectsUser.java").readText()
        assertFalse(Regex("(?<![A-Za-z0-9_])FoodProperties\\.PossibleEffect").containsMatchIn(out), out)
        assertContains(out, "for ($pkg.LegacyFoodProperties.PossibleEffect direct : $pkg.LegacyFoodValues.full(stack, user).effects())")
        assertContains(out, "List<$pkg.LegacyFoodProperties.PossibleEffect> list = food.effects();")
        assertContains(out, "for ($pkg.LegacyFoodProperties.PossibleEffect effect : list)")
    }

    @Test fun `generated source order eater executes player server client creative copy and rng contracts`() {
        val plan = plan("runtime", dynamicHook = true); apply(plan)
        val sources = temp.resolve("runtime-sources").createDirectories()
        val dynamicGenerated = plan.dynamic.generated(); val staticGenerated = plan.rule.generated()
        for ((path, source) in dynamicGenerated + staticGenerated) {
            if (path.fileName.toString() in setOf("LegacyFoodProperties.java", "LegacyFoodItem.java", "LegacyFoodValues.java", "LegacyEntityEats.java")) {
                put(sources, plan.root.resolve("src/main/java").relativize(path).toString(), source)
            }
        }
        runtimeApi().forEach { (name, source) -> put(sources, name, source) }
        val classes = temp.resolve("runtime-classes").createDirectories(); val diagnostics = ByteArrayOutputStream()
        val files = Files.walk(sources).use { stream -> stream.filter { it.extension == "java" }.map { it.toString() }.toList() }
        val args = listOf("-proc:none", "-d", classes.toString()) + files
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null, diagnostics, diagnostics, *args.toTypedArray()), diagnostics.toString())
        URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            assertEquals("ok", loader.loadClass("probe.Driver").getMethod("verify").invoke(null))
        }
    }

    private fun runtimeApi(): Map<String, String> = mapOf(
        "org/jspecify/annotations/Nullable.java" to "package org.jspecify.annotations; @java.lang.annotation.Target({java.lang.annotation.ElementType.TYPE_USE,java.lang.annotation.ElementType.METHOD,java.lang.annotation.ElementType.PARAMETER}) public @interface Nullable {}",
        "com/google/common/collect/ImmutableList.java" to """
            package com.google.common.collect; public class ImmutableList<T> extends java.util.ArrayList<T> {
                public static <T> Builder<T> builder(){return new Builder<>();} public static class Builder<T>{private final java.util.List<T> v=new java.util.ArrayList<>();
                public Builder<T> add(T x){v.add(x);return this;} public ImmutableList<T> build(){ImmutableList<T> r=new ImmutableList<>();r.addAll(v);return r;}}
            }
        """,
        "probe/Trace.java" to "package probe; public class Trace { public static final java.util.List<String> v=new java.util.ArrayList<>(); public static void add(String x){v.add(x);} public static void clear(){v.clear();} }",
        "net/minecraft/core/component/DataComponentType.java" to "package net.minecraft.core.component; public class DataComponentType<T> {}",
        "net/minecraft/core/component/DataComponents.java" to """
            package net.minecraft.core.component; public class DataComponents { public static final DataComponentType<net.minecraft.world.food.FoodProperties> FOOD=new DataComponentType<>();
            public static final DataComponentType<net.minecraft.world.item.component.Consumable> CONSUMABLE=new DataComponentType<>(); public static final DataComponentType<Object> USE_REMAINDER=new DataComponentType<>(); }
        """,
        "net/minecraft/world/effect/MobEffectInstance.java" to "package net.minecraft.world.effect; public class MobEffectInstance { public final String id; public MobEffectInstance(String x){id=x;} public MobEffectInstance(MobEffectInstance x){id=x.id;} public String toString(){return id;} }",
        "net/minecraft/world/food/FoodConstants.java" to "package net.minecraft.world.food; public class FoodConstants { public static float saturationByModifier(int n,float m){return n*m*2F;} }",
        "net/minecraft/world/food/FoodProperties.java" to "package net.minecraft.world.food; public record FoodProperties(int nutrition,float saturation,boolean canAlwaysEat) {}",
        "net/minecraft/world/item/consume_effects/ConsumeEffect.java" to "package net.minecraft.world.item.consume_effects; public interface ConsumeEffect {}",
        "net/minecraft/world/item/consume_effects/ApplyStatusEffectsConsumeEffect.java" to """
            package net.minecraft.world.item.consume_effects; public record ApplyStatusEffectsConsumeEffect(java.util.List<net.minecraft.world.effect.MobEffectInstance> effects,float probability) implements ConsumeEffect {}
        """,
        "net/minecraft/world/item/component/Consumable.java" to """
            package net.minecraft.world.item.component; public record Consumable(float consumeSeconds,java.util.List<net.minecraft.world.item.consume_effects.ConsumeEffect> onConsumeEffects) {}
        """,
        "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
        "net/minecraft/world/item/ItemStack.java" to """
            package net.minecraft.world.item; public class ItemStack { private final Item item; public int count; private final java.util.Map<Object,Object> c=new java.util.HashMap<>();
            public ItemStack(Item i,int n){item=i;count=n;} public Item getItem(){return item;} public <T> T get(net.minecraft.core.component.DataComponentType<T> k){return (T)c.get(k);}
            public boolean has(net.minecraft.core.component.DataComponentType<?> k){return c.containsKey(k);} public <T> ItemStack set(net.minecraft.core.component.DataComponentType<T> k,T v){c.put(k,v);return this;}
            public void consume(int n,net.minecraft.world.entity.LivingEntity e){probe.Trace.add("consume:"+count+":"+e.hasInfiniteMaterials());if(!e.hasInfiniteMaterials())count=Math.max(0,count-n);}
            public ItemStack copy(){ItemStack s=new ItemStack(item,count);s.c.putAll(c);return s;} public String toString(){return "stack("+count+")";} }
        """,
        "net/minecraft/util/RandomSource.java" to """
            package net.minecraft.util; public class RandomSource { private final String name; private final java.util.ArrayDeque<Float> q=new java.util.ArrayDeque<>();
            public RandomSource(String n,float...v){name=n;for(float x:v)q.add(x);} public float nextFloat(){float x=q.isEmpty()?0F:q.remove();probe.Trace.add(name+":"+x);return x;} }
        """,
        "net/minecraft/sounds/SoundEvent.java" to "package net.minecraft.sounds; public record SoundEvent(String id) {}",
        "net/minecraft/sounds/SoundEvents.java" to "package net.minecraft.sounds; public class SoundEvents { public static final SoundEvent PLAYER_BURP=new SoundEvent(\"burp\"); }",
        "net/minecraft/sounds/SoundSource.java" to "package net.minecraft.sounds; public enum SoundSource { PLAYERS,NEUTRAL }",
        "net/minecraft/world/level/Level.java" to """
            package net.minecraft.world.level; public class Level { private final boolean client; public final net.minecraft.util.RandomSource random;
            public Level(boolean c,float...v){client=c;random=new net.minecraft.util.RandomSource("levelRng",v);} public boolean isClientSide(){return client;}
            public net.minecraft.util.RandomSource getRandom(){return random;}
            public void playSound(Object p,double x,double y,double z,net.minecraft.sounds.SoundEvent s,net.minecraft.sounds.SoundSource src,float volume,float pitch){probe.Trace.add("sound:"+s.id()+":"+src);} }
        """,
        "net/minecraft/world/level/gameevent/GameEvent.java" to "package net.minecraft.world.level.gameevent; public class GameEvent { public static final GameEvent EAT=new GameEvent(); }",
        "net/minecraft/world/entity/LivingEntity.java" to """
            package net.minecraft.world.entity; public class LivingEntity { protected final net.minecraft.world.level.Level level; private final net.minecraft.util.RandomSource random; public final String kind;
            public LivingEntity(String k,net.minecraft.world.level.Level l,float...v){kind=k;level=l;random=new net.minecraft.util.RandomSource("entityRng",v);} public net.minecraft.world.level.Level level(){return level;}
            public net.minecraft.util.RandomSource getRandom(){return random;} public boolean hasInfiniteMaterials(){return false;} public double getX(){return 0;}public double getY(){return 0;}public double getZ(){return 0;}
            public void addEffect(net.minecraft.world.effect.MobEffectInstance e){probe.Trace.add("effect:"+e);} public void gameEvent(net.minecraft.world.level.gameevent.GameEvent e){probe.Trace.add("event");} }
        """,
        "net/minecraft/world/entity/player/FoodData.java" to "package net.minecraft.world.entity.player; public class FoodData { public void eat(net.minecraft.world.food.FoodProperties f){probe.Trace.add(\"food:\"+f.nutrition());} }",
        "net/minecraft/world/entity/player/Player.java" to """
            package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.LivingEntity { private final FoodData food=new FoodData(); private final boolean creative;
            public Player(String k,net.minecraft.world.level.Level l,boolean c,float...v){super(k,l,v);creative=c;} public FoodData getFoodData(){return food;}
            public void awardStat(Object s){probe.Trace.add("stat");} @Override public boolean hasInfiniteMaterials(){return creative;} }
        """,
        "net/minecraft/server/level/ServerPlayer.java" to """
            package net.minecraft.server.level; public class ServerPlayer extends net.minecraft.world.entity.player.Player { public ServerPlayer(net.minecraft.world.level.Level l,boolean c,float...v){super("serverPlayer",l,c,v);} }
        """,
        "net/minecraft/stats/Stats.java" to "package net.minecraft.stats; public class Stats { public static final Used ITEM_USED=new Used(); public static class Used { public Object get(Object i){return i;} } }",
        "net/minecraft/advancements/CriteriaTriggers.java" to "package net.minecraft.advancements; public class CriteriaTriggers { public static final Consume CONSUME_ITEM=new Consume(); public static class Consume { public void trigger(net.minecraft.server.level.ServerPlayer p,net.minecraft.world.item.ItemStack s){probe.Trace.add(\"criterion\");} } }",
        "$pkg/LegacyUseEffectItem.java" to "package $pkg; public interface LegacyUseEffectItem {}",
        "$pkg/LegacyEatingSounds.java" to "package $pkg; public class LegacyEatingSounds { public static net.minecraft.sounds.SoundEvent getEatingSound(net.minecraft.world.entity.LivingEntity e,net.minecraft.world.item.ItemStack s){return new net.minecraft.sounds.SoundEvent(\"eat\");} }",
        "probe/Driver.java" to runtimeDriver()
    )

    private fun runtimeDriver() = """
        package probe;
        import $pkg.*; import net.minecraft.core.component.DataComponents; import net.minecraft.server.level.ServerPlayer; import net.minecraft.world.effect.MobEffectInstance;
        import net.minecraft.world.entity.LivingEntity; import net.minecraft.world.entity.player.Player; import net.minecraft.world.item.*; import net.minecraft.world.level.Level;
        public class Driver {
            static class DynamicItem extends Item implements LegacyFoodItem { int calls; final LegacyFoodProperties food; DynamicItem(LegacyFoodProperties f){food=f;}
                public LegacyFoodProperties getFoodProperties(ItemStack s,LivingEntity e){calls++;Trace.add("query:"+(e==null?"null":e.kind));return food;} }
            static class TracingStack extends ItemStack { TracingStack(Item i,int n){super(i,n);} @Override public Item getItem(){Trace.add("getItem");return super.getItem();} }
            static ItemStack receiver(ItemStack stack){Trace.add("receiver");return stack;} static LivingEntity entityArg(LivingEntity entity){Trace.add("entityArg");return entity;}
            static Level levelArg(Level level){Trace.add("arg:level");return level;} static ItemStack stackArg(ItemStack stack){Trace.add("arg:stack");return stack;}
            static LegacyFoodProperties food(){return new LegacyFoodProperties(4,0.8F,false,1.6F,java.util.List.of(
                new LegacyFoodProperties.PossibleEffect(()->{Trace.add("supplier:A");return new MobEffectInstance("A");},0.5F),
                new LegacyFoodProperties.PossibleEffect(()->{Trace.add("supplier:B");return new MobEffectInstance("B");},0.5F)));}
            static void equal(String expected){String actual=String.join(",",Trace.v);if(!expected.equals(actual))throw new AssertionError("expected="+expected+" actual="+actual);}
            public static String verify(){
                DynamicItem item=new DynamicItem(food());ItemStack queryStack=new ItemStack(item,2);Level ql=new Level(false);LivingEntity qe=new LivingEntity("entity",ql);
                Trace.clear();LegacyFoodValues.food(item,queryStack,null);LegacyFoodValues.food(item,queryStack,qe);equal("query:null,query:entity");if(item.calls!=2)throw new AssertionError("queries="+item.calls);
                TracingStack traced=new TracingStack(item,2);Trace.clear();LegacyFoodValues.food(receiver(traced),entityArg(qe));equal("receiver,entityArg,getItem,query:entity");
                Trace.clear();try{LegacyFoodValues.food((ItemStack)null,entityArg(qe));throw new AssertionError("null stack");}catch(NullPointerException expected){equal("entityArg");}
                item.calls=0;Level server=new Level(false,0.2F,0.7F);LivingEntity entity=new LivingEntity("entity",server,0.1F,0.9F);ItemStack stack=new ItemStack(item,2);
                Trace.clear();try{LegacyEntityEats.eat(null,levelArg(server),stackArg(stack));throw new AssertionError("null entity");}catch(NullPointerException expected){equal("arg:level,arg:stack");}
                Trace.clear();ItemStack result=LegacyEntityEats.eat(entity,server,stack);if(result!=stack||stack.count!=1)throw new AssertionError("nonplayer stack");
                equal("query:entity,levelRng:0.2,levelRng:0.7,sound:eat:NEUTRAL,entityRng:0.1,supplier:A,effect:A,entityRng:0.9,consume:2:false,event");
                Level playerLevel=new Level(false,0.3F,0.4F,0.8F);ServerPlayer player=new ServerPlayer(playerLevel,false,0.2F,0.7F);ItemStack playerStack=new ItemStack(item,1);
                Trace.clear();LegacyEntityEats.eat(player,playerLevel,playerStack);if(playerStack.count!=0)throw new AssertionError("player count");
                equal("query:serverPlayer,food:4,stat,levelRng:0.3,sound:burp:PLAYERS,criterion,levelRng:0.4,levelRng:0.8,sound:eat:NEUTRAL,entityRng:0.2,supplier:A,effect:A,entityRng:0.7,consume:1:false,event");
                Level client=new Level(true,0F,0F,0F);Player clientPlayer=new Player("clientPlayer",client,false,0F);ItemStack clientStack=new ItemStack(item,2);Trace.clear();LegacyEntityEats.eat(clientPlayer,client,clientStack);
                if(Trace.v.stream().anyMatch(x->x.startsWith("effect:")||x.startsWith("supplier:")||x.startsWith("entityRng:")))throw new AssertionError(Trace.v.toString());
                Level creativeLevel=new Level(false,0F,0F,0F);Player creative=new Player("creative",creativeLevel,true,1F,1F);ItemStack creativeStack=new ItemStack(item,2);Trace.clear();LegacyEntityEats.eat(creative,creativeLevel,creativeStack);if(creativeStack.count!=2)throw new AssertionError("creative");
                ItemStack original=new ItemStack(item,2),copy=original.copy();Level copyLevel=new Level(false,0F,0F);LivingEntity copyEntity=new LivingEntity("copy",copyLevel,1F,1F);Trace.clear();LegacyEntityEats.eat(copyEntity,copyLevel,copy);if(original.count!=2||copy.count!=1)throw new AssertionError("copy");
                ItemStack remainder=new ItemStack(item,1).set(DataComponents.USE_REMAINDER,new Object());Trace.clear();try{LegacyEntityEats.eat(entity,server,remainder);throw new AssertionError("remainder");}
                catch(IllegalStateException expected){equal("query:entity");} return "ok";
            }
        }
    """
}

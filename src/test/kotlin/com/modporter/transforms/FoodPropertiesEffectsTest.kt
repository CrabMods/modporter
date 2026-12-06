package com.modporter.transforms

import com.modporter.core.transforms.structural.FoodPropertiesEffects
import com.modporter.core.transforms.structural.StructuralRefactorPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.net.URLClassLoader
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class FoodPropertiesEffectsTest {
    @TempDir lateinit var temp: Path

    @Test
    fun `raw iterator keeps eager nullable supplier results before client random checks and explicit effect copies`() {
        val source = """
            package example;
            import com.mojang.datafixers.util.Pair;
            import java.util.Iterator;
            import net.minecraft.world.effect.MobEffectInstance;
            import net.minecraft.world.food.FoodProperties;
            public class RawEffects {
                public static void consume(FoodProperties food, boolean client) {
                    int modporterFoodEffect = 7;
                    Iterator iterator = food.getEffects() /* retain iterator */.iterator();
                    probe.Trace.add("loop");
                    while(iterator.hasNext()) {
                        Pair<MobEffectInstance, Float> pair = (Pair)iterator.next();
                        if(!client && pair.getFirst()!=null && probe.Trace.random() < (Float)pair.getSecond()) {
                            probe.Trace.accept(new MobEffectInstance((MobEffectInstance)pair.getFirst()));
                        }
                    }
                }
            }
        """.trimIndent()
        val migrated = FoodPropertiesEffects.migrate(StructuralRefactorPass(), source)
        assertTrue(migrated.contains("modporterFoodEffect1 ->"), migrated)
        assertTrue(migrated.contains("effectSupplier() != null"), migrated)
        assertTrue(migrated.contains("effectSupplier().get()"), migrated)
        assertTrue(migrated.contains("collect(java.util.stream.Collectors.toList())"), migrated)
        assertEquals(1, Regex("retain iterator").findAll(migrated).count(), migrated)
        assertTrue(migrated.contains("pair.getFirst()!=null"), migrated)
        assertTrue(migrated.contains("new MobEffectInstance((MobEffectInstance)pair.getFirst())"), migrated)
        assertEquals(migrated, FoodPropertiesEffects.migrate(StructuralRefactorPass(), migrated))
        val wildcard = FoodPropertiesEffects.migrate(StructuralRefactorPass(), source.replace("import java.util.Iterator;", "import java.util.*;"))
        assertTrue(wildcard.contains("effectSupplier().get()"), wildcard)
        val before = runRaw(false, source)
        val after = runRaw(true, migrated)
        assertEquals(before, after)
        assertTrue(after.contains("before,supplier:a,supplier:null,supplier:b,supplier:c,loop"), after)
        assertTrue(after.contains("before,supplier:a,supplier:null,supplier:b,threw"), after)
        assertTrue(after.contains("copy:a,accept:a"), after)
    }

    @Test
    fun `raw iterator Pair escaping the value-only contract refuses instead of retaining a runtime cast failure`() {
        val source = """
            import java.util.Iterator;
            import com.mojang.datafixers.util.Pair;
            import net.minecraft.world.effect.MobEffectInstance;
            import net.minecraft.world.food.FoodProperties;
            class Escape {
                void retain(Object pair) {}
                void run(FoodProperties food) {
                    Iterator it = food.getEffects().iterator();
                    while(it.hasNext()) {Pair<MobEffectInstance, Float> pair = (Pair)it.next();retain(pair);}
                }
            }
        """.trimIndent()
        val error = assertFailsWith<IllegalArgumentException> { FoodPropertiesEffects.migrate(StructuralRefactorPass(), source) }
        assertTrue(error.message.orEmpty().contains("iterator element escapes"), error.message)
    }

    private fun runRaw(target: Boolean, source: String): String {
        val root = temp.resolve(if (target) "target" else "source").createDirectories()
        val files = mutableMapOf(
            "example/RawEffects.java" to source,
            "com/mojang/datafixers/util/Pair.java" to """
                package com.mojang.datafixers.util;
                public record Pair<F,S>(F first,S second) {
                    public static <F,S> Pair<F,S> of(F first,S second){return new Pair<>(first,second);}
                    public F getFirst(){return first;} public S getSecond(){return second;}
                }
            """,
            "net/minecraft/world/effect/MobEffectInstance.java" to """
                package net.minecraft.world.effect;
                public class MobEffectInstance {
                    public final String id;
                    public MobEffectInstance(String id){this.id=id;}
                    public MobEffectInstance(MobEffectInstance effect){this.id=effect.id;probe.Trace.add("copy:"+id);}
                }
            """,
            "probe/Trace.java" to """
                package probe;
                public class Trace {
                    public static final java.util.List<String> entries=new java.util.ArrayList<>();
                    public static void add(String text){entries.add(text);}
                    public static float random(){add("random");return 0.25F;}
                    public static void accept(net.minecraft.world.effect.MobEffectInstance effect){add("accept:"+effect.id);}
                }
            """,
            "probe/Driver.java" to """
                package probe;
                public class Driver {
                    public static String run(){
                        java.util.List<String> results=new java.util.ArrayList<>();int cases=0;
                        for(boolean client:new boolean[]{false,true})for(boolean throwing:new boolean[]{false,true})
                        for(float chance:new float[]{-1.0F,0.0F,1.0F,Float.NaN,Float.POSITIVE_INFINITY}){
                            Trace.entries.clear();var food=net.minecraft.world.food.FoodProperties.create(chance,throwing);
                            Trace.add("before");try{example.RawEffects.consume(food,client);}catch(IllegalStateException expected){Trace.add("threw");}
                            results.add(client+":"+throwing+":"+chance+":"+String.join(",",Trace.entries));cases++;
                        }
                        if(cases!=20)throw new AssertionError(cases);return String.join("\n",results);
                    }
                }
            """
        )
        val values = """
            java.util.List<java.util.function.Supplier<net.minecraft.world.effect.MobEffectInstance>> suppliers=java.util.Arrays.asList(
                ()->{probe.Trace.add("supplier:a");return new net.minecraft.world.effect.MobEffectInstance("a");},
                ()->{probe.Trace.add("supplier:null");return null;},null,
                ()->{probe.Trace.add("supplier:b");if(throwing)throw new IllegalStateException("supplier");return new net.minecraft.world.effect.MobEffectInstance("b");},
                ()->{probe.Trace.add("supplier:c");return new net.minecraft.world.effect.MobEffectInstance("c");});
        """
        files["net/minecraft/world/food/FoodProperties.java"] = if (target) """
            package net.minecraft.world.food;
            public record FoodProperties(java.util.List<PossibleEffect> effects) {
                public record PossibleEffect(java.util.function.Supplier<net.minecraft.world.effect.MobEffectInstance> effectSupplier,float probability) {
                    public net.minecraft.world.effect.MobEffectInstance effect(){return new net.minecraft.world.effect.MobEffectInstance(effectSupplier.get());}
                }
                public static FoodProperties create(float chance,boolean throwing){
                    $values
                    return new FoodProperties(suppliers.stream().map(s->new PossibleEffect(s,chance)).toList());
                }
            }
        """ else """
            package net.minecraft.world.food;
            import com.mojang.datafixers.util.Pair;
            import net.minecraft.world.effect.MobEffectInstance;
            public record FoodProperties(java.util.List<Pair<java.util.function.Supplier<MobEffectInstance>,Float>> values) {
                // Forge 47.3.0 FoodProperties.java.patch m_38749_ body.
                public java.util.List<Pair<MobEffectInstance,Float>> getEffects(){
                    return values.stream().map(pair->Pair.of(pair.getFirst()!=null?pair.getFirst().get():null,pair.getSecond())).collect(java.util.stream.Collectors.toList());
                }
                public static FoodProperties create(float chance,boolean throwing){
                    $values
                    return new FoodProperties(suppliers.stream().map(s->Pair.of(s,chance)).toList());
                }
            }
        """
        val paths = files.map { (name, text) -> root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }.toString() }
        val classes = root.resolve("classes").createDirectories(); val errors = java.io.ByteArrayOutputStream()
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, errors, errors,
            *(listOf("-proc:none", "-d", classes.toString()) + paths).toTypedArray()), errors.toString())
        return URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { it.loadClass("probe.Driver").getMethod("run").invoke(null) as String }
    }

    @Test
    fun `typed food effect loops preserve probability calls and one explicit copy`() {
        val source = """
            package example;
            import com.mojang.datafixers.util.Pair;
            import java.util.List;
            import net.minecraft.world.effect.MobEffectInstance;
            import net.minecraft.world.food.FoodProperties;
            import net.minecraft.world.item.alchemy.Potion;
            class Effects {
                static void apply(MobEffectInstance effect) {}
                static void consume(FoodProperties food, Potion potion,
                        List<Pair<MobEffectInstance, Float>> unrelated) {
                    for (Pair<MobEffectInstance, Float> effect : food.getEffects()) {
                        if (effect.getSecond() > 0.0F)
                            apply(new MobEffectInstance(effect.getFirst()));
                    }
                    for (Pair<MobEffectInstance, Float> pair : unrelated)
                        apply(new MobEffectInstance(pair.getFirst()));
                    potion.getEffects();
                }
            }
        """.trimIndent()

        val migrated = FoodPropertiesEffects.migrate(StructuralRefactorPass(), source)
        assertTrue(migrated.contains(
            "FoodProperties.PossibleEffect effect : food.effects()"
        ), migrated)
        assertTrue(migrated.contains("effect.probability() > 0.0F"), migrated)
        assertTrue(migrated.contains("apply(effect.effect())"), migrated)
        assertFalse(migrated.contains("new MobEffectInstance(effect.effect())"), migrated)
        assertFalse(migrated.contains("effect.getFirst()"), migrated)
        assertFalse(migrated.contains("effect.getSecond()"), migrated)
        assertTrue(migrated.contains(
            "for (Pair<MobEffectInstance, Float> pair : unrelated)"
        ), migrated)
        assertTrue(migrated.contains("new MobEffectInstance(pair.getFirst())"), migrated)
        assertTrue(migrated.contains("potion.getEffects()"), migrated)
        assertEquals(1, migrated.windowed("effect.effect()".length).count { it == "effect.effect()" })
        assertEquals(1, migrated.windowed("effect.probability()".length).count { it == "effect.probability()" })
        assertEquals(migrated, FoodPropertiesEffects.migrate(StructuralRefactorPass(), migrated))
    }

    @Test
    fun `unsafe first value escape leaves the typed loop fail closed`() {
        val source = """
            package example;
            import com.mojang.datafixers.util.Pair;
            import net.minecraft.world.effect.MobEffectInstance;
            import net.minecraft.world.food.FoodProperties;
            class Effects {
                static void retain(MobEffectInstance effect) {}
                static void consume(FoodProperties food) {
                    for (Pair<MobEffectInstance, Float> effect : food.getEffects())
                        retain(effect.getFirst());
                }
            }
        """.trimIndent()

        val migrated = FoodPropertiesEffects.migrate(StructuralRefactorPass(), source)
        assertTrue(migrated.contains(
            "for (Pair<MobEffectInstance, Float> effect : food.effects())"
        ), migrated)
        assertTrue(migrated.contains("retain(effect.getFirst())"), migrated)
        assertFalse(migrated.contains("PossibleEffect"), migrated)
    }

    @Test
    fun `only target food property methods and canonical copy constructors are admitted`() {
        val source = """
            package example;
            import com.mojang.datafixers.util.Pair;
            import net.minecraft.world.food.FoodProperties;
            import net.minecraft.world.item.ItemStack;
            class Effects {
                static final class CustomFoodAccess {
                    FoodProperties getFoodProperties(ItemStack stack, Object entity) { return null; }
                }
                static final class MobEffectInstance {
                    MobEffectInstance(net.minecraft.world.effect.MobEffectInstance effect) {}
                }
                static void custom(CustomFoodAccess access, ItemStack stack) {
                    for (Pair<net.minecraft.world.effect.MobEffectInstance, Float> effect
                            : access.getFoodProperties(stack, null).getEffects())
                        new net.minecraft.world.effect.MobEffectInstance(effect.getFirst());
                }
                static void shadow(FoodProperties food) {
                    for (Pair<net.minecraft.world.effect.MobEffectInstance, Float> effect : food.getEffects())
                        new MobEffectInstance(effect.getFirst());
                }
            }
        """.trimIndent()

        val migrated = FoodPropertiesEffects.migrate(StructuralRefactorPass(), source)
        assertTrue(migrated.contains(
            "Pair<net.minecraft.world.effect.MobEffectInstance, Float> effect"
        ), migrated)
        assertTrue(migrated.contains(
            "access.getFoodProperties(stack, null).effects()"
        ), migrated)
        assertTrue(migrated.contains(
            "new net.minecraft.world.effect.MobEffectInstance(effect.getFirst())"
        ), migrated)
        assertTrue(migrated.contains("new MobEffectInstance(effect.getFirst())"), migrated)
        assertFalse(migrated.contains("PossibleEffect"), migrated)
        assertFalse(migrated.contains("effect.effect()"), migrated)
    }
}

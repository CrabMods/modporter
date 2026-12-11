package com.modporter.rules.forge1182to1192;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import javax.tools.ToolProvider;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/** Synthesized classes test only the source binder; actual Forge semantics are tested separately. */
final class SharedDurabilityBindingTest {
    @TempDir Path work;

    private static final String CALLER="""
            import java.util.Random;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.item.enchantment.Enchantments;
            class Caller {
              boolean fire() {
                final var stack = new ItemStack(Items.IRON_HELMET);
                final Random rng = new Random(19L);
                stack.enchant(Enchantments.UNBREAKING, 2);
                return stack.hurt(5, /* original */ rng, null);
              }
            }
            """;

    @Test void knownStockAndSeededFinalLocalsBindWithExactArguments() throws Exception {
        var sdk=sdk();
        var hits=prove(sdk,"old",CALLER,false);
        assertEquals(1,hits.size());
        var hit=hits.get(0);
        assertEquals("stack.hurt(",hit.before());
        assertEquals(List.of("stack","5","rng","null"),List.of(hit.stack(),hit.amount(),hit.random(),hit.player()));
        var post=CALLER.replace(hit.before(),hit.replacement());
        assertTrue(post.contains("/* original */ rng"));
        var target=prove(sdk,"target",post,true);
        assertEquals(1,target.size());
        assertEquals("rng",target.get(0).random());
    }

    @Test void nullCustomRandomAndUnknownItemsAreNotEligible() throws Exception {
        var sdk=sdk();
        assertThrows(IllegalArgumentException.class,()->prove(sdk,"null",CALLER.replace("new Random(19L)","null"),false));
        assertThrows(IllegalArgumentException.class,()->prove(sdk,"override",CALLER.replace("new Random(19L)","new Random(19L) {}"),false));
        assertThrows(IllegalArgumentException.class,()->prove(sdk,"unknown",CALLER.replace("IRON_HELMET","STICK"),false));
    }

    @Test void noGeneralItemsOrEscapes() throws Exception {
        var sdk=sdk();
        assertThrows(IllegalArgumentException.class,()->prove(sdk,"escape",CALLER.replace("return stack.hurt","java.util.Objects.hash(stack); return stack.hurt"),false));
        assertThrows(IllegalArgumentException.class,()->prove(sdk,"reassign",CALLER.replace("final Random","Random"),false));
        assertThrows(IllegalArgumentException.class,()->prove(sdk,"nullable",CALLER.replace("new ItemStack(Items.IRON_HELMET)","(ItemStack)null"),false));
    }

    private List<SharedDurabilityBinding.Site> prove(Path sdk,String rel,String source,boolean modern)throws Exception {
        var root=Files.createDirectory(work.resolve(rel));
        Files.writeString(root.resolve("Caller.java"),source);
        var fingerprint=HistoricJavaAttribution.freezeAnchored(root);
        return HistoricJavaAttribution.compile(root,List.of(sdk),fingerprint,true,"durability binding fixture",
            units->SharedDurabilityBinding.prove(units,modern));
    }

    private Path sdk() throws Exception {
        var sdk=Files.createDirectory(work.resolve("sdk"));
        var source=Files.createDirectory(work.resolve("standins"));
        var args=new ArrayList<>(List.of("--release","17","-d",sdk.toString()));
        add(source,args,"ItemLike","package net.minecraft.world.level; public interface ItemLike {}");
        add(source,args,"Items","""
            package net.minecraft.world.item;
            import net.minecraft.world.level.ItemLike;
            public final class Items {
                public static final ItemLike IRON_HELMET=new ItemLike(){};
                public static final ItemLike STICK=new ItemLike(){};
            }
            """);
        add(source,args,"ServerPlayer","package net.minecraft.server.level; public class ServerPlayer {}");
        add(source,args,"Enchantment","package net.minecraft.world.item.enchantment; public class Enchantment {}");
        add(source,args,"Enchantments","""
            package net.minecraft.world.item.enchantment;
            public final class Enchantments { public static final Enchantment UNBREAKING=new Enchantment(); }
            """);
        add(source,args,"ItemStack","""
            package net.minecraft.world.item;
            import java.util.Random;
            import net.minecraft.server.level.ServerPlayer;
            import net.minecraft.world.level.ItemLike;
            import net.minecraft.world.item.enchantment.Enchantment;
            public final class ItemStack {
              public ItemStack(ItemLike item) {}
              public void enchant(Enchantment e,int n) {}
              public boolean hurt(int n,Random r,ServerPlayer p) { return false; }
            }
            """);
        add(source,args,"LegacyItemDamage","""
            package com.modporter.compat.forge1192.durability;
            import java.util.Random;
            import net.minecraft.world.item.ItemStack;
            public final class LegacyItemDamage {
                public static boolean hurt(ItemStack i,int n,Random r,Void p){return false;}
            }
            """);
        assertEquals(0,ToolProvider.getSystemJavaCompiler().run(null,null,null,args.toArray(String[]::new)));
        return sdk;
    }
    private static void add(Path source,List<String> args,String name,String s)throws Exception{
        args.add(Files.writeString(source.resolve(name+".java"),s).toString());
    }
}

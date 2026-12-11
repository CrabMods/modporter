package com.modporter.rules.forge1182to1192;

import com.sun.source.util.JavacTask;
import com.sun.source.util.Trees;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.*;
import java.net.URI;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.*;

import static org.junit.jupiter.api.Assertions.*;

final class ForgeStrictNbtPredicateProfileTest {
    @TempDir Path temp;

    @Test void digestOfForeignJarDoesNotAuthorizeCompilerRole() throws Exception {
        var jar=temp.resolve("claim.jar");
        try(var out=new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry("net/minecraft/world/item/Items.class"));
            out.write(new byte[]{1,2,3});
            out.closeEntry();
        }
        var tsv=temp.resolve("physical.tsv");
        Files.writeString(tsv,sha(jar)+"\t"+jar.toRealPath()+"\n");
        var fail=assertThrows(IllegalArgumentException.class,
            ()->StrictNbtPredicateRoleClasspath.admit(tsv.toRealPath(),sha(tsv),true));
        assertTrue(fail.getMessage().contains("precedence"));
    }

    @Test void sameTypeNameInAuthoredSourceDoesNotAuthorizeEdits() throws Exception {
        var java=ToolProvider.getSystemJavaCompiler();
        var ds=new DiagnosticCollector<JavaFileObject>();
        try(var files=java.getStandardFileManager(ds,null,null)) {
            var app=source("Use", """
                import net.minecraftforge.common.crafting.NBTIngredient;
                class Use { boolean inspect(){return NBTIngredient.of(null).test(null);} }
                """);
            var shadow=source("net/minecraftforge/common/crafting/NBTIngredient", """
                package net.minecraftforge.common.crafting;
                public class NBTIngredient {
                    public static NBTIngredient of(Object argument){return new NBTIngredient();}
                    public boolean test(Object argument){return true;}
                }
                """);
            var task=(JavacTask)java.getTask(null,files,ds,List.of("--release","17","-proc:none"),null,List.of(app,shadow));
            var parsed=task.parse();
            task.analyze();
            assertTrue(ds.getDiagnostics().stream().noneMatch(d->d.getKind()==Diagnostic.Kind.ERROR));
            var trees=Trees.instance(task);
            var units=new ArrayList<HistoricJavaAttribution.Unit>();
            for(var tree:parsed) {
                var source=tree.getSourceFile();
                units.add(new HistoricJavaAttribution.Unit(tree,trees,task.getTypes(),task.getElements(),
                    source.getName(),"unit-test",source.getCharContent(true).toString()));
            }
            assertTrue(TypedStrictNbtPredicateReview.inspect(units,false).isEmpty());
        }
    }

    @Test void localPreparationRequiresDominatingNativeMutationsAndNoEscape() throws Exception {
        // Synthetic declarations are for the AST lifetime proof only. The physical
        // compiler-role test above independently rejects non-publisher operands.
        var compiler=ToolProvider.getSystemJavaCompiler();
        var types=Files.createDirectory(temp.resolve("closed-scope-test-binaries"));
        var fixture=List.of(
            source("net/minecraft/world/level/ItemLike",
                "package net.minecraft.world.level; public interface ItemLike {}"),
            source("net/minecraft/nbt/CompoundTag",
                "package net.minecraft.nbt; public final class CompoundTag {}"),
            source("net/minecraft/world/item/Item",
                "package net.minecraft.world.item; public final class Item implements net.minecraft.world.level.ItemLike {}"),
            source("net/minecraft/world/item/Items",
                "package net.minecraft.world.item; public final class Items { public static final Item TEST=new Item(); }"),
            source("net/minecraft/world/item/ItemStack",
                "package net.minecraft.world.item; public final class ItemStack { public ItemStack(net.minecraft.world.level.ItemLike i) {} public void setTag(net.minecraft.nbt.CompoundTag t) {} public void setDamageValue(int n) {} }"),
            source("net/minecraftforge/common/crafting/NBTIngredient",
                "package net.minecraftforge.common.crafting; public final class NBTIngredient { public static NBTIngredient of(net.minecraft.world.item.ItemStack s){return null;} public boolean test(net.minecraft.world.item.ItemStack s){return false;} }")
        );
        var errors=new DiagnosticCollector<JavaFileObject>();
        try(var manager=compiler.getStandardFileManager(errors,null,null)) {
            assertTrue(compiler.getTask(null,manager,errors,List.of("--release","17","-proc:none","-d",types.toString()),null,fixture).call(),
                errors.getDiagnostics().toString());
        }
        var positive="""
            import net.minecraftforge.common.crafting.NBTIngredient;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            import net.minecraft.nbt.CompoundTag;
            class Probe {
                boolean matches(CompoundTag required, CompoundTag present) {
                    var first=new ItemStack(Items.TEST);
                    first.setTag(required);
                    var second=new ItemStack(Items.TEST);
                    second.setTag(present);
                    second.setDamageValue(4);
                    return NBTIngredient.of(first).test(second);
                }
            }
            """;
        var good=inspectTestScope(compiler,types,positive);
        assertEquals(1,good.size());
        assertTrue(good.get(0).accepted());
        assertEquals(2,good.get(0).edits().size());
        for(var bad:List.of(positive.replace("first.setTag(required);","if(present!=null) first.setTag(required);"),
            positive.replace("return NBTIngredient","ItemStack escaped=second; return NBTIngredient"),
            positive.replace("return NBTIngredient.of(first).test(second);",
                "return java.util.Optional.of(required).map(t->NBTIngredient.of(first).test(second)).orElse(false);"))) {
            var held=inspectTestScope(compiler,types,bad);
            assertEquals(1,held.size());
            assertFalse(held.get(0).accepted());
            assertTrue(held.get(0).edits().isEmpty());
        }
    }

    private static List<TypedStrictNbtPredicateReview.Finding> inspectTestScope(
        JavaCompiler compiler,Path types,String text)throws Exception {
        var errors=new DiagnosticCollector<JavaFileObject>();
        try(var manager=compiler.getStandardFileManager(errors,null,null)) {
            var task=(JavacTask)compiler.getTask(null,manager,errors,
                List.of("--release","17","-proc:none","-classpath",types.toString()),null,List.of(source("Probe",text)));
            var parsed=task.parse();
            task.analyze();
            assertTrue(errors.getDiagnostics().stream().noneMatch(d->d.getKind()==Diagnostic.Kind.ERROR),
                errors.getDiagnostics().toString());
            var units=new ArrayList<HistoricJavaAttribution.Unit>();
            for(var tree:parsed)units.add(new HistoricJavaAttribution.Unit(tree,Trees.instance(task),task.getTypes(),
                task.getElements(),"Probe.java","unit-test",text));
            return TypedStrictNbtPredicateReview.inspect(units,false);
        }
    }

    private static JavaFileObject source(String name,String body) {
        return new SimpleJavaFileObject(URI.create("mem:///"+name+".java"), JavaFileObject.Kind.SOURCE) {
            @Override public CharSequence getCharContent(boolean ignore){return body;}
        };
    }

    private static String sha(Path file)throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }
}

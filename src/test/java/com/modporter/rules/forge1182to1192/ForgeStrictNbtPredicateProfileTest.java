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

    private static JavaFileObject source(String name,String body) {
        return new SimpleJavaFileObject(URI.create("mem:///"+name+".java"), JavaFileObject.Kind.SOURCE) {
            @Override public CharSequence getCharContent(boolean ignore){return body;}
        };
    }

    private static String sha(Path file)throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }
}

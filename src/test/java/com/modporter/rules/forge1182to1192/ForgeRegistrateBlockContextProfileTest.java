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

final class ForgeRegistrateBlockContextProfileTest {
    @TempDir Path temp;

    @Test void exactDigestOfAnUnreviewedJarDoesNotProvePublisherRole() throws Exception {
        var jar=temp.resolve("unreviewed.jar");
        try(var out=new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry("com/tterrag/registrate/providers/DataGenContext.class"));
            out.write(new byte[]{1,2,3});
            out.closeEntry();
        }
        var tsv=temp.resolve("reviewed-looking.tsv");
        Files.writeString(tsv,sha(jar)+"\t"+jar.toRealPath()+"\n");
        var failure=assertThrows(IllegalArgumentException.class,
            ()->RegistrateBlockContextRoleClasspath.admit(tsv.toRealPath(),sha(tsv),true));
        assertTrue(failure.getMessage().contains("precedence"));
    }

    @Test void authorSupplyOfSameNominalApiDoesNotAuthorizeARewrite() throws Exception {
        var javac=ToolProvider.getSystemJavaCompiler();
        var ds=new DiagnosticCollector<JavaFileObject>();
        var inputs=List.of(
            source("net/minecraft/resources/ResourceLocation",
                "package net.minecraft.resources; public class ResourceLocation { public String getPath(){return \"foreign\";} }"),
            source("net/minecraftforge/registries/ForgeRegistryEntry",
                "package net.minecraftforge.registries; public class ForgeRegistryEntry { public net.minecraft.resources.ResourceLocation getRegistryName(){return null;} }"),
            source("net/minecraft/world/level/block/Block",
                "package net.minecraft.world.level.block; public class Block extends net.minecraftforge.registries.ForgeRegistryEntry {}"),
            source("com/tterrag/registrate/providers/DataGenContext",
                "package com.tterrag.registrate.providers; public class DataGenContext { public net.minecraft.world.level.block.Block getEntry(){return null;} }"),
            source("Probe","class Probe { String inspect(com.tterrag.registrate.providers.DataGenContext ctx){return ctx.getEntry().getRegistryName().getPath();} }")
        );
        try(var files=javac.getStandardFileManager(ds,null,null)) {
            var task=(JavacTask)javac.getTask(null,files,ds,List.of("--release","17","-proc:none"),null,inputs);
            var parsed=task.parse();
            task.analyze();
            assertTrue(ds.getDiagnostics().stream().noneMatch(d->d.getKind()==Diagnostic.Kind.ERROR));
            var units=new ArrayList<HistoricJavaAttribution.Unit>();
            for(var tree:parsed) {
                var sf=tree.getSourceFile();
                units.add(new HistoricJavaAttribution.Unit(tree,Trees.instance(task),task.getTypes(),task.getElements(),
                    sf.getName(),"unit-test",sf.getCharContent(true).toString()));
            }
            assertTrue(TypedRegistrateBlockContextReview.inspect(units,false).isEmpty());
        }
    }

    private static JavaFileObject source(String name,String body) {
        return new SimpleJavaFileObject(URI.create("mem:///"+name+".java"),JavaFileObject.Kind.SOURCE) {
            @Override public CharSequence getCharContent(boolean ignored){return body;}
        };
    }
    private static String sha(Path p)throws Exception{
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));
    }
}

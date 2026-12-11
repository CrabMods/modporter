package com.modporter.rules.forge1182to1192;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TypedMissingMappingsBindingTest {
    @TempDir Path temp;
    private static final String OLD_EVENT="net.minecraftforge.event.RegistryEvent.MissingMappings";
    private static final String NEW_EVENT="net.minecraftforge.registries.MissingMappingsEvent";
    private static final String NATIVE_KEY="net.minecraftforge.registries.ForgeRegistries.Keys.ITEMS";
    private static final String PREFIX="""
        package review.fixture;
        import net.minecraft.world.item.Item;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.registries.ForgeRegistries;
        """;

    @Test void nativeProviderRejectsUnrelatedCompilerValidInheritedKeyAndStalePreimage() throws Exception {
        var old=getManifest("modporter.test.forge1182.missingMappings.oldManifest",TypedMissingMappingsClasspath.Side.OLD);
        var target=getManifest("modporter.test.forge1182.missingMappings.targetManifest",TypedMissingMappingsClasspath.Side.TARGET);
        var dir=Files.createDirectory(temp.resolve("authored")).toRealPath();
        assumeTrue(HistoricJavaAttribution.supportsAnchoredSources(dir));
        var child=dir.resolve("Subscriber.java");
        var parent=dir.resolve("DifferentOwner.java");
        Files.writeString(parent,PREFIX+"""
            class DifferentOwner {
              static class ForgeRegistries {
                static class Keys {
                  static final net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<Item>> ITEMS=null;
                }
              }
            }
            """);
        var postNative=listener(false,"FORGE",NATIVE_KEY);
        var postForeign=listener(false,"FORGE","ForgeRegistries.Keys.ITEMS");
        var original=listener(true,"FORGE","");
        Files.writeString(child,original);
        var originalPath=dir.relativize(child).toString();
        var graph=HistoricJavaAttribution.freezeAnchored(dir);
        var sha=TypedDictionaryProof.textSha(original);
        var oldSites=HistoricJavaAttribution.compile(dir,old,graph,true,"Uncompiled historical fixture",
            TypedMissingMappingsHistoricalBinding::inspect);
        assertEquals(List.of(new TypedMissingMappingsHistoricalBinding.Site(originalPath,
            original.indexOf("event.getAllMappings"),"ITEMS")),oldSites);
        assertDoesNotThrow(() -> checkTarget(dir,target,graph,originalPath,sha,postNative));
        var foreign=assertThrows(IllegalArgumentException.class,
            () -> checkTarget(dir,target,graph,originalPath,sha,postForeign));
        assertTrue(foreign.getMessage().contains("unproved registration key"),foreign.getMessage());
        var stale=assertThrows(IllegalArgumentException.class,
            () -> checkTarget(dir,target,graph,originalPath,"0".repeat(64),postNative));
        assertTrue(stale.getMessage().contains("changed target postimage original"),stale.getMessage());
        assertEquals(original,Files.readString(child));
        Files.writeString(child,listener(true,"MOD",""));
        var changed=assertThrows(IllegalArgumentException.class,
            () -> checkTarget(dir,target,graph,originalPath,sha,postNative));
        assertTrue(changed.getMessage().contains("original Java graph changed"),changed.getMessage());
        var modBus=assertThrows(IllegalArgumentException.class,
            () -> HistoricJavaAttribution.compile(dir,old,HistoricJavaAttribution.freezeAnchored(dir),
                true,"Fixture did not compile",TypedMissingMappingsHistoricalBinding::inspect));
        assertTrue(modBus.getMessage().contains("event bus not proved"),modBus.getMessage());
        assertThrows(IllegalArgumentException.class,
            () -> TypedMissingMappingsClasspath.admit(Path.of(System.getProperty(
                "modporter.test.forge1182.missingMappings.oldManifest")),"0".repeat(64),TypedMissingMappingsClasspath.Side.OLD));
    }

    private static void checkTarget(Path root,List<Path> cp,String graph,String path,String sha,String post)throws Exception {
        HistoricJavaAttribution.compilePostimage(root,cp,graph,
            Map.of(path,new HistoricJavaAttribution.Postimage(sha,post)),"Uncompiled target fixture",units -> {
                TypedMissingMappingsTargetBinding.verify(units,List.of(new TypedMissingMappingsTargetBinding.Site(
                    path,post.indexOf("event.getAllMappings"),"ITEMS")));
                return null;
            });
    }

    private static String listener(boolean old,String bus,String key) {
        var t=old?OLD_EVENT:NEW_EVENT;
        return PREFIX+"""
            @Mod.EventBusSubscriber(bus=Mod.EventBusSubscriber.Bus.%s)
            public final class Subscriber extends DifferentOwner {
              @SubscribeEvent public static void onMissing(%s event) {
                for (%s.Mapping<Item> mapping : event.getAllMappings(%s))
                  if (mapping.%s != null) mapping.ignore();
              }
            }
            """.formatted(bus,t+(old?"<Item>":""),t,key,old?"key":"getKey()");
    }

    private static List<Path> getManifest(String prop,TypedMissingMappingsClasspath.Side side)throws Exception {
        var value=System.getProperty(prop);
        assumeTrue(value!=null,"Real Forge classpath witness not supplied: "+prop);
        var file=Path.of(value);
        var sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        return TypedMissingMappingsClasspath.admit(file,sha,side);
    }
}

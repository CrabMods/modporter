package com.modporter.rules.forge1182to1192;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class StockDeferredSoundRegistryTest {
    @TempDir Path source;

    @Test void authoredSameFqnDeferredRegisterAndSoundEventNeverBecomeNative() throws Exception {
        file("net/minecraft/sounds/SoundEvent.java", """
            package net.minecraft.sounds;
            public class SoundEvent {}
            """);
        file("net/minecraftforge/registries/DeferredRegister.java", """
            package net.minecraftforge.registries;
            public class DeferredRegister<T> {
              public static <T> DeferredRegister<T> create(Class<T> generic,String namespace) {
                  return new DeferredRegister<>();
              }
            }
            """);
        file("other/Use.java", """
            package other;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraftforge.registries.DeferredRegister;
            class Use {
              static DeferredRegister<SoundEvent> stock(String name) {
                return DeferredRegister.create(SoundEvent.class,name);
              }
            }
            """);
        Path empty=source.resolve("empty.jar");
        try(var ignored=new JarOutputStream(Files.newOutputStream(empty))) {}
        String original=HistoricJavaAttribution.freezeAnchored(source);
        var findings=HistoricJavaAttribution.compile(source,List.of(empty),original,true,
            "Foreign same-FQN fixture did not compile",units->TypedStockDeferredSoundRegistry.inspect(units,false));
        assertTrue(findings.isEmpty());
        assertEquals(original,HistoricJavaAttribution.freezeAnchored(source));
    }

    private void file(String path,String content) throws Exception {
        Path p=source.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p,content);
    }
}


package com.modporter.rules.forge1182to1192;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Scope ownership regressions; native result identity and target linking are tested separately. */
final class ForgeLivingDeathGetterProfileFallbackTest {
    @TempDir Path scratch;
    private record Project(Path directory,Path source){}
    private Project input(String label,String kind)throws Exception{
        var dir=Files.createDirectory(scratch.resolve(label));
        var file=Files.createDirectories(dir.resolve("src/main/java")).resolve("Sample.java");
        Files.writeString(file,"import net.minecraftforge.event.entity.living."+kind+";\n"+
            "final class Sample { void onEvent("+kind+" event) { var entity = event.getEntityLiving(); } }\n");
        return new Project(dir,file);
    }

    @Test void selectedDeathTypeDoesNotSilentlyFallThroughToLegacyAccessor() throws Exception {
        var normal=input("default", "LivingDeathEvent");
        var selected=input("selected", "LivingDeathEvent");
        var pre=Files.readString(selected.source);
        assertFalse(new ForgeEventAccessors().apply(normal.directory).getChanges().isEmpty());
        assertTrue(Files.readString(normal.source).contains("event.getEntity()"));
        var pass=ForgeEventAccessors.Companion.withVerifiedCallbackProfiles(false,false,null,true);
        assertTrue(pass.analyze(selected.directory).getChanges().isEmpty());
        assertTrue(pass.apply(selected.directory).getChanges().isEmpty());
        assertEquals(pre,Files.readString(selected.source));
    }

    @Test void leaveIndependentLivingDamageFallbackUnchanged() throws Exception {
        var normal=input("damage-default","LivingDamageEvent");
        var selected=input("damage-selected","LivingDamageEvent");
        assertFalse(new ForgeEventAccessors().apply(normal.directory).getChanges().isEmpty());
        var pass=ForgeEventAccessors.Companion.withVerifiedCallbackProfiles(false,false,null,true);
        assertFalse(pass.apply(selected.directory).getChanges().isEmpty());
        assertEquals(Files.readString(normal.source),Files.readString(selected.source));
    }
}

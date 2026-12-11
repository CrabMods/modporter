package com.modporter.rules.forge1182to1192;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Regression for the legacy fallback boundary, not a native event-equivalence test. */
final class ForgeBlockPlaceProfileFallbackTest {
    @TempDir Path scratch;
    private static final String PREFIX="import net.minecraftforge.event.world.BlockEvent;\nfinal class Fixture {\n";
    private static final String PLACE="void place(BlockEvent.EntityPlaceEvent event) {var level=event.getWorld();}\n";
    private static final String BREAK="void broken(BlockEvent.BreakEvent event) {var level=event.getWorld();}\n";
    private record Project(Path root,Path source){}
    private Project input(String name,String body)throws Exception{
        var root=Files.createDirectory(scratch.resolve(name));
        var path=Files.createDirectories(root.resolve("src/main/java")).resolve("Fixture.java");
        Files.writeString(path,PREFIX+body+"}\n");
        return new Project(root,path);
    }
    @Test void explicitlyOwnedPlaceCannotLeakThroughDefaultFallback() throws Exception {
        var defaultPlace=input("default-place",PLACE);
        assertFalse(new ForgeEventAccessors().apply(defaultPlace.root).getChanges().isEmpty());
        assertTrue(Files.readString(defaultPlace.source).contains("net.minecraftforge.event.level.BlockEvent"));
        var scoped=ForgeEventAccessors.Companion.withPrivateCallbackProfiles(false,true);
        for(var p:java.util.List.of(input("scoped-place",PLACE),input("scoped-mixed",PLACE+BREAK))){
            var original=Files.readString(p.source);
            assertTrue(scoped.apply(p.root).getChanges().isEmpty());
            assertEquals(original,Files.readString(p.source));
        }
    }
    @Test void dryReceiptMustMatchExactProvedBytesAndCannotMaskBreak() throws Exception {
        var receipt=new TypedBlockPlaceDryReceipt();
        var scoped=ForgeEventAccessors.Companion.withPrivateCallbackProfiles(false,true,receipt);
        var only=input("dry-place",PLACE);
        var pre=Files.readString(only.source);
        assertFalse(scoped.analyze(only.root).getSkipped().isEmpty());
        receipt.mark(only.root,java.util.Map.of(only.source,pre+"\n"));
        assertFalse(scoped.analyze(only.root).getSkipped().isEmpty(),"stale or drifted proof must never suppress a diagnostic");
        receipt.mark(only.root,java.util.Map.of(only.source,pre));
        assertTrue(scoped.analyze(only.root).getSkipped().isEmpty());
        assertEquals(pre,Files.readString(only.source));
        receipt.clear(only.root);
        assertFalse(scoped.analyze(only.root).getSkipped().isEmpty());
        var mixed=input("dry-mixed",PLACE+BREAK);
        receipt.mark(mixed.root,java.util.Map.of(mixed.source,Files.readString(mixed.source)));
        assertFalse(scoped.analyze(mixed.root).getSkipped().isEmpty(),"a sibling legacy Break diagnostic must stay visible");
    }
    @Test void independentLegacyBreakStillBehavesIdenticallyInSelectedScope() throws Exception {
        var original=input("without-profile",BREAK);
        var selected=input("with-profile",BREAK);
        var baseline=new ForgeEventAccessors().apply(original.root);
        var configured=ForgeEventAccessors.Companion.withPrivateCallbackProfiles(false,true).apply(selected.root);
        assertFalse(baseline.getChanges().isEmpty());
        assertEquals(baseline.getChanges().size(),configured.getChanges().size());
        assertEquals(Files.readString(original.source),Files.readString(selected.source));
    }
}

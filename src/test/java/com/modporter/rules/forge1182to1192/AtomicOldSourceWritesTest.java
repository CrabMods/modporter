package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class AtomicOldSourceWritesTest {
    @TempDir Path scratch;
    private Path root;
    private Path a;
    private Path b;
    @BeforeEach void setup()throws Exception {
        root=Files.createDirectory(scratch.resolve("root")).toRealPath();
        try(var stream=Files.newDirectoryStream(root)){
            assumeTrue(stream instanceof SecureDirectoryStream<?>,
                "composed source Apply currently requires descriptor-relative Linux/POSIX operations");
        }
        assumeTrue(root.getFileSystem().supportedFileAttributeViews().contains("posix"));
        a=Files.writeString(root.resolve("A.java"),"class A {}");
        var nested=Files.createDirectory(root.resolve("nested"));
        b=Files.writeString(nested.resolve("B.java"),"class B {}");
    }
    private static AtomicOldSourceWrites.Pending p(String path,String before,String after) {
        return new AtomicOldSourceWrites.Pending(Path.of(path),before,after);
    }
    private String graph()throws Exception{return OriginalRegistrySourceFingerprint.capture(root);}
    private void noStageResidue()throws Exception {
        try(var all=Files.walk(root)){
            assertFalse(all.anyMatch(p->p.getFileName().toString().startsWith(".modporter-registry-")));
        }
    }
    @Test void commitsTwoRealFilesWithStablePermissions()throws Exception {
        var originalMode=Files.getPosixFilePermissions(a,LinkOption.NOFOLLOW_LINKS);
        var out=AtomicOldSourceWrites.commit(root,List.of(
            p("A.java","class A {}","class A { int x; }"),
            p("nested/B.java","class B {}","class B { int y; }")),graph());
        assertEquals(Set.of(Path.of("A.java"),Path.of("nested/B.java")),new HashSet<>(out.installed()));
        assertTrue(out.failures().isEmpty(),out.toString());
        assertEquals("class A { int x; }",Files.readString(a));
        assertEquals("class B { int y; }",Files.readString(b));
        assertEquals(originalMode,Files.getPosixFilePermissions(a,LinkOption.NOFOLLOW_LINKS));
        noStageResidue();
    }
    @Test void staleSelectedOrNonCohortSourceDoesNotWrite()throws Exception {
        var intended=p("A.java","class A {}","class A { int x; }");
        var old=graph();
        var wrong=AtomicOldSourceWrites.commit(root,List.of(intended,p("nested/B.java","stale B","class B { int y; }")),old);
        assertTrue(wrong.installed().isEmpty(),wrong.toString());
        assertFalse(wrong.failures().isEmpty());
        assertEquals("class A {}",Files.readString(a));
        noStageResidue();
        var unrelated=Files.writeString(root.resolve("Untouched.java"),"class Untouched {}");
        var drift=AtomicOldSourceWrites.commit(root,List.of(intended),old);
        assertTrue(drift.installed().isEmpty(),drift.toString());
        assertFalse(drift.failures().isEmpty());
        assertEquals("class A {}",Files.readString(a));
        assertEquals("class Untouched {}",Files.readString(unrelated));
        noStageResidue();
    }
    @Test void neverFollowsLeafOrParentSymbolicLink()throws Exception {
        var hash=graph();
        var outside=Files.createDirectory(scratch.resolve("outside"));
        var external=Files.writeString(outside.resolve("External.java"),"class External {}");
        var leaf=Files.createSymbolicLink(root.resolve("Sym.java"),external);
        var sym=AtomicOldSourceWrites.commit(root,List.of(p("Sym.java","class External {}","class Replaced {}")),hash);
        assertTrue(sym.installed().isEmpty(),sym.toString());
        assertFalse(sym.failures().isEmpty());
        assertTrue(Files.isSymbolicLink(leaf));
        Files.delete(leaf);
        var parent=Files.createSymbolicLink(root.resolve("LinkedParent"),outside);
        var nested=AtomicOldSourceWrites.commit(root,List.of(
            p("LinkedParent/External.java","class External {}","class Replaced {}")),hash);
        assertTrue(nested.installed().isEmpty(),nested.toString());
        assertFalse(nested.failures().isEmpty());
        assertTrue(Files.isSymbolicLink(parent));
        assertEquals("class External {}",Files.readString(external));
        noStageResidue();
    }
}

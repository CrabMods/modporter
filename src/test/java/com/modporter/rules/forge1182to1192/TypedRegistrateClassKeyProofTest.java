package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.tools.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class TypedRegistrateClassKeyProofTest {
    @TempDir Path scratch;
    @Test void mapsCanonicalNativeClassesButNotSimilarOrUnreviewedOwners() {
        assertEquals(Optional.of("net.minecraft.core.Registry.ATTRIBUTE_REGISTRY"),
            TypedRegistrateClassKeyProof.targetKeyForKnownNativeClass("net.minecraft.world.entity.ai.attributes.Attribute"));
        assertEquals(Optional.of("net.minecraft.core.Registry.POTION_REGISTRY"),
            TypedRegistrateClassKeyProof.targetKeyForKnownNativeClass("net.minecraft.world.item.alchemy.Potion"));
        for(var candidate:List.of("third.party.Attribute","net.minecraft.world.effect.MobEffect",
            "net.minecraft.world.level.levelgen.feature.StructureFeature","Potion")){
            assertTrue(TypedRegistrateClassKeyProof.targetKeyForKnownNativeClass(candidate).isEmpty(),candidate);
        }
    }
    @Test void wrongManifestAndUnreviewedBinaryCannotReachAttribution()throws Exception {
        var w=scratch.toRealPath();
        var source=Files.createDirectory(w.resolve("src"));
        var original=Files.writeString(source.resolve("Keep.java"),"class Keep {}");
        var manifest=Files.writeString(w.resolve("original.tsv"),"unused because header cannot be approved");
        var mockForge=Files.writeString(w.resolve("forge.jar"),"not publisher bytes");
        var mockRegistrate=Files.writeString(w.resolve("registrate.jar"),"not publisher bytes");
        var wrong=assertThrows(IllegalArgumentException.class,()->TypedRegistrateClassKeyProof.inspect(
            source,manifest,"0".repeat(64),mockForge,mockRegistrate));
        assertTrue(wrong.getMessage().contains("unverified original manifest"));
        var actual=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(manifest)));
        var extra=assertThrows(IllegalArgumentException.class,()->TypedRegistrateClassKeyProof.inspect(
            source,manifest,actual,mockForge,mockRegistrate));
        assertTrue(extra.getMessage().contains("unreviewed target native consumer pair"));
        assertEquals("class Keep {}",Files.readString(original));
    }

    @Test void packagePrefixIsOnlyAdmittedWhenJavacFindsNoSourceShadow() throws Exception {
        assertEquals(List.of(false), inspectPrefix("class Example { int use(){ return seam(); } int seam(){ return 1; } }"));
        assertEquals(List.of(false), inspectPrefix("class Example { int use(){ /* net */ return seam(); } int seam(){ return 1; } }"));
        assertEquals(List.of(true), inspectPrefix("class Example { int use(){ int net=0; return seam(); } int seam(){ return 1; } }"));
        assertEquals(List.of(true), inspectPrefix("class Base { protected Object net; } class Example extends Base { int use(){ return seam(); } int seam(){ return 1; } }"));
        assertEquals(List.of(true), inspectPrefix("class net {} class Example { int use(){ return seam(); } int seam(){ return 1; } }"));
    }

    private static List<Boolean> inspectPrefix(String authored) throws Exception {
        var compiler = ToolProvider.getSystemJavaCompiler();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var input = new SimpleJavaFileObject(URI.create("memory:///Example.java"), JavaFileObject.Kind.SOURCE) {
            @Override public CharSequence getCharContent(boolean ignored) { return authored; }
        };
        try (var files = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            var task = (JavacTask) compiler.getTask(null, files, diagnostics,
                    List.of("--release", "17", "-proc:none"), null, List.of(input));
            var units = new ArrayList<CompilationUnitTree>();
            task.parse().forEach(units::add);
            task.analyze();
            assertFalse(diagnostics.getDiagnostics().stream().anyMatch(d -> d.getKind() == Diagnostic.Kind.ERROR),
                    () -> diagnostics.getDiagnostics().toString());
            var trees = Trees.instance(task);
            var results = new ArrayList<Boolean>();
            for (var unit : units) {
                new TreePathScanner<Void, Void>() {
                    @Override public Void visitMethodInvocation(MethodInvocationTree call, Void ignored) {
                        if (call.getMethodSelect() instanceof IdentifierTree selector && selector.getName().contentEquals("seam"))
                            results.add(TypedRegistrateClassKeyProof.sourceMayShadowPackagePrefix(trees, task.getElements(), getCurrentPath(), "net"));
                        return super.visitMethodInvocation(call, ignored);
                    }
                }.scan(unit, null);
            }
            return results;
        }
    }
}

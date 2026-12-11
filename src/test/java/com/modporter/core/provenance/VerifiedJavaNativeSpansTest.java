package com.modporter.core.provenance;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Owner;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.SpanProof;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import static org.junit.jupiter.api.Assertions.*;

final class VerifiedJavaNativeSpansTest {
    @TempDir Path temp;

    private String digest(Path file) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }

    private Path sdk(boolean invalidManifest) throws Exception {
        Path nativeSrc = temp.resolve("sdk-src/Native.java");
        Files.createDirectories(nativeSrc.getParent());
        Files.writeString(nativeSrc, """
            package verified.sdk;
            public final class Native {
                public static final int FIELD=7;
                public static int read(int n) { return n; }
                public static int read(String n) { return n.length(); }
            }
            """);
        Path sdkClasses = temp.resolve("sdk-classes");
        Files.createDirectories(sdkClasses);
        int rc=ToolProvider.getSystemJavaCompiler().run(null,null,null,"--release","17","-proc:none",
            "-d",sdkClasses.toString(), nativeSrc.toString());
        assertEquals(0,rc);
        Path jar=temp.resolve("reviewed-sdk.jar");
        Manifest m=new Manifest();
        m.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION,"1.0");
        if(invalidManifest)m.getMainAttributes().put(Attributes.Name.CLASS_PATH,"unattested.jar");
        try (var z=new JarOutputStream(Files.newOutputStream(jar),m)) {
            String name="verified/sdk/Native.class";
            z.putNextEntry(new JarEntry(name));Files.copy(sdkClasses.resolve(name),z);z.closeEntry();
        }
        return jar;
    }

    private Path file(Path project, String relative, String code) throws IOException {
        Path p=project.resolve(relative);
        Files.createDirectories(p.getParent());Files.writeString(p,code);return p;
    }

    private Probe probe(Path p,Path project,String member,String name,boolean method,List<String> arguments) throws Exception {
        String source=Files.readString(p);int n=source.indexOf(member);
        assertTrue(n>=0);
        return new Probe(project.relativize(p).toString(),digest(p),n,n+member.length(),member,"verified.sdk.Native",name,method,true,arguments);
    }

    @Test void exactBinaryMembersAndOverloadsAtOriginalSpans() throws Exception {
        Path jar=sdk(false),p=temp.resolve("original");
        Path java=file(p,"src/main/java/scope/Use.java","package scope; import verified.sdk.Native; class Use { int n=Native.FIELD+Native.read(1); }");
        var pins=List.of(new Artifact(jar,digest(jar)));var owners=List.of(new Owner("verified.sdk.Native",digest(jar)));
        var roots=List.of(p.resolve("src/main/java"));
        var good=List.of(probe(java,p,"Native.FIELD","FIELD",false,List.of()),probe(java,p,"Native.read","read",true,List.of("int")));
        var result=VerifiedJavaNativeSpans.prove(p,roots,pins,owners,good);
        assertEquals(List.of("src/main/java"),result.effectiveJavaRoots());
        assertTrue(result.compilerClasspathSha256().matches("[0-9a-f]{64}"));
        assertEquals(Map.of(p.relativize(java).toString(),digest(java)),result.exactJavaSourceHashes());
        assertEquals(List.of("int","int"), result.proven().stream().map(SpanProof::erasedReturnOrFieldType).toList());
        Probe wrong=probe(java,p,"Native.read","read",true,List.of("java.lang.String"));
        assertThrows(IllegalArgumentException.class,()->VerifiedJavaNativeSpans.prove(p,roots,pins,owners,List.of(wrong)));
        Files.writeString(java,Files.readString(java)+"\n// changed");
        assertThrows(IllegalArgumentException.class,()->VerifiedJavaNativeSpans.prove(p,roots,pins,owners,good));
    }

    @Test void inScopeSourceShadowIsNotThePinnedBinaryTypeEvenWhenJavacAcceptsIt() throws Exception {
        Path jar=sdk(false),p=temp.resolve("original");
        Path java=file(p,"src/main/java/scope/Use.java","package scope; import verified.sdk.Native; class Use { int n=Native.FIELD; }");
        file(p,"generated/verified/sdk/Native.java","package verified.sdk; public class Native { public static final int FIELD=99; }");
        var pins=List.of(new Artifact(jar,digest(jar)));var owners=List.of(new Owner("verified.sdk.Native",digest(jar)));
        var roots=List.of(p.resolve("src/main/java"),p.resolve("generated"));
        assertThrows(IllegalArgumentException.class,()->VerifiedJavaNativeSpans.prove(p,roots,pins,owners,
            List.of(probe(java,p,"Native.FIELD","FIELD",false,List.of()))));
    }

    @Test void unsafeManifestAndShaMismatchFailBeforeCompilerAttribution() throws Exception {
        Path jar=sdk(true),p=temp.resolve("original");
        Path java=file(p,"src/main/java/scope/Use.java","package scope; import verified.sdk.Native; class Use { int n=Native.FIELD; }");
        var owners=List.of(new Owner("verified.sdk.Native",digest(jar)));var roots=List.of(p.resolve("src/main/java"));
        var probes=List.of(probe(java,p,"Native.FIELD","FIELD",false,List.of()));
        assertThrows(IllegalArgumentException.class,()->VerifiedJavaNativeSpans.prove(p,roots,
            List.of(new Artifact(jar,digest(jar))),owners,probes));
        assertThrows(IllegalArgumentException.class,()->VerifiedJavaNativeSpans.prove(p,roots,
            List.of(new Artifact(jar,"0".repeat(64))),owners,probes));
    }
}

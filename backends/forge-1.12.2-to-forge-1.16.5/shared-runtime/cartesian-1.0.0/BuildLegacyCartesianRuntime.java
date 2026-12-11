import javax.tools.*;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.*;
import java.util.jar.*;
import java.util.zip.CRC32;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

/** Rebuilds the one external Java8 Forge36 artifact; no Gradle, network, or per-mod copy. */
public final class BuildLegacyCartesianRuntime {
    private static final String TARGET_SHA="895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5";
    private static final String OUTPUT_SHA="fb421934be3faad781ce7aec174c03c7c9b9ac0d6b305929f3d8e1c1fed75cb1";
    private static final String SUBDIR="backends/forge-1.12.2-to-forge-1.16.5/shared-runtime/cartesian-1.0.0";
    private static final String PKG="com/modporter/compat/forge1122";

    private static final class Source extends SimpleJavaFileObject {
        final String body;
        Source(String name,String body) {
            super(URI.create("string:///"+name+".java"),Kind.SOURCE);
            this.body=body;
        }
        @Override public CharSequence getCharContent(boolean ignore){return body;}
    }
    private static final class Output extends SimpleJavaFileObject {
        final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        Output(String name) { super(URI.create("mem:///"+name.replace('.','/')+".class"),Kind.CLASS); }
        @Override public OutputStream openOutputStream(){return bytes;}
    }
    public static void main(String[] args)throws Exception{
        if(args.length!=3)throw new IllegalArgumentException("usage: java BuildLegacyCartesianRuntime.java REPO_ROOT CANONICAL_TARGET_ABI NEW_OUT_JAR");
        Path repo=Path.of(args[0]).toRealPath();
        Path abi=Path.of(args[1]).toRealPath();
        Path output=Path.of(args[2]).toAbsolutePath().normalize();
        if(!sha256(Files.readAllBytes(abi)).equals(TARGET_SHA))throw new IllegalArgumentException("unexpected target ABI");
        if(Files.exists(output,LinkOption.NOFOLLOW_LINKS))throw new FileAlreadyExistsException(output.toString());
        Path bundle=repo.resolve(SUBDIR);
        var input=List.of("LegacyCartesian","LegacyRuntimeMod").stream().map(n->{
            try {
                return new Source(n,Files.readString(bundle.resolve("src/main/java/"+PKG+"/"+n+".java"),StandardCharsets.UTF_8));
            } catch(IOException error){throw new UncheckedIOException(error);}
        }).toList();
        var classes=new TreeMap<String,Output>();
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var std=compiler.getStandardFileManager(diagnostics,Locale.ROOT,StandardCharsets.UTF_8)){
            std.setLocationFromPaths(StandardLocation.CLASS_PATH,List.of(abi));
            std.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            try(var fm=new ForwardingJavaFileManager<StandardJavaFileManager>(std){
                @Override public JavaFileObject getJavaFileForOutput(Location l,String n,JavaFileObject.Kind k,FileObject s){
                    return classes.computeIfAbsent(n,Output::new);
                }
            }){
                if(!compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-g:none","-implicit:none"),null,input).call())
                    throw new IllegalStateException(diagnostics.getDiagnostics().toString());
            }
        }
        var records=new TreeMap<String,byte[]>();
        classes.forEach((n,b)->records.put(n.replace('.','/')+".class",b.bytes.toByteArray()));
        records.put("META-INF/mods.toml",Files.readAllBytes(bundle.resolve("src/main/resources/META-INF/mods.toml")));
        records.put("LICENSE",Files.readAllBytes(repo.resolve("LICENSE")));
        var ordered=new LinkedHashMap<String,byte[]>();
        ordered.put("META-INF/MANIFEST.MF",("Manifest-Version: 1.0\r\nAutomatic-Module-Name: com.modporter.compat.forge1122\r\nImplementation-Version: 1.0.0\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        ordered.putAll(records);
        var raw=new ByteArrayOutputStream();
        try(var jar=new JarOutputStream(raw)){
            for(var e:ordered.entrySet()){
                var bytes=e.getValue();
                var item=new JarEntry(e.getKey());
                var crc=new CRC32();crc.update(bytes);
                item.setTimeLocal(LocalDateTime.of(1980,1,1,0,0));
                item.setMethod(JarEntry.STORED);item.setSize(bytes.length);item.setCompressedSize(bytes.length);item.setCrc(crc.getValue());
                jar.putNextEntry(item);jar.write(bytes);jar.closeEntry();
            }
        }
        var bytes=raw.toByteArray();
        if(!sha256(bytes).equals(OUTPUT_SHA))throw new IllegalStateException("unexpected shared runtime build "+sha256(bytes));
        Files.write(output,bytes,CREATE_NEW,WRITE);
        System.out.println("One shared compatibility artifact "+OUTPUT_SHA+" "+output);
    }
    private static String sha256(byte[] b)throws Exception{
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    }
}

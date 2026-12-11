package com.modporter.rules.forge1122to1165;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.jar.JarFile;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Internal adapter for the managed Gradle 6.8.1 toolchain, not a public proof importer. */
final class NativeLootLiveHost {
    record Prepared(Path root,Path init,Path scratch,Path raw,List<String> taskArguments) {}
    @FunctionalInterface interface ManagedLauncher {
        // Authenticated build + toolchain; launcher owns cancellation of spawned process descendants.
        ProcessBuilder prepare(Prepared prepared)throws Exception;
    }
    @FunctionalInterface interface CurrentPlan {
        NativeLootCompilerPlan.Result verifyAndPlan(Path oldSdk,Path sourceRoot,Path source)throws Exception;
    }
    record SourceBinding(Path sourceRoot,Path file,String sha256) {
        void verify()throws Exception{
            must(sourceRoot.isAbsolute()&&sourceRoot.equals(sourceRoot.toRealPath())&&
                Files.isDirectory(sourceRoot,NOFOLLOW_LINKS)&&file.startsWith(sourceRoot)&&
                sha256.matches("[0-9a-f]{64}")&&sha256.equals(sha(file)));
        }
    }
    @FunctionalInterface interface Consumer {void use(CurrentPlan plan)throws Exception;}
    private static final String RESOURCE="/modporter/native-gradle/gradle681-live-loot-compiler.gradle";
    private static final String PROOF_SOURCE="""
        package com.modporter.witness;
        public final class NativeLootScopeWitness {
            public static net.minecraft.util.ResourceLocation bind(net.minecraft.util.ResourceLocation key) {
                return net.minecraft.loot.LootTables.register(key);
            }
            public static java.util.Set<net.minecraft.util.ResourceLocation> live() {
                return net.minecraft.loot.LootTables.getReadOnlyLootTables();
            }
        }
        """;
    private record Saved(Path path,String digest) {
        void verify()throws Exception {must(digest.equals(sha(path)));}
    }
    private record Receipt(Saved plugin,Saved at,Saved packaged,Saved source,Saved output,
                           NativeLootCompilerPlan.Component target,List<Saved> classpath){}
    private NativeLootLiveHost(){}

    // Host and observer are in the same trusted build; a nonce is not a claim of sandboxing project Groovy.
    static void run(Path root,Path approvedScratchParent,Map<Path,String> approvedBuildInputs,Map<Path,String> approvedProjection,
                    long timeoutMillis,ManagedLauncher launcher,Consumer consumer)throws Exception{
        runImpl(root,approvedScratchParent,approvedBuildInputs,approvedProjection,null,timeoutMillis,launcher,consumer);
    }

    static void runBound(Path root,Path approvedScratchParent,Map<Path,String> approvedBuildInputs,Map<Path,String> approvedProjection,
                         SourceBinding source,long timeoutMillis,ManagedLauncher launcher,Consumer consumer)throws Exception{
        runImpl(root,approvedScratchParent,approvedBuildInputs,approvedProjection,
                Objects.requireNonNull(source),timeoutMillis,launcher,consumer);
    }

    private static void runImpl(Path root,Path approvedScratchParent,Map<Path,String> approvedBuildInputs,Map<Path,String> approvedProjection,
                                SourceBinding binding,long timeoutMillis,ManagedLauncher launcher,Consumer consumer)throws Exception{
        must(root.equals(root.toRealPath())&&Files.isDirectory(root,NOFOLLOW_LINKS)&&
             approvedScratchParent.equals(approvedScratchParent.toRealPath())&&Files.isDirectory(approvedScratchParent,NOFOLLOW_LINKS)&&
             !approvedScratchParent.startsWith(root)&&timeoutMillis>=1000&&timeoutMillis<=120000);
        var inputs=Collections.unmodifiableMap(new LinkedHashMap<>(approvedBuildInputs));
        var classpath=Collections.unmodifiableMap(new LinkedHashMap<>(approvedProjection));
        verifyApproved(root,inputs,classpath);
        if(binding!=null)binding.verify();
        String proofText=binding==null?PROOF_SOURCE:PROOF_SOURCE.replace("public final class NativeLootScopeWitness {",
            "public final class NativeLootScopeWitness {\n    private static final String LEGACY_SOURCE_SHA256 = \""+
                binding.sha256()+"\";");
        var run=Files.createTempDirectory(approvedScratchParent,"native-loot-");
        var init=run.resolve("observer.gradle");var proof=run.resolve("NativeLootScopeWitness.java");
        var raw=run.resolve("gradle.raw");
        var bytes=new byte[32];new SecureRandom().nextBytes(bytes);
        var nonce=HexFormat.of().formatHex(bytes);
        try(var stream=Objects.requireNonNull(NativeLootLiveHost.class.getResourceAsStream(RESOURCE))){
            Files.copy(stream,init);
        }
        Files.writeString(proof,proofText,StandardOpenOption.CREATE_NEW);
        var task=List.of(
            "-I",init.toString(),"-Dmodporter.owned.loot.run="+run,"-Dmodporter.owned.loot.nonce="+nonce,
            "-x","compileJava","-x","processResources","modporterObserveNativeLootCompiler");
        var p=launcher.prepare(new Prepared(root,init,run,raw,task));
        var argv=p.command();
        must(argv.size()>task.size()&&argv.subList(argv.size()-task.size(),argv.size()).equals(task));
        must(p.directory()!=null&&p.directory().getCanonicalFile().toPath().equals(root));
        p.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.to(raw.toFile()));
        var child=p.start();
        if(!child.waitFor(timeoutMillis,TimeUnit.MILLISECONDS)){
            child.descendants().forEach(ProcessHandle::destroy);
            child.destroy();
            if(!child.waitFor(3,TimeUnit.SECONDS)){
                child.descendants().forEach(ProcessHandle::destroyForcibly);child.destroyForcibly();child.waitFor();
            }
            throw new IOException("Managed native Loot compiler timed out");
        }
        must(child.exitValue()==0);
        verifyApproved(root,inputs,classpath);
        var receipt=parse(run,root,nonce);
        for(var row:receipt.classpath())row.verify();
        var selected=receipt.classpath().stream().filter(pnt->pnt.path().equals(receipt.target().file())).toList();
        must(selected.size()==1&&classpath.size()==1&&selected.get(0).digest().equals(classpath.get(selected.get(0).path())));
        requireUniqueOwners(receipt);
        receipt.plugin().verify();receipt.at().verify();receipt.packaged().verify();receipt.source().verify();receipt.output().verify();
        must(receipt.source().path().equals(proof)&&receipt.source().digest().equals(sha(proof))&&Files.readString(proof).equals(proofText));
        must(receipt.output().path().equals(run.resolve("compile/com/modporter/witness/NativeLootScopeWitness.class")));
        must(receipt.at().path().equals(root.resolve(ForgeLootAtEffectiveModel.AT_PATH)));
        var version=receipt.target();
        var model=ForgeLootAtEffectiveModel.observe(root,receipt.plugin().path(),List.of(receipt.at().path()),
            version.group()+":"+version.name()+":"+version.version(),List.of(receipt.at().path()),List.copyOf(inputs.keySet()));
        var resources=model.confirmResources(root.resolve("build/resources/main"));
        must(resources.processed().equals(receipt.packaged().path()));
        var scope=NativeLootCompilerPlan.observeSuccessfulNativeCompile(resources,root,List.of(version),
            List.of(selected.get(0).path()),receipt.output().path(),run);
        // Copying the scratch receipt cannot construct this token or extend its lifetime outside the callback.
        var active=new AtomicBoolean(true);
        try {
            consumer.use((old,srcRoot,src)->{
                must(active.get());
                if(binding!=null){
                    must(binding.sourceRoot().equals(srcRoot)&&binding.file().equals(src));
                    binding.verify();
                }
                verifyApproved(root,inputs,classpath);
                return NativeLootCompilerPlan.plan(scope,old,srcRoot,src);
            });
        }finally{
            active.set(false);
        }
    }

    private static void requireUniqueOwners(Receipt receipt)throws Exception{
        var exact=receipt.target().file();
        for(var record:receipt.classpath())try(var jar=new JarFile(record.path().toFile(),false)){
            for(String owner:List.of(NativeLootCompilerPlan.OWNER,"net/minecraft/util/ResourceLocation.class")){
                boolean defines=jar.stream().anyMatch(e->!e.isDirectory()&&(e.getName().equals(owner)||
                    (e.getName().startsWith("META-INF/versions/")&&e.getName().endsWith("/"+owner))));
                must(defines==record.path().equals(exact));
            }
        }
    }
    private static Receipt parse(Path run,Path root,String nonce)throws Exception {
        var file=run.resolve("physical.tsv");
        must(file.toRealPath().equals(file)&&Files.isRegularFile(file,NOFOLLOW_LINKS)&&Files.size(file)<=65536);
        var rows=Files.readAllLines(file,StandardCharsets.UTF_8);
        must(rows.size()>=9&&rows.size()<=384&&rows.get(0).equals("MODPORTER_NATIVE_LOOT_1\t"+nonce));
        must(path(row(rows,1,"root",2)[1]).equals(root));
        var nativeRow=row(rows,5,"sdk",5);
        var target=new NativeLootCompilerPlan.Component(nativeRow[1],nativeRow[2],nativeRow[3],null,path(nativeRow[4]));
        var cp=new ArrayList<Saved>();var seen=new HashSet<Path>();
        for(int i=8;i<rows.size();i++){var s=saved(rows,i,"cp");must(seen.add(s.path()));cp.add(s);}
        return new Receipt(saved(rows,2,"plugin"),saved(rows,3,"at"),saved(rows,4,"packaged"),
            saved(rows,6,"source"),saved(rows,7,"class"),target,List.copyOf(cp));
    }
    private static String[] row(List<String> rows,int i,String tag,int count){
        var v=rows.get(i).split("\t",-1);
        must(v.length==count&&v[0].equals(tag));
        return v;
    }
    private static Saved saved(List<String> rows,int i,String tag){
        var v=row(rows,i,tag,3);must(v[2].matches("[0-9a-f]{64}"));
        return new Saved(path(v[1]),v[2]);
    }
    private static Path path(String encoded){
        var bytes=Base64.getDecoder().decode(encoded);
        must(Base64.getEncoder().encodeToString(bytes).equals(encoded));
        var f=Path.of(new String(bytes,StandardCharsets.UTF_8));
        must(f.isAbsolute()&&f.normalize().equals(f));
        return f;
    }
    private static void verifyApproved(Path root,Map<Path,String> build,Map<Path,String> cp)throws Exception{
        must(build.containsKey(root.resolve("build.gradle"))||build.containsKey(root.resolve("build.gradle.kts")));
        must(!cp.isEmpty()&&cp.size()<375);
        for(var e:build.entrySet()){must(e.getKey().startsWith(root)&&e.getValue().equals(sha(e.getKey())));}
        for(var e:cp.entrySet())must(e.getValue().equals(sha(e.getKey())));
    }
    private static String sha(Path f)throws Exception{
        must(f.isAbsolute()&&f.toRealPath().equals(f)&&Files.isRegularFile(f,NOFOLLOW_LINKS));
        var md=MessageDigest.getInstance("SHA-256");
        try(var in=Files.newInputStream(f,NOFOLLOW_LINKS)){
            var b=new byte[65536];int n;while((n=in.read(b))!=-1)md.update(b,0,n);
        }
        return HexFormat.of().formatHex(md.digest());
    }
    private static void must(boolean c){if(!c)throw new IllegalArgumentException("Missing or changed native same-run Loot compiler witness");}
}

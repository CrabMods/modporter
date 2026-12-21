package com.modporter.rules.forge1122to1165;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.jar.JarFile;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Read-only plan. A trusted Gradle host must issue direct observations; no persisted logs are API input. */
final class NativeLootCompilerPlan {
    static final String LEGACY="af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d";
    static final String OWNER="net/minecraft/loot/LootTables.class";
    record Component(String group,String name,String version,String classifier,Path file){}
    record Result(Path source,String postimage,List<String> operations,String targetCompilerSha256){}

    /** No direct public CLI constructor; issue within the authenticated project's native runner callback. */
    static final class Verified {
        private final ForgeLootAtEffectiveModel.ResourcesObserved resources;
        private final Path project;
        private final Path exactJar;
        private final Map<Path,String> inputs;
        private final Path compileOutput;
        private final String outputHash;
        private Verified(ForgeLootAtEffectiveModel.ResourcesObserved resources,Path project,Path exactJar,
                         Map<Path,String> inputs,Path compileOutput,String outputHash){
            this.resources=resources;this.project=project;this.exactJar=exactJar;
            this.inputs=Collections.unmodifiableMap(new LinkedHashMap<>(inputs));
            this.compileOutput=compileOutput;this.outputHash=outputHash;
        }
        private void verify()throws Exception{
            resources.verifyUnchanged();
            must(project.equals(project.toRealPath()));
            for(var entry:inputs.entrySet())must(entry.getValue().equals(sha(entry.getKey())));
            must(outputHash.equals(sha(compileOutput)));
            var access=NativeLootAccessClassWitness.readJar(exactJar);
            must(access.publicExact()&&access.privateNeighbor()&&access.liveView());
        }
    }

    static Verified observeSuccessfulNativeCompile(ForgeLootAtEffectiveModel.ResourcesObserved resources,Path project,
            List<Component> resolved,List<Path> orderedClasspath,Path compiledConsumer)throws Exception{
        return observeSuccessfulNativeCompile(resources,project,resolved,orderedClasspath,compiledConsumer,project.resolve("build/classes/java/main"));
    }
    static Verified observeSuccessfulNativeCompile(ForgeLootAtEffectiveModel.ResourcesObserved resources,Path project,
            List<Component> resolved,List<Path> orderedClasspath,Path compiledConsumer,Path admittedConsumerOutput)throws Exception{
        resources.verifyUnchanged();
        must(resources.model().projectPath().equals(project)&&project.toRealPath().equals(project));
        var canonicalConfig=resources.model().selectedCoordinate();
        var owners=resolved.stream().filter(x->x.classifier()==null&&canonicalConfig.equals(x.group()+":"+x.name()+":"+x.version())).toList();
        must(owners.size()==1);
        var jar=owners.get(0).file();
        must(jar.startsWith(project.resolve("build/fg_cache"))&&orderedClasspath.stream().filter(jar::equals).count()==1);
        must(admittedConsumerOutput.isAbsolute()&&compiledConsumer.startsWith(admittedConsumerOutput)&&
             compiledConsumer.getFileName().toString().endsWith(".class"));
        var pinned=new LinkedHashMap<Path,String>();
        for(var path:orderedClasspath){
            must(!pinned.containsKey(path));
            // Class directories, alternate sources and implicit manifest classpaths are held.
            pinned.put(path,sha(path));
            try(var file=new JarFile(path.toFile(),false)){
                must(file.getManifest()==null||file.getManifest().getMainAttributes().getValue("Class-Path")==null);
                boolean owns=file.stream().anyMatch(e->!e.isDirectory()&&
                    (e.getName().equals(OWNER)||(e.getName().startsWith("META-INF/versions/")&&e.getName().endsWith("/"+OWNER))));
                must(owns==jar.equals(path));
            }
        }
        var result=new Verified(resources,project,jar,pinned,compiledConsumer,sha(compiledConsumer));
        result.verify();
        return result;
    }

    static Result plan(Verified target,Path oldSdk,Path sourceRoot,Path source)throws Exception{
        target.verify();
        must(LEGACY.equals(sha(oldSdk)));
        must(sourceRoot.isAbsolute()&&sourceRoot.equals(sourceRoot.toRealPath())&&source.startsWith(sourceRoot));
        must(source.getFileName().toString().endsWith(".java")&&Files.size(source)>0&&Files.size(source)<262144);
        must(source.equals(source.toRealPath())&&Files.isRegularFile(source,NOFOLLOW_LINKS));
        byte[] snapshot=Files.readAllBytes(source);
        must(snapshot.length>0&&snapshot.length<262144);
        String before=StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(snapshot)).toString();
        String sourceHash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(snapshot));
        must(!before.matches("(?s).*\\\\u+[0-9a-fA-F]{4}.*"));
        var old=NativeLootRegistrationJavacPair.inspect(List.of(oldSdk),source.getFileName().toString(),before,
            true,NativeRegistryCompilerCompanions.Scope.empty());
        var adjusted=new StringBuilder(before);
        int ceiling=before.length();
        for(var e:old.edits()){
            must(e.end()<=ceiling&&before.substring(e.start(),e.end()).equals(e.expected()));
            adjusted.replace(e.start(),e.end(),e.replacement());
            ceiling=e.start();
        }
        must(!old.edits().isEmpty());
        var after=adjusted.toString();
        var proof=NativeLootRegistrationJavacPair.inspect(List.copyOf(target.inputs.keySet()),source.getFileName().toString(),
            after,false,NativeRegistryCompilerCompanions.Scope.empty());
        must(old.calls().equals(proof.calls())&&old.surrounding().equals(proof.surrounding()));
        target.verify();
        must(sourceHash.equals(sha(source))&&LEGACY.equals(sha(oldSdk)));
        return new Result(source,after,old.calls(),target.inputs.get(target.exactJar));
    }

    private static String sha(Path path)throws Exception{
        must(path.isAbsolute()&&Files.isRegularFile(path,NOFOLLOW_LINKS)&&path.toRealPath().equals(path));
        var md=MessageDigest.getInstance("SHA-256");
        try(var in=Files.newInputStream(path,NOFOLLOW_LINKS)){
            byte[] buf=new byte[65536];int n;
            while((n=in.read(buf))!=-1)md.update(buf,0,n);
        }
        return HexFormat.of().formatHex(md.digest());
    }
    private static void must(boolean ok){if(!ok)throw new IllegalArgumentException("Exact native ForgeGradle loot compiler binding not established");}
}

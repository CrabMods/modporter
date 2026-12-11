package com.modporter.rules.forge1122to1165;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/**
 * Records a verified configuration from a trusted live Gradle observer.
 * This proves neither a resolved Java compiler input nor packaged resources; it never authorizes Apply.
 */
final class ForgeLootAtEffectiveModel {
    static final String PLUGIN_SHA256="b235bb651b3ecc58c3eaadc3bbfd5c5788752d42ed1acfaa432388c28926c888";
    static final String AT_SHA256="79972c32ae8918189ebb1de8684a4eea56e80cecc6b72d5d4d25f6c58ba82917";
    static final String EXACT_MAPPING="1.16.5-36.2.42_mapped_snapshot_20210309-1.16.5";
    static final String AT_PATH="src/main/resources/META-INF/accesstransformer.cfg";
    private static final String SHA1="e99c5f01c1a2c272f490e0fefe9e8ecc9958d9f8";

    private final Path project, pluginJar, at;
    private final Map<Path,String> buildSources;
    private final String coordinate;
    private ForgeLootAtEffectiveModel(Path project,Path pluginJar,Path at,Map<Path,String> buildSources,String coordinate){
        this.project=project;this.pluginJar=pluginJar;this.at=at;this.buildSources=Map.copyOf(buildSources);this.coordinate=coordinate;
    }

    // An internal native launcher supplies these physical observations directly from its same run;
    // an owner-provided sidecar or raw stdout line is not accepted by this API or by normal Port.
    static ForgeLootAtEffectiveModel observe(Path project,Path pluginJar,List<Path> effectiveAccessFiles,
                                             String mappedDependency,List<Path> resources,List<Path> buildInputs)throws IOException {
        must(project.isAbsolute()&&Files.isDirectory(project,NOFOLLOW_LINKS)&&project.toRealPath().equals(project));
        Path at=project.resolve(AT_PATH);
        must(effectiveAccessFiles.equals(List.of(at))&&resources.stream().filter(at::equals).count()==1);
        var build=new LinkedHashMap<Path,String>();
        for(var path:buildInputs) {
            must(path.startsWith(project)&&!path.equals(at)&&!build.containsKey(path));
            build.put(path,sha(path,"SHA-256"));
        }
        must(build.containsKey(project.resolve("build.gradle"))||build.containsKey(project.resolve("build.gradle.kts")));
        must(mappedDependency.equals("net.minecraftforge:forge:"+EXACT_MAPPING+"_at_"+SHA1));
        var model=new ForgeLootAtEffectiveModel(project,pluginJar,at,build,mappedDependency);
        model.verifyUnchanged();
        return model;
    }

    void verifyUnchanged()throws IOException {
        must(project.toRealPath().equals(project));
        must(sha(pluginJar,"SHA-256").equals(PLUGIN_SHA256));
        must(Files.size(at)<1024&&sha(at,"SHA-256").equals(AT_SHA256)&&sha(at,"SHA-1").equals(SHA1));
        for(var build:buildSources.entrySet())must(sha(build.getKey(),"SHA-256").equals(build.getValue()));
    }
    /** The trusted observer calls only after actual ProcessResources finishes successfully. */
    ResourcesObserved confirmResources(Path liveOutputDirectory)throws IOException {
        verifyUnchanged();
        must(liveOutputDirectory.equals(project.resolve("build/resources/main"))&&
             Files.isDirectory(liveOutputDirectory,NOFOLLOW_LINKS)&&liveOutputDirectory.toRealPath().equals(liveOutputDirectory));
        Path processed=liveOutputDirectory.resolve("META-INF/accesstransformer.cfg");
        must(!Files.isSameFile(at,processed)&&Files.size(processed)<1024&&sha(processed,"SHA-256").equals(AT_SHA256));
        return new ResourcesObserved(this,processed);
    }

    record ResourcesObserved(ForgeLootAtEffectiveModel model,Path processed) {
        void verifyUnchanged()throws IOException {
            model.verifyUnchanged();
            must(!Files.isSameFile(model.at,processed)&&Files.size(processed)<1024&&sha(processed,"SHA-256").equals(AT_SHA256));
        }
        String status(){ return "EFFECTIVE_MODEL_AND_RESOURCE_ONLY"; }
    }
    String selectedCoordinate(){ return coordinate; }
    Path projectPath(){ return project; }
    String status(){ return "MODEL_ONLY_UNRESOLVED"; }

    private static String sha(Path p,String algorithm)throws IOException {
        must(p.isAbsolute()&&Files.isRegularFile(p,NOFOLLOW_LINKS)&&p.toRealPath().equals(p));
        try {
            var digest=MessageDigest.getInstance(algorithm);
            try(var in=Files.newInputStream(p,NOFOLLOW_LINKS)){
                byte[] b=new byte[16384];
                int n;
                while((n=in.read(b))!=-1)digest.update(b,0,n);
            }
            return HexFormat.of().formatHex(digest.digest());
        }catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static void must(boolean yes){if(!yes)throw new IllegalArgumentException("Effective ForgeGradle loot access binding is not proven");}
}

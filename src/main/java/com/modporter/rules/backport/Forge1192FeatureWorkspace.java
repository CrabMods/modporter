package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact;
import com.modporter.core.provenance.TrustedNativeReceipt;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Pattern;

/** An explicit, independently witnessed workspace restore. No remote publication or default activation. */
final class Forge1192FeatureWorkspace {
 static final String RUNTIME_SHA="8da6833d62b01be3dfdc24d96f0dddc1e3d29a683bda7e23fdfea4aada8302d9";
 private static final String GROUP="org.modporter.compat", ART="forge1192-feature-datagen-runtime", VERSION="1.0.1";
 private static final String DIR=".modporter/forge1192-feature-datagen";
 private static final String SCRIPT=DIR+"/jarjar.gradle";
 private static final String RECEIPT=DIR+"/verified-native-witness.tsv";
 private static final String MAVEN=DIR+"/maven/"+GROUP.replace('.','/')+"/"+ART+"/"+VERSION+"/"+ART+"-"+VERSION;
 static final String ROUTE="forge1201-forge1192", SCOPE="pre-world-feature-datagen";
 private final TrustedNativeReceipt.Trust trust;
 private final byte[] srg,nativeReceipt;
 record Witness(String inputSha,String targetSha,String verifiedConsumerSha,String generatedJsonSha){}
 private Forge1192FeatureWorkspace(TrustedNativeReceipt.Trust trust,byte[] srg,byte[] nativeReceipt){
  this.trust=trust;this.srg=srg;this.nativeReceipt=nativeReceipt;
 }
 static Forge1192FeatureWorkspace load(Path root,Artifact runtime,Artifact witness,Path authority)throws IOException {
  require(authority!=null,"No separately selected owner native authority");
  byte[] jar=readImmutable(root,runtime,RUNTIME_SHA,131072);
  byte[] receipt=readImmutable(root,witness,witness.sha256(),8192);
  try { return new Forge1192FeatureWorkspace(TrustedNativeReceipt.fromOwnerDeployment(authority,root),jar,receipt); }
  catch(java.security.GeneralSecurityException | UnsupportedOperationException x) {
   throw new IllegalArgumentException("Unable to load separately configured native authority",x);
  }
 }
 Witness requireFor(String original,String emitted,String compilerClosure) {
  try {
   var scope=new TrustedNativeReceipt.Workspace(ROUTE,SCOPE,original,emitted,compilerClosure,RUNTIME_SHA);
   var inspected=TrustedNativeReceipt.requireWorkspace(nativeReceipt,trust,scope);
   return new Witness(original,emitted,inspected.subject().executablePayloadSha(),inspected.generatedOutputsSha256());
  } catch(java.security.GeneralSecurityException x) {
   throw new IllegalArgumentException("Native evidence verification failed",x);
  }
 }
 static String fingerprint(Map<String,String> files) {
  var out=new StringBuilder();
  new TreeMap<>(files).forEach((path,digest)->{
   require(Pattern.matches("[A-Za-z0-9_.$/-]+",path)&&Pattern.matches("[a-f0-9]{64}",digest),"Noncanonical reviewed workspace fingerprint input");
   out.append(path).append('\t').append(digest).append('\n');
  });
  return sha(out.toString().getBytes(StandardCharsets.US_ASCII));
 }
 static String compilerClosure(List<Artifact> modern,List<Artifact> legacy) {
  var out=new StringBuilder();
  for(var group:List.of(modern,legacy)){
   out.append(group.size()).append('\n');
   group.forEach(x->out.append(x.sha256()).append('\n'));
  }
  return sha(out.toString().getBytes(StandardCharsets.US_ASCII));
 }
 static String runtimeDigest(){return RUNTIME_SHA;}
 /** Caller verifies the complete migrated ordinary workspace, before and after invoking this local packaging step. */
 Map<String,String> provision(Path workspace,byte[] baselineBuild)throws IOException {
  var base=workspace.resolve(".modporter");require(!Files.exists(base,LinkOption.NOFOLLOW_LINKS),"Destination already has ModPorter state");
  var build=workspace.resolve("build.gradle");
  require(Files.isRegularFile(build,LinkOption.NOFOLLOW_LINKS)&&Arrays.equals(Files.readAllBytes(build),baselineBuild),
     "Generated native ForgeGradle envelope changed before runtime linking");
  byte[] linked=linkedBuild(baselineBuild);
  var pending=new LinkedHashMap<String,byte[]>();
  pending.put(SCRIPT,script().getBytes(StandardCharsets.UTF_8));
  pending.put(RECEIPT,nativeReceipt);
  pending.put(MAVEN+".jar",srg);
  pending.put(MAVEN+".pom",pom().getBytes(StandardCharsets.UTF_8));
  Files.createDirectory(base); // no replacement of pre-existing user state
  for(var row:pending.entrySet()){
   var at=workspace.resolve(row.getKey());
   Files.createDirectories(at.getParent());
   Files.write(at,row.getValue(),StandardOpenOption.CREATE_NEW);
  }
  require(Arrays.equals(Files.readAllBytes(build),baselineBuild),"Build changed during runtime linking");
  atomicallyReplace(build,linked);
  var expected=new LinkedHashMap<String,String>();
  pending.forEach((k,v)->expected.put(k,sha(v)));expected.put("build.gradle",sha(linked));
  return Map.copyOf(expected);
 }
 static String targetIdentity(Map<String,String> base) {
  var inputs=new LinkedHashMap<>(base);
  inputs.put(SCRIPT,sha(script().getBytes(StandardCharsets.UTF_8)));
  inputs.put(MAVEN+".jar",RUNTIME_SHA);
  inputs.put(MAVEN+".pom",sha(pom().getBytes(StandardCharsets.UTF_8)));
  inputs.put("build-link-intent",sha(("\napply from: '"+SCRIPT+"'\n").getBytes(StandardCharsets.UTF_8)));
  return fingerprint(inputs);
 }
 static Map<String,byte[]> unsignedStagingBinding(Path project,Artifact runtime,byte[] baselineBuild)throws IOException {
  return Map.of("build.gradle",linkedBuild(baselineBuild),SCRIPT,script().getBytes(StandardCharsets.UTF_8),
      MAVEN+".pom",pom().getBytes(StandardCharsets.UTF_8),MAVEN+".jar",readImmutable(project,runtime,RUNTIME_SHA,131072));
 }
 private static byte[] linkedBuild(byte[] baselineBuild) {
  var append=("\napply from: '"+SCRIPT+"'\n").getBytes(StandardCharsets.UTF_8);
  byte[] linked=Arrays.copyOf(baselineBuild,baselineBuild.length+append.length);
  System.arraycopy(append,0,linked,baselineBuild.length,append.length);
  return linked;
 }
 static void atomicallyReplace(Path destination,byte[] bytes)throws IOException{
  var tmp=Files.createTempFile(destination.getParent(),".feature-producer-",".part");
  try{Files.write(tmp,bytes);Files.move(tmp,destination,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
  finally{Files.deleteIfExists(tmp);}
 }
 private static byte[] readImmutable(Path root,Artifact artifact,String digest,int limit)throws IOException{
  var file=artifact.path();require(file.isAbsolute()&&file.equals(file.toRealPath())&&!file.startsWith(root)&&
     Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)&&Files.size(file)>0&&Files.size(file)<=limit,"Missing external reviewed feature input");
  require(Pattern.matches("[a-f0-9]{64}",digest)&&artifact.sha256().equals(digest),"Unexpected externally supplied runtime/native witness digest");
  var a=Files.readAllBytes(file);
  require(a.length<=limit&&sha(a).equals(digest),"Exact runtime/native witness bytes differ");return a;
 }
 private static String pom(){return "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><modelVersion>4.0.0</modelVersion>"+
     "<groupId>"+GROUP+"</groupId><artifactId>"+ART+"</artifactId><version>"+VERSION+"</version></project>\n";}
 private static String script(){return """
   // ModPorter reviewed canonical Forge feature runtime. The local repository owns only its exact SRG release.
   import java.security.MessageDigest
   import java.util.zip.ZipFile
   import groovy.json.JsonSlurper
   def grp='%s'; def art='%s'; def ver='%s'; def wanted='%s'
   def repo=project.file('%s/maven')
   def sha={ byte[] d -> MessageDigest.getInstance('SHA-256').digest(d).encodeHex().toString() }
   def artifact=new File(repo,grp.replace('.','/')+'/'+art+'/'+ver+'/'+art+'-'+ver+'.jar')
   if(!plugins.hasPlugin('net.minecraftforge.gradle')||!artifact.isFile()||sha(artifact.bytes)!=wanted)
       throw new GradleException('Invalid immutable feature datagen runtime')
   repositories {
       exclusiveContent {
           forRepository { maven { name='ModPorterFeatureDatagen'; url=repo.toURI() } }
           filter { includeVersion(grp,art,ver) }
       }
   }
   ['jarJar','compileOnly','runtimeOnly'].each { n ->
       if(configurations.getByName(n).allDependencies.any { it.group==grp && it.name==art })
           throw new GradleException('Conflicting feature datagen runtime declaration: '+n)
   }
   def coordinate=grp+':'+art+':'+ver
   dependencies { compileOnly fg.deobf(coordinate); runtimeOnly fg.deobf(coordinate) }
   def dep=dependencies.add('jarJar',fg.deobf(coordinate)) { transitive=false }
   def jj=extensions.getByName('jarJar')
   jj.enable(); jj.ranged(dep,'['+ver+']'); jj.pin(dep,ver)
   def verifyPinned={ File outer ->
       new ZipFile(outer).withCloseable { z ->
           def meta=Collections.list(z.entries()).findAll { it.name=='META-INF/jarjar/metadata.json' }
           if(meta.size()!=1) throw new GradleException('Missing unique native JarJar metadata')
           def rows=z.getInputStream(meta[0]).withCloseable { new JsonSlurper().parse(it) }.jars.findAll {
               it.identifier.group==grp && it.identifier.artifact==art
           }
           if(rows.size()!=1 || rows[0].version.artifactVersion!=ver || rows[0].isObfuscated != true ||
              !(rows[0].version.range in ['['+ver+']','['+ver+','+ver+']']))
               throw new GradleException('Wrong feature datagen runtime JarJar coordinate')
           def members=Collections.list(z.entries()).findAll { it.name==rows[0].path }
           if(members.size()!=1 || !rows[0].path.startsWith('META-INF/jarjar/') ||
              z.getInputStream(members[0]).withCloseable { sha(it.bytes) }!=wanted)
               throw new GradleException('Wrong nested feature datagen runtime bytes')
       }
   }
   tasks.named('jarJar').configure { t -> doLast { verifyPinned(t.archiveFile.get().asFile) } }
   tasks.matching { it.name=='reobfJarJar' }.configureEach {
       doLast { verifyPinned(tasks.named('jarJar').get().archiveFile.get().asFile) }
   }
   """.formatted(GROUP,ART,VERSION,RUNTIME_SHA,DIR);}
 static String sha(byte[] b){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));}
  catch(java.security.NoSuchAlgorithmException x){throw new AssertionError(x);}}
 private static void require(boolean ok,String message){if(!ok)throw new IllegalArgumentException(message);}
}

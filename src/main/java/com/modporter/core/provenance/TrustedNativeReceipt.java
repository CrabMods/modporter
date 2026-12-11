package com.modporter.core.provenance;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;
import java.util.regex.Pattern;

/** Read-only receipt loader. Trust comes from the deployment, never from a project manifest. */
public final class TrustedNativeReceipt {
 private static final Pattern HEX=Pattern.compile("[a-f0-9]{64}");
 private static final Pattern ID=Pattern.compile("[a-z0-9][a-z0-9_.+-]{0,95}");
 private static final List<String> FIELDS=List.of("schema","issuer","route","scope","source","target","sdk","runtime",
     "executable","verifier","raw","outputs","signature");
 private TrustedNativeReceipt(){}
 public record Workspace(String route,String scope,String inputSha,String targetSha,String sdkSha,String runtimeSha) {
  public Workspace { checkedId(route);checkedId(scope);List.of(inputSha,targetSha,sdkSha,runtimeSha).forEach(TrustedNativeReceipt::checkedHash); }
 }
 public record Subject(String route,String scope,String inputSha,String targetSha,String sdkSha,String runtimeSha,String executablePayloadSha) {
  public Subject { checkedId(route);checkedId(scope);List.of(inputSha,targetSha,sdkSha,runtimeSha,executablePayloadSha).forEach(TrustedNativeReceipt::checkedHash); }
  public Workspace workspace(){return new Workspace(route,scope,inputSha,targetSha,sdkSha,runtimeSha);}
 }
 /** Provisioned by the owner of the verifier deployment, not a per-project input. */
 public static final class Trust {
  private final PublicKey key;
  private final String info;
  private final Set<String> routesAndScopes;
  private final Set<String> verifierDigests;
  private Trust(PublicKey key,Set<String> routeScopes,Set<String> digests){
   this.info=sha(key.getEncoded());this.key=key;this.routesAndScopes=Set.copyOf(routeScopes);this.verifierDigests=Set.copyOf(digests);
  }
  public static Trust fromOwnerConfiguration(byte[] publicDer,Map<String,Set<String>> admittedRoutesAndScopes,Set<String> admittedVerifiers)
      throws GeneralSecurityException {
   require(publicDer.length<=1024 && !admittedRoutesAndScopes.isEmpty() && !admittedVerifiers.isEmpty(),"Empty or excessive trusted authority configuration");
   var allow=new HashSet<String>();
   admittedRoutesAndScopes.forEach((route,scopes)->{checkedId(route);scopes.forEach(scope->{checkedId(scope);allow.add(route+"/"+scope);});});
   admittedVerifiers.forEach(TrustedNativeReceipt::checkedHash);
   return new Trust(KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(publicDer.clone())),allow,admittedVerifiers);
  }
  public String issuerKeySha256(){return info;}
 }
 /**
  * Explicit deployment setting. This path must come from the trusted caller's process configuration,
  * never from a route/input manifest or project JVM properties.
  */
 public static Trust fromOwnerDeployment(Path config,Path project)throws IOException,GeneralSecurityException {
  require(config.isAbsolute()&&config.equals(config.normalize())&&config.equals(config.toRealPath())&&
      !config.startsWith(project.toRealPath())&&Files.isRegularFile(config,LinkOption.NOFOLLOW_LINKS)&&Files.size(config)<=8192,
      "Owner native authority must be a physical external deployment file");
  var parent=config.getParent();
  var user=ProcessHandle.current().info().user().orElseThrow(()->new IllegalArgumentException("Unknown deployment process owner"));
  require(Files.getOwner(config).getName().equals(user)&&Files.getOwner(parent).getName().equals(user),
      "Native authority deployment file and its directory must be process-owned");
  require(Files.getPosixFilePermissions(parent).equals(java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"))&&
      Files.getPosixFilePermissions(config).equals(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")),
      "Native authority deployment file must be mode 0600 in a private 0700 directory");
  var data=Files.readAllBytes(config);
  require(data.length<=8192,"Authority deployment file changed while being read");
  var lines=new String(data,StandardCharsets.US_ASCII).lines().toList();
  require(lines.size()>=4&&lines.get(0).equals("schema\tmodporter-owner-native-authority-v1"),"Invalid native authority deployment format");
  byte[] der=null; var admitted=new HashMap<String,Set<String>>();var verifiers=new LinkedHashSet<String>();
  for(var line:lines.subList(1,lines.size())){
   var cols=line.split("\\t",-1);
   if(cols.length==2&&cols[0].equals("public-key")&&der==null)der=Base64.getDecoder().decode(cols[1]);
   else if(cols.length==3&&cols[0].equals("approve")){
    checkedId(cols[1]);checkedId(cols[2]);
    require(admitted.computeIfAbsent(cols[1],x->new LinkedHashSet<>()).add(cols[2]),"Duplicate native authority admission");
   } else if(cols.length==2&&cols[0].equals("verifier")){
    checkedHash(cols[1]); require(verifiers.add(cols[1]),"Duplicate native verifier admission");
   } else throw new IllegalArgumentException("Unknown or duplicate native authority field");
  }
  require(der!=null,"No configured trusted native authority public key");
  return Trust.fromOwnerConfiguration(der,admitted,verifiers);
 }
 public static final class Verified {
  private final Subject subject;
  private final String receiptSha,rawSha,outputsSha,verifierSha;
  private Verified(Subject subject,String receiptSha,String rawSha,String outputsSha,String verifierSha) {
   this.subject=subject;this.receiptSha=receiptSha;this.rawSha=rawSha;this.outputsSha=outputsSha;this.verifierSha=verifierSha;
  }
  public Subject subject(){return subject;}
  public String receiptSha256(){return receiptSha;}
  public String stdoutSha256(){return rawSha;}
  public String generatedOutputsSha256(){return outputsSha;}
  public String verifierSha256(){return verifierSha;}
 }
 public static Verified requireExact(Path receipt,Path project,Trust trust,Subject actual)throws IOException,GeneralSecurityException {
  require(trust!=null,"No owner-configured native receipt authority");
  require(receipt.isAbsolute()&&receipt.equals(receipt.normalize())&&receipt.equals(receipt.toRealPath())&&
      !receipt.startsWith(project.toRealPath())&&Files.isRegularFile(receipt,LinkOption.NOFOLLOW_LINKS)&&Files.size(receipt)<=8192,
      "Receipt must be a physical bounded file outside the project");
  return requireExact(Files.readAllBytes(receipt),trust,actual);
 }
 public static Verified requireExact(byte[] receipt,Trust trust,Subject actual)throws GeneralSecurityException {
  var signed=requireWorkspace(receipt,trust,actual.workspace());
  require(actual.equals(signed.subject()),"Receipt does not cover this exact executable artifact payload");
  return signed;
 }
 public static Verified requireWorkspace(byte[] receipt,Trust trust,Workspace actual)throws GeneralSecurityException {
  require(receipt.length>0&&receipt.length<=8192&&trust!=null,"Invalid receipt or absent trusted authority");
  var text=new String(receipt,StandardCharsets.US_ASCII);
  require(Arrays.equals(text.getBytes(StandardCharsets.US_ASCII),receipt)&&text.endsWith("\n")&&!text.contains("\r"),
      "Noncanonical receipt encoding");
  var parsed=text.substring(0,text.length()-1).split("\n",-1);
  require(parsed.length==FIELDS.size(),"Incorrect native receipt field count");
  var fields=new ArrayList<String>();
  for(int i=0;i<parsed.length;i++){
   var kv=parsed[i].split("\\t",-1);
   require(kv.length==2&&kv[0].equals(FIELDS.get(i))&&!kv[1].isEmpty(),"Unexpected native receipt field");
   fields.add(kv[1]);
  }
  require(fields.get(0).equals("modporter-native-scoped-receipt-v1")&&fields.get(1).equals(trust.info),"Incorrect receipt schema or issuer");
  var measured=new Subject(fields.get(2),fields.get(3),fields.get(4),fields.get(5),fields.get(6),fields.get(7),fields.get(8));
  require(measured.workspace().equals(actual)&&trust.routesAndScopes.contains(measured.route()+"/"+measured.scope()),"Receipt does not cover this exact route and subject");
  var v=fields.get(9);var stdout=fields.get(10);var outputs=fields.get(11);
  List.of(v,stdout,outputs).forEach(TrustedNativeReceipt::checkedHash);
  require(trust.verifierDigests.contains(v),"Unknown native evidence verifier");
  var signature=Base64.getDecoder().decode(fields.get(12));require(signature.length==64&&
       Base64.getEncoder().encodeToString(signature).equals(fields.get(12)),"Noncanonical detached Ed25519 signature");
  var signed=canonicalPayload(trust.info,measured,v,stdout,outputs);
  var prefix=String.join("\n",Arrays.copyOf(parsed,parsed.length-1))+"\n";
  require(Arrays.equals(signed,prefix.getBytes(StandardCharsets.US_ASCII)),"Receipt body is not canonical");
  var verifier=Signature.getInstance("Ed25519");verifier.initVerify(trust.key);verifier.update(signed);
  require(verifier.verify(signature),"Native receipt signature did not verify");
  return new Verified(measured,sha(receipt),stdout,outputs,v);
 }
 static byte[] canonicalPayload(String authority,Subject s,String verifier,String raw,String outputs){
  var vals=List.of("modporter-native-scoped-receipt-v1",authority,s.route(),s.scope(),s.inputSha(),s.targetSha(),s.sdkSha(),
      s.runtimeSha(),s.executablePayloadSha(),verifier,raw,outputs);
  var bytes=new StringBuilder();
  for(int i=0;i<vals.size();i++) bytes.append(FIELDS.get(i)).append('\t').append(vals.get(i)).append('\n');
  return bytes.toString().getBytes(StandardCharsets.US_ASCII);
 }
 static String sha(byte[] b){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));}
  catch(NoSuchAlgorithmException x){throw new AssertionError(x);}}
 private static void checkedId(String s){require(ID.matcher(s).matches(),"Invalid receipt selector");}
 private static void checkedHash(String s){require(HEX.matcher(s).matches(),"Invalid receipt SHA-256");}
 private static void require(boolean ok,String m){if(!ok)throw new IllegalArgumentException(m);}
}

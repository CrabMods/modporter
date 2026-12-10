package com.modporter.rules.backport.dependencies;

import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** First narrow Groovy project-owner normalization for the historical 1.20.1 Forge fork.
 * Independent of project/module/mod IDs. Exotic or unverifiable inputs are unchanged.
 * This constructs a source plan, not Gradle or runtime acceptance.
 */
public final class HistoricalForgeOwner {
  private static final String SOURCE_MCP_SHA="f46d1050d8bed9046886b90a0d2fb80b4c6b5120fc35d32e5d37498dbe0a6d2a";
  private static final String SOURCE_USERDEV_SHA="6fdc3208d60ccac4b16426dd2c167ed36a0d6e64f9db299618ecdd17c20ef30f";
  private static final String SOURCE_SUGARCANE_SHA="2e64343e0482b9edd8d6e8a828a851acb744422dbb07b47663afa78b6e2d3fa7";
  private static final String SOURCE_SUGARCANE_POM_SHA="b111051519d675b5e92827fe2c8b95cdc5a97ea6703ef4b60c6bcd62df21dcba";
  private static final String REPOSITORY="https://maven.minecraftforge.net/";
  private static final int FLAGS=Pattern.MULTILINE;
  private static final String H="[ \\t]";
  private static final String E="(?=\\r?$)";
  private record Edit(int start,int end,String value){}
  private record Block(String name,int open){}
  public record Inputs(String build,String settings,String properties) {}
  public record Result(Inputs output, List<String> decisions, List<String> errors) {
    public Result {decisions=List.copyOf(decisions);errors=List.copyOf(errors);}
  }
  /** Authority is acquired by validating actual immutable publisher bytes; not accepted as project metadata. */
  public static final class Authority {
    private Authority(){}
    public static Authority verified(byte[] neoforgeUserdev,byte[] sourceMcp,byte[] sugarcane,byte[] sugarcanePom) {
      trust(neoforgeUserdev,SOURCE_USERDEV_SHA);
      trust(sourceMcp,SOURCE_MCP_SHA);
      trust(sugarcane,SOURCE_SUGARCANE_SHA);
      trust(sugarcanePom,SOURCE_SUGARCANE_POM_SHA);
      return new Authority();
    }
  }
  private HistoricalForgeOwner(){}
  public static Result inspect(Inputs original, Authority authority) {
    try {
      var code=commentsMasked(original.build());
      if (!code.contains("net.neoforged.gradle")&&!code.contains("net.neoforged:forge:")) return new Result(original,List.of(),List.of());
      require(authority!=null,"Historical Forge fork and authored mapping carrier must first be digest verified");
      var props=commentsMasked(original.properties());
      require(!original.properties().startsWith("\uFEFF")&&!props.contains("\\"),"Alternate Gradle property encoding is unsupported");
      var mc=one(props,"^"+H+"*mc_version"+H+"*="+H+"*(1\\.20\\.1)"+H+"*"+E);
      var neo=one(props,"^"+H+"*neoforge_version"+H+"*="+H+"*(47\\.1\\.70)"+H+"*"+E);
      var maps=one(props,"^"+H+"*mappings"+H+"*="+H+"*(2023\\.08\\.20-1\\.20\\.1)"+H+"*"+E);
      for(var p:List.of("mc_version","neoforge_version","mappings")){
        require(count(props,"^"+H+"*"+p+"(?="+H+"|[:=]|\\r?$)")==1,"Duplicate or alternate property "+p);
      }
      for(var p:List.of("forge_version","mapping_channel","mapping_version")){
        require(count(props,"^"+H+"*"+p+"(?="+H+"|[:=]|\\r?$)")==0,"Target property already has a separate owner: "+p);
      }
      var plugin=one(code,"^"+H+"*id"+H+"+(['\"])net\\.neoforged\\.gradle\\1"+H+"+version"+H+"+(['\"])(\\[6\\.0\\.13,"+H+"*6\\.2\\))\\2"+H+"*"+E);
      var dependency=one(code,"^"+H+"*minecraft"+H+"+\"(net\\.neoforged:forge:\\$\\{project\\.mc_version}-\\$\\{project\\.neoforge_version})\""+H+"*"+E);
      var mapping=one(code,"^"+H+"*(mappings"+H+"+channel:"+H+"*(['\"])sugarcane\\2,"+H+"*version:"+H+"*project\\.mappings)"+H+"*"+E);
      mustScope(code,plugin.start(),"plugins");
      mustScope(code,dependency.start(),"dependencies");
      mustScope(code,mapping.start(),"minecraft");
      require(count(code,"net\\.neoforged\\.gradle")==1&&count(code,"net\\.neoforged:forge:")==1,"Source loader has multiple declared owners");
      require(count(code,"\\bneoforge_version\\b")==1&&count(code,"\\bproject\\.mappings\\b")==1,"Source compatibility properties have additional executable uses");
      String settings=commentsMasked(original.settings());
      var repo=one(settings,"^"+H+"*repositories"+H+"*\\{"+H+"*"+E);
      mustScope(settings,repo.start(),"pluginManagement");
      int clos=closingScope(settings,repo.end(),"repositories");
      require(clos>=0,"Incomplete pluginManagement repositories scope");
      String br=original.build();
      String oldPlugin=br.substring(plugin.start(),plugin.end());
      String newPlugin=oldPlugin.replace("net.neoforged.gradle","net.minecraftforge.gradle").replace(plugin.group(3),"6.0.54");
      String newline=original.properties().contains("\r\n")?"\r\n":"\n";
      String targetProperties=replace(original.properties(),List.of(new Edit(mc.start(1),mc.end(1),"1.19.2")));
      if(!targetProperties.endsWith("\n"))targetProperties+=newline;
      targetProperties+=newline+"forge_version=43.5.0"+newline+"mapping_channel=official"+newline+"mapping_version=1.19.2"+newline;
      String targetBuild=replace(br,List.of(new Edit(plugin.start(),plugin.end(),newPlugin),
          new Edit(dependency.start(1),dependency.end(1),"net.minecraftforge:forge:${project.mc_version}-${project.forge_version}"),
          new Edit(mapping.start(1),mapping.end(1),"mappings channel: project.mapping_channel, version: project.mapping_version")));
      String targetSettings=original.settings();
      if(!settings.substring(repo.end(),clos).contains(REPOSITORY)){
        int startOfClosing=settings.lastIndexOf('\n',clos)+1;
        require(settings.substring(startOfClosing,clos).isBlank(),"Plugin repository close is not in the supported line form");
        String indent=settings.substring(startOfClosing,clos);
        String newLine=targetSettings.contains("\r\n")?"\r\n":"\n";
        targetSettings=replace(targetSettings,List.of(new Edit(startOfClosing,startOfClosing,
            indent+"    maven { url = '"+REPOSITORY+"' }"+newLine)));
      }
      // The authored channel/parser/plugins, original property aliases, repositories and exact
      // external JarJar dependencies are not deleted. Separate dependency/API migration follows.
      return new Result(new Inputs(targetBuild,targetSettings,targetProperties),List.of(
        "Proved source net.neoforged:forge:"+mc.group(1)+"-"+neo.group(1)+" and sugarcane:"+maps.group(1),
        "Target native ForgeGradle 6.0.54 / Forge 43.5.0 with target official mappings",
        "Authored source overlay is retained as evidence, not handed to a different Minecraft version"),List.of());
    } catch(IllegalArgumentException failure){
      return new Result(original,List.of(),List.of(failure.getMessage()));
    }
  }
  private static void trust(byte[] bytes,String sha){
    require(bytes!=null,"Missing verified source publisher artifact");
    try {
      require(MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(bytes),HexFormat.of().parseHex(sha)),
          "Source artifact differs from the verified publisher digest");
    }catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
  }
  private static int count(String s,String p){return (int)Pattern.compile(p,FLAGS).matcher(s).results().count();}
  private static java.util.regex.MatchResult one(String s,String p){
    var m=Pattern.compile(p,FLAGS).matcher(s);
    require(m.find(),"Required unambiguous literal Gradle source binding not found: "+p);
    var r=m.toMatchResult();require(!m.find(),"Ambiguous literal Gradle source binding: "+p);return r;
  }
  private static void require(boolean p,String reason){if(!p)throw new IllegalArgumentException(reason);}
  private static String replace(String src,List<Edit> edits) {
    var t=new StringBuilder(src);
    var sorted=new ArrayList<>(edits);
    sorted.sort(java.util.Comparator.comparingInt(Edit::start).reversed());
    for(var e:sorted)t.replace(e.start,e.end,e.value);return t.toString();
  }
  /** Ignore only demonstrably inactive comments. Groovy exotic/multiline quotes are outside this route. */
  static String commentsMasked(String in) {
    var result=new StringBuilder(in);
    char q=0;
    for(int i=0;i<in.length();i++){
      char c=in.charAt(i),n=i+1<in.length()?in.charAt(i+1):0;
      if(q!=0) {
        if(c=='\\'){i++;continue;}
        if(c==q)q=0;
        if(c=='\n'||c=='\r')throw new IllegalArgumentException("Unsupported multiline Gradle literal");
        continue;
      }
      if(c=='"'||c=='\''){
        require(!(n==c&&i+2<in.length()&&in.charAt(i+2)==c),"Unsupported triple-quoted Gradle literal");
        q=c;continue;
      }
      if(c=='/'&&(n=='/'||n=='*')){
        int stop=n=='/'?in.indexOf('\n',i+2):in.indexOf("*/",i+2);
        if(n=='*'){require(stop>=0,"Unclosed Gradle comment");stop+=2;}
        if(stop<0)stop=in.length();
        for(int j=i;j<stop;j++)if(in.charAt(j)!='\n'&&in.charAt(j)!='\r')result.setCharAt(j,' ');
        i=stop-1;
      }
    }
    require(q==0,"Unclosed Gradle literal");
    return result.toString();
  }
  private static List<Block> scopes(String in,int end){
    var stack=new ArrayDeque<Block>();
    var ident=Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)[ \\t]*$");
    char q=0;
    for(int i=0;i<end;i++){
      char c=in.charAt(i);
      if(q!=0){
        if(c=='\\'){i++;continue;}
        if(c==q)q=0;
        continue;
      }
      if(c=='"'||c=='\''){q=c;continue;}
      if(c=='{'){
        int previousLine=in.lastIndexOf('\n',i)+1;
        var tail=ident.matcher(in.substring(previousLine,i));
        stack.addLast(new Block(tail.find()?tail.group(1):"",i));
      } else if(c=='}'){
        require(!stack.isEmpty(),"Unbalanced Gradle block");stack.removeLast();
      }
    }
    return List.copyOf(stack);
  }
  static void mustScope(String code,int start,String... names){
    require(scopes(code,start).stream().map(Block::name).toList().equals(Arrays.asList(names)),
       "Source binding is outside its exact Gradle block owner: "+String.join("/",names));
  }
  private static int closingScope(String code,int start,String name){
    var owner=scopes(code,start);
    require(!owner.isEmpty() && owner.get(owner.size()-1).name.equals(name),"Expected repository block");
    char q=0;int depth=1;
    for(int i=start;i<code.length();i++){
      char c=code.charAt(i);
      if(q!=0){if(c=='\\'){i++;continue;}if(c==q)q=0;continue;}
      if(c=='"'||c=='\''){q=c;continue;}
      if(c=='{')depth++;
      if(c=='}'&&--depth==0)return i;
    }
    return -1;
  }
}

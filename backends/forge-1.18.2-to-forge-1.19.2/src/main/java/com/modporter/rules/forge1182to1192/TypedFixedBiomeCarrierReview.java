package com.modporter.rules.forge1182to1192;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

/** Read-only rule for a selected native BIOME_SOURCE dispatch value, not a scanner or a publisher.
 *  Its HOLD result is never evidence that a release actually produced this inline occurrence. */
public final class TypedFixedBiomeCarrierReview {
    private TypedFixedBiomeCarrierReview() {}
    private static final int MAX_BYTES = 1_000_000;
    private static final String FIXED="net/minecraft/world/level/biome/FixedBiomeSource.class";
    private static final String DISPATCH="net/minecraft/world/level/biome/BiomeSource.class";
    private static final String HOLDER="net/minecraft/resources/RegistryFileCodec.class";
    private static final String BIOME="net/minecraft/world/level/biome/Biome.class";
    private static final String OLD_PATCHED="fa72f90519ebefdce203837301e71c2f4401a740fc0d1425ba7fafb458256180";
    private static final String OLD_VANILLA="21e577a279080a511f8349e9293b05ddcbbf4c06c0d4392f313c0404ff5a67be";
    private static final String TARGET="d3a7bf19f214dccbce1bcea3e2fd67ac4d342d519461efcab29dc53d9af301b4";
    private static final Set<String> CATEGORIES=Set.of("none","taiga","extreme_hills","jungle","mesa","plains",
         "savanna","icy","the_end","beach","forest","ocean","desert","river","swamp","mushroom","nether","underground","mountain");
    private static final Set<String> BIOME_PAYLOAD=Set.of("precipitation","temperature","downfall","effects","carvers","features","spawners","spawn_costs");

    public enum Verdict {
        REFERENCED_NATIVE_BIOME_NOT_INLINE,
        NAMED_INLINE_NOT_ANONYMOUS,
        HOLD_UNAUTHENTICATED_NATIVE_INLINE_OCCURRENCE
    }
    public record Report(Verdict state,String carrier,String slot,String historicalCategory,
                         String exactOldBytesSha256,String exactTargetBytesSha256) {}

    /** Only the exact verified source/target SDK pair can review this currently supported carrier. */
    public static Report review(Path oldPatched,Path oldServer,Path targetNamed, byte[] exactOldBytes,
                byte[] exactTargetBytes,String independentlyApprovedOldBytes,String independentlyApprovedTargetBytes)throws Exception{
        Objects.requireNonNull(exactOldBytes);Objects.requireNonNull(exactTargetBytes);
        require(exactOldBytes.length>0 && exactOldBytes.length<=MAX_BYTES&&exactTargetBytes.length>0&&exactTargetBytes.length<=MAX_BYTES,
            "raw carrier over budget");
        var old=exactOldBytes.clone();var target=exactTargetBytes.clone();
        require(Objects.equals(independentlyApprovedOldBytes,sha(old))&&Objects.equals(independentlyApprovedTargetBytes,sha(target)),
            "selected raw carrier SHA mismatch");
        checkArchive(oldPatched,OLD_PATCHED,Map.of(BIOME,"c1b9d4bf958a3721329c49448db4b11f5ff5b0e0174c270fcef3b6bf74b59aeb"),
            Set.of(FIXED,HOLDER,DISPATCH));
        checkArchive(oldServer,OLD_VANILLA,Map.of(
            FIXED,"3bb32d606263dc10a54204dc316fd18767aeb132c6cefa95f485f975e8045317",
            DISPATCH,"66cb949d6a2118dc6cedad86ccca220293b557018b40d81dd95f00644505642b",
            HOLDER,"d3d1b2fed9eb4934db0cf03489e3cc98746856c6018da7b15d4036ab0c593043"),Set.of());
        checkArchive(targetNamed,TARGET,Map.of(
            FIXED,"7fed990bef9685743ec018b59c398458b164cf8170b8958efb9252de0f707576",
            DISPATCH,"e98400216e33ed74b097b783f17a91cdef325fc5d1cbdef13cf4e7cca21e3c80",
            HOLDER,"9b2507e9012b1799d636f464bc845e9b7ef90e70b84abf7f0e024f2ad3545cba",
            BIOME,"2f45f5f0e49f7c2831b8243b3bdd4db67b340a2045a060d8dcfb36b25f4e2d8d"),Set.of());
        var before=parseObject(old);var after=parseObject(target);
        require(before.keySet().equals(Set.of("type","biome"))&&after.keySet().equals(before.keySet())&&
            "minecraft:fixed".equals(before.get("type"))&&before.get("type").equals(after.get("type")),
            "not an exact reviewed native fixed-carrier dispatch input");
        Object input=before.get("biome"),output=after.get("biome");
        if(input instanceof String id){
            require(id.matches("[a-z0-9_.-]+:[a-z0-9/_.-]+")&&id.equals(output),"native registry reference drift");
            return new Report(Verdict.REFERENCED_NATIVE_BIOME_NOT_INLINE,"minecraft:fixed","/biome",null,
                independentlyApprovedOldBytes,independentlyApprovedTargetBytes);
        }
        require(input instanceof Map<?,?>&&output instanceof Map<?,?>,"carrier payload must preserve its native branch");
        var legacy=object(input);var modern=object(output);
        require(legacy.keySet().containsAll(BIOME_PAYLOAD)&&modern.keySet().containsAll(BIOME_PAYLOAD),
            "not a complete direct biome field set");
        require(legacy.get("category") instanceof String c&&CATEGORIES.contains(c),"missing authentic historical codec category");
        var cat=(String)legacy.get("category");
        var unchanged=new LinkedHashMap<>(legacy);unchanged.remove("category");
        require(unchanged.equals(modern)&&!modern.containsKey("category"),"carrier changed outside the removed historical category");
        if(legacy.get("forge:registry_name") instanceof String nativeName){
            require(nativeName.matches("[a-z0-9_.-]+:[a-z0-9/_.-]+")&&nativeName.equals(modern.get("forge:registry_name")),
                 "historical named direct occurrence lost its explicitly authored name");
            return new Report(Verdict.NAMED_INLINE_NOT_ANONYMOUS,"minecraft:fixed","/biome",cat,
                independentlyApprovedOldBytes,independentlyApprovedTargetBytes);
        }
        require(!legacy.containsKey("forge:registry_name")&&!modern.containsKey("forge:registry_name"),"injected or malformed registry name");
        return new Report(Verdict.HOLD_UNAUTHENTICATED_NATIVE_INLINE_OCCURRENCE,"minecraft:fixed","/biome",cat,
            independentlyApprovedOldBytes,independentlyApprovedTargetBytes);
    }
    private static void checkArchive(Path input,String expectedWhole,Map<String,String> entries,Set<String> forbidden)throws Exception{
        require(input!=null&&input.isAbsolute()&&input.equals(input.toRealPath())&&Files.isRegularFile(input,LinkOption.NOFOLLOW_LINKS),
            "noncanonical native carrier SDK");
        require(Files.size(input)<140_000_000L,"invalid native carrier SDK size");
        try(var f=Files.newInputStream(input)){
            var digest=MessageDigest.getInstance("SHA-256");
            var chunk=new byte[65536];for(int n;(n=f.read(chunk))!=-1;)digest.update(chunk,0,n);
            require(expectedWhole.equals(HexFormat.of().formatHex(digest.digest())), "wrong carrier namespace or Forge build");
        }
        try(var z=new JarFile(input.toFile(),false)){
            var seen=new HashSet<String>();
            var stream=z.entries();
            while(stream.hasMoreElements()){
                var e=stream.nextElement();String n=e.getName(),base=n.replaceFirst("^META-INF/versions/[0-9]+/","");
                require(!forbidden.contains(base),"patched SDK shadows another native carrier role");
                if(entries.containsKey(base)){
                    require(n.equals(base)&&seen.add(n)&&e.getSize()>0&&e.getSize()<=64_000,"ambiguous native carrier entry");
                    try(var f=z.getInputStream(e)){
                        require(entries.get(n).equals(sha(f.readNBytes(64_001))),"native carrier class bytes changed");
                    }
                }
            }
            require(seen.equals(entries.keySet()),"missing native carrier class");
        }
    }
    private record NumberToken(String exact) {}
    private enum Nil { VALUE }
    private static Map<String,Object> parseObject(byte[] bytes)throws Exception{
        var utf8=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        return new StrictJson(utf8).root();
    }
    @SuppressWarnings("unchecked")
    private static Map<String,Object> object(Object x){return (Map<String,Object>)x;}
    /** Preserve JSON number tokens and reject duplicate members without bringing a backend library into core. */
    private static final class StrictJson{
        final String in;int pos,items;
        StrictJson(String in){this.in=in;}
        Map<String,Object> root(){
            var x=value(0);ws();
            require(pos==in.length()&&x instanceof Map<?,?>,"not a strict complete JSON object");
            return object(x);
        }
        void ws(){while(pos<in.length()&&(in.charAt(pos)==' '||in.charAt(pos)=='\n'||in.charAt(pos)=='\r'||in.charAt(pos)=='\t'))pos++;}
        boolean at(char want){ws();if(pos<in.length()&&in.charAt(pos)==want){pos++;return true;}return false;}
        void take(char want){require(at(want),"bad native inline JSON punctuation");}
        Object value(int depth){
            ws();require(pos<in.length()&&depth<=36&&++items<=100_000,"incomplete or unbounded inline carrier");
            char here=in.charAt(pos);
            if(here=='{'){
                pos++;var result=new LinkedHashMap<String,Object>();
                if(!at('}')) {
                    do{
                        String key=string();
                        require(key.length()<=512&&!key.startsWith("modporter:"),"malformed key or untrusted publisher marker");
                        require(!result.containsKey(key),"duplicate inline carrier key");take(':');
                        result.put(key,value(depth+1));
                    }while(at(','));
                    take('}');
                }
                return result;
            }
            if(here=='['){
                pos++;var result=new ArrayList<Object>();
                if(!at(']')){do{result.add(value(depth+1));}while(at(','));take(']');}
                return result;
            }
            if(here=='"')return string();
            if(here=='t'){literal("true");return Boolean.TRUE;}
            if(here=='f'){literal("false");return Boolean.FALSE;}
            if(here=='n'){literal("null");return Nil.VALUE;}
            int start=pos;
            while(pos<in.length()&&"-+0123456789.eE".indexOf(in.charAt(pos))>=0)pos++;
            require(pos>start&&pos-start<=192,"bad inline number");
            var exact=in.substring(start,pos);
            require(exact.matches("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?"),"bad inline number");
            return new NumberToken(exact);
        }
        void literal(String token){require(in.startsWith(token,pos),"bad native inline JSON literal");pos+=token.length();}
        String string(){
            take('"');
            var s=new StringBuilder();
            while(pos<in.length()){
                char c=in.charAt(pos++);
                if(c=='"'){
                    for(int i=0;i<s.length();i++){
                        char code=s.charAt(i);
                        if(Character.isHighSurrogate(code)){
                            require(i+1<s.length()&&Character.isLowSurrogate(s.charAt(++i)),"unpaired JSON surrogate");
                        }else require(!Character.isLowSurrogate(code),"unpaired JSON surrogate");
                    }
                    return s.toString();
                }
                require(c>=32,"unescaped inline JSON control");
                if(c=='\\'){
                    require(pos<in.length(),"incomplete JSON escape");
                    c=in.charAt(pos++);
                    c=switch(c){
                        case '\\','/','"' -> c;
                        case 'b' -> '\b'; case 't' -> '\t'; case 'r' -> '\r'; case 'n' -> '\n'; case 'f' -> '\f';
                        case 'u' -> unicode();
                        default -> throw new IllegalArgumentException("invalid JSON escape");
                    };
                }
                s.append(c);
                require(s.length()<=4096,"unbounded inline carrier string");
            }
            throw new IllegalArgumentException("unclosed inline JSON string");
        }
        char unicode(){
            require(pos+4<=in.length(),"incomplete JSON unicode escape");
            int value=0;
            for(int i=0;i<4;i++){
                char next=in.charAt(pos++);
                int n=next>='0'&&next<='9'?next-'0':next>='A'&&next<='F'?next-'A'+10:next>='a'&&next<='f'?next-'a'+10:-1;
                require(n>=0,"invalid JSON unicode escape");value=(value<<4)|n;
            }
            return (char)value;
        }
    }
    private static String sha(byte[] bytes)throws Exception{
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
    private static void require(boolean checked,String why){if(!checked)throw new IllegalArgumentException(why);}
}

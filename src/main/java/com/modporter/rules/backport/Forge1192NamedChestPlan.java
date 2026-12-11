package com.modporter.rules.backport;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.regex.Pattern;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/**
 * Closed static resources for an explicitly requested, read-only native named-chest migration plan.
 * No invocation or packaging approval is implied by this source plan.
 */
public final class Forge1192NamedChestPlan {
    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final Pattern HASH = Pattern.compile("[a-f0-9]{64}");
    private static final int MAX_BYTES = 1 << 20;

    public record Table(String id, String relativePath, String sourceSha, String sequence,
                        List<String> nested) {}
    public record Plan(List<String> roots, List<Table> ordered, String reviewedPlanSha) {}

    private Forge1192NamedChestPlan() {}

    public static Plan read(Path realProject, Map<String,String> admittedBytes, Set<String> roots)
          throws IOException, GeneralSecurityException {
        require(!admittedBytes.isEmpty() && admittedBytes.size()<=64 && !roots.isEmpty()
           && admittedBytes.keySet().containsAll(roots), "Missing closed reviewed loot inputs");
        var all=new TreeMap<String,Table>();
        for (var e:admittedBytes.entrySet()) {
            String id=checked(e.getKey());
            String sha=e.getValue();
            require(HASH.matcher(sha).matches(),"Invalid source digest");
            int sep=id.indexOf(':');
            String path="src/main/resources/data/"+id.substring(0,sep)+"/loot_tables/"+id.substring(sep+1)+".json";
            Path file=realProject.resolve(path);
            require(file.toRealPath().equals(file) && Files.isRegularFile(file,NOFOLLOW_LINKS)
                && Files.size(file)<=MAX_BYTES,"Not a physical bounded reviewed loot file: "+id);
            byte[] raw=Files.readAllBytes(file);
            require(raw.length<=MAX_BYTES && sha.equals(digest(raw)),"Reviewed loot bytes changed: "+id);
            String source=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
            all.put(id, parse(id,path,sha,source));
        }
        var visited=new HashSet<String>();
        var path=new HashSet<String>();
        var ordered=new ArrayList<Table>();
        var sortedRoots=new ArrayList<>(roots);
        Collections.sort(sortedRoots);
        for(var root:sortedRoots) trace(root,all,visited,path,ordered);
        require(ordered.size()==all.size(),"A reviewed table is unreachable from any reviewed root");
        var cert=new StringBuilder("modporter-named-chest-plan-v1\n");
        for (var r:sortedRoots) cert.append("root\t").append(r).append('\n');
        for (var table:ordered) cert.append("table\t").append(table.id).append('\t').append(table.sourceSha)
           .append('\t').append(table.sequence).append('\t').append(String.join(",",table.nested)).append('\n');
        return new Plan(List.copyOf(sortedRoots),List.copyOf(ordered),digest(cert.toString().getBytes(StandardCharsets.UTF_8)));
    }

    private static void trace(String id, Map<String,Table> all, Set<String> visited, Set<String> path, List<Table> out) {
        require(!path.contains(id),"Cycles are not in this reviewed chest subset: "+id);
        if (!visited.add(id)) return;
        path.add(id);
        Table table=all.get(id);
        require(table!=null,"Missing reviewed nested loot: "+id);
        for(var next:table.nested)trace(next,all,visited,path,out);
        path.remove(id); out.add(table);
    }

    private static Table parse(String id,String path,String sha,String source) throws IOException {
        var node = object(strict(source), Set.of("type","pools","random_sequence"));
        require("minecraft:chest".equals(string(node,"type")),"Unexpected non-chest loot role: "+id);
        String random = resource(string(node,"random_sequence")); var nested=new TreeSet<String>();
        var names=new HashSet<String>();
        for(var pool:array(node.get("pools"),1,8)) {
            var p=object(pool,Set.of("name","rolls","entries"));
            String name=string(p,"name");
            require(name.matches("[a-zA-Z0-9_.-]{1,64}") && names.add(name),"Invalid or duplicate pool name");
            integer(p.get("rolls"),1,16);
            for(var entry:array(p.get("entries"),1,16)) {
                require(entry instanceof Map<?,?>,"Invalid chest entry");
                var base=(Map<?,?>)entry;
                String type=string(base,"type");
                if ("minecraft:loot_table".equals(type)) {
                    object(entry,Set.of("type","name")); nested.add(checked(string(base,"name")));
                } else if ("minecraft:item".equals(type)) {
                    object(entry,Set.of("type","name","functions")); resource(string(base,"name"));
                    for(var f:array(base.get("functions"),0,1)) {
                        var fn=object(f,Set.of("function","count"));
                        require("minecraft:set_count".equals(string(fn,"function")),"Unsupported dynamic chest function");
                        var count=object(fn.get("count"),Set.of("type","min","max"));
                        require("minecraft:uniform".equals(string(count,"type")),"Unsupported chest count provider");
                        int lo=integer(count.get("min"),1,64), hi=integer(count.get("max"),1,64);
                        require(lo<=hi,"Reversed chest count bounds");
                    }
                } else throw new IllegalArgumentException("Unsupported static chest entry: "+type);
            }
        }
        return new Table(id,path,sha,random,List.copyOf(nested));
    }

    private static Object strict(String text) {
        var reader=new StrictReader(text);
        Object value=reader.value(0); reader.space();
        require(reader.at==text.length(),"Unexpected bytes after reviewed JSON");
        return value;
    }

    /** Bounded strict reader for admitted static JSON, rejecting duplicate keys. */
    private static final class StrictReader {
        private static final Pattern NUMBER=Pattern.compile("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?");
        final String src;
        int at;
        StrictReader(String src){this.src=src;}
        void space(){while(at<src.length()&&" \t\r\n".indexOf(src.charAt(at))>=0)at++;}
        boolean consume(char v){space();if(at<src.length()&&src.charAt(at)==v){at++;return true;}return false;}
        Object value(int depth){
            require(depth<=12,"Reviewed JSON nested too deeply");space();
            require(at<src.length(),"Missing reviewed JSON value");
            char first=src.charAt(at);
            if(first=='"')return string();
            if(consume('{')){
                var result=new LinkedHashMap<String,Object>();
                if(!consume('}')){
                    do{
                        String k=string();
                        require(!result.containsKey(k)&&result.size()<64,"Duplicate or excessive reviewed JSON key");
                        require(consume(':'),"Missing JSON colon");
                        result.put(k,value(depth+1));
                    }while(consume(','));
                    require(consume('}'),"Missing JSON object terminator");
                }
                return result;
            }
            if(consume('[')){
                var result=new ArrayList<>();
                if(!consume(']')){
                    do{require(result.size()<64,"Excess reviewed JSON array");result.add(value(depth+1));}while(consume(','));
                    require(consume(']'),"Missing JSON array terminator");
                }
                return result;
            }
            if(src.startsWith("null",at)){at+=4;return null;}
            if(src.startsWith("true",at)){at+=4;return Boolean.TRUE;}
            if(src.startsWith("false",at)){at+=5;return Boolean.FALSE;}
            var m=NUMBER.matcher(src);m.region(at,src.length());
            require(m.lookingAt()&&m.end()-at<=32,"Malformed reviewed JSON number");
            at=m.end(); return new java.math.BigDecimal(m.group());
        }
        String string(){
            space();require(at<src.length()&&src.charAt(at++)=='"',"Expected JSON string");
            var b=new StringBuilder();
            while(at<src.length()){
                char c=src.charAt(at++);
                if(c=='"')return b.toString();
                require(c>=32,"Unescaped JSON control character");
                if(c!='\\'){b.append(c);continue;}
                require(at<src.length(),"Truncated JSON escape");
                c=src.charAt(at++);
                switch(c){
                    case '"','\\','/' -> b.append(c);
                    case 'b' -> b.append('\b');
                    case 'f' -> b.append('\f');
                    case 'n' -> b.append('\n');
                    case 'r' -> b.append('\r');
                    case 't' -> b.append('\t');
                    case 'u' -> {
                        require(at+4<=src.length(),"Truncated JSON Unicode escape");
                        String digits=src.substring(at,at+4);
                        require(digits.matches("[0-9a-fA-F]{4}"),"Malformed JSON Unicode escape");
                        b.append((char)Integer.parseInt(digits,16));at+=4;
                    }
                    default -> throw new IllegalArgumentException("Malformed JSON escape");
                }
            }
            throw new IllegalArgumentException("Unterminated reviewed JSON string");
        }
    }
    private static Map<?,?> object(Object value,Set<String> fields) {
        require(value instanceof Map<?,?> && ((Map<?,?>)value).keySet().equals(fields),"Unsupported static JSON fields");
        return (Map<?,?>)value;
    }
    private static List<?> array(Object value,int low,int high) {
        require(value instanceof List<?> && ((List<?>)value).size()>=low && ((List<?>)value).size()<=high,"Unsupported static array");
        return (List<?>)value;
    }
    private static String string(Map<?,?> obj,String key) {
        Object val=obj.get(key);
        require(val instanceof String,"Expected reviewed string "+key);
        return (String)val;
    }
    private static int integer(Object v,int min,int max) {
        require(v instanceof java.math.BigDecimal,"Expected exact bounded integer");
        int n=((java.math.BigDecimal)v).intValueExact();require(n>=min&&n<=max,"Reviewed integer out of range");
        return n;
    }
    private static String resource(String id) {
        require(ID.matcher(id).matches() && !Set.of(".","..").contains(id.substring(0,id.indexOf(':'))) && !id.substring(id.indexOf(':')+1).endsWith("/")
            && Arrays.stream(id.substring(id.indexOf(':')+1).split("/",-1)).noneMatch(x->x.isEmpty() || x.equals(".") || x.equals("..")),"Noncanonical reviewed resource ID");
        return id;
    }
    private static String checked(String id) {
        resource(id);
        require(id.substring(id.indexOf(':')+1).startsWith("chests/"),"Expected declared chest loot-table role");
        return id;
    }
    private static void require(boolean condition,String message) {
        if(!condition) throw new IllegalArgumentException(message);
    }
    private static String digest(byte[] input) throws GeneralSecurityException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
    }
}

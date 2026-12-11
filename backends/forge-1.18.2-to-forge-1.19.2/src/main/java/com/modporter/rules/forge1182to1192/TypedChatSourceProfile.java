package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

/** Operator-pinned source-attribution for the bounded legacy chat Component consumer rule. */
final class TypedChatSourceProfile {
    private static final String PATCHED="cd2b08550c4efb70db1dad762815f62c8719033bd75067992f8963e6f1ace0a0";
    private static final String BASE="61c7303b6fe9f3a33bade3a707eeba18b68e8ff49de56398555b84211d27f9c3";
    private static final String TARGET="d3a7bf19f214dccbce1bcea3e2fd67ac4d342d519461efcab29dc53d9af301b4";
    private static final String CHAT="net/minecraft/network/chat/";
    private static final Set<String> OLD_SYMBOLS=entries("TextComponent","TranslatableComponent","BaseComponent","Component","MutableComponent","Style");
    private static final Set<String> PATCHED_SYMBOLS=entries("TranslatableComponent","Style");
    private static final Set<String> TARGET_SYMBOLS=entries("Component","MutableComponent","Style","contents/LiteralContents","contents/TranslatableContents");

    record ProofEdit(String file,String sha,int start,int end,String before,String after) {}
    record Refusal(String file,int line,String reason) {}
    record Plan(List<ProofEdit> edits,List<Refusal> holds) {
        Plan { edits=List.copyOf(edits); holds=List.copyOf(holds); }
    }

    private final Path manifest,target;
    private final String manifestSha;
    TypedChatSourceProfile(Path manifest,String manifestSha,Path target){
        this.manifest=manifest;this.manifestSha=manifestSha;this.target=target;
    }

    Plan inspect(Path root,String immutableGraph) throws Exception {
        var cp=checkedClasspath();
        var plan=HistoricJavaAttribution.compile(root,cp,immutableGraph,false,"Historical chat source attribution did not close",
            TypedChatSourceProfile::scan);
        require(cp.equals(checkedClasspath()),"Pinned historical chat operands changed during attribution");
        return plan;
    }

    static Plan scan(List<HistoricJavaAttribution.Unit> units) {
        var edits=new ArrayList<ProofEdit>();
        var holds=new ArrayList<Refusal>();
        for(var unit:units){
            var result=TypedChatListInsertion.inspect(unit.trees(),unit.elements(),unit.tree(),unit.source());
            for(var e:result.edits())edits.add(new ProofEdit(unit.relativePath(),unit.sourceSha(),e.start(),e.end(),e.before(),e.after()));
            for(var h:result.holds())holds.add(new Refusal(unit.relativePath(),(int)unit.tree().getLineMap().getLineNumber(h.offset()),h.reason()));
        }
        return new Plan(edits,holds);
    }

    List<Path> checkedClasspath() throws Exception {
        require(manifestSha.matches("[0-9a-f]{64}")&&Files.size(physical(manifest))<=65_536&&
            manifestSha.equals(sha(manifest)),"Unverified historical chat manifest");
        var actualTarget=physical(target);
        require(TARGET.equals(sha(actualTarget)),"Unreviewed target named chat ABI");
        require(jarSymbols(actualTarget,TARGET_SYMBOLS).equals(TARGET_SYMBOLS),"Target chat classes missing");
        var cp=new ArrayList<Path>();long bytes=0;
        for(var row:Files.readAllLines(manifest)){
            var fields=row.split("\\t",2);
            require(fields.length==2&&fields[0].matches("[0-9a-f]{64}"),"Invalid historical chat manifest entry");
            var artifact=physical(Path.of(fields[1]));bytes+=Files.size(artifact);
            require(cp.size()<100&&bytes<450_000_000&&fields[0].equals(sha(artifact)),"Changed/excessive historical chat operands");
            for(var seen:cp)require(!Files.isSameFile(artifact,seen),"Duplicate historical chat artifact");
            var actual=jarSymbols(artifact,OLD_SYMBOLS);
            if(cp.isEmpty())require(fields[0].equals(PATCHED)&&actual.equals(PATCHED_SYMBOLS),"Missing primary historical patched chat classes");
            else if(cp.size()==1)require(fields[0].equals(BASE)&&actual.equals(OLD_SYMBOLS),"Missing secondary historical base chat classes");
            else require(actual.isEmpty(),"Historical native chat class shadow");
            cp.add(artifact);
        }
        require(cp.size()>=2,"Missing historical native chat classpath");
        return List.copyOf(cp);
    }

    private static Set<String> jarSymbols(Path jar,Set<String> names)throws Exception{
        var present=new HashSet<String>();
        try(var zip=new JarFile(jar.toFile(),false)){
            require(zip.getManifest()==null||zip.getManifest().getMainAttributes().getValue("Class-Path")==null,
                    "Unapproved implicit historical chat classpath");
            var items=zip.entries();
            while(items.hasMoreElements()){
                var key=items.nextElement().getName();
                if(names.contains(key))require(present.add(key),"Duplicate historical chat class entry");
                if(key.startsWith("META-INF/versions/")){
                    int end=key.indexOf('/',"META-INF/versions/".length());
                    require(end<0||!names.contains(key.substring(end+1)),"Versioned native chat class shadow");
                }
            }
        }
        return present;
    }
    private static Set<String> entries(String... names){
        var out=new HashSet<String>();
        for(var n:names)out.add(CHAT+n+".class");
        return Set.copyOf(out);
    }
    private static Path physical(Path p)throws Exception{
        require(p.isAbsolute()&&p.normalize().equals(p)&&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)&&p.toRealPath().equals(p),
            "Nonphysical historical chat operand");
        return p;
    }
    private static String sha(Path path)throws Exception{
        var digest=MessageDigest.getInstance("SHA-256");
        try(var f=Files.newInputStream(path)){var buf=new byte[65536];for(int n;(n=f.read(buf))>=0;)digest.update(buf,0,n);}
        return HexFormat.of().formatHex(digest.digest());
    }
    private static void require(boolean b,String why){if(!b)throw new IllegalArgumentException(why);}
}

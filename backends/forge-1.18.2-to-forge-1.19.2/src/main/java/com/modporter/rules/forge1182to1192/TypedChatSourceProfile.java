package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.Trees;
import javax.tools.*;
import java.nio.charset.StandardCharsets;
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
        require(root.isAbsolute()&&root.toRealPath().equals(root)&&Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS),
            "Unverified original Java source root");
        var cp=checkedClasspath();
        var inputs=new LinkedHashMap<Path,Snapshot>();
        long sourceBytes=0;
        try(var stream=Files.walk(root)){
            var paths=stream.limit(12001).sorted().toList();
            require(paths.size()<12001,"Too many original source entries");
            for(var p:paths){
                require(!Files.isSymbolicLink(p),"Symbolic Java source path");
                if(!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)||!p.getFileName().toString().endsWith(".java")) continue;
                long size=Files.size(p);sourceBytes+=size;
                require(size<=4_000_000&&sourceBytes<=32_000_000&&inputs.size()<2500,"Too many original Java bytes/files");
                inputs.put(p,new Snapshot(p));
            }
        }
        require(!inputs.isEmpty(),"No historical Java sources found");
        var original=new LinkedHashMap<Path,String>();
        inputs.forEach((p,s)->original.put(p,s.sha));
        require(immutableGraph.equals(OriginalRegistrySourceFingerprint.fromExactSnapshots(root,original)),
            "Historical Java inputs changed before chat attribution");
        var compiler=ToolProvider.getSystemJavaCompiler();
        require(compiler!=null,"Explicit chat rule requires the JDK Java compiler");
        var ds=new DiagnosticCollector<JavaFileObject>();
        var edits=new ArrayList<ProofEdit>();
        var holds=new ArrayList<Refusal>();
        try(var fm=compiler.getStandardFileManager(ds,Locale.ROOT,StandardCharsets.UTF_8)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,cp);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            var task=(JavacTask)compiler.getTask(null,fm,ds,List.of("--release","17","-proc:none","-implicit:none"),null,inputs.values());
            var units=new ArrayList<CompilationUnitTree>();
            task.parse().forEach(units::add);
            task.analyze();
            require(ds.getDiagnostics().stream().noneMatch(d->d.getKind()==Diagnostic.Kind.ERROR),
                "Historical chat source attribution did not close");
            var trees=Trees.instance(task);
            for(var unit:units){
                var snapshot=inputs.get(Path.of(unit.getSourceFile().toUri()));
                var relative=root.relativize(Path.of(unit.getSourceFile().toUri())).toString();
                var plan=TypedChatListInsertion.inspect(trees,task.getElements(),unit,snapshot.text);
                for(var e:plan.edits())edits.add(new ProofEdit(relative,snapshot.sha,e.start(),e.end(),e.before(),e.after()));
                for(var h:plan.holds())holds.add(new Refusal(relative,(int)unit.getLineMap().getLineNumber(h.offset()),h.reason()));
            }
        }
        require(cp.equals(checkedClasspath()),"Pinned historical chat operands changed during attribution");
        return new Plan(edits,holds);
    }

    private List<Path> checkedClasspath() throws Exception {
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
    private static final class Snapshot extends SimpleJavaFileObject{
        final String text,sha;
        Snapshot(Path p)throws Exception{
            super(p.toUri(),Kind.SOURCE);
            byte[] raw=Files.readAllBytes(p);text=new String(raw,StandardCharsets.UTF_8);
            require(Arrays.equals(raw,text.getBytes(StandardCharsets.UTF_8)),"Noncanonical historical Java encoding");
            sha=TypedDictionaryProof.textSha(text);
        }
        @Override public CharSequence getCharContent(boolean ignored){return text;}
    }
}

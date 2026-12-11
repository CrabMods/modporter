package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.Trees;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.*;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Function;

/**
 * One compiler invocation over a physical, independently admitted historic classpath and an
 * immutable original Java graph. No credentials, cross-invocation cache, issuer or source writes.
 * The callback must return derived plans while the compiler file manager is still open.
 */
final class HistoricJavaAttribution {
    private HistoricJavaAttribution() {}

    record Unit(CompilationUnitTree tree,Trees trees,Types types,Elements elements,
                String relativePath,String sourceSha,String source) {}

    private static final int FILE_LIMIT=4_000_000;
    private static final long GRAPH_LIMIT=32_000_000;
    private static final Set<OpenOption> READ_ONLY=Set.of(StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS);

    static boolean supportsAnchoredSources(Path root) throws IOException {
        try(var directory=Files.newDirectoryStream(root)){
            return directory instanceof SecureDirectoryStream<?>;
        }
    }
    static String freezeAnchored(Path root)throws Exception{
        return OriginalRegistrySourceFingerprint.fromExactSnapshots(root,digests(snapshots(root,true)));
    }

    static <T> T compile(Path root,List<Path> admittedClasspath,String immutableGraph,boolean anchored,
                          String failure,Function<List<Unit>,T> inspect)throws Exception{
        var snapshots=snapshots(root,anchored);
        verifyGraph(root,immutableGraph,snapshots);
        return compileSnapshots(root,admittedClasspath,snapshots,failure,inspect);
    }

    record Postimage(String originalSha,String source) {}

    /** Compiles proposed replacements and every unchanged Java file from the same rooted original graph. */
    static <T> T compilePostimage(Path root,List<Path> admittedTargetClasspath,String immutableGraph,
                                 Map<String,Postimage> replacements,String failure,
                                 Function<List<Unit>,T> inspect)throws Exception{
        require(immutableGraph!=null&&!replacements.isEmpty(),"missing target postimage identity");
        var snapshots=snapshots(root,true);
        verifyGraph(root,immutableGraph,snapshots);
        var overlay=new TreeMap<>(snapshots);
        long aggregate=0;
        for(var pair:Map.copyOf(replacements).entrySet()){
            var rawPath=Path.of(pair.getKey());
            var path=root.resolve(rawPath);
            var original=snapshots.get(path);
            require(!rawPath.isAbsolute()&&rawPath.normalize().equals(rawPath)&&original!=null,
                "postimage is outside the frozen Java graph");
            var next=pair.getValue();
            require(original.sha.equals(next.originalSha),"changed target postimage original");
            var bytes=next.source.getBytes(StandardCharsets.UTF_8);
            require(bytes.length<=FILE_LIMIT&&next.source.equals(new String(bytes,StandardCharsets.UTF_8)),
                "invalid target postimage bytes");
            overlay.put(path,new Snapshot(path,bytes));
        }
        for(var snapshot:overlay.values()){
            aggregate+=snapshot.utf8Size;
            require(aggregate<=GRAPH_LIMIT,"too many target postimage bytes");
        }
        return compileSnapshots(root,admittedTargetClasspath,overlay,failure,inspect);
    }

    private static void verifyGraph(Path root,String immutableGraph,Map<Path,Snapshot> snapshots)throws Exception{
        if(immutableGraph!=null) require(immutableGraph.equals(OriginalRegistrySourceFingerprint.fromExactSnapshots(root,digests(snapshots))),
            "original Java graph changed before shared compiler attribution");
    }

    private static <T> T compileSnapshots(Path root,List<Path> admittedClasspath,Map<Path,Snapshot> snapshots,
                                          String failure,Function<List<Unit>,T> inspect)throws Exception{
        var cp=List.copyOf(admittedClasspath);
        require(!cp.isEmpty(),"missing admitted Java compiler classpath");
        var compiler=ToolProvider.getSystemJavaCompiler();
        require(compiler!=null,"historic Java attribution requires a JDK compiler");
        var ds=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(ds,Locale.ROOT,StandardCharsets.UTF_8)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,cp);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            var task=(JavacTask)compiler.getTask(null,fm,ds,List.of("--release","17","-proc:none","-implicit:none"),null,snapshots.values());
            var parsed=new ArrayList<CompilationUnitTree>();
            task.parse().forEach(parsed::add);
            task.analyze();
            require(ds.getDiagnostics().stream().noneMatch(x->x.getKind()==Diagnostic.Kind.ERROR),failure);
            var trees=Trees.instance(task);
            var types=task.getTypes();
            var elements=task.getElements();
            var all=new ArrayList<Unit>();
            for(var tree:parsed){
                var path=Path.of(tree.getSourceFile().toUri());
                var snapshot=snapshots.get(path);
                require(snapshot!=null,"compiler returned a source outside the frozen historic Java graph");
                all.add(new Unit(tree,trees,types,elements,root.relativize(path).toString(),snapshot.sha,snapshot.body));
            }
            return inspect.apply(List.copyOf(all));
        }
    }

    private static Map<Path,String> digests(Map<Path,Snapshot> snapshots) {
        var out=new TreeMap<Path,String>();
        snapshots.forEach((p,s)->out.put(p,s.sha));
        return out;
    }

    /** A shared lease never falls back to unanchored pathname traversal mid-transaction. */
    private static Map<Path,Snapshot> snapshots(Path root,boolean anchored)throws Exception{
        require(root.isAbsolute()&&Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS)&&root.toRealPath().equals(root),
            "unverified original Java source root");
        var out=new TreeMap<Path,Snapshot>();
        if(anchored){
            var rootIdentity=Files.readAttributes(root,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            require(rootIdentity.isDirectory()&&rootIdentity.fileKey()!=null,"unverifiable original Java source root");
            try(var handle=Files.newDirectoryStream(root)){
                require(handle instanceof SecureDirectoryStream<?>,"shared proof requires anchored original Java sources");
                @SuppressWarnings("unchecked")
                var dir=(SecureDirectoryStream<Path>)handle;
                require(rootIdentity.fileKey().equals(dir.getFileAttributeView(BasicFileAttributeView.class).readAttributes().fileKey()),
                    "original Java source root changed on open");
                walk(dir,root,out,new Budget());
            }
            require(rootIdentity.fileKey().equals(Files.readAttributes(root,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS).fileKey()),
                "original Java source root changed during capture");
        }else{
            // Independent historic proofs still support platforms without SecureDirectoryStream.
            var budget=new Budget();
            try(var stream=Files.walk(root)){
                var paths=stream.limit(12001).sorted().toList();
                require(paths.size()<12001,"too many historic source paths");
                for(var p:paths){
                    var data=Files.readAttributes(p,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                    require(!data.isSymbolicLink()&&p.toRealPath().equals(p),"symbolic historic Java source");
                    if(!data.isRegularFile()||!p.getFileName().toString().endsWith(".java")) continue;
                    budget.source(p,data);
                    try(var streamBytes=Channels.newInputStream(Files.newByteChannel(p,READ_ONLY))){
                        var raw=streamBytes.readNBytes(FILE_LIMIT+1);
                        checkFile(data,Files.readAttributes(p,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS),raw,p);
                        out.put(p,new Snapshot(p,raw));
                    }
                }
            }
        }
        require(!out.isEmpty(),"no historic Java sources");
        return out;
    }

    private static void walk(SecureDirectoryStream<Path> dir,Path absolute,Map<Path,Snapshot> out,Budget budget)throws Exception{
        for(var entry:dir){
            require(++budget.paths<=12000,"too many historic source paths");
            var leaf=entry.getFileName();
            require(leaf!=null&&leaf.getNameCount()==1&&!leaf.isAbsolute()&&
                !leaf.toString().equals(".")&&!leaf.toString().equals(".."),"unexpected relative historic pathname");
            var path=absolute.resolve(leaf);
            var view=dir.getFileAttributeView(leaf,BasicFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
            var before=view.readAttributes();
            require(!before.isSymbolicLink(),"symbolic historic Java source");
            if(before.isDirectory()){
                require(before.fileKey()!=null,"unverifiable historic Java subdirectory");
                try(var sub=dir.newDirectoryStream(leaf,LinkOption.NOFOLLOW_LINKS)){
                    var opened=sub.getFileAttributeView(BasicFileAttributeView.class).readAttributes();
                    require(before.fileKey().equals(opened.fileKey()),"historic Java subdirectory changed on open");
                    walk(sub,path,out,budget);
                }
                require(before.fileKey().equals(view.readAttributes().fileKey()),"historic Java subdirectory changed during capture");
            }else if(before.isRegularFile()&&leaf.toString().endsWith(".java")){
                require(before.fileKey()!=null,"unverifiable historic Java source file");
                budget.source(path,before);
                try(var stream=Channels.newInputStream(dir.newByteChannel(leaf,READ_ONLY))){
                    var raw=stream.readNBytes(FILE_LIMIT+1);
                    checkFile(before,view.readAttributes(),raw,path);
                    require(out.put(path,new Snapshot(path,raw))==null,"duplicate logical historic Java source path");
                }
            }
        }
    }
    private static void checkFile(BasicFileAttributes before,BasicFileAttributes after,byte[] raw,Path file){
        require(after.isRegularFile()&&Objects.equals(before.fileKey(),after.fileKey())&&
            before.lastModifiedTime().equals(after.lastModifiedTime())&&before.size()==raw.length&&after.size()==raw.length&&raw.length<=FILE_LIMIT,
            "historic Java source changed while reading "+file);
    }
    private static final class Budget{
        int paths,files;
        long bytes;
        void source(Path file,BasicFileAttributes data){
            require(data.size()>=0&&data.size()<=FILE_LIMIT&&++files<=2500&&(bytes+=data.size())<=GRAPH_LIMIT,
                "too many historic Java bytes/files: "+file);
        }
    }
    private static final class Snapshot extends SimpleJavaFileObject{
        final String body,sha;
        final int utf8Size;
        Snapshot(Path path,byte[] raw){
            super(path.toUri(),Kind.SOURCE);
            utf8Size=raw.length;
            body=new String(raw,StandardCharsets.UTF_8);
            require(Arrays.equals(raw,body.getBytes(StandardCharsets.UTF_8)),"invalid historic Java source encoding");
            sha=TypedDictionaryProof.textSha(body);
        }
        @Override public CharSequence getCharContent(boolean ignored){return body;}
    }
    private static void require(boolean b,String why){if(!b)throw new IllegalArgumentException(why);}
}

package com.modporter.rules.forge1182to1192;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;

/** Linux descriptor-relative source commits; no non-atomic or symlink-following fallback. */
final class AtomicOldSourceWrites {
    private static final int FILE_LIMIT=4_100_000;
    record Pending(Path relative,String original,String result) {}
    record Outcome(List<Path> installed,List<String> failures) {
        Outcome { installed=List.copyOf(installed);failures=List.copyOf(failures); }
    }
    private record Row(Pending plan,SecureDirectoryStream<Path> directory,Path name,Path next,Path backup,
                       Object preimageKey,Object postimageKey,byte[] before,byte[] after) {}
    private record Measured(Object key,byte[] bytes) {}
    private AtomicOldSourceWrites() {}

    static Outcome commit(Path graphRoot,List<Pending> requested,String originalGraphSha) {
        return commit(graphRoot,requested,originalGraphSha,false);
    }
    static Outcome commit(Path graphRoot,List<Pending> requested,String originalGraphSha,boolean anchoredGraphRecheck) {
        var errors=new ArrayList<String>();
        var completed=new ArrayList<Row>();
        var staged=new ArrayList<Row>();
        var residual=new ArrayList<Path>();
        var retained=new HashSet<Row>();
        var dirs=new LinkedHashMap<Path,SecureDirectoryStream<Path>>();
        try {
            verify(requested.size()<=256,"too many source mutations");
            verify(graphRoot.isAbsolute()&&graphRoot.toRealPath().equals(graphRoot),"noncanonical source graph");
            var current=Files.readAttributes(graphRoot,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            verify(current.isDirectory()&&current.fileKey()!=null,"unmeasurable source graph root");
            var base=Files.newDirectoryStream(graphRoot);
            if(!(base instanceof SecureDirectoryStream<Path> anchored)){
                base.close();throw new IOException("secure directory stream unavailable; no write");
            }
            if(!current.fileKey().equals(anchored.getFileAttributeView(BasicFileAttributeView.class).readAttributes().fileKey())){
                anchored.close();throw new IOException("source graph root changed while opening");
            }
            var empty=graphRoot.getFileSystem().getPath("");
            dirs.put(empty,anchored);
            var requestedNames=new HashSet<Path>();
            for(var plan:requested) {
                var rel=plan.relative();
                verify(!rel.isAbsolute()&&rel.normalize().equals(rel)&&rel.getNameCount()>0&&rel.getNameCount()<=16&&
                    requestedNames.add(rel),"invalid or duplicate source target");
                for(Path seg:rel)verify(!Set.of("",".","..").contains(seg.toString()),"invalid source path segment");
                var dir=getDir(dirs,rel.getParent()==null?empty:rel.getParent(),empty);
                var name=rel.getFileName();
                var before=plan.original().getBytes(StandardCharsets.UTF_8);
                var after=plan.result().getBytes(StandardCharsets.UTF_8);
                verify(before.length<=FILE_LIMIT&&after.length<=FILE_LIMIT&&!Arrays.equals(before,after),"invalid preimage/postimage");
                var initial=measure(dir,name);
                verify(Arrays.equals(initial.bytes(),before),"stale source preimage "+rel);
                var posix=dir.getFileAttributeView(name,PosixFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
                verify(posix!=null,"no no-follow source permission view");
                var mode=PosixFilePermissions.asFileAttribute(posix.readAttributes().permissions());
                var next=stage(dir,graphRoot,"write",after,mode);
                Path restore=null;
                try {
                    restore=stage(dir,graphRoot,"rollback",before,mode);
                    var readback=measure(dir,next);
                    verify(Arrays.equals(readback.bytes(),after)&&Arrays.equals(measure(dir,restore).bytes(),before),
                           "ordinary same-dir source stage readback mismatch "+rel);
                    staged.add(new Row(plan,dir,name,next,restore,initial.key(),readback.key(),before,after));
                } catch(IOException|RuntimeException failure) {
                    cleanup(dir,next,errors);if(restore!=null)cleanup(dir,restore,errors);
                    throw failure;
                }
            }
            try {
                String fresh=anchoredGraphRecheck?HistoricJavaAttribution.freezeAnchored(graphRoot):
                    OriginalRegistrySourceFingerprint.capture(graphRoot);
                verify(originalGraphSha.equals(fresh),
                    "whole original Java graph changed while staging");
            } catch(Exception unrestored) { throw new IOException("cannot revalidate staged project's entire source graph",unrestored); }
            for(var row:staged)preimage(row);
            for(var row:staged) {
                preimage(row);
                row.directory().move(row.next(),row.directory(),row.name());
                completed.add(row);
                var got=measure(row.directory(),row.name());
                verify(got.key().equals(row.postimageKey())&&Arrays.equals(got.bytes(),row.after()),"postimage drift "+row.plan().relative());
            }
            for(var row:completed)residual.add(row.plan().relative());
        } catch (IOException|RuntimeException failure) {
            errors.add("Original-source commit failed: "+failure.getMessage());
            for(int i=completed.size()-1;i>=0;i--){
                var row=completed.get(i);
                try {
                    var live=measure(row.directory(),row.name());
                    verify(live.key().equals(row.postimageKey())&&Arrays.equals(live.bytes(),row.after()),
                           "changed after atomic installation; refusing to overwrite external state");
                    row.directory().move(row.backup(),row.directory(),row.name());
                    verify(Arrays.equals(measure(row.directory(),row.name()).bytes(),row.before()),"preimage restore readback changed");
                } catch(IOException|RuntimeException badRestore){
                    try {
                        if(Arrays.equals(measure(row.directory(),row.name()).bytes(),row.after()))
                            residual.add(row.plan().relative());
                    } catch(IOException|RuntimeException uncertain) { badRestore.addSuppressed(uncertain); }
                    retained.add(row);
                    var parent=row.plan().relative().getParent();
                    errors.add("Residual or changed source "+row.plan().relative()+": "+badRestore.getMessage()+
                        "; original preimage stage, if retained, is "+(parent==null?row.backup():parent.resolve(row.backup())));
                }
            }
        } finally {
            for(var row:staged){
                cleanup(row.directory(),row.next(),errors);
                if(!retained.contains(row))cleanup(row.directory(),row.backup(),errors);
            }
            var opened=new ArrayList<>(dirs.values());
            Collections.reverse(opened);
            for(var dir:opened)try{dir.close();}catch(IOException e){errors.add("Close source directory: "+e.getMessage());}
        }
        return new Outcome(residual,errors);
    }
    private static void verify(boolean ok,String why)throws IOException{if(!ok)throw new IOException(why);}
    private static SecureDirectoryStream<Path> getDir(Map<Path,SecureDirectoryStream<Path>> dirs,Path rel,Path empty)throws IOException{
        var existing=dirs.get(rel);if(existing!=null)return existing;
        verify(dirs.size()<512,"too many native source directories");
        var parent=rel.getParent()==null?empty:rel.getParent();
        var handle=getDir(dirs,parent,empty).newDirectoryStream(rel.getFileName(),LinkOption.NOFOLLOW_LINKS);
        dirs.put(rel,handle);return handle;
    }
    private static Measured measure(SecureDirectoryStream<Path> dir,Path name)throws IOException{
        var view=dir.getFileAttributeView(name,BasicFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
        var before=view.readAttributes();
        verify(before.isRegularFile()&&before.fileKey()!=null&&before.size()<=FILE_LIMIT,"invalid no-follow regular source "+name);
        var opts=Set.<OpenOption>of(StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS);
        byte[] content;
        try(var f=dir.newByteChannel(name,opts)){
            var bytes=new ByteArrayOutputStream();
            var b=ByteBuffer.allocate(16384);
            for(int n;(n=f.read(b))>=0;){verify(bytes.size()+n<=FILE_LIMIT,"growing source "+name);bytes.write(b.array(),0,n);b.clear();}
            content=bytes.toByteArray();
        }
        var after=view.readAttributes();
        verify(after.isRegularFile()&&before.fileKey().equals(after.fileKey())&&content.length==after.size()&&
            before.size()==after.size()&&before.lastModifiedTime().equals(after.lastModifiedTime()),"unstable source "+name);
        return new Measured(after.fileKey(),content);
    }
    private static void preimage(Row row)throws IOException{
        var got=measure(row.directory(),row.name());
        verify(got.key().equals(row.preimageKey())&&Arrays.equals(got.bytes(),row.before()),"preimage changed "+row.plan().relative());
    }
    private static Path stage(SecureDirectoryStream<Path> d,Path root,String purpose,byte[] b,FileAttribute<?> mode)throws IOException{
        var name=root.getFileSystem().getPath(".modporter-registry-"+purpose+"-"+UUID.randomUUID()+".tmp");
        var options=Set.<OpenOption>of(StandardOpenOption.WRITE,StandardOpenOption.CREATE_NEW,LinkOption.NOFOLLOW_LINKS);
        boolean created=false;
        try(var f=d.newByteChannel(name,options,mode)){
            created=true;var bytes=ByteBuffer.wrap(b);
            while(bytes.hasRemaining())f.write(bytes);
            verify(f instanceof FileChannel,"no synchronous staged file write");
            ((FileChannel)f).force(true);
        }catch(IOException|RuntimeException e){
            if(created)try{d.deleteFile(name);}catch(IOException cleanup){e.addSuppressed(cleanup);}
            throw e;
        }
        return name;
    }
    private static void cleanup(SecureDirectoryStream<Path> d,Path file,List<String> errors){
        try{d.deleteFile(file);}catch(NoSuchFileException ignored){}catch(IOException e){errors.add("Temporary source stage retained "+file+": "+e.getMessage());}
    }
}

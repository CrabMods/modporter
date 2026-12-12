import java.io.*;
import java.util.*;
import java.util.zip.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import net.fabricmc.mappingio.*;
import net.fabricmc.mappingio.tree.MemoryMappingTree;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import net.fabricmc.loader.impl.lib.classtweaker.api.*;
/** Apply publisher transitive access only to an ephemeral compile overlay.
 * Reject a change to anything except the recorded private-static access flags. */
public final class TransitiveAccess {
    private TransitiveAccess() {}
    public static void main(String[] args)throws Exception{
        if(args.length!=4)throw new IllegalArgumentException("access arguments");
        var tree=new MemoryMappingTree();
        MappingReader.read(Path.of(args[0]),tree);
        if(!tree.getSrcNamespace().equals("named")||!tree.getDstNamespaces().equals(List.of("intermediary")))throw new IllegalArgumentException("names");
        int src=tree.getNamespaceId("intermediary"),dst=tree.getNamespaceId("named");
        StringBuilder named=new StringBuilder("accessWidener v2 named\n");
        var members=new TreeMap<String,List<String[]>>();
        for(String line:Files.readAllLines(Path.of(args[1]))){
            String[] t=line.split("\\s+");
            if(t.length!=5||!t[0].equals("transitive-accessible"))throw new IllegalArgumentException(line);
            var item=switch(t[1]){
               case "field"->tree.getField(t[2],t[3],t[4],src);
               case "method"->tree.getMethod(t[2],t[3],t[4],src);
               default->throw new IllegalArgumentException(line);
            };
            String owner=item.getOwner().getSrcName();
            if(!tree.mapClassName(t[2],src,dst).equals(owner)|| !tree.mapDesc(t[4],src,dst).equals(item.getSrcDesc())) throw new IllegalArgumentException(line);
            String[] mapped={t[0],t[1],owner,item.getSrcName(),item.getSrcDesc()};
            members.computeIfAbsent(owner,k->new ArrayList<>()).add(mapped);
            named.append(String.join("\t",mapped)).append("\n");
        }
        var loader=ClassTweaker.newInstance();
        ClassTweakerReader.create(loader).read(named.toString().getBytes(StandardCharsets.UTF_8),"named");
        if(members.size()!=2 || members.values().stream().mapToInt(List::size).sum()!=3)
            throw new IllegalArgumentException("access set");
        System.out.print(named);
        try(var z=new ZipFile(args[2]);var sink=new ZipOutputStream(Files.newOutputStream(Path.of(args[3]),StandardOpenOption.CREATE_NEW))){
             for(var row:members.entrySet()){
               var path=row.getKey()+".class";
               byte[] original=z.getInputStream(z.getEntry(path)).readAllBytes();
               var reader=new ClassReader(original);
               var expected=new ClassNode();
               reader.accept(expected,0);
               var output=new ClassWriter(reader,0);
               reader.accept(loader.createClassVisitor(Opcodes.ASM9,output,null),0);
               byte[] actual=output.toByteArray();
               for(var t:row.getValue()){
                   int count=0;
                   for(var m:expected.methods)if(t[1].equals("method")&&m.name.equals(t[3])&&m.desc.equals(t[4])){m.access=checked(m.access);count++;}
                   for(var m:expected.fields)if(t[1].equals("field")&&m.name.equals(t[3])&&m.desc.equals(t[4])){m.access=checked(m.access);count++;}
                   if(count!=1)throw new IllegalArgumentException("missing declaration");
               }
               var got=new ClassNode();new ClassReader(actual).accept(got,0);
               var a=new ClassWriter(0);var b=new ClassWriter(0);expected.accept(a);got.accept(b);
               if(!Arrays.equals(a.toByteArray(),b.toByteArray()))throw new IllegalArgumentException("unexpected class edit "+path);
               var entry=new ZipEntry(path);entry.setTime(315532800000L);
               sink.putNextEntry(entry);sink.write(actual);sink.closeEntry();
             }
        }
    }
    static int checked(int old){
      if((old & (Opcodes.ACC_PRIVATE|Opcodes.ACC_PUBLIC|Opcodes.ACC_PROTECTED|Opcodes.ACC_STATIC))!=(Opcodes.ACC_PRIVATE|Opcodes.ACC_STATIC))throw new IllegalStateException("flags="+old);
      return old^Opcodes.ACC_PRIVATE^Opcodes.ACC_PUBLIC;
    }
}

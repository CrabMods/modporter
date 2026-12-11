import java.io.*;
import java.util.*;
import java.util.jar.*;
import java.nio.file.*;
import net.minecraftforge.srgutils.*;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;
class ActualPublisherNamedDeclarations {
  public static void main(String[] path) throws Exception {
    IMappingFile mapping = IMappingFile.load(System.in).reverse();
    Remapper canonical = new Remapper() {
      @Override public String map(String internalType) { return mapping.remapClass(internalType); }
      @Override public String mapFieldName(String owner,String name,String desc) {
        IMappingFile.IClass cls=mapping.getClass(owner);
        return cls==null?name:cls.remapField(name);
      }
      @Override public String mapMethodName(String owner,String name,String desc) {
        IMappingFile.IClass cls=mapping.getClass(owner);
        return cls==null?name:cls.remapMethod(name,desc);
      }
    };
    try(var input=new JarFile(path[0]);var output=new JarOutputStream(Files.newOutputStream(Path.of(path[1]),StandardOpenOption.CREATE_NEW))) {
      for(var entries=input.entries();entries.hasMoreElements();) {
        var entry=entries.nextElement();
        if(!entry.getName().endsWith(".class")) continue;
        byte[] bytes;
        try(var stream=input.getInputStream(entry)){bytes=stream.readAllBytes();}
        var reader=new ClassReader(bytes);
        String after=mapping.remapClass(reader.getClassName());
        if(after.equals(reader.getClassName()))throw new IllegalArgumentException(reader.getClassName());
        var w=new ClassWriter(0);
        // Keep actual class bodies; this deliberately offers only a declaration proof,
        // not a full executable named patch set or missing inherited-method remapper.
        reader.accept(new ClassRemapper(w,canonical),0);
        byte[] actual=w.toByteArray();
        if(!new ClassReader(actual).getClassName().equals(after))throw new IllegalStateException(after);
        var wrote=new JarEntry(after+".class");wrote.setTime(0);output.putNextEntry(wrote);output.write(actual);output.closeEntry();
      }
    }
  }
}

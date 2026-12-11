import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
public final class Canonical {
 public static void main(String[] args)throws Exception {
  for(int i=2;i<args.length;i++){
   Path source=Paths.get(args[0],args[i]),target=Paths.get(args[1],args[i]);
   ClassWriter writer=new ClassWriter(0);
   new ClassReader(Files.readAllBytes(source)).accept(new ClassRemapper(writer,new Remapper(){}),0);
   Files.createDirectories(target.getParent());Files.write(target,writer.toByteArray());
  }
 }
}

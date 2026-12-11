import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import net.minecraftforge.accesstransformer.AccessTransformerEngine;
import java.io.*;
import java.nio.file.*;
import java.util.zip.*;

public class ParticleAccess {
  private static final String INNER="net/minecraft/client/particle/ParticleEngine$SpriteParticleRegistration";
  public static void main(String[] args) throws Exception {
    var at = AccessTransformerEngine.INSTANCE;
    at.addResource(Path.of(args[1]),"forge47.publisher");
    int changed = 0;
    try (var input = new ZipFile(args[0]);
         var output = new ZipOutputStream(Files.newOutputStream(Path.of(args[2]), StandardOpenOption.CREATE_NEW))) {
      for (var e : java.util.Collections.list(input.entries())) {
        if (!e.getName().endsWith(".class")) continue;
        byte[] bytes;
        try (var stream=input.getInputStream(e)) { bytes=stream.readAllBytes(); }
        var cn = new ClassNode();
        new ClassReader(bytes).accept(cn,0);
        boolean relevant=cn.name.equals(INNER) || cn.innerClasses.stream().anyMatch(n->n.name.equals(INNER));
        if (relevant) {
          int was=cn.access;
          var result=at.transform(cn,Type.getObjectType(cn.name));
          if (!result && cn.name.equals(INNER)) throw new IllegalStateException("Vendor AT did not open the public nested role");
          if (result) {
            changed++;
            var writer = new ClassWriter(0);
            cn.accept(writer);
            bytes=writer.toByteArray();
          }
          System.out.println(cn.name+" "+was+" "+cn.access+" "+result);
        }
        var copy=new ZipEntry(e.getName());
        copy.setTime(315532800000L);
        output.putNextEntry(copy); output.write(bytes); output.closeEntry();
      }
    }
    if (changed==0) throw new IllegalStateException("No Forge access change applied");
  }
}

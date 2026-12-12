import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
public final class MapStack extends Remapper {
    private final Map<String, String> names = new HashMap<>();
    private final Set<String> used = new TreeSet<>();
    public String mapMethodName(String owner, String method, String desc) {
        if (method.equals("<init>") || method.equals("<clinit>")) return method;
        String key = owner + " " + method + " " + desc;
        if (names.containsKey(key)) {
            used.add(key);
            return names.get(key);
        }
        if (owner.startsWith("net/minecraft/")) throw new AssertionError("unbound " + key);
        return method;
    }
    public String mapFieldName(String owner, String name, String desc) {
        String key = owner + " " + name + " " + desc;
        if (names.containsKey(key)) {
            used.add(key);
            return names.get(key);
        }
        if (key.equals("net/minecraft/launchwrapper/Launch minecraftHome Ljava/io/File;") ||
            key.equals("net/minecraft/launchwrapper/Launch classLoader Lnet/minecraft/launchwrapper/LaunchClassLoader;")) return name;
        if (owner.startsWith("net/minecraft/")) throw new AssertionError("unbound field " + key);
        return name;
    }
    public static void main(String[] args) throws Exception {
        MapStack map = new MapStack();
        for (String line : Files.readAllLines(Paths.get(args[0]), StandardCharsets.UTF_8)) {
            int split = line.lastIndexOf(' ');
            if (map.names.put(line.substring(0,split), line.substring(split+1)) != null) throw new AssertionError("duplicate");
        }
        Path output = Paths.get(args[1]);
        for (int i=2; i<args.length; i++) {
            ClassReader in = new ClassReader(Files.readAllBytes(Paths.get(args[i])));
            ClassWriter out = new ClassWriter(0);
            in.accept(new ClassRemapper(out,map),0);
            Path p = output.resolve(in.getClassName()+".class");
            Files.createDirectories(p.getParent());
            Files.write(p,out.toByteArray());
        }
        if (!map.names.keySet().equals(map.used)) throw new AssertionError("mapping coverage " + map.used);
        for (String s: map.used) System.out.println("VERIFIED-BINDING: " + s + " => " + map.names.get(s));
    }
}

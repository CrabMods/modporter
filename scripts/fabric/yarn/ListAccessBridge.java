import com.google.gson.Gson;
import net.fabricmc.loader.impl.lib.classtweaker.api.ClassTweaker;
import net.fabricmc.loader.impl.lib.classtweaker.api.ClassTweakerReader;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.jar.JarFile;

/**
 * Project-local, non-transitive v2 access widener. The exact target Loader
 * performs the transformation on two in-memory class snapshots; prove that
 * the only change is loss of FINAL on the two specified virtual methods.
 * Never modify the game jar. These outputs are only a compile-time overlay.
 */
public final class ListAccessBridge {
    private ListAccessBridge() {}
    record Change(String owner, String member, String descriptor, int originalFlags, String digest) {
        String declaration() {
            return "extendable\tmethod\t"+owner+"\t"+member+"\t"+descriptor+"\n";
        }
    }
    static List<Change> methods(String namespace) {
        return switch (namespace) {
            case "named" -> List.of(
                    new Change("net/minecraft/client/gui/widget/ClickableWidget","render",
                            "(Lnet/minecraft/client/gui/DrawContext;IIF)V",Opcodes.ACC_PUBLIC|Opcodes.ACC_FINAL,
                            "915848cb59e3a70705b7d997a1f04ed306eda361a58595a056b1d47bd9930d51"),
                    new Change("net/minecraft/client/gui/widget/EntryListWidget","getEntryAtPosition",
                            "(DD)Lnet/minecraft/client/gui/widget/EntryListWidget$Entry;",
                            Opcodes.ACC_PROTECTED|Opcodes.ACC_FINAL,
                            "0cfff0ae7be13ffc9a1902e10f3178b9f73739bd88eeabca370c7bc4c6603351"));
            case "intermediary" -> List.of(
                    new Change("net/minecraft/class_339","method_25394","(Lnet/minecraft/class_332;IIF)V",
                            Opcodes.ACC_PUBLIC|Opcodes.ACC_FINAL,
                            "a7d033fb9c9b73eede6e93c02340becc9330c0344de5413bee5aa91464ccb730"),
                    new Change("net/minecraft/class_350","method_25308","(DD)Lnet/minecraft/class_350$class_351;",
                            Opcodes.ACC_PROTECTED|Opcodes.ACC_FINAL,
                            "f858511fa28b7e3d95d7b87fc06e06d7676d94ec1e6ca3d7f173011c2a60568f"));
            default -> throw new IllegalArgumentException("unknown namespace");
        };
    }
    static String syntax(String namespace,List<Change> changes) {
        return "accessWidener\tv2\t"+namespace+"\n"+
                changes.stream().map(Change::declaration).reduce("",String::concat);
    }
    static void require(boolean condition,String reason) {
        if (!condition) throw new IllegalArgumentException(reason);
    }
    static String hash(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (GeneralSecurityException impossible) { throw new IllegalStateException(impossible); }
    }

    static ClassNode read(byte[] bytes) {
        ClassNode n=new ClassNode();
        new ClassReader(bytes).accept(n,0);
        return n;
    }
    static byte[] canonical(ClassNode node) {
        var w=new ClassWriter(0);
        node.accept(w);
        return w.toByteArray();
    }
    static byte[] project(Change c,byte[] original,ClassTweaker loader) {
        require(hash(original).equals(c.digest()),"unreviewed access target "+c.owner());
        var node=read(original);
        require(node.name.equals(c.owner()) && (node.access&(Opcodes.ACC_PUBLIC|Opcodes.ACC_FINAL))==Opcodes.ACC_PUBLIC,
                "unexpected target class");
        List<MethodNode> hits=node.methods.stream().filter(m->m.name.equals(c.member())
                && m.desc.equals(c.descriptor())).toList();
        require(hits.size()==1 && hits.getFirst().access==c.originalFlags(),"unexpected method or flags");
        var r=new ClassReader(original);
        var w=new ClassWriter(r,0);
        r.accept(loader.createClassVisitor(Opcodes.ASM9,w,null),0);
        byte[] out=w.toByteArray();
        var actual=read(out);
        hits.getFirst().access=c.originalFlags()&~Opcodes.ACC_FINAL;
        require(Arrays.equals(canonical(node),canonical(actual)),"unexpected changes to a class or body");
        return out;
    }

    public static void main(String[] args) throws IOException {
        require(args.length==3,"namespace, SDK, fresh private path");
        String namespace=args[0];
        List<Change> selected=methods(namespace);
        var output=Path.of(args[2]).toAbsolutePath().normalize();
        require(output.getParent().toRealPath().equals(output.getParent())
                && !Files.exists(output, LinkOption.NOFOLLOW_LINKS),"invalid overlay destination");
        var spec=syntax(namespace,selected).getBytes(StandardCharsets.UTF_8);
        var loader=ClassTweaker.newInstance();
        ClassTweakerReader.create(loader).read(spec,namespace);
        Set<String> owners=new TreeSet<>(); selected.forEach(c->owners.add(c.owner()));
        require(loader.getTargets().equals(owners),"unexpected Loader targets "+loader.getTargets());
        Map<String,byte[]> files=new TreeMap<>();
        try (var jar=new JarFile(args[1],false)) {
            for (var c:selected) {
                String key=c.owner()+".class";
                var entry=jar.getJarEntry(key);
                require(entry!=null && entry.getSize()>=64 && entry.getSize()<2_000_000,"unsupported access target");
                try (var stream=jar.getInputStream(entry)) { files.put(key,project(c,stream.readAllBytes(),loader)); }
            }
        }
        Files.createDirectory(output);
        var recorded=new TreeMap<String,String>();
        for (var e:files.entrySet()) {
            var path=output.resolve(e.getKey());
            Files.createDirectories(path.getParent());
            Files.write(path,e.getValue(),StandardOpenOption.CREATE_NEW);
            recorded.put(e.getKey(),hash(e.getValue()));
        }
        System.out.println(new Gson().toJson(Map.of("namespace",namespace,
                "declarations",new String(spec,StandardCharsets.UTF_8),"targets",recorded,"spec_sha256",hash(spec))));
    }
}

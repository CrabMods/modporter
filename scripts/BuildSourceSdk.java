import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import java.io.*;
import org.objectweb.asm.*;

// Reproduce the upstream developer classpath for javac. Only widen access declared by the original AT.
class BuildSourceSdk {
    static int access(int old, int level) {
        return (old & ~(Opcodes.ACC_PRIVATE|Opcodes.ACC_PROTECTED|Opcodes.ACC_PUBLIC)) | level;
    }
    public static void main(String[] argv) throws Exception {
        Map<String,String> transforms=new LinkedHashMap<>();
        Map<String,String> names=new HashMap<>();
        for(String line : Files.readAllLines(Path.of(argv[3]))) {
            String[] parts=line.split("\\s+");
            if(parts.length<3 || !(parts[0].equals("FD:")||parts[0].equals("MD:"))) continue;
            String from=parts[1],to=parts[0].equals("MD:")?parts[3]:parts[2];
            names.put(from,to.substring(to.lastIndexOf('/')+1));
        }
        for(String s: Files.readAllLines(Path.of(argv[1]))) {
            String line=s.split("#",2)[0].trim();
            if (line.isEmpty()) continue;
            String[] parts=line.split("\\s+");
            String key=parts[1].replace('.','/');
            if(parts.length>2) {
                String member=parts[2].split("\\(")[0];
                key+="#"+names.getOrDefault(key+"/"+member,member)+parts[2].substring(member.length());
            }
            transforms.put(key,parts[0]);
        }
        Set<String> applied=new HashSet<>();
        try(JarFile sdk=new JarFile(argv[0]);JarOutputStream out=new JarOutputStream(Files.newOutputStream(Path.of(argv[2]),StandardOpenOption.CREATE_NEW))) {
            for (JarEntry e:Collections.list(sdk.entries())) {
                if(!e.getName().endsWith(".class")) continue;
                String owner=e.getName().substring(0,e.getName().length()-6);
                if(transforms.keySet().stream().noneMatch(key->key.startsWith(owner+"#")||owner.equals(key))) continue;
                ClassReader cr=new ClassReader(sdk.getInputStream(e));
                ClassWriter cw=new ClassWriter(cr,0);
                cr.accept(new ClassVisitor(Opcodes.ASM5,cw) {
                    int apply(String key,int flags) {
                        String value=transforms.get(key);
                        if(value==null) return flags;
                        applied.add(key);
                        int level=value.startsWith("public")?Opcodes.ACC_PUBLIC:Opcodes.ACC_PROTECTED;
                        int v=(flags&Opcodes.ACC_PUBLIC)!=0 ? flags:access(flags,level);
                        return value.endsWith("-f") ? v & ~Opcodes.ACC_FINAL:v;
                    }
                    public void visit(int v,int a,String name,String sig,String parent,String[] ifaces) {
                        super.visit(v,apply(name,a),name,sig,parent,ifaces);
                    }
                    public void visitInnerClass(String name,String outer,String inner,int a) {
                        super.visitInnerClass(name,outer,inner,apply(name,a));
                    }
                    public FieldVisitor visitField(int a,String name,String desc,String sig,Object value) {
                        return super.visitField(apply(owner+"#"+name,apply(owner+"#*",a)),name,desc,sig,value);
                    }
                    public MethodVisitor visitMethod(int a,String name,String desc,String sig,String[] ex) {
                        return super.visitMethod(apply(owner+"#"+name+desc,name.charAt(0)=='<'?a:apply(owner+"#*()V",a)),name,desc,sig,ex);
                    }
                },0);
                JarEntry dst=new JarEntry(e.getName()); dst.setTime(315532800000L);out.putNextEntry(dst);
                out.write(cw.toByteArray());out.closeEntry();
            }
        }
        if(!applied.equals(transforms.keySet())){transforms.keySet().removeAll(applied);throw new AssertionError("AT not applied: "+transforms);}
        System.out.println("Applied AT entries "+applied);
    }
}

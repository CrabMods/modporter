package com.modporter.rules.backport.dependencies;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.ZipInputStream;
import org.objectweb.asm.*;

/** JVM-level dependency witness for a non-remapped call-site selector. No JAR is loaded or modified. */
public final class DependencyInvokeWitness {
    public record Call(String owner,String name,String descriptor,int opcode) {}
    public record Method(String owner,String name,String descriptor) {}
    private DependencyInvokeWitness() {}

    public static void requireUnique(byte[] jar,String sha,Method selector,Call call) throws IOException {
        if (jar==null || sha==null || !sha.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Missing exact dependency artifact authority");
        try {
            if (!MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(jar),HexFormat.of().parseHex(sha)))
                throw new IllegalArgumentException("Dependency artifact digest does not match the trusted release");
        } catch(java.security.NoSuchAlgorithmException e) {throw new IllegalStateException(e);}
        byte[] type=null;
        try(var z=new ZipInputStream(new ByteArrayInputStream(jar))) {
            for(var entry=z.getNextEntry();entry!=null;entry=z.getNextEntry()) {
                if (!entry.getName().equals(selector.owner()+".class")) continue;
                if (type!=null) throw new IllegalArgumentException("Duplicate dependency owner class");
                type=z.readNBytes(4*1024*1024+1);
                if(type.length>4*1024*1024)throw new IllegalArgumentException("Dependency owner class outside the audited size bound");
            }
        }
        if(type==null)throw new IllegalArgumentException("Dependency does not own the selector class");
        int[] found={0,0};
        var r=new ClassReader(type);
        if (!r.getClassName().equals(selector.owner()))
            throw new IllegalArgumentException("Dependency member name/class identity differ");
        r.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override public MethodVisitor visitMethod(int access,String name,String descriptor,String signature,String[] exceptions) {
                if (!name.equals(selector.name())||!descriptor.equals(selector.descriptor())) return null;
                found[0]++;
                if ((access&(Opcodes.ACC_ABSTRACT|Opcodes.ACC_NATIVE|Opcodes.ACC_STATIC))!=0) return null;
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override public void visitMethodInsn(int opcode,String owner,String name,String descriptor,boolean isInterface) {
                        if (opcode==call.opcode()&&owner.equals(call.owner())&&name.equals(call.name())&&descriptor.equals(call.descriptor())) found[1]++;
                    }
                };
            }
        },ClassReader.SKIP_DEBUG|ClassReader.SKIP_FRAMES);
        if(found[0]!=1||found[1]!=1)
            throw new IllegalArgumentException("Dependency selector must own exactly one original invoke: methods="+found[0]+", invokes="+found[1]);
    }
}

import java.util.Arrays;
import java.util.zip.ZipFile;
import java.io.InputStream;
import org.apache.commons.io.IOUtils;
import org.objectweb.asm.*;
import mods.battlegear2.coremod.transformers.NativeInventoryConstructionTransformer;
public final class NativeInventoryConstructionFixture {
    private static int[] counts(byte[] code) {
        int[] n={0,0,0,0}; ClassReader r=new ClassReader(code);
        r.accept(new ClassVisitor(Opcodes.ASM5) {
            @Override public MethodVisitor visitMethod(int access,String m,String d,String g,String[] e) {
                if(!"<init>".equals(m))return null;
                return new MethodVisitor(Opcodes.ASM5) {
                    @Override public void visitTypeInsn(int op,String t) {
                        if(op==Opcodes.NEW && t.endsWith("/InventoryPlayer"))n[0]++;
                        if(op==Opcodes.NEW && t.endsWith("/InventoryPlayerBattle"))n[1]++;
                    }
                    @Override public void visitMethodInsn(int op,String owner,String name,String sig,boolean itf) {
                        if(op==Opcodes.INVOKESPECIAL && "<init>".equals(name)) {
                            if(owner.endsWith("/InventoryPlayer")) n[2]++;
                            if(owner.endsWith("/InventoryPlayerBattle")) n[3]++;
                        }
                    }
                };
            }
        },0);
        return n;
    }
    public static void main(String[] args)throws Exception {
        byte[] before;
        try(ZipFile z=new ZipFile(args[0]);InputStream s=z.getInputStream(z.getEntry("net/minecraft/entity/player/EntityPlayer.class"))) {
            before=IOUtils.toByteArray(s);
        }
        String name="net.minecraft.entity.player.EntityPlayer";
        NativeInventoryConstructionTransformer t=new NativeInventoryConstructionTransformer();
        byte[] after=t.transform(name,name,before);
        if(!Arrays.equals(counts(before),new int[]{1,0,1,0}) || !Arrays.equals(counts(after),new int[]{0,1,0,1}))
            throw new AssertionError(Arrays.toString(counts(before))+"→"+Arrays.toString(counts(after)));
        if(after!=t.transform(name,name,after) || before!=t.transform(name,"not.target.Owner",before))throw new AssertionError();
        System.out.println("BATTLEGEAR_ACTUAL_1122_CONSTRUCTOR_HOOK_ANCHOR_PASS authored_allocation=1 authored_constructor=1 idempotent=1 only_target=1");
    }
}

package com.modporter.validation.forge1122.observer;

import java.util.Map;
import net.minecraft.launchwrapper.IClassTransformer;
import net.minecraftforge.fml.relauncher.IFMLLoadingPlugin;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Test-only click observation, after native key consumption. No input, hit or result mutation. */
@IFMLLoadingPlugin.MCVersion("1.12.2")
@IFMLLoadingPlugin.SortingIndex(1001)
@IFMLLoadingPlugin.TransformerExclusions("com.modporter.validation.forge1122.observer.")
public final class InputObserver1122 implements IFMLLoadingPlugin {
    public String[] getASMTransformerClass() { return new String[] {Observer.class.getName()}; }
    public String getModContainerClass() { return null; }
    public String getSetupClass() { return null; }
    public void injectData(Map<String,Object> data) {}
    public String getAccessTransformerClass() { return null; }

    public static final class Observer implements IClassTransformer {
        public byte[] transform(String original, String mapped, byte[] input) {
            if (input == null || !"net.minecraft.client.Minecraft".equals(mapped)) return input;
            ClassReader reader = new ClassReader(input);
            ClassWriter output = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            final int[] count = new int[2];
            reader.accept(new ClassVisitor(Opcodes.ASM5, output) {
                public MethodVisitor visitMethod(int access, String method, String desc, String sig, String[] thrown) {
                    MethodVisitor next = super.visitMethod(access, method, desc, sig, thrown);
                    final boolean attack = method.equals("func_147116_af") || method.equals("clickMouse");
                    boolean use = method.equals("func_147121_ag") || method.equals("rightClickMouse");
                    if (!desc.equals("()V") || !(attack || use)) return next;
                    count[attack ? 0 : 1]++;
                    return new MethodVisitor(Opcodes.ASM5, next) {
                        public void visitCode() {
                            super.visitCode();
                            super.visitInsn(attack ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,
                                "com/modporter/validation/forge1122/ClientWorld1122","observeClick","(Z)V",false);
                        }
                    };
                }
            }, 0);
            if (count[0] != 1 || count[1] != 1) throw new IllegalStateException("Missing unique native click methods");
            return output.toByteArray();
        }
    }
}

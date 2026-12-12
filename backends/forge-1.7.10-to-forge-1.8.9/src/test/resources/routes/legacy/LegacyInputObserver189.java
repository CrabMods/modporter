package com.modporter.validation.legacy.observer;

import java.util.Map;
import net.minecraft.launchwrapper.IClassTransformer;
import net.minecraftforge.fml.relauncher.IFMLLoadingPlugin;
import org.objectweb.asm.*;

/** Test-only observation at the two native Minecraft entry points after KeyBinding dispatch.
 * Does not change key state, control flow, hit testing or the result of the handler. */
@IFMLLoadingPlugin.MCVersion("1.8.9")
@IFMLLoadingPlugin.SortingIndex(1001)
@IFMLLoadingPlugin.TransformerExclusions("com.modporter.validation.legacy.observer.")
public final class LegacyInputObserver189 implements IFMLLoadingPlugin {
    public String[] getASMTransformerClass() { return new String[] {Observer.class.getName()}; }
    public String getModContainerClass() { return null; }
    public String getSetupClass() { return null; }
    public void injectData(Map<String, Object> data) {}
    public String getAccessTransformerClass() { return null; }

    // A test pack may supply a text input. Give the entire trial a private AWT clipboard so that
    // no application data is read from, or written to, the interactive user's clipboard.
    private static java.awt.datatransfer.Clipboard privateClipboard;
    public static synchronized java.awt.datatransfer.Clipboard clipboard(java.awt.Toolkit ignored) {
        if (privateClipboard==null) {
            privateClipboard=new java.awt.datatransfer.Clipboard("ModPorter isolated fixture");
            try (java.io.InputStream in=LegacyInputObserver189.class.getResourceAsStream("/test-input.txt")) {
                if (in==null) return privateClipboard;
                String content=new java.util.Scanner(in,"UTF-8").useDelimiter("\\A").next().trim();
                java.awt.datatransfer.StringSelection input=new java.awt.datatransfer.StringSelection(content);
                privateClipboard.setContents(input,input);
                System.out.println("MODPORTER189_ISOLATED_TEXT_INPUT bytes="+content.getBytes("UTF-8").length);
            } catch (java.io.IOException failure) {throw new IllegalStateException(failure);}
        }
        return privateClipboard;
    }
    private static byte[] isolateClipboard(byte[] bytes) {
        ClassReader reader=new ClassReader(bytes);
        ClassWriter writer=new ClassWriter(reader,0);
        reader.accept(new ClassVisitor(Opcodes.ASM5,writer) {
            public MethodVisitor visitMethod(int flags,String name,String desc,String signature,String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM5,super.visitMethod(flags,name,desc,signature,exceptions)) {
                    public void visitMethodInsn(int op,String owner,String method,String sig,boolean itf) {
                        if(op==Opcodes.INVOKEVIRTUAL && owner.equals("java/awt/Toolkit") &&
                           method.equals("getSystemClipboard") && sig.equals("()Ljava/awt/datatransfer/Clipboard;")) {
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,"com/modporter/validation/legacy/observer/LegacyInputObserver189",
                                "clipboard","(Ljava/awt/Toolkit;)Ljava/awt/datatransfer/Clipboard;",false);
                        } else super.visitMethodInsn(op,owner,method,sig,itf);
                    }
                };
            }
        },0);
        return writer.toByteArray();
    }

    public static final class Observer implements IClassTransformer {
        public byte[] transform(String name, String transformedName, byte[] bytes) {
            if (bytes==null) return null;
            if (!"net.minecraft.client.Minecraft".equals(transformedName)) {
                if (new String(bytes,java.nio.charset.StandardCharsets.ISO_8859_1).contains("getSystemClipboard"))
                    return isolateClipboard(bytes);
                return bytes;
            }
            ClassReader reader = new ClassReader(bytes);
            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            final int[] observed = new int[2];
            reader.accept(new ClassVisitor(Opcodes.ASM5, writer) {
                public MethodVisitor visitMethod(int flags, String method, String descriptor, String signature, String[] exceptions) {
                    MethodVisitor delegate = super.visitMethod(flags, method, descriptor, signature, exceptions);
                    boolean attack = method.equals("func_147116_af") || method.equals("clickMouse");
                    boolean use = method.equals("func_147121_ag") || method.equals("rightClickMouse");
                    if (!descriptor.equals("()V") || (!attack && !use)) return delegate;
                    observed[attack ? 0 : 1]++;
                    return new MethodVisitor(Opcodes.ASM5, delegate) {
                        public void visitCode() {
                            super.visitCode();
                            super.visitInsn(attack ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,
                                "com/modporter/validation/legacy/LegacyWorldGate189", "observeClick", "(Z)V", false);
                        }
                    };
                }
            }, 0);
            if (observed[0] != 1 || observed[1] != 1) throw new IllegalStateException("Missing native click entry points");
            return writer.toByteArray();
        }
    }
}

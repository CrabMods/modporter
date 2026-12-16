package com.modporter.probe1182.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.ProtectionDomain;
import java.util.Map;

/**
 * Pure Java 17 / ASM 9.7.1 isolation -javaagent for headless/hidden-desktop Forge 1.18.2 verification.
 * Never invokes unnamed classes from JPMS named modules; uses only GLFW.glfwWindowHint and java.lang.System.
 */
public final class Forge1182BackgroundIsolationAgent {
    private static final String RECEIPT_PROP = "modporter.isolation.receipt";
    private static final String PREFIX = "modporter.iso.";

    public static void premain(String agentArgs, Instrumentation inst) {
        String receiptPath = System.getProperty(RECEIPT_PROP, "").trim();
        writeReceipt(receiptPath, false);
        if (!receiptPath.isEmpty()) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> writeReceipt(receiptPath, true), "ModPorter-Isolation-Receipt"));
            Thread flusher = new Thread(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    writeReceipt(receiptPath, false);
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
            }, "ModPorter-Isolation-Flusher");
            flusher.setDaemon(true);
            flusher.start();
        }
        inst.addTransformer(new IsolationTransformer(), false);
    }

    private static boolean flagSet(String key) {
        return "1".equals(System.getProperty(PREFIX + key));
    }

    private static void writeReceipt(String receiptPath, boolean shutdown) {
        if (receiptPath == null || receiptPath.isEmpty()) {
            return;
        }
        try {
            Path p = Paths.get(receiptPath).toAbsolutePath();
            Files.createDirectories(p.getParent());
            StringBuilder sb = new StringBuilder();
            sb.append("{\n");
            sb.append("  \"active\": true,\n");
            sb.append("  \"mode\": \"headless-hidden-desktop\",\n");
            sb.append("  \"shutdownFlushed\": ").append(shutdown).append(",\n");
            Map<String, String> flags = Map.of(
                "windowHintsApplied", "windowHintsApplied",
                "createWindowIntercepted", "createWindow",
                "blockedWindowShow", "blockedWindowShow",
                "blockedFullscreen", "blockedFullscreen",
                "blockedCursorGrab", "blockedCursorGrab",
                "clipboardReadIsolated", "clipboardRead",
                "clipboardWriteIsolated", "clipboardWrite",
                "audioMuted", "audioMuted"
            );
            int idx = 0;
            for (Map.Entry<String, String> e : flags.entrySet()) {
                sb.append("  \"").append(e.getKey()).append("\": ").append(flagSet(e.getValue()));
                idx++;
                sb.append(idx < flags.size() ? ",\n" : "\n");
            }
            sb.append("}\n");
            Files.write(p, sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }

    private static final class IsolationTransformer implements ClassFileTransformer {
        @Override
        public byte[] transform(
            Module module,
            ClassLoader loader,
            String className,
            Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain,
            byte[] classfileBuffer
        ) {
            if ("org/lwjgl/glfw/GLFW".equals(className)) {
                return transformGlfw(classfileBuffer);
            }
            if ("org/lwjgl/openal/AL10".equals(className)) {
                return transformOpenAl(classfileBuffer);
            }
            return null;
        }

        private static byte[] transformGlfw(byte[] bytes) {
            ClassReader cr = new ClassReader(bytes);
            ClassWriter cw = new SafeClassWriter(cr, ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
            ClassVisitor cv = new ClassVisitor(Opcodes.ASM9, cw) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                    MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
                    if ("nglfwCreateWindow".equals(name) && "(IIJJJ)J".equals(descriptor)) {
                        return new GlfwCreateWindowAdapter(mv, 4);
                    }
                    if ("glfwCreateWindow".equals(name) &&
                        ("(IILjava/lang/CharSequence;JJ)J".equals(descriptor) || "(IILjava/nio/ByteBuffer;JJ)J".equals(descriptor))) {
                        return new GlfwCreateWindowAdapter(mv, 3);
                    }
                    if (("glfwShowWindow".equals(name) || "glfwFocusWindow".equals(name) ||
                         "glfwRequestWindowAttention".equals(name) || "glfwRestoreWindow".equals(name) ||
                         "glfwMaximizeWindow".equals(name)) && "(J)V".equals(descriptor)) {
                        return new NoOpVoidAdapter(mv, "blockedWindowShow");
                    }
                    if ("glfwSetWindowMonitor".equals(name) && "(JJIIIII)V".equals(descriptor)) {
                        return new ClearLongParamAdapter(mv, 2, "blockedFullscreen");
                    }
                    if ("glfwSetInputMode".equals(name) && "(JII)V".equals(descriptor)) {
                        return new ForceNormalCursorAdapter(mv);
                    }
                    if ("glfwGetClipboardString".equals(name) && "(J)Ljava/lang/String;".equals(descriptor)) {
                        return new ConstantStringReturnAdapter(mv, "clipboardRead", "modporter-isolated-clipboard");
                    }
                    if ("glfwSetClipboardString".equals(name) &&
                        ("(JLjava/lang/CharSequence;)V".equals(descriptor) || "(JLjava/nio/ByteBuffer;)V".equals(descriptor))) {
                        return new NoOpVoidAdapter(mv, "clipboardWrite");
                    }
                    return mv;
                }
            };
            cr.accept(cv, ClassReader.EXPAND_FRAMES);
            return cw.toByteArray();
        }

        private static byte[] transformOpenAl(byte[] bytes) {
            ClassReader cr = new ClassReader(bytes);
            ClassWriter cw = new SafeClassWriter(cr, ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
            ClassVisitor cv = new ClassVisitor(Opcodes.ASM9, cw) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                    MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
                    if ("alListenerf".equals(name) && "(IF)V".equals(descriptor)) {
                        return new MuteListenerGainAdapter(mv);
                    }
                    if ("alSourcePlay".equals(name) && "(I)V".equals(descriptor)) {
                        return new NoOpVoidAdapter(mv, "audioMuted");
                    }
                    return mv;
                }
            };
            cr.accept(cv, ClassReader.EXPAND_FRAMES);
            return cw.toByteArray();
        }
    }

    private static void emitSetFlag(MethodVisitor mv, String flag) {
        mv.visitLdcInsn(PREFIX + flag);
        mv.visitLdcInsn("1");
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/System", "setProperty", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", false);
        mv.visitInsn(Opcodes.POP);
    }

    private static final class GlfwCreateWindowAdapter extends MethodVisitor {
        private final int monitorLocalSlot;

        GlfwCreateWindowAdapter(MethodVisitor mv, int monitorLocalSlot) {
            super(Opcodes.ASM9, mv);
            this.monitorLocalSlot = monitorLocalSlot;
        }

        @Override
        public void visitCode() {
            super.visitCode();
            // GLFW_VISIBLE=0x20004, GLFW_FOCUSED=0x20001, GLFW_FOCUS_ON_SHOW=0x2000C, GLFW_AUTO_ICONIFY=0x20006 -> 0
            int[] hints = {0x20004, 0x20001, 0x2000C, 0x20006};
            for (int hint : hints) {
                mv.visitLdcInsn(hint);
                mv.visitInsn(Opcodes.ICONST_0);
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "org/lwjgl/glfw/GLFW", "glfwWindowHint", "(II)V", false);
            }
            mv.visitInsn(Opcodes.LCONST_0);
            mv.visitVarInsn(Opcodes.LSTORE, monitorLocalSlot);
            emitSetFlag(mv, "windowHintsApplied");
            emitSetFlag(mv, "createWindow");
        }
    }

    private static final class ClearLongParamAdapter extends MethodVisitor {
        private final int localSlot;
        private final String flag;

        ClearLongParamAdapter(MethodVisitor mv, int localSlot, String flag) {
            super(Opcodes.ASM9, mv);
            this.localSlot = localSlot;
            this.flag = flag;
        }

        @Override
        public void visitCode() {
            super.visitCode();
            mv.visitInsn(Opcodes.LCONST_0);
            mv.visitVarInsn(Opcodes.LSTORE, localSlot);
            emitSetFlag(mv, flag);
        }
    }

    private static final class ForceNormalCursorAdapter extends MethodVisitor {
        ForceNormalCursorAdapter(MethodVisitor mv) {
            super(Opcodes.ASM9, mv);
        }

        @Override
        public void visitCode() {
            super.visitCode();
            Label skip = new Label();
            // static void glfwSetInputMode(long window[0..1], int mode[2], int value[3])
            mv.visitVarInsn(Opcodes.ILOAD, 2);
            mv.visitLdcInsn(0x33001); // GLFW_CURSOR
            mv.visitJumpInsn(Opcodes.IF_ICMPNE, skip);
            mv.visitVarInsn(Opcodes.ILOAD, 3);
            mv.visitLdcInsn(0x34001); // GLFW_CURSOR_NORMAL
            mv.visitJumpInsn(Opcodes.IF_ICMPEQ, skip);
            mv.visitLdcInsn(0x34001);
            mv.visitVarInsn(Opcodes.ISTORE, 3);
            emitSetFlag(mv, "blockedCursorGrab");
            mv.visitLabel(skip);
        }
    }

    private static final class MuteListenerGainAdapter extends MethodVisitor {
        MuteListenerGainAdapter(MethodVisitor mv) {
            super(Opcodes.ASM9, mv);
        }

        @Override
        public void visitCode() {
            super.visitCode();
            Label skip = new Label();
            mv.visitVarInsn(Opcodes.ILOAD, 0);
            mv.visitLdcInsn(0x100A); // AL_GAIN
            mv.visitJumpInsn(Opcodes.IF_ICMPNE, skip);
            mv.visitInsn(Opcodes.FCONST_0);
            mv.visitVarInsn(Opcodes.FSTORE, 1);
            emitSetFlag(mv, "audioMuted");
            mv.visitLabel(skip);
        }
    }

    private static final class NoOpVoidAdapter extends MethodVisitor {
        private final String flag;

        NoOpVoidAdapter(MethodVisitor mv, String flag) {
            super(Opcodes.ASM9, mv);
            this.flag = flag;
        }

        @Override
        public void visitCode() {
            super.visitCode();
            emitSetFlag(mv, flag);
            mv.visitInsn(Opcodes.RETURN);
        }
    }

    private static final class ConstantStringReturnAdapter extends MethodVisitor {
        private final String flag;
        private final String value;

        ConstantStringReturnAdapter(MethodVisitor mv, String flag, String value) {
            super(Opcodes.ASM9, mv);
            this.flag = flag;
            this.value = value;
        }

        @Override
        public void visitCode() {
            super.visitCode();
            emitSetFlag(mv, flag);
            mv.visitLdcInsn(value);
            mv.visitInsn(Opcodes.ARETURN);
        }
    }

    private static final class SafeClassWriter extends ClassWriter {
        SafeClassWriter(ClassReader cr, int flags) {
            super(cr, flags);
        }

        @Override
        protected String getCommonSuperClass(String type1, String type2) {
            try {
                return super.getCommonSuperClass(type1, type2);
            } catch (Throwable ignored) {
                return "java/lang/Object";
            }
        }
    }
}

package mods.battlegear2.coremod.transformers;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.launchwrapper.IClassTransformer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Bounded 1.12.2 compile/test draft of only the original inventory allocation hook.
 * Instantiate only after the native inventory implementation and every remaining
 * core behavior are both completed and tested. Not registered in a release today.
 */
public final class NativeInventoryConstructionTransformer implements IClassTransformer {
    private static final String PLAYER="net/minecraft/entity/player/EntityPlayer";
    private static final String STOCK="net/minecraft/entity/player/InventoryPlayer";
    private static final String BATTLE="mods/battlegear2/api/core/InventoryPlayerBattle";
    private static final String CONSTRUCTOR="(L"+PLAYER+";)V";

    @Override public byte[] transform(String name,String transformedName,byte[] bytes) {
        if (bytes == null || !PLAYER.replace('/','.').equals(transformedName)) return bytes;
        ClassReader reader=new ClassReader(bytes);
        if (!PLAYER.equals(reader.getClassName()))
            throw new IllegalStateException("Inventory assembly hook must follow the stock Forge class remapper");
        ClassNode type=new ClassNode(Opcodes.ASM5);
        reader.accept(type,0);
        List<TypeInsnNode> allocations=new ArrayList<>();
        List<MethodInsnNode> constructors=new ArrayList<>();
        boolean already=false;
        for (MethodNode method:type.methods) {
            if (!"<init>".equals(method.name)) continue;
            for (AbstractInsnNode node:method.instructions.toArray()) {
                if (node.getOpcode()!=Opcodes.NEW) continue;
                TypeInsnNode t=(TypeInsnNode)node;
                if (!STOCK.equals(t.desc) && !BATTLE.equals(t.desc)) continue;
                AbstractInsnNode dup=nextReal(t);
                AbstractInsnNode thisArg=nextReal(dup);
                AbstractInsnNode constructor=nextReal(thisArg);
                if (dup==null || dup.getOpcode()!=Opcodes.DUP || !(thisArg instanceof VarInsnNode)
                        || thisArg.getOpcode()!=Opcodes.ALOAD || ((VarInsnNode)thisArg).var!=0
                        || !(constructor instanceof MethodInsnNode)) continue;
                MethodInsnNode call=(MethodInsnNode)constructor;
                if (call.getOpcode()!=Opcodes.INVOKESPECIAL || !"<init>".equals(call.name)
                        || !t.desc.equals(call.owner) || !CONSTRUCTOR.equals(call.desc)) continue;
                if (BATTLE.equals(t.desc)) already=true;
                else {allocations.add(t);constructors.add(call);}
            }
        }
        if (already && allocations.isEmpty()) return bytes;
        if (already || allocations.size()!=1)
            throw new IllegalStateException("Expected exactly one original native player inventory allocation, found "+allocations.size());
        allocations.get(0).desc=BATTLE;
        constructors.get(0).owner=BATTLE;
        // Stack and control-flow shapes are unchanged; retain the stock frame evidence.
        ClassWriter writer=new ClassWriter(reader,0);
        type.accept(writer);
        return writer.toByteArray();
    }

    private static AbstractInsnNode nextReal(AbstractInsnNode n) {
        if(n==null)return null;
        for(n=n.getNext();n!=null && n.getOpcode()<0;n=n.getNext());
        return n;
    }
}

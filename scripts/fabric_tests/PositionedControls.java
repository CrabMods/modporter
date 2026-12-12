import java.nio.file.Path;
import java.util.Arrays;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;

/** Optional, in-memory perturbations of reviewed external renderer classes. */
public final class PositionedControls {
    private PositionedControls() {}

    static void reject(Runnable action,String label) {
        try {
            action.run();
            throw new AssertionError("accepted adverse case: "+label);
        } catch (PositionedPass.Unsupported expected) {
            System.out.println("held "+label);
        }
    }

    static AbstractInsnNode[] code(MethodNode m) {
        return Arrays.stream(m.instructions.toArray()).filter(i->i.getOpcode()>=0).toArray(AbstractInsnNode[]::new);
    }

    public static void main(String[] args) throws Exception {
        Path old=Path.of(args[0]), target=Path.of(args[1]);
        String owner=args[2], method=args[3], site=args[4];
        if (!site.equals(PositionedPass.split(old,target,owner,method))) throw new AssertionError(site);
        var renderer=PositionedPass.api(target,owner);
        // Match by owner and ABI, not a familiar renderer or method name.
        var seven=PositionedPass.unique(renderer,method,PositionedPass.SEVEN);
        var before=PositionedPass.renderer(renderer,method,true,true);
        seven.name="customPositionedOverlay";
        if (!before.equals(PositionedPass.renderer(renderer,seven.name,true,true))) throw new AssertionError();
        var body=code(seven);
        var pos=(VarInsnNode)body[body.length-3];
        pos.var=6;
        reject(()->PositionedPass.renderer(renderer,seven.name,true,true),"discarded positioner");
        pos.var=7;
        var converter=(MethodInsnNode)body[3];
        String name=converter.name, desc=converter.desc;
        converter.name=method;
        converter.desc=PositionedPass.SIX;
        reject(()->PositionedPass.renderer(renderer,seven.name,true,true),"delegated overload");
        converter.name=name;
        converter.desc=desc;
        seven.instructions.insert(body[1],new MethodInsnNode(Opcodes.INVOKESTATIC,"java/util/List","copyOf",
                "(Ljava/util/Collection;)Ljava/util/List;",true));
        reject(()->PositionedPass.renderer(renderer,seven.name,true,true),"copied input");
        var six=PositionedPass.unique(renderer,method,PositionedPass.SIX);
        var ordinary=code(six);
        ((FieldInsnNode)ordinary[ordinary.length-3]).name="otherPosition";
        reject(()->PositionedPass.renderer(renderer,method,true,false),"different default");

        var dispatch=PositionedPass.api(target,site.substring(0,site.indexOf('#')));
        String signature=site.substring(site.indexOf('#')+1,site.indexOf(" via "));
        var entry=dispatch.methods.stream().filter(m->(m.name+m.desc).equals(signature)).findFirst().orElseThrow();
        String contract=renderer.interfaces.getFirst();
        var branch=code(entry);
        var jump=(JumpInsnNode)branch[1];
        var original=jump.label;
        jump.label=((JumpInsnNode)branch[11]).label;
        reject(()->PositionedPass.dispatch(dispatch,entry,contract,method),"skipped positioned path");
        jump.label=original;
        var field=(FieldInsnNode)branch[15];
        String first=field.name;
        field.name="differentInput";
        reject(()->PositionedPass.dispatch(dispatch,entry,contract,method),"different list");
        field.name=first;
        entry.instructions.insertBefore(branch[11],new InsnNode(Opcodes.NOP));
        reject(()->PositionedPass.dispatch(dispatch,entry,contract,method),"unexpected fallthrough code");
        System.out.println("positioned-controls-ok");
    }
}

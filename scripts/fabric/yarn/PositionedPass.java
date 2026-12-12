import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.jar.JarFile;

import com.sun.source.tree.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * A client add-on can split one draw into two independent overloads when
 * positioners become configurable. A bare HEAD selector's refmap may still
 * select just ONE overload. Preserve a proven in-place marker conversion
 * immediately before BOTH consumers. Never duplicate arbitrary callbacks.
 */
final class PositionedPass {
    private PositionedPass() {}
    record Proof(String path,long line,String owner,String method,String dispatch,String original,String additional) {}
    static final String RULE="yarn.tooltip-positioner-split";
    static final String GUI="net.minecraft.client.gui.DrawContext";
    static final String FONT="net.minecraft.client.font.TextRenderer";
    static final String POSITION="net.minecraft.client.gui.tooltip.TooltipPositioner";
    static final String DEFAULT="net.minecraft.client.gui.tooltip.HoveredTooltipPositioner";
    static final String TEXT="net.minecraft.text.StringVisitable";
    static final String EITHER="com.mojang.datafixers.util.Either";
    static final String LIST="java.util.List";
    static final String LEGACY="("+GUI+","+LIST+",int,int,"+FONT+","+YarnContract.STACK+",";
    static final String ARGS=LEGACY+YarnPass.CALLBACK+")";
    static final String EXTRA=LEGACY+POSITION+","+YarnPass.CALLBACK+")";
    static final String TEMP="modPorterPositioner";
    static final String PREFIX="modporter$positioned$";
    static String obj(String name) { return "L"+name.replace('.','/')+";"; }
    static final String HEAD="("+obj(GUI)+obj(LIST)+"II"+obj(FONT)+obj(YarnContract.STACK);
    static final String SIX=HEAD+")V";
    static final String SEVEN=HEAD+obj(POSITION)+")V";
    static final String DRAW="("+obj(FONT)+obj(LIST)+"II"+obj(POSITION)+")V";
    static final String STREAM="Ljava/util/stream/Stream;";
    static final String FN="Ljava/util/function/Function;";
    static final String PAIR="("+obj(LIST)+obj(FONT)+")"+obj(LIST);
    static final String SAM="(Ljava/lang/Object;)Ljava/lang/Object;";
    static final String META="(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;"
            +"Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;"
            +"Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;";

    static final class Unsupported extends RuntimeException {
        private static final long serialVersionUID=1L;
        Unsupported(String reason) { super("positioned tooltip: "+reason); }
    }
    static void need(boolean ok,String reason) { if (!ok) throw new Unsupported(reason); }

    // Match entire straight-line bodies, including all consumers. A lookup
    // by name, or checking for drawTooltip somewhere, cannot rule out double
    // calls, a copied List, or a discarded positioner.
    static final class Code {
        final List<AbstractInsnNode> code;
        int i;
        Code(MethodNode method,int access) {
            need(method.access==access && method.tryCatchBlocks.isEmpty()
                    && method.exceptions.isEmpty(),"unexpected access, catch or throws");
            code=Arrays.stream(method.instructions.toArray()).filter(x->x.getOpcode()>=0).toList();
        }
        AbstractInsnNode next(int op) {
            need(i<code.size() && code.get(i).getOpcode()==op,"unexpected instruction at "+i);
            return code.get(i++);
        }
        void at(int op,int n) { need(next(op) instanceof VarInsnNode v && v.var==n,"wrong local"); }
        void load(int n) { at(ALOAD,n); }
        MethodInsnNode call(int op,String owner,String name,String desc) {
            var insn=next(op);
            need(insn instanceof MethodInsnNode m && m.owner.equals(owner.replace('.','/'))
                    && (name==null || m.name.equals(name)) && m.desc.equals(desc)
                    && m.itf==(op==INVOKEINTERFACE || owner.equals(YarnContract.COMPONENT)
                            || owner.equals("java/util/stream/Stream")),"unexpected invocation");
            return (MethodInsnNode)insn;
        }
        void end() { need(i==code.size(),"extra instructions"); }
        Handle lambda(String args,String result,String shape) {
            var d=next(INVOKEDYNAMIC);
            boolean supplier=result.equals("Ljava/util/function/Supplier;");
            need(d instanceof InvokeDynamicInsnNode x && x.name.equals(supplier?"get":"apply")
                    && x.desc.equals("("+args+")"+result)
                    && x.bsm.equals(new Handle(H_INVOKESTATIC,"java/lang/invoke/LambdaMetafactory",
                           "metafactory",META,false)) && x.bsmArgs.length==3
                    && Type.getMethodType(supplier?"()Ljava/lang/Object;":SAM).equals(x.bsmArgs[0])
                    && x.bsmArgs[1] instanceof Handle && Type.getMethodType(shape).equals(x.bsmArgs[2]),
                    "unexpected lambda");
            return (Handle)((InvokeDynamicInsnNode)d).bsmArgs[1];
        }
    }

    static MethodNode unique(ClassNode owner,String name,String desc) {
        var hits=owner.methods.stream().filter(m->m.name.equals(name) && m.desc.equals(desc)).toList();
        need(hits.size()==1,"missing or duplicate method");
        return hits.getFirst();
    }

    static Code local(ClassNode owner,Handle h,String desc,boolean statik) {
        need(h.getOwner().equals(owner.name) && h.getDesc().equals(desc) && !h.isInterface()
                && h.getTag()==(statik?H_INVOKESTATIC:H_INVOKEVIRTUAL),"unexpected conversion lambda");
        return new Code(unique(owner,h.getName(),desc),ACC_PRIVATE|ACC_SYNTHETIC|(statik?ACC_STATIC:0));
    }

    static String generic(boolean modern) {
        return "Ljava/util/List<Lcom/mojang/datafixers/util/Either<"+obj(TEXT)
                +obj(modern?YarnContract.TARGET_DATA:YarnContract.DATA)+">;>;";
    }

    static int decode(ClassNode owner,Handle mapping,boolean modern) {
        String data=obj(modern?YarnContract.TARGET_DATA:YarnContract.DATA);
        String component=obj(YarnContract.COMPONENT), ordered=obj("net.minecraft.text.OrderedText");
        Code fn=local(owner,mapping,"("+obj(FONT)+obj(EITHER)+")"+STREAM,false);
        fn.load(2);
        fn.load(1);
        var left=fn.lambda(obj(FONT),FN,"("+obj(TEXT)+")"+STREAM);
        fn.load(0);
        var right=fn.lambda(obj(owner.name),FN,"("+data+")"+STREAM);
        fn.call(INVOKEVIRTUAL,EITHER,"map","("+FN+FN+")Ljava/lang/Object;");
        need(fn.next(CHECKCAST) instanceof TypeInsnNode c && c.desc.equals("java/util/stream/Stream"),"cast");
        fn.next(ARETURN); fn.end();

        Code lines=local(owner,left,"("+obj(FONT)+obj(TEXT)+")"+STREAM,true);
        lines.load(0); lines.load(1);
        var wrap=lines.next(SIPUSH);
        need(wrap instanceof IntInsnNode width && width.operand>0,"ambiguous wrapping");
        lines.call(INVOKEVIRTUAL,FONT,"wrapLines","("+obj(TEXT)+"I)"+obj(LIST));
        lines.call(INVOKEINTERFACE,LIST,"stream","()"+STREAM);
        need(lines.lambda("",FN,"("+ordered+")"+component).equals(new Handle(H_INVOKESTATIC,
                YarnContract.COMPONENT.replace('.','/'),"of","("+ordered+")"+component,true)),
                "different ordered-text conversion");
        lines.call(INVOKEINTERFACE,"java/util/stream/Stream","map","("+FN+")"+STREAM);
        lines.next(ARETURN); lines.end();

        Code marker=local(owner,right,"("+data+")"+STREAM,false);
        marker.load(0); marker.load(1);
        var factory=marker.call(INVOKEVIRTUAL,owner.name,null,"("+data+")"+component);
        marker.call(INVOKESTATIC,"java/util/stream/Stream","of","(Ljava/lang/Object;)"+STREAM);
        marker.next(ARETURN); marker.end();

        Code unwrap=new Code(unique(owner,factory.name,factory.desc),ACC_PRIVATE);
        unwrap.load(1);
        String impl=YarnContract.COMPONENT.replace('.','/');
        need(unwrap.next(INSTANCEOF) instanceof TypeInsnNode n && n.desc.equals(impl),"marker test");
        var branch=unwrap.next(IFEQ);
        unwrap.load(1);
        need(unwrap.next(CHECKCAST) instanceof TypeInsnNode n && n.desc.equals(impl),"marker type");
        unwrap.at(ASTORE,2); unwrap.load(2); unwrap.next(ARETURN);
        AbstractInsnNode other=destination(branch);
        unwrap.load(1);
        need(other==unwrap.code.get(unwrap.i-1),"marker identity");
        unwrap.call(INVOKESTATIC,YarnContract.COMPONENT,"of","("+data+")"+component);
        unwrap.next(ARETURN); unwrap.end();
        return ((IntInsnNode)wrap).operand;
    }

    static int convert(ClassNode owner,Code c,boolean modern) {
        c.load(modern?1:2); c.call(INVOKEINTERFACE,LIST,"stream","()"+STREAM);
        c.load(0); c.load(modern?2:5);
        Handle mapping=c.lambda(obj(owner.name)+obj(FONT),FN,"("+obj(EITHER)+")"+STREAM);
        c.call(INVOKEINTERFACE,"java/util/stream/Stream","flatMap","("+FN+")"+STREAM);
        String supplier="Ljava/util/function/Supplier;",collector="Ljava/util/stream/Collector;";
        need(c.lambda("",supplier,"()Ljava/util/ArrayList;").equals(
                new Handle(H_NEWINVOKESPECIAL,"java/util/ArrayList","<init>","()V",false)),"collector factory");
        c.call(INVOKESTATIC,"java/util/stream/Collectors","toCollection","("+supplier+")"+collector);
        c.call(INVOKEINTERFACE,"java/util/stream/Stream","collect","("+collector+")Ljava/lang/Object;");
        need(c.next(CHECKCAST) instanceof TypeInsnNode cast && cast.desc.equals("java/util/List"),"result cast");
        return decode(owner,mapping,modern);
    }

    record Renderer(String helper,int width) {}
    static Renderer renderer(ClassNode owner,String method,boolean modern,boolean positioned) {
        String desc=positioned?SEVEN:SIX;
        var entry=unique(owner,method,desc);
        need(desc.replace(obj(LIST),generic(modern)).equals(entry.signature),"wrong element types");
        Code c=new Code(entry,ACC_PUBLIC);
        String helper="";
        int width;
        if (modern) {
            c.load(0); c.load(2); c.load(5);
            var target=c.call(INVOKEVIRTUAL,owner.name,null,PAIR);
            helper=target.name;
            var internal=unique(owner,helper,PAIR);
            need(("("+generic(true)+obj(FONT)+")Ljava/util/List<"+obj(YarnContract.COMPONENT)+">;")
                    .equals(internal.signature),"converter generic type changed");
            Code transform=new Code(internal,ACC_PRIVATE);
            width=convert(owner,transform,true);
            transform.at(ASTORE,3); transform.load(3); transform.next(ARETURN); transform.end();
        } else width=convert(owner,c,false);
        int result=positioned?8:7;
        c.at(ASTORE,result);
        c.load(1); c.load(5); c.load(result);
        c.at(ILOAD,3); c.at(ILOAD,4);
        if (positioned) c.load(7);
        else need(c.next(GETSTATIC) instanceof FieldInsnNode f && f.owner.equals(DEFAULT.replace('.','/'))
                && f.name.equals("INSTANCE") && f.desc.equals(obj(POSITION)),"default positioner changed");
        c.call(INVOKEVIRTUAL,GUI,"drawTooltip",DRAW);
        c.next(RETURN); c.end();
        return new Renderer(helper,width);
    }

    static ClassNode api(Path file,String name) throws IOException {
        try (var jar=new JarFile(file.toFile())) {
            need(jar.getJarEntry(name.replace('.','/')+".class")!=null,"owner absent from reviewed API");
            var owner=YarnContract.owner(jar,name,null);
            need(owner.superName.equals("java/lang/Object") && (owner.access&ACC_INTERFACE)==0,
                    "inherited or interface owner");
            return owner;
        }
    }


    // Both paths must pass the same mutable field and be mutually exclusive.
    // Inspect the reviewed API jar only. Names of the renderer, interface,
    // dispatch helper, list field and callback all come from actual bindings.
    static String dispatchSites(Path file, ClassNode owner, String method) throws IOException {
        need(owner.interfaces.size()==1 && owner.interfaces.getFirst().matches("[A-Za-z0-9_$/]+"),"ambiguous renderer interface");
        String iface=owner.interfaces.getFirst();
        String descriptor="("+obj(iface)+obj(GUI)+"II"+obj(FONT)+obj(YarnContract.STACK)+obj(POSITION)+")V";
        String result=null;
        try (var jar=new JarFile(file.toFile())) {
            var type=YarnContract.owner(jar,iface.replace('/','.'),null);
            need((type.access&ACC_INTERFACE)!=0 && type.interfaces.isEmpty(),"indirect renderer contract");
            for (String d:List.of(SIX,SEVEN)) {
                var decl=unique(type,method,d);
                need(decl.access==(ACC_PUBLIC|ACC_ABSTRACT) && d.replace(obj(LIST),generic(true))
                        .equals(decl.signature),"unmatched interface");
            }
            var entries=jar.entries();
            while (entries.hasMoreElements()) {
                var entry=entries.nextElement();
                if (!entry.getName().endsWith(".class") || entry.getName().startsWith("net/minecraft/")) continue;
                need(!entry.getName().startsWith("META-INF/versions/") && entry.getSize()<=4_000_000,
                        "unreviewed class variant");
                byte[] bytes;
                try (var input=jar.getInputStream(entry)) { bytes=input.readNBytes(4_000_001); }
                need(bytes.length<=4_000_000,"oversized API class");
                // Exact ASCII names only. This is a prefilter, not the proof.
                String constants=new String(bytes,java.nio.charset.StandardCharsets.ISO_8859_1);
                if (!constants.contains(method) || (!constants.contains(iface) && !constants.contains(owner.name))) {
                    continue;
                }
                ClassNode caller=new ClassNode();
                new org.objectweb.asm.ClassReader(bytes).accept(caller,
                        org.objectweb.asm.ClassReader.SKIP_FRAMES|org.objectweb.asm.ClassReader.SKIP_DEBUG);
                for (var m:caller.methods) {
                    var hit=Arrays.stream(m.instructions.toArray())
                            .filter(x->x instanceof MethodInsnNode call && (call.owner.equals(iface)
                                    || call.owner.equals(owner.name)) && call.name.equals(method)
                                    && (call.desc.equals(SIX) || call.desc.equals(SEVEN))).count();
                    if (hit==0) continue;
                    need(hit==2 && result==null && m.desc.equals(descriptor),"unexpected renderer caller");
                    String field=dispatch(caller,m,iface,method);
                    result=caller.name.replace('/','.')+"#"+m.name+m.desc+" via "+field;
                }
            }
        }
        need(result!=null,"missing shared caller");
        return result;
    }

    static AbstractInsnNode destination(AbstractInsnNode jump) {
        need(jump instanceof JumpInsnNode,"branch");
        AbstractInsnNode dest=((JumpInsnNode)jump).label;
        while (dest!=null && dest.getOpcode()<0) dest=dest.getNext();
        return dest;
    }

    static String drawBranch(Code c,String owner,String iface,String method,boolean positioned) {
        c.load(1); c.load(2); c.load(0);
        var value=c.next(GETFIELD);
        need(value instanceof FieldInsnNode f && f.owner.equals(owner)
                && f.desc.equals(obj(LIST)),"not the same list");
        c.at(ILOAD,3); c.at(ILOAD,4); c.load(5); c.load(6);
        if (positioned) c.load(7);
        c.call(INVOKEINTERFACE,iface,method,positioned?SEVEN:SIX);
        return ((FieldInsnNode)value).name;
    }

    static String dispatch(ClassNode owner,MethodNode m,String iface,String name) {
        Code c=new Code(m,ACC_PRIVATE);
        c.load(7);
        var useExplicit=destination(c.next(IFNONNULL));
        String field=drawBranch(c,owner.name,iface,name,false);
        var done=destination(c.next(GOTO));
        int start=c.i;
        String second=drawBranch(c,owner.name,iface,name,true);
        need(c.code.get(start)==useExplicit && field.equals(second)
                && c.next(RETURN)==done,"overlapping or divergent branches");
        c.end();
        need(owner.fields.stream().filter(f->f.name.equals(field) && f.desc.equals(obj(LIST))
                && generic(true).equals(f.signature) && f.access==(ACC_PRIVATE|ACC_FINAL)).count()==1,
                "unproven mutable field");
        need(owner.methods.stream().filter(x->x.name.equals("<init>")).count()==1,"alternate constructor");
        var init=new Code(unique(owner,"<init>","()V"),ACC_PUBLIC);
        init.load(0); init.call(INVOKESPECIAL,"java/lang/Object","<init>","()V");
        init.load(0);
        need(init.next(NEW) instanceof TypeInsnNode n && n.desc.equals("java/util/ArrayList"), "not ArrayList");
        init.next(DUP);
        init.call(INVOKESPECIAL,"java/util/ArrayList","<init>","()V");
        need(init.next(PUTFIELD) instanceof FieldInsnNode f && f.owner.equals(owner.name)
                && f.name.equals(field) && f.desc.equals(obj(LIST)),"not the input field");
        long assignments=owner.methods.stream().flatMap(x->Arrays.stream(x.instructions.toArray()))
                .filter(x->x instanceof FieldInsnNode y && y.getOpcode()==PUTFIELD && y.owner.equals(owner.name)
                        && y.name.equals(field) && y.desc.equals(obj(LIST))).count();
        need(assignments==1 && init.code.stream().noneMatch(i->i instanceof JumpInsnNode
                || i instanceof TableSwitchInsnNode || i instanceof LookupSwitchInsnNode),"list reassignment");
        return field;
    }

    static String split(Path before,Path after,String owner,String method) throws IOException {
        var old=api(before,owner);
        var next=api(after,owner);
        need(old.interfaces.equals(next.interfaces),"renderer contracts changed");
        var oldNames=old.methods.stream().filter(m->m.name.equals(method)).map(m->m.desc).toList();
        var newNames=next.methods.stream().filter(m->m.name.equals(method)).map(m->m.desc).toList();
        if (oldNames.equals(List.of(SIX)) && oldNames.equals(newNames)) return null;
        need(oldNames.equals(List.of(SIX)) && newNames.size()==2
                && newNames.containsAll(List.of(SIX,SEVEN)),"not single-to-pair overloads");
        var original=renderer(old,method,false,false);
        var converter=renderer(next,method,true,false);
        need(original.width()==converter.width(),"text wrapping changed");
        need(converter.equals(renderer(next,method,true,true)),"distinct conversion paths");
        return dispatchSites(after,next,method);
    }

    // Match an indexed in-place Either.left(marker) -> Either.right(data)
    // substitution. All nodes, local references and called members are
    // attributed. No user callback, extra write, event or implicit side effect
    // may be fanned out to the new entrypoint.
    static final class Body {
        final YarnPass.Visit visit;
        Body(YarnPass.Visit v) { visit=v; }

        <T> T as(Object value,Class<T> kind) {
            need(kind.isInstance(value),"expected "+kind.getSimpleName());
            return kind.cast(value);
        }
        Element ref(Tree t) {
            Element e=visit.resolved(t);
            need(e!=null,"unresolved symbol");
            return e;
        }
        void same(Tree t,Element want) {
            need(t instanceof IdentifierTree && ref(t).equals(want),"different local");
        }
        MethodInvocationTree call(Tree expr,String owner,String method,String params,Element receiver) {
            var inv=as(expr,MethodInvocationTree.class);
            var sel=as(inv.getMethodSelect(),MemberSelectTree.class);
            var m=as(ref(sel),ExecutableElement.class);
            need(visit.key(m).equals(owner+"#"+method+params) && inv.getTypeArguments().isEmpty(),"unexpected "+method);
            if (receiver!=null) same(sel.getExpression(),receiver);
            else need(visit.name(ref(sel.getExpression())).equals(owner)
                    && m.getModifiers().contains(Modifier.STATIC),"not the static factory");
            return inv;
        }
        List<? extends StatementTree> statements(Tree block,int count) {
            var rows=as(block,BlockTree.class).getStatements();
            need(rows.size()==count,"extra callback statements");
            return rows;
        }
        ExpressionTree test(IfTree branch) {
            need(branch.getElseStatement()==null,"extra branch");
            return as(branch.getCondition(),ParenthesizedTree.class).getExpression();
        }
        void verify(MethodTree method,ExecutableElement m,boolean modern) {
            var rows=statements(method.getBody(),1);
            var loop=as(rows.getFirst(),ForLoopTree.class);
            need(loop.getInitializer().size()==1 && loop.getUpdate().size()==1,"loop shape");
            var decl=as(loop.getInitializer().getFirst(),VariableTree.class);
            Element index=ref(decl), list=m.getParameters().get(1);
            need(index.asType().getKind()==TypeKind.INT && decl.getInitializer() instanceof LiteralTree l
                    && Integer.valueOf(0).equals(l.getValue()),"index origin");
            var cond=as(loop.getCondition(),BinaryTree.class);
            need(cond.getKind()==Tree.Kind.LESS_THAN,"index bound");
            same(cond.getLeftOperand(),index);
            call(cond.getRightOperand(),LIST,"size","()",list);
            var update=as(loop.getUpdate().getFirst().getExpression(),UnaryTree.class);
            need(update.getKind()==Tree.Kind.POSTFIX_INCREMENT || update.getKind()==Tree.Kind.PREFIX_INCREMENT,
                    "loop stride");
            same(update.getExpression(),index);
            var inner=statements(loop.getStatement(),5);
            var element=as(inner.get(0),VariableTree.class);
            same(call(element.getInitializer(),LIST,"get","(int)",list).getArguments().getFirst(),index);
            var optional=as(inner.get(1),VariableTree.class);
            call(optional.getInitializer(),EITHER,"left","()",ref(element));
            var skip=as(inner.get(2),IfTree.class);
            call(test(skip),"java.util.Optional","isEmpty","()",ref(optional));
            need(skip.getThenStatement() instanceof ContinueTree ct && ct.getLabel()==null,"missing skip");
            var text=as(inner.get(3),VariableTree.class);
            call(text.getInitializer(),"java.util.Optional","get","()",ref(optional));
            var guard=as(inner.get(4),IfTree.class);
            var check=as(test(guard),InstanceOfTree.class);
            need(check.getPattern()==null,"unexpected pattern");
            same(check.getExpression(),ref(text));
            var marker=as(ref(check.getType()),TypeElement.class);
            var body=statements(guard.getThenStatement(),2);
            var payload=as(body.get(0),VariableTree.class);
            var access=as(payload.getInitializer(),MemberSelectTree.class);
            var cast=as(as(access.getExpression(),ParenthesizedTree.class).getExpression(),TypeCastTree.class);
            same(cast.getExpression(),ref(text));
            var field=as(ref(access),VariableElement.class);
            need(ref(cast.getType()).equals(marker) && field.getKind()==ElementKind.FIELD
                    && field.getEnclosingElement().equals(marker) && !field.getModifiers().contains(Modifier.STATIC),
                    "indirect marker");
            for (String target:List.of(modern?YarnContract.TARGET_DATA:YarnContract.DATA,YarnContract.COMPONENT)) {
                var symbol=visit.task.getElements().getTypeElement(target);
                need(symbol!=null && visit.task.getTypes().isSubtype(field.asType(),symbol.asType()),"indirect conversion");
            }
            var write=as(body.get(1),ExpressionStatementTree.class);
            var args=call(write.getExpression(),LIST,"set","(int,java.lang.Object)",list).getArguments();
            same(args.getFirst(),index);
            var factory=call(args.getLast(),EITHER,"right","(java.lang.Object)",null);
            same(factory.getArguments().getFirst(),ref(payload));
        }
    }

    static void verifyHandler(YarnPass.Visit v, MethodTree t, ExecutableElement method,
                              AnnotationTree inject, boolean modern, boolean extra) {
        var map=YarnPass.Visit.values(inject);
        need(method.getModifiers().equals(Set.of(Modifier.PRIVATE))
                && v.args(method).equals(extra?EXTRA:ARGS)
                && t.getModifiers().getAnnotations().size()==1 && v.at(map).equals("HEAD")
                && map.keySet().equals(Set.of("at","method","require"))
                && map.get("require") instanceof LiteralTree zero && Integer.valueOf(0).equals(zero.getValue()),
                "not a standalone optional HEAD hook");
        var data=modern?YarnContract.TARGET_DATA:YarnContract.DATA;
        need(method.getParameters().get(1).asType().toString().equals(
                LIST+"<"+EITHER+"<"+TEXT+","+data+">>"),"not the original mutable element type");
        for (var p:t.getParameters()) {
            need(p.getModifiers().getAnnotations().isEmpty() && p.getModifiers().getFlags().isEmpty(),
                    "decorated parameter");
        }
        var owner=asClass(method);
        need(owner.getAnnotationMirrors().size()==1,"additional Mixin policy");
        var members=owner.getEnclosedElements().stream().filter(e->e.getKind()!=ElementKind.CONSTRUCTOR).toList();
        need(members.size()==(modern?2:1) && owner.getNestingKind()==NestingKind.TOP_LEVEL
                && v.name(owner).matches("[a-zA-Z_$0-9.]+")
                && owner.getSuperclass().toString().equals("java.lang.Object") && owner.getInterfaces().isEmpty(),
                "unproven helper, other handler or inheritance");
        new Body(v).verify(t,method,modern);
    }

    static TypeElement asClass(ExecutableElement method) {
        need(method.getEnclosingElement() instanceof TypeElement,"no owner");
        return (TypeElement)method.getEnclosingElement();
    }

    static void apply(YarnPass.Source v, MethodTree t, ExecutableElement m, AnnotationTree a,
                      String owner, String name, boolean exact) {
        if (!v.args(m).equals(ARGS) || owner.startsWith("net.minecraft.")) return;
        try {
            need(!owner.isEmpty() && exact && name.matches("[A-Za-z_$][A-Za-z_$0-9]*"),
                    "need a bare selector and a resolved, single target");
            need(owner.matches("[A-Za-z0-9_$.]+"),"need a plain external owner");
            need(v.scope.client().contains("?"+v.name(m.getEnclosingElement())),
                    "need a single optional client config");
            var target=v.task.getElements().getTypeElement(owner);
            need(target!=null && v.trees.getPath(target)==null,"source shadows renderer");
            String caller=split(v.scope.before(),v.scope.after(),owner,name);
            if (caller==null) return;
            verifyHandler(v,t,m,a,false,false);
            var selector=YarnPass.Visit.values(a).get("method");
            var last=t.getParameters().getLast();
            String hook=m.getSimpleName().toString();
            String raw=v.raw(t);
            int nameAt=raw.indexOf(" "+hook+"(")+1;
            int offset=v.start(t);
            int parameter=v.start(last)-offset;
            int start=v.start(selector)-offset, end=v.end(selector)-offset;
            need(v.start(a)==offset && start<end && end<nameAt && nameAt<parameter
                    && raw.lastIndexOf(" "+hook+"(")+1==nameAt && !v.text.contains(PREFIX)
                    && !v.text.contains(TEMP) && !raw.contains(YarnContract.DATA)
                    && !raw.contains("//") && !raw.contains("/*")
                    && raw.substring(0,nameAt).endsWith("void "),"unsupported header or name collision");
            String first=name+SIX, second=name+SEVEN;
            String clone=raw.substring(0,start)+"\""+second+"\""+raw.substring(end,nameAt)
                    +PREFIX+raw.substring(nameAt,parameter)+POSITION+" "+TEMP+", "+raw.substring(parameter);
            String line=v.text.contains("\r\n")?"\r\n":"\n";
            String indent=v.text.substring(v.text.lastIndexOf('\n',offset-1)+1,offset);
            need(indent.matches("[\\t ]*"),"non-standalone method");
            v.report.positioners().add(new Proof(v.path,v.line(offset),owner,name,caller,hook,PREFIX+hook));
            v.edit(v.start(selector),v.end(selector),"\""+first+"\"",RULE+".default",
                    owner+"#"+first+"@HEAD"+ARGS+":false",t);
            v.edit(v.end(t),v.end(t),line+line+indent+clone,RULE+".explicit",
                    owner+"#"+second+"@HEAD"+EXTRA+":false",t);
        } catch (Unsupported problem) {
            v.hold(t,problem.getMessage());
        } catch (IOException problem) {
            throw new java.io.UncheckedIOException(problem);
        }
    }
}

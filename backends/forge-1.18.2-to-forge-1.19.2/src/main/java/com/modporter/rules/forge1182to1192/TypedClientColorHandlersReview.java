package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** Read-only historical color listener scope. A finding alone never enables a rewrite. */
final class TypedClientColorHandlersReview {
    private static final String OLD="net.minecraftforge.client.event.ColorHandlerEvent";
    private static final String NEW="net.minecraftforge.client.event.RegisterColorHandlersEvent";
    private static final String ITEM_COLORS="net.minecraft.client.color.item.ItemColors";
    private static final String BLOCK_COLORS="net.minecraft.client.color.block.BlockColors";
    private static final String ITEM="net.minecraft.world.item.Item",ITEMS="net.minecraft.world.item.Items";
    private static final String BLOCK="net.minecraft.world.level.block.Block",BLOCKS="net.minecraft.world.level.block.Blocks";
    private static final String SUBSCRIBE="net.minecraftforge.eventbus.api.SubscribeEvent";
    private static final String SUBSCRIBER="net.minecraftforge.fml.common.Mod.EventBusSubscriber";

    enum State { COMMITTED_STOCK_OPERANDS_ONLY, HOLD_OPEN_OPERANDS }
    enum Side { HISTORICAL, PROJECTED_TARGET }
    record Finding(String path,long line,State state,String reason,String sourceSha,
                   long start,long end,String originalEventType,String targetEventType,int registrations) {}
    private static final class Hold extends IllegalArgumentException {Hold(String message){super(message);}}

    static List<Finding> inspect(List<HistoricJavaAttribution.Unit> units,Side side) {
        var owner=side==Side.HISTORICAL?OLD:NEW;
        var findings=new ArrayList<Finding>();
        var bodies=new ArrayList<Body>();
        var calls=new HashSet<ExecutableElement>();
        for(var u:units) new TreePathScanner<Void,Void>() {
            @Override public Void visitMethod(MethodTree m,Void ignored){
                var p=getCurrentPath();var s=u.trees().getElement(p);
                if(!(s instanceof ExecutableElement x))return super.visitMethod(m,ignored);
                for(int i=0;i<x.getParameters().size();i++){
                    var a=x.getParameters().get(i);
                    String suffix=binaryType(u,a.asType(),owner+".Item")?"Item":binaryType(u,a.asType(),owner+".Block")?"Block":null;
                    if(suffix!=null)bodies.add(new Body(u,m,p,x,a,suffix,i,owner));
                }
                return super.visitMethod(m,ignored);
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree call,Void ignored){
                var e=u.trees().getElement(new TreePath(getCurrentPath(),call.getMethodSelect()));
                if(e instanceof ExecutableElement x)calls.add(x);
                return super.visitMethodInvocation(call,ignored);
            }
            @Override public Void visitMemberReference(MemberReferenceTree ref,Void ignored){
                var e=u.trees().getElement(getCurrentPath());
                if(e instanceof ExecutableElement x)calls.add(x);
                return super.visitMemberReference(ref,ignored);
            }
        }.scan(u.tree(),null);
        for(var b:bodies){
            var at=b.syntax.getParameters().get(b.parameterIndex).getType();
            var begin=b.unit.trees().getSourcePositions().getStartPosition(b.unit.tree(),at);
            var end=b.unit.trees().getSourcePositions().getEndPosition(b.unit.tree(),at);
            var line=b.unit.tree().getLineMap().getLineNumber(begin);
            var raw=begin>=0&&end>=begin&&end<=b.unit.source().length()?b.unit.source().substring((int)begin,(int)end):"";
            var state=State.COMMITTED_STOCK_OPERANDS_ONLY;
            var reason="Only direct vanilla registry operands observed";
            int found=0;
            try {
                require(!raw.isEmpty()&&!raw.contains("/*")&&!raw.contains("//"),"event type's exact source span is not replayable");
                require(!calls.contains(b.executable),"manual or indirect call to nominal client listener");
                found=prove(b);
            } catch(Hold h) {
                state=State.HOLD_OPEN_OPERANDS;
                reason=h.getMessage();
            }
            findings.add(new Finding(b.unit.relativePath(),line,state,reason,b.unit.sourceSha(),begin,end,raw,NEW+"."+b.kind,found));
        }
        return List.copyOf(findings);
    }

    private record Body(HistoricJavaAttribution.Unit unit,MethodTree syntax,TreePath path,
                        ExecutableElement executable,VariableElement event,String kind,int parameterIndex,String nativeEventOwner) {}
    private static int prove(Body b){
        var u=b.unit;
        var x=b.executable;
        require(x.getParameters().size()==1 && !x.isVarArgs() && x.getReturnType().getKind()==TypeKind.VOID &&
            x.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC)) &&
            !x.getModifiers().contains(Modifier.SYNCHRONIZED)&&annotation(u,x,SUBSCRIBE)!=null,"not a plain native event listener");
        var a=annotation(u,x.getEnclosingElement(),SUBSCRIBER);
        require(a!=null,"no attributed auto subscriber");
        var bus=value(u,a,"bus");
        var side=value(u,a,"value");
        require(enumValue(u,bus,SUBSCRIBER+".Bus","MOD")&&side instanceof List<?> l&&l.size()==1&&
            l.get(0) instanceof AnnotationValue s&&enumValue(u,s.getValue(),"net.minecraftforge.api.distmarker.Dist","CLIENT"),
            "not a native MOD client-side subscriber");
        var statement=b.syntax.getBody();
        require(statement!=null,"no historical code to analyze");
        var root=new TreePath(b.path,statement);
        var handlers=new HashMap<Element,String>();
        // Record only exact local initializers from the known event getters, not lexical names or parameters.
        new TreePathScanner<Void,Void>() {
            @Override public Void visitVariable(VariableTree tree,Void ignored){
                if(tree.getInitializer() instanceof MethodInvocationTree m){
                    var path=getCurrentPath();
                    var get=getter(b,new TreePath(path,m),m);
                    if(get!=null){
                        var local=u.trees().getElement(path);
                        require(local!=null&&local.getKind()==ElementKind.LOCAL_VARIABLE&&binaryType(u,local.asType(),get),
                            "passed color handler exposes the native instance beyond its local scope");
                        handlers.put(local,get);
                    }
                }
                return super.visitVariable(tree,ignored);
            }
        }.scan(root,null);
        int[] count={0};
        new TreePathScanner<Void,Void>() {
            @Override public Void visitIdentifier(IdentifierTree tree,Void ignored){
                var path=getCurrentPath();
                var bound=u.trees().getElement(path);
                if(b.event.equals(bound)){
                    require(!nestedCallable(path),"old color handler event captured outside its native synchronous callback");
                    var parent=path.getParentPath();
                    var g=parent.getParentPath();
                    require(parent.getLeaf() instanceof MemberSelectTree select&&select.getExpression()==tree&&
                        g.getLeaf() instanceof MethodInvocationTree call&&call.getMethodSelect()==select&&getter(b,g,call)!=null,
                        "old nominal event escapes or is used as more than the exact getter receiver");
                }
                if(handlers.containsKey(bound)){
                    require(!nestedCallable(path),"native color handler captured outside its native synchronous callback");
                    var parent=path.getParentPath();
                    var g=parent.getParentPath();
                    require(parent.getLeaf() instanceof MemberSelectTree select&&select.getExpression()==tree&&
                        g.getLeaf() instanceof MethodInvocationTree call&&call.getMethodSelect()==select&&
                        verifyRegister(u,g,call,handlers.get(bound)),"native color handler escapes its registration expressions");
                }
                return super.visitIdentifier(tree,ignored);
            }
            private boolean nestedCallable(TreePath path){
                for(var p=path.getParentPath();p!=null && p.getLeaf()!=b.syntax;p=p.getParentPath())
                    if(p.getLeaf() instanceof LambdaExpressionTree || p.getLeaf() instanceof ClassTree)return true;
                return false;
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree call,Void ignored){
                var p=getCurrentPath();
                var result=getter(b,p,call);
                if(result!=null){
                    var parent=p.getParentPath();
                    boolean local=parent.getLeaf() instanceof VariableTree v&&v.getInitializer()==call&&
                        handlers.containsKey(u.trees().getElement(parent));
                    boolean direct=parent.getLeaf() instanceof MemberSelectTree select&&select.getExpression()==call&&
                        parent.getParentPath().getLeaf() instanceof MethodInvocationTree registration&&registration.getMethodSelect()==select&&
                        verifyRegister(u,parent.getParentPath(),registration,result);
                    require(local||direct,"unreviewed use of the stock passed color handler");
                }
                if(call.getMethodSelect() instanceof MemberSelectTree select){
                    var sp=new TreePath(p,select);
                    var receiver=new TreePath(sp,select.getExpression());
                    var local=handlers.get(u.trees().getElement(receiver));
                    if(local==null && receiver.getLeaf() instanceof MethodInvocationTree read)local=getter(b,receiver,read);
                    if(local!=null&&verifyRegister(u,p,call,local))count[0]++;
                }
                return super.visitMethodInvocation(call,ignored);
            }
        }.scan(root,null);
        require(count[0]>0,"no proved real color registration");
        return count[0];
    }

    private static String getter(Body b,TreePath p,MethodInvocationTree call){
        if(!(call.getMethodSelect() instanceof MemberSelectTree m)||!call.getArguments().isEmpty())return null;
        var u=b.unit;
        var s=new TreePath(p,m);var selected=u.trees().getElement(s);
        if(!(selected instanceof ExecutableElement ex)||!owns(u,ex,b.nativeEventOwner+"."+b.kind)||
            !b.event.equals(u.trees().getElement(new TreePath(s,m.getExpression()))))return null;
        if(m.getIdentifier().contentEquals("getItemColors")&&b.kind.equals("Item")&&binaryType(u,ex.getReturnType(),ITEM_COLORS))return ITEM_COLORS;
        if(m.getIdentifier().contentEquals("getBlockColors")&&binaryType(u,ex.getReturnType(),BLOCK_COLORS))return BLOCK_COLORS;
        return null;
    }

    private static boolean verifyRegister(HistoricJavaAttribution.Unit u,TreePath p,MethodInvocationTree call,String owner){
        var selected=u.trees().getElement(new TreePath(p,call.getMethodSelect()));
        if(!(selected instanceof ExecutableElement registration)||!owns(u,registration,owner)||
            !(call.getMethodSelect() instanceof MemberSelectTree select)||!select.getIdentifier().contentEquals("register"))return false;
        boolean items=owner.equals(ITEM_COLORS);
        var fn=items?"net.minecraft.client.color.item.ItemColor":"net.minecraft.client.color.block.BlockColor";
        var vararg=items?"net.minecraft.world.level.ItemLike":BLOCK;
        var params=registration.getParameters();
        require(registration.isVarArgs()&&!registration.getModifiers().contains(Modifier.STATIC)&&
            registration.getReturnType().getKind()==TypeKind.VOID&&params.size()==2&&
            binaryType(u,params.get(0).asType(),fn)&&params.get(1).asType() instanceof ArrayType array&&
            binaryType(u,array.getComponentType(),vararg),"unproved pinned color registration method signature");
        require(call.getArguments().size()>=2,"missing committed color operands");
        var registry=items?ITEMS:BLOCKS;
        var type=items?ITEM:BLOCK;
        for(var operand:call.getArguments().subList(1,call.getArguments().size())){
            require(operand instanceof MemberSelectTree,"unproved committed registry operand");
            var field=(MemberSelectTree)operand;
            var fpath=new TreePath(p,operand);
            var symbol=u.trees().getElement(fpath);
            var qualifier=u.trees().getElement(new TreePath(fpath,field.getExpression()));
            require(symbol instanceof VariableElement e && e.getKind()==ElementKind.FIELD&&owns(u,e,registry)&&
                e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))&&
                qualifier instanceof TypeElement q&&q.equals(e.getEnclosingElement())&&binaryType(u,e.asType(),type),
                "unproved committed registry operand or evaluated static qualifier");
        }
        return true;
    }
    private static boolean enumValue(HistoricJavaAttribution.Unit u,Object value,String owner,String name){
        return value instanceof VariableElement e&&e.getKind()==ElementKind.ENUM_CONSTANT&&e.getSimpleName().contentEquals(name)&&owns(u,e,owner);
    }
    private static Object value(HistoricJavaAttribution.Unit u,AnnotationMirror a,String name){
        return u.elements().getElementValuesWithDefaults(a).entrySet().stream().filter(e->e.getKey().getSimpleName().contentEquals(name))
            .map(e->e.getValue().getValue()).findFirst().orElse(null);
    }
    private static AnnotationMirror annotation(HistoricJavaAttribution.Unit u,Element e,String name){
        return e.getAnnotationMirrors().stream().filter(a->binaryType(u,a.getAnnotationType(),name)).findFirst().orElse(null);
    }
    private static boolean binaryType(HistoricJavaAttribution.Unit u,TypeMirror m,String name){
        return m instanceof DeclaredType d&&d.asElement() instanceof TypeElement e&&u.trees().getPath(e)==null&&e.getQualifiedName().contentEquals(name);
    }
    private static boolean owns(HistoricJavaAttribution.Unit u,Element e,String name){
        return e!=null&&e.getEnclosingElement() instanceof TypeElement t&&t.getQualifiedName().contentEquals(name)&&u.trees().getPath(t)==null;
    }
    private static void require(boolean ok,String why){if(!ok)throw new Hold(why);}
}
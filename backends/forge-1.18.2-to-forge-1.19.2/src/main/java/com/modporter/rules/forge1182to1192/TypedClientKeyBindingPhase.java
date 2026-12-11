package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** Old client-exact, phase-preserving call-site proof. Never moves the surrounding statement. */
final class TypedClientKeyBindingPhase {
    private static final String OLD="net.minecraftforge.client.ClientRegistry";
    private static final String BRIDGE="com.modporter.compat.forge1192.client.LegacyClientKeyBindings";
    private static final String KEY="net.minecraft.client.KeyMapping";
    private static final String CLIENT_SETUP="net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent";
    private static final String QUEUE="net.minecraftforge.fml.event.lifecycle.ParallelDispatchEvent";
    private static final String SUBSCRIBE="net.minecraftforge.eventbus.api.SubscribeEvent";
    private static final String SUBSCRIBER="net.minecraftforge.fml.common.Mod.EventBusSubscriber";
    private static final String SIDE="net.minecraftforge.api.distmarker.Dist";

    record Span(int start,int end,String before,String after) {}
    record FilePlan(String path,String sourceSha,List<Span> edits,List<Integer> originalInvocationStarts,List<String> queueWitnessPaths) {}
    private record Call(HistoricJavaAttribution.Unit unit,MethodInvocationTree tree,TreePath path,ExecutableElement method) {}

    static List<FilePlan> inspect(List<HistoricJavaAttribution.Unit> units) {
        var calls=new ArrayList<Call>();
        var references=new HashSet<ExecutableElement>();
        var selected=new ArrayList<Call>();
        for(var u:units) new TreePathScanner<Void,Void>() {
            @Override public Void visitMethodInvocation(MethodInvocationTree invoke,Void ignored){
                var p=getCurrentPath();
                var symbol=u.trees().getElement(new TreePath(p,invoke.getMethodSelect()));
                if(symbol instanceof ExecutableElement method){
                    var call=new Call(u,invoke,p,method);
                    calls.add(call);
                    if(owns(u,method,OLD)&&method.getSimpleName().contentEquals("registerKeyBinding")){
                        require(method.getModifiers().contains(Modifier.STATIC)&&method.getParameters().size()==1 &&
                            type(u,method.getParameters().get(0).asType(),KEY)&&method.getReturnType().getKind()==TypeKind.VOID,
                            "unexpected historical client key binding descriptor");
                        selected.add(call);
                    }
                }
                return super.visitMethodInvocation(invoke,ignored);
            }
            @Override public Void visitMemberReference(MemberReferenceTree ref,Void p){
                var symbol=u.trees().getElement(getCurrentPath());
                if(symbol instanceof ExecutableElement method){
                    require(!owns(u,method,OLD)||!method.getSimpleName().contentEquals("registerKeyBinding"),
                        "deferred historical key binding reference crosses unchecked lifecycle");
                    references.add(method);
                }
                return super.visitMemberReference(ref,p);
            }
        }.scan(u.tree(),null);

        var groups=new LinkedHashMap<HistoricJavaAttribution.Unit,List<Call>>();
        var witnesses=new IdentityHashMap<Call,String>();
        for(var call:selected){
            var owner=enclosingMethod(call.unit,call.path);
            require(owner!=null,"historical binding outside an attributed client method");
            if(!clientQueue(call)){
                require(owner.getModifiers().contains(Modifier.STATIC)&&owner.getParameters().isEmpty()&&
                    owner.getReturnType().getKind()==TypeKind.VOID&&!references.contains(owner),
                    "historical key binding helper lacks a closed queued caller");
                var incoming=calls.stream().filter(c->c.method.equals(owner)).toList();
                require(incoming.size()==1 && clientQueue(incoming.get(0)),
                    "expected one actual FML client setup queue caller, with no alternate direct callers");
                require(noNestedCallable(call.path),"historical key registration deferred again below its helper");
                witnesses.put(call,incoming.get(0).unit.relativePath());
            } else witnesses.put(call,call.unit.relativePath());
            groups.computeIfAbsent(call.unit,u->new ArrayList<>()).add(call);
        }
        var files=new ArrayList<FilePlan>();
        for(var group:groups.entrySet()){
            var u=group.getKey();
            var spans=new ArrayList<Span>();
            var starts=new ArrayList<Integer>();
            var selectedQualifiers=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            for(var call:group.getValue()){
                var maybe=call.tree.getMethodSelect();
                require(maybe instanceof MemberSelectTree,"unqualified or imported historical key method lacks explicit class receiver");
                var member=(MemberSelectTree)maybe;
                var qualifier=member.getExpression();
                var path=new TreePath(new TreePath(call.path,member),qualifier);
                require(u.trees().getElement(path) instanceof TypeElement head && head.getQualifiedName().contentEquals(OLD)
                    && u.trees().getPath(head)==null,"historical static invocation has an evaluated or foreign receiver");
                selectedQualifiers.add(qualifier);
                spans.add(edit(u,qualifier,BRIDGE));
                starts.add(start(u,call.tree));
            }
            for(var imp:u.tree().getImports()){
                if(imp.isStatic()||!imp.getQualifiedIdentifier().toString().equals(OLD))continue;
                var p=TreePath.getPath(u.tree(),imp);
                var symbol=u.trees().getElement(new TreePath(p,imp.getQualifiedIdentifier()));
                require(symbol instanceof TypeElement head && head.getQualifiedName().contentEquals(OLD) &&
                    u.trees().getPath(head)==null,"unproved historical ClientRegistry import");
                spans.add(edit(u,imp,""));
            }
            // If the same removed class is still used by a different method, do not delete its
            // import and hope a subsequent lexical rule will infer the intended user behavior.
            new TreePathScanner<Void,Void>() {
                @Override public Void visitImport(ImportTree tree,Void ignored){return null;}
                @Override public Void visitIdentifier(IdentifierTree id,Void p){
                    check(id);return super.visitIdentifier(id,p);
                }
                @Override public Void visitMemberSelect(MemberSelectTree id,Void p){
                    check(id);return super.visitMemberSelect(id,p);
                }
                private void check(Tree tree){
                    var e=u.trees().getElement(getCurrentPath());
                    require(!(e instanceof TypeElement type && type.getQualifiedName().contentEquals(OLD))
                        || selectedQualifiers.contains(tree),"additional historical ClientRegistry consumer not covered");
                }
            }.scan(u.tree(),null);
            files.add(new FilePlan(u.relativePath(),u.sourceSha(),List.copyOf(spans),List.copyOf(starts),
                group.getValue().stream().map(witnesses::get).distinct().sorted().toList()));
        }
        return List.copyOf(files);
    }

    private static boolean clientQueue(Call inner){
        var u=inner.unit;
        TreePath lp=null;
        for(var p=inner.path.getParentPath();p!=null;p=p.getParentPath()){
            var node=p.getLeaf();
            if(node instanceof LambdaExpressionTree){
                if(lp!=null)return false;
                lp=p;
            }
            if(node instanceof ClassTree)return false;
            if(node instanceof MethodTree)break;
        }
        if(lp==null || !(lp.getParentPath().getLeaf() instanceof MethodInvocationTree queued) ||
            queued.getArguments().size()!=1 || queued.getArguments().get(0)!=lp.getLeaf() ||
            !(queued.getMethodSelect() instanceof MemberSelectTree select))return false;
        var arg=(LambdaExpressionTree)lp.getLeaf();
        if(!arg.getParameters().isEmpty())return false;
        var outer=lp.getParentPath();
        var instance=new TreePath(outer,select);
        var m=u.trees().getElement(instance);
        if(!(m instanceof ExecutableElement queuedMethod) || !owns(u,m,QUEUE) ||
            !select.getIdentifier().contentEquals("enqueueWork") || queuedMethod.getParameters().size()!=1 ||
            !type(u,queuedMethod.getParameters().get(0).asType(),"java.lang.Runnable"))return false;
        var executable=enclosingMethod(u,outer);
        if(executable==null || executable.getParameters().size()!=1 ||
           !executable.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC)) ||
           !type(u,executable.getParameters().get(0).asType(),CLIENT_SETUP) ||
           !executable.getParameters().get(0).equals(u.trees().getElement(new TreePath(instance,select.getExpression()))) ||
           annotation(u,executable,SUBSCRIBE)==null)return false;
        var spec=annotation(u,executable.getEnclosingElement(),SUBSCRIBER);
        if(spec==null)return false;
        var bus=value(u,spec,"bus"); var side=value(u,spec,"value");
        return bus instanceof VariableElement b && b.getKind()==ElementKind.ENUM_CONSTANT
            && b.getSimpleName().contentEquals("MOD")&&owns(u,b,SUBSCRIBER+".Bus")
            && side instanceof List<?> l && l.size()==1 && l.get(0) instanceof AnnotationValue av
            && av.getValue() instanceof VariableElement s && s.getKind()==ElementKind.ENUM_CONSTANT
            && s.getSimpleName().contentEquals("CLIENT")&&owns(u,s,SIDE);
    }

    private static boolean noNestedCallable(TreePath path){
        for(var p=path.getParentPath();p!=null;p=p.getParentPath()){
            if(p.getLeaf() instanceof LambdaExpressionTree||p.getLeaf() instanceof ClassTree)return false;
            if(p.getLeaf() instanceof MethodTree)return true;
        }
        return false;
    }
    private static ExecutableElement enclosingMethod(HistoricJavaAttribution.Unit u,TreePath from){
        for(var p=from.getParentPath();p!=null;p=p.getParentPath())
            if(p.getLeaf() instanceof MethodTree && u.trees().getElement(p) instanceof ExecutableElement m)return m;
        return null;
    }
    private static AnnotationMirror annotation(HistoricJavaAttribution.Unit u,Element e,String kind){
        return e.getAnnotationMirrors().stream().filter(a->type(u,a.getAnnotationType(),kind)).findFirst().orElse(null);
    }
    private static Object value(HistoricJavaAttribution.Unit u,AnnotationMirror a,String value){
        return u.elements().getElementValuesWithDefaults(a).entrySet().stream().filter(e->e.getKey().getSimpleName().contentEquals(value))
            .map(e->e.getValue().getValue()).findFirst().orElse(null);
    }
    private static boolean type(HistoricJavaAttribution.Unit u,TypeMirror t,String fqn){
        return t instanceof DeclaredType d && d.asElement() instanceof TypeElement e &&
            e.getQualifiedName().contentEquals(fqn) && u.trees().getPath(e)==null;
    }
    private static boolean owns(HistoricJavaAttribution.Unit u,Element m,String fqn){
        return m!=null && m.getEnclosingElement() instanceof TypeElement e &&
            e.getQualifiedName().contentEquals(fqn) && u.trees().getPath(e)==null;
    }
    private static int start(HistoricJavaAttribution.Unit u,Tree t){
        return Math.toIntExact(u.trees().getSourcePositions().getStartPosition(u.tree(),t));
    }
    private static Span edit(HistoricJavaAttribution.Unit u,Tree t,String replacement){
        int from=start(u,t),to=Math.toIntExact(u.trees().getSourcePositions().getEndPosition(u.tree(),t));
        require(from>=0&&to>from&&to<=u.source().length(),"invalid historical client key binding span");
        var before=u.source().substring(from,to);
        require(!before.contains("/*")&&!before.contains("//"),"historical client span contains embedded comments");
        return new Span(from,to,before,replacement);
    }
    private static void require(boolean ok,String why){if(!ok)throw new IllegalArgumentException(why);}
}

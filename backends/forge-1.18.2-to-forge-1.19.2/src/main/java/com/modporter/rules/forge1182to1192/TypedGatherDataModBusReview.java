package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import java.util.*;

/** Known source evidence for a method's production Forge MOD-bus path, not an assertion
 * about arbitrary external Java calls, third-party posts or runtime event object identity. */
final class TypedGatherDataModBusReview {
    private TypedGatherDataModBusReview() {}
    private static final String SUBSCRIBER="net.minecraftforge.fml.common.Mod.EventBusSubscriber";
    private static final String SUBSCRIBE="net.minecraftforge.eventbus.api.SubscribeEvent";
    private static final String MOD="net.minecraftforge.fml.common.Mod";
    private static final String LOADER="net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext";
    private static final String BUS="net.minecraftforge.eventbus.api.IEventBus";
    private static final String EVENT="net.minecraftforge.forge.event.lifecycle.GatherDataEvent";

    record Route(ExecutableElement callback,String method,String kind,String sourcePath,long line) {}
    static List<Route> inspect(List<HistoricJavaAttribution.Unit> units) {
        var routes=new ArrayList<Route>();
        for(var u:units) new TreePathScanner<Void,Void>() {
            @Override public Void visitMethod(MethodTree decl,Void x) {
                var e=u.trees().getElement(getCurrentPath());
                if(e instanceof ExecutableElement m && callback(u,m) && m.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC))
                    && annotation(u,m,SUBSCRIBE)!=null && stockAnnotationBus(u,m.getEnclosingElement())) {
                    routes.add(route(u,m,"STATIC_ANNOTATED_MOD_BUS",decl));
                }
                return super.visitMethod(decl,x);
            }
            @Override public Void visitMemberReference(MemberReferenceTree ref,Void x) {
                var p=getCurrentPath();
                var target=u.trees().getElement(p);
                if(!(target instanceof ExecutableElement m) || !callback(u,m) ||
                   !m.getModifiers().contains(Modifier.STATIC) ||
                   ref.getMode()!=MemberReferenceTree.ReferenceMode.INVOKE) return super.visitMemberReference(ref,x);
                var q=u.trees().getElement(new TreePath(p,ref.getQualifierExpression()));
                if(q!=m.getEnclosingElement()) return super.visitMemberReference(ref,x);
                var invocationPath=p.getParentPath();
                if(invocationPath==null || !(invocationPath.getLeaf() instanceof MethodInvocationTree call)
                   || call.getArguments().size()!=1 || call.getArguments().get(0)!=ref ||
                   !(call.getMethodSelect() instanceof MemberSelectTree sel) ||
                   !(sel.getExpression() instanceof IdentifierTree receiver) ||
                   !nativeMethod(u,invocationPath,BUS,"addListener",List.of("java.util.function.Consumer"))) return super.visitMemberReference(ref,x);
                var stmt=invocationPath.getParentPath();
                var body=stmt==null?null:stmt.getParentPath();
                var ctor=body==null?null:body.getParentPath();
                if(stmt==null|| !(stmt.getLeaf() instanceof ExpressionStatementTree) ||
                    body==null|| !(body.getLeaf() instanceof BlockTree) ||
                    ctor==null|| !(ctor.getLeaf() instanceof MethodTree syntacticCtor) ||
                    !(u.trees().getElement(ctor) instanceof ExecutableElement executable) || executable.getKind()!=ElementKind.CONSTRUCTOR ||
                    syntacticCtor.getBody()!=body.getLeaf() || annotation(u,executable.getEnclosingElement(),MOD)==null) return super.visitMemberReference(ref,x);
                var local=u.trees().getElement(new TreePath(new TreePath(invocationPath,sel),receiver));
                if(local==null||local.getKind()!=ElementKind.LOCAL_VARIABLE || mutable(u,local)) return super.visitMemberReference(ref,x);
                var origin=u.trees().getPath(local);
                if(origin==null || origin.getParentPath().getLeaf()!=body.getLeaf() ||
                   !(origin.getLeaf() instanceof VariableTree variable) || !(variable.getInitializer() instanceof MethodInvocationTree init) ||
                   !(init.getMethodSelect() instanceof MemberSelectTree getBus) || !(getBus.getExpression() instanceof MethodInvocationTree get)) return super.visitMemberReference(ref,x);
                var initPath=new TreePath(origin,init);
                var getPath=new TreePath(new TreePath(initPath,getBus),get);
                if(nativeMethod(u,initPath,LOADER,"getModEventBus",List.of()) && nativeMethod(u,getPath,LOADER,"get",List.of())
                    && first(u,variable)<first(u,ref)) routes.add(route(u,m,"DIRECT_NATIVE_MOD_BUS_CONSTRUCTOR_REFERENCE",ref));
                return super.visitMemberReference(ref,x);
            }
        }.scan(u.tree(),null);
        return List.copyOf(routes);
    }
    private static boolean callback(HistoricJavaAttribution.Unit u,ExecutableElement m) {
        return m.getParameters().size()==1 && m.getReturnType().getKind()==javax.lang.model.type.TypeKind.VOID &&
            u.types().asElement(m.getParameters().get(0).asType()) instanceof TypeElement t &&
            t.getQualifiedName().contentEquals(EVENT) && u.trees().getPath(t)==null && u.trees().getPath(m)!=null;
    }
    private static AnnotationMirror annotation(HistoricJavaAttribution.Unit u,Element e,String type) {
        for(var a:e.getAnnotationMirrors()){
            var t=a.getAnnotationType().asElement();
            if(t instanceof TypeElement n && n.getQualifiedName().contentEquals(type)&&u.trees().getPath(t)==null)return a;
        }
        return null;
    }
    private static boolean stockAnnotationBus(HistoricJavaAttribution.Unit u,Element owner) {
        var a=annotation(u,owner,SUBSCRIBER);
        if(a==null)return false;
        for(var en:u.elements().getElementValuesWithDefaults(a).entrySet()){
            if(en.getKey().getSimpleName().contentEquals("bus") && en.getValue().getValue() instanceof VariableElement field &&
               field.getKind()==ElementKind.ENUM_CONSTANT && field.getSimpleName().contentEquals("MOD") &&
               field.getEnclosingElement() instanceof TypeElement t && t.getQualifiedName().contentEquals(SUBSCRIBER+".Bus") &&
               u.trees().getPath(t)==null) return true;
        }
        return false;
    }
    private static boolean mutable(HistoricJavaAttribution.Unit u,Element e) {
        var scan=new TreePathScanner<Boolean,Void>(){
            @Override public Boolean reduce(Boolean a,Boolean b){return Boolean.TRUE.equals(a)||Boolean.TRUE.equals(b);}
            @Override public Boolean visitAssignment(AssignmentTree node,Void x){
                return e.equals(u.trees().getElement(new TreePath(getCurrentPath(),node.getVariable())))||Boolean.TRUE.equals(super.visitAssignment(node,x));
            }
        };
        return Boolean.TRUE.equals(scan.scan(u.tree(),null));
    }
    private static boolean nativeMethod(HistoricJavaAttribution.Unit u,TreePath p,String owner,String member,List<String> args) {
        return u.trees().getElement(p) instanceof ExecutableElement e && e.getEnclosingElement() instanceof TypeElement t &&
               t.getQualifiedName().contentEquals(owner) && e.getSimpleName().contentEquals(member) && u.trees().getPath(e)==null &&
               e.getParameters().stream().map(v->u.types().erasure(v.asType()).toString()).toList().equals(args);
    }
    private static long first(HistoricJavaAttribution.Unit u,Tree x) {
        return u.trees().getSourcePositions().getStartPosition(u.tree(),x);
    }
    private static Route route(HistoricJavaAttribution.Unit u,ExecutableElement method,String kind,Tree x) {
        return new Route(method,method.getEnclosingElement()+"#"+method.getSimpleName(),kind,u.relativePath(),
                         u.tree().getLineMap().getLineNumber(first(u,x)));
    }
}

package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;

/** Verifies the sole native super fallback and the exact shared implementation binding. */
final class LegacyToolSharedBinding {
    private static final String NAME="getToolModifiedState";
    private static final String ROTATED="net.minecraft.world.level.block.RotatedPillarBlock";
    private static final String HOOK="net.minecraftforge.common.extensions.IForgeBlock";
    private static final String STATE="net.minecraft.world.level.block.state.BlockState";
    private static final String ACTION="net.minecraftforge.common.ToolAction";
    private static final String API="com.modporter.compat.forge1192.toolaction.LegacyToolHooks";
    private static final List<String> OLD=List.of(STATE,"net.minecraft.world.level.Level","net.minecraft.core.BlockPos",
        "net.minecraft.world.entity.player.Player","net.minecraft.world.item.ItemStack",ACTION);
    private static final List<String> NEW=List.of(STATE,"net.minecraft.world.item.context.UseOnContext",ACTION,"boolean");

    static Map<String,String> prove(List<HistoricJavaAttribution.Unit> units,Set<String> selected,boolean target){
        var result=new TreeMap<String,String>();
        for(var u:units)if(selected.contains(u.relativePath())){
            new TreePathScanner<Void,Void>(){
                @Override public Void visitClass(ClassTree tree,Void unused){
                    var path=getCurrentPath();
                    if(path.getParentPath().getLeaf() instanceof CompilationUnitTree&&u.trees().getElement(path) instanceof TypeElement owner&&
                        exact(u,owner.getSuperclass().toString(),ROTATED)){
                        if(!owner.getModifiers().contains(Modifier.FINAL))
                            fail("Open tool override owner can have competing downstream context behavior");
                        var old=methods(u,path,tree,OLD);
                        if(old.size()!=1)fail("Exact sole historical Block override missing");
                        var one=old.get(0);
                        if(!target){
                            if(!override(u,one.executable,owner,OLD)||!realOverrideAnnotation(u,one))
                                fail("Historical declaration did not override verified Forge ABI");
                            var last=returned(one);
                            if(!(last.syntax.getMethodSelect() instanceof MemberSelectTree sel)||
                                !(sel.getExpression() instanceof IdentifierTree self)||!self.getName().contentEquals("super")||
                                !last.executable.getSimpleName().contentEquals(NAME)||!nativeOwner(u,last.executable,HOOK))
                                fail("Historical fallback was not the true unqualified Forge super call");
                            arguments(u,last,one.executable,0,1,2,3,4,5);
                        }else{
                            var wrapper=methods(u,path,tree,NEW);
                            if(wrapper.size()!=1||!override(u,wrapper.get(0).executable,owner,NEW)||
                                !realOverrideAnnotation(u,wrapper.get(0)))
                                fail("Prospective native context override is missing");
                            var source=returned(one);
                            if(!nativeOwner(u,source.executable,API)||!source.executable.getSimpleName().contentEquals("defaultAction")||
                                !source.executable.getModifiers().contains(Modifier.STATIC))
                                fail("Fallback is not linked to the exact versioned shared runtime");
                            arguments(u,source,one.executable,0,4,5);
                            var invoke=returned(wrapper.get(0));
                            if(!nativeOwner(u,invoke.executable,API)||!invoke.executable.getSimpleName().contentEquals("invoke")||
                                !invoke.executable.getModifiers().contains(Modifier.STATIC)||invoke.syntax.getArguments().size()!=5)
                                fail("Context wrapper is not linked to the exact shared runtime");
                            for(int i=0;i<4;i++)if(!sameParameter(u,invoke,i,wrapper.get(0).executable,i))
                                fail("Context wrapper reordered state, context, action or simulate");
                            var ref=invoke.syntax.getArguments().get(4);
                            if(!(ref instanceof MemberReferenceTree m)||!(m.getQualifierExpression() instanceof IdentifierTree self)||
                                !self.getName().contentEquals("this")||
                                !one.executable.equals(u.trees().getElement(new TreePath(invoke.path,ref))))
                                fail("Context wrapper does not link the original six-parameter method");
                        }
                        if(result.put(u.relativePath(),owner.getQualifiedName().toString())!=null)
                            fail("Duplicate native tool declarations in verified original file");
                    }
                    return super.visitClass(tree,unused);
                }
                record Method(ExecutableElement executable,MethodTree syntax,TreePath path){}
                record Invocation(ExecutableElement executable,MethodInvocationTree syntax,TreePath path){}
                List<Method> methods(HistoricJavaAttribution.Unit u,TreePath parent,ClassTree c,List<String> descriptor){
                    var out=new ArrayList<Method>();
                    for(var child:c.getMembers())if(child instanceof MethodTree tree&&tree.getName().contentEquals(NAME)){
                        var p=new TreePath(parent,tree);
                        if(u.trees().getElement(p) instanceof ExecutableElement m&&signature(u,m,descriptor))out.add(new Method(m,tree,p));
                    }
                    return out;
                }
                Invocation returned(Method m){
                    if(m.syntax.getBody()==null||m.syntax.getBody().getStatements().size()!=1||
                       !(m.syntax.getBody().getStatements().get(0) instanceof ReturnTree r)||
                       !(r.getExpression() instanceof MethodInvocationTree q))
                        fail("Side effects or non-pure fallback prevent faithful simulate bridging");
                    var r=(ReturnTree)m.syntax.getBody().getStatements().get(0);
                    var q=(MethodInvocationTree)r.getExpression();
                    var path=new TreePath(new TreePath(new TreePath(m.path,m.syntax.getBody()),r),q);
                    var e=u.trees().getElement(new TreePath(path,q.getMethodSelect()));
                    if(!(e instanceof ExecutableElement))fail("Tool fallback method did not resolve");
                    return new Invocation((ExecutableElement)e,q,path);
                }
                boolean realOverrideAnnotation(HistoricJavaAttribution.Unit u,Method m){
                    return m.executable.getAnnotationMirrors().stream().anyMatch(x->
                        x.getAnnotationType().asElement() instanceof TypeElement a&&exact(u,a.getQualifiedName().toString(),"java.lang.Override"));
                }
                void arguments(HistoricJavaAttribution.Unit u,Invocation q,ExecutableElement original,int... roles){
                    if(q.syntax.getArguments().size()!=roles.length)fail("Tool fallback arguments differ");
                    for(int i=0;i<roles.length;i++)if(!sameParameter(u,q,i,original,roles[i]))
                        fail("Tool fallback arguments were not the exact original formals");
                }
                boolean sameParameter(HistoricJavaAttribution.Unit u,Invocation q,int i,ExecutableElement original,int role){
                    return q.syntax.getArguments().get(i) instanceof IdentifierTree&&
                        original.getParameters().get(role).equals(u.trees().getElement(new TreePath(q.path,q.syntax.getArguments().get(i))));
                }
            }.scan(u.tree(),null);
        }
        if(!result.keySet().equals(selected))fail("The complete set of selected native tool declarations did not bind");
        return Collections.unmodifiableMap(result);
    }
    private static boolean exact(HistoricJavaAttribution.Unit u,String actual,String expected){
        if(!expected.equals(actual))return false;
        var e=u.elements().getTypeElement(expected);return e!=null&&u.trees().getPath(e)==null;
    }
    private static boolean signature(HistoricJavaAttribution.Unit u,ExecutableElement m,List<String> expected){
        if(m.getParameters().size()!=expected.size()||!exact(u,m.getReturnType().toString(),STATE))return false;
        for(int i=0;i<expected.size();i++){
            var actual=m.getParameters().get(i).asType();
            if(expected.get(i).equals("boolean")?actual.getKind()!=TypeKind.BOOLEAN:!exact(u,actual.toString(),expected.get(i)))return false;
        }
        return true;
    }
    private static boolean nativeOwner(HistoricJavaAttribution.Unit u,ExecutableElement e,String fqn){
        return e.getEnclosingElement() instanceof TypeElement owner&&exact(u,owner.getQualifiedName().toString(),fqn);
    }
    private static boolean override(HistoricJavaAttribution.Unit u,ExecutableElement e,TypeElement owner,List<String> args){
        var api=u.elements().getTypeElement(HOOK);
        return api!=null&&u.trees().getPath(api)==null&&api.getEnclosedElements().stream().anyMatch(n->
            n instanceof ExecutableElement m&&m.getSimpleName().contentEquals(NAME)&&signature(u,m,args)&&u.elements().overrides(e,m,owner));
    }
    private static void fail(String reason){throw new IllegalArgumentException(reason);}
}

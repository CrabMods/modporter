package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.util.*;
import javax.lang.model.element.*;

final class TypedBlockPathHookReview {
    private static final String OLD="getAiPathNodeType";
    private static final String NEW="getBlockPathType";
    private static final String OWNER="net.minecraftforge.common.extensions.IForgeBlock";
    private static final String BLOCK="net.minecraft.world.level.block.Block";
    private static final String ENUM="net.minecraft.world.level.pathfinder.BlockPathTypes";
    private static final List<String> ARGS=List.of("net.minecraft.world.level.block.state.BlockState",
        "net.minecraft.world.level.BlockGetter","net.minecraft.core.BlockPos","net.minecraft.world.entity.Mob");
    record Edit(String path,String sha,int start,int end,String before,String after){}
    record Refusal(String path,long line,String reason){}
    record Id(String path,String owner,String rawNullResult,String actualMobResult){}
    record Plan(List<Edit> edits,List<Refusal> refusals,List<Id> identities){}

    static Plan inspect(List<HistoricJavaAttribution.Unit> units,boolean target){
        var edits=new ArrayList<Edit>();
        var holds=new ArrayList<Refusal>();
        var ids=new ArrayList<Id>();
        for(var u:units)new TreePathScanner<Void,Void>(){
            @Override public Void visitMethod(MethodTree t,Void unused){
                var p=getCurrentPath();
                if(!t.getName().contentEquals(OLD)||!(u.trees().getElement(p) instanceof ExecutableElement old)||
                    !(old.getEnclosingElement() instanceof TypeElement owner) || !signature(u,old))return super.visitMethod(t,unused);
                if(!target&&!overrides(u,old,owner,OLD))return super.visitMethod(t,unused);
                if(target&&owner.getEnclosedElements().stream().noneMatch(e->e instanceof ExecutableElement m &&
                    m.getSimpleName().contentEquals(NEW)&&overrides(u,m,owner,NEW)))return super.visitMethod(t,unused);
                if(!owner.getModifiers().contains(Modifier.FINAL) || owner.getNestingKind()==NestingKind.ANONYMOUS ||
                    owner.getNestingKind()==NestingKind.LOCAL || !exact(u,owner.getSuperclass().toString(),BLOCK) ||
                    !owner.getInterfaces().isEmpty()){
                   reject(t,"Open or authored hierarchy can already override target getBlockPathType; no compatibility bridge emitted");
                   return super.visitMethod(t,unused);
                }
                if(!old.getModifiers().contains(Modifier.PUBLIC)||old.isVarArgs()||
                    !old.getTypeParameters().isEmpty()||!old.getThrownTypes().isEmpty()||t.getBody()==null){
                   reject(t,"Unsupported native path override signature");return super.visitMethod(t,unused);
                }
                var parts=body(u,p,t,old);
                if(parts==null){reject(t,"Path callback body outside exact stock enum or null-mob selection");return super.visitMethod(t,unused);}
                var ct=(ClassTree) p.getParentPath().getLeaf();
                var modern=ct.getMembers().stream().filter(m->m instanceof MethodTree q&&q.getName().contentEquals(NEW)).toList();
                if(target){
                    if(modern.size()!=1 || !isBridge(u,p.getParentPath(),(MethodTree)modern.get(0),old)){
                        reject(t,"Target compatibility bridge is not a single unchanged virtual call");return super.visitMethod(t,unused);
                    }
                }else{
                    if(!modern.isEmpty()){
                        reject(t,"Pre-existing modern path method can compete during runtime dispatch");return super.visitMethod(t,unused);
                    }
                    var annotations=t.getModifiers().getAnnotations().stream().filter(a->{
                        var path=new TreePath(new TreePath(p,t.getModifiers()),a);
                        var binding=u.trees().getElement(new TreePath(path,a.getAnnotationType()));
                        return binding instanceof TypeElement type&&type.getQualifiedName().contentEquals("java.lang.Override");
                    }).toList();
                    if(annotations.size()!=1){reject(t,"Existing Java Override annotation could not be established");return super.visitMethod(t,unused);}
                    var ann=annotations.get(0);
                    int a=start(u,ann),b=end(u,ann),at=end(u,t);
                    if(a<0||b<=a||at<=b||at>u.source().length()||u.source().charAt(at-1)!='}'||
                       !unambiguousMethodEnd(u.source(),at)){
                        reject(t,"Invalid immutable method and annotation spans");return super.visitMethod(t,unused);
                    }
                    var params=new ArrayList<String>();
                    for(int i=0;i<ARGS.size();i++)params.add(ARGS.get(i)+" pathArg"+i);
                    String sep=u.source().contains("\r\n")?"\r\n":"\n";
                    String bridge=sep+"    @java.lang.Override"+sep+"    public "+ENUM+" "+NEW+"("+String.join(", ",params)+") {"+
                        sep+"        return this."+OLD+"(pathArg0, pathArg1, pathArg2, pathArg3);"+sep+"    }";
                    edits.add(new Edit(u.relativePath(),u.sourceSha(),a,b,u.source().substring(a,b),""));
                    edits.add(new Edit(u.relativePath(),u.sourceSha(),at-1,at,"}","}"+bridge));
                }
                ids.add(new Id(u.relativePath(),owner.getQualifiedName().toString(),parts.get(0),parts.get(1)));
                return super.visitMethod(t,unused);
            }
            void reject(Tree site,String message){
                holds.add(new Refusal(u.relativePath(),u.tree().getLineMap().getLineNumber(start(u,site)),message));
            }
        }.scan(u.tree(),null);
        ids.sort(Comparator.comparing(Id::path).thenComparing(Id::owner));
        edits.sort(Comparator.comparing(Edit::path).thenComparingInt(Edit::start));
        return new Plan(holds.isEmpty()?List.copyOf(edits):List.of(),List.copyOf(holds),List.copyOf(ids));
    }
    private static boolean exact(HistoricJavaAttribution.Unit u,String actual,String expected){
        if(!expected.equals(actual))return false;
        var e=u.elements().getTypeElement(expected);return e!=null&&u.trees().getPath(e)==null;
    }
    private static boolean signature(HistoricJavaAttribution.Unit u,ExecutableElement m){
        if(m.getParameters().size()!=ARGS.size()||!exact(u,m.getReturnType().toString(),ENUM))return false;
        for(int i=0;i<ARGS.size();i++)if(!exact(u,m.getParameters().get(i).asType().toString(),ARGS.get(i)))return false;
        return true;
    }
    private static boolean overrides(HistoricJavaAttribution.Unit u,ExecutableElement m,TypeElement type,String method){
        var api=u.elements().getTypeElement(OWNER);
        if(api==null||u.trees().getPath(api)!=null)return false;
        return api.getEnclosedElements().stream().anyMatch(e->e instanceof ExecutableElement x&&
            x.getSimpleName().contentEquals(method)&&signature(u,x)&&u.elements().overrides(m,x,type));
    }
    private static List<String> body(HistoricJavaAttribution.Unit u,TreePath p,MethodTree t,ExecutableElement m){
        var b=new TreePath(p,t.getBody());
        if(t.getBody().getStatements().size()!=1||!(t.getBody().getStatements().get(0) instanceof ReturnTree r)||
           r.getExpression()==null)return null;
        var expr=unwrap(new TreePath(new TreePath(b,r),r.getExpression()));
        if(expr.getLeaf() instanceof ConditionalExpressionTree c){
            var cp=unwrap(new TreePath(expr,c.getCondition()));
            if(!(cp.getLeaf() instanceof BinaryTree test)||test.getKind()!=Tree.Kind.EQUAL_TO||
                !(test.getRightOperand() instanceof LiteralTree n)||n.getValue()!=null||
                !Objects.equals(u.trees().getElement(unwrap(new TreePath(cp,test.getLeftOperand()))),m.getParameters().get(3)))return null;
            String a=value(u,unwrap(new TreePath(expr,c.getTrueExpression()))),z=value(u,unwrap(new TreePath(expr,c.getFalseExpression())));
            return a==null||z==null?null:List.of(a,z);
        }
        var scalar=value(u,expr);
        return scalar==null?null:List.of(scalar,scalar);
    }
    private static String value(HistoricJavaAttribution.Unit u,TreePath p){
        if(p.getLeaf() instanceof LiteralTree n&&n.getValue()==null)return "<null>";
        var e=u.trees().getElement(p);
        if(!(e instanceof VariableElement v)||v.getKind()!=ElementKind.ENUM_CONSTANT||
            !(v.getEnclosingElement() instanceof TypeElement owner)||!exact(u,owner.getQualifiedName().toString(),ENUM))return null;
        // A constant expression qualified via an evaluated receiver is not a stock null-mob scalar.
        if(p.getLeaf() instanceof MemberSelectTree s&&
            !(u.trees().getElement(new TreePath(p,s.getExpression())) instanceof TypeElement))return null;
        return v.getSimpleName().toString();
    }
    private static boolean isBridge(HistoricJavaAttribution.Unit u,TreePath classPath,MethodTree m,ExecutableElement old){
        var p=new TreePath(classPath,m);
        if(!(u.trees().getElement(p) instanceof ExecutableElement bridge)||!signature(u,bridge)||
            !(bridge.getEnclosingElement() instanceof TypeElement owner)||!overrides(u,bridge,owner,NEW)||
            m.getBody()==null||m.getBody().getStatements().size()!=1||!(m.getBody().getStatements().get(0) instanceof ReturnTree r)||
            !(r.getExpression() instanceof MethodInvocationTree call)||!(call.getMethodSelect() instanceof MemberSelectTree s)||
            !(s.getExpression() instanceof IdentifierTree self)||!self.getName().contentEquals("this")||
            call.getArguments().size()!=ARGS.size())return false;
        var inv=new TreePath(new TreePath(new TreePath(p,m.getBody()),r),call);
        if(!Objects.equals(u.trees().getElement(new TreePath(inv,s)),old))return false;
        for(int i=0;i<ARGS.size();i++)if(!Objects.equals(u.trees().getElement(new TreePath(inv,call.getArguments().get(i))),bridge.getParameters().get(i)))return false;
        return true;
    }
    private static boolean unambiguousMethodEnd(String text,int i){
        while(i<text.length()&&(text.charAt(i)==' '||text.charAt(i)=='\t'))i++;
        return i==text.length()||text.charAt(i)=='\r'||text.charAt(i)=='\n';
    }
    private static TreePath unwrap(TreePath p){while(p.getLeaf() instanceof ParenthesizedTree e)p=new TreePath(p,e.getExpression());return p;}
    private static int start(HistoricJavaAttribution.Unit u,Tree t){return (int)u.trees().getSourcePositions().getStartPosition(u.tree(),t);}
    private static int end(HistoricJavaAttribution.Unit u,Tree t){return (int)u.trees().getSourcePositions().getEndPosition(u.tree(),t);}
}

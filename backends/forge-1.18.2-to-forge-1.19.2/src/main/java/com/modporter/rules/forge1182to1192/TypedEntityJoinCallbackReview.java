package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** Syntax-and-type review only. No classpath, runtime, or write authorization is inferred from a finding. */
final class TypedEntityJoinCallbackReview {
    private static final String OLD="net.minecraftforge.event.entity.EntityJoinWorldEvent";
    private static final String TARGET="net.minecraftforge.event.entity.EntityJoinLevelEvent";
    private static final String BUS="net.minecraftforge.eventbus.api.IEventBus";
    private static final String FORGE="net.minecraftforge.common.MinecraftForge";
    private static final String EVENT="net.minecraftforge.eventbus.api.Event";
    private static final String CANCELABLE="net.minecraftforge.eventbus.api.Cancelable";
    private static final String PRIORITY="net.minecraftforge.eventbus.api.EventPriority";
    private static final String ENTITY_EVENT="net.minecraftforge.event.entity.EntityEvent";
    private static final String ENTITY="net.minecraft.world.entity.Entity";
    private static final String LEVEL="net.minecraft.world.level.Level";
    record Span(String path,String digest,int start,int end,String before,String after) {}
    record Callback(String path,long line,String identity,boolean closed,String reason,List<Span> shapeSpans) {}
    private record Method(HistoricJavaAttribution.Unit u,TreePath path,MethodTree syntax,ExecutableElement symbol,VariableElement param){}
    private record Use(HistoricJavaAttribution.Unit u,TreePath path) {}
    private record Edge(Use use,TreePath tokenType) {}
    private static final class Hold extends RuntimeException {Hold(String why){super(why);}}

    static List<Callback> review(List<HistoricJavaAttribution.Unit> units,boolean target) {
        String owner=target?TARGET:OLD;
        String getter=target?"getLevel":"getWorld";
        var methods=new ArrayList<Method>();
        var uses=new HashMap<Element,List<Use>>();
        var typeUses=new ArrayList<Use>();
        var nominalObservers=new ArrayList<Use>();
        for(var u:units)new TreePathScanner<Void,Void>(){
            @Override public Void visitMethod(MethodTree tree,Void unused){
                var path=getCurrentPath();
                if(u.trees().getElement(path) instanceof ExecutableElement e && e.getParameters().size()==1){
                    var param=e.getParameters().get(0);
                    if(type(u,param.asType(),owner))methods.add(new Method(u,path,tree,e,param));
                }
                return super.visitMethod(tree,unused);
            }
            @Override public Void visitMemberReference(MemberReferenceTree tree,Void unused){
                recordSymbol(getCurrentPath());
                return super.visitMemberReference(tree,unused);
            }
            @Override public Void visitMemberSelect(MemberSelectTree tree,Void unused){
                recordSymbol(getCurrentPath());
                return super.visitMemberSelect(tree,unused);
            }
            @Override public Void visitIdentifier(IdentifierTree tree,Void unused){
                recordSymbol(getCurrentPath());
                return super.visitIdentifier(tree,unused);
            }
            private void recordSymbol(TreePath path){
                var e=u.trees().getElement(path);
                if(e instanceof ExecutableElement x) {
                    var usage=new Use(u,path);
                    uses.computeIfAbsent(e,ignored->new ArrayList<>()).add(usage);
                    if(observesPrivateSignature(u,x))nominalObservers.add(usage);
                }
                if(e instanceof TypeElement eType&&type(u,eType.asType(),owner))typeUses.add(new Use(u,path));
            }
        }.scan(u.tree(),null);

        var out=new ArrayList<Callback>();
        var proof=new ArrayList<Span>();
        var authorizedUses=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
        boolean allClosed=true;
        for(var method:methods){
            var u=method.u;
            long line=u.tree().getLineMap().getLineNumber(u.trees().getSourcePositions().getStartPosition(u.tree(),method.syntax));
            var symbolOwner=(TypeElement)method.symbol.getEnclosingElement();
            String identity=symbolOwner.getQualifiedName()+"#"+method.symbol.getSimpleName();
            try{
                require(!symbolOwner.getQualifiedName().isEmpty(),"local or anonymous listener owner");
                require(nominalObservers.isEmpty(),"project uses native Java private method metadata or MethodHandles lookup");
                var modifiers=method.symbol.getModifiers();
                require(modifiers.containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC))&&
                    !modifiers.contains(Modifier.SYNCHRONIZED)&&method.symbol.getReturnType().getKind()==TypeKind.VOID&&
                    method.syntax.getBody()!=null&&method.symbol.getAnnotationMirrors().isEmpty(),
                    "externally callable or annotated listener signature; no nominal ABI rewrite");
                var eventType=((DeclaredType)method.param.asType()).asElement();
                require(eventType.getAnnotationMirrors().stream().anyMatch(a->type(u,a.getAnnotationType(),CANCELABLE)),
                    "native event no longer promises cancellation");
                var candidates=uses.getOrDefault(method.symbol,List.of());
                require(candidates.size()==1,"callback must have exactly one static, attributed registration edge");
                var edge=edge(method,candidates.get(0),owner);
                var paramType=method.syntax.getParameters().get(0).getType();
                require(paramType instanceof IdentifierTree||paramType instanceof MemberSelectTree,"unsupported nominal callback type syntax");
                authorizedUses.add(paramType);authorizedUses.add(edge.tokenType.getLeaf());
                var spans=new ArrayList<Span>();
                if(!target){
                    replacementType(u,paramType,spans);
                    replacementType(edge.use.u,edge.tokenType.getLeaf(),spans);
                }
                var scanRoot=new TreePath(method.path,method.syntax.getBody());
                new TreePathScanner<Void,Void>(){
                    @Override public Void visitIdentifier(IdentifierTree tree,Void unused){
                        var p=getCurrentPath();
                        if(!method.param.equals(u.trees().getElement(p)))return super.visitIdentifier(tree,unused);
                        for(var q=p.getParentPath();q!=null&&q.getLeaf()!=method.syntax;q=q.getParentPath())
                            require(!(q.getLeaf() instanceof LambdaExpressionTree)&&!(q.getLeaf() instanceof ClassTree),
                                "event handle escapes the synchronous listener body");
                        var selected=p.getParentPath();
                        var called=selected.getParentPath();
                        require(selected.getLeaf() instanceof MemberSelectTree s&&s.getExpression()==tree&&
                            called.getLeaf() instanceof MethodInvocationTree invoke&&invoke.getMethodSelect()==s,
                            "event object escapes or is observed as a nominal class");
                        var s=(MemberSelectTree)selected.getLeaf();
                        var invoke=(MethodInvocationTree)called.getLeaf();
                        var e=u.trees().getElement(selected);
                        require(e instanceof ExecutableElement,"unattributed event accessor");
                        var x=(ExecutableElement)e;
                        var name=x.getSimpleName().toString();
                        require(s.getIdentifier().contentEquals(name)&&sameAccessor(u,x,owner,getter,invoke.getArguments().size()),
                            "event accessor or cancellation operation outside proved native contract");
                        if(!target&&name.equals(getter)){
                            int end=Math.toIntExact(u.trees().getSourcePositions().getEndPosition(u.tree(),s));
                            spans.add(span(u,end-getter.length(),end,getter,"getLevel"));
                        }
                        return super.visitIdentifier(tree,unused);
                    }
                }.scan(scanRoot,null);
                proof.addAll(spans);
                out.add(new Callback(u.relativePath(),line,identity,true,"Explicit native global bus + private static callback",List.copyOf(spans)));
            }catch(Hold reason){
                allClosed=false;
                out.add(new Callback(u.relativePath(),line,identity,false,reason.getMessage(),List.of()));
            }
        }

        // Neither a second event participant nor a forgotten import occurrence may be rebound by an isolated edit.
        for(var spot:typeUses) {
            var parent=spot.path.getParentPath();
            if(parent.getLeaf() instanceof ImportTree i && !i.isStatic()&&i.getQualifiedIdentifier()==spot.path.getLeaf()){
                if(!target)proof.add(span(spot.u,spot.path.getLeaf(),OLD,TARGET));
            } else if(!authorizedUses.contains(spot.path.getLeaf())) {
                allClosed=false;
            }
        }
        if(methods.isEmpty())return List.of();
        if(!allClosed)return out.stream().map(x->x.closed?new Callback(x.path,x.line,x.identity,false,
            "Whole-source native event uses are not closed in this reviewed cohort",List.of()):x).toList();
        // The sole returned plan is whole-cohort data; the remaining rows report distinct callbacks only.
        var first=out.get(0);
        out.set(0,new Callback(first.path,first.line,first.identity,true,first.reason,List.copyOf(proof)));
        for(int i=1;i<out.size();i++){
            var a=out.get(i);
            out.set(i,new Callback(a.path,a.line,a.identity,true,a.reason,List.of()));
        }
        return List.copyOf(out);
    }

    private static Edge edge(Method m,Use usage,String event) {
        var u=usage.u;
        var refPath=usage.path;
        require(refPath.getLeaf() instanceof MemberReferenceTree r&&r.getMode()==MemberReferenceTree.ReferenceMode.INVOKE&&
            (r.getTypeArguments()==null||r.getTypeArguments().isEmpty()),"listener is called or passed through an unproved route");
        var ref=(MemberReferenceTree)refPath.getLeaf();
        require(u.trees().getElement(new TreePath(refPath,ref.getQualifierExpression())) instanceof TypeElement q&&
            q.equals(m.symbol.getEnclosingElement()),"evaluated method reference qualifier");
        var inv=refPath.getParentPath();
        require(inv.getLeaf() instanceof MethodInvocationTree call&&call.getMethodSelect() instanceof MemberSelectTree&&
            call.getArguments().size()==4&&call.getArguments().get(3)==ref,"expected explicit Forge callback class token");
        var call=(MethodInvocationTree)inv.getLeaf();
        var select=(MemberSelectTree)call.getMethodSelect();
        var selectPath=new TreePath(inv,select);
        var receiver=new TreePath(selectPath,select.getExpression());
        var member=u.trees().getElement(receiver);
        require(member instanceof VariableElement field && owns(u,field,FORGE)&&field.getSimpleName().contentEquals("EVENT_BUS")&&
            field.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))&&type(u,field.asType(),BUS)&&
            receiver.getLeaf() instanceof MemberSelectTree f&&u.trees().getElement(new TreePath(receiver,f.getExpression())) instanceof TypeElement q&&
            q.equals(field.getEnclosingElement()),"unproved Forge bus qualifier or stored alias");
        var selected=u.trees().getElement(selectPath);
        require(selected instanceof ExecutableElement x&&owns(u,x,BUS)&&x.getSimpleName().contentEquals("addListener")&&
            x.getParameters().size()==4&&x.getReturnType().getKind()==TypeKind.VOID&&type(u,x.getParameters().get(0).asType(),PRIORITY)&&
            x.getParameters().get(1).asType().getKind()==TypeKind.BOOLEAN&&type(u,x.getParameters().get(2).asType(),"java.lang.Class")&&
            type(u,x.getParameters().get(3).asType(),"java.util.function.Consumer"),"unproved direct native bus registration signature");
        var token=new TreePath(inv,call.getArguments().get(2));
        require(token.getLeaf() instanceof MemberSelectTree c&&c.getIdentifier().contentEquals("class"),"nonconstant event class token");
        var tp=new TreePath(token,((MemberSelectTree)token.getLeaf()).getExpression());
        require(u.trees().getElement(tp) instanceof TypeElement declared&&type(u,declared.asType(),event),"wrong event class token");
        return new Edge(usage,tp);
    }

    static boolean observesPrivateSignature(HistoricJavaAttribution.Unit u,ExecutableElement x){
        String name=x.getSimpleName().toString();
        if(owns(u,x,"java.lang.Class"))return name.equals("getDeclaredMethod")||name.equals("getDeclaredMethods");
        return owns(u,x,"java.lang.invoke.MethodHandles.Lookup")&&
            Set.of("findStatic","findSpecial","unreflect","unreflectSpecial","revealDirect").contains(name);
    }

    private static boolean sameAccessor(HistoricJavaAttribution.Unit u,ExecutableElement x,String owner,String getter,int argc){
        var name=x.getSimpleName().toString();
        var ret=x.getReturnType();
        if(x.getModifiers().contains(Modifier.STATIC)||x.getParameters().size()!=argc)return false;
        if(owns(u,x,owner)&&argc==0)
            return name.equals(getter)&&type(u,ret,LEVEL)||name.equals("loadedFromDisk")&&ret.getKind()==TypeKind.BOOLEAN;
        if(owns(u,x,ENTITY_EVENT)&&argc==0)return name.equals("getEntity")&&type(u,ret,ENTITY);
        if(!owns(u,x,EVENT))return false;
        return name.equals("isCanceled")&&argc==0&&ret.getKind()==TypeKind.BOOLEAN||
           name.equals("setCanceled")&&argc==1&&ret.getKind()==TypeKind.VOID&&x.getParameters().get(0).asType().getKind()==TypeKind.BOOLEAN;
    }
    private static boolean type(HistoricJavaAttribution.Unit u,TypeMirror t,String n){
        return t instanceof DeclaredType d&&d.asElement() instanceof TypeElement e&&e.getQualifiedName().contentEquals(n)&&u.trees().getPath(e)==null;
    }
    private static boolean owns(HistoricJavaAttribution.Unit u,Element e,String owner){
        return e.getEnclosingElement() instanceof TypeElement p&&p.getQualifiedName().contentEquals(owner)&&u.trees().getPath(p)==null;
    }
    private static void replacementType(HistoricJavaAttribution.Unit u,Tree t,List<Span> out){
        out.add(t instanceof IdentifierTree?
            span(u,t,"EntityJoinWorldEvent","EntityJoinLevelEvent"):span(u,t,OLD,TARGET));
    }
    private static Span span(HistoricJavaAttribution.Unit u,Tree tr,String before,String after){
        var pos=u.trees().getSourcePositions();
        return span(u,Math.toIntExact(pos.getStartPosition(u.tree(),tr)),Math.toIntExact(pos.getEndPosition(u.tree(),tr)),before,after);
    }
    private static Span span(HistoricJavaAttribution.Unit u,int a,int b,String before,String after){
        require(a>=0&&a<=b&&b<=u.source().length()&&u.source().substring(a,b).equals(before),"inexact replayable event span");
        return new Span(u.relativePath(),u.sourceSha(),a,b,before,after);
    }
    private static void require(boolean check,String why){if(!check)throw new Hold(why);}
}

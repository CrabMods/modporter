package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** Original/target typed read sites only. Native publication, binary custody and writes are separate. */
final class TypedLivingDeathGetterReview {
    private static final String DEATH="net.minecraftforge.event.entity.living.LivingDeathEvent";
    private static final String TARGET_CHANGE="net.minecraftforge.event.entity.living.LivingChangeTargetEvent";
    private static final String LIVING_EVENT="net.minecraftforge.event.entity.living.LivingEvent";
    private static final String LIVING_ENTITY="net.minecraft.world.entity.LivingEntity";
    private static final String CANCELABLE="net.minecraftforge.eventbus.api.Cancelable";
    private static final String SUBSCRIBE="net.minecraftforge.eventbus.api.SubscribeEvent";
    private static final String REGISTRATION="net.minecraftforge.fml.common.Mod.EventBusSubscriber";
    private static final String BUS=REGISTRATION+".Bus";
    enum Scope {
        DEATH(DEATH_TYPE(), "death", "living-death"),
        TARGET_CHANGE(TARGET_CHANGE_TYPE(), "change-target", "living-change-target");
        final String eventType, label, cli;
        Scope(String eventType,String label,String cli){this.eventType=eventType;this.label=label;this.cli=cli;}
        private static String DEATH_TYPE(){return TypedLivingDeathGetterReview.DEATH;}
        private static String TARGET_CHANGE_TYPE(){return TypedLivingDeathGetterReview.TARGET_CHANGE;}
    }
    record Span(String path,String sha,int start,int end,String before,String after) {}
    record Observation(String path,long line,String method,boolean admitted,String reason,int getterCount,List<Span> edits) {}
    private record Candidate(HistoricJavaAttribution.Unit u,TreePath path,MethodTree syntax,
                             ExecutableElement symbol,VariableElement event,String id) {}
    private record Occurrence(HistoricJavaAttribution.Unit u,TreePath path,MethodInvocationTree call) {}
    private static final class Hold extends IllegalArgumentException {Hold(String why){super(why);}}

    static List<Observation> inspect(List<HistoricJavaAttribution.Unit> units,boolean target){
        return inspect(units,target,Scope.DEATH);
    }
    static List<Observation> inspect(List<HistoricJavaAttribution.Unit> units,boolean target,Scope scope){
        var nativeType=scope.eventType;
        var names=new ArrayList<Candidate>();
        var calls=new HashSet<ExecutableElement>();
        var nominalReaders=new ArrayList<ExecutableElement>();
        var subclasses=new ArrayList<TypeElement>();
        for(var u:units) new TreePathScanner<Void,Void>(){
            @Override public Void visitClass(ClassTree tree,Void unused) {
                if(u.trees().getElement(getCurrentPath()) instanceof TypeElement x) {
                    var death=u.elements().getTypeElement(nativeType);
                    if(death!=null && type(u,death.asType(),nativeType) &&
                       !x.equals(death) && u.types().isSubtype(x.asType(),death.asType()))subclasses.add(x);
                }
                return super.visitClass(tree,unused);
            }
            @Override public Void visitMethod(MethodTree tree,Void unused){
                var p=getCurrentPath();
                if(u.trees().getElement(p) instanceof ExecutableElement x && x.getParameters().size()==1){
                    var e=x.getParameters().get(0);
                    if(type(u,e.asType(),nativeType))
                      names.add(new Candidate(u,p,tree,x,e,((TypeElement)x.getEnclosingElement()).getQualifiedName()+"#"+x.getSimpleName()));
                }
                return super.visitMethod(tree,unused);
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree tree,Void unused){
                record(new TreePath(getCurrentPath(),tree.getMethodSelect()));
                return super.visitMethodInvocation(tree,unused);
            }
            @Override public Void visitMemberReference(MemberReferenceTree tree,Void unused){
                record(getCurrentPath());
                return super.visitMemberReference(tree,unused);
            }
            void record(TreePath p){
                if(u.trees().getElement(p) instanceof ExecutableElement x){
                    calls.add(x);
                    if(TypedEntityJoinCallbackReview.observesPrivateSignature(u,x))nominalReaders.add(x);
                }
            }
        }.scan(u.tree(),null);

        var result=new ArrayList<Observation>();
        for(var c:names){
            if(c.syntax.getBody()==null)continue;
            var u=c.u;
            var sites=new ArrayList<Occurrence>();
            var problems=new ArrayList<String>();
            String legacyMethod=target?"getEntity":"getEntityLiving";
            new TreePathScanner<Void,Void>(){
                @Override public Void visitIdentifier(IdentifierTree tree,Void unused){
                    var p=getCurrentPath();
                    if(c.event.equals(u.trees().getElement(p))){
                        var s=p.getParentPath();
                        var call=s.getParentPath();
                        if(!(s.getLeaf() instanceof MemberSelectTree select)||select.getExpression()!=tree||
                           !(call.getLeaf() instanceof MethodInvocationTree invocation)||invocation.getMethodSelect()!=select) {
                            problems.add(scope.label+" event parameter escapes direct native reads or is reassigned");
                        } else if(!knownSideUse(u,u.trees().getElement(s),legacyMethod,scope)) {
                            problems.add("pre-existing erased getter or unknown native event access; do not change overload binding");
                        }
                        for(var q=p.getParentPath();q!=null&&q.getLeaf()!=c.syntax;q=q.getParentPath())
                            if(q.getLeaf() instanceof LambdaExpressionTree || q.getLeaf() instanceof ClassTree) {
                                problems.add(scope.label+" event escapes the synchronous native callback");
                                break;
                            }
                    }
                    return super.visitIdentifier(tree,unused);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree call,Void unused){
                    var p=getCurrentPath();
                    if(call.getMethodSelect() instanceof MemberSelectTree select && select.getIdentifier().contentEquals(legacyMethod)){
                        var sp=new TreePath(p,select);
                        var receiver=new TreePath(sp,select.getExpression());
                        if(c.event.equals(u.trees().getElement(receiver)))
                            sites.add(new Occurrence(u,p,call));
                        else if(sameDeclaredEvent(u,u.trees().getTypeMirror(receiver),scope))
                            problems.add("unproved alias or mutable "+scope.cli+" getter operand");
                    }
                    return super.visitMethodInvocation(call,unused);
                }
            }.scan(new TreePath(c.path,c.syntax.getBody()),null);
            if(sites.isEmpty()&&problems.isEmpty())continue;
            var line=u.tree().getLineMap().getLineNumber(u.trees().getSourcePositions().getStartPosition(u.tree(),c.syntax));
            try{
                var sourceOwner=c.symbol.getEnclosingElement();
                require(c.symbol.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC)) &&
                    c.symbol.getReturnType().getKind()==TypeKind.VOID && !c.symbol.isVarArgs() &&
                    annotation(u,c.symbol,SUBSCRIBE)!=null,"not an attributed annotation callback");
                var a=annotation(u,sourceOwner,REGISTRATION);
                require(a!=null && enumValue(u,value(u,a,"bus"),BUS,"FORGE"),"not an attributed automatic Forge-bus listener");
                require(!calls.contains(c.symbol),"manual direct or indirect callback invocation");
                require(subclasses.isEmpty(),"authored "+nativeType.substring(nativeType.lastIndexOf('.')+1)+" subtype changes the dispatch domain");
                require(nominalReaders.isEmpty(),"project inspects native Java private method metadata");
                var eventType=((DeclaredType)c.event.asType()).asElement();
                require(annotation(u,eventType,CANCELABLE)!=null,"unverified native cancellation contract");
                require(problems.isEmpty()&&!sites.isEmpty(),problems.isEmpty()?"no native getter":problems.get(0));
                var edits=new ArrayList<Span>();
                for(var site:sites){
                    var select=(MemberSelectTree)site.call.getMethodSelect();
                    var ex=u.trees().getElement(new TreePath(site.path,select));
                    require(ex instanceof ExecutableElement x&&owns(u,x,LIVING_EVENT)&&x.getSimpleName().contentEquals(legacyMethod)&&
                        !x.getModifiers().contains(Modifier.STATIC)&&x.getParameters().isEmpty()&&
                        type(u,x.getReturnType(),LIVING_ENTITY)&&site.call.getArguments().isEmpty()&&site.call.getTypeArguments().isEmpty(),
                        "native covariant living getter was not proved");
                    if(!target){
                        var end=Math.toIntExact(u.trees().getSourcePositions().getEndPosition(u.tree(),select));
                        var start=end-legacyMethod.length();
                        require(start>=0&&end<=u.source().length()&&u.source().substring(start,end).equals(legacyMethod),
                            "unable to replay the exact getter identifier");
                        edits.add(new Span(u.relativePath(),u.sourceSha(),start,end,legacyMethod,"getEntity"));
                    }
                }
                result.add(new Observation(u.relativePath(),line,c.id,true,"Same event ABI and attributed native Forge living entity read",sites.size(),List.copyOf(edits)));
            }catch(Hold failure){
                result.add(new Observation(u.relativePath(),line,c.id,false,failure.getMessage(),0,List.of()));
            }
        }
        return List.copyOf(result);
    }

    private static boolean knownSideUse(HistoricJavaAttribution.Unit u,Element e,String getter,Scope scope){
        if(!(e instanceof ExecutableElement x)||x.getModifiers().contains(Modifier.STATIC))return false;
        String n=x.getSimpleName().toString();
        if(owns(u,x,LIVING_EVENT)&&n.equals(getter))return true;
        if(scope==Scope.DEATH && owns(u,x,DEATH)&&n.equals("getSource")&&x.getParameters().isEmpty()&&
            type(u,x.getReturnType(),"net.minecraft.world.damagesource.DamageSource"))return true;
        if(scope==Scope.TARGET_CHANGE && owns(u,x,TARGET_CHANGE)){
            if((n.equals("getNewTarget")||n.equals("getOriginalTarget"))&&x.getParameters().isEmpty()&&
                type(u,x.getReturnType(),LIVING_ENTITY))return true;
            if(n.equals("getTargetType")&&x.getParameters().isEmpty()&&
                type(u,x.getReturnType(),TARGET_CHANGE+".ILivingTargetType"))return true;
            if(n.equals("setNewTarget")&&x.getParameters().size()==1&&x.getReturnType().getKind()==TypeKind.VOID&&
                type(u,x.getParameters().get(0).asType(),LIVING_ENTITY))return true;
        }
        if(!owns(u,x,"net.minecraftforge.eventbus.api.Event"))return false;
        return n.equals("isCanceled")&&x.getParameters().isEmpty()&&x.getReturnType().getKind()==TypeKind.BOOLEAN||
            n.equals("setCanceled")&&x.getParameters().size()==1&&x.getParameters().get(0).asType().getKind()==TypeKind.BOOLEAN&&
                 x.getReturnType().getKind()==TypeKind.VOID;
    }
    private static boolean sameDeclaredEvent(HistoricJavaAttribution.Unit u,TypeMirror x,Scope scope){
        return x!=null&&type(u,x,scope.eventType);
    }
    private static AnnotationMirror annotation(HistoricJavaAttribution.Unit u,Element e,String n){
        return e.getAnnotationMirrors().stream().filter(a->type(u,a.getAnnotationType(),n)).findFirst().orElse(null);
    }
    private static Object value(HistoricJavaAttribution.Unit u,AnnotationMirror a,String n){
        return u.elements().getElementValuesWithDefaults(a).entrySet().stream().filter(e->e.getKey().getSimpleName().contentEquals(n))
            .map(e->e.getValue().getValue()).findFirst().orElse(null);
    }
    private static boolean enumValue(HistoricJavaAttribution.Unit u,Object o,String owner,String name){
        return o instanceof VariableElement e&&e.getKind()==ElementKind.ENUM_CONSTANT&&e.getSimpleName().contentEquals(name)&&owns(u,e,owner);
    }
    private static boolean type(HistoricJavaAttribution.Unit u,TypeMirror t,String name){
        return t instanceof DeclaredType d&&d.asElement() instanceof TypeElement e&&e.getQualifiedName().contentEquals(name)&&u.trees().getPath(e)==null;
    }
    private static boolean owns(HistoricJavaAttribution.Unit u,Element e,String name){
        return e.getEnclosingElement() instanceof TypeElement t&&t.getQualifiedName().contentEquals(name)&&u.trees().getPath(t)==null;
    }
    private static void require(boolean pass,String why){if(!pass)throw new Hold(why);}
}

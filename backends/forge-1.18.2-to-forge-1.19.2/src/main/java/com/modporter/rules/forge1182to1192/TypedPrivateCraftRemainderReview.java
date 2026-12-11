package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.util.*;
import java.util.regex.Pattern;
import javax.lang.model.element.*;

final class TypedPrivateCraftRemainderReview {
    private static final String ITEM="net.minecraft.world.item.Item";
    private static final String STACK="net.minecraft.world.item.ItemStack";
    private static final String FORGE_ITEM="net.minecraftforge.common.extensions.IForgeItem";
    private static final String FORGE_STACK="net.minecraftforge.common.extensions.IForgeItemStack";
    private static final String HOOKS="net.minecraftforge.common.ForgeHooks";
    record Edit(String file,String sha,int start,int end,String before,String after) {}
    record Hold(String file,long line,String why) {}
    record Identity(String file,String declaringClass,List<String> methods,int directInternalCalls) {}
    record Plan(List<Edit> edits,List<Hold> holds,List<Identity> identities) {}
    private record Method(HistoricJavaAttribution.Unit u,MethodTree tree,ExecutableElement element,int role) {}
    private static final List<String> OLD=List.of("hasContainerItem","getContainerItem");
    private static final List<String> NEW=List.of("hasCraftingRemainingItem","getCraftingRemainingItem");

    static Plan inspect(List<HistoricJavaAttribution.Unit> units,boolean target) {
        var edits=new ArrayList<Edit>(); var holds=new LinkedHashSet<Hold>();
        var names=target?NEW:OLD;
        var methods=new LinkedHashMap<TypeElement,List<Method>>();
        var calls=new HashMap<TypeElement,Integer>();
        for(var u:units)new TreePathScanner<Void,Void>(){
            @Override public Void visitMethod(MethodTree t,Void p){
                int role=names.indexOf(t.getName().toString());
                if(role>=0&&u.trees().getElement(getCurrentPath()) instanceof ExecutableElement method &&
                    method.getEnclosingElement() instanceof TypeElement type && binds(u,method,type,role,names)){
                    methods.computeIfAbsent(type,unused->new ArrayList<>()).add(new Method(u,t,method,role));
                }
                return super.visitMethod(t,p);
            }
        }.scan(u.tree(),null);
        var admitted=new HashMap<ExecutableElement,Method>();
        var eligible=new LinkedHashSet<TypeElement>();
        for(var pair:methods.entrySet()){
            var type=pair.getKey(); var definitions=pair.getValue(); var first=definitions.get(0);
            var mods=type.getModifiers();
            var competing=type.getEnclosedElements().stream().anyMatch(e->
                e.getKind()==ElementKind.METHOD&&(target?OLD:NEW).contains(e.getSimpleName().toString()));
            if(type.getNestingKind()!=NestingKind.MEMBER ||
                !mods.containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC,Modifier.FINAL)) ||
                !exact(first.u,type.getSuperclass().toString(),ITEM) || !type.getInterfaces().isEmpty() ||
                competing || definitions.size()!=2 || definitions.get(0).role==definitions.get(1).role){
                for(var m:definitions)hold(holds,m.u,m.tree,
                    "Open, partial or conflicting crafting remainder overrides; paired private final Item contract required");
                continue;
            }
            var pairEdits=new ArrayList<Edit>(); boolean valid=true;
            for(var m:definitions) {
                if(m.tree.getBody()==null || !m.element.getModifiers().contains(Modifier.PUBLIC)){
                    hold(holds,m.u,m.tree,"Not a concrete public Forge override on the private final Item");valid=false;continue;
                }
                if(!target){
                    int a=end(m.u,m.tree.getReturnType()), b=start(m.u,m.tree.getParameters().get(0));
                    if(a<0||b<a||b>m.u.source().length()){
                        hold(holds,m.u,m.tree,"No exact source span for the historical override declarator");valid=false;continue;
                    }
                    var matcher=Pattern.compile("\\s+("+names.get(m.role)+")\\s*\\(\\s*").matcher(m.u.source().substring(a,b));
                    if(!matcher.matches()){
                        hold(holds,m.u,m.tree,"Noncanonical historical override declarator; no edit was inferred");valid=false;continue;
                    }
                    pairEdits.add(edit(m.u,a+matcher.start(1),a+matcher.end(1),m.role));
                }
            }
            if(valid){eligible.add(type);for(var m:definitions)admitted.put(m.element,m);edits.addAll(pairEdits);}
        }

        for(var u:units)new TreePathScanner<Void,Void>(){
            @Override public Void visitMethodInvocation(MethodInvocationTree t,Void p){
                Tree select=t.getMethodSelect();
                var actual=u.trees().getElement(new TreePath(getCurrentPath(),select));
                if(actual instanceof ExecutableElement method){
                    var m=admitted.get(method);
                    if(m!=null){
                        var owner=enclosingClass(u,getCurrentPath());
                        boolean self=select instanceof IdentifierTree ||
                            select instanceof MemberSelectTree s && s.getExpression() instanceof IdentifierTree id &&
                            id.getName().contentEquals("this");
                        if(!Objects.equals(owner,method.getEnclosingElement()) || !self || nestedCallback(getCurrentPath()))
                            hold(holds,u,t,"Exact private override called outside its synchronous owning receiver");
                        else{
                            calls.merge(owner,1,Integer::sum);
                            if(!target){int b=end(u,select);int a=b-OLD.get(m.role).length();
                                if(a<0||b>u.source().length()||!u.source().substring(a,b).equals(OLD.get(m.role)))
                                    hold(holds,u,t,"Historical self-call span no longer exact");
                                else edits.add(edit(u,a,b,m.role));}
                        }
                    }else if(!target&&legacyApi(u,method))
                        hold(holds,u,t,"Crafting remainder consumes an unverified Item receiver or ForgeHooks contract");
                    if(!eligible.isEmpty()&&reflective(method))hold(holds,u,t,
                        "Reflection or MethodHandles evidence prevents a closed crafting remainder contract");
                }
                return super.visitMethodInvocation(t,p);
            }
            @Override public Void visitMemberReference(MemberReferenceTree t,Void p){
                var bound=u.trees().getElement(getCurrentPath());
                if(bound instanceof ExecutableElement m&&(admitted.containsKey(m)||!target&&legacyApi(u,m)))
                    hold(holds,u,t,"Crafting remainder method reference is outside the verified direct-call contract");
                return super.visitMemberReference(t,p);
            }
            @Override public Void visitImport(ImportTree t,Void p){
                if(!target&&t.isStatic() && u.trees().getElement(new TreePath(getCurrentPath(),t.getQualifiedIdentifier())) instanceof ExecutableElement m&&legacyApi(u,m))
                    hold(holds,u,t,"Static-imported crafting remainder contract is not verified");
                return super.visitImport(t,p);
            }
        }.scan(u.tree(),null);
        var ids=new ArrayList<Identity>();
        for(var t:eligible){
            var m=methods.get(t).get(0);
            ids.add(new Identity(m.u.relativePath(),t.getQualifiedName().toString(),OLD,calls.getOrDefault(t,0)));
        }
        Comparator<Identity> idOrder=Comparator.comparing(Identity::file).thenComparing(Identity::declaringClass);
        ids.sort(idOrder);
        edits.sort(Comparator.comparing(Edit::file).thenComparingInt(Edit::start));
        return new Plan(holds.isEmpty()?List.copyOf(edits):List.of(),List.copyOf(holds),List.copyOf(ids));
    }

    private static boolean binds(HistoricJavaAttribution.Unit u,ExecutableElement method,TypeElement type,int role,List<String> names){
        var base=u.elements().getTypeElement(FORGE_ITEM);
        if(base==null||u.trees().getPath(base)!=null)return false;
        for(var e:base.getEnclosedElements())if(e instanceof ExecutableElement x && x.getSimpleName().contentEquals(names.get(role)) &&
            x.getParameters().size()==1 && exact(u,x.getParameters().get(0).asType().toString(),STACK) &&
            u.elements().overrides(method,x,type))return true;
        return false;
    }
    private static boolean exact(HistoricJavaAttribution.Unit u,String s,String fqn){
        if(!s.equals(fqn))return false; var t=u.elements().getTypeElement(fqn);return t!=null&&u.trees().getPath(t)==null;
    }
    private static boolean legacyApi(HistoricJavaAttribution.Unit u,ExecutableElement m){
        if(!OLD.contains(m.getSimpleName().toString()))return false;
        if(!(m.getEnclosingElement() instanceof TypeElement owner))return false;
        var n=owner.getQualifiedName().toString();
        if(exact(u,n,HOOKS)||exact(u,n,FORGE_ITEM)||exact(u,n,FORGE_STACK))return true;
        int role=OLD.indexOf(m.getSimpleName().toString());
        return binds(u,m,owner,role,OLD);
    }
    private static boolean reflective(ExecutableElement m){
        if(!(m.getEnclosingElement() instanceof TypeElement a))return false;
        String f=a.getQualifiedName().toString(), n=m.getSimpleName().toString();
        return f.startsWith("java.lang.reflect.")||f.startsWith("java.lang.invoke.MethodHandles")||
            f.equals("java.lang.Class")&&(n.startsWith("getMethod")||n.startsWith("getDeclaredMethod")||n.equals("forName"));
    }
    private static TypeElement enclosingClass(HistoricJavaAttribution.Unit u,TreePath p){
        for(;p!=null;p=p.getParentPath())if(p.getLeaf() instanceof ClassTree&&u.trees().getElement(p) instanceof TypeElement e)return e;
        return null;
    }
    private static boolean nestedCallback(TreePath p){
        for(;p!=null&&!(p.getLeaf() instanceof MethodTree);p=p.getParentPath())if(p.getLeaf() instanceof LambdaExpressionTree)return true;
        return false;
    }
    private static int start(HistoricJavaAttribution.Unit u,Tree t){return (int)u.trees().getSourcePositions().getStartPosition(u.tree(),t);}
    private static int end(HistoricJavaAttribution.Unit u,Tree t){return (int)u.trees().getSourcePositions().getEndPosition(u.tree(),t);}
    private static Edit edit(HistoricJavaAttribution.Unit u,int a,int b,int role){
        return new Edit(u.relativePath(),u.sourceSha(),a,b,OLD.get(role),NEW.get(role));
    }
    private static void hold(Set<Hold> out,HistoricJavaAttribution.Unit u,Tree site,String why){
        out.add(new Hold(u.relativePath(),u.tree().getLineMap().getLineNumber(start(u,site)),why));
    }
}

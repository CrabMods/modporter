package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.util.*;
import javax.lang.model.element.*;

final class TypedFreshModelDataReview {
    private static final String ROOT="net.minecraftforge.client.model.data.";
    private static final String MAP=ROOT+"ModelDataMap", OLD=ROOT+"IModelData", NEW=ROOT+"ModelData";
    private static final String PROPERTY=ROOT+"ModelProperty";
    record Edit(String file,String sha,int start,int end,String before,String after){}
    record Hold(String file,long line,String reason){}
    record Id(String file,String local,List<String> bindings,List<String> reads){}
    record Plan(List<Edit> edits,List<Hold> holds,List<Id> identities){}
    private record Local(HistoricJavaAttribution.Unit u,TreePath p,VariableTree tree,VariableElement symbol){}
    private record Access(Tree site,String name){}
    private record PropertyUses(Map<VariableElement,Set<Tree>> sites){}
    private record Call(ExecutableElement owner,TreePath path,MethodInvocationTree syntax){}
    private static final class HoldSignal extends IllegalArgumentException {HoldSignal(String why){super(why);}}

    static Plan inspect(List<HistoricJavaAttribution.Unit> units,boolean target){
        var edits=new ArrayList<Edit>();var holds=new ArrayList<Hold>();var ids=new ArrayList<Id>();
        for(var u:units){
            var declared=new HashMap<VariableElement,Local>();
            var locals=new ArrayList<Local>(); var imports=new ArrayList<ImportTree>();
            new TreePathScanner<Void,Void>(){
                @Override public Void visitImport(ImportTree t,Void unused){
                    if(!target&&!t.isStatic()){
                        var e=u.trees().getElement(new TreePath(getCurrentPath(),t.getQualifiedIdentifier()));
                        if(e instanceof TypeElement owner&&(genuine(u,owner,MAP)||genuine(u,owner,OLD)))imports.add(t);
                    }
                    return super.visitImport(t,unused);
                }
                @Override public Void visitVariable(VariableTree t,Void unused){
                    var p=getCurrentPath();
                    if(u.trees().getElement(p) instanceof VariableElement e){
                        var x=new Local(u,p,t,e);declared.put(e,x);
                        var type=u.types().asElement(e.asType());
                        if(type instanceof TypeElement nativeType&&(target?genuine(u,nativeType,NEW):genuine(u,nativeType,OLD)||genuine(u,nativeType,MAP))&&
                            e.getKind()==ElementKind.LOCAL_VARIABLE&&t.getInitializer()!=null)locals.add(x);
                    }
                    return super.visitVariable(t,unused);
                }
            }.scan(u.tree(),null);
            for(var loc:locals)try{
                var type=loc.tree.getType();
                if(type==null||start(u,type)<0||end(u,type)<=start(u,type)||
                    u.source().substring(start(u,type),end(u,type)).trim().equals("var"))fail("Needs explicit original local model-data type");
                var t=unwrap(new TreePath(loc.p,loc.tree.getInitializer()));
                var build=call(u,t, "build",target?NEW+".Builder":MAP+".Builder",0);
                var cursor=receiver(build);
                var bindings=new ArrayList<String>();
                var editsForLocal=new ArrayList<Edit>();
                var propertyUses=new PropertyUses(new HashMap<>());
                String chainMethod=target?"with":"withInitial";
                while(cursor.getLeaf() instanceof MethodInvocationTree n &&
                    n.getMethodSelect() instanceof MemberSelectTree s&&s.getIdentifier().contentEquals(chainMethod)){
                    var put=call(u,cursor,chainMethod,target?NEW+".Builder":MAP+".Builder",2);
                    bindings.add(property(u,declared,new TreePath(cursor,n.getArguments().get(0)),propertyUses).toString());
                    if(!target)editSuffix(u,s,"withInitial","with",editsForLocal);
                    cursor=receiver(put);
                }
                if(bindings.isEmpty())fail("No exact owned ModelProperty in an inline builder");
                Collections.reverse(bindings);
                if(target){
                    var maker=call(u,cursor,"builder",NEW,0);
                    if(!maker.owner.getModifiers().contains(Modifier.STATIC))fail("Not the target native static ModelData factory");
                }else{
                    if(!(cursor.getLeaf() instanceof NewClassTree maker)||maker.getClassBody()!=null||
                        maker.getEnclosingExpression()!=null||!maker.getArguments().isEmpty()||
                        !(u.trees().getElement(cursor) instanceof ExecutableElement c)||!owned(u,c,MAP+".Builder"))
                        fail("Builder is reused, escaped or not an inline native ModelDataMap builder");
                    edit(u,cursor.getLeaf(),NEW+".builder()",editsForLocal);
                    edit(u,type,NEW,editsForLocal);
                }
                var reads=localReads(u,declared,loc,target,propertyUses);
                requireClosedProperties(u,loc,propertyUses);
                if(reads.isEmpty())fail("No proved scalar same-method consumer");
                var keys=new ArrayList<String>();
                for(var x:reads){
                    String stable=x.name.equals(target?"get":"getData")?"get":"has";
                    keys.add(stable);
                    if(!target)editSuffix(u,x.site,x.name,stable,editsForLocal);
                }
                edits.addAll(editsForLocal);
                ids.add(new Id(u.relativePath(),loc.symbol.getSimpleName().toString(),List.copyOf(bindings),List.copyOf(keys)));
            }catch(HoldSignal e){holds.add(new Hold(u.relativePath(),u.tree().getLineMap().getLineNumber(start(u,loc.tree)),e.getMessage()));}
            if(!target&&!ids.stream().filter(x->x.file.equals(u.relativePath())).toList().isEmpty())for(var i:imports)edit(u,i,"",edits);
        }
        return new Plan(holds.isEmpty()?List.copyOf(edits):List.of(),List.copyOf(holds),List.copyOf(ids));
    }

    private static List<Access> localReads(HistoricJavaAttribution.Unit u,Map<VariableElement,Local> declared,Local loc,boolean target,PropertyUses propertyUses){
        TreePath method=loc.p;
        while(method!=null&&!(method.getLeaf() instanceof MethodTree))method=method.getParentPath();
        if(method==null)fail("Not in a Java method");
        var reads=new ArrayList<Access>();
        Tree sameMethod=method.getLeaf();
        new TreePathScanner<Void,Void>(){
            @Override public Void visitIdentifier(IdentifierTree t,Void unused){
                var self=getCurrentPath();
                if(!loc.symbol.equals(u.trees().getElement(self)))return super.visitIdentifier(t,unused);
                var parent=self.getParentPath();var q=parent.getParentPath();
                if(!(parent.getLeaf() instanceof MemberSelectTree select)||select.getExpression()!=t||
                    !(q.getLeaf() instanceof MethodInvocationTree n)||n.getMethodSelect()!=select||
                    n.getArguments().size()!=1||!(u.trees().getElement(parent) instanceof ExecutableElement m))
                    fail("ModelData local escapes via an alias, assignment, argument or method reference");
                var select=(MemberSelectTree)parent.getLeaf();var n=(MethodInvocationTree)q.getLeaf();
                var m=(ExecutableElement)u.trees().getElement(parent);
                String name=select.getIdentifier().toString();
                for(var loop=q;loop!=null&&loop.getLeaf()!=sameMethod;loop=loop.getParentPath())
                    if(loop.getLeaf() instanceof LambdaExpressionTree||loop.getLeaf() instanceof ClassTree||loop.getLeaf() instanceof MethodTree)
                        fail("ModelData read escapes the immediate owning method");
                if(!(target?Set.of("has","get").contains(name)&&owned(u,m,NEW):
                    Set.of("hasProperty","getData").contains(name)&&(owned(u,m,OLD)||owned(u,m,MAP))))
                    fail("Mutation or unknown public model-data consumer");
                property(u,declared,new TreePath(q,n.getArguments().get(0)),propertyUses);
                reads.add(new Access(select,name));
                return super.visitIdentifier(t,unused);
            }
        }.scan(method,null);
        return List.copyOf(reads);
    }

    private static VariableElement property(HistoricJavaAttribution.Unit u,Map<VariableElement,Local> declared,TreePath p,PropertyUses propertyUses){
        p=unwrap(p);
        var e=u.trees().getElement(p);
        if(!(e instanceof VariableElement f)||!declared.containsKey(f)||!f.getModifiers().contains(Modifier.FINAL))
            fail("ModelProperty value is not a locally proved immutable declaration");
        var f=(VariableElement)e;var loc=declared.get(f);
        if(f.getKind()!=ElementKind.LOCAL_VARIABLE)fail("ModelProperty field can be observed before class initialization finishes");
        var method=enclosingMethod(loc.p);
        if(method==null||method!=enclosingMethod(p))fail("ModelProperty is captured from another method instead of owned here");
        if(loc.tree.getInitializer()==null)fail("ModelProperty lacks a fresh native initializer");
        var init=unwrap(new TreePath(loc.p,loc.tree.getInitializer()));
        if(!(init.getLeaf() instanceof NewClassTree n)||n.getClassBody()!=null||n.getEnclosingExpression()!=null||
            !n.getArguments().isEmpty()||!(u.trees().getElement(init) instanceof ExecutableElement ctor)||!owned(u,ctor,PROPERTY))
            fail("ModelProperty can run a predicate or custom virtual implementation");
        propertyUses.sites.computeIfAbsent(f,unused->Collections.newSetFromMap(new IdentityHashMap<>())).add(p.getLeaf());
        return f;
    }
    private static void requireClosedProperties(HistoricJavaAttribution.Unit u,Local loc,PropertyUses roles){
        TreePath root=loc.p;
        while(root!=null&&!(root.getLeaf() instanceof MethodTree))root=root.getParentPath();
        if(root==null)fail("Missing owning model-data method");
        new TreePathScanner<Void,Void>() {
            @Override public Void visitIdentifier(IdentifierTree t,Void ignored){
                var e=u.trees().getElement(getCurrentPath());
                if(e instanceof VariableElement f&&roles.sites.containsKey(f)&&!roles.sites.get(f).contains(t))
                    fail("Owned ModelProperty escapes its witnessed builder and reads");
                return super.visitIdentifier(t,ignored);
            }
        }.scan(root,null);
    }
    private static Call call(HistoricJavaAttribution.Unit u,TreePath p,String name,String owner,int argc){
        if(!(p.getLeaf() instanceof MethodInvocationTree t)||!t.getTypeArguments().isEmpty()||t.getArguments().size()!=argc||
            !(u.trees().getElement(new TreePath(p,t.getMethodSelect())) instanceof ExecutableElement m)||
            !m.getSimpleName().contentEquals(name)||!owned(u,m,owner))fail("Unproved native model-data call "+name);
        var t=(MethodInvocationTree)p.getLeaf();
        return new Call((ExecutableElement)u.trees().getElement(new TreePath(p,t.getMethodSelect())),p,t);
    }
    private static TreePath receiver(Call c){
        if(!(c.syntax.getMethodSelect() instanceof MemberSelectTree))fail("Native builder call lacks a direct receiver");
        var s=(MemberSelectTree)c.syntax.getMethodSelect();
        return unwrap(new TreePath(new TreePath(c.path,s),s.getExpression()));
    }
    private static boolean genuine(HistoricJavaAttribution.Unit u,TypeElement e,String name){
        return e.getQualifiedName().contentEquals(name)&&u.trees().getPath(e)==null;
    }
    private static boolean owned(HistoricJavaAttribution.Unit u,ExecutableElement m,String name){
        return m.getEnclosingElement() instanceof TypeElement e&&genuine(u,e,name);
    }
    private static void edit(HistoricJavaAttribution.Unit u,Tree t,String replacement,List<Edit> edits){
        int a=start(u,t),b=end(u,t);if(a<0||b<=a||b>u.source().length())fail("No exact span on original model-data source");
        edits.add(new Edit(u.relativePath(),u.sourceSha(),a,b,u.source().substring(a,b),replacement));
    }
    private static void editSuffix(HistoricJavaAttribution.Unit u,Tree t,String before,String after,List<Edit> edits){
        int b=end(u,t), a=b-before.length();
        if(a<0||b>u.source().length()||!u.source().substring(a,b).equals(before))fail("No exact model-data member token");
        edits.add(new Edit(u.relativePath(),u.sourceSha(),a,b,before,after));
    }
    private static Tree enclosingMethod(TreePath p){
        for(;p!=null;p=p.getParentPath())if(p.getLeaf() instanceof MethodTree)return p.getLeaf();
        return null;
    }
    private static TreePath unwrap(TreePath p){while(p.getLeaf() instanceof ParenthesizedTree t)p=new TreePath(p,t.getExpression());return p;}
    private static int start(HistoricJavaAttribution.Unit u,Tree t){return (int)u.trees().getSourcePositions().getStartPosition(u.tree(),t);}
    private static int end(HistoricJavaAttribution.Unit u,Tree t){return (int)u.trees().getSourcePositions().getEndPosition(u.tree(),t);}
    private static void fail(String why){throw new HoldSignal(why);}
}

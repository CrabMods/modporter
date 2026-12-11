package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;

/** Exact use of the Forge bucket constant only. No other FluidAttributes API is aliased. */
final class TypedFluidVolumeReview {
    private static final String OLD="net.minecraftforge.fluids.FluidAttributes";
    private static final String TARGET="net.minecraftforge.fluids.FluidType";
    private static final String FIELD="BUCKET_VOLUME";
    private static final Set<Modifier> CONSTANT=Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL);
    record Span(String path,String digest,int start,int end,String before,String after) {}
    record Site(String path,long start) {}
    record Hold(String path,long line,String reason) {}
    record Plan(List<Span> edits,List<Site> sites,List<Hold> holds) {}

    static Plan inspect(List<HistoricJavaAttribution.Unit> units,boolean target) {
        var spans=new ArrayList<Span>();
        var sites=new ArrayList<Site>();
        var holds=new ArrayList<Hold>();
        String owner=target?TARGET:OLD;
        for(var u:units){
            int beforeSites=sites.size();
            var imports=new ArrayList<Tree>();
            var authorizes=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var observed=new ArrayList<Tree>();
            boolean[] importedStatic={false};
            new TreePathScanner<Void,Void>(){
                @Override public Void visitImport(ImportTree tree,Void unused){
                    var name=tree.getQualifiedIdentifier();
                    var path=new TreePath(getCurrentPath(),name);
                    if(tree.isStatic()&&name instanceof MemberSelectTree member){
                        var container=new TreePath(path,member.getExpression());
                        var e=u.trees().getElement(container);
                        if(nativeType(u,e,owner)){
                            if(!member.getIdentifier().contentEquals(FIELD)||!exactNativeField((TypeElement)e,owner,u))
                                hold(u,holds,name,"Only the explicit native BUCKET_VOLUME static import is supported");
                            else{
                                importedStatic[0]=true;
                                imports.add(name);
                                if(!target) edit(u,spans,holds,member.getExpression(),OLD,TARGET);
                            }
                            return null;
                        }
                    }else if(!tree.isStatic()&&nativeType(u,u.trees().getElement(path),owner)){
                        imports.add(name);
                        if(!target) edit(u,spans,holds,name,OLD,TARGET);
                        return null;
                    }
                    return super.visitImport(tree,unused);
                }

                @Override public Void visitMemberSelect(MemberSelectTree tree,Void unused) {
                    var path=getCurrentPath();
                    var e=u.trees().getElement(path);
                    if(nativeField(u,e,owner)) {
                        var qualifier=tree.getExpression();
                        var q=u.trees().getElement(new TreePath(path,qualifier));
                        if(!nativeType(u,q,owner)){
                            hold(u,holds,tree,"Bucket constant receiver is not the exact native type name; a valued qualifier may execute");
                        }else{
                            authorizes.add(qualifier);
                            sites.add(new Site(u.relativePath(),start(u,tree)));
                            if(!target){
                                var fq=qualifier instanceof MemberSelectTree;
                                edit(u,spans,holds,qualifier,fq?OLD:"FluidAttributes",fq?TARGET:"FluidType");
                            }
                        }
                    }else if(nativeType(u,e,owner))observed.add(tree);
                    return super.visitMemberSelect(tree,unused);
                }

                @Override public Void visitIdentifier(IdentifierTree tree,Void unused) {
                    var e=u.trees().getElement(getCurrentPath());
                    if(nativeField(u,e,owner)){
                        if(!importedStatic[0])
                            hold(u,holds,tree,"Unqualified bucket constant is not an explicit native static import");
                        else sites.add(new Site(u.relativePath(),start(u,tree)));
                    }else if(nativeType(u,e,owner))observed.add(tree);
                    return super.visitIdentifier(tree,unused);
                }
            }.scan(u.tree(),null);
            if(!target&&sites.size()==beforeSites&&!imports.isEmpty())
                hold(u,holds,imports.get(0),"No native bucket constant use authorizes changing the old fluid import");
            for(var t:observed)if(!authorizes.contains(t))
                hold(u,holds,t,"This native fluid class is also used outside the exact bucket constant contract");
        }
        return new Plan(List.copyOf(spans),List.copyOf(sites),List.copyOf(holds));
    }

    private static boolean nativeType(HistoricJavaAttribution.Unit u,Element element,String authority){
        return element instanceof TypeElement t&&t.getQualifiedName().contentEquals(authority)&&u.trees().getPath(t)==null;
    }

    private static boolean nativeField(HistoricJavaAttribution.Unit u,Element element,String authority){
        return element instanceof VariableElement v&&v.getKind()==ElementKind.FIELD&&v.getSimpleName().contentEquals(FIELD)&&
            nativeType(u,v.getEnclosingElement(),authority)&&v.asType().getKind()==TypeKind.INT&&
            v.getModifiers().containsAll(CONSTANT)&&Integer.valueOf(1000).equals(v.getConstantValue());
    }

    private static boolean exactNativeField(TypeElement type,String authority,HistoricJavaAttribution.Unit u){
        return type.getEnclosedElements().stream().anyMatch(e->nativeField(u,e,authority));
    }

    private static void edit(HistoricJavaAttribution.Unit u,List<Span> edits,List<Hold> holds,Tree original,String before,String after){
        long a=start(u,original);
        long b=u.trees().getSourcePositions().getEndPosition(u.tree(),original);
        if(a<0||b<a||b>u.source().length()||!u.source().substring((int)a,(int)b).equals(before)){
            hold(u,holds,original,"The exact original fluid constant source span cannot be replayed");
            return;
        }
        edits.add(new Span(u.relativePath(),u.sourceSha(),(int)a,(int)b,before,after));
    }

    private static long start(HistoricJavaAttribution.Unit u,Tree tree) {
        return u.trees().getSourcePositions().getStartPosition(u.tree(),tree);
    }

    private static void hold(HistoricJavaAttribution.Unit u,List<Hold> refusals,Tree tree,String reason) {
        refusals.add(new Hold(u.relativePath(),u.tree().getLineMap().getLineNumber(start(u,tree)),reason));
    }
}

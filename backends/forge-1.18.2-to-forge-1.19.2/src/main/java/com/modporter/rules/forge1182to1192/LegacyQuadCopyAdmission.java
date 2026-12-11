package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.util.Elements;
import java.util.*;

/** Read-only attributed use census. Caller must authenticate Javac inputs. */
final class LegacyQuadCopyAdmission {
    static final String LEGACY="net.minecraftforge.client.model.QuadTransformer";
    static final String COMPAT="com.modporter.compat.forge1192.renderquads.LegacyBlockQuadCopies";
    record Span(long start, long end) {}
    record Plan(List<Span> oldTypeTokens, List<Span> oldImports, List<Integer> callCounts, boolean onlySupportedSourceUses) {}
    record FilePlan(String file, String sha, Plan plan) {}

    static List<FilePlan> inspectProject(List<HistoricJavaAttribution.Unit> units, boolean target) {
        List<FilePlan> result=new ArrayList<>();
        if(!units.isEmpty()){
            var sample=units.get(0);
            for(String peer:List.of("com.mojang.math.Transformation",
                    "com.mojang.blaze3d.vertex.DefaultVertexFormat",
                    "net.minecraft.client.renderer.block.model.BakedQuad",
                    target ? "net.minecraftforge.client.model.IQuadTransformer" : LEGACY)){
                TypeElement type=sample.elements().getTypeElement(peer);
                if(type==null || sample.trees().getPath(type)!=null)
                    throw new IllegalArgumentException("Missing binary quad authority or source-owned native peer: "+peer);
            }
        }
        for (var u:units) {
            if(!target && u.elements().getTypeElement(COMPAT)!=null) throw new IllegalArgumentException("Embedded or already migrated quad helper class");
            Plan plan=inspect(u.tree(),u.trees(),u.elements(),u.source(),target);
            if(!plan.onlySupportedSourceUses() || !plan.oldTypeTokens().isEmpty())result.add(new FilePlan(u.relativePath(),u.sourceSha(),plan));
        }
        return List.copyOf(result);
    }
    private static final java.util.regex.Pattern VAR_LOCAL=java.util.regex.Pattern.compile("\\s*var\\s+([A-Za-z_$][A-Za-z\\d_$]*)\\s*=\\s*");

    static Plan inspect(CompilationUnitTree unit,Trees trees,Elements elements, String exactSource, boolean target) {
        String api=target?COMPAT:LEGACY;
        TypeElement legacy=elements.getTypeElement(api);
        if(legacy==null || trees.getPath(legacy)!=null)return new Plan(List.of(),List.of(),List.of(),false);
        Map<Element,TreePath> local=new LinkedHashMap<>();
        Map<Element,Integer> acceptedCalls=new HashMap<>();
        Set<Element> rejected=new HashSet<>();
        List<Span> edits=new ArrayList<>(), imports=new ArrayList<>();
        var loc=trees.getSourcePositions();
        final boolean[] otherTypeUse={false};
        Set<Tree> classifiedTypeTokens=Collections.newSetFromMap(new IdentityHashMap<>());
        new TreePathScanner<Void,Void>() {
            private boolean exactVar(VariableTree t,NewClassTree init){
                long s=loc.getStartPosition(unit,t), e=loc.getStartPosition(unit,init);
                if(s<0||e<=s||e>exactSource.length())return false;
                var m=VAR_LOCAL.matcher(exactSource.substring(Math.toIntExact(s),Math.toIntExact(e)));
                return m.matches() && t.getName().contentEquals(m.group(1));
            }
            @Override public Void visitVariable(VariableTree t,Void unused) {
                TreePath p=getCurrentPath();
                Element v=trees.getElement(p);
                if(v!=null && v.getKind()==ElementKind.LOCAL_VARIABLE && t.getInitializer() instanceof NewClassTree init
                     && init.getClassBody()==null && init.getTypeArguments().isEmpty() && init.getArguments().size()==1
                     && exactVar(t,init)){

                    TreePath initializer=new TreePath(p,init);
                    Element ctor=trees.getElement(initializer);
                    if(ctor instanceof ExecutableElement e && e.getKind()==ElementKind.CONSTRUCTOR &&
                        e.getEnclosingElement().equals(legacy) && e.getParameters().size()==1 &&
                        declared(e.getParameters().get(0),"com.mojang.math.Transformation") &&
                        declared(v,api)){
                        local.put(v,initializer);classifiedTypeTokens.add(init.getIdentifier());
                        // Javac attributes a source var to its inferred native type tree.
                        // Only pre-approved declarations have their compiler-synthesized tree ignored.
                        Tree inferred=t.getType();
                        if(inferred!=null) {
                            long begin=loc.getStartPosition(unit,inferred), end=loc.getEndPosition(unit,inferred);
                            if(begin==javax.tools.Diagnostic.NOPOS && end==javax.tools.Diagnostic.NOPOS)
                                classifiedTypeTokens.add(inferred);
                        }
                    }
                }
                return super.visitVariable(t,unused);
            }
        }.scan(unit,null);
        new TreePathScanner<Void,Void>() {
            void use(Tree node) {
                Element e=trees.getElement(getCurrentPath());
                if(e==null)return;
                if(e.equals(legacy) && !classifiedTypeTokens.contains(node)) {
                    TreePath p=getCurrentPath().getParentPath();
                    if(!(p!=null && p.getLeaf() instanceof ImportTree it && !it.isStatic() && it.getQualifiedIdentifier()==node))
                        otherTypeUse[0]=true;
                }
                if(!local.containsKey(e))return;
                if(executionScope(local.get(e))!=executionScope(getCurrentPath())){
                    rejected.add(e);return;
                }
                TreePath p=getCurrentPath().getParentPath();
                if(p!=null && p.getLeaf() instanceof MemberSelectTree field && field.getExpression()==node) {
                    TreePath invocation=p.getParentPath();
                    if(invocation!=null && invocation.getLeaf() instanceof MethodInvocationTree call && call.getMethodSelect()==field &&
                       call.getArguments().size()==1 && call.getTypeArguments().isEmpty() &&
                       trees.getElement(invocation) instanceof ExecutableElement m && m.getEnclosingElement().equals(legacy) &&
                       m.getSimpleName().contentEquals("processMany") && m.getParameters().size()==1 &&
                       declared(m.getParameters().get(0),"java.util.List") && declared(m,"java.util.List")){
                        acceptedCalls.merge(e,1,Integer::sum);return;
                    }
                }
                rejected.add(e);
            }
            @Override public Void visitIdentifier(IdentifierTree t,Void u){use(t); return super.visitIdentifier(t,u);}
            @Override public Void visitMemberSelect(MemberSelectTree t,Void u){use(t); return super.visitMemberSelect(t,u);}
        }.scan(unit,null);
        List<Integer> counts=new ArrayList<>();
        for(var e:local.entrySet()){
            if(rejected.contains(e.getKey()) || !acceptedCalls.containsKey(e.getKey()))return new Plan(List.of(),List.of(),List.of(),false);
            NewClassTree n=(NewClassTree)e.getValue().getLeaf();
            Tree t=n.getIdentifier();
            long start=loc.getStartPosition(unit,t), end=loc.getEndPosition(unit,t);
            if(start<0||end<=start)return new Plan(List.of(),List.of(),List.of(),false);
            edits.add(new Span(start,end));
            counts.add(acceptedCalls.get(e.getKey()));
        }
        if (otherTypeUse[0]) return new Plan(List.of(),List.of(),List.of(),false);
        if (!edits.isEmpty()) for (ImportTree it:unit.getImports()) {
            if (it.isStatic()||!it.getQualifiedIdentifier().toString().equals(LEGACY))continue;
            var root=new TreePath(unit);
            var name=new TreePath(new TreePath(root,it),it.getQualifiedIdentifier());
            if(!legacy.equals(trees.getElement(name)))return new Plan(List.of(),List.of(),List.of(),false);
            long start=loc.getStartPosition(unit,it),end=loc.getEndPosition(unit,it);
            if(start<0||end<=start||end>exactSource.length())return new Plan(List.of(),List.of(),List.of(),false);
            String span=exactSource.substring(Math.toIntExact(start),Math.toIntExact(end));
            if(!span.matches("import[ \\t]+"+java.util.regex.Pattern.quote(LEGACY)+"[ \\t]*;"))return new Plan(List.of(),List.of(),List.of(),false);
            imports.add(new Span(start,end));
        }
        return new Plan(List.copyOf(edits),List.copyOf(imports),List.copyOf(counts),true);
    }

    private static Tree executionScope(TreePath path) {
        for (var p=path;p!=null;p=p.getParentPath()) {
            var t=p.getLeaf();
            if (t instanceof LambdaExpressionTree || t instanceof MethodTree || t instanceof ClassTree) return t;
        }
        return null;
    }

    private static boolean declared(Element e,String name) {
        var t=e instanceof ExecutableElement method?method.getReturnType():e.asType();
        return t instanceof DeclaredType declared &&
               declared.asElement() instanceof TypeElement owner &&
               owner.getQualifiedName().contentEquals(name);
    }
}

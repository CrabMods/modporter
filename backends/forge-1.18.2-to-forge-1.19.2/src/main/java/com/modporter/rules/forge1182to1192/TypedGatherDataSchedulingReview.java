package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import java.util.*;

/** Original Java proof for scheduling sites the original simple-type rule cannot see.
 * This is evidence only. A configured writer must additionally admit the exact historically
 * named producer artifacts, original callback path, receiver lifetime and per-provider run semantics.
 */
final class TypedGatherDataSchedulingReview {
    private TypedGatherDataSchedulingReview() {}
    private static final String GENERATOR="net.minecraft.data.DataGenerator";
    private static final String PROVIDER="net.minecraft.data.DataProvider";
    private static final String EVENT="net.minecraftforge.forge.event.lifecycle.GatherDataEvent";

    record Site(int at,String local,String provider,String getNameProof,String state,ExecutableElement callback) {}
    static List<Site> review(HistoricJavaAttribution.Unit u) {
        var out = new ArrayList<Site>();
        new TreePathScanner<Void,Void>() {
            @Override public Void visitMethodInvocation(MethodInvocationTree call,Void unused) {
                var p=getCurrentPath();
                var m=u.trees().getElement(p);
                if (!(call.getMethodSelect() instanceof MemberSelectTree sel) ||
                    !member(u,m,GENERATOR,"addProvider",List.of(PROVIDER)) ||
                    call.getArguments().size()!=1 || !(sel.getExpression() instanceof IdentifierTree useId))
                    return super.visitMethodInvocation(call,unused);

                var ownerPath=new TreePath(p,sel);
                var actual=u.trees().getElement(new TreePath(ownerPath,useId));
                if (actual==null || actual.getKind()!=ElementKind.LOCAL_VARIABLE)
                    return super.visitMethodInvocation(call,unused);
                var declaration=u.trees().getPath(actual);
                if (declaration==null|| !(declaration.getLeaf() instanceof VariableTree v) ||
                    declaration.getCompilationUnit()!=u.tree() ||
                    !(v.getInitializer() instanceof MethodInvocationTree init) ||
                    !(init.getMethodSelect() instanceof MemberSelectTree producer) ||
                    !member(u,u.trees().getElement(new TreePath(declaration,init)),EVENT,"getGenerator",List.of()) ||
                    !nativeType(u,actual.asType(),GENERATOR))
                    return super.visitMethodInvocation(call,unused);
                if(!newAliasHeader(u,v,init))return super.visitMethodInvocation(call,unused);
                // Inferred javac trees no longer reliably print 'var' after analyze. The original AST
                // token positions for the declaration's actual source are checked by consumers, not guessed from toString.
                var eventUse=new TreePath(new TreePath(new TreePath(declaration,init),producer),producer.getExpression());
                var eventArgument=u.trees().getElement(eventUse);
                if (!(producer.getExpression() instanceof IdentifierTree) || eventArgument==null ||
                    eventArgument.getKind()!=ElementKind.PARAMETER || !nativeType(u,eventArgument.asType(),EVENT))
                    return super.visitMethodInvocation(call,unused);
                var parent=p.getParentPath();
                int at=(int)u.trees().getSourcePositions().getStartPosition(u.tree(),call.getArguments().get(0));
                var info=provider(u,new TreePath(p,call.getArguments().get(0)));
                String state=parent!=null && parent.getLeaf().getKind()==Tree.Kind.EXPRESSION_STATEMENT ?
                    (everAssigned(u,actual)?"HOLD_GENERATOR_REASSIGNED":
                    (info.nameProof().isEmpty()?"HOLD_PROVIDER_NAME_NOT_CLOSED":"HOLD_REQUIRE_ACTUAL_STOCK_CALLBACK")) :
                    "HOLD_NOT_STATEMENT";
                var definition=u.trees().getPath(eventArgument);
                var container=definition==null?null:definition.getParentPath();
                if(container!=null && container.getLeaf() instanceof MethodTree
                   && u.trees().getElement(container) instanceof ExecutableElement method)
                    out.add(new Site(at,v.getName().toString(),info.provider(),info.nameProof(),state,method));
                return super.visitMethodInvocation(call,unused);
            }
        }.scan(u.tree(),null);
        return List.copyOf(out);
    }

    // These are only the two spelling gaps in the existing ForgeDataProviders pass.
    private static boolean newAliasHeader(HistoricJavaAttribution.Unit u,VariableTree declaration,Tree initializer) {
        var positions=u.trees().getSourcePositions();
        long s=positions.getStartPosition(u.tree(),declaration), end=positions.getStartPosition(u.tree(),initializer);
        return s>=0 && end>s && end<=u.source().length() &&
            u.source().substring((int)s,(int)end).matches("\\s*(?:final\\s+)?(?:var|net\\.minecraft\\.data\\.DataGenerator)\\s+"+
                java.util.regex.Pattern.quote(declaration.getName().toString())+"\\s*=\\s*");
    }

    private record Provider(String provider,String nameProof) {}
    private static Provider provider(HistoricJavaAttribution.Unit u, TreePath arg) {
        var candidate=arg;
        if(arg.getLeaf() instanceof IdentifierTree) {
            var e=u.trees().getElement(arg);
            var d=e==null?null:u.trees().getPath(e);
            if(e==null || e.getKind()!=ElementKind.LOCAL_VARIABLE || d==null ||
               !(d.getLeaf() instanceof VariableTree v) || v.getInitializer()==null || everAssigned(u,e))
                return new Provider("","");
            candidate=new TreePath(d,v.getInitializer());
        }
        if(!(candidate.getLeaf() instanceof NewClassTree constructed) || constructed.getClassBody()!=null ||
            !(u.trees().getTypeMirror(candidate) instanceof DeclaredType dt) || !(dt.asElement() instanceof TypeElement type))
            return new Provider("","");
        var names=u.elements().getAllMembers(type).stream().filter(e->e.getKind()==ElementKind.METHOD &&
              e.getSimpleName().contentEquals("getName") && ((ExecutableElement)e).getParameters().isEmpty()).toList();
        if(names.size()!=1) return new Provider(type.getQualifiedName().toString(),"");
        var name=names.get(0);
        var authored=u.trees().getPath(name);
        if(authored!=null && authored.getLeaf() instanceof MethodTree md && md.getBody()!=null &&
           md.getBody().getStatements().size()==1 &&
           md.getBody().getStatements().get(0) instanceof ReturnTree ret &&
           ret.getExpression() instanceof LiteralTree literal && literal.getValue() instanceof String string)
            return new Provider(type.getQualifiedName().toString(),"exact authored String literal return");
        // Pinned old/new method-implementation parity, not a guessed declaration name.
        var owner=owner(name.getEnclosingElement());
        if(authored==null && (owner.equals("net.minecraft.data.loot.LootTableProvider") ||
                             owner.equals("net.minecraft.data.recipes.RecipeProvider")))
            return new Provider(type.getQualifiedName().toString(),"pinned two-version literal owner "+owner);
        return new Provider(type.getQualifiedName().toString(),"");
    }

    private static boolean everAssigned(HistoricJavaAttribution.Unit u, Element binding) {
        var scan = new TreePathScanner<Boolean,Void>() {
            @Override public Boolean reduce(Boolean a,Boolean b) {return Boolean.TRUE.equals(a)||Boolean.TRUE.equals(b);}
            private boolean same(Tree operand){
                return binding.equals(u.trees().getElement(new TreePath(getCurrentPath(),operand)));
            }
            @Override public Boolean visitAssignment(AssignmentTree node,Void x) {
                return same(node.getVariable())||Boolean.TRUE.equals(super.visitAssignment(node,x));
            }
            @Override public Boolean visitCompoundAssignment(CompoundAssignmentTree node,Void x) {
                return same(node.getVariable())||Boolean.TRUE.equals(super.visitCompoundAssignment(node,x));
            }
        };
        return Boolean.TRUE.equals(scan.scan(u.tree(),null));
    }

    private static boolean member(HistoricJavaAttribution.Unit u,Element e,String owner,String name,List<String> params) {
        return e instanceof ExecutableElement m && m.getSimpleName().contentEquals(name) &&
            owner(m.getEnclosingElement()).equals(owner) && u.trees().getPath(e)==null &&
            !m.getModifiers().contains(Modifier.STATIC) &&
            m.getParameters().stream().map(x->u.types().erasure(x.asType()).toString()).toList().equals(params);
    }
    private static boolean nativeType(HistoricJavaAttribution.Unit u,javax.lang.model.type.TypeMirror t,String n) {
        return t instanceof DeclaredType dt && owner(dt.asElement()).equals(n) && u.trees().getPath(dt.asElement())==null;
    }
    private static String owner(Element e) {return e instanceof TypeElement t?t.getQualifiedName().toString():"";}
}

package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;

import static com.modporter.rules.forge1182to1192.TypedCommittedBlockRoundTrip.*;

/** A state is not proof of registration. Check each incoming local independently on both graphs. */
final class TypedFrozenBlockState {
    private static final String BLOCK = "net.minecraft.world.level.block.Block";
    private static final String STATE = "net.minecraft.world.level.block.state.BlockState";
    private static final String BASE = "net.minecraft.world.level.block.state.BlockBehaviour.BlockStateBase";
    private static final String CONFIG = "net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration";
    private static final String TARGET = CONFIG + ".TargetBlockState";
    private static final String LOCATION = "net.minecraft.resources.ResourceLocation";
    private static final String OPTIONAL = "java.util.Optional";
    private static final String HOLDER = "net.minecraft.core.Holder";
    private static final String FORGE = "net.minecraftforge.registries.IForgeRegistry";

    private TypedFrozenBlockState() {}

    static TypedPrivateBlockFlow.Proof inspect(HistoricJavaAttribution.Unit u, TreePath site, ExpressionTree value) {
        if (!(value instanceof IdentifierTree) || !(binding(u,value) instanceof VariableElement variable) ||
            !exact(u,variable.asType(),BLOCK) || !stringUse(u,site)) return null;
        var method = enclosing(u,site);
        if (method == null || !variable.getEnclosingElement().equals(method) ||
            !(method.getEnclosingElement() instanceof TypeElement host) ||
            host.getNestingKind()!=NestingKind.TOP_LEVEL || !host.getTypeParameters().isEmpty() ||
            host.getKind()!=ElementKind.CLASS || !plain(method)) return null;
        for (var s=u.trees().getScope(site);s!=null;s=s.getEnclosingScope())
            for (var e:s.getLocalElements()) if (e.getSimpleName().contentEquals("net") ||
                e.getSimpleName().contentEquals("java")) return null;
        for (var e:u.elements().getAllMembers(host)) if (e.getSimpleName().contentEquals("net") ||
            e.getSimpleName().contentEquals("java")) return null;
        if (variable.getKind()==ElementKind.LOCAL_VARIABLE) {
            String edge = origin(u,site,variable);
            return edge == null ? null : new TypedPrivateBlockFlow.Proof(List.of(edge),List.of());
        }
        if (variable.getKind()!=ElementKind.PARAMETER || !method.getModifiers().contains(Modifier.PRIVATE) ||
            host.getEnclosedElements().stream().filter(e -> e.getKind()==ElementKind.METHOD &&
                e.getSimpleName().contentEquals(method.getSimpleName())).count()!=1) return null;
        int index = method.getParameters().indexOf(variable);
        if (index < 0) return null;
        class Calls extends TreePathScanner<Void,Void> {
            boolean ok=true;
            final List<TreePath> paths=new ArrayList<>();
            @Override public Void visitAssignment(AssignmentTree t,Void unused) {
                if (variable.equals(binding(u,bare(t.getVariable())))) ok=false;
                return super.visitAssignment(t,unused);
            }
            @Override public Void visitMemberReference(MemberReferenceTree t,Void unused) {
                if (t.getName().contentEquals(method.getSimpleName())) {
                    var el=u.trees().getElement(getCurrentPath());
                    if (!(el instanceof ExecutableElement) || el.equals(method)) ok=false;
                }
                return super.visitMemberReference(t,unused);
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree c,Void unused) {
                var select=c.getMethodSelect();
                var name=select instanceof IdentifierTree id ? id.getName() :
                    select instanceof MemberSelectTree s ? s.getIdentifier() : null;
                if (name!=null && name.contentEquals(method.getSimpleName())) {
                    var el=u.trees().getElement(getCurrentPath());
                    if (!(el instanceof ExecutableElement)) ok=false;
                    else if (el.equals(method)) {
                        if (select instanceof MemberSelectTree m && !host.equals(binding(u,m.getExpression())) ||
                            !c.getTypeArguments().isEmpty() || c.getArguments().size()!=method.getParameters().size())
                            ok=false;
                        else paths.add(getCurrentPath());
                    }
                }
                return super.visitMethodInvocation(c,unused);
            }
        }
        var scan=new Calls();
        scan.scan(u.tree(),null);
        if (!scan.ok || scan.paths.isEmpty() || scan.paths.size()>128) return null;
        var edges=new ArrayList<String>();
        var methods=new LinkedHashSet<TypedPrivateBlockFlow.Range>();
        for (var call:scan.paths) {
            var source=enclosing(u,call);
            if (source==null || source.equals(method) || !plain(source) || !host.equals(source.getEnclosingElement()))
                return null;
            var arg=((MethodInvocationTree)call.getLeaf()).getArguments().get(index);
            if (!(arg instanceof IdentifierTree) || !(binding(u,arg) instanceof VariableElement incoming) ||
                incoming.getKind()!=ElementKind.LOCAL_VARIABLE || !exact(u,incoming.asType(),BLOCK)) return null;
            String path=origin(u,call,incoming);
            if (path==null) return null;
            var tree=u.trees().getTree(source);
            if (tree==null || tree.getBody()==null) return null;
            int first=position(u,tree,false),last=position(u,tree,true);
            if (first<0 || last<=first || last>u.source().length()) return null;
            methods.add(new TypedPrivateBlockFlow.Range(first,last));
            edges.add(path+"->"+method.getSimpleName()+":"+method.asType()+"@"+index);
        }
        return new TypedPrivateBlockFlow.Proof(List.copyOf(edges),List.copyOf(methods));
    }

    static boolean stockNullGuard(HistoricJavaAttribution.Unit u,MethodInvocationTree check) {
        return member(u,check,"java.util.Objects","requireNonNull",1) &&
            (check.getMethodSelect() instanceof IdentifierTree ||
                check.getMethodSelect() instanceof MemberSelectTree m && binding(u,m.getExpression()) instanceof TypeElement);
    }

    private static boolean stringUse(HistoricJavaAttribution.Unit u,TreePath site) {
        var parent=site.getParentPath();
        if (parent.getLeaf() instanceof BinaryTree concat && concat.getKind()==Tree.Kind.PLUS &&
            concat.getRightOperand()==site.getLeaf() && concat.getLeftOperand() instanceof LiteralTree literal &&
            literal.getValue() instanceof String && exact(u,type(u,concat),"java.lang.String")) return true;
        if (!(parent.getLeaf() instanceof MethodInvocationTree checked) || !stockNullGuard(u,checked) ||
            checked.getArguments().get(0)!=site.getLeaf() || !exact(u,type(u,checked),LOCATION)) return false;
        var p=parent.getParentPath();
        return p.getLeaf() instanceof MemberSelectTree select && select.getExpression()==checked &&
            p.getParentPath().getLeaf() instanceof MethodInvocationTree call && call.getMethodSelect()==select &&
            member(u,call,LOCATION,"toString",0) && exact(u,type(u,call),"java.lang.String");
    }

    private static ExpressionTree bare(ExpressionTree e) {
        while (e instanceof ParenthesizedTree p) e=p.getExpression();
        return e;
    }

    private static ExecutableElement enclosing(HistoricJavaAttribution.Unit u,TreePath site) {
        for (var p=site;p!=null;p=p.getParentPath()) {
            if (p.getLeaf() instanceof LambdaExpressionTree || p.getLeaf() instanceof ClassTree) return null;
            if (p.getLeaf() instanceof MethodTree) return u.trees().getElement(p) instanceof ExecutableElement e ? e:null;
        }
        return null;
    }

    private static boolean plain(ExecutableElement method) {
        return method.getKind()==ElementKind.METHOD && !method.isVarArgs() && method.getTypeParameters().isEmpty() &&
            method.getModifiers().contains(Modifier.STATIC) && method.getAnnotationMirrors().isEmpty();
    }

    private static boolean field(HistoricJavaAttribution.Unit u,MemberSelectTree read,String declaring,String key) {
        return read.getIdentifier().contentEquals(key) && binding(u,read) instanceof VariableElement f &&
            f.getKind()==ElementKind.FIELD && !f.getModifiers().contains(Modifier.STATIC) &&
            f.getModifiers().contains(Modifier.FINAL) && owner(u,f,declaring);
    }

    private static String origin(HistoricJavaAttribution.Unit u,TreePath site,VariableElement block) {
        var p=site;
        while (p!=null && !(p.getLeaf() instanceof BlockTree)) {
            if (p.getLeaf() instanceof LambdaExpressionTree || p.getLeaf() instanceof ClassTree) return null;
            p=p.getParentPath();
        }
        if (p==null || p.getParentPath()==null || !(p.getParentPath().getLeaf() instanceof EnhancedForLoopTree loop) ||
            loop.getStatement()!=p.getLeaf() || !(loop.getExpression() instanceof MemberSelectTree list) ||
            !field(u,list,CONFIG,"targetStates") || !(list.getExpression() instanceof IdentifierTree) ||
            !exact(u,type(u,list.getExpression()),CONFIG) ||
            !(binding(u,loop.getVariable()) instanceof VariableElement entry) || !exact(u,entry.asType(),TARGET)) return null;
        var seq=((BlockTree)p.getLeaf()).getStatements();
        if (seq.size()<3 || seq.size()>4) return null;
        ExpressionTree init;
        if (seq.get(0) instanceof VariableTree variable && block.equals(binding(u,variable))) {
            init=variable.getInitializer();
        } else if (seq.get(0) instanceof ExpressionStatementTree expr && expr.getExpression() instanceof AssignmentTree a &&
            a.getVariable() instanceof IdentifierTree && block.equals(binding(u,a.getVariable()))) {
            init=a.getExpression();
        } else return null;
        if (!(init instanceof MethodInvocationTree read) || !member(u,read,BASE,"getBlock",0) ||
            !exact(u,type(u,read),BLOCK) || !(read.getMethodSelect() instanceof MemberSelectTree selected) ||
            !(selected.getExpression() instanceof MemberSelectTree state) || !field(u,state,TARGET,"state") ||
            !exact(u,type(u,state),STATE) || !(state.getExpression() instanceof IdentifierTree) ||
            !entry.equals(binding(u,state.getExpression()))) return null;
        if (!bound(u,seq.get(1),block)) return null;
        var top=site;
        while (top.getParentPath()!=null && top.getParentPath().getLeaf()!=p.getLeaf()) top=top.getParentPath();
        int slot=seq.indexOf(top.getLeaf());
        if (slot<2) return null;
        class Reassignment extends TreePathScanner<Void,Void> {
            boolean rebound;
            @Override public Void visitAssignment(AssignmentTree a, Void unused) {
                if (block.equals(binding(u,bare(a.getVariable())))) rebound=true;
                return super.visitAssignment(a,unused);
            }
        }
        var check=new Reassignment();
        for (int i=2;i<seq.size();i++) check.scan(new TreePath(p,seq.get(i)),null);
        if (check.rebound) return null;
        var caller=enclosing(u,site);
        if (caller==null) return null;
        return caller.getEnclosingElement()+"#"+caller.getSimpleName()+":"+caller.asType()+
            "/"+entry.getSimpleName()+"/"+block.getSimpleName()+"/"+slot;
    }

    private static boolean bound(HistoricJavaAttribution.Unit u,StatementTree branch,VariableElement v) {
        if (!(branch instanceof IfTree test) || test.getElseStatement()!=null ||
            !(test.getThenStatement() instanceof ContinueTree next) || next.getLabel()!=null ||
            !(bare(test.getCondition()) instanceof MethodInvocationTree empty) ||
            !member(u,empty,OPTIONAL,"isEmpty",0) ||
            !(empty.getMethodSelect() instanceof MemberSelectTree a) ||
            !(a.getExpression() instanceof MethodInvocationTree filter) ||
            !member(u,filter,OPTIONAL,"filter",1) ||
            !(filter.getArguments().get(0) instanceof MemberReferenceTree ref) ||
            !(binding(u,ref) instanceof ExecutableElement target) || !owner(u,target,HOLDER) ||
            !target.getSimpleName().contentEquals("isBound") || !target.getParameters().isEmpty() ||
            !(binding(u,ref.getQualifierExpression()) instanceof TypeElement h) || !exact(u,h.asType(),HOLDER) ||
            !(filter.getMethodSelect() instanceof MemberSelectTree b) ||
            !(b.getExpression() instanceof MethodInvocationTree lookup) || !member(u,lookup,FORGE,"getHolder",1) ||
            !(lookup.getMethodSelect() instanceof MemberSelectTree c) || !nativeRegistry(u,c.getExpression())) return false;
        var arg=lookup.getArguments().get(0);
        return arg instanceof IdentifierTree && v.equals(binding(u,arg));
    }
}

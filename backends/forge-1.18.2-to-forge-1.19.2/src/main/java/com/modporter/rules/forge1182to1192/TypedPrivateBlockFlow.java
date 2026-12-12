package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;
import static com.modporter.rules.forge1182to1192.TypedCommittedBlockRoundTrip.*;

/**
 * Proof for one Block parameter. The declaring class is top-level; a private static method
 * is not inherited, so its entire Java invocation surface is in this compilation unit.
 * Nestmates, references and late materialization are refused, not counted as direct edges.
 */
final class TypedPrivateBlockFlow {
    private static final String BLOCK = "net.minecraft.world.level.block.Block";
    private static final String KEY = "net.minecraft.resources.ResourceLocation";
    private static final String OBJECTS = "java.util.Objects";

    record Range(int start, int end) {
        boolean contains(long position) { return start <= position && position < end; }
    }
    record Proof(List<String> edges, List<Range> protectedMethods) {}

    private final HistoricJavaAttribution.Unit unit;
    private final TypeElement owner;
    private final Set<VariableElement> active = new HashSet<>(), proven = new HashSet<>();
    private final List<String> edges = new ArrayList<>();
    private final Set<Range> ranges = new LinkedHashSet<>();

    private TypedPrivateBlockFlow(HistoricJavaAttribution.Unit unit, TypeElement owner) {
        this.unit = unit;
        this.owner = owner;
    }

    static Proof inspect(HistoricJavaAttribution.Unit u, TreePath site, ExpressionTree block) {
        if (!(block instanceof IdentifierTree) || !(binding(u,block) instanceof VariableElement formal) ||
            formal.getKind() != ElementKind.PARAMETER || !exact(u,formal.asType(),BLOCK) ||
            !(formal.getEnclosingElement() instanceof ExecutableElement callee) ||
            !(callee.getEnclosingElement() instanceof TypeElement host) || host.getNestingKind()!=NestingKind.TOP_LEVEL ||
            host.getKind()!=ElementKind.CLASS || !host.getTypeParameters().isEmpty() ||
            !callee.equals(enclosing(u,site)) || !stringUse(u,site)) return null;
        for (var s=u.trees().getScope(site);s!=null;s=s.getEnclosingScope())
            for (var e:s.getLocalElements()) if (e.getSimpleName().contentEquals("net")) return null;
        for (var e:u.elements().getAllMembers(host)) if (e.getSimpleName().contentEquals("net")) return null;
        var flow = new TypedPrivateBlockFlow(u,host);
        if (!flow.prove(formal)) return null;
        return new Proof(List.copyOf(flow.edges),List.copyOf(flow.ranges));
    }

    private static boolean stringUse(HistoricJavaAttribution.Unit u, TreePath site) {
        // Require a stock value projection, not an identity comparison of ResourceLocations.
        var parent = site.getParentPath();
        if (!(parent.getLeaf() instanceof MethodInvocationTree checked) ||
            !isCheck(u,checked) || checked.getArguments().get(0)!=site.getLeaf() || !exact(u,type(u,checked),KEY))
            return false;
        var p = parent.getParentPath();
        return p.getLeaf() instanceof MemberSelectTree select && select.getExpression()==checked &&
            p.getParentPath().getLeaf() instanceof MethodInvocationTree method && method.getMethodSelect()==select &&
            (member(u,method,KEY,"getPath",0) || member(u,method,KEY,"getNamespace",0)) &&
            exact(u,type(u,method),"java.lang.String");
    }

    private static boolean isCheck(HistoricJavaAttribution.Unit u, MethodInvocationTree check) {
        return member(u,check,OBJECTS,"requireNonNull",1) &&
            (check.getMethodSelect() instanceof IdentifierTree ||
                check.getMethodSelect() instanceof MemberSelectTree m && binding(u,m.getExpression()) instanceof TypeElement);
    }

    private static ExecutableElement enclosing(HistoricJavaAttribution.Unit u, TreePath path) {
        for (var p=path;p!=null;p=p.getParentPath()) {
            var t=p.getLeaf();
            if (t instanceof ClassTree || t instanceof LambdaExpressionTree) return null;
            if (t instanceof MethodTree) return u.trees().getElement(p) instanceof ExecutableElement e ? e : null;
        }
        return null;
    }

    private boolean protect(ExecutableElement method) {
        if (!method.getEnclosingElement().equals(owner) || !method.getModifiers().contains(Modifier.STATIC) ||
            method.getKind()!=ElementKind.METHOD || method.isVarArgs() || !method.getTypeParameters().isEmpty() ||
            !method.getAnnotationMirrors().isEmpty()) return false;
        var t=unit.trees().getTree(method);
        if (t==null || t.getBody()==null) return false;
        int start=position(unit,t,false), end=position(unit,t,true);
        if (start<0 || end<=start || end>unit.source().length()) return false;
        ranges.add(new Range(start,end));
        return true;
    }

    private static String memberId(ExecutableElement m) {
        return m.getEnclosingElement() + "#" + m.getSimpleName() + ":" + m.asType();
    }

    private boolean prove(VariableElement parameter) {
        if (proven.contains(parameter)) return true;
        if (active.size()>=12 || proven.size()>=64 || !active.add(parameter) ||
            !(parameter.getEnclosingElement() instanceof ExecutableElement method) || !protect(method) ||
            !method.getModifiers().contains(Modifier.PRIVATE) || !exact(unit,parameter.asType(),BLOCK))
            return false;
        int slot=method.getParameters().indexOf(parameter);
        if (slot<0 || owner.getEnclosedElements().stream().filter(e -> e.getKind()==ElementKind.METHOD &&
                e.getSimpleName().contentEquals(method.getSimpleName())).count()!=1) return false;
        class Calls extends TreePathScanner<Void,Void> {
            private boolean safe = true;
            private final List<TreePath> paths=new ArrayList<>();
            @Override public Void visitAssignment(AssignmentTree a, Void unused) {
                ExpressionTree written = a.getVariable();
                while (written instanceof ParenthesizedTree x) written=x.getExpression();
                if (parameter.equals(binding(unit,written))) safe=false;
                return super.visitAssignment(a,unused);
            }
            @Override public Void visitMemberReference(MemberReferenceTree r, Void unused) {
                if (r.getName().contentEquals(method.getSimpleName())) {
                    var selected=unit.trees().getElement(getCurrentPath());
                    if (!(selected instanceof ExecutableElement) || method.equals(selected)) safe=false;
                }
                return super.visitMemberReference(r,unused);
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree c, Void unused) {
                var select=c.getMethodSelect();
                var name=select instanceof IdentifierTree id ? id.getName() :
                    select instanceof MemberSelectTree s ? s.getIdentifier() : null;
                if (name!=null && name.contentEquals(method.getSimpleName())) {
                    var selected=unit.trees().getElement(getCurrentPath());
                    if (!(selected instanceof ExecutableElement)) safe=false;
                    else if (method.equals(selected)) {
                        if (select instanceof MemberSelectTree s && !owner.equals(binding(unit,s.getExpression())) ||
                            c.getArguments().size()!=method.getParameters().size() || !c.getTypeArguments().isEmpty())
                            safe=false;
                        else paths.add(getCurrentPath());
                    }
                }
                return super.visitMethodInvocation(c,unused);
            }
        }
        var calls=new Calls();
        calls.scan(unit.tree(),null);
        if (!calls.safe || calls.paths.isEmpty()) return false;
        for (var p:calls.paths) {
            var caller=enclosing(unit,p);
            if (caller==null || !protect(caller) || edges.size()>=256) return false;
            var arg=((MethodInvocationTree)p.getLeaf()).getArguments().get(slot);
            if (!exact(unit,type(unit,arg),BLOCK)) return false;
            String source;
            if (arg instanceof MethodInvocationTree check && isCheck(unit,check) &&
                    check.getArguments().get(0) instanceof MethodInvocationTree lookup && nativeLookup(unit,lookup)) {
                source="registry";
            } else if (arg instanceof IdentifierTree && binding(unit,arg) instanceof VariableElement upstream &&
                    upstream.getKind()==ElementKind.PARAMETER && caller.equals(upstream.getEnclosingElement()) &&
                    prove(upstream)) {
                source="formal:"+caller.getParameters().indexOf(upstream);
            } else return false;
            edges.add(memberId(caller)+"["+source+"]->"+memberId(method)+"["+slot+"]");
        }
        active.remove(parameter);
        return proven.add(parameter);
    }
}

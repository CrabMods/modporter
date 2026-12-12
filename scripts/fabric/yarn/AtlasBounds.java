import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import java.util.*;

import static javax.lang.model.element.Modifier.*;

/**
 * Conservative finite domains for texture inputs. No execution of project code.
 * Every resulting (u,v) pair needs a qualified target, even combinations that a
 * more precise path-sensitive analysis could prove unreachable.
 */
final class AtlasBounds {
    private AtlasBounds() {}
    static void need(boolean ok,String why) { AtlasPass.need(ok,why); }

    record Write(AtlasPass.Scan scan,Tree node,ExpressionTree lhs,ExpressionTree rhs) {}
    record Read(AtlasPass.Scan scan,Tree node,VariableElement symbol) {}

    static Tree parent(AtlasPass.Scan s,Tree t) {
        var p=TreePath.getPath(s.unit,t);
        return p==null || p.getParentPath()==null?null:p.getParentPath().getLeaf();
    }

    static List<Tree> loops(AtlasPass.Scan s,Tree t) {
        List<Tree> result=new ArrayList<>();
        for (var p=TreePath.getPath(s.unit,t);p!=null;p=p.getParentPath()) {
            switch (p.getLeaf().getKind()) {
                case LAMBDA_EXPRESSION -> throw new AtlasPass.Unsupported("captured atlas coordinate");
                case FOR_LOOP,ENHANCED_FOR_LOOP,WHILE_LOOP,DO_WHILE_LOOP -> result.add(p.getLeaf());
                default -> { }
            }
        }
        return result;
    }

    static Set<Integer> join(Collection<Integer> a,Collection<Integer> b) {
        var r=new TreeSet<>(a);
        r.addAll(b);
        need(r.size()<=32,"coordinate domain too large");
        return r;
    }

    static Set<Integer> arithmetic(Set<Integer> a,Set<Integer> b,Tree.Kind op) {
        var out=new TreeSet<Integer>();
        for (int x:a) for (int y:b) {
            // Match Java int arithmetic, including overflow.
            out.add(switch (op) {
                case PLUS,PLUS_ASSIGNMENT -> x+y;
                case MINUS,MINUS_ASSIGNMENT -> x-y;
                case MULTIPLY,MULTIPLY_ASSIGNMENT -> x*y;
                default -> throw new AtlasPass.Unsupported("unqualified arithmetic "+op);
            });
        }
        need(out.size()<=32,"too many arithmetic results");
        return out;
    }

    static final class Domain {
        final AtlasPass.Scan s;
        final Set<Element> visiting=new HashSet<>();
        final Set<List<VariableElement>> fields=new HashSet<>();
        int steps;
        Domain(AtlasPass.Scan scan) { s=scan; }

        VariableTree declaration(VariableElement var) {
            var p=s.trees.getPath(var);
            need(p!=null && p.getCompilationUnit()==s.unit && p.getLeaf() instanceof VariableTree,
                    "unowned coordinate declaration");
            return (VariableTree)p.getLeaf();
        }

        boolean plain(Tree t) {
            return t instanceof IdentifierTree || t instanceof MemberSelectTree m
                    && s.resolved(m.getExpression()) instanceof TypeElement;
        }

        Set<Integer> value(ExpressionTree expr) {
            need(expr!=null && ++steps<1024,"unbounded or missing coordinate");
            var tp=s.trees.getTypeMirror(TreePath.getPath(s.unit,expr));
            need(tp!=null && tp.getKind()==TypeKind.INT,"non-int or unattributed coordinate");
            if (expr instanceof LiteralTree l && l.getValue() instanceof Integer i) return Set.of(i);
            if (expr instanceof ParenthesizedTree p) return value(p.getExpression());
            if (expr instanceof BinaryTree b) return arithmetic(value(b.getLeftOperand()),value(b.getRightOperand()),b.getKind());
            if (expr instanceof ConditionalExpressionTree c) return join(value(c.getTrueExpression()), value(c.getFalseExpression()));
            Element ref=s.resolved(expr);
            need(ref instanceof VariableElement && visiting.add(ref),"unknown or cyclic coordinate");
            var variable=(VariableElement)ref;
            try {
                if (plain(expr) && variable.getConstantValue() instanceof Integer i) return Set.of(i);
                if (variable.getKind()==ElementKind.LOCAL_VARIABLE && expr instanceof IdentifierTree)
                    return local(variable,expr);
                if (variable.getKind()==ElementKind.FIELD && expr instanceof MemberSelectTree member
                        && !variable.getModifiers().contains(STATIC)) {
                    visiting.remove(ref); // Same member can be read on a different immutable table.
                    var holders=holders(member.getExpression());
                    Set<Integer> all=new TreeSet<>();
                    for (var holder:holders) {
                        var k=List.of(variable,holder);
                        need(fields.add(k),"cyclic texture table initialization");
                        try { all=join(all,member(variable,holder,expr)); }
                        finally { fields.remove(k); }
                    }
                    return all;
                }
                throw new AtlasPass.Unsupported("dynamic coordinate");
            } finally { visiting.remove(ref); }
        }

        Set<Integer> local(VariableElement key,Tree use) {
            VariableTree t=declaration(key);
            need(parent(s,t) instanceof BlockTree,"non-block coordinate");
            Set<Integer> values=value(t.getInitializer());
            var writes=s.graph.writes.getOrDefault(key,List.of());
            for (var w:writes) {
                need(w.scan()==s && w.lhs() instanceof IdentifierTree && w.rhs()!=null
                        && parent(s,w.node()) instanceof ExpressionStatementTree
                        && s.start(t)<s.start(w.node()) && s.end(w.node())<s.start(use)
                        && loops(s,t).equals(loops(s,w.node())),"loop-carried, late or unknown coordinate write");
                Set<Integer> rhs=value(w.rhs());
                if (w.node() instanceof CompoundAssignmentTree)
                    rhs=arithmetic(values,rhs,w.node().getKind());
                // Include both paths of a possible conditional update.
                values=join(values,rhs);
            }
            return values;
        }

        Set<VariableElement> holders(ExpressionTree expr) {
            need(++steps<1024,"unbounded table lookup");
            if (expr instanceof ParenthesizedTree p) return holders(p.getExpression());
            if (expr instanceof ConditionalExpressionTree c) {
                var out=new LinkedHashSet<>(holders(c.getTrueExpression()));
                out.addAll(holders(c.getFalseExpression()));
                need(out.size()<=8,"too many texture tables");
                return out;
            }
            var ref=s.resolved(expr);
            need(plain(expr) && ref instanceof VariableElement && visiting.add(ref),"aliased or cyclic table");
            var key=(VariableElement)ref;
            try {
                var t=declaration(key);
                need(!s.graph.writes.containsKey(key),"reassigned table");
                if (key.getKind()==ElementKind.LOCAL_VARIABLE) {
                    validateUses(key,false);
                    return holders(t.getInitializer());
                }
                need(key.getKind()==ElementKind.FIELD && key.getModifiers().containsAll(Set.of(PRIVATE,STATIC,FINAL))
                        && t.getInitializer() instanceof NewClassTree fresh && fresh.getClassBody()==null
                        && fresh.getArguments().isEmpty() && fresh.getEnclosingExpression()==null
                        && s.task.getTypes().isSameType(key.asType(),
                            s.trees.getTypeMirror(TreePath.getPath(s.unit,fresh))),"not a private, fresh table");
                validateUses(key,true);
                return Set.of(key);
            } finally { visiting.remove(ref); }
        }

        void validateUses(VariableElement key,boolean field) {
            for (var r:s.graph.reads.getOrDefault(key,List.of())) {
                need(r.scan()==s,"cross-unit table access");
                var p=parent(s,r.node());
                if (p instanceof MemberSelectTree m && m.getExpression()==r.node()
                        && s.resolved(m) instanceof VariableElement f && f.asType().getKind()==TypeKind.INT)
                    continue;
                if (field && p instanceof ConditionalExpressionTree c && parent(s,c) instanceof VariableTree v
                        && v.getInitializer()==c && s.resolved(v) instanceof VariableElement local
                        && local.getKind()==ElementKind.LOCAL_VARIABLE && !s.graph.writes.containsKey(local)) {
                    validateUses(local,false);
                    continue;
                }
                throw new AtlasPass.Unsupported("texture table escapes");
            }
        }

        // A direct callback during <clinit> could read an int field's default 0,
        // even though no mutable alias exists after initialization. Admit only
        // data-only static initializers in the class holding a texture table.
        void checkInitialization(VariableElement holder,TypeElement type) {
            var owner=(TypeElement)holder.getEnclosingElement();
            need(owner.getNestingKind()==NestingKind.TOP_LEVEL
                    && owner.getSuperclass().toString().equals("java.lang.Object")
                    && owner.getInterfaces().isEmpty()
                    && type.getEnclosingElement().equals(owner) && type.getInterfaces().isEmpty(),
                    "unqualified table initialization owner");
            var unit=s.trees.getTree(owner);
            for (var m:unit.getMembers()) {
                if (m instanceof VariableTree f && f.getInitializer()!=null
                        && s.resolved(f) instanceof VariableElement v && v.getModifiers().contains(STATIC)
                        && v.getConstantValue()==null) {
                    need(v.getModifiers().containsAll(Set.of(PRIVATE,FINAL))
                            && f.getInitializer() instanceof NewClassTree init && init.getArguments().isEmpty()
                            && init.getEnclosingExpression()==null && init.getClassBody()==null
                            && s.task.getTypes().isSameType(type.asType(),
                                s.trees.getTypeMirror(TreePath.getPath(s.unit,init))),"effectful table initializer");
                }
                if (m instanceof BlockTree b && b.isStatic())
                    for (var st:b.getStatements()) {
                        need(st instanceof ExpressionStatementTree expr
                                && expr.getExpression() instanceof AssignmentTree a
                                && a.getVariable() instanceof MemberSelectTree f
                                && f.getExpression() instanceof IdentifierTree
                                && s.resolved(f.getExpression()) instanceof VariableElement v
                                && v.getEnclosingElement().equals(owner)
                                && v.getModifiers().containsAll(Set.of(PRIVATE,STATIC,FINAL))
                                && s.task.getTypes().isSameType(v.asType(),type.asType()),
                                "table initializer may call out");
                        var rhs=((AssignmentTree)((ExpressionStatementTree)st).getExpression()).getExpression();
                        pure(rhs,owner,type);
                    }
            }
        }

        void pure(ExpressionTree t,TypeElement owner,TypeElement type) {
            if (t instanceof LiteralTree l && l.getValue() instanceof Integer) return;
            if (t instanceof BinaryTree op) {
                need(op.getKind()==Tree.Kind.PLUS || op.getKind()==Tree.Kind.MINUS
                        || op.getKind()==Tree.Kind.MULTIPLY,"unsafe table arithmetic");
                pure(op.getLeftOperand(),owner,type);
                pure(op.getRightOperand(),owner,type);
                return;
            }
            need(t instanceof MemberSelectTree m && m.getExpression() instanceof IdentifierTree
                    && s.resolved(m.getExpression()) instanceof VariableElement v
                    && v.getModifiers().containsAll(Set.of(PRIVATE,STATIC,FINAL))
                    && v.getEnclosingElement().equals(owner) && s.task.getTypes().isSameType(v.asType(),type.asType())
                    && s.resolved(m) instanceof VariableElement field && field.asType().getKind()==TypeKind.INT
                    && !field.getModifiers().contains(STATIC),"unverified expression in table initializer");
        }

        Set<Integer> member(VariableElement item,VariableElement holder,Tree use) {
            var type=item.getEnclosingElement();
            need(type instanceof TypeElement owner && owner.getNestingKind()==NestingKind.MEMBER
                    && owner.getModifiers().contains(STATIC) && owner.getSuperclass().toString().equals("java.lang.Object")
                    && s.task.getTypes().isSameType(holder.asType(),owner.asType()),"non-local texture table member");
            var node=(ClassTree)s.trees.getTree(type);
            need(node!=null && node.getMembers().stream().allMatch(m->
                            m instanceof VariableTree f && f.getInitializer()==null
                            && s.resolved(f) instanceof VariableElement v && v.asType().getKind()==TypeKind.INT
                            && v.getModifiers().isEmpty()
                            || m instanceof MethodTree ctor && ctor.getReturnType()==null && s.end(ctor)<0),
                    "texture table with behavior or initializers");
            checkInitialization(holder,(TypeElement)type);
            Write selected=null;
            for (var w:s.graph.writes.getOrDefault(item,List.of())) {
                need(w.scan()==s && w.node() instanceof AssignmentTree
                        && w.lhs() instanceof MemberSelectTree m && plain(m.getExpression())
                        && s.resolved(m.getExpression()) instanceof VariableElement ref
                        && ref.getKind()==ElementKind.FIELD && ref.getModifiers().containsAll(Set.of(PRIVATE,STATIC,FINAL))
                        && parent(s,w.node()) instanceof ExpressionStatementTree statement
                        && parent(s,statement) instanceof BlockTree block && block.isStatic()
                        && parent(s,block)==parent(s,declaration(ref)), "texture table may change at runtime");
                if (s.resolved(((MemberSelectTree)w.lhs()).getExpression()).equals(holder)) {
                    need(selected==null,"multiple assignments to one texture table coordinate");
                    selected=w;
                }
            }
            need(selected!=null && s.end(declaration(holder))<s.start(selected.node()),"uninitialized texture offset");
            if (s.currentMethod(use)==null)
                need(s.end(selected.node())<s.start(use),"read during table initialization");
            return value(selected.rhs());
        }
    }
}

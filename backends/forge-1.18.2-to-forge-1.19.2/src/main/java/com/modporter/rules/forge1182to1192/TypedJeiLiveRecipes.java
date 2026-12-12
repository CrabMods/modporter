package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePathScanner;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;
import static com.modporter.rules.forge1182to1192.TypedJeiRecipeRegistration.*;

/**
 * Stock JEI publication of a live, typed ArrayList. Not an extension to the old
 * closed/immutable supplier rule: this member has separate opt-in and post-binding proof.
 * The registration is synchronous. Contents must already be valid and remain quiescent
 * throughout the call, including class initialization and category callback execution.
 */
final class TypedJeiLiveRecipes {
    private TypedJeiLiveRecipes() {}
    private static final String METHOD="registerRecipes";
    private static final String SLOT="addRecipes";
    private static final String ARRAY="java.util.ArrayList";
    private record Region(String path,int start,int end) {
        boolean contains(String file,long position) {
            return path.equals(file) && position>=start && position<end;
        }
    }
    private record Supplier(String path,String owner,String method,String field,String expression) {}
    private record Binding(String path,String plugin,String parameter,Key key,String payload,Supplier source) {}
    record Plan(TypedJeiCatalyst.Plan catalyst,Binding binding,List<Region> ranges,TypedJeiDrawable.Edit edit) {
        boolean protectedAt(String path,long position) {
            return ranges.stream().anyMatch(r -> r.contains(path,position));
        }
        void verify(List<HistoricJavaAttribution.Unit> units) {
            var target=link(units,catalyst,true);
            need(target.edit==null && binding.equals(target.binding),
                "The recipe payload, original list getter, receiver or key changed during attribution");
        }
    }
    static Plan inspect(List<HistoricJavaAttribution.Unit> units,TypedJeiCatalyst.Plan catalyst) {
        return link(units,catalyst,false);
    }
    private static Region region(Owner o,Tree t) {
        o.text(t);
        return new Region(o.unit().relativePath(),o.start(t),o.end(t));
    }
    private static void external(Owner o,TypeMirror type,String role) {
        need(type.getKind()==TypeKind.DECLARED && is(type,role) &&
            o.unit().trees().getPath(((DeclaredType)type).asElement())==null,
            "Authored or unresolved stock recipe type: "+role);
    }
    private static void signature(Owner plugin,MethodInvocationTree call,boolean edited) {
        var method=(ExecutableElement)plugin.symbol(call);
        var p=method.getParameters();
        need(p.size()==2 && call.getArguments().size()==2 && !method.isVarArgs() &&
            method.getReturnType().getKind()==TypeKind.VOID &&
            method.getModifiers().contains(Modifier.ABSTRACT),"Wrong addRecipes contract");
        TypeMirror first=p.get(0).asType(),second=p.get(1).asType();
        if(!edited) {
            external(plugin,first,"java.util.Collection");
            external(plugin,second,RESOURCE);
            var args=((DeclaredType)first).getTypeArguments();
            need(method.getTypeParameters().isEmpty() && args.size()==1 &&
                args.get(0) instanceof WildcardType w && w.getExtendsBound()==null && w.getSuperBound()==null,
                "Expected the legacy Collection<?> and UID overload");
        } else {
            external(plugin,first,RECIPE);
            external(plugin,second,LIST);
            var variables=method.getTypeParameters();
            need(variables.size()==1,"Missing shared JEI type variable");
            for(var param:p) {
                var args=((DeclaredType)param.asType()).getTypeArguments();
                need(args.size()==1 && args.get(0) instanceof TypeVariable t && variables.get(0).equals(t.asElement()),
                    "RecipeType and List must use the same type parameter");
            }
        }
    }
    private static void stable(Map<String,Owner> graph,String type) {
        if(type.equals("java.lang.String"))return;
        var o=graph.get(type);
        need(o!=null && o.element().getKind()==ElementKind.CLASS && o.element().getTypeParameters().isEmpty() &&
            !o.element().getModifiers().contains(Modifier.ABSTRACT) && is(o.element().getSuperclass(),"java.lang.Object") &&
            o.element().getInterfaces().isEmpty() &&
            o.tree().getMembers().stream().noneMatch(m -> m instanceof MethodTree f &&
                Set.of("hashCode","equals","toString").contains(f.getName().toString())),
            "Need a concrete payload with stock identity equality and hashing");
    }
    private static void uses(List<HistoricJavaAttribution.Unit> units,VariableElement field,ExecutableElement getter,
                             ExpressionTree returned,ExpressionTree supplied,String type) {
        for(var u:units)new TreePathScanner<Void,Void>() {
            private void check(Tree node,boolean direct) {
                if(node==returned || node==supplied)return;
                var parent=getCurrentPath().getParentPath();
                if(parent.getLeaf() instanceof EnhancedForLoopTree loop && node==loop.getExpression())return;
                need(parent.getLeaf() instanceof MemberSelectTree m && node==m.getExpression() &&
                    parent.getParentPath().getLeaf() instanceof MethodInvocationTree c && c.getMethodSelect()==m,
                    "A recipe list alias or caller escapes the checked source graph");
                var call=(MethodInvocationTree)parent.getParentPath().getLeaf();
                var method=u.trees().getElement(parent.getParentPath());
                need(method instanceof ExecutableElement && u.trees().getPath(method)==null &&
                    Set.of(LIST,"java.util.Collection").contains(qn(method.getEnclosingElement())),
                    "Custom list dispatch is not a stock publication");
                String name=method.getSimpleName().toString();
                if(call.getArguments().isEmpty() && Set.of("stream","size","isEmpty").contains(name))return;
                need(direct,"Only the source owner can write the published list");
                if(name.equals("clear") && call.getArguments().isEmpty())return;
                need(Set.of("add","remove").contains(name) && call.getArguments().size()==1,
                    "Unsupported list mutation");
                var arg=call.getArguments().get(0);
                var argument=new com.sun.source.util.TreePath(parent.getParentPath(),arg);
                var element=u.trees().getElement(argument);
                need(is(u.trees().getTypeMirror(argument),type) &&
                    (arg instanceof NewClassTree n && n.getClassBody()==null ||
                     arg instanceof LiteralTree x && x.getValue() instanceof String ||
                     arg instanceof IdentifierTree && element instanceof VariableElement v &&
                     (v.getKind()==ElementKind.PARAMETER ||
                      v.getKind()==ElementKind.FIELD && v.getModifiers().contains(Modifier.FINAL) &&
                      u.trees().getTree(v) instanceof VariableTree f && f.getInitializer()==null)),
                    "Invalid recipe value, raw write or unknown producer");
            }
            @Override public Void visitIdentifier(IdentifierTree t,Void v) {
                if(field.equals(u.trees().getElement(getCurrentPath())))check(t,true);
                return super.visitIdentifier(t,v);
            }
            @Override public Void visitMemberSelect(MemberSelectTree t,Void v) {
                if(field.equals(u.trees().getElement(getCurrentPath())))check(t,true);
                return super.visitMemberSelect(t,v);
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v) {
                if(getter.equals(u.trees().getElement(getCurrentPath())))check(t,false);
                return super.visitMethodInvocation(t,v);
            }
            @Override public Void visitMemberReference(MemberReferenceTree t,Void v) {
                need(!getter.equals(u.trees().getElement(getCurrentPath())),"Registration list getter escapes");
                return super.visitMemberReference(t,v);
            }
        }.scan(u.tree(),null);
    }
    private static Supplier resolve(List<HistoricJavaAttribution.Unit> units,Map<String,Owner> graph,Owner plugin,
                                    ExpressionTree supplied,String type,List<Region> regions) {
        need(supplied instanceof MethodInvocationTree call && call.getArguments().isEmpty() &&
            call.getTypeArguments().isEmpty() && plugin.symbol(call) instanceof ExecutableElement,
            "Need a direct no-argument live-list getter");
        var getter=(ExecutableElement)plugin.symbol(supplied);
        var owner=graph.get(qn(getter.getEnclosingElement()));
        need(owner!=null && owner.element().getKind()==ElementKind.CLASS && getter.getTypeParameters().isEmpty() &&
            getter.getModifiers().equals(Set.of(Modifier.PUBLIC,Modifier.STATIC)) &&
            plugin.typeQualifier(((MethodInvocationTree)supplied).getMethodSelect(),getter.getEnclosingElement()) &&
            payload(getter.getReturnType(),LIST).equals(type) && payload(plugin.type(supplied),LIST).equals(type),
            "Missing source getter, evaluated qualifier or wrong List payload");
        external(plugin,getter.getReturnType(),LIST);
        var method=owner.method(getter.getSimpleName().toString());
        regions.add(region(owner,method));
        var read=owner.result(getter.getSimpleName().toString());
        need(getter.equals(owner.symbol(method)) && read instanceof IdentifierTree &&
            owner.symbol(read) instanceof VariableElement variable && variable.getKind()==ElementKind.FIELD &&
            owner.element().equals(variable.getEnclosingElement()) &&
            variable.getModifiers().equals(Set.of(Modifier.PRIVATE,Modifier.STATIC,Modifier.FINAL)) &&
            payload(variable.asType(),LIST).equals(type),"Getter is not a direct private static final List read");
        var field=(VariableElement)owner.symbol(read);
        var declaration=(VariableTree)owner.unit().trees().getTree(field);
        regions.add(region(owner,declaration));
        var init=declaration.getInitializer();
        need(init instanceof NewClassTree n && n.getEnclosingExpression()==null && n.getClassBody()==null &&
            n.getArguments().isEmpty() && n.getTypeArguments().isEmpty() &&
            payload(owner.type(n),ARRAY).equals(type) && owner.symbol(n) instanceof ExecutableElement ctor &&
            ctor.getKind()==ElementKind.CONSTRUCTOR && ctor.getParameters().isEmpty() &&
            qn(ctor.getEnclosingElement()).equals(ARRAY) && owner.unit().trees().getPath(ctor)==null,
            "Expected a fresh, directly owned stock ArrayList");
        external(owner,owner.type(init),ARRAY);
        uses(units,field,getter,read,supplied,type);
        return new Supplier(owner.unit().relativePath(),qn(owner.element()),getter.getSimpleName().toString(),
            field.getSimpleName().toString(),plugin.text(supplied));
    }
    private static Plan link(List<HistoricJavaAttribution.Unit> units,TypedJeiCatalyst.Plan catalyst,boolean edited) {
        var graph=new TreeMap<String,Owner>();
        var regions=new ArrayList<Region>();
        var selected=catalyst.category();
        String type=selected.payload(),published=catalyst.icon().plugin();
        var calls=new ArrayList<MethodInvocationTree>();
        for(var unit:units) {
            var registration=unit.elements().getTypeElement(REGISTRATION);
            var payload=unit.elements().getTypeElement(type);
            need(registration!=null && unit.trees().getPath(registration)==null && payload!=null,
                "Missing native registration type or payload");
            new TreePathScanner<Void,Void>() {
                @Override public Void visitClass(ClassTree t,Void unused) {
                    if(unit.trees().getElement(getCurrentPath()) instanceof TypeElement owner) {
                        need(!unit.types().isSubtype(owner.asType(),registration.asType()),
                            "An authored recipe registration receiver could implement different semantics");
                        need(owner.equals(payload) || !unit.types().isSubtype(owner.asType(),payload.asType()),
                            "An authored recipe payload subclass can change equality or hashing");
                        if(owner.getNestingKind()==NestingKind.TOP_LEVEL)
                            need(graph.put(qn(owner),new Owner(unit,owner,t))==null,"Duplicate recipe owner");
                    }
                    return super.visitClass(t,unused);
                }
                @Override public Void visitMethod(MethodTree method,Void unused) {
                    if(method.getName().contentEquals(METHOD)) {
                        var owner=unit.trees().getElement(getCurrentPath());
                        need(owner!=null && qn(owner.getEnclosingElement()).equals(published),
                            "Competing recipe callback");
                    }
                    return super.visitMethod(method,unused);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree call,Void unused) {
                    var selector=call.getMethodSelect();
                    String name=(selector instanceof MemberSelectTree s ? s.getIdentifier() :
                        ((IdentifierTree)selector).getName()).toString();
                    need(!name.equals(METHOD),"Authored recipe callback invocation");
                    if(name.equals(SLOT))calls.add(call);
                    return super.visitMethodInvocation(call,unused);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void unused) {
                    need(!Set.of(METHOD,SLOT).contains(t.getName().toString()),"Recipe callback or sink escapes");
                    return super.visitMemberReference(t,unused);
                }
            }.scan(unit.tree(),null);
        }
        var category=graph.get(selected.owner());
        var plugin=graph.get(published);
        need(plugin!=null && category!=null && calls.size()==1,"Expected one stock publication and one registration");
        need(category.tree().getMembers().stream().noneMatch(m -> m instanceof MethodTree f &&
            f.getName().contentEquals("isHandled")),"JEI versions may differ on isHandled call count");
        stable(graph,type);
        token(category,category.result("getRecipeClass"),type);
        var categoryKey=key(category,category.result("getUid"),graph);
        var method=callback(plugin,METHOD,REGISTRATION);
        regions.add(region(plugin,method));
        need(method.getBody().getStatements().size()==1,"Recipe registration is not unconditional");
        var statement=method.getBody().getStatements().get(0);
        MethodInvocationTree call;
        ExpressionTree list,field;
        TypedJeiDrawable.Edit edit=null;
        if(edited) {
            need(statement instanceof BlockTree b && b.getStatements().size()==2 &&
                b.getStatements().get(0) instanceof VariableTree,"Missing captured live recipe list");
            var body=((BlockTree)statement).getStatements();
            var local=(VariableTree)body.get(0);
            call=invocation(plugin,method,body.get(1),REGISTRATION,SLOT);
            signature(plugin,call,true);
            need(local.getName().contentEquals(LOCAL) && local.getModifiers().getFlags().equals(Set.of(Modifier.FINAL)) &&
                call.getArguments().get(1) instanceof IdentifierTree id && plugin.symbol(local).equals(plugin.symbol(id)) &&
                payload(plugin.type(id),LIST).equals(type) && call.getArguments().get(0) instanceof NewClassTree n &&
                n.getClassBody()==null && n.getEnclosingExpression()==null && n.getArguments().size()==2 &&
                payload(plugin.type(n),RECIPE).equals(type) && plugin.symbol(n) instanceof ExecutableElement ctor &&
                ctor.getKind()==ElementKind.CONSTRUCTOR && qn(ctor.getEnclosingElement()).equals(RECIPE) &&
                plugin.unit().trees().getPath(ctor)==null && ctor.getParameters().size()==2 &&
                is(ctor.getParameters().get(0).asType(),RESOURCE) && is(ctor.getParameters().get(1).asType(),"java.lang.Class"),
                "Typed call changed the captured list, category type, or constructor");
            var recipe=(NewClassTree)call.getArguments().get(0);
            token(plugin,recipe.getArguments().get(1),type);
            list=local.getInitializer();
            field=recipe.getArguments().get(0);
        } else {
            call=invocation(plugin,method,statement,REGISTRATION,SLOT);
            signature(plugin,call,false);
            list=call.getArguments().get(0);
            field=call.getArguments().get(1);
            var span=region(plugin,statement);
            var unit=plugin.unit();
            edit=new TypedJeiDrawable.Edit(span.path,unit.sourceSha(),unit.source(),
                (int)unit.tree().getLineMap().getLineNumber(span.start),span.start,span.end,
                emit(plugin,call,statement,list,field,type));
        }
        need(call==calls.get(0) && categoryKey.equals(key(plugin,field,graph)),
            "Registration does not use the published category's exact key declaration");
        var source=resolve(units,graph,plugin,list,type,regions);
        var binding=new Binding(plugin.unit().relativePath(),published,
            method.getParameters().get(0).getName().toString(),categoryKey,type,source);
        return new Plan(catalyst,binding,List.copyOf(regions),edit);
    }
}

package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;

/**
 * Link a single ItemStack catalyst to an independently attributed category publication.
 * A matching key value is insufficient: both callbacks must read the same declaration.
 * No ItemLike conversion and no second evaluation of the holder or category key.
 */
final class TypedJeiCatalyst {
    private TypedJeiCatalyst() {}
    private static final String JEI = "mezz.jei.api.";
    private static final String PLUGIN = JEI + "IModPlugin";
    private static final String REG = JEI + "registration.IRecipeCatalystRegistration";
    private static final String TYPE = JEI + "recipe.RecipeType";
    private static final String STACK = "net.minecraft.world.item.ItemStack";
    private static final String UID = "net.minecraft.resources.ResourceLocation";
    private static final String METHOD = "registerRecipeCatalysts";
    private static final String SLOT = "addRecipeCatalyst";

    private record Region(String path, int from, int to) {}
    private record Binding(String path, String parameter, TypedJeiDrawable.Stack stack,
                           TypedStaticResourceKey.Binding key, String expression) {}
    record Plan(TypedJeiRecipeIdentity.Identity category, TypedJeiDrawable.Binding icon,
                Binding binding, List<Region> protectedSites, TypedJeiDrawable.Edit edit) {
        boolean protectedAt(String path,long offset) {
            return protectedSites.stream().anyMatch(x -> x.path.equals(path) && offset >= x.from && offset < x.to);
        }
        void verify(List<HistoricJavaAttribution.Unit> units) {
            var done = link(units, category, icon, true);
            require(done.edit == null && binding.equals(done.binding),
                "Catalyst key, ingredient owner, parameter or payload changed during attribution");
        }
    }
    static Plan inspect(List<HistoricJavaAttribution.Unit> units, NamedJeiClaims.Contract category,
                        TypedJeiDrawable.Plan icons) {
        require(category.categories().size()==1 && icons.bindings().size()==1,
            "Require one internal, attributed category with a stock icon");
        return link(units,category.categories().get(0).identity(),icons.bindings().get(0),false);
    }
    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalArgumentException(reason);
    }
    private static String owner(Element e) {
        return e instanceof TypeElement t ? t.getQualifiedName().toString() : "";
    }
    private static boolean named(TypeMirror type, String name) {
        return type instanceof DeclaredType d && type.getKind()==TypeKind.DECLARED && owner(d.asElement()).equals(name);
    }
    private record Source(HistoricJavaAttribution.Unit unit, ClassTree tree) {
        Element symbol(Tree t) { return unit.trees().getElement(Objects.requireNonNull(TreePath.getPath(unit.tree(), t))); }
        TypeMirror type(Tree t) { return unit.trees().getTypeMirror(Objects.requireNonNull(TreePath.getPath(unit.tree(), t))); }
        boolean external(Element e,String name) {
            return e!=null && owner(e).equals(name) && unit.trees().getPath(e)==null;
        }
        Region region(Tree t) {
            var p=unit.trees().getSourcePositions();
            int a=Math.toIntExact(p.getStartPosition(unit.tree(),t));
            int b=Math.toIntExact(p.getEndPosition(unit.tree(),t));
            require(a>=0 && a<b && b<=unit.source().length(),"Unstable catalyst source region");
            return new Region(unit.relativePath(),a,b);
        }
        String raw(Tree t) {
            var r=region(t);
            return unit.source().substring(r.from,r.to);
        }
        MethodTree method(String name) {
            var members=tree.getMembers().stream().filter(t -> t instanceof MethodTree m && m.getName().contentEquals(name)).toList();
            require(members.size()==1,"Missing or overloaded JEI member: "+name);
            var m=(MethodTree)members.get(0);
            require(m.getTypeParameters().isEmpty() && m.getBody()!=null && m.getBody().getStatements().size()==1,
                "Expected a direct, non-generic JEI member: "+name);
            return m;
        }
        ExpressionTree result(String name,List<Region> protectedSites) {
            var m=method(name);
            protectedSites.add(region(m));
            var statement=m.getBody().getStatements().get(0);
            require(m.getParameters().isEmpty() && statement instanceof ReturnTree r && r.getExpression()!=null,
                "Indirect JEI getter: "+name);
            return ((ReturnTree)statement).getExpression();
        }
        VariableElement key(ExpressionTree expression) {
            require(symbol(expression) instanceof VariableElement v && v.getKind()==ElementKind.FIELD &&
                named(v.asType(),UID) && external(((DeclaredType)v.asType()).asElement(),UID) &&
                v.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL)) &&
                expression instanceof MemberSelectTree m && v.getEnclosingElement().equals(symbol(m.getExpression())),
                "The catalyst must read a static final stock key through its declaring type");
            return (VariableElement)symbol(expression);
        }
        void literal(ExpressionTree token,String payload) {
            require(token instanceof MemberSelectTree ref && ref.getIdentifier().contentEquals("class") &&
                owner(symbol(ref.getExpression())).equals(payload) &&
                type(token) instanceof DeclaredType t && named(t,"java.lang.Class") &&
                t.getTypeArguments().size()==1 && named(t.getTypeArguments().get(0),payload),
                "Recipe payload is not the exact category class literal");
        }
        MethodInvocationTree callback(MethodTree m) {
            require(symbol(m) instanceof ExecutableElement e && e.getParameters().size()==1 &&
                e.getModifiers().contains(Modifier.PUBLIC) && !e.getModifiers().contains(Modifier.STATIC) &&
                e.getReturnType().getKind()==TypeKind.VOID && named(e.getParameters().get(0).asType(),REG) &&
                external(((DeclaredType)e.getParameters().get(0).asType()).asElement(),REG) &&
                e.getEnclosingElement() instanceof TypeElement plugin &&
                plugin.equals(symbol(tree)) && plugin.getTypeParameters().isEmpty() &&
                plugin.getInterfaces().size()==1 && plugin.getInterfaces().get(0) instanceof DeclaredType p &&
                external(p.asElement(),PLUGIN) && p.asElement().getEnclosedElements().stream()
                    .anyMatch(q -> q instanceof ExecutableElement api && api.getSimpleName().contentEquals(METHOD) &&
                        unit.elements().overrides(e,api,plugin)),
                "Not the real JEI catalyst callback");
            var statement=m.getBody().getStatements().get(0);
            require(statement instanceof ExpressionStatementTree s && s.getExpression() instanceof MethodInvocationTree call &&
                call.getArguments().size()==2 && call.getTypeArguments().isEmpty() &&
                call.getMethodSelect() instanceof MemberSelectTree member && member.getIdentifier().contentEquals(SLOT) &&
                member.getExpression() instanceof IdentifierTree id &&
                symbol(m.getParameters().get(0)).equals(symbol(id)),
                "One stack and one category key must be sent directly to the JEI callback parameter");
            return (MethodInvocationTree)((ExpressionStatementTree)statement).getExpression();
        }
        void overload(MethodInvocationTree call, boolean edited) {
            require(symbol(call) instanceof ExecutableElement m && external(m.getEnclosingElement(),REG) &&
                m.getSimpleName().contentEquals(SLOT) && m.isDefault() && m.isVarArgs() &&
                m.getTypeParameters().isEmpty() && m.getParameters().size()==2 &&
                m.getReturnType().getKind()==TypeKind.VOID && named(m.getParameters().get(0).asType(),STACK) &&
                m.getParameters().get(1).asType() instanceof ArrayType varargs &&
                varargs.getComponentType() instanceof DeclaredType component &&
                named(component,edited ? TYPE : UID) && external(component.asElement(),edited ? TYPE : UID) &&
                (!edited || component.getTypeArguments().size()==1 &&
                    component.getTypeArguments().get(0) instanceof WildcardType w &&
                    w.getExtendsBound()==null && w.getSuperBound()==null),
                "Not JEI's stock ItemStack catalyst overload or wrong API generation");
        }
        ExpressionTree verifiedKey(ExpressionTree expression,String payload) {
            require(expression instanceof NewClassTree n && n.getClassBody()==null && n.getEnclosingExpression()==null &&
                n.getTypeArguments().isEmpty() && n.getArguments().size()==2 &&
                symbol(n) instanceof ExecutableElement ctor && ctor.getKind()==ElementKind.CONSTRUCTOR &&
                external(ctor.getEnclosingElement(),TYPE) && ctor.getParameters().size()==2 &&
                named(ctor.getParameters().get(0).asType(),UID) && named(ctor.getParameters().get(1).asType(),"java.lang.Class") &&
                type(n) instanceof DeclaredType t && named(t,TYPE) && t.getTypeArguments().size()==1 &&
                named(t.getTypeArguments().get(0),payload),
                "Unverified JEI RecipeType construction");
            var n=(NewClassTree)expression;
            literal(n.getArguments().get(1),payload);
            var key=n.getArguments().get(0);
            require(raw(n).equals(replacement(raw(key),payload)),"Noncanonical typed catalyst");
            return key;
        }
    }
    private static String replacement(String expression, String payload) {
        return "new "+TYPE+"<"+payload+">("+expression+", "+payload+".class)";
    }

    private static Plan link(List<HistoricJavaAttribution.Unit> units, TypedJeiRecipeIdentity.Identity id,
                             TypedJeiDrawable.Binding icon, boolean edited) {
        require(id.path().equals(icon.path()) && id.owner().equals(icon.category()),
            "Unrelated icon and recipe category");
        var types=new HashMap<String,Source>();
        var slots=new ArrayList<MethodInvocationTree>();
        for (var unit: units) {
            new TreePathScanner<Void,Void>() {
                @Override public Void visitClass(ClassTree c,Void unused) {
                    if(unit.trees().getElement(getCurrentPath()) instanceof TypeElement t) {
                        if(t.getNestingKind()==NestingKind.TOP_LEVEL)
                            require(types.put(owner(t),new Source(unit,c))==null,"Ambiguous catalyst owner");
                        require(!named(t.getSuperclass(),icon.plugin()),"An authored subclass can override the JEI callback");
                        for (var role:t.getInterfaces()) {
                            require(!named(role,REG),"Authored catalyst sink");
                            if(named(role,PLUGIN)) require(owner(t).equals(icon.plugin()),"Multiple JEI plugin owners");
                        }
                    }
                    return super.visitClass(c,unused);
                }
                @Override public Void visitMethod(MethodTree m,Void unused) {
                    if(m.getName().contentEquals(METHOD)) {
                        var e=unit.trees().getElement(getCurrentPath());
                        require(e!=null && owner(e.getEnclosingElement()).equals(icon.plugin()),"Foreign JEI callback");
                    }
                    return super.visitMethod(m,unused);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void unused) {
                    var n=t.getMethodSelect() instanceof MemberSelectTree ref ? ref.getIdentifier() :
                        ((IdentifierTree)t.getMethodSelect()).getName();
                    require(!n.contentEquals(METHOD) && !n.contentEquals("addRecipeCatalysts"),"Additional catalyst caller");
                    if(n.contentEquals(SLOT)) slots.add(t);
                    return super.visitMethodInvocation(t,unused);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void unused) {
                    require(!Set.of(METHOD,SLOT,"addRecipeCatalysts").contains(t.getName().toString()),
                        "Catalyst callback or sink escapes");
                    return super.visitMemberReference(t,unused);
                }
            }.scan(unit.tree(), null);
        }
        var category=types.get(id.owner());
        var plugin=types.get(icon.plugin());
        require(category!=null && plugin!=null && slots.size()==1,"Expected a unique category, plugin and catalyst");
        var sites=new ArrayList<Region>();
        var key=category.key(category.result("getUid",sites));
        category.literal(category.result("getRecipeClass",sites),id.payload());
        var site=types.get(owner(key.getEnclosingElement()));
        require(site!=null && site.unit.trees().getTree(key) instanceof VariableTree,"Missing category key source");
        var declaration=(VariableTree)site.unit.trees().getTree(key);
        var constant=TypedStaticResourceKey.read(site.unit,key,declaration);
        require(constant!=null,"The shared category UID must be constructed from checked namespace and path constants");
        sites.add(site.region(declaration));

        var method=plugin.method(METHOD);
        sites.add(plugin.region(method));
        var call=plugin.callback(method);
        require(call==slots.get(0),"Unowned catalyst invocation");
        plugin.overload(call,edited);
        var item=TypedJeiDrawable.inspectStack(plugin.unit,call.getArguments().get(0));
        require(!item.member().equals("AIR") || !Set.of("net.minecraft.world.item.Items",
            "net.minecraft.world.level.block.Blocks").contains(item.owner()),"An empty stack is not an active catalyst");
        require(item.owner().equals(icon.owner()) && item.member().equals(icon.member()) &&
            item.argument().equals(icon.argument()),"Catalyst and category icon do not read the same stock item");
        var expression=call.getArguments().get(1);
        var argument=edited ? plugin.verifiedKey(expression,id.payload()) : expression;
        require(key.equals(plugin.key(argument)),"Catalyst and category read different UID fields");
        var binding=new Binding(plugin.unit.relativePath(),method.getParameters().get(0).getName().toString(),
            item,constant.binding(),plugin.raw(argument));
        TypedJeiDrawable.Edit edit=null;
        if(!edited) {
            var span=plugin.region(argument);
            edit=new TypedJeiDrawable.Edit(span.path,plugin.unit.sourceSha(),plugin.unit.source(),
                (int)plugin.unit.tree().getLineMap().getLineNumber(span.from),span.from,span.to,
                replacement(binding.expression(),id.payload()));
        }
        return new Plan(id,icon,binding,List.copyOf(sites),edit);
    }
}

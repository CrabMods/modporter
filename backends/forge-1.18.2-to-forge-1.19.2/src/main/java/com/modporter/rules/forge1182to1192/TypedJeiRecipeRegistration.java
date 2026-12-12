package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/**
 * JEI 9 registers by ResourceLocation, not by the static element type of an arbitrary Collection.
 * Bind the key, category, payload and plugin in one javac graph before admitting a typed call.
 */
final class TypedJeiRecipeRegistration {
    private static final String PLUGIN="mezz.jei.api.IModPlugin";
    private static final String ANNOTATION="mezz.jei.api.JeiPlugin";
    private static final String CATEGORIES="mezz.jei.api.registration.IRecipeCategoryRegistration";
    static final String REGISTRATION="mezz.jei.api.registration.IRecipeRegistration";
    static final String RECIPE="mezz.jei.api.recipe.RecipeType";
    static final String RESOURCE="net.minecraft.resources.ResourceLocation";
    static final String LIST="java.util.List";
    static final String LOCAL="modporter$recipes";
    private static final Set<String> SCALARS=Set.of("java.lang.String","java.lang.Boolean","java.lang.Character",
        "java.lang.Integer","java.lang.Long","java.lang.Byte","java.lang.Short","java.lang.Float","java.lang.Double");

    record Key(String field,String id) {}
    record Category(String owner,String payload,Key key,int width,int height) {}
    record Binding(String path,String plugin,Category category,String supplier,String parameter) {}
    record Site(Binding binding,String sha,String original,int line,int start,int end,String replacement) {}
    record Plan(List<Site> sites) {}
    record Owner(HistoricJavaAttribution.Unit unit,TypeElement element,ClassTree tree) {
        TreePath path(Tree t){return Objects.requireNonNull(TreePath.getPath(unit.tree(),t));}
        Element symbol(Tree t){return unit.trees().getElement(path(t));}
        TypeMirror type(Tree t){return unit.trees().getTypeMirror(path(t));}
        int start(Tree t){return (int)unit.trees().getSourcePositions().getStartPosition(unit.tree(),t);}
        int end(Tree t){return (int)unit.trees().getSourcePositions().getEndPosition(unit.tree(),t);}
        String text(Tree t){
            int a=start(t),b=end(t);
            need(a>=0&&b>a&&b<=unit.source().length(),"Unknown registration source interval");
            return unit.source().substring(a,b);
        }
        MethodTree method(String name){
            var ms=tree.getMembers().stream().filter(t->t instanceof MethodTree m&&m.getName().contentEquals(name)).toList();
            need(ms.size()==1,"A unique declared "+name+" is required");
            var m=(MethodTree)ms.get(0);
            need(m.getBody()!=null&&m.getTypeParameters().isEmpty(),"Abstract or generic registration method");
            return m;
        }
        ExpressionTree result(String name){
            MethodTree m=method(name);
            var body=m.getBody().getStatements();
            need(m.getParameters().isEmpty()&&body.size()==1&&body.get(0) instanceof ReturnTree r&&
                r.getExpression()!=null,"The "+name+" return value is not direct");
            return ((ReturnTree)body.get(0)).getExpression();
        }
        int dimension(String name){
            var m=method(name);
            var value=result(name);
            need(m.getModifiers().getFlags().equals(Set.of(Modifier.PUBLIC))&&
                value instanceof LiteralTree n&&n.getValue() instanceof Integer i&&i>0,
                "JEI 11 registration requires already positive, side-effect-free dimensions");
            return (Integer)((LiteralTree)value).getValue();
        }
        boolean typeQualifier(ExpressionTree expr,Element owner){
            if(!(expr instanceof MemberSelectTree select))return false;
            return owner.equals(symbol(select.getExpression())) && owner instanceof TypeElement;
        }
        ExecutableElement direct(MethodInvocationTree call,String owner,String method){
            need(call.getTypeArguments().isEmpty()&&symbol(call) instanceof ExecutableElement,
                "Unresolved or explicit generic registration call");
            var element=(ExecutableElement)symbol(call);
            need(qn(element.getEnclosingElement()).equals(owner)&&element.getSimpleName().contentEquals(method)&&
                unit.trees().getPath(element)==null,"Not the pinned external "+method+" method");
            return element;
        }
    }
    static void need(boolean yes,String reason){
        if(!yes)throw new IllegalArgumentException(reason);
    }
    static String qn(Element e){return e instanceof TypeElement t?t.getQualifiedName().toString():"";}
    static boolean is(TypeMirror type,String name){return type instanceof DeclaredType d&&qn(d.asElement()).equals(name);}
    static String payload(TypeMirror type,String base){
        need(is(type,base)&&((DeclaredType)type).getTypeArguments().size()==1,
            "Raw, covariant or non-list JEI recipe source");
        var p=((DeclaredType)type).getTypeArguments().get(0);
        need(p instanceof DeclaredType d&&d.getTypeArguments().isEmpty(),"Non-concrete recipe payload");
        return qn(((DeclaredType)p).asElement());
    }
    private static boolean stableValue(TypeMirror t){
        return t.getKind().isPrimitive()||t instanceof DeclaredType d&&SCALARS.contains(qn(d.asElement()));
    }
    private static void checkPayload(String name,Map<String,Owner> graph){
        if(SCALARS.contains(name))return;
        Owner o=graph.get(name);
        need(o!=null&&o.element().getKind()==ElementKind.RECORD&&
            o.element().getRecordComponents().stream().allMatch(c->stableValue(c.asType()))&&
            o.tree().getMembers().stream().noneMatch(t->t instanceof MethodTree m&&
                Set.of("equals","hashCode","toString").contains(m.getName().toString())),
            "Recipe equality and hashing are not proved stable for this payload");
    }
    static Key key(Owner user,ExpressionTree expr,Map<String,Owner> graph){
        need(user.symbol(expr) instanceof VariableElement,"Expected the declared recipe key field");
        var field=(VariableElement)user.symbol(expr);
        var keyOwner=graph.get(qn(field.getEnclosingElement()));
        need(keyOwner!=null&&field.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL))&&
            field.getKind()==ElementKind.FIELD&&is(field.asType(),RESOURCE)&&
            (user.typeQualifier(expr,field.getEnclosingElement())||
                expr instanceof IdentifierTree&&field.getEnclosingElement().equals(user.element())),
            "Need a source-owned static final ResourceLocation without an evaluated qualifier");
        var declaration=keyOwner.unit().trees().getTree(field);
        need(declaration instanceof VariableTree,"The recipe key declaration is not in this source graph");
        var value=TypedStaticResourceKey.read(keyOwner.unit(),field,(VariableTree)declaration);
        need(value!=null,"A direct stock resource key with literal or constant inputs is required");
        return new Key(value.binding().field(),value.binding().id());
    }
    static void token(Owner o,ExpressionTree t,String expected){
        need(t instanceof MemberSelectTree m&&m.getIdentifier().contentEquals("class")&&
            qn(o.symbol(m.getExpression())).equals(expected),"Category class literal is not the exact payload");
    }
    private static Category describe(Owner o,String payload,Map<String,Owner> graph){
        checkPayload(payload,graph);
        need(o.tree().getMembers().stream().noneMatch(t->t instanceof MethodTree m&&m.getName().contentEquals("isHandled")),
            "The native JEI managers invoke isHandled a different number of times");
        for(String method:List.of("getUid","getRecipeClass"))
            need(o.method(method).getModifiers().getFlags().equals(Set.of(Modifier.PUBLIC)),
                "Synchronized or nonstandard identity getter");
        token(o,o.result("getRecipeClass"),payload);
        return new Category(qn(o.element()),payload,key(o,o.result("getUid"),graph),
            o.dimension("getWidth"),o.dimension("getHeight"));
    }
    static MethodTree callback(Owner o,String name,String role){
        MethodTree m=o.method(name);
        var method=(ExecutableElement)o.symbol(m);
        var plugin=o.unit().elements().getTypeElement(PLUGIN);
        need(method.getModifiers().equals(Set.of(Modifier.PUBLIC))&&method.getParameters().size()==1&&
            is(method.getParameters().get(0).asType(),role)&&method.getReturnType().getKind()==TypeKind.VOID&&
            plugin.getEnclosedElements().stream().anyMatch(e->e instanceof ExecutableElement p&&
                o.unit().elements().overrides(method,p,o.element())),"Unproved stock JEI callback "+name);
        return m;
    }
    static MethodInvocationTree invocation(Owner o,MethodTree m,StatementTree stmt,String role,String method){
        need(stmt instanceof ExpressionStatementTree e&&e.getExpression() instanceof MethodInvocationTree,
            "Register directly on the JEI callback parameter, without a branch or alias");
        var call=(MethodInvocationTree)((ExpressionStatementTree)stmt).getExpression();
        o.direct(call,role,method);
        need(call.getMethodSelect() instanceof MemberSelectTree select&&select.getExpression() instanceof IdentifierTree&&
            o.symbol(select.getExpression()).equals(o.symbol(m.getParameters().get(0))),
            "Registration receiver is not the native callback parameter");
        return call;
    }
    private static void factory(Owner o,ExpressionTree expr,String type){
        need(expr instanceof MethodInvocationTree,"Expected an immutable List factory");
        var factory=(MethodInvocationTree)expr;
        var symbol=(ExecutableElement)o.symbol(expr);
        need(symbol!=null&&qn(symbol.getEnclosingElement()).equals(LIST)&&
            Set.of("of","copyOf").contains(symbol.getSimpleName().toString())&&
            o.typeQualifier(factory.getMethodSelect(),symbol.getEnclosingElement())&&
            o.unit().trees().getPath(symbol)==null&&payload(o.type(expr),LIST).equals(type),
            "The list must come from a typed, immutable java.util.List factory");
    }
    private static String source(Owner plugin,ExpressionTree list,String type,Map<String,Owner> graph){
        need(list instanceof MethodInvocationTree c&&c.getArguments().isEmpty()&&c.getTypeArguments().isEmpty()&&
            plugin.symbol(list) instanceof ExecutableElement,"Expected a direct static typed list supplier");
        var supplier=(ExecutableElement)plugin.symbol(list);
        var producer=graph.get(qn(supplier.getEnclosingElement()));
        need(producer!=null&&supplier.getModifiers().contains(Modifier.STATIC)&&
            supplier.getTypeParameters().isEmpty()&&supplier.getParameters().isEmpty()&&
            plugin.typeQualifier(((MethodInvocationTree)list).getMethodSelect(),supplier.getEnclosingElement())&&
            payload(supplier.getReturnType(),LIST).equals(type)&&payload(plugin.type(list),LIST).equals(type),
            "Supplier list type must exactly match the registered payload, not a supertype");
        factory(producer,producer.result(supplier.getSimpleName().toString()),type);
        return qn(producer.element())+"#"+supplier.getSimpleName();
    }
    // Shared only by independently proved suppliers. A mutable source cannot
    // enter this class's closed factory check through the live-list member route.
    static String emit(Owner o,MethodInvocationTree call,StatementTree statement,
                               ExpressionTree list,ExpressionTree field,String type){
        // The first argument may run code or throw. A direct swap is not an equivalent rewrite.
        String source=o.unit().source();
        int start=o.start(statement),finish=o.end(statement),open=o.end(call.getMethodSelect());
        String prefix=source.substring(open,o.start(list));
        String separator=source.substring(o.end(list),o.start(field));
        String suffix=source.substring(o.end(field),finish);
        need(prefix.trim().equals("(")&&separator.trim().equals(",")&&suffix.trim().matches("\\)\\s*;")&&
            source.charAt(finish-1)==';'&&!source.contains(LOCAL),
            "Noncanonical registration punctuation or local name collision");
        String indent=source.substring(source.lastIndexOf('\n',start-1)+1,start);
        if(!indent.isBlank())indent="";
        String eol=source.contains("\r\n")?"\r\n":"\n";
        return "{"+eol+indent+"    final var "+LOCAL+" = "+o.text(list)+";"+eol+
            indent+"    "+o.text(call.getMethodSelect())+"(new "+RECIPE+"<>("+o.text(field)+", "+
            type+".class), "+LOCAL+");"+eol+indent+"}";
    }
    private static Site recipe(Owner o,MethodTree m,StatementTree stmt,Map<Key,Category> categories,
                               boolean target,Map<String,Owner> graph,Set<Tree> ignored){
        var u=o.unit();
        ExpressionTree list,field;
        MethodInvocationTree call;
        NewClassTree type=null;
        if(!target){
            call=invocation(o,m,stmt,REGISTRATION,"addRecipes");
            var signature=((ExecutableElement)o.symbol(call)).getParameters();
            need(signature.size()==2&&call.getArguments().size()==2&&is(signature.get(0).asType(),"java.util.Collection")&&
                is(signature.get(1).asType(),RESOURCE),"Only the old collection and UID overload is eligible");
            list=call.getArguments().get(0);field=call.getArguments().get(1);
        }else{
            need(stmt instanceof BlockTree block&&block.getStatements().size()==2&&
                block.getStatements().get(0) instanceof VariableTree,"Expected the stored list before the category key");
            var body=((BlockTree)stmt).getStatements();
            var local=(VariableTree)body.get(0);
            call=invocation(o,m,body.get(1),REGISTRATION,"addRecipes");
            var signature=((ExecutableElement)o.symbol(call)).getParameters();
            need(signature.size()==2&&call.getArguments().size()==2&&is(signature.get(0).asType(),RECIPE)&&
                is(signature.get(1).asType(),LIST)&&local.getModifiers().getFlags().equals(Set.of(Modifier.FINAL))&&
                local.getName().contentEquals(LOCAL)&&local.getInitializer()!=null&&
                call.getArguments().get(1) instanceof IdentifierTree id&&o.symbol(id).equals(o.symbol(local))&&
                call.getArguments().get(0) instanceof NewClassTree,"Lost the target typed invocation or value binding");
            type=(NewClassTree)call.getArguments().get(0);
            need(type.getClassBody()==null&&type.getEnclosingExpression()==null&&type.getArguments().size()==2&&
                o.symbol(type) instanceof ExecutableElement ctor&&qn(ctor.getEnclosingElement()).equals(RECIPE)&&
                u.trees().getPath(ctor)==null&&ctor.getParameters().size()==2&&
                is(ctor.getParameters().get(0).asType(),RESOURCE)&&is(ctor.getParameters().get(1).asType(),"java.lang.Class"),
                "The constructed recipe type is not the external JEI type");
            list=local.getInitializer();field=type.getArguments().get(0);
            ignored.add(local);ignored.add(type);
        }
        var category=categories.get(key(o,field,graph));
        need(category!=null,"UID does not refer to the exact registered category key");
        String payload=category.payload();
        if(type!=null){
            token(o,type.getArguments().get(1),payload);
            need(payload(o.type(type),RECIPE).equals(payload)&&
                payload(o.type(call.getArguments().get(1)),LIST).equals(payload),"Target payload or list changed");
        }
        var supplier=source(o,list,payload,graph);
        var binding=new Binding(u.relativePath(),qn(o.element()),category,supplier,m.getParameters().get(0).getName().toString());
        ignored.add(call);
        return new Site(binding,u.sourceSha(),u.source(),(int)u.tree().getLineMap().getLineNumber(o.start(stmt)),
            o.start(stmt),o.end(stmt),target?"":emit(o,call,stmt,list,field,payload));
    }

    static Plan inspect(List<HistoricJavaAttribution.Unit> units,boolean target,
                        List<TypedJeiRecipeIdentity.Claim> identities,Set<Tree> ignored){
        Map<String,Owner> graph=new TreeMap<>();
        Set<Tree> external=Collections.newSetFromMap(new IdentityHashMap<>());
        for(var u:units)new TreePathScanner<Void,Void>(){
            @Override public Void visitClass(ClassTree t,Void v){
                if(u.trees().getElement(getCurrentPath()) instanceof TypeElement owner){
                    for(var role:List.of(REGISTRATION,CATEGORIES,PLUGIN)){
                        var ext=u.elements().getTypeElement(role);
                        need(ext!=null&&u.trees().getPath(ext)==null,"Missing or authored JEI registration API");
                        if(u.types().isSubtype(owner.asType(),ext.asType())){
                            need(role.equals(PLUGIN)&&owner.getNestingKind()==NestingKind.TOP_LEVEL&&
                                owner.getKind()==ElementKind.CLASS&&owner.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL))&&
                                owner.getInterfaces().size()==1&&is(owner.getInterfaces().get(0),PLUGIN)&&
                                owner.getTypeParameters().isEmpty()&&is(owner.getSuperclass(),"java.lang.Object")&&
                                owner.getAnnotationMirrors().stream().anyMatch(a->is(a.getAnnotationType(),ANNOTATION)),
                                "Custom registration, indirect or open JEI plugin dispatch is not admitted");
                        }
                    }
                    if(owner.getNestingKind()==NestingKind.TOP_LEVEL)
                        need(graph.put(qn(owner),new Owner(u,owner,t))==null,"Competing source class");
                }
                return super.visitClass(t,v);
            }
            void inspectCall(Tree tree){
                if(u.trees().getElement(getCurrentPath()) instanceof ExecutableElement m){
                    String name=m.getSimpleName().toString(),owner=qn(m.getEnclosingElement());
                    if((owner.equals(REGISTRATION)&&name.equals("addRecipes"))||
                       (owner.equals(CATEGORIES)&&name.equals("addRecipeCategories")))external.add(tree);
                    if((name.equals("registerRecipes")||name.equals("registerCategories"))&&
                        u.types().isSubtype(m.getEnclosingElement().asType(),u.elements().getTypeElement(PLUGIN).asType()))
                        throw new IllegalArgumentException("An authored caller of the JEI lifecycle is outside the stock route");
                }
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){inspectCall(t);return super.visitMethodInvocation(t,v);}
            @Override public Void visitMemberReference(MemberReferenceTree t,Void v){inspectCall(t);return super.visitMemberReference(t,v);}
        }.scan(u.tree(),null);
        Map<String,Category> categories=new HashMap<>();
        Set<String> ids=new HashSet<>();
        for(var claim:identities){
            var identity=claim.identity();
            var category=describe(Objects.requireNonNull(graph.get(identity.owner())),identity.payload(),graph);
            need(ids.add(category.key().id()),"Two categories use the same ResourceLocation");
            categories.put(identity.owner(),category);
        }
        Set<String> claimed=new HashSet<>();
        List<Site> sites=new ArrayList<>();
        for(var plugin:graph.values()){
            if(plugin.element().getInterfaces().stream().noneMatch(t->is(t,PLUGIN)))continue;
            var register=callback(plugin,"registerCategories",CATEGORIES);
            Map<Key,Category> local=new HashMap<>();
            for(var stmt:register.getBody().getStatements()){
                var call=invocation(plugin,register,stmt,CATEGORIES,"addRecipeCategories");
                need(!call.getArguments().isEmpty()&&external.remove(call),"Missing category declaration");
                for(var entry:call.getArguments()){
                    need(entry instanceof NewClassTree c&&c.getClassBody()==null&&c.getEnclosingExpression()==null&&
                        c.getArguments().isEmpty(),"Require direct closed category construction");
                    var value=categories.get(qn(plugin.symbol(entry).getEnclosingElement()));
                    need(value!=null&&claimed.add(value.owner())&&local.put(value.key(),value)==null,
                        "Repeated or unresolved JEI category registration");
                }
            }
            var recipes=callback(plugin,"registerRecipes",REGISTRATION);
            Set<Key> seen=new HashSet<>();
            for(var stmt:recipes.getBody().getStatements()){
                var site=recipe(plugin,recipes,stmt,local,target,graph,ignored);
                seen.add(site.binding().category().key());
                sites.add(site);
            }
            need(!local.isEmpty()&&seen.equals(local.keySet()),"The plugin does not account for each category");
        }
        external.removeAll(ignored);
        need(external.isEmpty()&&!sites.isEmpty()&&claimed.equals(categories.keySet()),
            "External, incomplete or indirect JEI registration cohort");
        return new Plan(List.copyOf(sites));
    }
}


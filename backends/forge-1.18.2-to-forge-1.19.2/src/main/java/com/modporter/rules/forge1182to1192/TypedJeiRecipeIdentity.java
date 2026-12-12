package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** Transfer the concrete JEI 9 default, not a cached approximation of the category identity. */
final class TypedJeiRecipeIdentity {
    private static final String CATEGORY="mezz.jei.api.recipe.category.IRecipeCategory";
    private static final String TYPE="mezz.jei.api.recipe.RecipeType";
    private static final String UID="net.minecraft.resources.ResourceLocation";
    private static final String BUILDER="mezz.jei.api.gui.builder.IRecipeLayoutBuilder";
    private static final String FOCUS="mezz.jei.api.recipe.IFocusGroup";

    record Identity(String path,String owner,String payload,String classToken,List<String> calls) {}
    record Claim(Identity identity,String sha,String before,String after,int line,List<Edit> spans) {}
    record Refusal(String path,int line,String reason) {}
    record Plan(List<Claim> claims,List<Refusal> refusals) {}
    record Edit(int a,int b,String text) {}
    private static final class Hold extends Exception {
        private static final long serialVersionUID=1L;
        Hold(String message){super(message);}
    }
    private static void require(boolean test,String reason)throws Hold{if(!test)throw new Hold(reason);}
    private static String qualified(Element e){
        return e instanceof TypeElement t?t.getQualifiedName().toString():"";
    }
    private static boolean is(TypeMirror t,String name){
        return t instanceof DeclaredType d&&qualified(d.asElement()).equals(name);
    }
    private static boolean reserved(String name){
        return name.startsWith("mezz.jei.")||name.startsWith("net.minecraft.")||
               name.startsWith("net.minecraftforge.")||name.startsWith("com.mojang.");
    }

    static Plan inspect(List<HistoricJavaAttribution.Unit> units,boolean target){
        return inspect(units,target,Set.of());
    }

    static Plan inspect(List<HistoricJavaAttribution.Unit> units,boolean target,Set<Tree> resourceKeys){
        return inspect(units,target,resourceKeys,false);
    }

    /** The staged named profile verifies both source states on JEI 9, never relaxes the full-target profile. */
    static Plan inspectHistoricalBridge(List<HistoricJavaAttribution.Unit> units,boolean edited){
        return inspect(units,edited,Set.of(),true);
    }

    private static Plan inspect(List<HistoricJavaAttribution.Unit> units,boolean target,
                                Set<Tree> resourceKeys,boolean staged){
        List<Claim> claims=new ArrayList<>();
        List<Refusal> holds=new ArrayList<>();
        for(var u:units){
            String ns=u.tree().getPackageName()==null?"":u.tree().getPackageName()+".";
            if(reserved(ns)){
                holds.add(new Refusal(u.relativePath(),1,"Authored JEI, Minecraft, Forge or codec namespace"));
                continue;
            }
            new TreePathScanner<Void,Void>(){
                @Override public Void visitClass(ClassTree tree,Void unused){
                    if(u.trees().getElement(getCurrentPath()) instanceof TypeElement owner&&
                       owner.getInterfaces().stream().anyMatch(t->is(t,CATEGORY))){
                        var proof=new Proof(u,getCurrentPath(),tree,owner,target,resourceKeys,staged);
                        int line=(int)u.tree().getLineMap().getLineNumber(Math.max(0,proof.start(tree)));
                        try{
                            claims.add(proof.check(line));
                        }catch(Hold reason){
                            holds.add(new Refusal(u.relativePath(),line,reason.getMessage()));
                        }
                    }
                    return super.visitClass(tree,unused);
                }
            }.scan(u.tree(),null);
        }
        claims.sort(Comparator.comparing(c->c.identity().path()));
        if(claims.stream().map(c->c.identity().path()).distinct().count()!=claims.size())
            holds.add(new Refusal(claims.get(0).identity().path(),1,"Competing JEI categories in one compilation unit"));
        return new Plan(List.copyOf(claims),List.copyOf(holds));
    }

    /** Bind only the two getters and the new method on JEI 11. Legacy layout diagnostics stay separate. */
    static void verifyNamedMembers(List<HistoricJavaAttribution.Unit> units,List<Claim> original){
        var expected=new TreeMap<String,Identity>();
        for(var c:original)expected.put(c.identity().owner(),c.identity());
        for(var u:units)for(var declaration:u.tree().getTypeDecls()){
            if(!(declaration instanceof ClassTree t))continue;
            var path=TreePath.getPath(u.tree(),t);
            if(!(u.trees().getElement(path) instanceof TypeElement owner))continue;
            var prior=expected.remove(qualified(owner));
            if(prior==null)continue;
            var proof=new Proof(u,path,t,owner,true,Set.of(),false);
            try{
                proof.api=proof.stock(CATEGORY);
                require(prior.path().equals(u.relativePath())&&owner.getInterfaces().size()==1&&
                    owner.getInterfaces().get(0) instanceof DeclaredType base&&base.asElement().equals(proof.api)&&
                    base.getTypeArguments().size()==1&&base.getTypeArguments().get(0).getKind()==TypeKind.DECLARED&&
                    is(base.getTypeArguments().get(0),prior.payload()),"Changed category payload on target");
                var payload=((DeclaredType)owner.getInterfaces().get(0)).getTypeArguments().get(0);
                for(var member:t.getMembers())if(member instanceof MethodTree m&&proof.unique.contains(m.getName().toString()))
                    require(proof.callbacks.put(m.getName().toString(),m)==null,"Ambiguous category method on target");
                var uid=proof.callback("getUid",0,false);
                var token=proof.callback("getRecipeClass",0,false);
                require(uid.getReturnType().getKind()==TypeKind.DECLARED&&is(uid.getReturnType(),UID)&&
                    token.getReturnType().getKind()==TypeKind.DECLARED&&is(token.getReturnType(),"java.lang.Class")&&
                    token.getReturnType().toString().equals(prior.classToken()),"Changed getter on target");
                proof.markers(proof.callbacks.get("getUid"));
                proof.markers(proof.callbacks.get("getRecipeClass"));
                proof.verifyBridge(payload,uid,token);
            }catch(Hold reason){throw new IllegalArgumentException(reason.getMessage(),reason);}
        }
        if(!expected.isEmpty())throw new IllegalArgumentException("Missing category in target graph");
    }

    private static final class Proof {
        private final HistoricJavaAttribution.Unit u;
        private final TreePath path;
        private final ClassTree tree;
        private final TypeElement owner;
        private final boolean target,staged;
        private final Set<Tree> resourceKeys;
        private final List<Edit> edits=new ArrayList<>();
        private final Map<String,MethodTree> callbacks=new HashMap<>();
        private final Set<String> unique=Set.of("getUid","getRecipeClass","getRecipeType","setRecipe");
        private TypeElement api;

        Proof(HistoricJavaAttribution.Unit u,TreePath path,ClassTree tree,TypeElement owner,boolean target,Set<Tree> resourceKeys,boolean staged){
            this.staged=staged;
            this.u=u;this.path=path;this.tree=tree;this.owner=owner;this.target=target;this.resourceKeys=resourceKeys;
        }
        int start(Tree t){return (int)u.trees().getSourcePositions().getStartPosition(u.tree(),t);}
        int end(Tree t){return (int)u.trees().getSourcePositions().getEndPosition(u.tree(),t);}
        Element symbol(Tree t){return u.trees().getElement(TreePath.getPath(path,t));}
        String text(Tree t)throws Hold{
            int a=start(t),b=end(t);
            require(a>=0&&b>a&&b<=u.source().length(),"Unverified Java source interval");
            return u.source().substring(a,b);
        }
        TypeElement stock(String name)throws Hold{
            TypeElement e=u.elements().getTypeElement(name);
            require(e!=null&&u.trees().getPath(e)==null,"Required JEI or platform symbol is not external");
            return e;
        }
        boolean overrides(ExecutableElement method){
            return api.getEnclosedElements().stream().anyMatch(e->e instanceof ExecutableElement m&&
                u.elements().overrides(method,m,owner));
        }
        ExecutableElement callback(String name,int arity,boolean mustOverride)throws Hold{
            var source=callbacks.get(name);
            require(source!=null&&source.getBody()!=null&&symbol(source) instanceof ExecutableElement,
                "Missing direct concrete "+name+" contract");
            var m=(ExecutableElement)symbol(source);
            require(m.getParameters().size()==arity&&m.getModifiers().contains(Modifier.PUBLIC)&&
                !m.getModifiers().contains(Modifier.STATIC)&&m.getTypeParameters().isEmpty()&&
                m.getEnclosingElement().equals(owner)&&overrides(m)==mustOverride,
                "Mismatched JEI method contract: "+name);
            return m;
        }
        void markers(MethodTree getter)throws Hold{
            for(var a:getter.getModifiers().getAnnotations()){
                if(!qualified(symbol(a.getAnnotationType())).equals("java.lang.Override"))continue;
                require(!target&&Set.of("@Override","@java.lang.Override").contains(text(a)),
                    "Unexpected, escaped or commented override marker");
                edits.add(new Edit(start(a),end(a),""));
            }
        }

        /** An added method must not silently rebind calls inside the retained class. */
        List<String> invocations(){
            List<String> result=new ArrayList<>();
            new TreePathScanner<Void,Void>(){
                @Override public Void visitMethod(MethodTree t,Void v){
                    if(t==callbacks.get("getRecipeType"))return null;
                    return super.visitMethod(t,v);
                }
                void recordCall(){
                    if(resourceKeys.contains(getCurrentPath().getLeaf()))return;
                    Element e=u.trees().getElement(getCurrentPath());
                    if(e instanceof ExecutableElement m){
                        result.add(qualified(m.getEnclosingElement())+"#"+m.getSimpleName()+m.asType()+
                            ":"+JeiBindingTypes.shape(u.trees().getTypeMirror(getCurrentPath())));
                    }else result.add("<unattributed>");
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    recordCall();return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    recordCall();return super.visitNewClass(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    recordCall();return super.visitMemberReference(t,v);
                }
            }.scan(path,null);
            return List.copyOf(result);
        }

        void verifyBridge(TypeMirror payload,ExecutableElement uid,ExecutableElement token)throws Hold{
            var m=callback("getRecipeType",0,true);
            var source=callbacks.get("getRecipeType");
            require(is(m.getReturnType(),TYPE)&&m.getReturnType() instanceof DeclaredType d&&
                d.getTypeArguments().size()==1&&u.types().isSameType(d.getTypeArguments().get(0),payload)&&
                m.getModifiers().equals(Set.of(Modifier.PUBLIC))&&m.getThrownTypes().isEmpty(),
                "Target category type or bridge descriptor changed");
            var statements=source.getBody().getStatements();
            require(statements.size()==1&&statements.get(0) instanceof ReturnTree r&&
                r.getExpression() instanceof NewClassTree,"Target identity bridge must construct one fresh value");
            var make=(NewClassTree)((ReturnTree)statements.get(0)).getExpression();
            require(make.getEnclosingExpression()==null&&make.getClassBody()==null&&make.getArguments().size()==2&&
                symbol(make) instanceof ExecutableElement constructor&&
                constructor.getEnclosingElement().equals(stock(TYPE))&&constructor.getParameters().size()==2&&
                is(constructor.getParameters().get(0).asType(),UID)&&is(constructor.getParameters().get(1).asType(),"java.lang.Class"),
                "Constructor does not bind to the verified (ResourceLocation, Class) owner");
            for(int i=0;i<2;i++){
                var arg=make.getArguments().get(i);
                require(arg instanceof MethodInvocationTree call&&call.getArguments().isEmpty()&&
                    call.getMethodSelect() instanceof MemberSelectTree select&&
                    select.getExpression() instanceof IdentifierTree id&&id.getName().contentEquals("this")&&
                    (i==0?uid:token).equals(symbol(arg)),"Renamed, reordered or redirected identity getter");
            }
        }

        Claim check(int line)throws Hold{
            require(owner.getKind()==ElementKind.CLASS&&owner.getNestingKind()==NestingKind.TOP_LEVEL&&
                (owner.getModifiers().contains(Modifier.FINAL)||staged&&owner.getModifiers().isEmpty())&&
                is(owner.getSuperclass(),"java.lang.Object")&&
                owner.getInterfaces().size()==1&&owner.getTypeParameters().isEmpty()&&
                owner.getAnnotationMirrors().stream().allMatch(a->is(a.getAnnotationType(),"java.lang.SuppressWarnings")),
                staged?"The named identity stage requires an internal or final concrete category":
                    "Only final, direct, non-generic JEI categories have closed identity dispatch");
            api=stock(CATEGORY);
            var iface=(DeclaredType)owner.getInterfaces().get(0);
            require(iface.asElement().equals(api)&&iface.getTypeArguments().size()==1&&
                iface.getTypeArguments().get(0) instanceof DeclaredType type&&type.getTypeArguments().isEmpty()&&
                type.asElement() instanceof TypeElement t&&t.getTypeParameters().isEmpty()&&
                t.getNestingKind()==NestingKind.TOP_LEVEL&&!t.getQualifiedName().isEmpty(),
                "Need one concrete top-level recipe type, not a raw, wildcard or parameterized category");
            var payload=iface.getTypeArguments().get(0);
            String payloadName=qualified(((DeclaredType)payload).asElement());
            require(!reserved(payloadName)||u.trees().getPath(((DeclaredType)payload).asElement())==null,
                "Unverified payload declaration");
            require(api.getEnclosedElements().stream().anyMatch(e->e instanceof ExecutableElement m&&
                m.getSimpleName().contentEquals("getRecipeType")&&m.getParameters().isEmpty()&&
                is(m.getReturnType(),TYPE)&&m.isDefault()!=(target&&!staged)&&
                m.getModifiers().contains(Modifier.ABSTRACT)==(target&&!staged)),"Unexpected JEI identity API generation");
            stock(TYPE);stock(UID);
            for(var member:tree.getMembers())if(member instanceof MethodTree m&&
                (unique.contains(m.getName().toString())||staged&&m.getName().contentEquals("setIngredients"))){
                require(callbacks.put(m.getName().toString(),m)==null,"Overloaded JEI callback or identity getter");
            }
            require(callbacks.containsKey("getRecipeType")==target,"Authored recipe identity must not be replaced");
            var uid=callback("getUid",0,staged||!target);
            var token=callback("getRecipeClass",0,staged||!target);
            require(is(uid.getReturnType(),UID)&&is(token.getReturnType(),"java.lang.Class")&&
                ((DeclaredType)token.getReturnType()).getTypeArguments().size()==1,"Erased or non-stock getter return type");
            TypeMirror type=((DeclaredType)token.getReturnType()).getTypeArguments().get(0);
            if(type instanceof WildcardType wc)type=wc.getExtendsBound();
            require(type!=null&&u.types().isSameType(type,payload),"Recipe class token does not match the category payload");
            var layout=callback("setRecipe",3,true);
            if(staged&&is(layout.getParameters().get(0).asType(),"mezz.jei.api.gui.IRecipeLayout")){
                var data=stock("mezz.jei.api.ingredients.IIngredients").asType();
                var ingredients=callback("setIngredients",2,true);
                require(u.types().isSameType(layout.getParameters().get(1).asType(),payload)&&
                    u.types().isSameType(layout.getParameters().get(2).asType(),data)&&
                    u.types().isSameType(ingredients.getParameters().get(0).asType(),payload)&&
                    u.types().isSameType(ingredients.getParameters().get(1).asType(),data),
                    "Old layout and ingredient callbacks are not a verified pair");
            }else require(is(layout.getParameters().get(0).asType(),BUILDER)&&
                u.types().isSameType(layout.getParameters().get(1).asType(),payload)&&
                is(layout.getParameters().get(2).asType(),FOCUS),"Legacy layout/focus callbacks require an independent proof");
            markers(callbacks.get("getUid"));markers(callbacks.get("getRecipeClass"));
            var calls=invocations();
            require(!calls.contains("<unattributed>"),"Ambiguous call in the category");
            var identity=new Identity(u.relativePath(),qualified(owner),payloadName,token.getReturnType().toString(),calls);
            if(target){
                verifyBridge(payload,uid,token);
                return new Claim(identity,u.sourceSha(),u.source(),u.source(),line,List.of());
            }
            String eol=u.source().contains("\r\n")?"\r\n":"\n";
            int brace=end(tree)-1;
            require(brace>start(tree)&&brace<u.source().length()&&u.source().charAt(brace)=='}',
                "Noncanonical class closing token");
            String bridge=String.join(eol,"","    @java.lang.Override",
                "    public "+TYPE+"<"+payloadName+"> getRecipeType() {",
                "        return new "+TYPE+"<>(this.getUid(), this.getRecipeClass());","    }","");
            edits.add(new Edit(brace,brace,bridge));
            var after=new StringBuilder(u.source());
            edits.sort(Comparator.comparingInt(Edit::a).reversed());
            int previous=u.source().length();
            for(var edit:edits){
                require(edit.b()<=previous,"Overlapping JEI identity edits");
                after.replace(edit.a(),edit.b(),edit.text());previous=edit.a();
            }
            return new Claim(identity,u.sourceSha(),u.source(),after.toString(),line,List.copyOf(edits));
        }
    }
}


package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** A private primitive predicate may borrow the callback's single RNG without exporting its descriptor. */
final class TypedPrivateOreEntropyReview {
    private static final String FEATURE="net.minecraft.world.level.levelgen.feature.";
    private static final String ORE=FEATURE+"OreFeature", CONTEXT=FEATURE+"FeaturePlaceContext";
    private static final String CONFIG=FEATURE+"configurations.OreConfiguration";
    private static final String JAVA_RANDOM="java.util.Random", RANDOM_SOURCE="net.minecraft.util.RandomSource";

    record Edit(String path,String sha,int start,int end,String before,String after) {}
    record Refusal(String path,long line,String reason) {}
    record Identity(String path,String owner,String normalizedClassSha,int descriptors,int draws) {}
    record Plan(List<Edit> edits,List<Refusal> refusals,List<Identity> identities) {}
    private static final class Hold extends Exception {
        private static final long serialVersionUID=1L;
        Hold(String message){super(message);}
    }
    private static void require(boolean valid,String reason)throws Hold {
        if(!valid)throw new Hold(reason);
    }

    static Plan inspect(List<HistoricJavaAttribution.Unit> units,boolean target){
        var edits=new ArrayList<Edit>();
        var holds=new ArrayList<Refusal>();
        var identities=new ArrayList<Identity>();
        for(var u:units){
            String ns=u.tree().getPackageName()==null?"":u.tree().getPackageName().toString()+".";
            if(ns.startsWith("net.minecraft.")||ns.startsWith("net.minecraftforge.")||
               ns.startsWith("com.mojang.serialization.")){
                holds.add(new Refusal(u.relativePath(),1,"Authored game, Forge or codec namespace"));
                continue;
            }
            new TreePathScanner<Void,Void>(){
                @Override public Void visitClass(ClassTree tree,Void ignored){
                    if(u.trees().getElement(getCurrentPath()) instanceof TypeElement owner&&
                       owner.getSuperclass() instanceof DeclaredType base&&
                       base.asElement() instanceof TypeElement parent&&parent.getQualifiedName().contentEquals(ORE)&&
                       hasBorrow(tree)){
                        var proof=new Proof(u,getCurrentPath(),tree,owner,target);
                        try{
                            var identity=proof.check();
                            identities.add(identity);
                            if(!target)edits.addAll(proof.spans);
                        }catch(Hold reason){
                            long line=u.tree().getLineMap().getLineNumber(proof.start(tree));
                            holds.add(new Refusal(u.relativePath(),line,reason.getMessage()));
                        }
                    }
                    return super.visitClass(tree,ignored);
                }
            }.scan(u.tree(),null);
        }
        identities.sort(Comparator.comparing(Identity::path).thenComparing(Identity::owner));
        return new Plan(List.copyOf(edits),List.copyOf(holds),List.copyOf(identities));
    }

    private static boolean hasBorrow(ClassTree tree){
        boolean[] found={false};
        new TreeScanner<Void,Void>(){
            @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                if(t.getMethodSelect() instanceof MemberSelectTree m&&m.getIdentifier().contentEquals("random"))
                    found[0]=true;
                return super.visitMethodInvocation(t,v);
            }
        }.scan(tree,null);
        return found[0];
    }

    private static ExpressionTree unwrap(ExpressionTree t){
        while(t instanceof ParenthesizedTree p)t=p.getExpression();
        return t;
    }

    private static final class Proof {
        private final HistoricJavaAttribution.Unit u;
        private final TreePath path;
        private final ClassTree tree;
        private final TypeElement owner;
        private final String rng;
        private final Map<ExecutableElement,MethodTree> helpers=new LinkedHashMap<>();
        private final Set<ExecutableElement> reached=new HashSet<>();
        private final List<Edit> spans=new ArrayList<>();
        private int draws;
        private int remaining=192;

        Proof(HistoricJavaAttribution.Unit u,TreePath path,ClassTree tree,TypeElement owner,boolean target){
            this.u=u;this.path=path;this.tree=tree;this.owner=owner;this.rng=target?RANDOM_SOURCE:JAVA_RANDOM;
        }
        int start(Tree t){return (int)u.trees().getSourcePositions().getStartPosition(u.tree(),t);}
        int end(Tree t){return (int)u.trees().getSourcePositions().getEndPosition(u.tree(),t);}
        Element symbol(Tree t){return u.trees().getElement(TreePath.getPath(path,t));}
        boolean is(TypeMirror type,String name){
            return type instanceof DeclaredType dt&&dt.asElement() instanceof TypeElement c&&
                c.getQualifiedName().contentEquals(name)&&u.trees().getPath(c)==null;
        }
        boolean method(Element e,String type,String name){
            return e instanceof ExecutableElement m&&m.getSimpleName().contentEquals(name)&&
                m.getEnclosingElement() instanceof TypeElement c&&is(c.asType(),type)&&
                !m.getModifiers().contains(Modifier.STATIC);
        }
        boolean variable(ExpressionTree expression,VariableElement variable){
            var expr=unwrap(expression);
            return expr instanceof IdentifierTree&&variable.equals(symbol(expr));
        }
        boolean generic(TypeMirror type,String external){
            return is(type,external)&&type instanceof DeclaredType d&&
                d.getTypeArguments().size()==1&&is(d.getTypeArguments().get(0),CONFIG);
        }
        void descriptor(VariableTree decl)throws Hold{
            int a=start(decl.getType()),b=end(decl.getType());
            require(a>=0&&b>a&&b<=u.source().length(),"Invalid original RNG type coordinates");
            String original=u.source().substring(a,b);
            require(original.equals(rng)||(rng.equals(JAVA_RANDOM)&&original.equals("Random")),
                "Only exact Java RNG type tokens are supported; inferred, annotated or escaped types are not");
            spans.add(new Edit(u.relativePath(),u.sourceSha(),a,b,original,RANDOM_SOURCE));
        }

        Identity check()throws Hold{
            require(owner.getNestingKind()==NestingKind.TOP_LEVEL&&owner.getModifiers().contains(Modifier.FINAL)&&
                is(owner.getSuperclass(),ORE)&&owner.getInterfaces().isEmpty()&&owner.getTypeParameters().isEmpty()&&
                owner.getAnnotationMirrors().isEmpty(),"Open, nested or redirected OreFeature hierarchy");
            require(end(tree)>start(tree)&&end(tree)-start(tree)<=65536&&tree.getMembers().size()<=12,
                "Unbounded callback graph");
            MethodTree entry=null;
            int constructors=0;
            for(Tree member:tree.getMembers()){
                if(!(member instanceof MethodTree t)||!(symbol(t) instanceof ExecutableElement m)||
                   t.getBody()==null||m.isVarArgs()||!m.getTypeParameters().isEmpty()||!m.getThrownTypes().isEmpty())
                    throw new Hold("Fields, nested types, initializers or unusual method contracts are outside this scope");
                if(m.getKind()==ElementKind.CONSTRUCTOR){
                    constructors++;
                    var body=t.getBody().getStatements();
                    require(m.getParameters().size()==1&&generic(m.getParameters().get(0).asType(),"com.mojang.serialization.Codec")&&
                        body.size()==1&&body.get(0) instanceof ExpressionStatementTree line&&
                        line.getExpression() instanceof MethodInvocationTree call&&
                        method(symbol(call),ORE,"<init>")&&call.getArguments().size()==1&&
                        variable(call.getArguments().get(0),m.getParameters().get(0)),
                        "Constructor must only forward the OreConfiguration codec");
                }else if(m.getSimpleName().contentEquals("place")){
                    require(entry==null&&m.getModifiers().equals(Set.of(Modifier.PUBLIC))&&
                        m.getReturnType().getKind()==TypeKind.BOOLEAN&&m.getParameters().size()==1&&
                        generic(m.getParameters().get(0).asType(),CONTEXT)&&m.getAnnotationMirrors().size()==1&&
                        is(m.getAnnotationMirrors().get(0).getAnnotationType(),"java.lang.Override"),
                        "Not a single native OreFeature.place override");
                    entry=t;
                }else{
                    var args=m.getParameters();
                    require(m.getModifiers().equals(Set.of(Modifier.PRIVATE,Modifier.STATIC))&&
                        m.getAnnotationMirrors().isEmpty()&&m.getReturnType().getKind()==TypeKind.BOOLEAN&&
                        !args.isEmpty()&&is(args.get(0).asType(),rng)&&
                        args.stream().skip(1).allMatch(p->p.asType().getKind().isPrimitive())&&
                        args.stream().allMatch(p->p.getAnnotationMirrors().isEmpty())&&
                        t.getBody().getStatements().size()==1&&t.getBody().getStatements().get(0) instanceof ReturnTree,
                        "Only private static primitive predicates may borrow the RNG; no exported descriptor edits");
                    helpers.put(m,t);
                    descriptor(t.getParameters().get(0));
                }
            }
            require(entry!=null&&constructors==1&&!helpers.isEmpty(),"Missing original place, codec or private predicate");
            verifyEntry(entry);
            require(reached.size()==helpers.size()&&draws>0,"Unreachable helper or no bounded draw");
            var normalized=new StringBuilder(u.source().substring(start(tree),end(tree)));
            for(var e:spans.stream().sorted(Comparator.comparingInt(Edit::start).reversed()).toList())
                normalized.replace(e.start-start(tree),e.end-start(tree),"#BORROWED_RNG#");
            try{
                var bytes=normalized.toString().getBytes(StandardCharsets.UTF_8);
                var hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
                return new Identity(u.relativePath(),owner.getQualifiedName().toString(),hash,spans.size(),draws);
            }catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
        }

        void verifyEntry(MethodTree entry)throws Hold{
            var ctx=(VariableElement)symbol(entry.getParameters().get(0));
            var lines=entry.getBody().getStatements();
            require(lines.size()==3&&lines.get(0) instanceof IfTree guard&&exact(guard,ctx),
                "Missing original exact native FeaturePlaceContext guard");
            if(!(lines.get(1) instanceof VariableTree local)||!(symbol(local) instanceof VariableElement borrowed)||
                !is(borrowed.asType(),rng)||!borrowed.getAnnotationMirrors().isEmpty()||
                !(local.getInitializer() instanceof MethodInvocationTree read)||!read.getArguments().isEmpty()||
                !read.getTypeArguments().isEmpty()||!(read.getMethodSelect() instanceof MemberSelectTree selector)||
                !variable(selector.getExpression(),ctx)||!method(symbol(read),CONTEXT,"random"))
                throw new Hold("The local must borrow exactly context.random(), without creating a stream");
            descriptor(local);
            if(!(lines.get(2) instanceof ReturnTree ret)||!(unwrap(ret.getExpression()) instanceof BinaryTree and)||
               and.getKind()!=Tree.Kind.CONDITIONAL_AND||!(unwrap(and.getRightOperand()) instanceof MethodInvocationTree proceed)||
               !method(symbol(proceed),ORE,"place")||!(proceed.getMethodSelect() instanceof MemberSelectTree m)||
               !(m.getExpression() instanceof IdentifierTree id)||!id.getName().contentEquals("super")||
               !proceed.getTypeArguments().isEmpty()||proceed.getArguments().size()!=1||!variable(proceed.getArguments().get(0),ctx))
                throw new Hold("The original short-circuited super.place(context) must remain intact");
            expression(and.getLeftOperand(),borrowed,Set.of());
        }
        boolean exact(IfTree guard,VariableElement ctx){
            StatementTree then=guard.getThenStatement();
            if(then instanceof BlockTree block&&block.getStatements().size()==1)then=block.getStatements().get(0);
            return guard.getElseStatement()==null&&then instanceof ReturnTree ret&&
                unwrap(ret.getExpression()) instanceof LiteralTree lit&&Boolean.FALSE.equals(lit.getValue())&&
                unwrap(guard.getCondition()) instanceof BinaryTree test&&test.getKind()==Tree.Kind.NOT_EQUAL_TO&&
                unwrap(test.getLeftOperand()) instanceof MethodInvocationTree get&&get.getArguments().isEmpty()&&
                get.getMethodSelect() instanceof MemberSelectTree sel&&variable(sel.getExpression(),ctx)&&
                method(symbol(get),"java.lang.Object","getClass")&&
                unwrap(test.getRightOperand()) instanceof MemberSelectTree cls&&cls.getIdentifier().contentEquals("class")&&
                symbol(cls.getExpression()) instanceof TypeElement e&&is(e.asType(),CONTEXT);
        }

        void expression(ExpressionTree raw,VariableElement borrowed,Set<? extends Element> values)throws Hold{
            require(--remaining>=0,"Predicate exceeds bounded expression scope");
            ExpressionTree expr=unwrap(raw);
            if(expr instanceof LiteralTree literal){
                Object value=literal.getValue();
                require(value instanceof Number||value instanceof Boolean||value instanceof Character,"Only primitive constants");
            }else if(expr instanceof IdentifierTree){
                require(values.contains(symbol(expr)),"Free variable, escaped random or mutable predicate state");
            }else if(expr instanceof BinaryTree pair){
                expression(pair.getLeftOperand(),borrowed,values);
                expression(pair.getRightOperand(),borrowed,values);
            }else if(expr instanceof UnaryTree op&&Set.of(Tree.Kind.UNARY_MINUS,Tree.Kind.UNARY_PLUS,
                Tree.Kind.LOGICAL_COMPLEMENT,Tree.Kind.BITWISE_COMPLEMENT).contains(op.getKind())){
                expression(op.getExpression(),borrowed,values);
            }else if(expr instanceof ConditionalExpressionTree choice){
                expression(choice.getCondition(),borrowed,values);
                expression(choice.getTrueExpression(),borrowed,values);
                expression(choice.getFalseExpression(),borrowed,values);
            }else if(expr instanceof MethodInvocationTree call&&call.getTypeArguments().isEmpty()&&
                symbol(call) instanceof ExecutableElement callee){
                var args=call.getArguments();
                if(call.getMethodSelect() instanceof MemberSelectTree select&&variable(select.getExpression(),borrowed)){
                    String name=callee.getSimpleName().toString();
                    require(method(callee,rng,name)&&((args.isEmpty()&&(name.equals("nextDouble")||name.equals("nextFloat")))||
                        (name.equals("nextInt")&&args.size()==1&&unwrap(args.get(0)) instanceof LiteralTree n&&
                         n.getValue() instanceof Integer bound&&bound>0)),"Unproved RNG operation, Gaussian, dynamic or invalid bound");
                    draws++;
                }else{
                    var helper=helpers.get(callee);
                    require(helper!=null&&call.getMethodSelect() instanceof IdentifierTree&&reached.add(callee)&&
                        !args.isEmpty()&&variable(args.get(0),borrowed),"Unowned, recursive, repeated or aliased helper call");
                    for(int i=1;i<args.size();i++)expression(args.get(i),borrowed,values);
                    var ps=callee.getParameters();
                    var ret=(ReturnTree)helper.getBody().getStatements().get(0);
                    int prior=draws;
                    expression(ret.getExpression(),ps.get(0),Set.copyOf(ps.subList(1,ps.size())));
                    require(draws>prior,"Every migrated helper must forward or consume the borrowed stream");
                }
            }else throw new Hold("Unsupported expression, mutation, capture or RNG escape");
        }
    }
}


package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** Both stock factories call the checked two-string constructor. Do not evaluate an arbitrary qualifier. */
final class TypedStaticResourceKey {
    private static final String RESOURCE="net.minecraft.resources.ResourceLocation";
    private static final String FACTORY="fromNamespaceAndPath";

    record Binding(String path,String field,String id,String arguments) {}
    record Edit(Binding binding,String sha,String original,int line,int start,int end,String replacement) {}
    record Plan(List<Binding> bindings,List<Edit> edits) {}

    private static String qn(Element element){
        return element instanceof TypeElement e ? e.getQualifiedName().toString() : "";
    }
    private static boolean named(TypeMirror t,String name){
        return t instanceof DeclaredType d&&qn(d.asElement()).equals(name);
    }
    private static String constant(HistoricJavaAttribution.Unit u,ExpressionTree t){
        if(t instanceof LiteralTree n&&n.getValue() instanceof String s)return s;
        if(u.trees().getElement(TreePath.getPath(u.tree(),t)) instanceof VariableElement f&&
            f.getKind()==ElementKind.FIELD&&f.getConstantValue() instanceof String s&&
            f.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL))&&
            (t instanceof IdentifierTree||t instanceof MemberSelectTree select&&
                f.getEnclosingElement().equals(u.trees().getElement(TreePath.getPath(u.tree(),select.getExpression())))))return s;
        return null;
    }
    private static int start(HistoricJavaAttribution.Unit u,Tree t){
        return (int)u.trees().getSourcePositions().getStartPosition(u.tree(),t);
    }
    private static int end(HistoricJavaAttribution.Unit u,Tree t){
        return (int)u.trees().getSourcePositions().getEndPosition(u.tree(),t);
    }
    static Edit read(HistoricJavaAttribution.Unit u,VariableElement field,VariableTree declaration){
        if(field.getKind()!=ElementKind.FIELD||!field.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL))||
            !(field.getEnclosingElement() instanceof TypeElement owner)||owner.getNestingKind()!=NestingKind.TOP_LEVEL||
            !named(field.asType(),RESOURCE))return null;
        return readExpression(u,declaration.getInitializer(),owner.getQualifiedName()+"#"+field.getSimpleName());
    }
    static Edit readExpression(HistoricJavaAttribution.Unit u,ExpressionTree init,String key){
        if(init==null)return null;
        var path=TreePath.getPath(u.tree(),init);
        if(path==null||!(u.trees().getElement(path) instanceof ExecutableElement m)||
            !qn(m.getEnclosingElement()).equals(RESOURCE)||u.trees().getPath(m.getEnclosingElement())!=null||
            m.getParameters().size()!=2||m.getParameters().stream().anyMatch(p->!named(p.asType(),"java.lang.String")))
            return null;
        int from=start(u,init),to;
        List<? extends ExpressionTree> args;
        boolean constructor=init instanceof NewClassTree;
        if(init instanceof NewClassTree create){
            if(m.getKind()!=ElementKind.CONSTRUCTOR||create.getClassBody()!=null||create.getEnclosingExpression()!=null||
                !create.getTypeArguments().isEmpty())return null;
            to=end(u,create.getIdentifier());args=create.getArguments();
            if(from<0||to<=from||to>u.source().length()||
                !u.source().substring(from,to).matches("new\\s+(?:net\\.minecraft\\.resources\\.)?ResourceLocation"))
                return null;
        }else if(init instanceof MethodInvocationTree factory){
            if(!m.getSimpleName().contentEquals(FACTORY)||!m.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC))||
                !named(m.getReturnType(),RESOURCE)||!factory.getTypeArguments().isEmpty()||
                !(factory.getMethodSelect() instanceof MemberSelectTree select)||
                !m.getEnclosingElement().equals(u.trees().getElement(TreePath.getPath(u.tree(),select.getExpression()))))return null;
            to=end(u,factory.getMethodSelect());args=factory.getArguments();
        }else return null;
        int last=end(u,init);
        if(args.size()!=2||from<0||to<=from||last<=to||last>u.source().length())return null;
        String ns=constant(u,args.get(0)),id=constant(u,args.get(1));
        if(ns==null||id==null||!ns.matches("[a-z0-9_.-]+")||!id.matches("[a-z0-9_./-]+"))return null;
        Binding binding=new Binding(u.relativePath(),key,ns+":"+id,u.source().substring(to,last));
        return new Edit(binding,u.sourceSha(),u.source(),(int)u.tree().getLineMap().getLineNumber(from),
            from,to,constructor?RESOURCE+"."+FACTORY:"");
    }
    static Plan inspect(List<HistoricJavaAttribution.Unit> units,Set<Tree> accounted){
        return inspect(units,accounted,false);
    }
    static Plan inspect(List<HistoricJavaAttribution.Unit> units,Set<Tree> accounted,boolean refuseUnsupported){
        List<Edit> edits=new ArrayList<>();
        List<Binding> bindings=new ArrayList<>();
        for(var u:units){
            new TreePathScanner<Void,Void>(){
                @Override public Void visitVariable(VariableTree t,Void v){
                    if(u.trees().getElement(getCurrentPath()) instanceof VariableElement field){
                        var edit=read(u,field,t);
                        if(refuseUnsupported&&edit==null&&field.getKind()==ElementKind.FIELD&&
                            field.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL))&&
                            named(field.asType(),RESOURCE)&&t.getInitializer() instanceof NewClassTree)
                            throw new IllegalArgumentException("Resource constructor needs a direct, constant namespace and path");
                        if(edit!=null){
                            bindings.add(edit.binding());
                            accounted.add(t.getInitializer());
                            if(!edit.replacement().isEmpty())edits.add(edit);
                        }
                    }
                    return super.visitVariable(t,v);
                }
            }.scan(u.tree(),null);
        }
        bindings.sort(Comparator.comparing(Binding::field));
        return new Plan(List.copyOf(bindings),List.copyOf(edits));
    }
}


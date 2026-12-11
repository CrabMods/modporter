package com.modporter.rules.backport;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import java.util.*;

final class OwnedCraftSnapshotShape {
    static final String CRAFT="net.minecraft.world.inventory.CraftingContainer";
    static final String TRANSIENT="net.minecraft.world.inventory.TransientCraftingContainer";
    record Match(VariableDeclarator owned,ObjectCreationExpr factory,MethodCallExpr snapshots,MethodCallExpr empty) {}
    private OwnedCraftSnapshotShape() {}
    static List<Match> scan(CompilationUnit unit) {
        var pairs=new ArrayList<Match>();
        for(var field:unit.findAll(FieldDeclaration.class)) {
            if(!field.isFinal()||field.isStatic()||field.getVariables().size()!=1
               ||!(field.getParentNode().orElse(null) instanceof ClassOrInterfaceDeclaration clazz))continue;
            var owned=field.getVariable(0);
            if(!nativeType(unit,owned.getTypeAsString(),CRAFT)
               ||!(owned.getInitializer().orElse(null) instanceof ObjectCreationExpr factory)
               ||!nativeType(unit,factory.getType().getNameWithScope(),TRANSIENT)||factory.getAnonymousClassBody().isPresent()
               ||factory.getScope().isPresent()||factory.getArguments().size()!=3
               ||!(factory.getArgument(0) instanceof ThisExpr host)||host.getTypeName().isPresent())continue;
            String name=owned.getNameAsString();
            for(var size:clazz.findAll(MethodCallExpr.class)) {
                if(!method(size,"size",0)||!sameLexicalClass(size,clazz)||!(size.getScope().orElse(null) instanceof MethodCallExpr list)
                   ||!method(list,"toList",0)||!(list.getScope().orElse(null) instanceof MethodCallExpr filter)||!method(filter,"filter",1)
                   ||!(filter.getScope().orElse(null) instanceof MethodCallExpr stream)||!method(stream,"stream",0)
                   ||!(stream.getScope().orElse(null) instanceof MethodCallExpr snapshot)||!method(snapshot,"getItems",0)
                   ||!(snapshot.getScope().orElse(null) instanceof FieldAccessExpr select)||!select.getNameAsString().equals(name)
                   ||!(select.getScope() instanceof ThisExpr t)||t.getTypeName().isPresent()
                   ||!(filter.getArgument(0) instanceof LambdaExpr pred)||pred.getParameters().size()!=1
                   ||!(pred.getExpressionBody().orElse(null) instanceof UnaryExpr no)||no.getOperator()!=UnaryExpr.Operator.LOGICAL_COMPLEMENT
                   ||!(no.getExpression() instanceof MethodCallExpr empty)||!method(empty,"isEmpty",0)
                   ||!(empty.getScope().orElse(null) instanceof NameExpr item)
                   ||!item.getNameAsString().equals(pred.getParameter(0).getNameAsString())
                   ||!snapshot.getAllContainedComments().isEmpty())continue;
                pairs.add(new Match(owned,factory,snapshot,empty));
            }
        }
        return List.copyOf(pairs);
    }
    private static boolean method(MethodCallExpr m,String name,int arity){
        return m.getNameAsString().equals(name)&&m.getArguments().size()==arity&&m.getTypeArguments().isEmpty();
    }
    private static boolean sameLexicalClass(Node node,ClassOrInterfaceDeclaration owner) {
        for(Node n=node.getParentNode().orElse(null);n!=null;n=n.getParentNode().orElse(null)) {
            if(n==owner)return true;
            if(n instanceof ClassOrInterfaceDeclaration || n instanceof EnumDeclaration || n instanceof RecordDeclaration
              || n instanceof ObjectCreationExpr x&&x.getAnonymousClassBody().isPresent())return false;
        }
        return false;
    }
    private static boolean nativeType(CompilationUnit u,String current,String full) {
        if(current.equals(full))return true;
        String simple=full.substring(full.lastIndexOf('.')+1);
        if(!current.equals(simple))return false;
        var explicit=u.getImports().stream().filter(i->!i.isStatic()&&!i.isAsterisk()&&i.getName().getIdentifier().equals(simple))
            .map(i->i.getNameAsString()).toList();
        if(!explicit.isEmpty())return explicit.equals(List.of(full));
        String namedPackage=full.substring(0,full.lastIndexOf('.'));
        return u.getImports().stream().anyMatch(i->!i.isStatic()&&i.isAsterisk()&&i.getNameAsString().equals(namedPackage));
    }
}

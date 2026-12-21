package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import java.net.URI;
import java.util.*;

/** Compiler-only inputs. An old binary exposes only an inlinable constant, never a runtime type. */
final class NativeRegistryCompilerCompanions {
    record Scope(Map<String,String> sources,Map<String,String> constants) {
        static Scope empty(){return new Scope(Map.of(),Map.of());}
        boolean enabled(){return !constants.isEmpty()||!sources.isEmpty();}
    }
    static JavaFileObject unit(String name,String text)throws Exception{
        return new SimpleJavaFileObject(new URI("string",null,"/"+name,null),JavaFileObject.Kind.SOURCE){
            @Override public CharSequence getCharContent(boolean ignored){return text;}
        };
    }
    static List<JavaFileObject> units(JavaFileObject main,Scope s)throws Exception{
        var out=new ArrayList<JavaFileObject>();out.add(main);
        for(var entry:s.sources().entrySet())out.add(unit(entry.getKey().replace('.','/')+".java",entry.getValue()));
        return out;
    }
    static boolean isPrimary(CompilationUnitTree unit,JavaFileObject file){return unit.getSourceFile().toUri().equals(file.toUri());}

    static String string(TreePath value,Trees trees,boolean typed) {
        if(value.getLeaf() instanceof LiteralTree t&&t.getValue() instanceof String text)return text;
        if(typed&&(value.getLeaf() instanceof MemberSelectTree||value.getLeaf() instanceof IdentifierTree)&&
            trees.getElement(value) instanceof VariableElement v&&v.getKind()==ElementKind.FIELD&&
            v.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL))&&
            v.asType().toString().equals("java.lang.String")&&v.getConstantValue() instanceof String text)return text;
        throw new IllegalArgumentException("Expected a literal or a javac-proved inlinable String constant");
    }

    static String nullFactory(TreePath init,Trees trees,Scope s,Set<Tree> admitted){
        if(init.getLeaf().getKind()==Tree.Kind.NULL_LITERAL)return "literal null";
        assertShape(s.enabled()&&init.getLeaf() instanceof MethodInvocationTree);
        var invocation=(MethodInvocationTree)init.getLeaf();
        assertShape(invocation.getArguments().isEmpty()&&invocation.getTypeArguments().isEmpty());
        var elem=trees.getElement(init);
        assertShape(elem instanceof ExecutableElement);
        var fn=(ExecutableElement)elem;
        assertShape(fn.getModifiers().equals(Set.of(Modifier.PUBLIC,Modifier.STATIC))&&fn.getParameters().isEmpty()&&
            fn.getThrownTypes().isEmpty()&&fn.getTypeParameters().size()==1&&fn.getReturnType().getKind()==TypeKind.TYPEVAR&&
            fn.getTypeParameters().get(0).getBounds().stream().map(Object::toString).toList().equals(List.of("java.lang.Object")));
        var owner=(TypeElement)fn.getEnclosingElement();var ownerName=owner.getQualifiedName().toString();
        assertShape(s.sources().containsKey(ownerName)&&owner.getNestingKind()==NestingKind.TOP_LEVEL&&owner.getInterfaces().isEmpty()&&
            owner.getSuperclass().toString().equals("java.lang.Object")&&owner.getKind()==ElementKind.CLASS&&
            owner.getAnnotationMirrors().isEmpty());
        if(invocation.getMethodSelect() instanceof MemberSelectTree m) {
            var q=child(child(init,m),m.getExpression());
            assertShape(owner.equals(trees.getElement(q)));
            admitted.add(q.getLeaf());
        }else assertShape(invocation.getMethodSelect() instanceof IdentifierTree);
        var fnPath=trees.getPath(fn);var ownerPath=trees.getPath(owner);
        assertShape(fnPath!=null&&ownerPath!=null&&fnPath.getLeaf() instanceof MethodTree&&ownerPath.getLeaf() instanceof ClassTree);
        var def=(MethodTree)fnPath.getLeaf();var klass=(ClassTree)ownerPath.getLeaf();
        assertShape(def.getBody()!=null&&def.getBody().getStatements().size()==1&&def.getBody().getStatements().get(0) instanceof ReturnTree&&
            ((ReturnTree)def.getBody().getStatements().get(0)).getExpression().getKind()==Tree.Kind.NULL_LITERAL);
        // The source class has no fields, initializers, superinterface initialization or additional helpers.
        // The only other declared tree may be javac's synthetic implicit constructor.
        for(var member:klass.getMembers()){
            if(member==def)continue;
            assertShape(member instanceof MethodTree ctor&&ctor.getReturnType()==null&&
                trees.getSourcePositions().getEndPosition(ownerPath.getCompilationUnit(),ctor)<0);
        }
        admitted.add(invocation.getMethodSelect());admitted.add(invocation);
        return ownerName+"."+fn.getSimpleName()+":()Ljava/lang/Object;";
    }

    static void verifyUses(CompilationUnitTree unit,Trees trees,Scope scope,Set<Tree> allowedFactory){
        if(!scope.enabled())return;
        var constantQualifiers=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
        new TreePathScanner<Void,Void>(){
            void check(Tree t){
                var current=getCurrentPath();var e=trees.getElement(current);
                if(e==null)return;
                var enclosing=e.getEnclosingElement();var owner=enclosing==null?"":enclosing.toString();
                if(scope.constants().containsKey(owner)){
                    assertShape(e instanceof VariableElement&&e.getKind()==ElementKind.FIELD&&
                        scope.constants().get(owner).equals(e.getSimpleName().toString())&&
                        e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))&&
                        ((VariableElement)e).getConstantValue() instanceof String&&e.asType().toString().equals("java.lang.String"));
                    if(t instanceof MemberSelectTree m){
                        assertShape(trees.getElement(child(current,m.getExpression())) instanceof TypeElement);
                        constantQualifiers.add(m.getExpression());
                    }
                }else if(e instanceof TypeElement&&scope.constants().containsKey(e.toString())){
                    assertShape(constantQualifiers.contains(t));
                }else if(scope.sources().containsKey(owner)||(e instanceof TypeElement&&scope.sources().containsKey(e.toString()))){
                    assertShape(allowedFactory.contains(t));
                }
            }
            @Override public Void visitImport(ImportTree t,Void n){
                var ip=child(getCurrentPath(),t.getQualifiedIdentifier());var x=trees.getElement(ip);
                var qualified=t.getQualifiedIdentifier().toString();
                for(String owner:scope.constants().keySet()){
                    if(qualified.equals(owner)||qualified.startsWith(owner+".")){
                        assertShape(qualified.equals(owner)||qualified.equals(owner+"."+scope.constants().get(owner)));
                        return null;
                    }
                }
                for(String owner:scope.sources().keySet()){
                    if(qualified.equals(owner)||qualified.startsWith(owner+".")){
                        assertShape(!qualified.endsWith(".*"));
                        return null;
                    }
                }
                if(x==null&&qualified.endsWith(".*"))throw new IllegalArgumentException("Wildcard imports do not prove companion identity");
                return super.visitImport(t,n);
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree t,Void n){check(t);return super.visitMethodInvocation(t,n);}
            @Override public Void visitNewClass(NewClassTree t,Void n){check(t);return super.visitNewClass(t,n);}
            @Override public Void visitMemberReference(MemberReferenceTree t,Void n){check(t);return super.visitMemberReference(t,n);}
            @Override public Void visitMemberSelect(MemberSelectTree t,Void n){check(t);return super.visitMemberSelect(t,n);}
            @Override public Void visitIdentifier(IdentifierTree t,Void n){check(t);return super.visitIdentifier(t,n);}
        }.scan(unit,null);
    }
    static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void assertShape(boolean yes){if(!yes)throw new IllegalArgumentException("Companion use must be an inlined String or a directly proven zero-argument null source factory");}
}

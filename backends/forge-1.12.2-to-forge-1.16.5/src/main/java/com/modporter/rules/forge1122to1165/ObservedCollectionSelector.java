package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.lang.model.util.Types;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.*;

/**
 * Authenticated source-shape proof for selecting an element from a known nonempty immutable Collection.
 * Callers still need both current compiler plans before relying on the proof across modules.
 */
final class ObservedCollectionSelector {
    private final Trees trees;
    private final Types types;

    private ObservedCollectionSelector(Trees trees,Types types) {this.trees=trees;this.types=types;}

    static void prove(Trees trees, Types types, TreePath selection, Tree expectedCollection) {
        new ObservedCollectionSelector(trees,types).prove(selection,expectedCollection);
    }

    /** Internal certificate populated only after complete producer-source attribution. */
    static final class LinkedSelector {
        private final String owner, name;
        private final byte[] classBytes;
        private LinkedSelector(String owner,String name,byte[] classBytes) {
            this.owner=owner; this.name=name; this.classBytes=classBytes.clone();
        }
        private void checkBinary(JavaFileManager manager,Trees trees,Types types,ExecutableElement entry) throws Exception {
            var verifier=new ObservedCollectionSelector(trees,types);
            require(trees.getPath(entry)==null && entry.getEnclosingElement().toString().equals(owner) &&
                entry.getSimpleName().contentEquals(name) && entry.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC)) &&
                verifier.collectionMethod(entry,1));
            var selected=manager.getJavaFileForInput(StandardLocation.CLASS_PATH,owner,JavaFileObject.Kind.CLASS);
            require(selected!=null);
            try(var bytes=selected.openInputStream()) {
                require(Arrays.equals(classBytes,bytes.readNBytes(classBytes.length+1)));
            }
        }
    }

    /**
     * Called by the native compiler observer adapter after it matches the selected program class
     * to the real producer compile output. No public API accepts the supplied bytes directly.
     */
    static LinkedSelector certifyProducer(List<Path> classpath,Map<String,String> producerSources,
        String owner,String method,byte[] witnessedClassBytes) throws Exception {
        require(!producerSources.isEmpty() && witnessedClassBytes.length>0 && witnessedClassBytes.length<=4*1024*1024);
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,classpath);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var inputs=new ArrayList<JavaFileObject>();
            for(var item:producerSources.entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {
                String k=item.getKey();
                var p=Path.of(k);
                require(!p.isAbsolute() && p.normalize().equals(p) && !p.startsWith("..") && k.endsWith(".java") && !k.contains("\\"));
                inputs.add(new SimpleJavaFileObject(new URI("string",null,"/"+k,null),JavaFileObject.Kind.SOURCE) {
                    @Override public CharSequence getCharContent(boolean ignored){return item.getValue();}
                });
            }
            var javac=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,inputs);
            var trees=Trees.instance(javac);
            javac.parse();
            javac.analyze();
            require(diagnostics.getDiagnostics().stream().noneMatch(d->d.getKind()==Diagnostic.Kind.ERROR));
            var clazz=javac.getElements().getTypeElement(owner);
            require(clazz!=null && trees.getPath(clazz)!=null);
            var verifier=new ObservedCollectionSelector(trees,javac.getTypes());
            var selected=clazz.getEnclosedElements().stream().filter(e->e instanceof ExecutableElement)
                .map(e->(ExecutableElement)e).filter(e->e.getSimpleName().contentEquals(method) &&
                    e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC)) && verifier.collectionMethod(e,1)).toList();
            require(selected.size()==1);
            verifier.proveBody(selected.get(0));
            return new LinkedSelector(owner,method,witnessedClassBytes);
        }
    }

    static void proveLinkedCall(Trees trees,Types types,JavaFileManager classpath,TreePath selection,
        Tree expectedCollection,LinkedSelector linked) throws Exception {
        var caller=as(selection,MethodInvocationTree.class);
        require(caller.getArguments().size()==1 && caller.getArguments().get(0)==expectedCollection && linked!=null);
        linked.checkBinary(classpath,trees,types,new ObservedCollectionSelector(trees,types).executable(selection));
    }

    private void prove(TreePath selection, Tree expectedCollection) {
        MethodInvocationTree caller=as(selection,MethodInvocationTree.class);
        require(caller.getArguments().size()==1 && caller.getArguments().get(0)==expectedCollection);
        ExecutableElement entry=executable(selection);
        require(entry.getModifiers().contains(Modifier.STATIC) && collectionMethod(entry,1));
        proveBody(entry);
    }

    private void proveBody(ExecutableElement entry) {
        TreePath entryPath=source(entry);
        List<? extends StatementTree> wrap=body(entryPath);
        require(wrap.size()==1);
        TreePath returned=expression(path(entryPath,wrap.get(0)),ReturnTree.class);
        MethodInvocationTree delegate=as(returned,MethodInvocationTree.class);
        ExecutableElement core=executable(returned);
        require(core.getEnclosingElement().equals(entry.getEnclosingElement()) && core.getModifiers().contains(Modifier.STATIC)
            && collectionMethod(core,2) && delegate.getArguments().size()==2 &&
            expressionElement(returned,delegate.getArguments().get(0)).equals(entry.getParameters().get(0)));
        require(delegate.getMethodSelect() instanceof IdentifierTree);
        Element rng=expressionElement(returned,delegate.getArguments().get(1));
        require(rng instanceof VariableElement && rng.getEnclosingElement().equals(entry.getEnclosingElement())
            && rng.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL))
            && rng.asType().toString().equals("java.util.Random"));
        TreePath rngPath=source(rng);
        TreePath rngInit=init(rngPath);
        NewClassTree created=as(rngInit,NewClassTree.class);
        require(created.getClassBody()==null && created.getArguments().isEmpty() &&
            executable(rngInit).getEnclosingElement().toString().equals("java.util.Random") &&
            trees.getPath(executable(rngInit).getEnclosingElement())==null);

        TreePath corePath=source(core);
        List<? extends StatementTree> c=body(corePath);
        require(c.size()==7);
        Element collection=core.getParameters().get(0);
        TreePath sizeDecl=path(corePath,c.get(0));
        VariableElement size=variable(sizeDecl);
        require(size.getModifiers().contains(Modifier.FINAL) && size.asType().getKind()==TypeKind.INT);
        noArgsReceiver(init(sizeDecl),"java.util.Collection","size",collection);

        TreePath pre=path(corePath,c.get(1));
        MethodInvocationTree check=as(expression(pre,ExpressionStatementTree.class),MethodInvocationTree.class);
        TreePath chk=path(pre,check);
        require(method(chk,"com.google.common.base.Preconditions","checkArgument",2,true));
        require(intComparison(path(chk,check.getArguments().get(0)),Tree.Kind.GREATER_THAN,size,0) &&
            check.getArguments().get(1) instanceof LiteralTree);
        // A recognized immutable nonempty domain may take the singleton path; validate it independently.
        TreePath one=path(corePath,c.get(2));
        IfTree single=as(one,IfTree.class);
        require(single.getElseStatement()==null && intComparison(path(one,single.getCondition()),Tree.Kind.EQUAL_TO,size,1));
        TreePath singleResult=expression(path(one,single.getThenStatement()),ReturnTree.class);
        MethodInvocationTree oneCall=as(singleResult,MethodInvocationTree.class);
        ExecutableElement first=executable(singleResult);
        require(first.getEnclosingElement().equals(entry.getEnclosingElement()) && first.getModifiers().contains(Modifier.STATIC)
            && collectionMethod(first,1) && oneCall.getMethodSelect() instanceof IdentifierTree
            && oneCall.getArguments().size()==1 && expressionElement(singleResult,oneCall.getArguments().get(0)).equals(collection));
        firstElement(first);

        TreePath drawDecl=path(corePath,c.get(3)); VariableElement index=variable(drawDecl);
        TreePath draw=init(drawDecl); MethodInvocationTree next=as(draw,MethodInvocationTree.class);
        require(index.asType().getKind()==TypeKind.INT && method(draw,"java.util.Random","nextInt",1,false) &&
            Objects.equals(trees.getElement(receiver(draw,next)),rng) && expressionElement(draw,next.getArguments().get(0)).equals(size));
        TreePath counterDecl=path(corePath,c.get(4)); VariableElement counter=variable(counterDecl);
        require(counter.asType().getKind()==TypeKind.INT && integer(init(counterDecl),0));
        TreePath lp=path(corePath,c.get(5)); EnhancedForLoopTree loop=as(lp,EnhancedForLoopTree.class);
        require(expressionElement(lp,loop.getExpression()).equals(collection));
        VariableElement value=variable(path(lp,loop.getVariable()));
        TreePath loopBody=path(lp,loop.getStatement()); List<? extends StatementTree> statements=as(loopBody,BlockTree.class).getStatements();
        require(statements.size()==2);
        TreePath guard=path(loopBody,statements.get(0)); IfTree choose=as(guard,IfTree.class);
        require(choose.getElseStatement()==null);
        TreePath condition=unparenthesize(path(guard,choose.getCondition()));
        BinaryTree equality=as(condition,BinaryTree.class);
        require(equality.getKind()==Tree.Kind.EQUAL_TO && expressionElement(condition,equality.getLeftOperand()).equals(counter)
            && expressionElement(condition,equality.getRightOperand()).equals(index));
        require(Objects.equals(trees.getElement(expression(path(guard,choose.getThenStatement()),ReturnTree.class)),value));
        TreePath increment=expression(path(loopBody,statements.get(1)),ExpressionStatementTree.class);
        AssignmentTree assignment=as(increment,AssignmentTree.class);
        require(expressionElement(increment,assignment.getVariable()).equals(counter));
        TreePath sum=path(increment,assignment.getExpression()); BinaryTree plus=as(sum,BinaryTree.class);
        require(plus.getKind()==Tree.Kind.PLUS && expressionElement(sum,plus.getLeftOperand()).equals(counter) &&
            integer(path(sum,plus.getRightOperand()),1));
        // With an immutable c whose size equals its iterable length, exact Random bounds make this unreachable.
        TreePath miss=expression(path(corePath,c.get(6)),ReturnTree.class);
        require(miss.getLeaf().getKind()==Tree.Kind.NULL_LITERAL);
    }

    private void firstElement(ExecutableElement method) {
        TreePath p=source(method); List<? extends StatementTree> statements=body(p);
        require(statements.size()==2);
        Element collection=method.getParameters().get(0);
        TreePath check=expression(path(p,statements.get(0)),ExpressionStatementTree.class);
        require(method(check,"com.google.common.base.Preconditions","checkArgument",2,true));
        var assertion=as(check,MethodInvocationTree.class);
        TreePath not=path(check,assertion.getArguments().get(0)); var notEmpty=as(not,UnaryTree.class);
        require(notEmpty.getKind()==Tree.Kind.LOGICAL_COMPLEMENT && assertion.getArguments().get(1) instanceof LiteralTree);
        noArgsReceiver(path(not,notEmpty.getExpression()),"java.util.Collection","isEmpty",collection);
        TreePath ret=expression(path(p,statements.get(1)),ReturnTree.class);
        require(method(ret,"java.util.Iterator","next",0,false));
        noArgsReceiver(receiver(ret,as(ret,MethodInvocationTree.class)),"java.util.Collection","iterator",collection);
    }

    private boolean collectionMethod(ExecutableElement e,int count) {
        if(e.getTypeParameters().size()!=1 || e.getParameters().size()!=count) return false;
        TypeMirror p=e.getParameters().get(0).asType();
        return p instanceof DeclaredType d && types.erasure(p).toString().equals("java.util.Collection") &&
            d.getTypeArguments().size()==1 && types.isSameType(d.getTypeArguments().get(0),e.getReturnType()) &&
            types.isSameType(e.getReturnType(),e.getTypeParameters().get(0).asType()) &&
            (count==1 || e.getParameters().get(1).asType().toString().equals("java.util.Random"));
    }
    private void noArgsReceiver(TreePath p,String owner,String name,Element expected) {
        require(method(p,owner,name,0,false) && Objects.equals(trees.getElement(receiver(p,as(p,MethodInvocationTree.class))),expected));
    }
    private boolean intComparison(TreePath p,Tree.Kind kind,Element left,int right) {
        p=unparenthesize(p); BinaryTree b=as(p,BinaryTree.class);
        return b.getKind()==kind && expressionElement(p,b.getLeftOperand()).equals(left) && integer(path(p,b.getRightOperand()),right);
    }
    private static boolean integer(TreePath p,int n) {
        return p.getLeaf() instanceof LiteralTree literal && literal.getValue() instanceof Integer i && i==n;
    }
    private static List<? extends StatementTree> body(TreePath method) {
        var b=as(method,MethodTree.class).getBody();
        require(b!=null); return b.getStatements();
    }
    private boolean method(TreePath p,String owner,String name,int n,boolean isStatic) {
        if(!(p.getLeaf() instanceof MethodInvocationTree node) || !(trees.getElement(p) instanceof ExecutableElement e))return false;
        return e.getEnclosingElement().toString().equals(owner) && trees.getPath(e.getEnclosingElement())==null &&
            e.getSimpleName().contentEquals(name) &&
            e.getModifiers().contains(Modifier.STATIC)==isStatic && e.getParameters().size()==n && node.getArguments().size()==n;
    }
    private TreePath source(Element e) { var p=trees.getPath(e);require(p!=null); return p; }
    private ExecutableElement executable(TreePath p) { Element e=trees.getElement(p);require(e instanceof ExecutableElement);return (ExecutableElement)e; }
    private VariableElement variable(TreePath p) {Element e=trees.getElement(p); require(e instanceof VariableElement);return (VariableElement)e; }
    private Element expressionElement(TreePath p,Tree child) {var e=trees.getElement(path(p,child));require(e!=null);return e;}
    private static TreePath path(TreePath parent,Tree child) {
        var p=TreePath.getPath(parent,child);require(p!=null);return p;
    }
    private static TreePath init(TreePath variable){return path(variable,as(variable,VariableTree.class).getInitializer());}
    private static TreePath unparenthesize(TreePath p) {
        while(p.getLeaf() instanceof ParenthesizedTree paren)p=path(p,paren.getExpression());
        return p;
    }
    private static TreePath receiver(TreePath p,MethodInvocationTree call) {
        var s=as(path(p,call.getMethodSelect()),MemberSelectTree.class);
        return path(p,s.getExpression());
    }
    private static TreePath expression(TreePath p,Class<? extends Tree> kind) {
        Tree n=as(p,kind);
        return path(p,n instanceof ReturnTree r?r.getExpression():((ExpressionStatementTree)n).getExpression());
    }
    private static <T extends Tree> T as(TreePath p,Class<T> t) { require(t.isInstance(p.getLeaf()));return t.cast(p.getLeaf());}
    private static void require(boolean ok) {if(!ok)throw new IllegalArgumentException("authored Collection element selector is not closed");}
}

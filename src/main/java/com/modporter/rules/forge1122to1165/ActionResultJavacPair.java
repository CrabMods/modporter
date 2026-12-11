package com.modporter.rules.forge1122to1165;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.lang.model.util.Types;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Closed single-unit proof: no sourcepath, no annotation processing, no disk output. */
final class ActionResultJavacPair {
  static final String WRAPPER="net.minecraft.util.ActionResult";
  static final String OLD="net.minecraft.util.EnumActionResult", NEW="net.minecraft.util.ActionResultType";
  static final Set<String> STATES=Set.of("SUCCESS","PASS","FAIL");
  record Site(String member, String result, List<String> states, List<String> operands) {}
  static List<Site> check(Path abi, String name, String text, boolean old) throws Exception {
    final JavaCompiler javac=ToolProvider.getSystemJavaCompiler();
    final DiagnosticCollector<JavaFileObject> diagnostics=new DiagnosticCollector<>();
    final var unit=new SimpleJavaFileObject(URI.create("string:///"+name+".java"), JavaFileObject.Kind.SOURCE) {
      public CharSequence getCharContent(boolean ignored) {return text;}
    };
    try (var files=javac.getStandardFileManager(diagnostics, Locale.ROOT, null)) {
      files.setLocationFromPaths(StandardLocation.CLASS_PATH,List.of(abi));
      files.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
      files.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
      final var task=(JavacTask)javac.getTask(null,files,diagnostics,List.of("-proc:none","--release","8","-implicit:none"),null,List.of(unit));
      final var trees=Trees.instance(task);
      final var parsed=task.parse();
      task.analyze();
      for (var d: diagnostics.getDiagnostics()) if (d.getKind()==Diagnostic.Kind.ERROR)
        throw new IllegalArgumentException("failed type attribution: "+d.getMessage(Locale.ROOT));
      final Types types=task.getTypes();
      final String state=old?OLD:NEW;
      final var wrapper=Objects.requireNonNull(task.getElements().getTypeElement(WRAPPER));
      final var status=Objects.requireNonNull(task.getElements().getTypeElement(state));
      // A declaration tree for either native class would mean project source, not the only classpath artifact.
      require(trees.getPath(wrapper)==null && trees.getPath(status)==null);
      final var observed=new ArrayList<Site>();
      final var reader=new TreePathScanner<Void,Void>() {
        @Override public Void visitReturn(ReturnTree r, Void v) {
          var expr=r.getExpression();
          if(expr==null)return super.visitReturn(r,v);
          TreePath p=new TreePath(getCurrentPath(),expr);
          List<? extends ExpressionTree> args;
          if(old && expr instanceof MethodInvocationTree m) {
            Element e=trees.getElement(p);
            if(e==null || !e.getSimpleName().contentEquals("newResult") || !e.getEnclosingElement().equals(wrapper))return super.visitReturn(r,v);
            require(m.getMethodSelect() instanceof MemberSelectTree);
            var select=(MemberSelectTree)m.getMethodSelect();
            var selectorPath=new TreePath(p,select);
            require(wrapper.equals(trees.getElement(new TreePath(selectorPath,select.getExpression()))));
            args=m.getArguments();
          } else if(!old && expr instanceof NewClassTree n) {
            Element e=trees.getElement(p);
            if(e==null || !e.getEnclosingElement().equals(wrapper))return super.visitReturn(r,v);
            require(n.getClassBody()==null);
            args=n.getArguments();
          } else return super.visitReturn(r,v);
          require(args.size()==2);
          ExecutableElement declaration=(ExecutableElement)trees.getElement(p);
          require(declaration.getParameters().size()==2 && declaration.getParameters().get(0).asType().toString().equals(state) &&
                types.erasure(declaration.getParameters().get(1).asType()).toString().equals("java.lang.Object") &&
                declaration.getParameters().get(1).asType().getKind()==TypeKind.TYPEVAR);
          require(declaration.getModifiers().contains(Modifier.PUBLIC) && declaration.getModifiers().contains(Modifier.STATIC)==old);
          var enclosing=getCurrentPath();
          while(enclosing!=null && !(enclosing.getLeaf() instanceof MethodTree))enclosing=enclosing.getParentPath();
          require(enclosing!=null);
          var m=(ExecutableElement)trees.getElement(enclosing);
          TypeMirror actual=trees.getTypeMirror(p);
          require(actual instanceof DeclaredType && ((DeclaredType)actual).asElement().equals(wrapper) &&
                  ((DeclaredType)actual).getTypeArguments().size()==1 && types.isSameType(actual,m.getReturnType()));
          var constants=new ArrayList<String>();
          var operands=new ArrayList<String>();
          stateOf(new TreePath(p,args.get(0)),constants,operands);
          fingerprint(new TreePath(p,args.get(1)),operands);
          observed.add(new Site(m.getSimpleName().toString(),actual.toString(),List.copyOf(constants),List.copyOf(operands)));
          return super.visitReturn(r,v);
        }
        void stateOf(TreePath p,List<String> constants,List<String> operands) {
          var x=p.getLeaf();
          if(x instanceof ConditionalExpressionTree c){
            fingerprint(new TreePath(p,c.getCondition()),operands);
            stateOf(new TreePath(p,c.getTrueExpression()),constants,operands);
            stateOf(new TreePath(p,c.getFalseExpression()),constants,operands);
          } else if(x instanceof ParenthesizedTree c) {
            stateOf(new TreePath(p,c.getExpression()),constants,operands);
          } else if (x.getKind()==Tree.Kind.NULL_LITERAL) {
            constants.add("<null>");
          } else {
            require(x instanceof MemberSelectTree);
            var qualifier=((MemberSelectTree)x).getExpression();
            require(status.equals(trees.getElement(new TreePath(p,qualifier))));
            var e=trees.getElement(p);
            require(e!=null && e.getKind()==ElementKind.ENUM_CONSTANT && e.getEnclosingElement().equals(status) &&
                    STATES.contains(e.getSimpleName().toString()));
            constants.add(e.getSimpleName().toString());
          }
        }
        void fingerprint(TreePath p,List<String> operands) {
          operands.add(p.getLeaf().toString());
          new TreePathScanner<Void,Void>() {
            private void capture() {
              var e=trees.getElement(getCurrentPath());
              require(e!=null);
              operands.add(e.getKind()+":"+e.getEnclosingElement()+":"+e.getSimpleName()+":"+e.asType());
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree n,Void v){capture();return super.visitMethodInvocation(n,v);}
            @Override public Void visitNewClass(NewClassTree n,Void v){capture();return super.visitNewClass(n,v);}
            @Override public Void visitMemberReference(MemberReferenceTree n,Void v){capture();return super.visitMemberReference(n,v);}
            @Override public Void visitIdentifier(IdentifierTree n,Void v){capture();return super.visitIdentifier(n,v);}
            @Override public Void visitMemberSelect(MemberSelectTree n,Void v){capture();return super.visitMemberSelect(n,v);}
          }.scan(p,null);
        }
      };
      for(var item:parsed)reader.scan(item,null);
      return List.copyOf(observed);
    }
  }
  static void require(boolean ok) { if(!ok)throw new IllegalArgumentException("closed ActionResult binding not proved"); }
  private ActionResultJavacPair() {}
}


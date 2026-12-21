package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Compares the closed enhanced-for caller against real legacy and shared-runtime Java classpaths. */
final class CartesianForeachJavacPair {
  static final String LEGACY_OWNER="net.minecraft.util.math.Cartesian";
  static final String SHARED_OWNER="com.modporter.compat.forge1122.LegacyCartesian";

  record LoopSite(String loopVariableType, String actualIterable, String calleeType, String sourceAxisType) {}
  record Proof(List<LoopSite> loops,List<String> surroundingCalls) {}

  static Proof inspect(List<Path> classpath,String filename,String raw,boolean old,int planned) throws Exception {
    var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
    var diagnostics=new DiagnosticCollector<JavaFileObject>();
    try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
      fm.setLocationFromPaths(StandardLocation.CLASS_PATH,classpath);
      fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
      fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
      return inspectConfigured(fm,diagnostics,filename,raw,old,planned);
    }
  }

  // Private implementation lets the native authority choose only the communication layer;
  // the production caller always configures a physical, pinned artifact list above.
  private static Proof inspectConfigured(JavaFileManager fm,DiagnosticCollector<JavaFileObject> diagnostics,
                                         String filename,String raw,boolean old,int planned) throws Exception {
      var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
      var unit=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE) {
          @Override public CharSequence getCharContent(boolean ignore){return raw;}
      };
      String expected=old?LEGACY_OWNER:SHARED_OWNER;
      String method=old?"cartesianProduct":"tuples";
      var javac=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(unit));
      var trees=Trees.instance(javac);
      var parsed=javac.parse();
      javac.analyze();
      for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
        throw new IllegalArgumentException("native Cartesian caller attribution failed: "+d.getMessage(Locale.ROOT));
      var owner=Objects.requireNonNull(javac.getElements().getTypeElement(expected));
      require(trees.getPath(owner)==null);
      var types=javac.getTypes();
      var loops=new ArrayList<LoopSite>();
      var surrounding=new ArrayList<String>();
      var scanner=new TreePathScanner<Void,Void>(){
        private String observe(Element e){
          require(e instanceof ExecutableElement);
          return e.getEnclosingElement()+"#"+e+":"+trees.getTypeMirror(getCurrentPath());
        }
        @Override public Void visitMethodInvocation(MethodInvocationTree invocation,Void v){
          var path=getCurrentPath();
          var binding=trees.getElement(path);
          if(binding instanceof ExecutableElement declared && declared.getEnclosingElement().equals(owner)){
            require(declared.getSimpleName().contentEquals(method) && invocation.getArguments().size()==1 &&
                declared.getParameters().size()==1 && invocation.getTypeArguments().isEmpty());
            require(declared.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.PUBLIC)) &&
                declared.getTypeParameters().size()==1 &&
                types.erasure(declared.getParameters().get(0).asType()).toString().equals("java.lang.Iterable") &&
                types.erasure(declared.getReturnType()).toString().equals("java.lang.Iterable"));
            var parent=path.getParentPath();
            // Only a direct source expression of an enhanced-for can never expose the iterable object.
            require(parent.getLeaf() instanceof EnhancedForLoopTree && ((EnhancedForLoopTree)parent.getLeaf()).getExpression()==invocation);
            var loop=(EnhancedForLoopTree)parent.getLeaf();
            require(invocation.getMethodSelect() instanceof MemberSelectTree);
            var selection=(MemberSelectTree)invocation.getMethodSelect();
            var select=new TreePath(path,selection);
            require(trees.getElement(new TreePath(select,selection.getExpression())).equals(owner));
            var variable=trees.getElement(new TreePath(parent,loop.getVariable()));
            require(variable!=null && variable.getKind()==ElementKind.LOCAL_VARIABLE);
            var returnType=trees.getTypeMirror(path);
            require(returnType instanceof DeclaredType);
            var returned=(DeclaredType)returnType;
            require(returned.asElement().toString().equals("java.lang.Iterable") && returned.getTypeArguments().size()==1 &&
                returned.getTypeArguments().get(0) instanceof DeclaredType);
            var list=(DeclaredType)returned.getTypeArguments().get(0);
            require(list.asElement().toString().equals("java.util.List") && list.getTypeArguments().size()==1);
            var callerAxes=trees.getTypeMirror(new TreePath(path,invocation.getArguments().get(0)));
            require(callerAxes.getKind()!=TypeKind.NULL && callerAxes.getKind()!=TypeKind.ERROR);
            loops.add(new LoopSite(variable.asType().toString(),returnType.toString(),trees.getTypeMirror(select).toString(),callerAxes.toString()));
          } else surrounding.add("call:"+observe(binding));
          return super.visitMethodInvocation(invocation,v);
        }
        @Override public Void visitNewClass(NewClassTree creation,Void v){
          surrounding.add("ctor:"+observe(trees.getElement(getCurrentPath())));
          return super.visitNewClass(creation,v);
        }
        @Override public Void visitMemberReference(MemberReferenceTree reference,Void v){
          var e=trees.getElement(getCurrentPath());
          require(e!=null && !e.getEnclosingElement().equals(owner));
          surrounding.add("ref:"+observe(e));
          return super.visitMemberReference(reference,v);
        }
        @Override public Void visitLiteral(LiteralTree node,Void v){
          if(node.getValue() instanceof String s) require(!s.equals("cartesianProduct") && !s.equals(LEGACY_OWNER));
          return super.visitLiteral(node,v);
        }
      };
      for(var source:parsed)scanner.scan(source,null);
      require(planned>0 && loops.size()==planned);
      return new Proof(List.copyOf(loops),List.copyOf(surrounding));
  }
  private static void require(boolean ok){
    if(!ok)throw new IllegalArgumentException("no exact closed native Cartesian foreach and type proof");
  }
}

package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Proves actual resolved descriptors and instantiated types in each closed compile unit. */
final class JsonUtilsJavacPair {
  static final String OLD="net.minecraft.util.JsonUtils", TARGET="net.minecraft.util.JSONUtils";
  static final String GSON="com.google.gson.Gson";
  private static final Set<List<String>> SHAPES=Set.of(
      List.of(GSON,"java.lang.String","java.lang.Class"),
      List.of(GSON,"java.lang.String","java.lang.Class","boolean"),
      List.of(GSON,"java.io.Reader","java.lang.Class","boolean"));

  private static final Map<String,String> LOOKUP_RESULTS=Map.of(
      "getInt","int", "getFloat","float", "getBoolean","boolean", "getString","java.lang.String",
      "getJsonObject","com.google.gson.JsonObject", "getJsonArray","com.google.gson.JsonArray");

  static List<String> prove(List<Path> classpath,String filename,String source,boolean old,int planned) throws Exception {
    return prove(classpath,filename,source,old,planned,false);
  }
  static List<String> prove(List<Path> classpath,String filename,String source,boolean old,int planned,boolean allowLookup) throws Exception {
    var javac=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
    var diagnostics=new DiagnosticCollector<JavaFileObject>();
    var text=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE) {
      @Override public CharSequence getCharContent(boolean ignored) {return source;}
    };
    String nativeName=old?OLD:TARGET, methodName=old?"gsonDeserialize":"fromJson";
    try (var files=javac.getStandardFileManager(diagnostics,Locale.ROOT,null)) {
      files.setLocationFromPaths(StandardLocation.CLASS_PATH,classpath);
      files.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
      files.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
      var task=(JavacTask)javac.getTask(null,files,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(text));
      var trees=Trees.instance(task);
      var parsed=task.parse();
      task.analyze();
      for(var d:diagnostics.getDiagnostics()) if(d.getKind()==Diagnostic.Kind.ERROR)
        throw new IllegalArgumentException("closed native JsonUtils attribution failed: "+d.getMessage(Locale.ROOT));
      var types=task.getTypes();
      var nativeType=Objects.requireNonNull(task.getElements().getTypeElement(nativeName));
      var gson=Objects.requireNonNull(task.getElements().getTypeElement(GSON));
      require(trees.getPath(nativeType)==null && trees.getPath(gson)==null);
      var rows=new ArrayList<String>();
      int[] seen={0};
      var walker=new TreePathScanner<Void,Void>() {
        private String shape(Element e) {
          require(e instanceof ExecutableElement);
          var method=(ExecutableElement)e;
          return method.getEnclosingElement()+"#"+method+":"+trees.getTypeMirror(getCurrentPath());
        }
        @Override public Void visitMethodInvocation(MethodInvocationTree invocation,Void p) {
          var path=getCurrentPath();
          var element=trees.getElement(path);
          if(element instanceof ExecutableElement method && method.getEnclosingElement().equals(nativeType)) {
            String name=method.getSimpleName().toString();
            require(method.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.PUBLIC)));
            require(invocation.getMethodSelect() instanceof MemberSelectTree && invocation.getTypeArguments().isEmpty());
            var member=(MemberSelectTree)invocation.getMethodSelect();
            var select=new TreePath(path,member);
            require(nativeType.equals(trees.getElement(new TreePath(select,member.getExpression()))));
            var descriptor=method.getParameters().stream().map(e->types.erasure(e.asType()).toString()).toList();
            require(invocation.getArguments().size()==descriptor.size());
            if(!name.equals(methodName)) {
              var result=LOOKUP_RESULTS.get(name);
              require(allowLookup&&result!=null&&method.getTypeParameters().isEmpty()&&
                  method.getReturnType().toString().equals(result));
              String elementType="com.google.gson.JsonElement", objectType="com.google.gson.JsonObject";
              require(descriptor.equals(List.of(elementType,"java.lang.String"))||
                  descriptor.equals(List.of(objectType,"java.lang.String"))||
                  descriptor.equals(List.of(objectType,"java.lang.String",result)));
              rows.add("native-json-lookup:"+name+":"+descriptor+":"+trees.getTypeMirror(select)+":"+trees.getTypeMirror(path));
              for(var arg:invocation.getArguments())rows.add("native-json-lookup-arg:"+trees.getTypeMirror(new TreePath(path,arg)));
              seen[0]++;
              return super.visitMethodInvocation(invocation,p);
            }
            require(SHAPES.contains(descriptor));
            require(types.erasure(method.getReturnType()).toString().equals("java.lang.Object") &&
                method.getReturnType().getKind()==TypeKind.TYPEVAR && method.getTypeParameters().size()==1);
            var nativeGson=method.getParameters().get(0).asType();
            require(nativeGson instanceof DeclaredType && ((DeclaredType)nativeGson).asElement().equals(gson));
            // Exact attributed Class literal and original second-operand type. No cast is inserted
            // to rescue a call that target overload resolution would otherwise reject.
            var classLiteral=invocation.getArguments().get(2);
            require(classLiteral instanceof MemberSelectTree && ((MemberSelectTree)classLiteral).getIdentifier().contentEquals("class"));
            var payload=trees.getTypeMirror(new TreePath(path,invocation.getArguments().get(1)));
            require(payload.getKind()!=TypeKind.NULL && types.isAssignable(payload,method.getParameters().get(1).asType()));
            var attributed=trees.getTypeMirror(select);
            require(attributed instanceof ExecutableType);
            rows.add("native-gson:"+descriptor+":"+attributed+":"+trees.getTypeMirror(path));
            for(var arg:invocation.getArguments())rows.add("native-arg:"+trees.getTypeMirror(new TreePath(path,arg)));
            seen[0]++;
          } else rows.add("call:"+shape(element));
          return super.visitMethodInvocation(invocation,p);
        }
        @Override public Void visitNewClass(NewClassTree invocation,Void p) {
          rows.add("new:"+shape(trees.getElement(getCurrentPath())));
          return super.visitNewClass(invocation,p);
        }
        @Override public Void visitMemberReference(MemberReferenceTree reference,Void p) {
          var element=trees.getElement(getCurrentPath());
          require(element==null || !element.getEnclosingElement().equals(nativeType));
          rows.add("ref:"+shape(element));
          return super.visitMemberReference(reference,p);
        }
      };
      for(var unit:parsed) walker.scan(unit,null);
      require(seen[0]==planned && planned>0);
      return List.copyOf(rows);
    }
  }

  private static void require(boolean condition) {
    if(!condition)throw new IllegalArgumentException("unproved closed native JsonUtils ownership, overload or argument");
  }
}

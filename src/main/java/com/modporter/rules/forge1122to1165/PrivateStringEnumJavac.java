package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Source proof for an already planned method rename on an exact, closed private native-enum declaration. */
final class PrivateStringEnumJavac {
  private static final String NATIVE="net.minecraft.util.IStringSerializable";
  record Registration(String field, String literal) {}
  record EnumShape(String symbol, List<String> constants, String unchangedBody, List<Integer> concreteReads, List<Registration> registrations) {}
  static List<EnumShape> inspect(Path abi,String filename,String raw,String methodName,Set<String> expectedEnums) throws Exception {
    return inspectWithPrivateProperties(abi,filename,raw,methodName,expectedEnums,null,null,List.of());
  }
  static List<EnumShape> inspectWithPrivateProperties(Path abi,String filename,String raw,String methodName,Set<String> expectedEnums,
                                                   String propertyOwner,String factoryName,List<Path> verifiedCompileDeps) throws Exception {
    var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
    var diagnostics=new DiagnosticCollector<JavaFileObject>();
    var input=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE) {
        @Override public CharSequence getCharContent(boolean ignore) { return raw; }
    };
    try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
      var classpath=new ArrayList<Path>();classpath.add(abi);classpath.addAll(verifiedCompileDeps);
      fm.setLocationFromPaths(StandardLocation.CLASS_PATH,classpath);
      fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
      fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
      var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
      var trees=Trees.instance(task);
      var units=task.parse();
      task.analyze();
      for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
        throw new IllegalArgumentException("native string enum attribution failed: "+d.getMessage(Locale.ROOT));
      var types=task.getTypes();
      var els=task.getElements();
      var nativeInterface=Objects.requireNonNull(els.getTypeElement(NATIVE));
      require(nativeInterface.getKind()==ElementKind.INTERFACE && trees.getPath(nativeInterface)==null);
      var member=els.getAllMembers(nativeInterface).stream().filter(e->e.getKind()==ElementKind.METHOD &&
            e.getSimpleName().contentEquals(methodName)).map(ExecutableElement.class::cast).toList();
      require(member.size()==1 && member.get(0).getEnclosingElement().equals(nativeInterface) &&
          member.get(0).getParameters().isEmpty() && member.get(0).getReturnType().toString().equals("java.lang.String") &&
          member.get(0).getModifiers().contains(Modifier.ABSTRACT));
      var overridden=member.get(0);
      var declared=new TreeMap<String,TypeElement>();
      var selected=new TreeMap<String,ExecutableElement>();
      var bodies=new TreeMap<String,String>();
      var constants=new TreeMap<String,List<String>>();
      for(var unit:units)new TreePathScanner<Void,Void>() {
        @Override public Void visitClass(ClassTree node,Void data) {
          if(node.getKind()!=Tree.Kind.ENUM)return super.visitClass(node,data);
          var type=(TypeElement)trees.getElement(getCurrentPath());
          String fqn=type.getQualifiedName().toString();
          if(!expectedEnums.contains(fqn))return super.visitClass(node,data);
          require(type.getNestingKind()==NestingKind.MEMBER && type.getModifiers().contains(Modifier.PRIVATE) &&
            type.getInterfaces().size()==1 && ((DeclaredType)type.getInterfaces().get(0)).asElement().equals(nativeInterface));
          require(type.getEnclosingElement().getKind().isClass() || type.getEnclosingElement().getKind()==ElementKind.ENUM);
          var own=type.getEnclosedElements().stream().filter(e->e.getKind()==ElementKind.METHOD &&
              e.getSimpleName().contentEquals(methodName)).map(ExecutableElement.class::cast).toList();
          require(own.size()==1 && els.overrides(own.get(0),overridden,type));
          var declaration=own.get(0);
          var source=(MethodTree)trees.getTree(declaration);
          require(source.getBody()!=null && declaration.getModifiers().contains(Modifier.PUBLIC) && declaration.getParameters().isEmpty());
          for(var e:node.getMembers())if(e instanceof VariableTree var && var.getInitializer() instanceof NewClassTree creation)
            require(creation.getClassBody()==null);
          var sourcePositions=trees.getSourcePositions();
          int start=Math.toIntExact(sourcePositions.getStartPosition(unit,source.getBody()));
          int end=Math.toIntExact(sourcePositions.getEndPosition(unit,source.getBody()));
          require(start>=0 && end>start && end<=raw.length());
          require(declared.put(fqn,type)==null);
          selected.put(fqn,declaration);
          bodies.put(fqn,raw.substring(start,end));
          constants.put(fqn,type.getEnclosedElements().stream().filter(e->e.getKind()==ElementKind.ENUM_CONSTANT)
            .map(e->e.getSimpleName().toString()).toList());
          return super.visitClass(node,data);
        }
      }.scan(unit,null);
      require(declared.keySet().equals(expectedEnums) && !declared.isEmpty());
      var concretePositions=new HashMap<String,List<Integer>>();
      var registrations=new HashMap<String,List<Registration>>();
      var propertyType=propertyOwner==null?null:Objects.requireNonNull(els.getTypeElement(propertyOwner));
      require(propertyType==null || (factoryName!=null && trees.getPath(propertyType)==null));
      for(var unit:units)new TreePathScanner<Void,Void>(){
        private boolean privateValue(TypeMirror type) {
          if(type instanceof ArrayType a)return privateValue(a.getComponentType());
          return type instanceof DeclaredType d && declared.containsValue(d.asElement());
        }
        private boolean containsPrivateType(TypeMirror t) {
          if(privateValue(t))return true;
          if(t instanceof DeclaredType decl)return decl.getTypeArguments().stream().anyMatch(this::containsPrivateType);
          if(t instanceof ArrayType array)return containsPrivateType(array.getComponentType());
          if(t instanceof WildcardType wildcard) return (wildcard.getExtendsBound()!=null && containsPrivateType(wildcard.getExtendsBound())) ||
              (wildcard.getSuperBound()!=null && containsPrivateType(wildcard.getSuperBound()));
          return false;
        }
        private TypeMirror type(Tree sub) { return trees.getTypeMirror(new TreePath(getCurrentPath(),sub)); }

        // Deny every attributed enum value except the concrete receiver whose name call is
        // being migrated, implicit enum constant construction, and approved original getter
        // receivers. Checking only syntactic sinks would miss values widened by a return,
        // conditional, generic inference, constructor argument, array literal, or lambda.
        @Override public Void scan(Tree node,Void unused) {
          var parent=getCurrentPath();
          if(parent!=null && node instanceof ExpressionTree expression) {
            var current=new TreePath(parent,expression);
            var positions=trees.getSourcePositions();
            long from=positions.getStartPosition(unit,expression), to=positions.getEndPosition(unit,expression);
            if(from>=0 && to>from && to<=raw.length()) {
              var binding=trees.getElement(current);
              if(expression instanceof MemberSelectTree literal && literal.getIdentifier().contentEquals("class")) {
                var qualifier=new TreePath(current,literal.getExpression());
                var nominal=trees.getElement(qualifier);
                if(declared.containsValue(nominal) || privateValue(trees.getTypeMirror(qualifier))) {
                  boolean factory=propertyType!=null && parent.getLeaf() instanceof MethodInvocationTree call &&
                    call.getArguments().size()==2 && call.getArguments().get(1)==literal &&
                    trees.getElement(parent) instanceof ExecutableElement declaration &&
                    declaration.getEnclosingElement().equals(propertyType) && declaration.getSimpleName().contentEquals(factoryName);
                  if(!factory)fail("private enum class literal escapes a proved native property factory");
                }
              }
              if(!(binding instanceof TypeElement) && privateValue(trees.getTypeMirror(current)) &&
                 !allowedValue(current,expression)) fail("private enum value leaves its closed native name receiver");
            }
          }
          return super.scan(node,unused);
        }

        private boolean allowedValue(TreePath path,ExpressionTree expression) {
          var parent=path.getParentPath();
          if(parent.getLeaf() instanceof VariableTree variable && expression instanceof NewClassTree construction &&
             variable.getInitializer()==expression && construction.getClassBody()==null) {
            var constant=trees.getElement(parent);
            if(constant!=null && constant.getKind()==ElementKind.ENUM_CONSTANT &&
               declared.containsValue(constant.getEnclosingElement())) return true;
          }
          Tree child=expression;
          while(parent!=null && parent.getLeaf() instanceof ParenthesizedTree paren && paren.getExpression()==child) {
            child=paren;
            parent=parent.getParentPath();
          }
          if(parent==null || !(parent.getLeaf() instanceof MemberSelectTree access) || access.getExpression()!=child) return false;
          var invocation=parent.getParentPath();
          if(invocation==null || !(invocation.getLeaf() instanceof MethodInvocationTree call) ||
             call.getMethodSelect()!=access || !call.getArguments().isEmpty()) return false;
          var callee=trees.getElement(invocation);
          if(callee!=null && selected.containsValue(callee))return true;
          if(!(expression instanceof IdentifierTree self) || !self.getName().contentEquals("this") ||
             !(callee instanceof ExecutableElement method) || !method.getEnclosingElement().toString().equals("java.lang.Enum") ||
             !Set.of("name","toString").contains(method.getSimpleName().toString())) return false;
          for(var scope=path.getParentPath(); scope!=null; scope=scope.getParentPath()) {
            if(scope.getLeaf() instanceof MethodTree) return selected.containsValue(trees.getElement(scope));
          }
          return false;
        }
        @Override public Void visitVariable(VariableTree variable,Void unused) {
          if(variable.getInitializer()!=null && privateValue(type(variable.getInitializer())) &&
              !privateValue(type(variable.getType()))) fail("private enum would escape through an erased alias");
          return super.visitVariable(variable,unused);
        }
        @Override public Void visitAssignment(AssignmentTree assignment,Void unused) {
          if(privateValue(type(assignment.getExpression())) && !privateValue(type(assignment.getVariable())))
            fail("private enum would escape through an erased assignment");
          return super.visitAssignment(assignment,unused);
        }
        @Override public Void visitTypeCast(TypeCastTree cast,Void unused) {
          if(privateValue(type(cast.getExpression())) && !privateValue(type(cast.getType())))
            fail("private enum would escape through a widened cast");
          return super.visitTypeCast(cast,unused);
        }
        @Override public Void visitMethodInvocation(MethodInvocationTree call,Void unused) {
          var e=trees.getElement(getCurrentPath());
          if(e==null)return super.visitMethodInvocation(call,unused);
          if(propertyType!=null && e.getEnclosingElement().equals(propertyType)) {
            require(e instanceof ExecutableElement && e.getSimpleName().contentEquals(factoryName) &&
                e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC)) && call.getArguments().size()==2);
            var executable=(ExecutableElement)e;
            require(executable.getParameters().size()==2 &&
                types.erasure(executable.getParameters().get(0).asType()).toString().equals("java.lang.String") &&
                types.erasure(executable.getParameters().get(1).asType()).toString().equals("java.lang.Class"));
            require(call.getArguments().get(0) instanceof LiteralTree && call.getArguments().get(1) instanceof MemberSelectTree);
            var literal=((LiteralTree)call.getArguments().get(0)).getValue();
            var cls=(MemberSelectTree)call.getArguments().get(1);
            require(literal instanceof String && cls.getIdentifier().contentEquals("class"));
            var argPath=new TreePath(getCurrentPath(),cls);
            var enumType=trees.getElement(new TreePath(argPath,cls.getExpression()));
            require(enumType instanceof TypeElement && declared.containsValue(enumType));
            var parent=getCurrentPath().getParentPath();
            require(parent.getLeaf() instanceof VariableTree && ((VariableTree)parent.getLeaf()).getInitializer()==call);
            var field=trees.getElement(parent);
            require(field!=null && field.getKind()==ElementKind.FIELD &&
                field.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC,Modifier.FINAL)) &&
                field.asType() instanceof DeclaredType);
            var fieldType=(DeclaredType)field.asType();
            require(fieldType.asElement().equals(propertyType) && fieldType.getTypeArguments().size()==1 &&
                types.isSameType(fieldType.getTypeArguments().get(0),enumType.asType()) &&
                types.isSameType(trees.getTypeMirror(getCurrentPath()),fieldType));
            require(enumType.getEnclosingElement().equals(field.getEnclosingElement()));
            registrations.computeIfAbsent(((TypeElement)enumType).getQualifiedName().toString(),k->new ArrayList<>())
              .add(new Registration(field.getSimpleName().toString(),(String)literal));
            return super.visitMethodInvocation(call,unused);
          }
          if(e.equals(overridden))fail("unclosed generic native interface receiver");
          if(call.getArguments().stream().anyMatch(a->privateValue(type(a))))fail("private enum escapes into an unproved callback");
          if(e.getEnclosingElement().toString().equals("java.lang.Class") &&
             Set.of("forName","getDeclaredMethod","getMethod","getDeclaredMethods","getMethods").contains(e.getSimpleName().toString()))
             fail("native enum getter may be observed through an unproved reflective lookup");
          var concrete=selected.entrySet().stream().filter(x->x.getValue().equals(e)).findFirst().orElse(null);
          if(concrete!=null){
            require(call.getMethodSelect() instanceof MemberSelectTree && call.getArguments().isEmpty());
            var access=(MemberSelectTree)call.getMethodSelect();
            var rp=new TreePath(new TreePath(getCurrentPath(),access),access.getExpression());
            var receiver=trees.getTypeMirror(rp);
            require(receiver instanceof DeclaredType && ((DeclaredType)receiver).asElement().equals(declared.get(concrete.getKey())));
            var sourcePos=trees.getSourcePositions();
            int end=Math.toIntExact(sourcePos.getEndPosition(unit,access));
            require(end>=methodName.length() && end<=raw.length());
            int begin=end-methodName.length();
            require(raw.regionMatches(begin,methodName,0,methodName.length()));
            concretePositions.computeIfAbsent(concrete.getKey(),unusedKey->new ArrayList<>()).add(begin);
          }
          return super.visitMethodInvocation(call,unused);
        }
        @Override public Void visitMemberReference(MemberReferenceTree reference,Void unused) {
          var e=trees.getElement(getCurrentPath());
          if(e!=null && (e.equals(overridden) || selected.containsValue(e) || declared.containsValue(e.getEnclosingElement()) ||
              privateValue(type(reference.getQualifierExpression()))))fail("private native enum is used as a method reference");
          return super.visitMemberReference(reference,unused);
        }
        @Override public Void visitMethod(MethodTree method,Void unused) {
          var e=trees.getElement(getCurrentPath());
          if(e instanceof ExecutableElement d && !d.getModifiers().contains(Modifier.PRIVATE) &&
             d.getKind()==ElementKind.METHOD && !selected.containsValue(e) &&
             (containsPrivateType(d.getReturnType()) || types.isAssignable(d.getReturnType(),nativeInterface.asType())))
             fail("serializable enum could escape through a visible return value");
          return super.visitMethod(method,unused);
        }
        @Override public Void visitLiteral(LiteralTree literal,Void unused) {
          Object v=literal.getValue();
          if(v instanceof String str && Set.of("getName","getString","func_176610_l").contains(str))fail("native enum name could be observed reflectively");
          return super.visitLiteral(literal,unused);
        }
      }.scan(unit,null);
      return declared.keySet().stream().map(s->new EnumShape(s,constants.get(s),bodies.get(s),List.copyOf(concretePositions.getOrDefault(s,List.of())),List.copyOf(registrations.getOrDefault(s,List.of())))).toList();
    }
  }
  private static void require(boolean proof){if(!proof)fail("private native string enum closure was not proved");}
  private static void fail(String reason){throw new IllegalArgumentException(reason);}
}

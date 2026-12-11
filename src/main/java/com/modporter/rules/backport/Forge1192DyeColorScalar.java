package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.tools.*;

/** Direct native final DyeColor to scalar RGB. No color object or palette type migration. */
public final class Forge1192DyeColorScalar {
    private static final String DYE="net.minecraft.world.item.DyeColor";
    private static final String OLD_COLOR="net.minecraft.world.level.material.MapColor";
    private static final String TARGET_COLOR="net.minecraft.world.level.material.MaterialColor";
    private static final String OLD="getMapColor", TARGET="getMaterialColor";
    public record Draft(String target,List<Probe> original,List<Probe> legacy,int firstLine){}
    private record Choice(int offset,String text,String enumName){}
    private record Selection(int useBegin,int fieldEnd,int getterEnd,int replacement,Choice nonNullChoice){}
    private Forge1192DyeColorScalar(){}
    public static List<Owner> owners(List<Artifact> cp,boolean legacy){
        String sha=cp.get(0).sha256();
        return List.of(new Owner(DYE,sha),new Owner(legacy?TARGET_COLOR:OLD_COLOR,sha));
    }
    public static Draft stage(String file,String original)throws Exception{
        var sites=sites(file,original);require(!sites.isEmpty()&&sites.size()<=16,"No bounded direct native DyeColor scalar");
        sites.sort(Comparator.comparingInt(Selection::replacement));
        var projected=new StringBuilder();int before=0;
        for(var s:sites){
            require(s.useBegin>=before && s.getterEnd==s.replacement+OLD.length(),"Overlapping or opaque scalar receiver");
            projected.append(original,before,s.replacement).append(TARGET);
            before=s.getterEnd;
        }
        String target=projected.append(original,before,original.length()).toString();
        var old=new ArrayList<Probe>();var now=new ArrayList<Probe>();
        String sourceSha=sha(original),targetSha=sha(target);
        int delta=TARGET.length()-OLD.length();
        for(int i=0;i<sites.size();i++){
            var s=sites.get(i);
            old.add(new Probe(file,sourceSha,s.useBegin,s.getterEnd,original.substring(s.useBegin,s.getterEnd),DYE,OLD,true,false,List.of()));
            old.add(new Probe(file,sourceSha,s.useBegin,s.fieldEnd,original.substring(s.useBegin,s.fieldEnd),OLD_COLOR,"col",false,false,List.of()));
            int pos=s.useBegin+i*delta,end=s.getterEnd+(i+1)*delta,last=s.fieldEnd+(i+1)*delta;
            now.add(new Probe(file,targetSha,pos,end,target.substring(pos,end),DYE,TARGET,true,false,List.of()));
            now.add(new Probe(file,targetSha,pos,last,target.substring(pos,last),TARGET_COLOR,"col",false,false,List.of()));
            if(s.nonNullChoice!=null){
                var c=s.nonNullChoice;
                old.add(Probe.qualifiedNativeEnumConstant(file,sourceSha,c.offset,c.text,DYE,c.enumName));
                now.add(Probe.qualifiedNativeEnumConstant(file,targetSha,c.offset+i*delta,c.text,DYE,c.enumName));
            }
        }
        return new Draft(target,List.copyOf(old),List.copyOf(now),
            1+(int)original.substring(0,sites.get(0).replacement).chars().filter(x->x=='\n').count());
    }
    private static List<Selection> sites(String file,String input)throws Exception{
        require(file.matches("src/main/java/[a-zA-Z0-9_/$.-]+[.]java")&&input.length()<1_000_000,"Invalid scoped dye source file");
        var tool=ToolProvider.getSystemJavaCompiler();require(tool!=null,"Dye proof requires a full JDK");
        var source=new SimpleJavaFileObject(URI.create("string:///"+file),JavaFileObject.Kind.SOURCE){
            @Override public CharSequence getCharContent(boolean ignoreEncodingErrors){return input;}
        };
        var errors=new DiagnosticCollector<JavaFileObject>();
        try(var manager=tool.getStandardFileManager(errors,null,StandardCharsets.UTF_8)){
            var javac=(JavacTask)tool.getTask(null,manager,errors,List.of("-proc:none","--release","17"),null,List.of(source));
            var unit=javac.parse().iterator().next();
            require(errors.getDiagnostics().stream().noneMatch(e->e.getKind()==Diagnostic.Kind.ERROR),"Unparsed dye declaration");
            var pos=Trees.instance(javac).getSourcePositions();
            var found=new ArrayList<Selection>();var held=new ArrayList<String>();
            new TreePathScanner<Void,Void>(){
                int b(Tree t){return Math.toIntExact(pos.getStartPosition(unit,t));}
                int e(Tree t){return Math.toIntExact(pos.getEndPosition(unit,t));}
                Tree unwrap(Tree t){
                    while(t instanceof ParenthesizedTree p)t=p.getExpression();return t;
                }
                boolean nullLiteral(Tree t){return t instanceof LiteralTree l && l.getValue()==null;}
                boolean identifier(Tree t,String id){return t instanceof IdentifierTree name&&name.getName().contentEquals(id);}
                boolean exactGuard(MemberSelectTree f,Tree receiver,TreePath parent){
                    if(!(receiver instanceof IdentifierTree id)||parent==null||parent.getParentPath()==null)return false;
                    var enclosingReturn=parent.getParentPath();
                    if(!(enclosingReturn.getLeaf() instanceof ReturnTree returns)||returns.getExpression()!=f||
                        enclosingReturn.getParentPath()==null)return false;
                    var directBody=enclosingReturn.getParentPath();
                    if(!(directBody.getLeaf() instanceof BlockTree block)||block.getStatements().size()!=2||
                        block.getStatements().get(1)!=returns||!(block.getStatements().get(0) instanceof IfTree gate)||
                        gate.getElseStatement()!=null||!(gate.getThenStatement() instanceof ReturnTree)||
                        !(unwrap(gate.getCondition()) instanceof BinaryTree expr)||expr.getKind()!=Tree.Kind.EQUAL_TO||
                        directBody.getParentPath()==null||!(directBody.getParentPath().getLeaf() instanceof MethodTree method)||
                        method.getBody()!=block||method.getParameters().stream().noneMatch(a->a.getName().contentEquals(id.getName())))return false;
                    String name=id.getName().toString();
                    var left=unwrap(expr.getLeftOperand());var right=unwrap(expr.getRightOperand());
                    return (identifier(left,name)&&nullLiteral(right))||(identifier(right,name)&&nullLiteral(left));
                }
                @Override public Void visitMemberReference(MemberReferenceTree node,Void v){
                    if(node.getName().contentEquals(OLD))held.add("method reference");
                    return super.visitMemberReference(node,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree node,Void v){
                    Tree method=node.getMethodSelect();
                    if(method instanceof MemberSelectTree m && m.getIdentifier().contentEquals(OLD)){
                        var parent=getCurrentPath().getParentPath();
                        if(node.getArguments().isEmpty()&&node.getTypeArguments().isEmpty()&&parent!=null&&
                            parent.getLeaf() instanceof MemberSelectTree f&&f.getExpression()==node&&f.getIdentifier().contentEquals("col")&&
                            input.regionMatches(e(m)-OLD.length(),OLD,0,OLD.length())){
                            Tree receiver=m.getExpression();
                            if(receiver instanceof MemberSelectTree kind && Set.of("DyeColor",DYE).contains(kind.getExpression().toString())){
                                var choice=new Choice(b(kind),input.substring(b(kind),e(kind)),kind.getIdentifier().toString());
                                found.add(new Selection(b(m),e(f),e(m),e(m)-OLD.length(),choice));
                            }else if(exactGuard(f,receiver,parent)){
                                found.add(new Selection(b(m),e(f),e(m),e(m)-OLD.length(),null));
                            }else held.add("receiver null semantics not proved");
                        }else held.add("palette return or invalid scalar receiver");
                    }else if(method.toString().equals(OLD))held.add("unqualified palette getter");
                    return super.visitMethodInvocation(node,v);
                }
            }.scan(unit,null);
            require(held.isEmpty(),"Palette value escapes the direct native scalar scope: "+held);
            return found;
        }
    }
    private static String sha(String b)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b.getBytes(StandardCharsets.UTF_8)));}
    private static void require(boolean b,String reason){if(!b)throw new IllegalArgumentException(reason);}
}

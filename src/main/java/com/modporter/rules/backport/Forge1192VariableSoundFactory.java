package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.tools.*;

/** Backport native construction of an explicitly variable-range SoundEvent without touching its consumer. */
public final class Forge1192VariableSoundFactory {
    private static final String SOUND="net.minecraft.sounds.SoundEvent";
    private static final String REG="net.minecraftforge.registries.DeferredRegister";
    private static final List<String> REGISTER=List.of("java.lang.String","java.util.function.Supplier");
    private static final String POS="net.minecraft.resources.ResourceLocation";
    private static final String REPLACEMENT="new "+SOUND;
    private static String freshTemporary(String source,Set<String> decodedNames){
        for(int i=0;i<16;i++){
            String id="$modporter$soundLocation"+i;
            if(!source.contains(id)&&!decodedNames.contains(id))return id;
        }
        throw new IllegalArgumentException("No nonconflicting deterministic sound location local");
    }
    public record Draft(String target,List<Probe> original,List<Probe> legacy,int firstLine){}
    private record Selection(int start,int nameEnd,int callEnd,String spelling,int registerStart,int registerEnd,String register){}
    private Forge1192VariableSoundFactory(){}
    public static Draft stage(String file,String input) throws Exception {
        var names=new HashSet<String>();
        var sites=sites(file,input,names);
        if(sites.isEmpty()||sites.size()>16)throw new IllegalArgumentException("No bounded direct variable-range SoundEvent factory");
        sites.sort(Comparator.comparingInt(Selection::start));
        var result=new StringBuilder();
        var original=new ArrayList<Probe>();
        var made=new ArrayList<Probe>();
        int previous=0;
        String temporary=freshTemporary(input,names);
        String originalHash=hash(input);
        record Target(int offset,String written,int nativeTypeOffset,int registerOffset,String register){}
        var targetLocations=new ArrayList<Target>();
        for(var site:sites){
            if(site.start<previous)throw new IllegalArgumentException("Ambiguous nested or overlapping native sound factories");
            result.append(input,previous,site.start);
            int pos=result.length();
            String argument=input.substring(site.nameEnd,site.callEnd);
            // The 1.20.1 static call initializes SoundEvent only after evaluating its argument.
            // A naked new-expression initializes the class first, so hold the location in the supplier.
            String evaluation="{ "+POS+" "+temporary+" = "+argument+"; return ";
            int ctorAt=pos+evaluation.length();
            String call=REPLACEMENT+"("+temporary+")";
            result.append(evaluation).append(call).append("; }");
            original.add(Probe.qualifiedStatic(file,originalHash,site.start,site.spelling,SOUND,"createVariableRangeEvent",List.of(POS)));
            original.add(new Probe(file,originalHash,site.registerStart,site.registerEnd,site.register,REG,"register",true,false,REGISTER));
            targetLocations.add(new Target(ctorAt,call,pos+2,site.registerStart+pos-site.start,site.register));
            previous=site.callEnd;
        }
        String target=result.append(input,previous,input.length()).toString();
        String stagedSha=hash(target);
        for(var item:targetLocations){
            made.add(Probe.constructor(file,stagedSha,item.offset,item.written,SOUND,List.of(POS)));
            made.add(Probe.qualifiedNativeType(file,stagedSha,item.nativeTypeOffset,POS,POS));
            made.add(new Probe(file,stagedSha,item.registerOffset,item.registerOffset+item.register.length(),item.register,REG,"register",true,false,REGISTER));
        }
        return new Draft(target,List.copyOf(original),List.copyOf(made),
            1+(int)input.substring(0,sites.get(0).start).chars().filter(c->c=='\n').count());
    }
    public static List<Owner> owners(List<Artifact> cp){
        return List.of(SOUND,POS,REG).stream().map(f->new Owner(f,cp.get(0).sha256())).toList();
    }
    private static List<Selection> sites(String file,String input,Set<String> decodedNames)throws Exception{
        require(file.matches("src/main/java/[a-zA-Z0-9_/$.-]+[.]java")&&input.length()<1_000_000,"Invalid reviewed sound source");
        var tool=ToolProvider.getSystemJavaCompiler();
        require(tool!=null,"The sound factory proof needs an actual JDK");
        var s=new SimpleJavaFileObject(URI.create("string:///"+file),JavaFileObject.Kind.SOURCE){
            @Override public CharSequence getCharContent(boolean ignoreEncodingErrors){return input;}
        };
        var errors=new DiagnosticCollector<JavaFileObject>();
        try(var man=tool.getStandardFileManager(errors,null,StandardCharsets.UTF_8)){
            var compiler=(JavacTask)tool.getTask(null,man,errors,List.of("-proc:none","--release","17"),null,List.of(s));
            var unit=compiler.parse().iterator().next();var positions=Trees.instance(compiler).getSourcePositions();
            require(errors.getDiagnostics().stream().noneMatch(d->d.getKind()==Diagnostic.Kind.ERROR),"Unparsed sound source");
            var result=new ArrayList<Selection>();var unknown=new ArrayList<String>();
            new TreePathScanner<Void,Void>(){
                int begin(Tree t){return Math.toIntExact(positions.getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(positions.getEndPosition(unit,t));}
                @Override public Void visitIdentifier(IdentifierTree n,Void v){
                    decodedNames.add(n.getName().toString());return super.visitIdentifier(n,v);
                }
                @Override public Void visitVariable(VariableTree n,Void v){
                    decodedNames.add(n.getName().toString());return super.visitVariable(n,v);
                }
                @Override public Void visitClass(ClassTree n,Void v){
                    decodedNames.add(n.getSimpleName().toString());return super.visitClass(n,v);
                }
                @Override public Void visitTypeParameter(TypeParameterTree n,Void v){
                    decodedNames.add(n.getName().toString());return super.visitTypeParameter(n,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree n,Void v){
                    if(n.getName().contentEquals("createVariableRangeEvent"))unknown.add("method reference");
                    return super.visitMemberReference(n,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree n,Void v){
                    var method=n.getMethodSelect();
                    if(!(method instanceof MemberSelectTree m)){
                        if(method.toString().equals("createVariableRangeEvent"))unknown.add("implicit or static imported factory");
                        return super.visitMethodInvocation(n,v);
                    }
                    if(!m.getIdentifier().contentEquals("createVariableRangeEvent"))return super.visitMethodInvocation(n,v);
                    if(!(Set.of("SoundEvent",SOUND).contains(m.getExpression().toString()))||
                        n.getArguments().size()!=1||!n.getTypeArguments().isEmpty()){
                        unknown.add("opaque receiver or native overload");
                        return super.visitMethodInvocation(n,v);
                    }
                    var parent=getCurrentPath().getParentPath();
                    var call=parent==null?null:parent.getParentPath();
                    if(parent==null||!(parent.getLeaf() instanceof LambdaExpressionTree lambda)||lambda.getBody()!=n||
                       !lambda.getParameters().isEmpty()||call==null||!(call.getLeaf() instanceof MethodInvocationTree register)||
                       !(register.getMethodSelect() instanceof MemberSelectTree select)||!select.getIdentifier().contentEquals("register")||
                       register.getArguments().size()!=2||register.getArguments().get(1)!=lambda){
                        unknown.add("not a direct native event registration supplier");
                        return super.visitMethodInvocation(n,v);
                    }
                    String spelling=input.substring(begin(m),end(m));
                    if(!Set.of("SoundEvent.createVariableRangeEvent",SOUND+".createVariableRangeEvent").contains(spelling))
                        unknown.add("opaque source in the event qualifier");
                    else result.add(new Selection(begin(m),end(m),end(n),spelling,begin(select),end(select),
                        input.substring(begin(select),end(select))));
                    return super.visitMethodInvocation(n,v);
                }
            }.scan(unit,null);
            require(unknown.isEmpty(),"Unsupported variable sound consumer shape: "+unknown);
            return result;
        }
    }
    private static String hash(String s)throws Exception{return HexFormat.of()
        .formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}
    private static void require(boolean b,String detail){if(!b)throw new IllegalArgumentException(detail);}
}

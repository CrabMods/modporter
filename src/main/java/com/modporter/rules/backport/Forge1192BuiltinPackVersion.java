package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.tools.*;

/** Translates the explicit stock PackType token without replacing the WorldVersion receiver or changing its dispatch. */
public final class Forge1192BuiltinPackVersion {
    private static final String VERSION="net.minecraft.DetectedVersion";
    private static final String WORLD="net.minecraft.WorldVersion";
    private static final String PACK="net.minecraft.server.packs.PackType";
    private static final String BRIDGE="com.mojang.bridge.game.PackType";
    private static final String GAME="com.mojang.bridge.game.GameVersion";
    private static final String APPEND=".bridgeType";
    private static final String BRIDGE_SHA="b5f8871a1799b36e27a5f2ad8a4b47db39210031c967b794707b92e9e3f8598e";
    private record Site(int selectBegin,int selectEnd,int recvBegin,int recvEnd,int argBegin,int argEnd,String kind) {}
    public record Draft(String target,List<Probe> original,List<Probe> legacy,int firstLine){}
    private Forge1192BuiltinPackVersion(){}
    public static List<Owner> owners(List<Artifact> cp,boolean legacy) {
        var owners=new ArrayList<Owner>();
        for(var binary:List.of(VERSION,WORLD,PACK))owners.add(new Owner(binary,cp.get(0).sha256()));
        if(legacy){
            require(cp.stream().filter(x->x.sha256().equals(BRIDGE_SHA)).count()==1,"Wrong exact JavaBridge binary");
            owners.add(new Owner(GAME,BRIDGE_SHA));owners.add(new Owner(BRIDGE,BRIDGE_SHA));
        }
        return List.copyOf(owners);
    }
    public static Draft stage(String file,String input)throws Exception {
        var plans=sites(file,input);require(!plans.isEmpty()&&plans.size()<=16,"No bounded exact BUILT_IN pack version access");
        plans.sort(Comparator.comparingInt(Site::argEnd));
        var result=new StringBuilder();int pending=0;
        for(var s:plans){
            require(s.argEnd>=pending,"Overlapping native pack version edits");
            result.append(input,pending,s.argEnd).append(APPEND);pending=s.argEnd;
        }
        String target=result.append(input,pending,input.length()).toString();
        String beforeSha=sha(input),afterSha=sha(target);
        var src=new ArrayList<Probe>();var dst=new ArrayList<Probe>();int moved=0;
        for(var s:plans){
            add(file,input,s,0,beforeSha,src,false);add(file,target,s,moved,afterSha,dst,true);
            moved+=APPEND.length();
        }
        return new Draft(target,List.copyOf(src),List.copyOf(dst),
            1+(int)input.substring(0,plans.get(0).selectBegin).chars().filter(x->x=='\n').count());
    }
    private static void add(String file,String text,Site s,int shift,String sha,List<Probe> probes,boolean legacy){
        String select=text.substring(s.selectBegin+shift,s.selectEnd+shift);
        String receiver=text.substring(s.recvBegin+shift,s.recvEnd+shift);
        String arg=text.substring(s.argBegin+shift,s.argEnd+shift);
        probes.add(new Probe(file,sha,s.selectBegin+shift,s.selectEnd+shift,select,legacy?GAME:WORLD,
            "getPackVersion",true,false,List.of(legacy?BRIDGE:PACK)));
        probes.add(Probe.qualifiedStaticField(file,sha,s.recvBegin+shift,receiver,VERSION,"BUILT_IN"));
        probes.add(Probe.qualifiedNativeEnumConstant(file,sha,s.argBegin+shift,arg,PACK,s.kind));
        if(legacy)probes.add(new Probe(file,sha,s.argBegin+shift,s.argEnd+shift+APPEND.length(),
            arg+APPEND,PACK,"bridgeType",false,false,List.of()));
    }
    private static List<Site> sites(String file,String input)throws Exception {
        require(file.matches("src/main/java/[a-zA-Z0-9_/$.-]+[.]java")&&input.length()<1_000_000,"Invalid reviewed pack file");
        var compiler=ToolProvider.getSystemJavaCompiler();require(compiler!=null,"Full JDK required for pack proof");
        var source=new SimpleJavaFileObject(URI.create("string:///"+file),JavaFileObject.Kind.SOURCE){
            @Override public CharSequence getCharContent(boolean ignored){return input;}
        };
        var errors=new DiagnosticCollector<JavaFileObject>();
        try(var manager=compiler.getStandardFileManager(errors,null,StandardCharsets.UTF_8)){
            var task=(JavacTask)compiler.getTask(null,manager,errors,List.of("-proc:none","--release","17"),null,List.of(source));
            var unit=task.parse().iterator().next();
            require(errors.getDiagnostics().stream().noneMatch(e->e.getKind()==Diagnostic.Kind.ERROR),"Unparsed pack source");
            var where=Trees.instance(task).getSourcePositions();
            var all=new ArrayList<Site>();
            new TreePathScanner<Void,Void>(){
                int begin(Tree t){return Math.toIntExact(where.getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(where.getEndPosition(unit,t));}
                String text(Tree t){return input.substring(begin(t),end(t));}
                @Override public Void visitMethodInvocation(MethodInvocationTree call,Void ignored){
                    if(!(call.getMethodSelect() instanceof MemberSelectTree select)
                        || !select.getIdentifier().contentEquals("getPackVersion")
                        || !(select.getExpression() instanceof MemberSelectTree receiver)
                        || !receiver.getIdentifier().contentEquals("BUILT_IN")
                        || !Set.of("DetectedVersion",VERSION).contains(receiver.getExpression().toString()))
                        return super.visitMethodInvocation(call,ignored);
                    require(call.getTypeArguments().isEmpty()&&call.getArguments().size()==1
                        && call.getArguments().get(0) instanceof MemberSelectTree,
                        "Noncanonical BUILT_IN pack role");
                    var arg=(MemberSelectTree)call.getArguments().get(0);
                    String kind=arg.getIdentifier().toString(), qualifier=arg.getExpression().toString();
                    require(Set.of("PackType",PACK).contains(qualifier)&&Set.of("CLIENT_RESOURCES","SERVER_DATA").contains(kind)
                        &&text(arg).equals(qualifier+"."+kind),"Unproved native pack enum constant");
                    all.add(new Site(begin(select),end(select),begin(receiver),end(receiver),begin(arg),end(arg),kind));
                    return super.visitMethodInvocation(call,ignored);
                }
            }.scan(unit,null);
            return all;
        }
    }
    private static String sha(String s)throws Exception{
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    }
    private static void require(boolean b,String message){if(!b)throw new IllegalArgumentException(message);}
}

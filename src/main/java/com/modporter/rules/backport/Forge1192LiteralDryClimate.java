package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.tools.*;

/** A direct new native biome builder with explicit literal false only. */
public final class Forge1192LiteralDryClimate {
    private static final String BIOME = "net.minecraft.world.level.biome.Biome";
    static final String BUILDER = BIOME+"$BiomeBuilder";
    static final String PRECIP = BIOME+"$Precipitation";
    private static final String NONE = BIOME+".Precipitation.NONE";
    public record Planned(String target, List<Probe> original, List<Probe> staged) {}
    private record Step(int start,String text,String name,List<String> parameters) {}
    private record Site(int ctorBegin, String ctor, int beforeMemberBegin, String beforeMember,
                        int begin, int end, String afterCall,List<Step> continuation) {}
    private static final String BIOME_PACKAGE = "net.minecraft.world.level.biome.";
    private static final Map<String,List<String>> FLUENT=Map.of(
        "temperature",List.of("float"),"downfall",List.of("float"),
        "specialEffects",List.of(BIOME_PACKAGE+"BiomeSpecialEffects"),
        "mobSpawnSettings",List.of(BIOME_PACKAGE+"MobSpawnSettings"),
        "generationSettings",List.of(BIOME_PACKAGE+"BiomeGenerationSettings"),
        "temperatureAdjustment",List.of(BIOME+".TemperatureModifier"),"build",List.of());
    private Forge1192LiteralDryClimate() {}

    public static Planned stage(String path,String input) throws Exception {
        require(path.matches("src/main/java/[a-zA-Z0-9_/$.-]+[.]java")&&input.length()<1_000_000,
            "Invalid reviewed climate source");
        var compiler=ToolProvider.getSystemJavaCompiler();
        require(compiler!=null,"Climate proof requires JDK");
        var errors=new DiagnosticCollector<JavaFileObject>();
        var source=new SimpleJavaFileObject(URI.create("string:///"+path),JavaFileObject.Kind.SOURCE) {
            @Override public CharSequence getCharContent(boolean ignoreEncodingErrors){return input;}
        };
        var candidates=new ArrayList<Site>();var others=new ArrayList<String>();
        try(var manager=compiler.getStandardFileManager(errors,null,StandardCharsets.UTF_8)){
            var task=(JavacTask)compiler.getTask(null,manager,errors,List.of("-proc:none","--release","17"),null,List.of(source));
            var unit=task.parse().iterator().next();
            require(errors.getDiagnostics().stream().noneMatch(d->d.getKind()==Diagnostic.Kind.ERROR),"Unparsed climate source");
            var p=Trees.instance(task).getSourcePositions();
            new TreePathScanner<Void,Void>(){
                int begin(Tree t){return Math.toIntExact(p.getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(p.getEndPosition(unit,t));}
                String text(Tree t){return input.substring(begin(t),end(t));}
                List<Step> closedContinuation(MethodInvocationTree setter) {
                    var items=new ArrayList<Step>();var seen=new HashSet<String>();
                    Tree cursor=setter;
                    for(var pth=getCurrentPath().getParentPath(); pth!=null && pth.getParentPath()!=null;
                        pth=pth.getParentPath().getParentPath()){
                        if(!(pth.getLeaf() instanceof MemberSelectTree select) || select.getExpression()!=cursor ||
                           !(pth.getParentPath().getLeaf() instanceof MethodInvocationTree call) || call.getMethodSelect()!=select)
                            break;
                        String member=select.getIdentifier().toString();var types=FLUENT.get(member);
                        if(types==null||call.getArguments().size()!=types.size()||!call.getTypeArguments().isEmpty()||!seen.add(member))
                            break;
                        items.add(new Step(begin(select),text(select),member,types));
                        if(member.equals("build"))return List.copyOf(items);
                        cursor=call;
                    }
                    return List.of();
                }
                @Override public Void visitMemberReference(MemberReferenceTree node,Void unused){
                    if(node.getName().contentEquals("hasPrecipitation") || node.getName().contentEquals("precipitation"))others.add("reference");
                    return super.visitMemberReference(node,unused);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree node,Void unused){
                    if(!(node.getMethodSelect() instanceof MemberSelectTree old)) {
                        if(Set.of("hasPrecipitation","precipitation").contains(node.getMethodSelect().toString()))others.add("implicit");
                        return super.visitMethodInvocation(node,unused);
                    }
                    String member=old.getIdentifier().toString();
                    if(member.equals("precipitation"))others.add("existing target setter");
                    if(member.equals("hasPrecipitation")){
                        if(node.getArguments().size()!=1||!node.getTypeArguments().isEmpty()||
                            !(node.getArguments().get(0) instanceof LiteralTree literal)||!Boolean.FALSE.equals(literal.getValue())||
                            !(old.getExpression() instanceof NewClassTree init)||init.getClassBody()!=null||init.getEnclosingExpression()!=null||
                            !init.getArguments().isEmpty()||!init.getTypeArguments().isEmpty()||
                            !(init.getIdentifier().toString().equals("Biome.BiomeBuilder")||init.getIdentifier().toString().equals(BIOME+".BiomeBuilder"))){
                            others.add("dynamic, default, or escaping constructor");
                        }else{
                            String whole=text(node),ctor=text(init),suffix=whole.substring(ctor.length());
                            if(!suffix.matches("\\s*[.]\\s*hasPrecipitation\\s*[(]\\s*false\\s*[)]"))others.add("opaque source around literal");
                            else {
                                var steps=closedContinuation(node);
                                if(steps.isEmpty())others.add("escaping or unknown native fluent chain");
                                else candidates.add(new Site(begin(init),ctor,begin(old),text(old),end(init),end(node),".precipitation("+NONE+")",steps));
                            }
                        }
                    }
                    return super.visitMethodInvocation(node,unused);
                }
            }.scan(unit,null);
        }
        require(others.isEmpty() && candidates.size()==1,"Climate analysis requires one explicit direct native false; preserving dynamic/default/other setters");
        var site=candidates.get(0);
        String target=input.substring(0,site.begin)+site.afterCall+input.substring(site.end);
        String h=sha(input), t=sha(target);
        String setter=site.ctor+".precipitation";
        int enumStart=site.begin+".precipitation(".length();
        String enumType=BIOME+".Precipitation";
        var ctorProbe=Probe.constructor(path,h,site.ctorBegin,site.ctor,BUILDER,List.of());
        var modernSetter=new Probe(path,h,site.beforeMemberBegin,site.beforeMemberBegin+site.beforeMember.length(),
            site.beforeMember,BUILDER,"hasPrecipitation",true,false,List.of("boolean"));
        var legacyCtor=Probe.constructor(path,t,site.ctorBegin,site.ctor,BUILDER,List.of());
        var legacySetter=new Probe(path,t,site.beforeMemberBegin,site.beforeMemberBegin+setter.length(),
            setter,BUILDER,"precipitation",true,false,List.of(enumType));
        var src=new ArrayList<>(List.of(ctorProbe,modernSetter));
        var dst=new ArrayList<>(List.of(legacyCtor,legacySetter,Probe.qualifiedNativeEnumConstant(path,t,enumStart,NONE,PRECIP,"NONE")));
        for(var step:site.continuation){
            require(step.start==site.ctorBegin && step.text.length()>site.end-site.ctorBegin,"Ambiguous fluent selector offsets");
            int end=step.start+step.text.length();
            String advertised=target.substring(step.start,end+site.afterCall.length()-(site.end-site.begin));
            src.add(new Probe(path,h,step.start,end,step.text,BUILDER,step.name,true,false,step.parameters));
            dst.add(new Probe(path,t,step.start,step.start+advertised.length(),advertised,BUILDER,step.name,true,false,step.parameters));
        }
        return new Planned(target,List.copyOf(src),List.copyOf(dst));
    }
    private static String sha(String s)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
        .digest(s.getBytes(StandardCharsets.UTF_8)));}
    private static void require(boolean ok,String reason){if(!ok)throw new IllegalArgumentException(reason);}
}

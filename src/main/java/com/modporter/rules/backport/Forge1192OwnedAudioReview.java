package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.tools.*;

/** Compiler preview of a direct owned variable-range sound event flowing to one private Music consumer. */
public final class Forge1192OwnedAudioReview {
    private static final String DR = "net.minecraftforge.registries.DeferredRegister";
    private static final String FORGE = "net.minecraftforge.registries.ForgeRegistries";
    private static final String OBJECT = "net.minecraftforge.registries.RegistryObject";
    private static final String IREG = "net.minecraftforge.registries.IForgeRegistry";
    private static final String SOUND = "net.minecraft.sounds.SoundEvent";
    private static final String MUSIC = "net.minecraft.sounds.Musics";
    private static final String HOLDER = "net.minecraft.core.Holder";
    private static final String LOCATION = "net.minecraft.resources.ResourceLocation";
    private static final Set<javax.lang.model.element.Modifier> STATIC_FINAL = Set.of(
        javax.lang.model.element.Modifier.STATIC, javax.lang.model.element.Modifier.FINAL);
    public record Draft(String projected, List<Probe> original, List<Probe> target) {}
    private record Edit(int from,int to,String text) {}
    private record NativeSite(int a,int b,String owner,String name,List<String> args,int kind) {}
    private Forge1192OwnedAudioReview() {}
    public static Draft stage(String path,String input)throws Exception{
        var modern=walk(path,input,false);
        String target=modern.project;
        var legacy=walk(path,target,true);
        return new Draft(target,probes(path,input,modern.sites),probes(path,target,legacy.sites));
    }
    private record Stage(String project,List<NativeSite> sites){}
    public static List<Owner> owners(List<Artifact> cp,boolean target){
        return List.of(DR,FORGE,OBJECT,IREG,SOUND,MUSIC,HOLDER,LOCATION).stream()
            .map(name->new Owner(name,cp.get(0).sha256())).toList();
    }
    private static List<Probe> probes(String path,String text,List<NativeSite> sites)throws Exception{
        String sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        return sites.stream().map(s->switch(s.kind) {
            case 0->Probe.qualifiedStaticField(path,sha,s.a,text.substring(s.a,s.b),s.owner,s.name);
            case 1->Probe.qualifiedStatic(path,sha,s.a,text.substring(s.a,s.b),s.owner,s.name,s.args);
            case 2->new Probe(path,sha,s.a,s.b,text.substring(s.a,s.b),s.owner,s.name,true,false,s.args);
            case 3->Probe.constructor(path,sha,s.a,text.substring(s.a,s.b),s.owner,s.args);
            default->throw new IllegalArgumentException("Unsupported native sound symbol");
        }).toList();
    }
    private static Stage walk(String path,String input,boolean target)throws Exception{
        demand(path.matches("src/main/java/[a-zA-Z0-9_/$.-]+[.]java")&&input.length()<1_000_000,
            "Invalid reviewed Java audio source");
        var compiler=ToolProvider.getSystemJavaCompiler();
        var source=new SimpleJavaFileObject(URI.create("string:///"+path),JavaFileObject.Kind.SOURCE){
            @Override public CharSequence getCharContent(boolean ignoreEncodingErrors){return input;}
        };
        var diags=new DiagnosticCollector<JavaFileObject>();
        demand(compiler!=null,"Native audio proof requires full JDK");
        try(var m=compiler.getStandardFileManager(diags,null,StandardCharsets.UTF_8)){
            var javac=(JavacTask)compiler.getTask(null,m,diags,List.of("-proc:none","--release","17"),null,List.of(source));
            var unit=javac.parse().iterator().next();
            demand(diags.getDiagnostics().stream().noneMatch(x->x.getKind()==Diagnostic.Kind.ERROR),"Unparsed audio source");
            var p=Trees.instance(javac).getSourcePositions();
            demand(unit.getTypeDecls().size()==1 && unit.getTypeDecls().get(0) instanceof ClassTree,
                "Expected one owning declared class");
            var cls=(ClassTree)unit.getTypeDecls().get(0);
            var vars=cls.getMembers().stream().filter(x->x instanceof VariableTree).map(x->(VariableTree)x).toList();
            demand(vars.size()==2&&vars.stream().allMatch(v->v.getModifiers().getFlags().containsAll(STATIC_FINAL)),
                "Audio registry and handle must be two immutable declared fields");
            var reg=vars.get(0);var handle=vars.get(1);
            demand(reg.getType().toString().equals("DeferredRegister<SoundEvent>") &&
                handle.getType().toString().equals("RegistryObject<SoundEvent>"),"No exact typed owned sound roles");
            var registry=call(reg.getInitializer(),"create",2);
            demand(receiver(registry).toString().equals("DeferredRegister"),"Wrong or evaluated DeferredRegister qualifier");
            var forgeRole=registry.getArguments().get(0);
            demand(forgeRole.toString().equals("ForgeRegistries.SOUND_EVENTS"),"Different Forge registry role");
            var ns=literal(registry.getArguments().get(1));
            var registration=call(handle.getInitializer(),"register",2);
            demand(identifier(receiver(registration),reg.getName().toString()),"Not the exact owned registry receiver");
            var pathPart=literal(registration.getArguments().get(0));
            var lambda=registration.getArguments().get(1);
            demand(lambda instanceof LambdaExpressionTree l && l.getParameters().isEmpty() &&
                l.getBody() instanceof ExpressionTree,"Dynamic or opaque sound supplier");
            var body=((LambdaExpressionTree)lambda).getBody();
            Tree id;
            if(target){
                var ctor=construct(body,SOUND,1);id=ctor.getArguments().get(0);
            }else{
                var factory=call(body,"createVariableRangeEvent",1);
                demand(receiver(factory).toString().equals("SoundEvent"),"Not the exact native variable range factory");
                id=factory.getArguments().get(0);
            }
            var loc=construct(id,"ResourceLocation",2);
            demand(ns.equals(literal(loc.getArguments().get(0)))&&pathPart.equals(literal(loc.getArguments().get(1))),
                "Alias key and sound payload identity differ");
            var methods=cls.getMembers().stream().filter(v->v instanceof MethodTree t&&t.getReturnType()!=null).map(v->(MethodTree)v).toList();
            demand(methods.size()==1,"Sound holder graph may have other consumers");
            var consumer=methods.get(0);
            demand(consumer.getModifiers().getFlags().containsAll(Set.of(javax.lang.model.element.Modifier.STATIC,javax.lang.model.element.Modifier.PRIVATE))
                && consumer.getParameters().isEmpty()&&consumer.getTypeParameters().isEmpty()&&consumer.getBody()!=null&&
                consumer.getBody().getStatements().size()==1&&consumer.getBody().getStatements().get(0) instanceof ReturnTree,
                "Public, dynamic or escaping music consumers are not reviewed");
            var build=call(((ReturnTree)consumer.getBody().getStatements().get(0)).getExpression(),"createGameMusic",1);
            demand(receiver(build).toString().equals("Musics"),"Not the canonical static Musics owner");
            var act=build.getArguments().get(0);
            Tree optReceiver=act;
            if(target) optReceiver=receiver(call(act,"value",0));
            var unwrap=call(optReceiver,"orElseThrow",0);var getHolder=call(receiver(unwrap),"getHolder",0);
            demand(identifier(receiver(getHolder),handle.getName().toString()),"Foreign, reflective, unresolved or late owner");

            var edits=new ArrayList<Edit>();
            var sites=new ArrayList<NativeSite>();
            class Capture{
                int begin(Tree node){return Math.toIntExact(p.getStartPosition(unit,node));}
                int end(Tree node){return Math.toIntExact(p.getEndPosition(unit,node));}
                String text(Tree node){return input.substring(begin(node),end(node));}
                void site(Tree t,int kind,String owner,String member,String...args){
                    sites.add(new NativeSite(begin(t),end(t),owner,member,List.of(args),kind));
                }
            }
            var at=new Capture();
            at.site(forgeRole,0,FORGE,"SOUND_EVENTS");
            at.site(registry.getMethodSelect(),1,DR,"create",IREG,"java.lang.String");
            at.site(registration.getMethodSelect(),2,DR,"register","java.lang.String","java.util.function.Supplier");
            at.site(loc,3,LOCATION,"<init>","java.lang.String","java.lang.String");
            at.site(getHolder.getMethodSelect(),2,OBJECT,"getHolder");
            at.site(build.getMethodSelect(),1,MUSIC,"createGameMusic",target?SOUND:HOLDER);
            if(target){
                at.site(body,3,SOUND,"<init>",LOCATION);
                at.site(((MethodInvocationTree)act).getMethodSelect(),2,HOLDER,"value");
            }else{
                at.site(((MethodInvocationTree)body).getMethodSelect(),1,SOUND,"createVariableRangeEvent",LOCATION);
                String suffix=at.text(body);
                demand(suffix.matches("SoundEvent\\s*[.]\\s*createVariableRangeEvent\\s*[(]\\s*"+java.util.regex.Pattern.quote(at.text(loc))+"\\s*[)]"),
                    "Opaque supplier source around sound identity");
                edits.add(new Edit(at.begin(body),at.end(body),"new "+SOUND+"("+at.text(loc)+")"));
                edits.add(new Edit(at.end(unwrap),at.end(unwrap),".value()"));
            }
            edits.sort(Comparator.comparingInt(Edit::from));
            int pos=0;StringBuilder out=new StringBuilder();
            for(var e:edits){
                demand(e.from>=pos&&e.to<=input.length(),"Overlapping audio source spans");
                out.append(input,pos,e.from).append(e.text);pos=e.to;
            }
            return new Stage(out.append(input,pos,input.length()).toString(),List.copyOf(sites));
        }
    }
    private static boolean identifier(Tree tree,String expected){return tree instanceof IdentifierTree n&&n.getName().contentEquals(expected);}
    private static String literal(Tree tree){
        demand(tree instanceof LiteralTree v && v.getValue() instanceof String,"Opaque sound identity");
        return (String)((LiteralTree)tree).getValue();
    }
    private static MethodInvocationTree call(Tree node,String member,int n){
        demand(node instanceof MethodInvocationTree i&&i.getTypeArguments().isEmpty()&&i.getArguments().size()==n&&
            i.getMethodSelect() instanceof MemberSelectTree s&&s.getIdentifier().contentEquals(member),"Unknown explicit native audio call "+member);
        return (MethodInvocationTree)node;
    }
    private static ExpressionTree receiver(MethodInvocationTree node){return ((MemberSelectTree)node.getMethodSelect()).getExpression();}
    private static NewClassTree construct(Tree t,String type,int size){
        demand(t instanceof NewClassTree n&&n.getEnclosingExpression()==null&&n.getClassBody()==null&&n.getTypeArguments().isEmpty()&&
            n.getArguments().size()==size&&n.getIdentifier().toString().equals(type),"Wrong native audio value carrier "+type);
        return (NewClassTree)t;
    }
    private static void demand(boolean v,String reason){if(!v)throw new IllegalArgumentException(reason);}
}

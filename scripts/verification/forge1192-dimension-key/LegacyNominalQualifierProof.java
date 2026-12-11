import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import com.modporter.core.provenance.VerifiedJavaNativeSpans;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Owner;
import com.modporter.rules.backport.Forge1192CertifiedDimensionKey;
import static com.modporter.rules.backport.Forge1192CertifiedDimensionKey.Profile.PUBLISHER_1201_TO_FORGE_435_NOMINAL_REGISTRY_KEY;

class LegacyNominalQualifierProof {
    static final String ROOT="src/main/java";
    static final String PROBE=ROOT+"/probe/Probe.java";
    static final String SOURCE="""
        package probe;
        import net.minecraft.core.registries.Registries;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.world.level.biome.Biome;
        class Probe {
            static ResourceKey<Biome> key(ResourceLocation id) {
                return ResourceKey.create(Registries.BIOME, id);
            }
        }
        """;
    static Artifact artifact(String s)throws Exception {
        Path p=Path.of(s).toRealPath();
        return new Artifact(p,HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p))));
    }
    static Path project(Path path,String src)throws Exception {
        Files.createDirectories(path.resolve(PROBE).getParent());
        Files.writeString(path.resolve(PROBE),src);
        return path;
    }
    static List<Owner> owners(Artifact api,boolean original) {
        return List.of("net.minecraft.core.Registry","net.minecraft.resources.ResourceKey",
            "net.minecraft.world.level.biome.Biome",
            original?"net.minecraft.core.registries.Registries":"net.minecraft.resources.ResourceLocation")
            .stream().map(n->new Owner(n,api.sha256())).toList();
    }
    public static void main(String[] a)throws Exception {
        Path d=Path.of(a[0]); Artifact modern=artifact(a[1]),old=artifact(a[2]),md=artifact(a[3]),od=artifact(a[4]),jsr=artifact(a[5]);
        if(!modern.sha256().equals("640015baa925f401cef8eda737851d0baebf5d43654e8bd843f48f51d08f6303")||
           !old.sha256().equals("0527173de69e9ce37e732828f0eeb41fb560370d8a7846a322626d8f8fca9d91"))
            throw new AssertionError("use the portable authentic projections described here, not an older complete CLI pin");
        var orig=List.of(modern,md,jsr);var target=List.of(old,od,jsr);
        var good=Forge1192CertifiedDimensionKey.analyze(PUBLISHER_1201_TO_FORGE_435_NOMINAL_REGISTRY_KEY,PROBE,SOURCE).orElseThrow();
        Path before=project(d.resolve("before"),SOURCE);
        Path after=project(d.resolve("after"),good.stagedSourceForCompilerOnly());
        var m=VerifiedJavaNativeSpans.prove(before,List.of(before.resolve(ROOT)),orig,owners(modern,true),good.originalQueries());
        var t=VerifiedJavaNativeSpans.prove(after,List.of(after.resolve(ROOT)),target,owners(old,false),good.targetQueries());
        if(m.proven().size()!=2||t.proven().size()!=2||m.proven().stream().anyMatch(p->!p.site().requireTypeQualifier())||
             t.proven().stream().anyMatch(p->!p.site().requireTypeQualifier())) throw new AssertionError("static owner should bind in both authentic compilers");
        System.out.println("LEGACY_NOMINAL_DIRECT_POSITIVE_AUTHENTIC_COMPILERS_2_2");
        for(String name:List.of("Registries","ResourceKey")) {
            String attack=SOURCE.replace("class Probe {","class Probe extends Carrier {");
            Path value=project(d.resolve("value-"+name),attack);
            String type=name.equals("Registries")?"net.minecraft.core.registries.Registries":"net.minecraft.resources.ResourceKey<?>";
            Files.writeString(value.resolve(ROOT).resolve("probe/Carrier.java"),"package probe; class Carrier { static "+type+" "+name+"; }\n");
            var draft=Forge1192CertifiedDimensionKey.analyze(PUBLISHER_1201_TO_FORGE_435_NOMINAL_REGISTRY_KEY,PROBE,attack).orElseThrow();
            try {
                VerifiedJavaNativeSpans.prove(value,List.of(value.resolve(ROOT)),orig,owners(modern,true),draft.originalQueries());
                throw new AssertionError("inherited value "+name+" passed static attribution");
            } catch(IllegalArgumentException expected) {
                if(!expected.getMessage().contains("value instead of its native type")) throw expected;
                System.out.println("LEGACY_NOMINAL_AUTHENTIC_VALUE_QUALIFIER_REFUSED "+name);
            }
        }
        System.out.println("LEGACY_NOMINAL_REAL_COMPILER_GUARD_NOT_OLD_PINNED_CLI_REPLAY");
    }
}

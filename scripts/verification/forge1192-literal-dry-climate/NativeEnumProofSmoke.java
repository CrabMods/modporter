import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import com.modporter.core.provenance.VerifiedJavaNativeSpans;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;

/** Tests the distinct ENUM_CONSTANT/FIELD proof modes with authentic target declarations. */
public final class NativeEnumProofSmoke {
    public static void main(String[] args) throws Exception {
        Path root=Path.of(args[0]).toAbsolutePath().normalize();
        Files.createDirectory(root);
        var libs=new ArrayList<Artifact>();
        for(var row:Files.readAllLines(Path.of(args[1]))) {
            var fields=row.split("\t",2);
            libs.add(new Artifact(Path.of(fields[1]),fields[0]));
        }
        String type="net.minecraft.world.level.biome.Biome", owner=type+"$Precipitation";
        String prefix=type+".Precipitation.", rel="NativeCase.java";
        String body="final class NativeCase { Object supported(){return "+prefix+"NONE;} Object codec(){return "+prefix+"CODEC;} }\n";
        Files.writeString(root.resolve(rel),body);
        var digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(root.resolve(rel))));
        var owners=List.of(new Owner(owner,libs.get(0).sha256()));
        for(String member:List.of("NONE","CODEC")){
            for(boolean enumeration:List.of(false,true)){
                String text=prefix+member;
                var probe=enumeration?Probe.qualifiedNativeEnumConstant(rel,digest,body.indexOf(text),text,owner,member):
                  Probe.qualifiedStaticField(rel,digest,body.indexOf(text),text,owner,member);
                boolean expect=enumeration==member.equals("NONE");
                try {
                    var result=VerifiedJavaNativeSpans.prove(root,List.of(root),libs,owners,List.of(probe));
                    if(!expect || result.proven().size()!=1)throw new AssertionError("Unproved or overly broad "+member);
                } catch(IllegalArgumentException rejected) {
                    if(expect || !(rejected.getMessage().equals("not an approved native field") ||
                        rejected.getMessage().equals("not an approved native enum constant"))) throw rejected;
                }
                System.out.println("AUTHENTIC_FIELD_ENUM_MODES "+member+" "+enumeration+" "+expect);
            }
        }
    }
}

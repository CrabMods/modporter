import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import com.modporter.core.provenance.VerifiedJavaNativeSpans;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;

public final class NativeTypeTokenSmoke {
    private static final String NAME="net.minecraft.resources.ResourceLocation";
    public static void main(String[] args)throws Exception{
        var root=Path.of(args[0]).toAbsolutePath().normalize();
        Files.createDirectory(root);
        var cp=new ArrayList<Artifact>();
        for(var row:Files.readAllLines(Path.of(args[1]))){
            var split=row.split("\t",2);cp.add(new Artifact(Path.of(split[1]),split[0]));
        }
        var owners=List.of(new Owner(NAME,cp.get(0).sha256()));
        for(boolean shadow:List.of(false,true)){
            var r=root.resolve(shadow?"source-shadow":"native-type");Files.createDirectory(r);
            String src="final class Input { "+NAME+" value = null;"+
                (shadow?" static class net { static class minecraft { static class resources {static class ResourceLocation{} } } } ":"")+"}\n";
            var n=r.resolve("Input.java");Files.writeString(n,src);
            String digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(n)));
            var tok=Probe.qualifiedNativeType("Input.java",digest,src.indexOf(NAME),NAME,NAME);
            try {
                var got=VerifiedJavaNativeSpans.prove(r,List.of(r),cp,owners,List.of(tok));
                if(shadow||got.proven().size()!=1||!got.proven().get(0).erasedReturnOrFieldType().equals(NAME))
                    throw new AssertionError("native type binding incorrectly admitted "+shadow);
            } catch(IllegalArgumentException failure){
                if(!shadow||!failure.getMessage().contains("not an approved native type token"))throw failure;
            }
            System.out.println("AUTHENTIC_QUALIFIED_TYPE_OWNER "+(shadow?"source-shadow-refused":"native-type-accepted"));
        }
    }
}

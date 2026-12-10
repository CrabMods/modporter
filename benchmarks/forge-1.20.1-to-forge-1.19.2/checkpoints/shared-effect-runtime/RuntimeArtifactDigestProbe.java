import com.modporter.rules.backport.effects.CanonicalRuntimeArtifact;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
public final class RuntimeArtifactDigestProbe {
  static byte[] nested(Path path) throws Exception {
    try(var jar=new ZipFile(path.toFile())) {
      return jar.getInputStream(jar.getEntry("META-INF/jarjar/modporter-effect-runtime-forge1192-1.0.0.jar")).readAllBytes();
    }
  }
  public static void main(String[] args) throws Exception {
    var dir=Path.of(args[0]);var pin=args[1];
    var a=nested(dir.resolve("consumer_amber.jar"));
    var b=nested(dir.resolve("consumer_cobalt.jar"));
    var x=CanonicalRuntimeArtifact.verifiedCopy(a,pin);
    var y=CanonicalRuntimeArtifact.verifiedCopy(b,pin);
    if(!Arrays.equals(x,y)||x==a||y==b)throw new AssertionError("producer returned noncanonical or mutable input bytes");
    a[0]^=1;
    if(!Arrays.equals(x,y))throw new AssertionError("returned validated bytes alias input");
    for(var input : new String[]{pin,"",pin.toUpperCase(java.util.Locale.ROOT)}) {
        try {CanonicalRuntimeArtifact.verifiedCopy(a,input);throw new AssertionError("unverified version repack accepted");}
        catch(IllegalArgumentException expected) {}
    }
    System.out.println("EXACT_NESTED_RUNTIME_ARTIFACT_GATE_PASS one_canonical_hash_for_two_real_samples; altered_and_unpinned_rejected");
  }
}

package com.modporter.compat.biomeoccurrence.provenance;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/** Binary transport for old native provenance. Signing is a trusted host operation,
 * never exposed to the source game, and by itself establishes no native observation. */
public final class OldBiomeReceipt {
    private static final byte[] DOMAIN = "ModPorter/Forge40.1/native-biome-receipt/v1\0".getBytes(StandardCharsets.US_ASCII);
    private static final int MAX_BODY = 2048;
    private static final int SIGNATURE_BYTES = 64;
    private static final Set<String> CATEGORIES = Set.of("none", "taiga", "extreme_hills", "jungle", "mesa",
        "plains", "savanna", "icy", "the_end", "beach", "forest", "ocean", "desert", "river", "swamp",
        "mushroom", "nether", "underground", "mountain");
    public static final String BIOME_REGISTRY = "minecraft:worldgen/biome";
    private OldBiomeReceipt() {}

    /** Both producer and receiver build this independently; challenge is 32 random bytes in hex. */
    public record Selection(String challenge, String workerManifestSha256, String oldRawSha256,
                            String registry, String element) {
        public Selection {
            for (String s : List.of(challenge,workerManifestSha256,oldRawSha256)) checkHex(s);
            if (!BIOME_REGISTRY.equals(registry)) throw new IllegalArgumentException("Not biome registry");
            checkId(element);
        }
    }

    public record Capture(Selection selection, String eventName, String originalCategory,
                          String registryReadbackSha256) {
        public Capture {
            Objects.requireNonNull(selection);
            checkId(eventName);
            checkHex(registryReadbackSha256);
            if (!selection.element().equals(eventName) || !CATEGORIES.contains(originalCategory))
                throw new IllegalArgumentException("Unexpected historical callback");
        }
    }

    private static void checkHex(String s) {
        if (s == null || !s.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid 256-bit value");
    }
    private static void checkId(String s) {
        if (s == null || s.length() > 256 ||
            !s.matches("[a-z0-9_.-]+:[a-z0-9_.-]+(?:/[a-z0-9_.-]+)*"))
            throw new IllegalArgumentException("Invalid registry ID");
        int separator=s.indexOf(':');
        var namespace=s.substring(0,separator);
        if(namespace.equals(".")||namespace.equals(".."))throw new IllegalArgumentException("Invalid registry namespace");
        for (String part : s.substring(separator+1).split("/"))
            if (part.equals(".") || part.equals("..")) throw new IllegalArgumentException("Invalid registry path");
    }

    private static byte[] canonical(Capture capture) throws IOException {
        var buffer = new ByteArrayOutputStream();
        buffer.write(DOMAIN);
        var s = capture.selection();
        try (var writer = new DataOutputStream(buffer)) {
            for (String value : List.of(s.challenge(),s.workerManifestSha256(),s.oldRawSha256(),s.registry(),
                    s.element(),capture.eventName(),capture.originalCategory(),capture.registryReadbackSha256()))
                writer.writeUTF(value);
        }
        return buffer.toByteArray();
    }
    private static Capture decode(byte[] body) throws IOException {
        try (var reader = new DataInputStream(new ByteArrayInputStream(body))) {
            if (!Arrays.equals(DOMAIN, reader.readNBytes(DOMAIN.length))) throw new IOException("Wrong domain");
            var selection = new Selection(reader.readUTF(),reader.readUTF(),reader.readUTF(),reader.readUTF(),reader.readUTF());
            var capture = new Capture(selection,reader.readUTF(),reader.readUTF(),reader.readUTF());
            if (reader.read() != -1 || !Arrays.equals(body,canonical(capture))) throw new IOException("Noncanonical capture");
            return capture;
        }
    }

    /** Called only by the trusted coordinator after a successful native producer transaction. */
    public static byte[] sign(Capture capture, PrivateKey hostKey) throws IOException, GeneralSecurityException {
        var body = canonical(capture);
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(hostKey);
        signer.update(body);
        var signature = signer.sign();
        if (signature.length != SIGNATURE_BYTES) throw new GeneralSecurityException("Wrong signature size");
        var result = Arrays.copyOf(body,body.length+SIGNATURE_BYTES);
        System.arraycopy(signature,0,result,body.length,SIGNATURE_BYTES);
        return result;
    }

    /** Copy exact envelope bytes at the trust boundary. The selection is supplied independently. */
    public static final class Submission {
        private final byte[] envelope;
        private final Selection selection;
        public Submission(byte[] envelope,Selection selection) {
            Objects.requireNonNull(selection);
            if(envelope==null || envelope.length<=SIGNATURE_BYTES || envelope.length>MAX_BODY+SIGNATURE_BYTES)
                throw new IllegalArgumentException("Invalid envelope size");
            this.envelope=envelope.clone();
            this.selection=selection;
        }
    }

    /** Target-side authority is tied to the injected public key and run, never to the envelope. */
    public static final class Receiver {
        private final PublicKey authority;
        private final String challenge;
        private final String workerManifestSha256;
        private final Set<String> admitted = new HashSet<>();
        private final int maximumReceipts;
        private boolean evaluatingPolicy;
        public Receiver(PublicKey authority,String challenge,String workerManifestSha256,int maximumReceipts) {
            this.authority=Objects.requireNonNull(authority);
            checkHex(challenge);checkHex(workerManifestSha256);
            if(maximumReceipts<1 || maximumReceipts>50_000)throw new IllegalArgumentException("Invalid capture budget");
            this.challenge=challenge;this.workerManifestSha256=workerManifestSha256;this.maximumReceipts=maximumReceipts;
        }
        public Optional<Capture> admit(byte[] input,Selection expected) {
            return admit(input,expected,ignored->true);
        }
        public Optional<Capture> admit(byte[] input,Selection expected,Predicate<Capture> targetPolicy) {
            Objects.requireNonNull(expected);Objects.requireNonNull(targetPolicy);
            if(input==null || input.length<=SIGNATURE_BYTES || input.length>MAX_BODY+SIGNATURE_BYTES)
                return Optional.empty();
            return admitBatch(List.of(new Submission(input,expected)),
                    captures->targetPolicy.test(captures.get(0))?Optional.of(captures.get(0)):Optional.empty());
        }
        /** Verify all independently selected scopes before a pure plan constructor; consume together or not at all. */
        public synchronized <P> Optional<P> admitBatch(List<Submission> inputs,
                Function<List<Capture>,Optional<P>> targetPlan) {
            Objects.requireNonNull(inputs);Objects.requireNonNull(targetPlan);
            if(evaluatingPolicy || inputs.isEmpty() || inputs.size()>maximumReceipts-admitted.size() ||
               inputs.size()>4096)return Optional.empty();
            var stable=List.copyOf(inputs);
            if(stable.size()>maximumReceipts-admitted.size() || stable.size()>4096)return Optional.empty();
            var wanted=new HashSet<String>();
            var verified=new ArrayList<Capture>(stable.size());
            try {
                for(var submission:stable) {
                    var selection=submission.selection;
                    if(!challenge.equals(selection.challenge()) || !workerManifestSha256.equals(selection.workerManifestSha256()) ||
                       admitted.contains(selection.element()) || !wanted.add(selection.element()))return Optional.empty();
                    var accepted=verify(submission);
                    if(accepted.isEmpty())return Optional.empty();
                    verified.add(accepted.orElseThrow());
                }
                evaluatingPolicy=true;
                Optional<P> plan;
                try { plan=Objects.requireNonNull(targetPlan.apply(List.copyOf(verified))); }
                finally { evaluatingPolicy=false; }
                if(plan.isPresent())admitted.addAll(wanted);
                return plan;
            }catch(GeneralSecurityException | IOException | IllegalArgumentException refused) {
                return Optional.empty();
            }
        }

        private Optional<Capture> verify(Submission submission)throws GeneralSecurityException,IOException {
            var envelope=submission.envelope;
            int end=envelope.length-SIGNATURE_BYTES;
            var verifier=Signature.getInstance("Ed25519");
            verifier.initVerify(authority);
            verifier.update(envelope,0,end);
            if(!verifier.verify(envelope,end,SIGNATURE_BYTES))return Optional.empty();
            var capture=decode(Arrays.copyOf(envelope,end));
            return capture.selection().equals(submission.selection)?Optional.of(capture):Optional.empty();
        }
    }
}

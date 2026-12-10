package com.modporter.compat.biomeoccurrence.provenance;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;

/** Project-selected, path-free boundary. The project coordinator supplies trusted measures;
 * these classes neither discover evidence on disk nor install an issuer. */
public final class ProjectBiomeEvidence {
    private static final String OLD_MC="1.18.2", OLD_FORGE="40.1.0";
    private static final String TARGET_MC="1.19.2", TARGET_FORGE="43.5.0";
    private static final int MAX_ROW=1_000_000, MAX_RECEIPT=2112;
    private static final long MAX_SESSION_RAW=16_000_000L;

    public record ActiveProject(String projectId,String sourceArtifactSha256,String targetArtifactSha256,
            String sourceMinecraft,String sourceForge,String targetMinecraft,String targetForge) {
        public ActiveProject {
            if(projectId==null||!projectId.matches("[a-z0-9][a-z0-9_.-]{0,127}"))
                throw new IllegalArgumentException("Expected a stable project identifier, not a path");
            hex(sourceArtifactSha256);hex(targetArtifactSha256);
            if(!OLD_MC.equals(sourceMinecraft)||!OLD_FORGE.equals(sourceForge)||
               !TARGET_MC.equals(targetMinecraft)||!TARGET_FORGE.equals(targetForge))
                throw new IllegalArgumentException("Unmeasured Forge source/target backend pair");
        }
    }
    public record EvidenceRow(String oldRawSha256,String targetRawSha256) {
        public EvidenceRow { hex(oldRawSha256);hex(targetRawSha256); }
    }
    public static final class Submitted {
        private final byte[] old;
        private final byte[] receipt;
        public Submitted(byte[] old,byte[] receipt) {
            if(old==null||old.length==0||old.length>MAX_ROW||receipt==null||receipt.length<=64||receipt.length>MAX_RECEIPT)
                throw new IllegalArgumentException("Invalid named project payload");
            this.old=old.clone();this.receipt=receipt.clone();
        }
    }
    public static final class VerifiedTransport {
        private final OldBiomeReceipt.Selection expected;
        private final String targetHash;
        private final Submitted data;
        private VerifiedTransport(OldBiomeReceipt.Selection expected,String targetHash,Submitted data) {
            this.expected=expected;this.targetHash=targetHash;this.data=data;
        }
        public OldBiomeReceipt.Selection expected(){return expected;}
        public String expectedTargetSha256(){return targetHash;}
        public byte[] oldBytes(){return data.old.clone();}
        public byte[] receiptBytes(){return data.receipt.clone();}
    }
    /** Immutable old worker order, supplied before launch; contains no signing key, files, or directory search. */
    public static final class WorkerOrder {
        private final List<OldBiomeReceipt.Selection> selections;
        private final String evidenceSha256;
        private final String challenge;
        private WorkerOrder(List<OldBiomeReceipt.Selection> selections,String evidenceSha256,String challenge) {
            this.selections=List.copyOf(selections);this.evidenceSha256=evidenceSha256;this.challenge=challenge;
        }
        public List<OldBiomeReceipt.Selection> selections(){return selections;}
        public String evidenceSha256(){return evidenceSha256;}
        public String challenge(){return challenge;}
    }
    public static final class TargetRun {
        private final OldBiomeReceipt.Receiver receiver;
        private final String challenge;
        private final ProjectBiomeEvidence evidence;
        private final AtomicBoolean taken=new AtomicBoolean();
        private TargetRun(ProjectBiomeEvidence evidence,PublicKey signer,String challenge) {
            this.evidence=evidence;this.challenge=challenge;
            receiver=new OldBiomeReceipt.Receiver(signer,challenge,evidence.workerManifestSha256,evidence.rows.size());
        }

        /** Claimed before native loading. Do not reconstruct this run after a crash; mint a fresh host nonce. */
        public boolean claim(){return taken.compareAndSet(false,true);}
        public OldBiomeReceipt.Receiver receiver(){return receiver;}
        public Optional<List<VerifiedTransport>> admitTransport(Map<String,Submitted> input) {
            if(input==null||input.size()!=evidence.rows.size())return Optional.empty();
            var stable=new HashMap<>(input);
            if(!stable.keySet().equals(evidence.rows.keySet()))return Optional.empty();
            long total=0L;
            var verified=new ArrayList<VerifiedTransport>(stable.size());
            for(var e:evidence.rows.entrySet()) {
                var both=stable.get(e.getKey());
                if(both==null)return Optional.empty();
                total+=both.old.length+both.receipt.length;
                if(total>MAX_SESSION_RAW||!sha(both.old).equals(e.getValue().oldRawSha256()))return Optional.empty();
                verified.add(new VerifiedTransport(evidence.selection(challenge,e.getKey()),e.getValue().targetRawSha256(),both));
            }
            return Optional.of(List.copyOf(verified));
        }
    }

    private final ActiveProject project;
    private final String publicKeySha256;
    private final String workerManifestSha256;
    private final Map<String,EvidenceRow> rows;
    private final String canonicalProjectSha256;

    public ProjectBiomeEvidence(ActiveProject project,String publicKeySha256,String workerManifestSha256,
            Map<String,EvidenceRow> explicitRows) {
        this.project=Objects.requireNonNull(project);
        hex(publicKeySha256);hex(workerManifestSha256);
        this.publicKeySha256=publicKeySha256;this.workerManifestSha256=workerManifestSha256;
        if(explicitRows==null||explicitRows.isEmpty()||explicitRows.size()>4096)
            throw new IllegalArgumentException("Invalid reviewed biome set");
        var copy=new TreeMap<String,EvidenceRow>();
        explicitRows.forEach((id,row)->{
            // Same typed registry/path contract as the wire receiver, checked before copying any content.
            new OldBiomeReceipt.Selection(workerManifestSha256,workerManifestSha256,
                    Objects.requireNonNull(row).oldRawSha256(),OldBiomeReceipt.BIOME_REGISTRY,id);
            copy.put(id,row);
        });
        if(copy.isEmpty()||copy.size()>4096)throw new IllegalArgumentException("Invalid reviewed biome set");
        this.rows=Collections.unmodifiableMap(copy);
        var parts=new ArrayList<>(List.of(project.projectId(),project.sourceArtifactSha256(),project.targetArtifactSha256(),
                project.sourceMinecraft(),project.sourceForge(),project.targetMinecraft(),project.targetForge(),
                publicKeySha256,workerManifestSha256,Integer.toString(rows.size())));
        rows.forEach((id,row)->{parts.add(id);parts.add(row.oldRawSha256());parts.add(row.targetRawSha256());});
        canonicalProjectSha256=canonical("ModPorter/Forge1192/project-biome-evidence/v1",parts);
    }

    public String canonicalProjectSha256(){return canonicalProjectSha256;}
    /** This exact derived challenge is supplied to the old measured worker before launch. */
    public String deriveWorkerChallenge(String singleUseHostNonce) {
        hex(singleUseHostNonce);
        return canonical("ModPorter/Forge1192/project-biome-native-challenge/v1",
                List.of(canonicalProjectSha256,singleUseHostNonce));
    }

    public Optional<WorkerOrder> beginOld(ActiveProject independentlySelected,PublicKey approvedHostSigner,String freshHostNonce) {
        if(!project.equals(independentlySelected)||pinnedSigner(approvedHostSigner).isEmpty())return Optional.empty();
        var challenge=deriveWorkerChallenge(freshHostNonce);
        var order=rows.keySet().stream().map(id->selection(challenge,id)).toList();
        return Optional.of(new WorkerOrder(order,canonicalProjectSha256,challenge));
    }

    public Optional<TargetRun> beginTarget(ActiveProject independentlySelected,PublicKey signer,String freshHostNonce) {
        if(!project.equals(independentlySelected))return Optional.empty();
        return pinnedSigner(signer).map(key->new TargetRun(this,key,deriveWorkerChallenge(freshHostNonce)));
    }

    private Optional<PublicKey> pinnedSigner(PublicKey signer) {
        if(signer==null)return Optional.empty();
        var advertised=signer.getEncoded();
        if(advertised==null||advertised.length!=44)return Optional.empty();
        var der=advertised.clone();
        if(!publicKeySha256.equals(sha(der)))return Optional.empty();
        try {
            // Never verify with an externally provided key implementation that can disagree with its measured DER.
            var canonical=KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(der));
            if(!Arrays.equals(der,canonical.getEncoded()))return Optional.empty();
            return Optional.of(canonical);
        }catch(GeneralSecurityException refused){return Optional.empty();}
    }

    private OldBiomeReceipt.Selection selection(String derivedChallenge,String id) {
        return new OldBiomeReceipt.Selection(derivedChallenge,workerManifestSha256,rows.get(id).oldRawSha256(),
                OldBiomeReceipt.BIOME_REGISTRY,id);
    }

    public static String sha(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (GeneralSecurityException unsupported) { throw new IllegalStateException(unsupported); }
    }
    private static void hex(String value) {
        if(value==null||!value.matches("[0-9a-f]{64}"))throw new IllegalArgumentException("Expected exact SHA-256 or nonce");
    }
    private static String canonical(String domain,List<String> parts) {
        try {
            var bytes=new ByteArrayOutputStream();
            try(var out=new DataOutputStream(bytes)){
                out.writeUTF(domain);
                out.writeInt(parts.size());
                for(var part:parts)out.writeUTF(part);
            }
            return sha(bytes.toByteArray());
        }catch(IOException impossible){throw new UncheckedIOException(impossible);}
    }
}

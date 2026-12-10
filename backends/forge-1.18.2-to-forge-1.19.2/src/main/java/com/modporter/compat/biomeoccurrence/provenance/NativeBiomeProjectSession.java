package com.modporter.compat.biomeoccurrence.provenance;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/** Returned only after the bundled backend has independently checked the operator's route and artifact measurements. */
public final class NativeBiomeProjectSession {
    private final ProjectBiomeEvidence.ActiveProject project;
    private final ProjectBiomeEvidence evidence;
    private final PublicKey configuredSigner;
    private final String hostNonce;
    private final AtomicBoolean oldTaken=new AtomicBoolean();
    private final AtomicBoolean targetTaken=new AtomicBoolean();

    NativeBiomeProjectSession(ProjectBiomeEvidence.ActiveProject project,ProjectBiomeEvidence evidence,
            PublicKey configuredSigner,String hostNonce) {
        this.project=project;this.evidence=evidence;this.configuredSigner=configuredSigner;this.hostNonce=hostNonce;
    }

    public String projectEvidenceSha256(){return evidence.canonicalProjectSha256();}

    /** Send only the resulting order to the selected old process. The approved private key is never passed here. */
    public Optional<ProjectBiomeEvidence.WorkerOrder> takeOldWorkerOrder() {
        return oldTaken.compareAndSet(false,true)?evidence.beginOld(project,configuredSigner,hostNonce):Optional.empty();
    }

    /** Reproduced independently in the target JVM from an operator approval, never from old receipt fields.
     * Bad batches do not consume the capability; successful ones cannot be issued twice in this session. */
    public Optional<TargetLaunch> prepareTargetLaunch(Map<String,ProjectBiomeEvidence.Submitted> oldSubmissions) {
        if(targetTaken.get()||oldSubmissions==null||oldSubmissions.size()>4096)return Optional.empty();
        var stable=Map.copyOf(oldSubmissions);
        var screening=evidence.beginTarget(project,configuredSigner,hostNonce).orElseThrow();
        var rows=screening.admitTransport(stable);
        if(rows.isEmpty())return Optional.empty();
        var proofs=new ArrayList<OldBiomeReceipt.Submission>(rows.orElseThrow().size());
        for(var row:rows.orElseThrow())proofs.add(new OldBiomeReceipt.Submission(row.receiptBytes(),row.expected()));
        if(screening.receiver().admitBatch(proofs,all->Optional.of(Boolean.TRUE)).isEmpty()||
           !targetTaken.compareAndSet(false,true))return Optional.empty();
        var target=evidence.beginTarget(project,configuredSigner,hostNonce).orElseThrow();
        return Optional.of(new TargetLaunch(target,stable,evidence.canonicalProjectSha256(),rows.orElseThrow()));
    }

    public static final class TargetLaunch {
        private final ProjectBiomeEvidence.TargetRun target;
        private final Map<String,ProjectBiomeEvidence.Submitted> inputs;
        private final String projectEvidenceSha;
        private final List<ProjectBiomeEvidence.VerifiedTransport> checkedRows;
        private TargetLaunch(ProjectBiomeEvidence.TargetRun target,Map<String,ProjectBiomeEvidence.Submitted> inputs,
                String projectEvidenceSha,List<ProjectBiomeEvidence.VerifiedTransport> checkedRows) {
            this.target=Objects.requireNonNull(target);this.inputs=inputs;this.projectEvidenceSha=projectEvidenceSha;
            this.checkedRows=List.copyOf(checkedRows);
        }

        /** Local same-host dispatch integrity only, not a signature or authorization.
         * The same trusted orchestrator runs the actual Engine before directly starting the target child. */
        public String trustedLocalHandoffSha256(String controlNonce) {
            if(controlNonce==null||!controlNonce.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("Expected a fresh coordinator nonce");
            try {
                var chunk=new ByteArrayOutputStream();
                try(var out=new DataOutputStream(chunk)){
                    out.write("ModPorter/Forge1192/trusted-local-provider-handoff/v1\0".getBytes(StandardCharsets.US_ASCII));
                    out.writeUTF(controlNonce);out.writeUTF(projectEvidenceSha);out.writeInt(checkedRows.size());
                    for(var row:checkedRows){
                        var scope=row.expected();
                        out.writeUTF(scope.registry());out.writeUTF(scope.element());out.writeUTF(scope.challenge());
                        out.writeUTF(scope.workerManifestSha256());out.writeUTF(scope.oldRawSha256());
                        out.writeUTF(row.expectedTargetSha256());
                        out.writeUTF(ProjectBiomeEvidence.sha(row.receiptBytes()));
                    }
                }
                return ProjectBiomeEvidence.sha(chunk.toByteArray());
            }catch(IOException impossible){throw new UncheckedIOException(impossible);}
        }
        public ProjectBiomeEvidence.TargetRun targetRun(){return target;}
        public Map<String,ProjectBiomeEvidence.Submitted> workerSubmissions(){return inputs;}
    }
}

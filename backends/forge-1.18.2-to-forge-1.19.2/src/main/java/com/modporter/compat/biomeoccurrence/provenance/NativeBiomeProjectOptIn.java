package com.modporter.compat.biomeoccurrence.provenance;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;

/** Explicit backend capability input from the operator control plane.
 * Nothing reads a project directory, guesses an artifact, imports a witness-provided signer, or generates a key. */
public final class NativeBiomeProjectOptIn {
    public record Artifact(Path absoluteFile,String sha256) {
        public Artifact {
            Objects.requireNonNull(absoluteFile);
            if(!absoluteFile.isAbsolute()||!absoluteFile.normalize().equals(absoluteFile))
                throw new IllegalArgumentException("Expected an exact absolute artifact path");
            hashPin(sha256);
        }
        public String verify() throws IOException,GeneralSecurityException {
            if(!absoluteFile.equals(absoluteFile.toRealPath())||Files.isSymbolicLink(absoluteFile)||
               !Files.isRegularFile(absoluteFile,LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Not an exact immutable regular artifact: "+absoluteFile);
            var digest=MessageDigest.getInstance("SHA-256");
            try(var input=Files.newInputStream(absoluteFile,LinkOption.NOFOLLOW_LINKS)){
                var buffer=new byte[65536];for(int n;(n=input.read(buffer))!=-1;)digest.update(buffer,0,n);
            }
            var observed=HexFormat.of().formatHex(digest.digest());
            if(!sha256.equals(observed))throw new IOException("Measured native project artifact changed: "+absoluteFile);
            return observed;
        }
    }
    private final ProjectBiomeEvidence.ActiveProject approved;
    private final Artifact source,target;
    private final byte[] approvedPublicDer;
    private final String expectedDerSha,workerManifest,nonce;
    private final Map<String,ProjectBiomeEvidence.EvidenceRow> rows;

    public NativeBiomeProjectOptIn(ProjectBiomeEvidence.ActiveProject approved,Artifact source,Artifact target,
            byte[] approvedPublicDer,String expectedDerSha,String workerManifest,String nonce,
            Map<String,ProjectBiomeEvidence.EvidenceRow> reviewedRows) {
        this.approved=Objects.requireNonNull(approved);
        this.source=Objects.requireNonNull(source);this.target=Objects.requireNonNull(target);
        if(source.absoluteFile().equals(target.absoluteFile())||
           !approved.sourceArtifactSha256().equals(source.sha256())||!approved.targetArtifactSha256().equals(target.sha256()))
            throw new IllegalArgumentException("Approved artifact identities do not match measured stage pins");
        if(approvedPublicDer==null||approvedPublicDer.length!=44)
            throw new IllegalArgumentException("Expected an operator-pinned Ed25519 public DER key");
        this.approvedPublicDer=approvedPublicDer.clone();
        hashPin(expectedDerSha);hashPin(workerManifest);hashPin(nonce);
        this.expectedDerSha=expectedDerSha;this.workerManifest=workerManifest;this.nonce=nonce;
        if(!expectedDerSha.equals(ProjectBiomeEvidence.sha(this.approvedPublicDer)))
            throw new IllegalArgumentException("Operator key does not match independently approved pin");
        if(reviewedRows==null||reviewedRows.isEmpty()||reviewedRows.size()>4096)
            throw new IllegalArgumentException("Expected an explicit nonempty reviewed named resource set");
        rows=Map.copyOf(reviewedRows);
    }

    public ProjectBiomeEvidence.ActiveProject approvedProject(){return approved;}

    /** Reverify exact input measurements at each JVM boundary; do not trust a prior pathname or self-described witness. */
    public NativeBiomeProjectSession open(String registeredSource,String registeredTarget)
            throws IOException,GeneralSecurityException {
        if(!("forge@"+approved.sourceMinecraft()).equals(registeredSource)||
           !("forge@"+approved.targetMinecraft()).equals(registeredTarget))
            throw new IllegalArgumentException("Native project capability does not match the registered migration route");
        if(Files.isSameFile(source.absoluteFile(),target.absoluteFile()))
            throw new IOException("Native source and target may not alias the same physical artifact");
        source.verify();target.verify();
        var signer=KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(approvedPublicDer));
        if(!Arrays.equals(signer.getEncoded(),approvedPublicDer))
            throw new GeneralSecurityException("Operator key was not canonical DER");
        var evidence=new ProjectBiomeEvidence(approved,expectedDerSha,workerManifest,rows);
        return new NativeBiomeProjectSession(approved,evidence,signer,nonce);
    }
    private static void hashPin(String sha) {
        if(sha==null||!sha.matches("[0-9a-f]{64}"))throw new IllegalArgumentException("Expected an exact SHA-256 pin");
    }
}

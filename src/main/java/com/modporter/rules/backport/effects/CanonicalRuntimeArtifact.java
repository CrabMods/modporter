package com.modporter.rules.backport.effects;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Content gate for one externally pinned, versioned runtime artifact before embedding. */
public final class CanonicalRuntimeArtifact {
    private CanonicalRuntimeArtifact() {}

    /**
     * Return owned immutable-by-convention bytes. The caller supplies the trusted artifact digest
     * from the resolved release manifest, never a digest claimed by an input consumer.
     */
    public static byte[] verifiedCopy(byte[] artifact, String trustedSha256) {
        if (trustedSha256 == null || !trustedSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Canonical runtime SHA-256 pin is missing or invalid");
        }
        byte[] frozen=artifact.clone();
        byte[] actual;
        try { actual=MessageDigest.getInstance("SHA-256").digest(frozen); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        if (!MessageDigest.isEqual(HexFormat.of().parseHex(trustedSha256),actual)) {
            throw new IllegalArgumentException("Canonical runtime bytes do not match the trusted release pin");
        }
        return frozen;
    }
}

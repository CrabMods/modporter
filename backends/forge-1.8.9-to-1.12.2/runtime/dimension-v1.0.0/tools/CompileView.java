package com.modporter.runtime.forge1122.dimension.boot;

import java.nio.file.Files;
import java.nio.file.Paths;

/** Not shipped. Validate against exact named inputs. Only the helper needs this compiler view. */
public final class CompileView {
    private CompileView() {}
    private static void refused(byte[] input, boolean named) {
        try {
            Patch.restore(input, named);
            throw new AssertionError("accepted a stale or unsupported provider");
        } catch (LinkageError expected) {
            if (!expected.getMessage().startsWith("MODPORTER_PROVIDER_HOLD:")) throw expected;
        }
    }
    public static void main(String[] args) throws Exception {
        Patch.checkOld(Files.readAllBytes(Paths.get(args[0])));
        byte[] source = Files.readAllBytes(Paths.get(args[1]));
        byte[] result = Patch.restore(source, true);
        refused(source, false);
        refused(result, true);
        refused(result, false);
        source[source.length - 1] ^= 1;
        refused(source, true);
        Files.write(Paths.get(args[2]), result);
        System.out.println("PROVIDER_BUILD: old+new native bodies and flags verified; four controls rejected");
    }
}

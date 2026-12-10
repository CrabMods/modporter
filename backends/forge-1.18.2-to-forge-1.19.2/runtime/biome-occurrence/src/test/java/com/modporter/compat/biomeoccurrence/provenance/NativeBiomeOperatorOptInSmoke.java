package com.modporter.compat.biomeoccurrence.provenance;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

public final class NativeBiomeOperatorOptInSmoke {
    private static final String ERA_START="forge@1.18.2", ERA_END="forge@1.19.2";
    private static final String RESOURCE="example:first", MANIFEST="f".repeat(64), SESSION="a".repeat(64);
    private static final byte[] OLD="{\"category\":\"plains\",\"temperature\":0.7}".getBytes(StandardCharsets.UTF_8);
    private static final byte[] TARGET="{\"temperature\":0.7}".getBytes(StandardCharsets.UTF_8);
    private NativeBiomeOperatorOptInSmoke(){}
    private static void require(boolean condition,String reason){if(!condition)throw new AssertionError(reason);}

    public static void main(String... ignored)throws Exception {
        var root=Files.createTempDirectory("modporter-native-biome-approval-").toRealPath();
        var source=root.resolve("source.fixture"); var target=root.resolve("target.fixture");
        final byte[] before="measured source fixture".getBytes(StandardCharsets.UTF_8);
        final byte[] after="measured target fixture".getBytes(StandardCharsets.UTF_8);
        try{
            Files.write(source,before);Files.write(target,after);
            var from=new NativeBiomeProjectOptIn.Artifact(source,ProjectBiomeEvidence.sha(before));
            var to=new NativeBiomeProjectOptIn.Artifact(target,ProjectBiomeEvidence.sha(after));
            var selected=new ProjectBiomeEvidence.ActiveProject("test.selected",from.sha256(),to.sha256(),"1.18.2","40.1.0","1.19.2","43.5.0");
            var unrelated=new ProjectBiomeEvidence.ActiveProject("test.unrelated",from.sha256(),to.sha256(),"1.18.2","40.1.0","1.19.2","43.5.0");
            var proto=Map.of(RESOURCE,new ProjectBiomeEvidence.EvidenceRow(ProjectBiomeEvidence.sha(OLD),ProjectBiomeEvidence.sha(TARGET)));
            var host=KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            var wrongKey=KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            byte[] der=host.getPublic().getEncoded();
            var pin=ProjectBiomeEvidence.sha(der);
            var approved=new NativeBiomeProjectOptIn(selected,from,to,der,pin,MANIFEST,SESSION,proto);
            require(hardReject(()->new NativeBiomeProjectOptIn(selected,from,to,wrongKey.getPublic().getEncoded(),
                    pin,MANIFEST,SESSION,proto)),"a witness-provided DER masqueraded as the approved owner");
            require(hardReject(()->approved.open("forge@1.20.1",ERA_END)),"the capability accepted a different route");
            Files.writeString(target,"drifted target artifact");
            try { approved.open(ERA_START,ERA_END);throw new AssertionError("target artifact drift"); }
            catch(IOException expected) {}
            Files.write(target,after);
            Files.writeString(source,"drifted old artifact");
            try { approved.open(ERA_START,ERA_END);throw new AssertionError("source artifact drift"); }
            catch(IOException expected) {}
            Files.write(source,before);

            var session=approved.open(ERA_START,ERA_END);
            var order=session.takeOldWorkerOrder().orElseThrow();
            require(session.takeOldWorkerOrder().isEmpty(),"old worker order reused");
            var selection=order.selections().get(0);
            var receipt=OldBiomeReceipt.sign(new OldBiomeReceipt.Capture(selection,RESOURCE,"plains","e".repeat(64)),host.getPrivate());
            var valid=Map.of(RESOURCE,new ProjectBiomeEvidence.Submitted(OLD,receipt));
            var another=new NativeBiomeProjectOptIn(unrelated,from,to,der,pin,MANIFEST,SESSION,proto).open(ERA_START,ERA_END);
            require(another.prepareTargetLaunch(valid).isEmpty(),"same artifacts and resource identifiers authorized the wrong project");
            var fresh=new NativeBiomeProjectOptIn(selected,from,to,der,pin,MANIFEST,"b".repeat(64),proto).open(ERA_START,ERA_END);
            require(fresh.prepareTargetLaunch(valid).isEmpty(),"fresh session could replay prior challenge");
            var tampered=receipt.clone();tampered[tampered.length-1]^=1;
            require(session.prepareTargetLaunch(Map.of(RESOURCE,new ProjectBiomeEvidence.Submitted(OLD,tampered))).isEmpty(),
                    "tampered receipt accepted");
            require(session.prepareTargetLaunch(Map.of("another:first",valid.get(RESOURCE))).isEmpty(),"namespace alias");
            var pool=Executors.newFixedThreadPool(2);
            try{
                Callable<Boolean> once=()->session.prepareTargetLaunch(valid).isPresent();
                var a=pool.submit(once);var b=pool.submit(once);
                require(a.get()^b.get(),"both callers consumed the exact same typed target launch");
            } finally {pool.shutdownNow();}
            require(session.prepareTargetLaunch(valid).isEmpty(),"target launch reused");
            System.out.println("Operator-pinned native biome fixture: versions, DER, both artifacts, project and one-shot scope verified");
        }finally{
            Files.deleteIfExists(target);Files.deleteIfExists(source);Files.deleteIfExists(root);
        }
    }
    @FunctionalInterface private interface Throwing { Object run()throws Exception; }
    private static boolean hardReject(Throwing required)throws Exception {
        try { required.run();return false; }
        catch(IllegalArgumentException refused){return true;}
    }
}

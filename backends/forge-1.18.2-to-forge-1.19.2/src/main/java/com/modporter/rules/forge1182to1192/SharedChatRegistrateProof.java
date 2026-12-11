package com.modporter.rules.forge1182to1192;

import java.nio.file.Path;

/** One javac session, but neither planner inherits the other planner's artifact authority. */
final class SharedChatRegistrateProof {
    private SharedChatRegistrateProof() {}

    record Plans(TypedRegistrateClassKeyProof.Plan registrate,TypedChatSourceProfile.Plan chat) {}

    static Plans inspect(Path root,String graph,Path manifest,String operatorSha,Path target,Path registrate)
        throws Exception {
        var chat=new TypedChatSourceProfile(manifest,operatorSha,target);
        var chatClasspath=chat.checkedClasspath();
        var registrateClasspath=TypedRegistrateClassKeyProof.checkedClasspath(manifest,operatorSha,target,registrate);
        if(!chatClasspath.equals(registrateClasspath)){
            throw new IllegalArgumentException("Shared historic proof requires the exact same ordered admitted classpath");
        }
        var plans=HistoricJavaAttribution.compile(root,chatClasspath,graph,true,"Shared historic Java source attribution did not close",
            units -> new Plans(TypedRegistrateClassKeyProof.scan(units),TypedChatSourceProfile.scan(units)));
        TypedRegistrateClassKeyProof.confirmManifest(manifest,operatorSha);
        // Retain the stricter chat profile's post-attribution physical/hash and entry-role verification.
        if(!chatClasspath.equals(chat.checkedClasspath())){
            throw new IllegalArgumentException("Shared historic operands changed during attribution");
        }
        return plans;
    }
}

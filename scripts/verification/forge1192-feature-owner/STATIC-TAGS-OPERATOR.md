# Owner-operated static-tag attestation

This tool is for an independently controlled ModPorter deployment. It is not a
project-controlled signing endpoint, a normal Port mode, or an attestation
about a newly built distributable outer JAR.

1. Build the exact reviewed ModPorter distribution (Java 17; the repo's
   `shadowJar` or application distribution). Write its actual ordered runtime
   classpath, with absolute physical files/directories, on one line in a
   deployment-owned file. Do not use wildcards or stale cache entries.
2. Prepare one or two reviewed source roots and external TSV manifests. Each
   contains `profile PUBLISHER_1201_TO_FORGE_435_VALIDATED_STATIC_TAGS_APPLY`
   (TSV), the exact original closed source/build envelope SHA records, and
   the existing ordered modern/target artifact lists. Do not include a native
   witness in the unsigned stage. Both source roots must match the existing
   reviewed scope. Distinct tag roles can be verified together; duplicate role
   or output paths are rejected. Leave unverified mods, arbitrary future or
   parent lookup providers, and dynamic registries out.
3. Provision a staging-only public owner configuration using the
   `deployment_native_issuer.authority_file` API and the route
   `forge1201-forge1192`, lane `validated-server-static-tag-datagen`.
   Keep the deployment directory 0700 and configuration file 0600. Never put
   a signing key next to source or supplier files.
4. Independently review and freeze the script/template verifier digest:
   `python3 -B run_static_tag_attestation.py verifier-pin`. Save the exact
   approved value in a trusted file, not in the project. Set up the genuinely
   pinned Forge 43.5 official named/stock caches, verified publisher Maven
   inputs and standard Mojang 1.19 asset objects (see the sibling Forge owner
   documentation). Install the isolated build environment outside signer
   control and make issuer inputs read-only to untrusted code. The demo assumes
   trusted publisher tools and uses its deployment's configured HTTPS proxy
   and system CA; it does not weaken transport validation.
5. Invoke the generic demonstration from a trusted shell:

   ```sh
   python3 -B run_static_tag_attestation.py roundtrip \
     --gradle /trusted/gradle/bin/gradle --jdk /trusted/jdk17 \
     --cache /trusted/forge-gradle-home --seed /trusted/publisher-maven \
     --universal /trusted/forge-1.19.2-43.5.0-universal.jar \
     --output /external/owner/NEW_ACTIVITY \
     --stage-authority /external/staging/owner.conf \
     --stage-classpath /external/deployment/modporter-runtime.cp \
     --verifier-pin /external/deployment/approved.sha256 \
     --subject /work/closed-source /external/deployment/unsigned-inputs.tsv
   ```

   `--output` is the operator-owned output path in the
   current CLI. A second `--subject` can use the other admitted static role.
   Use a new activity directory. Build inputs, staged source, proofs and logs
   are kept there. The CLI accepts **no** expected output JSON or imported prior
   run/receipt claims: the typed compiler stage derives exact output paths,
   required IDs, and optional records from the approved source. The runner
   generates a plain fixture-free loader and package-local factory bridge.
6. The runner deliberately stops one capture before JVM, then requires a
   genuinely reordered expected legacy closure to refuse before VM. It runs
   the admissible native stage once, verifies exact generated semantics and
   runtime closure, and issues only after equally remeasured source, compiler,
   bindings and actual result. The demonstration creates an ephemeral key only
   after native execution and destroys it after issuance. Production persistent
   keys must be independently provisioned and isolated; the demo does not
   convert same-UID file modes into a security boundary.
7. Use the resulting `issuer/owner.conf` as the explicit owner-native-authority
   and add one `native-witness` hash/path row to the same subject's manifest.
   The subject labels follow the order of the `--subject` flags. Ordinary
   `port --experimental --from forge@1.20.1 --to forge@1.19.2` then
   verifies the closed workspace before any copy. It returns source whose
   content matches the exact staged candidate; the signed evidence specifies
   the prior actual fixture execution, not downstream JAR bytes. A mismatched
   native result, runtime/SDK drift or wrong signer must lead to refusal, not
   rewriting the expected manifest. Do not replay an unchanged verified native
   artifact just because you're checking a source or transport adapter.

Nothing here enables a default rule or approves arbitrary provider classes.

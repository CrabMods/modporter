# Forge 43.5 named-chest compatibility runtime (source reconstruction)

This reconstructs the versioned code-only SRG ModPorter component. It includes
no Minecraft/Forge classes, no other mod source, no data pack or test fixture,
no history/credentials, and no release/issuance step. Default installation
has no named loot behavior unless the operator explicitly supplies an external
private runtime permission file and the selected resource identities match.
It is not a general update to all loot tables or a default ModPorter rule.

Run build.py with JDK 17 bin directory, an official stock Forge 43.5.0 install,
a genuine exact ForgeGradle official-named server classpath JAR, official
ForgeAutoRenamingTool 0.1.22-all.jar, the corresponding exact SRG-to-official
mapping file and a new output directory, in that order. The producer verifies
fixed publisher/tool pins before locating libraries. The expected independent
canonical runtime artifact is 29,129 bytes and has SHA-256:

    9c7f02d67007a6870dfc879a6ada4f048dbab7c0399fb1cf6c6a0539b741fdef

The output is code only and still needs compatibility and independent
deployment verification before any tool's Apply is authorized. It does not
alter caller resources and never reads project-supplied approval. The separate
trusted launcher may opt in with this property and an independently created
0600 permission file in a process-owned 0700 directory outside server root:

    -Dmodporter.forge1192.namedChest.ownerPlan=/controlled/operator/owner.tsv

Use tabs; sorted unique table IDs only. Resource pack name means the actual
winner returned by native 43.5 Resource.sourcePackId, not its repository alias:

    schema modporter-forge435-named-chest-owner-resources-v1
    table example:chests/main selected-consumer.jar REVIEWED_RAW_CONTENT_SHA256

The owner manifest only enables precisely named resource behavior; it is not
a signing configuration or a runtime acceptance receipt. Source and binary
identity, publisher verification, and scoped ManagedNativeEvidence are
separate. No broader world downgrade, client coverage or unscoped Apply is
implied.

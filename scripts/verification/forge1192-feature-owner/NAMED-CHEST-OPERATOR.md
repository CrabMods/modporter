# Reviewed Forge 1.20.1 to 1.19.2 named chest intake

This profile adds no default behavior and does not migrate an outer mod or
change authored resources. It recognizes explicitly enumerated, immutable
chest JSON roots and their finite, static nested closure. Runtime scripts,
resource overrides, unsupported conditions, noncanonical IDs and ambiguous
input stay outside the profile. Ordinary Analyze and Port dry-run report the
source contract; Port with writes rejects this manifest before copying.

Pass a physical external TSV to the existing experimental route input:

    profile PUBLISHER_1201_TO_FORGE_435_NAMED_CHEST_ANALYSIS_ONLY
    root example:chests/main
    table SHA256_OF_MAIN example:chests/main
    table SHA256_OF_LEAF example:chests/leaf

Use tabs between fields. JSON stays in src/main/resources/data/<namespace>/loot_tables/chests.
Run the ordinary ModPorter analyze --src PROJECT --experimental --from
forge@1.20.1 --to forge@1.19.2 --route-rule-inputs MANIFEST --rule-report REPORT.
An eligible pass is not native runtime admission and emits no source edits.

The portable test accepts an exact reviewed ModPorter runtime classpath file
(one physical absolute ordered line with the normal platform separator), and a
valid ordinary Forge 1.20.1 Groovy build.gradle, gradle.properties and
gradle/wrapper/gradle-wrapper.properties from an operator-provided test project.
It creates its own fixture JSON, not a deliverable mod.
Run test_named_chest_ordinary.py JAVA CP_FILE ORIGINAL_BUILD NEW_OUTPUT.

## Historical native review (not signing)

Separately choose an owner-controlled 0600 pin file in a 0700 directory
outside source and evidence. The protected read-only verifier rehashes
archived native observations and the actual executable artifacts, and checks
that vanilla chest slots and native persisted root state match, nested state
was not separately advanced, and the wrong-pack refusal was observed.
A historical check is not a receipt issuance. A stock 1.20.1 Mojang
public-key DNS error can be labeled separately; it does not qualify the
observation as a clean Strict run.

Pin syntax (tabs, one record per line):

    schema modporter-owner-named-chest-history-v1
    manifest INDEPENDENTLY_APPROVED_SHA256
    root-asset data/example/loot_tables/chests/main.json

Run verify_named_chest_pinned_evidence.py ARCHIVE OWNER_PIN PROJECT.
The SHA covers the independently controlled checksum manifest for the exact
archive layout required by the verifier: executable artifacts, first/reopen
reports, raw logs and saved-data. A project path, unsigned result, or raw
console marker cannot configure the owner pin or authorize Apply.
Fresh trusted issuance must measure a registered native lane, without
restarting already-approved identical inputs.

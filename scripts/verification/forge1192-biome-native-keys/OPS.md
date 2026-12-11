# Reviewed Forge biome key carriers (read only)

This explicit route profile proves three native ResourceKey<Registry<T>>
roles on both sides of Forge 1.20.1/47.3.0 to Forge 1.19.2/43.5.0: Biome,
PlacedFeature and ConfiguredWorldCarver. It accepts only a closed, static
Gradle/Java scope and direct qualified ResourceKey.create first arguments.
It neither activates a feature nor edits anything. It does not treat missing
BootstrapContext, public cross-version ABI or unverified parent registries as
compatible.

Use the existing exact static source build envelope (no custom source roots) and
a separate complete target source tree. In the proposed target, change only
the eligible source registry token to the literal fully qualified legacy
Registry member and remove the import of modern Registries once wholly unused.
ModPorter independently computes those exact expected bytes from the Java AST
and rejects any other staged differences or source/native class shadows. The
explicit normal manifest is a TSV, one record per line:

    profile PUBLISHER_1201_TO_FORGE_435_BIOME_KEYS_ANALYSIS_ONLY
    staged /physical/external/proposed-closed-target
    modern-classpath /physical/external/exact-mod-attribution.tsv
    target-classpath /physical/external/exact-legacy-attribution.tsv
    file SHA256_OF_FILE PROJECT_RELATIVE_PATH

List every file in the entire closed original build envelope and Java root.
Use real tab separators. Invoke ordinary ModPorter analyze with --experimental,
--from forge@1.20.1, --to forge@1.19.2, --route-rule-inputs MANIFEST and
--rule-report REPORT. No default change; Port (non-dry-run) refuses before
copy. A completed compiler proof does not accept a mod for native deployment.

To reconstruct the original compiler projection, run
derive-official-modern-biome-closure.py NEW_OUTPUT FORGE47_3_STOCK JDK17_BIN
OFFICIAL_FART_JAR SRGUTILS_JAR original. It verifies exact original publisher
install, mapping and tool pins and derives the reviewed released-server-only
boundary, not a joined client SDK. The named compiler pin is
e295fe415d0a3d265d3c8a3dd79b4a3ab751edb89c958654e735beb7d50f43a0.
Use the genuinely generated official target Forge43.5 named SDK with pin
17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b.
Prepare each ordered no-shadow list with close-biome-compiler-artifacts.py
modern|target NAMED_JAR STOCK_INSTALL NEW_TSV. Never mix a raw SRG shadow into
this named compiler boundary.

Independent official native runs verified typed placed-feature and
configured-carver holder roles in exact insertion order, including repeated
carvers, role-specific lookup order, error behavior and registry-aware codec
decode/re-encode. Those native runs did not generate or register a whole
authored biome or authorize runtime packaging.

# Scoped Forge native authority for reviewed migration

This is deployment code, not a project-defined signer. It requires Linux, Python
3.11+, OpenSSL 3 with Ed25519, and a trusted runner for the exact
`forge1201-forge1192 / pre-world-feature-datagen` lane. There is no default
authority. The project can supply a detached receipt, but never choose its issuer,
the runner, the scope verifier, or the allow-list.

1. Install the runner, substantive verifier and all its imports/fixtures from a
   reviewed revision, read-only to the build/test UID. Set a fixed absolute verifier
   role list in your deployment code. Freeze `verifier_id(files)` in the reviewed
   deployment configuration. Do not calculate the approval from whatever happens to
   be installed when issuing. Include the adapter and its managed-cache module.
2. In a deployment-owned 0700 directory, as the signing identity, run
   `umask 077; openssl genpkey -algorithm ED25519 -out signing.pem`. Do not put
   this key into the project, artifact store, fixture, report, certificate, or Git.
   Install `authority_file(key, approved_verifier)` as a 0600 configuration file
   in a physical 0700 directory outside the project. Give the ModPorter process its
   own permitted copy of that **public** config; never copy the private key.
3. Integrate with an operator-owned `OwnerAdmission`. Build and run the proposed
   checked source using an independently enforced sandbox or a separate, unprivileged
   identity. Gradle and the tested JAR can execute arbitrary JVM code; a 0600 file
   is not isolated from another process with the same UID. Keep launcher/verifier
   Python and measurement inputs immutable to that identity. The launcher may
   transfer result bytes back; verification, the binding store, and the signing
   key must not be writable by it. Expected outcomes and launcher command are
   chosen in the deployment, not read from a project-provided policy.
4. Implement deployment callbacks over actual files. Bind the complete original
   reviewed source/workspace fingerprint, the exact checked staged-source fingerprint
   (including runtime binding files and link intent), the ordered dual compiler
   classpath, and runtime. Include `subject_role(subject)` for each measured source.
   Bind each verifier file and all real outer executables in execution order.
   Build the exact staging in an owner sandbox; the stock Forge verifier must
   inspect loader deduplication, exact nested runtime, raw outcome and real outputs.
   A generic zero exit status, supplied hashes, or a JSON assertion are not a lane
   verifier. Call `issue` with fixed callbacks, not a user-selected plugin.
5. Publish the detached receipt only, using an exclusive file create. Pass its
   content hash in the route input's `native-witness` record. The deployment invokes
   ordinary `modporter port` with the explicit `--owner-native-authority /absolute/owner.conf`
   option, independently of project flags. Missing or invalid evidence refuses
   this reviewed route before copying input. Existing routes do not gain trust.

The Java `requireWorkspace` verifies the exact original/staged source, SDK/runtime
and that the authority observed the referenced historical native executable set.
It does **not** attest that newly compiled outer JAR bytes match that set. Check
actual new JAR byte identities with the exact-artifact verifier, or run the newly
built artifacts through the managed Forge lane; reuse accepted evidence only when
the complete measured closure is unchanged.

`python3 -B -m unittest -v test_deployment_native_issuer.py` exercises the protocol
using two ephemeral keys, signer mode, approved verifier and subject binding,
plus one exact cache hit. Its sentinel is not native output. For actual issuance,
review the separate native runner and the controls below.

## Replaying the standalone 5/8 demonstration

No private key, signing output, published mod, or private-project material is
required. The checked fixtures under `fixtures` are ModPorter-authored demo
sources, not special cases in the production rule. See `pinned-compiler-inputs.tsv`
for SHA-256 and **order** (four modern inputs, six target inputs). Use Linux,
JDK 17, the repository-built CLI runtime classpath, Gradle 8.8, ForgeGradle 6.0.54,
the official Forge 47.3.0/43.5.0 stock installations, FART and srgutils. Do not run
the demo readers under Python `-O`. Acquire game/Forge dependencies through
their publishers or your approved cache; their bytes are not included.

- Rebuild the modern compiler projection with
  `python3 -B derive-official-count-surface.py NEW_DIR FORGE47_INSTALL JDK/bin FART SRGUTILS original`.
  For the complete named target, run Gradle 8.8 in `sdk-project` with task
  `captureVerifiedCompileClasspath`; set `FORGE_AUTH_MAVEN` and
  `FULL_FORGE_OFFICIAL_SEED` to your approved Maven caches or build the same
  canonical dependencies via the official repositories. Save the task's raw
  classpath output. The named hash in the TSV is not a stock server-only JAR.
- Rebuild the named and SRG runtime with
  `python3 -B runtime-src/build-feature-runtime.py NEW_DIR JDK FULL_NAMED_SDK FART SRG_TO_OFFICIAL FORGEGRADLE_RAW runtime-src/compile-classpath-sha256.txt`.
  Check SRG SHA-256
  `8da6833d62b01be3dfdc24d96f0dddc1e3d29a683bda7e23fdfea4aada8302d9`.
  The builder expects the official SRG/named map with the SHA declared in the
  script, not a different mapping release. No binary is approved by this doc.
- Copy `fixtures/alpha/original` and `fixtures/beta/original` into a new
  workspace as `sources/alpha` and `sources/beta`. Prepare the manifests via
  `prepare_demo_manifests.py --sources SOURCE_DIR --new-manifest-directory MANIFEST_DIR --modern FOUR_JARS --target SIX_JARS`.
- Generate an ephemeral key in a **separate** owner-only directory, use
  `authority_file` with the approved verifier recorded by the deployment, and
  write a 0600 public `owner.conf` there; then discard that staging-only key.
  For each fixture export to a new path in a physical owned 0700 parent:
  `java -cp MODPORTER_CP com.modporter.rules.backport.Forge1192OwnerFeatureStage PREVIEW_TSV SOURCE RUNTIME_SHA RUNTIME_JAR OWNER_CONF NEW_STAGE`.
  This separate class is not a ModPorter subcommand. It emits a compiler-checked
  `unsigned-build-input` and `UNSIGNED-STAGE.tsv`, not a valid Port or receipt.
  A repeat with unchanged inputs should compare byte-for-byte.
- Copy each unsigned build input into a new builder sandbox. Add the corresponding
  fixture's `Probe.java`, `mods.toml` and `settings.gradle` as test harness
  inputs. Run actual `compileJava jarJar reobfJarJar` in each Gradle project,
  with the pinned official inputs. Use the included Gradle init file for an
  approved offline publisher cache; do not relax TLS or fallback to a different
  classifier. Save both full Gradle stdout files concatenated in alpha/beta
  order as `BUILDS/canonical-real-build.raw`. The demonstration expects
  `BUILDS/alpha/build/libs/alpha-all.jar` and the corresponding beta JAR.
- Create a fresh 0700 observation store under `/tmp` named
  `modporter-managed-forge-*`. Pick a nonexistent signing directory. The common
  arguments, in order, are `SOURCES STAGES BUILDS JDK STOCK43 STORE PREVIEW_TSV SIGNING_DIRECTORY`;
  the preview TSV supplies only the frozen compiler role order. Run
  `python3 -B replay_first_issuance_demo.py measure ARGS` and review/freeze this
  digest before the actual managed run. Run the same script with `native ARGS`
  (or exact previously verified hit), confirming real outcomes. Now create
  the external 0700 signing directory, save the reviewed verifier digest as
  `approved-verifier.sha256` and generate its own ephemeral Ed25519 `key.pem`
  with mode 0600. Run `issue ARGS` against the same immutable inputs. This step
  will **not** run the native launcher; only verified prior evidence can sign.
  Generate no key until after the demo's native execution, and delete it when
  the demo finishes. For untrusted third-party code use separate build/native
  credentials and an independent verifier, not the same test deployment UID.
- Directly verify ordinary CLI admission with
  `python3 -B replay_first_signed_apply.py JAVA MODPORTER_CP SOURCES STAGES MANIFEST_DIR SRG_RUNTIME SIGNING_DIRECTORY NEW_OUTPUT`.
  It requires two analyst-only no-copy refusals and two signed ordinary passes.
  It compares every output byte with the independently checked stage, plus
  exactly one stored signed witness. The separate no-copy script
  `replay_refusal_before_copy.py` exercises ambient/manifest selection and
  missing receipts without any signed fixture or production private material.

### Cache shortcut: exact input discovery without a Gradle log

If the selected named Forge SDK and common publisher Maven/Gradle artifacts
already exist locally, you do not need to reconstruct the 101-entry runtime
compiler classpath from a past workstation log or rebuild the SDK unnecessarily.

1. Run `python3 -B resolve_pinned_inputs.py --bootstrap-runtime --cache-root ABS_PHYSICAL_CACHE_A --cache-root ABS_PHYSICAL_CACHE_B --new-output bootstrap.json`.
   Include the recovered original closure and a cache containing
   `srg_to_official_1.19.2.tsrg` (normally the ForgeGradle
   `caches/forge_gradle/minecraft_user_repo/de/oceanlabs/mcp/mcp_config` tree).
   You may pass several approved physical roots, not the project. The output
   records the actual byte-matching paths and must be considered machine-local,
   not a native build log, trusted receipt, or authority configuration.
2. Pass the bootstrap JSON to the runtime builder in place of a Gradle log:
   `python3 -B runtime-src/build-feature-runtime.py NEW_DIR JDK NAMED_SDK FART SRG_TO_OFFICIAL --resolved-inputs bootstrap.json runtime-src/compile-classpath-sha256.txt`.
   The fixed source release pins and full ordered closure still apply; a name
   or the JSON's own checksum claim alone does not establish artifact identity.
3. Run the resolver again without `--bootstrap-runtime`, adding the new runtime
   output as a cache root and choosing a new JSON. Pass that file to
   `prepare_demo_manifests.py --sources SOURCES --new-manifest-directory MANIFEST_DIR --resolved-inputs ready.json`.
   The route still validates the original 4 and target 6 pinned slots in order.

This short path changes no product or test outcome; do not run stock Forge just
because the same exact pinned SDK bytes were found through a different path.

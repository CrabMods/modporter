# Historical compiler graphs: Forge 1.18.2 to 1.19.2

The Forge 40.0.36 source API does **not** contain
`ResourceLocation.fromNamespaceAndPath(String, String)`. The later
40.3.0 API contains it. Compiling an original project only on 40.3.0
can silently accept source that never compiled on its original release.

## Activation

Use the ordinary experimental Analyze or Port route. Select **one** of
[named resource contracts](forge1192-named-resource-contracts.md) and
[named JEI category members](forge1192-named-jei-category-members.md)
with the existing four tab-separated fields: the 40.3.0 manifest
digest and absolute path, then the 43.5.0 manifest digest and path.
Also set `modporter.forge1182.originalNamedEvidence` as two tab-separated
fields: the SHA-256 of a separate 40.0.36 manifest and its absolute path.
The supplement is not a fallback or a replacement for either other side.
Do not append the earlier API to another compiler's classpath.

The original manifest uses the same line format and integrity checks.
Its initial 79 files must be the resolved ForgeGradle 5.1.77
official 1.18.2 compile graph for Forge 40.0.36, MCP
1.18.2-20220228.144236. The stock assembly used the userdev/installer
securejarhandler 1.0.3 within ModLauncher's 1.0.+ constraint and ASM
9.2. Its named SDK SHA-256 is `a70cf894186ece0f106af81339ff93bc53250e92ce03a5eadb32744e70adde34`.
The SHA-256 of the LF-terminated ordered stock digest sequence is
`f84e478df29c63ba26abd2df88dbaa8b61921749f15d9b96ef16e2f36c22712b`. Optional CraftTweaker and JEI roles must match
the original releases used with 40.3.0, in that order, and agree with
the corresponding target vendor roles. No dependency is inferred from
the project name, source package or file location. For tests, use
`modporter.test.originalNamedManifest` with the stock manifest only.

If the lifecycle and/or interaction profile is selected, its evidence
must equal the existing four fields. Read and satisfy
[stock data lifecycle](forge1192-native-data-lifecycle.md) and
[stock interaction](forge1192-native-interaction-hook.md) restrictions
before selecting either. In particular, source alone does not prove the
operator's stock publication boundary or authorize external controllers.

## What the checks establish

* Freeze the complete Java source graph. Independently bind the same
  untouched input on 40.0.36 and 40.3.0. Compare all selected plans,
  including typed owners, callbacks, claims, source text, ordered
  arguments and edit coordinates. Sound names have to agree on all
  three pinned SDKs.
* Recompile any isolated JEI member bridge on **both** source SDKs.
  Rebind the key, sound and JEI member image on 40.3.0 without importing
  target-only lifecycle edits. A factory call added at this step is not
  advertised as a valid 40.0.36 call.
* For selected publisher or JEI edits, independently inspect the full
  43.5.0 preimage and merged proposal. Check member and publisher
  bindings together. No new target errors are allowed. Selected callback
  and provider units must be error-free. Existing unrelated diagnostics
  can remain for a legacy layout; they are reported, not hidden.
* Recheck manifests and source before committing all selected changes
  together. A refused profile blocks the later writers. Otherwise the
  ordinary pipeline still applies independent rules and reports their
  own edits or holds. Without the supplement, existing selections and
  defaults keep their previous behavior.

No runtime vendor API, script registration, client rendering or
whole-project build is certified by a historical compiler match. This
scope neither rewrites unproved legacy GUI layouts nor removes old
callback bodies, providers, resources or script entry points.


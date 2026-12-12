# Direct entity properties ABI 0.2.0 (Forge 2859)

This is the opt-in, direct-state replacement for the historical early
0.1.0 runtime. It is a separate ABI, not a drop-in patch to an existing
binary. Do not install both. It is independent of the ordinary ContainedDeps
event runtime.

## Build offline

Use the original named server export, dedicated server JAR, ASM Debug All
5.2, LaunchWrapper 1.12 and Java 8u514. The script verifies input and
output hashes and will not replace an existing directory.

```sh
python3 build-local.py --java8 "$JAVA8_HOME" \
  --named "$SERVER_NAMED" --minecraft "$MINECRAFT_1122_SERVER" \
  --asm "$ASM_DEBUG_ALL_52" --launchwrapper "$LAUNCHWRAPPER_112" \
  --out "$NEW_DIR" --with-local-compile-overlay
```

Install the resulting **early runtime** JAR directly in the 2859
`mods/` directory once. The shared loader hook must run before Entity
is defined; a nested JAR is not an equivalent installation. Forge warns
that this combined coremod and ordinary mod manifest is not recommended.
The explicit loader dependency is pinned to 0.2.0. A second transformer
that changes the audited Entity bytes before this one is unsupported.

The optional **named compiler view** contains local third-party Entity
bytecode. Use it first on the compile classpath, followed by the runtime
and genuine target SDK. Do not distribute it, put it on the runtime
classpath, or copy it into a mod JAR. No Minecraft classes are in the
runtime.

## Select the ordinary route

Use the ordinary `analyze` and `port` commands with
`--from forge@1.8.9 --to forge@1.12.2 --experimental`. Supply this UTF-8
five-line file to `--route-rule-inputs`, substituting canonical absolute
paths. For JUnit, set `MODPORTER_FORGE189_DIRECT_IEEP_INPUTS` to that
same file.

```text
forge1122-ieep-direct-instance-v2
/absolute/path/to/forgeBin-2318-stable22.jar
/absolute/path/to/modporter-ieep-early-runtime-0.2.0.jar
/absolute/path/to/compile-only-local/named-compile-overlay.jar
/absolute/path/to/forge2859-SERVER-named.jar
```

The rule stages and re-attributes the complete Java unit, rechecks the
source and authority before its atomic replacement, and reports each
accepted instance operation. It does not install a runtime, copy the
overlay, overwrite a build or perform unrelated lexical rewrites. Earlier
selectors do not accept these runtime and overlay pins.

This scope is deliberately closed: one complete source unit, one genuine
Forge mod entry point, private final direct Entity subclasses and private
final in-unit callback declarations. Registration and lookup are compiler
bound and require closed keys. Public extension points, external receiver
hierarchies and overrides need their own dispatch proof. This rule does
not convert DataWatcher, networking or persistent identity.

## What the class transformer does

Entity allocates a private, final, transient, synthetic HashMap immediately
after native captured-drops setup and **before** entity initialization.
Its own bytecode loads that field in the registration/lookup methods and
at three lifecycle anchors. No public accessor exposes the table. No member
is resolved by name at runtime. The runtime uses the original string suffix
rule and HashMap order. The constructor invokes callbacks after the Forge
constructing event but before capability collection. Save and read share
the actual root tag and occur before the corresponding capability code.
Save/read callback failures are reported and isolated per entry, while
initialization failures propagate.

The standard loader accepts only this exact SRG preimage SHA-256:
`3a7d3427056d1653c659867b271e4ffe1e19ee0e1a0c38cecd49ac2fbeeb5ffc`.
The offline compiler tool calls the same patch code with a separately
pinned named preimage and verifies the five reads, sole constructor write,
changed bytes, duplicate application, wrong namespace and unrelated class.

The [read-only lifecycle verifier](proof/README.md) checks existing
observations. The verified scope stops before running a full game server,
a persistent world or a client.

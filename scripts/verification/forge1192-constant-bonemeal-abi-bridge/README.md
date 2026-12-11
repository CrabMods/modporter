# Reviewed constant bonemeal callback on Forge 1.19.2

The explicit ModPorter profile
`PUBLISHER_1201_TO_FORGE_435_CONSTANT_BONEMEAL_ABI` handles a reviewed
authored class that directly implements the native bonemeal interface.
The old native `isValidBonemealTarget` callback takes a `BlockGetter`;
the original takes its subtype `LevelReader`. The stock bone meal item
passes a real `Level` on both versions and does not change the other three
arguments or follow-on success/growth calls. This rule does not rewrite
those gameplay callbacks.

This narrowly recognizes a public native override whose entire body
returns a Boolean literal. It retains the original public *Java source*
signature and body, removes only the source-retained Override marker
from that overload, and adds the exact old interface override. For a
LevelReader or null, the added method virtually delegates to the
retained overload with each original argument. An old interface-only
BlockGetter takes the same literal result for the reviewed declaration,
without inventing a reader or querying the world. No meaning is inferred
for unreviewed external subclasses called with a pure BlockGetter
outside the modern callback's argument domain. The rule refuses other
bodies, existing conflicting overloads, nonnative author interfaces,
different compiler pins and stale staged Java. It is not a new default.

This does **not** promise precompiled cross-version binary compatibility.
After actual production-like remapping the original descriptor is
`m_7370_(LevelReader,...)`. The target's native old bridge is
`m_7370_(BlockGetter,...)`; the retained public LevelReader overload
and its same-project overrides stay named. Rebuild dependent source
projects for the target, rather than copying old mod binaries.

Use the existing deterministic compiler-close generator with
`constant-bonemeal` to obtain `closed-bonemeal-attribution.tsv`. This is
the verified 350-declaration Forge 47.3 original named closure
`6477ca745166736cb70d6782636bdb937fec8d8d912b850fc4bb620a44c30e0a`.
The target remains the full canonical named Forge 43.5 SDK
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.
Use the reviewed native SDK base/role classpath process; do not put raw
SRG game JARs on the closed attribution classpath.

`verify-constant-bonemeal-ordinary.py JAVA CLI_CP MODERN_TSV TARGET_TSV
FRESH_OUTPUT` exercises three ordinary Port positives, default/dry
parity and five pre-copy refusals. No vendor code or binaries are
included in these fixtures.

`replay-stock-bonemeal-descriptors.py JDK17_BIN FORGE47_3_INSTALL
FORGE43_5_INSTALL FRESH_OUTPUT` checks both genuine bootstrapped stock
interfaces and verifies the exact shared/legacy-only observations.
`replay-emitted-bonemeal-bridge.py ROLE JAVA_BIN FORGE_INSTALL
VERIFIED_TSV FART SRG_TO_OFFICIAL_MAP ORDINARY_REPLAY_DIR FRESH_OUT
constant-false class-child` independently compiles the actual original
and ordinary-produced Java, remaps it using Forge tooling, and executes
the real native interfaces. These are pure Java SDK/dispatch checks
with no world, client, or full author-mod gameplay claims.

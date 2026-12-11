# Reviewed native ArmorStand arms access

The explicit Forge backport profile
`PUBLISHER_1201_TO_FORGE_435_ARMOR_STAND_ARMS_ACCESS` uses the existing
reviewed AT transport. For the exact same SRG method `m_31675_(Z)V`,
stock Forge 47.3.0 exposes a public native setter, and stock Forge
43.5.0 contains the same native setter with private access. Both
versions' own NBT read path invokes that method virtually. The two
native bodies have identical instructions and symbolic operands after
normalization of constant pool indices.

This opt-in appends exactly one public setter declaration to the
existing module-owned ForgeGradle access-transformer resource. It
requires the reviewed static Gradle configuration and an independently
staged target with exactly the new AT line and all authored Java left
byte-for-byte unchanged. Both SDKs must resolve the explicit local
instance call with a literal Boolean to the exact native member. The
gate rejects a source shadow, method reference, dynamic flag, existing
owner access directive, bad SDK, drift, or missing ForgeGradle owner.
It does not implement a new setter, freeze virtual dispatch, alter
existing public authored APIs, inject a runtime, or migrate glove,
equipment, rendering, or network functionality.

Use the two independently reproducible compiler projections from
`derive-armor-arms-at-closure.py` with the same exact named base manifests
and native mapping/AT tools used by the reviewed Boolean gamerule access
rule. They include the Forge capability superinterfaces needed by
javac; their SHA-256 values are
`5c5eb59d18d4528518ff68713cad52164a8d650312b1ed9ff1e86695ff328e5c`
for Forge 47.3 and
`72003ce5c62b6f55cf5a41a86fd03b5354cdde2e6de2622bb90c53ddcfa7fce7`
for Forge 43.5 with the exact AT. These are bounded named compile roles,
not replacement SDKs.

Run `verify-armor-arms-access-ordinary.py JAVA CLI_CP ORIGINAL_AT_TSV
TARGET_AT_TSV FRESH_OUTPUT` for both ordinary source variants and
negative controls. An independent genuine untransformed Forge 43.5
compiler rejects both calls with private-access errors.

For a fresh dedicated-server regression use
`replay-native-armor-arms-access.py ROLE ORDINARY_PROJECT STOCK_INSTALL
DERIVED_NATIVE_CLOSURE JDK17_BIN FART_JAR SRG_TO_OFFICIAL_MAP FRESH_OUT run`.
On the target, it packages the actual ordinary-produced Java and AT,
not a hand-edited candidate. On the original use its unchanged source
workspace. Both real servers reached ready, preserved the exact synced
bit transitions, saved, and exited normally. The native NBT path
preserved unrelated flags and round-tripped the arms value; a real
ArmorStand subclass received the same override calls from NBT and from
the unchanged consumer. The target was clean. The original showed one
unrelated background Yggdrasil key-fetch error, so it was not strict
despite matching all scoped assertions. The runner seals the local raw
log, world inventory and level.dat before cleaning its completed
scratch world; it neither suppresses the error nor verifies GUI,
equipment mods, client packets, full gameplay, or third-party runtime
patches.

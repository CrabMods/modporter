# Legacy biome tokens, stock identities and phase snapshots 1.0.0

This side-neutral library is an opt-in data bridge for a closed dictionary consumer.
It does not install a global dictionary, replace Forge, reconfigure terrain or infer
membership from target registry names.

* Type.valueOf in 2318 is exact, case-sensitive and closed (including DESERT and
  FROZEN). Type.getType in 2859 can create a new type on a miss; the bridge never
  calls it. Canonical, identity-equal tokens are for private set membership only.
  They are not target Types and cannot implement general Enum APIs.
* A 2859 biome is resolved through the live Forge registry by id, object identity
  and stock key. The matching old name comes from the captured 2318 stock facts;
  the physical server strips the named getter. Id 127 and unknown or substituted
  identities are outside this contract. The operator must exclude substitutions
  under unchanged keys. No target list-index assumption or localization is used.
* Membership returns a fresh array in the recorded enum ordinal order. A '?' means
  that the source biome was not registered at the observation. A 2318 query there
  could mutate the dictionary. Such a query is unsupported, not an empty result.
  Do not install the profile for early, unregistered or dynamically changing
  reads. There is no support for mod-added biome ids or dictionary enum constants.

## Inputs

Compile capture/LegacyBiomeIndex.java against authentic ForgeBin 2318 stable-22
with Java 8. Capture the actual source dictionary at PREINITIALIZATION,
INITIALIZATION, POSTINITIALIZATION and AVAILABLE, in that order. Observations
must describe **every** corresponding source read, including ordering relative
to other mods, and the last must remain true after world loading. Hashes detect
file changes; they do not establish who collected the files or when. A package
with custom tags still needs all 61 matching stock identities and fixed names.
Do not infer the source tables by launching the target.

The ASCII format is an LF-terminated header (types then TAB-delimited labels)
and ascending rows of id TAB old name TAB ordered label(s), or a single '?'.
The module reconstructs and checks the two unmodified stock digests. Other
digests must be deployed separately as <sha256>.tsv in a canonical absolute
directory selected by -Dmodporter.forge1122.biomeSnapshots. Each installed
consumer carries the ordered four SHA-256 values, not a pathname.

## Build

    python3 build-local.py --java-home "$JAVA8_HOME" --named "$TARGET_SERVER_NAMED" \
       --minecraft "$MOJANG_SERVER" --output modporter-biome-tags-1.0.0.jar

Temurin 8u514-b01, the pinned 2859 named server and the original Minecraft
server are required. The JAR contains five Java 8 classes plus a manifest,
no game classes, probes, custom loader or reflective lookup. Compile with it
and deploy one copy on each physical side. The SHA-256 is
867ac79dbc34c3f5dc3f4445144a48fddb9dd74267262e14dd8407ebb44d9ee1.

## Independent dedicated loader replay

Use fresh offline run directories, with the original loader dependencies,
the respective Forge SERVER bootstrap, and disableVersionCheck=true. As in
the registry proof, compile the controller in proof/Controller.java.in
as check.owner.Controller in a fixture mod JAR. Put check.entry.LoaderEntry
and the bootstrap delegate on the launcher classpath, not in that JAR.
Run to FML AVAILABLE only. For each of stock and extra, use:

    python3 proof/render.py original "$variant" > LoaderEntry.java
    python3 proof/render.py direct "$variant" > LoaderEntry.java
    python3 proof/render.py matched "$variant" --old "$old" > LoaderEntry.java
    python3 proof/render.py verify "$variant" --old "$old" --direct "$direct" --target "$target"

Compile and launch each generated entry **before** rendering the next one.
Include the capture class only on the original side. Use javac -proc:none
-Xlint:all -Werror -encoding UTF-8. For both physical 2859 probes map exactly
Bootstrap.register, Biome.getBiomeForId and Biome.getIdForBiome to their
respective SRGs func_151354_b, func_185357_a, func_185362_a. Only the matched
run installs this module. For stock, omit the external data directory. For
extra, add HOT and SANDY after observing preInit (the probe does this), supply
the extra original init/postInit observations under their hashes, and include
an intentionally invalid file named by 64 nines containing the stock AVAILABLE
table. Reject runs without BIOME_STAGES:4 or without exactly 58 BIOME_HELD
observations on the matched side.

Both variants compare 1,832 observations each (US and Turkish locale,
all registered native identities, fresh arrays, canonical tokens, case,
unrecognized names and null behavior), and 58 separate holds per variant
(21 unregistered mutations at each early phase, unknown target-only id,
incorrect ABI, malformed pin, missing data or hash mismatch). At AVAILABLE
33 of the 61 stock memberships differ if queried on the target directly.
This is neither a client test nor a complete gameplay or world acceptance.

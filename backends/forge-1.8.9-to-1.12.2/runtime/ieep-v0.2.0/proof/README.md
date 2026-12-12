# Lifecycle differential

The two probes exercise the **same complete test consumer** on Forge 2318
and its ordinary ModPorter output on 2859. This is not authored gameplay
code, a general reobfuscator or a detached copy of the platform API.

* `original/src/main/java/sample/Consumer.java` is a complete Java unit.
  Its two entity instances own independent state. It probes duplicate
  keys, the original root compound, order relative to the subclass,
  callback exceptions, initialization and null receiver behavior.
* `old/LoaderEntry.java` and `target/LoaderEntry.java` construct the real
  native World base with the stock surface provider and server-side flag.
  The only abstract methods throw on use: no chunk provider, render
  distance or chunk lookup is simulated. This intentionally does not
  create a playable world, real save file or remote connection.
* `Delegate.java` forwards options and class-loader injection to the
  stock FMLServerTweaker. The launch target is a test entry point instead
  of MinecraftServer. The production runtime must be found and processed
  by the real loader from `mods/`; no registration by the probe.
* `MapConsumer.java` is a fixture-only test tool. Its ten public mappings
  are extracted from the official MCP input archives by `mappings.py`,
  not inferred or copied from a different version. No SDK bytecode is
  remapped into the fixture. No tool classes go into the mod.

## Replay with already provisioned dependencies

Use fresh directories, JDK 8u514 and the ordinary Port command given
in the parent README. Compile the original consumer from `original`
against the authenticated old named SDK and its dependencies. Compile the
ordinary port's whole consumer against the named compiler overlay,
runtime, named target, official server and LaunchWrapper. Compile the
matching LoaderEntry and Delegate on each side alongside those outputs,
with `javac -proc:none -Xlint:all -Werror -d ...`. For the target only:

```sh
python3 mappings.py "$MCP_CONFIG_20200226_224830" "$SNAPSHOT_20171003" "$MAP"
javac -proc:none -Xlint:all -Werror -cp "$ASM52" -d "$TOOLS" MapConsumer.java
java -cp "$TOOLS:$ASM52" MapConsumer "$MAP" "$PRODUCTION_CLASSES" \
  "$NEW_CLASSES"/sample/*.class "$NEW_CLASSES"/check/entry/*.class \
  "$NEW_CLASSES"/check/boot/*.class
```

Use `net.minecraft.launchwrapper.Launch --gameDir "$PWD" --assetsDir
"$PWD/assets" --tweakClass check.boot.Delegate` in an isolated empty
directory per side, capturing stdout and stderr together. Use headless
mode, disable the version check and supply no server/world options.
The original classpath is the old compiled consumer and harness, named
ForgeBin 2318, JLine 2.13 and the old native classpath. Add the genuine
stable-22 ForgeGradle JVM arguments
`-Dnet.minecraftforge.gradle.GradleStart.srg.srg-mcp=/path/to/srg-mcp.srg`
and `-Dlog4j.configurationFile=log4j2.xml`. The unsigned named development
artifact reports absent binary patches/signature data; do not represent
this as the original production launcher.

The target classpath contains only mapped consumer/harness classes,
the unmodified 2859 universal, its official Java loader classpath and
the original 1.12.2 dedicated server. **No named SDK, compiler view or
direct-ABI JAR on that classpath**. Install the pinned 0.2.0 runtime
itself once in `mods/`. The corresponding runs must each exit 0.

## Reading a completed pair (does not rerun either JVM)

```sh
python3 verify_observations.py original.raw production.raw
```

The reader checks the exact SRG preimage and transformed digest,
constructor/registration, duplicate-key and intentional exception evidence,
all 260 indexed cycles, and the 263 normalized observations byte for byte.
Log times, framework package prefixes and stack locations are not compared.
It is an observation reader, not a signature, an input-fingerprint cache,
or a substitute for runner receipts. Do not reuse results across changed
consumer, classpath, loader, arguments, fixture or runtime bytes.

# Forge 1.12.2 signed stack count, shared runtime 2.3.0

A read of the old public signed int slot is not an empty-stack test. In 2859,
`ItemStack.getCount()` returns zero when the cached empty bit is set. The
compatible operation is
`LegacyStackCount.read("forge1122-native-stack-count/2", receiver)`. It
performs one direct GETFIELD on the evaluated receiver. Null throws. This
does not make the target EMPTY singleton a substitute for a null reference.

The 2.3.0 artifact retains the ten non-container classes from 2.2.0
byte-for-byte and adds one helper. It retains the thirteen access declarations
and appends one for `ItemStack.field_77994_a`. This widens visibility of a
**mutable** field globally, including for other mods. The helper does not
write it. Do not generate assignments, setCount, increment, decrement, or
compound updates from this evidence. The pre-initialization check resolves
the field without modifying an item. A token mismatch fails separately.
No game class, compiler projection, ASM library, or field discovery code
is packaged. Install one exact version only, never a mixture of releases.

## Offline build

Use Temurin 8u514-b01, the 2318 stable_22 named development SDK, and the
2859 server named SDK (MCP snapshot 20171003). Provide the preceding 2.2.0
artifact built by its own checked-in recipe. Use the original MCP config
1.12.2-20200226.224830 and mcp_snapshot-20171003-1.12 archives. No downloads
are made. The builder requires physical paths and verifies the input hashes,
the official Forge access transformation, field owner, type, visibility and
instruction shapes, and final artifact digest.

    python3 build.py --java-home "$JAVA8_HOME" --old "$OLD_2318_NAMED" \
      --sdk "$SERVER_2859_NAMED" --asm "$ASM52" --guava "$GUAVA21" \
      --launchwrapper "$LAUNCHWRAPPER" --log4j "$LOG4J_API" \
      --tsrg "$MCP_CONFIG" --mcp "$MCP_SNAPSHOT" --base "$RUNTIME_220" \
      --output forge1122-legacy-runtime-2.3.0.jar

SHA-256: faaf4c0e2cb6778c0fac828f992bd276dc1f1af9a71ff1fc4894c56ae347f58e

Consumers compile against the original named SDK and this artifact. Neither
this artifact nor the game requires a modified game JAR on disk.

## Reproducing the native observations

Only use a fresh isolated folder with already provisioned offline inputs.
Do not relaunch when a matching managed receipt already exists: recheck
its input, output, JVM and runtime hashes and use the reader below.
No world is started. These are physical loader observations; in particular
the CLIENT observation is **not** a graphical session or a complete client
mod lifecycle.

From this directory set `RUN` to a new absolute directory name with no
spaces. Set `OLD_CP` to the original Forge 2318 development launch classpath
including its jline 2.13. Set `SERVER_CP` and `CLIENT_CP` to the installed
2859 LaunchWrapper classpaths: Forge universal, its loader libraries and
the respective official game JAR (and client libraries for CLIENT), no named
SDK. Set `CLIENT_COMPILE` to the named 2859 client SDK plus log4j-api 2.8.1,
netty-all 4.1.9.Final, lwjgl 2.9.4-nightly-20150209 and guava 21.0 in that
order. The named SDK and official game are different files. All path
variables below are absolute. Use Bash, with pipefail and errexit enabled.

    J="$JAVA8_HOME/bin"
    NAME=forge1122-legacy-runtime-2.3.0.jar
    RUNTIME="$PWD/$NAME"
    python3 proof/render.py --runtime "$RUNTIME" --output "$RUN"
    python3 proof/mappings.py --mcp "$MCP_SNAPSHOT" --tsrg "$MCP_CONFIG" \
      --output "$RUN/official.srg"
    mkdir "$RUN/map-tools"
    "$J/javac" -proc:none -cp "$ASM52" -d "$RUN/map-tools" ../v2.2.0/proof/MapStack.java
    compile() {
      local label=$1 cp=$2
      mkdir "$RUN/$label-classes"
      "$J/javac" -proc:none -encoding UTF-8 -Xlint:all -Werror -cp "$cp" \
        -d "$RUN/$label-classes" "$RUN/$label"/{Delegate,LoaderEntry,Probe}.java
      if [ "$label" != old ]; then
        mkdir "$RUN/$label-srg"
        "$J/java" -cp "$RUN/map-tools:$ASM52" MapStack "$RUN/official.srg" \
          "$RUN/$label-srg" "$RUN/$label-classes"/check/{boot,entry}/*.class
      fi
    }
    compile old "$OLD_CP"
    compile server "$RUNTIME:$SERVER_2859_NAMED:$MOJANG_SERVER:$LAUNCHWRAPPER"
    compile client "$RUNTIME:$CLIENT_COMPILE:$LAUNCHWRAPPER"

The real client tweaker selects the physical side and the real FML loader
discovers the AT under mods. The headless probe runs *before* the normal
client mod loader would attach its mods. Therefore add that exact same
physical JAR to this probe's client classpath. AT discovery alone, with no
client mod attachment, produced NoClassDefFoundError, not a count result.
The server uses normal mod discovery only and must reach AVAILABLE.
Set `OLD_SRG_MCP` to 2318's srg-mcp.srg. Each target home must have the
installed Forge maven-artifact 3.5.3 in its normal layout; `LIBRARIES`
below is the original, read-only libraries directory.

    launch() {
      local role=$1 cp=$2 expected=$3 h="$RUN/$1-home" rc=0
      shift 3
      mkdir "$h"
      if [ "$role" != old ]; then
        local jar="$RUNTIME"
        if [ "$expected" = 1 ]; then jar="$RUN/without-count-at/$NAME"; fi
        mkdir "$h/mods" "$h/config"
        cp "$jar" "$h/mods/$NAME"
        printf 'general {\n    B:disableVersionCheck=true\n}\n' > "$h/config/forge.cfg"
        local maven=org/apache/maven/maven-artifact/3.5.3
        mkdir -p "$h/libraries/$maven"
        cp "$LIBRARIES/$maven/maven-artifact-3.5.3.jar" "$h/libraries/$maven/"
        case "$role" in
          client*) cp="$RUN/client-srg:$h/mods/$NAME:$cp" ;;
          server*) cp="$RUN/server-srg:$cp" ;;
        esac
      fi
      (cd "$h" && "$J/java" -Xmx480m -XX:+UseSerialGC -XX:ActiveProcessorCount=2 \
        -Djava.awt.headless=true -Dlog4j2.formatMsgNoLookups=true \
        -Dforge.disableVersionCheck=true "$@" -cp "$cp" net.minecraft.launchwrapper.Launch \
        --gameDir "$h" --assetsDir "$h/assets" --tweakClass check.boot.Delegate) \
        > "$h/launch.raw" 2>&1 || rc=$?
      test "$rc" = "$expected"
    }
    launch old "$RUN/old-classes:$OLD_CP" 0 \
      "-Dnet.minecraftforge.gradle.GradleStart.srg.srg-mcp=$OLD_SRG_MCP"
    launch server "$SERVER_CP" 0
    launch client "$CLIENT_CP" 0
    launch server-missing "$SERVER_CP" 1
    launch client-missing "$CLIENT_CP" 1

The freshly generated missing-AT control is for isolated tests only. Its
only changed payload is the removal of the new access declaration. The
real 2859 server and physical CLIENT probes must both report
IllegalAccessError at the specific field linkage check, before any result.
A generic crash, missing class or wrong token does not satisfy this check.

    python3 proof/verify.py --old "$RUN/old-home" --server "$RUN/server-home" \
      --client "$RUN/client-home" --server-missing "$RUN/server-missing-home" \
      --client-missing "$RUN/client-missing-home"

The independent oracle checks 192 signed counts per side, both int extrema,
null and the wrong-token control. Direct getCount differed on 70 of 192
rows: 48 negative counts and 22 positive counts with damage 65536.
The split control also matters: splitting 3 from 8 with animation 17
yielded counts 5 and 3 on both versions but animation 0 on the returned
old stack and 17 on the new one. This read-only contract does not justify
migrating splitStack, writes, inventory ownership, or a whole mod.

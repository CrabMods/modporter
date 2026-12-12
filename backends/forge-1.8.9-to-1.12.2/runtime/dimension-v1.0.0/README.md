# Forge 2859: preserve the 2318 WorldProvider virtual slot

This optional component is for **installed Forge 1.12.2-14.23.5.2859**, not a
general adapter for Minecraft versions or a replacement WorldProvider.
The old `WorldProvider.getDimensionId()I` and the target
`WorldProvider.getDimension()I` are distinct virtual slots. An extension can
override either, both or neither. Reading a raw ID on every caller, or changing
the old call to the latter accessor, silently changes virtual dispatch.

## Build and install

Build with Temurin 8u514-b01, the old 2318 stable-22 SDK, the named 2859
server export, Mojang's 1.12.2 server, ASM debug-all 5.2 and LaunchWrapper
1.12. The builder pins their exact bytes and checks both native implementations.

    python3 build-local.py --java-home "$JAVA8_HOME" --old "$OLD_NAMED" \
      --named "$TARGET_SERVER_NAMED" --minecraft "$MOJANG_SERVER" \
      --asm "$ASM52" --launchwrapper "$LAUNCHWRAPPER" \
      --output modporter-provider-slot-1.0.0.jar

Expected SHA-256: `ffd7e4f8a1691655bd2208e0d36d4168a485ae3c8a2cfa72ce2fbb769766c222`.

Install one exact copy as a **standalone early mod** on each side. Also add
it to the migrated source's compile classpath. Do not embed it in a late
dependency, install it twice, or ship the internal temporary compiler view.
The output is a normal early Forge plugin with an FML mod anchor. No author
class, SDK class, test fixture or ASM dependency is included. It is not safe
to use if a different transformer changes the class contract. Deobfuscated
development execution is not an admitted path.

The plugin checks the exact post-remap provider class for each physical side.
It widens only the target provider's private `dimensionId:I` to the old
protected access, and adds the old public instance method. The implementation
is `ALOAD 0; GETFIELD dimensionId:I; IRETURN`, matching the original.
These are **global** changes to the game class within that loader. Subclasses,
constructors, getters, setters and the target's existing virtual slots are
otherwise left alone. Removing the two changes must recover the normalized
input byte-for-byte. Unknown or already-modified preimages are rejected.
The helper dispatches `INVOKEVIRTUAL WorldProvider.getDimensionId()I` directly.
It uses no reflective or dynamic lookup. A missing slot is a linkage error,
not permission to call the other method. Original Forge loader mechanics
remain Forge's responsibility.

## Source route

Use normal experimental `analyze` and `port` from `forge@1.8.9` to
`forge@1.12.2` with `--route-rule-inputs FILE`. The external UTF-8 file has
exactly fourteen lines in the following order. Replace the bracketed entries
with absolute canonical paths to the approved artifacts:

    forge1122-typed-incremental-provider-slot-v1
    [ForgeBin 2318 stable 22]
    [Forge 2859 installed CLIENT named export]
    forge189-1122-linux-client-compile-support-v1
    [log4j-api-2.0-beta9.jar]
    [netty-all-4.0.23.Final.jar]
    [lwjgl-2.9.4-nightly-20150209.jar]
    [log4j-api-2.8.1.jar]
    [netty-all-4.1.9.Final.jar]
    [lwjgl-2.9.4-nightly-20150209.jar]
    [guava-17.0.jar]
    [guava-21.0.jar]
    forge1122-provider-slot-runtime/1
    [modporter-provider-slot-1.0.0.jar]

This extends the explicit typed stock/coordinate/biome-name route. It does
not enable the separate door, event or inventory profiles. For the old call,
the attributed receiver must be exactly a native provider or the native
`World.provider` field, selected through a method local, formal parameter,
or an enclosing private instance field. The read preserves the expression
once. It does not rename coincidental author methods. The reattributed
target must bind the exact helper, token, receiver and return type. Source
provider declarations, evaluated receiver chains, method references, lambdas,
casts, comments inside selector boundaries and competing helpers are outside
this route. A successful source pass installs nothing and does not imply
that the rest of the project compiles.

## Evidence and scope

`proof/Ext.java` contains an independent old-only extension. Build it once
against the 2318 SDK, preserving its class bytes on target. It exercises a
stock provider, an old override and its child, a shadow of the new method
and a throwing override. `proof/LoaderEntry.java.in` is the common matrix
template. Supply the selected side and the generated call under test, with
the old call as control on 2318 and the new accessor as control on 2859.
Use the standard launch tweaker for that physical side and a test entry,
never a stand-in WorldProvider. The entry writes `provider.obs`.
Read the three captures without rerunning a loader:

    python3 proof/verify.py --old old/provider.obs \
      --server server/provider.obs --client client/provider.obs

For the ordinary CLI-generated direct call, all 10,281 rows agree with the
independent oracle on both physical sides. The renamed accessor disagrees
on 8,224 rows, counting values, throws and dispatch counters. Old and target
server tests additionally exercised four paths through real World base
instances with chunk access forbidden. The installed server reached FML
AVAILABLE through automatic discovery of the standalone plugin. The client
probe checked physical-side class loading and virtual dispatch, not graphics
or full client startup. These are isolated checks, not game, world generation,
save, full Gradle, or whole-mod acceptance.

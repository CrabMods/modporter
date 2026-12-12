# Deferred Forge sound-event registration

Select the experimental `forge-native-java-deferred-sound-events-v1` profile with
`--route-rule-inputs` on the ordinary Forge 1.16.5 to 1.18.2 route. No default
rule changes. Use an isolated registrar source set, not a complete application.

## Inputs

The marker is UTF-8, LF-delimited, one field per line:

1. The profile ID above.
2. The same eighteen archive paths, in the same order, as the state-package
   profile: `Forge1165ConfigSlotIndex.archives`, then
   `Forge1165PlayerStateBindings.archiveSuffix`, then `Forge1165StatePackage.jars`.
   These identify patched physical 36.2.31 client/server inputs, the named
   40.3.0 target, and their respective support libraries. The backend checks
   the SHA-256 of each file. Do not substitute a joined or stock SDK.
3. The original mod class's fully qualified binary name.
4. Its absolute class-file path outside the project, ending in the matching
   package path and class name. Supply the Java 8 binary from the original
   build. The compiler receives that one class on the legacy side only.
5. Its lowercase SHA-256. This pins the caller's chosen input, not its origin.
6. The expected namespace: 2–64 ASCII lowercase letters, digits or underscores,
   starting with a letter.

That is 23 lines in total. Use a full JDK 17. Supplying an independent named
SDK at the same time is not supported.

## Contract

Place one public top-level registrar per file under `src/main/java`. Each
declares a private static final deferred register for the stock sound registry,
public static final handles, and one public static no-argument method connecting
that register to the mod event bus. No explicit constructors, static blocks,
auxiliary methods, wildcard/static imports or additional producers are accepted.
Resource assets, metadata and callers do not belong in this Java-only input.

The old code must pass the same original owner's public static final String
constant to the register factory and to every resource location in that unit.
The value must be a compile-time constant equal to both the supplied namespace
and the owner's `@Mod` value. Only the three type imports for the sound event,
resource location and registry object are moved. The owner import is removed
and the already constant namespace is emitted as its string literal. No class
initialization, runtime adapter or reflective lookup is introduced.

Each handle must use the original register directly with a unique constant
path and a zero-argument expression lambda constructing a fresh sound event
from that namespace and the identical path. Key uniqueness covers all supplied
units. Calls, field order and identifier spelling stay intact. The original
bindings must agree on both physical sides and the transformed graph must
bind on the target before publication. A target-only replay checks target
structure and namespace, not historical authorship. Mixed generations, changed
inputs and unrelated units block publication. A detected producer edit during
installation rolls back owned postimages without overwriting the external edit.

This scope does not prove the caller attaches each method exactly once.
Rebuild and verify the actual entry point, callers, event inventory and assets
separately. Registry identity and key order alone do not prove sound playback,
missing-file resolution, client audio or complete mod compatibility.

# Reviewed native DOWN standing/wall item (Forge 1.20.1 to 1.19.2)

Forge 1.20.1's four-argument standing/wall item constructor stores an
attachment direction. Forge 1.19.2's three-argument constructor hard-codes
the placement decisions for the modern native `Direction.DOWN`: ignore UP
when choosing a support, use the standing placement state for DOWN, and use
the wall placement state for the other faces. The native survivor and
obstruction checks remain in that order. It still uses the native target
item and its block registration methods.

This review scope changes only fresh construction of the exact native item
with the exact native enum field `Direction.DOWN`. Both compiler passes
prove the constructor and enum owner. The existing arguments are evaluated
in order with the original final enum read after the properties expression:
a private helper returns the exact properties object unmodified after
evaluating the enum. This deliberately does not merely delete the last
source expression. Variants using an external/dynamic direction, another
enum, nested ownership, or subclass super-construction are held. The
modern placement helper is overridable and absent on the legacy target.

Aether 1.5.2 uses this direct DOWN shape in its block-item supplier. Twilight
Forest's two DOWN instances use public subclasses, so those are explicitly
outside this change. The rule does not recognize either mod or its items.

## Reviewed input

Enable `--experimental --route-rule-inputs profile.tsv`. The first row is
`profile<TAB>PUBLISHER_1201_TO_FORGE_435_STANDING_WALL_ITEM`.
Use the existing reviewed static ForgeGradle envelope; include every
`file<TAB>sha256<TAB>relative-path` from the original scope and separate
`staged<TAB>path`, `modern-classpath<TAB>path`, and
`target-classpath<TAB>path` rows. The staged source must contain the exact
one-file plan. Dependency rows are `sha256<TAB>absolute-artifact-path`.

The original ordered classpath starts with the existing verified Direction
declaration projection used by the rotation profile
(`1df103854457e2babff912775f3ed8ab6f9a871c87ee5746cafacb14476215f1`),
then the official Forge 47.3.0 patched server
(`729f188c185e1915b4f70c80676ebdd9b4f24c5de6acc2dede21dd0136cbc287`).
The target begins with the official-named Forge 43.5.0 joined compiler
(`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`).
Retain the actual ordered dependencies for each side. No binaries are
provided with this code.

## Compiler witness

`python3 verify-placement-bytecode.py JDK_BIN MODERN_TSV TARGET_TSV NEW_DIR`
replays both independent Java compiler and bytecode paths from
`Placement.java.in`. It measures ordered callbacks, the enum field read and
the paired native constructors; no Minecraft client, server, scene, world,
or renderer is launched. Actual supported ordinary Analyze/Port and
refusal controls are a separate pipeline gate. This is not a live placement
or full-project acceptance claim.

# Reviewed native direction rotation segments

The optional Forge 1.20.1 to Forge 1.19.2 profile covers one paired wall/standing rotation calculation: a ternary evaluates stock RotationSegment.convertToSegment on a real Direction.getOpposite value only in its wall branch; the next statement immediately gets degrees from that same int local. The target switch executes inside the original wall branch, selects the actual native Direction constants, and evaluates the original opposite expression once. The signed four-bit degree conversion retains overflow behavior, half-turn -180 degrees, and the original evaluation order. The standing branch is not changed.

Both ends are checked against authenticated compiler owners and a complete reviewed Java graph. Alternate direction calls, intervening writes, wrong native owners, Unicode escape source, and an incorrect projection are refused. No default behavior, compatibility runtime, or signing authority is changed. No mesh, client frame, or whole mod is tested by this profile.

Use the closed reviewed plain-file convention in [biome keys](../forge1192-biome-native-keys/OPS.md) with header profile<TAB>PUBLISHER_1201_TO_FORGE_435_ROTATION_SEGMENT. Recover the original compiler declaration artifact using installed official Forge 47.3.0:

    python3 derive-rotation-compiler.py FRESH_SDK STOCK_47_3 JDK17_BIN FORGE_AUTO_RENAMING_TOOL_JAR SRGUTILS_0_6_2_JAR pack-version
    python3 close-rotation-original.py STOCK_47_3 FRESH_SDK/composed-item-chunk-named-server-compile.jar FRESH_MODERN_TSV

The historical pack-version argument selects the immutable 335-declaration publisher projection and does not edit packets or resource packs. The expected SHA-256 is 1df103854457e2babff912775f3ed8ab6f9a871c87ee5746cafacb14476215f1. The 43.5 target named artifact remains 17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b; reuse the target-structure-tag role in the [target compiler instructions](../forge1192-structure-tag-key/OPS.md).

    python3 verify-rotation-segment.py /path/to/java "$MODPORTER_CLASSPATH" \
      FRESH_MODERN_TSV /path/to/target-structure-tag.tsv FRESH_OUTPUT

This ordinary CLI replay makes fresh small plain Java workspaces, covers qualified/import positive forms, Analyze/dry-run and default controls, and verifies pre-write refusals. It does not launch Minecraft. Separately the scoped native comparison used 60,009 signed input rotations, all six directions and both lazy branch paths. An actual normally generated target class additionally confirmed exact supplier calls, exception forwarding and the wall native null behavior against the original native source oracle. These are calculations, not render acceptance.

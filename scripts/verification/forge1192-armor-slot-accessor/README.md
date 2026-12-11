# Native ArmorItem equipment-slot getter (Forge 1.20.1 → 1.19.2)

The default-off reviewed profile `PUBLISHER_1201_TO_FORGE_435_ARMOR_SLOT_ACCESSOR`
renames a compiler-resolved zero-argument `ArmorItem.getEquipmentSlot()` to
`ArmorItem.getSlot()`. Both official Forge releases use the same virtual
SRG identifier and descriptor, `ArmorItem.m_40402_:()LEquipmentSlot;`.
The modern getter follows its immutable armor type to the native slot;
the legacy getter reads its native slot directly. Only the caller method
name changes. The verifier checks both owner bindings, the return type,
the original and staged closed source graphs, and exact output bytes.

It accepts explicit local, pattern-binding, `this`, and `this.field`
receivers where both compilers resolve the exact native method. It refuses
unchecked computed or implicit receivers, methods with the selected old
or new name declared in the author tree, method references, overloads,
other unselected files of the original call kind, and stages or SDKs
that do not match. An unrelated getSlot method is not a supported owner.
Repeated getter calls are not collapsed or moved across a short circuit.
The motivating author call site is in a released AbilityHooks source;
the portable fixtures are independent, with no author code or assets.

## Replay

Derive the narrow Forge 47.3.0 input via
`../forge1192-biome-native-keys/derive-official-modern-biome-closure.py`
with mode `armor-slot-accessor`; the first artifact in
`closed-armor-slot-attribution.tsv` is SHA-256
`31c34f58a47f92d2c364a5093da4f81b6555292e925e1e35a0782b8d5f5f9fc5`.
Use the existing complete official-named Forge 43.5.0 compiler input
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.
These are not the runtime SRG JARs.

Run `verify-armor-slot-accessor.py` with the JDK java executable,
ModPorter classpath, original and target SHA-256 classpath TSVs, and a new
output directory. It covers the normal CLI, including end-to-end Port,
Analyze, dry-run, default-off, and fail-before-copy cases.

Run `verify-emitted-armor-slot-native.py` for the exact source outputs
and genuine FART remap. It compares all executable SRG instructions and
metadata, ignoring only the distinct unused named constant pool entries
FART retains. Full caller classfile hashes need not match. It checks the
exact Forge getter body against its matching vanilla-base getter body on
each side, then executes ordinary caller output through the official
vanilla Bootstrap with vanilla armor items in all four slots. This is not
an FML, a custom item registration, an armor constructor migration, a
combat balance check, or a whole-mod acceptance claim. The verification
does not rely on constructing unregistered armor after registry freeze.

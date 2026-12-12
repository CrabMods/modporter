# Equipped reads in typed player state

`forge-native-java-equipped-state-v1` is an explicit, source-only extension of
the player graph. Supply the same seventeen exact runtime inputs (one path
per line after the profile). Do not combine it with a general named remap.
The default and all earlier profiles remain separate.

Both SDKs must resolve an actual single-slot player read, an unchanged
nonempty guard, the stock item enchantment helper with an unchanged public
stock constant and that exact stack, and a strict positive-level guard.
The result starts with one bound integer setting and conditionally adds
a *different* bound setting multiplied by the level, in that order. Keep
the JVM int operations and virtual dispatch. Keep both reads live; do not
cache a level, assume a maximum legal enchantment or substitute direct NBT
access. The declaration binder verifies the complete private comment
delegation before the target integer check may consume its final argument.
The author and target must have matching declaration, slot, field and
read sequences. The capability identity provider is optional, not a
registration or persistence transformation.

Reject foreign owners, evaluated receivers, substituted stacks, changed
guards, reordered arithmetic, a missing typed declaration, unevaluated
source peers and unverified rollback boundaries. Verify the whole source
snapshot again at publication. The focused tests use a separate equipment
slot and enchantment, late peer addition and unchanged-target checks.

Private replay checks the two source closures, then compiles the emitted
larger one with the official target SDK. Per side, a real player in a
controlled Forge host is read at load, reload and restore. Its other slots
contain distractors. Observations include duplicate enchantment entries,
numeric and malformed fields, zero count, missing entries, negative and
oversized levels, assignment, addition and use at signed-int boundaries.
These are scoped source and in-memory runtime contracts, not authorization
to treat a whole mod, actual registration, a save or a client frame as
equivalent.

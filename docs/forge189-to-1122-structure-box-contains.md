# Native structure-box containment

The opt-in `forge1122-typed-structure-box-contains-v1` uses the existing two named Forge SDK pins and changes no default pass. No shared runtime is required.

The supported operation is the native `StructureBoundingBox.isVecInside` on a freshly allocated exact stock box, using either the int-array or six-int constructor, and a directly allocated native three-int `Vec3i` point. A fresh box held in a local is accepted only if it is never reassigned and the predicate call is not captured or deferred. Both compilers verify the actual receiver, point constructor and predicate.

Only the point's native type spelling moves. The box constructor—including int-array reads and handling of unusual lengths—and the inclusive native X/Z/Y comparison sequence are unchanged. Original NBT reads, conditional logic, evaluation order and returning the same enclosing box are preserved. Borrowed or subclassed receivers, a reassigned local, a borrowed point, and unrelated Vec3i uses remain outside the profile. This is not a structure generation or NBT schema migration.

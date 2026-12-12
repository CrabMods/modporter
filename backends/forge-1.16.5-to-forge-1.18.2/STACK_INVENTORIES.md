# Stack-mounted inventories and provider identity

Use `forge-native-java-stack-inventories-v1` on the experimental Forge
1.16.5 → 1.18.2 Analyze or Port route. On JDK 17, pass the
[23-line marker](DEFERRED_SOUND_EVENTS.md#inputs) via `--route-rule-inputs`,
putting this profile on its first line. Select the original, independently
verified annotation owner: its digest binds the bytes, not their publisher.
The default route has not changed.

## Input contract

Supply these three complete Java units under `src/main/java`:

1. A generic, side-independent `ICapabilityProvider` dispatching by reference
   identity, returning a single lazily created handle on a match.
2. A concrete specialization for `IItemHandler`. Its constructor passes
   `CapabilityItemHandler.ITEM_HANDLER_CAPABILITY` and the original
   `NonNullSupplier` to the generic provider. Its static resource key uses
   the checked `@Mod` owner's string constant and a literal resource path.
3. An `ItemStackHandler` subclass storing slots in a compound under that
   same resource key on its captured stack. The constructor keeps a matching
   compound or initializes one. The first unread slot access can still reload
   externally replaced data. Subsequent changes call the same serializer.

The profile checks actual declarations, overrides, value flow, key identity
and method descriptors under both old physical APIs. It binds the edited
units again against the target before writeback. Additional files, aliases
of mutable state, mismatched markers, side-dependent dispatch or different
read/write protocols are outside this contract.

## Why a direct field reference is unsafe

Before old Forge injects its field, construction captures a null key. On
the newer Forge a token already exists during that phase. The edit tests
`isRegistered()` **at the original constructor argument** and supplies null
until registration. Keeping that captured value avoids changing which
queries match later. No lookup-time test or eager supplier call is added.
This assumes construction before registration or after it has completed,
not concurrent registration, external reassignment or a custom token.

The handler still reads its own stack rather than the argument passed to
`deserializeNBT`. It still returns null from `serializeNBT` after writing
to the mounted compound. This is deliberately not a generic capability
serializer or a conversion to a standalone slot list.

Rebuild and check every consumer separately. The profile does not migrate
attachment events, external capability serialization, item identifiers,
menus, networking, resource files or saved worlds. Native checks of slot
operations and tag payloads do not establish full mod or world compatibility.

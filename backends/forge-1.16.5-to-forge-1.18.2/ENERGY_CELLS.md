# Energy cells with registration-time key capture

Select `forge-native-java-energy-cells-v1` on the existing experimental
Forge 1.16.5 → 1.18.2 Analyze or Port route with JDK 17. Pass the
[23-line marker](DEFERRED_SOUND_EVENTS.md#inputs) using
`--route-rule-inputs`, with the energy profile on line one. Supply the
original, independently verified annotation owner. The digest checks its
bytes, not the trustworthiness of its publisher. Defaults are unchanged.

## Supported source graph

Use complete Java units under `src/main/java`. All four roles must be
present; the fifth is optional. No other source or resource role is
claimed by this profile.

* An extension of Forge `IEnergyStorage` with a void integer setter and a
  parameterless double ratio. These methods are identified by their
  signatures and their actual overrides, not by application naming.
* A generic, side-independent `ICapabilityProvider`. The existing typed
  capability-view proof requires a final captured key, a single lazy
  handle constructed from the supplied factory, reference equality for
  dispatch, a cast of the same handle on a hit and an empty miss.
* A concrete view of `IEnergyStorage`. Its static final resource key
  uses the original mod ID constant and a literal path. Its sole
  constructor passes the stock Forge energy token and its supplier
  straight to the generic view.
* A cell backed by an `ItemStack`. Its constructor captures the stack,
  capacity, incoming and outgoing limits in order. It initializes only
  when the tag is absent or the shared resource key is not an integer.
  Reads do not create tags. Writes use the existing stack and the
  integer clamp. Both transfer paths retain their original short circuit,
  signed arithmetic, nested integer minima, simulation check and return
  value. The ratio uses double division, including zero capacity.
* Optionally, a direct `EnergyStorage` subclass implementing the same
  extension. Its four integers go straight to the stock constructor.
  Only the protected energy field is assigned by the clamped setter.
  Forge's own transfer implementation is not replaced by the item logic.

Both legacy physical sides must resolve the same symbols and edits.
The target must then compile and prove the resulting graph again. A
changed key, unproved owner, different tag kind, ignored argument,
altered transfer or unguarded target key fails the whole operation.
The profile shares the existing preflight, writeback and rollback checks
and never changes an input interface just to count it as migrated.

## Why a token rename is insufficient

During legacy owner construction the energy field can still be null.
The generic provider captures this value exactly once. On the target a
token already exists at that point even though it is not registered.
Passing that token directly changes both null and live-key lookups after
registration. The new constructor therefore passes
`CapabilityEnergy.ENERGY.isRegistered() ? CapabilityEnergy.ENERGY : null`.
It does not retest on lookup, create a second handle or evaluate the
supplier. Cells made after ordinary registration see the live token.

This contract covers ordinary construction before registration and
after it completes, not concurrent registration or external key mutation.
The profile does not port item attachment, a capability serializer,
inventory owners, networks or world saves. Rebuild and verify outside
consumers independently, including consumers of any extra serialization
interface supplied by the target Forge superclass.

# Open event parameters: preserve field dispatch

A subscriber's declared parameter type does not identify the concrete object supplied by
the event bus. Even a final parameter can point to an instance from an external dependency.
Resolving the source field exactly and finding no subclass in the current tree prove
neither that the receiver is exact nor that a target getter cannot be overridden.

On the supported 1.8.9 and 1.12.2 Forge pair, the listener table covers 19 receiver
types and 45 receiver/field pairs. The old public final slots map to private final slots.
The target getters and the listed receiver classes are not final. For an open parameter
the default pass reports the unsafe alias, identifies the field and getter, and does not
edit the file. A matching project getter adds context; its absence never grants permission.
This pass does not intercept unrelated members, aliases or writes.

## Reproduction

1. In a **separate dependency**, extend the old native `PlayerEvent.Clone`. Supply a
   false death flag in the constructor and add a public no-argument boolean
   `isWasDeath()` that increments a counter and returns true. Compile this dependency
   against the old SDK only. Keep it outside the source tree being migrated.
2. In a subscriber taking `PlayerEvent.Clone e`, observe `e.wasDeath`.
   The old compiled listener reads false with zero calls. Replacing this read by
   `e.isWasDeath()` on the target with the same dependency reads true and calls
   the method once. An override that throws instead makes the replacement throw.
3. Run ordinary Analyze and Port with the subscriber source and no opt-in profile.
   Require a refusal for this read, no fallback and no changed bytes. Port can create
   an unchanged destination copy; absence of a destination is not the criterion.
   Exercise the other slots via `ForgeEntityEventGetterPassTest`.
4. For supported slots, run `ForgeNativeEventSlotsPassTest` with the separately
   verified v2 catalog and SDK manifest. Its explicit profile
   `forge1122-typed-shared-native-event-slots-v2` preserves nonvirtual field access
   through the audited access transformer. An unavailable runtime or a missing
   transform is not permission to use a virtual getter.

These checks concern event reads, not rendering, world actions or complete mod acceptance.

# Same-signature Slot boundaries (Forge 1.8.9 → 1.12.2)

Slot.getHasStack() previously tested Java null after one virtual getStack() call.
The new native implementation calls ItemStack.isEmpty() after the same virtual
dispatch. A count-zero object is present on the old side but not the target;
an override that returns Java null is accepted by the old check but throws on the
target. A literal Slot.putStack(null) can now throw in stock inventory storage
before invoking onSlotChanged() or notifying the underlying inventory.

Default analysis and migration leave sources unchanged. They require proof for a
literal null passed to an explicitly native Slot receiver, or for a direct Slot
override that both visibly delegates its own getStack() to inherited inventory
storage and tests the virtual result against null in getHasStack(). The latter
is a source cue, not runtime ownership or dispatch attribution. Unrelated native
getHasStack() calls, non-null writes, and custom protocols without the explicit
inventory delegation are not blocked by these checks. The guard does not combine
multiple getStack() calls or alter author overrides, callback order, stack
counts, or any empty-slot representation.

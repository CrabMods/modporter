# One Forge 1.12.2 runtime for the two stack comparison capabilities

If an instance needs both old tag-only and joint item/tag comparison, select
`forge1122-typed-shared-legacy-stack-tag-equality-on-v115-v1` for the tag-only
consumer and `forge1122-typed-shared-legacy-stack-item-tag-comparison-v1` for the joint
consumer. Supply each its own selector manifest with the same verified compiler SDKs
and the exact runtime 1.15.0. The tag-only profile requires the corresponding mixed-load
receipt, and still emits only the old tag helper and ABI. Install one shared v1.15.0
JAR in the game instance; do not install v1.14.0 next to it.

The ordinary original tag-only profile still requires v1.14.0. Existing joint
profile users need not change their receipt or output. This change adds no runtime
class, changes no runtime artifact and does not switch any consumer automatically.

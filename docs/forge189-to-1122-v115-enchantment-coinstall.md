# Forge 1.12.2: shared v1.15 enchantment-level selection

The new explicit selector
`forge1122-typed-shared-legacy-enchantment-level-on-v115-v1` may package
the exact existing v1.15.0 runtime with the separately approved mixed-load
receipt. It retains the old source footprint: admitted vanilla
`Enchantment.<field>.effectId` calls only, and the same numeric short-tag
semantics and evaluation order. It checks the enchantment capability before
native preInit and requires exact Forge dependency version `[1.15.0]`.
The original 1.13.0 selector and artifact remain unchanged. Default output
does not choose the new selector.

The qualification uses a normally generated enchantment host and a separate
normally generated joint stack-item/tag host. Stock Forge 2859 must load one
physical pinned runtime for both, with one loader, matching CodeSource and
unchanged joint anchor identity. The enchantment fixture observes the same
legacy signed-first-duplicate and null outcomes. A genuine v1.14.0
replacement is rejected by native FML before either host reaches ready.
No additional JAR or external assets are included in this source change.

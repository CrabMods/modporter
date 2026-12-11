# Exact client block atlas field

Use the explicit forge1122-typed-client-block-atlas-field-v1 profile with the
pinned 1.8.9 named and 1.12.2 client named SDKs. The original and target native
TextureMap fields share a public static final ResourceLocation descriptor,
SRG field_110575_b and the minecraft:textures/atlas/blocks.png key.

The profile only changes the native field reference, not the chosen receiver,
atlas loading, static initialization, texture upload, graphics state or any
asset. It does not replace a field with a new ResourceLocation or bypass native
initialization. Authored shadows, unsupported static imports and multiple
edited Java units are not written. The normal defaults are unchanged.

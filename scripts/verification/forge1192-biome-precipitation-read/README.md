# Native Biome precipitation presence (Forge 1.20.1 → 1.19.2)

`PUBLISHER_1201_TO_FORGE_435_BIOME_PRECIPITATION_READ` is a default-off
reviewed profile. In the selected closed input it replaces the native
zero-argument `Biome.hasPrecipitation()` with
`(biome.getPrecipitation() != net.minecraft.world.level.biome.Biome.Precipitation.NONE)`.
The original final Biome stores a boolean; the target final Biome stores
NONE, RAIN, or SNOW. This preserves the native Boolean predicate for
valid built biomes, not the position-dependent precipitation type.
The caller still evaluates its receiver once, and an existing Boolean
guard can still avoid the call entirely. The compiler proof must pin the
original getter, target getter, and target native enum constant.
This is separate from selecting or migrating climate writer inputs,
projecting snow or temperature logic, or verifying a renderer.

The reviewed scope accepts only an explicit bare variable receiver in
one selected Java file under a closed project envelope. It refuses
method references, unchecked receiver expressions, setters, overloaded
or authored same-name methods, additional unselected candidates, and
nonmatching stages or SDKs. No compatibility runtime is installed.
The motivating authored guards occur in TFWeatherRenderer; the supplied
test fixtures are independent and include no original mod assets.

## Verify

Use the actual original and target official-named attribution TSVs.
The 47.3.0 first artifact is
`31c34f58a47f92d2c364a5093da4f81b6555292e925e1e35a0782b8d5f5f9fc5`,
derived by `../forge1192-biome-native-keys/derive-official-modern-biome-closure.py`
mode `armor-slot-accessor` (the existing authenticated closure also
includes native Biome). The 43.5.0 first artifact is the complete named
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.
Run `verify-biome-precipitation-read.py` with JDK java, ModPorter classpath,
the two manifests, and a fresh output directory. It drives ordinary
Analyze/Port and verifies default, dry-run, and hold-before-copy behavior.
Then run `verify-emitted-biome-precipitation.py` for independent compile,
official FART and vanilla native Bootstrap. It tests the actual emitted
call on both sides against NONE, RAIN, SNOW, varied temperatures and a
null receiver, and inspects a separately emitted guarded caller.
It does not start FML, a world, or a client. Native Forge launcher and
rendering are outside this receipt.

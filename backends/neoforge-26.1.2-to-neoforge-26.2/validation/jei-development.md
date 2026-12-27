# JEI development dependencies on NeoForge 26.2

A successful compile can leave an unusable development client. The JEI 29
NeoForge runtime declares a Minecraft upper bound of 26.1.2. A project that
selects JEI through a separate Minecraft property keeps that constraint even
after its main Minecraft and NeoForge properties change.

The build pass checks the Groovy declarations and the property pair together.
It preserves the original `compileOnly` API scopes and the `localRuntime`
dependency wired into `runtimeClasspath`. It never adds a dependency to the
distributed mod. The reviewed versions below are Maven coordinates under
[`mezz.jei`](https://maven.blamejared.com/mezz/jei/).

| Minecraft 26.1.2 library version | Minecraft 26.2 library version | Expected compile-only artifacts |
| --- | --- | --- |
| 29.5.0.24, 29.5.0.26, 29.5.0.28, 29.6.2.31 | 30.7.0.41 | common API and NeoForge API |
| 29.43.0.106, 29.47.0.110 | 30.48.0.244 | NeoForge API, with or without the common API |

Both rows require the full NeoForge runtime. The second row retains the
release family's required configuration dependency. Check the runtime
artifact's `META-INF/neoforge.mods.toml` for the Minecraft and NeoForge
bounds and required dependencies before extending either row. Check that the
corresponding API artifacts exist too. The version mapping alone cannot
establish compatibility for a mod that calls JEI APIs.

For this binding, an unreviewed version, partial pair, ambiguous assignment,
shared property or unproved configuration blocks the build pass before it
writes any project files. A second pass over a matching target pair is a
no-op. A standalone property with a similar name gives no authority to
rewrite it. Reverse mapping is ambiguous and has no executable route.

Verify the resulting project with its original wrapper. Compare a clean
NeoForge plus JEI control against the same runtime with the assembled mod.
Check the actual loaded jars, both dedicated server boots on one world, and
the client logs under Xvfb. Keep GPU and gameplay acceptance separate.

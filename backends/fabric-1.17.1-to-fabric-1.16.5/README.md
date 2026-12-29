# Fabric 1.17.1 to Fabric 1.16.5

The experimental route uses the `fabric1171-fabric1165` pack at revision 1.
These are the current [component declarations](component.json). A combined
catalog must agree on every field of each shared platform before integration.

| Profile field | Source | Target |
| --- | --- | --- |
| `platform` | `fabric@1.17.1` | `fabric@1.16.5` |
| `minecraftRange` | `1.17.1` | `1.16.5` |
| `javaRelease` | 16 | 8 |
| `mappingMode` | `yarn` | `yarn` |
| `loaderVersion` | `0.16.14` | `0.16.14` |
| `loaderRange` | `>=0.16.14` | `>=0.16.14` |
| `buildPlugin` | `fabric-loom` | `fabric-loom` |
| `buildPluginVersion` | `1.8.13` | `1.8.13` |
| `gradleVersion` | `8.10.2` | `8.10.2` |
| `dataPackFormat` | 7 | 6 |
| `resourcePackFormat` | 7 | 6 |

Both profiles declare `gradleDistributionSha256` as
`31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26`.
The smoke fixture selects Yarn `1.17.1+build.65` and `1.16.5+build.1`.
The migration reads the actual Yarn coordinates from the paired SDK lock.
It requires Loader `0.16.14` on the target and checks the source Loader for
compatibility. The public ZIP prepares both locked SDKs using the same
wrapper digest and Loader version.

The shared adjacency table must include 1.17.1 between 1.16.5 and 1.18.2
for Fabric in both directions. Forge retains the direct 1.16.5 to 1.18.2
step in both directions. Keep one definition in the shared catalog.

Run the offline controls from the repository root with
`python -B -m unittest discover -s backends/fabric-1.17.1-to-fabric-1.16.5/validation`.
They check the report contract and adjacency. The smoke run separately requires
an exclusive Linux workspace with hard links, atomic sibling moves, and the
built component ZIP. The runner obtains the SDK through the public launcher.

# Fabric 1.17.1 to Fabric 1.18.2

The experimental route uses the `fabric1171-fabric1182` pack, revision 1.
Its [component manifest](component.json) declares the following profiles.

| Field | `fabric@1.17.1` | `fabric@1.18.2` |
| --- | --- | --- |
| javaRelease | 16 | 17 |
| mappingMode | yarn | yarn |
| buildPlugin | fabric-loom | fabric-loom |
| buildPluginVersion | absent | `1.8.13` |
| gradleVersion | absent | `8.10.2` |
| gradleDistributionSha256 | absent | `31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26` |
| loaderVersion | absent | `0.16.10` |
| loaderRange | absent | `>=0.14.21` |
| minecraftRange | `1.17.1` | `1.18.2` |
| dataPackFormat | 7 | 9 |
| resourcePackFormat | 7 | 8 |

The paired SDK lock supplies the exact source Loader and both Yarn builds.
The smoke fixture's wrapper and Loom versions apply to that build only.
Combining other scaffolds still requires a reviewed common 1.17.1 profile
and a combined catalog check. No source pins have been inferred here.

The shared `FABRIC_STEPS` ladder includes 1.17.1 between 1.16.5 and 1.18.2
when both endpoints use Fabric. Forge keeps its existing direct hop.
The offline tests exercise both directions for all three pairs and both loaders.

## Offline controls

From the repository root run
`python -B -m unittest discover -s backends/fabric-1.17.1-to-fabric-1.18.2/validation -p test_smoke_runner.py`.
The tests construct report data locally. A real smoke still needs the paired
lock, a producer and a native build environment.

The first two passes stage changes. The final Yarn pass reports the committed
changes under their owning rules and records one successful paired Java analysis,
even when no identifiers change. A cleanup warning leaves the commit intact.
If rollback cannot safely restore a file, inspect the relative recovery paths in
the Markdown notes before taking further action. The publication checks require
atomic sibling renames and hard links for identity checks and no-clobber recovery.

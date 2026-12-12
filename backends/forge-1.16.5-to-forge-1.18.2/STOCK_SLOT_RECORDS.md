# Stock slot records (Forge 1.16.5 → 1.18.2)

`forge-native-java-stock-slot-records-v1` is an opt-in **source rebuild**. All participating value classes must be in one package under `src/main/java`. Recompile every consumer. This profile is not binary compatibility, a replacement named Forge SDK, a mod package, or a way to process a project with arbitrary producers. Existing named owner and fixed-mask profiles are unchanged.

Use a rule-input file containing the profile followed by five absolute physical paths, one per line, in this order:

| Producer | Exact SHA-256 |
| --- | --- |
| Mojang 1.16.5 client, stock projection | `b4905b126c0ed1ef97b2f1f92ed48af00c2c157b5c740f4531b617d4d558ce48` |
| Mojang 1.16.5 server, stock projection | `a886f3e7f1403de0d017109188430e70400d03a32e8256c6ffc80945de05f4d5` |
| Source Forge userdev 36.2.31 or 36.2.34 | `c799d94f703ca7a0e74eaed8a771e48a1b5d9776a4ccd6301dba6f3ba732a50b` or `7fdf58513f2cff7a5c3007e0dd0ee36fb4dc40a0c68c18f86d9799b0ea382c1f` |
| Forge 40.3.0 named official 1.18.2 (ForgeGradle 5.1.77) | `eb9a1d21baa1c1e97813be474d66f27e1da908c177e8aeb831290a357fe35bba` |
| `com.google.code.findbugs:jsr305:3.0.2` | `766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7` |

## Provenance and replay

The first two artifacts are **unpatched** projections. Start with the official 1.16.5 client and server verified against the Mojang version manifest. Read `config/joined.tsrg` from MCPConfig `1.16.5-20210115.111550`. For each tab-indented member row replace only the last name using `searge → name` from the fields and methods CSVs of MCP snapshot `20210309-1.16.5`. Leave all class rows unchanged, write UTF-8 LF including the final newline. Verify mapping SHA-256 `8764f68f7dd88cd31c6c4ebff1d01bc2ce75da975569ccc7b57cfbe774e8bb50`. Apply ForgeAutoRenamingTool `0.1.17:all` to each separately using JDK 8, `--threads 1 --input <stock> --map <mapping> --output <projected> --strip-sigs`. Do not patch, combine or publish these archives.

The old userdev releases add only `compareNamespaced` to the ID class (patch SHA-256 `3101fdba24c513d199a698d3dbe0d9b47bde8f4bee9dacd4b3727e1af85ed22c`), with no slot patch. That added method is **not** admitted. No full old Forge startup is claimed. Unrecognized builds, including repacked archives, must hold. The named target is a pinned archive, not a claim that all rebuilds produce byte-identical ZIPs.

Run ordinary Analyze and Port with this marker and no additional named-API inputs. For `Forge1165SlotRecordsTest`, set the same five paths in order as `modporter.slotRecords.{client,server,userdev,target,annotations}`. Exercise the emitted classes on 17 against the original classes on both 8 sides, including all 64 positional subsets, independent set copies, discarded invalid IDs and malformed numbers. Re-read the result of a second Port; edited guards are not an authorized replay.

## Contract

Only a closed graph of plain field holders, constructors, owned enum sets, membership tests and comma-split factories is considered. The original Java sources are attributed separately against both stock sides. A fresh target attribution must preserve every recorded owner, slot sequence, construction and call role. Arbitrary method consumers, class-name observation, alternative static producers, unsupported catch paths, resources and mixed output are held. The rule commits the whole cohort only after checking its preimage and rechecks its postimage before releasing rollback data.

Java 17 accepts two decimal blocks that Java 8 did not: U+0DE6–U+0DEF and U+A9F0–U+A9F9. A plain class rename can therefore turn bad configuration into a valid record. A private guard checks exactly these UTF-16 units, then delegates to native `Integer.parseInt`. It is allowed only for a one-argument parse of a local split token under `catch (Exception) { return null; }`; no inspected error text, arbitrary overload or external exception consumer. Validate all 65,536 single units plus signed, mixed-digit and overflow cases. This profile assumes the stated JDK 8 to 17 transition, not a general Unicode table for other platforms.

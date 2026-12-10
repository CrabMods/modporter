# Forge 1.12.2 → Forge 1.16.5 — Linux Strict
Local independent route; no implicit publishing. Scope: ten original projects, build and runtime locks separate from source/license verification. First pilot: OpenBlocks + mandatory OpenModsLib; author 1.16 work-in-progress is a comparison source, not a pass.

| Original target | Exact release | Initial stage |
| --- | --- | --- |
| OpenBlocks | 1.8.1 | Author 1.16.4 prototype verified; assess full gameplay, elevator and tank client/render gaps |
| Thaumcraft | 6.1 Beta 26 | Reference only unless complete exact source and permission |
| The Betweenlands | 3.9.6 | Exact source pin, license pending distinct permissions for adaptation |
| Familiar Fauna | 1.0.11 | Exact release; CC BY-NC-ND, no shareable port without grant |
| AbyssalCraft | 2.0 Beta 7 | Separate code LGPLv3 and reserved assets; original art permission gate |
| Scape and Run: Parasites | 1.10.9 | Complete exact author source not verified |
| Mystcraft | 0.13.7.06 | Complete exact author source not verified |
| Davinci's Vessels | 6.355 | Verify original 1.12 authored and 1.16 comparison separately, including MovingWorld |
| Chocolate Quest Repoured | 2.8.0B | Exact author source and 1.16.5 development donor; redistribution gate |
| WarpDrive | V1.5.30 | Exact source tag; verify code/assets terms before adaptation |

## Conjunctive gate — none currently passed
1. Freeze original author source, assets, production configuration, dependency licenses and intended identity. Verify source and baseline artifact correspond. No silent feature loss, fake APIs, commented-away runtime, unresolved TODO, or dummy provider.
2. Complete actual reproducible pinned Linux production compile and remap/reobf on native Forge 1.16.5 and artifact-level pre-datagen readback. Use exact data-generation/resource parity if the original includes it.
3. Same artifact installed in an isolated genuine Linux dedicated server; reach Ready, run applicable native-world gameplay checks, save, controlled exit, reopen and verify persisted state. A version-appropriate Forge fixture is marked separately from modern GameTest, never misreported as native GameTest.
4. Boot an actual 1.16.5 graphical client under Linux. Verify in-world renderer/model/animation, fixed interaction and same saved-world loading; dedicated-only or offscreen screenshots without the game do not pass this gate. Mark truly client-only applicability separately rather than inventing a separate server outcome.
5. Review unfiltered native start/test/reopen/exit logs and every material unexpected warning. Archive hash-matched source, tests, pinned dependencies, scripts, logs and rebuilt artifact when permitted.

SDK target candidate: official Forge 1.16.5-36.2.42 MDK (JDK 8 target, official MDK wrapper Gradle 8.4). Pin actual build JVM/Gradle and sourced mapping/installer processors in execution receipts. Source donor branch versions do not change this target. The current Linux host exposes Mesa GLX/EGL libraries and lacks an Xvfb launcher on PATH; graphical execution not yet demonstrated.

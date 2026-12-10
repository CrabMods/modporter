# Original sources and latest-main acceptance

The original published JARs are pinned privately by SHA-256 and must be compared with the exact migrated mod. Keep source references separate from release binaries, and owner-licensed code separate from platform metadata and restricted redistribution. This note documents evidence and does not change production behavior.

| Original | Author reference | Verified candidate target or warning |
| --- | --- | --- |
| RandomPatches 2.4.4 | `acec31ba25abd8d288d9103c6dd650de9ae6cbd2` | Release-correlated; ordinary settings and compatibility only |
| Construct's Armory 2.0.0 Alpha 2 | `509d429fa367eee2bdcf288cf68e6f4726dfde31` | Release-correlated; Tinkers' Construct and Mantle must be pinned and actually tested |
| Atum 2 2.2.12 | `a0258c23061f59192367d61e5885b49b26960fe2` | Author target `5ba9c5b8e49cca6d00b300a3c275c218e3374c11` is 2.3.0, not evidence of old-version parity; redistribution restricted |
| Open Terrain Generator 0.1.10 | `f63635d61a9aaba894275d47e4f58da39d7e8b05` | Author target `e4afe7db01e2c3ee03c29adeac5fcbd307f89e21` uses Forge 40.1.80; old preset semantics remain unverified |
| Chinese Workshop 3.2.1 | `4688446c3bf5a604911a3230f57162533cf76d15` | Release-day candidate; authored 1.16.3 environment, 1.16.5-compatible published file; license labels conflict |
| Fish's Undead Rising 2.4.1 | `22e08f0a03a65c1dcdc1f5ef06b4728597d12251` | Release-day version ref, author 1.20.1 work is not the target; license labels conflict |
| Better Diving 1.3.5 | `ba922987e656b21c455f3ba5ad504f39c7554b70` | Author tag; redistribution restricted |
| Loot Games 2.0.0.5 | `076767b751c8cc38205df917058f31893b9767c7` | Release-day version ref and publisher source artifact; redistribution restricted |
| Transport 3.7.0 | `4cb94901f4ae1ca6964162963588cd45be2228d1` | Genuine Forge 1.18.2 donor `f92a1e010cd757e38797ab534b28fb04e1da2d2a` is 4.1.1 and not a substitute for the original feature set |
| YUNG's Better Portals 0.3.9 | `c08eb5f06d5ec90a8d19b3cd06dc1d82283031c3` | Version matches; branch has a post-release documentation commit and the exact release build still needs confirmation |

Mission: maintain actual compatibility with the current pinned ModPorter main. A clean source merge or framework unit test is not a mod build or native game acceptance. Production migration rules use current main's rule-provider pipeline and only generic architecture/API/mapping/structural or version criteria; no mod IDs, project packages, mod-named paths, or per-benchmark dispatch in production. Specific fixture inputs and outputs live outside production rules. Count each full original mod only after all applicable native Linux build, client, dedicated server, and persistence gates pass. Current Strict count: 0/10.

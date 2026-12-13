# Non-block item actions on Forge 1.19.2

Use this **separate test observer** in a one-use local, integrated client only. It is not a dependency of a port, a generated code path, a server-only test, or a whole-mod Strict result. Minecraft 1.19.2, Forge 43.5.0, Java 17, Python 3.11 or newer. Only for a namespace with items but no blocks, registered entity types or extra dimensions. Supports a narrow checked effect profile: a two-support survival use with either two adjacent placements (cost two stock, durability charge zero or two) or a non-placing item. Unknown behavior or another registry needs another measured contract. Never remove unsupported features to fit.

The candidate must have been produced by ordinary Port and an actual release build. Bring the unmodified original source tree, the target candidate, its exact dependency JARs in profile order, the **separate** test-only observer JAR and its SHA-256 from the reviewed observer build. Supply an independent profile with schema `modporter.survival-support-pairs.v1`, `targetModId`, `minecraft`, `forge`, `targetSha256`, `dependencySha256` (ordered array), sorted `expectedRegisteredItemIds` from the complete source registry and `expectations` keyed by every ID in execution order. Each entry has exactly integer `placed` and `charge`; at least one entry must place. Check each expectation against original behavior, not the output you are trying to pass.

Use a **new** game directory; never run a probe in an existing play world. No external server, public/LAN world, launcher account or credential can be supplied to this script. Test saves and logs stay local. If a trial fails, retain them for diagnosis and do not reuse that launch for a second attempt.

## Build the observer

The source lives under `src/test/resources/benchmark-process/forge43-item`. It is not added to the runtime classpath by Port. The optional offline build uses an owner-provided **ordered** tab-separated SDK lock: 101 rows of `sha256<TAB>path`, one file per line (absolute, or relative to the lock). This is the named Forge SDK and libraries only, not release mods. By default the tool checks the original SHA of the ordered digest list (`aae677760e3fcce6ea730299b9846f0dbf8301d981c8bbe87f4680d5e159fa4d`), each binary, the official-to-SRG names supplied by the release build, and the pinned Forge renamer. It does not locate, download or redistribute those inputs. Build on the machine with the reviewed SDK, then transfer just the test observer to the actual test client. Do not swap in another SDK or use the named intermediate as a mod.

```
python scripts/forge43_item_build.py --java-home JAVA17 --sdk-tsv owner.tsv --renamer RENAMER_JAR --names mappings.tsrg --out NEW_BUILD_FOLDER
```

The SDK lock is independent of the game version. A separately rebuilt ForgeGradle 6 SDK for 43.5.0 uses a different named JAR and classpath order. Only for that reviewed SDK, add `--sdk-profile fg6-43.5-1ce7a1cb` to the build command. Its exact ordered hash is `1ce7a1cbd0e6ec314fb38b11d009a794d252ed65949d4295e7adc66af52a4884` (101 lowercase ASCII SHA-256 values, each followed by LF, including the last). The original profile remains the default. Neither profile falls back to the other. Both check all files and use the same mapping, renamer and compiler checks. Record `sdkProfile` and `sdk` from `build.json`; a successful build is not evidence of a game run.

The only tester JAR to install is `NEW_BUILD_FOLDER/mp-item-probe.jar`. Use the `observer` digest printed in its `build.json`. The directory also retains compiler and renamer arguments, logs, exits and input pins. Supply `--source-sha256` independently from the reviewed project: it is the digest produced by `fingerprint(project)` in the gate, including src/main, generated resources and built resources if present. Compare the owner pin with `python scripts/forge43_item_probe.py source-digest --project ORIGINAL_PROJECT`. Use an unchanged original checkout, not the generated target, for this argument.

## Launch a disposable local trial on Windows

PowerShell example from the checkout. Replace the capitalized placeholders with the reviewed sources, hashes, fresh parent and full paths. Use as many `--dependency` arguments as the plan requires. Use the same Java 17 installation as the launcher.

```powershell
$inputs = @(
    '--project', 'ORIGINAL_PROJECT', '--source-sha256', 'SOURCE_DIGEST',
    '--java-home', 'JDK17', '--candidate', 'CANDIDATE_JAR',
    '--dependency', 'DEPENDENCY_JAR', '--plan', 'OWNER_PLAN_JSON',
    '--probe', 'OBSERVATION_JAR', '--probe-sha256', 'OBSERVER_DIGEST', '--manual'
)
python scripts/forge43_item_probe.py prepare --parent 'PRIVATE_PARENT' @inputs
```

1. On the owner’s normal licensed Forge 43.5.0 installation, choose the emitted **root** as game directory for a separate one-time profile. Append the generated JVM arguments via Java’s `@ABSOLUTE_PATH_TO_PROBE.JVMARGS` argument-file support. Use a simple local path with no redirects, special shell characters or spaces. Do not add extra mods, change inputs or load an existing save.
2. Capture the actual game console independently from the game’s `logs/latest.log`; do not copy one into the other, and do not expose account tokens or launcher secrets. The verifier does not send logs anywhere.
3. Create a normal **Superflat**, Survival, single-player save with the exact generated world name. Disable bonus chest. Do not open to LAN. Stand still on the ground with no effects, inventory or other menus and the first hotbar slot selected. After the world loads, enter the client command `/mpitem43 start` once and release the keys.
4. The harness arranges a temporary support floor one level below the observed layer. It aims at real game targets, checks the camera’s hit, and never writes the tested placements itself. With `--manual`, keep the window focused, do not move, and click the normal drop/attack/use binding **once** when prompted, then release it. The harness observes only the matching input event; it never records key codes or text. For a separate queued trial, omit `--manual` at both steps: the physical client dispatches the mapped game actions via its normal key queue. This is not a human-input claim. Both modes require real integrated-server callbacks, ground and held verification, all six interactions for every item, the expected stock/wear change, and synchronized game-state readback before cleanup.
5. When completion is displayed, **save and quit** normally and exit the game. Use the same inputs as before:
```powershell
python scripts/forge43_item_probe.py verify --root 'EMITTED_ROOT' --console 'GAME_CONSOLE_LOG' @inputs
```

The gate checks the original inputs, installed JAR inventory and Java modules, action-by-action corroboration on both sides and the canonical dimension and world-content verifier. Missing or stale logs, an empty save, a server-only launch, or a connected synthetic actor cannot stand in for a live client. All verification assumes the owner controls the launcher and the evidence directory; this is not a signed attestation or a defense against a malicious mod. A pass here covers only these item interactions, not user-interface behavior, all world content, source equivalence, restart or whole-mod Strict.

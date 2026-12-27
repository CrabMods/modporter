# Forge 1.12.2: real placement and content checks

These are **test-only probes**, not a migration rule or a full benchmark score. Use the canonical
repository build and the normal 1.8.9 → 1.12.2 Analyze/Port pipeline first. A generated rule report
or a listed world requirement does not run a game. Validate the real production jar, not a classpath
directory. A control with an original 1.12.2 release proves only the harness.

## First run with the component ZIP

Use the [current release](../README.md#quick-start) with Java 21, Python 3.11+, JDK 8 and curl.
Extract it into `./modporter-cli`. Start online with a copy of your source project.
On Windows use `.\modporter-cli\modporter.cmd` in PowerShell.

~~~sh
./modporter-cli/modporter port --src ./original --out ./converted --from forge@1.8.9 --to forge@1.12.2 --experimental --report ./report.md
~~~

The launcher prepares the development SDKs and verifies the cache. You can also
run `./modporter-cli/modporter sdk --from forge@1.8.9 --to forge@1.12.2` before going offline.
Keep the output outside the original project. Check the report before building.

## Optional custom classpath

Use these developer steps only for a custom SDK pair. The standard ZIP launcher handles the base SDKs automatically.

Use a Java 8 ForgeGradle workspace for each side. Produce a named Forge
1.8.9 SDK using Forge 11.15.1.2318 and stable mappings 22. For Forge 1.12.2,
use Gradle 4.9, ForgeGradle 3.0.197, Forge 14.23.5.2860 and snapshot
20171003-1.12. Use the mapped development JARs. Keep them and all libraries
under the directory containing `sdk.json`. Use Python 3.11+ to pin them.

Extract the [component ZIP](../README.md#quick-start) into `./modporter-cli` first.

~~~sh
python scripts/prepare_legacy_sdk.py --route forge-1.8.9-to-forge-1.12.2 \
  --source "$SDK/source/forgeBin.jar" --target "$SDK/target/forge-mapped.jar" \
  --source-classpath "$SDK/source-libs/library.jar" --target-classpath "$SDK/target-libs/library.jar" \
  --output "$SDK/sdk.json"
~~~

Supply each classpath flag once per required library in resolution order.
Omit flags for empty classpaths. Use Java 17+ to run ModPorter and Java 8
to build the output. Keep original projects and generated outputs separate.

### Optional development tests

Set `MODPORTER_FORGE1122_SDK` to the local SDK directory to enable the
SDK-dependent JVM tests. The tests use the following paths relative to that
directory.

- `source/forge-1.8.9-11.15.1.2318-named.jar`
- `target/forge-1.12.2-14.23.5.2860-named.jar`
- `source-libs/` for the 1.8.9 libraries
- `deps-source/` and `deps-target/` for the optional JEI inputs

For the optional archive intake tests, set `MODPORTER_JAVA_21_HOME` to
a JDK 21 installation and `MODPORTER_TEST_JAR` to the built ModPorter JAR.

## Offline build

Use a clean checkout with LF bytes, Python 3.11+, a full JDK 8 with Nashorn, and a private offline
directory containing the exact publisher archives named in
[scripts/build_forge1122_world_probe.py](../scripts/build_forge1122_world_probe.py). The input and
export hashes are checked. No SDK, publisher mod, mapping table or game asset is distributed here.
Obtain the original 1.12.2 game jars through the owner's official installation, Forge universal and
userdev3 from Forge 14.23.5.2860, MCP config 20200226.224830, MCP snapshot 20171003-1.12 and
the exact library versions from the installed launcher profiles. Give the local copies the names
in the script. Do not expose this legacy runtime to untrusted networks.

In PowerShell, set `$sdk`, `$jdk`, `$runs` to absolute paths. Use separate new output directories.
The optional export step calls the branch's existing side-specific exporter. If the exact named jar
is already present, skip its export. The JDK 8u472 reference build produced a 52-binding dedicated
probe and a 185-binding client probe. The two probes have different roles. Never load both in one game.

~~~powershell
foreach ($role in @('dedicated','integrated')) {
  py -3.11 scripts/build_forge1122_world_probe.py --jdk $jdk --sdk $sdk --role $role --export-sdk --out "$runs/export-$role"
  if ($LASTEXITCODE) { throw 'Named SDK export failed' }
  py -3.11 scripts/build_forge1122_world_probe.py --jdk $jdk --sdk $sdk --role $role --out "$runs/build-$role"
  if ($LASTEXITCODE) { throw 'Probe build failed' }
}
py -3.11 scripts/tests/test_forge1122_world.py -v
~~~

Verify build.json, the compiled member list and the actual SRG jar hashes. The tests exercise the
reader only. They cannot create game evidence. The client core plugin only records native method
entry. It does not replace inputs, hits, side effects or callbacks.

## Private launch inputs

Keep profiles, paths, binaries, logs, saves and screenshots in an owner-controlled directory.
The operator must independently verify provenance and permissions. Never include credentials or
tokens in the profiles, scripts, console output or shared reports.

- `$candidate` is the original built jar, `$id` its actual mod ID, and `$registry` a JSON file with
  `targetModId`, `candidateSha256` and sorted unique `expectedRegisteredItemIds` from a separate
  source-side inventory, including items outside creative tabs. Do not synthesize this list from the
  target. Supply every required mod dependency, in order, as a repeatable `--library` option.
- `$accepted` is a **previously accepted** Minecraft EULA file for the same server. The runner does
  not accept terms. It writes a new loopback-only, whitelisted, isolated flat server configuration.
  Do not share game roots, saves or processes.
- Launch profiles are local JSON objects. Set `role` to `dedicated` or `integrated`, `version` to
  `1.12.2-14.23.5.2860`, `program` to the absolute executable path, `sha256` to that executable's
  digest, and `inputs` to the ordered runtime list of objects with absolute `path` and `sha256`.
  Use Java 8 for both. The server profile runs java.exe directly. Its classpath includes Forge
  universal, LaunchWrapper, ASM, jopt-simple, Log4j API/core/SLF4J bridge, JLine, vecmath, Trove,
  Maven artifact 3.5.3, LZMA and the original 1.12.2 dedicated jar. Use the installer's actual
  pinned binaries. The private environment must contain all other required native resources.
- The integrated profile calls an **configured owner-authenticated launcher on an isolated desktop**. Its
  `arguments` is an argv array with one literal `{gameDir}` and one literal `{jvmArgs}`; the latter
  expands into individual Java system-property arguments, not a quoted shell string. Use only
  options the installed launcher actually supports. It must use the pinned real client, assets,
  native libraries and the actual Forge tweak chain, forward both streams without credentials
  and wait for the game. A graphical desktop and an already authorized game installation are
  required. Do not fake a user session. As an alternative, replace `--profile FILE` with
  `--adapter EXE` for an owner-controlled launcher taking one argument: the path to launch-plan.json
  with `gameDir`, `jvmArgs`, `mods`, `role` and `session`.
- The caller must lock its environment and launcher inputs. For repeat verification in the same
  root, a profile can declare `completeRuntimeLock: true` with nonempty `hostInputs` in the same
  path/digest format. Include platform and display configuration, Java runtime and VM, assets,
  launcher metadata, fixture inputs and native libraries. Only make this assertion when complete.
  Reusing that root rehashes sources, binaries, launch closure, installed jars, plan, logs and
  world evidence, and reruns readers **without launching the game**. A mismatch or missing file
  stops the run. An opaque adapter cannot claim a reusable environment. This is a local trust
  boundary, not a cryptographic attestation service.

When investigating missing assets, add
`-Dforge.verboseMissingModelLoggingCount=4096` to the Java 8 client profile.
Review the full set of printed variants against source and target resources.
A suppressed total alone cannot identify a missing variant.

## Run and independently verify

~~~powershell
$serverProbe = "$runs/build-dedicated/probe.jar"
$clientProbe = "$runs/build-integrated/probe.jar"
$common = @('--candidate',$candidate,'--namespace',$id)
# Append '--library', $path to $common once per dependency, if required.
py -3.11 scripts/run_forge1122_world.py @common --probe $serverProbe --role dedicated --profile $serverProfile --root "$runs/server" --eula $accepted
if ($LASTEXITCODE) { throw 'Dedicated control did not pass' }
py -3.11 scripts/run_forge1122_world.py @common --probe $clientProbe --role integrated --profile $clientProfile --root "$runs/client" --manifest $registry
if ($LASTEXITCODE) { throw 'Client and integrated server did not pass' }
$session = (Get-Content "$runs/client/.modporter-disposable" -Raw).Trim()
py -3.11 scripts/verify_forge1122_world.py --role paired --candidate $candidate --namespace $id --probe $clientProbe --root "$runs/client" --session $session --manifest $registry --dedicated-root "$runs/server" --dedicated-probe $serverProbe --output "$runs/pair.json"
if ($LASTEXITCODE) { throw 'Paired evidence did not pass' }
~~~

The dedicated mechanics control uses a Forge FakePlayer in survival and the built-in
PlayerInteractionManager. Each live ItemBlock must consume the held stack, dispatch one use
and one placement, replace air with the registered block, and retain that state for ten server
ticks before cleanup and save. A receipt from this lane is never client evidence.

The native client must create its own integrated world. Every ItemBlock must be used via the native
key and hit path, with an independently observed server placement event and matching client/server
state. Each ordinary non-block item must produce a tracked, grounded stack, be held on dispatch,
and reach ATTACK_AIR, ATTACK_BLOCK, ATTACK_ENTITY, USE_AIR, USE_ENTITY and USE_BLOCK in order.
The hit observer checks the exact aimed living entity. A legitimate item may decline the action;
dispatch is not a claim about its gameplay result. Registered living entities must be observed
alive on both sides. The launcher must wait for restoration, the inventory preview, disconnect
and a clean shutdown. The paired reader invokes the existing shared world-content and dimension
readers. Record any exceptions in the independent manifest before the run.
A self-clearing item must demonstrate that behavior and contributes zero
clicks. Report unplaceable blocks separately. Count only logged native actions.

With no ItemBlocks, opt into the empty block inventory control explicitly.
It verifies registry and shutdown behavior without claiming placement. Where
the mod has no observable inventory at all, require an explicit empty-content
manifest and describe the result as load and lifecycle coverage. A generated
world alone does not establish world generation or gameplay parity. Run an
appropriate behavior scenario before claiming either.

# Fabric migration and verification

Each command moves a Java source project by one Minecraft release step.
The two experimental routes share a runtime verifier. Each route can start
from a native project at its own source version. For a two-step migration,
build and test the 1.21.1 project before using it as the next input.

## Run a single step

The examples assume an extracted component ZIP at `./tool`, with Java 21
and Python 3.11+ available. The first online run prepares the SDKs automatically. The first step uses JDK 17 and 25, and the second uses JDK 25. Use `modporter.cmd` on Windows. Keep the project
copy, SDK directories and destination separate.

~~~sh
./tool/modporter port --src ./source-1201 --out ./converted-1211 \
  --from fabric@1.20.1 --to fabric@1.21.1 --experimental \
  --report ./report-1211.md
./tool/modporter port --src ./source-1211 --out ./converted-2612 \
  --from fabric@1.21.1 --to fabric@26.1.2 --experimental \
  --report ./report-2612.md
~~~

The first step uses Yarn names and targets Java 21. The second step can
read Yarn or official names and targets unobfuscated Minecraft 26.1.2
on Java 25. To chain the two commands, replace `./source-1211` with
`./converted-1211` after checking the intermediate project.

## Optional custom SDK locks

Use the source distribution at the same tag as the tool. From its root, set
`JDK17` and `JDK25` to your local JDK homes. The first preparation downloads
pinned inputs and uses Loom to produce the named Minecraft classpath.
Use separate directories for each SDK. Run only the preparation you need.

~~~sh
python -B backends/fabric-1.20.1-to-fabric-1.21.1/validation/prepare_sdk.py \
  --jdk-17 "$JDK17" --jdk-25 "$JDK25" --gradle-home ./gradle-1201 \
  --sdk-root ./sdk-1201
python -B backends/fabric-1.21.1-to-fabric-26.1.2/validation/prepare_sdk.py \
  --jdk-25 "$JDK25" --gradle-home ./gradle-1211 --sdk-root ./sdk-1211
~~~

The scripts prepare the base SDKs. If the project uses optional APIs, provide
the matching dependency JARs in the ordered SDK classpaths and pin their
SHA-256 values. Preserve the API integrations when building the converted
mod. The tool distribution does not include game assets or dependency mods.

## Verification scope

The standalone release checks bootstrap both SDKs and compile a fixture
for each selected route. The separate native checks exercise dedicated
server save and restart, client world load and reload, the mod's own
features, dimension visits, and runtime content inventories. AppleSkin
also exercises JEI and REI in separate sessions. The probes use disposable
worlds. Existing player saves, arbitrary modpacks and untested integrations
are outside this scope.

Run `python -B -m unittest discover -s scripts/tests -p test_fabric_runtime_evidence.py`
to exercise the reader. For a private replay use
`python -B scripts/verify_fabric_runtime_evidence.py --plan <pinned-plan> --manifest <run-manifest>`.
The manifest must point to the original logs and independent controls.
A partial replay cannot certify a route. Keep raw evidence and machine
paths private.

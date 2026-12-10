# Fabric source route

Linux and Windows may invoke the isolated Python interface without configuring any other loader's Gradle build:

- `python3 -B scripts/fabric_port.py routes`: Fabric-only platform profiles plus stage status.
- `python3 -B scripts/fabric_port.py inspect --src INPUT`: read-only source discovery, not route eligibility.
- `python3 -B scripts/fabric_port.py plan --src INPUT --to VERSION --lock SDK.json`: actual source prepare in memory, no files.
- `python3 -B scripts/fabric_port.py port --src INPUT --to VERSION --lock SDK.json --out NEW_DIR`: write new source output.
- `python3 -B scripts/fabric_port.py chain --src INPUT --lock SDK.json --out NEW_DIR`: two source projections only.
- `python3 -B -m unittest discover -s scripts/fabric_tests`: Fabric producer regression only.

Second-hop `plan` and `port` require `--original` and exact replay of the first-hop source. A source receipt does not prove
an actual JAR was built. Use each application's authentic pinned Gradle project/wrapper and verify the primary JAR before any
same-JAR runtime, headless GameTest or strict acceptance. None of those stages are run by this source producer.
Bare commands keep their previous source-only contract. To separately require and verify first-hop build evidence
before producing second-hop source, use the [opt-in handoff](HANDOFF.md).

The conservative rule accepts only the certified minimal Java/Loom shape and common/dedicated-server public
Loader initializer declarations with empty bodies. It preserves the Java and its environment selection. Unknown Mixin,
namespace or additional dependencies fail closed. Existing reviewed outputs under `scripts/fabric_review_fixtures` are
expected examples only, not rule packs or backend production code. No mod identity or source hash enables any producer rule.

# Forge 1.19.2 to Forge 1.18.2 static audit

## Shared Gradle parser (P1.01)

Merged `origin/main` (`204df36d1330e6ded8d5e13ad9899b5e4c20370a`) and integrated
the shared `com.modporter.core.pipeline.GradleDslParser` across:
- `Forge1192BuildSyntax.kt` (fail-closed `GradleDslParser.parse` balance checks,
  `GradleDslParser.maskCode` unproved `accessTransformer` scan, `GradleDslParser.applyEdits`,
  plus Groovy conversion AST verification for path declarations and plugin-proven publishing blocks).
- `Forge1192BackportJavaLayout.kt` (`settingsSubprojects` and `sourceRoots` backed by
  `GradleDslParser.parse(..., GradleDslDialect.GROOVY)` with owner chains and no hand-rolled brace stacks).
- `Forge1192ToForge1182GradleBuildPass.kt` (`adaptConfigTimeResourceCopyTasks` backed by
  `GradleDslParser.parse` block discovery and `GradleDslParser.applyEdits`).

## Acceptance boundary

**Linux Candidate Verified (pending final Windows Client Strict)** — `LINUX_JVM_PENDING`
cleared on Linux JVM (`mp-fleet-3`):
- `python3 -B scripts/rules.py check`: PASS (`registered=17`, `contracts=1007`).
- `python3 -B scripts/check_components.py --base all` + 44 core Python ZIP/component tests + `test_smoke_runner.py`: PASS.
- `:backend-forge-1192-to-1182:test`: **32/32 PASS** (`Forge1192SoundnessTest` 7/7,
  `Forge1192ToForge1182RuleContractsTest` 18/18, `Forge1192TransactionTest` 7/7).
- Affected core `:test` (`TransactionalPortTest`, `GradleDslParserTest`, `ProjectTransactionTest`, `ReportGeneratorTest`): **24/24 PASS**.
- Raw `:componentZip` (`modporter-0.5.21-components.zip`, SHA-256 `bd7c8a876e2b60c6d97d6007c7acc6570f98c77d6edbad6480ed79d70697e71b`)
  unpacked directly via `zip_consumer.extract` with zero `all.jar`, zero user `--sdk-lock`, and zero post-unzip JAR substitution.
- Cold first-run auto-SDK smoke (`validation/smoke_runner.py`, `sdkMode="zip-first-use"`): PASS
  (`sdkLock` `50275ef83a1dd508d81c4862166a2fa86cf4b658809ddd709100131b13d98fb3`,
  `smoke1192-1.0.0.jar` `8d8584e44dc8aa9e701ffcfa01d707825ca1a5c0b16bfb9782445341aaa58f05`).
- Real-mod zero-lock conversion + Gradle 1.18.2 build + Dual-Boot Dedicated Server (Boot #1 + Boot #2 + `verified-upstream-and-vanilla.v2` log audit):
  5/5 PASS (`ironchest`, `torchmaster`, `eyesinthedarkness`, `configured`, `catalogue`) plus 6/6 explicit zero-write refusal suite PASS (`prettypipes`, `theoneprobe`, `elevatormod`, `farmersdelight`, `deeperanddarker`, `curios`).
- Final Windows GPU Client Strict acceptance remains pending.

The transaction rejects linked inputs and unsupported path expressions.
A blocking result publishes no files. Separate output must be absent or empty.
In-place publication replaces changed files and adds new ones, leaving generated
directories alone. Publication requires atomic moves on the destination filesystem.
An incomplete rollback preserves the transaction directory and its backup tree.

Constructor calls requiring an unproved argument removal, conditional datagen
registration and explicit five-argument model layers are refused. Platform
dependency ranges are checked against the route profiles. Unsupported or
ambiguous metadata requires review.

## Producer binding (P2.03)

Fresh Linux producer `modporter-0.5.21-components.zip`
(`bd7c8a876e2b60c6d97d6007c7acc6570f98c77d6edbad6480ed79d70697e71b`) binds the
current zero-lock source, auto-prepared SDK lock, reports, dual-boot server summaries,
and candidate JAR digests. Windows GPU Client Strict remains a separate final gate.

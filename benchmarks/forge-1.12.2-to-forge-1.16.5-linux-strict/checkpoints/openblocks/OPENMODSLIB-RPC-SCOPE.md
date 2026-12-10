# OpenModsLib owner-side RPC thread fidelity

Benchmark-only MIT source, under accompanying OPENMODSLIB-LICENSE. Preserve the old lock/thread behavior by copying inbound payload ownership and running target decode and invocation on the native receiving game thread. This narrow patch passed author-base apply and syntax-only JDK8 checks. It has not been tested through a live client, native complete compile or persisted world. No game binaries/assets in this checkpoint and no ModPorter production rule.

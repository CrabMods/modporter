# ForgeGradle JavaExec closure gate (private review)

The guard observes the actual ForgeGradle launcher after it has formed the
native JavaExec arguments and immediately before the JVM starts. The operator
chooses the guard, resolver and approved SHA outside the project and launches
through a protected runner. Treat Gradle scripts and subprocess classpath as
code; use a dedicated or isolated build identity for untrusted projects.

The first phase uses a capture-only JVM argument provider and an intentionally
invalid fallback JVM agent. The agent is absent; even if the interception is
not reached, it cannot silently start the normal program. The capture-only
positive is an intentional prelaunch interruption, **not** a native pass.
The guard mode has no sentinel and lets the JVM proceed only after re-hashing
the complete resolved Gradle JavaExec closure against the deployment-approved
SHA. The receiver is matched against the selected physical owner directory.
Only that managed output value is normalized; no proxy, launcher path or class
order is discarded. Accepted and rejected captures keep their raw argv.

The closure records ordinary classpath, module path, the Forge legacy
classpath-file bytes plus its ordered contents, Forge module source directories,
launcher executable/JDK module image and release, aliases and physical files,
and the exact official asset index and referenced asset objects. Native path
arguments explicitly selected by the JVM are measured if present. Unknown
agents, boot/module override inputs, ambient JVM injection, archive
Manifest Class-Path, missing files, and escaping symlinks are refused. The OS
kernel/runtime itself is part of the trusted deployment, not a JavaExec
classpath artifact; this does not claim to attest the host image.

Keep source/publisher roots and verifier code immutable during the launch.
The re-hash is not a sandbox against a malicious same-UID process racing the
operator. Runtime and signature retention must remain separate. Never issue
a receipt from a self-authored project JSON or substitute the configured SHA
for an observed closure.

# Fabric 1.19.2 to 1.18.2 verification

The shared Gradle parser gate remains open (P1.01). Neither the common base
`e98de8eb9` nor the reviewed route commit `c299bd695` contains a declaration
or reference to `GradleDslParser` under `src/main`. Check either revision with
`git grep -n GradleDslParser <revision> -- src/main`. Both searches returned
status 1 with no matches.

The backend uses its own `Fabric1192GradleDsl` for build inspection and
dependency edits. The scoped dependency tests cover this implementation.
The shared-parser gate requires integration and verification on a revision
that provides that API.

Run the archive controls without building a mod using
`python -B -m unittest discover -s backends/fabric-1.19.2-to-fabric-1.18.2/validation -p test_smoke_runner.py`.
The smoke runner derives the expected mod identity and entrypoint classes
from the source descriptor and the archive name from Gradle properties.
It refuses an unproved archive identity. These checks do not exercise the
loader, Kotlin passes, or Strict scenarios.

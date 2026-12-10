# Fabric source metadata advisories

The two-hop Fabric source route can retain one bounded map each of authored
`recommends` and `conflicts`, using only the literal `"*"` predicate on
distinct optional third-party IDs. Recommendation still means a missing
recommended mod may produce a Loader warning; conflict still means a
matching installed mod may produce a Loader warning. Either can be absent
from the chosen runtime without blocking source translation or installing
or enabling anything. Neither is rewritten into `depends` or `breaks`.
Range/alternative predicates, overlaps and other forms are outside scope.

The existing optional H1 artifact handoff verifies the exact retained
runtime metadata projection. This does not run the Loader solver or
change native warnings, warning classification, or strict acceptance.
Any genuine functional warning still receives the same strict treatment.
No supported mod, feature or candidate-specific exception is hardcoded.

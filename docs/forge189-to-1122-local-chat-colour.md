# Locally owned translation colour

The explicit `forge1122-typed-local-chat-colour-v1` selects the existing fixed 1.8.9 SDK and 1.12.2 named compiler projection. It does not change any default pass and cannot use a shared runtime.

This route only admits a fresh local native translation component, constructed from a literal key with zero translation arguments or one exact primitive int. It migrates the direct stock style getter and a discarded-result setter for the verified red and dark-green constants, together with a primitive boolean comparison of the same component's native colour. It does not insert a style copy or alter argument evaluation. Both compilers attribute the exact local allocation, setter, and comparison.

The component and style cannot escape. Borrowing, returning or capturing the component, chained click events, other formatting operations, and nominal uses elsewhere in the source are not admitted. A separate native JSON observation helps establish the behaviour of these colour constants, but the rule does not migrate serialization, messages, localization or network calls.

# Forge 1.8.9 → 1.12.2: native command callback bridge

Select `forge1122-typed-native-command-callback-bridge-v1` through the usual
three-line `--route-rule-inputs` file: selector, exact source Forge 2318
compiler SDK and exact target Forge 2859 compiler SDK. The pinned compiler
inputs are documented in [the stock hit snapshot](forge189-to-1122-typed-mouse-hit-block-snapshot.md).
This selector neither chooses a compatibility runtime nor changes the default
route.

Only an explicitly `final` class directly extending the native
`CommandBase` qualifies. Constructor visibility does not qualify a non-final
class. An earlier subclass could already own a method named like the target
permission callback, so relying on an in-source search for subclasses would
not prove that old authorization remains intact.

The rule keeps the authored public `getCommandName`, `getCommandUsage`, and
`processCommand` methods and bodies. The new native `ICommand.getName`,
`getUsage`, and `execute` overrides call the corresponding retained method
once. If the final class explicitly overrides the old permission or alias
method, the target slot calls that same method once. Otherwise the verified
stock inherited behavior is left intact. The target supplies its actual
server context; the bridge never fabricates a server, changes the
permission result, or copies argument objects. Other annotations, competing
target callbacks, custom tab-completion callbacks, reflection-observed method
sets, and changes requiring more than one guarded Java unit remain outside
this profile.

The old native handler and Forge 2859 dedicated target both returned
`0,1,0` for denial, successful execution and wrong usage, for each of the
stock inherited and explicit authored permission paths. The explicit old
denial still vetoed a caller the stock permission would have allowed, and
its old allowed path succeeded without consulting the stock permission.
The real target also verified the alias registration, caller and arguments,
and exact usage message. The normalized native witness SHA-256 is
`6c0591d62e2d32883224f67a71388c7c3f559d3d422d10456edad3497dbb11ec`.

This is a scoped source bridge, not an acceptance of whole authored
commands, complete external binaries, or other command lifecycle behavior.

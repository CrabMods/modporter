# JavaFML-bound equipment state

The explicit source profile `forge-native-java-state-package-v1` uses
the same seventeen ordered compiler inputs as the equipped-state graph,
followed by the Forge 40.3.0 JavaFML language provider. A loose project,
plain slot marker or default migration does not select this proof.

## Owner and data

Both physical old compilers and the stock target must bind the same
single JavaFML owner. Its final literal string is the only field. The
constructor registers the bound configuration specifications directly,
once per slot, on the current mod context, then subscribes exactly one
private listener on the active Java mod bus. The listener tests the
configuration's owner ID, refreshes the exact static index once and
then, if applicable, copies each bound boolean module setting directly.
The owner, descriptor and language namespace must agree.

This restriction is intentional. File watchers can deliver extra reload
notifications around unload. Do not translate a counter, second callback,
arbitrary call or extra observable effect as though the total notification
count were portable. Such a source must remain intact, including its
metadata, when it fails the gate. Do not suppress an event, cache a
configuration, move a refresh to the test host or delete a source feature.
Only the settled configuration and index reads, not callback timing or
object identity across reloads, are in scope.

## Publication

The route previews the existing language-only stage and independently
matches that exact preview. Report the metadata edit under
`forge-bound-language-pack-format`, not the Java ID. The final gate
owns both sets of edits. It rechecks the marker, dependencies, complete
source map, original descriptor and every translation before replacing
anything and before releasing rollback copies. Reject mixed source and
metadata generations. The direct writer cannot bypass the route. As in
the other joint profiles this is rollback on detected failure, not
atomic cross-file visibility, crash safety or a locking protocol.

To run `Forge1165StatePackageTest`, set
`modporter.equippedPackage.marker` to the complete profile file. Include
a clean rerun, the observable callback rejection, stale inputs, the
failing final metadata replacement and an intervening language edit.
The package deliberately does not cover extra mod initialization,
other resource roles, external consumers, persistence or a complete
game session.

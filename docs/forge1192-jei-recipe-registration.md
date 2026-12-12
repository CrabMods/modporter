# Forge JEI: closed recipe registration

The ordinary opt-in `forge-typed-jei-closed-recipe-registration` verifies an
entire Java plugin and category cohort. It composes [category identity](forge1192-jei-recipe-identity.md),
[ingredient aliases](forge1192-jei-ingredient-aliases.md) and [static
resource keys](forge1192-static-resource-keys.md) on the same snapshot,
with one atomic write per changed file. It does not remove a plugin,
category, getter, recipe, failed input, slot, or ingredient.

## Why the key and order matter

With the original JEI 9.7.0.195 implementation a recipe collection is
looked up by ResourceLocation. JEI 11.81.0.1103 keys also include the exact
recipe class. In the real managers a list declared as List<CharSequence>
containing only strings registered under a String category in the old API.
Giving that list a CharSequence.class key on the target threw
IllegalStateException. The original category and its key, not a guessed
element type, decide the new call.

The arguments also swap roles. Instead of moving a potentially throwing
list supplier after the key, the rule evaluates the original list once in a
fresh block before constructing a typed key:

```java
listener.addRecipes(Data.values(), Display.ID);
// →
{
    final var modporter$recipes = Data.values();
    listener.addRecipes(new mezz.jei.api.recipe.RecipeType<>(Display.ID, java.lang.String.class), modporter$recipes);
}
```

Each receiver is the direct, unchanged native callback parameter. The
temporary cannot collide with an existing name; multiple calls stay in
order. The postimage must preserve the original supplier, list type, key
declaration, category, dimensions and callback. Nested and unrelated
expressions are still attributed; a generated node is exempt only from
the old-call comparison and is checked by the corresponding target proof.

## Admission

* A direct annotated, public final IModPlugin with stock callback
  signatures must register each closed category exactly once. The graph
  cannot define a competing registration implementation, call the plugin
  lifecycle itself, or have leftover free registration calls.
* Category UID and class getters must be direct, pure and consistent with a
  unique static final resource field and exact payload. Width and height
  must already be positive literals. No dimensions are invented. The
  target rejected a null background without explicit dimensions even
  though the original category registered.
* Use the native default isHandled. With an authored observer the original
  manager called it once per input and the target twice; an empty list
  also changed the count of identity getter reads from two to zero.
* Each list must be returned directly by an unambiguous, static, no-argument
  Java supplier, using a typed List.of or List.copyOf. The declared
  element is the exact registered payload: a string, boxed primitive or
  record of those values and primitive fields with no custom equality,
  hashing or string conversion. Exposed mutable lists, unproved layouts,
  other key expressions and incomplete plugin graphs stay on hold.

This profile is for the stock JEI lifecycle, not arbitrary third-party
implementations of the old interface. It cannot certify external
out-of-tree callers, plugin discovery, visual layout or a game session.

## Run and verification

Prepare the exact seven old and eight target compiler roles from the
ingredient guide with `--profile jei-ingredients`. Supply only
`modporter.forge1182.jeiRecipeRegistrationEvidence`, using the same four
tab-separated digest and absolute manifest path fields. The registration
profile already includes the other three rules. It is off by default.
JUnit uses the ingredient profile manifest properties.

Two independent categories and three registrations across seven source
files needed nine edits in four files. The old and new programs were
compiled with JDK 17 and tested with genuine JEI RecipeCategoryRegistration,
RecipeManagerInternal, RecipeRegistration and getRecipesStream. The 72
ordered cases include five throwing supplier positions, repeated recipe
values, integer extremes, a focus check and partial results after failure.
The complete callback and readback traces matched. No fake SDK or
reflective bridge was used. An incomplete real author graph with the
legacy ingredient layout remained unmodified; it is not a whole-mod pass.


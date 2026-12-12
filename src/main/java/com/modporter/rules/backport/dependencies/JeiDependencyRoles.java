package com.modporter.rules.backport.dependencies;

import java.util.*;

/** Typed dependency graph contract. The Gradle source recognizer supplies only active,
 * owner-resolved calls, not text from comments; this class does not edit a project.
 * This proof must be combined with a successful consumer compile and old runtime receipt.
 */
public final class JeiDependencyRoles {
  public enum Scope { COMPILE_ONLY, COMPILE_AND_DEV_RUNTIME, RUNTIME_ONLY }
  public record Edge(String group,String artifact,String version,Scope scope) {}
  public record Transition(List<Edge> before,List<Edge> after,List<Edge> requiredRuntime, List<String> errors) {}
  private JeiDependencyRoles(){}
  private static final String JEI="mezz.jei";
  private static final String OLD="15.20.0.106", TARGET="11.81.0.1103";
  private static final List<Edge> ORIGINAL=edges("1.20.1",OLD), TARGET_EDGES=edges("1.19.2",TARGET);

  private static List<Edge> edges(String mc,String version){
    return List.of(
      new Edge(JEI,"jei-"+mc+"-common-api",version,Scope.COMPILE_ONLY),
      new Edge(JEI,"jei-"+mc+"-forge-api",version,Scope.COMPILE_ONLY),
      new Edge(JEI,"jei-"+mc+"-forge",version,Scope.COMPILE_AND_DEV_RUNTIME));
  }
  public static Transition plan(List<Edge> activeJeiEdges){
    var original=List.copyOf(activeJeiEdges);
    if (original.size()!=ORIGINAL.size() || !Set.copyOf(original).equals(Set.copyOf(ORIGINAL)))
      return new Transition(original,List.of(),List.of(),List.of("Unexpected active JEI bind, mixed release or dependency scope; no substitution plan"));
    return new Transition(original,TARGET_EDGES,requiredRuntime(TARGET_EDGES),List.of());
  }

  /** Resolve only an exact native target graph. No propagation to the
   * consumer's own metadata, compilation or distributed artifact. */
  public static List<Edge> requiredRuntime(List<Edge> graph) {
    List<Edge> active=List.copyOf(graph);
    Set<Edge> unique=Set.copyOf(active);
    List<Edge> api=TARGET_EDGES.subList(0,2);
    if (active.size()!=unique.size() || !unique.containsAll(api))
      throw new IllegalArgumentException("Missing or duplicated target JEI API edge");
    if (active.size()==2) return List.of();
    var runtime=new Edge(JEI,"jei-1.19.2-forge",TARGET,Scope.RUNTIME_ONLY);
    if (active.size()!=3 || !(unique.contains(TARGET_EDGES.get(2)) || unique.contains(runtime)))
      throw new IllegalArgumentException("Unverified target JEI runtime edge");
    // 11.81.0.1103's own mods.toml: mandatory BOTH [0.6.10,1.0.0).
    // mezz_config_gui, by contrast, is optional and client-only.
    return List.of(new Edge("net.mezzdev.config","mezz_config-1.19.2-forge","0.7.1",Scope.RUNTIME_ONLY));
  }
}

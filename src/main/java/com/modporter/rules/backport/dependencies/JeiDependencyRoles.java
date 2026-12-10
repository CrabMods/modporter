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
    // Third-party mod remains optional from the consumer mod's metadata point of view.
    // This is the mandatory dependency *of the real optional target release*, when installed.
    var closure=List.of(new Edge("net.mezzdev.config","mezz_config-1.19.2-forge","0.7.1",Scope.RUNTIME_ONLY));
    return new Transition(original,TARGET_EDGES,closure,List.of());
  }
}

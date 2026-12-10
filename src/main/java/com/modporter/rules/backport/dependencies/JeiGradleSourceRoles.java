package com.modporter.rules.backport.dependencies;

import java.util.*;
import java.util.regex.Pattern;

/** Literal Groovy dependency shape; native APIs and runtime closure are verified separately. */
public final class JeiGradleSourceRoles {
 private static final Pattern LINE=Pattern.compile(
  "(?m)^[ \\t]*(runtimeOnly[ \\t]+)?compileOnly\\([ \\t]*fg\\.deobf\\([ \\t]*\"mezz\\.jei:jei-\\$\\{(mc_version|mcversion|minecraft_version)}-(common-api|forge-api|forge):\\$\\{project\\.jei_version}\"[ \\t]*\\)[ \\t]*\\)[ \\t]*(?=\\r?$)");
 private static final Pattern VAL=Pattern.compile("(?m)^([ \\t]*jei_version[ \\t]*=[ \\t]*)([0-9.]+)[ \\t]*(?=\\r?$)");
 private static final Pattern KEY=Pattern.compile("(?m)^[ \\t]*jei_version(?:[ \\t]*[:=]|[ \\t]+|(?=\\r?$))");
 private JeiGradleSourceRoles(){}
 public static boolean candidate(String properties){
   return VAL.matcher(properties).results().anyMatch(m->m.group(2).equals("15.20.0.106"));
 }
 public static String retarget(String beforeBuild,String beforeProperties,String plannedBuild,String plannedProperties){
  var source=edges(beforeBuild,beforeProperties,"1.20.1","15.20.0.106");
  var transition=JeiDependencyRoles.plan(source);
  if(!transition.errors().isEmpty())throw new IllegalArgumentException(transition.errors().get(0));
  var value=VAL.matcher(plannedProperties);
  require(KEY.matcher(plannedProperties).results().count()==1&&value.find()&&value.group(2).equals("15.20.0.106"),"JEI source property changed or ambiguous");
  int a=value.start(2),b=value.end(2);
  var p=plannedProperties.substring(0,a)+"11.81.0.1103"+plannedProperties.substring(b);
  var target=edges(plannedBuild,p,"1.19.2","11.81.0.1103");
  require(new HashSet<>(target).equals(new HashSet<>(transition.after())),"Target dependency shape changed");
  return p;
 }
 /** Exact unchanged graph on repeated runs or for downstream pin validation. */
 public static boolean isExactTarget(String build,String props){
  try {
   var found=edges(build,props,"1.19.2","11.81.0.1103");
   var out=new HashSet<>(found);
   return found.size()==3&&out.size()==3&&out.containsAll(List.of(
      new JeiDependencyRoles.Edge("mezz.jei","jei-1.19.2-common-api","11.81.0.1103",JeiDependencyRoles.Scope.COMPILE_ONLY),
      new JeiDependencyRoles.Edge("mezz.jei","jei-1.19.2-forge-api","11.81.0.1103",JeiDependencyRoles.Scope.COMPILE_ONLY),
      new JeiDependencyRoles.Edge("mezz.jei","jei-1.19.2-forge","11.81.0.1103",JeiDependencyRoles.Scope.COMPILE_AND_DEV_RUNTIME)));
  }catch(IllegalArgumentException e){return false;}
 }
 private static List<JeiDependencyRoles.Edge> edges(String build,String props,String mc,String v){
  require(KEY.matcher(props).results().count()==1,"Ambiguous JEI property");
  var values=VAL.matcher(props); require(values.find()&&values.group(2).equals(v),"Unexpected JEI release");
  var active=HistoricalForgeOwner.commentsMasked(build);
  var matches=LINE.matcher(active);
  var result=new ArrayList<JeiDependencyRoles.Edge>();
  var owners=new HashSet<String>();
  while(matches.find()){
   HistoricalForgeOwner.mustScope(active,matches.start(),"dependencies");
   var varName=matches.group(2);owners.add(varName);
   require(Pattern.compile("(?m)^[ \\t]*"+Pattern.quote(varName)+"[ \\t]*=[ \\t]*"+Pattern.quote(mc)+"[ \\t]*(?=\\r?$)")
     .matcher(props).results().count()==1,"Unproved JEI Minecraft property");
   result.add(new JeiDependencyRoles.Edge("mezz.jei","jei-"+mc+"-"+matches.group(3),v,matches.group(1)==null?
      JeiDependencyRoles.Scope.COMPILE_ONLY:JeiDependencyRoles.Scope.COMPILE_AND_DEV_RUNTIME));
  }
  require(result.size()==3&&owners.size()==1&&Pattern.compile("mezz\\.jei:").matcher(active).results().count()==3
    &&Pattern.compile("\\bjei_version\\b").matcher(active).results().count()==3,
    "Unexpected active JEI dependency scope/coordinate");
  return result;
 }
 private static void require(boolean b,String msg){if(!b)throw new IllegalArgumentException(msg);}
}

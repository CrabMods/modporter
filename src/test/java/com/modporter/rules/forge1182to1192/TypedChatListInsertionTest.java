package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.io.*;
import java.net.URI;
import java.util.*;
import javax.tools.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TypedChatListInsertionTest {
    @Test void authoredSameNameConstructorCannotBecomeAStockFactory() throws Exception {
        var authored=Map.of(
            "net/minecraft/network/chat/Component","package net.minecraft.network.chat; public interface Component {}",
            "net/minecraft/network/chat/TextComponent","package net.minecraft.network.chat; public class TextComponent implements Component {public TextComponent(String s){}}",
            "Use","import java.util.List; import net.minecraft.network.chat.*; class Use { void use(List<Component>x){x.add(new TextComponent(\"x\"));}}");
        assertTrue(inspect(authored,"Use",null).edits().isEmpty());
    }

    @Test void optionalPinnedCompilerFixturesAdmitOnlyStockComponentList() throws Exception {
        var oldCp=System.getProperty("modporter.test.namedForge401Classpath");
        var newCp=System.getProperty("modporter.test.namedForge435Classpath");
        assumeTrue(oldCp!=null&&newCp!=null,"Run pinned SDK compiler/serializer replay separately");
        var prefix="import net.minecraft.network.chat.*; import java.util.List; ";
        var ok=prefix+"class Use { String use(String k){final List<Component>x=new java.util.ArrayList<>();x.add(new TextComponent(\"Ω\"));x.add(new TranslatableComponent(k).setStyle(Style.EMPTY.withBold(true)));return Component.Serializer.toJson(x.get(0))+Component.Serializer.toJson(x.get(1));}}";
        var edits=inspect(Map.of("Use",ok),"Use",oldCp).edits();
        assertEquals(2,edits.size());
        var moved=new StringBuilder(ok);
        for(var e:edits.stream().sorted(Comparator.comparingInt(TypedChatListInsertion.Edit::start).reversed()).toList()){
            assertEquals(e.before(),moved.substring(e.start(),e.end()));
            moved.replace(e.start(),e.end(),e.after());
        }
        assertEquals(1,targetClasses("Use",moved.toString(),newCp));
        for(var source:List.of(
                prefix+"class Use { void use(List<FormattedText>x){x.add(new TextComponent(\"x\"));}}",
                prefix+"class Use { void use(List<Component>x){x.add(new TranslatableComponent(\"x\",\"arg\"));}}",
                prefix+"class Use { int net; void use(List<Component>x){x.add(new TextComponent(\"x\"));}}",
                prefix+"class Use { void use(){var c=new TextComponent(\"x\");}}",
                prefix+"class Use { String use(List<Component>x){x.add(new TextComponent(\"x\"));return Component.Serializer.toJson(x.get(0));}}",
                prefix+"class Use { List<Component> use(){final List<Component>x=new java.util.ArrayList<>();x.add(new TextComponent(\"x\"));return x;}}",
                prefix+"class Use { String use(){final List<Component>x=new java.util.ArrayList<>();x.add(new TextComponent(\"x\"));return x.get(0).getClass().getName();}}",
                prefix+"class Use { String use(Style variable){final List<Component>x=new java.util.ArrayList<>();x.add(new TextComponent(\"x\").setStyle(variable));return Component.Serializer.toJson(x.get(0));}}",
                prefix+"class Use { String read(){return \"x\";} String use(){final List<Component>x=new java.util.ArrayList<>();x.add(new TextComponent(read()));return Component.Serializer.toJson(x.get(0));}}")){
            assertTrue(inspect(Map.of("Use",source),"Use",oldCp).edits().isEmpty(),source);
        }
        var foreign=Map.of(
          "foreign/List","package foreign; public class List<T> {public boolean add(T value){return true;}}",
          "Use","import net.minecraft.network.chat.*; import foreign.List; class Use {void use(List<Component>x){x.add(new TextComponent(\"x\"));}}");
        assertTrue(inspect(foreign,"Use",oldCp).edits().isEmpty());
    }

    private static TypedChatListInsertion.Plan inspect(Map<String,String> authored,String path,String cp)throws Exception{
        var c=ToolProvider.getSystemJavaCompiler();
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=c.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            var task=(JavacTask)c.getTask(null,fm,diagnostics,args(cp),null,
                    authored.entrySet().stream().map(e->file(e.getKey(),e.getValue())).toList());
            var units=new ArrayList<CompilationUnitTree>();task.parse().forEach(units::add);task.analyze();
            assertFalse(diagnostics.getDiagnostics().stream().anyMatch(d->d.getKind()==Diagnostic.Kind.ERROR),
                    ()->diagnostics.getDiagnostics().toString());
            var unit=units.stream().filter(x->x.getSourceFile().toUri().getPath().equals("/"+path+".java")).findFirst().orElseThrow();
            return TypedChatListInsertion.inspect(Trees.instance(task),task.getElements(),unit,authored.get(path));
        }
    }
    private static int targetClasses(String path,String source,String cp)throws Exception{
        var c=ToolProvider.getSystemJavaCompiler();
        var d=new DiagnosticCollector<JavaFileObject>();
        var count=new int[1];
        try(var fm=new ForwardingJavaFileManager<StandardJavaFileManager>(c.getStandardFileManager(d,Locale.ROOT,null)){
            @Override public JavaFileObject getJavaFileForOutput(JavaFileManager.Location loc,String name,JavaFileObject.Kind kind,FileObject sibling){
                return new SimpleJavaFileObject(URI.create("memory:///"+name.replace('.','/')+kind.extension),kind){
                    @Override public OutputStream openOutputStream(){count[0]++;return new ByteArrayOutputStream();}
                };
            }
        }){
            assertTrue(c.getTask(null,fm,d,args(cp),null,List.of(file(path,source))).call(),()->d.getDiagnostics().toString());
        }
        return count[0];
    }
    private static List<String> args(String cp) {
        return cp==null?List.of("-proc:none","--release","17"):
            List.of("-proc:none","--release","17","-classpath",cp);
    }
    private static SimpleJavaFileObject file(String path,String text){
        return new SimpleJavaFileObject(URI.create("memory:///"+path+".java"),JavaFileObject.Kind.SOURCE){
            @Override public CharSequence getCharContent(boolean ignored){return text;}
        };
    }
}

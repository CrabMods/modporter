package com.modporter.rules

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612AttributeComputationsTest {
    @TempDir lateinit var temp:Path
    @Test fun `actual generated computation keeps cross attribute order slot filtering floating boundaries and null semantics`() {
        val files=mapOf(
            "net/minecraft/world/entity/EquipmentSlot.java" to "package net.minecraft.world.entity; public enum EquipmentSlot {MAINHAND,OFFHAND}",
            "net/minecraft/world/item/component/ItemAttributeModifiers.java" to """
                package net.minecraft.world.item.component;
                public record ItemAttributeModifiers(java.util.List<Entry> modifiers) {
                    public enum Operation {ADD_VALUE,ADD_MULTIPLIED_BASE,ADD_MULTIPLIED_TOTAL}
                    public record Modifier(double amount,Operation operation) {}
                    public record Slot(boolean main) {public boolean test(net.minecraft.world.entity.EquipmentSlot slot){return main==(slot==net.minecraft.world.entity.EquipmentSlot.MAINHAND);}}
                    public record Entry(String attribute,Modifier modifier,Slot slot) {}
                }
            """,
            "probe/Driver.java" to """
                package probe;
                import java.util.*;import net.minecraft.world.item.component.ItemAttributeModifiers;import net.minecraft.world.item.component.ItemAttributeModifiers.*;import net.minecraft.world.entity.EquipmentSlot;
                public class Driver {
                    static double source(ItemAttributeModifiers data,double base,EquipmentSlot slot) {
                        double result=base;
                        for(Entry entry:data.modifiers())if(entry.slot().test(slot)){
                            double n=entry.modifier().amount();
                            if(entry.modifier().operation()==Operation.ADD_VALUE)result=result+n;
                            else if(entry.modifier().operation()==Operation.ADD_MULTIPLIED_BASE)result=result+n*base;
                            else result=result+n*result;
                        }
                        return result;
                    }
                    public static void run() {
                        var entries=List.of(new Entry("attack",new Modifier(2,Operation.ADD_VALUE),new Slot(true)),new Entry("speed",new Modifier(0.5,Operation.ADD_MULTIPLIED_TOTAL),new Slot(true)),new Entry("other",new Modifier(3,Operation.ADD_MULTIPLIED_BASE),new Slot(true)),new Entry("offhand",new Modifier(100,Operation.ADD_VALUE),new Slot(false)));
                        int cases=0;
                        for(double base:new double[]{0,-0.0,1,-3,Double.MIN_VALUE,Double.MAX_VALUE,Double.NaN,Double.POSITIVE_INFINITY})for(EquipmentSlot slot:EquipmentSlot.values())for(int order=0;order<2;order++) {
                            var list=new ArrayList<>(entries);if(order==1)Collections.reverse(list);var data=new ItemAttributeModifiers(list);
                            double expected=source(data,base,slot),actual=LegacyAttributeComputations.compute(data,base,slot);
                            if(Double.doubleToLongBits(expected)!=Double.doubleToLongBits(actual))throw new AssertionError(expected+" != "+actual);cases++;
                        }
                        if(LegacyAttributeComputations.compute(new ItemAttributeModifiers(entries),1,EquipmentSlot.MAINHAND)!=7.5)throw new AssertionError("all attributes, source order");
                        try{LegacyAttributeComputations.compute(null,0,EquipmentSlot.MAINHAND);throw new AssertionError("null");}catch(NullPointerException expected){}
                        if(cases!=32)throw new AssertionError("case count");
                    }
                }
            """
        ).toMutableMap()
        files["probe/LegacyAttributeComputations.java"]=javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyAttributeComputations.java.template")!!.bufferedReader().use{it.readText()}.replace("@PACKAGE@","probe")
        val paths=files.map{(name,text)->temp.resolve(name).also{it.parent.createDirectories();it.writeText(text.trimIndent())}.toString()}
        val classes=temp.resolve("classes").createDirectories();val output=java.io.ByteArrayOutputStream()
        assertEquals(0,assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null,output,output,*(listOf("-proc:none","-d",classes.toString())+paths).toTypedArray()),output.toString())
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()),null).use{it.loadClass("probe.Driver").getMethod("run").invoke(null)}
    }
}

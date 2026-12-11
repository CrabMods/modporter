package com.modporter.rules.forge1122to1165

import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.Opcode
import javassist.bytecode.SignatureAttribute
import java.io.DataInputStream
import java.nio.file.Path
import java.util.jar.Attributes
import java.util.jar.JarFile

/** Independent scope proof for the three pinned native implementations, preserving Gson overload and IO behavior. */
internal object JsonUtilsNativePairAbi {
    private const val GSON="Lcom/google/gson/Gson;"
    private const val RESULT=")Ljava/lang/Object;"
    internal const val READER="(${GSON}Ljava/io/Reader;Ljava/lang/Class;Z${RESULT}"
    internal const val STRING="(${GSON}Ljava/lang/String;Ljava/lang/Class;Z${RESULT}"
    internal const val DEFAULT="(${GSON}Ljava/lang/String;Ljava/lang/Class;${RESULT}"
    private val descriptors=listOf(READER,STRING,DEFAULT)

    fun verify(old: Path,target: Path) {
        val first=observe(old,"net.minecraft.util.JsonUtils",mapOf(READER to "gsonDeserialize",STRING to "gsonDeserialize",DEFAULT to "gsonDeserialize"))
        val second=observe(target,"net.minecraft.util.JSONUtils",mapOf(READER to "fromJson",STRING to "fromJson",DEFAULT to "fromJson"))
        require(first==second) {"pinned native JsonUtils method bodies and catch semantics differ"}
    }

    private fun observe(path: Path,owner: String,names: Map<String,String>): List<Routine> {
        val entry=owner.replace('.','/')+".class"
        val klass=JarFile(path.toFile()).use {jar->
            require(jar.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)
            require(jar.stream().filter {it.name==entry}.count()==1L)
            jar.getInputStream(jar.getJarEntry(entry)).use {ClassFile(DataInputStream(it))}
        }
        require(klass.name==owner)
        verifyInitialization(klass,owner)
        return descriptors.map {descriptor->
            val method=klass.methods.single {it.descriptor==descriptor && it.name==names.getValue(descriptor)}
            require(method.accessFlags==(AccessFlag.PUBLIC or AccessFlag.STATIC))
            val signature=(method.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature
            require(signature!=null && signature.startsWith("<T:Ljava/lang/Object;>") && signature.endsWith(")TT;") &&
                "Ljava/lang/Class<TT;>;" in signature)
            val code=requireNotNull(method.codeAttribute)
            val instr=code.iterator()
            val pcs=mutableListOf<Int>()
            while(instr.hasNext()) pcs+=instr.next()
            val index=pcs.withIndex().associate{it.value to it.index}+mapOf(code.codeLength to pcs.size)
            val cp=method.constPool
            val catchers=code.exceptionTable
            require(catchers.size()==if(descriptor==READER)1 else 0)
            val catches=(0 until catchers.size()).map{i->
                val type=cp.getClassInfo(catchers.catchType(i))
                require(type=="java.io.IOException")
                Handler(index.getValue(catchers.startPc(i)),index.getValue(catchers.endPc(i)),index.getValue(catchers.handlerPc(i)),type)
            }
            val trace=pcs.mapIndexed {i,pc->
                val op=instr.byteAt(pc)
                when(op) {
                    Opcode.NEW -> {
                        val type=cp.getClassInfo(instr.u16bitAt(pc+1))
                        require(type in allowedObjects)
                        Step(op,listOf(type))
                    }
                    Opcode.INVOKESTATIC,Opcode.INVOKESPECIAL,Opcode.INVOKEVIRTUAL -> {
                        val at=instr.u16bitAt(pc+1)
                        val cls=cp.getMethodrefClassName(at)
                        val label=cp.getMethodrefName(at)
                        val desc=cp.getMethodrefType(at)
                        if(op==Opcode.INVOKESTATIC) {
                            val expected=when(descriptor){STRING->READER;DEFAULT->STRING;else->error("Unproved JsonUtils call")}
                            require(cls==owner && desc==expected && label==names.getValue(desc))
                            Step(op,listOf("<native-owner>","<native-deserializer>",desc))
                        } else {
                            require(Triple(cls,label,desc) in allowedCalls)
                            Step(op,listOf(cls,label,desc))
                        }
                    }
                    in plain -> Step(op,(pc+1 until (pcs.getOrNull(i+1) ?: code.codeLength)).map{instr.byteAt(it).toString()})
                    else -> error("Unproved native JsonUtils opcode: $op")
                }
            }
            require(trace.count {it.code==Opcode.INVOKESTATIC}==if(descriptor==READER)0 else 1)
            require(trace.count {it.code==Opcode.ATHROW}==if(descriptor==READER)1 else 0)
            Routine(signature,trace,catches)
        }
    }

    // New class initializes only its own default Gson (unused by these three methods).
    // Reject added hooks or initializer-dependent behavior, not just method body changes.
    private fun verifyInitialization(klass:ClassFile,owner:String) {
        val initializers=klass.methods.filter {it.name=="<clinit>"}
        if(owner=="net.minecraft.util.JsonUtils") {require(initializers.isEmpty());return}
        val init=initializers.single()
        val code=requireNotNull(init.codeAttribute)
        require(code.codeLength==14 && code.exceptionTable.size()==0)
        val i=code.iterator()
        val pool=init.constPool
        require(i.byteAt(0)==Opcode.NEW && pool.getClassInfo(i.u16bitAt(1))=="com.google.gson.GsonBuilder")
        require(i.byteAt(3)==Opcode.DUP && i.byteAt(4)==Opcode.INVOKESPECIAL && i.byteAt(7)==Opcode.INVOKEVIRTUAL)
        fun called(at:Int,name:String,desc:String) {
            val cp=i.u16bitAt(at)
            require(pool.getMethodrefClassName(cp)=="com.google.gson.GsonBuilder" &&
                pool.getMethodrefName(cp)==name && pool.getMethodrefType(cp)==desc)
        }
        called(5,"<init>","()V")
        called(8,"create","()Lcom/google/gson/Gson;")
        require(i.byteAt(10)==Opcode.PUTSTATIC && i.byteAt(13)==Opcode.RETURN)
        val field=i.u16bitAt(11)
        require(pool.getFieldrefClassName(field)==owner && pool.getFieldrefType(field)=="Lcom/google/gson/Gson;")
        val local=klass.fields.single {it.name==pool.getFieldrefName(field) && it.descriptor=="Lcom/google/gson/Gson;"}
        val mask=AccessFlag.PRIVATE or AccessFlag.STATIC or AccessFlag.FINAL
        require(local.accessFlags and mask == mask)
    }

    private data class Routine(val signature:String,val steps:List<Step>,val handlers:List<Handler>)
    private data class Step(val code:Int,val operands:List<String>)
    private data class Handler(val start:Int,val end:Int,val handler:Int,val type:String)

    private val allowedObjects=setOf("com.google.gson.stream.JsonReader","com.google.gson.JsonParseException","java.io.StringReader")
    private val allowedCalls=setOf(
        Triple("java.io.StringReader","<init>","(Ljava/lang/String;)V"),
        Triple("com.google.gson.stream.JsonReader","<init>","(Ljava/io/Reader;)V"),
        Triple("com.google.gson.stream.JsonReader","setLenient","(Z)V"),
        Triple("com.google.gson.Gson","getAdapter","(Ljava/lang/Class;)Lcom/google/gson/TypeAdapter;"),
        Triple("com.google.gson.TypeAdapter","read","(Lcom/google/gson/stream/JsonReader;)Ljava/lang/Object;"),
        Triple("com.google.gson.JsonParseException","<init>","(Ljava/lang/Throwable;)V"),
    )
    private val plain=setOf(Opcode.ALOAD,Opcode.ALOAD_0,Opcode.ALOAD_1,Opcode.ALOAD_2,Opcode.ILOAD_3,
        Opcode.ASTORE,Opcode.DUP,Opcode.ARETURN,Opcode.ATHROW,Opcode.ICONST_0)
}

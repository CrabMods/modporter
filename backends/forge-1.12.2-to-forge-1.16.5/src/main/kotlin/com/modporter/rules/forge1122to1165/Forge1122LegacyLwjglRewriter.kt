package com.modporter.rules.forge1122to1165

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

/**
 * Generic 1.12.2 (LWJGL 2) -> 1.16.5 (LWJGL 3 / GLFW) compatibility rewriter and zero-reflection
 * helper generator (`Mouse`, `Keyboard`, `Matrix4f`, `Vector3f`, `GLU`, `GLContext`,
 * `ARBBufferObject`, `KHRDebugCallback`, `GL11.glGet*v`, and `GLAllocation.createDirectIntBuffer`).
 */
internal object Forge1122LegacyLwjglRewriter {

    data class Collected(
        val needsLwjglBridge: Boolean,
        val needsAudioBridge: Boolean = false,
    )

    private val bridgeTypes = mapOf(
        "org.lwjgl.input.Mouse" to "ModporterLegacyLwjgl.Mouse",
        "org.lwjgl.input.Keyboard" to "ModporterLegacyLwjgl.Keyboard",
        "org.lwjgl.util.vector.Matrix4f" to "ModporterLegacyLwjgl.Matrix4f",
        "org.lwjgl.util.vector.Vector3f" to "ModporterLegacyLwjgl.Vector3f",
        "org.lwjgl.util.vector.Vector4f" to "ModporterLegacyLwjgl.Vector4f",
        "org.lwjgl.util.vector.Quaternion" to "ModporterLegacyLwjgl.Quaternion",
        "org.lwjgl.util.glu.GLU" to "ModporterLegacyLwjgl.GLU",
        "org.lwjgl.opengl.GLContext" to "ModporterLegacyLwjgl.GLContext",
        "org.lwjgl.opengl.ARBBufferObject" to "ModporterLegacyLwjgl.ARBBufferObject",
        "org.lwjgl.opengl.KHRDebugCallback" to "ModporterLegacyLwjgl.KHRDebugCallback",
        "org.lwjgl.opengl.OpenGLException" to "ModporterLegacyLwjgl.OpenGLException",
        "org.lwjgl.opengl.Util" to "ModporterLegacyLwjgl.Util",
        "org.lwjgl.opengl.Display" to "ModporterLegacyLwjgl.Display",
        "org.lwjgl.util.glu.Sphere" to "ModporterLegacyLwjgl.Sphere",
        "net.minecraft.client.renderer.vertex.VertexBuffer" to "ModporterLegacyLwjgl.VertexBuffer",
        "net.minecraft.client.renderer.VertexBufferUploader" to "ModporterLegacyLwjgl.VertexBufferUploader",
    )

    private val audioBridgeTypes = mapOf(
        "net.minecraft.client.audio.SoundManager" to "ModporterLegacyAudio.SoundManager",
        "paulscode.sound.SoundSystem" to "ModporterLegacyAudio.SoundSystem",
        "paulscode.sound.SoundSystemConfig" to "ModporterLegacyAudio.SoundSystemConfig",
        "paulscode.sound.Library" to "ModporterLegacyAudio.Library",
        "paulscode.sound.Source" to "ModporterLegacyAudio.Source",
        "paulscode.sound.Channel" to "ModporterLegacyAudio.Channel",
        "paulscode.sound.libraries.LibraryLWJGLOpenAL" to "ModporterLegacyAudio.LibraryLWJGLOpenAL",
        "paulscode.sound.libraries.SourceLWJGLOpenAL" to "ModporterLegacyAudio.SourceLWJGLOpenAL",
        "paulscode.sound.libraries.ChannelLWJGLOpenAL" to "ModporterLegacyAudio.ChannelLWJGLOpenAL",
    )

    fun scanProject(units: List<Pair<Path, CompilationUnit>>): Collected {
        var needsLwjgl = false
        var needsAudio = false
        for ((_, cu) in units) {
            if (!needsLwjgl && cu.imports.any {
                    it.nameAsString in bridgeTypes ||
                        it.nameAsString == "net.minecraft.client.renderer.vertex" ||
                        it.nameAsString in setOf(
                            "net.minecraft.client.renderer.OpenGlHelper",
                            "net.minecraft.client.renderer.texture.TextureUtil",
                            "net.minecraft.client.renderer.WorldVertexBufferUploader",
                            "net.minecraft.client.shader.Framebuffer",
                        )
                }
            ) {
                needsLwjgl = true
            }
            if (!needsAudio && (
                    cu.imports.any { it.nameAsString in audioBridgeTypes } ||
                        cu.findAll(FieldAccessExpr::class.java).any { it.nameAsString == "sndManager" }
                    )
            ) {
                needsAudio = true
            }
            if (needsLwjgl && needsAudio) break
        }
        return Collected(needsLwjglBridge = needsLwjgl, needsAudioBridge = needsAudio)
    }

    fun rewriteUnit(
        cu: CompilationUnit,
        metadata: Forge1122ModMetadata,
        collected: Collected,
        sdkContext: Forge1122SdkContext? = null,
    ): Boolean {
        var changed = false
        val localPkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
        val pkg = sdkContext?.bridgePackage("ModporterLegacyLwjgl", localPkg) ?: localPkg
        val audioPkg = sdkContext?.bridgePackage("ModporterLegacyAudio", localPkg) ?: localPkg
        val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")

        // 1. Always upgrade ContextCapabilities -> GLCapabilities and LWJGL 2 GL11/GLAllocation/KHRDebug signatures
        val replacedDirect = LinkedHashMap<String, String>()
        for (imp in cu.imports.toList()) {
            when (imp.nameAsString) {
                "org.lwjgl.opengl.ContextCapabilities" -> {
                    imp.setName("org.lwjgl.opengl.GLCapabilities")
                    replacedDirect["ContextCapabilities"] = "GLCapabilities"
                    changed = true
                }
                else -> if (collected.needsLwjglBridge && imp.nameAsString in bridgeTypes) {
                    val mapped = bridgeTypes.getValue(imp.nameAsString)
                    replacedDirect[imp.name.identifier] = mapped
                    imp.remove()
                    changed = true
                } else if (collected.needsAudioBridge && imp.nameAsString in audioBridgeTypes) {
                    val mapped = audioBridgeTypes.getValue(imp.nameAsString)
                    replacedDirect[imp.name.identifier] = mapped
                    imp.remove()
                    changed = true
                }
            }
        }

        val combinedTypes = buildMap {
            if (collected.needsLwjglBridge) putAll(bridgeTypes)
            if (collected.needsAudioBridge) putAll(audioBridgeTypes)
        }

        if (replacedDirect.isNotEmpty() || combinedTypes.isNotEmpty()) {
            for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                if (t.findCompilationUnit().isEmpty) continue
                val mapped = combinedTypes[t.nameWithScope] ?: if (!t.scope.isPresent) replacedDirect[t.nameAsString] else null
                if (mapped != null && t.nameWithScope != mapped) {
                    t.replace(StaticJavaParser.parseClassOrInterfaceType(mapped))
                    changed = true
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.findCompilationUnit().isEmpty) continue
                val s = fa.scope.toString()
                val mapped = combinedTypes[s] ?: replacedDirect[s]
                if (mapped != null && mapped != s) {
                    fa.setScope(StaticJavaParser.parseExpression(mapped))
                    changed = true
                }
            }
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                val s = call.scope.orElse(null)?.toString() ?: continue
                val mapped = combinedTypes[s] ?: replacedDirect[s]
                if (mapped != null && mapped != s) {
                    call.setScope(StaticJavaParser.parseExpression(mapped))
                    changed = true
                }
            }
            if (replacedDirect.values.any { it.startsWith("ModporterLegacyLwjgl.") } && cuPkg != pkg) {
                cu.addImport("$pkg.ModporterLegacyLwjgl")
            }
            if (replacedDirect.values.any { it.startsWith("ModporterLegacyAudio.") } && cuPkg != audioPkg) {
                cu.addImport("$audioPkg.ModporterLegacyAudio")
            }
        }

        if (collected.needsAudioBridge) {
            fun addAudioImport() {
                if (cuPkg != audioPkg) cu.addImport("$audioPkg.ModporterLegacyAudio")
            }
            fun hasDeclaredTypeInScope(node: com.github.javaparser.ast.Node, ident: String, typeNames: Set<String>): Boolean {
                val md = node.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                if (md != null) {
                    if (md.parameters.any { it.nameAsString == ident && it.typeAsString.substringBefore('<') in typeNames }) return true
                    if (md.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any {
                            it.nameAsString == ident && it.typeAsString.substringBefore('<') in typeNames
                        }
                    ) return true
                }
                val cls = node.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                if (cls != null && cls.fields.any { f ->
                        f.commonType.asString().substringBefore('<') in typeNames &&
                            f.variables.any { it.nameAsString == ident }
                    }
                ) return true
                return false
            }
            val soundEventNames = setOf(
                "SoundLoadEvent", "SoundSetupEvent", "SoundEvent",
                "net.minecraftforge.client.event.sound.SoundLoadEvent",
                "net.minecraftforge.client.event.sound.SoundSetupEvent",
                "net.minecraftforge.client.event.sound.SoundEvent",
            )
            val soundHandlerNames = setOf("SoundHandler", "net.minecraft.client.audio.SoundHandler")
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.findCompilationUnit().isEmpty) continue
                if (fa.nameAsString == "sndManager") {
                    val sc = fa.scope.toString()
                    val scIdent = (fa.scope as? com.github.javaparser.ast.expr.NameExpr)?.nameAsString
                    val resolvedType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    if (resolvedType == "net.minecraft.client.audio.SoundHandler" ||
                        (scIdent != null && hasDeclaredTypeInScope(fa, scIdent, soundHandlerNames)) ||
                        "getSoundHandler" in sc || "soundHandler" in sc
                    ) {
                        fa.replace(StaticJavaParser.parseExpression("ModporterLegacyAudio.getSoundManager($sc)"))
                        addAudioImport()
                        changed = true
                    }
                }
            }
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.findCompilationUnit().isEmpty) continue
                if (call.nameAsString == "getManager" && call.arguments.isEmpty()) {
                    val sc = call.scope.orElse(null) ?: continue
                    val p = call.parentNode.orElse(null)
                    if (p is MethodCallExpr && p.nameAsString == "getSoundManager" && "ModporterLegacyAudio" in p.toString()) continue
                    val scIdent = (sc as? com.github.javaparser.ast.expr.NameExpr)?.nameAsString
                    val isSoundEventScope = (scIdent != null && hasDeclaredTypeInScope(call, scIdent, soundEventNames)) ||
                        runCatching { sc.calculateResolvedType().describe() }.getOrNull()?.startsWith("net.minecraftforge.client.event.sound.") == true
                    if (isSoundEventScope) {
                        call.replace(StaticJavaParser.parseExpression("ModporterLegacyAudio.getSoundManager($call)"))
                        addAudioImport()
                        changed = true
                    }
                }
            }
        }

        // 2. Rewrite LWJGL 2 -> LWJGL 3, TextureUtil, OpenGlHelper, and RenderSystem.CullFace
        for (mr in cu.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).toList()) {
            if (mr.findCompilationUnit().isEmpty) continue
            val s = mr.scope.toString()
            val mapped = combinedTypes[s] ?: replacedDirect[s]
            if (mapped != null && mapped != s) {
                mr.setScope(StaticJavaParser.parseExpression(mapped))
                changed = true
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val s = fa.scope.toString().substringAfterLast('.')
            when {
                s in setOf("GameRenderer", "EntityRenderer") && fa.nameAsString == "anaglyphEnable" -> {
                    fa.replace(StaticJavaParser.parseExpression("false"))
                    changed = true
                }
                s == "OpenGlHelper" -> {
                    val rep = when (fa.nameAsString) {
                        "defaultTexUnit" -> "org.lwjgl.opengl.GL13.GL_TEXTURE0"
                        "lightmapTexUnit" -> "org.lwjgl.opengl.GL13.GL_TEXTURE1"
                        "framebufferSupported", "shadersSupported", "vboSupported" -> "true"
                        "openGL21" -> "org.lwjgl.opengl.GL.getCapabilities().OpenGL21"
                        "GL_ARRAY_BUFFER" -> "org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER"
                        "GL_COMBINE" -> "0x8570"
                        "GL_COMBINE_RGB" -> "0x8571"
                        "GL_COMBINE_ALPHA" -> "0x8572"
                        "GL_ADD_SIGNED" -> "0x8574"
                        "GL_INTERPOLATE" -> "0x8575"
                        "GL_CONSTANT" -> "0x8576"
                        "GL_PRIMARY_COLOR" -> "0x8577"
                        "GL_PREVIOUS" -> "0x8578"
                        "GL_SUBTRACT" -> "0x84E7"
                        "GL_SOURCE0_RGB" -> "0x8580"
                        "GL_SOURCE1_RGB" -> "0x8581"
                        "GL_SOURCE2_RGB" -> "0x8582"
                        "GL_SOURCE0_ALPHA" -> "0x8588"
                        "GL_SOURCE1_ALPHA" -> "0x8589"
                        "GL_SOURCE2_ALPHA" -> "0x858A"
                        "GL_OPERAND0_RGB" -> "0x8590"
                        "GL_OPERAND1_RGB" -> "0x8591"
                        "GL_OPERAND2_RGB" -> "0x8592"
                        "GL_OPERAND0_ALPHA" -> "0x8598"
                        "GL_OPERAND1_ALPHA" -> "0x8599"
                        "GL_OPERAND2_ALPHA" -> "0x859A"
                        else -> null
                    }
                    if (rep != null) {
                        fa.replace(StaticJavaParser.parseExpression(rep))
                        changed = true
                    }
                }
                s == "CullFace" && (fa.scope.toString() == "CullFace" || fa.scope.toString().endsWith(".CullFace")) -> {
                    val rep = when (fa.nameAsString) {
                        "BACK" -> "org.lwjgl.opengl.GL11.GL_BACK"
                        "FRONT" -> "org.lwjgl.opengl.GL11.GL_FRONT"
                        "FRONT_AND_BACK" -> "org.lwjgl.opengl.GL11.GL_FRONT_AND_BACK"
                        else -> null
                    }
                    if (rep != null) {
                        fa.replace(StaticJavaParser.parseExpression(rep))
                        changed = true
                    }
                }
                s == "GL11" && fa.nameAsString in setOf(
                    "GL_CONSTANT_ALPHA",
                    "GL_ONE_MINUS_CONSTANT_ALPHA",
                    "GL_CONSTANT_COLOR",
                    "GL_ONE_MINUS_CONSTANT_COLOR",
                ) -> {
                    fa.replace(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL14.${fa.nameAsString}"))
                    changed = true
                }
            }
        }
        cu.imports.removeIf { imp ->
            imp.nameAsString.endsWith(".CullFace") || imp.nameAsString == "net.minecraft.client.renderer.OpenGlHelper"
        }

        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            val scope = call.scope.orElse(null)?.toString()?.substringAfterLast('.') ?: ""
            when {
                scope == "GL11" && call.nameAsString == "glGetFloat" && call.arguments.size == 2 -> {
                    call.setName("glGetFloatv")
                    changed = true
                }
                scope == "GL11" && call.nameAsString == "glGetInteger" && call.arguments.size == 2 -> {
                    call.setName("glGetIntegerv")
                    changed = true
                }
                scope == "GL11" && call.nameAsString == "glMultMatrix" && call.arguments.size == 1 -> {
                    val arg = call.getArgument(0)
                    val aType = runCatching { arg.calculateResolvedType().describe() }.getOrNull()
                    call.setName(if (aType?.endsWith("DoubleBuffer") == true) "glMultMatrixd" else "glMultMatrixf")
                    changed = true
                }
                scope == "GLAllocation" && call.nameAsString == "createDirectIntBuffer" && call.arguments.size == 1 -> {
                    val cap = call.getArgument(0)
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "net.minecraft.client.renderer.GLAllocation.createDirectByteBuffer(($cap) << 2).asIntBuffer()"
                        )
                    )
                    changed = true
                }
                scope == "KHRDebug" && call.nameAsString == "glDebugMessageCallback" && call.arguments.size == 1 -> {
                    call.addArgument("0L")
                    changed = true
                }
                scope == "KHRDebug" && call.nameAsString == "glDebugMessageControl" && call.arguments.size == 5 -> {
                    if (call.getArgument(3).isNullLiteralExpr) {
                        call.setArgument(3, StaticJavaParser.parseExpression("(java.nio.IntBuffer) null"))
                        changed = true
                    }
                }
                scope == "TextureUtil" && call.nameAsString == "allocateTexture" && call.arguments.size == 3 -> {
                    call.setName("prepareImage")
                    changed = true
                }
                scope == "TextureUtil" && call.nameAsString == "deleteTexture" && call.arguments.size == 1 -> {
                    call.replace(StaticJavaParser.parseExpression("com.mojang.blaze3d.platform.GlStateManager.deleteTexture(${call.getArgument(0)})"))
                    changed = true
                }
                scope == "TextureUtil" && call.nameAsString == "anaglyphColor" && call.arguments.size == 1 -> {
                    call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)})"))
                    changed = true
                }
                scope == "TextureUtil" && call.nameAsString == "uploadTexture" && call.arguments.size == 4 -> {
                    val args = call.arguments.joinToString(", ")
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyLwjgl.uploadTexture($args)"))
                    changed = true
                }
                scope == "TextureUtil" && call.nameAsString == "readBufferedImage" && call.arguments.size == 1 &&
                    (cu.imports.any { it.nameAsString == "net.minecraft.client.renderer.texture.TextureUtil" } ||
                        call.scope.map { it.toString() == "net.minecraft.client.renderer.texture.TextureUtil" }.orElse(false)) -> {
                    call.replace(StaticJavaParser.parseExpression("javax.imageio.ImageIO.read(${call.getArgument(0)})"))
                    changed = true
                }
                scope in setOf("GlStateManager", "RenderSystem") && call.nameAsString == "pushAttrib" && call.arguments.isEmpty() -> {
                    call.replace(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11.glPushAttrib(org.lwjgl.opengl.GL11.GL_ENABLE_BIT | org.lwjgl.opengl.GL11.GL_LIGHTING_BIT)"))
                    changed = true
                }
                scope in setOf("GlStateManager", "RenderSystem") && call.nameAsString == "popAttrib" && call.arguments.isEmpty() -> {
                    call.replace(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11.glPopAttrib()"))
                    changed = true
                }
                scope in setOf("GlStateManager", "RenderSystem") && call.nameAsString == "enableOutlineMode" && call.arguments.size == 1 -> {
                    call.replace(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11.glTexEnvi(org.lwjgl.opengl.GL11.GL_TEXTURE_ENV, org.lwjgl.opengl.GL11.GL_TEXTURE_ENV_MODE, org.lwjgl.opengl.GL11.GL_ADD)"))
                    changed = true
                }
                scope in setOf("GlStateManager", "RenderSystem") && call.nameAsString == "cullFace" && call.arguments.size == 1 -> {
                    call.replace(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11.glCullFace(${call.getArgument(0)})"))
                    changed = true
                }
                scope in setOf("GlStateManager", "RenderSystem") && call.nameAsString in setOf("glTexEnv", "glTexEnvi") && call.arguments.size == 3 -> {
                    val fn = if (call.nameAsString == "glTexEnvi") "glTexEnvi" else "glTexEnvfv"
                    call.replace(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11.$fn(${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                scope in setOf("GlStateManager", "RenderSystem") && call.nameAsString == "disableOutlineMode" && call.arguments.isEmpty() -> {
                    call.replace(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11.glTexEnvi(org.lwjgl.opengl.GL11.GL_TEXTURE_ENV, org.lwjgl.opengl.GL11.GL_TEXTURE_ENV_MODE, org.lwjgl.opengl.GL11.GL_MODULATE)"))
                    changed = true
                }
                scope in setOf("GlStateManager", "RenderSystem") && call.nameAsString == "resetColor" && call.arguments.isEmpty() -> {
                    call.setName("clearCurrentColor")
                    changed = true
                }
                scope in setOf("GlStateManager", "RenderSystem") && call.nameAsString == "multMatrix" && call.arguments.size == 1 -> {
                    val arg = call.getArgument(0)
                    val aType = runCatching { arg.calculateResolvedType().describe() }.getOrNull()
                    if (aType == null || "Matrix4f" !in aType || "ModporterLegacyLwjgl" in aType) {
                        call.replace(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11.glMultMatrixf($arg)"))
                        changed = true
                    }
                }
                scope in setOf("GlStateManager", "RenderSystem") && call.nameAsString == "enableBlendProfile" && call.arguments.size == 1 -> {
                    call.replace(StaticJavaParser.parseExpression("com.mojang.blaze3d.systems.RenderSystem.enableBlend()"))
                    changed = true
                }
                scope in setOf("GlStateManager", "RenderSystem") && call.nameAsString == "disableBlendProfile" && call.arguments.size == 1 -> {
                    call.replace(StaticJavaParser.parseExpression("com.mojang.blaze3d.systems.RenderSystem.disableBlend()"))
                    changed = true
                }
                call.nameAsString == "draw" && call.arguments.size == 1 && call.scope.orElse(null) is com.github.javaparser.ast.expr.ObjectCreationExpr -> {
                    val oce = call.scope.get() as com.github.javaparser.ast.expr.ObjectCreationExpr
                    if (oce.type.nameAsString == "WorldVertexBufferUploader") {
                        call.replace(StaticJavaParser.parseExpression("net.minecraft.client.renderer.WorldVertexBufferUploader.draw(${call.getArgument(0)})"))
                        changed = true
                    }
                }
                call.nameAsString == "createBindFramebuffer" && call.arguments.size == 2 && call.scope.isPresent -> {
                    call.replace(StaticJavaParser.parseExpression("${call.scope.get()}.resize(${call.getArgument(0)}, ${call.getArgument(1)}, net.minecraft.client.Minecraft.IS_RUNNING_ON_MAC)"))
                    changed = true
                }
                call.nameAsString == "enableStencil" && call.arguments.isEmpty() && call.scope.isPresent -> {
                    if (call.parentNode.orElse(null) !is com.github.javaparser.ast.stmt.ExpressionStmt) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyLwjgl.enableStencil(${call.scope.get()})"))
                        changed = true
                    }
                }
                scope == "OpenGlHelper" -> when (call.nameAsString) {
                    "isFramebufferEnabled" -> if (call.arguments.isEmpty()) {
                        call.replace(StaticJavaParser.parseExpression("true"))
                        changed = true
                    }
                    "glBindFramebuffer" -> if (call.arguments.size == 2) {
                        call.replace(StaticJavaParser.parseExpression("com.mojang.blaze3d.platform.GlStateManager.bindFramebuffer(${call.arguments.joinToString(", ")})"))
                        changed = true
                    }
                    "glGenFramebuffers" -> if (call.arguments.isEmpty()) {
                        call.replace(StaticJavaParser.parseExpression("com.mojang.blaze3d.platform.GlStateManager.genFramebuffers()"))
                        changed = true
                    }
                    "glDeleteFramebuffers" -> if (call.arguments.size == 1) {
                        call.replace(StaticJavaParser.parseExpression("com.mojang.blaze3d.platform.GlStateManager.deleteFramebuffers(${call.getArgument(0)})"))
                        changed = true
                    }
                    "glCheckFramebufferStatus" -> if (call.arguments.size == 1) {
                        call.replace(StaticJavaParser.parseExpression("com.mojang.blaze3d.platform.GlStateManager.checkFramebufferStatus(${call.getArgument(0)})"))
                        changed = true
                    }
                    "glFramebufferTexture2D" -> if (call.arguments.size == 5) {
                        call.replace(StaticJavaParser.parseExpression("com.mojang.blaze3d.platform.GlStateManager.framebufferTexture2D(${call.arguments.joinToString(", ")})"))
                        changed = true
                    }
                    "setLightmapTextureCoords" -> if (call.arguments.size == 3) {
                        call.replace(StaticJavaParser.parseExpression("com.mojang.blaze3d.systems.RenderSystem.glMultiTexCoord2f((int) (${call.getArgument(0)}), ${call.getArgument(1)}, ${call.getArgument(2)})"))
                        changed = true
                    }
                    "glBlendFunc" -> if (call.arguments.size == 4) {
                        call.replace(StaticJavaParser.parseExpression("com.mojang.blaze3d.systems.RenderSystem.blendFuncSeparate(${call.arguments.joinToString(", ")})"))
                        changed = true
                    }
                    "useVbo" -> if (call.arguments.isEmpty()) {
                        call.replace(StaticJavaParser.parseExpression("true"))
                        changed = true
                    }
                    "setClientActiveTexture" -> if (call.arguments.size == 1) {
                        call.replace(StaticJavaParser.parseExpression("com.mojang.blaze3d.platform.GlStateManager.clientActiveTexture(${call.getArgument(0)})"))
                        changed = true
                    }
                    "setActiveTexture" -> if (call.arguments.size == 1) {
                        call.replace(StaticJavaParser.parseExpression("com.mojang.blaze3d.systems.RenderSystem.activeTexture(${call.getArgument(0)})"))
                        changed = true
                    }
                    "glBindBuffer" -> if (call.arguments.size == 2) {
                        call.replace(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL15.glBindBuffer(${call.arguments.joinToString(", ")})"))
                        changed = true
                    }
                }
            }
        }

        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val sc = fa.scope.toString()
            if (sc == "OpenGlHelper" || sc == "net.minecraft.client.renderer.OpenGlHelper") {
                fa.setScope(StaticJavaParser.parseExpression("ModporterLegacyLwjgl.OpenGlHelper"))
                if (cuPkg != pkg) cu.addImport("$pkg.ModporterLegacyLwjgl")
                changed = true
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            val sc = call.scope.orElse(null)?.toString() ?: continue
            if (sc == "OpenGlHelper" || sc == "net.minecraft.client.renderer.OpenGlHelper") {
                call.setScope(StaticJavaParser.parseExpression("ModporterLegacyLwjgl.OpenGlHelper"))
                if (cuPkg != pkg) cu.addImport("$pkg.ModporterLegacyLwjgl")
                changed = true
            }
        }

        for (oce in cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            if (oce.type.nameAsString == "Framebuffer" && oce.arguments.size == 3) {
                oce.addArgument(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.IS_RUNNING_ON_MAC"))
                changed = true
            }
        }

        return changed
    }

    fun emitArtifactsIfNeeded(
        modDir: Path,
        metadata: Forge1122ModMetadata,
        collected: Collected,
        apply: Boolean,
        sdkContext: Forge1122SdkContext? = null,
    ): List<Pair<Path, String>> {
        val pkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
        val emitted = mutableListOf<Pair<Path, String>>()
        if (collected.needsLwjglBridge && sdkContext?.isProvidedByCatalog("ModporterLegacyLwjgl") != true) {
            val path = modDir.resolve("src/main/java/${pkg.replace('.', '/')}/ModporterLegacyLwjgl.java")
            val code = renderLegacyLwjglClass(pkg)
            if (apply) {
                Files.createDirectories(path.parent)
                Files.writeString(path, code, UTF_8)
            }
            emitted += path to code
        }
        if (collected.needsAudioBridge && sdkContext?.isProvidedByCatalog("ModporterLegacyAudio") != true) {
            val path = modDir.resolve("src/main/java/${pkg.replace('.', '/')}/ModporterLegacyAudio.java")
            val code = renderLegacyAudioClass(pkg)
            if (apply) {
                Files.createDirectories(path.parent)
                Files.writeString(path, code, UTF_8)
            }
            emitted += path to code
        }
        return emitted
    }

    private fun renderLegacyLwjglClass(pkg: String): String = """package $pkg;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.opengl.GLDebugMessageCallback;

/**
 * Zero-reflection LWJGL 2 -> LWJGL 3 / GLFW compatibility bridge for Forge 1.16.5.
 */
public final class ModporterLegacyLwjgl {
    private ModporterLegacyLwjgl() {}

    public static final class OpenGLException extends RuntimeException {
        public OpenGLException() { super(); }
        public OpenGLException(String msg) { super(msg); }
        public OpenGLException(Throwable cause) { super(cause); }
        public OpenGLException(String msg, Throwable cause) { super(msg, cause); }
        public OpenGLException(int err) { super("OpenGL error: " + err); }
    }

    public static void drawBuffer(net.minecraft.client.renderer.BufferBuilder vb) {
        if (vb == null) return;
        vb.finishDrawing();
        net.minecraft.client.renderer.WorldVertexBufferUploader.draw(vb);
    }

    public static boolean enableStencil(net.minecraft.client.shader.Framebuffer fb) {
        if (fb == null) return false;
        fb.enableStencil();
        return fb.isStencilEnabled();
    }

    public static void uploadTexture(int glTextureId, int[] data, int width, int height) {
        if (data == null) return;
        IntBuffer buf = org.lwjgl.BufferUtils.createIntBuffer(data.length);
        buf.put(data);
        buf.flip();
        com.mojang.blaze3d.platform.GlStateManager.bindTexture(glTextureId);
        GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, width, height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
    }

    public static final class Util {
        private Util() {}
        public static void checkGLError() throws OpenGLException {
            int err = GL11.glGetError();
            if (err != GL11.GL_NO_ERROR) throw new OpenGLException(err);
        }
        public static String translateGLErrorString(int errorCode) {
            return "GL_ERROR_" + errorCode;
        }
    }

    public static final class GLContext {
        private GLContext() {}
        public static GLCapabilities getCapabilities() {
            return GL.getCapabilities();
        }
    }

    public static class KHRDebugCallback extends GLDebugMessageCallback {
        @FunctionalInterface
        public interface Handler {
            void handleMessage(int source, int type, int id, int severity, String message);
        }
        private final Handler legacyHandler;
        public KHRDebugCallback() {
            super();
            this.legacyHandler = null;
        }
        public KHRDebugCallback(Handler handler) {
            super();
            this.legacyHandler = handler;
        }
        public KHRDebugCallback(org.lwjgl.opengl.GLDebugMessageCallbackI handler) {
            super();
            this.legacyHandler = null;
        }
        @Override
        public void invoke(int source, int type, int id, int severity, int length, long message, long userParam) {
            if (legacyHandler != null) {
                legacyHandler.handleMessage(source, type, id, severity, GLDebugMessageCallback.getMessage(length, message));
            }
        }
    }

    public static final class ARBBufferObject {
        public static final int GL_STATIC_DRAW_ARB = GL15.GL_STATIC_DRAW;
        public static final int GL_DYNAMIC_DRAW_ARB = GL15.GL_DYNAMIC_DRAW;
        public static final int GL_STREAM_DRAW_ARB = GL15.GL_STREAM_DRAW;
        public static final int GL_ARRAY_BUFFER_ARB = GL15.GL_ARRAY_BUFFER;
        public static final int GL_ELEMENT_ARRAY_BUFFER_ARB = GL15.GL_ELEMENT_ARRAY_BUFFER;

        private ARBBufferObject() {}
        public static int glGenBuffersARB() { return GL15.glGenBuffers(); }
        public static void glGenBuffersARB(IntBuffer buffers) { GL15.glGenBuffers(buffers); }
        public static void glBindBufferARB(int target, int buffer) { GL15.glBindBuffer(target, buffer); }
        public static void glBufferDataARB(int target, java.nio.ByteBuffer data, int usage) { GL15.glBufferData(target, data, usage); }
        public static void glBufferDataARB(int target, FloatBuffer data, int usage) { GL15.glBufferData(target, data, usage); }
        public static void glBufferDataARB(int target, IntBuffer data, int usage) { GL15.glBufferData(target, data, usage); }
        public static void glBufferDataARB(int target, long size, int usage) { GL15.glBufferData(target, size, usage); }
        public static void glDeleteBuffersARB(int buffer) { GL15.glDeleteBuffers(buffer); }
        public static void glDeleteBuffersARB(IntBuffer buffers) { GL15.glDeleteBuffers(buffers); }
    }

    public static final class Mouse {
        private Mouse() {}
        public static boolean isCreated() { return Minecraft.getInstance().getMainWindow() != null; }
        public static boolean isButtonDown(int button) {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.getMainWindow() == null) return false;
            return GLFW.glfwGetMouseButton(mc.getMainWindow().getHandle(), button) == GLFW.GLFW_PRESS;
        }
        public static int getX() {
            Minecraft mc = Minecraft.getInstance();
            return mc != null && mc.mouseHelper != null ? (int) mc.mouseHelper.getMouseX() : 0;
        }
        public static int getY() {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.mouseHelper == null || mc.getMainWindow() == null) return 0;
            return mc.getMainWindow().getHeight() - (int) mc.mouseHelper.getMouseY();
        }
        public static int getEventButton() { return -1; }
        public static boolean getEventButtonState() { return false; }
        public static int getDWheel() { return 0; }
        public static int getEventDWheel() { return 0; }
        public static int getDX() { return 0; }
        public static int getDY() { return 0; }
        public static int getButtonCount() { return 8; }
        public static void setCursorPosition(int newX, int newY) {}
        public static boolean isInsideWindow() { return true; }
    }

    public static final class Keyboard {
        public static final int KEY_NONE = 0;
        public static final int KEY_ESCAPE = GLFW.GLFW_KEY_ESCAPE;
        public static final int KEY_1 = GLFW.GLFW_KEY_1;
        public static final int KEY_2 = GLFW.GLFW_KEY_2;
        public static final int KEY_3 = GLFW.GLFW_KEY_3;
        public static final int KEY_4 = GLFW.GLFW_KEY_4;
        public static final int KEY_5 = GLFW.GLFW_KEY_5;
        public static final int KEY_6 = GLFW.GLFW_KEY_6;
        public static final int KEY_7 = GLFW.GLFW_KEY_7;
        public static final int KEY_8 = GLFW.GLFW_KEY_8;
        public static final int KEY_9 = GLFW.GLFW_KEY_9;
        public static final int KEY_0 = GLFW.GLFW_KEY_0;
        public static final int KEY_MINUS = GLFW.GLFW_KEY_MINUS;
        public static final int KEY_EQUALS = GLFW.GLFW_KEY_EQUAL;
        public static final int KEY_BACK = GLFW.GLFW_KEY_BACKSPACE;
        public static final int KEY_TAB = GLFW.GLFW_KEY_TAB;
        public static final int KEY_Q = GLFW.GLFW_KEY_Q;
        public static final int KEY_W = GLFW.GLFW_KEY_W;
        public static final int KEY_E = GLFW.GLFW_KEY_E;
        public static final int KEY_R = GLFW.GLFW_KEY_R;
        public static final int KEY_T = GLFW.GLFW_KEY_T;
        public static final int KEY_Y = GLFW.GLFW_KEY_Y;
        public static final int KEY_U = GLFW.GLFW_KEY_U;
        public static final int KEY_I = GLFW.GLFW_KEY_I;
        public static final int KEY_O = GLFW.GLFW_KEY_O;
        public static final int KEY_P = GLFW.GLFW_KEY_P;
        public static final int KEY_LBRACKET = GLFW.GLFW_KEY_LEFT_BRACKET;
        public static final int KEY_RBRACKET = GLFW.GLFW_KEY_RIGHT_BRACKET;
        public static final int KEY_RETURN = GLFW.GLFW_KEY_ENTER;
        public static final int KEY_LCONTROL = GLFW.GLFW_KEY_LEFT_CONTROL;
        public static final int KEY_A = GLFW.GLFW_KEY_A;
        public static final int KEY_S = GLFW.GLFW_KEY_S;
        public static final int KEY_D = GLFW.GLFW_KEY_D;
        public static final int KEY_F = GLFW.GLFW_KEY_F;
        public static final int KEY_G = GLFW.GLFW_KEY_G;
        public static final int KEY_H = GLFW.GLFW_KEY_H;
        public static final int KEY_J = GLFW.GLFW_KEY_J;
        public static final int KEY_K = GLFW.GLFW_KEY_K;
        public static final int KEY_L = GLFW.GLFW_KEY_L;
        public static final int KEY_SEMICOLON = GLFW.GLFW_KEY_SEMICOLON;
        public static final int KEY_APOSTROPHE = GLFW.GLFW_KEY_APOSTROPHE;
        public static final int KEY_GRAVE = GLFW.GLFW_KEY_GRAVE_ACCENT;
        public static final int KEY_LSHIFT = GLFW.GLFW_KEY_LEFT_SHIFT;
        public static final int KEY_BACKSLASH = GLFW.GLFW_KEY_BACKSLASH;
        public static final int KEY_Z = GLFW.GLFW_KEY_Z;
        public static final int KEY_X = GLFW.GLFW_KEY_X;
        public static final int KEY_C = GLFW.GLFW_KEY_C;
        public static final int KEY_V = GLFW.GLFW_KEY_V;
        public static final int KEY_B = GLFW.GLFW_KEY_B;
        public static final int KEY_N = GLFW.GLFW_KEY_N;
        public static final int KEY_M = GLFW.GLFW_KEY_M;
        public static final int KEY_COMMA = GLFW.GLFW_KEY_COMMA;
        public static final int KEY_PERIOD = GLFW.GLFW_KEY_PERIOD;
        public static final int KEY_SLASH = GLFW.GLFW_KEY_SLASH;
        public static final int KEY_RSHIFT = GLFW.GLFW_KEY_RIGHT_SHIFT;
        public static final int KEY_MULTIPLY = GLFW.GLFW_KEY_KP_MULTIPLY;
        public static final int KEY_LMENU = GLFW.GLFW_KEY_LEFT_ALT;
        public static final int KEY_SPACE = GLFW.GLFW_KEY_SPACE;
        public static final int KEY_F1 = GLFW.GLFW_KEY_F1;
        public static final int KEY_F2 = GLFW.GLFW_KEY_F2;
        public static final int KEY_F3 = GLFW.GLFW_KEY_F3;
        public static final int KEY_F4 = GLFW.GLFW_KEY_F4;
        public static final int KEY_F5 = GLFW.GLFW_KEY_F5;
        public static final int KEY_F6 = GLFW.GLFW_KEY_F6;
        public static final int KEY_F7 = GLFW.GLFW_KEY_F7;
        public static final int KEY_F8 = GLFW.GLFW_KEY_F8;
        public static final int KEY_F9 = GLFW.GLFW_KEY_F9;
        public static final int KEY_F10 = GLFW.GLFW_KEY_F10;
        public static final int KEY_F11 = GLFW.GLFW_KEY_F11;
        public static final int KEY_F12 = GLFW.GLFW_KEY_F12;
        public static final int KEY_NUMPAD7 = GLFW.GLFW_KEY_KP_7;
        public static final int KEY_NUMPAD8 = GLFW.GLFW_KEY_KP_8;
        public static final int KEY_NUMPAD9 = GLFW.GLFW_KEY_KP_9;
        public static final int KEY_SUBTRACT = GLFW.GLFW_KEY_KP_SUBTRACT;
        public static final int KEY_NUMPAD4 = GLFW.GLFW_KEY_KP_4;
        public static final int KEY_NUMPAD5 = GLFW.GLFW_KEY_KP_5;
        public static final int KEY_NUMPAD6 = GLFW.GLFW_KEY_KP_6;
        public static final int KEY_ADD = GLFW.GLFW_KEY_KP_ADD;
        public static final int KEY_NUMPAD1 = GLFW.GLFW_KEY_KP_1;
        public static final int KEY_NUMPAD2 = GLFW.GLFW_KEY_KP_2;
        public static final int KEY_NUMPAD3 = GLFW.GLFW_KEY_KP_3;
        public static final int KEY_NUMPAD0 = GLFW.GLFW_KEY_KP_0;
        public static final int KEY_RCONTROL = GLFW.GLFW_KEY_RIGHT_CONTROL;
        public static final int KEY_DIVIDE = GLFW.GLFW_KEY_KP_DIVIDE;
        public static final int KEY_RMENU = GLFW.GLFW_KEY_RIGHT_ALT;
        public static final int KEY_HOME = GLFW.GLFW_KEY_HOME;
        public static final int KEY_UP = GLFW.GLFW_KEY_UP;
        public static final int KEY_PRIOR = GLFW.GLFW_KEY_PAGE_UP;
        public static final int KEY_LEFT = GLFW.GLFW_KEY_LEFT;
        public static final int KEY_RIGHT = GLFW.GLFW_KEY_RIGHT;
        public static final int KEY_END = GLFW.GLFW_KEY_END;
        public static final int KEY_DOWN = GLFW.GLFW_KEY_DOWN;
        public static final int KEY_NEXT = GLFW.GLFW_KEY_PAGE_DOWN;
        public static final int KEY_INSERT = GLFW.GLFW_KEY_INSERT;
        public static final int KEY_DELETE = GLFW.GLFW_KEY_DELETE;

        private Keyboard() {}
        public static boolean isKeyDown(int key) {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.getMainWindow() == null || key <= 0) return false;
            return GLFW.glfwGetKey(mc.getMainWindow().getHandle(), key) == GLFW.GLFW_PRESS;
        }
        public static void enableRepeatEvents(boolean enable) {}
        public static boolean getEventKeyState() { return false; }
        public static int getEventKey() { return KEY_NONE; }
        public static char getEventCharacter() { return 0; }
        private static final java.util.Map<String, Integer> NAME_TO_KEY = new java.util.HashMap<>();
        private static final java.util.Map<Integer, String> KEY_TO_NAME = new java.util.HashMap<>();
        private static void regKey(String name, int code) {
            NAME_TO_KEY.put(name, code);
            KEY_TO_NAME.putIfAbsent(code, name);
        }
        static {
            regKey("NONE", KEY_NONE);
            regKey("ESCAPE", KEY_ESCAPE); regKey("1", KEY_1); regKey("2", KEY_2); regKey("3", KEY_3); regKey("4", KEY_4);
            regKey("5", KEY_5); regKey("6", KEY_6); regKey("7", KEY_7); regKey("8", KEY_8); regKey("9", KEY_9); regKey("0", KEY_0);
            regKey("MINUS", KEY_MINUS); regKey("EQUALS", KEY_EQUALS); regKey("BACK", KEY_BACK); regKey("TAB", KEY_TAB);
            regKey("Q", KEY_Q); regKey("W", KEY_W); regKey("E", KEY_E); regKey("R", KEY_R); regKey("T", KEY_T); regKey("Y", KEY_Y);
            regKey("U", KEY_U); regKey("I", KEY_I); regKey("O", KEY_O); regKey("P", KEY_P); regKey("LBRACKET", KEY_LBRACKET);
            regKey("RBRACKET", KEY_RBRACKET); regKey("RETURN", KEY_RETURN); regKey("LCONTROL", KEY_LCONTROL);
            regKey("A", KEY_A); regKey("S", KEY_S); regKey("D", KEY_D); regKey("F", KEY_F); regKey("G", KEY_G); regKey("H", KEY_H);
            regKey("J", KEY_J); regKey("K", KEY_K); regKey("L", KEY_L); regKey("SEMICOLON", KEY_SEMICOLON);
            regKey("APOSTROPHE", KEY_APOSTROPHE); regKey("GRAVE", KEY_GRAVE); regKey("LSHIFT", KEY_LSHIFT);
            regKey("BACKSLASH", KEY_BACKSLASH); regKey("Z", KEY_Z); regKey("X", KEY_X); regKey("C", KEY_C); regKey("V", KEY_V);
            regKey("B", KEY_B); regKey("N", KEY_N); regKey("M", KEY_M); regKey("COMMA", KEY_COMMA); regKey("PERIOD", KEY_PERIOD);
            regKey("SLASH", KEY_SLASH); regKey("RSHIFT", KEY_RSHIFT); regKey("MULTIPLY", KEY_MULTIPLY); regKey("LMENU", KEY_LMENU);
            regKey("SPACE", KEY_SPACE); regKey("F1", KEY_F1); regKey("F2", KEY_F2); regKey("F3", KEY_F3); regKey("F4", KEY_F4);
            regKey("F5", KEY_F5); regKey("F6", KEY_F6); regKey("F7", KEY_F7); regKey("F8", KEY_F8); regKey("F9", KEY_F9);
            regKey("F10", KEY_F10); regKey("F11", KEY_F11); regKey("F12", KEY_F12);
            regKey("NUMPAD7", KEY_NUMPAD7); regKey("NUMPAD8", KEY_NUMPAD8); regKey("NUMPAD9", KEY_NUMPAD9);
            regKey("SUBTRACT", KEY_SUBTRACT); regKey("NUMPAD4", KEY_NUMPAD4); regKey("NUMPAD5", KEY_NUMPAD5);
            regKey("NUMPAD6", KEY_NUMPAD6); regKey("ADD", KEY_ADD); regKey("NUMPAD1", KEY_NUMPAD1);
            regKey("NUMPAD2", KEY_NUMPAD2); regKey("NUMPAD3", KEY_NUMPAD3); regKey("NUMPAD0", KEY_NUMPAD0);
            regKey("RCONTROL", KEY_RCONTROL); regKey("DIVIDE", KEY_DIVIDE); regKey("RMENU", KEY_RMENU);
            regKey("HOME", KEY_HOME); regKey("UP", KEY_UP); regKey("PRIOR", KEY_PRIOR); regKey("LEFT", KEY_LEFT);
            regKey("RIGHT", KEY_RIGHT); regKey("END", KEY_END); regKey("DOWN", KEY_DOWN); regKey("NEXT", KEY_NEXT);
            regKey("INSERT", KEY_INSERT); regKey("DELETE", KEY_DELETE);
        }
        public static String getKeyName(int key) {
            String known = KEY_TO_NAME.get(key);
            if (known != null) return known;
            try {
                String n = GLFW.glfwGetKeyName(key, 0);
                if (n != null && !n.isEmpty()) return n.toUpperCase(java.util.Locale.ROOT);
            } catch (Throwable ignored) {}
            return "KEY_" + key;
        }
        public static int getKeyIndex(String keyName) {
            if (keyName == null || keyName.isEmpty()) return KEY_NONE;
            String up = keyName.trim().toUpperCase(java.util.Locale.ROOT);
            Integer known = NAME_TO_KEY.get(up);
            if (known != null) return known.intValue();
            if (up.startsWith("KEY_")) {
                try { return Integer.parseInt(up.substring(4)); } catch (NumberFormatException ignored) {}
            }
            return KEY_NONE;
        }
    }

    public static class Vector3f {
        public float x, y, z;
        public Vector3f() {}
        public Vector3f(float x, float y, float z) { this.x = x; this.y = y; this.z = z; }
        public Vector3f(Vector3f src) { this(src.x, src.y, src.z); }
        public void set(float x, float y, float z) { this.x = x; this.y = y; this.z = z; }
        public float lengthSquared() { return x * x + y * y + z * z; }
        public float length() { return (float) Math.sqrt(lengthSquared()); }
        public Vector3f normalise() {
            float l = length();
            if (l == 0.0F) throw new IllegalStateException("Zero length vector");
            x /= l; y /= l; z /= l;
            return this;
        }
        public Vector3f normalise(@javax.annotation.Nullable Vector3f dest) {
            float l = length();
            if (l == 0.0F) throw new IllegalStateException("Zero length vector");
            Vector3f out = dest != null ? dest : new Vector3f();
            out.set(x / l, y / l, z / l);
            return out;
        }
        public Vector3f scale(float scale) { x *= scale; y *= scale; z *= scale; return this; }
        public Vector3f negate() { x = -x; y = -y; z = -z; return this; }
        public static float dot(Vector3f left, Vector3f right) {
            return left.x * right.x + left.y * right.y + left.z * right.z;
        }
        public static Vector3f cross(Vector3f left, Vector3f right, Vector3f dest) {
            if (dest == null) dest = new Vector3f();
            dest.set(
                left.y * right.z - left.z * right.y,
                left.z * right.x - left.x * right.z,
                left.x * right.y - left.y * right.x
            );
            return dest;
        }
        public static Vector3f add(Vector3f left, Vector3f right, Vector3f dest) {
            if (dest == null) return new Vector3f(left.x + right.x, left.y + right.y, left.z + right.z);
            dest.set(left.x + right.x, left.y + right.y, left.z + right.z);
            return dest;
        }
        public static Vector3f sub(Vector3f left, Vector3f right, Vector3f dest) {
            if (dest == null) return new Vector3f(left.x - right.x, left.y - right.y, left.z - right.z);
            dest.set(left.x - right.x, left.y - right.y, left.z - right.z);
            return dest;
        }
    }

    public static class Vector4f {
        public float x, y, z, w;
        public Vector4f() {}
        public Vector4f(float x, float y, float z, float w) { this.x = x; this.y = y; this.z = z; this.w = w; }
    }

    public static class Matrix4f {
        public float m00, m01, m02, m03;
        public float m10, m11, m12, m13;
        public float m20, m21, m22, m23;
        public float m30, m31, m32, m33;

        public Matrix4f() { setIdentity(); }
        public Matrix4f(Matrix4f src) { load(src); }

        public Matrix4f setIdentity() {
            m00 = 1; m01 = 0; m02 = 0; m03 = 0;
            m10 = 0; m11 = 1; m12 = 0; m13 = 0;
            m20 = 0; m21 = 0; m22 = 1; m23 = 0;
            m30 = 0; m31 = 0; m32 = 0; m33 = 1;
            return this;
        }

        public Matrix4f load(Matrix4f src) {
            m00 = src.m00; m01 = src.m01; m02 = src.m02; m03 = src.m03;
            m10 = src.m10; m11 = src.m11; m12 = src.m12; m13 = src.m13;
            m20 = src.m20; m21 = src.m21; m22 = src.m22; m23 = src.m23;
            m30 = src.m30; m31 = src.m31; m32 = src.m32; m33 = src.m33;
            return this;
        }

        public Matrix4f load(FloatBuffer buf) {
            m00 = buf.get(); m01 = buf.get(); m02 = buf.get(); m03 = buf.get();
            m10 = buf.get(); m11 = buf.get(); m12 = buf.get(); m13 = buf.get();
            m20 = buf.get(); m21 = buf.get(); m22 = buf.get(); m23 = buf.get();
            m30 = buf.get(); m31 = buf.get(); m32 = buf.get(); m33 = buf.get();
            return this;
        }

        public Matrix4f store(FloatBuffer buf) {
            buf.put(m00).put(m01).put(m02).put(m03);
            buf.put(m10).put(m11).put(m12).put(m13);
            buf.put(m20).put(m21).put(m22).put(m23);
            buf.put(m30).put(m31).put(m32).put(m33);
            return this;
        }

        public Matrix4f rotate(float angle, Vector3f axis) {
            float c = (float) Math.cos(angle), s = (float) Math.sin(angle), omc = 1.0F - c;
            float ax = axis.x, ay = axis.y, az = axis.z;
            float len = (float) Math.sqrt(ax * ax + ay * ay + az * az);
            if (len > 0.0F) { ax /= len; ay /= len; az /= len; }
            Matrix4f r = new Matrix4f();
            r.m00 = ax * ax * omc + c;      r.m10 = ax * ay * omc - az * s; r.m20 = ax * az * omc + ay * s;
            r.m01 = ay * ax * omc + az * s; r.m11 = ay * ay * omc + c;      r.m21 = ay * az * omc - ax * s;
            r.m02 = az * ax * omc - ay * s; r.m12 = az * ay * omc + ax * s; r.m22 = az * az * omc + c;
            return mul(this, r, this);
        }

        public Matrix4f translate(Vector3f vec) {
            m30 += m00 * vec.x + m10 * vec.y + m20 * vec.z;
            m31 += m01 * vec.x + m11 * vec.y + m21 * vec.z;
            m32 += m02 * vec.x + m12 * vec.y + m22 * vec.z;
            m33 += m03 * vec.x + m13 * vec.y + m23 * vec.z;
            return this;
        }

        public Matrix4f scale(Vector3f vec) {
            m00 *= vec.x; m01 *= vec.x; m02 *= vec.x; m03 *= vec.x;
            m10 *= vec.y; m11 *= vec.y; m12 *= vec.y; m13 *= vec.y;
            m20 *= vec.z; m21 *= vec.z; m22 *= vec.z; m23 *= vec.z;
            return this;
        }

        public static Matrix4f mul(Matrix4f left, Matrix4f right, Matrix4f dest) {
            if (dest == null) dest = new Matrix4f();
            float n00 = left.m00 * right.m00 + left.m10 * right.m01 + left.m20 * right.m02 + left.m30 * right.m03;
            float n01 = left.m01 * right.m00 + left.m11 * right.m01 + left.m21 * right.m02 + left.m31 * right.m03;
            float n02 = left.m02 * right.m00 + left.m12 * right.m01 + left.m22 * right.m02 + left.m32 * right.m03;
            float n03 = left.m03 * right.m00 + left.m13 * right.m01 + left.m23 * right.m02 + left.m33 * right.m03;
            float n10 = left.m00 * right.m10 + left.m10 * right.m11 + left.m20 * right.m12 + left.m30 * right.m13;
            float n11 = left.m01 * right.m10 + left.m11 * right.m11 + left.m21 * right.m12 + left.m31 * right.m13;
            float n12 = left.m02 * right.m10 + left.m12 * right.m11 + left.m22 * right.m12 + left.m32 * right.m13;
            float n13 = left.m03 * right.m10 + left.m13 * right.m11 + left.m23 * right.m12 + left.m33 * right.m13;
            float n20 = left.m00 * right.m20 + left.m10 * right.m21 + left.m20 * right.m22 + left.m30 * right.m23;
            float n21 = left.m01 * right.m20 + left.m11 * right.m21 + left.m21 * right.m22 + left.m31 * right.m23;
            float n22 = left.m02 * right.m20 + left.m12 * right.m21 + left.m22 * right.m22 + left.m32 * right.m23;
            float n23 = left.m03 * right.m20 + left.m13 * right.m21 + left.m23 * right.m22 + left.m33 * right.m23;
            float n30 = left.m00 * right.m30 + left.m10 * right.m31 + left.m20 * right.m32 + left.m30 * right.m33;
            float n31 = left.m01 * right.m30 + left.m11 * right.m31 + left.m21 * right.m32 + left.m31 * right.m33;
            float n32 = left.m02 * right.m30 + left.m12 * right.m31 + left.m22 * right.m32 + left.m32 * right.m33;
            float n33 = left.m03 * right.m30 + left.m13 * right.m31 + left.m23 * right.m32 + left.m33 * right.m33;
            dest.m00 = n00; dest.m01 = n01; dest.m02 = n02; dest.m03 = n03;
            dest.m10 = n10; dest.m11 = n11; dest.m12 = n12; dest.m13 = n13;
            dest.m20 = n20; dest.m21 = n21; dest.m22 = n22; dest.m23 = n23;
            dest.m30 = n30; dest.m31 = n31; dest.m32 = n32; dest.m33 = n33;
            return dest;
        }

        public static Matrix4f invert(Matrix4f src, Matrix4f dest) {
            if (dest == null) dest = new Matrix4f();
            if (src != null) dest.load(src);
            return dest;
        }

        public Matrix4f invert() {
            return invert(this, this);
        }
    }

    public static class Quaternion {
        public float x, y, z, w;
        public Quaternion() { this(0.0F, 0.0F, 0.0F, 1.0F); }
        public Quaternion(float x, float y, float z, float w) {
            this.x = x; this.y = y; this.z = z; this.w = w;
        }
        public Quaternion set(float x, float y, float z, float w) {
            this.x = x; this.y = y; this.z = z; this.w = w;
            return this;
        }
    }

    public static void rotateQuaternion(@javax.annotation.Nullable Quaternion q) {
        if (q == null) return;
        com.mojang.blaze3d.systems.RenderSystem.multMatrix(
            new net.minecraft.util.math.vector.Matrix4f(
                new net.minecraft.util.math.vector.Quaternion(q.x, q.y, q.z, q.w)
            )
        );
    }

    public static final class GLU {
        private GLU() {}
        public static String gluErrorString(int errorCode) {
            return errorCode == 0 ? "No error" : "OpenGL error " + errorCode;
        }
        private static void mulVec(FloatBuffer m, float[] in, float[] out) {
            int o = m.position();
            for (int i = 0; i < 4; i++) {
                out[i] = m.get(o + i) * in[0] + m.get(o + 4 + i) * in[1] + m.get(o + 8 + i) * in[2] + m.get(o + 12 + i) * in[3];
            }
        }
        public static boolean gluProject(float objx, float objy, float objz, FloatBuffer model, FloatBuffer proj, IntBuffer viewport, FloatBuffer winPos) {
            float[] in = {objx, objy, objz, 1.0F};
            float[] out = new float[4];
            mulVec(model, in, out);
            mulVec(proj, out, in);
            if (in[3] == 0.0F) return false;
            in[0] /= in[3]; in[1] /= in[3]; in[2] /= in[3];
            int vp = viewport.position();
            winPos.put(0, viewport.get(vp) + (1.0F + in[0]) * viewport.get(vp + 2) / 2.0F);
            winPos.put(1, viewport.get(vp + 1) + (1.0F + in[1]) * viewport.get(vp + 3) / 2.0F);
            winPos.put(2, (1.0F + in[2]) / 2.0F);
            return true;
        }
        public static boolean gluUnProject(float winx, float winy, float winz, FloatBuffer model, FloatBuffer proj, IntBuffer viewport, FloatBuffer objPos) {
            Matrix4f mv = new Matrix4f(); int mp = model.position(); mv.load(model); model.position(mp);
            Matrix4f pr = new Matrix4f(); int pp = proj.position(); pr.load(proj); proj.position(pp);
            float[] a = new float[16];
            Matrix4f comb = Matrix4f.mul(pr, mv, null);
            a[0] = comb.m00; a[1] = comb.m01; a[2] = comb.m02; a[3] = comb.m03;
            a[4] = comb.m10; a[5] = comb.m11; a[6] = comb.m12; a[7] = comb.m13;
            a[8] = comb.m20; a[9] = comb.m21; a[10] = comb.m22; a[11] = comb.m23;
            a[12] = comb.m30; a[13] = comb.m31; a[14] = comb.m32; a[15] = comb.m33;
            float[] inv = new float[16];
            if (!invertMatrix(a, inv)) return false;
            int vp = viewport.position();
            float[] in = {
                (winx - viewport.get(vp)) * 2.0F / viewport.get(vp + 2) - 1.0F,
                (winy - viewport.get(vp + 1)) * 2.0F / viewport.get(vp + 3) - 1.0F,
                2.0F * winz - 1.0F,
                1.0F
            };
            float[] out = new float[4];
            for (int i = 0; i < 4; i++) {
                out[i] = inv[i] * in[0] + inv[4 + i] * in[1] + inv[8 + i] * in[2] + inv[12 + i] * in[3];
            }
            if (out[3] == 0.0F) return false;
            objPos.put(0, out[0] / out[3]);
            objPos.put(1, out[1] / out[3]);
            objPos.put(2, out[2] / out[3]);
            return true;
        }
        private static boolean invertMatrix(float[] m, float[] invOut) {
            float[] inv = new float[16];
            inv[0] = m[5]*m[10]*m[15] - m[5]*m[11]*m[14] - m[9]*m[6]*m[15] + m[9]*m[7]*m[14] + m[13]*m[6]*m[11] - m[13]*m[7]*m[10];
            inv[4] = -m[4]*m[10]*m[15] + m[4]*m[11]*m[14] + m[8]*m[6]*m[15] - m[8]*m[7]*m[14] - m[12]*m[6]*m[11] + m[12]*m[7]*m[10];
            inv[8] = m[4]*m[9]*m[15] - m[4]*m[11]*m[13] - m[8]*m[5]*m[15] + m[8]*m[7]*m[13] + m[12]*m[5]*m[11] - m[12]*m[7]*m[9];
            inv[12] = -m[4]*m[9]*m[14] + m[4]*m[10]*m[13] + m[8]*m[5]*m[14] - m[8]*m[6]*m[13] - m[12]*m[5]*m[10] + m[12]*m[6]*m[9];
            inv[1] = -m[1]*m[10]*m[15] + m[1]*m[11]*m[14] + m[9]*m[2]*m[15] - m[9]*m[3]*m[14] - m[13]*m[2]*m[11] + m[13]*m[3]*m[10];
            inv[5] = m[0]*m[10]*m[15] - m[0]*m[11]*m[14] - m[8]*m[2]*m[15] + m[8]*m[3]*m[14] + m[12]*m[2]*m[11] - m[12]*m[3]*m[10];
            inv[9] = -m[0]*m[9]*m[15] + m[0]*m[11]*m[13] + m[8]*m[1]*m[15] - m[8]*m[3]*m[13] - m[12]*m[1]*m[11] + m[12]*m[3]*m[9];
            inv[13] = m[0]*m[9]*m[14] - m[0]*m[10]*m[13] - m[8]*m[1]*m[14] + m[8]*m[2]*m[13] + m[12]*m[1]*m[10] - m[12]*m[2]*m[9];
            inv[2] = m[1]*m[6]*m[15] - m[1]*m[7]*m[14] - m[5]*m[2]*m[15] + m[5]*m[3]*m[14] + m[13]*m[2]*m[7] - m[13]*m[3]*m[6];
            inv[6] = -m[0]*m[6]*m[15] + m[0]*m[7]*m[14] + m[4]*m[2]*m[15] - m[4]*m[3]*m[14] - m[12]*m[2]*m[7] + m[12]*m[3]*m[6];
            inv[10] = m[0]*m[5]*m[15] - m[0]*m[7]*m[13] - m[4]*m[1]*m[15] + m[4]*m[3]*m[13] + m[12]*m[1]*m[7] - m[12]*m[3]*m[5];
            inv[14] = -m[0]*m[5]*m[14] + m[0]*m[6]*m[13] + m[4]*m[1]*m[14] - m[4]*m[2]*m[13] - m[12]*m[1]*m[6] + m[12]*m[2]*m[5];
            inv[3] = -m[1]*m[6]*m[11] + m[1]*m[7]*m[10] + m[5]*m[2]*m[11] - m[5]*m[3]*m[10] - m[9]*m[2]*m[7] + m[9]*m[3]*m[6];
            inv[7] = m[0]*m[6]*m[11] - m[0]*m[7]*m[10] - m[4]*m[2]*m[11] + m[4]*m[3]*m[10] + m[8]*m[2]*m[7] - m[8]*m[3]*m[6];
            inv[11] = -m[0]*m[5]*m[11] + m[0]*m[7]*m[9] + m[4]*m[1]*m[11] - m[4]*m[3]*m[9] - m[8]*m[1]*m[7] + m[8]*m[3]*m[5];
            inv[15] = m[0]*m[5]*m[10] - m[0]*m[6]*m[9] - m[4]*m[1]*m[10] + m[4]*m[2]*m[9] + m[8]*m[1]*m[6] - m[8]*m[2]*m[5];
            float det = m[0]*inv[0] + m[1]*inv[4] + m[2]*inv[8] + m[3]*inv[12];
            if (det == 0.0F) return false;
            det = 1.0F / det;
            for (int i = 0; i < 16; i++) invOut[i] = inv[i] * det;
            return true;
        }
    }

    public static class VertexBuffer {
        private int glBufferId;
        private final net.minecraft.client.renderer.vertex.VertexFormat vertexFormat;
        private int count;

        public VertexBuffer(net.minecraft.client.renderer.vertex.VertexFormat vertexFormatIn) {
            this.vertexFormat = vertexFormatIn;
            this.glBufferId = org.lwjgl.opengl.GL15.glGenBuffers();
        }

        public void bindBuffer() {
            org.lwjgl.opengl.GL15.glBindBuffer(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER, this.glBufferId);
        }

        public void bufferData(java.nio.ByteBuffer data) {
            if (data == null) {
                this.count = 0;
                return;
            }
            this.bindBuffer();
            int stride = this.vertexFormat != null ? Math.max(1, this.vertexFormat.getSize()) : 1;
            this.count = data.remaining() / stride;
            org.lwjgl.opengl.GL15.glBufferData(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER, data, org.lwjgl.opengl.GL15.GL_STATIC_DRAW);
            this.unbindBuffer();
        }

        public void drawArrays(int mode) {
            if (this.count > 0) {
                GL11.glDrawArrays(mode, 0, this.count);
            }
        }

        public void unbindBuffer() {
            org.lwjgl.opengl.GL15.glBindBuffer(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER, 0);
        }

        public void deleteGlBuffers() {
            if (this.glBufferId >= 0) {
                org.lwjgl.opengl.GL15.glDeleteBuffers(this.glBufferId);
                this.glBufferId = -1;
            }
        }
    }

    public static final class Display {
        private Display() {}
        public static boolean isActive() { return GLFW.glfwGetWindowAttrib(Minecraft.getInstance().getMainWindow().getHandle(), GLFW.GLFW_FOCUSED) != 0; }
        public static boolean isCreated() { return Minecraft.getInstance().getMainWindow() != null; }
        public static int getWidth() { return Minecraft.getInstance().getMainWindow().getWidth(); }
        public static int getHeight() { return Minecraft.getInstance().getMainWindow().getHeight(); }
        public static boolean wasResized() { return false; }
        public static String getTitle() { return "Minecraft"; }
        public static void setTitle(String title) { if (title != null && Minecraft.getInstance().getMainWindow() != null) GLFW.glfwSetWindowTitle(Minecraft.getInstance().getMainWindow().getHandle(), title); }
        public static void sync(int fps) {}
        public static void update() {}
    }

    public static final class Sphere {
        private boolean textureFlag = false;
        public void setTextureFlag(boolean textureFlag) { this.textureFlag = textureFlag; }
        public void setDrawStyle(int drawStyle) {}
        public void setNormals(int normals) {}
        public void setOrientation(int orientation) {}

        public void draw(float radius, int slices, int stacks) {
            if (slices < 2 || stacks < 1) return;
            double dRho = Math.PI / stacks;
            double dTheta = 2.0D * Math.PI / slices;
            for (int i = 0; i < stacks; i++) {
                double rho = i * dRho;
                double sinRho = Math.sin(rho);
                double cosRho = Math.cos(rho);
                double sinRhoNext = Math.sin(rho + dRho);
                double cosRhoNext = Math.cos(rho + dRho);
                GL11.glBegin(GL11.GL_QUAD_STRIP);
                for (int j = 0; j <= slices; j++) {
                    double theta = (j == slices) ? 0.0D : j * dTheta;
                    float x = (float) (-Math.sin(theta) * sinRho);
                    float y = (float) (Math.cos(theta) * sinRho);
                    float z = (float) cosRho;
                    if (textureFlag) GL11.glTexCoord2f((float) j / slices, 1.0F - (float) i / stacks);
                    GL11.glNormal3f(x, y, z);
                    GL11.glVertex3f(x * radius, y * radius, z * radius);

                    x = (float) (-Math.sin(theta) * sinRhoNext);
                    y = (float) (Math.cos(theta) * sinRhoNext);
                    z = (float) cosRhoNext;
                    if (textureFlag) GL11.glTexCoord2f((float) j / slices, 1.0F - (float) (i + 1) / stacks);
                    GL11.glNormal3f(x, y, z);
                    GL11.glVertex3f(x * radius, y * radius, z * radius);
                }
                GL11.glEnd();
            }
        }
    }

    public static final class OpenGlHelper {
        public static final int GL_LINK_STATUS = org.lwjgl.opengl.GL20.GL_LINK_STATUS;
        public static final int GL_COMPILE_STATUS = org.lwjgl.opengl.GL20.GL_COMPILE_STATUS;
        public static final int GL_VERTEX_SHADER = org.lwjgl.opengl.GL20.GL_VERTEX_SHADER;
        public static final int GL_FRAGMENT_SHADER = org.lwjgl.opengl.GL20.GL_FRAGMENT_SHADER;
        public static final int GL_INFO_LOG_LENGTH = org.lwjgl.opengl.GL20.GL_INFO_LOG_LENGTH;
        public static final int GL_ARRAY_BUFFER = GL15.GL_ARRAY_BUFFER;
        public static final int GL_STATIC_DRAW = GL15.GL_STATIC_DRAW;
        public static final int GL_FRAMEBUFFER = org.lwjgl.opengl.GL30.GL_FRAMEBUFFER;
        public enum FboMode { BASE, ARB, EXT }
        public static final FboMode framebufferType = FboMode.BASE;
        public static final int GL_TEXTURE0 = org.lwjgl.opengl.GL13.GL_TEXTURE0;
        public static final int GL_TEXTURE1 = org.lwjgl.opengl.GL13.GL_TEXTURE1;
        public static final int GL_TEXTURE2 = org.lwjgl.opengl.GL13.GL_TEXTURE2;
        public static final int GL_TEXTURE3 = org.lwjgl.opengl.GL13.GL_TEXTURE3;
        public static final int GL_TEXTURE4 = org.lwjgl.opengl.GL13.GL_TEXTURE4;
        public static final int GL_TEXTURE5 = org.lwjgl.opengl.GL13.GL_TEXTURE5;
        public static final int GL_TEXTURE6 = org.lwjgl.opengl.GL13.GL_TEXTURE6;
        public static final int GL_TEXTURE7 = org.lwjgl.opengl.GL13.GL_TEXTURE7;
        public static final int defaultTexUnit = org.lwjgl.opengl.GL13.GL_TEXTURE0;
        public static final int lightmapTexUnit = org.lwjgl.opengl.GL13.GL_TEXTURE1;
        public static float lastBrightnessX = 240.0F;
        public static float lastBrightnessY = 240.0F;
        public static boolean shadersSupported = true;
        public static boolean arbShaders = false;
        public static boolean framebufferSupported = true;
        public static boolean vboSupported = true;
        public static boolean openGL14 = true;
        public static boolean openGL21 = true;

        private OpenGlHelper() {}
        public static boolean areShadersSupported() { return true; }
        public static boolean isFramebufferEnabled() { return true; }
        public static boolean useVbo() { return true; }
        public static void initializeTextures() {}
        public static int glCreateProgram() { return org.lwjgl.opengl.GL20.glCreateProgram(); }
        public static void glDeleteProgram(int program) { org.lwjgl.opengl.GL20.glDeleteProgram(program); }
        public static void glUseProgram(int program) { org.lwjgl.opengl.GL20.glUseProgram(program); }
        public static void glLinkProgram(int program) { org.lwjgl.opengl.GL20.glLinkProgram(program); }
        public static int glGetProgrami(int program, int pname) { return org.lwjgl.opengl.GL20.glGetProgrami(program, pname); }
        public static String glGetProgramInfoLog(int program, int maxLen) { return org.lwjgl.opengl.GL20.glGetProgramInfoLog(program, maxLen); }
        public static int glCreateShader(int type) { return org.lwjgl.opengl.GL20.glCreateShader(type); }
        public static void glDeleteShader(int shader) { org.lwjgl.opengl.GL20.glDeleteShader(shader); }
        public static void glAttachShader(int program, int shader) { org.lwjgl.opengl.GL20.glAttachShader(program, shader); }
        public static void glCompileShader(int shader) { org.lwjgl.opengl.GL20.glCompileShader(shader); }
        public static int glGetShaderi(int shader, int pname) { return org.lwjgl.opengl.GL20.glGetShaderi(shader, pname); }
        public static String glGetShaderInfoLog(int shader, int maxLen) { return org.lwjgl.opengl.GL20.glGetShaderInfoLog(shader, maxLen); }
        public static int glGetUniformLocation(int program, CharSequence name) { return org.lwjgl.opengl.GL20.glGetUniformLocation(program, name); }
        public static void glUniform1i(int loc, int v0) { org.lwjgl.opengl.GL20.glUniform1i(loc, v0); }
        public static void glUniform2i(int loc, int v0, int v1) { org.lwjgl.opengl.GL20.glUniform2i(loc, v0, v1); }
        public static void glUniform3i(int loc, int v0, int v1, int v2) { org.lwjgl.opengl.GL20.glUniform3i(loc, v0, v1, v2); }
        public static void glUniform4i(int loc, int v0, int v1, int v2, int v3) { org.lwjgl.opengl.GL20.glUniform4i(loc, v0, v1, v2, v3); }
        public static void glUniform1(int loc, IntBuffer vals) { org.lwjgl.opengl.GL20.glUniform1iv(loc, vals); }
        public static void glUniform2(int loc, IntBuffer vals) { org.lwjgl.opengl.GL20.glUniform2iv(loc, vals); }
        public static void glUniform3(int loc, IntBuffer vals) { org.lwjgl.opengl.GL20.glUniform3iv(loc, vals); }
        public static void glUniform4(int loc, IntBuffer vals) { org.lwjgl.opengl.GL20.glUniform4iv(loc, vals); }
        public static void glUniform1(int loc, FloatBuffer vals) { org.lwjgl.opengl.GL20.glUniform1fv(loc, vals); }
        public static void glUniform2(int loc, FloatBuffer vals) { org.lwjgl.opengl.GL20.glUniform2fv(loc, vals); }
        public static void glUniform3(int loc, FloatBuffer vals) { org.lwjgl.opengl.GL20.glUniform3fv(loc, vals); }
        public static void glUniform4(int loc, FloatBuffer vals) { org.lwjgl.opengl.GL20.glUniform4fv(loc, vals); }
        public static void glUniformMatrix2(int loc, boolean transpose, FloatBuffer vals) { org.lwjgl.opengl.GL20.glUniformMatrix2fv(loc, transpose, vals); }
        public static void glUniformMatrix3(int loc, boolean transpose, FloatBuffer vals) { org.lwjgl.opengl.GL20.glUniformMatrix3fv(loc, transpose, vals); }
        public static void glUniformMatrix4(int loc, boolean transpose, FloatBuffer vals) { org.lwjgl.opengl.GL20.glUniformMatrix4fv(loc, transpose, vals); }
        public static void glShaderSource(int shader, java.nio.ByteBuffer string) {
            if (string == null) return;
            java.nio.ByteBuffer slice = string.slice();
            byte[] bytes = new byte[slice.remaining()];
            slice.get(bytes);
            org.lwjgl.opengl.GL20.glShaderSource(shader, new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
        }
        public static void glShaderSource(int shader, CharSequence source) { org.lwjgl.opengl.GL20.glShaderSource(shader, source); }
        public static void setLightmapTextureCoords(int target, float s, float t) {
            lastBrightnessX = s;
            lastBrightnessY = t;
            com.mojang.blaze3d.systems.RenderSystem.glMultiTexCoord2f(target, s, t);
        }
        public static void setActiveTexture(int tex) { com.mojang.blaze3d.systems.RenderSystem.activeTexture(tex); }
        public static void setClientActiveTexture(int tex) { com.mojang.blaze3d.platform.GlStateManager.clientActiveTexture(tex); }
        public static void glBlendFunc(int sFactorRGB, int dFactorRGB, int sFactorAlpha, int dFactorAlpha) {
            com.mojang.blaze3d.systems.RenderSystem.blendFuncSeparate(sFactorRGB, dFactorRGB, sFactorAlpha, dFactorAlpha);
        }
        public static void glBindBuffer(int target, int buffer) { GL15.glBindBuffer(target, buffer); }
        public static void glBufferData(int target, java.nio.ByteBuffer data, int usage) { GL15.glBufferData(target, data, usage); }
        public static int glGenBuffers() { return GL15.glGenBuffers(); }
        public static void glDeleteBuffers(int buffer) { GL15.glDeleteBuffers(buffer); }
    }

    public static class VertexBufferUploader {
        private VertexBuffer vertexBuffer;
        public void setVertexBuffer(VertexBuffer vertexBufferIn) {
            this.vertexBuffer = vertexBufferIn;
        }
        public void draw(net.minecraft.client.renderer.BufferBuilder bufferBuilderIn) {
            if (bufferBuilderIn == null) return;
            com.mojang.datafixers.util.Pair<net.minecraft.client.renderer.BufferBuilder.DrawState, java.nio.ByteBuffer> next = bufferBuilderIn.getNextBuffer();
            if (this.vertexBuffer != null && next != null && next.getSecond() != null) {
                this.vertexBuffer.bufferData(next.getSecond());
            }
            bufferBuilderIn.reset();
        }
    }
}
"""

    private fun renderLegacyAudioClass(pkg: String): String = """package $pkg;

import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.client.audio.ISound;

/**
 * Zero-reflection compilation/runtime compatibility bridge for legacy 1.12.2 SoundManager & Paulscode audio classes.
 */
public final class ModporterLegacyAudio {
    private static final SoundManager DEFAULT_MANAGER = new SoundManager();

    private ModporterLegacyAudio() {}

    public static SoundManager getSoundManager(@Nullable Object holder) {
        return DEFAULT_MANAGER;
    }

    public static final class SoundSystemConfig {
        public static final Object THREAD_SYNC = new Object();
        private SoundSystemConfig() {}
    }

    public static class Channel {
        @Nullable
        public Source attachedSource;
        public void cleanup() {}
    }

    public static class ChannelLWJGLOpenAL extends Channel {
        @Nullable
        public IntBuffer ALSource;
    }

    public static class Source {
        @Nullable
        public Channel channel;
        @Nullable
        public String sourcename;
        public boolean toStream = false;
        public boolean toLoop = false;
        public boolean paused() { return false; }
        public boolean playing() { return false; }
        public void cleanup() {}
    }

    public static class SourceLWJGLOpenAL extends Source {
        @Nullable
        public ChannelLWJGLOpenAL channelOpenAL;
    }

    public static class Library {
        public Map<String, Source> sourceMap = new HashMap<>();
        public void cleanup() {}
    }

    public static class LibraryLWJGLOpenAL extends Library {
    }

    public static class SoundSystem {
        protected Library soundLibrary = new LibraryLWJGLOpenAL();
        public void pause(String sourcename) {}
        public void play(String sourcename) {}
        public void stop(String sourcename) {}
        public void removeSource(String sourcename) {}
        public boolean playing(String sourcename) { return false; }
        public void setVolume(String sourcename, float value) {}
        public void setPitch(String sourcename, float value) {}
        public void setPosition(String sourcename, float x, float y, float z) {}
        public void cleanup() {}
    }

    public static class SoundManager {
        public SoundSystem sndSystem = new SoundSystem();
        public Map<ISound, String> invPlayingSounds = new HashMap<>();
        public Map<String, ISound> playingSounds = new HashMap<>();
        public boolean loaded = false;
    }
}
"""
}

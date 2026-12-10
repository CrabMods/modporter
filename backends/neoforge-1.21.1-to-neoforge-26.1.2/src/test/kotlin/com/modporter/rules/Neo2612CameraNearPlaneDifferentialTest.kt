package com.modporter.rules

import org.junit.jupiter.api.Assertions.assertEquals
import kotlin.test.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class Neo2612CameraNearPlaneDifferentialTest {
    @TempDir lateinit var temp: Path

    @Test fun `generated plane is bit exact to source despite different target projection and preserves evaluation order`() {
        val expected = compile("source", common() + mapOf(
            "net/minecraft/client/Camera.java" to sourceCamera(),
            "probe/Driver.java" to sourceDriver()
        ))
        val template = assertNotNull(javaClass.getResourceAsStream(
            "/rules/neoforge1211to2612/LegacyCameraPlane.java.template"
        )).bufferedReader().use { it.readText() }.replace("@PACKAGE@", "generated")
        val actual = compile("target", common() + mapOf(
            "net/minecraft/client/Camera.java" to targetCamera(),
            "generated/LegacyCameraPlane.java" to template,
            "probe/Driver.java" to targetDriver()
        ))
        assertEquals(expected, actual)
    }

    private fun compile(name: String, sources: Map<String, String>): String {
        val root = temp.resolve(name).createDirectories()
        val classes = root.resolve("classes").createDirectories()
        val paths = sources.map { (path, source) ->
            root.resolve("src/$path").also { file ->
                file.parent.createDirectories()
                file.writeText(source.trimIndent())
            }
        }
        val diagnostics = ByteArrayOutputStream()
        val arguments = listOf("-proc:none", "-encoding", "UTF-8", "-d", classes.toString()) + paths.map { it.toString() }
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(
            null, diagnostics, diagnostics, *arguments.toTypedArray()
        ), diagnostics.toString("UTF-8"))
        return URLClassLoader(arrayOf(classes.toUri().toURL()), ClassLoader.getPlatformClassLoader()).use { loader ->
            loader.loadClass("probe.Driver").getMethod("run").invoke(null) as String
        }
    }

    private fun common(): Map<String, String> = mapOf(
        "org/joml/Vector3fc.java" to """
            package org.joml;
            public interface Vector3fc { float x(); float y(); float z(); }
        """,
        "org/joml/Vector3f.java" to """
            package org.joml;
            public final class Vector3f implements Vector3fc {
                private final String event; private final float x,y,z;
                public Vector3f(String event,float x,float y,float z){this.event=event;this.x=x;this.y=y;this.z=z;}
                public float x(){probe.Events.add(event);return x;} public float y(){return y;} public float z(){return z;}
            }
        """,
        "net/minecraft/world/phys/Vec3.java" to """
            package net.minecraft.world.phys;
            public final class Vec3 {
                public final double x,y,z;
                public Vec3(double x,double y,double z){this.x=x;this.y=y;this.z=z;}
                public Vec3(org.joml.Vector3fc v){this(v.x(),v.y(),v.z());}
                public Vec3 scale(double scale){return new Vec3(x*scale,y*scale,z*scale);}
                public Vec3 add(Vec3 other){return new Vec3(x+other.x,y+other.y,z+other.z);}
                public Vec3 subtract(Vec3 other){return new Vec3(x-other.x,y-other.y,z-other.z);}
            }
        """,
        "net/minecraft/client/Window.java" to """
            package net.minecraft.client;
            public final class Window {
                private final int width,height;
                public Window(int width,int height){this.width=width;this.height=height;}
                public int getWidth(){probe.Events.add("X");return width;}
                public int getHeight(){probe.Events.add("H");return height;}
            }
        """,
        "net/minecraft/client/Options.java" to """
            package net.minecraft.client;
            public final class Options {
                private final Value fov;
                public Options(int fov){this.fov=new Value(fov);}
                public Value fov(){probe.Events.add("O");return fov;}
                public static final class Value {
                    private final Integer value;
                    Value(int value){this.value=value;}
                    public Integer get(){probe.Events.add("V");return value;}
                }
            }
        """,
        "net/minecraft/client/Minecraft.java" to """
            package net.minecraft.client;
            public final class Minecraft {
                private static Minecraft instance;
                public final Options options; private final Window window;
                public Minecraft(Options options,Window window){this.options=options;this.window=window;}
                public static void install(Minecraft value){instance=value;}
                public static Minecraft getInstance(){probe.Events.add("M");return instance;}
                public Window getWindow(){probe.Events.add("W");return window;}
            }
        """,
        "net/minecraft/client/renderer/entity/EntityRenderDispatcher.java" to """
            package net.minecraft.client.renderer.entity;
            public final class EntityRenderDispatcher {
                public net.minecraft.client.Camera camera;
                public EntityRenderDispatcher(net.minecraft.client.Camera camera){this.camera=camera;}
            }
        """,
        "probe/Events.java" to """
            package probe;
            public final class Events {
                private static final StringBuilder LOG=new StringBuilder();
                public static void add(String event){LOG.append(event);}
                public static void clear(){LOG.setLength(0);}
                public static String value(){return LOG.toString();}
            }
        """
    )
    private fun sourceCamera(): String = """
        package net.minecraft.client;
        import net.minecraft.world.phys.Vec3;
        import org.joml.Vector3fc;
        public class Camera {
            private final Vector3fc forwards,left,up;
            public Camera(Vector3fc forwards,Vector3fc left,Vector3fc up){this.forwards=forwards;this.left=left;this.up=up;}
            public Camera.NearPlane getNearPlane() {
                Minecraft minecraft = Minecraft.getInstance();
                double d0 = (double)minecraft.getWindow().getWidth() / (double)minecraft.getWindow().getHeight();
                double d1 = Math.tan((double)((float)minecraft.options.fov().get().intValue() * (float) (Math.PI / 180.0)) / 2.0) * 0.05F;
                double d2 = d1 * d0;
                Vec3 vec3 = new Vec3(this.forwards).scale(0.05F);
                Vec3 vec31 = new Vec3(this.left).scale(d2);
                Vec3 vec32 = new Vec3(this.up).scale(d1);
                return new Camera.NearPlane(vec3, vec31, vec32);
            }
            public static class NearPlane {
                final Vec3 forward; private final Vec3 left,up;
                NearPlane(Vec3 forward,Vec3 left,Vec3 up){this.forward=forward;this.left=left;this.up=up;}
                public Vec3 getTopLeft(){return forward.add(up).add(left);}
                public Vec3 getTopRight(){return forward.add(up).subtract(left);}
                public Vec3 getBottomLeft(){return forward.subtract(up).add(left);}
                public Vec3 getBottomRight(){return forward.subtract(up).subtract(left);}
                public Vec3 getPointOnPlane(float leftScale,float upScale){return forward.add(up.scale((double)upScale)).subtract(left.scale((double)leftScale));}
            }
        }
    """

    private fun targetCamera(): String = """
        package net.minecraft.client;
        import net.minecraft.world.phys.Vec3;
        import org.joml.Vector3fc;
        public class Camera {
            private final Vector3fc forwards,left,up; private final Projection projection;
            public Camera(Vector3fc forwards,Vector3fc left,Vector3fc up,Projection projection){this.forwards=forwards;this.left=left;this.up=up;this.projection=projection;}
            public Camera.NearPlane getNearPlane(float fov) {
                double aspectRatio = (double)this.projection.width() / this.projection.height();
                double planeHeight = Math.tan(fov * (float) (Math.PI / 180.0) / 2.0) * this.projection.zNear();
                double planeWidth = planeHeight * aspectRatio;
                Vec3 forwardsVec3 = new Vec3(this.forwards).scale(this.projection.zNear());
                Vec3 leftVec3 = new Vec3(this.left).scale(planeWidth);
                Vec3 upVec3 = new Vec3(this.up).scale(planeHeight);
                return new Camera.NearPlane(forwardsVec3,leftVec3,upVec3);
            }
            public Vector3fc forwardVector(){return forwards;}
            public Vector3fc upVector(){return up;}
            public Vector3fc leftVector(){return left;}
            public static final class Projection {
                private final float width,height,zNear;
                public Projection(float width,float height,float zNear){this.width=width;this.height=height;this.zNear=zNear;}
                public float width(){return width;} public float height(){return height;} public float zNear(){return zNear;}
            }
            public static class NearPlane {
                private final Vec3 forward,left,up;
                private NearPlane(Vec3 forward,Vec3 left,Vec3 up){this.forward=forward;this.left=left;this.up=up;}
                public Vec3 getTopLeft(){return forward.add(up).add(left);}
                public Vec3 getTopRight(){return forward.add(up).subtract(left);}
                public Vec3 getBottomLeft(){return forward.subtract(up).add(left);}
                public Vec3 getBottomRight(){return forward.subtract(up).subtract(left);}
                public Vec3 getPointOnPlane(float leftScale,float upScale){return forward.add(up.scale((double)upScale)).subtract(left.scale((double)leftScale));}
            }
        }
    """

    private fun sourceDriver(): String = driver("Camera.NearPlane", "dispatcher.camera.getNearPlane()", false)

    private fun targetDriver(): String = driver("LegacyCameraPlane.Plane", "LegacyCameraPlane.nearPlane(dispatcher)", true)
    private fun driver(planeType: String, planeExpression: String, target: Boolean): String {
        val imports = if (target) "import generated.LegacyCameraPlane;" else ""
        val camera = if (target)
            "new Camera(forward,left,up,new Camera.Projection(7.0F,31.0F,3.75F))"
        else "new Camera(forward,left,up)"
        val orderedPlaneExpression = if (target)
            "LegacyCameraPlane.nearPlane(receiver(dispatcher))"
        else "receiver(dispatcher).camera.getNearPlane()"
        val projectionCheck = if (target) """
            Vec3 legacyTop = LegacyCameraPlane.nearPlane(dispatcher).getTopLeft();
            Vec3 nativeTop = camera.getNearPlane(97.0F).getTopLeft();
            if (same(legacyTop,nativeTop)) throw new AssertionError("target projection unexpectedly matched source window/zNear");
        """ else ""
        return """
            package probe;
            import net.minecraft.client.*;
            import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
            import net.minecraft.world.phys.Vec3;
            import org.joml.*;
            $imports
            public final class Driver {
                private static EntityRenderDispatcher dispatcher;
                private static EntityRenderDispatcher receiver(EntityRenderDispatcher value){Events.add("R");return value;}
                private static EntityRenderDispatcher nullDispatcher(){Events.add("R");return null;}
                private static float leftArg(){Events.add("A");return -1.25F;}
                private static float upArg(){Events.add("B");return 2.5F;}
                private static boolean same(Vec3 a,Vec3 b){return Double.doubleToLongBits(a.x)==Double.doubleToLongBits(b.x)&&Double.doubleToLongBits(a.y)==Double.doubleToLongBits(b.y)&&Double.doubleToLongBits(a.z)==Double.doubleToLongBits(b.z);}
                private static String bits(Vec3 value){return Long.toHexString(Double.doubleToLongBits(value.x))+","+Long.toHexString(Double.doubleToLongBits(value.y))+","+Long.toHexString(Double.doubleToLongBits(value.z));}
                private static String observe($planeType plane){
                    Vec3[] values={plane.getTopLeft(),plane.getTopRight(),plane.getBottomLeft(),plane.getBottomRight(),
                        plane.getPointOnPlane(-1.25F,2.5F),plane.getPointOnPlane(0.0F,0.0F),plane.getPointOnPlane(3.75F,-4.5F)};
                    StringBuilder result=new StringBuilder();
                    for(Vec3 value:values){if(result.length()>0)result.append(';');result.append(bits(value));}
                    return result.toString();
                }
                private static String failure(Runnable action){try{action.run();return "none";}catch(Throwable failure){return failure.getClass().getName();}}
                public static String run(){
                    Vector3fc forward=new Vector3f("F",2.0F,-3.0F,5.0F);
                    Vector3fc left=new Vector3f("L",-7.0F,11.0F,13.0F);
                    Vector3fc up=new Vector3f("U",17.0F,-19.0F,23.0F);
                    Camera camera=$camera;
                    dispatcher=new EntityRenderDispatcher(camera);
                    Minecraft.install(new Minecraft(new Options(97),new Window(1234,777)));
                    Events.clear();
                    String coordinates=observe($planeExpression);
                    $projectionCheck
                    Events.clear();
                    $orderedPlaneExpression.getPointOnPlane(leftArg(),upArg());
                    String order=Events.value();
                    if(!order.equals("RMWXWHOVFLUAB")) throw new AssertionError("evaluation order "+order);
                    Events.clear();
                    String nullDispatcherFailure=failure(()->${if (target) "LegacyCameraPlane.nearPlane(nullDispatcher())" else "nullDispatcher().camera.getNearPlane()"});
                    String nullDispatcherEvents=Events.value();
                    Events.clear();
                    EntityRenderDispatcher noCamera=new EntityRenderDispatcher(null);
                    String nullCameraFailure=failure(()->${if (target) "LegacyCameraPlane.nearPlane(receiver(noCamera)).getPointOnPlane(leftArg(),upArg())" else "receiver(noCamera).camera.getNearPlane().getPointOnPlane(leftArg(),upArg())"});
                    String nullCameraEvents=Events.value();
                    if(!nullDispatcherFailure.equals("java.lang.NullPointerException")||!nullDispatcherEvents.equals("R")) throw new AssertionError("null dispatcher timing");
                    if(!nullCameraFailure.equals("java.lang.NullPointerException")||!nullCameraEvents.equals("R")) throw new AssertionError("null camera timing");
                    return coordinates+"|"+order+"|"+nullDispatcherFailure+":"+nullDispatcherEvents+"|"+nullCameraFailure+":"+nullCameraEvents;
                }
            }
        """
    }
}

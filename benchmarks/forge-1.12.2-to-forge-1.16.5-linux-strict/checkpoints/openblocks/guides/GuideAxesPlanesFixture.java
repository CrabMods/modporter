import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Set;
import openmods.shapes.IShapeGenerator;
import openmods.shapes.ShapeAxesGenerator;
import openmods.shapes.ShapePlanesGenerator;
public final class GuideAxesPlanesFixture {
  public static void main(String[] args) throws Exception {
    IShapeGenerator[] modes={new ShapeAxesGenerator(),new ShapePlanesGenerator()};
    long raw=0, unique=0, cases=0;
    MessageDigest d=MessageDigest.getInstance("SHA-256");
    for(int mode=0;mode<2;mode++)
      for(int nx=0;nx<=3;nx++) for(int ny=0;ny<=3;ny++) for(int nz=0;nz<=3;nz++)
      for(int px=0;px<=3;px++) for(int py=0;py<=3;py++) for(int pz=0;pz<=3;pz++) {
        int X=nx+px+1,Y=ny+py+1,Z=nz+pz+1;
        final int ix=nx, iy=ny, iz=nz, ax=px, ay=py, az=pz, m=mode;
        final int[] callbacks={0};
        final Set<Integer> points=new HashSet<>();
        d.update((byte)mode);d.update((byte)nx);d.update((byte)ny);d.update((byte)nz);
        d.update((byte)px);d.update((byte)py);d.update((byte)pz);
        modes[mode].generateShape(-nx,-ny,-nz,px,py,pz,(x,y,z)->{
           int zero=(x==0?1:0)+(y==0?1:0)+(z==0?1:0);
           if(!(x>=-ix&&x<=ax&&y>=-iy&&y<=ay&&z>=-iz&&z<=az&&zero>=(m==0?2:1)))
             throw new AssertionError("out-of-mode emitted coordinate");
           callbacks[0]++;
           points.add((x+4)*100+(y+4)*10+z+4);
           d.update((byte)x);d.update((byte)y);d.update((byte)z);
        });
        int expectedRaw=mode==0?X+Y+Z:X*Y+Y*Z+X*Z;
        int expectedUnique=mode==0?expectedRaw-2:expectedRaw-X-Y-Z+1;
        if(callbacks[0]!=expectedRaw||points.size()!=expectedUnique) throw new AssertionError("wrong coverage or ordered duplicates");
        raw+=callbacks[0];unique+=points.size();cases++;
      }
    StringBuilder sha=new StringBuilder();
    for(byte b:d.digest())sha.append(String.format("%02x",b&255));
    System.out.println("OPENBLOCKS_AUTHORED_GUIDE_SHAPE_PARITY modes=2 cases="+cases+" rawCallbacks="+raw+" distinctOutputs="+unique+" orderedTraceSha256="+sha);
  }
}

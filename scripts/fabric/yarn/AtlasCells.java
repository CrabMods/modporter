import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarFile;

import javax.imageio.ImageIO;

/**
 * Verify small, versioned vanilla HUD cells in the caller's own pinned game files.
 * Emit neither game images nor coordinates inside a sprite. Only ordinary sprite
 * keys and, if necessary, an unambiguous RGB lookup on the target's own input.
 */
final class AtlasCells {
    private AtlasCells() {}
    static final String OLD="56b71336d2b4fdffd197f56595b0da93e32a946f78f382a299b8f4b92758bb0f";
    static final String NEW="499f6897d1837516680f3114072d8106e11c9adcd933fe5cf051b551089b0c99";
    static final String LEGACY="textures/gui/icons.png";
    static final int SHEET=256;
    static final int EDGE=9;
    record Variant(String base,Map<Integer,Integer> colors) {}
    record Row(int u,int v,String source,String output,int changedPixels,String paletteSha256) {}
    record Data(List<Row> cells,String source,int variants) {}

    static void need(boolean ok,String msg) { AtlasPass.need(ok,msg); }

    static BufferedImage read(JarFile jar,String path,int size) throws IOException {
        var res=jar.getJarEntry("assets/minecraft/"+path);
        need(res!=null && res.getSize()>0 && res.getSize()<=524288,"missing/oversized "+path);
        try (var in=jar.getInputStream(res)) {
            var img=ImageIO.read(in);
            need(img!=null && img.getWidth()==size && img.getHeight()==size,"unexpected size: "+path);
            return img;
        }
    }

    static String base(int slot) {
        int u=slot%SHEET, v=slot/SHEET;
        if (v==0 || v==45) {
            String prefix=v==45?"hardcore_":"";
            return "hud/heart/"+switch (u) {
                case 25 -> "container_"+prefix+"blinking";
                case 52 -> prefix+"full";
                case 61 -> prefix+"half";
                default -> throw new AtlasPass.Unsupported("unqualified heart U: "+u);
            };
        }
        need(v==27,"unqualified HUD row: "+v);
        return "hud/food_"+switch (u) {
            case 16,25,34,43,124 -> "empty";
            case 52,70 -> "full";
            case 61,79 -> "half";
            case 88,106 -> "full_hunger";
            case 97,115 -> "half_hunger";
            case 133 -> "empty_hunger";
            default -> throw new AtlasPass.Unsupported("unqualified food U: "+u);
        };
    }

    // ImageIO returns ARGB; NativeImage.apply(IntUnaryOperator) operates on ABGR.
    private static int bgr(int argb) { return Integer.reverseBytes(argb<<8)&0xffffff; }
    static String rgb(int value) { return String.format(Locale.ROOT,"0x%06x",value); }

    static Data render(Path old,Path current,SortedSet<Integer> slots,String template,
                       String namespace,String directory) throws IOException {
        need(!slots.isEmpty() && slots.size()<=20,"invalid HUD mapping");
        need(Files.size(old)<64L*1024*1024 && Files.size(current)<64L*1024*1024
                && OLD.equals(YarnContract.sha(Files.readAllBytes(old)))
                && NEW.equals(YarnContract.sha(Files.readAllBytes(current))),"unexpected game resources");
        ImageIO.setUseCache(false);
        Map<Variant,List<Integer>> variants=new LinkedHashMap<>();
        var rows=new ArrayList<Row>();
        var keys=new StringJoiner("\n");
        var ids=new StringJoiner("\n");
        var colors=new StringJoiner("\n");
        var nums=new StringJoiner(", ");
        var params=new StringJoiner(",\n            ");
        try (var prior=new JarFile(old.toFile()); var next=new JarFile(current.toFile())) {
            var legacy=read(prior,LEGACY,SHEET);
            need(next.getJarEntry("assets/minecraft/"+LEGACY)==null,"target still contains legacy sheet");
            for (int slot:slots) {
                int u=slot%SHEET,v=slot/SHEET;
                String key=base(slot);
                var input=read(next,"textures/gui/sprites/"+key+".png",EDGE);
                var table=new TreeMap<Integer,Integer>();
                int changes=0;
                for (int y=0;y<EDGE;y++) for(int x=0;x<EDGE;x++) {
                    int a=legacy.getRGB(u+x,v+y),b=input.getRGB(x,y);
                    need((a>>>24)==(b>>>24),"alpha mismatch");
                    if ((b>>>24)==0) { need(a==b,"hidden color mismatch"); continue; }
                    Integer prev=table.put(bgr(b),bgr(a));
                    need(prev==null || prev==bgr(a),"non-functional palette");
                    if (a!=b) changes++;
                }
                table.entrySet().removeIf(e->e.getKey().equals(e.getValue()));
                need(table.size()<=32,"palette is not a small color transform");
                String output="minecraft:"+key;
                if (!table.isEmpty()) {
                    var group=variants.computeIfAbsent(new Variant(key,table),ignored->new ArrayList<>());
                    group.add(slot);
                    output=namespace+":"+directory+"/v"+group.getFirst();
                }
                rows.add(new Row(u,v,key,output,changes,AtlasPass.sha(table.toString())));
                keys.add("                case "+slot+" -> \""+key+"\";");
                params.add("key("+slot+")");
            }
        }
        for (var item:variants.entrySet()) {
            var group=item.getValue();
            String when="                case "+String.join(", ",group.stream().map(String::valueOf).toList())+" -> ";
            ids.add(when+"\""+namespace+":"+directory+"/v"+group.getFirst()+"\";");
            nums.add(group.getFirst().toString());
            colors.add(when+"switch (bgr) {");
            item.getKey().colors().forEach((k,v)->colors.add("                    case "+rgb(k)+" -> "+rgb(v)+";"));
            colors.add("                    default -> bgr;").add("                };");
        }
        // The helper is a palette atlas source. A pure direct-key project must
        // not install a reader/accessor or reserve a custom source type for no reason.
        need(!variants.isEmpty(),"no palette needed; requires a direct-only HUD projection");
        String bridge=template.replace("@KEYS@",keys.toString()).replace("@SLOTS@","            "+params)
                .replace("@VARIANTS@",ids.toString()).replace("@NUMS@",nums.toString()).replace("@COLORS@",colors.toString())
                .replace("@NS@",namespace).replace("@DIR@",directory);
        return new Data(List.copyOf(rows),bridge,variants.size());
    }
}

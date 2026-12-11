package com.modporter.rules;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

/** Provider-neutral read-only proof projection; token previews never write or grant native authority. */
public final class HistoricalSourcePreview {
    private HistoricalSourcePreview(){}

    public record Edit(int start,int end,String original,String replacement) {}
    public record FilePlan(String path,String sourceSha,List<Edit> edits) {
        public FilePlan { edits=List.copyOf(edits); }
        public String preview(String unchangedSource){
            require(sha(unchangedSource).equals(sourceSha),"old source snapshot drift");
            var preview=new StringBuilder(unchangedSource);
            int last=unchangedSource.length();
            for(int i=edits.size()-1;i>=0;i--){
                var e=edits.get(i);
                require(e.start()>=0&&e.end()>e.start()&&e.end()<=last&&
                    unchangedSource.substring(e.start(),e.end()).equals(e.original()),"old token drift or overlap");
                preview.replace(e.start(),e.end(),e.replacement());
                last=e.start();
            }
            return preview.toString();
        }
    }
    public record Family(List<FilePlan> files,List<String> roots,List<String> methods,List<String> callEdges,
                         List<String> nativeAccessors,List<String> publicAbiHolds) {
        public Family {
            files=List.copyOf(files);roots=List.copyOf(roots);methods=List.copyOf(methods);callEdges=List.copyOf(callEdges);
            nativeAccessors=List.copyOf(nativeAccessors);publicAbiHolds=List.copyOf(publicAbiHolds);
        }
    }
    private static String sha(String text){
        try{
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        }catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    private static void require(boolean condition,String why){if(!condition)throw new IllegalArgumentException(why);}
}

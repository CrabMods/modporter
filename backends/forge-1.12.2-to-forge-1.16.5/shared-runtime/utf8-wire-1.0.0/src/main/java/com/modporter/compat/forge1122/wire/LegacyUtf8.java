package com.modporter.compat.forge1122.wire;

import io.netty.buffer.ByteBuf;
import java.nio.charset.StandardCharsets;

/** Exact Forge 1.12.2 two-byte-length UTF-8 frame, not Minecraft's newer wider string codec. */
public final class LegacyUtf8 {
    private static final int MAX = 0x3fff;

    private LegacyUtf8() {}

    public static void writeUTF8String(ByteBuf output, String value) {
        byte[] utf8=value.getBytes(StandardCharsets.UTF_8);
        int size=utf8.length;
        if(size>MAX) throw new IllegalArgumentException("The string is too long for this encoding.");
        if(size>=128) output.writeByte(128|(size&127));
        output.writeByte(size>=128?size>>>7:size);
        output.writeBytes(utf8);
    }

    public static String readUTF8String(ByteBuf input) {
        int first=input.readByte()&255;
        int size=first&127;
        if(first>=128) {
            int second=input.readByte()&255;
            size|=(second&127)<<7;
            if(second>=128) {
                input.readByte();
                throw new RuntimeException("VarInt too big");
            }
        }
        String value=input.toString(input.readerIndex(),size,StandardCharsets.UTF_8);
        input.readerIndex(input.readerIndex()+size);
        return value;
    }
}

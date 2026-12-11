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

    public static int readVarInt(ByteBuf input, int maxSize) {
        if(maxSize<1||maxSize>5)
            throw new IllegalArgumentException(String.format("Varint length is between 1 and 5, not %d", (long)maxSize));
        int value=0, count=0, next;
        do {
            next=input.readByte();
            value|=(next&127)<<(7*count++);
            if(count>maxSize) throw new RuntimeException("VarInt too big");
        } while((next&128)!=0);
        return value;
    }

    public static void writeVarInt(ByteBuf output, int value, int maxSize) {
        int bytes=(value&-128)==0?1:(value&-16384)==0?2:(value&-2097152)==0?3:(value&-268435456)==0?4:5;
        if(bytes>maxSize)
            throw new IllegalArgumentException(String.format("Integer is too big for %d bytes", (long)maxSize));
        while((value&-128)!=0) {
            output.writeByte((value&127)|128);
            value>>>=7;
        }
        output.writeByte(value);
    }

    public static int readVarShort(ByteBuf input) {
        int low=input.readUnsignedShort();
        int high=0;
        if((low&0x8000)!=0) {
            low&=0x7fff;
            high=input.readUnsignedByte();
        }
        return ((high&0xff)<<15)|low;
    }

    public static void writeVarShort(ByteBuf output, int value) {
        int low=value&0x7fff;
        int high=(value&0x7f8000)>>15;
        if(high!=0) low|=0x8000;
        output.writeShort(low);
        if(high!=0) output.writeByte(high);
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

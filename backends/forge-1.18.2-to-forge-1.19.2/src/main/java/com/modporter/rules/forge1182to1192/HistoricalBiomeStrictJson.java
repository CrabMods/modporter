package com.modporter.rules.forge1182to1192;

import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;

/** Bounded legacy data review parser. Preserve exact number spellings and ordered arrays. */
final class HistoricalBiomeStrictJson {
    private HistoricalBiomeStrictJson(){}
    record NumberToken(String exact) {}
    private enum Nil { VALUE }
    static Map<String,Object> parseObject(byte[] bytes)throws Exception{
        var utf8=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        return new StrictJson(utf8).root();
    }
    @SuppressWarnings("unchecked")
    private static Map<String,Object> object(Object x){return (Map<String,Object>)x;}
    /** Preserve JSON number tokens and reject duplicate members without bringing a backend library into core. */
    private static final class StrictJson{
        final String in;int pos,items;
        StrictJson(String in){this.in=in;}
        Map<String,Object> root(){
            var x=value(0);ws();
            require(pos==in.length()&&x instanceof Map<?,?>,"not a strict complete JSON object");
            return object(x);
        }
        void ws(){while(pos<in.length()&&(in.charAt(pos)==' '||in.charAt(pos)=='\n'||in.charAt(pos)=='\r'||in.charAt(pos)=='\t'))pos++;}
        boolean at(char want){ws();if(pos<in.length()&&in.charAt(pos)==want){pos++;return true;}return false;}
        void take(char want){require(at(want),"bad native inline JSON punctuation");}
        Object value(int depth){
            ws();require(pos<in.length()&&depth<=36&&++items<=100_000,"incomplete or unbounded inline carrier");
            char here=in.charAt(pos);
            if(here=='{'){
                pos++;var result=new LinkedHashMap<String,Object>();
                if(!at('}')) {
                    do{
                        String key=string();
                        require(key.length()<=512&&!key.startsWith("modporter:"),"malformed key or untrusted publisher marker");
                        require(!result.containsKey(key),"duplicate inline carrier key");take(':');
                        result.put(key,value(depth+1));
                    }while(at(','));
                    take('}');
                }
                return result;
            }
            if(here=='['){
                pos++;var result=new ArrayList<Object>();
                if(!at(']')){do{result.add(value(depth+1));}while(at(','));take(']');}
                return result;
            }
            if(here=='"')return string();
            if(here=='t'){literal("true");return Boolean.TRUE;}
            if(here=='f'){literal("false");return Boolean.FALSE;}
            if(here=='n'){literal("null");return Nil.VALUE;}
            int start=pos;
            while(pos<in.length()&&"-+0123456789.eE".indexOf(in.charAt(pos))>=0)pos++;
            require(pos>start&&pos-start<=192,"bad inline number");
            var exact=in.substring(start,pos);
            require(exact.matches("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?"),"bad inline number");
            return new NumberToken(exact);
        }
        void literal(String token){require(in.startsWith(token,pos),"bad native inline JSON literal");pos+=token.length();}
        String string(){
            take('"');
            var s=new StringBuilder();
            while(pos<in.length()){
                char c=in.charAt(pos++);
                if(c=='"'){
                    for(int i=0;i<s.length();i++){
                        char code=s.charAt(i);
                        if(Character.isHighSurrogate(code)){
                            require(i+1<s.length()&&Character.isLowSurrogate(s.charAt(++i)),"unpaired JSON surrogate");
                        }else require(!Character.isLowSurrogate(code),"unpaired JSON surrogate");
                    }
                    return s.toString();
                }
                require(c>=32,"unescaped inline JSON control");
                if(c=='\\'){
                    require(pos<in.length(),"incomplete JSON escape");
                    c=in.charAt(pos++);
                    c=switch(c){
                        case '\\','/','"' -> c;
                        case 'b' -> '\b'; case 't' -> '\t'; case 'r' -> '\r'; case 'n' -> '\n'; case 'f' -> '\f';
                        case 'u' -> unicode();
                        default -> throw new IllegalArgumentException("invalid JSON escape");
                    };
                }
                s.append(c);
                require(s.length()<=4096,"unbounded inline carrier string");
            }
            throw new IllegalArgumentException("unclosed inline JSON string");
        }
        char unicode(){
            require(pos+4<=in.length(),"incomplete JSON unicode escape");
            int value=0;
            for(int i=0;i<4;i++){
                char next=in.charAt(pos++);
                int n=next>='0'&&next<='9'?next-'0':next>='A'&&next<='F'?next-'A'+10:next>='a'&&next<='f'?next-'a'+10:-1;
                require(n>=0,"invalid JSON unicode escape");value=(value<<4)|n;
            }
            return (char)value;
        }
    }
    private static void require(boolean checked,String why){if(!checked)throw new IllegalArgumentException(why);}
}

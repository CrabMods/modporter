// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612.snbt;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** The 1.21.1 compound grammar, shared by structure migration and generated recipe readers. */
public final class LegacySnbtGrammar<T, C extends T> {
    public interface Tags<T, C extends T> {
        T byteTag(byte value);
        T shortTag(short value);
        T intTag(int value);
        T longTag(long value);
        T floatTag(float value);
        T doubleTag(double value);
        T stringTag(String value);
        T list(List<T> values);
        C compound(Map<String, T> entries);
        T byteArray(List<T> values);
        T intArray(List<T> values);
        T longArray(List<T> values);
    }

    public static final class SyntaxError extends IllegalArgumentException {
        private final int cursor;
        private final String detail;

        private SyntaxError(String detail, int cursor) {
            super(detail + " at character " + cursor);
            this.cursor = cursor;
            this.detail = detail;
        }

        public int cursor() { return cursor; }
        public String detail() { return detail; }
    }

    private enum Kind {
        BYTE(1), SHORT(2), INT(3), LONG(4), FLOAT(5), DOUBLE(6), BYTE_ARRAY(7), STRING(8), LIST(9),
        COMPOUND(10), INT_ARRAY(11), LONG_ARRAY(12);

        private final int id;

        Kind(int id) { this.id = id; }
    }

    private record Element<T>(Kind kind, T value) {}

    private static final Pattern DOUBLE_NO_SUFFIX = pattern("[-+]?(?:[0-9]+[.]|[0-9]*[.][0-9]+)(?:e[-+]?[0-9]+)?");
    private static final Pattern DOUBLE = pattern("[-+]?(?:[0-9]+[.]?|[0-9]*[.][0-9]+)(?:e[-+]?[0-9]+)?d");
    private static final Pattern FLOAT = pattern("[-+]?(?:[0-9]+[.]?|[0-9]*[.][0-9]+)(?:e[-+]?[0-9]+)?f");
    private static final Pattern BYTE = pattern("[-+]?(?:0|[1-9][0-9]*)b");
    private static final Pattern LONG = pattern("[-+]?(?:0|[1-9][0-9]*)l");
    private static final Pattern SHORT = pattern("[-+]?(?:0|[1-9][0-9]*)s");
    private static final Pattern INT = pattern("[-+]?(?:0|[1-9][0-9]*)");

    private final String text;
    private final Tags<T, C> tags;
    private int cursor;

    private LegacySnbtGrammar(String text, Tags<T, C> tags) {
        this.text = text;
        this.tags = tags;
    }

    public static <T, C extends T> C parseCompound(String text, Tags<T, C> tags) {
        var parser = new LegacySnbtGrammar<>(text, tags);
        C compound = parser.readCompound();
        parser.skipWhitespace();
        if (parser.canRead()) throw parser.error("Trailing data");
        return compound;
    }

    private C readCompound() {
        expect('{');
        Map<String, T> entries = new LinkedHashMap<>();
        skipWhitespace();
        while (canRead() && peek() != '}') {
            int keyStart = cursor;
            String key = readString();
            if (key.isEmpty()) throw new SyntaxError("Expected key", keyStart);
            expect(':');
            entries.put(key, readValue().value());
            if (!takeSeparator()) break;
            if (!canRead()) throw error("Expected key");
        }
        expect('}');
        return tags.compound(entries);
    }

    private Element<T> readValue() {
        skipWhitespace();
        if (!canRead()) throw error("Expected value");
        return switch (peek()) {
            case '{' -> new Element<>(Kind.COMPOUND, readCompound());
            case '[' -> readCollection();
            default -> readScalar();
        };
    }

    private Element<T> readCollection() {
        boolean typed = text.length() - cursor >= 3 && !quoted(text.charAt(cursor + 1)) && text.charAt(cursor + 2) == ';';
        expect('[');
        if (!typed) return new Element<>(Kind.LIST, tags.list(readElements(null)));

        int typeStart = cursor;
        char type = text.charAt(cursor);
        cursor += 2;
        skipWhitespace();
        if (!canRead()) throw error("Expected value");
        return switch (type) {
            case 'B' -> new Element<>(Kind.BYTE_ARRAY, tags.byteArray(readElements(Kind.BYTE)));
            case 'I' -> new Element<>(Kind.INT_ARRAY, tags.intArray(readElements(Kind.INT)));
            case 'L' -> new Element<>(Kind.LONG_ARRAY, tags.longArray(readElements(Kind.LONG)));
            default -> throw new SyntaxError("Invalid array type '" + type + "'", typeStart);
        };
    }

    private List<T> readElements(Kind required) {
        var values = new ArrayList<T>();
        Kind elementKind = required;
        skipWhitespace();
        if (!canRead()) throw error("Expected value");
        while (peek() != ']') {
            int elementStart = cursor;
            Element<T> element = readValue();
            if (elementKind == null) elementKind = element.kind();
            if (element.kind() != elementKind) {
                String collection = required == null ? "list" : "array";
                throw new SyntaxError("Can't insert tag type " + element.kind().id + " into " + collection + " of " + elementKind.id,
                    elementStart);
            }
            values.add(element.value());
            if (!takeSeparator()) break;
            if (!canRead()) throw error("Expected value");
        }
        expect(']');
        return values;
    }

    private Element<T> readScalar() {
        if (quoted(peek())) return new Element<>(Kind.STRING, tags.stringTag(readString()));
        String value = readUnquoted();
        if (value.isEmpty()) throw error("Expected value");
        try {
            if (matches(FLOAT, value)) return new Element<>(Kind.FLOAT, tags.floatTag(Float.parseFloat(withoutSuffix(value))));
            if (matches(BYTE, value)) return new Element<>(Kind.BYTE, tags.byteTag(Byte.parseByte(withoutSuffix(value))));
            if (matches(LONG, value)) return new Element<>(Kind.LONG, tags.longTag(Long.parseLong(withoutSuffix(value))));
            if (matches(SHORT, value)) return new Element<>(Kind.SHORT, tags.shortTag(Short.parseShort(withoutSuffix(value))));
            if (matches(INT, value)) return new Element<>(Kind.INT, tags.intTag(Integer.parseInt(value)));
            if (matches(DOUBLE, value)) return new Element<>(Kind.DOUBLE, tags.doubleTag(Double.parseDouble(withoutSuffix(value))));
            if (matches(DOUBLE_NO_SUFFIX, value)) return new Element<>(Kind.DOUBLE, tags.doubleTag(Double.parseDouble(value)));
            if (value.equalsIgnoreCase("true")) return new Element<>(Kind.BYTE, tags.byteTag((byte) 1));
            if (value.equalsIgnoreCase("false")) return new Element<>(Kind.BYTE, tags.byteTag((byte) 0));
        } catch (NumberFormatException overflow) {
            // Legacy numeric overflow leaves the entire original token as a string.
        }
        return new Element<>(Kind.STRING, tags.stringTag(value));
    }

    private String readString() {
        if (!canRead()) return "";
        if (!quoted(peek())) return readUnquoted();
        char quote = text.charAt(cursor++);
        var result = new StringBuilder();
        while (canRead()) {
            char character = text.charAt(cursor++);
            if (character == quote) return result.toString();
            if (character == '\\') {
                if (!canRead()) break;
                character = text.charAt(cursor++);
                if (character != quote && character != '\\') {
                    cursor--;
                    throw error("Invalid escape sequence '" + character + "' in quoted string");
                }
            }
            result.append(character);
        }
        throw error("Unclosed quoted string");
    }

    private String readUnquoted() {
        int start = cursor;
        while (canRead() && unquoted(peek())) cursor++;
        return text.substring(start, cursor);
    }

    private boolean takeSeparator() {
        skipWhitespace();
        if (!canRead() || peek() != ',') return false;
        cursor++;
        skipWhitespace();
        return true;
    }

    private void expect(char character) {
        skipWhitespace();
        if (!canRead() || peek() != character) throw error("Expected '" + character + "'");
        cursor++;
    }

    private void skipWhitespace() {
        while (canRead() && Character.isWhitespace(peek())) cursor++;
    }

    private boolean canRead() { return cursor < text.length(); }
    private char peek() { return text.charAt(cursor); }
    private SyntaxError error(String message) { return new SyntaxError(message, cursor); }

    private static boolean quoted(char character) { return character == '"' || character == '\''; }

    private static boolean unquoted(char character) {
        return character >= '0' && character <= '9' || character >= 'A' && character <= 'Z' ||
            character >= 'a' && character <= 'z' || character == '_' || character == '-' || character == '.' || character == '+';
    }

    private static Pattern pattern(String regex) { return Pattern.compile(regex, Pattern.CASE_INSENSITIVE); }
    private static boolean matches(Pattern pattern, String value) { return pattern.matcher(value).matches(); }
    private static String withoutSuffix(String value) { return value.substring(0, value.length() - 1); }
}

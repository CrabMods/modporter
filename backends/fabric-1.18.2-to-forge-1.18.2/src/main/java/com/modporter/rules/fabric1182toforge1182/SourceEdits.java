package com.modporter.rules.fabric1182toforge1182;

import com.github.javaparser.JavaToken;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;

import static com.modporter.rules.fabric1182toforge1182.Entrypoints.line;
import static com.modporter.rules.fabric1182toforge1182.Entrypoints.require;

/** Splice only parser-owned tokens. Trivia outside a changed range stays byte-for-byte intact. */
final class SourceEdits {
    private record Span(int start, int end, String value) {}
    private final String source;
    private final IdentityHashMap<JavaToken, Integer> offsets = new IdentityHashMap<>();
    private final List<Span> spans = new ArrayList<>();
    final List<Entrypoints.Edit> report = new ArrayList<>();

    SourceEdits(CompilationUnit cu, String source) {
        this.source = source;
        int offset = 0;
        for (var token : cu.getTokenRange().orElseThrow()) {
            offsets.put(token, offset);
            require(source.startsWith(token.getText(), offset), cu, "scope", "Token text differs from source");
            offset += token.getText().length();
        }
        require(offset == source.length(), cu, "scope", "Incomplete token stream");
    }

    static List<String> comments(CompilationUnit cu) {
        var comments = new ArrayList<String>();
        for (var token : cu.getTokenRange().orElseThrow()) {
            String s = token.getText();
            if (s.startsWith("//") || s.startsWith("/*")) comments.add(s);
        }
        return comments;
    }

    static String raw(Node node) {
        return node.getTokenRange().orElseThrow().toString();
    }

    private int begin(Node node) {
        return offsets.get(node.getTokenRange().orElseThrow().getBegin());
    }

    private int end(Node node) {
        var last = node.getTokenRange().orElseThrow().getEnd();
        return offsets.get(last) + last.getText().length();
    }

    void rewrite(Node node, String rule, String value) {
        spans.add(new Span(begin(node), end(node), value));
        if (!value.isEmpty()) report.add(new Entrypoints.Edit(rule, line(node), raw(node), value));
    }

    void entrypoint(Node clazz, Node iface, String rule, String annotation, String bridge) {
        JavaToken keyword = null;
        for (var token : clazz.getTokenRange().orElseThrow()) {
            if (token.getText().equals("implements")) keyword = token;
        }
        require(keyword != null, clazz, rule, "Missing initializer declaration");
        spans.add(new Span(offsets.get(keyword), end(iface), ""));
        if (bridge.isEmpty()) {
            report.add(new Entrypoints.Edit(rule, line(clazz), raw(iface), "Retained ordinary initializer method"));
            return;
        }
        int start = begin(clazz);
        spans.add(new Span(start, start, annotation + "\n"));
        int close = end(clazz) - 1;
        require(source.charAt(close) == '}', clazz, rule, "Unverified class boundary");
        spans.add(new Span(close, close, "\n    " + bridge + "\n"));
        report.add(new Entrypoints.Edit(rule, line(clazz), raw(iface), annotation + "\n" + bridge));
    }

    String render() {
        spans.sort(Comparator.comparingInt(Span::start));
        var result = new StringBuilder();
        int offset = 0;
        for (var span : spans) {
            if (span.start < offset) throw new Entrypoints.Refusal("scope", 1, "Overlapping edits");
            result.append(source, offset, span.start).append(span.value);
            offset = span.end;
        }
        return result.append(source, offset, source.length()).toString();
    }
}

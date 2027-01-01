package com.specshield.ledgerline.domain.recon;

import java.util.ArrayList;
import java.util.List;

/**
 * The small RFC 4180 subset the synthetic files use: comma-separated fields, a field quoted only when it contains a
 * comma or a quote, a doubled quote inside quotes. Records never span lines.
 */
final class Csv {

    private Csv() {}

    static String field(String value) {
        if (value == null) {
            return "";
        }
        if (value.indexOf(',') < 0 && value.indexOf('"') < 0) {
            return value;
        }
        return '"' + value.replace("\"", "\"\"") + '"';
    }

    static String row(String... fields) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < fields.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(field(fields[i]));
        }
        return sb.append('\n').toString();
    }

    /** Splits one record. @throws IllegalArgumentException for an unterminated or misplaced quote */
    static List<String> split(String line) {
        List<String> fields = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        boolean wasQuoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    current.append('"');
                    i++;
                } else if (c == '"') {
                    quoted = false;
                } else {
                    current.append(c);
                }
            } else if (c == ',') {
                fields.add(current.toString());
                current.setLength(0);
                wasQuoted = false;
            } else if (c == '"' && current.isEmpty() && !wasQuoted) {
                quoted = true;
                wasQuoted = true;
            } else if (c == '"' || wasQuoted) {
                throw new IllegalArgumentException("misplaced quote at column " + (i + 1));
            } else {
                current.append(c);
            }
        }
        if (quoted) {
            throw new IllegalArgumentException("unterminated quote");
        }
        fields.add(current.toString());
        return fields;
    }

    /** Lines of a file without the line terminators; CRLF is accepted and one trailing empty line is ignored. */
    static List<String> lines(String content) {
        List<String> lines =
                new ArrayList<>(List.of(content.replace("\r\n", "\n").split("\n", -1)));
        if (!lines.isEmpty() && lines.getLast().isEmpty()) {
            lines.removeLast();
        }
        return lines;
    }

    static String emptyToNull(String value) {
        return value.isEmpty() ? null : value;
    }
}

package com.termux.view;

import com.termux.terminal.WcWidth;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds web addresses in the rows of the screen, including those that a program has broken into several lines by itself. */
public final class Links {
    private Links() {}
    private static final String CHARS = "[^\\s<>\"'`{}|\\\\^\\u2500-\\u259f]+";
    private static final Pattern LINK = Pattern.compile("https?://" + CHARS, Pattern.CASE_INSENSITIVE);
    /** Programs leave a margin of a few columns. */
    private static final int MARGIN = 4;

    /**
     * The address at the character {@code index} of the row {@code row}; empty if there is none.
     * When a line break had to be guessed, the address up to that break comes second: only the user can tell which one is right.
     * @param wrapped whether the terminal itself continued the row in the next one
     */
    public static List<String> at(String[] rows, boolean[] wrapped, int row, int index, int columns) {
        StringBuilder s = new StringBuilder(); int at = -1; List<Integer> guessed = new ArrayList<>();
        for (int r = 0; r < rows.length; r++) {
            int skip = 0;
            if (r > 0 && !wrapped[r - 1]) {
                if (continues(s.substring(s.lastIndexOf("\n") + 1), rows[r - 1], rows[r], columns)) {
                    s.setLength(trimmed(s)); guessed.add(s.length()); skip = indent(rows[r]);
                } else s.append('\n');
            }
            if (r == row) at = index < skip ? -1 : s.length() + index - skip;
            s.append(rows[r], skip, rows[r].length());
        }
        if (at < 0) return Collections.emptyList();
        Matcher m = LINK.matcher(s);
        while (m.find()) {
            int end = end(s, m.start(), m.end());
            if (at < m.start() || at >= end || end - m.start() <= 10) continue;
            List<String> found = new ArrayList<>(); found.add(s.substring(m.start(), end));
            for (int g : guessed) if (g > m.start() && g < end) { found.add(s.substring(m.start(), end(s, m.start(), g))); break; }
            return found;
        }
        return Collections.emptyList();
    }

    /** Punctuation after an address belongs to the sentence; a bracket does if it was opened before the address. */
    private static int end(CharSequence s, int start, int end) {
        while (end > start) {
            char c = s.charAt(end - 1); String u = s.subSequence(start, end).toString();
            if (".,;:!?".indexOf(c) >= 0 || (c == ')' && count(u, '(') < count(u, ')')) || (c == ']' && count(u, '[') < count(u, ']'))) end--; else break;
        }
        return end;
    }

    /**
     * Whether a program has broken an address at the end of {@code text}: the address reaches the end of the line, its next part would not fit there,
     * and that part looks like an address rather than like the next word of a sentence.
     */
    private static boolean continues(String text, String last, String next, int columns) {
        String line = text.substring(0, trimmed(text)); Matcher m = LINK.matcher(line); boolean open = false;
        while (m.find()) open = m.end() == line.length();
        if (!open) return false;
        int from = indent(next), to = from; while (to < next.length() && next.charAt(to) != ' ') to++;
        String part = next.substring(from, to); boolean alone = trimmed(next) == to;
        if (!part.matches(CHARS) || part.regionMatches(true, 0, "http", 0, 4) || !part.matches(".*[\\p{L}\\p{N}].*") || (!alone && part.matches("\\d+[.)]"))) return false;
        int width = width(last.substring(0, trimmed(last))); if (width + width(part) <= columns - MARGIN) return false;
        if (!alone && part.matches("\\p{L}+[.,;:!?)\\]]*")) return false;
        char c = line.charAt(line.length() - 1);
        return "/-?&=#%_+~".indexOf(c) >= 0 || (width >= columns - MARGIN && ".,;:!)]".indexOf(c) < 0);
    }

    private static int trimmed(CharSequence s) { int n = s.length(); while (n > 0 && s.charAt(n - 1) == ' ') n--; return n; }
    private static int indent(String s) { int n = 0; while (n < s.length() && s.charAt(n) == ' ') n++; return n; }
    private static int count(String s, char c) { int n = 0; for (int i = 0; i < s.length(); i++) if (s.charAt(i) == c) n++; return n; }
    private static int width(String s) { int n = 0; for (int i = 0; i < s.length(); i += Character.charCount(s.codePointAt(i))) n += Math.max(0, WcWidth.width(s.codePointAt(i))); return n; }
}

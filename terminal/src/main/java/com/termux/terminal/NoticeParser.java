package com.termux.terminal;

import java.nio.charset.StandardCharsets;

/**
 * Finds messages for the user in the output: OSC 9 (iTerm2) and OSC 777 (rxvt). The emulator ignores them.
 * Bytes may arrive split anywhere.
 */
public final class NoticeParser {
    public interface Listener { void onNotice(String text); }
    private static final int MAX = 1024;
    private final Listener listener;
    private final byte[] text = new byte[MAX];
    /** 0: ordinary output, 1: after ESC, 2: inside OSC, 3: ESC inside OSC. */
    private int state, length;

    public NoticeParser(Listener l) { listener = l; }

    public void feed(byte[] b, int n) {
        for (int i = 0; i < n; i++) {
            byte c = b[i];
            switch (state) {
                case 0: if (c == 27) state = 1; break;
                case 1: if (c == ']') { state = 2; length = 0; } else if (c != 27) state = 0; break;
                case 2:
                    if (c == 7) end(); else if (c == 27) state = 3; else if (c == 24 || c == 26) state = 0;
                    else if (length < MAX) text[length++] = c;
                    break;
                default: if (c == '\\') end(); else state = c == ']' ? 2 : 0; if (state == 2) length = 0;
            }
        }
    }

    private void end() {
        state = 0;
        String s = new String(text, 0, length, StandardCharsets.UTF_8);
        // "9;4;" is the progress of a task, sent many times a second
        String m = s.startsWith("9;") && !s.startsWith("9;4;") ? s.substring(2) : s.startsWith("777;notify;") ? s.substring(11).replaceFirst(";", ": ") : null;
        if (m == null) return;
        m = m.replaceAll("\\p{C}", " ").trim();
        if (!m.isEmpty()) listener.onNotice(m.length() > 200 ? m.substring(0, 200) : m);
    }
}

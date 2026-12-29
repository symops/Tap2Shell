package com.termux.view;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;

import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalRow;
import com.termux.terminal.WcWidth;

import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Wraps {@link TerminalView} and fixes scrolling without editing the Termux files:
 * <ul>
 * <li>a touch stops the fling;</li>
 * <li>the next fling is not lost while the previous one is still running;</li>
 * <li>new output does not reset the scroll position while the user reads the history or selects text in it;</li>
 * <li>the keyboard animation causes one screen resize instead of one per frame.</li>
 * </ul>
 */
@SuppressLint("ViewConstructor")
public final class TerminalHost extends FrameLayout {
    private static final long SETTLE_MS = 120;
    private static final long DESCRIBE_MS = 500;

    public final TerminalView terminal;
    private int appliedW, appliedH, wantedW, wantedH;
    private final AccessibilityManager accessibility;
    private boolean describeQueued, speakable;
    private final Runnable describe = this::describe;
    private final Runnable applySize = () -> { appliedW = wantedW; appliedH = wantedH; resized = true; seen = visible(); requestLayout(); };

    public TerminalHost(Context c) {
        super(c);
        accessibility = (AccessibilityManager) c.getSystemService(Context.ACCESSIBILITY_SERVICE);
        terminal = new TerminalView(c, null);
        terminal.setAccessibilityDelegate(new Mute());
        addView(terminal);
        terminal.setForeground(new Marks()); // drawn together with the terminal, so it does not lag behind when scrolling
    }

    /** Whether to expose the terminal text to accessibility services. */
    public void setSpeakable(boolean on) {
        if (speakable == on) return;
        speakable = on;
        if (on) describe(); else terminal.setContentDescription(null);
    }

    /** During text selection TerminalView writes the screen into the description itself, so block both the node and the events. */
    private final class Mute extends AccessibilityDelegate {
        @Override public void onInitializeAccessibilityNodeInfo(View v, AccessibilityNodeInfo i) {
            super.onInitializeAccessibilityNodeInfo(v, i);
            if (!speakable) { i.setContentDescription(null); i.setText(null); }
        }
        @Override public void sendAccessibilityEvent(View v, int type) { if (speakable) super.sendAccessibilityEvent(v, type); }
        @Override public void sendAccessibilityEventUnchecked(View v, AccessibilityEvent e) { if (speakable) super.sendAccessibilityEventUnchecked(v, e); }
    }

    private void describe() {
        describeQueued = false;
        TerminalEmulator em = terminal.mEmulator;
        if (em != null && speakable) terminal.setContentDescription(em.getScreen().getSelectedText(0, terminal.mTopRow, em.mColumns, terminal.mTopRow + em.mRows));
    }

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN && !terminal.mScroller.isFinished()) terminal.mScroller.abortAnimation();
        return super.dispatchTouchEvent(e);
    }

    /** Call instead of {@link TerminalView#onScreenUpdated()}. */
    public void onScreenUpdated() {
        TerminalEmulator em = terminal.mEmulator;
        if (em == null) return;
        if (!query.isEmpty()) { shift(em.getScrollCounter()); searchLater(); }
        int history = em.getScreen().getActiveTranscriptRows();
        // Output has pushed the selected text out of the history. TerminalView would also jump to the bottom: only drop the selection.
        if (terminal.isSelectingText() && !em.isAutoScrollDisabled() && em.getScrollCounter() - terminal.mTopRow > history) terminal.stopTextSelectionMode();
        if (terminal.isSelectingText() || em.isAutoScrollDisabled()) { terminal.onScreenUpdated(); return; }
        // At the bottom, follow the output; in the history, move with the text so that it stays in place.
        if (terminal.mTopRow != 0) terminal.setTopRow(Math.max(-history, Math.min(0, terminal.mTopRow - em.getScrollCounter())));
        em.clearScrollCounter();
        terminal.invalidate();
        // TerminalView would collect the screen text for services on every chunk of output and slow down scrolling.
        if (speakable && !describeQueued && accessibility != null && accessibility.isEnabled()) { describeQueued = true; postDelayed(describe, DESCRIBE_MS); }
    }

    // --- Links ---
    private static final Pattern LINK = Pattern.compile("https?://[^\\s<>\"'`{}|\\\\^\\u2500-\\u259f]+", Pattern.CASE_INSENSITIVE);

    /** The web address under the finger, or null. */
    public String linkAt(MotionEvent e) { int[] p = terminal.getColumnAndRow(e, true); return linkAt(p[0], p[1]); }

    String linkAt(int column, int row) {
        TerminalEmulator em = terminal.mEmulator;
        if (em == null || column < 0 || column >= em.mColumns || row < -em.getScreen().getActiveTranscriptRows() || row >= em.mRows) return null;
        int first = row, last = row;
        while (first > -em.getScreen().getActiveTranscriptRows() && row - first < 20 && goesOn(em, first - 1)) first--;
        while (last < em.mRows - 1 && last - row < 20 && goesOn(em, last)) last++;
        StringBuilder s = new StringBuilder(); int at = -1;
        for (int r = first; r <= last; r++) {
            TerminalRow line = em.getScreen().allocateFullLineIfNecessary(em.getScreen().externalToInternalRow(r));
            if (r == row) at = s.length() + line.findStartOfColumn(column);
            s.append(line.mText, 0, line.getSpaceUsed());
        }
        Matcher m = LINK.matcher(s);
        while (m.find()) {
            int end = m.end();
            // Punctuation after an address belongs to the sentence; a bracket does if it was opened before the address
            while (end > m.start()) {
                char c = s.charAt(end - 1); String u = s.substring(m.start(), end);
                if (".,;:!?".indexOf(c) >= 0 || (c == ')' && count(u, '(') < count(u, ')')) || (c == ']' && count(u, '[') < count(u, ']'))) end--; else break;
            }
            if (at >= m.start() && at < end && end - m.start() > 10) return s.substring(m.start(), end);
        }
        return null;
    }
    private static int count(String s, char c) { int n = 0; for (int i = 0; i < s.length(); i++) if (s.charAt(i) == c) n++; return n; }
    /** Whether the line continues in the next row. Full-screen programs such as tmux wrap lines themselves, so there a row filled to the edge counts. */
    private static boolean goesOn(TerminalEmulator em, int row) {
        if (em.getScreen().getLineWrap(row)) return true;
        if (!em.isAlternateBufferActive()) return false;
        TerminalRow r = em.getScreen().allocateFullLineIfNecessary(em.getScreen().externalToInternalRow(row));
        return r.getSpaceUsed() > 0 && r.findStartOfColumn(em.mColumns - 1) < r.getSpaceUsed() && r.mText[r.findStartOfColumn(em.mColumns - 1)] != ' ';
    }

    // --- Search in the screen and history ---
    private static final int MAX_FOUND = 10_000;
    private static final long RESEARCH_MS = 400;
    private String query = "";
    /** Four numbers per match: start row and column, end row and column (exclusive). */
    private int[] found = new int[64];
    private int count, current = -1;
    private boolean searchQueued;
    private Runnable onFound;
    private final Runnable research = () -> { searchQueued = false; search(); };

    public void setOnFound(Runnable r) { onFound = r; }
    public int getFoundCount() { return count; }
    /** Zero-based index of the selected match, or -1. */
    public int getFoundIndex() { return current; }

    /** Ignores case. Selects the match nearest to the bottom of the screen; an empty string removes the highlight. */
    public void find(String q) {
        query = q; count = 0; current = -1; search();
        if (current >= 0) reveal();
    }
    /** -1 goes up the history, 1 goes down; wraps around. */
    public void step(int d) { if (count > 0) { current = Math.floorMod(current + d, count); reveal(); if (onFound != null) onFound.run(); } }

    private boolean resized, seen;
    private boolean visible() { return current >= 0 && terminal.mEmulator != null && found[current * 4 + 2] >= terminal.mTopRow && found[current * 4] < terminal.mTopRow + terminal.mEmulator.mRows; }
    /** The keyboard or a rotation changes row numbers: find the selected match by its order and, if it was visible, bring it back. */
    private final Runnable afterResize = () -> {
        if (query.isEmpty()) return;
        int fromEnd = count - current, was = current; search();
        if (was >= 0 && count > 0) { current = Math.max(0, count - fromEnd); if (seen) reveal(); }
        if (onFound != null) onFound.run();
    };

    private void reveal() {
        TerminalEmulator em = terminal.mEmulator; int row = found[current * 4];
        terminal.mScroller.abortAnimation();
        if (row < terminal.mTopRow || found[current * 4 + 2] >= terminal.mTopRow + em.mRows)
            terminal.setTopRow(Math.max(-em.getScreen().getActiveTranscriptRows(), Math.min(0, row - em.mRows / 2)));
        terminal.invalidate();
    }
    /** Output has moved the rows up: move the highlight as well until the next search. */
    private void shift(int rows) { if (rows > 0) for (int i = 0; i < count; i++) { found[i * 4] -= rows; found[i * 4 + 2] -= rows; } }
    private void searchLater() { if (!query.isEmpty() && !searchQueued) { searchQueued = true; postDelayed(research, RESEARCH_MS); } }

    private void search() {
        TerminalEmulator em = terminal.mEmulator;
        int was = current >= 0 ? found[current * 4] : Integer.MIN_VALUE, wasCol = current >= 0 ? found[current * 4 + 1] : 0;
        count = 0; current = -1;
        if (em != null && !query.isEmpty()) {
            TerminalBuffer b = em.getScreen();
            StringBuilder line = new StringBuilder(); int[] rows = new int[256], from = new int[256], to = new int[256];
            for (int row = -b.getActiveTranscriptRows(); row < em.mRows && count < MAX_FOUND; row++) {
                TerminalRow r = b.allocateFullLineIfNecessary(b.externalToInternalRow(row));
                for (int i = 0, col = 0, n = r.getSpaceUsed(); i < n; ) {
                    int cp = Character.codePointAt(r.mText, i, n), w = Math.max(0, WcWidth.width(cp)), at = w == 0 ? Math.max(0, col - 1) : col;
                    for (int k = Character.charCount(cp); k > 0; k--, i++) {
                        int p = line.length();
                        if (p == rows.length) { rows = Arrays.copyOf(rows, p * 2); from = Arrays.copyOf(from, p * 2); to = Arrays.copyOf(to, p * 2); }
                        line.append(r.mText[i]); rows[p] = row; from[p] = at; to[p] = col + w;
                    }
                    col += w;
                }
                if (b.getLineWrap(row) && row < em.mRows - 1) continue; // a wrapped line is a single unit
                String s = line.toString(); line.setLength(0);
                for (int i = 0, q = query.length(); i + q <= s.length() && count < MAX_FOUND; ) {
                    if (!s.regionMatches(true, i, query, 0, q)) { i++; continue; }
                    if (found.length < count * 4 + 4) found = Arrays.copyOf(found, found.length * 2);
                    found[count * 4] = rows[i]; found[count * 4 + 1] = from[i]; found[count * 4 + 2] = rows[i + q - 1]; found[count * 4 + 3] = to[i + q - 1];
                    count++; i += q;
                }
            }
            // Keep the selected match, otherwise take the last one not below the screen.
            int bottom = terminal.mTopRow + em.mRows;
            for (int i = 0; i < count; i++) {
                int row = found[i * 4], col = found[i * 4 + 1];
                if (was == Integer.MIN_VALUE ? row < bottom || current < 0 : current < 0 || row < was || (row == was && col <= wasCol)) current = i; else break;
            }
        }
        terminal.invalidate();
        if (onFound != null) onFound.run();
    }

    private final class Marks extends Drawable {
        private final Paint paint = new Paint();
        @Override public void draw(Canvas c) {
            TerminalEmulator em = terminal.mEmulator;
            if (count == 0 || em == null) return;
            float w = terminal.mRenderer.mFontWidth; int h = terminal.mRenderer.mFontLineSpacing, y0 = terminal.mRenderer.mFontLineSpacingAndAscent;
            for (int i = 0; i < count; i++) {
                int r1 = found[i * 4], r2 = found[i * 4 + 2];
                if (r2 < terminal.mTopRow || r1 >= terminal.mTopRow + em.mRows) continue;
                paint.setColor(i == current ? 0xB0FF8800 : 0x70FFD000);
                for (int r = r1; r <= r2; r++) {
                    float top = y0 + (r - terminal.mTopRow) * h;
                    c.drawRect((r == r1 ? found[i * 4 + 1] : 0) * w, top, (r == r2 ? found[i * 4 + 3] : em.mColumns) * w, top + h, paint);
                }
            }
        }
        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(ColorFilter f) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    public void scrollToBottom() { if (terminal.mTopRow != 0) { terminal.mScroller.abortAnimation(); terminal.setTopRow(0); terminal.invalidate(); } }

    @Override protected void onMeasure(int w, int h) { setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(h)); }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        wantedW = r - l; wantedH = b - t;
        removeCallbacks(applySize);
        if (appliedW == 0 || appliedH == 0) { appliedW = wantedW; appliedH = wantedH; }
        else if (appliedW != wantedW || appliedH != wantedH) postDelayed(applySize, SETTLE_MS);
        terminal.measure(View.MeasureSpec.makeMeasureSpec(appliedW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(appliedH, View.MeasureSpec.EXACTLY));
        // Keep the bottom rows visible until the resize: the cursor is there.
        terminal.layout(0, wantedH - appliedH, appliedW, wantedH);
        if (resized) { resized = false; post(afterResize); }
    }
    @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(applySize); removeCallbacks(describe); describeQueued = false; removeCallbacks(research); searchQueued = false; removeCallbacks(afterResize); }
}

package com.termux.terminal;

import android.os.Handler;
import android.os.Looper;

import com.symo.tap2shell.transport.PtySize;
import com.symo.tap2shell.transport.TerminalTransport;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Замена одноимённого класса Termux: эмулятор связан не с локальным процессом, а с {@link TerminalTransport}.
 * Публичные методы совпадают с теми, что использует TerminalView. Эмулятор живёт только в главном потоке,
 * весь ввод-вывод — в фоновых.
 */
public final class TerminalSession extends TerminalOutput {

    /** Состояние соединения; вызывается в главном потоке. */
    public interface StateListener {
        void onConnected();
        void onClosed(int exitCode, String error);
    }

    private static final int QUEUE = 256 * 1024;
    /** За один проход разбираем не больше этого, чтобы поток вывода не блокировал касания. */
    private static final int CHUNK = 2 * 1024;
    /** Сколько подряд разбирать вывод в главном потоке: дольше — пропуск кадров при потоке вывода. */
    private static final long SLICE_NS = 8_000_000;

    public final String mHandle = UUID.randomUUID().toString();
    public String mSessionName;

    private final TerminalTransport transport;
    private final int transcriptRows;
    private final StateListener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> new Thread(r, "terminal-io"));
    private final ByteQueue incoming = new ByteQueue(QUEUE);
    private final byte[] chunk = new byte[CHUNK];
    private final byte[] utf8 = new byte[5];
    private final Runnable drain = this::drain;
    private final AtomicBoolean drainQueued = new AtomicBoolean();

    private TerminalSessionClient client;
    private TerminalEmulator emulator;
    private boolean running = true;
    private int exitStatus;

    public TerminalSession(TerminalTransport transport, int transcriptRows, TerminalSessionClient client, StateListener listener) {
        this.transport = transport;
        this.transcriptRows = transcriptRows;
        this.client = client;
        this.listener = listener;
    }

    public void updateTerminalSessionClient(TerminalSessionClient c) {
        client = c;
        if (emulator != null) emulator.updateTerminalSessionClient(c);
    }

    /** Первый вызов создаёт эмулятор и начинает соединение. */
    public void updateSize(int columns, int rows, int cellWidth, int cellHeight) {
        PtySize size = new PtySize(columns, rows, columns * cellWidth, rows * cellHeight);
        if (emulator == null) {
            emulator = new TerminalEmulator(this, columns, rows, cellWidth, cellHeight, transcriptRows, client);
            // Отдельный поток: пока соединение устанавливается, очередь io остаётся свободной для resize.
            new Thread(() -> connect(size), "terminal-connect").start();
        } else {
            emulator.resize(columns, rows, cellWidth, cellHeight);
            submit(() -> transport.resize(size));
        }
    }

    private void connect(PtySize size) {
        try {
            transport.start(size, new TerminalTransport.Sink() {
                @Override public void onData(byte[] data, int offset, int length) {
                    if (incoming.write(data, offset, length) && drainQueued.compareAndSet(false, true)) main.post(drain);
                }
                @Override public void onClosed(int exitCode, String error) { main.post(() -> finish(exitCode, error)); }
            });
            main.post(() -> { if (running) listener.onConnected(); });
        } catch (Exception e) {
            String m = e.getMessage() == null ? e.toString() : e.getMessage();
            main.post(() -> finish(1, m));
        }
    }

    private void drain() {
        drainQueued.set(false);
        long end = System.nanoTime() + SLICE_NS;
        int n, total = 0;
        do {
            n = incoming.read(chunk, false);
            if (n <= 0) break;
            emulator.append(chunk, n);
            total += n;
        } while (System.nanoTime() < end);
        if (total == 0) return;
        client.onTextChanged(this);
        if (n > 0 && drainQueued.compareAndSet(false, true)) main.post(drain);
    }

    private void finish(int exitCode, String error) {
        if (!running) return;
        int n;
        while ((n = incoming.read(chunk, false)) > 0) emulator.append(chunk, n);
        running = false;
        exitStatus = exitCode;
        incoming.close();
        io.shutdown();
        client.onTextChanged(this);
        client.onSessionFinished(this);
        listener.onClosed(exitCode, error);
    }

    private void submit(ThrowingRunnable r) {
        try {
            io.execute(() -> { try { r.run(); } catch (Exception ignored) { /* об обрыве сообщит поток чтения */ } });
        } catch (RejectedExecutionException ignored) { /* сессия закрыта */ }
    }
    private interface ThrowingRunnable { void run() throws Exception; }

    @Override public void write(byte[] data, int offset, int count) {
        if (!running) return;
        byte[] copy = new byte[count];
        System.arraycopy(data, offset, copy, 0, count);
        submit(() -> transport.write(copy, 0, copy.length));
    }

    public void writeCodePoint(boolean prependEscape, int codePoint) {
        if (codePoint > 0x10FFFF || (codePoint >= 0xD800 && codePoint <= 0xDFFF))
            throw new IllegalArgumentException("Invalid code point: " + codePoint);
        byte[] b = new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8);
        int p = 0;
        if (prependEscape) utf8[p++] = 27;
        for (byte x : b) utf8[p++] = x;
        write(utf8, 0, p);
    }

    /** Локальное сообщение на экране терминала (узлу не отправляется). */
    public void print(String text) {
        if (emulator == null) return;
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        emulator.append(b, b.length);
        client.onTextChanged(this);
    }

    public void finishIfRunning() {
        if (running) new Thread(transport::close, "terminal-close").start();
        // Закрытие до подключения не порождает onClosed у транспорта.
        main.postDelayed(() -> finish(0, null), 1000);
    }

    public TerminalEmulator getEmulator() { return emulator; }
    public String getTitle() { return emulator == null ? null : emulator.getTitle(); }
    public void reset() { if (emulator != null) { emulator.reset(); client.onTextChanged(this); } }
    public boolean isRunning() { return running; }
    public int getExitStatus() { return exitStatus; }

    @Override public void titleChanged(String oldTitle, String newTitle) { client.onTitleChanged(this); }
    @Override public void onCopyTextToClipboard(String text) { client.onCopyTextToClipboard(this, text); }
    @Override public void onPasteTextFromClipboard() { client.onPasteTextFromClipboard(this); }
    @Override public void onBell() { client.onBell(this); }
    @Override public void onColorsChanged() { client.onColorsChanged(this); }
}

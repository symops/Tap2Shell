package com.symo.tap2shell.transport.ssh

import com.symo.tap2shell.transport.Kept
import com.symo.tap2shell.transport.PtySize

/**
 * Runs the shell inside tmux on the server, so that it outlives the connection. Works with tmux 1.6 and later.
 * The commands are given to `sh -c` in single quotes, whatever the login shell is, so they must not contain single quotes.
 */
object Tmux {
    /** The first session, "name-2" for the second terminal of the same host, and so on. */
    fun name(n: Int) = if (n <= 1) "tap2shell" else "tap2shell-$n"
    private val SAFE = Regex("[A-Za-z0-9_-]{1,64}")
    /** A command started without a login shell may not see programs installed by the user. */
    private const val PATHS = "PATH=\"\$PATH:/usr/local/bin:/opt/homebrew/bin:/opt/bin:\$HOME/.local/bin:\$HOME/bin\"; export PATH; " +
        // tmux refuses to start without a UTF-8 locale
        "[ \"\$(locale charmap 2>/dev/null)\" = UTF-8 ] || { unset LC_ALL; LC_CTYPE=C.UTF-8; export LC_CTYPE; }; "
    // `-t name` also matches the beginning of a longer name, so look for the exact one
    private fun exists(name: String) = "tmux list-sessions -F \"#S\" 2>/dev/null | grep -qx \"$name\""

    /** Finds or creates the session. [first] is typed in a new one: tmux drops the keys that arrive before it is ready, so it gets the text in another way. */
    fun prepare(link: SshLink, name: String, size: PtySize, first: String?): Kept {
        require(SAFE.matches(name))
        val said = link.exec("sh -c '${PATHS}if ! command -v tmux >/dev/null 2>&1; then echo T2S-NONE; elif ${exists(name)}; then echo T2S-OLD; else tmux -u new-session -d -s \"$name\" -x ${size.cols} -y ${size.rows} && echo T2S-NEW; fi'", 15_000)
        if ("T2S-OLD" in said) return Kept.RESUMED
        if ("T2S-NEW" !in said) return Kept.NO_TMUX
        // Through stdin, so that other users of the server do not see it in the list of processes
        if (!first.isNullOrBlank()) link.exec("sh -c '${PATHS}tmux load-buffer - && tmux paste-buffer -d -t \"$name\"'", 15_000, input = (first.trimEnd('\n', '\r').replace("\r\n", "\n") + "\n").toByteArray())
        return Kept.CREATED
    }

    /**
     * Attaches to the session. After a drop the server may keep the previous connection for hours, and tmux would fit the
     * window to it: its terminal is remembered in the session and detached. Other clients, such as a computer, stay.
     */
    fun attach(name: String): String {
        require(SAFE.matches(name))
        val set = "tmux set-option -t \"$name\""
        return "sh -c '$PATHS" +
            "me=\$(tty); old=\$(tmux show-environment -t \"$name\" 2>/dev/null | sed -n \"s/^TAP2SHELL_TTY=//p\"); " +
            "if [ -n \"\$old\" ] && [ \"\$old\" != \"\$me\" ]; then tmux detach-client -t \"\$old\" 2>/dev/null; fi; tmux set-environment -t \"$name\" TAP2SHELL_TTY \"\$me\"; " +
            // The status line would take a row of a small screen. Hidden once per session, so that the user can turn it on again
            "tmux show-environment -t \"$name\" 2>/dev/null | grep -q \"^TAP2SHELL_BAR=\" || { $set status off >/dev/null 2>&1; tmux set-environment -t \"$name\" TAP2SHELL_BAR off; }; " +
            // tmux keeps the history itself: with the mouse on, a swipe scrolls it. Before 2.1 the option had another name
            "$set mouse on >/dev/null 2>&1 || $set mode-mouse on >/dev/null 2>&1; " +
            "exec tmux -u attach-session -t \"$name\"'"
    }
    /** Switching to the alternate screen: from now on tmux accepts keys. */
    internal val READY = "\u001b[?1049h".toByteArray()
}

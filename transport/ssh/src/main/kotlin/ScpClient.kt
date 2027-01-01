package com.symo.tap2shell.transport.ssh

import com.jcraft.jsch.ChannelExec
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Files over plain commands: `ls` and the like for directories, `scp` for the contents. Works on servers without the
 * SFTP program. If there is no `scp` either, `cat` stands in for it.
 */
class ScpClient internal constructor(private val link: SshLink, private val log: (String) -> Unit) : RemoteFiles {
    private class Result(val code: Int, val out: String, val err: String)
    @Volatile private var noScp = false

    private fun q(p: String) = "'" + p.replace("'", "'\\''") + "'"
    private fun channel(command: String) = (link.open().openChannel("exec") as ChannelExec).apply { setCommand(command) }

    /** Output is kept as Latin-1, one character per byte: names are decoded later. */
    private fun run(command: String, seconds: Int = 60): Result {
        val ch = channel(command); val out = ByteArrayOutputStream(); val err = ByteArrayOutputStream()
        try {
            ch.inputStream = null; ch.setOutputStream(out, true); ch.setErrStream(err, true); ch.connect(20_000)
            val end = System.nanoTime() + seconds * 1_000_000_000L
            while (!ch.isClosed) { if (System.nanoTime() > end) throw IOException("The server does not answer"); if (!link.isConnected) throw IOException("not connected"); Thread.sleep(10) }
        } finally { ch.disconnect() }
        return Result(ch.exitStatus, out.toString("ISO-8859-1"), err.toString("UTF-8").trim().take(300))
    }
    private fun must(command: String, seconds: Int = 60): Result = run(command, seconds).also { if (it.code != 0) throw IOException(it.err.ifEmpty { "exit code ${it.code}" }) }
    private fun utf8(s: String) = String(s.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
    /** Shell startup files may print something first, so the path is the last line. */
    private fun path(r: Result) = utf8(r.out).trimEnd('\n').substringAfterLast('\n').takeIf { it.startsWith("/") } ?: throw IOException("Unexpected answer: " + utf8(r.out).trim().take(200))

    @Synchronized override fun home(): String = path(must("pwd"))
    @Synchronized override fun resolve(path: String): String = path(must("cd ${q(path)} && pwd"))
    @Synchronized override fun exists(path: String): Boolean = q(path).let { run("test -e $it -o -L $it") }.let { when (it.code) { 0 -> true; 1 -> false; else -> throw IOException(it.err.ifEmpty { "exit code ${it.code}" }) } }
    @Synchronized override fun mkdir(path: String) { must("mkdir ${q(path)}") }
    @Synchronized override fun rename(from: String, to: String) { must("mv ${q(from)} ${q(to)}") }
    /** A directory in the home directory that only the user can read. */
    @Synchronized internal fun ownDir(name: String): String = path(must("cd; umask 077; mkdir -p ${q(name)}; cd ${q(name)} && pwd"))
    @Synchronized internal fun remove(path: String) { must("rm -f ${q(path)}") }
    /** rm does not follow symbolic links. */
    @Synchronized override fun delete(f: RemoteFile) { must(if (f.isDir && !f.isLink) "rm -rf ${q(f.path)}" else "rm -f ${q(f.path)}", 3600) }

    @Synchronized override fun list(dir: String): List<RemoteFile> {
        val at = q(dir.trimEnd('/') + "/")
        // GNU ls gives exact times and escapes unusual names; others get the plain form.
        var flags = GNU; var r = run("env LC_ALL=C ls -lan$flags $at"); var found = ListParser.parse(r.out, true)
        if (found.isEmpty()) { flags = ""; r = run("env LC_ALL=C.UTF-8 ls -lan $at"); found = ListParser.parse(r.out, false) }
        if (found.isEmpty() && (r.code != 0 || r.out.isNotBlank())) throw IOException(r.err.ifEmpty { "Unexpected answer: " + utf8(r.out).trim().take(200) })
        val dirs = if (found.any { it.isLink }) ListParser.parse(run("env LC_ALL=${if (flags == GNU) "C" else "C.UTF-8"} ls -lanL$flags $at").out, flags == GNU).filter { it.isDir }.map { it.name }.toSet() else emptySet()
        return found.filter { it.name != "." && it.name != ".." }.map { it.copy(path = join(dir, it.name), isDir = it.isDir || it.isLink && it.name in dirs) }
            .sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
    }

    /** One transfer: the streams of a running command, and what it reports at the end. */
    private inner class Pipe(command: String) : java.io.Closeable {
        private val ch = channel(command); private val err = ByteArrayOutputStream()
        val input: InputStream = ch.inputStream; val output: OutputStream = ch.outputStream
        init { ch.setErrStream(err, true); ch.connect(20_000) }
        fun end(): Int { val end = System.nanoTime() + 20_000_000_000L; while (!ch.isClosed && System.nanoTime() < end && link.isConnected) Thread.sleep(10); return ch.exitStatus }
        fun failure(): IOException { val c = end(); return if (c == 127 || c == 126) NoProgram() else IOException(err.toString("UTF-8").trim().take(300).ifEmpty { "The transfer was interrupted, exit code $c" }) }
        fun line() = ByteArrayOutputStream().also { b -> while (true) { val c = input.read(); if (c < 0 || c == '\n'.code || b.size() > 4096) break; b.write(c) } }.toString("UTF-8")
        /** Every step of scp is confirmed by a zero byte; 1 and 2 are followed by an error message. */
        fun confirmed() { when (val c = input.read()) { 0 -> {}; -1 -> throw failure(); 1, 2 -> throw IOException(line().removePrefix("scp: ")); else -> throw IOException(NOISE + "\n" + (c.toChar() + line()).take(200)) } }
        override fun close() = ch.disconnect()
    }
    private class NoProgram : IOException("no scp")
    private fun <T> scpOrCat(scp: () -> T, cat: () -> T): T {
        if (!noScp) try { return scp() } catch (e: NoProgram) { noScp = true; log("SCP: there is no scp program on the server, using cat") }
        return cat()
    }

    @Synchronized override fun download(path: String, out: OutputStream, progress: (Long) -> Boolean) = scpOrCat({
        Pipe("scp -f ${q(path)}").use { p ->
            p.output.write(0); p.output.flush()
            val c = p.input.read(); if (c == -1) throw p.failure()
            val head = p.line(); if (c == 1 || c == 2) throw IOException(head.removePrefix("scp: "))
            val size = head.split(' ').getOrNull(1)?.toLongOrNull().takeIf { c == 'C'.code } ?: throw IOException(NOISE + "\n" + (c.toChar() + head).take(200))
            p.output.write(0); p.output.flush()
            if (copy(p.input, out, size, progress) { p.failure() }) { p.confirmed(); p.output.write(0); p.output.flush(); p.end() }
        }
    }, {
        Pipe("cat ${q(path)}").use { p -> if (copy(p.input, out, -1, progress) { p.failure() } && p.end() != 0) throw p.failure() }
    })

    @Synchronized override fun upload(input: InputStream, path: String, size: Long, progress: (Long) -> Boolean) {
        // scp must be told the size in advance
        val cat = { Pipe("cat > ${q(path)}").use { p -> if (copy(input, p.output, -1, progress) { p.failure() }) { p.output.close(); if (p.end() != 0) throw p.failure() } } }
        if (size <= 0) cat() else scpOrCat({
            Pipe("scp -t ${q(path)}").use { p ->
                p.confirmed()
                p.output.write("C0644 $size ${path.substringAfterLast('/').replace('\n', '_')}\n".toByteArray()); p.output.flush(); p.confirmed()
                if (copy(input, p.output, size, progress) { IOException("The file became shorter during the transfer") }) { p.output.write(0); p.output.flush(); p.confirmed(); p.output.close(); p.end() }
            }
        }, cat)
    }

    @Synchronized override fun stat(path: String): RemoteFile? {
        if (!exists(path)) return null
        for (gnu in listOf(true, false)) ListParser.parse(run("env LC_ALL=${if (gnu) "C" else "C.UTF-8"} ls -lanL${if (gnu) GNU else ""} ${q(path)}").out, gnu).firstOrNull()?.let { return it.copy(name = path.substringAfterLast('/'), path = path) }
        throw IOException("No size of $path")
    }
    /** scp itself cannot start in the middle. */
    @Synchronized override fun resumeDownload(path: String, out: OutputStream, from: Long, progress: (Long) -> Boolean) {
        log("SCP: going on from byte $from"); Pipe("tail -c +${from + 1} ${q(path)}").use { p -> if (copy(p.input, out, -1, { progress(from + it) }) { p.failure() } && p.end() != 0) throw p.failure() }
    }
    @Synchronized override fun resumeUpload(input: InputStream, path: String, size: Long, progress: (Long) -> Boolean) {
        val from = resumeFrom(stat(path)?.size ?: 0, size); log("SCP: going on from byte $from")
        var left = from; while (left > 0) { val n = input.skip(left); if (n <= 0) throw IOException("The file became shorter during the transfer"); left -= n }
        // The file is opened without truncation, and dd moves to the offset. Not >>, because the previous command may still be writing there
        Pipe("sh -c " + q("{ dd if=/dev/null bs=1 seek=$from conv=notrunc 2>/dev/null && cat; } 1<>${q(path)}")).use { p ->
            if (!copy(input, p.output, -1, { progress(from + it) }) { p.failure() }) return
            p.output.close(); if (p.end() != 0) throw p.failure()
        }
        if (size >= 0 && stat(path)?.size != size) throw IOException("The file on the server has a wrong size")
    }

    /** Copies [size] bytes, or everything if it is negative. Returns false if cancelled. */
    private fun copy(from: InputStream, to: OutputStream, size: Long, progress: (Long) -> Boolean, short: () -> IOException): Boolean {
        val b = ByteArray(32 * 1024); var done = 0L
        while (size < 0 || done < size) {
            val n = from.read(b, 0, if (size < 0) b.size else minOf(b.size.toLong(), size - done).toInt())
            if (n < 0) { if (size < 0) break; throw short() }
            to.write(b, 0, n); done += n; if (!progress(done)) return false
        }
        to.flush(); return true
    }
    /** The connection belongs to the [link]. */
    override fun close() {}

    private companion object { const val GNU = "b --time-style=+%s"; const val NOISE = SshLink.SFTP_NOISE }
}

/** Reads the output of `ls -lan`; the input has one character per byte. */
internal object ListParser {
    private const val START = """^([bcdlps-][rwxsStTlL-]{9})\S?\s+\d+\s+(?:-?\d+|\S+)\s+(?:-?\d+|\S+)\s+(?:\d+,\s*)?(\d+)\s+"""
    private val gnu = Regex("$START(-?\\d+) (.*)$")
    private val plain = Regex("$START([A-Z][a-z]{2}\\s+\\d+\\s+(?:\\d\\d?:\\d\\d|\\d{4})|\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d(?::[\\d.]+)?(?: [+-]\\d{4})?) (.*)$")

    fun parse(out: String, escaped: Boolean): List<RemoteFile> = out.split('\n').mapNotNull { (if (escaped) gnu else plain).find(it.trimEnd('\r')) }.map { m ->
        val (mode, size, time, rest) = m.destructured; val link = mode[0] == 'l'
        val raw = if (link) rest.substringBefore(" -> ") else rest
        val name = String((if (escaped) unescape(raw) else raw).toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
        RemoteFile(name, name, mode[0] == 'd', link, size.toLongOrNull() ?: 0, if (escaped) time.toLong() * 1000 else date(time), mode)
    }
    private fun unescape(s: String) = Regex("""\\([0-7]{3}|.)""").replace(s) { m -> val x = m.groupValues[1]
        (if (x.length == 3) x.toInt(8).toChar() else when (x[0]) { 'n' -> '\n'; 't' -> '\t'; 'r' -> '\r'; 'a' -> '\u0007'; 'b' -> '\b'; 'f' -> '\u000C'; 'v' -> '\u000B'; else -> x[0] }).toString() }
    /** A date without a year belongs to the last twelve months. */
    private fun date(s: String): Long = runCatching {
        val t = s.trim().split(Regex("\\s+"))
        if (t[0][0].isDigit()) return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).parse(t[0] + " " + t[1].take(5))!!.time
        if (':' !in t[2]) return SimpleDateFormat("MMM d yyyy", Locale.US).parse(t.joinToString(" "))!!.time
        val now = Calendar.getInstance(); val c = Calendar.getInstance()
        c.time = SimpleDateFormat("yyyy MMM d HH:mm", Locale.US).parse("${now[Calendar.YEAR]} ${t.joinToString(" ")}")!!
        if (c.timeInMillis > now.timeInMillis + 2 * 86_400_000L) c.add(Calendar.YEAR, -1)
        return c.timeInMillis
    }.getOrDefault(0)
}

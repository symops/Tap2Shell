package com.symo.tap2shell.transport.ssh

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpATTRS
import com.jcraft.jsch.SftpProgressMonitor
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

data class RemoteFile(val name: String, val path: String, val isDir: Boolean, val isLink: Boolean, val size: Long, val mtime: Long, val mode: String)

/** Files of a server, over SFTP or SCP. */
interface RemoteFiles : Closeable {
    fun join(dir: String, name: String) = if (dir.endsWith("/")) dir + name else "$dir/$name"
    fun home(): String
    fun resolve(path: String): String
    fun list(dir: String): List<RemoteFile>
    fun exists(path: String): Boolean
    fun mkdir(path: String)
    fun rename(from: String, to: String)
    /** Directories are deleted recursively; symbolic links are not followed. */
    fun delete(f: RemoteFile)
    /** [progress] gets the number of bytes and returns false to cancel. */
    fun download(path: String, out: OutputStream, progress: (Long) -> Boolean)
    /** [size] is negative if unknown. */
    fun upload(input: InputStream, path: String, size: Long, progress: (Long) -> Boolean)
}

/** The protocol is not thread-safe, so all calls are serialized. */
class SftpClient internal constructor(private val ch: ChannelSftp) : RemoteFiles {
    // JSch expands the * and ? patterns in paths, so names are escaped.
    private fun q(p: String) = p.replace(Regex("""[\\*?]""")) { "\\" + it.value }

    @Synchronized override fun home(): String = ch.home
    @Synchronized override fun resolve(path: String): String = ch.realpath(path) // the only call that does not expand patterns
    @Synchronized override fun list(dir: String): List<RemoteFile> {
        val r = ArrayList<RemoteFile>()
        ch.ls(q(dir)) { e -> if (e.filename != "." && e.filename != "..") r += e.attrs.toFile(e.filename, join(dir, e.filename)); ChannelSftp.LsEntrySelector.CONTINUE }
        return r.map { f -> if (f.isLink) f.copy(isDir = runCatching { ch.stat(q(f.path)).isDir }.getOrDefault(false)) else f }
            .sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
    }
    private fun SftpATTRS.toFile(name: String, path: String) = RemoteFile(name, path, isDir, isLink, size, mTime * 1000L, permissionsString)

    @Synchronized override fun download(path: String, out: OutputStream, progress: (Long) -> Boolean) = ch.get(q(path), out, monitor(progress))
    @Synchronized override fun upload(input: InputStream, path: String, size: Long, progress: (Long) -> Boolean) = ch.put(input, q(path), monitor(progress), ChannelSftp.OVERWRITE)
    @Synchronized override fun mkdir(path: String) = ch.mkdir(path)
    @Synchronized override fun rename(from: String, to: String) = ch.rename(q(from), q(to))
    @Synchronized fun chmod(path: String, mode: Int) = ch.chmod(mode, q(path))
    @Synchronized override fun exists(path: String) = runCatching { ch.lstat(q(path)) }.isSuccess
    @Synchronized override fun delete(f: RemoteFile) {
        if (f.isDir && !f.isLink) { list(f.path).forEach { delete(it) }; ch.rmdir(q(f.path)) } else ch.rm(q(f.path))
    }

    private fun monitor(progress: (Long) -> Boolean) = object : SftpProgressMonitor {
        var total = 0L
        override fun init(op: Int, src: String?, dest: String?, max: Long) {}
        override fun count(n: Long): Boolean { total += n; return progress(total) }
        override fun end() {}
    }
    override fun close() = ch.disconnect()
}

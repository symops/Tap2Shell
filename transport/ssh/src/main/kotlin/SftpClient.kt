package com.symo.tap2shell.transport.ssh

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpATTRS
import com.jcraft.jsch.SftpProgressMonitor
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

data class RemoteFile(val name: String, val path: String, val isDir: Boolean, val isLink: Boolean, val size: Long, val mtime: Long, val mode: String)

/** Не потокобезопасен по протоколу, поэтому все вызовы сериализованы. */
class SftpClient internal constructor(private val ch: ChannelSftp) : Closeable {
    // В путях JSch раскрывает шаблоны * и ?, поэтому имена экранируются.
    private fun q(p: String) = p.replace(Regex("""[\\*?]""")) { "\\" + it.value }
    fun join(dir: String, name: String) = if (dir.endsWith("/")) dir + name else "$dir/$name"

    @Synchronized fun home(): String = ch.home
    @Synchronized fun resolve(path: String): String = ch.realpath(q(path))
    @Synchronized fun list(dir: String): List<RemoteFile> {
        val r = ArrayList<RemoteFile>()
        ch.ls(q(dir)) { e -> if (e.filename != "." && e.filename != "..") r += e.attrs.toFile(e.filename, join(dir, e.filename)); ChannelSftp.LsEntrySelector.CONTINUE }
        return r.map { f -> if (f.isLink) f.copy(isDir = runCatching { ch.stat(q(f.path)).isDir }.getOrDefault(false)) else f }
            .sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
    }
    private fun SftpATTRS.toFile(name: String, path: String) = RemoteFile(name, path, isDir, isLink, size, mTime * 1000L, permissionsString)

    @Synchronized fun download(path: String, out: OutputStream, progress: (Long) -> Boolean) = ch.get(q(path), out, monitor(progress))
    @Synchronized fun upload(input: InputStream, path: String, progress: (Long) -> Boolean) = ch.put(input, q(path), monitor(progress), ChannelSftp.OVERWRITE)
    @Synchronized fun mkdir(path: String) = ch.mkdir(path)
    @Synchronized fun rename(from: String, to: String) = ch.rename(q(from), q(to))
    @Synchronized fun chmod(path: String, mode: Int) = ch.chmod(mode, q(path))
    @Synchronized fun exists(path: String) = runCatching { ch.lstat(q(path)) }.isSuccess
    /** Каталог удаляется рекурсивно; по символическим ссылкам не переходим. */
    @Synchronized fun delete(f: RemoteFile) {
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

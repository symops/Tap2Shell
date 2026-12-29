package com.symo.tap2shell.transport.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.symo.tap2shell.transport.*
import rikka.shizuku.Shizuku
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** The Android shell with the permissions of adb (or root, if Shizuku runs as root). */
class ShizukuShell(context: Context, private val term: String, private val log: (String) -> Unit) : TerminalTransport {
    private val context = context.applicationContext; private val id = ids.incrementAndGet()
    private val lock = Any()
    private var shell: IShell? = null
    private var input: ParcelFileDescriptor.AutoCloseOutputStream? = null
    @Volatile private var closed = false
    private val aborted = CompletableFuture<Unit>()

    override fun start(size: PtySize, sink: TerminalTransport.Sink) {
        connected(); allowed()
        val s = Link.take(context)
        val streams = try { if (closed) throw IOException("closed"); s.start(id, term, size.cols, size.rows, size.widthPx, size.heightPx) } catch (e: Exception) { Link.release(context); throw e as? IOException ?: IOException(e.message ?: e.toString(), e) }
        synchronized(lock) { shell = s; input = ParcelFileDescriptor.AutoCloseOutputStream(streams[1]) }
        if (closed) close()
        Thread({
            val b = ByteArray(16384)
            try { ParcelFileDescriptor.AutoCloseInputStream(streams[0]).use { i -> while (true) { val n = i.read(b); if (n < 0) break; sink.onData(b, 0, n) } } } catch (_: IOException) {}
            // The pipe also ends when Shizuku is stopped, and then nobody knows the exit code
            val code = runCatching { s.waitFor(id) }.getOrNull()
            synchronized(lock) { runCatching { input?.close() }; input = null; shell = null }
            Link.release(context); sink.onClosed(code ?: -1, if (code == null) STOPPED else null)
        }, "shizuku-$id").start()
    }
    override fun write(data: ByteArray, offset: Int, length: Int) { val o = synchronized(lock) { input } ?: return; try { o.write(data, offset, length) } catch (_: IOException) { /* the reader reports the end */ } }
    override fun resize(size: PtySize) { val s = synchronized(lock) { shell }; runCatching { s?.resize(id, size.cols, size.rows, size.widthPx, size.heightPx) } }
    /** adb can read this directory of the app, but not the inner ones. */
    override val attachments get() = context.getExternalFilesDir("attachments")?.let(Attachments::into)
    override fun close() { closed = true; aborted.completeExceptionally(IOException("closed")); val s = synchronized(lock) { shell }; if (s != null) Thread { runCatching { s.kill(id) } }.start() }

    /** Shizuku sends its binder soon after the start of the app, so right after a cold start it may still be on the way. */
    private fun connected() {
        val here = CountDownLatch(1); val l = Shizuku.OnBinderReceivedListener { here.countDown() }
        Shizuku.addBinderReceivedListenerSticky(l)
        try { if (!Shizuku.pingBinder() && !here.await(3, TimeUnit.SECONDS)) throw PermanentError(NOT_RUNNING) } finally { Shizuku.removeBinderReceivedListener(l) }
        if (Shizuku.isPreV11()) throw PermanentError(TOO_OLD)
        log("Shizuku ${Shizuku.getVersion()}, uid ${Shizuku.getUid()}")
    }
    private fun allowed() {
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) return
        log("asking Shizuku for permission"); val answer = CompletableFuture<Unit>()
        val l = Shizuku.OnRequestPermissionResultListener { code, r -> if (code == id) { if (r == PackageManager.PERMISSION_GRANTED) answer.complete(Unit) else answer.completeExceptionally(PermanentError(DENIED)) } }
        val dead = Shizuku.OnBinderDeadListener { answer.completeExceptionally(PermanentError(STOPPED)) }
        Shizuku.addRequestPermissionResultListener(l); Shizuku.addBinderDeadListener(dead)
        try { Shizuku.requestPermission(id); CompletableFuture.anyOf(answer, aborted).get() } catch (e: ExecutionException) { throw e.cause ?: e } finally { Shizuku.removeRequestPermissionResultListener(l); Shizuku.removeBinderDeadListener(dead) }
    }

    /** One privileged process for all shells; it ends with the last of them. */
    private object Link : ServiceConnection {
        private var users = 0
        private var service = CompletableFuture<IShell>()
        private fun args(c: Context) = Shizuku.UserServiceArgs(ComponentName(c.packageName, ShellService::class.java.name)).daemon(false).processNameSuffix("shell").tag("shell")
            .version(c.packageManager.getPackageInfo(c.packageName, 0).let { (it.lastUpdateTime / 1000).toInt() }) // an updated app must not talk to the old code

        fun take(c: Context): IShell {
            val f = synchronized(this) {
                if (service.isDone && runCatching { service.get().asBinder().pingBinder() }.getOrDefault(false)) { users++; return service.get() }
                if (service.isDone) service = CompletableFuture()
                users++; service
            }
            // Android may restart the Shizuku app without a link to its own server, and then it cannot pass the service on until the user opens it
            try { Shizuku.bindUserService(args(c), this); return f.get(20, TimeUnit.SECONDS) }
            catch (e: Exception) { release(c); throw if (e is TimeoutException) IOException(NO_ANSWER) else IOException(e.message ?: e.toString(), e) }
        }
        fun release(c: Context) { synchronized(this) { if (--users > 0) return; service = CompletableFuture() }; runCatching { Shizuku.unbindUserService(args(c), this, true) } }
        override fun onServiceConnected(name: ComponentName?, b: IBinder?) { if (b != null && b.pingBinder()) synchronized(this) { service.complete(IShell.Stub.asInterface(b)) } }
        override fun onServiceDisconnected(name: ComponentName?) {}
    }

    companion object {
        const val NOT_RUNNING = "Shizuku is not running"
        const val TOO_OLD = "This version of Shizuku is too old"
        const val DENIED = "Shizuku did not allow access"
        const val STOPPED = "Shizuku was stopped"
        const val NO_ANSWER = "Shizuku does not answer"
        private val ids = AtomicInteger(1000)
    }
}

package com.symo.tap2shell

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.*
import android.nfc.NfcAdapter
import android.nfc.tech.IsoDep
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.symo.tap2shell.transport.fido.FidoDevice
import com.symo.tap2shell.transport.fido.HidDevice
import com.symo.tap2shell.transport.fido.NfcDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.TimeoutException

/** FIDO2 keys such as YubiKey: finds one in USB or near the NFC antenna when a login asks for it. */
object SecurityKeys {
    fun supported(c: Context) = c.packageManager.run { hasSystemFeature(PackageManager.FEATURE_NFC) || hasSystemFeature(PackageManager.FEATURE_USB_HOST) }

    @Composable fun Dialog(a: MainActivity, p: Prompt.SecurityKey?) {
        val touching by app.prompts.touching.collectAsStateWithLifecycle(); if (p == null && touching == null) return
        // The tag is lost when the reader is turned off, so it stays on until the key has done its work
        LaunchedEffect(p) { if (p == null) return@LaunchedEffect; reader(a, true); withContext(Dispatchers.IO) { val asked = HashSet<String>(); while (!p.answer.isDone) { runCatching { usb(a, asked) }.getOrNull()?.let(::give); delay(500) } } }
        DisposableEffect(Unit) { onDispose { reader(a, false) } }
        AlertDialog({}, confirmButton = {}, dismissButton = { TextButton({ p?.cancel(); touching?.let { Thread(it::close).start() } }) { Text(stringResource(R.string.cancel)) } },
            title = { ScreenGuard.ForThisWindow(); Text(stringResource(R.string.security_key)) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { p?.error?.let { Text(localized(it), color = MaterialTheme.colorScheme.error) }; Text(stringResource(if (p != null) R.string.sk_connect else R.string.sk_touch)) } })
    }
    private fun give(d: FidoDevice) { val p = app.prompts.queue.value.firstOrNull() as? Prompt.SecurityKey; if (p == null) return d.close(); val t = app.prompts.Touched(d); if (!p.answer.complete(t)) t.close() }

    private fun reader(a: MainActivity, on: Boolean) {
        val nfc = NfcAdapter.getDefaultAdapter(a) ?: return
        runCatching { nfc.disableReaderMode(a); if (on) nfc.enableReaderMode(a, { tag -> runCatching { give(Tag(IsoDep.get(tag) ?: return@enableReaderMode).let(::NfcDevice)) } }, NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK, null) }
    }
    private class Tag(private val t: IsoDep) : NfcDevice.Card {
        init { t.connect(); t.timeout = 30_000 }
        override fun transceive(command: ByteArray): ByteArray = t.transceive(command)
        override fun close() { runCatching { t.close() } }
    }

    private const val HID = 3
    private fun pair(i: UsbInterface): Pair<UsbEndpoint, UsbEndpoint>? {
        // A keyboard is HID too, but has a protocol number
        if (i.interfaceClass != HID || i.interfaceProtocol != 0) return null; val e = (0 until i.endpointCount).map(i::getEndpoint).filter { it.type == UsbConstants.USB_ENDPOINT_XFER_INT }
        return (e.find { it.direction == UsbConstants.USB_DIR_IN } ?: return null) to (e.find { it.direction == UsbConstants.USB_DIR_OUT } ?: return null)
    }
    private fun usb(a: Context, asked: MutableSet<String>): FidoDevice? {
        val m = a.getSystemService<UsbManager>() ?: return null
        for (d in m.deviceList.values) for (n in 0 until d.interfaceCount) {
            val i = d.getInterface(n); val (from, to) = pair(i) ?: continue
            if (!m.hasPermission(d)) { if (asked.add(d.deviceName)) m.requestPermission(d, PendingIntent.getBroadcast(a, 2, Intent("com.symo.tap2shell.USB").setPackage(a.packageName), PendingIntent.FLAG_IMMUTABLE)); continue }
            val c = m.openDevice(d) ?: continue
            val report = ByteArray(256); val size = if (c.claimInterface(i, true)) c.controlTransfer(0x81, 6, 0x2200, i.id, report, report.size, 1000) else -1
            if (size < 3 || !(report[0] == 6.toByte() && report[1] == 0xD0.toByte() && report[2] == 0xF1.toByte())) { c.close(); continue } // the FIDO usage page
            return HidDevice(UsbPort(c, i, from, to))
        }
        return null
    }
    private class UsbPort(private val c: UsbDeviceConnection, private val i: UsbInterface, private val from: UsbEndpoint, private val to: UsbEndpoint) : HidDevice.Port {
        private val buf = ByteBuffer.allocate(HidDevice.SIZE); private var waiting: UsbRequest? = null
        override fun write(packet: ByteArray) { if (c.bulkTransfer(to, packet, packet.size, 3000) != packet.size) throw IOException("security key: USB") }
        /** A request stays queued after a timeout, so no packet is lost between calls. */
        override fun read(timeoutMs: Int): ByteArray? {
            val r = waiting ?: UsbRequest().also { buf.clear(); if (!it.initialize(c, from) || !it.queue(buf)) throw IOException("security key: USB"); waiting = it }
            try { if (c.requestWait(timeoutMs.toLong()) == null) throw IOException("security key: USB") } catch (e: TimeoutException) { return null }
            waiting = null; r.close(); buf.flip(); return ByteArray(buf.remaining()).also(buf::get)
        }
        override fun close() { waiting?.cancel(); c.releaseInterface(i); c.close() }
    }
}

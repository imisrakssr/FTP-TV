package com.israk.ftptv.ui

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.BufferedInputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

/**
 * A tiny web page served from the TV, so a playlist link can be pasted on a phone instead of typed with the remote.
 * The phone scans the QR code, opens http://<tv-ip>:<port>/, pastes the link and taps Add.
 */
class PasteServer(private val onSubmit: (name: String, url: String) -> Unit) {
    private var socket: ServerSocket? = null
    @Volatile private var running = false

    /** Starts listening; returns the address to open on the phone, or null when the TV has no local IP. */
    fun start(): String? {
        val ip = localIp() ?: return null
        val s = runCatching { ServerSocket(8765) }.getOrElse { ServerSocket(0) }
        socket = s
        running = true
        Thread({
            while (running) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                Thread({ runCatching { handle(c) }; runCatching { c.close() } }, "paste-client").start()
            }
        }, "paste-server").apply { isDaemon = true }.start()
        return "http://$ip:${s.localPort}/"
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        socket = null
    }

    private fun handle(c: Socket) {
        c.soTimeout = 15_000
        val input = BufferedInputStream(c.getInputStream())
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n") && head.length < 16_384) {
            val b = input.read(); if (b < 0) break
            head.append(b.toChar())
        }
        val lines = head.lines()
        val requestLine = lines.firstOrNull().orEmpty()
        val length = lines.firstOrNull { it.startsWith("Content-Length:", true) }?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
        val body = if (length in 1..65_536) String(ByteArray(length).also { var off = 0; while (off < length) { val n = input.read(it, off, length - off); if (n < 0) break; off += n } }) else ""
        val page = if (requestLine.startsWith("POST")) {
            val form = body.split('&').associate { kv -> kv.substringBefore('=') to URLDecoder.decode(kv.substringAfter('=', ""), "UTF-8") }
            val url = form["url"].orEmpty().trim()
            if (url.startsWith("http://") || url.startsWith("https://")) {
                onSubmit(form["name"].orEmpty().trim(), url)
                html("✅ Added to FTP TV", "<p>Look at the TV — the new server is loading.</p><p><a href='/'>Add another</a></p>")
            } else html("Link not valid", "<p>It must start with http:// or https://</p><p><a href='/'>Try again</a></p>")
        } else {
            html("Add a playlist to FTP TV", """
                <form method='post'>
                <label>Playlist link (M3U / M3U8)</label>
                <input name='url' type='url' placeholder='http://server/playlist.m3u' required autofocus>
                <label>Name (optional)</label>
                <input name='name' placeholder='My server'>
                <button type='submit'>Add to TV</button>
                </form>""".trimIndent())
        }
        val bytes = page.toByteArray()
        val out = c.getOutputStream()
        out.write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(bytes)
        out.flush()
    }

    private fun html(title: String, inner: String) = """<!doctype html><html><head><meta charset='utf-8'>
        <meta name='viewport' content='width=device-width,initial-scale=1'><title>FTP TV</title>
        <style>body{font-family:sans-serif;background:#0b0b10;color:#f2f2f5;margin:0;padding:24px}h1{font-size:22px}
        label{display:block;margin:18px 0 6px;color:#9a9aa8}input{width:100%;box-sizing:border-box;padding:14px;font-size:16px;border-radius:10px;border:1px solid #333;background:#1a1a22;color:#fff}
        button{margin-top:22px;width:100%;padding:15px;font-size:17px;border:0;border-radius:12px;background:#e50914;color:#fff}a{color:#e50914}</style>
        </head><body><h1>$title</h1>$inner</body></html>"""

    companion object {
        fun localIp(): String? = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { it.isSiteLocalAddress }?.hostAddress
        }.getOrNull()

        fun qr(text: String, size: Int): Bitmap {
            val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
            val px = IntArray(size * size) { i -> if (m[i % size, i / size]) Color.BLACK else Color.WHITE }
            return Bitmap.createBitmap(px, size, size, Bitmap.Config.RGB_565)
        }
    }
}

package io.github.dhiegosilva.namitube.ui

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPInputStream

/**
 * The large preset pack the app does not contain: the community MilkDrop presets collected by jberg/butterchurn-presets, by many
 * authors who mostly stated no licence, so they are not part of NamiTube or its APK. Downloaded only when asked for in the
 * visualizer settings, from that repository at a pinned commit, checked against the SHA-256 of the unpacked tar (the content; the
 * compression GitHub uses is not promised to stay the same) and written into the app's files.
 */
object MilkPack {
    private const val COMMIT = "c10e2616762f262de898e5d4c1f162a3e01340c1"
    private const val SHA256 = "89866f206fe04f36f2384b5ef1ada0fc733447fc95ed2275153f41892ea04e0c"
    const val URL = "https://codeload.github.com/jberg/butterchurn-presets/tar.gz/$COMMIT"

    /** butterchurn's image names -> the file names MilkDrop's presets ask for (sampler_<name>). */
    private val TEXTURE_NAMES = mapOf("cloudsImage" to "clouds2")
    private val IMAGE = Regex("""(\w+):\s*\{\s*data:\s*"data:image/(\w+);base64,([^"]+)"""")

    private fun dir(c: Context) = File(c.filesDir, "milkdrop")
    fun installed(c: Context) = File(dir(c), "presets").isDirectory
    fun names(c: Context): List<String> = File(dir(c), "presets").list()?.map { it.removeSuffix(".milk") } ?: emptyList()
    fun preset(c: Context, name: String): String? = File(dir(c), "presets/$name.milk").takeIf { it.isFile }?.readText()

    /** Where projectM looks for the textures presets use (empty until the pack is there). */
    fun textures(c: Context) = File(dir(c), "textures").apply { mkdirs() }.path

    fun remove(c: Context) { dir(c).deleteRecursively() }

    /** Downloads and unpacks the pack; blocking. Nothing changes if any step fails. */
    fun install(c: Context, client: OkHttpClient) {
        val packed = client.newCall(Request.Builder().url(URL).build()).execute().use {
            check(it.isSuccessful) { "HTTP ${it.code}" }
            it.body!!.bytes()
        }
        val wanted = c.assets.open("milkdrop/download.txt").bufferedReader().readLines()
            .map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        val tmp = File(c.filesDir, "milkdrop.tmp").apply { deleteRecursively() }
        try {
            unpack(tar(packed), wanted, tmp)
            remove(c)
            check(tmp.renameTo(dir(c))) { "rename failed" }
        } finally {
            tmp.deleteRecursively()
        }
    }

    /** The tar inside the download, if it is the one expected. */
    fun tar(packed: ByteArray): ByteArray = GZIPInputStream(packed.inputStream()).use { it.readBytes() }.also { tar ->
        val sum = MessageDigest.getInstance("SHA-256").digest(tar).joinToString("") { "%02x".format(it) }
        check(sum == SHA256) { "checksum mismatch" }
    }

    /** Writes the [wanted] presets, the textures and the licence of the butterchurn-presets [tar] into [into]. */
    fun unpack(tar: ByteArray, wanted: Collection<String>, into: File) {
        val presets = File(into, "presets").apply { mkdirs() }
        val textures = File(into, "textures").apply { mkdirs() }
        val milk = HashMap<String, ByteArray>()
        entries(tar) { path, data ->
            val p = path.substringAfter('/')   // without the archive's top folder
            when {
                // file names may end in spaces before ".milk"; one name already ends in ".milk"
                p.startsWith("presets/milkdrop/") && p.endsWith(".milk") -> milk[p.removePrefix("presets/milkdrop/").removeSuffix(".milk").trim()] = data()
                p == "LICENSE" -> File(into, "LICENSE").writeBytes(data())
                p == "imageData.js" -> for (m in IMAGE.findAll(data().decodeToString())) {
                    val (name, kind, b64) = m.destructured
                    File(textures, "${TEXTURE_NAMES[name] ?: name}.${if (kind == "jpeg") "jpg" else kind}").writeBytes(Base64.getDecoder().decode(b64))
                }
            }
        }
        // only names from the app's own list become file names, whatever the archive holds
        for (n in wanted) (milk[n] ?: milk[n.removeSuffix(".milk")])?.let { File(presets, "$n.milk").writeBytes(it) }
    }

    /** The files of a tar: their paths, long ones from the pax record in front of them (as git writes its archives). */
    private fun entries(tar: ByteArray, file: (path: String, data: () -> ByteArray) -> Unit) {
        fun text(from: Int, length: Int): String {
            var end = from
            while (end < from + length && tar[end] != 0.toByte()) end++
            return String(tar, from, end - from, Charsets.UTF_8)
        }
        var at = 0
        var longPath: String? = null
        while (at + 512 <= tar.size && tar[at] != 0.toByte()) {
            val size = text(at + 124, 12).trim().toInt(8)
            val type = tar[at + 156].toInt().toChar()
            val start = at + 512
            when (type) {
                'x' -> longPath = paxPath(tar.copyOfRange(start, start + size))
                '0', '\u0000' -> {
                    val prefix = text(at + 345, 155)
                    val name = longPath ?: (if (prefix.isEmpty()) "" else "$prefix/") + text(at, 100)
                    file(name) { tar.copyOfRange(start, start + size) }
                    longPath = null
                }
                else -> longPath = null
            }
            at = start + (size + 511) / 512 * 512
        }
    }

    /** "path" from a pax record: lines of "<length> key=value\n", the length counting the whole line in bytes. */
    private fun paxPath(data: ByteArray): String? {
        var at = 0
        while (at < data.size) {
            var space = at
            while (data[space] != ' '.code.toByte()) space++
            val length = String(data, at, space - at).toInt()
            val line = String(data, space + 1, at + length - space - 2, Charsets.UTF_8)
            if (line.startsWith("path=")) return line.removePrefix("path=")
            at += length
        }
        return null
    }
}

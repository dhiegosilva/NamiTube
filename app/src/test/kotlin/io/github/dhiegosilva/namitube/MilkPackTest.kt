package io.github.dhiegosilva.namitube

import io.github.dhiegosilva.namitube.ui.MilkPack
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.nio.file.Files

class MilkPackTest {
    /** One file of a tar, as git archive writes them. */
    private fun ByteArrayOutputStream.entry(name: String, type: Char, data: ByteArray) {
        val head = ByteArray(512)
        name.toByteArray().copyInto(head, 0)
        "%011o".format(data.size).toByteArray().copyInto(head, 124)
        head[156] = type.code.toByte()
        write(head)
        write(data)
        write(ByteArray((512 - data.size % 512) % 512))
    }

    private fun pax(path: String): ByteArray {
        val rest = " path=$path\n".toByteArray()
        var length = rest.size
        while (length != rest.size + length.toString().length) length = rest.size + length.toString().length
        return length.toString().toByteArray() + rest
    }

    private fun temp() = Files.createTempDirectory("milk").toFile().apply { deleteOnExit() }

    @Test
    fun unpacksListedPresetsTexturesAndLicence() {
        val long = "a - preset with a name long enough that it does not fit the hundred bytes of the old tar header at all"
        val tar = ByteArrayOutputStream().apply {
            entry("pax_global_header", 'g', "52 comment=c10e2616762f262de898e5d4c1f162a3e01340c1\n".toByteArray())
            entry("top/LICENSE", '0', "MIT".toByteArray())
            entry("top/presets/milkdrop/short .milk", '0', "one".toByteArray())
            entry("top/PaxHeader", 'x', pax("top/presets/milkdrop/$long é.milk"))
            entry("top/presets/milkdrop/cut", '0', "two".toByteArray())
            entry("top/presets/milkdrop/unlisted.milk", '0', "three".toByteArray())
            entry("top/imageData.js", '0', """var x = { cloudsImage: { data: "data:image/jpeg;base64,aGk=" } }""".toByteArray())
            write(ByteArray(1024))
        }.toByteArray()
        val out = temp()
        MilkPack.unpack(tar, listOf("short", "$long é", "not there"), out)
        assertEquals(listOf("$long é.milk", "short.milk"), File(out, "presets").list()!!.sorted())
        assertEquals("two", File(out, "presets/$long é.milk").readText())
        assertEquals("hi", File(out, "textures/clouds2.jpg").readText())
        assertEquals("MIT", File(out, "LICENSE").readText())
        out.deleteRecursively()
    }

    @Test
    fun livePackHasEveryListedPreset() {
        assumeTrue(System.getenv("NAMITUBE_LIVE") == "1")
        val names = File("src/main/assets/milkdrop/download.txt").readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        val out = temp()
        MilkPack.unpack(MilkPack.tar(URI(MilkPack.URL).toURL().readBytes()), names, out)
        assertEquals(395, File(out, "presets").list()!!.size)
        assertEquals(6, File(out, "textures").list()!!.size)
        out.deleteRecursively()
    }
}

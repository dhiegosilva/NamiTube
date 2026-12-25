package io.github.dhiegosilva.namitube.ui

import io.github.dhiegosilva.namitube.tr
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import coil3.load
import io.github.dhiegosilva.namitube.music.MusicService
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import io.github.dhiegosilva.namitube.R
import io.github.dhiegosilva.namitube.yt.VideoItem
import kotlinx.coroutines.launch

// The phone side of the remote control (the other side is RemoteHost).

// ================================================================ remote control (phone side; the car side is RemoteHost)

/** "Send to car" is on and the car answers; otherwise taps play on this phone as usual. */
internal val MainActivity.toCar get() = app.remote.sending && app.remote.reachable.value

internal fun MainActivity.carCommand(op: String) = app.remote.send(op) { err -> err?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() } }

internal fun MainActivity.sendToCar(list: List<VideoItem>, index: Int, music: Boolean) {
    val v = list.getOrNull(index) ?: return
    app.remote.play(list, index, music) { err ->
        if (err != null) Toast.makeText(this, err, Toast.LENGTH_LONG).show()
        else Toast.makeText(this, tr("Playing in {0}: {1}", app.remote.carName, v.title), Toast.LENGTH_SHORT).show()
    }
}

/** The mini player shows the car while "send to car" is on. */
internal fun MainActivity.carMini() {
    barRemote.setImageDrawable(tinted(R.drawable.ic_remote, col(R.color.accent)))
    val s = app.remote.state.value
    mini.visibility = View.VISIBLE
    if (s == null || s.idle) {
        miniTitle.text = app.remote.carName
        miniSub.text = if (s == null) tr("Connecting… (same Wi-Fi or hotspot, phone remote on there)") else tr("Nothing playing · what you pick here plays on the other device")
        miniArt.tag = null; miniArt.setImageDrawable(tinted(R.drawable.ic_remote, col(R.color.muted)))
        return
    }
    val it = s.item!!
    miniTitle.text = it.title; miniSub.text = "${app.remote.carName} · ${it.channel}"
    if (miniArt.tag != it.id) { miniArt.tag = it.id; miniArt.load(it.thumb ?: "https://i.ytimg.com/vi/${it.id}/mqdefault.jpg") }
    miniPlaying(s.playing)
}

internal fun MainActivity.remoteMenu() {
    val r = app.remote
    if (app.prefs.remoteHost && !r.sending) return hostInfo()
    if (!r.paired) return connectCar()
    Menus.show(this, r.carName, listOf(
        MenuItem(R.drawable.ic_remote, tr("Open the remote")) { if (!r.sending) r.sending = true; updateMini(); RemoteActivity.open(this) },
        MenuItem(R.drawable.ic_share, tr("Send to device: {0}", if (r.sending) tr("on") else tr("off")), checked = r.sending) { r.sending = !r.sending; updateMini(); stacks.getOrNull(tab)?.lastOrNull()?.takeIf { it.title == tr("Settings") }?.reload() },
        MenuItem(R.drawable.ic_add, tr("Connect to another device")) { connectCar() },
        MenuItem(R.drawable.ic_link_off, tr("Forget {0}", r.carName)) { r.forget(); updateMini(); if (!mode && !MusicService.running) mini.visibility = View.GONE },
    ))
}

/** On the car: the code and address a phone needs. */
internal fun MainActivity.hostInfo() {
    val p = app.prefs
    ThemedDialog(this).setTitle(tr("Phone remote is on"))
        .setMessage(tr("Pairing code: {0}\n\nAddress: {1}\n\nOn the phone: NamiTube → remote button → choose this device → enter the code. Both on the same Wi-Fi or the phone's hotspot.", p.remoteCode, hostAddresses()))
        .setPositiveButton(tr("Close"), null)
        .setNeutralButton(tr("New code")) { _, _ -> p.newRemoteCode(); hostInfo() }
        .setNegativeButton(tr("Control a device")) { _, _ -> connectCar() }.show()
}

internal fun MainActivity.connectCar() {
    val wait = ThemedDialog(this).setTitle(tr("Looking for NamiTube…")).setMessage(tr("Searching this Wi-Fi or hotspot for a device with “Phone remote” on (Settings on that device).")).setNegativeButton(tr("Cancel"), null).show()
    lifecycleScope.launch {
        val cars = app.remote.discover()
        if (!wait.isShowing) return@launch
        wait.dismiss()
        Menus.show(this@connectCar, if (cars.isEmpty()) tr("No device found") else tr("Choose the device"),
            cars.map { c -> MenuItem(R.drawable.ic_remote, "${c.name}\n${c.host}") { askCode(c) } } + MenuItem(R.drawable.ic_add, tr("Enter the address…")) { askAddress() })
    }
}

internal fun MainActivity.askAddress() {
    val f = EditText(this).apply { hint = "192.168.43.120"; inputType = InputType.TYPE_CLASS_TEXT; setSingleLine() }
    ThemedDialog(this).setTitle(tr("Address of the device")).setMessage(tr("Shown on that device under Settings → Remote control")).setView(f).setPositiveButton(tr("Next")) { _, _ ->
        val a = f.text.toString().trim(); if (a.isEmpty()) return@setPositiveButton
        val host = a.substringBefore(':'); val port = a.substringAfter(':', "").toIntOrNull() ?: io.github.dhiegosilva.namitube.remote.Wire.PORT
        lifecycleScope.launch {
            val car = withContext(Dispatchers.IO) { app.remote.hello(host, port) }
            if (car == null) Toast.makeText(this@askAddress, tr("No NamiTube answers at {0}:{1}", host, port), Toast.LENGTH_LONG).show() else askCode(car)
        }
    }.setNegativeButton(tr("Cancel"), null).show()
}

internal fun MainActivity.askCode(car: io.github.dhiegosilva.namitube.remote.RemoteClient.Car) {
    val f = EditText(this).apply { hint = "1234"; inputType = InputType.TYPE_CLASS_NUMBER; setSingleLine() }
    ThemedDialog(this).setTitle(tr("Pairing code")).setMessage(tr("The 4 digits shown in {0}: Settings → Remote control", car.name)).setView(f).setPositiveButton(tr("Pair")) { _, _ ->
        lifecycleScope.launch {
            val err = app.remote.pair(car, f.text.toString())
            if (err != null) { Toast.makeText(this@askCode, err, Toast.LENGTH_LONG).show(); return@launch }
            Toast.makeText(this@askCode, tr("Paired with {0}. What you pick now plays there", car.name), Toast.LENGTH_LONG).show()
            updateMini(); stacks.getOrNull(tab)?.lastOrNull()?.takeIf { it.title == tr("Settings") }?.reload()
        }
    }.setNegativeButton(tr("Cancel"), null).show()
}

/** IPv4 addresses of this device (what a phone types if discovery finds nothing). */
internal fun MainActivity.hostAddresses(): String = runCatching {
    java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { it.inetAddresses.toList() }
        .filterIsInstance<java.net.Inet4Address>().joinToString(", ") { "${it.hostAddress}:${app.remoteHost.port}" }
}.getOrDefault("").ifEmpty { tr("no network") }

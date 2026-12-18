// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.EditText
import io.github.informaltechcode.quietview.capture.InputController
import io.github.informaltechcode.quietview.capture.ModePreference
import io.github.informaltechcode.quietview.capture.VideoFormat
import io.github.informaltechcode.quietview.geometry.LayoutStore
import io.github.informaltechcode.quietview.geometry.PictureFraming
import io.github.informaltechcode.quietview.geometry.Plane
import io.github.informaltechcode.quietview.geometry.Size
import io.github.informaltechcode.quietview.peer.PeerHost
import io.github.informaltechcode.quietview.peer.PeerSession
import io.github.informaltechcode.quietview.peer.ViewerRole
import io.github.informaltechcode.quietview.peer.isSecondCompanion
import io.github.informaltechcode.quietview.setups.CardModel
import io.github.informaltechcode.quietview.setups.NamedSetup
import io.github.informaltechcode.quietview.setups.SavedInput
import io.github.informaltechcode.quietview.setups.SetupLibrary
import io.github.informaltechcode.quietview.setups.ViewerSetup
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Uses a real secondary process, bind, permission, dialog flow and cold launcher. The initiating
 * coordinator is given Home Space visibility on an ordinary emulator for the paired half only. */
internal fun ViewerInstrumentation.checkRestoredViewers(
    activity: ViewerActivity,
    request: (String, JSONObject) -> JSONObject?,
    allViewers: Boolean = false,
) {
    fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { description }
            SystemClock.sleep(50)
        }
    }
    fun find(view: View, label: String): Button? {
        if (view is Button && view.isEnabled && view.text.toString() == label) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i), label)?.let { return it }
        return null
    }
    fun tap(label: String) = await("Could not tap '$label'") {
        mainCall { WindowInspector.getGlobalWindowViews().asReversed().filter { it.isShown }
            .firstNotNullOfOrNull { find(it, label) }?.performClick() == true }
    }
    fun saveAs(name: String) {
        await("Missing setup name field") {
            mainCall {
                val field = WindowInspector.getGlobalWindowViews().asSequence().filter { it.isShown }
                    .flatMap(::views).filterIsInstance<EditText>().firstOrNull()
                field?.setText(name)
                field != null
            }
        }
        tap("Save")
    }
    fun fixture(slot: Int, name: String, brightness: Int, framing: PictureFraming) = SavedInput(
        Plane(slot, -.6f, .3f, 1.8f, 19f, Size(1.3f, .72f), true, brightness, name, framing),
        CardModel(0x1234, slot + 3, "Fixture card $slot", false),
        ModePreference(VideoFormat.MJPEG, 1280, 720, 333_333, pixelAspect = 4f / 3f),
    )
    fun field(name: String): Any = checkNotNull(ViewerActivity::class.java.getDeclaredField(name).apply {
        isAccessible = true
    }.get(activity))

    val layout = field("layout") as LayoutStore
    val inputs = field("inputs") as InputController
    val originalPlanes = mainCall { layout.visible }
    val local = field("pairing") as ViewerPairing
    val nativeXr = targetContext.packageManager.hasSystemFeature("android.software.xr.api.spatial")
    val library = SetupLibrary(targetContext)
    val singleInput = fixture(2, "Test laptop", 42, PictureFraming.PORTRAIT)
    val individual = NamedSetup(UUID.randomUUID().toString(), "Test individual restore",
        ViewerSetup(listOf(singleInput), 2, true))
    val legacy = individual.first.encode()
    legacy.getJSONArray("inputs").getJSONObject(0).getJSONArray("mode").remove(4)
    check(ViewerSetup.decode(legacy).inputs.single().mode == singleInput.mode?.copy(pixelAspect = null))
    val first = ViewerSetup(listOf(fixture(0, "Test desk", 85, PictureFraming.PORTRAIT)), 0, false)
    val second = ViewerSetup(listOf(fixture(1, "Test console", 30, PictureFraming.TALL_PHONE)), 1, true)
    val secondCompanion = isSecondCompanion(targetContext.packageName)
    val companionName = if (secondCompanion) "Companion 2" else "Companion"
    val pair = NamedSetup(UUID.randomUUID().toString(), "Test paired restore", first,
        companion = second.takeUnless { secondCompanion }, companion2 = second.takeIf { secondCompanion })
    var audible: Int? = null
    var tiled = false
    val companion = if (nativeXr) local else mainCall {
        ViewerPairing(activity, inputs, layout, ViewerDialogs(activity), home = { true }, visible = { true },
            tiled = { tiled }, desiredAudio = { audible }, playingAudio = { null },
            setAudio = { audible = it }, setLayout = { tiled = it.tiled },
            requestCamera = { error("Synthetic missing sources need no grant") }, redraw = {},
            afterInputRelease = { ready -> inputs.afterReleases(ready = ready) })
    }
    fun selectedAudio() = ViewerSetup.decode(companion.snapshot()).audioSlot
    var savedPairId: String? = null
    try {
        if (allViewers) {
            mainCall { companion.show() }
            await("All viewers did not report Home Space") {
                mainCall { companion.peers.forEach { it.poll() }; companion.peers.all { it.status.optBoolean("home") } }
            }
            val others = companion.peers.associateBy { ViewerRole.of(it.sibling) }
            val localPacket = setupPacket(second)
            mainCall { companion.applyRestore(localPacket) }
            val name = "Test three viewers " + UUID.randomUUID()
            mainCall { companion.menus.show() }
            tap("Save all three viewers")
            saveAs(name)
            await("Primary did not save the three viewers") {
                val rows = request("list", JSONObject().put("includeCompanion2", true))?.getJSONArray("rows")
                    ?: return@await false
                savedPairId = (0 until rows.length()).map(rows::getJSONObject)
                    .find { it.getString("name") == name }?.getString("id")
                savedPairId != null
            }
            val saved = NamedSetup.decode(checkNotNull(request("read", JSONObject().put("id", savedPairId))))
            check(saved.first == hostSetup(ViewerRole.PRIMARY) && saved.companion == hostSetup(ViewerRole.COMPANION) &&
                saved.companion2 == second)
            val changed = setupPacket(ViewerSetup(emptyList(), null, false))
            val tx = JSONObject().put("transaction", changed.getString("transaction"))
            for (link in others.values) {
                check(peerRequest(link, "stage", changed) != null && peerRequest(link, "commit", tx) != null)
            }
            mainCall {
                companion.applyRestore(changed)
                companion.menus.show()
            }
            tap(name + " · Primary + Companion + Companion 2")
            tap("Load setup")
            tap("Load setup")
            await("Three-viewer restore did not reapply each snapshot") {
                mainCall { ViewerSetup.decode(companion.snapshot()) == second } &&
                    others.all { (role, link) -> peerRequest(link, "snapshot")?.let(ViewerSetup::decode) == hostSetup(role) }
            }
            return
        }
        check(request("status", JSONObject())?.optBoolean("visible") == false) { "Expected cold primary activity" }
        check(request("commit", JSONObject().put("transaction", UUID.randomUUID().toString())) == null)
        library.save(individual)
        tap("Controls")
        tap("Setups")
        tap(individual.name)
        tap("Load setup")
        tap("Load setup")
        await("Individual setup did not restore mode, label, dimming, position, audio, and missing input") {
            mainCall { ViewerSetup.decode(local.snapshot()) == individual.first &&
                inputs.slots[singleInput.plane.slot].detail?.startsWith("Missing card") == true }
        }
        check(mainCall { LayoutStore(activity).visible } == listOf(singleInput.plane))

        if (nativeXr) {
            await("Companion did not enter native Home Space") {
                mainCall { PeerSession.host === local && local.availableForRestore() }
            }
        } else mainCall { companion.show() }
        await("Coordinator could not bind cold primary") { mainCall { companion.peer.connected } }
        check(request("save", pair.encode()) != null)
        mainCall { companion.menus.show() }
        tap(pair.name + " · Primary + $companionName")
        tap("Load setup")
        tap("Load setup")
        await("Committed primary setup was not delivered on cold launch") {
            request("snapshot", JSONObject())?.let(ViewerSetup::decode) == first
        }
        if (nativeXr) {
            await("Both real viewers did not stay visible together in native Home Space") {
                request("status", JSONObject())?.optBoolean("home") == true &&
                    mainCall { PeerSession.host === local && local.availableForRestore() }
            }
        }
        check(mainCall { ViewerSetup.decode(companion.snapshot()) } == second)
        check(mainCall { LayoutStore(activity).visible } == second.inputs.map { it.plane })

        fun primaryAudio() = ViewerSetup.decode(checkNotNull(request("snapshot", JSONObject()))).audioSlot
        mainCall { companion.changeAudio(null) }
        check(mainCall { selectedAudio() == null } && primaryAudio() == 0) { "Muting Companion changed Primary" }
        mainCall { companion.changeAudio(1) }
        check(mainCall { selectedAudio() == 1 } && primaryAudio() == 0) { "Selecting Companion audio changed Primary" }

        if (nativeXr) {
            await("Primary status did not report Home Space") {
                mainCall { companion.peer.poll(); companion.peer.status.optBoolean("home") }
            }
        } else mainCall { companion.peer.status.put("home", true) }
        mainCall { companion.menus.show() }
        tap("Save Primary and $companionName")
        val name = "Test audio choices " + UUID.randomUUID()
        saveAs(name)
        await("Primary did not save the paired audio choices") {
            val rows = request("list", JSONObject().put("includeCompanion2", true))?.getJSONArray("rows") ?: return@await false
            savedPairId = (0 until rows.length()).map(rows::getJSONObject).find { it.getString("name") == name }?.getString("id")
            savedPairId != null
        }
        val saved = NamedSetup.decode(checkNotNull(request("read", JSONObject().put("id", savedPairId))))
        check(saved.first.audioSlot == 0 && (saved.companion ?: saved.companion2) == second) {
            "Save both viewers dropped a layout or audio choice"
        }
    } finally {
        mainCall {
            if (!nativeXr) companion.hide()
            layout.replace(originalPlanes)
        }
        library.delete(individual.id)
        if (!allViewers) request("delete", JSONObject().put("id", pair.id))
        savedPairId?.let { request("delete", JSONObject().put("id", it)) }
    }
}

private fun setupPacket(setup: ViewerSetup) = JSONObject().put("transaction", UUID.randomUUID().toString())
    .put("setup", setup.encode()).put("keys", JSONObject())

private fun hostSetup(role: ViewerRole) = ViewerSetup(
    listOf(SavedInput(Plane(role.ordinal, label = role.setupName), null, null)), role.ordinal, false)

/** Ordinary Android can keep both peer services running while the coordinator owns the foreground. */
internal fun ViewerInstrumentation.runSetupHost() {
    val role = ViewerRole.of(targetContext.packageName)
    val ready = File(targetContext.cacheDir, "setup-host-ready")
    val done = File(targetContext.cacheDir, "setup-host-done")
    mainCall {
        PeerSession.host = object : PeerHost {
            private var setup = hostSetup(role)
            override fun availableForRestore() = true
            override fun status() = JSONObject().put("home", true).put("visible", true)
            override fun snapshot() = setup.encode()
            override fun restorePoint() = setupPacket(setup)
            override fun prepareRestore(data: JSONObject, ready: () -> Unit) = ready()
            override fun applyRestore(data: JSONObject) { setup = ViewerSetup.decode(data.getJSONObject("setup")) }
        }
    }
    try {
        ready.createNewFile()
        val deadline = SystemClock.elapsedRealtime() + 120_000
        while (!done.exists()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Timed out waiting for the setup coordinator" }
            SystemClock.sleep(100)
        }
    } finally {
        mainCall { PeerSession.host = null; PeerSession.clear() }
        ready.delete()
        done.delete()
    }
}

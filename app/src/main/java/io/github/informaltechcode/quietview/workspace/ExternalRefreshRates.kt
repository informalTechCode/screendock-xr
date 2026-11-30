// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.workspace

import java.text.NumberFormat
import kotlin.math.roundToInt

internal data class ExternalDisplayMode(val id: Int, val width: Int, val height: Int, val hz: Float) {
    val rateLabel: String get() {
        val format = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }
        return "${format.format(hz)} Hz"
    }
}

internal class ExternalRefreshRates(
    private val session: Any,
    val active: ExternalDisplayMode,
    supported: List<ExternalDisplayMode>,
    val preferredModeId: Int,
) {
    // Android can expose equivalent timings under different IDs. Keep an explicit preference
    // or the active mode first so the picker and the actual window continue to agree.
    val modes = supported.filter {
        it.width == active.width && it.height == active.height && it.id > 0 && it.hz.isFinite() && it.hz > 0
    }.groupBy { (it.hz * 100).roundToInt() }.toSortedMap().values.map { group ->
        group.firstOrNull { it.id == preferredModeId }
            ?: group.firstOrNull { it.id == active.id } ?: group.first()
    }

    fun acceptsChoice(shown: ExternalRefreshRates, modeId: Int): Boolean {
        if (session !== shown.session) return false
        if (modeId == 0) return true
        val offered = shown.modes.firstOrNull { it.id == modeId } ?: return false
        return offered in modes
    }
}

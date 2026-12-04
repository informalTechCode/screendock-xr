// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

internal data class CaptureCardIdentity(
    val vendor: Int,
    val product: Int,
    val serial: String?,
    val modelSeenTwice: Boolean,
) {
    fun matchesModel(vendor: Int, product: Int) = this.vendor == vendor && this.product == product

    /** For a shared model, check every candidate before treating a serial as unique. */
    fun <T> returningCard(candidates: List<T>, serialOf: (T) -> String?): T? {
        if (candidates.size > 1) {
            if (serial == null) return null
            // Some cards share a factory serial. An unreadable serial could be the same number.
            val serials = candidates.map { serialOf(it) ?: return null }
            val index = serials.indexOf(serial)
            return candidates.getOrNull(index)?.takeIf { index == serials.lastIndexOf(serial) }
        }
        if (modelSeenTwice) return null
        val only = candidates.singleOrNull() ?: return null
        val candidateSerial = if (serial != null) serialOf(only) else null
        return only.takeIf { candidateSerial == null || candidateSerial == serial }
    }
}

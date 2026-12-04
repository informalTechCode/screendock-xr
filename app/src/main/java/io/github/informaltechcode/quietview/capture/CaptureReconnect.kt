// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

internal data class CaptureCardIdentity(
    val vendor: Int,
    val product: Int,
    val serial: String?,
    val modelSeenTwice: Boolean,
) {
    fun matchesModel(vendor: Int, product: Int) = this.vendor == vendor && this.product == product

    /** A previously shared model needs a readable matching serial. For a previously unique model,
     * Android may need to grant access before we can compare the serial again. */
    fun <T> returningCard(candidates: List<T>, serialOf: (T) -> String?): T? {
        if (serial != null) candidates.filter { serialOf(it) == serial }.singleOrNull()?.let { return it }
        if (modelSeenTwice) return null
        val only = candidates.singleOrNull() ?: return null
        val candidateSerial = if (serial != null) serialOf(only) else null
        return only.takeIf { candidateSerial == null || candidateSerial == serial }
    }
}

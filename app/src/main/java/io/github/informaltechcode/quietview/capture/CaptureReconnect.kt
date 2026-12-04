// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

internal enum class CaptureSerialHistory { UNKNOWN, UNIQUE, DUPLICATED }

internal data class CaptureCardIdentity(
    val vendor: Int,
    val product: Int,
    val serial: String?,
    val modelSeenTwice: Boolean,
    val portPath: String? = null,
    val serialHistory: CaptureSerialHistory = CaptureSerialHistory.UNKNOWN,
    val maxModelCount: Int = if (modelSeenTwice) 2 else 1,
) {
    fun matchesModel(vendor: Int, product: Int) = this.vendor == vendor && this.product == product

    /** Include every connected card of this model. While waiting, the assigned card may still be absent. */
    fun observeModel(serials: List<String?>, assigned: Boolean = true): CaptureCardIdentity {
        val count = maxOf(maxModelCount, if (modelSeenTwice) 2 else 1, serials.size)
        val matches = if (serial.isNullOrBlank()) 0 else serials.count { it == serial }
        val history = when {
            serialHistory == CaptureSerialHistory.DUPLICATED || matches > 1 -> CaptureSerialHistory.DUPLICATED
            assigned && count > 1 && serials.size == count && matches == 1 && serials.none { it.isNullOrBlank() } ->
                CaptureSerialHistory.UNIQUE
            count > maxModelCount -> CaptureSerialHistory.UNKNOWN
            else -> serialHistory
        }
        return copy(modelSeenTwice = count > 1, serialHistory = history, maxModelCount = count)
    }

    /** Candidates have already been filtered by vendor and product. USB enumeration addresses are transient. */
    fun <T> returningCard(
        candidates: List<T>,
        serialOf: (T) -> String?,
        portOf: (T) -> String? = { null },
        allowUnverifiedPort: Boolean = true,
    ): T? {
        if (candidates.isEmpty()) return null
        val knownSerial = serial?.takeUnless { it.isBlank() }
        val serials = candidates.map { card -> knownSerial?.let { serialOf(card)?.takeUnless { it.isBlank() } } }
        if (knownSerial != null && serialHistory != CaptureSerialHistory.DUPLICATED) {
            val matchingIndex = serials.indices.singleOrNull { serials[it] == knownSerial }
            // A complete set of readable peers can also establish uniqueness when they all return.
            val fullSet = candidates.size >= maxOf(2, maxModelCount) && serials.none { it == null }
            if (matchingIndex != null && (serialHistory == CaptureSerialHistory.UNIQUE || fullSet)) {
                return candidates[matchingIndex]
            }
        }
        if (!portPath.isNullOrBlank()) {
            val ports = candidates.map(portOf)
            val index = ports.indices.singleOrNull { ports[it] == portPath }
            if (index != null) {
                return candidates[index].takeIf { serials[index] == null || serials[index] == knownSerial }
            }
            // Even a previously solitary model can have a twin on another port enumerate first.
            if (!allowUnverifiedPort || (ports.size == 1 && !ports.single().isNullOrBlank())) return null
        }
        if (modelSeenTwice || candidates.size != 1) return null
        // A previously solitary model can still request access. The caller verifies its serial after the grant.
        return candidates.single().takeIf { serials.single() == null || serials.single() == knownSerial }
    }
}

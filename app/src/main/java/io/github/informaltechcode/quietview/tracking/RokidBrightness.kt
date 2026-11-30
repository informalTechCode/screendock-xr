// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.tracking

internal enum class RokidBrightnessScale(val modelName: String, val choices: IntProgression) {
    AIR("Rokid Air", 1..7),
    MAX("Rokid Max", 0..100 step 10);

    fun acceptsReading(raw: Int) = raw in choices.first..choices.last
    fun label(raw: Int) = if (this == AIR) "$raw of 7" else "$raw%"
}

internal data class RokidBrightness(
    val session: Int,
    val scale: RokidBrightnessScale,
    val value: Int,
) {
    val modelName get() = scale.modelName
    val choices get() = scale.choices
    fun label(level: Int) = scale.label(level)
}

/** The Rokid Air publishes brightness levels, while the Max reports a percentage. */
internal class RokidBrightnessRegister(
    private val scale: RokidBrightnessScale,
    private val transfer: (type: Int, request: Int, value: Int, index: Int, data: ByteArray) -> Int,
) {
    fun read(): Int? {
        val reply = ByteArray(64)
        if (transfer(0xc0, 0x82, 0, 2, reply) < 1) return null
        return (reply[0].toInt() and 255).takeIf(scale::acceptsReading)
    }

    fun setAndRead(level: Int, isCurrent: () -> Boolean): Int? {
        if (level !in scale.choices) return null
        val current = read() ?: return null
        if (!isCurrent()) return null
        if (current == level) return current
        if (transfer(0x40, 0x02, level, 2, byteArrayOf(1)) != 1) return null
        return read()
    }
}

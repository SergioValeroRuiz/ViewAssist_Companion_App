package com.msp1974.vacompanion.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** An in-place complex FFT of a fixed power-of-two [size], reusable and allocation free once built. */
class Fft(val size: Int) {

    private val cosTable = FloatArray(size / 2) { cos(2 * PI * it / size).toFloat() }
    private val sinTable = FloatArray(size / 2) { sin(2 * PI * it / size).toFloat() }
    private val reversed: IntArray

    init {
        require(size >= 2 && size and (size - 1) == 0) { "FFT size must be a power of two" }
        val bits = Integer.numberOfTrailingZeros(size)
        reversed = IntArray(size) { Integer.reverse(it) ushr (32 - bits) }
    }

    fun forward(re: FloatArray, im: FloatArray) = transform(re, im, -1f)

    /** The inverse transform, including the division by [size]. */
    fun inverse(re: FloatArray, im: FloatArray) {
        transform(re, im, 1f)
        val scale = 1f / size
        for (i in 0 until size) {
            re[i] *= scale
            im[i] *= scale
        }
    }

    private fun transform(re: FloatArray, im: FloatArray, sign: Float) {
        for (i in 0 until size) {
            val j = reversed[i]
            if (j > i) {
                val r = re[i]; re[i] = re[j]; re[j] = r
                val m = im[i]; im[i] = im[j]; im[j] = m
            }
        }
        var half = 1
        while (half < size) {
            val stride = size / (2 * half)
            for (start in 0 until size step 2 * half) {
                for (k in 0 until half) {
                    val wr = cosTable[k * stride]
                    val wi = sign * sinTable[k * stride]
                    val a = start + k
                    val b = a + half
                    val tr = re[b] * wr - im[b] * wi
                    val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                }
            }
            half *= 2
        }
    }
}

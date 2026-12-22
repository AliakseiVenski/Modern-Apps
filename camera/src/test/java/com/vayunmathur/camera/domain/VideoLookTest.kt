package com.vayunmathur.camera.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VideoLookTest {
    @Test
    fun noneIsNeutral() {
        assertTrue(VideoLook.NONE.isIdentity)
        assertEquals(1f, VideoLook.NONE.exposureGain)
        assertEquals(1f, VideoLook.NONE.contrastFactor)
        assertEquals(1f, VideoLook.NONE.saturationFactor)
        assertTrue(floatArrayOf(1f, 1f, 1f).contentEquals(VideoLook.NONE.channelGains))
    }

    @Test
    fun exposureIsInEv() {
        assertEquals(2f, VideoLook(exposure = 1f).exposureGain, 1e-6f)
        assertEquals(0.25f, VideoLook(exposure = -2f).exposureGain, 1e-6f)
    }

    @Test
    fun warmRaisesRedAndLowersBlue() {
        val gains = VideoLook(temperature = 1f).channelGains
        assertTrue(gains[0] > 1f && gains[2] < 1f)
        assertEquals(1f, gains[1])
    }

    @Test
    fun magentaTintLowersGreen() {
        assertTrue(VideoLook(tint = 1f).channelGains[1] < 1f)
    }

    @Test
    fun encodeDecodeRoundTrips() {
        val look = VideoLook(0.5f, -0.25f, 0.75f, -1f, 0.1f, 0.4f)
        assertEquals(look, VideoLook.decode(look.encode()))
    }

    @Test
    fun malformedDecodesToNone() {
        assertEquals(VideoLook.NONE, VideoLook.decode(null))
        assertEquals(VideoLook.NONE, VideoLook.decode("1,2,3"))
        assertEquals(VideoLook.NONE, VideoLook.decode("a,b,c,d,e,f"))
        assertEquals(VideoLook.NONE, VideoLook.decode("NaN,0,0,0,0,0"))
    }

    @Test
    fun decodeClampsToRanges() {
        val look = VideoLook.decode("9,9,-9,9,-9,9")
        assertEquals(VideoLook(2f, 1f, -1f, 1f, -1f, 1f), look)
        assertFalse(look.isIdentity)
    }
}

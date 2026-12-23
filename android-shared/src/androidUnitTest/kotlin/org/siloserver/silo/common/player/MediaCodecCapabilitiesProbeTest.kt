package org.siloserver.silo.common.player

import android.media.MediaCodecInfo.CodecProfileLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertNull

/**
 * Regression guard for the resolution label the client reports in its
 * `ClientCodecCapabilities.maxResolution` payload.
 *
 * The server's `access.qualityRank` map in
 * `Silo/internal/access/quality.go` keys off the canonical
 * `"{vertical}p"` strings. An earlier iteration of this probe reported
 * `"4k"` / `"8k"` instead, which the server parsed as rank 0 (unknown)
 * and consequently failed `resolutionFits()` for every file — forcing
 * every playback session into TRANSCODE, even for codec- and container-
 * compatible files that should have direct-played.
 *
 * If someone regresses these strings back to the pretty labels, the
 * entire FFmpeg audio extension work (direct-play of E-AC3/TrueHD/DTS)
 * becomes unreachable server-side. These asserts pin the shape.
 */
class MediaCodecCapabilitiesProbeTest {

    @Test
    fun `no bucket reports the pretty label shape the server rejects`() {
        // Explicit: we never return "4k"/"8k" — the server's qualityRank map
        // won't recognize those and every resolutionFits() check collapses.
        val allBuckets = listOf(0, 480, 720, 1080, 1440, 2160, 4320)
            .map(MediaCodecCapabilitiesProbe::resolutionBucket)
            .toSet()
        assertEquals(
            setOf("sd", "720p", "1080p", "1440p", "2160p", "4320p"),
            allBuckets,
        )
        assert("4k" !in allBuckets) { "maxResolution must use canonical 2160p" }
        assert("8k" !in allBuckets) { "maxResolution must use canonical 4320p" }
    }

    @Test
    fun `HEVC evidence uses ffprobe profile and level vocabulary`() {
        assertEquals(
            "main 10",
            MediaCodecCapabilitiesProbe.profileName("hevc", CodecProfileLevel.HEVCProfileMain10),
        )
        assertEquals(
            10,
            MediaCodecCapabilitiesProbe.profileBitDepth("hevc", CodecProfileLevel.HEVCProfileMain10),
        )
        assertEquals(
            153,
            MediaCodecCapabilitiesProbe.normalizedLevel("hevc", CodecProfileLevel.HEVCMainTierLevel51),
        )
    }

    @Test
    fun `Dolby Vision decoders are listed with profile and level bounds`() {
        assertEquals("dolby_vision", MediaCodecCapabilitiesProbe.codecName("video/dolby-vision"))
        assertEquals(
            "profile 8",
            MediaCodecCapabilitiesProbe.profileName("dolby_vision", CodecProfileLevel.DolbyVisionProfileDvheSt),
        )
        assertEquals(
            10,
            MediaCodecCapabilitiesProbe.profileBitDepth("dolby_vision", CodecProfileLevel.DolbyVisionProfileDvheSt),
        )
        assertEquals(7, MediaCodecCapabilitiesProbe.dolbyVisionProfileNumber(CodecProfileLevel.DolbyVisionProfileDvheDtb))
        assertEquals(9, MediaCodecCapabilitiesProbe.dolbyVisionLevelNumber(CodecProfileLevel.DolbyVisionLevelUhd60))
        assertEquals(6, MediaCodecCapabilitiesProbe.normalizedLevel("dolby_vision", CodecProfileLevel.DolbyVisionLevelUhd24))
        assertNull(MediaCodecCapabilitiesProbe.dolbyVisionLevelNumber(0))
    }

    private fun probeResultOf(vararg capabilities: org.siloserver.silo.model.playback.VideoDecodeCapability) =
        MediaCodecCapabilitiesProbe.ProbeResult(
            videoCodecs = capabilities.map { it.codec }.toSet(),
            videoDecodeCapabilities = capabilities.toList(),
            hdr = org.siloserver.silo.model.playback.HdrCapabilities(),
            maxResolution = "2160p",
            supportsDvProfile7 = false,
        )

    @Test
    fun `HEVC level override raises a bounded hardware decoder`() {
        val hevc = org.siloserver.silo.model.playback.VideoDecodeCapability(codec = "hevc", levels = listOf(120, 150), hardware = true)
        val result = MediaCodecCapabilitiesProbe.withHevcLevelOverride(probeResultOf(hevc), 183)
        val levels = result.videoDecodeCapabilities.single().levels
        assertTrue(183 in levels && 153 in levels && 180 in levels)
        assertTrue(120 in levels)
        assertEquals(levels.sorted(), levels)
    }

    @Test
    fun `HEVC level override leaves unconstrained, software and other decoders alone`() {
        val unconstrained = org.siloserver.silo.model.playback.VideoDecodeCapability(codec = "hevc", hardware = true)
        val software = org.siloserver.silo.model.playback.VideoDecodeCapability(codec = "hevc", levels = listOf(150), hardware = false)
        val avc = org.siloserver.silo.model.playback.VideoDecodeCapability(codec = "h264", levels = listOf(51), hardware = true)
        val input = probeResultOf(unconstrained, software, avc)
        assertEquals(input, MediaCodecCapabilitiesProbe.withHevcLevelOverride(input, 183))
        assertEquals(input, MediaCodecCapabilitiesProbe.withHevcLevelOverride(input, 0))
    }

    @Test
    fun `hardware HEVC max level ignores software decoders`() {
        val hardware = org.siloserver.silo.model.playback.VideoDecodeCapability(codec = "hevc", levels = listOf(120, 153), hardware = true)
        val software = org.siloserver.silo.model.playback.VideoDecodeCapability(codec = "hevc", levels = listOf(186), hardware = false)
        assertEquals(153, MediaCodecCapabilitiesProbe.hardwareHevcMaxLevel(probeResultOf(hardware, software)))
        assertNull(MediaCodecCapabilitiesProbe.hardwareHevcMaxLevel(probeResultOf(software)))
    }
}

package com.vvtool.vitremote

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * The SPS rewriter is the difference between a 250 ms and a 20 ms picture, and a broken SPS
 * makes every browser refuse the stream. These tests parse the rewritten bitstream back.
 */
class SpsFixTest {

    @Test
    fun `adds bitstream restriction to an SPS without VUI`() {
        val nal = sps(vui = null, maxRefFrames = 3)
        val fixed = SpsFix.sps(nal)
        val s = parse(fixed)

        assertEquals("profile_idc", 66, s.profile)
        assertEquals("level_idc", 30, s.level)
        assertEquals("width in mbs", 30, s.widthMbs)
        assertEquals("height in map units", 54, s.heightMapUnits)
        assertEquals("max_num_ref_frames", 3, s.maxRefFrames)
        assertEquals("vui_parameters_present_flag", 1, s.vuiPresent)
        assertEquals("bitstream_restriction_flag", 1, s.restriction)
        assertEquals("max_num_reorder_frames", 0, s.maxReorder)
        assertEquals("max_dec_frame_buffering", 3, s.maxDecFrameBuffering)
    }

    @Test
    fun `keeps existing VUI fields and replaces the old restriction`() {
        val nal = sps(vui = Vui(aspectIdc = 1, timeScale = 60, unitsInTick = 1, oldMaxReorder = 2), maxRefFrames = 4)
        val s = parse(SpsFix.sps(nal))

        assertEquals("aspect_ratio_idc kept", 1, s.aspectIdc)
        assertEquals("timing kept", 60, s.timeScale)
        assertEquals("units_in_tick kept", 1, s.unitsInTick)
        assertEquals("old restriction replaced", 0, s.maxReorder)
        assertEquals("max_dec_frame_buffering", 4, s.maxDecFrameBuffering)
    }

    @Test
    fun `max_dec_frame_buffering is never below one`() {
        val s = parse(SpsFix.sps(sps(vui = null, maxRefFrames = 0)))
        assertEquals(1, s.maxDecFrameBuffering)
    }

    @Test
    fun `annexB normalises start codes and leaves non-SPS NALs untouched`() {
        val spsNal = sps(vui = null, maxRefFrames = 1)
        val ppsNal = byteArrayOf(0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())
        // 4-byte start code in front of the SPS, 3-byte in front of the PPS
        val input = byteArrayOf(0, 0, 0, 1) + spsNal + byteArrayOf(0, 0, 1) + ppsNal

        val out = SpsFix.annexB(input)

        val expected = byteArrayOf(0, 0, 0, 1) + SpsFix.sps(spsNal) + byteArrayOf(0, 0, 0, 1) + ppsNal
        assertArrayEquals(expected, out)
    }

    @Test
    fun `malformed input is returned unchanged`() {
        val truncated = byteArrayOf(0x67, 0x42, 0xC0.toByte())
        assertSame(truncated, SpsFix.sps(truncated))
    }

    // ---- helpers ----------------------------------------------------------------

    private class Vui(
        val aspectIdc: Int,
        val timeScale: Int,
        val unitsInTick: Int,
        val oldMaxReorder: Int,
    )

    private fun sps(vui: Vui?, maxRefFrames: Int): ByteArray {
        val w = BitWriter()
        w.u(66, 8)          // profile_idc: baseline
        w.u(0xC0, 8)        // constraint flags + reserved
        w.u(30, 8)          // level_idc: 3.0
        w.ue(0)             // seq_parameter_set_id
        w.ue(0)             // log2_max_frame_num_minus4
        w.ue(0)             // pic_order_cnt_type
        w.ue(2)             // log2_max_pic_order_cnt_lsb_minus4
        w.ue(maxRefFrames)  // max_num_ref_frames
        w.u(0, 1)           // gaps_in_frame_num_value_allowed_flag
        w.ue(29)            // pic_width_in_mbs_minus1 -> 480 px
        w.ue(53)            // pic_height_in_map_units_minus1 -> 864 px
        w.u(1, 1)           // frame_mbs_only_flag
        w.u(1, 1)           // direct_8x8_inference_flag
        w.u(0, 1)           // frame_cropping_flag
        if (vui == null) {
            w.u(0, 1)       // vui_parameters_present_flag
        } else {
            w.u(1, 1)       // vui_parameters_present_flag
            w.u(1, 1); w.u(vui.aspectIdc, 8)     // aspect_ratio_info
            w.u(0, 1)                            // overscan_info
            w.u(0, 1)                            // video_signal_type
            w.u(0, 1)                            // chroma_loc_info
            w.u(1, 1); w.u(vui.unitsInTick, 32); w.u(vui.timeScale, 32); w.u(1, 1) // timing
            w.u(0, 1); w.u(0, 1)                 // nal_hrd, vcl_hrd
            w.u(0, 1)                            // pic_struct_present_flag
            w.u(1, 1)                            // bitstream_restriction_flag
            w.u(1, 1); w.ue(0); w.ue(0); w.ue(16); w.ue(16)
            w.ue(vui.oldMaxReorder); w.ue(16)
        }
        w.trailing()
        return byteArrayOf(0x67) + escape(w.bytes())
    }

    private class Parsed(
        val profile: Int,
        val level: Int,
        val widthMbs: Int,
        val heightMapUnits: Int,
        val maxRefFrames: Int,
        val vuiPresent: Int,
        val aspectIdc: Int,
        val timeScale: Int,
        val unitsInTick: Int,
        val restriction: Int,
        val maxReorder: Int,
        val maxDecFrameBuffering: Int,
    )

    private fun parse(nal: ByteArray): Parsed {
        val r = BitReader(unescape(nal))
        val profile = r.u(8); r.u(8); val level = r.u(8)
        r.ue()                       // seq_parameter_set_id
        r.ue()                       // log2_max_frame_num_minus4
        when (r.ue()) {              // pic_order_cnt_type
            0 -> r.ue()
            1 -> { r.u(1); r.se(); r.se(); repeat(r.ue()) { r.se() } }
        }
        val maxRef = r.ue()
        r.u(1)                       // gaps_in_frame_num_value_allowed_flag
        val widthMbs = r.ue() + 1
        val heightMapUnits = r.ue() + 1
        if (r.u(1) == 0) r.u(1)      // frame_mbs_only_flag (+ mb_adaptive_frame_field_flag)
        r.u(1)                       // direct_8x8_inference_flag
        if (r.u(1) == 1) { r.ue(); r.ue(); r.ue(); r.ue() } // frame_cropping

        if (r.u(1) == 0) {
            return Parsed(profile, level, widthMbs, heightMapUnits, maxRef, 0, -1, -1, -1, 0, -1, -1)
        }
        var aspectIdc = -1
        if (r.u(1) == 1) {
            aspectIdc = r.u(8)
            if (aspectIdc == 255) { r.u(16); r.u(16) }
        }
        if (r.u(1) == 1) r.u(1)                                  // overscan
        if (r.u(1) == 1) { r.u(3); r.u(1); if (r.u(1) == 1) { r.u(8); r.u(8); r.u(8) } }
        if (r.u(1) == 1) { r.ue(); r.ue() }                      // chroma loc
        var timeScale = -1
        var unitsInTick = -1
        if (r.u(1) == 1) { unitsInTick = r.u(32); timeScale = r.u(32); r.u(1) }
        r.u(1); r.u(1)                                            // hrd
        r.u(1)                                                    // pic_struct_present_flag
        val restriction = r.u(1)
        var maxReorder = -1
        var maxBuffering = -1
        if (restriction == 1) {
            r.u(1); r.ue(); r.ue(); r.ue(); r.ue()
            maxReorder = r.ue()
            maxBuffering = r.ue()
        }
        return Parsed(profile, level, widthMbs, heightMapUnits, maxRef, 1, aspectIdc, timeScale, unitsInTick, restriction, maxReorder, maxBuffering)
    }

    private fun unescape(nal: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        var zeros = 0
        for (i in 1 until nal.size) {
            val b = nal[i].toInt() and 0xff
            if (zeros >= 2 && b == 3) { zeros = 0; continue }
            o.write(b)
            zeros = if (b == 0) zeros + 1 else 0
        }
        return o.toByteArray()
    }

    private fun escape(d: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        var zeros = 0
        for (x in d) {
            val b = x.toInt() and 0xff
            if (zeros >= 2 && b <= 3) { o.write(3); zeros = 0 }
            o.write(b)
            zeros = if (b == 0) zeros + 1 else 0
        }
        return o.toByteArray()
    }

    private class BitWriter {
        private val o = ByteArrayOutputStream()
        private var cur = 0
        private var n = 0
        fun bit(b: Int) {
            cur = (cur shl 1) or (b and 1); n++
            if (n == 8) { o.write(cur); cur = 0; n = 0 }
        }
        fun u(v: Int, bits: Int) { for (i in bits - 1 downTo 0) bit(v ushr i) }
        fun ue(v: Int) {
            val x = v + 1
            val len = 32 - Integer.numberOfLeadingZeros(x)
            repeat(len - 1) { bit(0) }
            u(x, len)
        }
        fun se(v: Int) = ue(if (v > 0) 2 * v - 1 else -2 * v)
        fun trailing() { bit(1); while (n != 0) bit(0) }
        fun bytes(): ByteArray = o.toByteArray()
    }

    private class BitReader(private val d: ByteArray) {
        private var pos = 0
        fun bit(): Int = (d[pos shr 3].toInt() shr (7 - (pos and 7)) and 1).also { pos++ }
        fun u(n: Int): Int { var v = 0; repeat(n) { v = (v shl 1) or bit() }; return v }
        fun ue(): Int { var z = 0; while (bit() == 0) z++; return (1 shl z) - 1 + u(z) }
        fun se(): Int { val k = ue(); return if (k and 1 == 1) (k + 1) / 2 else -(k / 2) }
    }
}

package com.clipvault.app.data.gif

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

class Mp4SampleDemuxerTest {

    @Test
    fun `parses Twitter ftypiso5 270x270 H264 MP4 with elst and ctts and converts AVCC to Annex-B`() {
        val sps = hexToBytes("674d400deca08847d542000003000200000301901e28532c")
        val pps = hexToBytes("68ebe52c80")

        // Build avcC box matching real Twitter tweet_video/HZjg9NkaMAAsEv_.mp4
        val avcCPayload = ByteArrayOutputStream().apply {
            write(0x01) // config version
            write(0x4D) // Main profile
            write(0x40) // profile compat
            write(0x0D) // Level 1.3
            write(0xFF) // 4-byte NALU lengths
            write(0xE1) // 1 SPS
            write((sps.size ushr 8) and 0xFF)
            write(sps.size and 0xFF)
            write(sps)
            write(0x01) // 1 PPS
            write((pps.size ushr 8) and 0xFF)
            write(pps.size and 0xFF)
            write(pps)
        }.toByteArray()

        val avc1Payload = ByteArrayOutputStream().apply {
            write(ByteArray(24)) // reserved + data_ref + pre_defined
            write(shortBE(270))  // width
            write(shortBE(270))  // height
            write(ByteArray(50)) // res + frame_count + compressor + depth
            write(box("avcC", avcCPayload))
        }.toByteArray()

        val stsdPayload = concat(intBE(0), intBE(1), box("avc1", avc1Payload))

        // 3 samples:
        // sample 0 (keyframe): dts=0, cts=7, elst=7 => pts=0ms (NAL type 5 IDR)
        // sample 1 (non-key):  dts=3, cts=7, elst=7 => pts=30ms (NAL type 1 slice)
        // sample 2 (B-frame):  dts=7, cts=17, elst=7 => pts=170ms (NAL type 1 slice)
        val idrNalu = byteArrayOf(0x65, 0x11, 0x22, 0x33)
        val slice1Nalu = byteArrayOf(0x41, 0x44, 0x55)
        val slice2Nalu = byteArrayOf(0x01, 0x66, 0x77, 0x88.toByte(), 0x99.toByte())

        val sample0 = concat(intBE(idrNalu.size), idrNalu)
        val sample1 = concat(intBE(slice1Nalu.size), slice1Nalu)
        val sample2 = concat(intBE(slice2Nalu.size), slice2Nalu)
        val mdatPayload = concat(sample0, sample1, sample2)

        val sttsPayload = concat(
            intBE(0), intBE(3),
            intBE(1), intBE(3),
            intBE(1), intBE(4),
            intBE(1), intBE(3)
        )
        val cttsPayload = concat(
            intBE(0), intBE(2),
            intBE(2), intBE(7),
            intBE(1), intBE(17)
        )
        val stssPayload = concat(intBE(0), intBE(1), intBE(1))
        val stscPayload = concat(intBE(0), intBE(1), intBE(1), intBE(3), intBE(1))
        val stszPayload = concat(
            intBE(0), intBE(0), intBE(3),
            intBE(sample0.size), intBE(sample1.size), intBE(sample2.size)
        )

        val ftyp = box("ftyp", "iso5\u0000\u0000\u0002\u0000iso6mp41".toByteArray(Charsets.ISO_8859_1))
        val mvhdPayload = ByteBuffer.allocate(20)
            .putInt(0).putInt(0).putInt(0).putInt(100).putInt(683).array()
        val mdhdPayload = ByteBuffer.allocate(20)
            .putInt(0).putInt(0).putInt(0).putInt(100).putInt(683).array()
        val hdlrPayload = concat(intBE(0), intBE(0), "vide".toByteArray(Charsets.ISO_8859_1), ByteArray(12))
        val elstPayload = concat(intBE(0), intBE(1), intBE(683), intBE(7), intBE(0x00010000))

        // Build moov once with placeholder stco=0 to compute exact mdat offset
        fun buildMp4WithStco(chunkOffset: Int): ByteArray {
            val stcoPayload = concat(intBE(0), intBE(1), intBE(chunkOffset))
            val stbl = box(
                "stbl",
                concat(
                    box("stsd", stsdPayload),
                    box("stts", sttsPayload),
                    box("ctts", cttsPayload),
                    box("stss", stssPayload),
                    box("stsc", stscPayload),
                    box("stsz", stszPayload),
                    box("stco", stcoPayload)
                )
            )
            val mdia = box(
                "mdia",
                concat(
                    box("mdhd", mdhdPayload),
                    box("hdlr", hdlrPayload),
                    box("minf", stbl)
                )
            )
            val trak = box("trak", concat(box("edts", box("elst", elstPayload)), mdia))
            val moov = box("moov", concat(box("mvhd", mvhdPayload), trak))
            val mdat = box("mdat", mdatPayload)
            return concat(ftyp, moov, mdat)
        }

        val probeMp4 = buildMp4WithStco(0)
        val mdatDataOffset = probeMp4.size - mdatPayload.size
        val realMp4 = buildMp4WithStco(mdatDataOffset)

        val tempFile = File.createTempFile("vidgif_demux_", ".mp4")
        try {
            tempFile.writeBytes(realMp4)
            val track = Mp4SampleDemuxer.parseVideoTrack(tempFile)
            assertNotNull("Expected video track to be demuxed", track)
            track!!

            assertEquals("video/avc", track.mime)
            assertEquals(270, track.width)
            assertEquals(270, track.height)
            assertEquals(6830L, track.durationMs)
            assertEquals(4, track.nalLengthSize)
            assertEquals(3, track.samples.size)

            // Verify SPS & PPS Annex-B csd-0 / csd-1
            assertArrayEquals(concat(byteArrayOf(0, 0, 0, 1), sps), track.csd0)
            assertArrayEquals(concat(byteArrayOf(0, 0, 0, 1), pps), track.csd1)

            // Verify elst + ctts adjusted timestamps and keyframes
            assertEquals(0L, track.samples[0].ptsUs)
            assertTrue(track.samples[0].isKeyFrame)
            assertEquals(30_000L, track.samples[1].ptsUs)
            assertFalse(track.samples[1].isKeyFrame)
            assertEquals(170_000L, track.samples[2].ptsUs)
            assertFalse(track.samples[2].isKeyFrame)

            // Verify Annex-B conversion prepends SPS+PPS on IDR keyframe when absent
            RandomAccessFile(tempFile, "r").use { raf ->
                val keyAnnexB = Mp4SampleDemuxer.readSampleAnnexB(raf, track, 0, prependCsdIfMissing = true)
                assertNotNull(keyAnnexB)
                val expectedKey = concat(
                    byteArrayOf(0, 0, 0, 1), sps,
                    byteArrayOf(0, 0, 0, 1), pps,
                    byteArrayOf(0, 0, 0, 1), idrNalu
                )
                assertArrayEquals(expectedKey, keyAnnexB)

                val sliceAnnexB = Mp4SampleDemuxer.readSampleAnnexB(raf, track, 1, prependCsdIfMissing = false)
                assertNotNull(sliceAnnexB)
                assertArrayEquals(concat(byteArrayOf(0, 0, 0, 1), slice1Nalu), sliceAnnexB)
            }
        } finally {
            tempFile.delete()
        }
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val total = 8 + payload.size
        return ByteBuffer.allocate(total)
            .putInt(total)
            .put(type.toByteArray(Charsets.ISO_8859_1))
            .put(payload)
            .array()
    }

    private fun intBE(v: Int): ByteArray = ByteBuffer.allocate(4).putInt(v).array()
    private fun shortBE(v: Int): ByteArray = ByteBuffer.allocate(2).putShort(v.toShort()).array()

    private fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        parts.forEach { out.write(it) }
        return out.toByteArray()
    }

    private fun hexToBytes(hex: String): ByteArray {
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }
}

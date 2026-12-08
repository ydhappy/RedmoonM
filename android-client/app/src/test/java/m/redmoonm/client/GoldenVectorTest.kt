package m.redmoonm.client

import m.redmoonm.client.protocol.FrameCodec
import m.redmoonm.client.protocol.Op
import m.redmoonm.client.protocol.PacketWriter
import m.redmoonm.client.protocol.ProtocolException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 예링 님 쪽이 만든 프로토콜 v1 골든 벡터(82건)로 Kotlin 구현을 바이트 단위 검증한다.
 * 벡터 원본: `app/src/test/resources/golden_vectors.json`
 * (생성: work/redmoonm/test/dump_vectors.py ← 2-golden_verify.py)
 */
class GoldenVectorTest {

    private val root: JSONObject by lazy {
        val stream = javaClass.classLoader!!.getResourceAsStream("golden_vectors.json")
            ?: error("golden_vectors.json 이 테스트 리소스에 없습니다")
        JSONObject(stream.readBytes().toString(Charsets.UTF_8))
    }

    private fun vectors(): List<JSONObject> {
        val array = root.getJSONArray("vectors")
        return (0 until array.length()).map { array.getJSONObject(it) }
    }

    @Test
    fun vectorFileHasAllVectors() {
        assertEquals(82, root.getInt("count"))
        assertEquals(82, vectors().size)
        assertEquals(1, root.getInt("protocolVersion"))
    }

    @Test
    fun encoderOutputStreamMatchesGoldenFrames() {
        var checked = 0
        for (vector in vectors()) {
            val kind = vector.getString("checkKind")
            val opcode = vector.optInt("opcode", -1)
            val bodyHex = vector.optString("bodyHex", "")
            if (kind != "decode_ok" || opcode !in 1..7 || bodyHex.isEmpty()) continue
            val hex = vector.getString("hex")
            val body = VectorSupport.hexToBytes(bodyHex)
            val reencoded = VectorSupport.reencode(opcode, body)
            // 헤더(길이·버전·opcode)를 뺀 본문만 비교한다. B-06 처럼 본문 뒤에 잉여 바이트가 붙은 벡터는 접두 일치.
            val reencodedBody = reencoded.copyOfRange(7, reencoded.size)
            val bodyMatches = reencodedBody.size <= body.size &&
                VectorSupport.bytesToHex(body).startsWith(VectorSupport.bytesToHex(reencodedBody))
            assertTrue(
                "${vector.getString("id")}: 본문 재인코딩 불일치\n  벡터 $hex\n  구현 ${VectorSupport.bytesToHex(reencoded)}",
                bodyMatches,
            )
            // 프레임 헤더까지 같은 일반 벡터는 전체 바이트 일치도 확인한다.
            if (hex.length == reencoded.size * 2) {
                assertEquals(vector.getString("id") + ": 프레임 바이트 불일치", hex, VectorSupport.bytesToHex(reencoded))
            }
            checked++
        }
        assertTrue("인코딩 검증 벡터가 너무 적습니다: $checked", checked >= 22)
    }

    @Test
    fun frameErrorsMatchServerRules() {
        for (vector in vectors()) {
            if (vector.getString("checkKind") != "frame_err") continue
            val id = vector.getString("id")
            val expected = vector.getString("frameExpect")
            val bytes = VectorSupport.hexToBytes(vector.getString("hex"))
            val decoder = FrameCodec.Decoder()
            decoder.feed(bytes)
            when (expected) {
                "Incomplete" -> assertNull("$id: Incomplete 여야 합니다", decoder.next())
                "TooLarge", "TooSmall", "VersionMismatch" -> {
                    try {
                        decoder.next()
                        fail("$id: $expected 예외가 나야 합니다")
                    } catch (_: ProtocolException) {
                        // 기대대로 거부
                    }
                }

                "UnknownOpcode" -> {
                    val frame = decoder.next()
                    assertNotNull("$id: 미지 오퍼코드 프레임이 디코드되어야 합니다", frame)
                    assertTrue("$id: 디스패치되면 안 됩니다", !Op.isDispatchable(frame!!.opcode))
                }

                else -> fail("$id: 알 수 없는 기대값 $expected")
            }
        }
    }

    @Test
    fun frameOkVectorsDecodeWithDeclaredBodyLength() {
        for (vector in vectors()) {
            if (vector.getString("checkKind") != "frame_ok_raw") continue
            val id = vector.getString("id")
            val decoder = FrameCodec.Decoder()
            decoder.feed(VectorSupport.hexToBytes(vector.getString("hex")))
            val frame = decoder.next() ?: run {
                fail("$id: 프레임이 디코드되어야 합니다")
                return
            }
            assertEquals("$id opcode", vector.getInt("opcode"), frame.opcode)
            assertEquals("$id bodyLen", vector.getInt("bodyLen"), frame.body.size)
            assertEquals("$id 남은 바이트", 0, decoder.buffered)
            if (frame.opcode == Op.NONE) {
                assertTrue("$id: opcode 0 은 폐기 대상", !Op.isDispatchable(frame.opcode))
            }
        }
    }

    @Test
    fun concatenatedFramesAndPartialTail() {
        for (vector in vectors()) {
            if (vector.getString("checkKind") != "two_frames") continue
            val id = vector.getString("id")
            val decoder = FrameCodec.Decoder()
            decoder.feed(VectorSupport.hexToBytes(vector.getString("hex")))
            val frames = vector.getJSONArray("frames")
            for (i in 0 until frames.length()) {
                val expected = frames.getJSONObject(i)
                val frame = decoder.next() ?: run {
                    fail("$id: ${i + 1}번째 프레임이 없습니다")
                    return
                }
                assertEquals("$id ${i + 1} opcode", expected.getInt("opcode"), frame.opcode)
                assertEquals("$id ${i + 1} bodyLen", expected.getInt("bodyLen"), frame.body.size)
            }
            assertNull("$id: 남은 조각은 프레임이 아닙니다", decoder.next())
            assertEquals("$id 남은 바이트", vector.getInt("leftover"), decoder.buffered)
        }
    }

    @Test
    fun decodersMatchGoldenFields() {
        var checked = 0
        for (vector in vectors()) {
            if (vector.getString("checkKind") != "decode_ok") continue
            val id = vector.getString("id")
            val opcode = vector.getInt("opcode")
            val body = VectorSupport.hexToBytes(vector.optString("bodyHex"))
            val actual = VectorSupport.actualToComparable(VectorSupport.decodeToFields(opcode, body))
            val fields = vector.optJSONObject("fields") ?: continue
            val expected = VectorSupport.flattenExpected(fields)
            assertTrue("$id: 기대 필드가 비었습니다", expected.isNotEmpty())
            for ((key, value) in expected) {
                assertTrue("$id: 필드 $key 가 없습니다 (실제 ${actual.keys})", actual.containsKey(key))
                assertEquals("$id 필드 $key", value, actual[key])
            }
            checked++
        }
        assertTrue("디코드 검증 벡터가 너무 적습니다: $checked", checked >= 30)
    }

    @Test
    fun truncatedBodiesAreRejected() {
        for (vector in vectors()) {
            if (vector.getString("checkKind") != "decode_err") continue
            val id = vector.getString("id")
            val opcode = vector.getInt("opcode")
            val body = VectorSupport.hexToBytes(vector.optString("bodyHex"))
            try {
                VectorSupport.decodeToFields(opcode, body)
                fail("$id: 예외가 나야 합니다 (${vector.optString("decodeExpect")})")
            } catch (_: ProtocolException) {
                // 기대대로 거부
            } catch (e: Exception) {
                fail("$id: ProtocolException 이 아닌 예외 ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    @Test
    fun stringLimitCountsCharactersNotBytes() {
        // 서버 PacketWriter 와 같은 규칙: 512자(UTF-16)까지 허용, 513자 거부.
        PacketWriter().apply { writeString("가".repeat(512)) }
        PacketWriter().apply { writeString("a".repeat(512)) }
        try {
            PacketWriter().apply { writeString("a".repeat(513)) }
            fail("513자는 거부되어야 합니다")
        } catch (_: ProtocolException) {
            // 기대대로
        }
        try {
            PacketWriter().apply { writeString("가".repeat(513)) }
            fail("한글 513자도 거부되어야 합니다")
        } catch (_: ProtocolException) {
            // 기대대로
        }
    }

    @Test
    fun vectorCountsPerGroupAreAsDocumented() {
        val counts = vectors().groupingBy { it.getString("checkKind") }.eachCount()
        assertEquals(18, counts["frame_err"])
        assertEquals(2, counts["two_frames"])
        assertEquals(3, counts["frame_ok_raw"])
        assertEquals(43, counts["decode_ok"])
        assertEquals(14, counts["decode_err"])
        assertEquals(2, counts["encode_err"])
    }
}

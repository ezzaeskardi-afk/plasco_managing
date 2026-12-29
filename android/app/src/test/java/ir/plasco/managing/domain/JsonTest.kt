package ir.plasco.managing.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonTest {

    @Test
    fun `parses objects arrays and primitives`() {
        val value = Json.parse(
            """{"s":"سلام \u0041 \" \\ / \b\f\n\r\t","i":-42,"l":9223372036854775807,"d":1.5e2,"t":true,"f":false,"n":null,"a":[1,"x",{"k":[]}]}""",
        ) as Map<*, *>
        assertEquals("سلام A \" \\ / \b\u000C\n\r\t", value["s"])
        assertEquals(-42L, value["i"])
        assertEquals(Long.MAX_VALUE, value["l"])
        assertEquals(150.0, value["d"])
        assertEquals(true, value["t"])
        assertEquals(false, value["f"])
        assertNull(value["n"])
        val array = value["a"] as List<*>
        assertEquals(1L, array[0])
        assertEquals("x", array[1])
        assertEquals(emptyList<Any?>(), (array[2] as Map<*, *>)["k"])
    }

    @Test
    fun `keeps persian text and decodes surrogate escapes`() {
        val value = Json.parse("""{"fa":"نسخهٔ جدید","emoji":"\uD83D\uDE00"}""") as Map<*, *>
        assertEquals("نسخهٔ جدید", value["fa"])
        assertEquals("\uD83D\uDE00", value["emoji"])
    }

    @Test
    fun `tolerates a leading byte order mark but not stray ones`() {
        val value = Json.parse("\uFEFF{\"a\":1}") as Map<*, *>
        assertEquals(1L, value["a"])
        val stray = try {
            Json.parse("{\uFEFF\"a\":1}")
            false
        } catch (error: Json.ParseException) {
            true
        }
        assertTrue(stray)
    }

    @Test
    fun `rejects malformed json`() {
        listOf(
            "",
            "   ",
            "{",
            "{\"a\":}",
            "{\"a\":1,}",
            "[1,2",
            "{\"a\":01}",
            "{\"a\":1.}",
            "{\"a\":1e}",
            "{\"a\":+1}",
            "{\"a\":\"unterminated}",
            "{\"a\":\"bad\\xescape\"}",
            "{\"a\":\"\\u12\"}",
            "{\"a\":\"line\nbreak\"}",
            "{\"a\":tru}",
            "{} {}",
            "{\"a\":1} trailing",
            "{'a':1}",
            "nul",
        ).forEach { bad ->
            val failed = try {
                Json.parse(bad)
                false
            } catch (error: Json.ParseException) {
                true
            }
            assertTrue("should reject: $bad", failed)
        }
    }

    @Test
    fun `rejects absurd nesting but allows reasonable depth`() {
        val tooDeep = "[".repeat(40) + "]".repeat(40)
        val deepFailed = try {
            Json.parse(tooDeep)
            false
        } catch (error: Json.ParseException) {
            true
        }
        assertTrue(deepFailed)
        val okay = Json.parse("[".repeat(20) + "1" + "]".repeat(20))
        assertTrue(okay is List<*>)
    }
}

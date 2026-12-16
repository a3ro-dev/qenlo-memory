package dev.a3ro.qenlomemory.engine

import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

/** time_window, redact and contradicts against store.py's own answers. */
class StoreParityTest {
    @Test
    fun `time windows match store_py`() {
        val fx = Fixtures.json("time.json")
        val now = fx.getLong("now"); val zone = ZoneId.of(fx.getString("zone"))
        val cases = fx.getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val want = if (c.isNull("window")) null else c.getJSONArray("window").let { it.getLong(0) to it.getLong(1) }
            assertEquals(want, TimeWindow.of(c.getString("q"), now, zone), c.getString("q"))
        }
    }

    @Test
    fun `redact matches store_py`() {
        val cases = Fixtures.json("checks.json").getJSONArray("redact")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONArray(i)
            assertEquals(c.getString(1), Checks.redact(c.getString(0)), c.getString(0))
        }
    }

    @Test
    fun `contradicts matches store_py`() {
        val cases = Fixtures.json("checks.json").getJSONArray("contradicts")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONArray(i)
            assertEquals(c.getString(2), Checks.contradicts(c.getString(0), c.getString(1)), "${c.getString(0)} | ${c.getString(1)}")
        }
    }
}

package com.fanxielab.beaconstat

import com.google.common.truth.Truth.assertThat
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Runs the shared example file against the normaliser; the server and every SDK run the same file. */
@RunWith(RobolectricTestRunner::class)
class NormalisationCasesTest {
    private val fixture: JSONObject by lazy {
        val text = javaClass.classLoader!!.getResourceAsStream("normalisation-cases.json")!!
            .use { it.readBytes().toString(Charsets.UTF_8) }
        JSONObject(text)
    }

    @Test
    fun everyNameCase() {
        val cases = fixture.getJSONArray("names")
        assertThat(cases.length()).isGreaterThan(0)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val input = c.getString("input")
            val expected: NameResult = if (c.has("output") && !c.isNull("output")) {
                NameResult.Ok(c.getString("output"))
            } else {
                NameResult.Dropped(c.getString("reason"))
            }
            assertThat(normaliseName(input)).isEqualTo(expected)
        }
    }

    @Test
    fun everyKeptOutputRenormalisesToItself() {
        val cases = fixture.getJSONArray("names")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            if (!c.has("output") || c.isNull("output")) continue
            val out = c.getString("output")
            assertThat(normaliseName(out)).isEqualTo(NameResult.Ok(out))
        }
    }

    @Test
    fun everyMapCase() {
        val cases = fixture.getJSONArray("maps")
        assertThat(cases.length()).isGreaterThan(0)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val allowed = c.getJSONArray("allowedReserved").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
            val input = c.getJSONObject("input").let { o -> o.keys().asSequence().associateWith { o.getString(it) } }
            val result = normaliseKeyMap(input, { it in allowed }, c.getInt("maxKeys"))
            val output = c.getJSONObject("output").let { o -> o.keys().asSequence().associateWith { o.getString(it) } }
            assertThat(result.values).isEqualTo(output)
            val dropped = c.getJSONArray("dropped").let { a ->
                (0 until a.length()).map { KeyDrop(a.getJSONObject(it).getString("key"), a.getJSONObject(it).getString("reason")) }
            }
            assertThat(result.dropped).isEqualTo(dropped)
            val renamed = c.getJSONArray("renamed").let { a ->
                (0 until a.length()).map { Rename(a.getJSONObject(it).getString("from"), a.getJSONObject(it).getString("to")) }
            }
            assertThat(result.renamed).isEqualTo(renamed)
        }
    }
}

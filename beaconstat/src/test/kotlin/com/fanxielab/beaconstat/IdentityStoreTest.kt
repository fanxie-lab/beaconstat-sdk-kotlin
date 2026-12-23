package com.fanxielab.beaconstat

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class IdentityStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun file() = tmp.root.resolve("sub/identity.json")

    private val full = Identity(
        installId = "11111111-2222-3333-4444-555555555555",
        installDetectedSent = true,
        lastVersionName = "2.4.1",
        lastVersionCode = 3_000_000_000L,
        previousSessionAt = "2026-12-23T10:00:00.000Z",
        optedOut = true,
    )

    private fun write(f: java.io.File, text: String) {
        f.parentFile.mkdirs()
        f.writeText(text)
    }

    @Test fun roundTripsEveryField() {
        val store = IdentityStore(file())
        assertThat(store.save(full)).isTrue()
        assertThat(IdentityStore(file()).load()).isEqualTo(IdentityLoad.Found(full))
    }

    @Test fun roundTripsNullOptionals() {
        val id = Identity("abc", false, null, null, null, false)
        val store = IdentityStore(file())
        assertThat(store.save(id)).isTrue()
        assertThat(store.load()).isEqualTo(IdentityLoad.Found(id))
    }

    @Test fun missingFileIsMissing() {
        assertThat(IdentityStore(file()).load()).isEqualTo(IdentityLoad.Missing)
    }

    @Test fun truncatedFileIsUnreadableNotMissing() {
        val store = IdentityStore(file())
        store.save(full)
        val bytes = file().readBytes()
        file().writeBytes(bytes.copyOf(bytes.size / 2))
        assertThat(store.load()).isEqualTo(IdentityLoad.Unreadable)
    }

    @Test fun emptyFileIsUnreadable() {
        write(file(), "")
        assertThat(IdentityStore(file()).load()).isEqualTo(IdentityLoad.Unreadable)
    }

    @Test fun unknownExtraFieldIsIgnored() {
        write(file(), """{"installId":"abc","futureField":{"x":1},"optedOut":true}""")
        assertThat(IdentityStore(file()).load()).isEqualTo(
            IdentityLoad.Found(Identity("abc", false, null, null, null, true)),
        )
    }

    @Test fun blankInstallIdIsUnreadable() {
        write(file(), """{"installId":"  "}""")
        assertThat(IdentityStore(file()).load()).isEqualTo(IdentityLoad.Unreadable)
    }

    @Test fun missingInstallIdIsUnreadable() {
        write(file(), """{"optedOut":true}""")
        assertThat(IdentityStore(file()).load()).isEqualTo(IdentityLoad.Unreadable)
    }

    @Test fun wrongTypedFieldsAreUnreadable() {
        val bad = listOf(
            """{"installId":5}""",
            """{"installId":"a","optedOut":"yes"}""",
            """{"installId":"a","installDetectedSent":1}""",
            """{"installId":"a","lastVersionName":3}""",
            """{"installId":"a","lastVersionCode":"7"}""",
            """{"installId":"a","lastVersionCode":1.5}""",
            """{"installId":"a","previousSessionAt":false}""",
            """["installId"]""",
        )
        for (json in bad) {
            write(file(), json)
            assertThat(IdentityStore(file()).load()).isEqualTo(IdentityLoad.Unreadable)
        }
    }

    @Test fun jsonNullOptionalsAreNull() {
        write(file(), """{"installId":"a","lastVersionName":null,"lastVersionCode":null,"previousSessionAt":null}""")
        assertThat(IdentityStore(file()).load())
            .isEqualTo(IdentityLoad.Found(Identity("a", false, null, null, null, false)))
    }

    @Test fun savedFileHasSortedKeys() {
        IdentityStore(file()).save(full)
        assertThat(file().readText()).startsWith("""{"installDetectedSent":true,"installId":""")
    }

    @Test fun saveFailsWhenParentIsAFile() {
        tmp.root.resolve("blocker").writeText("x")
        assertThat(IdentityStore(tmp.root.resolve("blocker/identity.json")).save(full)).isFalse()
    }
}

@RunWith(RobolectricTestRunner::class)
class TokenStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun file() = tmp.root.resolve("nb/token")

    @Test fun getIsNullWhenAbsent() { assertThat(TokenStore(file()).get()).isNull() }

    @Test fun setThenGetThenClear() {
        val s = TokenStore(file())
        assertThat(s.set("tok-123")).isTrue()
        assertThat(TokenStore(file()).get()).isEqualTo("tok-123")
        s.clear()
        assertThat(s.get()).isNull()
        s.clear() // clearing twice is harmless
    }

    @Test fun blankFileReadsAsNull() {
        file().parentFile.mkdirs()
        file().writeText("  \n")
        assertThat(TokenStore(file()).get()).isNull()
    }

    @Test fun trailingWhitespaceIsTrimmed() {
        file().parentFile.mkdirs()
        file().writeText("tok\n")
        assertThat(TokenStore(file()).get()).isEqualTo("tok")
    }
}

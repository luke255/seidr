package eu.bradshaw.seidr.update

import eu.bradshaw.seidr.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionsTest {
    private fun code(name: String) = Versions.parse(name)!!.code

    @Test fun `codes put a beta after what came before its release and before the release`() {
        assertEquals(1_170_199L, code("1.17.1"))
        assertEquals(1_170_201L, code("1.17.2-beta.1"))
        assertTrue(code("1.17.1") < code("1.17.2-beta.1"))
        assertTrue(code("1.17.2-beta.1") < code("1.17.2-beta.2"))
        assertTrue(code("1.17.2-beta.98") < code("1.17.2"))
        assertTrue(code("1.17.2") < code("1.18.0-beta.1"))
        // Every new code is above every code of the old scheme (1.17.0 was 11700).
        assertTrue(code("1.17.1") > 11_700)
        assertEquals(code("1.17.1"), code("v1.17.1"))
    }

    @Test fun `names outside the scheme don't parse`() {
        for (bad in listOf("1.17", "1.100.0", "1.17.100", "1.17.2-beta.0", "1.17.2-beta.99", "1.17.2-rc.1", "1.17.2-beta", "nightly")) {
            assertNull(bad, Versions.parse(bad))
        }
    }

    @Test fun `a beta belongs to its release's notes`() {
        assertEquals("1.17.2", Versions.base("1.17.2-beta.3"))
        assertEquals("1.17.2", Versions.base("1.17.2"))
        assertTrue(Versions.isBeta("1.17.2-beta.3"))
        assertFalse(Versions.isBeta("1.17.2"))
    }

    @Test fun `this build's code is what its name says`() {
        assertEquals(BuildConfig.VERSION_CODE.toLong(), code(BuildConfig.VERSION_NAME))
    }

    private fun release(tag: String, draft: Boolean = false, prerelease: Boolean = false, json: Boolean = true) = """
        {"tag_name": "$tag", "draft": $draft, "prerelease": $prerelease, "assets": [
          {"name": "seidr.apk", "browser_download_url": "https://x/$tag/seidr.apk"}
          ${if (json) """, {"name": "version.json", "browser_download_url": "https://x/$tag/version.json"}""" else ""}
        ]}
    """

    @Test fun `the newest release of either kind wins, and only if it's newer than ours`() {
        val list = "[" + listOf(
            release("v1.17.1"), // published after the beta, so listed first
            release("v1.18.0-beta.2", prerelease = true),
            release("v1.18.0-beta.1", prerelease = true),
            release("v1.17.0"),
        ).joinToString(",") + "]"
        assertEquals("https://x/v1.18.0-beta.2/version.json", Versions.newest(list, code("1.17.0")))
        assertEquals("https://x/v1.18.0-beta.2/version.json", Versions.newest(list, code("1.18.0-beta.1")))
        assertNull(Versions.newest(list, code("1.18.0-beta.2")))
        // On a release newer than every beta: nothing, so never down to a beta.
        assertNull(Versions.newest("[" + release("v1.18.0-beta.2", prerelease = true) + "]", code("1.18.0")))
    }

    @Test fun `drafts, odd tags and releases without a version json don't count`() {
        val list = "[" + listOf(
            release("v1.19.0", draft = true),
            release("v1.18.1", json = false),
            release("latest-build"),
            release("v1.18.0"),
        ).joinToString(",") + "]"
        assertEquals("https://x/v1.18.0/version.json", Versions.newest(list, code("1.17.0")))
    }
}

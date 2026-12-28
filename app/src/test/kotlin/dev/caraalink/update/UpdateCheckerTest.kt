package dev.caraalink.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateCheckerTest {
    private val release = """
        {"tag_name":"build-142","name":"MFLink build 142","body":"Automatic build","html_url":"https://github.com/o/r/releases/tag/build-142",
         "assets":[{"name":"MFLink.apk","browser_download_url":"https://x/MFLink.apk"},
                   {"name":"MFLink-full.apk","browser_download_url":"https://x/MFLink-full.apk"}]}
    """.trimIndent()

    @Test
    fun theBuildNumberComesFromTheTag() {
        assertEquals(142, UpdateChecker.tagVersionCode("build-142"))
        assertNull(UpdateChecker.tagVersionCode("v1.3.0"))
        assertNull(UpdateChecker.tagVersionCode("build-"))
    }

    @Test
    fun theNormalBuildGetsTheNormalApkAndTheFullBuildTheFullOne() {
        assertEquals("https://x/MFLink.apk", UpdateChecker.parse(release, full = false)?.apkUrl)
        assertEquals("https://x/MFLink-full.apk", UpdateChecker.parse(release, full = true)?.apkUrl)
        assertEquals(142, UpdateChecker.parse(release, full = false)?.versionCode)
    }

    @Test
    fun aReleaseNotMadeByTheBuildIsIgnored() {
        assertNull(UpdateChecker.parse("""{"tag_name":"v1.3.0","assets":[]}""", full = false))
    }
}

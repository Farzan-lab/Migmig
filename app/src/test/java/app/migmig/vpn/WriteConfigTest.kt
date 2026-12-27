package app.migmig.vpn

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Turns an invite code from the server tool into the app's real core config, for tools/e2e.sh. */
class WriteConfigTest {
    @Test
    fun writeConfig() {
        val code = System.getenv("MIGMIG_CODE") ?: return
        val profile = Profile.fromInvite("کد شما:\n$code\nممنون")
        assertTrue(profile.routes.size >= 2)
        File(System.getenv("MIGMIG_OUT")!!).writeText(CoreConfig.build(profile, 0, 18080, "test", tun = false))
    }
}

package dev.wahha.wtube

import android.content.ComponentName
import android.content.pm.PackageManager
import android.net.Uri
import android.security.NetworkSecurityPolicy
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.wahha.wtube.ui.account.isSignInOrigin
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** No activity, WebView, real cookies or remote traffic are needed for these platform assertions. */
@RunWith(AndroidJUnit4::class)
class PlatformBoundariesDeviceTest {
    @Test
    fun signInUsesOnlyKnownAndroidOrigins() {
        assertTrue(isSignInOrigin(Uri.parse("https://accounts.google.com.ua/accounts/SetSID")))
        assertTrue(isSignInOrigin(Uri.parse("https://www.youtube.com:443/")))
        assertFalse(isSignInOrigin(Uri.parse("http://accounts.google.com/")))
        assertFalse(isSignInOrigin(Uri.parse("https://accounts.google.com:8443/")))
        assertFalse(isSignInOrigin(Uri.parse("https://accounts.google.com.example/")))
    }

    @Test
    @Suppress("DEPRECATION")
    fun privateAndroidComponentsAndCleartextPolicy() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val pm = app.packageManager
        val provider = pm.resolveContentProvider("${app.packageName}.files", PackageManager.GET_META_DATA)
        requireNotNull(provider)
        assertFalse(provider.exported)
        assertTrue(provider.grantUriPermissions)
        for (name in listOf("dev.wahha.wtube.download.DownloadService", "dev.wahha.wtube.dpi.DpiMainService")) {
            assertFalse(pm.getServiceInfo(ComponentName(app, name), 0).exported)
        }
        assertFalse(NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted("www.youtube.com"))
    }
}

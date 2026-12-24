package org.snapseal.nativeapp

import android.system.Os
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AdapterRuntimeDeviceTest {
    @Test fun installedRuntimeMatchesThePackageAndStartsOffline(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val core = ctx.app.engine
        val bytes = Os.sysconf(OsConstants._SC_PAGESIZE)
        val native = File(ctx.applicationInfo.nativeLibraryDir)
        val assets = ctx.assets.list("").orEmpty()
        assertEquals(BuildConfig.BUNDLED_ADAPTER, "extractor.pyz" in assets)
        assertEquals(BuildConfig.BUNDLED_ADAPTER, "libpython.zip" in assets)
        for (binary in listOf("libpython.so", "libqjs.so")) {
            assertEquals(BuildConfig.BUNDLED_ADAPTER, File(native, binary).isFile)
        }
        assertEquals(supportsAdapter(bytes, BuildConfig.BUNDLED_ADAPTER, BuildConfig.ALIGNED_ADAPTER),
            core.hasCompatibility)
        if (core.hasCompatibility) {
            org.junit.Assume.assumeTrue("Adapter disabled in settings", core.compatibility)
            val first = async { core.verifyAdapter() }
            val second = async { core.verifyAdapter() }
            first.await()
            second.await()
        } else {
            assertTrue(runCatching { core.verifyAdapter() }.exceptionOrNull() is IllegalStateException)
        }
    }
}

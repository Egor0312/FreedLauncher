package com.example.freedlauncher

import android.Manifest
import android.view.View
import android.widget.GridView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipFile

/** Real Android window/Activity smoke test, run on API 29 and 34 emulators. */
@RunWith(AndroidJUnit4::class)
class LauncherSmokeTest {
    @get:Rule val locationPermission: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)

    @Test fun homeDrawerAndMediaButtonsAreAvailable() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val controls = activity.findViewById<View>(R.id.rightControls)
                val drawer = activity.findViewById<View>(R.id.appDrawer)
                assertEquals(View.VISIBLE, controls.visibility)
                assertEquals(View.GONE, drawer.visibility)
                for (id in intArrayOf(R.id.btnVolUp, R.id.btnVolMute, R.id.btnVolDown,
                    R.id.btnPrevTrack, R.id.btnPlayPause, R.id.btnNextTrack)) {
                    assertTrue(activity.findViewById<View>(id).isClickable)
                }
                assertTrue(activity.findViewById<View>(R.id.btnAllApps).performClick())
                assertEquals(View.VISIBLE, drawer.visibility)
                assertEquals(View.INVISIBLE, controls.visibility)
                assertTrue(activity.findViewById<View>(R.id.btnDrawerSettings).isClickable)
                assertNotNull(activity.findViewById<GridView>(R.id.appGrid).adapter)
                activity.onBackPressedDispatcher.onBackPressed()
                assertEquals(View.GONE, drawer.visibility)
                assertEquals(View.VISIBLE, controls.visibility)
                activity.onBackPressedDispatcher.onBackPressed()
                assertFalse(activity.isFinishing)
                assertFalse(activity.isDestroyed)
                assertTrue(activity.findViewById<View>(R.id.btnPlayPause).performLongClick())
            }
        }
    }

    @Test fun volumeOverlayIsTemporaryAndDoesNotCoverDrawer() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val overlay = activity.findViewById<View>(R.id.volumeOverlay)
                assertEquals(View.GONE, overlay.visibility)
                assertNotNull(activity.findViewById<View>(R.id.nowPlayingCard))
                assertTrue(activity.findViewById<View>(R.id.btnVolUp).performClick())
                assertEquals(View.VISIBLE, overlay.visibility)
            }
            // Wait off the UI thread so the actual hide timer can run.
            Thread.sleep(3450L)
            scenario.onActivity { activity ->
                assertEquals(View.GONE, activity.findViewById<View>(R.id.volumeOverlay).visibility)
                assertTrue(activity.findViewById<View>(R.id.btnVolDown).performClick())
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.volumeOverlay).visibility)
                activity.findViewById<View>(R.id.btnAllApps).performClick()
                assertEquals(View.GONE, activity.findViewById<View>(R.id.volumeOverlay).visibility)
            }
        }
    }

    @Test fun originalAppearanceRemainsDefaultAndNightIsOptIn() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = ctx.getSharedPreferences("FreedLauncherPrefs", android.content.Context.MODE_PRIVATE)
        val old = prefs.getString("night_appearance", null)
        try {
            prefs.edit().remove("night_appearance").commit()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    assertEquals(null, activity.findViewById<View>(R.id.rootLayout).backgroundTintList)
                }
                prefs.edit().putString("night_appearance", "night").commit()
                scenario.recreate()
                scenario.onActivity { activity ->
                    assertNotNull(activity.findViewById<View>(R.id.rootLayout).backgroundTintList)
                    assertTrue(activity.findViewById<View>(R.id.btnVolUp).isClickable)
                }
            }
        } finally {
            if (old == null) prefs.edit().remove("night_appearance").commit()
            else prefs.edit().putString("night_appearance", old).commit()
        }
    }

    @Test fun exportsInstalledTestApkWithReportToLocalArchive() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val testPackage = instrumentation.context.packageName
        val output = File.createTempFile("apk-export-test", ".zip", context.cacheDir)
        try {
            val result = ApkExporter(context).export(setOf(testPackage), output.outputStream(), { false }) { _, _, _ -> }
            assertEquals(1, result.complete)
            ZipFile(output).use { zip ->
                assertTrue(zip.getEntry("apks/$testPackage/base.apk").size > 0)
                assertNotNull(zip.getEntry("report.json"))
            }
        } finally {
            output.delete()
        }
    }
}

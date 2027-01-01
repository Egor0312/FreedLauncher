package com.example.freedlauncher

import android.Manifest
import android.view.View
import android.widget.GridView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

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
                assertNotNull(activity.findViewById<GridView>(R.id.appGrid).adapter)
                assertTrue(activity.findViewById<View>(R.id.btnDrawerBack).performClick())
                assertEquals(View.GONE, drawer.visibility)
                assertEquals(View.VISIBLE, controls.visibility)
                assertTrue(activity.findViewById<View>(R.id.btnPlayPause).performLongClick())
            }
        }
    }
}

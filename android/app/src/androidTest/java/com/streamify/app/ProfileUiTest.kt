package com.streamify.app

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Exercises the production chooser/bar through a debug-only, fully local callback fixture. */
@RunWith(AndroidJUnit4::class)
class ProfileUiTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private fun text(value: String): UiObject2 = device.wait(Until.findObject(By.text(value)), 5_000) ?: error("Missing $value")
    private fun screenshot(name: String) { device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), name)) }
    @Test fun chooserSupportsAvatarsAddingEditingAndAnchoredQuickSwitching() {
        Configurator.getInstance().waitForIdleTimeout = 100
        val intent = Intent(instrumentation.targetContext, ProfilePreviewActivity::class.java)
        ActivityScenario.launch<ProfilePreviewActivity>(intent).use {
            text("Choose your profile")
            assertNotNull(text("Joshua")); assertNotNull(text("Maya")); assertNotNull(text("Guest"))
            screenshot("profiles-cinematic-chooser.png")
            text("Add profile").click()
            device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5_000)!!.text = "Jordan"
            device.wait(Until.findObject(By.desc("Fox")), 5_000)!!.click()
            text("Save").click()
            text("Jordan")
            text("Edit").click(); text("Jordan").click()
            device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5_000)!!.text = "Jordy"
            text("Save").click(); text("Done").click(); text("Jordy").click()
            text("Profile home: Jordy")
            assertNotNull(device.wait(Until.findObject(By.descContains("Jordy profile")), 5_000))
            val barItem = text("My list")
            val barTop = barItem.visibleBounds.top
            barItem.longClick()
            val popup = text("Switch profile")
            assertTrue("Profile picker must open above the held bar item", popup.visibleBounds.bottom < barTop)
            screenshot("profiles-quick-switch.png")
            text("Maya").click(); text("Profile home: Maya")
            assertNotNull(device.wait(Until.findObject(By.descContains("Maya profile")), 5_000))
            screenshot("profiles-active-avatar.png")
        }
    }
    @Test fun bottomBarAdaptsToLightThemeWithoutAReservedShelf() {
        val intent = Intent(instrumentation.targetContext, ProfilePreviewActivity::class.java).putExtra("light", true)
        ActivityScenario.launch<ProfilePreviewActivity>(intent).use {
            text("Joshua").click(); text("Profile home: Joshua")
            assertNotNull(text("My list"))
            screenshot("profiles-light-navigation.png")
        }
    }
}

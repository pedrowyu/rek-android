package com.poise.android.rek

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Renders the main screen in a few states for design review (CI artifact "rek-screens"). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "pt-rBR-w393dp-h1600dp-xxhdpi")
class ScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<RekActivity>()

    @Before fun only() {
        assumeTrue(System.getProperty("rek.screens") == "true")
        MicService.state.value = ProbeState()
    }

    private fun shot(name: String) { compose.waitForIdle(); compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png") }

    private fun open(vararg titles: String) = titles.forEach { t ->
        runCatching { compose.onNode(hasText(t) and hasClickAction()).performClick() }
            .recoverCatching { compose.onAllNodesWithText(t, substring = true).onFirst().performClick() }
    }

    @Test fun a_home() {
        compose.onNodeWithText("Galeria").assertExists()
        compose.onNodeWithText("Ajustes").assertExists()
        compose.onNodeWithText("Nova gravação").assertExists()
        shot("01_home")
    }

    @Test fun b_settings() {
        open("Gravação")
        open("Calls (Shizuku)", "Volumes")
        shot("02_settings")
    }

    @Test fun f_gallery() {
        open("Galeria")
        shot("06_gallery")
    }

    @Test fun g_saving() {
        MicService.state.value = ProbeState(active = true, finalizing = true, seconds = 3725, saveProgress = 0.42f, message = "Finalizing")
        shot("07_saving")
    }

    @Test fun e_diagnostics() {
        open("Ajustes")
        compose.onAllNodesWithText("Diagnóstico", substring = true).onFirst().performScrollTo().performClick()
        shot("05_diagnostics")
    }

    @Test fun h_recordingOnlyNavigation() {
        compose.onNodeWithText("Live").assertDoesNotExist()
        compose.onNodeWithText("Studio").assertDoesNotExist()
        open("Gravação")
        compose.onNodeWithText("Studio").assertDoesNotExist()
        shot("08_recording")
    }

    @Test fun c_recording() {
        MicService.state.value = ProbeState(active = true, seconds = 754, inputDb = -18f, outputDb = -16f, playbackDb = -22f,
            hasMic = true, hasPlayback = true, screenReady = true, inCall = true, shizuku = "mic + call", micSource = "SHIZUKU",
            message = "Recording", micStatus = "Capturing via Shizuku")
        shot("03_recording")
    }

    @Test fun d_result() {
        val v = File.createTempFile("rek", ".mp4")
        MicService.state.value = ProbeState(seconds = 1312, message = "Saved", video = v, raw = v, treated = v, internal = v,
            galleryUri = "content://media/external/video/media/1", galleryStatus = "saved", report = "report")
        shot("04_result")
    }
}

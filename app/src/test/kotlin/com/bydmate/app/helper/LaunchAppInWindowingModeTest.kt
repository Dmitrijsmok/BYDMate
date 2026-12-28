package com.bydmate.app.helper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The launch of the app sets: exactly the command verified on a DiLink 3.0, nothing around it. */
class LaunchAppInWindowingModeTest {

    private val scripts = mutableListOf<Pair<String, List<String>>>()

    private fun run(
        pkg: String = "com.zhiliaoapp.musically",
        mode: Int = 3,
        component: String? = "com.zhiliaoapp.musically/com.ss.android.ugc.aweme.splash.SplashActivity",
        output: String = "Starting: Intent { cmp=... }",
        /** null: the app is not running; true: its task was moved; false: the firmware refused. */
        dock: Boolean? = null,
    ) = launchAppInWindowingModeCore(
        pkg, mode, { component }, { script, args -> scripts += script to args; output },
        dockRunning = { p -> docked += p; dock == true },
    )

    private val docked = mutableListOf<String>()

    @Test fun `the split launch is one am start with the windowing mode and the component`() {
        assertTrue(run())
        assertEquals(
            listOf("am start --windowingMode 3 -n \"\$1\"" to
                listOf("com.zhiliaoapp.musically/com.ss.android.ugc.aweme.splash.SplashActivity")),
            scripts,
        )
    }

    @Test fun `an am error is a failed launch`() {
        assertFalse(run(output = "Error: Activity class does not exist"))
    }

    @Test fun `no component means no launch and no fallback command`() {
        assertFalse(run(component = null))
        assertTrue(scripts.isEmpty())
    }

    @Test fun `a package that is not a package name never reaches the shell`() {
        assertFalse(run(pkg = "x; reboot"))
        assertTrue(scripts.isEmpty())
    }

    @Test fun `a windowing mode outside the known range never reaches the shell`() {
        assertFalse(run(mode = 0))
        assertFalse(run(mode = 7))
        assertTrue(scripts.isEmpty())
    }

    @Test fun `a left app that is already running is moved into the split by task id, not started`() {
        assertTrue(run(dock = true))
        assertEquals(listOf("com.zhiliaoapp.musically"), docked)
        assertTrue(scripts.isEmpty())
    }

    @Test fun `a task the firmware refuses to move falls back to the am start`() {
        assertTrue(run(dock = false))
        assertEquals(1, scripts.size)
    }

    @Test fun `an app that is not running is started with the windowing mode`() {
        assertTrue(run(dock = null))
        assertEquals(1, scripts.size)
    }

    @Test fun `only the split launch moves a running task`() {
        assertTrue(run(mode = 5, dock = true))
        assertTrue(docked.isEmpty())
        assertEquals(1, scripts.size)
    }

    @Test fun `a package that is not a package name is never moved either`() {
        assertFalse(run(pkg = "x; reboot", dock = true))
        assertTrue(docked.isEmpty())
    }

    private val steps = mutableListOf<String>()

    private fun retry(attempt: Int, pkg: String = "ru.yandex.music", redockFails: Boolean = false, closeFails: Boolean = false) =
        retrySplitPrimaryCore(
            pkg, attempt,
            redock = { steps += "redock"; check(!redockFails) },
            closeTask = { steps += "close"; check(!closeFails) },
            start = { steps += "start"; true },
        )

    @Test fun `the first retry moves the running task again without starting the app`() {
        assertTrue(retry(1))
        assertEquals(listOf("redock"), steps)
    }

    @Test fun `a task that cannot be moved again is started`() {
        assertTrue(retry(1, redockFails = true))
        assertEquals(listOf("redock", "start"), steps)
    }

    @Test fun `the second retry closes the task and starts the app anew`() {
        assertTrue(retry(2))
        assertEquals(listOf("close", "start"), steps)
    }

    @Test fun `an app without a task is started by the second retry too`() {
        assertTrue(retry(2, closeFails = true))
        assertEquals(listOf("close", "start"), steps)
    }

    @Test fun `a retry never touches a package that is not a package name`() {
        assertFalse(retry(1, pkg = "x; reboot"))
        assertFalse(retry(2, pkg = "x; reboot"))
        assertTrue(steps.isEmpty())
    }
}

package com.callagent.gateway

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootShellBoundedExecutorTest {
    @Test
    fun baselineFreshCommandReturnsOnlyItsOwnOutput() {
        val process = FakeProcess("SNAPSHOT_EXIT=0", completes = true)
        val executor = BoundedRootExecutor { process }

        assertEquals("SNAPSHOT_EXIT=0", executor.execForOutput("snapshot", 1))
        assertFalse(process.destroyed)
    }

    @Test
    fun timedOutCommandIsDestroyedAndDoesNotBlockOrContaminateRestore() {
        val hungDisable = FakeProcess("DISABLE_EXIT=0", completes = false)
        val restore = FakeProcess("RESTORE_EXIT=0\nREADBACK_EXIT=0", completes = true)
        val commands = mutableListOf<String>()
        val processes = ArrayDeque(listOf(hungDisable, restore))
        val executor = BoundedRootExecutor { command ->
            commands += command
            processes.removeFirst()
        }

        assertEquals("", executor.execForOutput("disable", 1))
        assertTrue(hungDisable.destroyed)
        assertTrue(hungDisable.streamsClosed)
        assertEquals("RESTORE_EXIT=0\nREADBACK_EXIT=0", executor.execForOutput("restore", 1))
        assertEquals(listOf("disable", "restore"), commands)
        assertFalse(restore.destroyed)
    }

    @Test
    fun rootDenialAndNonzeroExitAreFailuresEvenWhenTheyPrintOutput() {
        val denied = FakeProcess("OK", completes = true, exitCode = 1)
        val executor = BoundedRootExecutor { denied }

        val result = executor.exec("mute", 1)

        assertFalse(result.succeeded)
        assertEquals("OK", result.output)
    }

    private class FakeProcess(output: String, private val completes: Boolean, private val exitCode: Int = 0) : Process() {
        private val input = ClosingInput(output.toByteArray())
        private val stdout = ClosingOutput()
        private val stderr = ClosingInput(ByteArray(0))
        var destroyed = false
        val streamsClosed get() = input.closed && stdout.closed && stderr.closed

        override fun getOutputStream(): OutputStream = stdout
        override fun getInputStream(): InputStream = input
        override fun getErrorStream(): InputStream = stderr
        override fun waitFor(): Int = if (completes) exitCode else throw IllegalStateException("hung")
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = completes
        override fun exitValue(): Int = if (completes) exitCode else throw IllegalThreadStateException()
        override fun destroy() { destroyed = true }
        override fun destroyForcibly(): Process {
            destroyed = true
            return this
        }
        override fun isAlive(): Boolean = !completes && !destroyed
    }

    private class ClosingInput(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var closed = false
        override fun close() {
            closed = true
            super.close()
        }
    }

    private class ClosingOutput : ByteArrayOutputStream() {
        var closed = false
        override fun close() {
            closed = true
            super.close()
        }
    }
}

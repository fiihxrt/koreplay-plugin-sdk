package com.github.tvbox.osc.mobile.ext.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class MetricsReaderTest {
    private fun sample(vararg lines: String, kernel: String = "Linux") = parseServerMetrics(
        (listOf("login banner", "SSH_METRICS_BEGIN", "kernel=$kernel", "host=edge") + lines + "SSH_METRICS_END")
            .joinToString("\n"), 42L,
    )

    @Test fun linuxValuesKeepKernelUnitsAndLoadWindows() {
        val metrics = sample("MemTotal:  8388608 kB", "MemFree: 512 kB", "MemAvailable:\t2097152 kB",
            "uptime=90061.99 240000.00", "load=2.08 1.50 0.96 1/308 3850")
        assertEquals(42L, metrics.sampledAtMillis)
        assertEquals("edge", metrics.hostname)
        assertEquals(8L shl 30, metrics.memoryTotalBytes)
        assertEquals(2L shl 30, metrics.memoryAvailableBytes)
        assertEquals(0.75, metrics.memoryUsedFraction!!, 0.0)
        assertEquals(90061L, metrics.uptimeSeconds)
        assertEquals(listOf(2.08, 1.50, 0.96), metrics.loadAverages)
    }

    @Test fun missingOrInvalidMemoryDoesNotFabricateUsage() {
        assertNull(sample("MemTotal: 2048 kB", "MemFree: 1024 kB").memoryUsedFraction)
        assertNull(sample("MemTotal: 1 MB").memoryTotalBytes)
        assertNull(sample("MemTotal: ${Long.MAX_VALUE} kB").memoryTotalBytes)
        assertNull(sample("MemTotal: 0 kB").memoryTotalBytes)
        assertNull(sample("MemAvailable: -1 kB").memoryAvailableBytes)
        assertNull(sample("MemTotal: 1024 kB", "MemAvailable: 1025 kB").memoryUsedFraction)
        assertEquals(1.0, sample("MemTotal: 10 kB", "MemAvailable: 0 kB").memoryUsedFraction!!, 0.0)
    }

    @Test fun unavailableMetricsAreIndependent() {
        val metrics = sample("uptime=-1", "load=1.0 NaN 2.0", "MemAvailable: 123 kB")
        assertNull(metrics.uptimeSeconds)
        assertNull(metrics.loadAverages)
        assertNull(metrics.memoryUsedFraction)
        assertEquals(123L * 1024, metrics.memoryAvailableBytes)
        assertNull(sample("load=1.0 2.0").loadAverages)
    }

    @Test fun aggregateCpuDeltasExcludeIdleWaitAndDoNotDoubleCountGuests() {
        val metrics = sample("cpu1=cpu  10 0 10 100 5 0 0 0 2 0", "cpu2=cpu  30 2 20 150 15 2 3 3 14 1")
        assertEquals(0.4, metrics.cpuUsedFraction!!, 0.000001)
        assertEquals(0.0, sample("cpu1=cpu 1 2 3 4", "cpu2=cpu 1 2 3 5").cpuUsedFraction!!, 0.0)
        assertEquals(1.0, sample("cpu1=cpu 1 2 3 4", "cpu2=cpu 2 2 3 4").cpuUsedFraction!!, 0.0)
    }

    @Test fun rejectsInvalidCpuSamplesAndCounterResets() {
        val first = "cpu1=cpu 100 0 10 20 4"
        for (second in listOf("cpu 100 0 10 20 4", "cpu 101 0 10 21 3", "cpu 90 0 10 50 4",
            "cpu 101 0 -1 20 4", "cpu 101 x 10 20 4", "cpu 101 0 10 20", "cpu0 101 0 10 20 4")) {
            assertNull(second, sample(first, "cpu2=$second").cpuUsedFraction)
        }
        assertNull(sample(first).cpuUsedFraction)
        val max = Long.MAX_VALUE
        assertEquals(0.75, sample("cpu1=cpu 0 0 0 0", "cpu2=cpu $max $max $max $max").cpuUsedFraction!!, 0.0)
    }

    @Test fun rootFilesystemKeepsReportedCapacityAndAvailableBlocks() {
        val header = "Filesystem 1024-blocks Used Available Capacity Mounted on"
        val disk = sample("root_disk", header, "/dev/root volume  100000 50000 45000 53% /").rootDisk
        assertEquals(RootDiskMetrics(102400000, 51200000, 46080000, 53), disk)
        for (row in listOf("fs 100 1 98 2% /home", "fs 100 -1 99 1% /", "fs 100 2 98 120% /",
            "fs ${Long.MAX_VALUE} 2 98 2% /", "fs 100 2 98 2 /", "")) {
            assertNull(row, sample("root_disk", header, row).rootDisk)
        }
    }

    @Test fun nonLinuxOrUnknownSystemReturnsIdentityAlone() {
        for (kernel in listOf("FreeBSD", "")) {
            val metrics = sample("MemTotal: 128 kB", "uptime=10", "load=1 2 3", "cpu1=cpu 0 1 2 3",
                "cpu2=cpu 1 2 3 4", "root_disk", "header", "fs 100 10 90 10% /", kernel = kernel)
            assertEquals(kernel.ifEmpty { null }, metrics.kernelName)
            assertEquals("edge", metrics.hostname)
            assertNull(metrics.memoryTotalBytes)
            assertNull(metrics.uptimeSeconds)
            assertNull(metrics.loadAverages)
            assertNull(metrics.cpuUsedFraction)
            assertNull(metrics.rootDisk)
        }
    }

    @Test fun restrictedOrTruncatedExecIsAnError() {
        for (output in listOf("This service allows sftp connections only.", "SSH_METRICS_BEGIN\nkernel=Linux",
            "host=edge\nSSH_METRICS_END")) {
            assertThrows(IOException::class.java) { parseServerMetrics(output, 42) }
        }
    }
}

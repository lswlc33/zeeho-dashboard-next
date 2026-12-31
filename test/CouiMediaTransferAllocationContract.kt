package io.github.lswlc33.zeehowebnext

import android.content.Context
import com.sun.management.ThreadMXBean
import java.io.File
import java.io.RandomAccessFile
import java.lang.management.ManagementFactory
import java.nio.file.Files
import kotlinx.coroutines.runBlocking

/** Real production inspectFile: allocation proves rejection happens before a full-file read. */
fun main() = runBlocking {
    val directory = Files.createTempDirectory("coui-media-transfer-allocation-").toFile()
    try {
        val context = Context()
        val warmup = File(directory, "warmup.m4a").apply { writeBytes(ByteArray(16)) }
        repeat(8) { check(CouiMediaTransfer.inspectFile(context, warmup) == null) }
        val oversizedPath = File(directory, "synthetic-oversized.m4a")
        val size = 8L * 1024 * 1024
        RandomAccessFile(oversizedPath, "rw").use { it.setLength(size) }
        val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean
        check(bean.isThreadAllocatedMemorySupported) { "JDK thread allocation accounting is required" }
        bean.isThreadAllocatedMemoryEnabled = true
        var measuredThread = 0L
        var allocatedBefore = 0L
        val oversized = object : File(oversizedPath.path) {
            override fun length(): Long {
                measuredThread = Thread.currentThread().id
                allocatedBefore = bean.getThreadAllocatedBytes(measuredThread)
                return super.length()
            }
        }
        val result = CouiMediaTransfer.inspectFile(context, oversized)
        check(measuredThread != 0L) { "File length preflight was not observed" }
        val allocated = bean.getThreadAllocatedBytes(measuredThread) - allocatedBefore
        check(result == null)
        check(oversizedPath.exists() && oversizedPath.length() == size) { "Inspection must preserve the supplied file" }
        println("MEASURE production inspectFile: syntheticFileBytes=$size allocatedBytes=$allocated budgetBytes=2000000")
        check(allocated < 2_000_000L) {
            "UNBOUNDED_FILE_READ: inspectFile allocated $allocated bytes for a rejected $size-byte file"
        }
        println("PASS production oversized rejection avoids allocation proportional to file size")
    } finally {
        check(directory.name.startsWith("coui-media-transfer-allocation-"))
        directory.deleteRecursively()
    }
}

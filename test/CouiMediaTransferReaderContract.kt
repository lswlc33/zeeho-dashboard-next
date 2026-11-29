package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.media.MediaMetadataRetriever as Metadata
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import kotlinx.coroutines.runBlocking

private const val LIMIT = 200_000

private class ReportedFile(path: String, val regular: Boolean = true, val reportedLength: Long = 1) : File(path) {
    var pathCalls = 0
    var lengthCalls = 0
    override fun isFile(): Boolean = regular
    override fun length(): Long { lengthCalls++; return reportedLength }
    override fun getPath(): String { pathCalls++; return super.getPath() }
}

/** Generates bytes lazily; unknown/misleading available() must never affect the hard cap. */
private class SyntheticInput(
    val size: Long,
    val chunk: Int = Int.MAX_VALUE,
    val availableHint: Int = 0,
    val failAt: Long = Long.MAX_VALUE,
    val failClose: Boolean = false,
) : InputStream() {
    var consumed = 0L
    var closes = 0
    var largestRequest = 0
    override fun available(): Int = availableHint
    override fun read(): Int = error("Bounded reader should use chunks")
    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        check(length > 0)
        largestRequest = maxOf(largestRequest, length)
        if (consumed >= failAt) throw IOException("SYNTHETIC_READ_FAILURE")
        if (consumed == size) return -1
        val count = minOf(length.toLong(), chunk.toLong(), size - consumed, failAt - consumed).toInt()
        bytes.fill(0x35.toByte(), offset, offset + count)
        consumed += count
        return count
    }
    override fun close() { closes++; if (failClose) throw IOException("SYNTHETIC_CLOSE_FAILURE") }
}

private fun readerContract() {
    var refused = 0
    for (regular in listOf(false, true)) for (length in listOf(-1L, 0L, 200_001L, Long.MAX_VALUE)) {
        val file = ReportedFile("synthetic-invalid", regular, length)
        var opened = 0
        check(readMediaAudioFile(file) { opened++; error("MUST_NOT_OPEN") } == null)
        check(opened == 0 && file.pathCalls == 0)
        if (!regular) check(file.lengthCalls == 0)
        refused++
    }
    println("PASS reader preflight: $refused invalid kind/length combinations refused before open")

    val metadata = ReportedFile("synthetic-stream", reportedLength = 1L)
    val exact = SyntheticInput(LIMIT.toLong())
    check(readMediaAudioFile(metadata) { exact }!!.size == LIMIT)
    check(exact.consumed == LIMIT.toLong() && exact.closes == 1 && exact.largestRequest <= 8192)
    val oneOver = SyntheticInput(LIMIT + 1L)
    check(runCatching { readMediaAudioFile(metadata) { oneOver } }.exceptionOrNull()?.message == "INPUT_TOO_LARGE")
    check(oneOver.consumed == LIMIT + 1L && oneOver.closes == 1)
    for (hint in listOf(0, Int.MAX_VALUE)) {
        val endless = SyntheticInput(Long.MAX_VALUE, availableHint = hint)
        check(runCatching { readMediaAudioFile(metadata) { endless } }.exceptionOrNull()?.message == "INPUT_TOO_LARGE")
        check(endless.consumed == LIMIT + 1L && endless.closes == 1)
    }
    val chunks = SyntheticInput(37, chunk = 3)
    check(readMediaAudioFile(metadata) { chunks }!!.size == 37 && chunks.closes == 1)
    val empty = SyntheticInput(0)
    check(readMediaAudioFile(metadata) { empty }!!.isEmpty() && empty.closes == 1)
    println("PASS reader boundaries: exact=200000 accepted; 200001/unknown/endless/lying-length read at most 200001 bytes")

    for (failureOffset in listOf(0L, 8201L)) {
        val failure = SyntheticInput(Long.MAX_VALUE, failAt = failureOffset)
        check(runCatching { readMediaAudioFile(metadata) { failure } }.exceptionOrNull()?.message == "SYNTHETIC_READ_FAILURE")
        check(failure.closes == 1 && failure.consumed == failureOffset)
    }
    val closeFailure = SyntheticInput(16, failClose = true)
    check(runCatching { readMediaAudioFile(metadata) { closeFailure } }.exceptionOrNull()?.message == "SYNTHETIC_CLOSE_FAILURE")
    check(closeFailure.closes == 1)
    val bothFail = SyntheticInput(100, failAt = 0, failClose = true)
    val error = runCatching { readMediaAudioFile(metadata) { bothFail } }.exceptionOrNull()!!
    check(error.message == "SYNTHETIC_READ_FAILURE" && error.suppressed.single().message == "SYNTHETIC_CLOSE_FAILURE")
    check(bothFail.closes == 1)
    check(runCatching { readMediaAudioFile(metadata) { throw IOException("SYNTHETIC_OPEN_FAILURE") } }.isFailure)
    println("PASS reader failures: open/read/close fail closed; acquired streams close exactly once, including suppressed close errors")
}

private fun audioBytes(size: Int): ByteArray = ByteArray(size).apply {
    "ftyp".toByteArray().copyInto(this, destinationOffset = 4)
}

fun main() = runBlocking {
    readerContract()
    val directory = Files.createTempDirectory("coui-media-transfer-reader-").toFile()
    try {
        val context = Context()
        val exact = File(directory, "synthetic recording.m4a").apply { writeBytes(audioBytes(LIMIT)) }
        Metadata.reset()
        val valid = CouiMediaTransfer.inspectFile(context, exact)!!
        check(valid.first.valid && valid.first.bytes == LIMIT.toLong() && valid.first.durationMs == 1000L)
        check(valid.first.fileName == exact.name && valid.second.fileName == exact.name)
        check(valid.first.uri.value == exact.toURI().toString())
        check(valid.second.bytes.contentEquals(audioBytes(LIMIT)))
        check(valid.second.mime == "audio/mp4" && valid.second.sha256 == valid.second.bytes.sha256Hex())
        check(Metadata.sourceCalls == 1 && Metadata.released == 1)

        val oversized = File(directory, "synthetic-over.m4a").apply { writeBytes(audioBytes(LIMIT + 1)) }
        for (file in listOf(File(directory, "missing"), directory, File(directory, "empty").apply { writeBytes(byteArrayOf()) }, oversized)) {
            Metadata.reset()
            var opens = 0
            check(readMediaAudioFile(file) { opens++; error("MUST_NOT_OPEN") } == null)
            check(CouiMediaTransfer.inspectFile(context, file) == null)
            check(opens == 0 && Metadata.sourceCalls == 0 && Metadata.released == 0)
        }
        println("PASS production inspectFile: exact200000 bytes/name/hash/URI preserved; missing/directory/empty/200001 refused before FileInputStream")

        val understated = ReportedFile(oversized.path, reportedLength = 1)
        Metadata.reset()
        check(CouiMediaTransfer.inspectFile(context, understated) == null && Metadata.sourceCalls == 0)
        check(understated.pathCalls > 0 && oversized.length() == LIMIT + 1L)
        val missingAfterCheck = ReportedFile(File(directory, "disappeared").path)
        check(CouiMediaTransfer.inspectFile(context, missingAfterCheck) == null)
        for (throwLength in listOf(false, true)) {
            val failure = object : File(exact.path) {
                override fun isFile(): Boolean { if (!throwLength) throw SecurityException("SYNTHETIC_STAT_FAILURE"); return true }
                override fun length(): Long = throw SecurityException("SYNTHETIC_LENGTH_FAILURE")
                override fun getPath(): String = error("MUST_NOT_OPEN")
            }
            check(CouiMediaTransfer.inspectFile(context, failure) == null)
        }
        println("PASS production inspectFile: lying length, disappeared input, stat/length exceptions return null")

        val wrongMagic = File(directory, "wrong-magic.m4a").apply { writeBytes(ByteArray(20)) }
        Metadata.reset()
        check(CouiMediaTransfer.inspectFile(context, wrongMagic) == null && Metadata.sourceCalls == 0)
        for (duration in listOf(null, "not-a-duration", "-1", "0", "60001")) {
            Metadata.reset(); Metadata.duration = duration
            check(CouiMediaTransfer.inspectFile(context, exact) == null)
            check(Metadata.sourceCalls == 1 && Metadata.released == 1)
        }
        Metadata.reset(); Metadata.duration = "60000"
        check(CouiMediaTransfer.inspectFile(context, exact)!!.first.durationMs == 60000L && Metadata.released == 1)
        Metadata.reset(); Metadata.failSource = true
        check(CouiMediaTransfer.inspectFile(context, exact) == null && Metadata.released == 1)
        Metadata.reset(); Metadata.failExtract = true
        check(CouiMediaTransfer.inspectFile(context, exact) == null && Metadata.released == 1)
        Metadata.reset(); Metadata.failRelease = true
        check(CouiMediaTransfer.inspectFile(context, exact) != null && Metadata.released == 1)
        check(exact.exists() && exact.length() == LIMIT.toLong() && oversized.exists() && oversized.length() == LIMIT + 1L)
        println("PASS existing validation: production magic, duration 1..60000, metadata failures/release and supplied-file preservation")
    } finally {
        check(directory.name.startsWith("coui-media-transfer-reader-"))
        directory.deleteRecursively()
    }
}

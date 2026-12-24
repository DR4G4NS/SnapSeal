package org.snapseal.nativeapp

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrivateCheckpointTest {
    @get:Rule val temporary = TemporaryFolder()
    private val id = UUID.randomUUID().toString()
    private val dir by lazy { temporary.newFolder("transfers", id) }
    private val key by lazy { generate() }
    private fun generate() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun checkpoint(
        identity: String = id, wrapper: SecretKey = key, space: () -> Long = { 100_000_000 },
        sync: (File) -> Unit = {}
    ) = PrivateCheckpoint(dir, CheckpointStreams(identity) { wrapper }, space, sync)

    private val sample = ByteArray(1_300_023) { (it % 241).toByte() }
    private val validator = "2000000\n\"a-test-validator\""
    private fun writeFiles() {
        File(dir, "video.mp4.part").writeBytes(sample)
        File(dir, "video.validator").writeText(validator)
        File(dir, "empty").writeBytes(byteArrayOf())
    }
    private fun checkFiles() {
        assertArrayEquals(sample, File(dir, "video.mp4.part").readBytes())
        assertEquals(validator, File(dir, "video.validator").readText())
        assertTrue(File(dir, "empty").isFile)
        assertEquals(0L, File(dir, "empty").length())
    }
    private fun archive() = dir.listFiles()!!.single().also {
        assertTrue(it.isFile && it.length() > 40)
    }

    @Test fun emptyAndLegacyTransfersRequireNoSetupToStart() {
        val plain = PrivateCheckpoint(dir, CheckpointStreams(id) { error("No key needed") }, sync = {})
        plain.restore()
        plain.seal()
        assertTrue(dir.listFiles()!!.isEmpty())
        writeFiles()
        plain.restore()
        checkFiles()
    }

    @Test fun authenticatedRoundTripIncludesJournalsAndEmptyFiles() {
        writeFiles()
        checkpoint().seal()
        val first = archive().readBytes()
        val view = first.toString(Charsets.ISO_8859_1)
        assertFalse(view.contains("video.mp4.part"))
        assertFalse(view.contains(validator))
        checkpoint().seal()
        assertArrayEquals(first, archive().readBytes())
        checkpoint().restore()
        checkFiles()
        assertEquals(3, dir.listFiles()!!.size)
        checkpoint().seal()
        assertFalse(first.contentEquals(archive().readBytes()))
    }

    @Test fun sparseRangeLanesDoNotTurnIntoAFullyAllocatedTemporaryFile() {
        val data = File(dir, "video.ranges.part")
        RandomAccessFile(data, "rw").use { out ->
            out.write("first".toByteArray())
            out.seek(8_000_013L)
            out.write("second".toByteArray())
            out.setLength(9_000_007L)
        }
        val original = data.readBytes()
        File(dir, "video.ranges").writeText("12000000\n\"strong\"\n5\n0\n19")
        checkpoint().seal()
        assertTrue(archive().length() < 512_000)
        checkpoint().restore()
        assertArrayEquals(original, data.readBytes())
        assertEquals("19", File(dir, "video.ranges").readLines().last())
    }

    @Test fun changingTheJobOrWrappingKeyDoesNotExposeAnyFile() {
        writeFiles()
        checkpoint().seal()
        val original = archive().readBytes()
        for (wrong in listOf(checkpoint(UUID.randomUUID().toString()), checkpoint(wrapper = generate()))) {
            assertTrue(runCatching { wrong.restore() }.isFailure)
            assertArrayEquals(original, archive().readBytes())
        }
        checkpoint().restore()
        checkFiles()
    }

    @Test fun lateTruncationOrCorruptionCannotPublishPartOfAnArchive() {
        writeFiles()
        checkpoint().seal()
        val file = archive()
        val original = file.readBytes()
        for (bad in listOf(original.copyOf(50), original.copyOf(original.size - 1),
                original.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() })) {
            file.writeBytes(bad)
            assertTrue(runCatching { checkpoint().restore() }.isFailure)
            assertArrayEquals(bad, archive().readBytes())
        }
        file.writeBytes(original)
        checkpoint().restore()
        checkFiles()
    }

    @Test fun noSpaceOnEitherSidePreservesTheLastGoodCopyAndReportsPlaintext() = runBlocking {
        val low = checkpoint(space = { 4_200_000L })
        writeFiles()
        val errors = mutableListOf<String>()
        low.protectStopped({ true }) { errors.add(it) }
        assertEquals(listOf(PAUSE_UNPROTECTED), errors)
        assertTrue(errors.single().privatePauseNotice)
        assertFalse("Provider error https://example.org".privatePauseNotice)
        checkFiles()
        checkpoint().seal()
        val original = archive().readBytes()
        assertTrue(runCatching { low.restore() }.isFailure)
        assertArrayEquals(original, archive().readBytes())
        checkpoint().restore()
        checkFiles()
    }

    @Test fun interruptionBeforeCommitAndWhileReopeningCanAlwaysRetry() {
        writeFiles()
        var iteration = 0
        assertTrue(runCatching {
            checkpoint().seal { if (++iteration == 6) throw IOException() }
        }.isFailure)
        assertEquals(3, dir.listFiles()!!.size)
        checkFiles()
        checkpoint().seal()
        val original = archive().readBytes()
        iteration = 0
        assertTrue(runCatching {
            checkpoint().restore { if (++iteration == 6) throw IOException() }
        }.isFailure)
        assertArrayEquals(original, archive().readBytes())
        checkpoint().restore()
        checkFiles()
    }

    @Test fun recoveryAfterEitherAtomicMoveHandlesAnIncompleteSetOfOriginals() {
        writeFiles()
        val crash = checkpoint(sync = { throw IOException() })
        assertTrue(runCatching { crash.seal() }.isFailure)
        checkFiles()
        assertTrue(File(dir, "video.mp4.part").delete())
        checkpoint().seal()
        val original = archive().readBytes()
        assertTrue(runCatching { crash.restore() }.isFailure)
        checkFiles()
        checkpoint().seal()
        assertArrayEquals(original, archive().readBytes())
        checkpoint().restore()
        checkFiles()
    }

    @Test fun collisionBetweenAClearFileAndASnapshotNeverDiscardsEither() {
        writeFiles()
        checkpoint().seal()
        val file = archive()
        val original = file.readBytes()
        val existing = File(dir, "video.validator").apply { writeText(validator.reversed()) }
        assertTrue(runCatching { checkpoint().restore() }.isFailure)
        assertTrue(runCatching { checkpoint().seal() }.isFailure)
        assertEquals(validator.reversed(), existing.readText())
        assertArrayEquals(original, file.readBytes())
        assertEquals(2, dir.listFiles()!!.size)
    }

    @Test fun aLateFileDuringReadbackPreventsPublishingAnIncompleteSnapshot() = runBlocking {
        writeFiles()
        val late = File(dir, "converted.mp4")
        var calls = 0
        val changing = PrivateCheckpoint(dir, CheckpointStreams(id) {
            if (++calls == 2) late.writeText("late output")
            key
        }, sync = {})
        val errors = mutableListOf<String>()
        assertFalse(changing.protectStopped({ true }) { errors.add(it) })
        assertEquals(listOf(PAUSE_UNPROTECTED), errors)
        assertEquals(4, dir.listFiles()!!.size)
        checkFiles()
        checkpoint().seal()
        checkpoint().restore()
        assertEquals("late output", late.readText())
        checkFiles()
    }

    @Test fun anAppendAtCommitCannotDiscardTheNewerOriginal() {
        writeFiles()
        val part = File(dir, "video.mp4.part")
        val changing = checkpoint(sync = { part.appendBytes(byteArrayOf(77)) })
        assertTrue(runCatching { changing.seal() }.isFailure)
        assertArrayEquals(sample + byteArrayOf(77), part.readBytes())
        assertEquals(validator, File(dir, "video.validator").readText())
        assertTrue(File(dir, ".snapseal-pause-v1").isFile)
        assertTrue(runCatching { checkpoint().restore() }.isFailure)
        assertArrayEquals(sample + byteArrayOf(77), part.readBytes())
    }

    @Test fun failedReadbackOfTheDeviceKeyRetainsAllOriginals() {
        writeFiles()
        var generation = 0
        val unstable = PrivateCheckpoint(dir, CheckpointStreams(id) {
            if (++generation == 1) key else error("Key unavailable")
        }, sync = {})
        assertTrue(runCatching { unstable.seal() }.isFailure)
        checkFiles()
        assertEquals(3, dir.listFiles()!!.size)
    }

    @Test fun unknownLegacyStagingFileSurvivesBothStartupAndManualResume() {
        writeFiles()
        val unknown = File(dir, ".snapseal-pause-v1.tmp").apply { writeText("older work") }
        assertTrue(runCatching { checkpoint().seal() }.isFailure)
        assertTrue(runCatching { checkpoint().restore() }.isFailure)
        checkFiles()
        assertEquals("older work", unknown.readText())
    }

    @Test fun aStoppedTemporaryWriteIsDiscardedOnlyForTheRightJob() {
        writeFiles()
        val staging = File(dir, ".snapseal-pause-v1.tmp")
        fun partial(identity: String) {
            staging.outputStream().use { output ->
                CheckpointStreams(identity) { key }.write(output).use { it.write(sample) }
            }
            RandomAccessFile(staging, "rw").use { it.setLength(it.length() - 123) }
        }
        partial(UUID.randomUUID().toString())
        assertTrue(runCatching { checkpoint().seal() }.isFailure)
        assertTrue(staging.exists())
        checkFiles()
        partial(id)
        checkpoint().seal()
        assertFalse(staging.exists())
        checkpoint().restore()
        checkFiles()
    }

    @Test fun recoveryRemovesOnlyMatchingPrefixesFromAnInterruptedRestore() {
        writeFiles()
        checkpoint().seal()
        val encrypted = archive().readBytes()
        val folder = File(dir, ".snapseal-pause-v1.open").also { assertTrue(it.mkdir()) }
        val staged = File(folder, "video.mp4.part")
        staged.writeText("preserve this")
        assertTrue(runCatching { checkpoint().restore() }.isFailure)
        assertEquals("preserve this", staged.readText())
        staged.writeBytes(sample.copyOf(155_541))
        checkpoint().seal()
        assertFalse(folder.exists())
        assertArrayEquals(encrypted, archive().readBytes())
        checkpoint().restore()
        checkFiles()
    }

    @Test fun explicitRetirementStopsUnnecessaryProtectionWork() = runBlocking {
        writeFiles()
        var removed = false
        val checkpoint = PrivateCheckpoint(dir, CheckpointStreams(id) {
            removed = true
            key
        }, sync = {})
        assertFalse(checkpoint.protectStopped({ !removed }) { fail(it) })
        assertEquals(3, dir.listFiles()!!.size)
        checkFiles()
    }

    @Test fun cleanupIsLimitedToExplicitTransferDirectories() {
        writeFiles()
        checkpoint().seal()
        val sibling = temporary.newFolder(id)
        assertFalse(discardPrivateFolder(sibling))
        assertFalse(discardPrivateFolder(dir.parentFile!!))
        assertTrue(discardPrivateFolder(dir))
        assertFalse(dir.exists())
        assertTrue(sibling.isDirectory)
        assertFalse(validPrivateId(".."))
        assertFalse(validPrivateId("0-0-0-0-0"))
    }
}

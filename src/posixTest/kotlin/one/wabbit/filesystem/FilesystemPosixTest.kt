@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.io.files.Path
import platform.posix.EACCES
import platform.posix.EAGAIN
import platform.posix.EIO
import platform.posix.F_SETLK
import platform.posix.F_UNLCK
import platform.posix.F_WRLCK
import platform.posix.O_RDWR
import platform.posix.SEEK_SET
import platform.posix._exit
import platform.posix.close as posixClose
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.fork
import platform.posix.getenv
import platform.posix.memcpy
import platform.posix.open
import platform.posix.pipe
import platform.posix.read
import platform.posix.waitpid
import platform.posix.write

class FilesystemPosixTest {
    @Test
    fun listDoesNotTreatReaddirErrorsAsEof() {
        val path = Path("/tmp/list-error")
        val scriptedNames = ArrayDeque(listOf(".", "..", "r.0.0.mca", null))
        var scriptedErrno = 0

        val error =
            assertFailsWith<FilesystemException> {
                listDirectoryEntries(
                    path = path,
                    directory = Unit,
                    readEntryName = {
                        val next = scriptedNames.removeFirst()
                        if (next == null) {
                            scriptedErrno = EIO
                        }
                        next
                    },
                    errnoProvider = { scriptedErrno },
                )
            }

        assertEquals(FilesystemErrorCode.IO, error.code)
        assertEquals("list", error.operation)
        assertEquals(path, error.path)
    }

    @Test
    fun moveWithoutReplaceLeavesTargetAndSourceWhenTargetExists() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-move-")
        try {
            val source = childOf(tempDir, "source.tmp")
            val target = childOf(tempDir, "target.tmp")
            Filesystem.atomicReplaceBytes(source, "source-data".encodeToByteArray())
            Filesystem.atomicReplaceBytes(target, "target-data".encodeToByteArray())

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.move(source, target, replaceExisting = false, atomic = true)
                }
            assertEquals(FilesystemErrorCode.ALREADY_EXISTS, error.code)

            Filesystem.open(source, OpenOptions.readOnly()).use { handle ->
                val bytes = ByteArray("source-data".length)
                assertEquals(bytes.size, handle.readFullyAt(0L, bytes))
                assertEquals("source-data", bytes.decodeToString())
            }

            Filesystem.open(target, OpenOptions.readOnly()).use { handle ->
                val bytes = ByteArray("target-data".length)
                assertEquals(bytes.size, handle.readFullyAt(0L, bytes))
                assertEquals("target-data", bytes.decodeToString())
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun preallocateSyncAndCapabilitiesWork() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-")
        try {
            val file = childOf(tempDir, "r.0.0.mca")
            val capabilities = Filesystem.capabilities()

            assertTrue(capabilities.memoryMap != CapabilitySupport.UNSUPPORTED)
            assertTrue(capabilities.rangeLocks != CapabilitySupport.UNSUPPORTED)
            assertTrue(capabilities.directMappedViews != CapabilitySupport.UNSUPPORTED)

            Filesystem.open(file, OpenOptions.readWrite(create = true)).use { handle ->
                val result = handle.preallocate(32_768L)
                assertTrue(result == PreallocationResult.PREALLOCATED || result == PreallocationResult.RESIZED_ONLY)
                assertEquals(32_768L, handle.size())

                handle.writeFullyAt(0L, "sync-check".encodeToByteArray())
                handle.sync(SyncMode.DATA)
                handle.sync(SyncMode.FULL)
            }

            Filesystem.syncDirectory(tempDir)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun syncDirectoryRejectsRegularFiles() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-sync-file-")
        try {
            val file = childOf(tempDir, "r.0.0.mca")
            Filesystem.atomicReplaceBytes(file, "not-a-directory".encodeToByteArray())

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.syncDirectory(file)
                }

            assertEquals(FilesystemErrorCode.NOT_DIRECTORY, error.code)
            assertEquals("sync-directory", error.operation)
            assertEquals(file, error.path)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun rangeLocksAndMappedPointersExposeDirectAccess() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-map-")
        try {
            val file = childOf(tempDir, "r.2.-3.mca")
            val payload = "native-pointer-payload".repeat(16).encodeToByteArray()

            Filesystem.open(file, OpenOptions.readWrite(create = true)).use { first ->
                first.preallocate(16_384L)

                Filesystem.open(file, OpenOptions.readWrite()).use { second ->
                    first.lock(LockKind.EXCLUSIVE, offset = 4_096L, length = 4_096L).use {
                        // POSIX fcntl locks are process-scoped, so a second handle in the same
                        // process may reacquire the same range.
                        assertNotNull(second.tryLock(LockKind.EXCLUSIVE, offset = 4_096L, length = 4_096L)).use { nested ->
                            assertEquals(4_096L, nested.offset)
                            assertEquals(4_096L, nested.length)
                        }
                    }
                }

                first.map(offset = 4_096L, length = 8_192L, mode = MemoryMapMode.READ_WRITE).use { region ->
                    val pointer = region.pointer(128L)
                    payload.usePinned { pinned ->
                        memcpy(pointer, pinned.addressOf(0), payload.size.convert())
                    }
                    region.sync()

                    val window = region.window(offset = 128L, length = payload.size.toLong())
                    val roundTrip = ByteArray(payload.size)
                    assertEquals(payload.size, window.readInto(roundTrip))
                    assertContentEquals(payload, roundTrip)
                }
            }

            Filesystem.open(file, OpenOptions.readOnly()).use { handle ->
                val readBack = ByteArray(payload.size)
                assertEquals(payload.size, handle.readFullyAt(4_096L + 128L, readBack))
                assertContentEquals(payload, readBack)
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun rangeLocksBlockOtherProcesses() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-lock-process-")
        try {
            val file = childOf(tempDir, "r.7.-8.mca")

            Filesystem.open(file, OpenOptions.readWrite(create = true)).use { handle ->
                handle.preallocate(8_192L)

                val lock = handle.lock(LockKind.EXCLUSIVE, offset = 4_096L, length = 4_096L)
                try {
                    val childToParent = createPipePair()
                    val parentToChild = createPipePair()
                    val pid = fork()
                    when {
                        pid < 0 -> {
                            closePipePair(childToParent)
                            closePipePair(parentToChild)
                            throw FilesystemException(
                                "fork failed for $file",
                                path = file,
                                code = FilesystemErrorCode.IO,
                                operation = "fork-test-child",
                            )
                        }

                        pid == 0 -> {
                            posixClose(childToParent[0])
                            posixClose(parentToChild[1])
                            runCrossProcessLockChild(
                                file = file,
                                reportFd = childToParent[1],
                                releaseSignalFd = parentToChild[0],
                            )
                        }

                        else -> {
                            posixClose(childToParent[1])
                            posixClose(parentToChild[0])
                            try {
                                assertEquals('B'.code.toByte(), readPipeByte(childToParent[0]))
                                lock.release()
                                writePipeByte(parentToChild[1], 'R'.code.toByte())
                                assertEquals('A'.code.toByte(), readPipeByte(childToParent[0]))
                                waitForChildExit(pid, file)
                            } finally {
                                posixClose(childToParent[0])
                                posixClose(parentToChild[1])
                            }
                        }
                    }
                } finally {
                    runCatching { lock.release() }
                }
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun holePunchIsExplicitWhenAvailable() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-hole-")
        try {
            val file = childOf(tempDir, "r.12.-4.mca")
            val payload = ByteArray(4_096) { 0x5a.toByte() }

            Filesystem.open(file, OpenOptions.readWrite(create = true)).use { handle ->
                handle.preallocate(16_384L)
                handle.writeFullyAt(4_096L, payload)

                when (handle.punchHole(5_120L, 1_024L)) {
                    HolePunchResult.PUNCHED -> {
                        val readBack = ByteArray(1_024)
                        assertEquals(readBack.size, handle.readFullyAt(5_120L, readBack))
                        assertContentEquals(ByteArray(readBack.size), readBack)
                    }
                    HolePunchResult.UNSUPPORTED -> assertTrue(Filesystem.capabilities().holePunching == CapabilitySupport.UNSUPPORTED)
                    HolePunchResult.ZEROED_ONLY -> {
                        val readBack = ByteArray(1_024)
                        assertEquals(readBack.size, handle.readFullyAt(5_120L, readBack))
                        assertContentEquals(ByteArray(readBack.size), readBack)
                    }
                }
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun segmentedMappingsExposeCrossChunkWindowsAndPointers() {
        val tempDir = createTempDirectory("kotlin-filesystem-posix-segmented-")
        try {
            val file = childOf(tempDir, "r.13.14.mca")
            val payload = "segmented-posix-window".repeat(8).encodeToByteArray()
            val directPayload = "posix-second-segment".encodeToByteArray()
            val maxSegmentLength = posixCompositeSegmentLengthForTesting()
            val regionLength = maxSegmentLength * 3
            val windowOffset = maxSegmentLength - 196L
            val windowLength = 640L
            val payloadOffset = windowOffset + 32L
            val lastOffset = windowOffset + windowLength - 1L
            val directOffset = maxSegmentLength + 128L
            val typedWindowOffset = (maxSegmentLength * 2) - 8L
            val typedRegionOffset = maxSegmentLength * 2

            Filesystem.open(file, OpenOptions.readWrite(create = true)).use { handle ->
                handle.preallocate(regionLength)

                mapPosixForTesting(
                    handle = handle,
                    offset = 0L,
                    length = regionLength,
                    mode = MemoryMapMode.READ_WRITE,
                    maxSegmentLength = maxSegmentLength,
                ).use { region ->
                    val window = region.window(offset = windowOffset, length = windowLength)
                    window[0] = 0x31
                    assertEquals(0x31.toByte(), window[0])
                    assertEquals(payload.size, window.writeFrom(payload, destinationOffset = 32))
                    window[window.length.toInt() - 1] = 0x32

                    val typedWindow = region.window(offset = typedWindowOffset, length = 16L)
                    typedWindow.putU32Le(2L, 0x0a0b0c0du)
                    assertEquals(0x0a0b0c0du, typedWindow.getU32Le(2L))
                    assertContentEquals(
                        byteArrayOf(0x0d, 0x0c, 0x0b, 0x0a),
                        typedWindow.readBytes(2L, 4),
                    )

                    region.putU16Be(typedRegionOffset + 8L, 0x3344u)
                    assertEquals(0x3344u, region.getU16Be(typedRegionOffset + 8L))
                    assertContentEquals(byteArrayOf(0x33, 0x44), region.readBytes(typedRegionOffset + 8L, 2))

                    region.putU64Le(typedRegionOffset + 16L, 0x0102030405060708uL)
                    assertEquals(0x0102030405060708uL, region.getU64Le(typedRegionOffset + 16L))

                    directPayload.usePinned { pinned ->
                        memcpy(region.pointer(directOffset), pinned.addressOf(0), directPayload.size.convert())
                    }
                    region.sync()
                }
            }

            Filesystem.open(file, OpenOptions.readOnly()).use { handle ->
                val first = ByteArray(1)
                assertEquals(1, handle.readFullyAt(windowOffset, first))
                assertEquals(0x31.toByte(), first[0])

                val payloadRead = ByteArray(payload.size)
                assertEquals(payload.size, handle.readFullyAt(payloadOffset, payloadRead))
                assertContentEquals(payload, payloadRead)

                val last = ByteArray(1)
                assertEquals(1, handle.readFullyAt(lastOffset, last))
                assertEquals(0x32.toByte(), last[0])

                val directRead = ByteArray(directPayload.size)
                assertEquals(directPayload.size, handle.readFullyAt(directOffset, directRead))
                assertContentEquals(directPayload, directRead)

                val typedRead = ByteArray(4)
                assertEquals(typedRead.size, handle.readFullyAt(typedWindowOffset + 2L, typedRead))
                assertContentEquals(byteArrayOf(0x0d, 0x0c, 0x0b, 0x0a), typedRead)
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }
}

private fun runCrossProcessLockChild(
    file: Path,
    reportFd: Int,
    releaseSignalFd: Int,
): Nothing {
    val fd = open(file.toString(), O_RDWR, 0)
    if (fd < 0) {
        writePipeByte(reportFd, 'E'.code.toByte())
        _exit(1)
    }

    val blocked = !tryAcquireExclusiveProcessLock(fd, offset = 4_096L, length = 4_096L)
    writePipeByte(reportFd, if (blocked) 'B'.code.toByte() else 'E'.code.toByte())

    val signal = ByteArray(1)
    signal.usePinned {
        if (read(releaseSignalFd, it.addressOf(0), 1u) != 1L) {
            posixClose(fd)
            _exit(1)
        }
    }

    val acquiredAfterRelease = tryAcquireExclusiveProcessLock(fd, offset = 4_096L, length = 4_096L)
    if (acquiredAfterRelease) {
        unlockProcessLock(fd, offset = 4_096L, length = 4_096L)
    }
    writePipeByte(reportFd, if (acquiredAfterRelease) 'A'.code.toByte() else 'F'.code.toByte())

    posixClose(fd)
    _exit(if (blocked && acquiredAfterRelease) 0 else 1)
    error("unreachable")
}

private fun tryAcquireExclusiveProcessLock(
    fd: Int,
    offset: Long,
    length: Long,
): Boolean =
    memScoped {
        val lock = alloc<platform.posix.flock>()
        lock.l_type = F_WRLCK.convert()
        lock.l_whence = SEEK_SET.convert()
        lock.l_start = offset.convert()
        lock.l_len = length.convert()
        val rc = fcntl(fd, F_SETLK, lock.ptr)
        if (rc == 0) {
            return@memScoped true
        }
        if (errno == EACCES || errno == EAGAIN) {
            return@memScoped false
        }
        throw FilesystemException(
            "fcntl-lock failed",
            code = FilesystemErrorCode.IO,
            operation = "fcntl-lock-test",
        )
    }

private fun unlockProcessLock(
    fd: Int,
    offset: Long,
    length: Long,
) {
    memScoped {
        val lock = alloc<platform.posix.flock>()
        lock.l_type = F_UNLCK.convert()
        lock.l_whence = SEEK_SET.convert()
        lock.l_start = offset.convert()
        lock.l_len = length.convert()
        if (fcntl(fd, F_SETLK, lock.ptr) != 0) {
            throw FilesystemException(
                "fcntl-unlock failed",
                code = FilesystemErrorCode.IO,
                operation = "fcntl-unlock-test",
            )
        }
    }
}

private fun createPipePair(): IntArray {
    val fds = IntArray(2)
    fds.usePinned {
        if (pipe(it.addressOf(0).reinterpret()) != 0) {
            throw FilesystemException(
                "pipe failed",
                code = FilesystemErrorCode.IO,
                operation = "pipe-test",
            )
        }
    }
    return fds
}

private fun closePipePair(pipe: IntArray) {
    posixClose(pipe[0])
    posixClose(pipe[1])
}

private fun readPipeByte(fd: Int): Byte {
    val buffer = ByteArray(1)
    val count =
        buffer.usePinned {
            read(fd, it.addressOf(0), 1u)
        }
    if (count != 1L) {
        throw FilesystemException(
            "Failed to read synchronization byte from pipe",
            code = FilesystemErrorCode.IO,
            operation = "pipe-read-test",
        )
    }
    return buffer[0]
}

private fun writePipeByte(
    fd: Int,
    value: Byte,
) {
    val buffer = byteArrayOf(value)
    val count =
        buffer.usePinned {
            write(fd, it.addressOf(0), 1u)
        }
    if (count != 1L) {
        throw FilesystemException(
            "Failed to write synchronization byte to pipe",
            code = FilesystemErrorCode.IO,
            operation = "pipe-write-test",
        )
    }
}

private fun waitForChildExit(
    pid: Int,
    file: Path,
) {
    memScoped {
        val status = alloc<IntVar>()
        if (waitpid(pid, status.ptr, 0) < 0) {
            throw FilesystemException(
                "waitpid failed for $file",
                path = file,
                code = FilesystemErrorCode.IO,
                operation = "waitpid-test",
            )
        }
    }
}

private fun createTempDirectory(prefix: String): Path {
    val base = getenv("TMPDIR")?.toKString()?.ifEmpty { "/tmp" } ?: "/tmp"
    repeat(128) {
        val candidate = Path("$base/$prefix${Random.nextLong().toULong().toString(16).padStart(16, '0')}")
        try {
            Filesystem.createDirectory(candidate)
            return candidate
        } catch (e: FilesystemException) {
            if (e.code != FilesystemErrorCode.ALREADY_EXISTS) {
                throw e
            }
        }
    }

    throw FilesystemException(
        "Failed to create a unique temp directory under $base",
        path = Path(base),
        code = FilesystemErrorCode.IO,
        operation = "create-temp-directory",
    )
}

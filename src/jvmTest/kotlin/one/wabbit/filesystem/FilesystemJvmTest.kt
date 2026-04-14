package one.wabbit.filesystem

import java.nio.ByteBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.nio.file.DirectoryStream
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.FileSystemException
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.OpenOption
import java.nio.file.Paths
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.FileOwnerAttributeView
import java.nio.file.attribute.DosFileAttributeView
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.FileAttributeView
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserDefinedFileAttributeView
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.io.files.Path

private fun entryName(value: String): EntryName = EntryName.parse(value)

private val TIMESTAMPS_WITH_CREATION =
    MetadataPreservationProfile.TIMESTAMPS + MetadataPreservationAspect.CREATION_TIME

private fun runConcurrentRace(
    participants: Int,
    action: () -> Unit,
) {
    val ready = CountDownLatch(participants)
    val start = CountDownLatch(1)
    val done = CountDownLatch(participants)
    repeat(participants) {
        Thread {
            ready.countDown()
            start.await()
            try {
                action()
            } finally {
                done.countDown()
            }
        }.start()
    }
    assertTrue(ready.await(5, TimeUnit.SECONDS))
    start.countDown()
    assertTrue(done.await(5, TimeUnit.SECONDS))
}

private fun isCaseInsensitiveDirectory(directory: java.nio.file.Path): Boolean {
    val probeName = "CaseProbe-${System.nanoTime()}.tmp"
    val probe = directory.resolve(probeName)
    val alias = directory.resolve(probeName.lowercase())
    Files.writeString(probe, "probe")
    return try {
        probe != alias && Files.exists(alias, LinkOption.NOFOLLOW_LINKS)
    } finally {
        Files.deleteIfExists(probe)
        if (alias != probe) {
            Files.deleteIfExists(alias)
        }
    }
}

class FilesystemJvmTest {
    @Test
    fun posixModeBitsClassifySpecialEntryKinds() {
        assertEquals(EntryType.FIFO, entryTypeOfPosixModeBits(POSIX_MODE_FIFO))
        assertEquals(EntryType.SOCKET, entryTypeOfPosixModeBits(POSIX_MODE_SOCKET))
        assertEquals(EntryType.BLOCK_DEVICE, entryTypeOfPosixModeBits(POSIX_MODE_BLOCK_DEVICE))
        assertEquals(EntryType.CHARACTER_DEVICE, entryTypeOfPosixModeBits(POSIX_MODE_CHARACTER_DEVICE))
        assertEquals(EntryType.FILE, entryTypeOfPosixModeBits(POSIX_MODE_FILE))
        assertEquals(EntryType.DIRECTORY, entryTypeOfPosixModeBits(POSIX_MODE_DIRECTORY))
        assertEquals(EntryType.SYMLINK, entryTypeOfPosixModeBits(POSIX_MODE_SYMLINK))
    }

    @Test
    fun jvmStatClassifiesFifosWhenUnixModeMetadataIsAvailable() {
        if (isWindowsHost()) {
            return
        }

        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-stat-fifo-")
        try {
            val fifo = tempDir.resolve("pipe")
            val process =
                try {
                    ProcessBuilder("mkfifo", fifo.toString()).start()
                } catch (_: Exception) {
                    return
                }

            assertEquals(0, process.waitFor(), "mkfifo failed for $fifo")

            val metadata = Filesystem.stat(Path(fifo.toString()), followSymlinks = false)

            assertEquals(EntryType.FIFO, metadata.type)
            assertTrue(metadata.isFifo)
            assertTrue(metadata.isSpecialFile)
            assertNull(metadata.size)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun localFileSystemCanBeUsedThroughFileSystemInterface() {
        val fileSystem: FileSystem = LocalFileSystem
        val tempDir = Files.createTempDirectory("kotlin-filesystem-interface-")
        try {
            val nestedDir = Path(tempDir.resolve("world").resolve("region").toString())
            val file = Path(tempDir.resolve("world").resolve("region").resolve("r.0.0.mca").toString())

            fileSystem.createDirectories(nestedDir)
            fileSystem.writeAllBytes(file, "interface-backed".encodeToByteArray())

            assertContentEquals("interface-backed".encodeToByteArray(), fileSystem.readAllBytes(file))
            assertTrue(fileSystem.stat(file).isRegularFile)
            assertTrue(fileSystem.exists(file))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun localFileSystemInterfaceCanApplyCreationAttributesToOpenAndWriteFamilies() {
        val fileSystem: FileSystem = LocalFileSystem
        val tempDir = Files.createTempDirectory("kotlin-filesystem-interface-create-attrs-")
        try {
            if (Files.getFileAttributeView(tempDir, PosixFileAttributeView::class.java) == null) {
                return
            }

            val writeAllFile = Path(tempDir.resolve("write-all.bin").toString())
            val writeOnlyFile = Path(tempDir.resolve("write-only.bin").toString())
            val appendFile = Path(tempDir.resolve("append.bin").toString())
            val atomicAppendFile = Path(tempDir.resolve("atomic-append.bin").toString())

            fileSystem.writeAllBytes(
                path = writeAllFile,
                bytes = "write-all".encodeToByteArray(),
                creationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x180)),
            )

            fileSystem.openWriteOnly(
                path = writeOnlyFile,
                createNew = true,
                creationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x140)),
            ).use { handle ->
                handle.writeAllBytes("write-only".encodeToByteArray())
            }

            fileSystem.openAppend(
                path = appendFile,
                creationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x1A0)),
            ).use { handle ->
                handle.append("append".encodeToByteArray())
            }

            fileSystem.openAtomicAppend(
                path = atomicAppendFile,
                create = true,
                symlinkPolicy = SymlinkPolicy.Follow,
                creationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x1C0)),
            ).use { handle ->
                handle.append("atomic-append".encodeToByteArray())
            }

            assertEquals(0x180, assertNotNull(fileSystem.stat(writeAllFile).permissions).modeBits and 0x1FF)
            assertEquals(0x140, assertNotNull(fileSystem.stat(writeOnlyFile).permissions).modeBits and 0x1FF)
            assertEquals(0x1A0, assertNotNull(fileSystem.stat(appendFile).permissions).modeBits and 0x1FF)
            assertEquals(0x1C0, assertNotNull(fileSystem.stat(atomicAppendFile).permissions).modeBits and 0x1FF)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun localFileSystemInterfaceCanApplyCreationAttributesToReadWriteAndTempCreation() {
        val fileSystem: FileSystem = LocalFileSystem
        val tempDir = Files.createTempDirectory("kotlin-filesystem-interface-temp-attrs-")
        try {
            if (Files.getFileAttributeView(tempDir, PosixFileAttributeView::class.java) == null) {
                return
            }

            val root = Path(tempDir.toString())
            val readWriteFile = Path(tempDir.resolve("read-write.bin").toString())

            fileSystem.openReadWrite(
                path = readWriteFile,
                createNew = true,
                creationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x180)),
            ).use { handle ->
                handle.writeAllBytes("read-write".encodeToByteArray())
            }

            val tempFile =
                fileSystem.createTempFile(
                    directory = root,
                    prefix = "region-",
                    suffix = ".tmp",
                    creationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x140)),
                )
            val tempDirectory =
                fileSystem.createTempDirectory(
                    directory = root,
                    prefix = "dimension-",
                    creationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x1C0)),
                )

            assertEquals(0x180, assertNotNull(fileSystem.stat(readWriteFile).permissions).modeBits and 0x1FF)
            assertEquals(0x140, assertNotNull(fileSystem.stat(tempFile).permissions).modeBits and 0x1FF)
            assertEquals(0x1C0, assertNotNull(fileSystem.stat(tempDirectory).permissions).modeBits and 0x1FF)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun typedEntryAndWindowsValueObjectsDefensivelyCopyAndPreserveIdentity() {
        val entry = EntryName.parse("region")
        assertEquals("region", entry.toString())
        assertEquals(Path("region"), entry.toPath())
        assertFailsWith<IllegalArgumentException> {
            EntryName.parse("nested/child")
        }

        val descriptorBytes = byteArrayOf(1, 2, 3, 4)
        val descriptor = WindowsSecurityDescriptor(descriptorBytes)
        descriptorBytes[0] = 9
        assertContentEquals(byteArrayOf(1, 2, 3, 4), descriptor.selfRelativeBytes)
        val leaked = descriptor.selfRelativeBytes
        leaked[1] = 8
        assertContentEquals(byteArrayOf(1, 2, 3, 4), descriptor.selfRelativeBytes)
        assertEquals(descriptor, WindowsSecurityDescriptor(byteArrayOf(1, 2, 3, 4)))
        assertEquals(descriptor.hashCode(), WindowsSecurityDescriptor(byteArrayOf(1, 2, 3, 4)).hashCode())

        val fileId = WindowsFileId.fromHex("00ff10")
        assertEquals("00ff10", fileId.toHexString())
        val fileIdBytes = fileId.toByteArray()
        fileIdBytes[0] = 0x7f
        assertEquals("00ff10", fileId.toHexString())
        assertEquals(fileId, WindowsFileId.fromBytes(byteArrayOf(0x00, 0xff.toByte(), 0x10)))
        assertEquals(fileId, WindowsFileObjectId(volumeSerialNumber = 7uL, fileId = fileId).fileId)

        val fileIdentity = FileIdentity.fromBytes(byteArrayOf(1, 2, 3))
        val copiedIdentity = FileIdentity.fromBytes(byteArrayOf(1, 2, 3))
        val fileIdentityBytes = fileIdentity.toByteArray()
        fileIdentityBytes[0] = 0x7f
        assertContentEquals(byteArrayOf(1, 2, 3), fileIdentity.toByteArray())
        assertEquals(fileIdentity, copiedIdentity)
        assertEquals(fileIdentity.hashCode(), copiedIdentity.hashCode())

        assertTrue(FileOwner(id = Uid(42uL)).id is Uid)
        assertTrue(FileGroup(id = Gid(7uL)).id is Gid)
        val sid = Sid("S-1-5-18")
        assertTrue(FileOwner(id = sid).id is Sid)
        assertTrue(FileGroup(id = sid).id is Sid)
    }

    @Test
    fun filesystemExceptionCarriesTypedOperationKindSeparatelyFromDetail() {
        val typed =
            FilesystemException(
                "copy-fast failed",
                path = Path("/tmp/source"),
                targetPath = Path("/tmp/target"),
                code = FilesystemErrorCode.IO,
                operation = OperationTag(FilesystemOperation.COPY_FAST, "copy-fast"),
            )

        assertEquals(FilesystemOperation.COPY_FAST, typed.operationKind)
        assertEquals("copy-fast", typed.operationDetail)
        assertEquals("copy-fast", FilesystemOperation.COPY_FAST.defaultOperationDetail)
        assertEquals(FilesystemOperation.COPY_FAST, FilesystemOperation.fromLegacyLabel("copy-fast"))
    }

    @Test
    fun positionalIoUsesLongOffsetsAndTruncate() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-io-")
        try {
            val file = Path(tempDir.resolve("region").resolve("r.0.0.mca").toString())
            Filesystem.createDirectories(Path(tempDir.resolve("region").toString()))

            Filesystem.openReadWrite(file, create = true).use { handle ->
                val header = ByteArray(4096) { (it and 0xff).toByte() }
                val payload = "region-payload".repeat(64).encodeToByteArray()

                assertEquals(header.size, handle.writeFullyAt(0L, header))
                assertEquals(payload.size, handle.writeFullyAt(8192L, payload))
                assertEquals(8192L + payload.size, handle.size())

                val headerRead = ByteArray(header.size)
                val payloadRead = ByteArray(payload.size)

                assertEquals(header.size, handle.readUpToAt(0L, headerRead))
                assertEquals(payload.size, handle.readUpToAt(8192L, payloadRead))
                assertContentEquals(header, headerRead)
                assertContentEquals(payload, payloadRead)

                handle.truncate(4096L)
                assertEquals(4096L, handle.size())
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun truncateCanGrowJvmFilesToAnExactLength() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-truncate-grow-")
        try {
            val file = Path(tempDir.resolve("region").resolve("r.0.1.mca").toString())
            Filesystem.createDirectories(Path(tempDir.resolve("region").toString()))

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.truncate(1_048_576L)
                assertEquals(1_048_576L, handle.size())

                val lastByte = ByteArray(1)
                assertEquals(1, handle.readUpToAt(1_048_575L, lastByte))
                assertEquals(0, lastByte[0].toInt())

                handle.truncate(4_096L)
                assertEquals(4_096L, handle.size())
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun atomicReplaceCreatesParentsAndReplacesContent() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-replace-")
        try {
            val target =
                Path(
                    tempDir
                        .resolve("DIM0")
                        .resolve("region")
                        .resolve("r.1.-2.mca")
                        .toString(),
                )

            Filesystem.atomicReplaceBytes(target, "v1".encodeToByteArray())
            assertEquals("v1", Files.readString(tempDir.resolve("DIM0").resolve("region").resolve("r.1.-2.mca")))

            Filesystem.atomicReplace(target) { handle ->
                val bytes = "v2-updated".encodeToByteArray()
                handle.writeFullyAt(0L, bytes)
                handle.truncate(bytes.size.toLong())
            }

            assertEquals("v2-updated", Files.readString(tempDir.resolve("DIM0").resolve("region").resolve("r.1.-2.mca")))

            val metadata = Filesystem.stat(target)
            assertTrue(metadata.isRegularFile)
            assertEquals("v2-updated".length.toLong(), metadata.size)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun createTempDirectoryCreatesUniqueDirectoryUnderRequestedParent() {
        val parent = Files.createTempDirectory("kotlin-filesystem-tempdir-parent-")
        try {
            val first = Filesystem.createTempDirectory(Path(parent.toString()), prefix = "region-", suffix = ".tmp")
            val second = Filesystem.createTempDirectory(Path(parent.toString()), prefix = "region-", suffix = ".tmp")

            assertTrue(Filesystem.stat(first).isDirectory)
            assertTrue(Filesystem.stat(second).isDirectory)
            assertTrue(first.toString().startsWith(parent.toString()))
            assertTrue(second.toString().startsWith(parent.toString()))
            assertTrue(first.toString() != second.toString())
            assertTrue(fileNameOf(first).startsWith("region-"))
            assertTrue(fileNameOf(first).endsWith(".tmp"))
        } finally {
            parent.toFile().deleteRecursively()
        }
    }

    @Test
    fun tempApisRejectPathEscapingPrefixesAndSuffixes() {
        val parent = Files.createTempDirectory("kotlin-filesystem-tempdir-invalid-")
        try {
            val parentPath = Path(parent.toString())

            assertFailsWith<IllegalArgumentException> {
                Filesystem.createTempFile(parentPath, prefix = "../evil-", suffix = ".tmp")
            }
            assertFailsWith<IllegalArgumentException> {
                Filesystem.createTempFile(parentPath, prefix = "safe-", suffix = "subdir/")
            }
            assertFailsWith<IllegalArgumentException> {
                Filesystem.createTempDirectory(parentPath, prefix = ".tmp-", suffix = "..")
            }
        } finally {
            parent.toFile().deleteRecursively()
        }
    }

    @Test
    fun symlinkApisCanCreateAndReadBackRelativeTargets() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-symlink-api-")
        try {
            val target = tempDir.resolve("target.bin")
            val link = tempDir.resolve("target-link.bin")
            Files.writeString(target, "symlink-target")

            Filesystem.createSymbolicLink(Path(link.toString()), Path("target.bin"))

            assertEquals(Path("target.bin"), Filesystem.readLink(Path(link.toString())))
            val noFollow = Filesystem.stat(Path(link.toString()), followSymlinks = false)
            assertTrue(noFollow.isSymbolicLink)
            assertNull(noFollow.size)
            assertTrue(Filesystem.stat(Path(link.toString()), followSymlinks = true).isRegularFile)
        } catch (_: UnsupportedOperationException) {
            return
        } catch (_: FileSystemException) {
            return
        } catch (_: SecurityException) {
            return
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun symlinkApisExposeLinkInfoForRelativeTargets() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-symlink-info-api-")
        try {
            val target = tempDir.resolve("target.bin")
            val link = tempDir.resolve("target-link.bin")
            Files.writeString(target, "symlink-target")

            try {
                Files.createSymbolicLink(link, target.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            val info = Filesystem.readLinkInfo(Path(link.toString()))

            assertEquals(LinkKind.SYMBOLIC_LINK, info.kind)
            assertEquals(Path(target.fileName.toString()), info.target)
            assertTrue(info.isRelative)
            assertEquals(false, info.targetIsDirectoryHint)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun hardLinkApiCreatesSecondPathToSameData() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-hardlink-api-")
        try {
            val original = Path(tempDir.resolve("original.bin").toString())
            val linked = Path(tempDir.resolve("linked.bin").toString())
            Filesystem.atomicReplaceBytes(original, "hard-link".encodeToByteArray())

            Filesystem.createHardLink(linked, original)

            Filesystem.openReadOnly(linked).use { handle ->
                val bytes = ByteArray("hard-link".length)
                assertEquals(bytes.size, handle.readUpToAt(0L, bytes))
                assertEquals("hard-link", bytes.decodeToString())
            }

            Filesystem.openReadWrite(original).use { handle ->
                val bytes = "updated-link".encodeToByteArray()
                handle.writeFullyAt(0L, bytes)
                handle.truncate(bytes.size.toLong())
            }

            Filesystem.openReadOnly(linked).use { handle ->
                val bytes = ByteArray("updated-link".length)
                assertEquals(bytes.size, handle.readUpToAt(0L, bytes))
                assertEquals("updated-link", bytes.decodeToString())
            }
        } catch (_: UnsupportedOperationException) {
            return
        } catch (_: FileSystemException) {
            return
        } catch (_: SecurityException) {
            return
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun sameFileDetectsHardLinksAndDifferentFiles() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-same-file-")
        try {
            val original = Path(tempDir.resolve("original.bin").toString())
            val linked = Path(tempDir.resolve("linked.bin").toString())
            val different = Path(tempDir.resolve("different.bin").toString())
            Filesystem.writeAllBytes(original, "same-file".encodeToByteArray())
            Filesystem.writeAllBytes(different, "same-file".encodeToByteArray())

            try {
                Filesystem.createHardLink(linked, original)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            assertTrue(Filesystem.sameFile(original, linked))
            assertTrue(Filesystem.sameFile(original, linked, followSymlinks = false))
            assertFalse(Filesystem.sameFile(original, different))
            assertFalse(Filesystem.sameFile(original, Path(tempDir.resolve("missing.bin").toString())))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun sameFileRespectsFollowSymlinksPolicy() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-same-file-symlink-")
        try {
            val target = tempDir.resolve("target.bin")
            val link = tempDir.resolve("target-link.bin")
            Files.writeString(target, "same-file-target")

            try {
                Files.createSymbolicLink(link, target.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            val targetPath = Path(target.toString())
            val linkPath = Path(link.toString())
            assertTrue(Filesystem.sameFile(linkPath, targetPath))
            assertFalse(Filesystem.sameFile(linkPath, targetPath, followSymlinks = false))
            assertTrue(Filesystem.sameFile(linkPath, linkPath, followSymlinks = false))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun moveFailureCarriesBothSourceAndTargetPaths() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-move-failure-")
        try {
            val source = Path(tempDir.resolve("source.tmp").toString())
            val target = Path(tempDir.resolve("target.tmp").toString())
            Filesystem.atomicReplaceBytes(source, "source-data".encodeToByteArray())
            Filesystem.atomicReplaceBytes(target, "target-data".encodeToByteArray())

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.move(source, target, replaceExisting = false, atomic = false)
                }

            assertEquals(FilesystemErrorCode.ALREADY_EXISTS, error.code)
            assertEquals(source, error.path)
            assertEquals(target, error.targetPath)
            assertTrue(error.message.orEmpty().contains(source.toString()))
            assertTrue(error.message.orEmpty().contains(target.toString()))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun windowsDriveRootsKeepAbsoluteParents() {
        if (!isWindowsHost()) {
            return
        }
        assertEquals("C:\\", parentOf(Path("C:\\foo"))?.toString())
        assertEquals("C:\\foo", parentOf(Path("C:\\foo\\bar"))?.toString())
        assertNull(parentOf(Path("C:\\")))
        assertEquals("", fileNameOf(Path("C:\\")))
    }

    @Test
    fun uncShareRootsDoNotCollapsePastShareBoundary() {
        if (!isWindowsHost()) {
            return
        }
        val shareRoot = Path("\\\\server\\share")
        val shareRootWithSeparator = Path("\\\\server\\share\\")
        assertEquals("\\\\server\\share", parentOf(Path("\\\\server\\share\\region"))?.toString())
        assertEquals("\\\\server\\share\\region", parentOf(Path("\\\\server\\share\\region\\r.0.0.mca"))?.toString())
        assertNull(parentOf(shareRoot))
        assertNull(parentOf(shareRootWithSeparator))
        assertEquals("", fileNameOf(shareRoot))
        assertEquals("", fileNameOf(shareRootWithSeparator))
    }

    @Test
    fun posixDoubleSlashPathsDoNotCollapseIntoUncRoots() {
        if (isWindowsHost()) {
            return
        }
        assertEquals("//tmp", parentPathString("//tmp/foo"))
        assertEquals("foo", fileNameOfPathString("//tmp/foo"))
        assertEquals("/", parentPathString("//tmp"))
        assertEquals("tmp", fileNameOfPathString("//tmp"))
    }

    @Test
    fun posixBackslashesRemainLiteralPathCharacters() {
        if (isWindowsHost()) {
            return
        }
        assertNull(parentPathString("region\\name"))
        assertEquals("region\\name", fileNameOfPathString("region\\name"))
        assertEquals("/tmp", parentPathString("/tmp/region\\name"))
        assertEquals("region\\name", fileNameOfPathString("/tmp/region\\name"))
        assertEquals("region\\name/child", childOf(Path("region\\name"), "child").toString())
    }

    @Test
    fun windowsStylePathsPreserveBackslashJoinsAndDriveRelativePrefixes() {
        if (!isWindowsHost()) {
            return
        }
        assertEquals("C:\\tmp\\child", childOf(Path("C:\\tmp"), "child").toString())
        assertEquals("\\\\server\\share\\child", childOf(Path("\\\\server\\share"), "child").toString())
        assertEquals("C:bar", childOf(Path("C:"), "bar").toString())
        assertEquals("C:", parentPathString("C:foo"))
        assertEquals("foo", fileNameOfPathString("C:foo"))
        assertEquals(".foo.", defaultReplaceTempPrefixPathString("C:foo", explicitPrefix = null))
    }

    @Test
    fun windowsRootRelativePathsKeepTheirRootBoundary() {
        if (!isWindowsHost()) {
            return
        }
        assertEquals("\\", parentPathString("\\foo"))
        assertEquals("\\foo", parentPathString("\\foo\\bar"))
        assertNull(parentPathString("\\"))
        assertEquals("foo", fileNameOfPathString("\\foo"))
        assertEquals("\\foo", normalizeNofollowPathString("\\foo\\."))
        assertEquals("\\foo\\child", childOf(Path("\\foo"), "child").toString())
    }

    @Test
    fun windowsExtendedLengthRootsDoNotCollapsePastTheirBoundary() {
        if (!isWindowsHost()) {
            return
        }
        val driveRoot = "\\\\?\\C:\\"
        val uncRoot = "\\\\?\\UNC\\server\\share"

        assertEquals(driveRoot, parentPathString("${driveRoot}region"))
        assertEquals("${driveRoot}region", parentPathString("${driveRoot}region\\r.0.0.mca"))
        assertNull(parentPathString(driveRoot))
        assertEquals("", fileNameOfPathString(driveRoot))

        assertNull(parentPathString(uncRoot))
        assertEquals("$uncRoot\\region", parentPathString("$uncRoot\\region\\r.0.0.mca"))
        assertEquals("r.0.0.mca", fileNameOfPathString("$uncRoot\\region\\r.0.0.mca"))
    }

    @Test
    fun windowsLexicalHelpersPreserveReservedNamesAndTrailingDotsAndSpaces() {
        if (!isWindowsHost()) {
            return
        }
        val parents =
            listOf(
                "C:\\region",
                "\\\\server\\share\\region",
                "\\\\?\\C:\\region",
                "\\region",
            )
        val leaves =
            listOf(
                "CON",
                "COM1.txt",
                "trail.",
                "trail ",
                "name . ",
            )

        parents.forEach { parent ->
            leaves.forEach { leaf ->
                val path = childOf(Path(parent), leaf).toString()
                assertEquals(parent, parentPathString(path), "$parent + $leaf")
                assertEquals(leaf, fileNameOfPathString(path), "$parent + $leaf")
                assertEquals(".$leaf.", defaultReplaceTempPrefixPathString(path, explicitPrefix = null), "$parent + $leaf")
            }
        }
    }

    @Test
    fun posixPathsDoNotAdoptWindowsLexicalSemantics() {
        if (isWindowsHost()) {
            return
        }

        assertNull(parentOf(Path("a:b")))
        assertEquals("a:b", fileNameOf(Path("a:b")))
        assertEquals("a:b/c", childOf(Path("a:b"), "c").toString())
        assertEquals("foo\\bar", RelativePath.parse("foo\\bar").toString())
        assertEquals("a:b", EntryName.parse("a:b").toString())

        val plan = rootOpenPlan(Path("/tmp/a:b"))
        assertEquals("/", plan.basePath.toString())
        assertEquals("tmp/a:b", plan.relativePath.toString())
    }

    @Test
    fun directoryOpsListAndWalkRegionTree() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-tree-")
        try {
            val dimension = Path(tempDir.resolve("dimensions").resolve("minecraft").toString())
            val regionDir = Path(tempDir.resolve("dimensions").resolve("minecraft").resolve("region").toString())
            val regionFile = Path(tempDir.resolve("dimensions").resolve("minecraft").resolve("region").resolve("r.0.0.mca").toString())

            Filesystem.createDirectories(regionDir)
            Filesystem.atomicReplaceBytes(regionFile, "hello-region".encodeToByteArray())

            val listed = Filesystem.list(regionDir).map { it.toString() }
            assertEquals(listOf(regionFile.toString()), listed)

            val walkedSequence = Filesystem.walkSequence(dimension).map { it.toString() }.toList()
            val walked = Filesystem.walk(dimension).map { it.toString() }.toSet()
            assertEquals(dimension.toString(), walkedSequence.first())
            assertEquals(regionFile.toString(), walkedSequence.last())
            assertTrue(dimension.toString() in walked)
            assertTrue(regionDir.toString() in walked)
            assertTrue(regionFile.toString() in walked)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun createDirectoryIsStrictWhileCreateDirectoriesRemainsIdempotent() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-create-directory-strict-")
        try {
            val regionDir = Path(tempDir.resolve("region").toString())

            Filesystem.createDirectory(regionDir)

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.createDirectory(regionDir)
                }

            assertEquals(FilesystemErrorCode.ALREADY_EXISTS, error.code)
            assertEquals(FilesystemOperation.MKDIR, error.operationKind)
            assertEquals(regionDir, error.path)

            Filesystem.createDirectories(regionDir)
            assertTrue(Filesystem.stat(regionDir).isDirectory)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun createDirectoryRejectsExistingDirectorySymlink() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-create-directory-symlink-")
        try {
            val targetDir = tempDir.resolve("region-target")
            val link = tempDir.resolve("region-link")
            Files.createDirectories(targetDir)
            try {
                Files.createSymbolicLink(link, targetDir.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.createDirectory(Path(link.toString()))
                }

            assertEquals(FilesystemErrorCode.ALREADY_EXISTS, error.code)
            assertEquals(FilesystemOperation.MKDIR, error.operationKind)
            assertEquals(Path(link.toString()), error.path)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun directoryListingExposesStreamingAndSortedHelpers() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-listing-")
        try {
            val regionDir = Path(tempDir.resolve("region").toString())
            val first = Path(tempDir.resolve("region").resolve("r.10.-2.mca").toString())
            val second = Path(tempDir.resolve("region").resolve("r.2.3.mca").toString())

            Filesystem.createDirectories(regionDir)
            Filesystem.atomicReplaceBytes(second, "second".encodeToByteArray())
            Filesystem.atomicReplaceBytes(first, "first".encodeToByteArray())

            val streamed = mutableListOf<String>()
            Filesystem.listEach(regionDir) { streamed += it.toString() }

            assertEquals(setOf(first.toString(), second.toString()), streamed.toSet())
            assertEquals(
                listOf(first.toString(), second.toString()).sorted(),
                Filesystem.listSorted(regionDir).map { it.toString() },
            )
            assertEquals(
                setOf(first.toString(), second.toString()),
                Filesystem.list(regionDir).map { it.toString() }.toSet(),
            )
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun directoryEntryApisExposeRelativeNamesAndTypeHints() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-directory-entries-")
        try {
            val regionDir = Path(tempDir.resolve("region").toString())
            val nestedDir = Path(tempDir.resolve("region").resolve("nested").toString())
            val file = Path(tempDir.resolve("region").resolve("r.4.4.mca").toString())
            Filesystem.createDirectories(nestedDir)
            Filesystem.atomicReplaceBytes(file, "payload".encodeToByteArray())

            val listed = Filesystem.listEntries(regionDir)
            assertEquals(setOf(entryName("nested"), entryName("r.4.4.mca")), listed.map { it.name }.toSet())
            assertEquals(
                setOf(
                    Path(tempDir.resolve("region").resolve("nested").toString()),
                    Path(tempDir.resolve("region").resolve("r.4.4.mca").toString()),
                ),
                listed.mapNotNull { it.path }.toSet(),
            )
            assertEquals(
                EntryType.DIRECTORY,
                listed.single { it.name == entryName("nested") }.typeHint,
            )
            assertEquals(
                EntryType.FILE,
                listed.single { it.name == entryName("r.4.4.mca") }.typeHint,
            )
            assertNotNull(listed.single { it.name == entryName("nested") }.metadata)
            assertNotNull(listed.single { it.name == entryName("r.4.4.mca") }.metadata)
            assertEquals(
                listOf("nested", "r.4.4.mca"),
                Filesystem.listEntriesSorted(regionDir).map { it.name.toString() },
            )

            Filesystem.openDirectory(regionDir).use { directory ->
                val streamed = mutableListOf<DirectoryEntry>()
                directory.listEntriesEach(streamed::add)
                assertEquals(setOf(entryName("nested"), entryName("r.4.4.mca")), streamed.map { it.name }.toSet())
                assertEquals(
                    setOf(
                        Path(tempDir.resolve("region").resolve("nested").toString()),
                        Path(tempDir.resolve("region").resolve("r.4.4.mca").toString()),
                    ),
                    streamed.mapNotNull { it.path }.toSet(),
                )
                assertEquals(
                    EntryType.DIRECTORY,
                    streamed.single { it.name == entryName("nested") }.typeHint,
                )
                assertEquals(
                    EntryType.FILE,
                    streamed.single { it.name == entryName("r.4.4.mca") }.typeHint,
                )
                assertNotNull(streamed.single { it.name == entryName("nested") }.metadata)
                assertNotNull(streamed.single { it.name == entryName("r.4.4.mca") }.metadata)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun walkEntriesExposeDepthAndCachedMetadata() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-walk-entries-")
        try {
            val root = Path(tempDir.resolve("world").toString())
            val regionDir = Path(tempDir.resolve("world").resolve("region").toString())
            val nestedDir = Path(tempDir.resolve("world").resolve("region").resolve("nested").toString())
            val file = Path(tempDir.resolve("world").resolve("region").resolve("nested").resolve("r.4.4.mca").toString())

            Filesystem.createDirectories(nestedDir)
            Filesystem.atomicReplaceBytes(file, "payload".encodeToByteArray())

            val walked = Filesystem.walkEntries(root)

            assertEquals(
                listOf(root, regionDir, nestedDir, file),
                walked.map { it.path },
            )
            assertEquals(listOf(0, 1, 2, 3), walked.map { it.depth })
            assertEquals(
                listOf(EntryType.DIRECTORY, EntryType.DIRECTORY, EntryType.DIRECTORY, EntryType.FILE),
                walked.map { it.typeHint },
            )
            assertEquals(
                listOf(Path("world"), Path("region"), Path("nested"), Path("r.4.4.mca")),
                walked.map { it.name },
            )
            assertEquals(
                walked.map { it.path },
                Filesystem.walkEntriesSequence(root).map { it.path }.toList(),
            )
            assertEquals(
                walked.map { it.path },
                Filesystem.walkSequence(root).toList(),
            )
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun statAndExistsTreatNotDirectoryPathsAsMissing() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-enotdir-")
        try {
            val file = tempDir.resolve("level.dat")
            Files.writeString(file, "root-file")
            val child = Path(file.resolve("child").toString())

            val error = assertFailsWith<FilesystemException> { Filesystem.stat(child) }
            val result = Filesystem.statResult(child)

            assertEquals(FilesystemErrorCode.NOT_FOUND, error.code)
            assertEquals(StatResult.Missing(child), result)
            assertFalse(Filesystem.exists(child))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun openWriteOnlyReturnsWritableHandleAndWrites() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-write-only-")
        try {
            val file = Path(tempDir.resolve("r.3.4.mca").toString())
            val handle: WritableFileHandle = Filesystem.openWriteOnly(file, create = true, truncateExisting = true)
            handle.use {
                val payload = "write-only".encodeToByteArray()
                assertEquals(payload.size, it.writeFullyAt(0L, payload))
                it.truncate(payload.size.toLong())
                it.sync(SyncMode.FULL)
            }

            Filesystem.openReadOnly(file).use { verify ->
                val bytes = ByteArray("write-only".length)
                assertEquals(bytes.size, verify.readUpToAt(0L, bytes))
                assertEquals("write-only", bytes.decodeToString())
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun wholeFileConvenienceReadAndWriteApisWork() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-whole-file-")
        try {
            val file = Path(tempDir.resolve("region").resolve("r.3.5.mca").toString())

            Filesystem.writeAllBytes(
                path = file,
                bytes = "payload-v1".encodeToByteArray(),
                createParentDirectories = true,
            )
            assertEquals("payload-v1", Filesystem.readAllBytes(file).decodeToString())

            Filesystem.writeAllBytes(file, "v2".encodeToByteArray())
            assertEquals("v2", Filesystem.readAllBytes(file).decodeToString())
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun writeAllBytesCreateParentDirectoriesHonorsFollowSymlinkParent() {
        if (isWindowsHost()) {
            return
        }

        val tempDir = Files.createTempDirectory("kotlin-filesystem-write-all-bytes-follow-parent-")
        try {
            val realDir = tempDir.resolve("real-region")
            val link = tempDir.resolve("region-link")
            val file = Path(link.resolve("r.3.5.mca").toString())
            Files.createDirectories(realDir)
            try {
                Files.createSymbolicLink(link, realDir.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            Filesystem.writeAllBytes(
                path = file,
                bytes = "payload".encodeToByteArray(),
                createParentDirectories = true,
                symlinkPolicy = SymlinkPolicy.Follow,
            )

            assertEquals("payload", Files.readString(realDir.resolve("r.3.5.mca")))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun writeAllBytesCreateParentDirectoriesPropagatesCreationAttributes() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-write-all-bytes-parent-create-attrs-")
        try {
            if (Files.getFileAttributeView(tempDir, PosixFileAttributeView::class.java) == null) {
                return
            }
            val parent = Path(tempDir.resolve("region").toString())
            val file = Path(tempDir.resolve("region").resolve("r.3.5.mca").toString())

            Filesystem.writeAllBytes(
                path = file,
                bytes = "payload".encodeToByteArray(),
                createParentDirectories = true,
                creationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x1C0)),
            )

            assertEquals(0x1C0, assertNotNull(Filesystem.stat(parent).permissions).modeBits and 0x1FF)
            assertEquals("payload", Filesystem.readAllBytes(file).decodeToString())
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun writeAllBytesRejectAnyInPathValidatesBeforeCreatingParents() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-write-all-bytes-reject-")
        try {
            val realDir = tempDir.resolve("real-region")
            val link = tempDir.resolve("region-link")
            val escapedDir = realDir.resolve("created-through-link")
            val file = Path(link.resolve("created-through-link").resolve("r.3.5.mca").toString())
            Files.createDirectories(realDir)
            try {
                Files.createSymbolicLink(link, realDir.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.writeAllBytes(
                        path = file,
                        bytes = "payload".encodeToByteArray(),
                        createParentDirectories = true,
                        symlinkPolicy = SymlinkPolicy.RejectAnyInPath,
                    )
                }

            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code)
            assertEquals(FilesystemOperation.WRITE_ALL_BYTES, error.operationKind)
            assertFalse(Files.exists(escapedDir))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun appendConvenienceApisAppendAtCurrentEndOfFile() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-append-")
        try {
            val file = Path(tempDir.resolve("r.3.6.mca").toString())
            Filesystem.writeAllBytes(file, "hello".encodeToByteArray())

            Filesystem.openAppend(file).use { handle ->
                assertEquals(5L, handle.append(", ".encodeToByteArray()))
                assertEquals(7L, handle.append("world".encodeToByteArray()))
            }
            assertEquals(12L, Filesystem.appendBytes(file, "!".encodeToByteArray()))

            assertEquals("hello, world!", Filesystem.readAllBytes(file).decodeToString())
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun atomicAppendApisUseProviderAppendMode() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-atomic-append-")
        try {
            val file = Path(tempDir.resolve("r.3.7.mca").toString())
            Filesystem.writeAllBytes(file, "a".encodeToByteArray())

            Filesystem.openAtomicAppend(file).use { handle ->
                assertEquals(1L, handle.size())
                assertEquals(2, handle.append("bc".encodeToByteArray()))
                handle.sync(SyncMode.DATA)
            }
            assertEquals(1, Filesystem.appendBytesAtomically(file, "d".encodeToByteArray()))

            assertEquals("abcd", Filesystem.readAllBytes(file).decodeToString())
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun importedFileChannelsRespectBorrowedAndAdoptedOwnership() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-import-file-channel-")
        try {
            val file = tempDir.resolve("r.4.8.mca")
            val path = Path(file.toString())
            Files.write(file, "seed".encodeToByteArray())

            val borrowedChannel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)
            Filesystem.importFileChannel(path, borrowedChannel, HandleImportOwnership.BORROW).use { handle ->
                assertTrue(handle.borrowFileChannel() === borrowedChannel)
                val payload = "borrowed-channel".encodeToByteArray()
                assertEquals(payload.size, handle.writeFullyAt(0L, payload))
                handle.truncate(payload.size.toLong())
            }
            assertTrue(borrowedChannel.isOpen)
            assertEquals("borrowed-channel", Files.readString(file))
            borrowedChannel.close()

            val adoptedChannel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)
            Filesystem.importFileChannel(path, adoptedChannel, HandleImportOwnership.TAKE_OWNERSHIP).use { handle ->
                val payload = "adopted-channel".encodeToByteArray()
                assertEquals(payload.size, handle.writeFullyAt(0L, payload))
                handle.truncate(payload.size.toLong())
            }
            assertFalse(adoptedChannel.isOpen)
            assertEquals("adopted-channel", Files.readString(file))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun importedAtomicAppendChannelsRequireExplicitUnsafeOptIn() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-import-append-channel-")
        try {
            val file = tempDir.resolve("r.4.8.append.mca")
            val path = Path(file.toString())
            Files.write(file, "seed".encodeToByteArray())

            FileChannel.open(file, StandardOpenOption.WRITE, StandardOpenOption.APPEND).use { channel ->
                val error =
                    assertFailsWith<FilesystemException> {
                        Filesystem.importAtomicAppendFileChannel(path, channel, HandleImportOwnership.BORROW)
                    }
                assertEquals(FilesystemErrorCode.UNSUPPORTED, error.code)
                assertEquals(FilesystemOperation.FILE_CHANNEL, error.operationKind)
                assertEquals(path, error.path)
                assertTrue(error.message.orEmpty().contains("unsafe = true"))
                assertTrue(channel.isOpen)

                Filesystem.importAtomicAppendFileChannel(
                    path,
                    channel,
                    HandleImportOwnership.BORROW,
                    unsafe = true,
                ).use { handle ->
                    assertEquals(3, handle.append("::+".encodeToByteArray()))
                }
                assertTrue(channel.isOpen)
            }

            assertEquals("seed::+", Files.readString(file))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun fileChannelExportMakesBorrowExplicitAndDuplicateUnsupported() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-export-file-channel-")
        try {
            val file = Path(tempDir.resolve("r.4.9.mca").toString())

            Filesystem.openReadWrite(file, create = true).use { handle ->
                val borrowed = handle.borrowFileChannel()
                assertTrue(borrowed.isOpen)

                val error =
                    assertFailsWith<FilesystemException> {
                        handle.duplicateFileChannel()
                    }

                assertEquals(FilesystemErrorCode.UNSUPPORTED, error.code)
                assertEquals(FilesystemOperation.FILE_CHANNEL, error.operationKind)
                assertEquals(file, error.path)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun openAtomicAppendReportsItsOwnOperationForDirectoryFailures() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-atomic-append-dir-")
        try {
            val regionDir = Path(tempDir.resolve("region").toString())
            Filesystem.createDirectories(regionDir)

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.openAtomicAppend(regionDir)
                }

            assertEquals(FilesystemErrorCode.IS_DIRECTORY, error.code)
            assertEquals(FilesystemOperation.OPEN_ATOMIC_APPEND, error.operationKind)
            assertEquals(regionDir, error.path)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun copyConvenienceCopiesBytesAndHonorsReplaceExisting() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-copy-")
        try {
            val source = Path(tempDir.resolve("source.mca").toString())
            val target = Path(tempDir.resolve("target.mca").toString())
            val payload = "copied-payload".repeat(64).encodeToByteArray()
            Filesystem.writeAllBytes(source, payload)

            val copied = Filesystem.copy(source, target)
            assertEquals(payload.size.toLong(), copied)
            assertContentEquals(payload, Filesystem.readAllBytes(target))

            val alreadyExists =
                assertFailsWith<FilesystemException> {
                    Filesystem.copy(source, target)
                }
            assertEquals(FilesystemErrorCode.ALREADY_EXISTS, alreadyExists.code)

            Filesystem.writeAllBytes(source, "replacement".encodeToByteArray())
            val replaced = Filesystem.copy(source, target, replaceExisting = true)
            assertEquals("replacement".length.toLong(), replaced)
            assertEquals("replacement", Filesystem.readAllBytes(target).decodeToString())
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun copyTreeCopiesDirectoryRootsAndReportsCounts() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-copy-tree-")
        try {
            val source = tempDir.resolve("source")
            val target = tempDir.resolve("target")
            Files.createDirectories(source.resolve("nested"))
            Files.writeString(source.resolve("alpha.txt"), "alpha")
            Files.writeString(source.resolve("nested").resolve("beta.txt"), "beta")

            val result = Filesystem.copyTree(Path(source.toString()), Path(target.toString()))

            assertTrue(Files.isDirectory(target))
            assertEquals("alpha", Files.readString(target.resolve("alpha.txt")))
            assertEquals("beta", Files.readString(target.resolve("nested").resolve("beta.txt")))
            assertEquals(9L, result.bytesCopied)
            assertEquals(2L, result.filesCopied)
            assertEquals(0L, result.symlinksCopied)
            assertEquals(2L, result.directoriesCreated)
            assertEquals(0L, result.entriesDeleted)
            assertEquals(0L, result.entriesReplaced)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun copyTreeUsesCloneOrSparseStrategyByDefault() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-copy-tree-strategy-default-")
        try {
            val source = tempDir.resolve("source")
            val target = tempDir.resolve("target")
            Files.createDirectories(source)
            Files.write(source.resolve("region.bin"), byteArrayOf(0, 0, 0, 0, 7, 8, 9, 0, 0, 0, 10))

            val result = Filesystem.copyTree(Path(source.toString()), Path(target.toString()))

            assertContentEquals(
                byteArrayOf(0, 0, 0, 0, 7, 8, 9, 0, 0, 0, 10),
                Files.readAllBytes(target.resolve("region.bin")),
            )
            assertEquals(1L, result.filesCopied)
            assertEquals(0L, result.bufferedFilesCopied)
            assertEquals(1L, result.fastCopiedFiles)
            assertEquals(0L, result.sparseAwareFilesCopied)
            assertEquals(0L, result.clonedFilesCopied)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun copyTreeCanForceBufferedTransferStrategy() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-copy-tree-strategy-buffered-")
        try {
            val source = tempDir.resolve("source")
            val target = tempDir.resolve("target")
            Files.createDirectories(source)
            Files.write(source.resolve("region.bin"), byteArrayOf(0, 0, 0, 0, 7, 8, 9, 0, 0, 0, 10))

            val result =
                Filesystem.copyTree(
                    Path(source.toString()),
                    Path(target.toString()),
                    TreeTransferOptions(transferStrategy = TreeTransferStrategy.BUFFERED),
                )

            assertContentEquals(
                byteArrayOf(0, 0, 0, 0, 7, 8, 9, 0, 0, 0, 10),
                Files.readAllBytes(target.resolve("region.bin")),
            )
            assertEquals(1L, result.filesCopied)
            assertEquals(1L, result.bufferedFilesCopied)
            assertEquals(0L, result.sparseAwareFilesCopied)
            assertEquals(0L, result.clonedFilesCopied)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun syncTreeReplacesExistingEntriesWithoutDeletingExtraneousOnes() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-sync-tree-")
        try {
            val source = tempDir.resolve("source")
            val target = tempDir.resolve("target")
            Files.createDirectories(source.resolve("nested"))
            Files.createDirectories(target)
            Files.writeString(source.resolve("keep.txt"), "new-keep")
            Files.writeString(source.resolve("nested").resolve("fresh.txt"), "fresh")
            Files.writeString(target.resolve("keep.txt"), "old-keep")
            Files.writeString(target.resolve("extra.txt"), "extra")

            val result = Filesystem.syncTree(Path(source.toString()), Path(target.toString()))

            assertEquals("new-keep", Files.readString(target.resolve("keep.txt")))
            assertEquals("fresh", Files.readString(target.resolve("nested").resolve("fresh.txt")))
            assertEquals("extra", Files.readString(target.resolve("extra.txt")))
            assertEquals(13L, result.bytesCopied)
            assertEquals(2L, result.filesCopied)
            assertEquals(1L, result.directoriesCreated)
            assertEquals(0L, result.entriesDeleted)
            assertEquals(1L, result.entriesReplaced)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun replaceTreeMirrorsTargetAndDeletesExtraneousEntries() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-replace-tree-")
        try {
            val source = tempDir.resolve("source")
            val target = tempDir.resolve("target")
            Files.createDirectories(source.resolve("nested"))
            Files.createDirectories(target.resolve("swap.txt"))
            Files.writeString(source.resolve("keep.txt"), "new-keep")
            Files.writeString(source.resolve("nested").resolve("fresh.txt"), "fresh")
            Files.writeString(source.resolve("swap.txt"), "swap")
            Files.writeString(target.resolve("keep.txt"), "old-keep")
            Files.writeString(target.resolve("extra.txt"), "extra")
            Files.writeString(target.resolve("swap.txt").resolve("old.bin"), "old")

            val result = Filesystem.replaceTree(Path(source.toString()), Path(target.toString()))

            assertEquals("new-keep", Files.readString(target.resolve("keep.txt")))
            assertEquals("fresh", Files.readString(target.resolve("nested").resolve("fresh.txt")))
            assertEquals("swap", Files.readString(target.resolve("swap.txt")))
            assertFalse(Files.exists(target.resolve("extra.txt")))
            assertEquals(17L, result.bytesCopied)
            assertEquals(3L, result.filesCopied)
            assertEquals(1L, result.directoriesCreated)
            assertEquals(3L, result.entriesDeleted)
            assertEquals(2L, result.entriesReplaced)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun replaceTreeKeepsCaseOnlyMatchingTargetFilesOnCaseInsensitiveFilesystems() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-replace-tree-case-file-")
        try {
            if (!isCaseInsensitiveDirectory(tempDir)) {
                return
            }

            val source = tempDir.resolve("source")
            val target = tempDir.resolve("target")
            Files.createDirectories(source)
            Files.createDirectories(target)
            Files.writeString(source.resolve("foo.txt"), "new")
            Files.writeString(target.resolve("Foo.txt"), "old")

            val result = Filesystem.replaceTree(Path(source.toString()), Path(target.toString()))

            val targetEntries = Filesystem.list(Path(target.toString())).map(::fileNameOf)
            assertEquals(1, targetEntries.size)
            assertTrue(targetEntries.single().equals("foo.txt", ignoreCase = true))
            assertEquals("new", Files.readString(target.resolve(targetEntries.single())))
            assertEquals(0L, result.entriesDeleted)
            assertEquals(1L, result.entriesReplaced)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun replaceTreeKeepsCaseOnlyMatchingTargetDirectoriesOnCaseInsensitiveFilesystems() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-replace-tree-case-dir-")
        try {
            if (!isCaseInsensitiveDirectory(tempDir)) {
                return
            }

            val source = tempDir.resolve("source")
            val target = tempDir.resolve("target")
            Files.createDirectories(source.resolve("foo"))
            Files.createDirectories(target.resolve("Foo"))
            Files.writeString(source.resolve("foo").resolve("fresh.txt"), "fresh")
            Files.writeString(target.resolve("Foo").resolve("stale.txt"), "stale")

            val result = Filesystem.replaceTree(Path(source.toString()), Path(target.toString()))

            val targetEntries = Filesystem.list(Path(target.toString())).map(::fileNameOf)
            assertEquals(1, targetEntries.size)
            val survivingDirectory = targetEntries.single()
            assertTrue(survivingDirectory.equals("foo", ignoreCase = true))
            val survivingPath = target.resolve(survivingDirectory)
            assertEquals("fresh", Files.readString(survivingPath.resolve("fresh.txt")))
            assertFalse(Files.exists(survivingPath.resolve("stale.txt")))
            assertEquals(1L, result.entriesDeleted)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun replaceTreePreservesDirectoryMetadataAndCountsDirectoryEntries() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-replace-tree-directory-metadata-")
        try {
            val source = tempDir.resolve("source")
            val sourceNested = source.resolve("nested")
            val target = tempDir.resolve("target")
            val targetNested = target.resolve("nested")
            val sourceRootModifiedAt = Instant.fromEpochMilliseconds(1_700_002_111_000L)
            val sourceNestedModifiedAt = Instant.fromEpochMilliseconds(1_700_002_222_000L)

            Files.createDirectories(sourceNested)
            Files.createDirectories(targetNested)
            Files.writeString(sourceNested.resolve("fresh.txt"), "fresh")
            Files.writeString(targetNested.resolve("fresh.txt"), "stale")
            Files.writeString(target.resolve("extra.txt"), "extra")
            Filesystem.setTimestamps(Path(sourceNested.toString()), FileTimestampUpdate(modifiedAt = sourceNestedModifiedAt))
            Filesystem.setTimestamps(Path(source.toString()), FileTimestampUpdate(modifiedAt = sourceRootModifiedAt))

            val result =
                Filesystem.replaceTree(
                    Path(source.toString()),
                    Path(target.toString()),
                    TreeTransferOptions(
                        metadataPreservation =
                            MetadataPreservationProfile(
                                MetadataPreservationAspect.LAST_MODIFIED_TIME,
                            ),
                    ),
                )

            assertEquals("fresh", Files.readString(targetNested.resolve("fresh.txt")))
            assertFalse(Files.exists(target.resolve("extra.txt")))
            assertEquals(sourceRootModifiedAt, Filesystem.stat(Path(target.toString())).modifiedAt)
            assertEquals(sourceNestedModifiedAt, Filesystem.stat(Path(targetNested.toString())).modifiedAt)
            assertEquals(3L, result.metadataRequestedEntries)
            assertEquals(3L, result.metadataFullyAppliedEntries)
            assertEquals(0L, result.metadataPartiallyAppliedEntries)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun copyTreeRejectsOverlappingSourceAndTarget() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-copy-tree-overlap-")
        try {
            val source = tempDir.resolve("source")
            val target = source.resolve("nested").resolve("copy")
            Files.createDirectories(source.resolve("nested"))
            Files.writeString(source.resolve("region.mca"), "payload")

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.copyTree(Path(source.toString()), Path(target.toString()))
                }

            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code)
            assertEquals(FilesystemOperation.COPY_TREE, error.operationKind)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun treeTransfersRejectTargetsNestedThroughSymlinkAncestors() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-copy-tree-symlink-overlap-")
        try {
            val source = tempDir.resolve("source")
            val alias = tempDir.resolve("alias")
            Files.createDirectories(source.resolve("nested"))
            Files.writeString(source.resolve("region.mca"), "payload")

            try {
                Files.createSymbolicLink(alias, source.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            data class Case(
                val operation: FilesystemOperation,
                val run: (Path, Path) -> Unit,
            )

            val cases =
                listOf(
                    Case(FilesystemOperation.COPY_TREE) { sourcePath, targetPath ->
                        Filesystem.copyTree(sourcePath, targetPath)
                    },
                    Case(FilesystemOperation.SYNC_TREE) { sourcePath, targetPath ->
                        Filesystem.syncTree(sourcePath, targetPath)
                    },
                    Case(FilesystemOperation.REPLACE_TREE) { sourcePath, targetPath ->
                        Filesystem.replaceTree(sourcePath, targetPath)
                    },
                )

            for (case in cases) {
                val target = alias.resolve(case.operation.name.lowercase()).resolve("copy")
                val error =
                    assertFailsWith<FilesystemException>(case.operation.name) {
                        case.run(Path(source.toString()), Path(target.toString()))
                    }

                assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code, case.operation.name)
                assertEquals(case.operation, error.operationKind, case.operation.name)
                assertFalse(Filesystem.exists(Path(target.toString())), case.operation.name)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun sparseAwareCopySkipsZeroRunsWhenCopyingOpenHandles() {
        val source =
            ChunkedTestFileHandle(
                chunkSize = 4,
                initialBytes =
                    byteArrayOf(
                        0,
                        0,
                        0,
                        0,
                        1,
                        2,
                        3,
                        4,
                        0,
                        0,
                        0,
                        0,
                        5,
                        6,
                    ),
            )
        val target = ChunkedTestFileHandle(chunkSize = 32, initialBytes = byteArrayOf())

        val result = source.copySparseTo(target, bufferSize = 4)

        assertEquals(CopyMethod.SPARSE_AWARE, result.method)
        assertEquals(source.size(), result.bytesCopied)
        assertContentEquals(source.snapshot(), target.snapshot())
        assertEquals(2, target.writeCalls)
    }

    @Test
    fun sparseAwareCopyReportsBufferedMethodWhenNoZeroRunsExist() {
        val source = ChunkedTestFileHandle(chunkSize = 3, initialBytes = "abcdef".encodeToByteArray())
        val target = ChunkedTestFileHandle(chunkSize = 32, initialBytes = byteArrayOf())

        val result = source.copySparseTo(target, bufferSize = 4)

        assertEquals(CopyMethod.BUFFERED, result.method)
        assertEquals(source.size(), result.bytesCopied)
        assertContentEquals("abcdef".encodeToByteArray(), target.snapshot())
    }

    @Test
    fun cloneOrCopyFallsBackToSparseAwareCopyOnJvm() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-clone-or-copy-")
        try {
            val source = Path(tempDir.resolve("source.bin").toString())
            val target = Path(tempDir.resolve("target.bin").toString())
            val payload = byteArrayOf(0, 0, 0, 0, 7, 8, 9, 0, 0, 0, 10)
            Filesystem.writeAllBytes(source, payload)

            val result = Filesystem.cloneOrCopyResult(source, target)

            assertEquals(CopyMethod.FAST_COPY, result.method)
            assertEquals(payload.size.toLong(), result.bytesCopied)
            assertContentEquals(payload, Filesystem.readAllBytes(target))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun copyResultUsesFastCopyOnJvm() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-fast-copy-")
        try {
            val source = Path(tempDir.resolve("source.bin").toString())
            val target = Path(tempDir.resolve("target.bin").toString())
            val payload = ByteArray(256 * 1024) { index -> (index and 0x7F).toByte() }
            Filesystem.writeAllBytes(source, payload)

            val result = Filesystem.copyResult(source, target, CopyOptions())

            assertEquals(CopyMethod.FAST_COPY, result.method)
            assertTrue(result.usedFastCopy)
            assertEquals(payload.size.toLong(), result.bytesCopied)
            assertContentEquals(payload, Filesystem.readAllBytes(target))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun copyOptionsMetadataPreservationCanPreservePermissionsAndTimestamps() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-copy-metadata-")
        try {
            val source = tempDir.resolve("source.bin")
            val target = Path(tempDir.resolve("target.bin").toString())
            Files.writeString(source, "copy-with-metadata")

            val sourceTime = FileTime.fromMillis(1_700_000_000_000L)
            Files.getFileAttributeView(source, java.nio.file.attribute.BasicFileAttributeView::class.java)
                ?.setTimes(sourceTime, sourceTime, sourceTime)

            val sourcePosixView = Files.getFileAttributeView(source, PosixFileAttributeView::class.java)
            val sourcePermissions =
                if (sourcePosixView != null) {
                    val permissions =
                        setOf(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.GROUP_READ,
                        )
                    Files.setPosixFilePermissions(source, permissions)
                    permissions
                } else {
                    null
                }

            val result =
                Filesystem.copyResult(
                source = Path(source.toString()),
                target = target,
                options =
                    CopyOptions(
                        metadataPreservation =
                            MetadataPreservationProfile.PERMISSIONS +
                                TIMESTAMPS_WITH_CREATION,
                    ),
                )

            assertEquals("copy-with-metadata", Filesystem.readAllBytes(target).decodeToString())
            assertEquals(sourceTime.toMillis(), Files.getLastModifiedTime(java.nio.file.Path.of(target.toString())).toMillis())
            assertTrue(MetadataPreservationAspect.LAST_MODIFIED_TIME in result.metadataPreservation.applied)
            assertTrue(MetadataPreservationAspect.LAST_ACCESSED_TIME in result.metadataPreservation.applied)
            assertTrue(MetadataPreservationAspect.CREATION_TIME in result.metadataPreservation.applied)
            if (sourcePermissions != null) {
                assertEquals(sourcePermissions, Files.getPosixFilePermissions(java.nio.file.Path.of(target.toString())))
                assertTrue(MetadataPreservationAspect.POSIX_MODE in result.metadataPreservation.applied)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun copyOptionsMetadataPreservationCanPreserveOwnerAndGroupWhenViewsExist() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-copy-owner-group-")
        try {
            val source = tempDir.resolve("source.bin")
            val target = tempDir.resolve("target.bin")
            Files.writeString(source, "copy-owner-group")

            val sourceOwnerView = Files.getFileAttributeView(source, FileOwnerAttributeView::class.java)
            val targetOwnerView = Files.getFileAttributeView(target, FileOwnerAttributeView::class.java)
            if (sourceOwnerView == null || targetOwnerView == null) {
                return
            }

            val sourcePosixView = Files.getFileAttributeView(source, PosixFileAttributeView::class.java)
            val targetPosixView = Files.getFileAttributeView(target, PosixFileAttributeView::class.java)

            val result =
                Filesystem.copyResult(
                    source = Path(source.toString()),
                    target = Path(target.toString()),
                    options =
                        CopyOptions(
                            metadataPreservation =
                                MetadataPreservationProfile(
                                    MetadataPreservationAspect.OWNER,
                                    MetadataPreservationAspect.GROUP,
                                ),
                        ),
                )

            assertEquals(sourceOwnerView.owner.name, assertNotNull(targetOwnerView.owner).name)
            assertTrue(MetadataPreservationAspect.OWNER in result.metadataPreservation.applied)
            if (sourcePosixView != null && targetPosixView != null) {
                assertEquals(sourcePosixView.readAttributes().group().name, targetPosixView.readAttributes().group().name)
                assertTrue(MetadataPreservationAspect.GROUP in result.metadataPreservation.applied)
            } else {
                assertFalse(MetadataPreservationAspect.GROUP in result.metadataPreservation.applied)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun copyFileMetadataUsesProvidedSnapshotTimestampsForFilesAndDirectories() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-copy-metadata-snapshot-")
        try {
            val sourceFile = tempDir.resolve("source.bin")
            val targetFile = tempDir.resolve("target.bin")
            val sourceDir = tempDir.resolve("source-dir")
            val targetDir = tempDir.resolve("target-dir")
            Files.writeString(sourceFile, "snapshot-source")
            Files.writeString(targetFile, "target")
            Files.createDirectories(sourceDir)
            Files.createDirectories(targetDir)

            val liveModifiedAt = Instant.fromEpochMilliseconds(1_700_000_300_000L)
            val liveAccessedAt = Instant.fromEpochMilliseconds(1_700_000_301_000L)
            val snapshotModifiedAt = Instant.fromEpochMilliseconds(1_700_000_111_000L)
            val snapshotAccessedAt = Instant.fromEpochMilliseconds(1_700_000_112_000L)

            Filesystem.setTimestamps(
                Path(sourceFile.toString()),
                FileTimestampUpdate(
                    modifiedAt = liveModifiedAt,
                    accessedAt = liveAccessedAt,
                ),
            )
            Filesystem.setTimestamps(
                Path(sourceDir.toString()),
                FileTimestampUpdate(
                    modifiedAt = liveModifiedAt,
                    accessedAt = liveAccessedAt,
                ),
            )

            val requestedTimestamps =
                MetadataPreservationProfile(
                    MetadataPreservationAspect.LAST_MODIFIED_TIME,
                    MetadataPreservationAspect.LAST_ACCESSED_TIME,
                )
            val snapshotFileMetadata =
                FileMetadata(
                    path = Path(sourceFile.toString()),
                    type = EntryType.FILE,
                    modifiedAt = snapshotModifiedAt,
                    accessedAt = snapshotAccessedAt,
                )
            val snapshotDirectoryMetadata =
                FileMetadata(
                    path = Path(sourceDir.toString()),
                    type = EntryType.DIRECTORY,
                    modifiedAt = snapshotModifiedAt,
                    accessedAt = snapshotAccessedAt,
                )

            val fileApplied =
                PlatformFilesystem.copyFileMetadata(
                    source = Path(sourceFile.toString()),
                    target = Path(targetFile.toString()),
                    followSourceSymlinks = true,
                    followTargetSymlinks = true,
                    sourceMetadataSnapshot = snapshotFileMetadata,
                    preservation = requestedTimestamps,
                )
            val directoryApplied =
                PlatformFilesystem.copyFileMetadata(
                    source = Path(sourceDir.toString()),
                    target = Path(targetDir.toString()),
                    followSourceSymlinks = true,
                    followTargetSymlinks = true,
                    sourceMetadataSnapshot = snapshotDirectoryMetadata,
                    preservation = requestedTimestamps,
                )

            assertEquals(requestedTimestamps, fileApplied)
            assertEquals(requestedTimestamps, directoryApplied)
            assertEquals(snapshotModifiedAt, Filesystem.stat(Path(targetFile.toString())).modifiedAt)
            assertEquals(snapshotAccessedAt, Filesystem.stat(Path(targetFile.toString())).accessedAt)
            assertEquals(snapshotModifiedAt, Filesystem.stat(Path(targetDir.toString())).modifiedAt)
            assertEquals(snapshotAccessedAt, Filesystem.stat(Path(targetDir.toString())).accessedAt)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun copyPreservesMetadataFromFollowedSourceSymlink() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-copy-followed-source-symlink-")
        try {
            val source = tempDir.resolve("source.bin")
            val sourceLink = tempDir.resolve("source-link.bin")
            val target = tempDir.resolve("target.bin")
            Files.writeString(source, "copy-through-link")

            val sourceTime = FileTime.fromMillis(1_700_000_111_000L)
            Files.getFileAttributeView(source, java.nio.file.attribute.BasicFileAttributeView::class.java)
                ?.setTimes(sourceTime, sourceTime, sourceTime)

            try {
                Files.createSymbolicLink(sourceLink, source.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            Filesystem.copy(
                source = Path(sourceLink.toString()),
                target = Path(target.toString()),
                options =
                    CopyOptions(
                        metadataPreservation = MetadataPreservationProfile.TIMESTAMPS,
                        sourceSymlinkPolicy = SymlinkPolicy.Follow,
                    ),
            )

            assertEquals("copy-through-link", Files.readString(target))
            assertEquals(sourceTime.toMillis(), Files.getLastModifiedTime(target).toMillis())
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun metadataPreservationProfileUsesExplicitProfiles() {
        assertEquals(
            MetadataPreservationProfile.PERMISSIONS + TIMESTAMPS_WITH_CREATION,
            ReplaceOptions(
                metadataPreservation = MetadataPreservationProfile.PERMISSIONS + TIMESTAMPS_WITH_CREATION,
            ).effectiveMetadataPreservation,
        )

        assertEquals(
            MetadataPreservationProfile.TIMESTAMPS,
            CopyOptions(
                metadataPreservation = MetadataPreservationProfile.TIMESTAMPS,
            ).effectiveMetadataPreservation,
        )
    }

    @Test
    fun copyCanCopySymbolicLinkItself() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-copy-link-itself-")
        try {
            val source = tempDir.resolve("source.bin")
            val sourceLink = tempDir.resolve("source-link.bin")
            val copiedLink = tempDir.resolve("copied-link.bin")
            Files.writeString(source, "copy-link-itself")

            try {
                Files.createSymbolicLink(sourceLink, source.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            val copied =
                Filesystem.copy(
                    source = Path(sourceLink.toString()),
                    target = Path(copiedLink.toString()),
                    options = CopyOptions(sourceSymlinkPolicy = SymlinkPolicy.CopyLinkItself),
                )

            assertEquals(0L, copied)
            assertTrue(Files.isSymbolicLink(copiedLink))
            assertEquals(Path(source.fileName.toString()), Filesystem.readLink(Path(copiedLink.toString())))
            assertEquals(
                "copy-link-itself",
                Filesystem.readAllBytes(Path(copiedLink.toString()), symlinkPolicy = SymlinkPolicy.Follow).decodeToString(),
            )
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun copyCanCopyDanglingSymbolicLinkItself() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-copy-dangling-link-itself-")
        try {
            val sourceLink = tempDir.resolve("source-link.bin")
            val copiedLink = tempDir.resolve("copied-link.bin")
            val missingTarget = Path("missing-target.bin")

            try {
                Files.createSymbolicLink(sourceLink, java.nio.file.Path.of(missingTarget.toString()))
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            val copied =
                Filesystem.copy(
                    source = Path(sourceLink.toString()),
                    target = Path(copiedLink.toString()),
                    options = CopyOptions(sourceSymlinkPolicy = SymlinkPolicy.CopyLinkItself),
                )

            assertEquals(0L, copied)
            assertTrue(Files.isSymbolicLink(copiedLink))
            val info = Filesystem.readLinkInfo(Path(copiedLink.toString()))
            assertEquals(LinkKind.SYMBOLIC_LINK, info.kind)
            assertEquals(missingTarget, info.target)
            assertTrue(info.isRelative)
            assertNull(info.targetIsDirectoryHint)
            val missing = assertFailsWith<FilesystemException> {
                Filesystem.stat(Path(copiedLink.toString()), followSymlinks = true)
            }
            assertEquals(FilesystemErrorCode.NOT_FOUND, missing.code)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun copyRejectsSameFileAliasesBeforeReplaceExistingCanTruncateSource() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-copy-same-file-")
        try {
            val source = Path(tempDir.resolve("source.mca").toString())
            val linked = Path(tempDir.resolve("linked.mca").toString())
            val alias = Path(tempDir.resolve("nested").resolve("..").resolve("source.mca").toString())
            Files.createDirectories(tempDir.resolve("nested"))
            Filesystem.writeAllBytes(source, "original-source".encodeToByteArray())

            try {
                Filesystem.createHardLink(linked, source)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            val hardLinkError =
                assertFailsWith<FilesystemException> {
                    Filesystem.copy(source, linked, replaceExisting = true)
                }
            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, hardLinkError.code)

            val normalizedAliasError =
                assertFailsWith<FilesystemException> {
                    Filesystem.copy(source, alias, replaceExisting = true)
                }
            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, normalizedAliasError.code)

            assertEquals("original-source", Filesystem.readAllBytes(source).decodeToString())
            assertEquals("original-source", Filesystem.readAllBytes(linked).decodeToString())
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun copyRejectsFollowedTargetSymlinkToSourceBeforeTruncation() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-copy-symlink-target-")
        try {
            val source = tempDir.resolve("source.mca")
            val targetLink = tempDir.resolve("target-link.mca")
            Files.writeString(source, "source-through-link")

            try {
                Files.createSymbolicLink(targetLink, source.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.copy(
                        source = Path(source.toString()),
                        target = Path(targetLink.toString()),
                        replaceExisting = true,
                        targetSymlinkPolicy = SymlinkPolicy.Follow,
                    )
                }
            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code)
            assertEquals("source-through-link", Files.readString(source))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun openModesRejectDirectoryTargets() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-open-dir-")
        try {
            val dir = Path(tempDir.resolve("region").toString())
            Filesystem.createDirectories(dir)

            val readOnly =
                assertFailsWith<FilesystemException> {
                    Filesystem.openReadOnly(dir)
                }
            assertEquals(FilesystemErrorCode.IS_DIRECTORY, readOnly.code)

            val writeOnly =
                assertFailsWith<FilesystemException> {
                    Filesystem.openWriteOnly(dir)
                }
            assertEquals(FilesystemErrorCode.IS_DIRECTORY, writeOnly.code)

            val readWrite =
                assertFailsWith<FilesystemException> {
                    Filesystem.openReadWrite(dir)
                }
            assertEquals(FilesystemErrorCode.IS_DIRECTORY, readWrite.code)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun directoryHandleListsRelativeEntriesAndOpensChildren() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-dir-handle-")
        try {
            val regionDir = Path(tempDir.resolve("region").toString())
            val regionFile = Path(tempDir.resolve("region").resolve("r.0.0.mca").toString())
            val nestedDir = Path(tempDir.resolve("region").resolve("nested").toString())
            val nestedFile = Path(tempDir.resolve("region").resolve("nested").resolve("r.0.1.mca").toString())
            Filesystem.createDirectories(nestedDir)
            Filesystem.writeAllBytes(regionFile, "region-0".encodeToByteArray())
            Filesystem.writeAllBytes(nestedFile, "region-1".encodeToByteArray())

            Filesystem.openDirectory(regionDir).use { directory ->
                assertEquals(listOf(entryName("nested"), entryName("r.0.0.mca")), directory.listSorted())
                assertTrue(directory.stat(entryName("r.0.0.mca")).isRegularFile)

                directory.openReadOnly(entryName("r.0.0.mca")).use { handle ->
                    val bytes = ByteArray("region-0".length)
                    assertEquals(bytes.size, handle.readUpToAt(0L, bytes))
                    assertEquals("region-0", bytes.decodeToString())
                }

                directory.openDirectory(entryName("nested")).use { nested ->
                    assertEquals(listOf(entryName("r.0.1.mca")), nested.listSorted())
                    nested.openReadOnly(entryName("r.0.1.mca")).use { handle ->
                        val bytes = ByteArray("region-1".length)
                        assertEquals(bytes.size, handle.readUpToAt(0L, bytes))
                        assertEquals("region-1", bytes.decodeToString())
                    }
                }
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun secureDirectoryHandleReopensListingStreamForRepeatedListCalls() {
        val secureStream =
            TrackingSecureDirectoryStream(
                listEntries =
                    listOf(
                        Paths.get("nested"),
                        Paths.get("r.0.0.mca"),
                    ),
            )
        val handle =
            JvmDirectoryHandle(
                path = Path("/virtual/region"),
                delegate = JvmFilesystemDelegate(desktopJvmFilesystemCapabilities(osName = "Linux")),
                secureStream = secureStream,
            )

        handle.use {
            val expected = listOf(entryName("nested"), entryName("r.0.0.mca"))
            assertEquals(expected, it.listSorted())
            assertEquals(expected, it.listSorted())
        }

        assertEquals(2, secureStream.listingOpenCount)
        assertEquals(0, secureStream.iteratorCalls)
        assertTrue(secureStream.closed)
    }

    @Test
    fun secureDirectoryHandleRejectsNonFileChannelChildOpens() {
        val childChannel = TrackingSeekableByteChannel()
        val secureStream = TrackingSecureDirectoryStream(byteChannelFactory = { childChannel })
        val handle =
            JvmDirectoryHandle(
                path = Path("/virtual/region"),
                delegate = JvmFilesystemDelegate(desktopJvmFilesystemCapabilities(osName = "Linux")),
                secureStream = secureStream,
            )

        handle.use {
            val exception =
                assertFailsWith<FilesystemException> {
                    it.openReadOnly(entryName("r.0.0.mca"))
                }
            assertEquals(FilesystemErrorCode.UNSUPPORTED, exception.code)
            assertEquals(FilesystemOperation.OPEN, exception.operationKind)
            assertTrue(childChannel.closed)
        }
    }

    @Test
    fun verifiedPathFallbackDirectoryHandleRejectsRetargetedPaths() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-dir-handle-stale-")
        try {
            val regionDir = tempDir.resolve("region")
            Files.createDirectories(regionDir)
            Files.writeString(regionDir.resolve("r.0.0.mca"), "region-0")

            val delegate = JvmFilesystemDelegate(desktopJvmFilesystemCapabilities(osName = "Linux"))
            val path = Path(regionDir.toString())
            val handle =
                JvmDirectoryHandle(
                    path = path,
                    delegate = delegate,
                    secureStream = null,
                    anchorFollowSymlinks = true,
                    openedMetadata = delegate.stat(path, followSymlinks = true),
                )

            handle.use {
                Files.move(regionDir, tempDir.resolve("region-old"))
                Files.createDirectories(regionDir)
                Files.writeString(regionDir.resolve("r.0.1.mca"), "replacement")

                val exception =
                    assertFailsWith<FilesystemException> {
                        it.listSorted()
                    }
                assertEquals(FilesystemErrorCode.IO, exception.code)
                assertTrue(exception.message?.contains("stale") == true)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun bestEffortPathFallbackDirectoryHandleReportsHonestSemanticsAndRejectsCanonicalRetargeting() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-dir-handle-best-effort-")
        try {
            val regionDir = tempDir.resolve("region")
            val replacementDir = tempDir.resolve("replacement")
            Files.createDirectories(regionDir)
            Files.writeString(regionDir.resolve("r.0.0.mca"), "region-0")

            val delegate = JvmFilesystemDelegate(desktopJvmFilesystemCapabilities(osName = "Linux"))
            val path = Path(regionDir.toString())
            val handle =
                JvmDirectoryHandle(
                    path = path,
                    delegate = delegate,
                    secureStream = null,
                    anchorFollowSymlinks = true,
                    openedMetadata = delegate.stat(path, followSymlinks = true).copy(fileIdentity = null),
                )

            handle.use {
                assertEquals(DirectoryHandleSemantics.BEST_EFFORT_PATH_FALLBACK, it.semantics)

                Files.move(regionDir, tempDir.resolve("region-old"))
                Files.createDirectories(replacementDir)
                Files.writeString(replacementDir.resolve("r.0.1.mca"), "replacement")
                try {
                    Files.createSymbolicLink(regionDir, replacementDir.fileName)
                } catch (_: UnsupportedOperationException) {
                    return
                } catch (_: java.nio.file.FileSystemException) {
                    return
                } catch (_: SecurityException) {
                    return
                }

                val exception =
                    assertFailsWith<FilesystemException> {
                        it.listSorted()
                    }
                assertEquals(FilesystemErrorCode.IO, exception.code)
                assertTrue(exception.message?.contains("stale") == true)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun directoryHandleRejectsNestedOrEscapingEntryNames() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-dir-handle-invalid-")
        try {
            val regionDir = Path(tempDir.resolve("region").toString())
            Filesystem.createDirectories(regionDir)

            Filesystem.openDirectory(regionDir).use { directory ->
                assertFailsWith<IllegalArgumentException> {
                    directory.stat(entryName("nested/child"))
                }
                assertFailsWith<IllegalArgumentException> {
                    directory.stat(entryName(".."))
                }
                assertFailsWith<IllegalArgumentException> {
                    directory.openReadOnly(entryName("."))
                }
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun verifiedPathFallbackDirectoryHandleSupportsRelativeDeleteMoveAndLinkOps() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-dir-handle-relative-ops-")
        try {
            val sourceDir = tempDir.resolve("source")
            val targetDir = tempDir.resolve("target")
            Files.createDirectories(sourceDir)
            Files.createDirectories(targetDir)
            Files.writeString(sourceDir.resolve("source.bin"), "original")

            val delegate = JvmFilesystemDelegate(desktopJvmFilesystemCapabilities(osName = "Linux"))
            val sourcePath = Path(sourceDir.toString())
            val targetPath = Path(targetDir.toString())
            val sourceHandle =
                JvmDirectoryHandle(
                    path = sourcePath,
                    delegate = delegate,
                    secureStream = null,
                    anchorFollowSymlinks = true,
                    openedMetadata = delegate.stat(sourcePath, followSymlinks = true),
                )
            val targetHandle =
                JvmDirectoryHandle(
                    path = targetPath,
                    delegate = delegate,
                    secureStream = null,
                    anchorFollowSymlinks = true,
                    openedMetadata = delegate.stat(targetPath, followSymlinks = true),
                )

            sourceHandle.use { sourceDirectory ->
                targetHandle.use { targetDirectory ->
                    sourceDirectory.createHardLink(
                        name = entryName("source-hard.bin"),
                        existingDirectory = sourceDirectory,
                        existingName = entryName("source.bin"),
                    )

                    sourceDirectory.move(
                        name = entryName("source.bin"),
                        targetDirectory = targetDirectory,
                        targetName = entryName("moved.bin"),
                        replaceExisting = false,
                        atomic = false,
                    )

                    try {
                        sourceDirectory.createSymbolicLink(entryName("source-link"), Path("../target/moved.bin"))
                        assertEquals(Path("../target/moved.bin"), sourceDirectory.readLink(entryName("source-link")))
                        sourceDirectory.delete(entryName("source-link"))
                        assertFalse(Files.exists(sourceDir.resolve("source-link")))
                    } catch (_: FilesystemException) {
                    }
                }
            }

            assertFalse(Files.exists(sourceDir.resolve("source.bin")))
            assertTrue(Files.exists(sourceDir.resolve("source-hard.bin")))
            assertEquals("original", Files.readString(sourceDir.resolve("source-hard.bin")))
            assertEquals("original", Files.readString(targetDir.resolve("moved.bin")))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun secureDirectoryHandleDeleteAndMoveUseSecureStream() {
        val sourceStream =
            TrackingSecureDirectoryStream(
                entryAttributes =
                    mapOf(
                        "child.bin" to testJvmBasicAttributes(isRegularFile = true),
                        "nested" to testJvmBasicAttributes(isDirectory = true),
                    ),
            )
        val targetStream = TrackingSecureDirectoryStream()
        val sourceHandle =
            JvmDirectoryHandle(
                path = Path("/virtual/source"),
                delegate = JvmFilesystemDelegate(desktopJvmFilesystemCapabilities(osName = "Linux")),
                secureStream = sourceStream,
            )
        val targetHandle =
            JvmDirectoryHandle(
                path = Path("/virtual/target"),
                delegate = JvmFilesystemDelegate(desktopJvmFilesystemCapabilities(osName = "Linux")),
                secureStream = targetStream,
            )

        sourceHandle.use {
            targetHandle.use { target ->
                it.delete(entryName("child.bin"))
                it.delete(entryName("nested"))
                it.move(
                    name = entryName("child.bin"),
                    targetDirectory = target,
                    targetName = entryName("moved.bin"),
                    replaceExisting = true,
                    atomic = false,
                )
            }
        }

        assertEquals(listOf("child.bin"), sourceStream.deletedFiles)
        assertEquals(listOf("nested"), sourceStream.deletedDirectories)
        assertEquals(listOf("child.bin->moved.bin"), sourceStream.moves)
    }

    @Test
    fun secureDirectoryHandleRelativeLinkOpsAreUnsupported() {
        val secureStream =
            TrackingSecureDirectoryStream(
                entryAttributes =
                    mapOf(
                        "source-link" to testJvmBasicAttributes(isSymbolicLink = true),
                    ),
            )
        val handle =
            JvmDirectoryHandle(
                path = Path("/virtual/source"),
                delegate = JvmFilesystemDelegate(desktopJvmFilesystemCapabilities(osName = "Linux")),
                secureStream = secureStream,
            )

        handle.use {
            assertEquals(
                FilesystemErrorCode.UNSUPPORTED,
                assertFailsWith<FilesystemException> {
                    it.createSymbolicLink(entryName("source-link"), Path("target.bin"))
                }.code,
            )
            assertEquals(
                FilesystemErrorCode.UNSUPPORTED,
                assertFailsWith<FilesystemException> {
                    it.readLink(entryName("source-link"))
                }.code,
            )
            assertEquals(
                FilesystemErrorCode.UNSUPPORTED,
                assertFailsWith<FilesystemException> {
                    it.createHardLink(entryName("source-hard.bin"), it, entryName("source.bin"))
                }.code,
            )
            assertEquals(
                FilesystemErrorCode.UNSUPPORTED,
                assertFailsWith<FilesystemException> {
                    it.move(
                        name = entryName("source.bin"),
                        targetDirectory = it,
                        targetName = entryName("moved.bin"),
                        replaceExisting = false,
                        atomic = false,
                    )
                }.code,
            )
        }
    }

    @Test
    fun rootHandleTraversesMultiSegmentRelativePaths() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-root-handle-")
        try {
            val regionDir = tempDir.resolve("region")
            val nestedDir = regionDir.resolve("nested")
            val regionFile = regionDir.resolve("r.0.0.mca")
            val nestedFile = nestedDir.resolve("r.0.1.mca")
            Files.createDirectories(nestedDir)
            Files.writeString(regionFile, "region-0")
            Files.writeString(nestedFile, "region-1")

            Filesystem.openRoot(Path(tempDir.toString())).use { root ->
                assertEquals(listOf(entryName("region")), root.listSorted())
                assertTrue(root.stat(RelativePath.parse("region/r.0.0.mca")).isRegularFile)

                root.openReadOnly(RelativePath.parse("region/r.0.0.mca")).use { handle ->
                    val bytes = ByteArray("region-0".length)
                    assertEquals(bytes.size, handle.readUpToAt(0L, bytes))
                    assertEquals("region-0", bytes.decodeToString())
                }

                root.openDirectory(RelativePath.parse("region/nested")).use { nested ->
                    assertEquals(listOf(entryName("r.0.1.mca")), nested.listSorted())
                    nested.openReadOnly(RelativePath.parse("r.0.1.mca")).use { handle ->
                        val bytes = ByteArray("region-1".length)
                        assertEquals(bytes.size, handle.readUpToAt(0L, bytes))
                        assertEquals("region-1", bytes.decodeToString())
                    }
                }
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun rootHandleSupportsEmptyRelativePathConsistently() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-root-empty-relative-")
        try {
            val regionDir = tempDir.resolve("region")
            Files.createDirectories(regionDir)

            Filesystem.openRoot(Path(tempDir.toString())).use { root ->
                assertTrue(root.exists(RelativePath.EMPTY))
                assertTrue(root.stat(RelativePath.EMPTY).isDirectory)
                assertTrue(root.stat(RelativePath.EMPTY, resolutionPolicy = ResolutionPolicy.RejectAnyInPath).isDirectory)

                root.openDirectory(RelativePath.EMPTY).use { self ->
                    assertEquals(root.path, self.path)
                    assertEquals(root.semantics, self.semantics)
                    assertEquals(listOf(entryName("region")), self.listSorted())
                    assertTrue(self.stat(RelativePath.EMPTY).isDirectory)
                }

                assertEquals(listOf(entryName("region")), root.listSorted())

                val readError =
                    assertFailsWith<FilesystemException> {
                        root.openReadOnly(RelativePath.EMPTY)
                    }
                assertEquals(FilesystemErrorCode.IS_DIRECTORY, readError.code)

                val readWriteError =
                    assertFailsWith<FilesystemException> {
                        root.openReadWrite(RelativePath.EMPTY)
                    }
                assertEquals(FilesystemErrorCode.IS_DIRECTORY, readWriteError.code)

                val writeError =
                    assertFailsWith<FilesystemException> {
                        root.openWriteOnly(RelativePath.EMPTY)
                    }
                assertEquals(FilesystemErrorCode.IS_DIRECTORY, writeError.code)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun rootHandleSupportsRelativeMutationOperations() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-root-mutations-")
        try {
            Filesystem.openRoot(Path(tempDir.toString())).use { root ->
                root.createDirectories(RelativePath.parse("source/new/inner"))
                root.createDirectory(RelativePath.parse("source/new/extra"))
                root.createDirectories(RelativePath.parse("target/nested"))
                root.createDirectories(RelativePath.EMPTY)

                val createError =
                    assertFailsWith<FilesystemException> {
                        root.createDirectory(RelativePath.EMPTY)
                    }
                assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, createError.code)

                val deleteError =
                    assertFailsWith<FilesystemException> {
                        root.delete(RelativePath.EMPTY)
                    }
                assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, deleteError.code)

                root.openWriteOnly(RelativePath.parse("source/source.bin"), create = true).use { handle ->
                    handle.writeFullyAt(0L, "original".encodeToByteArray())
                }

                root.openDirectory(RelativePath.parse("source")).use { sourceRoot ->
                    root.openDirectory(RelativePath.parse("target")).use { targetRoot ->
                        val symlinkCreated =
                            try {
                                sourceRoot.createSymbolicLink(RelativePath.parse("source-link"), Path("source.bin"))
                                true
                            } catch (error: FilesystemException) {
                                if (
                                    error.code == FilesystemErrorCode.UNSUPPORTED ||
                                    error.code == FilesystemErrorCode.ACCESS_DENIED
                                ) {
                                    false
                                } else {
                                    throw error
                                }
                            }

                        if (symlinkCreated) {
                            assertEquals(Path("source.bin"), sourceRoot.readLink(RelativePath.parse("source-link")))
                        }

                        sourceRoot.createHardLink(
                            RelativePath.parse("source-hard.bin"),
                            sourceRoot,
                            RelativePath.parse("source.bin"),
                        )
                        sourceRoot.move(
                            RelativePath.parse("source.bin"),
                            targetRoot,
                            RelativePath.parse("nested/moved.bin"),
                            replaceExisting = false,
                            atomic = false,
                        )
                        if (symlinkCreated) {
                            sourceRoot.delete(RelativePath.parse("source-link"))
                        }
                    }
                }

                assertEquals(listOf(entryName("source"), entryName("target")), root.listSorted())
                assertEquals(listOf(entryName("new"), entryName("source-hard.bin")), root.openDirectory(RelativePath.parse("source")).use { it.listSorted() })

                root.openReadOnly(RelativePath.parse("source/source-hard.bin")).use { handle ->
                    val bytes = ByteArray("original".length)
                    assertEquals(bytes.size, handle.readUpToAt(0L, bytes))
                    assertEquals("original", bytes.decodeToString())
                }
                root.openReadOnly(RelativePath.parse("target/nested/moved.bin")).use { handle ->
                    val bytes = ByteArray("original".length)
                    assertEquals(bytes.size, handle.readUpToAt(0L, bytes))
                    assertEquals("original", bytes.decodeToString())
                }
                assertFalse(root.exists(RelativePath.parse("source/source.bin")))
                assertFalse(root.exists(RelativePath.parse("source/source-link")))
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun relativePathRejectsAbsoluteAndEscapingForms() {
        assertFailsWith<IllegalArgumentException> {
            RelativePath.parse("../evil")
        }
        assertFailsWith<IllegalArgumentException> {
            RelativePath.parse("/absolute")
        }
        assertFailsWith<IllegalArgumentException> {
            RelativePath.parse("nested//child")
        }
        if (isWindowsHost()) {
            assertFailsWith<IllegalArgumentException> {
                RelativePath.parse("C:escape")
            }
        } else {
            assertEquals("C:escape", RelativePath.parse("C:escape").toString())
        }
    }

    @Test
    fun rootHandleRejectAnyInPathCanRejectAncestorSymlinkTraversal() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-root-symlink-policy-")
        try {
            val targetDir = tempDir.resolve("region-target")
            val link = tempDir.resolve("region-link")
            val file = targetDir.resolve("r.0.0.mca")
            Files.createDirectories(targetDir)
            Files.writeString(file, "linked-region")
            try {
                Files.createSymbolicLink(link, targetDir.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            Filesystem.openRoot(Path(tempDir.toString())).use { root ->
                root.openReadOnly(
                    RelativePath.parse("region-link/r.0.0.mca"),
                    resolutionPolicy = ResolutionPolicy.Follow,
                ).use { handle ->
                    val bytes = ByteArray("linked-region".length)
                    assertEquals(bytes.size, handle.readUpToAt(0L, bytes))
                    assertEquals("linked-region", bytes.decodeToString())
                }

                root.openReadOnly(
                    RelativePath.parse("region-link/r.0.0.mca"),
                    resolutionPolicy = ResolutionPolicy.NoFollowFinal,
                ).use { handle ->
                    val bytes = ByteArray("linked-region".length)
                    assertEquals(bytes.size, handle.readUpToAt(0L, bytes))
                    assertEquals("linked-region", bytes.decodeToString())
                }

                val error =
                    assertFailsWith<FilesystemException> {
                        root.openReadOnly(
                            RelativePath.parse("region-link/r.0.0.mca"),
                            resolutionPolicy = ResolutionPolicy.RejectAnyInPath,
                        )
                    }
                assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code)
                assertEquals(FilesystemOperation.OPEN_DIRECTORY, error.operationKind)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun rootHandleReflectsUnderlyingDirectorySemantics() {
        val bestEffortFallback =
            JvmDirectoryHandle(
                path = Path("/virtual/best-effort"),
                delegate = JvmFilesystemDelegate(desktopJvmFilesystemCapabilities(osName = "Linux")),
                secureStream = null,
            ).asRoot()
        bestEffortFallback.use {
            assertEquals(DirectoryHandleSemantics.BEST_EFFORT_PATH_FALLBACK, it.semantics)
        }

        val tempDir = Files.createTempDirectory("kotlin-filesystem-root-semantics-")
        try {
            val verifiedPath = Path(tempDir.toString())
            val verifiedDelegate = JvmFilesystemDelegate(desktopJvmFilesystemCapabilities(osName = "Linux"))
            val verifiedFallback =
                JvmDirectoryHandle(
                    path = verifiedPath,
                    delegate = verifiedDelegate,
                    secureStream = null,
                    openedMetadata = verifiedDelegate.stat(verifiedPath, followSymlinks = true),
                ).asRoot()
            verifiedFallback.use {
                assertEquals(DirectoryHandleSemantics.VERIFIED_PATH_FALLBACK, it.semantics)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }

        val anchored =
            JvmDirectoryHandle(
                path = Path("/virtual/anchored"),
                delegate = JvmFilesystemDelegate(desktopJvmFilesystemCapabilities(osName = "Linux")),
                secureStream = TrackingSecureDirectoryStream(),
            ).asRoot()
        anchored.use {
            assertEquals(DirectoryHandleSemantics.ANCHORED, it.semantics)
        }
    }

    @Test
    fun openDirectoryCanRefuseFinalPathSymlinkTraversal() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-open-dir-nofollow-")
        try {
            val realDir = tempDir.resolve("real-region")
            val link = tempDir.resolve("region-link")
            Files.createDirectories(realDir)
            Files.writeString(realDir.resolve("r.0.0.mca"), "directory-target")
            try {
                Files.createSymbolicLink(link, realDir.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            Filesystem.openDirectory(Path(link.toString()), followSymlinks = true).use { directory ->
                assertEquals(listOf(entryName("r.0.0.mca")), directory.listSorted())
            }

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.openDirectory(Path(link.toString()), followSymlinks = false)
                }
            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code)
            assertEquals(FilesystemOperation.OPEN_DIRECTORY, error.operationKind)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun danglingSymlinkExistsDiffersFromFollowedStat() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-dangling-symlink-")
        try {
            val target = tempDir.resolve("missing-target.dat")
            val link = tempDir.resolve("dangling-link.dat")
            try {
                Files.createSymbolicLink(link, target.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: java.nio.file.FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            val linkPath = Path(link.toString())
            assertTrue(Filesystem.exists(linkPath))
            assertTrue(Filesystem.exists(linkPath, followSymlinks = false))
            assertFalse(Filesystem.exists(linkPath, followSymlinks = true))
            assertTrue(Filesystem.stat(linkPath, followSymlinks = false).isSymbolicLink)
            val missing = assertFailsWith<FilesystemException> {
                Filesystem.stat(linkPath, followSymlinks = true)
            }
            assertEquals(FilesystemErrorCode.NOT_FOUND, missing.code)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun recursiveDeleteDeletesDanglingRootSymlink() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-delete-dangling-root-")
        try {
            val target = tempDir.resolve("missing-target.dat")
            val link = tempDir.resolve("dangling-link.dat")
            try {
                Files.createSymbolicLink(link, target.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: java.nio.file.FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            Filesystem.delete(
                Path(link.toString()),
                DeleteOptions(
                    recursive = true,
                    ignoreMissing = false,
                    symlinkPolicy = DeleteSymlinkPolicy.NoFollowFinal,
                ),
            )

            assertFalse(Files.exists(link, LinkOption.NOFOLLOW_LINKS))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun recursiveDeleteDeletesDanglingChildSymlinks() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-delete-dangling-child-")
        try {
            val targetDir = tempDir.resolve("region-target")
            val danglingTarget = targetDir.resolve("missing-child.dat")
            val danglingChild = targetDir.resolve("dangling-child.dat")
            Files.createDirectories(targetDir)
            try {
                Files.createSymbolicLink(danglingChild, danglingTarget.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: java.nio.file.FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            Filesystem.delete(
                Path(targetDir.toString()),
                DeleteOptions(
                    recursive = true,
                    ignoreMissing = false,
                    symlinkPolicy = DeleteSymlinkPolicy.NoFollowFinal,
                ),
            )

            assertFalse(Files.exists(danglingChild, LinkOption.NOFOLLOW_LINKS))
            assertFalse(Files.exists(targetDir, LinkOption.NOFOLLOW_LINKS))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun recursiveDeleteDeletesDirectorySymlinkRoots() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-delete-follow-root-dir-link-")
        try {
            val targetDir = tempDir.resolve("region-target")
            val targetFile = targetDir.resolve("r.0.0.mca")
            val link = tempDir.resolve("region-link")
            Files.createDirectories(targetDir)
            Files.writeString(targetFile, "target-child")
            try {
                Files.createSymbolicLink(link, targetDir.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: java.nio.file.FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            Filesystem.delete(
                Path(link.toString()),
                DeleteOptions(
                    recursive = true,
                    ignoreMissing = false,
                    symlinkPolicy = DeleteSymlinkPolicy.NoFollowFinal,
                ),
            )

            assertFalse(Files.exists(link, LinkOption.NOFOLLOW_LINKS))
            assertTrue(Files.isDirectory(targetDir))
            assertTrue(Files.exists(targetFile))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun recursiveDeleteDeletesDirectorySymlinkChildren() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-delete-follow-child-dir-link-")
        try {
            val rootDir = tempDir.resolve("root")
            val siblingFile = rootDir.resolve("sibling.txt")
            val sharedDir = tempDir.resolve("shared")
            val sharedFile = sharedDir.resolve("shared.txt")
            val childLink = rootDir.resolve("linked-dir")
            Files.createDirectories(rootDir)
            Files.createDirectories(sharedDir)
            Files.writeString(siblingFile, "root")
            Files.writeString(sharedFile, "shared")
            try {
                Files.createSymbolicLink(childLink, rootDir.relativize(sharedDir))
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: java.nio.file.FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            Filesystem.delete(
                Path(rootDir.toString()),
                DeleteOptions(
                    recursive = true,
                    ignoreMissing = false,
                    symlinkPolicy = DeleteSymlinkPolicy.NoFollowFinal,
                ),
            )

            assertFalse(Files.exists(rootDir, LinkOption.NOFOLLOW_LINKS))
            assertFalse(Files.exists(siblingFile, LinkOption.NOFOLLOW_LINKS))
            assertFalse(Files.exists(childLink, LinkOption.NOFOLLOW_LINKS))
            assertTrue(Files.isDirectory(sharedDir))
            assertTrue(Files.exists(sharedFile))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun recursiveDeleteRejectsCatastrophicRootLikeTargetsByDefault() {
        val dangerousPaths =
            buildList {
                add("/")
                add(".")
                add("./")
                if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
                    add("C:\\")
                    add("C:")
                    add("\\\\server\\share\\")
                }
            }
        dangerousPaths
            .forEach { rawPath ->
                val error =
                    assertFailsWith<FilesystemException> {
                        Filesystem.delete(Path(rawPath), recursive = true, ignoreMissing = true)
                    }

                assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code, rawPath)
                assertEquals(FilesystemOperation.DELETE, error.operationKind, rawPath)
                assertTrue(error.message.orEmpty().contains("allowDeleteRoot"), rawPath)
            }
    }

    @Test
    fun openCanRefuseFinalPathSymlinkTraversal() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-open-nofollow-")
        try {
            val target = tempDir.resolve("target.dat")
            val link = tempDir.resolve("target-link.dat")
            Files.writeString(target, "followed")
            try {
                Files.createSymbolicLink(link, target.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            val followedPath = Path(link.toString())
            Filesystem.openReadOnly(followedPath).use { handle ->
                val bytes = ByteArray("followed".length)
                assertEquals(bytes.size, handle.readUpToAt(0L, bytes))
                assertEquals("followed", bytes.decodeToString())
            }

            val noFollowError =
                assertFailsWith<FilesystemException> {
                    Filesystem.openReadOnly(followedPath, followSymlinks = false)
                }
            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, noFollowError.code)
            assertEquals(FilesystemOperation.OPEN, noFollowError.operationKind)

            val createNoFollowError =
                assertFailsWith<FilesystemException> {
                    Filesystem.openWriteOnly(
                        followedPath,
                        create = true,
                        truncateExisting = true,
                        followSymlinks = false,
                    )
                }
            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, createNoFollowError.code)
            assertEquals(FilesystemOperation.OPEN, createNoFollowError.operationKind)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun bestEffortNoSymlinkOpenRejectsSymlinkInAncestorPath() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-open-best-effort-")
        try {
            val realDir = tempDir.resolve("real-region")
            val aliasedDir = tempDir.resolve("aliased-region")
            val child = realDir.resolve("r.0.0.mca")
            Files.createDirectories(realDir)
            Files.writeString(child, "through-ancestor-link")
            try {
                Files.createSymbolicLink(aliasedDir, realDir.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            val linkedChild = Path(aliasedDir.resolve("r.0.0.mca").toString())
            Filesystem.openReadOnly(linkedChild).use { handle ->
                assertEquals("through-ancestor-link".length, handle.readBytesAt(0L, "through-ancestor-link".length).size)
            }

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.openReadOnlyBestEffortNoSymlinks(linkedChild)
                }
            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun rejectAnyInPathIsHonoredByAllPathBasedApisThatSupportIt() {
        data class Operation(
            val name: String,
            val run: (AncestorSymlinkFixture) -> Unit,
            val verify: (AncestorSymlinkFixture) -> Unit = {},
        )

        val operations =
            listOf(
                Operation(name = "requireNoSymlinksInPath", run = { fixture ->
                    Filesystem.requireNoSymlinksInPath(fixture.linkedFile)
                }),
                Operation(name = "stat", run = { fixture ->
                    Filesystem.stat(fixture.linkedFile, SymlinkPolicy.RejectAnyInPath)
                }),
                Operation(name = "exists", run = { fixture ->
                    Filesystem.exists(fixture.linkedFile, SymlinkPolicy.RejectAnyInPath)
                }),
                Operation(name = "stamp", run = { fixture ->
                    Filesystem.stamp(fixture.linkedFile, SymlinkPolicy.RejectAnyInPath)
                }),
                Operation(name = "openDirectory", run = { fixture ->
                    Filesystem.openDirectory(fixture.linkedDir, SymlinkPolicy.RejectAnyInPath).use {}
                }),
                Operation(name = "openReadOnly", run = { fixture ->
                    Filesystem.openReadOnly(fixture.linkedFile, SymlinkPolicy.RejectAnyInPath).use {}
                }),
                Operation(name = "openReadWrite", run = { fixture ->
                    Filesystem.openReadWrite(fixture.linkedFile, symlinkPolicy = SymlinkPolicy.RejectAnyInPath).use {}
                }),
                Operation(name = "openWriteOnly", run = { fixture ->
                    Filesystem.openWriteOnly(fixture.linkedFile, symlinkPolicy = SymlinkPolicy.RejectAnyInPath).use {}
                }),
                Operation(name = "openAppend", run = { fixture ->
                    Filesystem.openAppend(fixture.linkedFile, symlinkPolicy = SymlinkPolicy.RejectAnyInPath).use {}
                }),
                Operation(name = "openAtomicAppend", run = { fixture ->
                    Filesystem.openAtomicAppend(
                        fixture.linkedFile,
                        create = false,
                        symlinkPolicy = SymlinkPolicy.RejectAnyInPath,
                    ).use {}
                }),
                Operation(name = "openRoot", run = { fixture ->
                    Filesystem.openRoot(fixture.linkedDir, ResolutionPolicy.RejectAnyInPath).use {}
                }),
                Operation(name = "openAnchoredRoot", run = { fixture ->
                    Filesystem.openAnchoredRoot(fixture.linkedDir, ResolutionPolicy.RejectAnyInPath).use {}
                }),
                Operation(name = "readAllBytes", run = { fixture ->
                    Filesystem.readAllBytes(fixture.linkedFile, SymlinkPolicy.RejectAnyInPath)
                }),
                Operation(name = "sameFile", run = { fixture ->
                    Filesystem.sameFile(fixture.linkedFile, fixture.realFile, SymlinkPolicy.RejectAnyInPath)
                }),
                Operation(
                    name = "createDirectory",
                    run = { fixture ->
                        Filesystem.createDirectory(
                            childOf(fixture.linkedDir, "created-dir"),
                            symlinkPolicy = SymlinkPolicy.RejectAnyInPath,
                        )
                    },
                    verify = { fixture ->
                        assertFalse(Files.exists(fixture.realFileNio.parent.resolve("created-dir")))
                    },
                ),
                Operation(
                    name = "createDirectories",
                    run = { fixture ->
                        Filesystem.createDirectories(
                            childOf(childOf(fixture.linkedDir, "created-tree"), "inner"),
                            symlinkPolicy = SymlinkPolicy.RejectAnyInPath,
                        )
                    },
                    verify = { fixture ->
                        assertFalse(Files.exists(fixture.realFileNio.parent.resolve("created-tree")))
                    },
                ),
                Operation(
                    name = "writeAllBytes",
                    run = { fixture ->
                        Filesystem.writeAllBytes(
                            path = childOf(fixture.linkedDir, "written.bin"),
                            bytes = "blocked".encodeToByteArray(),
                            createParentDirectories = true,
                            symlinkPolicy = SymlinkPolicy.RejectAnyInPath,
                        )
                    },
                    verify = { fixture ->
                        assertFalse(Files.exists(fixture.realFileNio.parent.resolve("written.bin")))
                    },
                ),
                Operation(
                    name = "appendBytes",
                    run = { fixture ->
                        Filesystem.appendBytes(
                            path = childOf(fixture.linkedDir, "append.bin"),
                            bytes = "blocked".encodeToByteArray(),
                            create = true,
                            symlinkPolicy = SymlinkPolicy.RejectAnyInPath,
                        )
                    },
                    verify = { fixture ->
                        assertFalse(Files.exists(fixture.realFileNio.parent.resolve("append.bin")))
                    },
                ),
                Operation(
                    name = "copyRejectSource",
                    run = { fixture ->
                        Filesystem.copy(
                            source = fixture.linkedFile,
                            target = Path(fixture.realFileNio.parent.resolve("copy-from-link.bin").toString()),
                            options = CopyOptions(sourceSymlinkPolicy = SymlinkPolicy.RejectAnyInPath),
                        )
                    },
                    verify = { fixture ->
                        assertFalse(Files.exists(fixture.realFileNio.parent.resolve("copy-from-link.bin")))
                    },
                ),
                Operation(
                    name = "copyRejectTarget",
                    run = { fixture ->
                        Filesystem.copy(
                            source = fixture.realFile,
                            target = childOf(fixture.linkedDir, "copy-to-link.bin"),
                            options = CopyOptions(targetSymlinkPolicy = SymlinkPolicy.RejectAnyInPath),
                        )
                    },
                    verify = { fixture ->
                        assertFalse(Files.exists(fixture.realFileNio.parent.resolve("copy-to-link.bin")))
                    },
                ),
                Operation(
                    name = "createSymbolicLink",
                    run = { fixture ->
                        Filesystem.createSymbolicLink(
                            link = childOf(fixture.linkedDir, "created-link"),
                            target = Path("target.bin"),
                            linkSymlinkPolicy = SymlinkPolicy.RejectAnyInPath,
                        )
                    },
                    verify = { fixture ->
                        assertFalse(Files.exists(fixture.realFileNio.parent.resolve("created-link")))
                    },
                ),
                Operation(name = "readLink", run = { fixture ->
                    Files.createSymbolicLink(
                        fixture.realFileNio.parent.resolve("read-link"),
                        fixture.realFileNio.fileName,
                    )
                    Filesystem.readLink(
                        childOf(fixture.linkedDir, "read-link"),
                        SymlinkPolicy.RejectAnyInPath,
                    )
                }),
                Operation(
                    name = "createHardLink",
                    run = { fixture ->
                        Filesystem.createHardLink(
                            link = childOf(fixture.linkedDir, "hard-link.bin"),
                            existing = fixture.realFile,
                            linkSymlinkPolicy = SymlinkPolicy.RejectAnyInPath,
                        )
                    },
                    verify = { fixture ->
                        assertFalse(Files.exists(fixture.realFileNio.parent.resolve("hard-link.bin")))
                    },
                ),
                Operation(
                    name = "moveRejectSource",
                    run = { fixture ->
                        Filesystem.move(
                            source = fixture.linkedFile,
                            target = Path(fixture.realFileNio.parent.resolve("moved-source.bin").toString()),
                            replaceExisting = false,
                            atomic = false,
                            sourceSymlinkPolicy = SymlinkPolicy.RejectAnyInPath,
                        )
                    },
                    verify = { fixture ->
                        assertTrue(Files.exists(fixture.realFileNio))
                        assertFalse(Files.exists(fixture.realFileNio.parent.resolve("moved-source.bin")))
                    },
                ),
                Operation(
                    name = "moveRejectTarget",
                    run = { fixture ->
                        Filesystem.move(
                            source = fixture.realFile,
                            target = childOf(fixture.linkedDir, "moved-target.bin"),
                            replaceExisting = false,
                            atomic = false,
                            targetSymlinkPolicy = SymlinkPolicy.RejectAnyInPath,
                        )
                    },
                    verify = { fixture ->
                        assertTrue(Files.exists(fixture.realFileNio))
                        assertFalse(Files.exists(fixture.realFileNio.parent.resolve("moved-target.bin")))
                    },
                ),
                Operation(name = "syncDirectory", run = { fixture ->
                    Filesystem.syncDirectory(fixture.linkedDir, SymlinkPolicy.RejectAnyInPath)
                }),
                Operation(
                    name = "atomicReplace",
                    run = { fixture ->
                        Filesystem.atomicReplace(
                            target = childOf(fixture.linkedDir, "atomic.bin"),
                            options =
                                ReplaceOptions(
                                    createParentDirectories = true,
                                    targetPathPolicy = ReplaceTargetPathPolicy.REJECT_ANY_IN_PATH,
                                ),
                        ) { handle ->
                            handle.writeAllBytes("blocked".encodeToByteArray())
                        }
                    },
                    verify = { fixture ->
                        assertFalse(Files.exists(fixture.realFileNio.parent.resolve("atomic.bin")))
                    },
                ),
                Operation(name = "setTimestamps", run = { fixture ->
                    Filesystem.setTimestamps(
                        fixture.linkedFile,
                        FileTimestampUpdate(modifiedAt = Instant.fromEpochMilliseconds(1_700_001_000_000L)),
                        SymlinkPolicy.RejectAnyInPath,
                    )
                }),
                Operation(name = "setPosixPermissions", run = { fixture ->
                    Filesystem.setPosixPermissions(
                        fixture.linkedFile,
                        PosixPermissions(0x1A4),
                        SymlinkPolicy.RejectAnyInPath,
                    )
                }),
                Operation(name = "setDosAttributes", run = { fixture ->
                    Filesystem.setDosAttributes(
                        fixture.linkedFile,
                        DosFileAttributes(readOnly = true, hidden = true),
                        SymlinkPolicy.RejectAnyInPath,
                    )
                }),
                Operation(name = "listEach", run = { fixture ->
                    Filesystem.listEach(
                        fixture.linkedDir,
                        ListOptions(symlinkPolicy = SymlinkPolicy.RejectAnyInPath),
                    ) {
                        error("listEach visitor should not run after ancestor symlink rejection")
                    }
                }),
                Operation(name = "listEntriesEach", run = { fixture ->
                    Filesystem.listEntriesEach(
                        fixture.linkedDir,
                        ListOptions(symlinkPolicy = SymlinkPolicy.RejectAnyInPath),
                    ) {
                        error("listEntriesEach visitor should not run after ancestor symlink rejection")
                    }
                }),
                Operation(name = "listEntries", run = { fixture ->
                    Filesystem.listEntries(
                        fixture.linkedDir,
                        ListOptions(symlinkPolicy = SymlinkPolicy.RejectAnyInPath),
                    )
                }),
                Operation(name = "listEntriesSorted", run = { fixture ->
                    Filesystem.listEntriesSorted(
                        fixture.linkedDir,
                        ListOptions(symlinkPolicy = SymlinkPolicy.RejectAnyInPath),
                    )
                }),
                Operation(name = "list", run = { fixture ->
                    Filesystem.list(
                        fixture.linkedDir,
                        ListOptions(symlinkPolicy = SymlinkPolicy.RejectAnyInPath),
                    )
                }),
                Operation(name = "listSorted", run = { fixture ->
                    Filesystem.listSorted(
                        fixture.linkedDir,
                        ListOptions(symlinkPolicy = SymlinkPolicy.RejectAnyInPath),
                    )
                }),
                Operation(name = "walkSequence", run = { fixture ->
                    Filesystem.walkSequence(
                        fixture.linkedDir,
                        TraversalOptions(symlinkPolicy = SymlinkPolicy.RejectAnyInPath),
                    ).toList()
                }),
                Operation(name = "walk", run = { fixture ->
                    Filesystem.walk(
                        fixture.linkedDir,
                        TraversalOptions(symlinkPolicy = SymlinkPolicy.RejectAnyInPath),
                    )
                }),
                Operation(
                    name = "delete",
                    run = { fixture ->
                        Filesystem.delete(
                            fixture.linkedDir,
                            DeleteOptions(
                                recursive = true,
                                ignoreMissing = false,
                                symlinkPolicy = DeleteSymlinkPolicy.RejectAnyInPath,
                            ),
                        )
                    },
                    verify = { fixture ->
                        assertTrue(Files.exists(fixture.realFileNio), "delete should not touch the real tree")
                    },
                ),
            )

        operations.forEach { operation ->
            val supported =
                withAncestorSymlinkFixture("kotlin-filesystem-reject-any-${operation.name}-") { fixture ->
                    val error =
                        assertFailsWith<FilesystemException> {
                            operation.run(fixture)
                        }
                    assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code, operation.name)
                    assertEquals(fixture.symlinkComponent, error.path, operation.name)
                    operation.verify(fixture)
                }
            if (!supported) {
                return
            }
        }
    }

    @Test
    fun pathEntryApisAcceptOnlyEntryPathPolicies() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-entry-policy-")
        try {
            val source = Path(tempDir.resolve("source.bin").toString())
            Filesystem.writeAllBytes(source, "payload".encodeToByteArray())

            val operations =
                listOf<(EntryPathSymlinkPolicy) -> Unit>(
                    { policy ->
                        Filesystem.createDirectory(
                            Path(tempDir.resolve("created-dir").toString()),
                            symlinkPolicy = policy,
                        )
                    },
                    { policy ->
                        Filesystem.createDirectories(
                            Path(tempDir.resolve("created-tree").resolve("inner").toString()),
                            symlinkPolicy = policy,
                        )
                    },
                    { policy ->
                        Filesystem.createSymbolicLink(
                            Path(tempDir.resolve("created-link").toString()),
                            Path("target.bin"),
                            linkSymlinkPolicy = policy,
                        )
                    },
                    { policy ->
                        Filesystem.readLink(source, policy)
                    },
                    { policy ->
                        Filesystem.createHardLink(
                            link = Path(tempDir.resolve("hard-link.bin").toString()),
                            existing = source,
                            linkSymlinkPolicy = policy,
                        )
                    },
                    { policy ->
                        Filesystem.createHardLink(
                            link = Path(tempDir.resolve("hard-link-existing.bin").toString()),
                            existing = source,
                            existingSymlinkPolicy = policy,
                        )
                    },
                    { policy ->
                        Filesystem.move(
                            source = source,
                            target = Path(tempDir.resolve("moved.bin").toString()),
                            sourceSymlinkPolicy = policy,
                        )
                    },
                    { policy ->
                        Filesystem.move(
                            source = source,
                            target = Path(tempDir.resolve("moved-target.bin").toString()),
                            targetSymlinkPolicy = policy,
                        )
                    },
                    { policy ->
                        Filesystem.syncDirectory(Path(tempDir.toString()), policy)
                    },
                )

            assertEquals(9, operations.size)
            assertEquals(
                listOf(false, true),
                listOf(
                    EntryPathSymlinkPolicy.NoFollowFinal,
                    EntryPathSymlinkPolicy.RejectAnyInPath,
                ).map { it.rejectsAnyInPath },
            )
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun nofollowNormalizesTerminalSeparatorAndDotVariantsForFileSymlinks() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-open-nofollow-variants-")
        try {
            val target = tempDir.resolve("target.dat")
            val link = tempDir.resolve("target-link.dat")
            Files.writeString(target, "followed")
            try {
                Files.createSymbolicLink(link, target.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            val linkPath = Path(link.toString())
            val dottedPath = Path("${link}${java.io.File.separator}.")

            assertTrue(Filesystem.stat(dottedPath, followSymlinks = false).isSymbolicLink)
            assertTrue(Filesystem.exists(dottedPath, followSymlinks = false))
            assertTrue(Filesystem.sameFile(linkPath, dottedPath, followSymlinks = false))

            val noFollowError =
                assertFailsWith<FilesystemException> {
                    Filesystem.openReadOnly(dottedPath, followSymlinks = false)
                }
            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, noFollowError.code)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun traversalOptionsMakeSymlinkHandlingExplicit() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-symlink-policy-")
        try {
            val targetDir = tempDir.resolve("region-target")
            val targetFile = targetDir.resolve("r.0.0.mca")
            val link = tempDir.resolve("region-link")
            Files.createDirectories(targetDir)
            Files.writeString(targetFile, "target-child")
            try {
                Files.createSymbolicLink(link, targetDir.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            val linkPath = Path(link.toString())
            val noFollowError =
                assertFailsWith<FilesystemException> {
                    Filesystem.list(linkPath, ListOptions(followSymlinks = false))
                }
            assertEquals(FilesystemErrorCode.NOT_DIRECTORY, noFollowError.code)

            val listed = Filesystem.list(linkPath, ListOptions(followSymlinks = true)).map { it.toString() }
            assertEquals(listOf(Path(link.resolve("r.0.0.mca").toString()).toString()), listed)

            val shallowWalk =
                Filesystem
                    .walkSequence(linkPath, TraversalOptions(followSymlinks = true, maxDepth = 0))
                    .map { it.toString() }
                    .toList()
            assertEquals(listOf(linkPath.toString()), shallowWalk)

            val followedWalk =
                Filesystem
                    .walkSequence(linkPath, TraversalOptions(followSymlinks = true))
                    .map { it.toString() }
                    .toList()
            assertEquals(
                listOf(
                    linkPath.toString(),
                    Path(link.resolve("r.0.0.mca").toString()).toString(),
                ),
                followedWalk,
            )
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun symlinkDefaultsAreConsistentlyNoFollow() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-symlink-defaults-")
        try {
            val targetDir = tempDir.resolve("region-target")
            val targetFile = targetDir.resolve("r.0.0.mca")
            val link = tempDir.resolve("region-link")
            Files.createDirectories(targetDir)
            Files.writeString(targetFile, "target-child")
            try {
                Files.createSymbolicLink(link, targetDir.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            val linkPath = Path(link.toString())

            assertTrue(Filesystem.exists(linkPath))
            assertTrue(Filesystem.stat(linkPath).isSymbolicLink)

            val listError =
                assertFailsWith<FilesystemException> {
                    Filesystem.list(linkPath)
                }
            assertEquals(FilesystemErrorCode.NOT_DIRECTORY, listError.code)

            val walked =
                Filesystem
                    .walkSequence(linkPath)
                    .map { it.toString() }
                    .toList()
            assertEquals(listOf(linkPath.toString()), walked)

            Filesystem.delete(linkPath, recursive = true, ignoreMissing = false)
            assertFalse(Files.exists(link))
            assertTrue(Files.exists(targetDir))
            assertTrue(Files.exists(targetFile))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun readLinkNormalizesTerminalDotVariantForDirectorySymlinks() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-readlink-dir-variant-")
        try {
            val targetDir = tempDir.resolve("region-target")
            val link = tempDir.resolve("region-link")
            Files.createDirectories(targetDir)
            try {
                Files.createSymbolicLink(link, targetDir.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            val dottedPath = Path("${link}${java.io.File.separator}.")

            assertEquals(Path(targetDir.fileName.toString()), Filesystem.readLink(dottedPath))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun nofollowNormalizesTerminalSeparatorAndDotVariantsForDirectorySymlinks() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-nofollow-dir-variants-")
        try {
            val targetDir = tempDir.resolve("region-target")
            val targetFile = targetDir.resolve("r.0.0.mca")
            val link = tempDir.resolve("region-link")
            Files.createDirectories(targetDir)
            Files.writeString(targetFile, "target-child")
            try {
                Files.createSymbolicLink(link, targetDir.fileName)
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            val slashPath = Path("${link}${java.io.File.separator}")
            val dottedPath = Path("${link}${java.io.File.separator}.")

            val listError =
                assertFailsWith<FilesystemException> {
                    Filesystem.list(dottedPath, ListOptions(followSymlinks = false))
                }
            assertEquals(FilesystemErrorCode.NOT_DIRECTORY, listError.code)

            val walked =
                Filesystem
                    .walkSequence(slashPath, TraversalOptions(followSymlinks = false))
                    .map { it.toString() }
                    .toList()
            assertEquals(listOf(Path(link.toString()).toString()), walked)

            Filesystem.delete(dottedPath, recursive = true, ignoreMissing = false)
            assertFalse(Files.exists(link))
            assertTrue(Files.exists(targetDir))
            assertTrue(Files.exists(targetFile))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun traversalFollowingSymlinksStopsAtDirectoryIdentityCycles() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-symlink-cycle-")
        try {
            val root = tempDir.resolve("root")
            val child = root.resolve("child.txt")
            val loop = root.resolve("loop")
            Files.createDirectories(root)
            Files.writeString(child, "cycle-child")
            try {
                Files.createSymbolicLink(loop, java.nio.file.Path.of("."))
            } catch (_: UnsupportedOperationException) {
                return
            } catch (_: FileSystemException) {
                return
            } catch (_: SecurityException) {
                return
            }

            val walked =
                Filesystem
                    .walkSequence(Path(root.toString()), TraversalOptions(followSymlinks = true))
                    .map { it.toString() }
                    .toList()

            assertEquals(
                listOf(
                    Path(root.toString()).toString(),
                    Path(child.toString()).toString(),
                    Path(loop.toString()).toString(),
                ),
                walked,
            )
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmDirectoryIdentityFallsBackToRealPathWhenFileKeyIsMissing() {
        val attributes =
            object : BasicFileAttributes {
                override fun lastModifiedTime(): FileTime = FileTime.fromMillis(0L)

                override fun lastAccessTime(): FileTime = FileTime.fromMillis(0L)

                override fun creationTime(): FileTime = FileTime.fromMillis(0L)

                override fun isRegularFile(): Boolean = false

                override fun isDirectory(): Boolean = true

                override fun isSymbolicLink(): Boolean = false

                override fun isOther(): Boolean = false

                override fun size(): Long = 0L

                override fun fileKey(): Any? = null
            }

        val identity =
            jvmFileIdentity(
                path = Path("/tmp/root/loop"),
                attributes = attributes,
                followSymlinks = true,
                realPathProvider = { java.nio.file.Path.of("/tmp/root") },
            )

        assertContentEquals("realPath:/tmp/root".encodeToByteArray(), assertNotNull(identity).toByteArray())
    }

    @Test
    fun fileStampMirrorsWeakMetadataFields() {
        val opaqueIdentity = FileIdentity.fromBytes("opaque".encodeToByteArray())
        val metadata =
            FileMetadata(
                path = Path("/tmp/region/r.0.0.mca"),
                type = EntryType.FILE,
                size = 4_096L,
                fileIdentity = opaqueIdentity,
                modifiedAt = Instant.fromEpochMilliseconds(1234L),
            )

        assertEquals(
            FileStamp(
                type = EntryType.FILE,
                size = 4_096L,
                modifiedAt = Instant.fromEpochMilliseconds(1234L),
                identity = opaqueIdentity,
            ),
            metadata.toStamp(),
        )
    }

    @Test
    fun unixTimestampPreservesSubMillisecondAndPreEpochInstants() {
        assertEquals(
            UnixTimestamp(
                seconds = -1L,
                nanoseconds = 999_123_456L,
            ),
            Instant.fromEpochSeconds(-1L, 999_123_456L).toUnixTimestamp(),
        )
        assertEquals(
            UnixTimestamp(
                seconds = 1_700_000_000L,
                nanoseconds = 123_456_789L,
            ),
            Instant.fromEpochSeconds(1_700_000_000L, 123_456_789L).toUnixTimestamp(),
        )
    }

    @Test
    fun jvmFileTimeConversionsPreserveSubMillisecondAndPreEpochInstants() {
        val instant = Instant.fromEpochSeconds(-1L, 999_123_456L)

        val fileTime = instant.toFileTime()

        assertEquals(java.time.Instant.ofEpochSecond(-1L, 999_123_456L), fileTime.toInstant())
        assertEquals(instant, fileTime.toInstantOrNull())
    }

    @Test
    fun windowsSymlinkCreateFallbackRetriesWithoutUnprivilegedFlagOnSupportFailure() {
        val attemptedFlags = mutableListOf<UInt>()

        val error =
            retryWindowsSymbolicLinkCreateWithoutUnprivilegedFlag(
                preferredFlags = 0x3u,
                fallbackFlags = 0x1u,
                create = { flags: UInt ->
                    attemptedFlags += flags
                    if (attemptedFlags.size == 1) 87u else null
                },
                shouldRetryWithoutUnprivilegedFlag = { errorCode: UInt -> errorCode == 87u },
            )

        assertNull(error)
        assertEquals(listOf(0x3u, 0x1u), attemptedFlags)
    }

    @Test
    fun windowsSymlinkCreateFallbackDoesNotRetryNonSupportFailures() {
        val attemptedFlags = mutableListOf<UInt>()

        val error =
            retryWindowsSymbolicLinkCreateWithoutUnprivilegedFlag(
                preferredFlags = 0x3u,
                fallbackFlags = 0x1u,
                create = { flags: UInt ->
                    attemptedFlags += flags
                    5u
                },
                shouldRetryWithoutUnprivilegedFlag = { errorCode: UInt -> errorCode == 87u },
            )

        assertEquals(5u, error)
        assertEquals(listOf(0x3u), attemptedFlags)
    }

    @Test
    fun openOptionsRejectReadOnlyMutatingDispositions() {
        val createError =
            assertFailsWith<IllegalArgumentException> {
                OpenOptions(
                    accessMode = AccessMode.READ_ONLY,
                    createDisposition = CreateDisposition.OPEN_OR_CREATE,
                )
            }
        assertEquals("Read-only opens cannot create or truncate files.", createError.message)

        val truncateError =
            assertFailsWith<IllegalArgumentException> {
                OpenOptions(
                    accessMode = AccessMode.READ_ONLY,
                    createDisposition = CreateDisposition.TRUNCATE_EXISTING,
                )
            }
        assertEquals("Read-only opens cannot create or truncate files.", truncateError.message)
    }

    @Test
    fun openOptionsExposeAccessModeAndCreateDispositionThroughDerivedFlags() {
        val options =
            OpenOptions.writeOnly(
                createDisposition = CreateDisposition.CREATE_OR_TRUNCATE,
                symlinkPolicy = LookupSymlinkPolicy.RejectAnyInPath,
            )

        assertFalse(options.read)
        assertTrue(options.write)
        assertTrue(options.create)
        assertFalse(options.createNew)
        assertTrue(options.truncateExisting)
        assertEquals(AccessMode.WRITE_ONLY, options.accessMode)
        assertEquals(CreateDisposition.CREATE_OR_TRUNCATE, options.createDisposition)
        assertFalse(options.followSymlinks)
        assertTrue(options.rejectSymlinksInPath)
    }

    @Test
    fun openRequestRejectsInvalidCreationAttributeCombos() {
        val readOnlyError =
            assertFailsWith<IllegalArgumentException> {
                OpenRequest(
                    intent = OpenIntent.ReadOnly,
                    creationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x180)),
                )
            }
        assertEquals("Read-only opens cannot apply creationAttributes.", readOnlyError.message)

        val appendError =
            assertFailsWith<IllegalArgumentException> {
                OpenRequest(
                    intent = OpenIntent.Append(create = false),
                    creationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x180)),
                )
            }
        assertEquals("Append opens require create=true when creationAttributes are supplied.", appendError.message)
    }

    @Test
    fun openRequestRoutesReadWriteAndWriteOnlyIntents() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-open-request-")
        try {
            val file = Path(tempDir.resolve("region.bin").toString())

            LocalFileSystem.open(
                file,
                OpenRequest(
                    intent = OpenIntent.ReadWrite(CreateDisposition.CREATE_OR_TRUNCATE),
                ),
            ).use { handle ->
                assertTrue(handle is FileHandle)
                handle.writeAllBytes("alpha".encodeToByteArray())
            }

            Filesystem.open(file, OpenRequest(OpenIntent.ReadOnly)).use { handle ->
                assertTrue(handle is ReadableFileHandle)
                assertContentEquals("alpha".encodeToByteArray(), handle.readAllBytes())
            }

            Filesystem.open(
                file,
                OpenRequest(
                    intent = OpenIntent.WriteOnly(CreateDisposition.TRUNCATE_EXISTING),
                ),
            ).use { handle ->
                assertTrue(handle is WritableFileHandle)
                handle.writeAllBytes("beta".encodeToByteArray())
            }

            assertContentEquals("beta".encodeToByteArray(), Filesystem.readAllBytes(file))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun openRequestRoutesAppendIntents() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-open-request-append-")
        try {
            val file = Path(tempDir.resolve("region.bin").toString())
            Filesystem.writeAllBytes(file, "seed".encodeToByteArray())

            Filesystem.open(
                file,
                OpenRequest(
                    intent = OpenIntent.Append(create = true, atomic = false),
                ),
            ).use { handle ->
                assertTrue(handle is AppendingFileHandle)
                handle.append("-tail".encodeToByteArray())
            }

            Filesystem.open(
                file,
                OpenRequest(
                    intent = OpenIntent.Append(create = true, atomic = true),
                ),
            ).use { handle ->
                assertTrue(handle is AtomicAppendingFileHandle)
                handle.append("!".encodeToByteArray())
            }

            assertContentEquals("seed-tail!".encodeToByteArray(), Filesystem.readAllBytes(file))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun directoryHandleOpenRequestRoutesCanonicalOpenSurface() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-directory-open-request-")
        try {
            val directoryPath = Path(tempDir.toString())
            Filesystem.openDirectory(directoryPath).use { directory ->
                directory.open(
                    entryName("region.bin"),
                    OpenRequest(
                        intent = OpenIntent.ReadWrite(CreateDisposition.CREATE_OR_TRUNCATE),
                    ),
                ).use { handle ->
                    assertTrue(handle is FileHandle)
                    handle.writeAllBytes("chunk".encodeToByteArray())
                }

                directory.open(
                    entryName("region.bin"),
                    OpenRequest(OpenIntent.ReadOnly),
                ).use { handle ->
                    assertTrue(handle is ReadableFileHandle)
                    assertContentEquals("chunk".encodeToByteArray(), handle.readAllBytes())
                }

                val error =
                    assertFailsWith<FilesystemException> {
                        directory.open(
                            entryName("region.bin"),
                            OpenRequest(OpenIntent.Append()),
                        )
                    }
                assertEquals(FilesystemErrorCode.UNSUPPORTED, error.code)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun rootHandleOpenRequestRoutesCanonicalOpenSurface() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-root-open-request-")
        try {
            val rootPath = Path(tempDir.toString())
            Filesystem.openRoot(rootPath).use { root ->
                root.createDirectories(RelativePath.parse("region"))

                root.open(
                    RelativePath.parse("region/r.0.0.mca"),
                    OpenRequest(
                        intent = OpenIntent.WriteOnly(CreateDisposition.CREATE_OR_TRUNCATE),
                    ),
                ).use { handle ->
                    assertTrue(handle is WritableFileHandle)
                    handle.writeAllBytes("rooted".encodeToByteArray())
                }

                root.open(
                    RelativePath.parse("region/r.0.0.mca"),
                    OpenRequest(OpenIntent.ReadOnly),
                ).use { handle ->
                    assertTrue(handle is ReadableFileHandle)
                    assertContentEquals("rooted".encodeToByteArray(), handle.readAllBytes())
                }

                val error =
                    assertFailsWith<FilesystemException> {
                        root.open(
                            RelativePath.parse("region/r.0.0.mca"),
                            OpenRequest(OpenIntent.Append()),
                        )
                    }
                assertEquals(FilesystemErrorCode.UNSUPPORTED, error.code)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmFilesystemErrorCodePrefersTypedExceptionsBeforeReasonFallbacks() {
        val deniedWithMisleadingReason =
            AccessDeniedException(
                "/tmp/file",
                null,
                "Not a directory",
            )
        val typedNotDirectory = NotDirectoryException("/tmp/file/child")
        val genericNotDirectory =
            FileSystemException(
                "/tmp/file/child",
                null,
                "Not a directory",
            )

        assertEquals(FilesystemErrorCode.ACCESS_DENIED, jvmFilesystemErrorCode(deniedWithMisleadingReason))
        assertEquals(FilesystemErrorCode.NOT_DIRECTORY, jvmFilesystemErrorCode(typedNotDirectory))
        assertEquals(FilesystemErrorCode.NOT_DIRECTORY, jvmFilesystemErrorCode(genericNotDirectory))
    }

    @Test
    fun atomicMoveNotSupportedPrefersPathEvidenceBeforeReasonFallbacks() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-atomic-move-classifier-")
        try {
            val sourcePath = Path(tempDir.resolve("source.tmp").toString())
            val targetPath = Path(tempDir.resolve("target.tmp").toString())
            Filesystem.writeAllBytes(sourcePath, "source".encodeToByteArray())

            val misleadingCrossDeviceReason =
                AtomicMoveNotSupportedException(
                    sourcePath.toString(),
                    targetPath.toString(),
                    "Invalid cross-device link",
                )
            val providerUnsupported =
                AtomicMoveNotSupportedException(
                    sourcePath.toString(),
                    targetPath.toString(),
                    "Atomic move between providers is not supported",
                )
            val fallbackCrossDevice =
                AtomicMoveNotSupportedException(
                    "/tmp/source.tmp",
                    "/mnt/other/target.tmp",
                    "Invalid cross-device link",
                )

            assertEquals(
                FilesystemErrorCode.UNSUPPORTED,
                jvmFilesystemErrorCode(misleadingCrossDeviceReason, path = sourcePath, targetPath = targetPath),
            )
            assertEquals(
                FilesystemErrorCode.UNSUPPORTED,
                jvmFilesystemErrorCode(providerUnsupported, path = sourcePath, targetPath = targetPath),
            )
            assertEquals(FilesystemErrorCode.CROSS_DEVICE, jvmFilesystemErrorCode(fallbackCrossDevice))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun atomicMoveNotSupportedIsUnsupportedUnlessReasonLooksCrossDeviceWhenOnlyTheExceptionIsAvailable() {
        val providerUnsupported =
            AtomicMoveNotSupportedException(
                "/tmp/source.tmp",
                "/tmp/target.tmp",
                "Atomic move between providers is not supported",
            )
        val crossDevice =
            AtomicMoveNotSupportedException(
                "/tmp/source.tmp",
                "/mnt/other/target.tmp",
                "Invalid cross-device link",
            )

        assertEquals(FilesystemErrorCode.UNSUPPORTED, jvmFilesystemErrorCode(providerUnsupported))
        assertEquals(FilesystemErrorCode.CROSS_DEVICE, jvmFilesystemErrorCode(crossDevice))
    }

    @Test
    fun fullyReadAndWriteLoopAcrossPartialFileOps() {
        val handle = ChunkedTestFileHandle(chunkSize = 3, initialBytes = "abcdefghi".encodeToByteArray())

        val readBuffer = ByteArray(9)
        assertEquals(readBuffer.size, handle.readUpToAt(0L, readBuffer))
        assertEquals("abcdefghi", readBuffer.decodeToString())
        assertTrue(handle.readCalls > 1)

        val payload = "123456789".encodeToByteArray()
        assertEquals(payload.size, handle.writeFullyAt(0L, payload))
        assertEquals("123456789", handle.snapshot().decodeToString())
        assertTrue(handle.writeCalls > 1)
    }

    @Test
    fun readExactlyAtThrowsOnShortReadWhileReadUpToAtReturnsShortCount() {
        val handle = ChunkedTestFileHandle(chunkSize = 2, initialBytes = "abc".encodeToByteArray())

        val atMost = ByteArray(5)
        assertEquals(3, handle.readUpToAt(0L, atMost))
        assertContentEquals(byteArrayOf('a'.code.toByte(), 'b'.code.toByte(), 'c'.code.toByte(), 0, 0), atMost)

        val exactBuffer = ByteArray(5)
        val error =
            assertFailsWith<FilesystemException> {
                handle.readExactlyAt(0L, exactBuffer)
            }
        assertEquals(FilesystemErrorCode.IO, error.code)
        assertEquals(FilesystemOperation.READ_EXACT, error.operationKind)
        assertEquals(handle.path, error.path)
    }

    @Test
    fun fullyReadAndWriteLoopAcrossPartialMappedOps() {
        val region = ChunkedTestMappedRegion(chunkSize = 4, initialBytes = "abcdefghijkl".encodeToByteArray())

        val readBuffer = ByteArray(12)
        assertEquals(readBuffer.size, region.readUpToAt(0L, readBuffer))
        assertEquals("abcdefghijkl", readBuffer.decodeToString())
        assertTrue(region.readCalls > 1)

        val payload = "mnopqrstuvwx".encodeToByteArray()
        assertEquals(payload.size, region.writeFullyAt(0L, payload))
        assertEquals("mnopqrstuvwx", region.snapshot().decodeToString())
        assertTrue(region.writeCalls > 1)
    }

    @Test
    fun mappedReadExactlyAtThrowsOnShortReadWhileReadUpToAtReturnsShortCount() {
        val region = ChunkedTestMappedRegion(chunkSize = 2, initialBytes = "abc".encodeToByteArray())

        val atMost = ByteArray(5)
        assertEquals(3, region.readUpToAt(0L, atMost))
        assertContentEquals(byteArrayOf('a'.code.toByte(), 'b'.code.toByte(), 'c'.code.toByte(), 0, 0), atMost)

        val exactBuffer = ByteArray(5)
        val error =
            assertFailsWith<FilesystemException> {
                region.readExactlyAt(0L, exactBuffer)
            }
        assertEquals(FilesystemErrorCode.IO, error.code)
        assertEquals(FilesystemOperation.READ_EXACT, error.operationKind)
        assertEquals(region.path, error.path)
    }

    @Test
    fun preallocateExtendsFileWithoutShrinking() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-preallocate-")
        try {
            val file = Path(tempDir.resolve("r.2.3.mca").toString())

            Filesystem.openReadWrite(file, create = true).use { handle ->
                assertEquals(PreallocationResult.RESIZED_ONLY, handle.preallocate(32_768L))
                assertEquals(32_768L, handle.size())
                assertEquals(PreallocationResult.UNCHANGED, handle.preallocate(4_096L))
                assertEquals(32_768L, handle.size())
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun closedHandlesThrowStructuredFilesystemException() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-preallocate-closed-")
        try {
            val file = Path(tempDir.resolve("r.7.8.mca").toString())
            val handle = Filesystem.openReadWrite(file, create = true)
            handle.close()

            val sizeError =
                assertFailsWith<FilesystemException> {
                    handle.size()
                }
            assertEquals(FilesystemErrorCode.IO, sizeError.code)
            assertEquals(FilesystemOperation.CLOSED, sizeError.operationKind)
            assertEquals(file, sizeError.path)

            val preallocateError =
                assertFailsWith<FilesystemException> {
                    handle.preallocate(4_096L)
                }
            assertEquals(FilesystemErrorCode.IO, preallocateError.code)
            assertEquals(FilesystemOperation.CLOSED, preallocateError.operationKind)
            assertEquals(file, preallocateError.path)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun closeHandleFailClosedMarksLifecycleClosedEvenWhenCloseThrows() {
        val lifecycle = HandleLifecycleState()
        val path = Path("/tmp/close-failure.bin")

        val error =
            assertFailsWith<IllegalStateException> {
                closeHandleFailClosed(lifecycle) {
                    throw IllegalStateException("close-failure")
                }
            }

        assertEquals("close-failure", error.message)
        val closedError =
            assertFailsWith<FilesystemException> {
                lifecycle.checkOpen(path)
            }
        assertEquals(FilesystemErrorCode.IO, closedError.code)
        assertEquals(FilesystemOperation.CLOSED, closedError.operationKind)
        assertEquals(path, closedError.path)
    }

    @Test
    fun closeHandleFailClosedIsIdempotentAfterTheFirstClose() {
        val lifecycle = HandleLifecycleState()
        var closes = 0

        closeHandleFailClosed(lifecycle) {
            closes += 1
        }
        closeHandleFailClosed(lifecycle) {
            closes += 1
        }

        assertEquals(1, closes)
    }

    @Test
    fun handleLifecycleCloseIsAtomicUnderConcurrentRaces() {
        repeat(256) {
            val lifecycle = HandleLifecycleState()
            val successCount = AtomicInteger(0)

            runConcurrentRace(participants = 16) {
                if (lifecycle.close()) {
                    successCount.incrementAndGet()
                }
            }

            assertEquals(1, successCount.get())
            assertTrue(lifecycle.isClosed)
        }
    }

    @Test
    fun memoryMapLifecycleCloseIsAtomicUnderConcurrentRaces() {
        repeat(256) {
            val lifecycle = MemoryMapLifecycleState()
            val successCount = AtomicInteger(0)

            runConcurrentRace(participants = 16) {
                if (lifecycle.close()) {
                    successCount.incrementAndGet()
                }
            }

            assertEquals(1, successCount.get())
            val closedError =
                assertFailsWith<FilesystemException> {
                    lifecycle.checkOpen(Path("/tmp/mapped.bin"))
                }
            assertEquals(FilesystemErrorCode.IO, closedError.code)
            assertEquals(FilesystemOperation.CLOSED, closedError.operationKind)
        }
    }

    @Test
    fun useHelpersPreservePrimaryFailuresAndSuppressCleanupFailures() {
        val fileError =
            assertFailsWith<IllegalStateException> {
                TestFailureFileHandle(closeFailureMessage = "file-close-failure").use {
                    throw IllegalStateException("file-body-failure")
                }
            }
        assertEquals("file-body-failure", fileError.message)
        assertEquals(listOf("file-close-failure"), fileError.suppressedExceptions.map { it.message })

        val lockError =
            assertFailsWith<IllegalStateException> {
                TestFailureRangeLock(closeFailureMessage = "lock-close-failure").use {
                    throw IllegalStateException("lock-body-failure")
                }
            }
        assertEquals("lock-body-failure", lockError.message)
        assertEquals(listOf("lock-close-failure"), lockError.suppressedExceptions.map { it.message })

        val regionError =
            assertFailsWith<IllegalStateException> {
                TestFailureMappedRegion(closeFailureMessage = "region-close-failure").use {
                    throw IllegalStateException("region-body-failure")
                }
            }
        assertEquals("region-body-failure", regionError.message)
        assertEquals(listOf("region-close-failure"), regionError.suppressedExceptions.map { it.message })
    }

    @Test
    fun preserveCopiedFileMetadataPrefersOpenHandleCopyWhenAvailable() {
        val sourceHandle = TestFailureFileHandle()
        val targetHandle = TestFailureFileHandle()
        val calls = mutableListOf<String>()
        val sourceSnapshot =
            FileMetadata(
                path = Path("/source.bin"),
                type = EntryType.FILE,
                accessedAt = Instant.fromEpochMilliseconds(1_700_100_000_000L),
            )

        val result =
            preserveCopiedFileMetadata(
                source = Path("/source.bin"),
                sourceHandle = sourceHandle,
                sourceMetadataSnapshot = sourceSnapshot,
                target = Path("/target.bin"),
                targetHandle = targetHandle,
                followSourceSymlinks = true,
                followTargetSymlinks = false,
                preservation = MetadataPreservationProfile.PERMISSIONS,
                copyFileMetadataToOpenHandle = { source, readable, target, writable, followSourceSymlinks, sourceMetadataSnapshot, preservation ->
                    calls +=
                        "handle:$source->$target:${readable === sourceHandle}:${writable === targetHandle}:" +
                            "$followSourceSymlinks:${sourceMetadataSnapshot == sourceSnapshot}:" +
                            "${preservation == MetadataPreservationProfile.PERMISSIONS}"
                    MetadataPreservationProfile.PERMISSIONS
                },
                copyFileMetadataByPath = { _, _, _, _, _, _ ->
                    calls += "path"
                    MetadataPreservationProfile.NONE
                },
            )

        assertEquals(
            listOf("handle:/source.bin->/target.bin:true:true:true:true:true"),
            calls,
        )
        assertEquals(
            MetadataPreservationResult(
                requested = MetadataPreservationProfile.PERMISSIONS,
                applied = MetadataPreservationProfile.PERMISSIONS,
            ),
            result,
        )
    }

    @Test
    fun preserveCopiedFileMetadataFallsBackToPathCopyWhenHandleCopyIsUnavailable() {
        val calls = mutableListOf<String>()
        val sourceSnapshot =
            FileMetadata(
                path = Path("/source.bin"),
                type = EntryType.FILE,
                accessedAt = Instant.fromEpochMilliseconds(1_700_100_123_000L),
            )

        val result =
            preserveCopiedFileMetadata(
                source = Path("/source.bin"),
                sourceHandle = null,
                sourceMetadataSnapshot = sourceSnapshot,
                target = Path("/target.bin"),
                targetHandle = TestFailureFileHandle(),
                followSourceSymlinks = false,
                followTargetSymlinks = true,
                preservation = TIMESTAMPS_WITH_CREATION,
                copyFileMetadataToOpenHandle = { _, _, _, _, _, _, _ ->
                    calls += "handle"
                    null
                },
                copyFileMetadataByPath = { source, target, followSourceSymlinks, followTargetSymlinks, sourceMetadataSnapshot, preservation ->
                    calls +=
                        "path:$source->$target:$followSourceSymlinks:$followTargetSymlinks:" +
                            "${sourceMetadataSnapshot == sourceSnapshot}:" +
                            "${preservation == TIMESTAMPS_WITH_CREATION}"
                    MetadataPreservationProfile.TIMESTAMPS
                },
            )

        assertEquals(
            listOf("handle", "path:/source.bin->/target.bin:false:true:true:true"),
            calls,
        )
        assertEquals(
            MetadataPreservationResult(
                requested = TIMESTAMPS_WITH_CREATION,
                applied = MetadataPreservationProfile.TIMESTAMPS,
            ),
            result,
        )
    }

    @Test
    fun atomicReplacePreservesWriterFailureAndSuppressesCleanupFailures() {
        val writerError =
            assertFailsWith<IllegalStateException> {
                atomicReplaceImpl(
                    target = Path("/target/region/r.0.0.mca"),
                    options = ReplaceOptions(),
                    capabilities = {
                        FilesystemCapabilities(
                            dataOnlySync = CapabilityGuarantee.GUARANTEED,
                            fullSync = CapabilityGuarantee.GUARANTEED,
                            directorySync = CapabilityGuarantee.GUARANTEED,
                            atomicReplace = CapabilityGuarantee.GUARANTEED,
                            noReplaceMove = CapabilityGuarantee.GUARANTEED,
                            atomicAppend = CapabilityGuarantee.GUARANTEED,
                            noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                            replaceDurability = ReplaceDurability.FULLY_DURABLE,
                            preallocation = CapabilityGuarantee.UNAVAILABLE,
                            holePunching = CapabilityGuarantee.UNAVAILABLE,
                            rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                            memoryMap = CapabilityGuarantee.UNAVAILABLE,
                            directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                            creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                        )
                    },
                    createDirectories = {},
                    createTempFile = {
                            _, _, _ ->
                        TestAtomicReplaceTempFile(
                            path = Path("/tmp/replace.tmp"),
                            delegate = TestFailureFileHandle(closeFailureMessage = "close-failure"),
                        )
                    },
                    move = { _, _, _, _ -> error("move should not run after writer failure") },
                    syncDirectory = { error("syncDirectory should not run after writer failure") },
                    delete = { _, _, _ -> throw IllegalStateException("delete-failure") },
                ) { _, _ ->
                    throw IllegalStateException("writer-failure")
                }
            }

        assertEquals("writer-failure", writerError.message)
        assertEquals(listOf("close-failure", "delete-failure"), writerError.suppressedExceptions.map { it.message })
    }

    @Test
    fun atomicReplacePreservesSyncFailureAndSuppressesCleanupFailures() {
        val syncError =
            assertFailsWith<IllegalStateException> {
                atomicReplaceImpl(
                    target = Path("/target/region/r.0.1.mca"),
                    options = ReplaceOptions(syncFile = true, syncDirectory = false),
                    capabilities = {
                        FilesystemCapabilities(
                            dataOnlySync = CapabilityGuarantee.GUARANTEED,
                            fullSync = CapabilityGuarantee.GUARANTEED,
                            directorySync = CapabilityGuarantee.GUARANTEED,
                            atomicReplace = CapabilityGuarantee.GUARANTEED,
                            noReplaceMove = CapabilityGuarantee.GUARANTEED,
                            atomicAppend = CapabilityGuarantee.GUARANTEED,
                            noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                            replaceDurability = ReplaceDurability.FULLY_DURABLE,
                            preallocation = CapabilityGuarantee.UNAVAILABLE,
                            holePunching = CapabilityGuarantee.UNAVAILABLE,
                            rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                            memoryMap = CapabilityGuarantee.UNAVAILABLE,
                            directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                            creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                        )
                    },
                    createDirectories = {},
                    createTempFile = {
                            _, _, _ ->
                        TestAtomicReplaceTempFile(
                            path = Path("/tmp/replace-sync.tmp"),
                            delegate =
                                TestFailureFileHandle(
                                    syncFailureMessage = "sync-failure",
                                    closeFailureMessage = "close-failure",
                                ),
                        )
                    },
                    move = { _, _, _, _ -> error("move should not run after sync failure") },
                    syncDirectory = { error("syncDirectory should not run after sync failure") },
                    delete = { _, _, _ -> throw IllegalStateException("delete-failure") },
                ) { _, _ -> }
            }

        assertEquals("sync-failure", syncError.message)
        assertEquals(listOf("close-failure", "delete-failure"), syncError.suppressedExceptions.map { it.message })
    }

    @Test
    fun atomicReplacePrefersOpenHandleMetadataPreservationWhenAvailable() {
        val calls = mutableListOf<String>()
        val target = Path("/target/region/r.0.5.mca")
        val temp = Path("/target/region/.r.0.5.mca.tmp")
        lateinit var tempHandle: AtomicReplaceTempFile

        val result =
            atomicReplaceImpl(
            target = target,
            options =
                ReplaceOptions(
                    syncFile = true,
                    syncDirectory = false,
                    createParentDirectories = false,
                    metadataPreservation = MetadataPreservationProfile.PERMISSIONS,
                ),
            capabilities = {
                FilesystemCapabilities(
                    dataOnlySync = CapabilityGuarantee.GUARANTEED,
                    fullSync = CapabilityGuarantee.GUARANTEED,
                    directorySync = CapabilityGuarantee.GUARANTEED,
                    atomicReplace = CapabilityGuarantee.GUARANTEED,
                    noReplaceMove = CapabilityGuarantee.GUARANTEED,
                    atomicAppend = CapabilityGuarantee.GUARANTEED,
                    noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                    replaceDurability = ReplaceDurability.FULLY_DURABLE,
                    preallocation = CapabilityGuarantee.UNAVAILABLE,
                    holePunching = CapabilityGuarantee.UNAVAILABLE,
                    rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                    memoryMap = CapabilityGuarantee.UNAVAILABLE,
                    directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                    creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                )
            },
            stat = { path, _ ->
                when (path) {
                    Path("/target/region") -> FileMetadata(path, EntryType.DIRECTORY)
                    target -> FileMetadata(path, EntryType.FILE)
                    else ->
                        throw FilesystemException(
                            "Path does not exist: $path",
                            path = path,
                            code = FilesystemErrorCode.NOT_FOUND,
                            operation = FilesystemOperation.STAT.tag(),
                        )
                }
            },
            createDirectories = { calls += "mkdir:$it" },
            createTempFile = { _, _, _ ->
                TestAtomicReplaceTempFile(
                    path = temp,
                    delegate =
                        object : FileHandle {
                            override val path: Path = temp

                            override fun readAt(
                                offset: Long,
                                destination: ByteArray,
                                destinationOffset: Int,
                                byteCount: Int,
                            ): Int = 0

                            override fun writeAt(
                                offset: Long,
                                source: ByteArray,
                                sourceOffset: Int,
                                byteCount: Int,
                            ): Int {
                                calls += "write"
                                return byteCount
                            }

                            override fun size(): Long = 0L

                            override fun truncate(size: Long) = Unit

                            override fun sync(mode: SyncMode) {
                                calls += "sync:$mode"
                            }

                            override fun preallocate(size: Long): PreallocationResult = PreallocationResult.UNSUPPORTED

                            override fun punchHole(offset: Long, length: Long): HolePunchResult = HolePunchResult.UNSUPPORTED

                            override fun tryLock(kind: LockKind, offset: Long, length: Long): FileRangeLock? = null

                            override fun lock(kind: LockKind, offset: Long, length: Long): FileRangeLock =
                                error("not needed for test")

                            override fun mapReadOnly(offset: Long, length: Long): ReadableMemoryMappedRegion =
                                error("not needed for test")

                            override fun mapReadWrite(offset: Long, length: Long): MemoryMappedRegion =
                                error("not needed for test")

                            override fun mapPrivate(offset: Long, length: Long): MemoryMappedRegion =
                                error("not needed for test")

                            override fun close() = Unit
                        },
                ).also {
                    tempHandle = it
                    calls += "temp"
                }
            },
            copyFileMetadataToOpenHandle = { source, sourceHandle, replacementTemp, targetHandle, followSourceSymlinks, sourceMetadataSnapshot, preservation ->
                calls +=
                    "preserve-handle:$source->$replacementTemp:${sourceHandle == null}:" +
                        "${targetHandle === tempHandle}:$followSourceSymlinks:" +
                        "${sourceMetadataSnapshot?.path == source}:" +
                        "${preservation == MetadataPreservationProfile.PERMISSIONS}"
                MetadataPreservationProfile.PERMISSIONS
            },
            copyFileMetadata = { _, _, _, _, _, _ ->
                calls += "preserve-path"
                MetadataPreservationProfile.NONE
            },
            move = { source, destination, _, _ ->
                calls += "move:$source->$destination"
            },
            syncDirectory = { path -> calls += "dirsync:$path" },
            delete = { path, _, _ -> calls += "delete:$path" },
        ) { handle ->
            handle.writeFullyAt(0L, "payload".encodeToByteArray())
        }

        assertEquals(
            listOf(
                "temp",
                "write",
                "preserve-handle:/target/region/r.0.5.mca->/target/region/.r.0.5.mca.tmp:true:true:false:true:true",
                "sync:FULL",
                "move:/target/region/.r.0.5.mca.tmp->/target/region/r.0.5.mca",
            ),
            calls,
        )
        assertEquals(MetadataPreservationProfile.PERMISSIONS, result.metadataPreservation.applied)
    }

    @Test
    fun atomicReplaceSupportsTempFilesWithoutVisibleNamespacePathUntilPublish() {
        val advisoryTemp = Path("/target/region/.advisory-only.tmp")
        val latePublishedTemp = Path("/target/region/.late-published.tmp")
        val target = Path("/target/region/r.0.5.mca")
        val calls = mutableListOf<String>()

        val result =
            atomicReplaceImpl(
                target = target,
                options =
                    ReplaceOptions(
                        syncFile = false,
                        syncDirectory = false,
                        createParentDirectories = false,
                    ),
                capabilities = {
                    FilesystemCapabilities(
                        dataOnlySync = CapabilityGuarantee.GUARANTEED,
                        fullSync = CapabilityGuarantee.GUARANTEED,
                        directorySync = CapabilityGuarantee.UNAVAILABLE,
                        atomicReplace = CapabilityGuarantee.GUARANTEED,
                        noReplaceMove = CapabilityGuarantee.GUARANTEED,
                        atomicAppend = CapabilityGuarantee.GUARANTEED,
                        noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                        replaceDurability = ReplaceDurability.FULLY_DURABLE,
                        preallocation = CapabilityGuarantee.UNAVAILABLE,
                        holePunching = CapabilityGuarantee.UNAVAILABLE,
                        rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                        memoryMap = CapabilityGuarantee.UNAVAILABLE,
                        directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                        creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                    )
                },
                createDirectories = { error("not expected") },
                createTempFile = { _, _, _ ->
                    TestAtomicReplaceTempFile(
                        path = advisoryTemp,
                        namespacePath = null,
                        onPublish = { publishTarget, capability, fallback, move ->
                            calls += "publish:$publishTarget"
                            performAtomicReplaceMove(
                                source = latePublishedTemp,
                                target = publishTarget,
                                capability = capability,
                                fallback = fallback,
                                move = move,
                            )
                        },
                        onCleanup = {
                            calls += "cleanup"
                        },
                    ).also {
                        calls += "temp"
                    }
                },
                move = { source, destination, _, atomic ->
                    calls += "move:$source->$destination:$atomic"
                },
                syncDirectory = { error("directory sync should be skipped") },
                delete = { path, _, _ -> calls += "delete:$path" },
            ) { handle ->
                calls += "writer:${handle.path}"
            }

        assertEquals(
            listOf(
                "temp",
                "writer:/target/region/.advisory-only.tmp",
                "publish:/target/region/r.0.5.mca",
                "move:/target/region/.late-published.tmp->/target/region/r.0.5.mca:true",
            ),
            calls,
        )
        assertEquals(AtomicReplaceOutcome.Atomic, result.outcome)
        assertEquals(AtomicReplaceMoveMode.ATOMIC, result.moveMode)
        assertTrue(result.attemptedAtomicMove)
    }

    @Test
    fun atomicReplaceReportsRequestedButUnappliedMetadataWhenExistingTargetIsNotRegularFile() {
        data class Case(
            val name: String,
            val metadata: FileMetadata?,
        )

        val target = Path("/target/region/r.0.5.mca")
        val requested =
            MetadataPreservationProfile.PERMISSIONS +
                MetadataPreservationProfile.TIMESTAMPS
        val cases =
            listOf(
                Case(name = "missing", metadata = null),
                Case(name = "symlink", metadata = FileMetadata(target, EntryType.SYMLINK)),
                Case(name = "directory", metadata = FileMetadata(target, EntryType.DIRECTORY)),
            )

        cases.forEach { case ->
            val metadataCalls = mutableListOf<String>()

            val result =
                atomicReplaceImpl(
                target = target,
                options =
                    ReplaceOptions(
                        syncFile = false,
                        syncDirectory = false,
                        createParentDirectories = false,
                        metadataPreservation = requested,
                    ),
                capabilities = {
                    FilesystemCapabilities(
                        dataOnlySync = CapabilityGuarantee.GUARANTEED,
                        fullSync = CapabilityGuarantee.GUARANTEED,
                        directorySync = CapabilityGuarantee.GUARANTEED,
                        atomicReplace = CapabilityGuarantee.GUARANTEED,
                        noReplaceMove = CapabilityGuarantee.GUARANTEED,
                        atomicAppend = CapabilityGuarantee.GUARANTEED,
                        noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                        replaceDurability = ReplaceDurability.FULLY_DURABLE,
                        preallocation = CapabilityGuarantee.UNAVAILABLE,
                        holePunching = CapabilityGuarantee.UNAVAILABLE,
                        rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                        memoryMap = CapabilityGuarantee.UNAVAILABLE,
                        directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                        creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                    )
                },
                stat = { path, _ ->
                    when (path) {
                        Path("/target/region") -> FileMetadata(path, EntryType.DIRECTORY)
                        target ->
                            case.metadata
                                ?: throw FilesystemException(
                                    "Path does not exist: $path",
                                    path = path,
                                    code = FilesystemErrorCode.NOT_FOUND,
                                    operation = FilesystemOperation.STAT.tag(),
                                )
                        else ->
                            throw FilesystemException(
                                "Path does not exist: $path",
                                path = path,
                                code = FilesystemErrorCode.NOT_FOUND,
                                operation = FilesystemOperation.STAT.tag(),
                            )
                    }
                },
                createDirectories = { error("createDirectories should not run for ${case.name}") },
                createTempFile = { _, _, _ -> TestAtomicReplaceTempFile(path = Path("/tmp/replace-${case.name}.tmp")) },
                copyFileMetadataToOpenHandle = { _, _, _, _, _, _, _ ->
                    metadataCalls += "handle"
                    MetadataPreservationProfile.NONE
                },
                copyFileMetadata = { _, _, _, _, _, _ ->
                    metadataCalls += "path"
                    MetadataPreservationProfile.NONE
                },
                move = { _, _, _, _ -> },
                syncDirectory = { error("syncDirectory should not run when disabled") },
                delete = { _, _, _ -> },
            ) { _, _ -> }

            assertEquals(emptyList(), metadataCalls, case.name)
            assertEquals(
                MetadataPreservationResult(
                    requested = requested,
                    applied = MetadataPreservationProfile.NONE,
                ),
                result.metadataPreservation,
                case.name,
            )
        }
    }

    @Test
    fun atomicReplaceSyncsCreatedParentChainTopDown() {
        val syncCalls = mutableListOf<Path>()

        atomicReplaceImpl(
            target = Path("/existing/new-parent/region/r.0.3.mca"),
            options = ReplaceOptions(syncFile = false, syncDirectory = true, createParentDirectories = true),
            capabilities = {
                FilesystemCapabilities(
                    dataOnlySync = CapabilityGuarantee.GUARANTEED,
                    fullSync = CapabilityGuarantee.GUARANTEED,
                    directorySync = CapabilityGuarantee.GUARANTEED,
                    atomicReplace = CapabilityGuarantee.GUARANTEED,
                    noReplaceMove = CapabilityGuarantee.GUARANTEED,
                    atomicAppend = CapabilityGuarantee.GUARANTEED,
                    noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                    replaceDurability = ReplaceDurability.FULLY_DURABLE,
                    preallocation = CapabilityGuarantee.UNAVAILABLE,
                    holePunching = CapabilityGuarantee.UNAVAILABLE,
                    rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                    memoryMap = CapabilityGuarantee.UNAVAILABLE,
                    directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                    creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                )
            },
            stat = { path, _ ->
                when (path.toString()) {
                    "/existing" -> FileMetadata(path, EntryType.DIRECTORY)
                    else ->
                        throw FilesystemException(
                            "Path does not exist: $path",
                            path = path,
                            code = FilesystemErrorCode.NOT_FOUND,
                            operation = FilesystemOperation.STAT.tag(),
                        )
                }
            },
            createDirectories = {},
            createTempFile = { parent, _, _ -> TestAtomicReplaceTempFile(path = Path("${parent.toString()}/replace.tmp")) },
            move = { _, _, _, _ -> },
            syncDirectory = { path -> syncCalls += path },
            delete = { _, _, _ -> },
        ) { _, _ -> }

        assertEquals(
            listOf(
                Path("/existing"),
                Path("/existing/new-parent"),
                Path("/existing/new-parent/region"),
            ),
            syncCalls,
        )
    }

    @Test
    fun atomicReplaceSyncsDotBeforeNewRelativeParentChain() {
        val syncCalls = mutableListOf<Path>()

        atomicReplaceImpl(
            target = Path("foo/bar/baz.txt"),
            options = ReplaceOptions(syncFile = false, syncDirectory = true, createParentDirectories = true),
            capabilities = {
                FilesystemCapabilities(
                    dataOnlySync = CapabilityGuarantee.GUARANTEED,
                    fullSync = CapabilityGuarantee.GUARANTEED,
                    directorySync = CapabilityGuarantee.GUARANTEED,
                    atomicReplace = CapabilityGuarantee.GUARANTEED,
                    noReplaceMove = CapabilityGuarantee.GUARANTEED,
                    atomicAppend = CapabilityGuarantee.GUARANTEED,
                    noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                    replaceDurability = ReplaceDurability.FULLY_DURABLE,
                    preallocation = CapabilityGuarantee.UNAVAILABLE,
                    holePunching = CapabilityGuarantee.UNAVAILABLE,
                    rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                    memoryMap = CapabilityGuarantee.UNAVAILABLE,
                    directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                    creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                )
            },
            stat = { path, _ ->
                when (path.toString()) {
                    "." -> FileMetadata(path, EntryType.DIRECTORY)
                    else ->
                        throw FilesystemException(
                            "Path does not exist: $path",
                            path = path,
                            code = FilesystemErrorCode.NOT_FOUND,
                            operation = FilesystemOperation.STAT.tag(),
                        )
                }
            },
            createDirectories = {},
            createTempFile = { parent, _, _ -> TestAtomicReplaceTempFile(path = Path("${parent.toString()}/replace.tmp")) },
            move = { _, _, _, _ -> },
            syncDirectory = { path -> syncCalls += path },
            delete = { _, _, _ -> },
        ) { _, _ -> }

        assertEquals(
            listOf(
                Path("."),
                Path("foo"),
                Path("foo/bar"),
            ),
            syncCalls,
        )
    }

    @Test
    fun atomicReplaceAttemptsAtomicMoveWhenCapabilityIsBestEffort() {
        var observedAtomicFlag: Boolean? = null

        val result =
            atomicReplaceImpl(
                target = Path("/target/region/r.0.2.mca"),
                options = ReplaceOptions(syncFile = false, syncDirectory = false),
                capabilities = {
                    FilesystemCapabilities(
                        dataOnlySync = CapabilityGuarantee.BEST_EFFORT,
                        fullSync = CapabilityGuarantee.GUARANTEED,
                        directorySync = CapabilityGuarantee.BEST_EFFORT,
                        atomicReplace = CapabilityGuarantee.BEST_EFFORT,
                        noReplaceMove = CapabilityGuarantee.GUARANTEED,
                        atomicAppend = CapabilityGuarantee.BEST_EFFORT,
                        noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                        replaceDurability = ReplaceDurability.NO_DIRECTORY_DURABILITY,
                        preallocation = CapabilityGuarantee.UNAVAILABLE,
                        holePunching = CapabilityGuarantee.UNAVAILABLE,
                        rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                        memoryMap = CapabilityGuarantee.UNAVAILABLE,
                        directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                        creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                    )
                },
                createDirectories = {},
                createTempFile = { _, _, _ -> TestAtomicReplaceTempFile(path = Path("/tmp/replace-emulated.tmp")) },
                move = { _, _, replaceExisting, atomic ->
                    assertTrue(replaceExisting)
                    observedAtomicFlag = atomic
                },
                syncDirectory = { error("syncDirectory should not run when disabled") },
                delete = { _, _, _ -> },
            ) { _, _ -> }

        assertEquals(true, observedAtomicFlag)
        assertEquals(AtomicReplaceOutcome.Atomic, result.outcome)
        assertEquals(AtomicReplaceMoveMode.ATOMIC, result.moveMode)
        assertTrue(result.attemptedAtomicMove)
    }

    @Test
    fun atomicReplaceFallsBackToNonAtomicMoveWhenAtomicMoveIsUnsupported() {
        val moveCalls = mutableListOf<Boolean>()

        val result =
            atomicReplaceImpl(
                target = Path("/target/region/r.0.2.mca"),
                options = ReplaceOptions(syncFile = false, syncDirectory = false),
                capabilities = {
                    FilesystemCapabilities(
                        dataOnlySync = CapabilityGuarantee.BEST_EFFORT,
                        fullSync = CapabilityGuarantee.GUARANTEED,
                        directorySync = CapabilityGuarantee.BEST_EFFORT,
                        atomicReplace = CapabilityGuarantee.BEST_EFFORT,
                        noReplaceMove = CapabilityGuarantee.GUARANTEED,
                        atomicAppend = CapabilityGuarantee.BEST_EFFORT,
                        noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                        replaceDurability = ReplaceDurability.NO_DIRECTORY_DURABILITY,
                        preallocation = CapabilityGuarantee.UNAVAILABLE,
                        holePunching = CapabilityGuarantee.UNAVAILABLE,
                        rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                        memoryMap = CapabilityGuarantee.UNAVAILABLE,
                        directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                        creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                    )
                },
                createDirectories = {},
                createTempFile = { _, _, _ -> TestAtomicReplaceTempFile(path = Path("/tmp/replace-emulated.tmp")) },
                move = { source, target, replaceExisting, atomic ->
                    assertEquals(Path("/tmp/replace-emulated.tmp"), source)
                    assertEquals(Path("/target/region/r.0.2.mca"), target)
                    assertTrue(replaceExisting)
                    moveCalls += atomic
                    if (atomic) {
                        throw FilesystemException(
                            "atomic move unsupported",
                            path = source,
                            targetPath = target,
                            code = FilesystemErrorCode.UNSUPPORTED,
                            operation = "rename-atomic",
                        )
                    }
                },
                syncDirectory = { error("syncDirectory should not run when disabled") },
                delete = { _, _, _ -> },
            ) { _, _ -> }

        assertEquals(listOf(true, false), moveCalls)
        assertEquals(AtomicReplaceOutcome.NonAtomicFallback, result.outcome)
        assertEquals(AtomicReplaceMoveMode.NON_ATOMIC, result.moveMode)
        assertTrue(result.attemptedAtomicMove)
        assertTrue(result.usedNonAtomicFallback)
    }

    @Test
    fun atomicReplaceReportsDirectNonAtomicOutcomeWhenAtomicMoveIsUnavailable() {
        val moveCalls = mutableListOf<Boolean>()

        val result =
            performAtomicReplaceMove(
                source = Path("/tmp/replace-direct.tmp"),
                target = Path("/target/region/r.0.3.mca"),
                capability = CapabilityGuarantee.UNAVAILABLE,
                fallback = AtomicMoveFallback.FALLBACK_TO_NON_ATOMIC,
            ) { _, _, _, atomic ->
                moveCalls += atomic
            }

        assertEquals(listOf(false), moveCalls)
        assertEquals(AtomicReplaceOutcome.NonAtomicDirect, result.outcome)
        assertEquals(AtomicReplaceMoveMode.NON_ATOMIC, result.moveMode)
        assertFalse(result.attemptedAtomicMove)
        assertTrue(result.usedNonAtomicDirect)
        assertFalse(result.usedNonAtomicFallback)
    }

    @Test
    fun atomicReplaceCanRequireAtomicMoveWithoutFallback() {
        val moveCalls = mutableListOf<Boolean>()

        val error =
            assertFailsWith<FilesystemException> {
                atomicReplaceImpl(
                    target = Path("/target/region/r.0.2.mca"),
                    options =
                        ReplaceOptions(
                            syncFile = false,
                            syncDirectory = false,
                            atomicMoveFallback = AtomicMoveFallback.FAIL,
                        ),
                    capabilities = {
                        FilesystemCapabilities(
                            dataOnlySync = CapabilityGuarantee.BEST_EFFORT,
                            fullSync = CapabilityGuarantee.GUARANTEED,
                            directorySync = CapabilityGuarantee.BEST_EFFORT,
                            atomicReplace = CapabilityGuarantee.BEST_EFFORT,
                            noReplaceMove = CapabilityGuarantee.GUARANTEED,
                            atomicAppend = CapabilityGuarantee.BEST_EFFORT,
                            noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                            replaceDurability = ReplaceDurability.NO_DIRECTORY_DURABILITY,
                            preallocation = CapabilityGuarantee.UNAVAILABLE,
                            holePunching = CapabilityGuarantee.UNAVAILABLE,
                            rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                            memoryMap = CapabilityGuarantee.UNAVAILABLE,
                            directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                            creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                        )
                    },
                    createDirectories = {},
                    createTempFile = { _, _, _ -> TestAtomicReplaceTempFile(path = Path("/tmp/replace-emulated.tmp")) },
                    move = { source, target, replaceExisting, atomic ->
                        assertTrue(replaceExisting)
                        moveCalls += atomic
                        if (atomic) {
                            throw FilesystemException(
                                "atomic move unsupported",
                                path = source,
                                targetPath = target,
                                code = FilesystemErrorCode.UNSUPPORTED,
                                operation = "rename-atomic",
                            )
                        }
                    },
                    syncDirectory = { error("syncDirectory should not run when disabled") },
                    delete = { _, _, _ -> },
                ) { _, _ -> }
            }

        assertEquals(FilesystemErrorCode.UNSUPPORTED, error.code)
        assertEquals(listOf(true), moveCalls)
    }

    @Test
    fun atomicReplaceCanRequireAtomicMoveAttemptWithoutRequiringAtomicSuccess() {
        val moveCalls = mutableListOf<Boolean>()

        val result =
            atomicReplaceImpl(
                target = Path("/target/region/r.0.2.mca"),
                options =
                    ReplaceOptions(
                        syncFile = false,
                        syncDirectory = false,
                        requireAtomicMoveAttempt = true,
                    ),
                capabilities = {
                    FilesystemCapabilities(
                        dataOnlySync = CapabilityGuarantee.BEST_EFFORT,
                        fullSync = CapabilityGuarantee.GUARANTEED,
                        directorySync = CapabilityGuarantee.BEST_EFFORT,
                        atomicReplace = CapabilityGuarantee.BEST_EFFORT,
                        noReplaceMove = CapabilityGuarantee.GUARANTEED,
                        atomicAppend = CapabilityGuarantee.BEST_EFFORT,
                        noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                        replaceDurability = ReplaceDurability.NO_DIRECTORY_DURABILITY,
                        preallocation = CapabilityGuarantee.UNAVAILABLE,
                        holePunching = CapabilityGuarantee.UNAVAILABLE,
                        rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                        memoryMap = CapabilityGuarantee.UNAVAILABLE,
                        directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                        creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                    )
                },
                createDirectories = {},
                createTempFile = { _, _, _ -> TestAtomicReplaceTempFile(path = Path("/tmp/replace-emulated.tmp")) },
                move = { source, target, replaceExisting, atomic ->
                    assertTrue(replaceExisting)
                    moveCalls += atomic
                    if (atomic) {
                        throw FilesystemException(
                            "atomic move unsupported",
                            path = source,
                            targetPath = target,
                            code = FilesystemErrorCode.UNSUPPORTED,
                            operation = "rename-atomic",
                        )
                    }
                },
                syncDirectory = { error("syncDirectory should not run when disabled") },
                delete = { _, _, _ -> },
            ) { _, _ -> }

        assertEquals(listOf(true, false), moveCalls)
        assertEquals(AtomicReplaceOutcome.NonAtomicFallback, result.outcome)
        assertEquals(AtomicReplaceMoveMode.NON_ATOMIC, result.moveMode)
        assertTrue(result.attemptedAtomicMove)
        assertTrue(result.usedNonAtomicFallback)
    }

    @Test
    fun atomicReplaceCanRequireAtomicMoveAttemptBeforeAnySideEffects() {
        val error =
            assertFailsWith<FilesystemException> {
                atomicReplaceImpl(
                    target = Path("/target/region/r.0.2.mca"),
                    options =
                        ReplaceOptions(
                            syncFile = false,
                            syncDirectory = false,
                            requireAtomicMoveAttempt = true,
                        ),
                    capabilities = {
                        FilesystemCapabilities(
                            dataOnlySync = CapabilityGuarantee.BEST_EFFORT,
                            fullSync = CapabilityGuarantee.GUARANTEED,
                            directorySync = CapabilityGuarantee.BEST_EFFORT,
                            atomicReplace = CapabilityGuarantee.UNAVAILABLE,
                            noReplaceMove = CapabilityGuarantee.GUARANTEED,
                            atomicAppend = CapabilityGuarantee.BEST_EFFORT,
                            noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                            replaceDurability = ReplaceDurability.NO_DIRECTORY_DURABILITY,
                            preallocation = CapabilityGuarantee.UNAVAILABLE,
                            holePunching = CapabilityGuarantee.UNAVAILABLE,
                            rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                            memoryMap = CapabilityGuarantee.UNAVAILABLE,
                            directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                            creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                        )
                    },
                    createDirectories = { error("createDirectories should not run when atomic attempt is required") },
                    createTempFile = { _, _, _ -> error("createTempFile should not run when atomic attempt is required") },
                    move = { _, _, _, _ -> error("move should not run when atomic attempt is required") },
                    syncDirectory = { error("syncDirectory should not run when atomic attempt is required") },
                    delete = { _, _, _ -> error("delete should not run when atomic attempt is required") },
                ) { _, _ -> }
            }

        assertEquals(FilesystemErrorCode.UNSUPPORTED, error.code)
        assertEquals(FilesystemOperation.RENAME_ATOMIC, error.operationKind)
    }

    @Test
    fun atomicReplaceCanRequireDirectorySyncAvailabilityBeforeAnySideEffects() {
        val error =
            assertFailsWith<FilesystemException> {
                atomicReplaceImpl(
                    target = Path("/target/region/r.0.2.mca"),
                    options =
                        ReplaceOptions(
                            syncFile = true,
                            syncDirectory = true,
                            requireDirectorySyncAvailability = true,
                        ),
                    capabilities = {
                        FilesystemCapabilities(
                            dataOnlySync = CapabilityGuarantee.GUARANTEED,
                            fullSync = CapabilityGuarantee.GUARANTEED,
                            directorySync = CapabilityGuarantee.UNAVAILABLE,
                            atomicReplace = CapabilityGuarantee.GUARANTEED,
                            noReplaceMove = CapabilityGuarantee.GUARANTEED,
                            atomicAppend = CapabilityGuarantee.GUARANTEED,
                            noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                            replaceDurability = ReplaceDurability.NO_DIRECTORY_DURABILITY,
                            preallocation = CapabilityGuarantee.UNAVAILABLE,
                            holePunching = CapabilityGuarantee.UNAVAILABLE,
                            rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                            memoryMap = CapabilityGuarantee.UNAVAILABLE,
                            directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                            creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                        )
                    },
                    createDirectories = { error("createDirectories should not run when directory sync is required") },
                    createTempFile = { _, _, _ -> error("createTempFile should not run when directory sync is required") },
                    move = { _, _, _, _ -> error("move should not run when directory sync is required") },
                    syncDirectory = { error("syncDirectory should not run when directory sync is required") },
                    delete = { _, _, _ -> error("delete should not run when directory sync is required") },
                ) { _, _ -> }
            }

        assertEquals(FilesystemErrorCode.UNSUPPORTED, error.code)
        assertEquals(FilesystemOperation.SYNC_DIRECTORY, error.operationKind)
    }

    @Test
    fun atomicReplaceCanRequireFullyDurableReplaceBeforeAnySideEffects() {
        val error =
            assertFailsWith<FilesystemException> {
                atomicReplaceImpl(
                    target = Path("/target/region/r.0.2.mca"),
                    options =
                        ReplaceOptions(
                            syncFile = true,
                            syncDirectory = true,
                            minimumReplaceDurability = ReplaceDurability.FULLY_DURABLE,
                        ),
                    capabilities = {
                        FilesystemCapabilities(
                            dataOnlySync = CapabilityGuarantee.GUARANTEED,
                            fullSync = CapabilityGuarantee.GUARANTEED,
                            directorySync = CapabilityGuarantee.BEST_EFFORT,
                            atomicReplace = CapabilityGuarantee.BEST_EFFORT,
                            noReplaceMove = CapabilityGuarantee.GUARANTEED,
                            atomicAppend = CapabilityGuarantee.BEST_EFFORT,
                            noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                            replaceDurability = ReplaceDurability.NO_DIRECTORY_DURABILITY,
                            preallocation = CapabilityGuarantee.UNAVAILABLE,
                            holePunching = CapabilityGuarantee.UNAVAILABLE,
                            rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                            memoryMap = CapabilityGuarantee.UNAVAILABLE,
                            directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                            creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                        )
                    },
                    createDirectories = { error("createDirectories should not run when full durability is required") },
                    createTempFile = { _, _, _ -> error("createTempFile should not run when full durability is required") },
                    move = { _, _, _, _ -> error("move should not run when full durability is required") },
                    syncDirectory = { error("syncDirectory should not run when full durability is required") },
                    delete = { _, _, _ -> error("delete should not run when full durability is required") },
                ) { _, _ -> }
            }

        assertEquals(FilesystemErrorCode.UNSUPPORTED, error.code)
        assertEquals(FilesystemOperation.ATOMIC_REPLACE, error.operationKind)
    }

    @Test
    fun replaceOptionsRejectInconsistentDurabilityRequirements() {
        val directorySyncError =
            assertFailsWith<IllegalArgumentException> {
                ReplaceOptions(
                    syncDirectory = false,
                    requireDirectorySyncAvailability = true,
                )
            }
        assertTrue(directorySyncError.message.orEmpty().contains("requireDirectorySyncAvailability"))

        val fullDurabilityDirectoryError =
            assertFailsWith<IllegalArgumentException> {
                ReplaceOptions(
                    syncFile = true,
                    syncDirectory = false,
                    minimumReplaceDurability = ReplaceDurability.FULLY_DURABLE,
                )
            }
        assertTrue(fullDurabilityDirectoryError.message.orEmpty().contains("FULLY_DURABLE"))

        val fullDurabilityFileError =
            assertFailsWith<IllegalArgumentException> {
                ReplaceOptions(
                    syncFile = false,
                    syncDirectory = true,
                    minimumReplaceDurability = ReplaceDurability.FULLY_DURABLE,
                )
            }
        assertTrue(fullDurabilityFileError.message.orEmpty().contains("syncFile"))
    }

    @Test
    fun atomicReplacePreservesExistingPermissionsBeforeSyncAndMove() {
        val calls = mutableListOf<String>()
        val target = Path("/target/region/r.0.5.mca")
        val temp = Path("/target/region/.r.0.5.mca.tmp")

        atomicReplaceImpl(
            target = target,
            options = ReplaceOptions(syncFile = true, syncDirectory = false, createParentDirectories = false),
            capabilities = {
                FilesystemCapabilities(
                    dataOnlySync = CapabilityGuarantee.GUARANTEED,
                    fullSync = CapabilityGuarantee.GUARANTEED,
                    directorySync = CapabilityGuarantee.GUARANTEED,
                    atomicReplace = CapabilityGuarantee.GUARANTEED,
                    noReplaceMove = CapabilityGuarantee.GUARANTEED,
                    atomicAppend = CapabilityGuarantee.GUARANTEED,
                    noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                    replaceDurability = ReplaceDurability.FULLY_DURABLE,
                    preallocation = CapabilityGuarantee.UNAVAILABLE,
                    holePunching = CapabilityGuarantee.UNAVAILABLE,
                    rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                    memoryMap = CapabilityGuarantee.UNAVAILABLE,
                    directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                    creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                )
            },
            stat = { path, _ ->
                when (path) {
                    Path("/target/region") -> FileMetadata(path, EntryType.DIRECTORY)
                    target -> FileMetadata(path, EntryType.FILE)
                    else ->
                        throw FilesystemException(
                            "Path does not exist: $path",
                            path = path,
                            code = FilesystemErrorCode.NOT_FOUND,
                            operation = FilesystemOperation.STAT.tag(),
                        )
                }
            },
            createDirectories = { calls += "mkdir:${it}" },
            createTempFile = { _, _, _ ->
                calls += "temp"
                TestAtomicReplaceTempFile(
                    path = temp,
                    delegate =
                        object : FileHandle {
                            override val path: Path = temp

                            override fun readAt(offset: Long, destination: ByteArray, destinationOffset: Int, byteCount: Int): Int = 0

                            override fun writeAt(offset: Long, source: ByteArray, sourceOffset: Int, byteCount: Int): Int {
                                calls += "write"
                                return byteCount
                            }

                            override fun size(): Long = 0L

                            override fun truncate(size: Long) = Unit

                            override fun sync(mode: SyncMode) {
                                calls += "sync:$mode"
                            }

                            override fun preallocate(size: Long): PreallocationResult = PreallocationResult.UNSUPPORTED

                            override fun punchHole(offset: Long, length: Long): HolePunchResult = HolePunchResult.UNSUPPORTED

                            override fun tryLock(kind: LockKind, offset: Long, length: Long): FileRangeLock? = null

                            override fun lock(kind: LockKind, offset: Long, length: Long): FileRangeLock = error("not needed for test")

                            override fun mapReadOnly(offset: Long, length: Long): ReadableMemoryMappedRegion = error("not needed for test")

                            override fun mapReadWrite(offset: Long, length: Long): MemoryMappedRegion = error("not needed for test")

                            override fun mapPrivate(offset: Long, length: Long): MemoryMappedRegion = error("not needed for test")

                            override fun close() = Unit
                        },
                )
            },
            copyFileMetadata = {
                    existingTarget,
                    replacementTemp,
                    followSourceSymlinks,
                    followTargetSymlinks,
                    sourceMetadataSnapshot,
                    preservation,
                ->
                val aspectNames = preservation.aspects.map { it.name }.sorted().joinToString(",")
                calls +=
                    "preserve:$existingTarget->$replacementTemp:$followSourceSymlinks:$followTargetSymlinks:" +
                        "${sourceMetadataSnapshot?.path == target}:$aspectNames"
                preservation
            },
            move = { source, destination, _, _ ->
                calls += "move:$source->$destination"
            },
            syncDirectory = { path -> calls += "dirsync:$path" },
            delete = { path, _, _ -> calls += "delete:$path" },
        ) { handle ->
            handle.writeFullyAt(0L, "payload".encodeToByteArray())
        }

        assertEquals(
            listOf(
                "temp",
                "write",
                "preserve:/target/region/r.0.5.mca->/target/region/.r.0.5.mca.tmp:false:true:true:DOS_ATTRIBUTES,POSIX_MODE",
                "sync:FULL",
                "move:/target/region/.r.0.5.mca.tmp->/target/region/r.0.5.mca",
            ),
            calls,
        )
    }

    @Test
    fun atomicReplacePreservesExistingPosixPermissionsWhenSupported() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-replace-permissions-")
        try {
            val target = tempDir.resolve("run.sh")
            if (Files.getFileAttributeView(target.parent, PosixFileAttributeView::class.java) == null) {
                return
            }
            val targetPath = Path(target.toString())
            val originalPermissions =
                setOf(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE,
                    PosixFilePermission.GROUP_READ,
                    PosixFilePermission.GROUP_EXECUTE,
                )

            Files.writeString(target, "#!/bin/sh\necho old\n")
            Files.setPosixFilePermissions(target, originalPermissions)

            Filesystem.atomicReplace(targetPath) { handle ->
                val bytes = "#!/bin/sh\necho new\n".encodeToByteArray()
                handle.writeFullyAt(0L, bytes)
                handle.truncate(bytes.size.toLong())
            }

            assertEquals("#!/bin/sh\necho new\n", Files.readString(target))
            assertEquals(originalPermissions, Files.getPosixFilePermissions(target))
            assertEquals("rwxr-x---", PosixFilePermissions.toString(Files.getPosixFilePermissions(target)))
        } catch (_: UnsupportedOperationException) {
            return
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun atomicReplaceCanPreserveExistingTimestamps() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-replace-timestamps-")
        try {
            val target = tempDir.resolve("region.bin")
            val targetPath = Path(target.toString())
            val preservedTime = FileTime.fromMillis(1_700_000_123_000L)

            Files.writeString(target, "old")
            Files.getFileAttributeView(target, java.nio.file.attribute.BasicFileAttributeView::class.java)
                ?.setTimes(preservedTime, preservedTime, preservedTime)

            Filesystem.atomicReplace(
                target = targetPath,
                options =
                    ReplaceOptions(
                        metadataPreservation =
                            MetadataPreservationProfile.PERMISSIONS +
                                TIMESTAMPS_WITH_CREATION,
                    ),
            ) { handle ->
                val bytes = "new".encodeToByteArray()
                handle.writeFullyAt(0L, bytes)
                handle.truncate(bytes.size.toLong())
            }

            assertEquals("new", Files.readString(target))
            assertEquals(preservedTime.toMillis(), Files.getLastModifiedTime(target).toMillis())
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun atomicReplaceCanPreserveExistingTimestampsWithoutPermissionCopy() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-replace-timestamps-only-")
        try {
            val target = tempDir.resolve("region.bin")
            val targetPath = Path(target.toString())
            val preservedTime = FileTime.fromMillis(1_700_000_222_000L)

            Files.writeString(target, "old")
            Files.getFileAttributeView(target, java.nio.file.attribute.BasicFileAttributeView::class.java)
                ?.setTimes(preservedTime, preservedTime, preservedTime)

            Filesystem.atomicReplace(
                target = targetPath,
                options =
                    ReplaceOptions(
                        metadataPreservation = MetadataPreservationProfile.TIMESTAMPS,
                    ),
            ) { handle ->
                val bytes = "new".encodeToByteArray()
                handle.writeFullyAt(0L, bytes)
                handle.truncate(bytes.size.toLong())
            }

            assertEquals("new", Files.readString(target))
            assertEquals(preservedTime.toMillis(), Files.getLastModifiedTime(target).toMillis())
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun atomicReplaceRejectsPathEscapingTempNameOptionsBeforeCreatingTempFile() {
        val error =
            assertFailsWith<IllegalArgumentException> {
                atomicReplaceImpl(
                    target = Path("/target/region/r.0.4.mca"),
                    options = ReplaceOptions(tempPrefix = "../evil-", tempSuffix = ".tmp"),
                    capabilities = {
                        FilesystemCapabilities(
                            dataOnlySync = CapabilityGuarantee.GUARANTEED,
                            fullSync = CapabilityGuarantee.GUARANTEED,
                            directorySync = CapabilityGuarantee.GUARANTEED,
                            atomicReplace = CapabilityGuarantee.GUARANTEED,
                            noReplaceMove = CapabilityGuarantee.GUARANTEED,
                            atomicAppend = CapabilityGuarantee.GUARANTEED,
                            noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                            replaceDurability = ReplaceDurability.FULLY_DURABLE,
                            preallocation = CapabilityGuarantee.UNAVAILABLE,
                            holePunching = CapabilityGuarantee.UNAVAILABLE,
                            rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                            memoryMap = CapabilityGuarantee.UNAVAILABLE,
                            directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                            creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                        )
                    },
                    createDirectories = {},
                    createTempFile = { _, _, _ -> error("createTempFile should not run for invalid temp fragments") },
                    move = { _, _, _, _ -> error("move should not run for invalid temp fragments") },
                    syncDirectory = { error("syncDirectory should not run for invalid temp fragments") },
                    delete = { _, _, _ -> error("delete should not run for invalid temp fragments") },
                ) { _, _ -> }
            }

        assertTrue(error.message.orEmpty().contains("tempPrefix"))
    }

    @Test
    fun atomicReplaceRejectsInvalidTempFragmentsBeforeInspectingOrCreatingParents() {
        val statCalls = mutableListOf<String>()
        var createDirectoriesCalled = false

        val error =
            assertFailsWith<IllegalArgumentException> {
                atomicReplaceImpl(
                    target = Path("/target/region/r.0.4.mca"),
                    options = ReplaceOptions(tempPrefix = "../evil-", tempSuffix = ".tmp"),
                    capabilities = {
                        FilesystemCapabilities(
                            dataOnlySync = CapabilityGuarantee.GUARANTEED,
                            fullSync = CapabilityGuarantee.GUARANTEED,
                            directorySync = CapabilityGuarantee.GUARANTEED,
                            atomicReplace = CapabilityGuarantee.GUARANTEED,
                            noReplaceMove = CapabilityGuarantee.GUARANTEED,
                            atomicAppend = CapabilityGuarantee.GUARANTEED,
                            noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                            replaceDurability = ReplaceDurability.FULLY_DURABLE,
                            preallocation = CapabilityGuarantee.UNAVAILABLE,
                            holePunching = CapabilityGuarantee.UNAVAILABLE,
                            rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                            memoryMap = CapabilityGuarantee.UNAVAILABLE,
                            directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                            creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                        )
                    },
                    stat = { path, followSymlinks ->
                        statCalls += "$path:$followSymlinks"
                        throw FilesystemException(
                            "Path does not exist: $path",
                            path = path,
                            code = FilesystemErrorCode.NOT_FOUND,
                            operation = FilesystemOperation.STAT.tag(),
                        )
                    },
                    createDirectories = { createDirectoriesCalled = true },
                    createTempFile = { _, _, _ -> error("createTempFile should not run for invalid temp fragments") },
                    move = { _, _, _, _ -> error("move should not run for invalid temp fragments") },
                    syncDirectory = { error("syncDirectory should not run for invalid temp fragments") },
                    delete = { _, _, _ -> error("delete should not run for invalid temp fragments") },
                ) { _, _ -> }
            }

        assertTrue(error.message.orEmpty().contains("tempPrefix"))
        assertTrue(statCalls.isEmpty())
        assertFalse(createDirectoriesCalled)
    }

    @Test
    fun atomicReplaceRejectsSymlinkPolicyBeforeFollowedParentInspectionOrCreation() {
        val statCalls = mutableListOf<String>()
        var createDirectoriesCalled = false

        val error =
            assertFailsWith<FilesystemException> {
                atomicReplaceImpl(
                    target = Path("/target/link/r.0.4.mca"),
                    options =
                        ReplaceOptions(
                            targetPathPolicy = ReplaceTargetPathPolicy.REJECT_ANY_IN_PATH,
                            createParentDirectories = true,
                        ),
                    capabilities = {
                        FilesystemCapabilities(
                            dataOnlySync = CapabilityGuarantee.GUARANTEED,
                            fullSync = CapabilityGuarantee.GUARANTEED,
                            directorySync = CapabilityGuarantee.GUARANTEED,
                            atomicReplace = CapabilityGuarantee.GUARANTEED,
                            noReplaceMove = CapabilityGuarantee.GUARANTEED,
                            atomicAppend = CapabilityGuarantee.GUARANTEED,
                            noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                            replaceDurability = ReplaceDurability.FULLY_DURABLE,
                            preallocation = CapabilityGuarantee.UNAVAILABLE,
                            holePunching = CapabilityGuarantee.UNAVAILABLE,
                            rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                            memoryMap = CapabilityGuarantee.UNAVAILABLE,
                            directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                            creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                        )
                    },
                    stat = { path, followSymlinks ->
                        statCalls += "$path:$followSymlinks"
                        when (path.toString()) {
                            "/" -> FileMetadata(path, EntryType.DIRECTORY)
                            "/target" -> FileMetadata(path, EntryType.DIRECTORY)
                            "/target/link" ->
                                FileMetadata(
                                    path = path,
                                    type = EntryType.SYMLINK,
                                )
                            else ->
                                throw FilesystemException(
                                    "Path does not exist: $path",
                                    path = path,
                                    code = FilesystemErrorCode.NOT_FOUND,
                                    operation = FilesystemOperation.STAT.tag(),
                                )
                        }
                    },
                    createDirectories = { createDirectoriesCalled = true },
                    createTempFile = { _, _, _ -> error("createTempFile should not run after symlink rejection") },
                    move = { _, _, _, _ -> error("move should not run after symlink rejection") },
                    syncDirectory = { error("syncDirectory should not run after symlink rejection") },
                    delete = { _, _, _ -> error("delete should not run after symlink rejection") },
                ) { _, _ -> }
            }

        assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code)
        assertTrue(statCalls.all { it.endsWith(":false") })
        assertFalse(createDirectoriesCalled)
    }

    @Test
    fun replaceOptionsDefaultToReplacingThePathEntry() {
        assertEquals(
            ReplaceTargetPathPolicy.REPLACE_PATH_ENTRY,
            ReplaceOptions().targetPathPolicy,
        )
        assertEquals(
            ReplaceTargetPathPolicy.REJECT_ANY_IN_PATH,
            ReplaceOptions(targetPathPolicy = ReplaceTargetPathPolicy.REJECT_ANY_IN_PATH).targetPathPolicy,
        )
    }

    @Test
    fun replaceOptionsExposeRejectAnyInPathFlagFromTargetPathPolicy() {
        assertFalse(ReplaceOptions().rejectSymlinksInTargetPath)
        assertTrue(ReplaceOptions(targetPathPolicy = ReplaceTargetPathPolicy.REJECT_ANY_IN_PATH).rejectSymlinksInTargetPath)
    }

    @Test
    fun atomicReplaceVerifiesTempIdentityBeforeMove() {
        val calls = mutableListOf<String>()

        atomicReplaceImpl(
            target = Path("/target/region/r.0.6.mca"),
            options = ReplaceOptions(syncFile = true, syncDirectory = false),
            capabilities = {
                FilesystemCapabilities(
                    dataOnlySync = CapabilityGuarantee.GUARANTEED,
                    fullSync = CapabilityGuarantee.GUARANTEED,
                    directorySync = CapabilityGuarantee.GUARANTEED,
                    atomicReplace = CapabilityGuarantee.GUARANTEED,
                    noReplaceMove = CapabilityGuarantee.GUARANTEED,
                    atomicAppend = CapabilityGuarantee.GUARANTEED,
                    noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                    replaceDurability = ReplaceDurability.FULLY_DURABLE,
                    preallocation = CapabilityGuarantee.UNAVAILABLE,
                    holePunching = CapabilityGuarantee.UNAVAILABLE,
                    rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                    memoryMap = CapabilityGuarantee.UNAVAILABLE,
                    directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                    creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                )
            },
            createDirectories = {},
            createTempFile = { _, _, _ ->
                TestAtomicReplaceTempFile(
                    path = Path("/tmp/replace-verify.tmp"),
                    onVerify = { calls += "verify" },
                    delegate =
                        object : FileHandle {
                            override val path: Path = Path("/tmp/replace-verify.tmp")
                            override fun readAt(offset: Long, destination: ByteArray, destinationOffset: Int, byteCount: Int): Int = 0
                            override fun writeAt(offset: Long, source: ByteArray, sourceOffset: Int, byteCount: Int): Int = byteCount
                            override fun size(): Long = 0L
                            override fun truncate(size: Long) = Unit
                            override fun sync(mode: SyncMode) {
                                calls += "sync:$mode"
                            }
                            override fun preallocate(size: Long): PreallocationResult = PreallocationResult.UNSUPPORTED
                            override fun punchHole(offset: Long, length: Long): HolePunchResult = HolePunchResult.UNSUPPORTED
                            override fun tryLock(kind: LockKind, offset: Long, length: Long): FileRangeLock? = null
                            override fun lock(kind: LockKind, offset: Long, length: Long): FileRangeLock = error("not needed")
                            override fun mapReadOnly(offset: Long, length: Long): ReadableMemoryMappedRegion = error("not needed")
                            override fun mapReadWrite(offset: Long, length: Long): MemoryMappedRegion = error("not needed")
                            override fun mapPrivate(offset: Long, length: Long): MemoryMappedRegion = error("not needed")
                            override fun close() {
                                calls += "close"
                            }
                        },
                )
            },
            move = { _, _, _, _ -> calls += "move" },
            syncDirectory = { error("syncDirectory should not run when disabled") },
            delete = { _, _, _ -> calls += "delete" },
        ) { _, _ -> }

        assertEquals(listOf("verify", "sync:FULL", "verify", "move", "close"), calls)
    }

    @Test
    fun atomicReplaceSkipsCleanupDeleteWhenTempIdentityVerificationFailsAfterFailure() {
        val calls = mutableListOf<String>()

        val error =
            assertFailsWith<IllegalStateException> {
                atomicReplaceImpl(
                    target = Path("/target/region/r.0.8.mca"),
                    options = ReplaceOptions(syncFile = false, syncDirectory = false),
                    capabilities = {
                        FilesystemCapabilities(
                            dataOnlySync = CapabilityGuarantee.GUARANTEED,
                            fullSync = CapabilityGuarantee.GUARANTEED,
                            directorySync = CapabilityGuarantee.GUARANTEED,
                            atomicReplace = CapabilityGuarantee.GUARANTEED,
                            noReplaceMove = CapabilityGuarantee.GUARANTEED,
                            atomicAppend = CapabilityGuarantee.GUARANTEED,
                            noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                            replaceDurability = ReplaceDurability.FULLY_DURABLE,
                            preallocation = CapabilityGuarantee.UNAVAILABLE,
                            holePunching = CapabilityGuarantee.UNAVAILABLE,
                            rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                            memoryMap = CapabilityGuarantee.UNAVAILABLE,
                            directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                            creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                        )
                    },
                    createDirectories = {},
                    createTempFile = { _, _, _ ->
                        TestAtomicReplaceTempFile(
                            path = Path("/tmp/replace-cleanup-verify.tmp"),
                            onVerify = {
                                calls += "verify-cleanup"
                                throw IllegalStateException("cleanup-verify-failure")
                            },
                            delegate =
                                object : FileHandle {
                                    override val path: Path = Path("/tmp/replace-cleanup-verify.tmp")

                                    override fun readAt(
                                        offset: Long,
                                        destination: ByteArray,
                                        destinationOffset: Int,
                                        byteCount: Int,
                                    ): Int = 0

                                    override fun writeAt(
                                        offset: Long,
                                        source: ByteArray,
                                        sourceOffset: Int,
                                        byteCount: Int,
                                    ): Int = byteCount

                                    override fun size(): Long = 0L

                                    override fun truncate(size: Long) = Unit

                                    override fun sync(mode: SyncMode) = Unit

                                    override fun preallocate(size: Long): PreallocationResult = PreallocationResult.UNSUPPORTED

                                    override fun punchHole(offset: Long, length: Long): HolePunchResult = HolePunchResult.UNSUPPORTED

                                    override fun tryLock(kind: LockKind, offset: Long, length: Long): FileRangeLock? = null

                                    override fun lock(kind: LockKind, offset: Long, length: Long): FileRangeLock =
                                        error("not needed")

                                    override fun mapReadOnly(offset: Long, length: Long): ReadableMemoryMappedRegion =
                                        error("not needed")

                                    override fun mapReadWrite(offset: Long, length: Long): MemoryMappedRegion =
                                        error("not needed")

                                    override fun mapPrivate(offset: Long, length: Long): MemoryMappedRegion =
                                        error("not needed")

                                    override fun close() {
                                        calls += "close"
                                    }
                                },
                        )
                    },
                    move = { _, _, _, _ -> calls += "move" },
                    syncDirectory = { error("syncDirectory should not run when disabled") },
                    delete = { _, _, _ -> calls += "delete" },
                ) { _, _ ->
                    throw IllegalStateException("writer-failure")
                }
            }

        assertEquals("writer-failure", error.message)
        assertEquals(listOf("close", "verify-cleanup"), calls)
        assertEquals(listOf("cleanup-verify-failure"), error.suppressedExceptions.map { it.message })
    }

    @Test
    fun atomicReplaceDoesNotMoveWhenTempIdentityVerificationFails() {
        val calls = mutableListOf<String>()

        val error =
            assertFailsWith<IllegalStateException> {
                atomicReplaceImpl(
                    target = Path("/target/region/r.0.7.mca"),
                    options = ReplaceOptions(syncFile = false, syncDirectory = false),
                    capabilities = {
                        FilesystemCapabilities(
                            dataOnlySync = CapabilityGuarantee.GUARANTEED,
                            fullSync = CapabilityGuarantee.GUARANTEED,
                            directorySync = CapabilityGuarantee.GUARANTEED,
                            atomicReplace = CapabilityGuarantee.GUARANTEED,
                            noReplaceMove = CapabilityGuarantee.GUARANTEED,
                            atomicAppend = CapabilityGuarantee.GUARANTEED,
                            noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                            replaceDurability = ReplaceDurability.FULLY_DURABLE,
                            preallocation = CapabilityGuarantee.UNAVAILABLE,
                            holePunching = CapabilityGuarantee.UNAVAILABLE,
                            rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                            memoryMap = CapabilityGuarantee.UNAVAILABLE,
                            directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                            creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                        )
                    },
                    createDirectories = {},
                    createTempFile = { _, _, _ ->
                        TestAtomicReplaceTempFile(
                            path = Path("/tmp/replace-verify-fail.tmp"),
                            onVerify = { throw IllegalStateException("verify-failure") },
                            delegate = TestFailureFileHandle(),
                        )
                    },
                    move = { _, _, _, _ -> calls += "move" },
                    syncDirectory = { error("syncDirectory should not run when disabled") },
                    delete = { _, _, _ -> calls += "delete" },
                ) { _, _ -> }
            }

        assertEquals("verify-failure", error.message)
        assertTrue(calls.isEmpty())
        assertEquals(listOf("verify-failure"), error.suppressedExceptions.map { it.message })
    }

    @Test
    fun atomicReplaceFailureMatrixCoversEachPrimaryPhase() {
        val target = Path("/target/region/r.0.9.mca")
        val temp = Path("/target/region/.r.0.9.mca.tmp")
        val phases =
            listOf(
                "WRITER",
                "METADATA",
                "FILE_SYNC",
                "VERIFY_BEFORE_MOVE",
                "MOVE",
                "DIRECTORY_SYNC",
                "CLOSE_AFTER_MOVE",
            )

        phases.forEach { phase ->
            val calls = mutableListOf<String>()
            var verifyCalls = 0

            val error =
                assertFailsWith<IllegalStateException>("phase=$phase") {
                    atomicReplaceImpl(
                        target = target,
                        options =
                            ReplaceOptions(
                                syncFile = phase == "FILE_SYNC",
                                syncDirectory = phase == "DIRECTORY_SYNC",
                                createParentDirectories = false,
                                metadataPreservation =
                                    if (phase == "METADATA") {
                                        MetadataPreservationProfile.PERMISSIONS
                                    } else {
                                        MetadataPreservationProfile.NONE
                                    },
                            ),
                        capabilities = {
                            FilesystemCapabilities(
                                dataOnlySync = CapabilityGuarantee.GUARANTEED,
                                fullSync = CapabilityGuarantee.GUARANTEED,
                                directorySync = CapabilityGuarantee.GUARANTEED,
                                atomicReplace = CapabilityGuarantee.GUARANTEED,
                                noReplaceMove = CapabilityGuarantee.GUARANTEED,
                                atomicAppend = CapabilityGuarantee.GUARANTEED,
                                noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
                                replaceDurability = ReplaceDurability.FULLY_DURABLE,
                                preallocation = CapabilityGuarantee.UNAVAILABLE,
                                holePunching = CapabilityGuarantee.UNAVAILABLE,
                                rangeLocks = CapabilityGuarantee.UNAVAILABLE,
                                memoryMap = CapabilityGuarantee.UNAVAILABLE,
                                directMappedViews = CapabilityGuarantee.UNAVAILABLE,
                                creationTimestamp = CapabilityGuarantee.UNAVAILABLE,
                            )
                        },
                        stat = { path, _ ->
                            when (path) {
                                Path("/target/region") -> FileMetadata(path, EntryType.DIRECTORY)
                                target ->
                                    if (phase == "METADATA") {
                                        FileMetadata(path, EntryType.FILE)
                                    } else {
                                        throw FilesystemException(
                                            "Path does not exist: $path",
                                            path = path,
                                            code = FilesystemErrorCode.NOT_FOUND,
                                            operation = FilesystemOperation.STAT.tag(),
                                        )
                                    }
                                else ->
                                    throw FilesystemException(
                                        "Path does not exist: $path",
                                        path = path,
                                        code = FilesystemErrorCode.NOT_FOUND,
                                        operation = FilesystemOperation.STAT.tag(),
                                    )
                            }
                        },
                        createDirectories = { error("createDirectories should not run for phase $phase") },
                        createTempFile = { _, _, _ ->
                            TestAtomicReplaceTempFile(
                                path = temp,
                                onVerify = {
                                    verifyCalls += 1
                                    calls += "verify:$verifyCalls"
                                    if (phase == "VERIFY_BEFORE_MOVE" && verifyCalls == 2) {
                                        throw IllegalStateException("verify-before-move-failure")
                                    }
                                },
                                delegate =
                                    object : FileHandle {
                                        override val path: Path = temp

                                        override fun readAt(
                                            offset: Long,
                                            destination: ByteArray,
                                            destinationOffset: Int,
                                            byteCount: Int,
                                        ): Int = 0

                                        override fun writeAt(
                                            offset: Long,
                                            source: ByteArray,
                                            sourceOffset: Int,
                                            byteCount: Int,
                                        ): Int = byteCount

                                        override fun size(): Long = 0L

                                        override fun truncate(size: Long) = Unit

                                        override fun sync(mode: SyncMode) {
                                            calls += "sync:$mode"
                                            if (phase == "FILE_SYNC") {
                                                throw IllegalStateException("file-sync-failure")
                                            }
                                        }

                                        override fun preallocate(size: Long): PreallocationResult = PreallocationResult.UNSUPPORTED

                                        override fun punchHole(offset: Long, length: Long): HolePunchResult =
                                            HolePunchResult.UNSUPPORTED

                                        override fun tryLock(kind: LockKind, offset: Long, length: Long): FileRangeLock? = null

                                        override fun lock(kind: LockKind, offset: Long, length: Long): FileRangeLock =
                                            error("not needed for test")

                                        override fun mapReadOnly(offset: Long, length: Long): ReadableMemoryMappedRegion =
                                            error("not needed for test")

                                        override fun mapReadWrite(offset: Long, length: Long): MemoryMappedRegion =
                                            error("not needed for test")

                                        override fun mapPrivate(offset: Long, length: Long): MemoryMappedRegion =
                                            error("not needed for test")

                                        override fun close() {
                                            calls += "close"
                                            if (phase == "CLOSE_AFTER_MOVE") {
                                                throw IllegalStateException("close-after-move-failure")
                                            }
                                        }
                                    },
                            )
                        },
                        copyFileMetadataToOpenHandle = { _, _, _, _, _, _, _ ->
                            calls += "metadata"
                            if (phase == "METADATA") {
                                throw IllegalStateException("metadata-failure")
                            }
                            MetadataPreservationProfile.PERMISSIONS
                        },
                        move = { _, _, _, _ ->
                            calls += "move"
                            if (phase == "MOVE") {
                                throw IllegalStateException("move-failure")
                            }
                        },
                        syncDirectory = { path ->
                            calls += "dirsync:$path"
                            if (phase == "DIRECTORY_SYNC") {
                                throw IllegalStateException("directory-sync-failure")
                            }
                        },
                        delete = { path, _, _ ->
                            calls += "delete:$path"
                        },
                    ) { _, _ ->
                        calls += "writer"
                        if (phase == "WRITER") {
                            throw IllegalStateException("writer-failure")
                        }
                    }
                }

            val expectedMessage =
                when (phase) {
                    "WRITER" -> "writer-failure"
                    "METADATA" -> "metadata-failure"
                    "FILE_SYNC" -> "file-sync-failure"
                    "VERIFY_BEFORE_MOVE" -> "verify-before-move-failure"
                    "MOVE" -> "move-failure"
                    "DIRECTORY_SYNC" -> "directory-sync-failure"
                    "CLOSE_AFTER_MOVE" -> "close-after-move-failure"
                    else -> error("Unexpected phase $phase")
                }
            assertEquals(expectedMessage, error.message, "phase=$phase")

            val expectedCalls =
                when (phase) {
                    "WRITER" ->
                        listOf(
                            "writer",
                            "close",
                            "verify:1",
                            "delete:$temp",
                        )
                    "METADATA" ->
                        listOf(
                            "writer",
                            "verify:1",
                            "metadata",
                            "close",
                            "verify:2",
                            "delete:$temp",
                        )
                    "FILE_SYNC" ->
                        listOf(
                            "writer",
                            "verify:1",
                            "sync:FULL",
                            "close",
                            "verify:2",
                            "delete:$temp",
                        )
                    "VERIFY_BEFORE_MOVE" ->
                        listOf(
                            "writer",
                            "verify:1",
                            "verify:2",
                            "close",
                            "verify:3",
                            "delete:$temp",
                        )
                    "MOVE" ->
                        listOf(
                            "writer",
                            "verify:1",
                            "verify:2",
                            "move",
                            "close",
                            "verify:3",
                            "delete:$temp",
                        )
                    "DIRECTORY_SYNC" ->
                        listOf(
                            "writer",
                            "verify:1",
                            "verify:2",
                            "move",
                            "dirsync:/target/region",
                            "close",
                        )
                    "CLOSE_AFTER_MOVE" ->
                        listOf(
                            "writer",
                            "verify:1",
                            "verify:2",
                            "move",
                            "close",
                        )
                    else -> error("Unexpected phase $phase")
                }
            assertEquals(expectedCalls, calls, "phase=$phase")
        }
    }

    @Test
    fun atomicReplaceKeepsDoubleSlashPosixTargetsBesideTheirParent() {
        val target = "//tmp/region/r.0.0.mca"

        assertEquals("//tmp/region", defaultReplaceParentPathString(target))
        assertEquals(".r.0.0.mca.", defaultReplaceTempPrefixPathString(target, explicitPrefix = null))
    }

    @Test
    fun typedViewAccessorsValidateBoundsBeforeTouchingBytes() {
        val region = ChunkedTestMappedRegion(chunkSize = 4, initialBytes = byteArrayOf(1, 2, 3, 4))
        val before = region.snapshot()

        assertFailsWith<IllegalArgumentException> {
            region.putU32Le(2L, 0x01020304u)
        }
        assertContentEquals(before, region.snapshot())

        val countingView = ObservingBinaryView(length = 4L)
        assertFailsWith<IllegalArgumentException> {
            countingView.getU32Be(2L)
        }
        assertEquals(0, countingView.getByteCalls)
    }

private class ChunkedTestFileHandle(
    private val chunkSize: Int,
    initialBytes: ByteArray,
) : FileHandle {
    override val path: Path = Path("/test/chunked-file.bin")
    private var bytes = initialBytes.copyOf()
    var readCalls: Int = 0
        private set
    var writeCalls: Int = 0
        private set

    override fun readAt(
        offset: Long,
        destination: ByteArray,
        destinationOffset: Int,
        byteCount: Int,
    ): Int {
        readCalls += 1
        if (offset >= bytes.size) {
            return 0
        }
        val toRead = minOf(chunkSize, byteCount, bytes.size - offset.toInt())
        bytes.copyInto(destination, destinationOffset, offset.toInt(), offset.toInt() + toRead)
        return toRead
    }

    override fun writeAt(
        offset: Long,
        source: ByteArray,
        sourceOffset: Int,
        byteCount: Int,
    ): Int {
        writeCalls += 1
        val toWrite = minOf(chunkSize, byteCount)
        val endExclusive = offset.toInt() + toWrite
        if (endExclusive > bytes.size) {
            bytes = bytes.copyOf(endExclusive)
        }
        source.copyInto(bytes, offset.toInt(), sourceOffset, sourceOffset + toWrite)
        return toWrite
    }

    override fun size(): Long = bytes.size.toLong()

    override fun truncate(size: Long) {
        bytes = bytes.copyOf(size.toInt())
    }

    override fun sync(mode: SyncMode) = Unit

    override fun preallocate(size: Long): PreallocationResult = PreallocationResult.UNSUPPORTED

    override fun punchHole(offset: Long, length: Long): HolePunchResult = HolePunchResult.UNSUPPORTED

    override fun tryLock(kind: LockKind, offset: Long, length: Long): FileRangeLock? = null

    override fun lock(kind: LockKind, offset: Long, length: Long): FileRangeLock =
        error("not needed for test")

    override fun mapReadOnly(offset: Long, length: Long): ReadableMemoryMappedRegion = error("not needed for test")

    override fun mapReadWrite(offset: Long, length: Long): MemoryMappedRegion = error("not needed for test")

    override fun mapPrivate(offset: Long, length: Long): MemoryMappedRegion = error("not needed for test")

    override fun close() = Unit

    fun snapshot(): ByteArray = bytes.copyOf()
}

private class ChunkedTestMappedRegion(
    private val chunkSize: Int,
    initialBytes: ByteArray,
) : MemoryMappedRegion {
    override val path: Path = Path("/test/chunked-region.bin")
    override val mode: MemoryMapMode = MemoryMapMode.READ_WRITE
    override val offset: Long = 0L
    override val length: Long
        get() = bytes.size.toLong()

    private var bytes = initialBytes.copyOf()
    var readCalls: Int = 0
        private set
    var writeCalls: Int = 0
        private set

    override fun readAt(
        offset: Long,
        destination: ByteArray,
        destinationOffset: Int,
        byteCount: Int,
    ): Int {
        readCalls += 1
        if (offset >= bytes.size) {
            return 0
        }
        val toRead = minOf(chunkSize, byteCount, bytes.size - offset.toInt())
        bytes.copyInto(destination, destinationOffset, offset.toInt(), offset.toInt() + toRead)
        return toRead
    }

    override fun writeAt(
        offset: Long,
        source: ByteArray,
        sourceOffset: Int,
        byteCount: Int,
    ): Int {
        writeCalls += 1
        val toWrite = minOf(chunkSize, byteCount)
        val endExclusive = offset.toInt() + toWrite
        if (endExclusive > bytes.size) {
            bytes = bytes.copyOf(endExclusive)
        }
        source.copyInto(bytes, offset.toInt(), sourceOffset, sourceOffset + toWrite)
        return toWrite
    }

    override fun window(offset: Long, length: Long): MemoryMappedWindow =
        error("not needed for test")

    override fun sync() = Unit

    override fun close() = Unit

    fun snapshot(): ByteArray = bytes.copyOf()
}

private class ObservingBinaryView(
    override val path: Path = Path("/test/observing-view.bin"),
    override val length: Long,
) : BinaryWritableView {
    var getByteCalls: Int = 0
        private set

    override fun getByte(offset: Long): Byte {
        getByteCalls += 1
        return 0
    }

    override fun setByte(offset: Long, value: Byte) {
        error("not needed for test")
    }

    override fun readInto(
        destination: ByteArray,
        destinationOffset: Int,
        sourceOffset: Long,
        byteCount: Int,
    ): Int = error("not needed for test")

    override fun writeFrom(
        source: ByteArray,
        sourceOffset: Int,
        destinationOffset: Long,
        byteCount: Int,
    ): Int = error("not needed for test")
}

private class TestFailureFileHandle(
    private val syncFailureMessage: String? = null,
    private val closeFailureMessage: String? = null,
) : FileHandle {
    override val path: Path = Path("/test/failure-file.bin")

    override fun readAt(offset: Long, destination: ByteArray, destinationOffset: Int, byteCount: Int): Int = 0

    override fun writeAt(offset: Long, source: ByteArray, sourceOffset: Int, byteCount: Int): Int = byteCount

    override fun size(): Long = 0L

    override fun truncate(size: Long) = Unit

    override fun sync(mode: SyncMode) {
        syncFailureMessage?.let { throw IllegalStateException(it) }
    }

    override fun preallocate(size: Long): PreallocationResult = PreallocationResult.UNSUPPORTED

    override fun punchHole(offset: Long, length: Long): HolePunchResult = HolePunchResult.UNSUPPORTED

    override fun tryLock(kind: LockKind, offset: Long, length: Long): FileRangeLock? = null

    override fun lock(kind: LockKind, offset: Long, length: Long): FileRangeLock = error("not needed for test")

    override fun mapReadOnly(offset: Long, length: Long): ReadableMemoryMappedRegion = error("not needed for test")

    override fun mapReadWrite(offset: Long, length: Long): MemoryMappedRegion = error("not needed for test")

    override fun mapPrivate(offset: Long, length: Long): MemoryMappedRegion = error("not needed for test")

    override fun close() {
        closeFailureMessage?.let { throw IllegalStateException(it) }
    }
}

private class TestAtomicReplaceTempFile(
    override val path: Path,
    private val delegate: FileHandle = TestFailureFileHandle(),
    private val namespacePath: Path? = path,
    private val onVerify: () -> Unit = {},
    private val onPublish:
        (
            target: Path,
            capability: CapabilityGuarantee,
            fallback: AtomicMoveFallback,
            move: (Path, Path, Boolean, Boolean) -> Unit,
        ) -> AtomicReplaceResult = { target, capability, fallback, move ->
            performAtomicReplaceMove(path, target, capability, fallback, move)
        },
    private val onCleanup: () -> Unit = {},
) : AtomicReplaceTempFile, FileHandle by delegate {
    override val namespacePathOrNull: Path?
        get() = namespacePath

    override fun verifyPathStillMatches() {
        onVerify()
    }

    override fun publishToTarget(
        target: Path,
        capability: CapabilityGuarantee,
        fallback: AtomicMoveFallback,
        move: (Path, Path, Boolean, Boolean) -> Unit,
    ): AtomicReplaceResult = onPublish(target, capability, fallback, move)

    override fun cleanupAfterFailure(delete: (Path, Boolean, Boolean) -> Unit) {
        onCleanup()
        super.cleanupAfterFailure(delete)
    }
}

private class TestFailureRangeLock(
    private val closeFailureMessage: String,
) : FileRangeLock {
    override val path: Path = Path("/test/failure-lock.bin")
    override val kind: LockKind = LockKind.EXCLUSIVE
    override val offset: Long = 0L
    override val length: Long = 0L

    override fun release() {
        throw IllegalStateException(closeFailureMessage)
    }
}

private class TestFailureMappedRegion(
    private val closeFailureMessage: String,
) : MemoryMappedRegion {
    override val path: Path = Path("/test/failure-region.bin")
    override val mode: MemoryMapMode = MemoryMapMode.READ_WRITE
    override val offset: Long = 0L
    override val length: Long = 16L

    override fun readAt(offset: Long, destination: ByteArray, destinationOffset: Int, byteCount: Int): Int = 0

    override fun writeAt(offset: Long, source: ByteArray, sourceOffset: Int, byteCount: Int): Int = byteCount

    override fun window(offset: Long, length: Long): MemoryMappedWindow = error("not needed for test")

    override fun sync() = Unit

    override fun close() {
        throw IllegalStateException(closeFailureMessage)
    }
}

    @Test
    fun exclusiveTryLockReturnsNullWhileAnotherHandleOwnsTheRange() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-lock-")
        try {
            val file = Path(tempDir.resolve("r.4.-1.mca").toString())

            Filesystem.openReadWrite(file, create = true).use { first ->
                Filesystem.openReadWrite(file).use { second ->
                    first.lock(LockKind.EXCLUSIVE).use {
                        assertNull(second.tryLock(LockKind.EXCLUSIVE))
                        assertNull(second.tryLock(LockKind.SHARED))
                    }

                    assertNotNull(second.tryLock(LockKind.EXCLUSIVE)).use { reacquired ->
                        assertEquals(LockKind.EXCLUSIVE, reacquired.kind)
                        assertEquals(0L, reacquired.offset)
                        assertEquals(0L, reacquired.length)
                    }
                }
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun releasingJvmLockAfterHandleCloseIsIgnored() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-lock-close-order-")
        try {
            val file = Path(tempDir.resolve("r.5.6.mca").toString())
            val handle = Filesystem.openReadWrite(file, create = true)
            val lock = handle.lock(LockKind.EXCLUSIVE)

            handle.close()
            lock.release()

            Filesystem.openReadWrite(file).use { reopened ->
                assertNotNull(reopened.tryLock(LockKind.EXCLUSIVE)).use { reacquired ->
                    assertEquals(LockKind.EXCLUSIVE, reacquired.kind)
                }
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun memoryMapDirectByteBufferPersistsChanges() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-")
        try {
            val file = Path(tempDir.resolve("r.6.7.mca").toString())
            val payload = "mapped-region-payload".repeat(32).encodeToByteArray()
            val fileOffset = 4_096L

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(16_384L)

                handle.mapReadWrite(offset = fileOffset, length = 8_192L).use { region ->
                    val direct = region.asByteBuffer(offset = 128L, length = payload.size.toLong())
                    direct.put(payload)
                    region.sync()

                    val mappedRead = ByteArray(payload.size)
                    region.asByteBuffer(offset = 128L, length = payload.size.toLong()).get(mappedRead)
                    assertContentEquals(payload, mappedRead)
                }
            }

            Filesystem.openReadOnly(file).use { handle ->
                val diskRead = ByteArray(payload.size)
                assertEquals(payload.size, handle.readUpToAt(fileOffset + 128L, diskRead))
                assertContentEquals(payload, diskRead)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun mapEntireReadOnlyOnEmptyFileReturnsSyntheticZeroLengthRegion() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-empty-")
        try {
            val file = Path(tempDir.resolve("r.6.8.mca").toString())

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.truncate(0L)
            }

            Filesystem.openReadOnly(file).use { handle ->
                handle.mapEntireReadOnly().use { region ->
                    assertEquals(0L, region.length)
                    assertEquals(0L, region.offset)
                    assertEquals(0, region.readUpToAt(0L, ByteArray(8)))
                    assertEquals(0, region.asByteBuffer().remaining())

                    val window = region.window()
                    assertEquals(0L, window.length)
                    assertEquals(0L, window.offset)
                    assertEquals(0, window.readInto(ByteArray(0)))
                    assertEquals(0, window.asByteBuffer().remaining())

                    assertFailsWith<IllegalArgumentException> { region.getByte(0L) }
                    assertFailsWith<IllegalArgumentException> { window.getByte(0L) }
                }
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun wholeFileMappingHelpersCoverReadWriteAndPrivateModes() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-entire-")
        try {
            val file = Path(tempDir.resolve("r.6.9.mca").toString())
            val initial = "whole-file-mapped".encodeToByteArray()

            Filesystem.writeAllBytes(file, initial)

            Filesystem.openReadWrite(file).use { handle ->
                handle.mapEntireReadWrite().use { region ->
                    assertEquals(initial.size.toLong(), region.length)
                    region.setByte(0L, 'W'.code.toByte())
                    region.sync()
                }

                handle.mapEntirePrivate(offset = 6L).use { region ->
                    assertEquals((initial.size - 6).toLong(), region.length)
                    region.setByte(0L, 'P'.code.toByte())
                    region.sync()
                }
            }

            assertEquals("Whole-file-mapped", Filesystem.readAllBytes(file).decodeToString())
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun mappedWindowsBecomeInvalidAfterRegionClose() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-lifecycle-")
        try {
            val file = Path(tempDir.resolve("r.7.8.mca").toString())

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(8_192L)
                val region = handle.mapReadWrite(offset = 0L, length = 4_096L)
                val window = region.window(offset = 128L, length = 64L)
                region.close()

                val regionReadError =
                    assertFailsWith<FilesystemException> {
                        region.getByte(0L)
                    }
                assertEquals(FilesystemErrorCode.IO, regionReadError.code)
                assertEquals(FilesystemOperation.CLOSED, regionReadError.operationKind)
                assertEquals(file, regionReadError.path)

                val windowReadError =
                    assertFailsWith<FilesystemException> {
                        window.getByte(0L)
                    }
                assertEquals(FilesystemErrorCode.IO, windowReadError.code)
                assertEquals(FilesystemOperation.CLOSED, windowReadError.operationKind)
                assertEquals(file, windowReadError.path)

                val regionBufferError =
                    assertFailsWith<FilesystemException> {
                        region.asByteBuffer(offset = 0L, length = 16L)
                    }
                assertEquals(FilesystemErrorCode.IO, regionBufferError.code)
                assertEquals(FilesystemOperation.CLOSED, regionBufferError.operationKind)
                assertEquals(file, regionBufferError.path)

                val windowBufferError =
                    assertFailsWith<FilesystemException> {
                        window.asByteBuffer()
                    }
                assertEquals(FilesystemErrorCode.IO, windowBufferError.code)
                assertEquals(FilesystemOperation.CLOSED, windowBufferError.operationKind)
                assertEquals(file, windowBufferError.path)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun windowsJvmMappedRegionCloseReleasesFileForRenameAndDelete() {
        if (!isWindowsHost()) {
            return
        }

        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-release-")
        try {
            val file = tempDir.resolve("r.17.18.mca")
            val renamed = tempDir.resolve("r.17.18.renamed.mca")

            Filesystem.openReadWrite(Path(file.toString()), create = true).use { handle ->
                handle.preallocate(8_192L)
                val region = handle.mapReadWrite(offset = 0L, length = 4_096L)
                region.setByte(0L, 0x5a)
                region.sync()
                region.close()
            }

            Files.move(file, renamed, StandardCopyOption.REPLACE_EXISTING)
            assertTrue(Files.exists(renamed))
            Files.delete(renamed)
            assertFalse(Files.exists(renamed))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmMappedRegionCloseInvokesCleanerOnceForSingleSegment() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-cleaner-single-")
        try {
            val file = Path(tempDir.resolve("r.17.18.mca").toString())
            val cleaned = mutableListOf<MappedByteBuffer>()
            val cleaner = JvmMappedBufferCleaner { buffer -> cleaned += buffer }

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(8_192L)
                val region =
                    mapJvmForTesting(
                        handle = handle,
                        offset = 0L,
                        length = 4_096L,
                        mode = MemoryMapMode.READ_WRITE,
                        maxSegmentLength = 4_096L,
                        cleaner = cleaner,
                    )

                region.close()
                region.close()

                assertEquals(1, cleaned.size)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmMappedRegionCloseInvokesCleanerOncePerCompositeSegment() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-cleaner-composite-")
        try {
            val file = Path(tempDir.resolve("r.18.19.mca").toString())
            val cleaned = mutableListOf<MappedByteBuffer>()
            val cleaner = JvmMappedBufferCleaner { buffer -> cleaned += buffer }

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(16_384L)
                val region =
                    mapJvmForTesting(
                        handle = handle,
                        offset = 0L,
                        length = 12_288L,
                        mode = MemoryMapMode.READ_WRITE,
                        maxSegmentLength = 4_096L,
                        cleaner = cleaner,
                    )

                region.close()
                region.close()

                assertEquals(3, cleaned.size)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun memoryMapCommonWindowPersistsChanges() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-window-")
        try {
            val file = Path(tempDir.resolve("r.8.9.mca").toString())
            val payload = "mapped-window-payload".repeat(16).encodeToByteArray()
            val fileOffset = 2_048L

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(16_384L)

                handle.mapReadWrite(offset = fileOffset, length = 4_096L).use { region ->
                    val window = region.window(offset = 96L, length = payload.size.toLong())
                    assertEquals(payload.size, window.writeFrom(payload))

                    val roundTrip = ByteArray(payload.size)
                    assertEquals(payload.size, window.readInto(roundTrip))
                    assertContentEquals(payload, roundTrip)
                    assertEquals(payload.first(), window[0])
                }
            }

            Filesystem.openReadOnly(file).use { handle ->
                val diskRead = ByteArray(payload.size)
                assertEquals(payload.size, handle.readUpToAt(fileOffset + 96L, diskRead))
                assertContentEquals(payload, diskRead)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun segmentedMemoryMapWindowsCrossChunkBoundaries() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-segmented-")
        try {
            val file = Path(tempDir.resolve("r.12.13.mca").toString())
            val payload = "segmented-window-payload".repeat(8).encodeToByteArray()
            val directPayload = "second-segment-direct".encodeToByteArray()

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(16_384L)

                mapJvmForTesting(
                    handle = handle,
                    offset = 0L,
                    length = 12_288L,
                    mode = MemoryMapMode.READ_WRITE,
                    maxSegmentLength = 4_096L,
                ).use { region ->
                    val window = region.window(offset = 3_900L, length = 640L)
                    window[0] = 0x11
                    assertEquals(0x11.toByte(), window[0])
                    assertEquals(payload.size, window.writeFrom(payload, destinationOffset = 32))
                    window[window.length.toInt() - 1] = 0x22

                    val typedWindow = region.window(offset = 8_188L, length = 16L)
                    typedWindow.putU32Le(2L, 0x0a0b0c0du)
                    assertEquals(0x0a0b0c0du, typedWindow.getU32Le(2L))
                    assertContentEquals(
                        byteArrayOf(0x0d, 0x0c, 0x0b, 0x0a),
                        typedWindow.readBytes(2L, 4),
                    )

                    region.putU16Be(8_200L, 0x3344u)
                    assertEquals(0x3344u, region.getU16Be(8_200L))
                    assertContentEquals(byteArrayOf(0x33, 0x44), region.readBytes(8_200L, 2))

                    region.putU64Le(8_204L, 0x0102030405060708uL)
                    assertEquals(0x0102030405060708uL, region.getU64Le(8_204L))

                    region.sync()

                    val direct = region.asByteBuffer(offset = 4_224L, length = directPayload.size.toLong())
                    direct.put(directPayload)
                    region.sync()
                }
            }

            Filesystem.openReadOnly(file).use { handle ->
                val first = ByteArray(1)
                assertEquals(1, handle.readUpToAt(3_900L, first))
                assertEquals(0x11.toByte(), first[0])

                val payloadRead = ByteArray(payload.size)
                assertEquals(payload.size, handle.readUpToAt(3_932L, payloadRead))
                assertContentEquals(payload, payloadRead)

                val last = ByteArray(1)
                assertEquals(1, handle.readUpToAt(4_539L, last))
                assertEquals(0x22.toByte(), last[0])

                val directRead = ByteArray(directPayload.size)
                assertEquals(directPayload.size, handle.readUpToAt(4_224L, directRead))
                assertContentEquals(directPayload, directRead)

                val typedRead = ByteArray(4)
                assertEquals(typedRead.size, handle.readUpToAt(8_190L, typedRead))
                assertContentEquals(byteArrayOf(0x0d, 0x0c, 0x0b, 0x0a), typedRead)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun segmentedMemoryMapAllowsZeroLengthWindowAtEof() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-segmented-eof-")
        try {
            val file = Path(tempDir.resolve("r.16.17.mca").toString())

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(16_384L)

                mapJvmForTesting(
                    handle = handle,
                    offset = 0L,
                    length = 12_288L,
                    mode = MemoryMapMode.READ_WRITE,
                    maxSegmentLength = 4_096L,
                ).use { region ->
                    val window = region.window(offset = region.length, length = 0L)

                    assertEquals(0L, window.length)
                    assertEquals(region.offset + region.length, window.offset)
                    assertEquals(0, window.readInto(ByteArray(0)))
                    assertEquals(0, window.writeFrom(ByteArray(0)))
                }
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun mapRejectsReadOnlyPastEofRejectsPrivatePastEofAndGrowsReadWrite() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-mmap-contract-")
        try {
            val file = Path(tempDir.resolve("r.14.15.mca").toString())

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.writeFullyAt(0L, ByteArray(1_024) { 0x11 })
                handle.truncate(1_024L)

                val readOnlyError =
                    assertFailsWith<IllegalArgumentException> {
                        handle.mapReadOnly(offset = 512L, length = 1_024L)
                    }
                assertTrue(readOnlyError.message?.contains("extends past EOF") == true)

                val privateError =
                    assertFailsWith<IllegalArgumentException> {
                        handle.mapPrivate(offset = 512L, length = 1_024L)
                    }
                assertTrue(privateError.message?.contains("extends past EOF") == true)

                handle.mapReadWrite(offset = 512L, length = 1_024L).use { region ->
                    assertEquals(1_536L, handle.size())
                    region.setByte(900L, 0x2a)
                    region.sync()
                }

                val grownByte = ByteArray(1)
                assertEquals(1, handle.readUpToAt(1_412L, grownByte))
                assertEquals(0x2a.toByte(), grownByte[0])

                val overflowError =
                    assertFailsWith<IllegalArgumentException> {
                        handle.mapReadOnly(offset = Long.MAX_VALUE - 4L, length = 8L)
                    }
                assertTrue(overflowError.message?.contains("overflows Long") == true)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun atomicReplaceHonorsDirectorySyncCapability() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-replace-capability-")
        try {
            val target = Path(tempDir.resolve("DIM-1").resolve("region").resolve("r.3.4.mca").toString())
            val parent = Path(tempDir.resolve("DIM-1").resolve("region").toString())

            Filesystem.atomicReplaceBytes(target, "windows-safe".encodeToByteArray())
            assertEquals("windows-safe", Files.readString(tempDir.resolve("DIM-1").resolve("region").resolve("r.3.4.mca")))

            if (isWindowsHost()) {
                val error =
                    assertFailsWith<FilesystemException> {
                        Filesystem.syncDirectory(parent)
                    }
                assertEquals(FilesystemErrorCode.UNSUPPORTED, error.code)
                assertEquals(FilesystemOperation.SYNC_DIRECTORY, error.operationKind)
            } else {
                Filesystem.syncDirectory(parent)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun syncDirectoryRejectsRegularFiles() {
        if (isWindowsHost()) {
            return
        }

        val tempDir = Files.createTempDirectory("kotlin-filesystem-sync-dir-file-")
        try {
            val file = Path(tempDir.resolve("region.mca").toString())
            Files.writeString(tempDir.resolve("region.mca"), "not-a-directory")

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.syncDirectory(file)
                }

            assertEquals(FilesystemErrorCode.NOT_DIRECTORY, error.code)
            assertEquals(FilesystemOperation.SYNC_DIRECTORY, error.operationKind)
            assertEquals(file, error.path)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun sparseHolePunchCapabilityIsExplicitOnJvm() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-sparse-jvm-")
        try {
            val file = Path(tempDir.resolve("r.10.11.mca").toString())
            val capabilities = Filesystem.capabilities()

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(8_192L)
                assertEquals(HolePunchResult.UNSUPPORTED, handle.punchHole(1_024L, 2_048L))
            }

            assertEquals(CapabilityGuarantee.UNAVAILABLE, capabilities.holePunching)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmStatExposesExtendedMetadataWhenViewsExist() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-metadata-")
        try {
            val nioPath = tempDir.resolve("region.bin")
            val file = Path(nioPath.toString())
            Filesystem.writeAllBytes(file, "metadata".encodeToByteArray())

            val metadata = Filesystem.stat(file)

            assertTrue(metadata.isRegularFile)
            assertNotNull(metadata.modifiedAt)
            assertEquals(metadata.changedAt, metadata.timestamps.changedAt)

            if (Files.getFileAttributeView(nioPath, PosixFileAttributeView::class.java) != null) {
                assertNotNull(metadata.permissions)
                assertNotNull(metadata.owner)
            }
            if (Files.getFileAttributeView(nioPath, DosFileAttributeView::class.java) != null) {
                assertNotNull(metadata.dosAttributes)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun secureDirectoryHandleStatMatchesPathMetadataDetails() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-secure-stat-")
        try {
            val nioDirectory = tempDir.resolve("region")
            Files.createDirectories(nioDirectory)
            val nioFile = nioDirectory.resolve("region.bin")
            Filesystem.writeAllBytes(Path(nioFile.toString()), "metadata".encodeToByteArray())

            val delegate = JvmFilesystemDelegate(desktopJvmFilesystemCapabilities(osName = "Linux"))
            val directoryPath = Path(nioDirectory.toString())
            val filePath = Path(nioFile.toString())
            val handle =
                JvmDirectoryHandle(
                    path = directoryPath,
                    delegate = delegate,
                    secureStream =
                        TrackingSecureDirectoryStream(
                            entryAttributes =
                                mapOf(
                                    "." to Files.readAttributes(nioDirectory, BasicFileAttributes::class.java),
                                    "region.bin" to Files.readAttributes(nioFile, BasicFileAttributes::class.java),
                                ),
                        ),
                    openedMetadata = delegate.stat(directoryPath, followSymlinks = true),
                )

            handle.use {
                assertEquals(Filesystem.stat(directoryPath), it.statSelf())
                assertEquals(Filesystem.stat(filePath), it.stat(entryName("region.bin")))
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmMetadataTimestampSetterUpdatesMetadata() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-timestamps-")
        try {
            val file = Path(tempDir.resolve("region.bin").toString())
            val expectedModifiedAt = Instant.fromEpochMilliseconds(1_700_001_222_000L)
            val expectedAccessedAt = Instant.fromEpochMilliseconds(1_700_001_333_000L)

            Filesystem.writeAllBytes(file, "metadata".encodeToByteArray())
            Filesystem.setTimestamps(
                file,
                FileTimestampUpdate(
                    modifiedAt = expectedModifiedAt,
                    accessedAt = expectedAccessedAt,
                ),
            )

            val metadata = Filesystem.stat(file)
            assertEquals(expectedModifiedAt, metadata.modifiedAt)
            assertEquals(expectedAccessedAt, metadata.accessedAt)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmMetadataPermissionSetterUpdatesPosixMetadataWhenSupported() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-posix-metadata-")
        try {
            val nioPath = tempDir.resolve("region.bin")
            if (Files.getFileAttributeView(nioPath.parent, PosixFileAttributeView::class.java) == null) {
                return
            }
            val file = Path(nioPath.toString())

            Filesystem.writeAllBytes(file, "metadata".encodeToByteArray())
            Filesystem.setPosixPermissions(file, PosixPermissions(0x1A0))

            val metadata = Filesystem.stat(file)
            assertEquals(0x1A0, assertNotNull(metadata.permissions).modeBits and 0x1FF)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun openCreateNewCanApplyRequestedPosixPermissions() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-open-create-permissions-")
        try {
            if (Files.getFileAttributeView(tempDir, PosixFileAttributeView::class.java) == null) {
                return
            }
            val file = Path(tempDir.resolve("region.bin").toString())

            Filesystem.openWriteOnly(
                path = file,
                createNew = true,
                creationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x180)),
            ).use { handle ->
                handle.writeAllBytes("payload".encodeToByteArray())
            }

            assertEquals(0x180, assertNotNull(Filesystem.stat(file).permissions).modeBits and 0x1FF)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun createDirectoryCanApplyRequestedPosixPermissions() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-directory-create-permissions-")
        try {
            if (Files.getFileAttributeView(tempDir, PosixFileAttributeView::class.java) == null) {
                return
            }
            val directory = Path(tempDir.resolve("region").toString())

            Filesystem.createDirectory(
                directory,
                creationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x1C0)),
            )

            assertEquals(0x1C0, assertNotNull(Filesystem.stat(directory).permissions).modeBits and 0x1FF)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun tempCreationCanApplyRequestedPosixPermissions() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-temp-create-permissions-")
        try {
            if (Files.getFileAttributeView(tempDir, PosixFileAttributeView::class.java) == null) {
                return
            }
            val parent = Path(tempDir.toString())

            val tempFile =
                Filesystem.createTempFile(
                    directory = parent,
                    prefix = "region-",
                    suffix = ".tmp",
                    creationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x180)),
                )
            val tempDirectory =
                Filesystem.createTempDirectory(
                    directory = parent,
                    prefix = "dimension-",
                    creationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x1C0)),
                )

            assertEquals(0x180, assertNotNull(Filesystem.stat(tempFile).permissions).modeBits and 0x1FF)
            assertEquals(0x1C0, assertNotNull(Filesystem.stat(tempDirectory).permissions).modeBits and 0x1FF)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun atomicReplaceCanApplyRequestedTempPosixPermissionsForNewTargets() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-atomic-replace-create-permissions-")
        try {
            if (Files.getFileAttributeView(tempDir, PosixFileAttributeView::class.java) == null) {
                return
            }
            val target = Path(tempDir.resolve("region.bin").toString())

            Filesystem.atomicReplace(
                target = target,
                options =
                    ReplaceOptions(
                        metadataPreservation = MetadataPreservationProfile.NONE,
                        tempCreationAttributes = CreationAttributes(posixPermissions = PosixPermissions(0x180)),
                    ),
            ) { handle ->
                handle.writeAllBytes("payload".encodeToByteArray())
            }

            assertEquals(0x180, assertNotNull(Filesystem.stat(target).permissions).modeBits and 0x1FF)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmMetadataDosSetterUpdatesDosMetadataWhenSupported() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-dos-metadata-")
        try {
            val nioPath = tempDir.resolve("region.bin")
            val file = Path(nioPath.toString())

            Filesystem.writeAllBytes(file, "metadata".encodeToByteArray())
            if (Files.getFileAttributeView(nioPath, DosFileAttributeView::class.java) == null) {
                return
            }

            val initial = assertNotNull(Filesystem.stat(file).dosAttributes)
            val updated = initial.copy(hidden = !initial.hidden)
            Filesystem.setDosAttributes(file, updated)

            assertEquals(updated, Filesystem.stat(file).dosAttributes)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun ownerGroupAndPosixFlagHelpersReflectStatMetadata() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-metadata-helpers-")
        try {
            val file = Path(tempDir.resolve("region.bin").toString())
            Filesystem.writeAllBytes(file, "metadata".encodeToByteArray())

            val metadata = Filesystem.stat(file, symlinkPolicy = LookupSymlinkPolicy.Follow)
            assertEquals(metadata.owner, Filesystem.owner(file))
            assertEquals(metadata.group, Filesystem.group(file))
            assertEquals(metadata.posixFileFlags, Filesystem.posixFileFlags(file))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmOwnerAndGroupSettersCanReapplyExistingPrincipalsWhenSupported() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-owner-group-")
        try {
            val nioPath = tempDir.resolve("region.bin")
            val file = Path(nioPath.toString())
            Filesystem.writeAllBytes(file, "metadata".encodeToByteArray())

            val ownerView = Files.getFileAttributeView(nioPath, FileOwnerAttributeView::class.java)
            val posixView = Files.getFileAttributeView(nioPath, PosixFileAttributeView::class.java)
            val owner = Filesystem.owner(file)
            val group = Filesystem.group(file)

            if (ownerView != null && owner != null) {
                Filesystem.setOwner(file, owner)
                assertEquals(owner, Filesystem.owner(file))
            }
            if (posixView != null && group != null) {
                Filesystem.setGroup(file, group)
                assertEquals(group, Filesystem.group(file))
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmAclApisRoundTripWhenSupportedOtherwiseReportUnsupported() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-acl-")
        try {
            val nioPath = tempDir.resolve("region.bin")
            val file = Path(nioPath.toString())
            Filesystem.writeAllBytes(file, "metadata".encodeToByteArray())

            if (Files.getFileAttributeView(nioPath, AclFileAttributeView::class.java) == null) {
                val readError =
                    assertFailsWith<FilesystemException> {
                        Filesystem.acl(file)
                    }
                assertEquals(FilesystemErrorCode.UNSUPPORTED, readError.code)
                val writeError =
                    assertFailsWith<FilesystemException> {
                        Filesystem.setAcl(file, FileAcl.EMPTY)
                    }
                assertEquals(FilesystemErrorCode.UNSUPPORTED, writeError.code)
                return
            }

            val acl = Filesystem.acl(file)
            Filesystem.setAcl(file, acl)
            assertEquals(acl, Filesystem.acl(file))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmExtendedAttributeApisRoundTripWhenSupportedOtherwiseReportUnsupported() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-xattr-")
        try {
            val nioPath = tempDir.resolve("region.bin")
            val file = Path(nioPath.toString())
            val attributeName = ExtendedAttributeName.parse("user.kotlin-filesystem")
            val expected = "payload".encodeToByteArray()
            Filesystem.writeAllBytes(file, "metadata".encodeToByteArray())

            if (Files.getFileAttributeView(nioPath, UserDefinedFileAttributeView::class.java) == null) {
                val listError =
                    assertFailsWith<FilesystemException> {
                        Filesystem.listExtendedAttributes(file)
                    }
                assertEquals(FilesystemErrorCode.UNSUPPORTED, listError.code)
                val readError =
                    assertFailsWith<FilesystemException> {
                        Filesystem.readExtendedAttribute(file, attributeName)
                    }
                assertEquals(FilesystemErrorCode.UNSUPPORTED, readError.code)
                val writeError =
                    assertFailsWith<FilesystemException> {
                        Filesystem.writeExtendedAttribute(file, attributeName, expected)
                    }
                assertEquals(FilesystemErrorCode.UNSUPPORTED, writeError.code)
                return
            }

            Filesystem.writeExtendedAttribute(file, attributeName, expected)
            assertTrue(attributeName in Filesystem.listExtendedAttributes(file))
            assertContentEquals(expected, assertNotNull(Filesystem.readExtendedAttribute(file, attributeName)))

            Filesystem.removeExtendedAttribute(file, attributeName)
            assertNull(Filesystem.readExtendedAttribute(file, attributeName))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmWindowsSecurityDescriptorApisReportUnsupported() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-security-descriptor-")
        try {
            val file = Path(tempDir.resolve("region.bin").toString())
            Filesystem.writeAllBytes(file, "metadata".encodeToByteArray())

            val readError =
                assertFailsWith<FilesystemException> {
                    Filesystem.windowsSecurityDescriptor(file)
                }
            assertEquals(FilesystemErrorCode.UNSUPPORTED, readError.code)

            val writeError =
                assertFailsWith<FilesystemException> {
                    Filesystem.setWindowsSecurityDescriptor(file, WindowsSecurityDescriptor(byteArrayOf(1, 2, 3, 4)))
                }
            assertEquals(FilesystemErrorCode.UNSUPPORTED, writeError.code)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmPosixFileFlagsSetterReportsUnsupported() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-jvm-posix-flags-")
        try {
            val file = Path(tempDir.resolve("region.bin").toString())
            Filesystem.writeAllBytes(file, "metadata".encodeToByteArray())

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.setPosixFileFlags(file, PosixFileFlags(1uL))
                }
            assertEquals(FilesystemErrorCode.UNSUPPORTED, error.code)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun structuredErrorsAndCapabilitiesAreExposed() {
        val tempDir = Files.createTempDirectory("kotlin-filesystem-errors-")
        try {
            val missing = Path(tempDir.resolve("missing.mca").toString())
            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.openReadOnly(missing)
                }

            assertEquals(FilesystemErrorCode.NOT_FOUND, error.code)
            assertEquals(FilesystemOperation.OPEN, error.operationKind)
            val platform = assertNotNull(error.platformError)
            assertTrue(platform is FilesystemPlatformError.JvmExceptionType)
            assertEquals(FilesystemPlatformErrorDomain.JVM_EXCEPTION, platform.domain)
            assertEquals(NoSuchFileException::class.java.name, platform.typeName)
            assertTrue(error.isNameResolutionLike)
            assertFalse(error.isPermissionLike)
            assertFalse(error.isRetryable)

            val capabilities = Filesystem.capabilities()
            assertEquals(
                if (jvmMappedBufferCleanerAvailableForTesting()) CapabilityGuarantee.GUARANTEED else CapabilityGuarantee.BEST_EFFORT,
                capabilities.memoryMap,
            )
            assertEquals(CapabilityGuarantee.BEST_EFFORT, capabilities.directMappedViews)
            assertEquals(CapabilityGuarantee.GUARANTEED, capabilities.rangeLocks)
            assertEquals(CapabilityGuarantee.BEST_EFFORT, capabilities.atomicReplace)
            assertEquals(CapabilityGuarantee.GUARANTEED, capabilities.noReplaceMove)
            assertEquals(CapabilityGuarantee.BEST_EFFORT, capabilities.atomicAppend)
            assertEquals(CapabilityGuarantee.BEST_EFFORT, capabilities.noSymlinkPathResolution)
            assertEquals(
                if (isWindowsHost()) CapabilityGuarantee.UNAVAILABLE else CapabilityGuarantee.BEST_EFFORT,
                capabilities.directorySync,
            )
            assertEquals(
                if (isWindowsHost()) ReplaceDurability.NO_DIRECTORY_DURABILITY else ReplaceDurability.FULLY_DURABLE,
                capabilities.replaceDurability,
            )
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmCapabilitiesDoNotOverpromiseProviderDependentDurability() {
        val linuxDesktop = desktopJvmFilesystemCapabilities(osName = "Linux")
        assertEquals(CapabilityGuarantee.BEST_EFFORT, linuxDesktop.atomicReplace)
        assertEquals(CapabilityGuarantee.GUARANTEED, linuxDesktop.noReplaceMove)
        assertEquals(CapabilityGuarantee.BEST_EFFORT, linuxDesktop.atomicAppend)
        assertEquals(CapabilityGuarantee.BEST_EFFORT, linuxDesktop.noSymlinkPathResolution)
        assertEquals(CapabilityGuarantee.BEST_EFFORT, linuxDesktop.directorySync)
        assertEquals(ReplaceDurability.FULLY_DURABLE, linuxDesktop.replaceDurability)
        assertEquals(CapabilityGuarantee.BEST_EFFORT, linuxDesktop.directMappedViews)

        val windowsDesktop = desktopJvmFilesystemCapabilities(osName = "Windows 11")
        assertEquals(CapabilityGuarantee.BEST_EFFORT, windowsDesktop.atomicReplace)
        assertEquals(CapabilityGuarantee.GUARANTEED, windowsDesktop.noReplaceMove)
        assertEquals(CapabilityGuarantee.BEST_EFFORT, windowsDesktop.atomicAppend)
        assertEquals(CapabilityGuarantee.BEST_EFFORT, windowsDesktop.noSymlinkPathResolution)
        assertEquals(CapabilityGuarantee.UNAVAILABLE, windowsDesktop.directorySync)
        assertEquals(ReplaceDurability.NO_DIRECTORY_DURABILITY, windowsDesktop.replaceDurability)
        assertEquals(CapabilityGuarantee.BEST_EFFORT, windowsDesktop.directMappedViews)

        assertEquals(CapabilityGuarantee.BEST_EFFORT, ANDROID_FILESYSTEM_CAPABILITIES.atomicReplace)
        assertEquals(CapabilityGuarantee.GUARANTEED, ANDROID_FILESYSTEM_CAPABILITIES.noReplaceMove)
        assertEquals(CapabilityGuarantee.BEST_EFFORT, ANDROID_FILESYSTEM_CAPABILITIES.atomicAppend)
        assertEquals(CapabilityGuarantee.BEST_EFFORT, ANDROID_FILESYSTEM_CAPABILITIES.noSymlinkPathResolution)
        assertEquals(CapabilityGuarantee.UNAVAILABLE, ANDROID_FILESYSTEM_CAPABILITIES.directorySync)
        assertEquals(ReplaceDurability.NO_DIRECTORY_DURABILITY, ANDROID_FILESYSTEM_CAPABILITIES.replaceDurability)
        assertEquals(CapabilityGuarantee.BEST_EFFORT, ANDROID_FILESYSTEM_CAPABILITIES.directMappedViews)
    }

    @Test
    fun capabilityGuaranteeDeprecatedAliasesMapToTheNewSemantics() {
        assertEquals(CapabilityGuarantee.GUARANTEED, CapabilityGuarantee.GUARANTEED)
        assertEquals(CapabilityGuarantee.BEST_EFFORT, CapabilityGuarantee.BEST_EFFORT)
        assertEquals(CapabilityGuarantee.UNAVAILABLE, CapabilityGuarantee.UNAVAILABLE)
        assertTrue(CapabilityGuarantee.BEST_EFFORT.isAvailable)
        assertTrue(CapabilityGuarantee.GUARANTEED.isGuaranteed)
        assertTrue(CapabilityGuarantee.UNAVAILABLE.isUnavailable)
    }

    @Test
    fun jvmCapabilitiesDowngradeMemoryMapWhenDeterministicCleanerIsUnavailable() {
        val desktop = desktopJvmFilesystemCapabilities(osName = "Linux", mappedBufferCleanerAvailable = false)
        val android = androidJvmFilesystemCapabilities(mappedBufferCleanerAvailable = false)

        assertEquals(CapabilityGuarantee.BEST_EFFORT, desktop.memoryMap)
        assertEquals(CapabilityGuarantee.BEST_EFFORT, desktop.directMappedViews)
        assertEquals(CapabilityGuarantee.BEST_EFFORT, android.memoryMap)
        assertEquals(CapabilityGuarantee.BEST_EFFORT, android.directMappedViews)
    }

    @Test
    fun jvmMetadataPreservationCapabilitiesDescribeBackendSupportPerAspect() {
        val live = Filesystem.metadataPreservationCapabilities()
        assertEquals(CapabilityGuarantee.BEST_EFFORT, live[MetadataPreservationAspect.LAST_MODIFIED_TIME])
        assertEquals(CapabilityGuarantee.UNAVAILABLE, live[MetadataPreservationAspect.EXTENDED_ATTRIBUTES])

        val linuxDesktop = desktopJvmMetadataPreservationCapabilities(osName = "Linux")
        assertEquals(CapabilityGuarantee.BEST_EFFORT, linuxDesktop[MetadataPreservationAspect.POSIX_MODE])
        assertEquals(CapabilityGuarantee.BEST_EFFORT, linuxDesktop[MetadataPreservationAspect.OWNER])
        assertEquals(CapabilityGuarantee.BEST_EFFORT, linuxDesktop[MetadataPreservationAspect.GROUP])
        assertEquals(CapabilityGuarantee.BEST_EFFORT, linuxDesktop[MetadataPreservationAspect.ACL])
        assertEquals(CapabilityGuarantee.UNAVAILABLE, linuxDesktop[MetadataPreservationAspect.SECURITY_DESCRIPTOR])

        val windowsDesktop = desktopJvmMetadataPreservationCapabilities(osName = "Windows 11")
        assertEquals(CapabilityGuarantee.BEST_EFFORT, windowsDesktop[MetadataPreservationAspect.DOS_ATTRIBUTES])
        assertEquals(CapabilityGuarantee.BEST_EFFORT, windowsDesktop[MetadataPreservationAspect.CREATION_TIME])
        assertEquals(CapabilityGuarantee.BEST_EFFORT, windowsDesktop[MetadataPreservationAspect.OWNER])
        assertEquals(CapabilityGuarantee.UNAVAILABLE, windowsDesktop[MetadataPreservationAspect.WINDOWS_REPARSE_METADATA])

        val android = androidJvmMetadataPreservationCapabilities()
        assertEquals(CapabilityGuarantee.BEST_EFFORT, android[MetadataPreservationAspect.LAST_MODIFIED_TIME])
        assertEquals(CapabilityGuarantee.UNAVAILABLE, android[MetadataPreservationAspect.ACL])
        assertEquals(CapabilityGuarantee.UNAVAILABLE, android[MetadataPreservationAspect.SECURITY_DESCRIPTOR])
    }

    private fun isWindowsHost(): Boolean = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
}

private class OneShotDirectoryStream(
    private val entries: List<java.nio.file.Path>,
) : DirectoryStream<java.nio.file.Path> {
    private var iterated = false

    override fun iterator(): MutableIterator<java.nio.file.Path> {
        check(!iterated) { "DirectoryStream iterator() reused" }
        iterated = true
        return entries.toMutableList().iterator()
    }

    override fun close() {}
}

private class TrackingSecureDirectoryStream(
    private val listEntries: List<java.nio.file.Path> = emptyList(),
    private val byteChannelFactory: (() -> SeekableByteChannel)? = null,
    private val entryAttributes: Map<String, BasicFileAttributes> = emptyMap(),
) : SecureDirectoryStream<java.nio.file.Path> {
    var iteratorCalls: Int = 0
        private set

    var listingOpenCount: Int = 0
        private set

    val deletedFiles: MutableList<String> = mutableListOf()

    val deletedDirectories: MutableList<String> = mutableListOf()

    val moves: MutableList<String> = mutableListOf()

    var closed: Boolean = false
        private set

    override fun iterator(): MutableIterator<java.nio.file.Path> {
        iteratorCalls += 1
        throw IllegalStateException("stored secure stream iterator should not be used for listing")
    }

    override fun close() {
        closed = true
    }

    override fun newDirectoryStream(
        path: java.nio.file.Path,
        vararg options: LinkOption,
    ): SecureDirectoryStream<java.nio.file.Path> {
        if (path == Paths.get(".")) {
            listingOpenCount += 1
            return ListingSecureDirectoryStream(listEntries)
        }
        throw UnsupportedOperationException()
    }

    override fun newByteChannel(
        path: java.nio.file.Path,
        options: MutableSet<out OpenOption>,
        vararg attrs: FileAttribute<*>,
    ): SeekableByteChannel = byteChannelFactory?.invoke() ?: throw UnsupportedOperationException()

    override fun deleteFile(path: java.nio.file.Path) {
        deletedFiles += path.toString()
    }

    override fun deleteDirectory(path: java.nio.file.Path) {
        deletedDirectories += path.toString()
    }

    override fun move(
        srcpath: java.nio.file.Path,
        targetdir: SecureDirectoryStream<java.nio.file.Path>,
        targetpath: java.nio.file.Path,
    ) {
        moves += "${srcpath}->${targetpath}"
    }

    override fun <V : FileAttributeView?> getFileAttributeView(type: Class<V>): V? = null

    override fun <V : FileAttributeView?> getFileAttributeView(
        path: java.nio.file.Path,
        type: Class<V>,
        vararg options: LinkOption,
    ): V? {
        if (type == BasicFileAttributeView::class.java) {
            val attributes = entryAttributes[path.toString()] ?: return null
            @Suppress("UNCHECKED_CAST")
            return object : BasicFileAttributeView {
                override fun name(): String = "basic"

                override fun readAttributes(): BasicFileAttributes = attributes

                override fun setTimes(
                    lastModifiedTime: FileTime?,
                    lastAccessTime: FileTime?,
                    createTime: FileTime?,
                ) = throw UnsupportedOperationException()
            } as V
        }
        return null
    }
}

private class ListingSecureDirectoryStream(
    private val entries: List<java.nio.file.Path>,
) : SecureDirectoryStream<java.nio.file.Path> {
    private var iterated = false

    override fun iterator(): MutableIterator<java.nio.file.Path> {
        check(!iterated) { "DirectoryStream iterator() reused" }
        iterated = true
        return entries.toMutableList().iterator()
    }

    override fun close() {}

    override fun newDirectoryStream(
        path: java.nio.file.Path,
        vararg options: LinkOption,
    ): SecureDirectoryStream<java.nio.file.Path> = throw UnsupportedOperationException()

    override fun newByteChannel(
        path: java.nio.file.Path,
        options: MutableSet<out OpenOption>,
        vararg attrs: FileAttribute<*>,
    ): SeekableByteChannel = throw UnsupportedOperationException()

    override fun deleteFile(path: java.nio.file.Path) = throw UnsupportedOperationException()

    override fun deleteDirectory(path: java.nio.file.Path) = throw UnsupportedOperationException()

    override fun move(
        srcpath: java.nio.file.Path,
        targetdir: SecureDirectoryStream<java.nio.file.Path>,
        targetpath: java.nio.file.Path,
    ) = throw UnsupportedOperationException()

    override fun <V : FileAttributeView?> getFileAttributeView(type: Class<V>): V? = null

    override fun <V : FileAttributeView?> getFileAttributeView(
        path: java.nio.file.Path,
        type: Class<V>,
        vararg options: LinkOption,
    ): V? = null
}

private class TrackingSeekableByteChannel : SeekableByteChannel {
    var closed: Boolean = false
        private set

    override fun isOpen(): Boolean = !closed

    override fun close() {
        closed = true
    }

    override fun read(dst: ByteBuffer): Int = throw UnsupportedOperationException()

    override fun write(src: ByteBuffer): Int = throw UnsupportedOperationException()

    override fun position(): Long = 0L

    override fun position(newPosition: Long): SeekableByteChannel = this

    override fun size(): Long = 0L

    override fun truncate(size: Long): SeekableByteChannel = this
}

private data class AncestorSymlinkFixture(
    val linkedDir: Path,
    val linkedFile: Path,
    val realFile: Path,
    val realFileNio: java.nio.file.Path,
    val symlinkComponent: Path,
)

private fun testJvmBasicAttributes(
    isRegularFile: Boolean = false,
    isDirectory: Boolean = false,
    isSymbolicLink: Boolean = false,
): BasicFileAttributes =
    object : BasicFileAttributes {
        override fun lastModifiedTime(): FileTime = FileTime.fromMillis(0L)

        override fun lastAccessTime(): FileTime = FileTime.fromMillis(0L)

        override fun creationTime(): FileTime = FileTime.fromMillis(0L)

        override fun isRegularFile(): Boolean = isRegularFile

        override fun isDirectory(): Boolean = isDirectory

        override fun isSymbolicLink(): Boolean = isSymbolicLink

        override fun isOther(): Boolean = !isRegularFile && !isDirectory && !isSymbolicLink

        override fun size(): Long = 0L

        override fun fileKey(): Any? = null
    }

private inline fun withAncestorSymlinkFixture(
    prefix: String,
    block: (AncestorSymlinkFixture) -> Unit,
): Boolean {
        val tempDir = Files.createTempDirectory(prefix).toRealPath()
    try {
        val realDir = tempDir.resolve("real")
        val nestedDir = realDir.resolve("nested")
        val realFile = nestedDir.resolve("leaf.bin")
        val aliasDir = tempDir.resolve("alias")

        Files.createDirectories(nestedDir)
        Files.writeString(realFile, "ancestor-link-payload")

        try {
            Files.createSymbolicLink(aliasDir, realDir.fileName)
        } catch (_: UnsupportedOperationException) {
            return false
        } catch (_: FileSystemException) {
            return false
        } catch (_: SecurityException) {
            return false
        }

        block(
            AncestorSymlinkFixture(
                linkedDir = Path(aliasDir.resolve("nested").toString()),
                linkedFile = Path(aliasDir.resolve("nested").resolve("leaf.bin").toString()),
                realFile = Path(realFile.toString()),
                realFileNio = realFile,
                symlinkComponent = Path(aliasDir.toString()),
            ),
        )
        return true
    } finally {
        tempDir.toFile().deleteRecursively()
    }
}

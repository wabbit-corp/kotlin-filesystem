@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package one.wabbit.filesystem

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.cinterop.alloc
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.io.files.Path
import platform.posix.getenv
import platform.posix.memcpy
import platform.posix.system
import platform.windows.CloseHandle
import platform.windows.CreateFileW
import platform.windows.FILE_ATTRIBUTE_DIRECTORY
import platform.windows.ERROR_ACCESS_DENIED
import platform.windows.ERROR_FILE_NOT_FOUND
import platform.windows.ERROR_INVALID_HANDLE
import platform.windows.FILE_ATTRIBUTE_REPARSE_POINT
import platform.windows.FILE_ATTRIBUTE_NORMAL
import platform.windows.FILETIME
import platform.windows.FILE_SHARE_DELETE
import platform.windows.FILE_SHARE_READ
import platform.windows.FILE_SHARE_WRITE
import platform.windows.FILE_WRITE_ATTRIBUTES
import platform.windows.GENERIC_READ
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.OPEN_EXISTING
import platform.windows.SetFileTime

private fun entryName(value: String): EntryName = EntryName.parse(value)

class FilesystemWindowsNativeTest {
    @Test
    fun windowsExceptionIncludesSystemMessage() {
        val rendered = windowsErrorMessageForTesting(ERROR_ACCESS_DENIED.toUInt())
        assertTrue(rendered.isNotBlank())
        assertTrue(rendered.contains("win32=${ERROR_ACCESS_DENIED.toUInt()}"))
        assertTrue(rendered != "win32=${ERROR_ACCESS_DENIED.toUInt()}")
    }

    @Test
    fun windowsErrorsExposeStructuredDiagnostics() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-diagnostics-")
        try {
            val missing = childOf(tempDir, "missing.bin")

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.openReadOnly(missing)
                }

            assertEquals(FilesystemErrorCode.NOT_FOUND, error.code)
            assertEquals(FilesystemOperation.OPEN, error.operationKind)
            val platform = assertNotNull(error.platformError)
            assertEquals(FilesystemPlatformErrorDomain.WINDOWS_WIN32, platform.domain)
            assertEquals(ERROR_FILE_NOT_FOUND.toLong(), platform.rawCode)
            assertTrue(error.isNameResolutionLike)
            assertFalse(error.isPermissionLike)
            assertFalse(error.isRetryable)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun invalidHandleMapsToIoInsteadOfUnsupported() {
        assertEquals(FilesystemErrorCode.IO, windowsErrorCodeForTesting(ERROR_INVALID_HANDLE.toUInt()))
    }

    @Test
    fun platformSparseCopyUsesAllocatedRangesWhenAvailable() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-copy-sparse-")
        try {
            val source = childOf(tempDir, "source.bin")
            val target = childOf(tempDir, "target.bin")
            Filesystem.openReadWrite(source, create = true, truncateExisting = true).use { handle ->
                handle.truncate(64 * 1024L)
                handle.writeFullyAt(4 * 1024L, "ABCD".encodeToByteArray())
                handle.writeFullyAt(32 * 1024L, "EFGH".encodeToByteArray())
            }

            val result =
                Filesystem.openReadOnly(source).use { input ->
                    Filesystem.openWriteOnly(target, create = true, truncateExisting = true).use { output ->
                        assertNotNull(
                            PlatformFilesystem.sparseCopyFileToOpenHandle(source, input, target, output, bufferSize = 4096),
                        )
                    }
                }

            assertEquals(CopyMethod.SPARSE_AWARE, result.method)
            assertEquals(64 * 1024L, result.bytesCopied)
            assertEquals(64 * 1024L, Filesystem.stat(target).size)
            assertTrue(assertNotNull(Filesystem.stat(target).allocation).isSparse == true)
            Filesystem.openReadOnly(target).use { handle ->
                assertEquals("ABCD", handle.readBytesAt(4 * 1024L, 4).decodeToString())
                assertEquals("EFGH", handle.readBytesAt(32 * 1024L, 4).decodeToString())
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun nofollowRejectsOnlyLinkLikeReparseTags() {
        val customTag = 0x90000042u

        assertTrue(windowsNoFollowRejectsReparseTagForTesting(0xA000000Cu))
        assertTrue(windowsNoFollowRejectsReparseTagForTesting(0xA0000003u))
        assertFalse(windowsNoFollowRejectsReparseTagForTesting(customTag))
        assertFalse(windowsNoFollowRejectsReparseTagForTesting(null))
    }

    @Test
    fun windowsTempDirectoryPathTreatsEmptyEnvironmentValuesAsUnset() {
        assertEquals(
            normalizeWindowsPathString("C:\\Windows\\Temp"),
            normalizeWindowsPathString(windowsTempDirectoryPath(null, null).toString()),
        )
        assertEquals(
            normalizeWindowsPathString("D:\\fallback"),
            normalizeWindowsPathString(windowsTempDirectoryPath("", "D:\\fallback").toString()),
        )
        assertEquals(
            normalizeWindowsPathString("E:\\preferred"),
            normalizeWindowsPathString(windowsTempDirectoryPath("E:\\preferred", "D:\\fallback").toString()),
        )
    }

    @Test
    fun parseWindowsReadLinkSupportsSymbolicLinkAndJunctionBuffers() {
        val symlinkTarget = "..\\region\\r.0.0.mca"
        val junctionTarget = "C:\\world\\DIM0\\region"
        val symlinkInfo =
            parseWindowsReparseInfoForTesting(
                buffer = symbolicLinkReparseBuffer(symlinkTarget),
                byteCount = symbolicLinkReparseBuffer(symlinkTarget).size,
            )
        val junctionInfo =
            parseWindowsReparseInfoForTesting(
                buffer = mountPointReparseBuffer(junctionTarget),
                byteCount = mountPointReparseBuffer(junctionTarget).size,
                entryAttributes = FILE_ATTRIBUTE_DIRECTORY.toUInt() or FILE_ATTRIBUTE_REPARSE_POINT.toUInt(),
            )

        assertEquals(
            normalizeWindowsPathString(symlinkTarget),
            normalizeWindowsPathString(
                parseWindowsReparseTargetForTesting(
                    buffer = symbolicLinkReparseBuffer(symlinkTarget),
                    byteCount = symbolicLinkReparseBuffer(symlinkTarget).size,
                ).toString(),
            ),
        )
        assertEquals(LinkKind.SYMBOLIC_LINK, symlinkInfo.kind)
        assertTrue(symlinkInfo.isRelative)
        assertEquals(Path(symlinkTarget), symlinkInfo.target)
        assertEquals(false, symlinkInfo.targetIsDirectoryHint)
        assertEquals(
            normalizeWindowsPathString(junctionTarget),
            normalizeWindowsPathString(
                parseWindowsReparseTargetForTesting(
                    buffer = mountPointReparseBuffer(junctionTarget),
                    byteCount = mountPointReparseBuffer(junctionTarget).size,
                ).toString(),
            ),
        )
        assertEquals(LinkKind.JUNCTION, junctionInfo.kind)
        assertFalse(junctionInfo.isRelative)
        assertEquals(normalizeWindowsPathString(junctionTarget), normalizeWindowsPathString(junctionInfo.target.toString()))
        assertEquals(true, junctionInfo.targetIsDirectoryHint)
    }

    @Test
    fun symlinkTypeInferenceResolvesRelativeTargetsAgainstLinkParent() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-symlink-infer-relative-")
        try {
            val targetDir = childOf(tempDir, "region-target")
            val linksDir = childOf(tempDir, "links")
            val link = childOf(linksDir, "region-link")
            Filesystem.createDirectories(targetDir)
            Filesystem.createDirectories(linksDir)

            val inferred =
                inferWindowsSymbolicLinkDirectoryTarget(
                    link = link,
                    target = Path("..\\region-target"),
                    targetIsDirectory = null,
                )

            assertTrue(inferred)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun symlinkTypeInferenceRejectsMissingTargetsWithoutExplicitType() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-symlink-infer-missing-")
        try {
            val linksDir = childOf(tempDir, "links")
            val link = childOf(linksDir, "missing-link")
            Filesystem.createDirectories(linksDir)

            val error =
                assertFailsWith<FilesystemException> {
                    inferWindowsSymbolicLinkDirectoryTarget(
                        link = link,
                        target = Path("..\\missing-target"),
                        targetIsDirectory = null,
                    )
                }

            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code)
            assertEquals(FilesystemOperation.SYMLINK, error.operationKind)
            assertEquals(childOf(tempDir, "missing-target"), error.path)
            assertEquals(link, error.targetPath)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun symlinkTypeInferenceAllowsExplicitTypeForMissingTargets() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-symlink-infer-explicit-")
        try {
            val link = childOf(tempDir, "missing-link")

            assertTrue(
                inferWindowsSymbolicLinkDirectoryTarget(
                    link = link,
                    target = Path("missing-dir"),
                    targetIsDirectory = true,
                ),
            )
            assertFalse(
                inferWindowsSymbolicLinkDirectoryTarget(
                    link = link,
                    target = Path("missing-file"),
                    targetIsDirectory = false,
                ),
            )
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun importedAtomicAppendHandlesRequireExplicitUnsafeOptIn() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-import-append-handle-")
        var rejectedHandle: platform.windows.HANDLE? = null
        try {
            val file = childOf(tempDir, "region.bin")
            Filesystem.writeAllBytes(file, "seed".encodeToByteArray())

            Filesystem.openAtomicAppend(file).use { original ->
                rejectedHandle = original.duplicateWindowsHandle()
                val error =
                    assertFailsWith<FilesystemException> {
                        Filesystem.importAtomicAppendWindowsHandle(
                            file,
                            rejectedHandle!!,
                            HandleImportOwnership.TAKE_OWNERSHIP,
                        )
                    }
                assertEquals(FilesystemErrorCode.UNSUPPORTED, error.code)
                assertEquals(FilesystemOperation.WINDOWS_HANDLE, error.operationKind)
                assertEquals(file, error.path)
                assertTrue(error.message.orEmpty().contains("unsafe = true"))
                check(CloseHandle(rejectedHandle) != 0) { "CloseHandle failed for rejected imported handle" }
                rejectedHandle = null

                Filesystem.importAtomicAppendWindowsHandle(
                    file,
                    original.duplicateWindowsHandle(),
                    HandleImportOwnership.TAKE_OWNERSHIP,
                    unsafe = true,
                ).use { imported ->
                    assertEquals(3, imported.append("::+".encodeToByteArray()))
                }
            }

            assertEquals("seed::+", Filesystem.readAllBytes(file).decodeToString())
        } finally {
            rejectedHandle?.let { leaked ->
                CloseHandle(leaked)
            }
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun releasingWindowsLockAfterHandleCloseIsIgnored() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-lock-close-order-")
        try {
            val file = childOf(tempDir, "r.0.1.lock")
            val handle = Filesystem.openReadWrite(file, create = true)
            val lock = handle.lock(LockKind.EXCLUSIVE, offset = 0L, length = 4_096L)

            handle.close()
            lock.release()

            Filesystem.openReadWrite(file).use { reopened ->
                assertNotNull(reopened.tryLock(LockKind.EXCLUSIVE, offset = 0L, length = 4_096L)).use { reacquired ->
                    assertEquals(0L, reacquired.offset)
                    assertEquals(4_096L, reacquired.length)
                }
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun statFollowSymlinksUsesTargetTypeForFileLinks() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-symlink-file-")
        try {
            val target = childOf(tempDir, "target.bin")
            val link = childOf(tempDir, "target-link.bin")
            Filesystem.atomicReplaceBytes(target, "file-target".encodeToByteArray())
            if (!createWindowsFileSymlink(link, target)) {
                return
            }

            val noFollow = Filesystem.stat(link, followSymlinks = false)
            val follow = Filesystem.stat(link, followSymlinks = true)

            assertTrue(noFollow.isSymbolicLink)
            assertNull(noFollow.size)
            assertTrue(follow.isRegularFile)
            assertEquals("file-target".length.toLong(), follow.size)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun copyPreservesTimestampsFromFollowedSourceSymlink() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-copy-link-meta-")
        try {
            val source = childOf(tempDir, "source.bin")
            val sourceLink = childOf(tempDir, "source-link.bin")
            val target = childOf(tempDir, "target.bin")
            val expectedModifiedAt = Instant.fromEpochMilliseconds(1_700_000_555_000L)

            Filesystem.atomicReplaceBytes(source, "copy-through-link".encodeToByteArray())
            setWindowsFileTimes(source, expectedModifiedAt)
            if (!createWindowsFileSymlink(sourceLink, source)) {
                return
            }

            Filesystem.copy(
                source = sourceLink,
                target = target,
                options =
                    CopyOptions(
                        metadataPreservation = MetadataPreservationProfile.TIMESTAMPS + MetadataPreservationAspect.CREATION_TIME,
                        sourceSymlinkPolicy = SymlinkPolicy.Follow,
                    ),
            )

            assertEquals("copy-through-link", Filesystem.readAllBytes(target).decodeToString())
            assertEquals(expectedModifiedAt, assertNotNull(Filesystem.stat(target).modifiedAt))
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun copyPreservesDosAttributesFromFollowedSourceSymlink() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-copy-link-dos-meta-")
        try {
            val source = childOf(tempDir, "source.bin")
            val sourceLink = childOf(tempDir, "source-link.bin")
            val target = childOf(tempDir, "target.bin")

            Filesystem.atomicReplaceBytes(source, "copy-through-link".encodeToByteArray())
            if (!createWindowsFileSymlink(sourceLink, source)) {
                return
            }

            val sourceTargetInitial = assertNotNull(Filesystem.stat(source).dosAttributes)
            val sourceLinkInitial = assertNotNull(Filesystem.stat(sourceLink, followSymlinks = false).dosAttributes)
            val sourceTargetUpdated = sourceTargetInitial.copy(hidden = !sourceTargetInitial.hidden)
            val sourceLinkUpdated = sourceLinkInitial.copy(hidden = sourceTargetUpdated.hidden, archive = !sourceLinkInitial.archive)

            Filesystem.setDosAttributes(source, sourceTargetUpdated)
            Filesystem.setDosAttributes(sourceLink, sourceLinkUpdated, followSymlinks = false)

            Filesystem.copy(
                source = sourceLink,
                target = target,
                options =
                    CopyOptions(
                        metadataPreservation = MetadataPreservationProfile.PERMISSIONS,
                        sourceSymlinkPolicy = SymlinkPolicy.Follow,
                    ),
            )

            assertEquals(sourceTargetUpdated, assertNotNull(Filesystem.stat(target).dosAttributes))
            assertEquals(sourceLinkUpdated, assertNotNull(Filesystem.stat(sourceLink, followSymlinks = false).dosAttributes))
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun readLinkReturnsStoredTargetForFileSymlinks() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-readlink-file-")
        try {
            val target = childOf(tempDir, "target.bin")
            val link = childOf(tempDir, "target-link.bin")
            Filesystem.atomicReplaceBytes(target, "file-target".encodeToByteArray())
            if (!createWindowsFileSymlink(link, target)) {
                return
            }

            val readTarget = Filesystem.readLink(link)

            assertEquals(normalizeWindowsPath(target), normalizeWindowsPath(readTarget))
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun openWithoutFollowingSymlinksRejectsFinalLink() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-open-nofollow-")
        try {
            val target = childOf(tempDir, "target.bin")
            val link = childOf(tempDir, "target-link.bin")
            Filesystem.atomicReplaceBytes(target, "file-target".encodeToByteArray())
            if (!createWindowsFileSymlink(link, target)) {
                return
            }

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.openReadOnly(link, followSymlinks = false)
                }

            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code)
            assertEquals(FilesystemOperation.OPEN, error.operationKind)
            assertEquals(link, error.path)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun directoryHandleUsesRelativeEntriesAndChildOps() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-dir-handle-")
        try {
            val regionDir = childOf(tempDir, "region")
            val nestedDir = childOf(regionDir, "nested")
            val regionFile = childOf(regionDir, "r.0.0.mca")
            val nestedFile = childOf(nestedDir, "r.0.1.mca")
            Filesystem.createDirectories(nestedDir)
            Filesystem.atomicReplaceBytes(regionFile, "region-0".encodeToByteArray())
            Filesystem.atomicReplaceBytes(nestedFile, "region-1".encodeToByteArray())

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
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun openDirectoryWithoutFollowingSymlinksRejectsFinalLink() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-open-dir-nofollow-")
        try {
            val targetDir = childOf(tempDir, "region-target")
            val link = childOf(tempDir, "region-link")
            Filesystem.createDirectories(targetDir)
            if (!createWindowsFileSymlink(link, targetDir)) {
                return
            }

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.openDirectory(link, followSymlinks = false)
                }

            assertEquals(FilesystemErrorCode.INVALID_ARGUMENT, error.code)
            assertEquals(FilesystemOperation.OPEN_DIRECTORY, error.operationKind)
            assertEquals(link, error.path)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun rootHandleTraversesMultiSegmentRelativePaths() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-root-handle-")
        try {
            val regionDir = childOf(tempDir, "region")
            val nestedDir = childOf(regionDir, "nested")
            val regionFile = childOf(regionDir, "r.0.0.mca")
            val nestedFile = childOf(nestedDir, "r.0.1.mca")
            Filesystem.createDirectories(nestedDir)
            Filesystem.atomicReplaceBytes(regionFile, "region-0".encodeToByteArray())
            Filesystem.atomicReplaceBytes(nestedFile, "region-1".encodeToByteArray())

            Filesystem.openRoot(tempDir).use { root ->
                assertEquals(DirectoryHandleSemantics.VERIFIED_PATH_FALLBACK, root.semantics)
                assertEquals(listOf(entryName("region")), root.listSorted())
                assertTrue(root.stat(RelativePath.parse("region/r.0.0.mca")).isRegularFile)

                root.openReadOnly(RelativePath.parse("region/r.0.0.mca")).use { handle ->
                    val bytes = ByteArray("region-0".length)
                    assertEquals(bytes.size, handle.readUpToAt(0L, bytes))
                    assertEquals("region-0", bytes.decodeToString())
                }

                root.openDirectory(RelativePath.parse("region/nested")).use { nested ->
                    assertEquals(listOf(entryName("r.0.1.mca")), nested.listSorted())
                }
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun verifiedPathFallbackDirectoryHandleRejectsRetargetedPathsAfterRename() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-dir-handle-stale-")
        try {
            val regionDir = childOf(tempDir, "region")
            val renamedDir = childOf(tempDir, "region-old")
            val originalFile = childOf(regionDir, "r.0.0.mca")
            val replacementFile = childOf(regionDir, "replacement.mca")
            Filesystem.createDirectories(regionDir)
            Filesystem.atomicReplaceBytes(originalFile, "original".encodeToByteArray())

            Filesystem.openDirectory(regionDir).use { directory ->
                Filesystem.move(regionDir, renamedDir, replaceExisting = false, atomic = false)
                Filesystem.createDirectories(regionDir)
                Filesystem.atomicReplaceBytes(replacementFile, "replacement".encodeToByteArray())

                val error =
                    assertFailsWith<FilesystemException> {
                        directory.listSorted()
                    }
                assertEquals(FilesystemErrorCode.IO, error.code)
                assertTrue(error.message?.contains("stale") == true)
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun verifiedPathFallbackDirectoryHandleSupportsRelativeDeleteMoveAndLinkOps() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-dir-relative-ops-")
        try {
            val sourceDir = childOf(tempDir, "source")
            val targetDir = childOf(tempDir, "target")
            val sourceFile = childOf(sourceDir, "source.bin")
            val movedFile = childOf(targetDir, "moved.bin")
            val hardLink = childOf(sourceDir, "source-hard.bin")
            val symlink = childOf(sourceDir, "source-link")
            Filesystem.createDirectories(sourceDir)
            Filesystem.createDirectories(targetDir)
            Filesystem.atomicReplaceBytes(sourceFile, "original".encodeToByteArray())

            Filesystem.openDirectory(sourceDir).use { sourceHandle ->
                Filesystem.openDirectory(targetDir).use { targetHandle ->
                    sourceHandle.createHardLink(
                        name = entryName("source-hard.bin"),
                        existingDirectory = sourceHandle,
                        existingName = entryName("source.bin"),
                    )

                    sourceHandle.move(
                        name = entryName("source.bin"),
                        targetDirectory = targetHandle,
                        targetName = entryName("moved.bin"),
                        replaceExisting = false,
                        atomic = false,
                    )

                    if (createWindowsFileSymlink(symlink, movedFile)) {
                        assertEquals(Path(movedFile.toString()), sourceHandle.readLink(entryName("source-link")))
                        sourceHandle.delete(entryName("source-link"))
                        assertFalse(Filesystem.exists(symlink))
                    }
                }
            }

            assertFalse(Filesystem.exists(sourceFile))
            assertTrue(Filesystem.exists(hardLink))
            assertEquals("original", Filesystem.readAllBytes(hardLink).decodeToString())
            assertEquals("original", Filesystem.readAllBytes(movedFile).decodeToString())
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun openAtomicAppendReportsItsOwnOperationForDirectoryFailures() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-atomic-append-dir-")
        try {
            val regionDir = childOf(tempDir, "region")
            Filesystem.createDirectories(regionDir)

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.openAtomicAppend(regionDir)
                }

            assertEquals(FilesystemErrorCode.IS_DIRECTORY, error.code)
            assertEquals(FilesystemOperation.OPEN_ATOMIC_APPEND, error.operationKind)
            assertEquals(regionDir, error.path)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun statDoesNotSwallowHandleOpenFailures() {
        val path = Path("C:/stat-open-failure.bin")
        val error =
            assertFailsWith<FilesystemException> {
                windowsStat(
                    path = path,
                    followSymlinks = true,
                    entryAttributesProvider = { FILE_ATTRIBUTE_NORMAL.toUInt() },
                    followedAttributesProvider = { FILE_ATTRIBUTE_NORMAL.toUInt() },
                    openHandleProvider = { _, _ -> INVALID_HANDLE_VALUE },
                    handleInfoProvider = { _, _ -> error("handle info should not be read when CreateFileW fails") },
                    lastErrorProvider = { ERROR_ACCESS_DENIED.toUInt() },
                )
            }

        assertEquals(FilesystemErrorCode.ACCESS_DENIED, error.code)
        assertEquals(FilesystemOperation.STAT, error.operationKind)
        assertEquals(path, error.path)
    }

    @Test
    fun listFollowsDirectoryLinks() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-junction-")
        try {
            val targetDir = childOf(tempDir, "region-target")
            val linkedDir = childOf(tempDir, "region-link")
            val child = childOf(targetDir, "r.0.0.mca")
            Filesystem.createDirectories(targetDir)
            Filesystem.atomicReplaceBytes(child, "dir-target".encodeToByteArray())
            createWindowsJunction(linkedDir, targetDir)

            val noFollow = Filesystem.stat(linkedDir, followSymlinks = false)
            val follow = Filesystem.stat(linkedDir, followSymlinks = true)
            val listed = Filesystem.list(linkedDir, ListOptions(followSymlinks = true)).map { it.toString() }

            assertTrue(noFollow.isSymbolicLink)
            assertTrue(follow.isDirectory)
            assertEquals(listOf(childOf(linkedDir, "r.0.0.mca").toString()), listed)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun statExposesMountPointReparseTagForJunctions() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-junction-tag-")
        try {
            val targetDir = childOf(tempDir, "region-target")
            val linkedDir = childOf(tempDir, "region-link")
            Filesystem.createDirectories(targetDir)
            createWindowsJunction(linkedDir, targetDir)

            val noFollow = Filesystem.stat(linkedDir, followSymlinks = false)
            val follow = Filesystem.stat(linkedDir, followSymlinks = true)

            assertTrue(noFollow.isSymbolicLink)
            assertEquals(0xA0000003L, noFollow.windowsReparseTag)
            assertTrue(follow.isDirectory)
            assertNull(follow.windowsReparseTag)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun statClassifiesUnsupportedReparseTagsAsOther() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-custom-reparse-")
        try {
            val backingFile = childOf(tempDir, "backing.bin")
            Filesystem.atomicReplaceBytes(backingFile, "metadata".encodeToByteArray())
            val customTag = 0x90000042u
            val metadata =
                windowsStat(
                    path = childOf(tempDir, "custom-reparse"),
                    followSymlinks = false,
                    entryAttributesProvider = { FILE_ATTRIBUTE_REPARSE_POINT.toUInt() },
                    followedAttributesProvider = { FILE_ATTRIBUTE_REPARSE_POINT.toUInt() },
                    openHandleProvider = { _, _ ->
                        CreateFileW(
                            backingFile.toString().replace('/', '\\'),
                            GENERIC_READ,
                            (FILE_SHARE_READ.toLong() or FILE_SHARE_WRITE.toLong() or FILE_SHARE_DELETE.toLong()).toUInt(),
                            null,
                            OPEN_EXISTING.toUInt(),
                            FILE_ATTRIBUTE_NORMAL.toUInt(),
                            null,
                        )
                    },
                    handleInfoProvider = { _, _ ->
                        WindowsHandleInfo(
                            attributes = FILE_ATTRIBUTE_REPARSE_POINT.toUInt(),
                            size = 17L,
                            identity = null,
                            createdAt = null,
                            modifiedAt = null,
                            accessedAt = null,
                            linkCount = 1L,
                            reparseTag = customTag,
                        )
                    },
                )

            assertEquals(EntryType.OTHER, metadata.type)
            assertFalse(metadata.isSymbolicLink)
            assertEquals(customTag.toLong(), metadata.windowsReparseTag)
            assertEquals(17L, metadata.size)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun readLinkReturnsStoredTargetForJunctions() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-readlink-junction-")
        try {
            val targetDir = childOf(tempDir, "region-target")
            val linkedDir = childOf(tempDir, "region-link")
            Filesystem.createDirectories(targetDir)
            createWindowsJunction(linkedDir, targetDir)

            val readTarget = Filesystem.readLink(linkedDir)

            assertEquals(normalizeWindowsPath(targetDir), normalizeWindowsPath(readTarget))
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun copyCanCopyDanglingSymbolicLinkItselfOnWindows() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-copy-dangling-link-")
        try {
            val sourceLink = childOf(tempDir, "source-link.bin")
            val copiedLink = childOf(tempDir, "copied-link.bin")
            val missingTarget = Path("missing-target.bin")
            Filesystem.createSymbolicLink(sourceLink, missingTarget, targetIsDirectory = false)

            val copied =
                Filesystem.copy(
                    source = sourceLink,
                    target = copiedLink,
                    options = CopyOptions(sourceSymlinkPolicy = SymlinkPolicy.CopyLinkItself),
                )

            assertEquals(0L, copied)
            val info = Filesystem.readLinkInfo(copiedLink)
            assertEquals(LinkKind.SYMBOLIC_LINK, info.kind)
            assertEquals(missingTarget, info.target)
            assertTrue(info.isRelative)
            assertEquals(false, info.targetIsDirectoryHint)
            val missing = assertFailsWith<FilesystemException> {
                Filesystem.stat(copiedLink, followSymlinks = true)
            }
            assertEquals(FilesystemErrorCode.NOT_FOUND, missing.code)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun copyCanCopyJunctionItselfWithoutConvertingItToASymlink() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-copy-junction-")
        try {
            val targetDir = childOf(tempDir, "region-target")
            val sourceLink = childOf(tempDir, "region-link")
            val copiedLink = childOf(tempDir, "region-copy")
            Filesystem.createDirectories(targetDir)
            createWindowsJunction(sourceLink, targetDir)

            val copied =
                Filesystem.copy(
                    source = sourceLink,
                    target = copiedLink,
                    options = CopyOptions(sourceSymlinkPolicy = SymlinkPolicy.CopyLinkItself),
                )

            assertEquals(0L, copied)
            val info = Filesystem.readLinkInfo(copiedLink)
            assertEquals(LinkKind.JUNCTION, info.kind)
            assertEquals(true, info.targetIsDirectoryHint)
            assertFalse(info.isRelative)
            assertEquals(normalizeWindowsPath(targetDir), normalizeWindowsPath(info.target))
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun listReportsMissingPathsAsNotFound() {
        val path = Path("C:/windows-list-missing-${Random.nextInt()}/region")

        val error =
            assertFailsWith<FilesystemException> {
                Filesystem.list(path)
            }

        assertEquals(FilesystemErrorCode.NOT_FOUND, error.code)
        assertEquals(FilesystemOperation.LIST, error.operationKind)
        assertEquals(path, error.path)
    }

    @Test
    fun statTreatsTrailingSeparatorDirectoriesAsDirectories() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-trailing-separator-")
        try {
            val regionDir = childOf(tempDir, "region")
            Filesystem.createDirectories(regionDir)

            val metadata = Filesystem.stat(Path("${regionDir.toString()}/"), followSymlinks = true)

            assertTrue(metadata.isDirectory)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun statNormalizesAbsoluteDotDotPathsBeforeApplyingExtendedPrefix() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-normalize-")
        try {
            val regionDir = childOf(tempDir, "region")
            Filesystem.createDirectories(regionDir)

            val dottedPath = Path("${tempDir.toString()}\\missing\\..\\region")
            val metadata = Filesystem.stat(dottedPath, followSymlinks = true)

            assertTrue(metadata.isDirectory)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun atomicReplaceWorksWhenDirectorySyncIsUnsupported() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-")
        try {
            val target = childOf(childOf(tempDir, "DIM0"), "region")
            val file = childOf(target, "r.1.-1.mca")
            Filesystem.atomicReplaceBytes(file, "native-windows".encodeToByteArray())

            val metadata = Filesystem.stat(file)
            assertTrue(metadata.isRegularFile)

            val error =
                assertFailsWith<FilesystemException> {
                    Filesystem.syncDirectory(target)
                }
            assertEquals(FilesystemErrorCode.UNSUPPORTED, error.code)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun atomicReplaceReplacesExistingFileAndLeavesNoTempSiblings() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-replace-")
        try {
            val regionDir = childOf(tempDir, "region")
            val file = childOf(regionDir, "r.9.-4.mca")
            Filesystem.createDirectories(regionDir)

            Filesystem.atomicReplaceBytes(file, "first".encodeToByteArray())
            Filesystem.atomicReplaceBytes(file, "second".encodeToByteArray())

            Filesystem.openReadOnly(file).use { handle ->
                val bytes = ByteArray(6)
                assertEquals(bytes.size, handle.readUpToAt(0L, bytes))
                assertEquals("second", bytes.decodeToString())
            }

            assertEquals(listOf(file.toString()), Filesystem.list(regionDir).map { it.toString() })
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun dataOnlySyncCapabilityDoesNotOverpromiseNtPathAvailability() {
        val capabilities = Filesystem.capabilities()
        assertEquals(CapabilityGuarantee.BEST_EFFORT, capabilities.dataOnlySync)
        assertEquals(CapabilityGuarantee.GUARANTEED, capabilities.atomicReplace)
        assertEquals(ReplaceDurability.NO_DIRECTORY_DURABILITY, capabilities.replaceDurability)
        if (windowsNtDataSyncAvailableForTesting()) {
            assertTrue(windowsNtDataSyncAvailableForTesting())
        }

        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-sync-")
        try {
            val file = childOf(tempDir, "r.7.7.mca")
            Filesystem.openReadWrite(file, create = true).use { handle ->
                val bytes = "native-data-sync".encodeToByteArray()
                assertEquals(bytes.size, handle.writeFullyAt(0L, bytes))
                handle.sync(SyncMode.DATA)
                handle.sync(SyncMode.FULL)
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun metadataPreservationCapabilitiesDescribeNativeWindowsAspects() {
        val capabilities = Filesystem.metadataPreservationCapabilities()

        assertEquals(CapabilityGuarantee.GUARANTEED, capabilities[MetadataPreservationAspect.DOS_ATTRIBUTES])
        assertEquals(CapabilityGuarantee.GUARANTEED, capabilities[MetadataPreservationAspect.LAST_MODIFIED_TIME])
        assertEquals(CapabilityGuarantee.GUARANTEED, capabilities[MetadataPreservationAspect.LAST_ACCESSED_TIME])
        assertEquals(CapabilityGuarantee.GUARANTEED, capabilities[MetadataPreservationAspect.CREATION_TIME])
        assertEquals(CapabilityGuarantee.UNAVAILABLE, capabilities[MetadataPreservationAspect.SECURITY_DESCRIPTOR])
        assertEquals(CapabilityGuarantee.UNAVAILABLE, capabilities[MetadataPreservationAspect.ACL])
        assertEquals(CapabilityGuarantee.UNAVAILABLE, capabilities[MetadataPreservationAspect.WINDOWS_REPARSE_METADATA])
        assertTrue(MetadataPreservationAspect.DOS_ATTRIBUTES in capabilities.guaranteed)
        assertFalse(MetadataPreservationAspect.SECURITY_DESCRIPTOR in capabilities.available)
    }

    @Test
    fun windowsDisableEnvParsingIsNotInverted() {
        assertFalse(windowsEnvDisabledValueForTesting(null))
        assertFalse(windowsEnvDisabledValueForTesting(""))
        assertTrue(windowsEnvDisabledValueForTesting("1"))
        assertTrue(windowsEnvDisabledValueForTesting(" true "))
        assertTrue(windowsEnvDisabledValueForTesting("enabled"))
        assertTrue(windowsEnvDisabledValueForTesting("yes"))
        assertFalse(windowsEnvDisabledValueForTesting("0"))
        assertFalse(windowsEnvDisabledValueForTesting("false"))
        assertFalse(windowsEnvDisabledValueForTesting("disabled"))
        assertFalse(windowsEnvDisabledValueForTesting("off"))
    }

    @Test
    fun mappedWindowsAndHolePunchAreExplicit() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-map-")
        try {
            val file = childOf(tempDir, "r.2.3.mca")
            val payload = "windows-native-mapped".repeat(16).encodeToByteArray()

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(16_384L)

                handle.mapReadWrite(offset = 4_096L, length = 4_096L).use { region ->
                    val window = region.window(offset = 128L, length = payload.size.toLong())
                    assertEquals(payload.size, window.writeFrom(payload))
                    region.sync()

                    val roundTrip = ByteArray(payload.size)
                    assertEquals(payload.size, window.readInto(roundTrip))
                    assertContentEquals(payload, roundTrip)
                }

                when (handle.punchHole(4_224L, 512L)) {
                    HolePunchResult.PUNCHED -> {
                        val zeroed = ByteArray(512)
                        assertEquals(zeroed.size, handle.readUpToAt(4_224L, zeroed))
                        assertContentEquals(ByteArray(zeroed.size), zeroed)
                    }
                    HolePunchResult.UNSUPPORTED -> assertEquals(CapabilityGuarantee.BEST_EFFORT, Filesystem.capabilities().holePunching)
                    HolePunchResult.ZEROED_ONLY -> {
                        val zeroed = ByteArray(512)
                        assertEquals(zeroed.size, handle.readUpToAt(4_224L, zeroed))
                        assertContentEquals(ByteArray(zeroed.size), zeroed)
                    }
                }
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun mappedWindowsBecomeInvalidAfterRegionClose() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-map-lifecycle-")
        try {
            val file = childOf(tempDir, "r.4.5.mca")

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(8_192L)
                val region = handle.mapReadWrite(offset = 0L, length = 4_096L)
                val window = region.window(offset = 128L, length = 64L)
                region.close()

                val regionReadError = assertFailsWith<FilesystemException> { region.getByte(0L) }
                assertEquals(FilesystemErrorCode.IO, regionReadError.code)
                assertEquals(FilesystemOperation.CLOSED, regionReadError.operationKind)

                val windowReadError = assertFailsWith<FilesystemException> { window.getByte(0L) }
                assertEquals(FilesystemErrorCode.IO, windowReadError.code)
                assertEquals(FilesystemOperation.CLOSED, windowReadError.operationKind)

                val regionPointerError = assertFailsWith<FilesystemException> { region.pointer(0L) }
                assertEquals(FilesystemErrorCode.IO, regionPointerError.code)
                assertEquals(FilesystemOperation.CLOSED, regionPointerError.operationKind)

                val windowPointerError = assertFailsWith<FilesystemException> { window.pointer(0L) }
                assertEquals(FilesystemErrorCode.IO, windowPointerError.code)
                assertEquals(FilesystemOperation.CLOSED, windowPointerError.operationKind)
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun statExposesDosMetadataAndLinkCount() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-metadata-")
        try {
            val file = childOf(tempDir, "region.bin")
            Filesystem.atomicReplaceBytes(file, "metadata".encodeToByteArray())

            val metadata = Filesystem.stat(file)

            assertTrue(metadata.isRegularFile)
            assertNotNull(metadata.createdAt)
            assertNotNull(metadata.modifiedAt)
            assertNotNull(metadata.accessedAt)
            assertNotNull(metadata.dosAttributes)
            assertNotNull(metadata.linkCount)
            assertTrue(assertNotNull(metadata.linkCount) >= 1L)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun setTimestampsAndDosAttributesUpdateWindowsMetadata() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-metadata-setters-")
        try {
            val file = childOf(tempDir, "region.bin")
            val expectedCreatedAt = Instant.fromEpochMilliseconds(1_700_000_888_000L)
            val expectedModifiedAt = Instant.fromEpochMilliseconds(1_700_000_999_000L)
            val expectedAccessedAt = Instant.fromEpochMilliseconds(1_700_001_111_000L)

            Filesystem.atomicReplaceBytes(file, "metadata".encodeToByteArray())
            Filesystem.setTimestamps(
                file,
                FileTimestampUpdate(
                    createdAt = expectedCreatedAt,
                    modifiedAt = expectedModifiedAt,
                    accessedAt = expectedAccessedAt,
                ),
            )

            val initial = assertNotNull(Filesystem.stat(file).dosAttributes)
            val updated = initial.copy(hidden = !initial.hidden)
            Filesystem.setDosAttributes(file, updated)

            val metadata = Filesystem.stat(file)

            assertEquals(expectedCreatedAt, metadata.createdAt)
            assertEquals(expectedModifiedAt, metadata.modifiedAt)
            assertEquals(expectedAccessedAt, metadata.accessedAt)
            assertEquals(updated, metadata.dosAttributes)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun setTimestampsUpdatesWindowsDirectoryMetadata() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-directory-timestamps-")
        try {
            val directory = childOf(tempDir, "region")
            val expectedModifiedAt = Instant.fromEpochMilliseconds(1_700_001_555_000L)

            Filesystem.createDirectories(directory)
            Filesystem.setTimestamps(
                directory,
                FileTimestampUpdate(modifiedAt = expectedModifiedAt),
            )

            val metadata = Filesystem.stat(directory)

            assertTrue(metadata.isDirectory)
            assertEquals(expectedModifiedAt, metadata.modifiedAt)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun replaceTreePreservesDirectoryMetadataAndCountsDirectoryEntries() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-replace-tree-directory-metadata-")
        try {
            val source = childOf(tempDir, "source")
            val sourceNested = childOf(source, "nested")
            val target = childOf(tempDir, "target")
            val targetNested = childOf(target, "nested")
            val sourceRootModifiedAt = Instant.fromEpochMilliseconds(1_700_002_555_000L)
            val sourceNestedModifiedAt = Instant.fromEpochMilliseconds(1_700_002_666_000L)

            Filesystem.createDirectories(sourceNested)
            Filesystem.createDirectories(targetNested)
            Filesystem.writeAllBytes(childOf(sourceNested, "fresh.txt"), "fresh".encodeToByteArray())
            Filesystem.writeAllBytes(childOf(targetNested, "fresh.txt"), "stale".encodeToByteArray())
            Filesystem.writeAllBytes(childOf(target, "extra.txt"), "extra".encodeToByteArray())
            Filesystem.setTimestamps(sourceNested, FileTimestampUpdate(modifiedAt = sourceNestedModifiedAt))
            Filesystem.setTimestamps(source, FileTimestampUpdate(modifiedAt = sourceRootModifiedAt))

            val result =
                Filesystem.replaceTree(
                    source,
                    target,
                    TreeTransferOptions(
                        metadataPreservation =
                            MetadataPreservationProfile(
                                MetadataPreservationAspect.LAST_MODIFIED_TIME,
                            ),
                    ),
                )

            assertEquals("fresh", Filesystem.readAllBytes(childOf(targetNested, "fresh.txt")).decodeToString())
            assertFalse(Filesystem.exists(childOf(target, "extra.txt")))
            assertEquals(sourceRootModifiedAt, Filesystem.stat(target).modifiedAt)
            assertEquals(sourceNestedModifiedAt, Filesystem.stat(targetNested).modifiedAt)
            assertEquals(3L, result.metadataRequestedEntries)
            assertEquals(3L, result.metadataFullyAppliedEntries)
            assertEquals(0L, result.metadataPartiallyAppliedEntries)
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun setDosAttributesHonorsFollowSymlinksOnWindows() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-dos-follow-")
        try {
            val target = childOf(tempDir, "target.bin")
            val link = childOf(tempDir, "target-link.bin")
            Filesystem.atomicReplaceBytes(target, "metadata".encodeToByteArray())
            if (!createWindowsFileSymlink(link, target)) {
                return
            }

            val targetInitial = assertNotNull(Filesystem.stat(target).dosAttributes)
            val linkInitial = assertNotNull(Filesystem.stat(link, followSymlinks = false).dosAttributes)
            val linkUpdated = linkInitial.copy(hidden = !linkInitial.hidden, archive = !linkInitial.archive)
            val targetUpdated = targetInitial.copy(hidden = linkUpdated.hidden, archive = !targetInitial.archive)

            Filesystem.setDosAttributes(link, linkUpdated, followSymlinks = false)
            assertEquals(linkUpdated, assertNotNull(Filesystem.stat(link, followSymlinks = false).dosAttributes))
            assertEquals(targetInitial, assertNotNull(Filesystem.stat(target).dosAttributes))

            Filesystem.setDosAttributes(link, targetUpdated, followSymlinks = true)

            assertEquals(targetUpdated, assertNotNull(Filesystem.stat(target).dosAttributes))
            assertEquals(linkUpdated, assertNotNull(Filesystem.stat(link, followSymlinks = false).dosAttributes))
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun tempApisCreateEntriesWithRequestedAffixes() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-temp-affixes-")
        try {
            val file = Filesystem.createTempFile(tempDir, prefix = "region-", suffix = ".tmp")
            val directory = Filesystem.createTempDirectory(tempDir, prefix = "dimension-", suffix = ".cache")

            assertTrue(Filesystem.stat(file).isRegularFile)
            assertTrue(Filesystem.stat(directory).isDirectory)
            assertTrue(fileNameOf(file).startsWith("region-"))
            assertTrue(fileNameOf(file).endsWith(".tmp"))
            assertTrue(fileNameOf(directory).startsWith("dimension-"))
            assertTrue(fileNameOf(directory).endsWith(".cache"))

            PlatformFilesystem.createAtomicReplaceTempFile(tempDir, "swap-", ".tmp", CreationAttributes.NONE).use { tempFile ->
                assertTrue(fileNameOf(tempFile.path).startsWith("swap-"))
                assertTrue(fileNameOf(tempFile.path).endsWith(".tmp"))
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun mappedRegionSyncStillWorksAfterParentHandleClose() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-map-sync-ownership-")
        try {
            val file = childOf(tempDir, "r.5.6.mca")
            val handle = Filesystem.openReadWrite(file, create = true)
            try {
                handle.preallocate(8_192L)
                val region = handle.mapReadWrite(offset = 0L, length = 4_096L)
                try {
                    handle.close()
                    region.setByte(512L, 0x5a)
                    region.sync()
                } finally {
                    region.close()
                }
            } finally {
                runCatching { handle.close() }
            }

            Filesystem.openReadOnly(file).use { verify ->
                val readBack = ByteArray(1)
                assertEquals(1, verify.readUpToAt(512L, readBack))
                assertEquals(0x5a.toByte(), readBack[0])
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun singleSegmentMappedRegionCloseReleasesWindowsHandles() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-map-close-single-")
        try {
            val file = childOf(tempDir, "r.7.8.mca")
            val handle = Filesystem.openReadWrite(file, create = true)
            try {
                handle.preallocate(8_192L)
                val region = handle.mapReadWrite(offset = 0L, length = 4_096L)
                try {
                    handle.close()
                    assertFalse(canOpenWindowsFileExclusively(file))
                    region.close()
                    assertTrue(canOpenWindowsFileExclusively(file))
                } finally {
                    runCatching { region.close() }
                }
            } finally {
                runCatching { handle.close() }
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun mapRejectsReadOnlyPastEofRejectsPrivatePastEofAndGrowsReadWrite() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-map-contract-")
        try {
            val file = childOf(tempDir, "r.9.10.mca")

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
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun segmentedMappingsSupportCrossChunkWindowsAndPointers() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-segmented-")
        try {
            val file = childOf(tempDir, "r.15.16.mca")
            val payload = "segmented-windows-window".repeat(8).encodeToByteArray()
            val directPayload = "windows-second-segment".encodeToByteArray()
            val maxSegmentLength = windowsCompositeSegmentLengthForTesting()
            val regionLength = maxSegmentLength * 3
            val windowOffset = maxSegmentLength - 196L
            val windowLength = 640L
            val payloadOffset = windowOffset + 32L
            val lastOffset = windowOffset + windowLength - 1L
            val directOffset = maxSegmentLength + 128L
            val typedWindowOffset = (maxSegmentLength * 2) - 8L
            val typedRegionOffset = maxSegmentLength * 2

            Filesystem.openReadWrite(file, create = true).use { handle ->
                handle.preallocate(regionLength)

                mapWindowsForTesting(
                    handle = handle,
                    offset = 0L,
                    length = regionLength,
                    mode = MemoryMapMode.READ_WRITE,
                    maxSegmentLength = maxSegmentLength,
                ).use { region ->
                    val window = region.window(offset = windowOffset, length = windowLength)
                    window[0] = 0x41
                    assertEquals(0x41.toByte(), window[0])
                    assertEquals(payload.size, window.writeFrom(payload, destinationOffset = 32))
                    window[window.length.toInt() - 1] = 0x42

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

            Filesystem.openReadOnly(file).use { handle ->
                val first = ByteArray(1)
                assertEquals(1, handle.readUpToAt(windowOffset, first))
                assertEquals(0x41.toByte(), first[0])

                val payloadRead = ByteArray(payload.size)
                assertEquals(payload.size, handle.readUpToAt(payloadOffset, payloadRead))
                assertContentEquals(payload, payloadRead)

                val last = ByteArray(1)
                assertEquals(1, handle.readUpToAt(lastOffset, last))
                assertEquals(0x42.toByte(), last[0])

                val directRead = ByteArray(directPayload.size)
                assertEquals(directPayload.size, handle.readUpToAt(directOffset, directRead))
                assertContentEquals(directPayload, directRead)

                val typedRead = ByteArray(4)
                assertEquals(typedRead.size, handle.readUpToAt(typedWindowOffset + 2L, typedRead))
                assertContentEquals(byteArrayOf(0x0d, 0x0c, 0x0b, 0x0a), typedRead)
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }

    @Test
    fun compositeMappedRegionCloseReleasesAllWindowsHandles() {
        val tempDir = createWindowsTempDirectory("kotlin-filesystem-win-native-map-close-composite-")
        try {
            val file = childOf(tempDir, "r.17.18.mca")
            val handle = Filesystem.openReadWrite(file, create = true)
            val maxSegmentLength = windowsCompositeSegmentLengthForTesting()
            try {
                handle.preallocate(maxSegmentLength * 3)
                val region =
                    mapWindowsForTesting(
                        handle = handle,
                        offset = 0L,
                        length = maxSegmentLength * 3,
                        mode = MemoryMapMode.READ_WRITE,
                        maxSegmentLength = maxSegmentLength,
                    )
                try {
                    handle.close()
                    assertFalse(canOpenWindowsFileExclusively(file))
                    region.close()
                    assertTrue(canOpenWindowsFileExclusively(file))
                } finally {
                    runCatching { region.close() }
                }
            } finally {
                runCatching { handle.close() }
            }
        } finally {
            Filesystem.delete(tempDir, recursive = true, ignoreMissing = true)
        }
    }
}

private fun canOpenWindowsFileExclusively(path: Path): Boolean =
    memScoped {
        val handle =
            CreateFileW(
                path.toString().replace('/', '\\'),
                GENERIC_READ,
                0u,
                null,
                OPEN_EXISTING.toUInt(),
                FILE_ATTRIBUTE_NORMAL.toUInt(),
                null,
            )
        if (handle == null || handle == INVALID_HANDLE_VALUE) {
            return@memScoped false
        }
        try {
            true
        } finally {
            CloseHandle(handle)
        }
    }

private fun createWindowsFileSymlink(
    link: Path,
    target: Path,
): Boolean {
    val linkPath = link.toString().replace('/', '\\')
    val targetPath = target.toString().replace('/', '\\')
    val cmdMklink = """cmd /c mklink "$linkPath" "$targetPath" >NUL"""
    if (system(cmdMklink) == 0) {
        return true
    }
    val ps =
        """powershell -NoProfile -Command "New-Item -ItemType SymbolicLink -Path '$linkPath' -Target '$targetPath' | Out-Null""""
    return system(ps) == 0
}

private fun symbolicLinkReparseBuffer(target: String): ByteArray {
    val targetBytes = utf16leBytes(target)
    val pathBufferOffset = 20
    val buffer = ByteArray(pathBufferOffset + targetBytes.size)
    writeUIntLe(buffer, 0, 0xA000000Cu)
    writeUShortLe(buffer, 4, (buffer.size - 8).toUShort())
    writeUShortLe(buffer, 8, 0u)
    writeUShortLe(buffer, 10, targetBytes.size.toUShort())
    writeUShortLe(buffer, 12, 0u)
    writeUShortLe(buffer, 14, targetBytes.size.toUShort())
    writeUIntLe(buffer, 16, 1u)
    targetBytes.copyInto(buffer, destinationOffset = pathBufferOffset)
    return buffer
}

private fun mountPointReparseBuffer(target: String): ByteArray {
    val targetBytes = utf16leBytes(target)
    val pathBufferOffset = 16
    val buffer = ByteArray(pathBufferOffset + targetBytes.size)
    writeUIntLe(buffer, 0, 0xA0000003u)
    writeUShortLe(buffer, 4, (buffer.size - 8).toUShort())
    writeUShortLe(buffer, 8, 0u)
    writeUShortLe(buffer, 10, targetBytes.size.toUShort())
    writeUShortLe(buffer, 12, 0u)
    writeUShortLe(buffer, 14, targetBytes.size.toUShort())
    targetBytes.copyInto(buffer, destinationOffset = pathBufferOffset)
    return buffer
}

private fun utf16leBytes(value: String): ByteArray {
    val bytes = ByteArray(value.length * 2)
    value.forEachIndexed { index, ch ->
        val code = ch.code
        bytes[index * 2] = (code and 0xff).toByte()
        bytes[(index * 2) + 1] = ((code ushr 8) and 0xff).toByte()
    }
    return bytes
}

private fun writeUShortLe(
    buffer: ByteArray,
    offset: Int,
    value: UShort,
) {
    val code = value.toInt()
    buffer[offset] = (code and 0xff).toByte()
    buffer[offset + 1] = ((code ushr 8) and 0xff).toByte()
}

private fun writeUIntLe(
    buffer: ByteArray,
    offset: Int,
    value: UInt,
) {
    val code = value.toLong()
    buffer[offset] = (code and 0xff).toByte()
    buffer[offset + 1] = ((code ushr 8) and 0xff).toByte()
    buffer[offset + 2] = ((code ushr 16) and 0xff).toByte()
    buffer[offset + 3] = ((code ushr 24) and 0xff).toByte()
}

private fun normalizeWindowsPath(path: Path): String = normalizeWindowsPathString(path.toString())

private fun normalizeWindowsPathString(path: String): String = path.replace('\\', '/').trimEnd('/')

private fun createWindowsJunction(
    link: Path,
    target: Path,
) {
    val cmd = """cmd /c mklink /J "${link.toString().replace('/', '\\')}" "${target.toString().replace('/', '\\')}" >NUL"""
    check(system(cmd) == 0) { "Failed to create junction $link -> $target" }
}

private fun createWindowsTempDirectory(prefix: String): Path {
    val base =
        getenv("TEMP")?.toKString()?.ifEmpty { "C:/Windows/Temp" }
            ?: "C:/Windows/Temp"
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

private fun setWindowsFileTimes(
    path: Path,
    instant: Instant,
) = memScoped {
    val handle =
        CreateFileW(
            path.toString().replace('/', '\\'),
            FILE_WRITE_ATTRIBUTES.toUInt(),
            (FILE_SHARE_READ.toLong() or FILE_SHARE_WRITE.toLong() or FILE_SHARE_DELETE.toLong()).toUInt(),
            null,
            OPEN_EXISTING.toUInt(),
            FILE_ATTRIBUTE_NORMAL.toUInt(),
            null,
        )
    check(handle != null && handle != INVALID_HANDLE_VALUE) { "Failed to open $path for SetFileTime" }
    try {
        val raw = (instant.toEpochMilliseconds() * 10_000L) + 116444736000000000L
        val fileTime = alloc<FILETIME>()
        fileTime.dwLowDateTime = (raw and 0xffff_ffffL).toUInt()
        fileTime.dwHighDateTime = ((raw ushr 32) and 0xffff_ffffL).toUInt()
        check(SetFileTime(handle, fileTime.ptr, fileTime.ptr, fileTime.ptr) != 0) { "SetFileTime failed for $path" }
    } finally {
        CloseHandle(handle)
    }
}

package one.wabbit.filesystem

import java.nio.ByteBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock as JvmChannelLock
import java.nio.channels.OverlappingFileLockException
import java.nio.channels.NonReadableChannelException
import java.nio.channels.NonWritableChannelException
import java.nio.file.CopyOption
import java.nio.file.OpenOption
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException as JvmPathException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.Paths
import java.nio.file.SecureDirectoryStream
import java.nio.file.DirectoryStream
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryFlag
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.DosFileAttributeView
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.FileOwnerAttributeView
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.GroupPrincipal
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserDefinedFileAttributeView
import java.nio.file.attribute.UserPrincipal
import java.nio.channels.ClosedChannelException
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.security.SecureRandom
import kotlinx.io.files.Path
import kotlin.time.Instant

private const val JVM_FAST_COPY_CHUNK_SIZE: Long = 1L shl 30

fun FilesystemProvider.importReadableFileChannel(
    path: Path,
    channel: FileChannel,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): ReadableFileHandle = importJvmReadableFileChannel(path, channel, ownership)

fun FilesystemProvider.importWritableFileChannel(
    path: Path,
    channel: FileChannel,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): WritableFileHandle = importJvmWritableFileChannel(path, channel, ownership)

fun FilesystemProvider.importFileChannel(
    path: Path,
    channel: FileChannel,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): FileHandle = importJvmFileChannel(path, channel, ownership)

fun FilesystemProvider.importAtomicAppendFileChannel(
    path: Path,
    channel: FileChannel,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
    unsafe: Boolean = false,
): AtomicAppendingFileHandle = importJvmAtomicAppendFileChannel(path, channel, ownership, unsafe)

fun FilesystemProvider.importAssumedAtomicAppendFileChannelUnsafe(
    path: Path,
    channel: FileChannel,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): AtomicAppendingFileHandle = importJvmAtomicAppendFileChannel(path, channel, ownership, unsafe = true)

fun Filesystem.importReadableFileChannel(
    path: Path,
    channel: FileChannel,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): ReadableFileHandle = importJvmReadableFileChannel(path, channel, ownership)

fun Filesystem.importWritableFileChannel(
    path: Path,
    channel: FileChannel,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): WritableFileHandle = importJvmWritableFileChannel(path, channel, ownership)

fun Filesystem.importFileChannel(
    path: Path,
    channel: FileChannel,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): FileHandle = importJvmFileChannel(path, channel, ownership)

fun Filesystem.importAtomicAppendFileChannel(
    path: Path,
    channel: FileChannel,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
    unsafe: Boolean = false,
): AtomicAppendingFileHandle = importJvmAtomicAppendFileChannel(path, channel, ownership, unsafe)

fun Filesystem.importAssumedAtomicAppendFileChannelUnsafe(
    path: Path,
    channel: FileChannel,
    ownership: HandleImportOwnership = HandleImportOwnership.TAKE_OWNERSHIP,
): AtomicAppendingFileHandle = importJvmAtomicAppendFileChannel(path, channel, ownership, unsafe = true)

fun OpenFileHandle.borrowFileChannel(): FileChannel =
    jvmFileChannelOf(this)
        ?: throw FilesystemException(
            "Open handle is not backed by a FileChannel: $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = FilesystemOperation.FILE_CHANNEL.tag(),
        )

fun OpenFileHandle.duplicateFileChannel(): FileChannel =
    throw FilesystemException(
        "JVM FileChannel duplication is not exposed by the standard runtime API for $path",
        path = path,
        code = FilesystemErrorCode.UNSUPPORTED,
        operation = FilesystemOperation.FILE_CHANNEL.tag(),
    )

internal class JvmFilesystemDelegate(
    private val capabilities: FilesystemCapabilities,
    private val metadataPreservationCapabilities: MetadataPreservationCapabilities = desktopJvmMetadataPreservationCapabilities(),
) {
    fun capabilities(): FilesystemCapabilities = capabilities

    fun metadataPreservationCapabilities(): MetadataPreservationCapabilities = metadataPreservationCapabilities

    fun tempDirectory(): Path = Path(Paths.get(System.getProperty("java.io.tmpdir")).normalize().toString())

    internal fun openDirectoryListingStream(path: Path): DirectoryStream<java.nio.file.Path> = Files.newDirectoryStream(nioPathOf(path))

    fun openDirectory(
        path: Path,
        followSymlinks: Boolean,
    ): DirectoryHandle {
        val metadata = stat(path, followSymlinks)
        when {
            !followSymlinks && metadata.isSymbolicLink ->
                throw FilesystemException(
                    "Path is a symbolic link and followSymlinks=false: $path",
                    path = path,
                    code = FilesystemErrorCode.INVALID_ARGUMENT,
                    operation = FilesystemOperation.OPEN_DIRECTORY.tag(),
                )
            !metadata.isDirectory ->
                throw FilesystemException(
                    "Path is not a directory: $path",
                    path = path,
                    code = FilesystemErrorCode.NOT_DIRECTORY,
                    operation = FilesystemOperation.OPEN_DIRECTORY.tag(),
                )
        }

        val secureStream =
            try {
                val stream = Files.newDirectoryStream(nioPathOf(path))
                if (stream is SecureDirectoryStream<java.nio.file.Path>) {
                    stream
                } else {
                    stream.close()
                    null
                }
            } catch (e: Exception) {
                throw jvmFilesystemException(FilesystemOperation.OPEN_DIRECTORY, path, e)
            }

        val listingStreamOpener =
            if (secureStream != null) {
                { secureStream.newDirectoryStream(Paths.get(".")) }
            } else {
                { openDirectoryListingStream(path) }
            }

        return JvmDirectoryHandle(
            path = path,
            delegate = this,
            secureStream = secureStream,
            anchorFollowSymlinks = followSymlinks,
            openedMetadata = metadata,
            listingStreamOpener = listingStreamOpener,
        )
    }

    fun open(
        path: Path,
        options: OpenOptions,
    ): FileHandle {
        val operation = FilesystemOperation.OPEN
        try {
            val creationFileAttributes = jvmCreationFileAttributes(path, options.creationAttributes, operation)
            val openOptions: Set<OpenOption> =
                buildSet {
                    when (options.accessMode) {
                        AccessMode.READ_ONLY -> add(StandardOpenOption.READ)
                        AccessMode.WRITE_ONLY -> add(StandardOpenOption.WRITE)
                        AccessMode.READ_WRITE -> {
                            add(StandardOpenOption.READ)
                            add(StandardOpenOption.WRITE)
                        }
                    }
                    when (options.createDisposition) {
                        CreateDisposition.OPEN_EXISTING -> Unit
                        CreateDisposition.OPEN_OR_CREATE -> add(StandardOpenOption.CREATE)
                        CreateDisposition.CREATE_NEW -> add(StandardOpenOption.CREATE_NEW)
                        CreateDisposition.TRUNCATE_EXISTING -> add(StandardOpenOption.TRUNCATE_EXISTING)
                        CreateDisposition.CREATE_OR_TRUNCATE -> {
                            add(StandardOpenOption.CREATE)
                            add(StandardOpenOption.TRUNCATE_EXISTING)
                        }
                    }
                    if (!options.followSymlinks) add(LinkOption.NOFOLLOW_LINKS)
                }

            val channel =
                if (creationFileAttributes.isEmpty()) {
                    FileChannel.open(nioPathOf(path), openOptions)
                } else {
                    FileChannel.open(nioPathOf(path), openOptions, *creationFileAttributes)
                }
            return validateOpenedJvmHandle(path, options, channel, operation)
        } catch (e: FilesystemException) {
            throw e
        } catch (e: Exception) {
            throw classifyJvmOpenException(path, options, e, operation)
        }
    }

    fun openAtomicAppend(
        path: Path,
        create: Boolean,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes,
    ): AtomicAppendingFileHandle {
        val operation = FilesystemOperation.OPEN_ATOMIC_APPEND
        try {
            val creationFileAttributes = jvmCreationFileAttributes(path, creationAttributes, operation)
            val openOptions: Set<OpenOption> =
                buildSet {
                    add(StandardOpenOption.WRITE)
                    add(StandardOpenOption.APPEND)
                    if (create) add(StandardOpenOption.CREATE)
                    if (!followSymlinks) add(LinkOption.NOFOLLOW_LINKS)
                }

            val channel =
                if (creationFileAttributes.isEmpty()) {
                    FileChannel.open(nioPathOf(path), openOptions)
                } else {
                    FileChannel.open(nioPathOf(path), openOptions, *creationFileAttributes)
                }
            validateJvmOpenMetadata(path, followSymlinks, operation, close = channel::close)
            return JvmAtomicAppendingFileHandle(path, channel)
        } catch (e: FilesystemException) {
            throw e
        } catch (e: Exception) {
            throw classifyJvmOpenException(
                path,
                OpenOptions.writeOnly(
                    createDisposition = if (create) CreateDisposition.OPEN_OR_CREATE else CreateDisposition.OPEN_EXISTING,
                    followSymlinks = followSymlinks,
                    creationAttributes = creationAttributes,
                ),
                e,
                operation,
            )
        }
    }

    fun stat(
        path: Path,
        followSymlinks: Boolean,
    ): FileMetadata {
        return try {
            val attributes =
                Files.readAttributes(
                    nioPathOf(path),
                    BasicFileAttributes::class.java,
                    *linkOptions(followSymlinks),
                )
            attributes.toFileMetadata(path, followSymlinks = followSymlinks)
                .withJvmMetadataDetails(path, followSymlinks)
        } catch (e: Exception) {
            if (isMissingStatException(e)) {
                throw FilesystemException(
                    "Path does not exist: $path",
                    path = path,
                    code = FilesystemErrorCode.NOT_FOUND,
                    operation = FilesystemOperation.STAT.tag(),
                )
            }
            throw jvmFilesystemException(FilesystemOperation.STAT, path, e)
        }
    }

    fun setTimestamps(
        path: Path,
        update: FileTimestampUpdate,
        followSymlinks: Boolean,
    ) {
        if (update.isEmpty) {
            return
        }
        jvmFilesystem(path, FilesystemOperation.SET_TIMESTAMPS) {
            val view =
                Files.getFileAttributeView(
                    nioPathOf(path),
                    BasicFileAttributeView::class.java,
                    *linkOptions(followSymlinks),
                ) ?: throw FilesystemException(
                    "Timestamp updates are not supported for $path",
                    path = path,
                    code = FilesystemErrorCode.UNSUPPORTED,
                    operation = FilesystemOperation.SET_TIMESTAMPS.tag(),
                )
            view.setTimes(
                update.modifiedAt?.toFileTime(),
                update.accessedAt?.toFileTime(),
                update.createdAt?.toFileTime(),
            )
        }
    }

    fun setPosixPermissions(
        path: Path,
        permissions: PosixPermissions,
        followSymlinks: Boolean,
    ) {
        jvmFilesystem(path, FilesystemOperation.SET_POSIX_PERMISSIONS) {
            val view =
                Files.getFileAttributeView(
                    nioPathOf(path),
                    PosixFileAttributeView::class.java,
                    *linkOptions(followSymlinks),
                ) ?: throw FilesystemException(
                    "POSIX permissions are not supported for $path",
                    path = path,
                    code = FilesystemErrorCode.UNSUPPORTED,
                    operation = FilesystemOperation.SET_POSIX_PERMISSIONS.tag(),
                )
            view.setPermissions(jvmPosixPermissions(permissions.modeBits))
        }
    }

    fun setDosAttributes(
        path: Path,
        attributes: DosFileAttributes,
        followSymlinks: Boolean,
    ) {
        jvmFilesystem(path, FilesystemOperation.SET_DOS_ATTRIBUTES) {
            val view =
                Files.getFileAttributeView(
                    nioPathOf(path),
                    DosFileAttributeView::class.java,
                    *linkOptions(followSymlinks),
                ) ?: throw FilesystemException(
                    "DOS attributes are not supported for $path",
                    path = path,
                    code = FilesystemErrorCode.UNSUPPORTED,
                    operation = FilesystemOperation.SET_DOS_ATTRIBUTES.tag(),
                )
            view.setReadOnly(attributes.readOnly)
            view.setHidden(attributes.hidden)
            view.setSystem(attributes.system)
            view.setArchive(attributes.archive)
        }
    }

    fun setOwner(
        path: Path,
        owner: FileOwner,
        followSymlinks: Boolean,
    ) {
        jvmFilesystem(path, FilesystemOperation.SET_OWNER, operationDetail = "set-owner") {
            val nioPath = nioPathOf(path)
            val linkOptions = linkOptions(followSymlinks)
            when (val id = owner.id) {
                is Uid -> {
                    Files.setAttribute(nioPath, "unix:uid", jvmUnixIdAttributeValue(path, id), *linkOptions)
                    return@jvmFilesystem
                }
                null -> Unit
                else -> {
                    throw FilesystemException(
                        "Owner updates require a POSIX uid or resolvable principal name for $path",
                        path = path,
                        code = FilesystemErrorCode.UNSUPPORTED,
                        operationKind = FilesystemOperation.SET_OWNER,
                        operationDetail = "set-owner",
                    )
                }
            }

            val ownerName = owner.name ?: throw FilesystemException(
                "Owner updates require a resolvable principal name or POSIX uid for $path",
                path = path,
                code = FilesystemErrorCode.UNSUPPORTED,
                operationKind = FilesystemOperation.SET_OWNER,
                operationDetail = "set-owner",
            )
            val lookup = nioPath.fileSystem.userPrincipalLookupService
            val principal = lookup.lookupPrincipalByName(ownerName)
            val view =
                Files.getFileAttributeView(
                    nioPath,
                    FileOwnerAttributeView::class.java,
                    *linkOptions,
                ) ?: throw FilesystemException(
                    "Owner updates are not supported for $path",
                    path = path,
                    code = FilesystemErrorCode.UNSUPPORTED,
                    operationKind = FilesystemOperation.SET_OWNER,
                    operationDetail = "set-owner",
                )
            view.setOwner(principal)
        }
    }

    fun setGroup(
        path: Path,
        group: FileGroup,
        followSymlinks: Boolean,
    ) {
        jvmFilesystem(path, FilesystemOperation.SET_GROUP, operationDetail = "set-group") {
            val nioPath = nioPathOf(path)
            val linkOptions = linkOptions(followSymlinks)
            when (val id = group.id) {
                is Gid -> {
                    Files.setAttribute(nioPath, "unix:gid", jvmUnixIdAttributeValue(path, id), *linkOptions)
                    return@jvmFilesystem
                }
                null -> Unit
                else -> {
                    throw FilesystemException(
                        "Group updates require a POSIX gid or resolvable principal name for $path",
                        path = path,
                        code = FilesystemErrorCode.UNSUPPORTED,
                        operationKind = FilesystemOperation.SET_GROUP,
                        operationDetail = "set-group",
                    )
                }
            }

            val groupName = group.name ?: throw FilesystemException(
                "Group updates require a resolvable principal name or POSIX gid for $path",
                path = path,
                code = FilesystemErrorCode.UNSUPPORTED,
                operationKind = FilesystemOperation.SET_GROUP,
                operationDetail = "set-group",
            )
            val lookup = nioPath.fileSystem.userPrincipalLookupService
            val principal = lookup.lookupPrincipalByGroupName(groupName)
            val view =
                Files.getFileAttributeView(
                    nioPath,
                    PosixFileAttributeView::class.java,
                    *linkOptions,
                ) ?: throw FilesystemException(
                    "Group updates are not supported for $path",
                    path = path,
                    code = FilesystemErrorCode.UNSUPPORTED,
                    operationKind = FilesystemOperation.SET_GROUP,
                    operationDetail = "set-group",
                )
            view.setGroup(principal)
        }
    }

    fun acl(
        path: Path,
        followSymlinks: Boolean,
    ): FileAcl =
        jvmFilesystem(path, FilesystemOperation.GET_ACL, operationDetail = "get-acl") {
            val view =
                Files.getFileAttributeView(
                    nioPathOf(path),
                    AclFileAttributeView::class.java,
                    *linkOptions(followSymlinks),
                ) ?: throw FilesystemException(
                    "ACL queries are not supported for $path",
                    path = path,
                    code = FilesystemErrorCode.UNSUPPORTED,
                    operationKind = FilesystemOperation.GET_ACL,
                    operationDetail = "get-acl",
                )
            FileAcl(view.acl.map(::jvmAclEntry))
        }

    fun setAcl(
        path: Path,
        acl: FileAcl,
        followSymlinks: Boolean,
    ) {
        jvmFilesystem(path, FilesystemOperation.SET_ACL, operationDetail = "set-acl") {
            val nioPath = nioPathOf(path)
            val lookup = nioPath.fileSystem.userPrincipalLookupService
            val view =
                Files.getFileAttributeView(
                    nioPath,
                    AclFileAttributeView::class.java,
                    *linkOptions(followSymlinks),
                ) ?: throw FilesystemException(
                    "ACL updates are not supported for $path",
                    path = path,
                    code = FilesystemErrorCode.UNSUPPORTED,
                    operationKind = FilesystemOperation.SET_ACL,
                    operationDetail = "set-acl",
                )
            view.setAcl(acl.entries.map { commonAclEntry -> jvmAclEntry(commonAclEntry, lookup) })
        }
    }

    fun listExtendedAttributes(
        path: Path,
        followSymlinks: Boolean,
    ): List<ExtendedAttributeName> =
        jvmFilesystem(
            path,
            FilesystemOperation.LIST_EXTENDED_ATTRIBUTES,
            operationDetail = "list-extended-attributes",
        ) {
            val view =
                Files.getFileAttributeView(
                    nioPathOf(path),
                    UserDefinedFileAttributeView::class.java,
                    *linkOptions(followSymlinks),
                ) ?: throw FilesystemException(
                    "Extended attributes are not supported for $path",
                    path = path,
                    code = FilesystemErrorCode.UNSUPPORTED,
                    operationKind = FilesystemOperation.LIST_EXTENDED_ATTRIBUTES,
                    operationDetail = "list-extended-attributes",
                )
            view.list().map(ExtendedAttributeName::parse)
        }

    fun readExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        followSymlinks: Boolean,
    ): ByteArray? =
        jvmFilesystem(
            path,
            FilesystemOperation.READ_EXTENDED_ATTRIBUTE,
            operationDetail = "read-extended-attribute",
        ) {
            val view =
                Files.getFileAttributeView(
                    nioPathOf(path),
                    UserDefinedFileAttributeView::class.java,
                    *linkOptions(followSymlinks),
                ) ?: throw FilesystemException(
                    "Extended attributes are not supported for $path",
                    path = path,
                    code = FilesystemErrorCode.UNSUPPORTED,
                    operationKind = FilesystemOperation.READ_EXTENDED_ATTRIBUTE,
                    operationDetail = "read-extended-attribute",
                )
            val attributeName = name.toString()
            if (!view.list().contains(attributeName)) {
                return@jvmFilesystem null
            }
            val size = view.size(attributeName)
            val buffer = ByteBuffer.allocate(size)
            view.read(attributeName, buffer)
            buffer.flip()
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            bytes
        }

    fun writeExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        value: ByteArray,
        mode: ExtendedAttributeWriteMode,
        followSymlinks: Boolean,
    ) {
        jvmFilesystem(
            path,
            FilesystemOperation.SET_EXTENDED_ATTRIBUTE,
            operationDetail = "set-extended-attribute",
        ) {
            val view =
                Files.getFileAttributeView(
                    nioPathOf(path),
                    UserDefinedFileAttributeView::class.java,
                    *linkOptions(followSymlinks),
                ) ?: throw FilesystemException(
                    "Extended attributes are not supported for $path",
                    path = path,
                    code = FilesystemErrorCode.UNSUPPORTED,
                    operationKind = FilesystemOperation.SET_EXTENDED_ATTRIBUTE,
                    operationDetail = "set-extended-attribute",
                )
            val attributeName = name.toString()
            val exists = view.list().contains(attributeName)
            when (mode) {
                ExtendedAttributeWriteMode.CREATE_ONLY ->
                    if (exists) {
                        throw FilesystemException(
                            "Extended attribute already exists: $attributeName on $path",
                            path = path,
                            code = FilesystemErrorCode.ALREADY_EXISTS,
                            operationKind = FilesystemOperation.SET_EXTENDED_ATTRIBUTE,
                            operationDetail = "set-extended-attribute",
                        )
                    }

                ExtendedAttributeWriteMode.REPLACE_ONLY ->
                    if (!exists) {
                        throw FilesystemException(
                            "Extended attribute not found: $attributeName on $path",
                            path = path,
                            code = FilesystemErrorCode.NOT_FOUND,
                            operationKind = FilesystemOperation.SET_EXTENDED_ATTRIBUTE,
                            operationDetail = "set-extended-attribute",
                        )
                    }

                ExtendedAttributeWriteMode.UPSERT -> Unit
            }
            view.write(attributeName, ByteBuffer.wrap(value.copyOf()))
        }
    }

    fun removeExtendedAttribute(
        path: Path,
        name: ExtendedAttributeName,
        ignoreMissing: Boolean,
        followSymlinks: Boolean,
    ) {
        jvmFilesystem(
            path,
            FilesystemOperation.REMOVE_EXTENDED_ATTRIBUTE,
            operationDetail = "remove-extended-attribute",
        ) {
            val view =
                Files.getFileAttributeView(
                    nioPathOf(path),
                    UserDefinedFileAttributeView::class.java,
                    *linkOptions(followSymlinks),
                ) ?: throw FilesystemException(
                    "Extended attributes are not supported for $path",
                    path = path,
                    code = FilesystemErrorCode.UNSUPPORTED,
                    operationKind = FilesystemOperation.REMOVE_EXTENDED_ATTRIBUTE,
                    operationDetail = "remove-extended-attribute",
                )
            val attributeName = name.toString()
            if (!view.list().contains(attributeName)) {
                if (ignoreMissing) {
                    return@jvmFilesystem
                }
                throw FilesystemException(
                    "Extended attribute not found: $attributeName on $path",
                    path = path,
                    code = FilesystemErrorCode.NOT_FOUND,
                    operationKind = FilesystemOperation.REMOVE_EXTENDED_ATTRIBUTE,
                    operationDetail = "remove-extended-attribute",
                )
            }
            view.delete(attributeName)
        }
    }

    fun readWindowsSecurityDescriptor(
        path: Path,
        followSymlinks: Boolean,
    ): WindowsSecurityDescriptor =
        jvmUnsupportedWindowsSecurityDescriptor(path, FilesystemOperation.READ_WINDOWS_SECURITY_DESCRIPTOR, "read-windows-security-descriptor")

    fun setWindowsSecurityDescriptor(
        path: Path,
        descriptor: WindowsSecurityDescriptor,
        followSymlinks: Boolean,
    ) {
        jvmUnsupportedWindowsSecurityDescriptor(path, FilesystemOperation.SET_WINDOWS_SECURITY_DESCRIPTOR, "set-windows-security-descriptor")
    }

    fun setPosixFileFlags(
        path: Path,
        flags: PosixFileFlags,
        followSymlinks: Boolean,
    ) {
        throw FilesystemException(
            "POSIX file flags are not supported on this JVM backend for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operationKind = FilesystemOperation.SET_POSIX_FILE_FLAGS,
            operationDetail = "set-posix-file-flags",
        )
    }

    fun sameFile(
        first: Path,
        second: Path,
        followSymlinks: Boolean,
    ): Boolean {
        if (followSymlinks) {
            return try {
                Files.isSameFile(nioPathOf(first), nioPathOf(second))
            } catch (e: Exception) {
                if (isMissingStatException(e)) {
                    return false
                }
                throw jvmFilesystemException(FilesystemOperation.SAME_FILE, first, e, targetPath = second)
            }
        }

        val firstMetadata =
            try {
                stat(first, followSymlinks = false)
            } catch (e: FilesystemException) {
                if (e.code == FilesystemErrorCode.NOT_FOUND) {
                    return false
                }
                throw e
            }
        val secondMetadata =
            try {
                stat(second, followSymlinks = false)
            } catch (e: FilesystemException) {
                if (e.code == FilesystemErrorCode.NOT_FOUND) {
                    return false
                }
                throw e
            }

        val firstIdentity = firstMetadata.fileIdentity
        val secondIdentity = secondMetadata.fileIdentity
        if (firstIdentity != null && secondIdentity != null) {
            return firstIdentity == secondIdentity
        }

        return try {
            nioPathOf(first).toRealPath(LinkOption.NOFOLLOW_LINKS).normalize() ==
                nioPathOf(second).toRealPath(LinkOption.NOFOLLOW_LINKS).normalize()
        } catch (e: Exception) {
            if (isMissingStatException(e)) {
                return false
            }
            throw jvmFilesystemException(FilesystemOperation.SAME_FILE, first, e, targetPath = second)
        }
    }

    fun createDirectory(
        path: Path,
        creationAttributes: CreationAttributes,
    ) {
        val attributes = jvmCreationFileAttributes(path, creationAttributes, FilesystemOperation.MKDIR)
        jvmFilesystem(path, FilesystemOperation.MKDIR) {
            Files.createDirectory(nioPathOf(path), *attributes)
        }
    }

    fun listEach(
        path: Path,
        emit: (Path) -> Unit,
    ) =
        jvmFilesystem(path, FilesystemOperation.LIST) {
            val directory = nioPathOf(path)
            val stream = Files.list(directory)
            try {
                stream.forEachOrdered { emit(Path(it.toString())) }
            } finally {
                stream.close()
            }
        }

    fun createTempFile(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): Path =
        jvmFilesystem(directory, FilesystemOperation.CREATE_TEMP_FILE) {
            val attributes = jvmCreationFileAttributes(directory, creationAttributes, FilesystemOperation.CREATE_TEMP_FILE)
            Path(Files.createTempFile(nioPathOf(directory), prefix, suffix, *attributes).toString())
        }

    fun createAtomicReplaceTempFile(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): AtomicReplaceTempFile =
        jvmFilesystem(directory, FilesystemOperation.CREATE_TEMP_FILE) {
            val attributes = jvmCreationFileAttributes(directory, creationAttributes, FilesystemOperation.CREATE_TEMP_FILE)
            repeat(128) {
                val candidate = childOf(directory, "$prefix${jvmRandomHexToken()}$suffix")
                try {
                    val channel =
                        if (attributes.isEmpty()) {
                            FileChannel.open(
                                nioPathOf(candidate),
                                StandardOpenOption.READ,
                                StandardOpenOption.WRITE,
                                StandardOpenOption.CREATE_NEW,
                            )
                        } else {
                            FileChannel.open(
                                nioPathOf(candidate),
                                setOf(
                                    StandardOpenOption.READ,
                                    StandardOpenOption.WRITE,
                                    StandardOpenOption.CREATE_NEW,
                                ),
                                *attributes,
                            )
                        }
                    val initialIdentity = tryReadJvmOpenMetadata(candidate)?.fileIdentity
                    return@jvmFilesystem JvmAtomicReplaceTempFile(
                        delegate = JvmFileHandle(candidate, channel),
                        initialIdentity = initialIdentity,
                    )
                } catch (_: FileAlreadyExistsException) {
                }
            }
            throw FilesystemException(
                "Failed to create a unique temp file in $directory after repeated attempts",
                path = directory,
                code = FilesystemErrorCode.IO,
                operation = FilesystemOperation.CREATE_TEMP_FILE.tag(),
            )
        }

    fun createTempDirectory(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): Path =
        jvmFilesystem(directory, FilesystemOperation.CREATE_TEMP_DIRECTORY) {
            val attributes =
                jvmCreationFileAttributes(
                    directory,
                    creationAttributes,
                    FilesystemOperation.CREATE_TEMP_DIRECTORY,
                )
            repeat(128) {
                val candidate = childOf(directory, "$prefix${jvmRandomHexToken()}$suffix")
                try {
                    Files.createDirectory(nioPathOf(candidate), *attributes)
                    return@jvmFilesystem candidate
                } catch (_: FileAlreadyExistsException) {
                }
            }
            throw FilesystemException(
                "Failed to create a unique temp directory in $directory after repeated attempts",
                path = directory,
                code = FilesystemErrorCode.IO,
                operation = FilesystemOperation.CREATE_TEMP_DIRECTORY.tag(),
            )
        }

    fun createSymbolicLink(
        link: Path,
        target: Path,
        targetIsDirectory: Boolean?,
    ) {
        jvmFilesystem(link, FilesystemOperation.SYMLINK) {
            Files.createSymbolicLink(nioPathOf(link), nioPathOf(target))
        }
    }

    fun readLinkInfo(path: Path): LinkInfo =
        jvmFilesystem(path, FilesystemOperation.READLINK) {
            val target = Path(Files.readSymbolicLink(nioPathOf(path)).toString())
            val followedMetadata = runCatching { stat(path, followSymlinks = true) }.getOrNull()
            LinkInfo(
                kind = LinkKind.SYMBOLIC_LINK,
                target = target,
                isRelative = !nioPathOf(target).isAbsolute,
                targetIsDirectoryHint = followedMetadata?.isDirectory,
            )
        }

    fun readLink(path: Path): Path =
        readLinkInfo(path).target

    fun createHardLink(
        link: Path,
        existing: Path,
    ) {
        try {
            Files.createLink(nioPathOf(link), nioPathOf(existing))
        } catch (e: FilesystemException) {
            throw e
        } catch (e: Exception) {
            throw jvmFilesystemException(FilesystemOperation.HARDLINK, existing, e, targetPath = link)
        }
    }

    fun createLinkFromInfo(
        link: Path,
        info: LinkInfo,
    ) {
        if (info.kind != LinkKind.SYMBOLIC_LINK) {
            throw FilesystemException(
                "Link kind ${info.kind} is unsupported on this backend: $link",
                path = link,
                code = FilesystemErrorCode.UNSUPPORTED,
                operation = FilesystemOperation.SYMLINK.tag(),
            )
        }
        createSymbolicLink(link, info.target, info.targetIsDirectoryHint)
    }

    fun copyFileMetadata(
        source: Path,
        target: Path,
        followSourceSymlinks: Boolean,
        followTargetSymlinks: Boolean,
        sourceMetadataSnapshot: FileMetadata?,
        preservation: MetadataPreservationProfile,
    ): MetadataPreservationProfile {
        if (preservation.isEmpty) {
            return MetadataPreservationProfile.NONE
        }

        val sourcePath = nioPathOf(source)
        val targetPath = nioPathOf(target)
        val sourceLinkOptions = linkOptions(followSourceSymlinks)
        val targetLinkOptions = linkOptions(followTargetSymlinks)
        val attributes =
            try {
                Files.readAttributes(
                    sourcePath,
                    BasicFileAttributes::class.java,
                    *sourceLinkOptions,
                )
            } catch (e: Exception) {
                if (isMissingStatException(e)) {
                    return MetadataPreservationProfile.NONE
                }
                throw jvmFilesystemException(FilesystemOperation.COPY_METADATA, source, e, targetPath = target)
            }
        if (!attributes.isRegularFile && !attributes.isDirectory) {
            return MetadataPreservationProfile.NONE
        }

        var applied = MetadataPreservationProfile.NONE
        try {
            val sourcePosixView =
                Files.getFileAttributeView(
                    sourcePath,
                    PosixFileAttributeView::class.java,
                    *sourceLinkOptions,
                )
            val destinationPosixView =
                Files.getFileAttributeView(
                    targetPath,
                    PosixFileAttributeView::class.java,
                    *targetLinkOptions,
                )
            if (MetadataPreservationAspect.POSIX_MODE in preservation) {
                if (sourcePosixView != null && destinationPosixView != null) {
                    destinationPosixView.setPermissions(sourcePosixView.readAttributes().permissions())
                    applied += MetadataPreservationAspect.POSIX_MODE
                }
            }

            if (MetadataPreservationAspect.DOS_ATTRIBUTES in preservation) {
                val sourceDos =
                    Files.getFileAttributeView(
                        sourcePath,
                        DosFileAttributeView::class.java,
                        *sourceLinkOptions,
                    )
                val destinationDos =
                    Files.getFileAttributeView(
                        targetPath,
                        DosFileAttributeView::class.java,
                        *targetLinkOptions,
                    )
                if (sourceDos != null && destinationDos != null) {
                    val sourceDosAttributes = sourceDos.readAttributes()
                    destinationDos.setReadOnly(sourceDosAttributes.isReadOnly)
                    destinationDos.setHidden(sourceDosAttributes.isHidden)
                    destinationDos.setSystem(sourceDosAttributes.isSystem)
                    destinationDos.setArchive(sourceDosAttributes.isArchive)
                    applied += MetadataPreservationAspect.DOS_ATTRIBUTES
                }
            }

            if (MetadataPreservationAspect.OWNER in preservation) {
                val sourceOwner =
                    Files.getFileAttributeView(
                        sourcePath,
                        FileOwnerAttributeView::class.java,
                        *sourceLinkOptions,
                    )
                val destinationOwner =
                    Files.getFileAttributeView(
                        targetPath,
                        FileOwnerAttributeView::class.java,
                        *targetLinkOptions,
                    )
                if (sourceOwner != null && destinationOwner != null) {
                    destinationOwner.setOwner(sourceOwner.owner)
                    applied += MetadataPreservationAspect.OWNER
                }
            }

            if (MetadataPreservationAspect.GROUP in preservation) {
                if (sourcePosixView != null && destinationPosixView != null) {
                    destinationPosixView.setGroup(sourcePosixView.readAttributes().group())
                    applied += MetadataPreservationAspect.GROUP
                }
            }

            if (MetadataPreservationAspect.ACL in preservation) {
                val sourceAcl =
                    Files.getFileAttributeView(
                        sourcePath,
                        AclFileAttributeView::class.java,
                        *sourceLinkOptions,
                    )
                val destinationAcl =
                    Files.getFileAttributeView(
                        targetPath,
                        AclFileAttributeView::class.java,
                        *targetLinkOptions,
                    )
                if (sourceAcl != null && destinationAcl != null) {
                    destinationAcl.setAcl(ArrayList(sourceAcl.acl))
                    applied += MetadataPreservationAspect.ACL
                }
            }

            if (preservation.preservesAnyTimestamp) {
                val targetBasic =
                    Files.getFileAttributeView(
                        targetPath,
                        BasicFileAttributeView::class.java,
                        *targetLinkOptions,
                    )
                val modifiedTime =
                    when {
                        MetadataPreservationAspect.LAST_MODIFIED_TIME !in preservation -> null
                        sourceMetadataSnapshot != null -> sourceMetadataSnapshot.modifiedAt?.toFileTime()
                        else -> attributes.lastModifiedTime()
                    }
                val accessTime =
                    when {
                        MetadataPreservationAspect.LAST_ACCESSED_TIME !in preservation -> null
                        sourceMetadataSnapshot != null -> sourceMetadataSnapshot.accessedAt?.toFileTime()
                        else -> attributes.lastAccessTime()
                    }
                val creationTime =
                    when {
                        MetadataPreservationAspect.CREATION_TIME !in preservation -> null
                        sourceMetadataSnapshot != null -> sourceMetadataSnapshot.createdAt?.toFileTime()
                        else -> attributes.creationTime()
                    }
                targetBasic?.setTimes(
                    modifiedTime,
                    accessTime,
                    creationTime,
                )
                if (targetBasic != null) {
                    if (modifiedTime != null) {
                        applied += MetadataPreservationAspect.LAST_MODIFIED_TIME
                    }
                    if (accessTime != null) {
                        applied += MetadataPreservationAspect.LAST_ACCESSED_TIME
                    }
                    if (creationTime != null) {
                        applied += MetadataPreservationAspect.CREATION_TIME
                    }
                }
            }
        } catch (e: Exception) {
            throw jvmFilesystemException(FilesystemOperation.COPY_METADATA, source, e, targetPath = target)
        }
        return applied
    }

    fun copyFileMetadataToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle?,
        target: Path,
        targetHandle: WritableFileHandle,
        followSourceSymlinks: Boolean,
        sourceMetadataSnapshot: FileMetadata?,
        preservation: MetadataPreservationProfile,
    ): MetadataPreservationProfile? {
        // Public JDK APIs expose attribute views by path, not by FileChannel/FileDescriptor.
        // Keep the common helper honest: JVM-like backends currently degrade to path-based replay.
        return null
    }

    fun cloneFileToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle,
        target: Path,
        targetHandle: WritableFileHandle,
    ): Boolean = false

    fun fastCopyFileToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle,
        target: Path,
        targetHandle: WritableFileHandle,
    ): CopyResult? = jvmFastCopyFileToOpenHandle(source, sourceHandle, target, targetHandle)

    fun move(
        source: Path,
        target: Path,
        replaceExisting: Boolean,
        atomic: Boolean,
    ) {
        val operation = if (atomic) FilesystemOperation.RENAME_ATOMIC else FilesystemOperation.RENAME
        try {
            val options: List<CopyOption> =
                buildList {
                    if (replaceExisting) add(StandardCopyOption.REPLACE_EXISTING)
                    if (atomic) add(StandardCopyOption.ATOMIC_MOVE)
                }

            Files.move(nioPathOf(source), nioPathOf(target), *options.toTypedArray())
        } catch (e: FilesystemException) {
            throw e
        } catch (e: Exception) {
            throw jvmFilesystemException(operation, source, e, targetPath = target)
        }
    }

    fun syncDirectory(path: Path) {
        if (capabilities.directorySync.isUnavailable) {
            throw FilesystemException(
                "Directory sync is not supported on this JVM host for $path",
                path = path,
                code = FilesystemErrorCode.UNSUPPORTED,
                operation = FilesystemOperation.SYNC_DIRECTORY.tag(),
            )
        }

        val metadata = stat(path, followSymlinks = true)
        if (!metadata.isDirectory) {
            throw FilesystemException(
                "Path is not a directory: $path",
                path = path,
                code = FilesystemErrorCode.NOT_DIRECTORY,
                operation = FilesystemOperation.SYNC_DIRECTORY.tag(),
            )
        }

        jvmFilesystem(path, FilesystemOperation.SYNC_DIRECTORY) {
            FileChannel.open(nioPathOf(path), StandardOpenOption.READ).use { channel ->
                channel.force(true)
            }
        }
    }

    fun deleteLeaf(
        path: Path,
        ignoreMissing: Boolean,
    ) {
        jvmFilesystem(path, FilesystemOperation.DELETE) {
            if (ignoreMissing) {
                Files.deleteIfExists(nioPathOf(path))
            } else {
                Files.delete(nioPathOf(path))
            }
        }
    }
}

internal class JvmDirectoryHandle(
    override val path: Path,
    private val delegate: JvmFilesystemDelegate,
    private val secureStream: SecureDirectoryStream<java.nio.file.Path>?,
    private val anchorFollowSymlinks: Boolean = true,
    private val openedMetadata: FileMetadata? = null,
    private val listingStreamOpener: () -> DirectoryStream<java.nio.file.Path> =
        if (secureStream != null) {
            { secureStream.newDirectoryStream(Paths.get(".")) }
        } else {
            { delegate.openDirectoryListingStream(path) }
        },
    private val lifecycle: HandleLifecycleState = HandleLifecycleState(),
) : DirectoryHandle, SelfStatDirectoryHandle {
    private val anchorIdentity: FileIdentity? = openedMetadata?.fileIdentity
    private val anchorRealPath: java.nio.file.Path? = tryJvmRealPath(path, anchorFollowSymlinks)

    override val semantics: DirectoryHandleSemantics
        get() =
            if (secureStream != null) {
                DirectoryHandleSemantics.ANCHORED
            } else if (anchorIdentity != null) {
                DirectoryHandleSemantics.VERIFIED_PATH_FALLBACK
            } else {
                DirectoryHandleSemantics.BEST_EFFORT_PATH_FALLBACK
            }

    override fun statSelf(): FileMetadata {
        checkOpen()
        val secure = secureStream
        if (secure != null) {
            try {
                val attributes =
                    secure
                        .getFileAttributeView(
                            Paths.get("."),
                            BasicFileAttributeView::class.java,
                            *linkOptions(anchorFollowSymlinks),
                        )?.readAttributes()
                if (attributes != null) {
                    return attributes
                        .toFileMetadata(path, followSymlinks = anchorFollowSymlinks)
                        .withJvmMetadataDetails(path, anchorFollowSymlinks)
                }
            } catch (_: Exception) {
                openedMetadata?.let { return it }
            }
            openedMetadata?.let { return it }
        }
        ensurePathFallbackStillMatches(FilesystemOperation.STAT)
        return delegate.stat(path, anchorFollowSymlinks)
    }

    override fun listEntriesEach(visitor: (DirectoryEntry) -> Unit) {
        checkOpen()
        ensurePathFallbackStillMatches(FilesystemOperation.LIST)
        val secure = secureStream
        if (secure != null) {
            try {
                val stream = listingStreamOpener()
                try {
                    stream.iterator().forEach { entry ->
                        val name = (entry.fileName ?: entry).toString()
                        if (name != "." && name != "..") {
                            val entryName = EntryName.parse(name)
                            visitor(
                                jvmDirectoryEntry(
                                    directory = path,
                                    name = entryName,
                                    attributes =
                                        try {
                                            secure
                                                .getFileAttributeView(
                                                    nioRelativeDirectoryEntry(entryName),
                                                    BasicFileAttributeView::class.java,
                                                    LinkOption.NOFOLLOW_LINKS,
                                                )?.readAttributes()
                                        } catch (_: Exception) {
                                            null
                                        },
                                ),
                            )
                        }
                    }
                } finally {
                    stream.close()
                }
                return
            } catch (e: Exception) {
                throw unsupportedJvmAnchoredDirectoryOperation(path, FilesystemOperation.LIST, e)
            }
        }

        try {
            val directory = nioPathOf(path)
            Files.find(
                directory,
                1,
                java.util.function.BiPredicate<java.nio.file.Path, BasicFileAttributes> { current, attributes ->
                    if (current == directory) {
                        false
                    } else {
                        val name = EntryName.parse((current.fileName ?: current).toString())
                        visitor(jvmDirectoryEntry(path, name, attributes))
                        false
                    }
                },
            ).use { stream ->
                stream.forEach { }
            }
        } catch (e: Exception) {
            throw jvmFilesystemException(FilesystemOperation.LIST, path, e)
        }
    }

    override fun listEach(visitor: (EntryName) -> Unit) {
        checkOpen()
        ensurePathFallbackStillMatches(FilesystemOperation.LIST)
        try {
            val stream = listingStreamOpener()
            try {
                stream.iterator().forEach { entry ->
                    val name = (entry.fileName ?: entry).toString()
                    if (name != "." && name != "..") {
                        visitor(EntryName.parse(name))
                    }
                }
            } finally {
                stream.close()
            }
        } catch (e: Exception) {
            if (secureStream != null) {
                throw unsupportedJvmAnchoredDirectoryOperation(path, FilesystemOperation.LIST, e)
            }
            throw jvmFilesystemException(FilesystemOperation.LIST, path, e)
        }
    }

    override fun stat(
        name: EntryName,
        symlinkPolicy: LookupSymlinkPolicy,
    ): FileMetadata {
        checkOpen()
        ensurePathFallbackStillMatches(FilesystemOperation.STAT)
        val childPath = directoryEntryPath(path, name)
        val secure = secureStream
        if (secure != null) {
            try {
                val attributes =
                    secure
                        .getFileAttributeView(
                            nioRelativeDirectoryEntry(name),
                            BasicFileAttributeView::class.java,
                            *linkOptions(symlinkPolicy.followsFinalComponent),
                        )?.readAttributes()
                if (attributes != null) {
                    return attributes
                        .toFileMetadata(childPath, followSymlinks = symlinkPolicy.followsFinalComponent)
                        .withJvmMetadataDetails(childPath, symlinkPolicy.followsFinalComponent)
                }
                throw unsupportedJvmAnchoredDirectoryOperation(childPath, FilesystemOperation.STAT)
            } catch (e: Exception) {
                if (isMissingStatException(e)) {
                    throw FilesystemException(
                        "Path does not exist: $childPath",
                        path = childPath,
                        code = FilesystemErrorCode.NOT_FOUND,
                        operation = FilesystemOperation.STAT.tag(),
                    )
                }
                if (e is FilesystemException) {
                    throw e
                }
                throw unsupportedJvmAnchoredDirectoryOperation(childPath, FilesystemOperation.STAT, e)
            }
        }
        return delegate.stat(childPath, symlinkPolicy.followsFinalComponent)
    }

    override fun openReadOnly(
        name: EntryName,
        symlinkPolicy: LookupSymlinkPolicy,
    ): ReadableFileHandle = openRelative(name, OpenOptions.readOnly(symlinkPolicy = symlinkPolicy))

    override fun open(
        name: EntryName,
        request: OpenRequest,
    ): OpenFileHandle {
        val options =
            request.toOpenOptionsOrNull()
                ?: throw FilesystemException(
                    "DirectoryHandle.open does not support ${request.intent::class.simpleName}: ${directoryEntryPath(path, name)}",
                    path = directoryEntryPath(path, name),
                    code = FilesystemErrorCode.UNSUPPORTED,
                    operation = FilesystemOperation.OPEN.tag(),
                )
        return openRelative(name, options)
    }

    override fun openReadWrite(
        name: EntryName,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
    ): FileHandle =
        openRelative(
            name,
            OpenOptions.readWrite(
                createDisposition = createDisposition(create, createNew, truncateExisting),
                symlinkPolicy = symlinkPolicy,
            ),
        )

    override fun openWriteOnly(
        name: EntryName,
        create: Boolean,
        createNew: Boolean,
        truncateExisting: Boolean,
        symlinkPolicy: LookupSymlinkPolicy,
    ): WritableFileHandle =
        openRelative(
            name,
            OpenOptions.writeOnly(
                createDisposition = createDisposition(create, createNew, truncateExisting),
                symlinkPolicy = symlinkPolicy,
            ),
        )

    override fun openDirectory(
        name: EntryName,
        symlinkPolicy: LookupSymlinkPolicy,
    ): DirectoryHandle {
        checkOpen()
        ensurePathFallbackStillMatches(FilesystemOperation.OPEN_DIRECTORY)
        val childPath = directoryEntryPath(path, name)
        val secure = secureStream
        if (secure != null) {
            try {
                val child = secure.newDirectoryStream(nioRelativeDirectoryEntry(name), *linkOptions(symlinkPolicy.followsFinalComponent))
                return JvmDirectoryHandle(
                    path = childPath,
                    delegate = delegate,
                    secureStream = child,
                    anchorFollowSymlinks = symlinkPolicy.followsFinalComponent,
                )
            } catch (e: Exception) {
                throw classifyJvmDirectoryOpenFailure(childPath, symlinkPolicy.followsFinalComponent, e)
            }
        }
        return delegate.openDirectory(childPath, symlinkPolicy.followsFinalComponent)
    }

    override fun createDirectory(name: EntryName) {
        checkOpen()
        ensurePathFallbackStillMatches(FilesystemOperation.MKDIR)
        val childPath = directoryEntryPath(path, name)
        if (secureStream != null) {
            throw unsupportedJvmAnchoredDirectoryOperation(childPath, FilesystemOperation.MKDIR)
        }
        jvmFilesystem(childPath, FilesystemOperation.MKDIR) {
            Files.createDirectory(nioPathOf(childPath))
        }
    }

    override fun delete(
        name: EntryName,
        ignoreMissing: Boolean,
    ) {
        checkOpen()
        val childPath = directoryEntryPath(path, name)
        val secure = secureStream
        if (secure != null) {
            try {
                val metadata =
                    try {
                        stat(name, SymlinkPolicy.NoFollowFinal)
                    } catch (e: FilesystemException) {
                        if (e.code == FilesystemErrorCode.NOT_FOUND) {
                            if (ignoreMissing) {
                                return
                            }
                            throw FilesystemException(
                                "Path does not exist: $childPath",
                                path = childPath,
                                code = FilesystemErrorCode.NOT_FOUND,
                                operation = FilesystemOperation.DELETE.tag(),
                            )
                        }
                        throw e
                    }
                if (metadata.isDirectory) {
                    secure.deleteDirectory(nioRelativeDirectoryEntry(name))
                } else {
                    secure.deleteFile(nioRelativeDirectoryEntry(name))
                }
                return
            } catch (e: Exception) {
                if (ignoreMissing && isMissingStatException(e)) {
                    return
                }
                if (e is FilesystemException) {
                    throw e
                }
                throw jvmFilesystemException(FilesystemOperation.DELETE, childPath, e)
            }
        }

        ensurePathFallbackStillMatches(FilesystemOperation.DELETE)
        delegate.deleteLeaf(childPath, ignoreMissing)
    }

    override fun move(
        name: EntryName,
        targetDirectory: DirectoryHandle,
        targetName: EntryName,
        replaceExisting: Boolean,
        atomic: Boolean,
    ) {
        checkOpen()
        val sourcePath = directoryEntryPath(path, name)
        val targetHandle = requireJvmDirectoryHandle(targetDirectory, sourcePath, FilesystemOperation.RENAME)
        targetHandle.checkOpen()
        val targetPath = directoryEntryPath(targetHandle.path, targetName)
        val operation = if (atomic) FilesystemOperation.RENAME_ATOMIC else FilesystemOperation.RENAME

        val secure = secureStream
        val targetSecure = targetHandle.secureStream
        if (secure != null || targetSecure != null) {
            if (secure == null || targetSecure == null || !replaceExisting) {
                throw unsupportedJvmAnchoredDirectoryOperation(sourcePath, operation)
            }
            try {
                secure.move(
                    nioRelativeDirectoryEntry(name),
                    targetSecure,
                    nioRelativeDirectoryEntry(targetName),
                )
                return
            } catch (e: Exception) {
                if (e is FilesystemException) {
                    throw e
                }
                throw jvmFilesystemException(operation, sourcePath, e, targetPath = targetPath)
            }
        }

        ensurePathFallbackStillMatches(operation)
        targetHandle.ensurePathFallbackStillMatches(operation)
        delegate.move(sourcePath, targetPath, replaceExisting, atomic)
    }

    override fun createHardLink(
        name: EntryName,
        existingDirectory: DirectoryHandle,
        existingName: EntryName,
    ) {
        checkOpen()
        val linkPath = directoryEntryPath(path, name)
        if (secureStream != null) {
            throw unsupportedJvmAnchoredDirectoryOperation(linkPath, FilesystemOperation.HARDLINK)
        }
        val existingHandle = requireJvmDirectoryHandle(existingDirectory, linkPath, FilesystemOperation.HARDLINK)
        if (existingHandle.secureStream != null) {
            throw unsupportedJvmAnchoredDirectoryOperation(
                directoryEntryPath(existingHandle.path, existingName),
                FilesystemOperation.HARDLINK,
            )
        }
        ensurePathFallbackStillMatches(FilesystemOperation.HARDLINK)
        existingHandle.ensurePathFallbackStillMatches(FilesystemOperation.HARDLINK)
        delegate.createHardLink(linkPath, directoryEntryPath(existingHandle.path, existingName))
    }

    override fun createSymbolicLink(
        name: EntryName,
        target: Path,
        targetIsDirectory: Boolean?,
    ) {
        checkOpen()
        val linkPath = directoryEntryPath(path, name)
        if (secureStream != null) {
            throw unsupportedJvmAnchoredDirectoryOperation(linkPath, FilesystemOperation.SYMLINK)
        }
        ensurePathFallbackStillMatches(FilesystemOperation.SYMLINK)
        delegate.createSymbolicLink(linkPath, target, targetIsDirectory)
    }

    override fun readLink(name: EntryName): Path {
        checkOpen()
        val childPath = directoryEntryPath(path, name)
        if (secureStream != null) {
            throw unsupportedJvmAnchoredDirectoryOperation(childPath, FilesystemOperation.READLINK)
        }
        ensurePathFallbackStillMatches(FilesystemOperation.READLINK)
        return delegate.readLink(childPath)
    }

    override fun sync() {
        checkOpen()
        ensurePathFallbackStillMatches(FilesystemOperation.FSYNC_DIRECTORY)
        if (secureStream != null) {
            throw unsupportedJvmAnchoredDirectoryOperation(path, FilesystemOperation.FSYNC_DIRECTORY)
        }
        delegate.syncDirectory(path)
    }

    override fun close() {
        closeHandleFailClosed(lifecycle) {
            secureStream?.close()
        }
    }

    private fun openRelative(
        name: EntryName,
        options: OpenOptions,
    ): FileHandle {
        checkOpen()
        ensurePathFallbackStillMatches(FilesystemOperation.OPEN)
        val childPath = directoryEntryPath(path, name)
        val secure = secureStream
        if (secure != null) {
            try {
                val channel =
                    secure.newByteChannel(
                        nioRelativeDirectoryEntry(name),
                        jvmOpenOptions(options),
                    )
                if (channel is FileChannel) {
                    return JvmFileHandle(childPath, channel)
                }
                channel.close()
                throw unsupportedJvmAnchoredDirectoryOperation(childPath, FilesystemOperation.OPEN)
            } catch (e: Exception) {
                if (e is FilesystemException) {
                    throw e
                }
                throw classifyJvmOpenException(childPath, options, e, FilesystemOperation.OPEN)
            }
        }
        return delegate.open(childPath, options)
    }

    private fun checkOpen() {
        lifecycle.checkOpen(path, "Directory handle")
    }

    private fun ensurePathFallbackStillMatches(operation: FilesystemOperation) {
        if (secureStream != null) {
            return
        }
        val current =
            try {
                delegate.stat(path, anchorFollowSymlinks)
            } catch (e: FilesystemException) {
                if (e.code == FilesystemErrorCode.NOT_FOUND) {
                    null
                } else {
                    throw e
                }
            }
        val identityChanged = current != null && anchorIdentity != null && current.fileIdentity != anchorIdentity
        val realPathChanged =
            anchorRealPath != null && tryJvmRealPath(path, anchorFollowSymlinks) != anchorRealPath
        if (current == null || !current.isDirectory || identityChanged || realPathChanged) {
            throw FilesystemException(
                "Directory handle for $path is stale; path fallback refused to operate on a different directory",
                path = path,
                code = FilesystemErrorCode.IO,
                operation = operation.tag(),
            )
        }
    }
}

private class JvmFileHandle(
    override val path: Path,
    internal val channel: FileChannel,
    private val lifecycle: HandleLifecycleState = HandleLifecycleState(),
    private val closeAction: (FileChannel) -> Unit = { it.close() },
) : FileHandle {
    override fun readAt(
        offset: Long,
        destination: ByteArray,
        destinationOffset: Int,
        byteCount: Int,
    ): Int {
        checkOpen()
        requireOffset(offset)
        requireSlice(destination.size, destinationOffset, byteCount)
        if (byteCount == 0) return 0

        return jvmFilesystem(path, FilesystemOperation.PREAD) {
            val buffer = ByteBuffer.wrap(destination, destinationOffset, byteCount)
            val read = channel.read(buffer, offset)
            if (read < 0) 0 else read
        }
    }

    override fun writeAt(
        offset: Long,
        source: ByteArray,
        sourceOffset: Int,
        byteCount: Int,
    ): Int {
        checkOpen()
        requireOffset(offset)
        requireSlice(source.size, sourceOffset, byteCount)
        if (byteCount == 0) return 0

        return jvmFilesystem(path, FilesystemOperation.PWRITE) {
            val buffer = ByteBuffer.wrap(source, sourceOffset, byteCount)
            channel.write(buffer, offset)
        }
    }

    override fun size(): Long {
        checkOpen()
        return jvmFilesystem(path, FilesystemOperation.SIZE) { channel.size() }
    }

    override fun truncate(size: Long) {
        checkOpen()
        requireOffset(size)
        jvmFilesystem(path, FilesystemOperation.TRUNCATE) {
            val current = channel.size()
            if (size <= current) {
                channel.truncate(size)
            } else {
                val oneByte = ByteBuffer.wrap(byteArrayOf(0))
                channel.write(oneByte, size - 1)
            }
        }
    }

    override fun sync(mode: SyncMode) {
        checkOpen()
        jvmFilesystem(path, if (mode == SyncMode.DATA) FilesystemOperation.FDATASYNC else FilesystemOperation.FSYNC) {
            channel.force(mode == SyncMode.FULL)
        }
    }

    override fun preallocate(size: Long): PreallocationResult {
        checkOpen()
        requireOffset(size)
        return jvmFilesystem(path, FilesystemOperation.POSIX_FALLOCATE, operationDetail = "preallocate") {
            val current = channel.size()
            if (size <= current) {
                return@jvmFilesystem PreallocationResult.UNCHANGED
            }
            val oneByte = ByteBuffer.wrap(byteArrayOf(0))
            channel.write(oneByte, size - 1)
            PreallocationResult.RESIZED_ONLY
        }
    }

    override fun punchHole(
        offset: Long,
        length: Long,
    ): HolePunchResult {
        checkOpen()
        requireOffset(offset)
        requirePositiveLength(length)
        return HolePunchResult.UNSUPPORTED
    }

    override fun tryLock(
        kind: LockKind,
        offset: Long,
        length: Long,
    ): FileRangeLock? {
        checkOpen()
        requireOffset(offset)
        requireLength(length)
        val jvmLength = lockLength(offset, length)
        val lock =
            try {
                channel.tryLock(offset, jvmLength, kind == LockKind.SHARED)
            } catch (_: OverlappingFileLockException) {
                null
            } catch (e: Exception) {
                throw jvmFilesystemException(FilesystemOperation.TRY_LOCK, path, e)
            } ?: return null
        return JvmFileRangeLock(path, kind, offset, length, lock, lifecycle)
    }

    override fun lock(
        kind: LockKind,
        offset: Long,
        length: Long,
    ): FileRangeLock {
        checkOpen()
        requireOffset(offset)
        requireLength(length)
        val jvmLength = lockLength(offset, length)
        val lock =
            try {
                channel.lock(offset, jvmLength, kind == LockKind.SHARED)
            } catch (e: OverlappingFileLockException) {
                throw FilesystemException(
                    "Overlapping advisory lock already held in this JVM for $path",
                    path = path,
                    code = FilesystemErrorCode.WOULD_BLOCK,
                    operation = FilesystemOperation.LOCK.tag(),
                    cause = e,
                )
            } catch (e: Exception) {
                throw jvmFilesystemException(FilesystemOperation.LOCK, path, e)
            }
        return JvmFileRangeLock(path, kind, offset, length, lock, lifecycle)
    }

    override fun mapReadOnly(
        offset: Long,
        length: Long,
    ): ReadableMemoryMappedRegion = mapJvm(offset, length, MemoryMapMode.READ_ONLY)

    override fun mapReadWrite(
        offset: Long,
        length: Long,
    ): MemoryMappedRegion = mapJvm(offset, length, MemoryMapMode.READ_WRITE)

    override fun mapPrivate(
        offset: Long,
        length: Long,
    ): MemoryMappedRegion = mapJvm(offset, length, MemoryMapMode.PRIVATE)

    override fun close() {
        closeHandleFailClosed(lifecycle) {
            jvmFilesystem(path, FilesystemOperation.CLOSE) {
                closeAction(channel)
            }
        }
    }

    private fun mapJvm(
        offset: Long,
        length: Long,
        mode: MemoryMapMode,
    ): MemoryMappedRegion {
        checkOpen()
        emptyFileMappingOrNull(this, offset, length, mode)?.let { return it }
        prepareFileMapping(this, offset, length, mode)
        return jvmFilesystem(path, FilesystemOperation.MEMORY_MAP) {
            buildJvmMemoryMappedRegion(path, channel, offset, length, mode)
        }
    }

    private fun checkOpen() {
        lifecycle.checkOpen(path)
    }
}

private class JvmAtomicAppendingFileHandle(
    override val path: Path,
    internal val channel: FileChannel,
    private val lifecycle: HandleLifecycleState = HandleLifecycleState(),
    private val closeAction: (FileChannel) -> Unit = { it.close() },
) : AtomicAppendingFileHandle {
    override fun size(): Long {
        checkOpen()
        return jvmFilesystem(path, FilesystemOperation.SIZE) { channel.size() }
    }

    override fun append(
        source: ByteArray,
        sourceOffset: Int,
        byteCount: Int,
    ): Int {
        checkOpen()
        requireSlice(source.size, sourceOffset, byteCount)
        if (byteCount == 0) return 0

        return jvmFilesystem(path, FilesystemOperation.APPEND) {
            val buffer = ByteBuffer.wrap(source, sourceOffset, byteCount)
            channel.write(buffer)
        }
    }

    override fun sync(mode: SyncMode) {
        checkOpen()
        jvmFilesystem(path, if (mode == SyncMode.DATA) FilesystemOperation.FDATASYNC else FilesystemOperation.FSYNC) {
            channel.force(mode == SyncMode.FULL)
        }
    }

    override fun close() {
        closeHandleFailClosed(lifecycle) {
            closeAction(channel)
        }
    }

    private fun checkOpen() {
        lifecycle.checkOpen(path)
    }
}

private class JvmAtomicReplaceTempFile(
    internal val delegate: JvmFileHandle,
    private val initialIdentity: FileIdentity?,
) : AtomicReplaceTempFile, FileHandle by delegate {
    override fun verifyPathStillMatches() {
        val current = tryReadJvmOpenMetadata(path)
        if (current == null) {
            throw FilesystemException(
                "Atomic replace temp file no longer exists at $path",
                path = path,
                code = FilesystemErrorCode.IO,
                operation = FilesystemOperation.ATOMIC_REPLACE_TEMP_VERIFY.tag(),
            )
        }
        if (initialIdentity != null && current.fileIdentity != initialIdentity) {
            throw FilesystemException(
                "Atomic replace temp path no longer refers to the opened file: $path",
                path = path,
                code = FilesystemErrorCode.IO,
                operation = FilesystemOperation.ATOMIC_REPLACE_TEMP_VERIFY.tag(),
            )
        }
    }
}

private class JvmFileRangeLock(
    override val path: Path,
    override val kind: LockKind,
    override val offset: Long,
    override val length: Long,
    private val lock: JvmChannelLock,
    private val handleLifecycle: HandleLifecycleState,
) : FileRangeLock {
    private var released = false

    override fun release() {
        if (released || handleLifecycle.isClosed) {
            released = true
            return
        }
        jvmFilesystem(path, FilesystemOperation.UNLOCK) {
            if (lock.isValid) {
                lock.release()
            }
            released = true
        }
    }
}

private const val MAX_JVM_MAPPED_SEGMENT_LENGTH: Long = Int.MAX_VALUE.toLong()

private data class JvmMappedSegment(
    val regionOffset: Long,
    val region: JvmSingleMemoryMappedRegion,
)

private interface JvmDirectMemoryMappedRegion {
    fun byteBuffer(
        offset: Long,
        length: Long,
    ): ByteBuffer
}

private interface JvmDirectMemoryMappedWindow {
    fun byteBuffer(): ByteBuffer
}

internal fun interface JvmMappedBufferCleaner {
    fun clean(buffer: MappedByteBuffer)
}

private val JVM_MAPPED_BUFFER_CLEANER: JvmMappedBufferCleaner? by lazy(::loadJvmMappedBufferCleaner)

internal fun jvmMappedBufferCleanerAvailableForTesting(): Boolean = JVM_MAPPED_BUFFER_CLEANER != null

private fun loadJvmMappedBufferCleaner(): JvmMappedBufferCleaner? =
    try {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafeField = unsafeClass.getDeclaredField("theUnsafe")
        theUnsafeField.isAccessible = true
        val unsafe = theUnsafeField.get(null)
        val invokeCleaner = unsafeClass.getMethod("invokeCleaner", ByteBuffer::class.java)
        JvmMappedBufferCleaner { buffer ->
            try {
                invokeCleaner.invoke(unsafe, buffer)
            } catch (e: InvocationTargetException) {
                val cause = e.cause
                when (cause) {
                    is RuntimeException -> throw cause
                    is Error -> throw cause
                    null -> throw e
                    else -> throw RuntimeException(cause)
                }
            }
        }
    } catch (_: ReflectiveOperationException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: LinkageError) {
        null
    }

private class JvmSingleMemoryMappedRegion(
    override val path: Path,
    override val mode: MemoryMapMode,
    override val offset: Long,
    override val length: Long,
    private val buffer: MappedByteBuffer,
    private val lifecycle: MemoryMapLifecycleState,
    private val cleaner: JvmMappedBufferCleaner?,
) : MemoryMappedRegion, JvmDirectMemoryMappedRegion {
    private var unmapped: Boolean = false

    override fun getByte(offset: Long): Byte {
        lifecycle.checkOpen(path)
        requireWindowOffset(length, offset)
        return buffer.get(requireIntMappedLength(offset, "mapped byte offset"))
    }

    override fun setByte(
        offset: Long,
        value: Byte,
    ) {
        lifecycle.checkOpen(path)
        require(mode != MemoryMapMode.READ_ONLY) {
            "Cannot write through a read-only mapping for $path"
        }
        requireWindowOffset(length, offset)
        buffer.put(requireIntMappedLength(offset, "mapped byte offset"), value)
    }

    override fun readAt(
        offset: Long,
        destination: ByteArray,
        destinationOffset: Int,
        byteCount: Int,
    ): Int {
        lifecycle.checkOpen(path)
        requireOffset(offset)
        requireSlice(destination.size, destinationOffset, byteCount)
        if (byteCount == 0) return 0
        if (offset >= length) return 0

        val toRead = minOf(byteCount.toLong(), length - offset).toInt()
        val duplicate = buffer.duplicate()
        duplicate.position(offset.toInt())
        duplicate.get(destination, destinationOffset, toRead)
        return toRead
    }

    override fun writeAt(
        offset: Long,
        source: ByteArray,
        sourceOffset: Int,
        byteCount: Int,
    ): Int {
        lifecycle.checkOpen(path)
        require(mode != MemoryMapMode.READ_ONLY) {
            "Cannot write through a read-only mapping for $path"
        }
        requireOffset(offset)
        requireSlice(source.size, sourceOffset, byteCount)
        if (byteCount == 0) return 0
        if (offset >= length) return 0

        val toWrite = minOf(byteCount.toLong(), length - offset).toInt()
        val duplicate = buffer.duplicate()
        duplicate.position(offset.toInt())
        duplicate.put(source, sourceOffset, toWrite)
        return toWrite
    }

    override fun window(
        offset: Long,
        length: Long,
    ): MemoryMappedWindow {
        lifecycle.checkOpen(path)
        val sliceLength = mappedWindowLength(this.length, offset, length)
        val sliceLengthInt = requireIntMappedLength(sliceLength, "mapped window length")
        val duplicate = buffer.duplicate()
        duplicate.position(offset.toInt())
        duplicate.limit(offset.toInt() + sliceLengthInt)
        return JvmMemoryMappedWindow(
            path = path,
            mode = mode,
            offset = this.offset + offset,
            length = sliceLength,
            buffer = duplicate.slice(),
            lifecycle = lifecycle,
        )
    }

    override fun sync() {
        lifecycle.checkOpen(path)
        if (mode == MemoryMapMode.READ_WRITE) {
            buffer.force()
        }
    }

    override fun close() {
        if (lifecycle.close()) {
            unmap()
        }
    }

    override fun byteBuffer(
        offset: Long,
        length: Long,
    ): ByteBuffer {
        lifecycle.checkOpen(path)
        return window(offset, length).asByteBuffer()
    }

    fun unmap() {
        if (unmapped) {
            return
        }
        unmapped = true
        cleaner?.clean(buffer)
    }
}

private class JvmCompositeMemoryMappedRegion(
    override val path: Path,
    override val mode: MemoryMapMode,
    override val offset: Long,
    override val length: Long,
    private val segments: List<JvmMappedSegment>,
    private val lifecycle: MemoryMapLifecycleState,
) : MemoryMappedRegion, JvmDirectMemoryMappedRegion {
    override fun getByte(offset: Long): Byte {
        lifecycle.checkOpen(path)
        requireWindowOffset(length, offset)
        val segment = jvmSegmentAt(segments, offset)
        return segment.region.getByte(offset - segment.regionOffset)
    }

    override fun setByte(
        offset: Long,
        value: Byte,
    ) {
        lifecycle.checkOpen(path)
        require(mode != MemoryMapMode.READ_ONLY) {
            "Cannot write through a read-only mapping for $path"
        }
        requireWindowOffset(length, offset)
        val segment = jvmSegmentAt(segments, offset)
        segment.region.setByte(offset - segment.regionOffset, value)
    }

    override fun readAt(
        offset: Long,
        destination: ByteArray,
        destinationOffset: Int,
        byteCount: Int,
    ): Int {
        lifecycle.checkOpen(path)
        requireOffset(offset)
        requireSlice(destination.size, destinationOffset, byteCount)
        if (byteCount == 0) return 0
        if (offset >= length) return 0

        var currentOffset = offset
        var currentDestinationOffset = destinationOffset
        var remaining = minOf(byteCount.toLong(), length - offset).toInt()

        while (remaining > 0) {
            val segment = jvmSegmentAt(segments, currentOffset)
            val segmentLocalOffset = currentOffset - segment.regionOffset
            val segmentRemaining = segment.region.length - segmentLocalOffset
            val chunk = minOf(remaining.toLong(), segmentRemaining).toInt()
            segment.region.readAt(segmentLocalOffset, destination, currentDestinationOffset, chunk)
            currentOffset += chunk.toLong()
            currentDestinationOffset += chunk
            remaining -= chunk
        }
        return currentDestinationOffset - destinationOffset
    }

    override fun writeAt(
        offset: Long,
        source: ByteArray,
        sourceOffset: Int,
        byteCount: Int,
    ): Int {
        lifecycle.checkOpen(path)
        require(mode != MemoryMapMode.READ_ONLY) {
            "Cannot write through a read-only mapping for $path"
        }
        requireOffset(offset)
        requireSlice(source.size, sourceOffset, byteCount)
        if (byteCount == 0) return 0
        if (offset >= length) return 0

        var currentOffset = offset
        var currentSourceOffset = sourceOffset
        var remaining = minOf(byteCount.toLong(), length - offset).toInt()

        while (remaining > 0) {
            val segment = jvmSegmentAt(segments, currentOffset)
            val segmentLocalOffset = currentOffset - segment.regionOffset
            val segmentRemaining = segment.region.length - segmentLocalOffset
            val chunk = minOf(remaining.toLong(), segmentRemaining).toInt()
            segment.region.writeAt(segmentLocalOffset, source, currentSourceOffset, chunk)
            currentOffset += chunk.toLong()
            currentSourceOffset += chunk
            remaining -= chunk
        }
        return currentSourceOffset - sourceOffset
    }

    override fun window(
        offset: Long,
        length: Long,
    ): MemoryMappedWindow {
        lifecycle.checkOpen(path)
        val windowLength = mappedWindowLength(this.length, offset, length)
        if (windowLength == 0L && offset == this.length) {
            return JvmCompositeMemoryMappedWindow(
                region = this,
                regionOffset = offset,
                length = 0L,
                lifecycle = lifecycle,
            )
        }
        val directSegment = jvmSegmentForRange(segments, offset, windowLength)
        if (directSegment != null) {
            return directSegment.region.window(offset - directSegment.regionOffset, windowLength)
        }
        return JvmCompositeMemoryMappedWindow(
            region = this,
            regionOffset = offset,
            length = windowLength,
            lifecycle = lifecycle,
        )
    }

    override fun sync() {
        lifecycle.checkOpen(path)
        if (mode == MemoryMapMode.READ_WRITE) {
            segments.forEach { it.region.sync() }
        }
    }

    override fun close() {
        if (lifecycle.close()) {
            segments.forEach { it.region.unmap() }
        }
    }

    override fun byteBuffer(
        offset: Long,
        length: Long,
    ): ByteBuffer {
        lifecycle.checkOpen(path)
        val directSegment = jvmSegmentForRange(segments, offset, length)
            ?: throw FilesystemException(
                "Mapped slice does not expose a direct ByteBuffer for $path",
                path = path,
                code = FilesystemErrorCode.UNSUPPORTED,
                operation = FilesystemOperation.MEMORY_MAP_DIRECT_VIEW.tag(),
            )
        return directSegment.region.byteBuffer(offset - directSegment.regionOffset, length)
    }
}

private class JvmCompositeMemoryMappedWindow(
    private val region: MemoryMappedRegion,
    private val regionOffset: Long,
    override val length: Long,
    private val lifecycle: MemoryMapLifecycleState,
) : MemoryMappedWindow {
    override val path: Path
        get() = region.path

    override val mode: MemoryMapMode
        get() = region.mode

    override val offset: Long
        get() = region.offset + regionOffset

    override fun getByte(offset: Long): Byte {
        lifecycle.checkOpen(path, "Mapped window")
        requireWindowOffset(length, offset)
        return region.getByte(regionOffset + offset)
    }

    override fun setByte(
        offset: Long,
        value: Byte,
    ) {
        lifecycle.checkOpen(path, "Mapped window")
        require(mode != MemoryMapMode.READ_ONLY) {
            "Cannot write through a read-only mapped window for $path"
        }
        requireWindowOffset(length, offset)
        region.setByte(regionOffset + offset, value)
    }

    override fun readInto(
        destination: ByteArray,
        destinationOffset: Int,
        sourceOffset: Long,
        byteCount: Int,
    ): Int {
        lifecycle.checkOpen(path, "Mapped window")
        requireSlice(destination.size, destinationOffset, byteCount)
        requireWindowSlice(length, sourceOffset, byteCount)
        if (byteCount == 0) return 0
        return region.readInto(destination, destinationOffset, regionOffset + sourceOffset, byteCount)
    }

    override fun writeFrom(
        source: ByteArray,
        sourceOffset: Int,
        destinationOffset: Long,
        byteCount: Int,
    ): Int {
        lifecycle.checkOpen(path, "Mapped window")
        require(mode != MemoryMapMode.READ_ONLY) {
            "Cannot write through a read-only mapped window for $path"
        }
        requireSlice(source.size, sourceOffset, byteCount)
        requireWindowSlice(length, destinationOffset, byteCount)
        if (byteCount == 0) return 0
        return region.writeFrom(source, sourceOffset, regionOffset + destinationOffset, byteCount)
    }
}

private class JvmMemoryMappedWindow(
    override val path: Path,
    override val mode: MemoryMapMode,
    override val offset: Long,
    override val length: Long,
    private val buffer: ByteBuffer,
    private val lifecycle: MemoryMapLifecycleState,
) : MemoryMappedWindow, JvmDirectMemoryMappedWindow {
    override fun getByte(offset: Long): Byte {
        lifecycle.checkOpen(path, "Mapped window")
        requireWindowOffset(length, offset)
        return buffer.get(requireIntMappedLength(offset, "mapped window offset"))
    }

    override fun setByte(
        offset: Long,
        value: Byte,
    ) {
        lifecycle.checkOpen(path, "Mapped window")
        require(mode != MemoryMapMode.READ_ONLY) {
            "Cannot write through a read-only mapped window for $path"
        }
        requireWindowOffset(length, offset)
        buffer.put(requireIntMappedLength(offset, "mapped window offset"), value)
    }

    override fun readInto(
        destination: ByteArray,
        destinationOffset: Int,
        sourceOffset: Long,
        byteCount: Int,
    ): Int {
        lifecycle.checkOpen(path, "Mapped window")
        requireSlice(destination.size, destinationOffset, byteCount)
        requireWindowSlice(length, sourceOffset, byteCount)
        if (byteCount == 0) return 0

        val duplicate = buffer.duplicate()
        duplicate.position(requireIntMappedLength(sourceOffset, "mapped window offset"))
        duplicate.get(destination, destinationOffset, byteCount)
        return byteCount
    }

    override fun writeFrom(
        source: ByteArray,
        sourceOffset: Int,
        destinationOffset: Long,
        byteCount: Int,
    ): Int {
        lifecycle.checkOpen(path, "Mapped window")
        require(mode != MemoryMapMode.READ_ONLY) {
            "Cannot write through a read-only mapped window for $path"
        }
        requireSlice(source.size, sourceOffset, byteCount)
        requireWindowSlice(length, destinationOffset, byteCount)
        if (byteCount == 0) return 0

        val duplicate = buffer.duplicate()
        duplicate.position(requireIntMappedLength(destinationOffset, "mapped window offset"))
        duplicate.put(source, sourceOffset, byteCount)
        return byteCount
    }

    override fun byteBuffer(): ByteBuffer {
        lifecycle.checkOpen(path, "Mapped window")
        return buffer.duplicate()
    }
}

fun ReadableMemoryMappedRegion.asByteBuffer(
    offset: Long = 0L,
    length: Long = this.length - offset,
): ByteBuffer =
    (this as? JvmDirectMemoryMappedRegion)?.takeIf { mappedWindowLength(this.length, offset, length) > 0L }?.byteBuffer(offset, length)
        ?: window(offset, length).asByteBuffer()

fun ReadableMemoryMappedWindow.asByteBuffer(): ByteBuffer =
    (this as? JvmDirectMemoryMappedWindow)?.byteBuffer()
        ?: if (length == 0L) {
            readInto(ByteArray(0))
            ByteBuffer.allocate(0)
        } else {
            throw FilesystemException(
                "Mapped window does not expose a direct ByteBuffer for $path",
                path = path,
                code = FilesystemErrorCode.UNSUPPORTED,
                operation = FilesystemOperation.MEMORY_MAP_DIRECT_VIEW.tag(),
            )
        }

private fun buildJvmMemoryMappedRegion(
    path: Path,
    channel: FileChannel,
    offset: Long,
    length: Long,
    mode: MemoryMapMode,
    maxSegmentLength: Long = MAX_JVM_MAPPED_SEGMENT_LENGTH,
    cleaner: JvmMappedBufferCleaner? = JVM_MAPPED_BUFFER_CLEANER,
): MemoryMappedRegion {
    requirePositiveLength(maxSegmentLength)
    val lifecycle = MemoryMapLifecycleState()
    val mappedSegments = ArrayList<JvmMappedSegment>()
    var regionOffset = 0L
    var nextFileOffset = offset
    var remaining = length

    while (remaining > 0L) {
        val segmentLength = minOf(remaining, maxSegmentLength)
        val mapped =
            channel.map(
                when (mode) {
                    MemoryMapMode.READ_ONLY -> FileChannel.MapMode.READ_ONLY
                    MemoryMapMode.READ_WRITE -> FileChannel.MapMode.READ_WRITE
                    MemoryMapMode.PRIVATE -> FileChannel.MapMode.PRIVATE
                },
                nextFileOffset,
                segmentLength,
            )
        mappedSegments +=
            JvmMappedSegment(
                regionOffset = regionOffset,
                region =
                    JvmSingleMemoryMappedRegion(
                        path = path,
                        mode = mode,
                        offset = nextFileOffset,
                        length = segmentLength,
                        buffer = mapped,
                        lifecycle = lifecycle,
                        cleaner = cleaner,
                    ),
            )
        nextFileOffset += segmentLength
        regionOffset += segmentLength
        remaining -= segmentLength
    }

    return if (mappedSegments.size == 1) {
        mappedSegments.single().region
    } else {
        JvmCompositeMemoryMappedRegion(
            path = path,
            mode = mode,
            offset = offset,
            length = length,
            segments = mappedSegments,
            lifecycle = lifecycle,
        )
    }
}

internal fun mapJvmForTesting(
    handle: FileHandle,
    offset: Long,
    length: Long,
    mode: MemoryMapMode,
    maxSegmentLength: Long,
    cleaner: JvmMappedBufferCleaner? = JVM_MAPPED_BUFFER_CLEANER,
): MemoryMappedRegion {
    requireOffset(offset)
    requirePositiveLength(length)
    requirePositiveLength(maxSegmentLength)
    val jvmHandle =
        handle as? JvmFileHandle
            ?: throw IllegalArgumentException("Expected JVM file handle, got ${handle::class.qualifiedName}")
    return buildJvmMemoryMappedRegion(jvmHandle.path, jvmHandle.channel, offset, length, mode, maxSegmentLength, cleaner)
}

private fun jvmSegmentAt(
    segments: List<JvmMappedSegment>,
    offset: Long,
): JvmMappedSegment {
    require(offset >= 0L) {
        "offset must be >= 0, got $offset"
    }
    return segments.firstOrNull { offset < it.regionOffset + it.region.length }
        ?: throw FilesystemException(
            "offset $offset is past the end of segmented mapped region",
            code = FilesystemErrorCode.INVALID_ARGUMENT,
            operation = FilesystemOperation.MEMORY_MAP.tag(),
        )
}

private fun jvmSegmentForRange(
    segments: List<JvmMappedSegment>,
    offset: Long,
    length: Long,
): JvmMappedSegment? {
    val segment = jvmSegmentAt(segments, offset)
    return if (offset + length <= segment.regionOffset + segment.region.length) {
        segment
    } else {
        null
    }
}

private fun nioPathOf(path: Path): java.nio.file.Path = Paths.get(path.toString())

private fun nioRelativeDirectoryEntry(name: EntryName): java.nio.file.Path = Paths.get(name.toString())

private val JVM_SECURE_RANDOM: SecureRandom = SecureRandom()

private fun jvmRandomHexToken(): String = ByteArray(16).also(JVM_SECURE_RANDOM::nextBytes).toHexLowercase()

private fun ByteArray.toHexLowercase(): String {
    val result = CharArray(size * 2)
    var index = 0
    for (byte in this) {
        val value = byte.toInt() and 0xff
        result[index++] = HEX_DIGITS[value ushr 4]
        result[index++] = HEX_DIGITS[value and 0x0f]
    }
    return result.concatToString()
}

private val HEX_DIGITS = "0123456789abcdef".toCharArray()

private fun linkOptions(followSymlinks: Boolean): Array<LinkOption> =
    if (followSymlinks) {
        emptyArray()
    } else {
        arrayOf(LinkOption.NOFOLLOW_LINKS)
    }

private fun tryJvmRealPath(
    path: Path,
    followSymlinks: Boolean,
): java.nio.file.Path? =
    try {
        nioPathOf(path).toRealPath(*linkOptions(followSymlinks)).normalize()
    } catch (_: Exception) {
        null
    }

private fun BasicFileAttributes.toFileMetadata(
    path: Path,
    followSymlinks: Boolean = true,
): FileMetadata =
    run {
        val type =
            when {
                isRegularFile -> EntryType.FILE
                isDirectory -> EntryType.DIRECTORY
                isSymbolicLink -> EntryType.SYMLINK
                else -> EntryType.OTHER
            }
        FileMetadata(
            path = path,
            type = type,
            size = logicalMetadataSize(type, size()),
            fileIdentity = jvmFileIdentity(path, this, followSymlinks),
            createdAt = creationTime().toInstantOrNull(),
            modifiedAt = lastModifiedTime().toInstantOrNull(),
            accessedAt = lastAccessTime().toInstantOrNull(),
        )
    }

private fun jvmDirectoryEntry(
    directory: Path,
    name: EntryName,
    attributes: BasicFileAttributes?,
): DirectoryEntry {
    val childPath = directoryEntryPath(directory, name)
    if (attributes == null) {
        return DirectoryEntry(name = name, path = childPath)
    }
    val metadata = attributes.toFileMetadata(childPath, followSymlinks = false)
    return DirectoryEntry(
        name = name,
        typeHint = metadata.type,
        fileIdentity = metadata.fileIdentity,
        path = childPath,
        metadata = metadata,
    )
}

private data class JvmMetadataDetails(
    val type: EntryType? = null,
    val permissions: PosixPermissions? = null,
    val dosAttributes: DosFileAttributes? = null,
    val owner: FileOwner? = null,
    val group: FileGroup? = null,
    val linkCount: Long? = null,
    val changedAt: Instant? = null,
)

private fun FileMetadata.withJvmMetadataDetails(
    path: Path,
    followSymlinks: Boolean,
): FileMetadata {
    val details = readJvmMetadataDetails(path, followSymlinks)
    val resolvedType = details.type ?: type
    return copy(
        type = resolvedType,
        size = logicalMetadataSize(resolvedType, size),
        changedAt = details.changedAt,
        permissions = details.permissions,
        dosAttributes = details.dosAttributes,
        owner = details.owner,
        group = details.group,
        linkCount = details.linkCount,
    )
}

private fun readJvmMetadataDetails(
    path: Path,
    followSymlinks: Boolean,
): JvmMetadataDetails {
    val nioPath = nioPathOf(path)
    val linkOptions = linkOptions(followSymlinks)
    var type: EntryType? = null
    var permissions: PosixPermissions? = null
    var dosAttributes: DosFileAttributes? = null
    var owner: FileOwner? = null
    var group: FileGroup? = null
    var linkCount: Long? = null
    var changedAt: Instant? = null

    try {
        val unix = Files.readAttributes(nioPath, "unix:mode,uid,gid,nlink,ctime", *linkOptions)
        val modeBits = (unix["mode"] as? Number)?.toInt()
        if (modeBits != null) {
            type = entryTypeOfPosixModeBits(modeBits)
            permissions = PosixPermissions(modeBits and 0x0FFF)
        }
        val ownerId = (unix["uid"] as? Number)?.toLong()
        if (ownerId != null) {
            owner = FileOwner(name = owner?.name, id = Uid(ownerId.toULong()))
        }
        val groupId = (unix["gid"] as? Number)?.toLong()
        if (groupId != null) {
            group = FileGroup(name = group?.name, id = Gid(groupId.toULong()))
        }
        linkCount = (unix["nlink"] as? Number)?.toLong()
        changedAt = (unix["ctime"] as? FileTime)?.toInstantOrNull()
    } catch (_: Exception) {
    }

    try {
        val posix = Files.readAttributes(nioPath, "posix:permissions,owner,group", *linkOptions)
        val permissionSet = posix["permissions"] as? Set<*>
        if (permissions == null && permissionSet != null) {
            permissions =
                PosixPermissions(
                    jvmModeBitsFromPosixPermissions(permissionSet.filterIsInstance<PosixFilePermission>().toSet()),
                )
        }
        val ownerPrincipal = posix["owner"] as? UserPrincipal
        if (ownerPrincipal != null) {
            owner = FileOwner(name = ownerPrincipal.name, id = owner?.id)
        }
        val groupPrincipal = posix["group"] as? GroupPrincipal
        if (groupPrincipal != null) {
            group = FileGroup(name = groupPrincipal.name, id = group?.id)
        }
    } catch (_: Exception) {
    }

    try {
        val dos = Files.readAttributes(nioPath, "dos:readonly,hidden,system,archive", *linkOptions)
        dosAttributes =
            DosFileAttributes(
                readOnly = dos["readonly"] == true,
                hidden = dos["hidden"] == true,
                system = dos["system"] == true,
                archive = dos["archive"] == true,
            )
    } catch (_: Exception) {
    }

    if (owner == null) {
        try {
            val ownerPrincipal = Files.getFileAttributeView(nioPath, FileOwnerAttributeView::class.java, *linkOptions)?.owner
            if (ownerPrincipal != null) {
                owner = FileOwner(name = ownerPrincipal.name)
            }
        } catch (_: Exception) {
        }
    }

    return JvmMetadataDetails(
        type = type,
        permissions = permissions,
        dosAttributes = dosAttributes,
        owner = owner,
        group = group,
        linkCount = linkCount,
        changedAt = changedAt,
    )
}

internal fun jvmFileIdentity(
    path: Path,
    attributes: BasicFileAttributes,
    followSymlinks: Boolean,
    realPathProvider: (java.nio.file.Path) -> java.nio.file.Path = { it.toRealPath() },
): FileIdentity? {
    attributes.fileKey()?.let { return FileIdentity.fromUtf8("fileKey:$it") }
    if (!followSymlinks || !attributes.isDirectory) {
        return null
    }
    return try {
        FileIdentity.fromUtf8("realPath:${realPathProvider(nioPathOf(path)).normalize()}")
    } catch (_: Exception) {
        null
    }
}

private fun validateOpenedJvmHandle(
    path: Path,
    options: OpenOptions,
    channel: FileChannel,
    operation: FilesystemOperation,
): FileHandle {
    validateJvmOpenMetadata(path, options.followSymlinks, operation, close = channel::close)
    return JvmFileHandle(path, channel)
}

private fun importJvmReadableFileChannel(
    path: Path,
    channel: FileChannel,
    ownership: HandleImportOwnership,
): ReadableFileHandle = importJvmFileChannel(path, channel, ownership)

private fun importJvmWritableFileChannel(
    path: Path,
    channel: FileChannel,
    ownership: HandleImportOwnership,
): WritableFileHandle = importJvmFileChannel(path, channel, ownership)

private fun importJvmFileChannel(
    path: Path,
    channel: FileChannel,
    ownership: HandleImportOwnership,
): FileHandle =
    JvmFileHandle(
        path = path,
        channel = channel,
        closeAction = jvmImportedChannelCloseAction(ownership),
    )

private fun importJvmAtomicAppendFileChannel(
    path: Path,
    channel: FileChannel,
    ownership: HandleImportOwnership,
    unsafe: Boolean,
): AtomicAppendingFileHandle =
    validatedJvmAtomicAppendChannel(path, channel, unsafe).let { validatedChannel ->
    JvmAtomicAppendingFileHandle(
        path = path,
        channel = validatedChannel,
        closeAction = jvmImportedChannelCloseAction(ownership),
    )
    }

private fun validatedJvmAtomicAppendChannel(
    path: Path,
    channel: FileChannel,
    unsafe: Boolean,
): FileChannel {
    if (unsafe) {
        return channel
    }
    throw FilesystemException(
        "JVM cannot verify whether imported FileChannel append semantics for $path are truly provider-enforced; pass unsafe = true only for a trusted append-configured channel.",
        path = path,
        code = FilesystemErrorCode.UNSUPPORTED,
        operation = FilesystemOperation.FILE_CHANNEL.tag(),
    )
}

private fun jvmImportedChannelCloseAction(ownership: HandleImportOwnership): (FileChannel) -> Unit =
    when (ownership) {
        HandleImportOwnership.TAKE_OWNERSHIP -> { imported -> imported.close() }
        HandleImportOwnership.BORROW -> { _ -> }
    }

private fun jvmFastCopyFileToOpenHandle(
    source: Path,
    sourceHandle: ReadableFileHandle,
    target: Path,
    targetHandle: WritableFileHandle,
): CopyResult? {
    val sourceChannel = jvmFileChannelOf(sourceHandle) ?: return null
    val targetChannel = jvmFileChannelOf(targetHandle) ?: return null
    var copied = 0L
    return try {
        jvmFilesystem(source, FilesystemOperation.COPY_FAST) {
            while (true) {
                val remaining = sourceChannel.size() - copied
                if (remaining <= 0L) {
                    break
                }
                val transferred = sourceChannel.transferTo(copied, minOf(remaining, JVM_FAST_COPY_CHUNK_SIZE), targetChannel)
                if (transferred <= 0L) {
                    return null
                }
                copied += transferred
            }
            targetHandle.truncate(copied)
            CopyResult(bytesCopied = copied, method = CopyMethod.FAST_COPY)
        }
    } catch (e: Exception) {
        throw jvmFilesystemException(
            FilesystemOperation.COPY_FAST,
            source,
            e,
            targetPath = target,
        )
    }
}

private fun jvmFileChannelOf(handle: OpenFileHandle): FileChannel? =
    when (handle) {
        is JvmFileHandle -> handle.channel
        is JvmAtomicAppendingFileHandle -> handle.channel
        is JvmAtomicReplaceTempFile -> handle.delegate.channel
        else -> null
    }

private fun jvmOpenOptions(options: OpenOptions): Set<OpenOption> =
    buildSet {
        when (options.accessMode) {
            AccessMode.READ_ONLY -> add(StandardOpenOption.READ)
            AccessMode.WRITE_ONLY -> add(StandardOpenOption.WRITE)
            AccessMode.READ_WRITE -> {
                add(StandardOpenOption.READ)
                add(StandardOpenOption.WRITE)
            }
        }
        when (options.createDisposition) {
            CreateDisposition.OPEN_EXISTING -> Unit
            CreateDisposition.OPEN_OR_CREATE -> add(StandardOpenOption.CREATE)
            CreateDisposition.CREATE_NEW -> add(StandardOpenOption.CREATE_NEW)
            CreateDisposition.TRUNCATE_EXISTING -> add(StandardOpenOption.TRUNCATE_EXISTING)
            CreateDisposition.CREATE_OR_TRUNCATE -> {
                add(StandardOpenOption.CREATE)
                add(StandardOpenOption.TRUNCATE_EXISTING)
            }
        }
        if (!options.followSymlinks) add(LinkOption.NOFOLLOW_LINKS)
    }

private inline fun validateJvmOpenMetadata(
    path: Path,
    followSymlinks: Boolean,
    operation: FilesystemOperation,
    close: () -> Unit,
) {
    val metadata = tryReadJvmOpenMetadata(path)
    if (metadata != null) {
        if (!followSymlinks && metadata.isSymbolicLink) {
            close()
            throw FilesystemException(
                "Path is a symbolic link and followSymlinks=false: $path",
                path = path,
                code = FilesystemErrorCode.INVALID_ARGUMENT,
                operation = operation.tag(),
            )
        }
        if (metadata.isDirectory) {
            close()
            throw FilesystemException(
                "Path is a directory: $path",
                path = path,
                code = FilesystemErrorCode.IS_DIRECTORY,
                operation = operation.tag(),
            )
        }
    }
}

private fun classifyJvmOpenException(
    path: Path,
    options: OpenOptions,
    cause: Exception,
    operation: FilesystemOperation,
): FilesystemException {
    val metadata = tryReadJvmOpenMetadata(path)
    if (metadata != null) {
        if (!options.followSymlinks && metadata.isSymbolicLink) {
            return FilesystemException(
                "Path is a symbolic link and followSymlinks=false: $path",
                path = path,
                code = FilesystemErrorCode.INVALID_ARGUMENT,
                operation = operation.tag(),
                cause = cause,
            )
        }
        if (metadata.isDirectory) {
            return FilesystemException(
                "Path is a directory: $path",
                path = path,
                code = FilesystemErrorCode.IS_DIRECTORY,
                operation = operation.tag(),
                cause = cause,
            )
        }
    }
    return jvmFilesystemException(operation, path, cause)
}

private fun classifyJvmDirectoryOpenFailure(
    path: Path,
    followSymlinks: Boolean,
    cause: Exception,
): FilesystemException {
    val metadata = tryReadJvmOpenMetadata(path)
    if (metadata != null) {
        if (!followSymlinks && metadata.isSymbolicLink) {
            return FilesystemException(
                "Path is a symbolic link and followSymlinks=false: $path",
                path = path,
                code = FilesystemErrorCode.INVALID_ARGUMENT,
                operation = FilesystemOperation.OPEN_DIRECTORY.tag(),
                cause = cause,
            )
        }
        if (!metadata.isDirectory) {
            return FilesystemException(
                "Path is not a directory: $path",
                path = path,
                code = FilesystemErrorCode.NOT_DIRECTORY,
                operation = FilesystemOperation.OPEN_DIRECTORY.tag(),
                cause = cause,
            )
        }
    }
    return jvmFilesystemException(FilesystemOperation.OPEN_DIRECTORY, path, cause)
}

private fun unsupportedJvmAnchoredDirectoryOperation(
    path: Path,
    operation: FilesystemOperation,
    cause: Exception? = null,
): FilesystemException =
    FilesystemException(
        "Anchored directory handle operation is unsupported on this JVM provider: $operation for $path",
        path = path,
        code = FilesystemErrorCode.UNSUPPORTED,
        operation = operation.tag(),
        cause = cause,
    )

private fun requireJvmDirectoryHandle(
    handle: DirectoryHandle,
    path: Path,
    operation: FilesystemOperation,
): JvmDirectoryHandle =
    handle as? JvmDirectoryHandle
        ?: throw FilesystemException(
            "Directory handle is not backed by this JVM filesystem implementation: ${handle.path}",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = operation.tag(),
        )

private fun tryReadJvmOpenMetadata(path: Path): FileMetadata? =
    try {
        Files.readAttributes(
            nioPathOf(path),
            BasicFileAttributes::class.java,
            LinkOption.NOFOLLOW_LINKS,
        ).toFileMetadata(path, followSymlinks = false)
    } catch (_: Exception) {
        null
    }

internal fun java.nio.file.attribute.FileTime.toInstantOrNull(): Instant? =
    runCatching {
        val instant = toInstant()
        Instant.fromEpochSeconds(instant.epochSecond, instant.nano.toLong())
    }.getOrNull()

internal fun Instant.toFileTime(): FileTime =
    FileTime.from(
        java.time.Instant.ofEpochSecond(epochSeconds, nanosecondsOfSecond.toLong()),
    )

private fun jvmModeBitsFromPosixPermissions(permissions: Set<PosixFilePermission>): Int {
    var modeBits = 0
    if (PosixFilePermission.OWNER_READ in permissions) modeBits = modeBits or 0x100
    if (PosixFilePermission.OWNER_WRITE in permissions) modeBits = modeBits or 0x080
    if (PosixFilePermission.OWNER_EXECUTE in permissions) modeBits = modeBits or 0x040
    if (PosixFilePermission.GROUP_READ in permissions) modeBits = modeBits or 0x020
    if (PosixFilePermission.GROUP_WRITE in permissions) modeBits = modeBits or 0x010
    if (PosixFilePermission.GROUP_EXECUTE in permissions) modeBits = modeBits or 0x008
    if (PosixFilePermission.OTHERS_READ in permissions) modeBits = modeBits or 0x004
    if (PosixFilePermission.OTHERS_WRITE in permissions) modeBits = modeBits or 0x002
    if (PosixFilePermission.OTHERS_EXECUTE in permissions) modeBits = modeBits or 0x001
    return modeBits
}

private fun jvmCreationFileAttributes(
    path: Path,
    creationAttributes: CreationAttributes,
    operation: FilesystemOperation,
    operationDetail: String = operation.defaultOperationDetail,
): Array<FileAttribute<*>> {
    if (creationAttributes.isEmpty) {
        return emptyArray()
    }
    if (creationAttributes.windowsSecurityDescriptor != null) {
        throw FilesystemException(
            "Windows security descriptors are not supported on this JVM backend for $path",
            path = path,
            code = FilesystemErrorCode.UNSUPPORTED,
            operation = operation.tag(operationDetail),
        )
    }
    val posixPermissions = creationAttributes.posixPermissions ?: return emptyArray()
    return arrayOf(PosixFilePermissions.asFileAttribute(jvmPosixPermissions(posixPermissions.modeBits)))
}

private fun jvmPosixPermissions(modeBits: Int): Set<PosixFilePermission> =
    buildSet {
        if ((modeBits and 0x100) != 0) add(PosixFilePermission.OWNER_READ)
        if ((modeBits and 0x080) != 0) add(PosixFilePermission.OWNER_WRITE)
        if ((modeBits and 0x040) != 0) add(PosixFilePermission.OWNER_EXECUTE)
        if ((modeBits and 0x020) != 0) add(PosixFilePermission.GROUP_READ)
        if ((modeBits and 0x010) != 0) add(PosixFilePermission.GROUP_WRITE)
        if ((modeBits and 0x008) != 0) add(PosixFilePermission.GROUP_EXECUTE)
        if ((modeBits and 0x004) != 0) add(PosixFilePermission.OTHERS_READ)
        if ((modeBits and 0x002) != 0) add(PosixFilePermission.OTHERS_WRITE)
        if ((modeBits and 0x001) != 0) add(PosixFilePermission.OTHERS_EXECUTE)
    }

private fun jvmUnixIdAttributeValue(path: Path, ownerId: Uid): Int {
    require(ownerId.value <= UInt.MAX_VALUE.toULong()) {
        "UID ${ownerId.value} is out of range for JVM unix:uid attribute on $path"
    }
    return ownerId.value.toUInt().toInt()
}

private fun jvmUnixIdAttributeValue(path: Path, groupId: Gid): Int {
    require(groupId.value <= UInt.MAX_VALUE.toULong()) {
        "GID ${groupId.value} is out of range for JVM unix:gid attribute on $path"
    }
    return groupId.value.toUInt().toInt()
}

private fun lockLength(
    offset: Long,
    length: Long,
): Long =
    if (length == 0L) {
        Long.MAX_VALUE - offset
    } else {
        length
    }

internal fun desktopJvmFilesystemCapabilities(
    osName: String = System.getProperty("os.name") ?: "unknown",
    mappedBufferCleanerAvailable: Boolean = JVM_MAPPED_BUFFER_CLEANER != null,
): FilesystemCapabilities =
    FilesystemCapabilities(
        dataOnlySync = CapabilityGuarantee.BEST_EFFORT,
        fullSync = CapabilityGuarantee.GUARANTEED,
        directorySync =
            if (osName.startsWith("Windows", ignoreCase = true)) {
                CapabilityGuarantee.UNAVAILABLE
            } else {
                CapabilityGuarantee.BEST_EFFORT
            },
        atomicReplace = CapabilityGuarantee.BEST_EFFORT,
        noReplaceMove = CapabilityGuarantee.GUARANTEED,
        atomicAppend = CapabilityGuarantee.BEST_EFFORT,
        noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
        replaceDurability =
            if (osName.startsWith("Windows", ignoreCase = true)) {
                ReplaceDurability.NO_DIRECTORY_DURABILITY
            } else {
                ReplaceDurability.FULLY_DURABLE
            },
        preallocation = CapabilityGuarantee.BEST_EFFORT,
        holePunching = CapabilityGuarantee.UNAVAILABLE,
        rangeLocks = CapabilityGuarantee.GUARANTEED,
        memoryMap =
            if (mappedBufferCleanerAvailable) {
                CapabilityGuarantee.GUARANTEED
            } else {
                CapabilityGuarantee.BEST_EFFORT
            },
        directMappedViews = CapabilityGuarantee.BEST_EFFORT,
        creationTimestamp = CapabilityGuarantee.BEST_EFFORT,
    )

internal fun desktopJvmMetadataPreservationCapabilities(
    osName: String = System.getProperty("os.name") ?: "unknown",
): MetadataPreservationCapabilities =
    metadataPreservationCapabilitiesOf(
        MetadataPreservationAspect.LAST_MODIFIED_TIME to CapabilityGuarantee.BEST_EFFORT,
        MetadataPreservationAspect.LAST_ACCESSED_TIME to CapabilityGuarantee.BEST_EFFORT,
        MetadataPreservationAspect.CREATION_TIME to CapabilityGuarantee.BEST_EFFORT,
        MetadataPreservationAspect.OWNER to CapabilityGuarantee.BEST_EFFORT,
        MetadataPreservationAspect.GROUP to CapabilityGuarantee.BEST_EFFORT,
        MetadataPreservationAspect.ACL to CapabilityGuarantee.BEST_EFFORT,
        MetadataPreservationAspect.DOS_ATTRIBUTES to CapabilityGuarantee.BEST_EFFORT,
        MetadataPreservationAspect.POSIX_MODE to CapabilityGuarantee.BEST_EFFORT,
    )

internal fun androidJvmFilesystemCapabilities(
    mappedBufferCleanerAvailable: Boolean = JVM_MAPPED_BUFFER_CLEANER != null,
): FilesystemCapabilities =
    FilesystemCapabilities(
        dataOnlySync = CapabilityGuarantee.BEST_EFFORT,
        fullSync = CapabilityGuarantee.GUARANTEED,
        directorySync = CapabilityGuarantee.UNAVAILABLE,
        atomicReplace = CapabilityGuarantee.BEST_EFFORT,
        noReplaceMove = CapabilityGuarantee.GUARANTEED,
        atomicAppend = CapabilityGuarantee.BEST_EFFORT,
        noSymlinkPathResolution = CapabilityGuarantee.BEST_EFFORT,
        replaceDurability = ReplaceDurability.NO_DIRECTORY_DURABILITY,
        preallocation = CapabilityGuarantee.BEST_EFFORT,
        holePunching = CapabilityGuarantee.UNAVAILABLE,
        rangeLocks = CapabilityGuarantee.GUARANTEED,
        memoryMap =
            if (mappedBufferCleanerAvailable) {
                CapabilityGuarantee.GUARANTEED
            } else {
                CapabilityGuarantee.BEST_EFFORT
            },
        directMappedViews = CapabilityGuarantee.BEST_EFFORT,
        creationTimestamp = CapabilityGuarantee.BEST_EFFORT,
    )

internal fun androidJvmMetadataPreservationCapabilities(): MetadataPreservationCapabilities =
    metadataPreservationCapabilitiesOf(
        MetadataPreservationAspect.LAST_MODIFIED_TIME to CapabilityGuarantee.BEST_EFFORT,
        MetadataPreservationAspect.LAST_ACCESSED_TIME to CapabilityGuarantee.BEST_EFFORT,
        MetadataPreservationAspect.CREATION_TIME to CapabilityGuarantee.BEST_EFFORT,
        MetadataPreservationAspect.OWNER to CapabilityGuarantee.BEST_EFFORT,
        MetadataPreservationAspect.GROUP to CapabilityGuarantee.BEST_EFFORT,
        MetadataPreservationAspect.POSIX_MODE to CapabilityGuarantee.BEST_EFFORT,
    )

internal val ANDROID_FILESYSTEM_CAPABILITIES = androidJvmFilesystemCapabilities()
internal val ANDROID_METADATA_PRESERVATION_CAPABILITIES = androidJvmMetadataPreservationCapabilities()

private fun jvmUnsupportedWindowsSecurityDescriptor(
    path: Path,
    operationKind: FilesystemOperation,
    operationDetail: String,
): Nothing {
    throw FilesystemException(
        "Windows security descriptors are not supported on this JVM backend for $path",
        path = path,
        code = FilesystemErrorCode.UNSUPPORTED,
        operationKind = operationKind,
        operationDetail = operationDetail,
    )
}

private fun jvmAclEntry(entry: AclEntry): FileAclEntry =
    FileAclEntry(
        principal =
            AclPrincipal(
                name = entry.principal().name,
                kind =
                    when (entry.principal()) {
                        is GroupPrincipal -> AclPrincipalKind.GROUP
                        is UserPrincipal -> AclPrincipalKind.USER
                        else -> AclPrincipalKind.UNKNOWN
                    },
            ),
        type =
            when (entry.type()) {
                AclEntryType.ALLOW -> FileAclEntryType.ALLOW
                AclEntryType.DENY -> FileAclEntryType.DENY
                AclEntryType.AUDIT -> FileAclEntryType.AUDIT
                AclEntryType.ALARM -> FileAclEntryType.ALARM
            },
        permissions = entry.permissions().mapTo(linkedSetOf(), ::commonAclPermission),
        flags = entry.flags().mapTo(linkedSetOf(), ::commonAclFlag),
    )

private fun jvmAclEntry(
    entry: FileAclEntry,
    lookup: java.nio.file.attribute.UserPrincipalLookupService,
): AclEntry {
    val principal =
        when (entry.principal.kind) {
            AclPrincipalKind.GROUP -> lookup.lookupPrincipalByGroupName(entry.principal.name)
            else -> lookup.lookupPrincipalByName(entry.principal.name)
        }
    val builder = AclEntry.newBuilder()
    builder.setPrincipal(principal)
    builder.setType(jvmAclType(entry.type))
    builder.setPermissions(entry.permissions.mapTo(linkedSetOf(), ::jvmAclPermission))
    builder.setFlags(entry.flags.mapTo(linkedSetOf(), ::jvmAclFlag))
    return builder.build()
}

private fun commonAclPermission(permission: AclEntryPermission): FileAclPermission =
    when (permission) {
        AclEntryPermission.READ_DATA -> FileAclPermission.READ_DATA
        AclEntryPermission.WRITE_DATA -> FileAclPermission.WRITE_DATA
        AclEntryPermission.APPEND_DATA -> FileAclPermission.APPEND_DATA
        AclEntryPermission.READ_NAMED_ATTRS -> FileAclPermission.READ_NAMED_ATTRIBUTES
        AclEntryPermission.WRITE_NAMED_ATTRS -> FileAclPermission.WRITE_NAMED_ATTRIBUTES
        AclEntryPermission.EXECUTE -> FileAclPermission.EXECUTE
        AclEntryPermission.DELETE_CHILD -> FileAclPermission.DELETE_CHILD
        AclEntryPermission.READ_ATTRIBUTES -> FileAclPermission.READ_ATTRIBUTES
        AclEntryPermission.WRITE_ATTRIBUTES -> FileAclPermission.WRITE_ATTRIBUTES
        AclEntryPermission.DELETE -> FileAclPermission.DELETE
        AclEntryPermission.READ_ACL -> FileAclPermission.READ_ACL
        AclEntryPermission.WRITE_ACL -> FileAclPermission.WRITE_ACL
        AclEntryPermission.WRITE_OWNER -> FileAclPermission.WRITE_OWNER
        AclEntryPermission.SYNCHRONIZE -> FileAclPermission.SYNCHRONIZE
    }

private fun jvmAclPermission(permission: FileAclPermission): AclEntryPermission =
    when (permission) {
        FileAclPermission.READ_DATA -> AclEntryPermission.READ_DATA
        FileAclPermission.WRITE_DATA -> AclEntryPermission.WRITE_DATA
        FileAclPermission.APPEND_DATA -> AclEntryPermission.APPEND_DATA
        FileAclPermission.READ_NAMED_ATTRIBUTES -> AclEntryPermission.READ_NAMED_ATTRS
        FileAclPermission.WRITE_NAMED_ATTRIBUTES -> AclEntryPermission.WRITE_NAMED_ATTRS
        FileAclPermission.EXECUTE -> AclEntryPermission.EXECUTE
        FileAclPermission.DELETE_CHILD -> AclEntryPermission.DELETE_CHILD
        FileAclPermission.READ_ATTRIBUTES -> AclEntryPermission.READ_ATTRIBUTES
        FileAclPermission.WRITE_ATTRIBUTES -> AclEntryPermission.WRITE_ATTRIBUTES
        FileAclPermission.DELETE -> AclEntryPermission.DELETE
        FileAclPermission.READ_ACL -> AclEntryPermission.READ_ACL
        FileAclPermission.WRITE_ACL -> AclEntryPermission.WRITE_ACL
        FileAclPermission.WRITE_OWNER -> AclEntryPermission.WRITE_OWNER
        FileAclPermission.SYNCHRONIZE -> AclEntryPermission.SYNCHRONIZE
    }

private fun commonAclFlag(flag: AclEntryFlag): FileAclFlag =
    when (flag) {
        AclEntryFlag.FILE_INHERIT -> FileAclFlag.FILE_INHERIT
        AclEntryFlag.DIRECTORY_INHERIT -> FileAclFlag.DIRECTORY_INHERIT
        AclEntryFlag.NO_PROPAGATE_INHERIT -> FileAclFlag.NO_PROPAGATE_INHERIT
        AclEntryFlag.INHERIT_ONLY -> FileAclFlag.INHERIT_ONLY
    }

private fun jvmAclFlag(flag: FileAclFlag): AclEntryFlag =
    when (flag) {
        FileAclFlag.FILE_INHERIT -> AclEntryFlag.FILE_INHERIT
        FileAclFlag.DIRECTORY_INHERIT -> AclEntryFlag.DIRECTORY_INHERIT
        FileAclFlag.NO_PROPAGATE_INHERIT -> AclEntryFlag.NO_PROPAGATE_INHERIT
        FileAclFlag.INHERIT_ONLY -> AclEntryFlag.INHERIT_ONLY
    }

private fun jvmAclType(type: FileAclEntryType): AclEntryType =
    when (type) {
        FileAclEntryType.ALLOW -> AclEntryType.ALLOW
        FileAclEntryType.DENY -> AclEntryType.DENY
        FileAclEntryType.AUDIT -> AclEntryType.AUDIT
        FileAclEntryType.ALARM -> AclEntryType.ALARM
    }

private inline fun <T> jvmFilesystem(
    path: Path,
    operation: OperationTag,
    block: () -> T,
): T =
    try {
        block()
    } catch (e: FilesystemException) {
        throw e
    } catch (e: Exception) {
        throw jvmFilesystemException(operation, path, e)
    }

private inline fun <T> jvmFilesystem(
    path: Path,
    operationKind: FilesystemOperation,
    operationDetail: String = operationKind.defaultOperationDetail,
    block: () -> T,
): T = jvmFilesystem(path, OperationTag(operationKind, operationDetail), block)

private fun jvmFilesystemException(
    operation: OperationTag,
    path: Path,
    cause: Exception,
    targetPath: Path? = null,
): FilesystemException {
    val code = jvmFilesystemErrorCode(cause, path = path, targetPath = targetPath)

    val detail = cause.message?.takeIf { it.isNotBlank() } ?: cause::class.simpleName ?: "unknown error"
    val subject =
        if (targetPath != null) {
            "$path -> $targetPath"
        } else {
            path.toString()
        }
    return FilesystemException(
        "${operation.detail} failed for $subject: $detail",
        path = path,
        targetPath = targetPath,
        code = code,
        operation = operation,
        platformError = FilesystemPlatformError.JvmExceptionType(cause.javaClass.name),
        cause = cause,
    )
}

private fun jvmFilesystemException(
    operationKind: FilesystemOperation,
    path: Path,
    cause: Exception,
    targetPath: Path? = null,
    operationDetail: String = operationKind.defaultOperationDetail,
): FilesystemException =
    jvmFilesystemException(
        operation = OperationTag(operationKind, operationDetail),
        path = path,
        cause = cause,
        targetPath = targetPath,
    )

internal fun jvmFilesystemErrorCode(
    cause: Exception,
    path: Path? = null,
    targetPath: Path? = null,
): FilesystemErrorCode =
    when (cause) {
        is NoSuchFileException -> FilesystemErrorCode.NOT_FOUND
        is NotDirectoryException -> FilesystemErrorCode.NOT_DIRECTORY
        is FileAlreadyExistsException -> FilesystemErrorCode.ALREADY_EXISTS
        is DirectoryNotEmptyException -> FilesystemErrorCode.DIRECTORY_NOT_EMPTY
        is AccessDeniedException -> FilesystemErrorCode.ACCESS_DENIED
        is AtomicMoveNotSupportedException -> atomicMoveErrorCode(cause, path, targetPath)
        is OverlappingFileLockException -> FilesystemErrorCode.WOULD_BLOCK
        is NonReadableChannelException,
        is NonWritableChannelException,
            -> FilesystemErrorCode.ACCESS_DENIED
        is IllegalArgumentException -> FilesystemErrorCode.INVALID_ARGUMENT
        is UnsupportedOperationException -> FilesystemErrorCode.UNSUPPORTED
        is ClosedChannelException -> FilesystemErrorCode.IO
        is JvmPathException -> compatibilityFilesystemCodeFromPathException(cause)
        is IOException -> FilesystemErrorCode.IO
        else -> FilesystemErrorCode.UNKNOWN
    }

private fun compatibilityFilesystemCodeFromPathException(cause: JvmPathException): FilesystemErrorCode =
    compatibilityPathExceptionReasonCode(cause) ?: FilesystemErrorCode.IO

private fun isMissingStatException(cause: Exception): Boolean =
    when (cause) {
        is NoSuchFileException,
        is NotDirectoryException,
            -> true
        is JvmPathException -> compatibilityPathExceptionReasonCode(cause) == FilesystemErrorCode.NOT_DIRECTORY
        else -> false
    }

private fun atomicMoveErrorCode(
    cause: AtomicMoveNotSupportedException,
    path: Path? = null,
    targetPath: Path? = null,
): FilesystemErrorCode =
    when (isCrossDeviceAtomicMoveByPath(path, targetPath)) {
        true -> FilesystemErrorCode.CROSS_DEVICE
        false -> FilesystemErrorCode.UNSUPPORTED
        null ->
            if (compatibilityCrossDeviceAtomicMoveReason(cause.reason)) {
                FilesystemErrorCode.CROSS_DEVICE
            } else {
                FilesystemErrorCode.UNSUPPORTED
            }
    }

// Last-ditch fallback for generic provider exceptions when subtype information is unavailable.
private fun compatibilityPathExceptionReasonCode(cause: JvmPathException): FilesystemErrorCode? =
    when {
        cause.reason?.contains("not a directory", ignoreCase = true) == true ->
            FilesystemErrorCode.NOT_DIRECTORY
        cause.reason?.contains("is a directory", ignoreCase = true) == true ->
            FilesystemErrorCode.IS_DIRECTORY
        else -> null
    }

private fun isCrossDeviceAtomicMoveByPath(
    path: Path?,
    targetPath: Path?,
): Boolean? {
    if (path == null || targetPath == null) {
        return null
    }
    val sourceStore = tryJvmFileStoreKey(nioPathOf(path)) ?: return null
    val targetStore = tryJvmFileStoreKey(nioPathOf(targetPath)) ?: return null
    return sourceStore != targetStore
}

private data class JvmFileStoreKey(
    val name: String,
    val type: String,
)

private fun tryJvmFileStoreKey(path: java.nio.file.Path): JvmFileStoreKey? {
    var current: java.nio.file.Path? = path
    while (current != null) {
        try {
            val store = Files.getFileStore(current)
            return JvmFileStoreKey(
                name = store.name(),
                type = store.type(),
            )
        } catch (_: Exception) {
            current = current.parent
        }
    }
    return null
}

private fun compatibilityCrossDeviceAtomicMoveReason(reason: String?): Boolean {
    val normalized = reason?.trim()?.lowercase() ?: return false
    return "cross-device" in normalized ||
        "cross device" in normalized ||
        "different file system" in normalized ||
        "different filesystem" in normalized ||
        "exdev" in normalized
}

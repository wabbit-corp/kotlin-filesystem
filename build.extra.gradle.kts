import org.gradle.api.NamedDomainObjectCollection

fun invokeCompatible(target: Any, name: String, vararg args: Any?): Any? {
    val methods = target.javaClass.methods.filter { it.name == name }
    for (method in methods) {
        val invocationArgs = buildInvocationArguments(method.parameterTypes, method.isVarArgs, args) ?: continue
        return method.invoke(target, *invocationArgs)
    }
    error("Could not find compatible method $name on ${target.javaClass.name}")
}

fun buildInvocationArguments(
    parameterTypes: Array<Class<*>>,
    isVarArgs: Boolean,
    args: Array<out Any?>,
): Array<Any?>? {
    if (!isVarArgs) {
        if (parameterTypes.size != args.size) return null
        val invocationArgs = arrayOfNulls<Any>(args.size)
        for (index in args.indices) {
            val argument = args[index]
            if (!isAssignableTo(parameterTypes[index], argument)) return null
            invocationArgs[index] = argument
        }
        return invocationArgs
    }

    val fixedCount = parameterTypes.size - 1
    if (args.size < fixedCount) return null

    val invocationArgs = arrayOfNulls<Any>(parameterTypes.size)
    for (index in 0 until fixedCount) {
        val argument = args[index]
        if (!isAssignableTo(parameterTypes[index], argument)) return null
        invocationArgs[index] = argument
    }

    val varargComponentType = parameterTypes.last().componentType ?: return null
    val varargValues = java.lang.reflect.Array.newInstance(varargComponentType, args.size - fixedCount)
    for (index in fixedCount until args.size) {
        val argument = args[index]
        if (!isAssignableTo(varargComponentType, argument)) return null
        java.lang.reflect.Array.set(varargValues, index - fixedCount, argument)
    }
    invocationArgs[fixedCount] = varargValues
    return invocationArgs
}

fun isAssignableTo(parameterType: Class<*>, argument: Any?): Boolean {
    if (argument == null) {
        return !parameterType.isPrimitive
    }
    return wrap(parameterType).isAssignableFrom(argument.javaClass)
}

fun wrap(type: Class<*>): Class<*> =
    when (type) {
        java.lang.Boolean.TYPE -> java.lang.Boolean::class.java
        java.lang.Byte.TYPE -> java.lang.Byte::class.java
        java.lang.Character.TYPE -> java.lang.Character::class.java
        java.lang.Short.TYPE -> java.lang.Short::class.java
        java.lang.Integer.TYPE -> java.lang.Integer::class.java
        java.lang.Long.TYPE -> java.lang.Long::class.java
        java.lang.Float.TYPE -> java.lang.Float::class.java
        java.lang.Double.TYPE -> java.lang.Double::class.java
        java.lang.Void.TYPE -> java.lang.Void::class.java
        else -> type
    }

fun reflectedProperty(target: Any, propertyName: String): Any? {
    val capitalized = propertyName.replaceFirstChar { it.uppercase() }
    return runCatching { invokeCompatible(target, "get$capitalized") }
        .recoverCatching { invokeCompatible(target, "is$capitalized") }
        .getOrElse { error("Could not resolve property $propertyName on ${target.javaClass.name}") }
}

fun registerFilesystemInterop(
    target: Any,
    name: String,
    defFileName: String,
) {
    val compilations = reflectedProperty(target, "compilations") as NamedDomainObjectCollection<*>
    val mainCompilation = compilations.getByName("main")
    val cinterops = reflectedProperty(mainCompilation, "cinterops") as NamedDomainObjectCollection<*>
    val interop = checkNotNull(invokeCompatible(cinterops, "maybeCreate", name))
    invokeCompatible(interop, "defFile", project.file("src/nativeInterop/cinterop/$defFileName"))
    invokeCompatible(interop, "includeDirs", project.file("src/nativeInterop/cinterop"))
}

val kotlinExtension = extensions.getByName("kotlin")
val targets = reflectedProperty(kotlinExtension, "targets") as NamedDomainObjectCollection<*>

fun registerForTarget(
    targetName: String,
    interops: List<Pair<String, String>>,
) {
    val target = targets.findByName(targetName) ?: return
    interops.forEach { (name, defFileName) ->
        registerFilesystemInterop(target, name, defFileName)
    }
}

registerForTarget(
    "linuxX64",
    listOf(
        "posix_raw" to "posix_raw.def",
        "linux_clone" to "linux_clone.def",
        "linux_fastcopy" to "linux_fastcopy.def",
        "linux_timestamps" to "linux_timestamps.def",
        "linux_move_noreplace" to "linux_move_noreplace.def",
    ),
)
registerForTarget(
    "macosX64",
    listOf(
        "apple_copyfile" to "apple_copyfile.def",
        "posix_raw" to "posix_raw.def",
        "apple_timestamps" to "apple_timestamps.def",
        "apple_move_noreplace" to "apple_move_noreplace.def",
    ),
)
registerForTarget(
    "macosArm64",
    listOf(
        "apple_copyfile" to "apple_copyfile.def",
        "posix_raw" to "posix_raw.def",
        "apple_timestamps" to "apple_timestamps.def",
        "apple_move_noreplace" to "apple_move_noreplace.def",
    ),
)
registerForTarget(
    "iosArm64",
    listOf(
        "apple_copyfile" to "apple_copyfile.def",
        "posix_raw" to "posix_raw.def",
        "apple_timestamps" to "apple_timestamps.def",
        "apple_move_noreplace" to "apple_move_noreplace.def",
    ),
)
registerForTarget(
    "iosSimulatorArm64",
    listOf(
        "apple_copyfile" to "apple_copyfile.def",
        "posix_raw" to "posix_raw.def",
        "apple_timestamps" to "apple_timestamps.def",
        "apple_move_noreplace" to "apple_move_noreplace.def",
    ),
)
registerForTarget(
    "mingwX64",
    listOf(
        "windows_file_id" to "windows_file_id.def",
        "windows_random" to "windows_random.def",
    ),
)

val isMacHost = System.getProperty("os.name").startsWith("Mac", ignoreCase = true)
val appleFrameworkVerificationTarget =
    when {
        !isMacHost -> null
        System.getProperty("os.arch").contains("arm64", ignoreCase = true) ||
            System.getProperty("os.arch").contains("aarch64", ignoreCase = true) -> "macosArm64"
        else -> "macosX64"
    }

val verifyAppleFrameworkThrowsAnnotations =
    tasks.register("verifyAppleFrameworkThrowsAnnotations") {
        group = "verification"
        description = "Verifies that the generated Apple framework header exports binary-view failures as NSError-producing APIs."

        val targetName = appleFrameworkVerificationTarget
        val headerFileProvider =
            targetName?.let {
                layout.buildDirectory.file("bin/$it/debugFramework/Filesystem.framework/Headers/Filesystem.h")
            }
        if (targetName != null) {
            dependsOn("linkDebugFramework${targetName.replaceFirstChar { it.uppercase() }}")
        }

        onlyIf { targetName != null }

        doLast {
            val resolvedTarget = checkNotNull(targetName)
            val header = checkNotNull(headerFileProvider).get().asFile
            check(header.isFile) {
                "Expected generated framework header at ${header.absolutePath}"
            }

            val headerText = header.readText()
            val requiredThrowingPatterns =
                listOf(
                    "BinaryReadableView.getByte" to Regex("""(?m)^- \(int8_t\)getByteOffset:\(int64_t\)offset error:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "BinaryReadableView.getU16Be" to Regex("""(?m)^- \(uint16_t\)getU16BeOffset:\(int64_t\)offset error:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "BinaryReadableView.getU16Le" to Regex("""(?m)^- \(uint16_t\)getU16LeOffset:\(int64_t\)offset error:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "BinaryReadableView.getU32Be" to Regex("""(?m)^- \(uint32_t\)getU32BeOffset:\(int64_t\)offset error:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "BinaryReadableView.getU32Le" to Regex("""(?m)^- \(uint32_t\)getU32LeOffset:\(int64_t\)offset error:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "BinaryReadableView.getU64Be" to Regex("""(?m)^- \(uint64_t\)getU64BeOffset:\(int64_t\)offset error:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "BinaryReadableView.getU64Le" to Regex("""(?m)^- \(uint64_t\)getU64LeOffset:\(int64_t\)offset error:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "BinaryReadableView.readBytes" to Regex("""(?m)^- \(FilesystemKotlinByteArray \* _Nullable\)readBytesSourceOffset:\(int64_t\)sourceOffset byteCount:\(int32_t\)byteCount error:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "BinaryReadableView.readInto" to Regex("""(?m)^- \(int32_t\)readIntoDestination:\(FilesystemKotlinByteArray \*\)destination destinationOffset:\(int32_t\)destinationOffset sourceOffset:\(int64_t\)sourceOffset byteCount:\(int32_t\)byteCount error:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "BinaryWritableView.putU16Be" to Regex("""(?m)^- \(BOOL\)putU16BeOffset:\(int64_t\)offset value:\(uint16_t\)value error:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "BinaryWritableView.putU16Le" to Regex("""(?m)^- \(BOOL\)putU16LeOffset:\(int64_t\)offset value:\(uint16_t\)value error:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "BinaryWritableView.putU32Be" to Regex("""(?m)^- \(BOOL\)putU32BeOffset:\(int64_t\)offset value:\(uint32_t\)value error:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "BinaryWritableView.putU32Le" to Regex("""(?m)^- \(BOOL\)putU32LeOffset:\(int64_t\)offset value:\(uint32_t\)value error:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "BinaryWritableView.putU64Be" to Regex("""(?m)^- \(BOOL\)putU64BeOffset:\(int64_t\)offset value:\(uint64_t\)value error:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "BinaryWritableView.putU64Le" to Regex("""(?m)^- \(BOOL\)putU64LeOffset:\(int64_t\)offset value:\(uint64_t\)value error:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "BinaryWritableView.setByte" to Regex("""(?m)^- \(BOOL\)setByteOffset:\(int64_t\)offset value:\(int8_t\)value error:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "BinaryWritableView.writeFrom" to Regex("""(?m)^- \(int32_t\)writeFromSource:\(FilesystemKotlinByteArray \*\)source sourceOffset:\(int32_t\)sourceOffset destinationOffset:\(int64_t\)destinationOffset byteCount:\(int32_t\)byteCount error:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "ReadableMemoryMappedWindow.get(Int)" to Regex("""(?m)^- \(int8_t\)getIndex:\(int32_t\)index error:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "ReadableMemoryMappedWindow.get(Long)" to Regex("""(?m)^- \(int8_t\)getIndex:\(int64_t\)index error_:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "MemoryMappedWindow.set(Int)" to Regex("""(?m)^- \(BOOL\)setIndex:\(int32_t\)index value:\(int8_t\)value error:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "MemoryMappedWindow.set(Long)" to Regex("""(?m)^- \(BOOL\)setIndex:\(int64_t\)index value:\(int8_t\)value error_:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.readAllBytes" to Regex("""(?m)^\+ \(FilesystemKotlinByteArray \* _Nullable\)readAllBytes:\(id<FilesystemReadableFileHandle>\)receiver error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.readAtMostAt(file)" to Regex("""(?m)^\+ \(int32_t\)readAtMostAt:\(id<FilesystemReadableFileHandle>\)receiver .* error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.readAtMostAt(mapped)" to Regex("""(?m)^\+ \(int32_t\)readAtMostAt:\(id<FilesystemReadableMemoryMappedRegion>\)receiver .* error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.readBytes(window)" to Regex("""(?m)^\+ \(FilesystemKotlinByteArray \* _Nullable\)readBytes:\(id<FilesystemMemoryMappedWindow>\)receiver .* error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.readBytesAt(file)" to Regex("""(?m)^\+ \(FilesystemKotlinByteArray \* _Nullable\)readBytesAt:\(id<FilesystemReadableFileHandle>\)receiver .* error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.readBytesAt(mapped)" to Regex("""(?m)^\+ \(FilesystemKotlinByteArray \* _Nullable\)readBytesAt:\(id<FilesystemReadableMemoryMappedRegion>\)receiver .* error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.readExactlyAt(file)" to Regex("""(?m)^\+ \(int32_t\)readExactlyAt:\(id<FilesystemReadableFileHandle>\)receiver .* error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.readExactlyAt(mapped)" to Regex("""(?m)^\+ \(int32_t\)readExactlyAt:\(id<FilesystemReadableMemoryMappedRegion>\)receiver .* error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.readFullyAt(file)" to Regex("""(?m)^\+ \(int32_t\)readFullyAt:\(id<FilesystemReadableFileHandle>\)receiver .* error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.readFullyAt(mapped)" to Regex("""(?m)^\+ \(int32_t\)readFullyAt:\(id<FilesystemReadableMemoryMappedRegion>\)receiver .* error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.readInto(window)" to Regex("""(?m)^\+ \(int32_t\)readInto:\(id<FilesystemMemoryMappedWindow>\)receiver .* error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.readUpToAt(file)" to Regex("""(?m)^\+ \(int32_t\)readUpToAt:\(id<FilesystemReadableFileHandle>\)receiver .* error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.readUpToAt(mapped)" to Regex("""(?m)^\+ \(int32_t\)readUpToAt:\(id<FilesystemReadableMemoryMappedRegion>\)receiver .* error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.mapEntireReadOnly" to Regex("""(?m)^\+ \(id<FilesystemReadableMemoryMappedRegion> _Nullable\)mapEntireReadOnly:\(id<FilesystemReadableFileHandle>\)receiver offset:\(int64_t\)offset error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.mapEntireReadWrite" to Regex("""(?m)^\+ \(id<FilesystemMemoryMappedRegion> _Nullable\)mapEntireReadWrite:\(id<FilesystemFileHandle>\)receiver offset:\(int64_t\)offset error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.mapEntirePrivate" to Regex("""(?m)^\+ \(id<FilesystemMemoryMappedRegion> _Nullable\)mapEntirePrivate:\(id<FilesystemFileHandle>\)receiver offset:\(int64_t\)offset error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.doCopyTo" to Regex("""(?m)^\+ \(int64_t\)doCopyTo:\(id<FilesystemReadableFileHandle>\)receiver destination:\(id<FilesystemWritableFileHandle>\)destination bufferSize:\(int32_t\)bufferSize error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.doCopySparseTo" to Regex("""(?m)^\+ \(FilesystemCopyResult \* _Nullable\)doCopySparseTo:\(id<FilesystemReadableFileHandle>\)receiver destination:\(id<FilesystemWritableFileHandle>\)destination bufferSize:\(int32_t\)bufferSize error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.writeAllBytes" to Regex("""(?m)^\+ \(int32_t\)writeAllBytes:\(id<FilesystemWritableFileHandle>\)receiver source:\(FilesystemKotlinByteArray \*\)source sourceOffset:\(int32_t\)sourceOffset byteCount:\(int32_t\)byteCount error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.writeFrom(window)" to Regex("""(?m)^\+ \(int32_t\)writeFrom:\(id<FilesystemMemoryMappedWindow>\)receiver .* error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.writeFullyAt(mapped)" to Regex("""(?m)^\+ \(int32_t\)writeFullyAt:\(id<FilesystemMemoryMappedRegion>\)receiver .* error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                    "FilesystemKt.writeFullyAt(file)" to Regex("""(?m)^\+ \(int32_t\)writeFullyAt:\(id<FilesystemWritableFileHandle>\)receiver .* error_?:\(NSError \* _Nullable \* _Nullable\)error .*$"""),
                )
            val missingThrowingSignatures =
                requiredThrowingPatterns
                    .filterNot { (_, pattern) -> pattern.containsMatchIn(headerText) }
                    .map { it.first }
            check(missingThrowingSignatures.isEmpty()) {
                buildString {
                    appendLine("Generated Apple framework header is missing throwing binary-view exports:")
                    missingThrowingSignatures.forEach { appendLine(it) }
                    appendLine("Target: $resolvedTarget")
                    appendLine("Header: ${header.absolutePath}")
                }
            }
        }
    }

tasks.matching { it.name == "check" }.configureEach {
    if (isMacHost) {
        dependsOn(verifyAppleFrameworkThrowsAnnotations)
    }
}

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

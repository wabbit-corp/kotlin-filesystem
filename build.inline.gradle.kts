kotlin {
    val linuxX64Target = targets.getByName("linuxX64") as org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
    val statxInterop = linuxX64Target.compilations.getByName("main").cinterops.maybeCreate("statx")
    statxInterop.defFile(project.file("src/nativeInterop/cinterop/statx.def"))
    statxInterop.includeDirs(project.file("src/nativeInterop/cinterop"))

    val mingwX64Target = targets.getByName("mingwX64") as org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
    val ntdllInterop = mingwX64Target.compilations.getByName("main").cinterops.maybeCreate("ntdll")
    ntdllInterop.defFile(project.file("src/nativeInterop/cinterop/ntdll.def"))
    ntdllInterop.includeDirs(project.file("src/nativeInterop/cinterop"))
}

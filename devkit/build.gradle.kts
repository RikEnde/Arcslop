// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

plugins {
    kotlin("multiplatform")
}

// Cross-development for the Archimedes: a BBC BASIC V tokeniser, an ARM
// assembler in BASIC V's inline assembler syntax, and a writer for ADFS
// discs RISC OS can read. It knows nothing of the emulator; the tests use
// :archimedes to run what it builds, and :cpu's disassembler to check the
// assembler.
kotlin {
    jvm()
    macosArm64()
    macosX64()
    linuxArm64()
    linuxX64()
    mingwX64()

    sourceSets {
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(project(":cpu"))
        }
        jvmTest.dependencies { implementation(project(":archimedes")) }
    }
}

tasks.withType<Test>().configureEach {
    systemProperty("arcslop.romDirectory", rootProject.file("roms").absolutePath)
    inputs.file(rootProject.file("roms/riscos311.rom")).withPropertyName("riscOsRom")
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = true
    }
}

val mainCompilation = kotlin.jvm().compilations.getByName("main")

fun JavaExec.devkitCommand() {
    mainClass.set("arcslop.devkit.DevkitKt")
    classpath(mainCompilation.output.allOutputs)
    mainCompilation.runtimeDependencyFiles?.let { classpath(it) }
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("run") {
    group = "application"
    description = "Run the devkit command line from the project directory. Pass options with --args=\"...\"."
    devkitCommand()
}

// Every source in programs/ goes on one disc, programs/build/programs.adl.
tasks.register<JavaExec>("buildPrograms") {
    group = "build"
    description = "Build every program in programs/ onto a disc image in programs/build."
    devkitCommand()
    val programs = rootProject.file("programs")
    val output = rootProject.file("programs/build/programs.adl")
    inputs.files(fileTree(programs) { include("*.bas", "*.asm") }).withPropertyName("sources")
    outputs.file(output)
    args("--all", programs.path, "-o", output.path)
}

// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

plugins {
    kotlin("multiplatform")
}

kotlin {
    jvm()
    macosArm64()
    macosX64()
    linuxArm64()
    linuxX64()
    mingwX64()

    sourceSets {
        commonMain.dependencies { api(project(":cpu")) }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}

// The ROM stays a local input, never a resource packaged into the library.
tasks.withType<Test>().configureEach {
    systemProperty("arcslop.romDirectory", rootProject.file("roms").absolutePath)
    inputs.file(rootProject.file("roms/riscos311.rom")).withPropertyName("riscOsRom")
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = true
    }
}

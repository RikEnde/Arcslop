// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-FileCopyrightText: 2026 The Beebslop contributors
// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

plugins {
    kotlin("multiplatform")
}

// A Swing debugger for an ARM2 machine. It knows the CPU (:cpu) and nothing
// else: a machine plugs in through DebugSession and DebugTarget, and passes in
// its own names for addresses and SWIs. JVM-only, like :desktop.
kotlin {
    jvm()

    sourceSets {
        jvmMain.dependencies { api(project(":cpu")) }
        jvmTest.dependencies { implementation(kotlin("test")) }
    }
}

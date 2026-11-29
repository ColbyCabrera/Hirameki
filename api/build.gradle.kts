// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

import com.android.build.api.dsl.LibraryExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    alias(libs.plugins.android.library)
    id("maven-publish")
}

group = "com.ichi2.anki"
version = "2.0.0"

extensions.configure<LibraryExtension> {
    namespace = "com.ichi2.anki.api"
    compileSdk =
        libs.versions.compileSdk
            .get()
            .toInt()
    compileSdkMinor =
        libs.versions.compileSdkMinor
            .get()
            .toInt()

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        minSdk =
            libs.versions.minSdk
                .get()
                .toInt()
        buildConfigField(
            "String",
            "READ_WRITE_PERMISSION",
            "\"com.hirameki.flashcards.permission.READ_WRITE_DATABASE\"",
        )
        buildConfigField("String", "AUTHORITY", "\"com.hirameki.flashcards\"")
    }

    buildTypes {
        getByName("debug") {
            buildConfigField(
                "String",
                "READ_WRITE_PERMISSION",
                "\"com.hirameki.flashcards.debug.permission.READ_WRITE_DATABASE\"",
            )
            buildConfigField("String", "AUTHORITY", "\"com.hirameki.flashcards.debug\"")
        }
        getByName("release") {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    publishing {
        singleVariant("release") {
            withJavadocJar()
            withSourcesJar()
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
        checkTestSources = true
        explainIssues = false
        lintConfig = file("../lint-release.xml")
        showAll = true
        warningsAsErrors = true

        if (System.getenv("CI") == "true") {
            // 14853: we want this to appear in the IDE, but it adds noise to CI
            disable += "WrongThread"
        }
    }
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
        if (!name.contains("test", ignoreCase = true)) {
            freeCompilerArgs.add("-Xexplicit-api=strict")
        }
    }
}

dependencies {
    implementation(libs.androidx.annotation)
    implementation(libs.kotlin.stdlib)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.junit.vintage.engine)
    testImplementation(libs.junit.platform.launcher)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlin.test)

    lintChecks(project(":lint-rules"))
}

afterEvaluate {
    publishing {
        publications {
            register<MavenPublication>("release") {
                version = version
                groupId = group.toString()
                artifactId = "api"

                pom {
                    name = "AnkiDroid API"
                    description = "A programmatic API exported by AnkiDroid"
                    url = "https://github.com/ankidroid/Anki-Android/tree/main/api"
                    licenses {
                        license {
                            name = "GNU LESSER GENERAL PUBLIC LICENSE, v3"
                            url =
                                "https://github.com/ankidroid/Anki-Android/blob/main/api/COPYING.LESSER"
                        }
                    }
                    scm {
                        connection = "scm:git:git://github.com/ankidroid/Anki-Android.git"
                        url = "https://github.com/ankidroid/Anki-Android"
                    }
                }

                afterEvaluate {
                    from(components["release"])
                }
            }
        }
        repositories {
            maven {
                val releasesRepoUrl = layout.buildDirectory.dir("repos/releases")
                val snapshotsRepoUrl = layout.buildDirectory.dir("repos/snapshots")
                url =
                    uri(
                        if (version.toString().endsWith("SNAPSHOT")) {
                            snapshotsRepoUrl
                        } else {
                            releasesRepoUrl
                        },
                    )
            }
        }
    }
}

val zipReleaseProvider =
    tasks.register<Zip>("zipRelease") {
        description = "Zips the release repository artifacts."
        group = "publishing"
        dependsOn(tasks.named("publish"))
        from(layout.buildDirectory.dir("repos/releases"))
        destinationDirectory.set(layout.buildDirectory)
        archiveFileName.set("release-$version.zip")
    }

val generateRelease: TaskProvider<Task> =
    tasks.register("generateRelease") {
        description = "Generates and prints the release repository paths and zip location."
        group = "publishing"
        doLast {
            println("Release $version can be found at ${layout.buildDirectory.get()}/repos/releases/")
            println("Release $version zipped can be found ${layout.buildDirectory.get()}/release-$version.zip")
        }
    }

generateRelease.configure {
    dependsOn(tasks.named("publish"))
    dependsOn(zipReleaseProvider)
}

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Migracje bazy i opis synchronizowanych tabel są wspólne z aplikacją na komputer: jedno
// źródło prawdy w katalogu finanse, kopiowane do assets przy każdym buildzie. Dzięki temu
// telefon i komputer mają ten sam schemat bazy i ten sam format synchronizacji.
val finanseSource = rootProject.file("../finanse")
val migrationsSource = File(finanseSource, "migrations")
val generatedAssets = layout.buildDirectory.dir("generated/finanseAssets").get().asFile

val copyMigrations by tasks.registering(Sync::class) {
    from(migrationsSource) {
        include("*.sql")
        into("migrations")
    }
    from(finanseSource) { include("sync_spec.json") }
    into(generatedAssets)
}

android {
    namespace = "io.github.socek.finanse"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.socek.finanse"
        minSdk = 26
        targetSdk = 35
        // CI podaje numer uruchomienia, więc każda wersja jest nowsza od poprzedniej i
        // telefon (także Obtainium) rozpoznaje ją jako aktualizację.
        val buildNumber = System.getenv("APP_VERSION_CODE")?.toIntOrNull()
        versionCode = buildNumber ?: 2
        versionName = if (buildNumber != null) "0.2.$buildNumber" else "0.2.0"
    }

    signingConfigs {
        // Stały klucz w repozytorium, żeby każda kolejna wersja z CI instalowała się
        // jako aktualizacja, bez odinstalowania aplikacji i utraty danych.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    sourceSets {
        getByName("main") {
            assets.srcDir(generatedAssets)
        }
    }

    testOptions {
        unitTests.all {
            it.systemProperty("finanse.migrations", migrationsSource.absolutePath)
            it.systemProperty("finanse.spec", File(finanseSource, "sync_spec.json").absolutePath)
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

tasks.named("preBuild") { dependsOn(copyMigrations) }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.05.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")

    // Zgoda na dostęp do Google Drive (zakres drive.file) bez logowania w samej aplikacji.
    implementation("com.google.android.gms:play-services-auth:21.2.0")

    // SQLite dołączony do aplikacji: ta sama, nowa wersja na każdym telefonie, z funkcjami
    // JSON, których używają triggery dziennika zmian.
    implementation("androidx.sqlite:sqlite:2.5.1")
    implementation("androidx.sqlite:sqlite-bundled:2.5.1")

    testImplementation("junit:junit:4.13.2")
}

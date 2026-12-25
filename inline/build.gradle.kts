plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    `maven-publish`
    signing
}

group = "app.useinline"
version = "0.1.0"

android {
    namespace = "app.useinline"
    compileSdk = 36
    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isIncludeAndroidResources = true
    publishing.singleVariant("release") {
        withSourcesJar()
        withJavadocJar()
    }
}

kotlin {
    explicitApi()
    compilerOptions.jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
}

// The library itself needs nothing but Android.
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
}

// For Maven Central: ./gradlew :inline:bundleForMavenCentral, with SIGNING_KEY and SIGNING_PASSWORD set, makes the file to upload.
val release = layout.buildDirectory.dir("release")
publishing {
    repositories { maven { name = "release"; url = uri(release) } }
    publications.register<MavenPublication>("release") {
        artifactId = "inline"
        afterEvaluate { from(components["release"]) }
        pom {
            name = "Inline"
            description = "Shows your Inline waiting room in your Android app while there is a line."
            url = "https://useinline.app/docs/apps"
            licenses { license { name = "MIT License"; url = "https://opensource.org/license/mit" } }
            developers { developer { name = "Inline"; email = "contact@useinline.app"; organization = "Inline"; organizationUrl = "https://useinline.app" } }
            scm { url = "https://github.com/useinline-app/inline-android"; connection = "scm:git:https://github.com/useinline-app/inline-android.git" }
        }
    }
}
signing {
    val key = providers.environmentVariable("SIGNING_KEY").orNull
    isRequired = key != null
    if (key != null) {
        useInMemoryPgpKeys(key, providers.environmentVariable("SIGNING_PASSWORD").orNull)
        sign(publishing.publications)
    }
}
tasks.register<Zip>("bundleForMavenCentral") {
    dependsOn("publishReleasePublicationToReleaseRepository")
    from(release) { exclude("**/maven-metadata.xml*") }
    archiveFileName = "inline-$version.zip"
    destinationDirectory = layout.buildDirectory
}

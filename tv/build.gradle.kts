import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// Signed with the same key as the phone app (keystore/keystore.properties, never shared)
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

/**
 * The phone app's own YouTube lookup and video loading, used as they are. They are copied in at
 * build time, so a fix made for the phone reaches the TV too and nothing has to move out of :app.
 */
abstract class PhoneSources : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val from: DirectoryProperty
    @get:Input
    abstract val names: ListProperty<String>
    @get:OutputDirectory
    abstract val into: DirectoryProperty

    @TaskAction
    fun copy() {
        val out = into.get().asFile.apply { deleteRecursively(); mkdirs() }
        names.get().forEach { from.get().file(it).asFile.copyTo(out.resolve(it)) }
    }
}

val phoneSources = tasks.register<PhoneSources>("phoneSources") {
    from.set(rootProject.layout.projectDirectory.dir("app/src/main/java/com/streamo/app"))
    names.set(
        listOf(
            "data/NewPipeRepo.kt",
            "data/OkHttpDownloader.kt",
            "player/ChunkedDataSource.kt",
            "player/StreamSourceFactory.kt",
        )
    )
}

androidComponents {
    onVariants { variant ->
        variant.sources.kotlin?.addGeneratedSourceDirectory(phoneSources, PhoneSources::into)
    }
}

android {
    namespace = "com.streamo.tv"
    compileSdk {
        version = release(37) { minorApiLevel = 0 }
    }

    defaultConfig {
        applicationId = "com.streamo.tv"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file("keystore/" + keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "../app/proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf("META-INF/*.md", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
        // Belongs to the phone's screens, which the TV app doesn't have.
        jniLibs.excludes += "**/libandroidx.graphics.path.so"
    }

    testOptions.unitTests.isIncludeAndroidResources = true
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    coreLibraryDesugaring(libs.desugar)

    // Library, recommendations, sponsor skipping. Its phone screens are left out of the APK by R8.
    implementation(project(":shared"))

    implementation(libs.androidx.core)
    implementation(libs.leanback.grid)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.okhttp)
    implementation(libs.media3.hls)
    implementation(libs.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.coil.core)
    implementation(libs.coil.okhttp)
    implementation(libs.newpipe.extractor)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
}

tasks.withType<Test>().configureEach {
    systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
    // Lists are kept for the whole session, so every test class gets a fresh start.
    forkEvery = 1
    maxParallelForks = 2
    maxHeapSize = "768m"
    testLogging {
        events("passed", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

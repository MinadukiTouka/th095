import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

plugins {
    id("com.android.application")
}

val repoDir: File = rootDir.parentFile          // .../th095-port
val workspaceDir: File = repoDir.parentFile     // .../东方文花帖安卓移植
val thirdPartyDir: File = File(workspaceDir, "third_party")

fun prop(name: String): String? = (findProperty(name) as String?)?.takeIf { it.isNotBlank() }

val abiList = (prop("th095.abis") ?: "arm64-v8a").split(',').map { it.trim() }.filter { it.isNotEmpty() }
val minSdkLevel = (prop("th095.minSdk") ?: "21").toInt()
val appVersion = prop("th095.versionName") ?: "1.0.0"
val appChannel = prop("th095.channel") ?: "release"
val bundleGameData = (prop("th095.bundleGameData") ?: "false").toBoolean()

fun dataSourceDir(): File = File(prop("th095.data") ?: File(workspaceDir, "game-data/th095").path)

fun bundledFiles(): List<File> {
    val dir = dataSourceDir()
    val patches = listOf("th095_zh.zip", "th095_en.zip")
        .map { File(dir, it) }
        .filter { it.isFile }
    if (!bundleGameData) return patches
    val required = listOf("th095.dat", "thbgm.dat").map { name ->
        val file = File(dir, name)
        if (!file.isFile) throw GradleException("th095.data: $name not found in $dir")
        file
    }
    return required + patches
}

abstract class BundledAssets : DefaultTask() {
    @get:InputFiles abstract val files: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun run() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        out.mkdirs()
        files.files.forEach { it.copyTo(File(out, "th095/" + it.name.lowercase()), overwrite = true) }
    }
}

fun keyConfig(): Map<String, Any> {
    prop("th095.keystore")?.let { path ->
        val file = File(path).absoluteFile
        if (!file.isFile) throw GradleException("no keystore properties file $path")
        val properties = Properties().apply { file.inputStream().use { load(it) } }
        fun value(key: String) = properties.getProperty(key)?.trim()
            ?: throw GradleException("$path: missing $key")
        val store = File(value("storeFile")).let { if (it.isAbsolute) it else File(file.parentFile, it.path) }
        if (!store.isFile) throw GradleException("keystore named by $path not found")
        return mapOf("file" to store, "storePass" to value("storePassword"),
                     "alias" to value("keyAlias"), "keyPass" to value("keyPassword"))
    }
    val keyStore = File(prop("th095.debugKey") ?: File(workspaceDir, "secrets/debug.keystore").path).absoluteFile
    if (!keyStore.isFile) {
        keyStore.parentFile.mkdirs()
        val process = ProcessBuilder(
            "keytool", "-genkeypair", "-keystore", keyStore.path,
            "-storepass", "android", "-keypass", "android", "-alias", "th095debug",
            "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
            "-dname", "CN=th095 debug"
        ).redirectErrorStream(true).start()
        process.inputStream.readBytes()
        if (process.waitFor() != 0) throw GradleException("keytool failed for $keyStore")
    }
    return mapOf("file" to keyStore, "storePass" to "android",
                 "alias" to "th095debug", "keyPass" to "android")
}

android {
    namespace = "com.zun.th095"
    compileSdk = 36
    ndkVersion = "27.1.12297006"

    defaultConfig {
        applicationId = "com.zun.th095"
        minSdk = minSdkLevel
        targetSdk = 36
        versionCode = (prop("th095.versionCode") ?: "10000").toInt()
        versionName = appVersion
        ndk { abiFilters += abiList }
        externalNativeBuild { ndkBuild { } }
    }

    externalNativeBuild {
        ndkBuild { path = file("src/main/jni/Android.mk") }
    }

    signingConfigs {
        create("th095") {
            val key = keyConfig()
            storeFile = key["file"] as File
            storePassword = key["storePass"] as String
            keyAlias = key["alias"] as String
            keyPassword = key["keyPass"] as String
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
            enableV4Signing = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("th095")
            if (appChannel != "release") applicationIdSuffix = ".$appChannel"
            resValue("string", "app_name",
                if (appChannel == "release") "東方文花帖 ～ Shoot the Bullet"
                else "東方文花帖 ～ Shoot the Bullet $appChannel")
        }
        debug {
            applicationIdSuffix = ".debug"
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("th095")
            resValue("string", "app_name", "東方文花帖 ～ Shoot the Bullet debug")
        }
    }

    buildFeatures {
        resValues = true
        buildConfig = true
    }

    sourceSets {
        getByName("main") {
            java.srcDirs(
                "src/main/java",
                File(thirdPartyDir, "SDL2/android-project/app/src/main/java").path
            )
        }
    }

    androidResources {
        noCompress += listOf("dat")
    }

    packaging {
        // Android 5 cannot load uncompressed native libraries directly from
        // the APK (extractNativeLibs=false is only honoured from API 23).
        jniLibs { useLegacyPackaging = true }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

androidComponents {
    onVariants { variant ->
        val cap = variant.name.replaceFirstChar { it.uppercase() }
        val assets = tasks.register<BundledAssets>("bundledAssets$cap") {
            files.from(bundledFiles())
        }
        variant.sources.assets?.addGeneratedSourceDirectory(assets, BundledAssets::outputDir)
    }
}

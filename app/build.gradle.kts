plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.rootai"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.rootai"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "2.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    // Бинарник демона (librootaid.so) должен быть распакован на диск, чтобы его можно было запустить через su.
    packaging { jniLibs { useLegacyPackaging = true } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    // Собранный Gradle'ом демон (librootaid.so) подключается как jniLibs.
    sourceSets { getByName("main") { jniLibs.srcDir(layout.buildDirectory.dir("rustJniLibs").get().asFile) } }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.profileinstaller:profileinstaller:1.3.1")
}

// ───────────────────────── Автосборка Rust-демона ─────────────────────────
// При Build APK Gradle сам кросс-компилирует daemon/ под arm64-v8a и armeabi-v7a (NDK + Rust).
// Пропустить: ./gradlew assembleDebug -PskipDaemon
val daemonDir = rootProject.file("daemon")
val rustOut = layout.buildDirectory.dir("rustJniLibs").get().asFile

val buildDaemon = tasks.register("buildDaemon") {
    group = "rootai"
    description = "Кросс-компиляция Rust-демона под Android"
    inputs.dir(daemonDir.resolve("src"))
    inputs.file(daemonDir.resolve("Cargo.toml"))
    outputs.dir(rustOut)
    onlyIf { !project.hasProperty("skipDaemon") }

    doLast {
        val isWin = System.getProperty("os.name").lowercase().contains("win")
        val home = System.getProperty("user.home")
        val cargoBin = File(home, ".cargo/bin")
        val path = cargoBin.path + File.pathSeparator + (System.getenv("PATH") ?: "")

        fun tool(n: String): String {
            val f = File(cargoBin, n + if (isWin) ".exe" else "")
            return if (f.exists()) f.path else n
        }
        fun sh(cmd: List<String>, env: Map<String, String>, what: String) {
            logger.lifecycle("[daemon] " + cmd.joinToString(" "))
            val pb = ProcessBuilder(cmd).directory(daemonDir).redirectErrorStream(true)
            pb.environment().putAll(env)
            pb.environment()["PATH"] = path
            val p = try { pb.start() } catch (e: java.io.IOException) {
                throw GradleException(
                    "Не найден '${cmd[0]}'. Установите Rust (https://rustup.rs; в Windows ещё Visual Studio Build Tools - " +
                        "'Desktop development with C++'), затем ПЕРЕЗАПУСТИТЕ Android Studio."
                )
            }
            p.inputStream.bufferedReader().forEachLine { logger.lifecycle(it) }
            if (p.waitFor() != 0) throw GradleException(
                "$what: ошибка сборки демона (см. вывод выше). Если там 'link.exe not found' - установите " +
                    "Visual Studio Build Tools с пунктом 'Desktop development with C++'."
            )
        }

        // NDK: ANDROID_NDK_HOME -> самый свежий в SDK -> тот, что выберет AGP (при необходимости скачает сам)
        fun findNdk(): File {
            System.getenv("ANDROID_NDK_HOME")?.let { File(it) }?.takeIf { it.resolve("toolchains/llvm/prebuilt").exists() }?.let { return it }
            val sdk = androidComponents.sdkComponents.sdkDirectory.get().asFile
            sdk.resolve("ndk").listFiles()
                ?.filter { it.resolve("toolchains/llvm/prebuilt").exists() }
                ?.maxByOrNull { it.name }?.let { return it }
            return androidComponents.sdkComponents.ndkDirectory.get().asFile
        }
        val ndk = findNdk()
        logger.lifecycle("[daemon] NDK: $ndk")
        val tag = ndk.resolve("toolchains/llvm/prebuilt").listFiles()!!.first().name
        val bin = ndk.resolve("toolchains/llvm/prebuilt/$tag/bin")
        val ext = if (isWin) ".cmd" else ""
        val api = 26

        // abi, rust target, имя clang
        val targets = listOf(
            Triple("arm64-v8a", "aarch64-linux-android", "aarch64-linux-android$api-clang$ext"),
            Triple("armeabi-v7a", "armv7-linux-androideabi", "armv7a-linux-androideabi$api-clang$ext")
        )
        sh(listOf(tool("rustup"), "target", "add") + targets.map { it.second }, emptyMap(), "rustup target add")

        for ((abi, triple, clang) in targets) {
            val key = triple.replace('-', '_')
            val env = mapOf(
                "CC_$key" to bin.resolve(clang).path,
                "AR_$key" to bin.resolve("llvm-ar" + if (isWin) ".exe" else "").path,
                "CARGO_TARGET_${key.uppercase()}_LINKER" to bin.resolve(clang).path
            )
            sh(listOf(tool("cargo"), "build", "--release", "--target", triple), env, "cargo build ($abi)")
            val dest = rustOut.resolve("$abi/librootaid.so")
            dest.parentFile.mkdirs()
            daemonDir.resolve("target/$triple/release/rootaid").copyTo(dest, overwrite = true)
            logger.lifecycle("[daemon] готово: $dest (${dest.length() / 1024} КБ)")
        }
    }
}
tasks.configureEach { if (name == "preBuild") dependsOn(buildDaemon) }

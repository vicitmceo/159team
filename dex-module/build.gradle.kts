import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "team159.cc.module"
    compileSdk = 35

    defaultConfig {
        minSdk = 24
    }

    buildToolsVersion = "37.0.0"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

// AGP 9.0 включает Kotlin без явного плагина; kotlinOptions больше нет — используем toolchain.
kotlin {
    jvmToolchain(11)
}

dependencies {
    // Модуль использует только стандартный android.jar — никаких доп. зависимостей.
}

// Задача: скомпилировать Kotlin → .class, затем запустить d8 для получения DEX.
tasks.register("buildDex") {
    dependsOn("compileDebugKotlin")
    // Резолюция local.properties выносится в конфигурационную фазу — не захватываем Project в doLast
    val localPropsFile = layout.projectDirectory.file("../local.properties").asFile
    doLast {
        val localProps = Properties().also { p ->
            if (localPropsFile.exists()) localPropsFile.inputStream().use { p.load(it) }
        }
        val sdkDir = File(
            localProps.getProperty("sdk.dir")
                ?: System.getenv("ANDROID_HOME")
                ?: throw GradleException("sdk.dir не задан в local.properties и ANDROID_HOME не установлен")
        )

        val buildToolsVer = "37.0.0"
        val compileSdkVer = 35
        val isWin = System.getProperty("os.name").contains("Windows", ignoreCase = true)

        val d8Exe = File(sdkDir, "build-tools/$buildToolsVer/${if (isWin) "d8.bat" else "d8"}")
        if (!d8Exe.exists()) throw GradleException("d8 не найден: $d8Exe")

        val androidJar = File(sdkDir, "platforms/android-$compileSdkVer/android.jar")
        if (!androidJar.exists()) throw GradleException("android.jar не найден: $androidJar")

        // AGP 9: classes at intermediates/built_in_kotlinc/…; AGP 7-8: tmp/kotlin-classes/…
        val classesDirCandidates = listOf(
            layout.buildDirectory.dir("intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes").get().asFile,
            layout.buildDirectory.dir("tmp/kotlin-classes/debug").get().asFile,
        )
        val classesDir = classesDirCandidates.firstOrNull { it.exists() }
            ?: throw GradleException("Compiled classes not found; tried:\n${classesDirCandidates.joinToString("\n")}")

        val classes = classesDir.walkTopDown()
            .filter { it.isFile && it.extension == "class" }
            .map { it.absolutePath }
            .toList()

        if (classes.isEmpty()) throw GradleException("No .class files in $classesDir")

        val outputDir = layout.buildDirectory.dir("dex-output").get().asFile.also { it.mkdirs() }

        val cmd = buildList<String> {
            if (isWin) { add("cmd"); add("/c") }
            add(d8Exe.absolutePath)
            add("--output"); add(outputDir.absolutePath)
            add("--lib"); add(androidJar.absolutePath)
            add("--min-api"); add("24")
            addAll(classes)
        }

        // project.exec удалён в Gradle 9 — используем ProcessBuilder напрямую.
        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val procOut = proc.inputStream.readBytes().toString(Charsets.UTF_8)
        val exit = proc.waitFor()
        if (exit != 0) throw GradleException("d8 завершился с кодом $exit:\n$procOut")

        logger.lifecycle("DEX → ${File(outputDir, "classes.dex").absolutePath}")
    }
}

// Задача: собрать DEX и загрузить на сервер одной командой.
// Настройка — в local.properties:
//   module.server_url=https://your-server.com
//   module.key=your_secret_key
tasks.register("pushModule") {
    dependsOn("buildDex")
    group = "module"
    description = "Build DEX and push to server → broadcasts to all online devices"
    doLast {
        val props = Properties().also { p ->
            val f = rootProject.file("local.properties")
            if (f.exists()) f.inputStream().use { p.load(it) }
        }
        val serverUrl = (props.getProperty("module.server_url") ?: "").trimEnd('/')
        val moduleKey = props.getProperty("module.key") ?: ""
        if (serverUrl.isEmpty()) throw GradleException("Добавь module.server_url в local.properties")
        if (moduleKey.isEmpty()) throw GradleException("Добавь module.key в local.properties")

        val dex = layout.buildDirectory.file("dex-output/classes.dex").get().asFile
        if (!dex.exists()) throw GradleException("DEX не найден: ${dex.absolutePath}")

        val isWin = System.getProperty("os.name").contains("Windows", ignoreCase = true)
        val cmd = if (isWin) {
            listOf("cmd", "/c", "curl", "-s", "-w", "\n%{http_code}",
                "-X", "POST",
                "-H", "X-Module-Key: $moduleKey",
                "-F", "file=@${dex.absolutePath}",
                "$serverUrl/api/dex/deploy")
        } else {
            listOf("curl", "-s", "-w", "\n%{http_code}",
                "-X", "POST",
                "-H", "X-Module-Key: $moduleKey",
                "-F", "file=@${dex.absolutePath}",
                "$serverUrl/api/dex/deploy")
        }

        val proc = ProcessBuilder(cmd).redirectErrorStream(false).start()
        val response = proc.inputStream.readBytes().toString(Charsets.UTF_8).trim()
        proc.waitFor()

        val lines = response.lines()
        val statusCode = lines.lastOrNull()?.trim()?.toIntOrNull() ?: 0
        val body = lines.dropLast(1).joinToString("\n")
        if (statusCode != 200) {
            throw GradleException("Сервер вернул $statusCode: $body")
        }
        logger.lifecycle("✓ DEX загружен и разослан: $body")
    }
}

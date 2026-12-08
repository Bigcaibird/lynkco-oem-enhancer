import java.util.Properties

plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "1.9.24" apply false
}

// 版本号统一由仓库根目录的 `version.properties` 管理，可执行 `./gradlew bumpVersion` 递增。
val versionFile = file("version.properties")

fun readVersionProps(): Properties = Properties().apply {
    if (versionFile.exists()) versionFile.inputStream().use { load(it) }
}

tasks.register("printVersion") {
    val props = readVersionProps()
    doLast {
        println("versionCode=${props.getProperty("versionCode")} versionName=${props.getProperty("versionName")}")
    }
}

/** 版本号 +1 并写回 `version.properties`。 */
tasks.register("bumpVersion") {
    val props = readVersionProps()
    val currentCode = props.getProperty("versionCode")?.trim()?.toIntOrNull() ?: 4390
    val currentName = props.getProperty("versionName")?.trim().orEmpty()
        .removeSuffix("-preview").removeSuffix("-system")
    val nextCode = currentCode + 1
    val semver = Regex("^(\\d+)\\.(\\d+)\\.(\\d+)$").matchEntire(currentName)
    val nextName = if (semver != null && semver.groupValues[1].toInt() >= 2) {
        "${semver.groupValues[1]}.${semver.groupValues[2]}.${semver.groupValues[3].toInt() + 1}"
    } else {
        "2.0.0"
    }
    doLast {
        versionFile.writeText(
            buildString {
                append("versionCode=$nextCode\n")
                append("versionName=$nextName\n")
            },
        )
        println("版本号已升到：versionCode=$nextCode versionName=$nextName")
    }
}

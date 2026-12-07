package com.lumenopen.lumenbox.app.i18n

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/** Where the repository is: found from the working directory, so the gates run the same from Gradle and from CI. */
object RepoRoot {
    val path: Path by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null) {
            if (Files.exists(dir.resolve("settings.gradle.kts")) && Files.exists(dir.resolve("app/src/main/res"))) {
                return@lazy dir
            }
            dir = dir.parent
        }
        error("repository root not found from '${System.getProperty("user.dir")}'")
    }
}

package com.lumenopen.lumenbox.app.i18n

import java.nio.file.Files
import java.nio.file.Path
import java.util.stream.Collectors

// With the calls this source set resolves: not `Files.readString`, nor the JDK-only Kotlin
// extensions (`Path.readText`, `Stream.toSet`), which the compiler does not see here.

/** The directory's own entries whose name ends with [suffix], by name. */
internal fun filesIn(directory: Path, suffix: String): List<Path> =
    Files.list(directory).use { listed ->
        listed.filter { it.fileName.toString().endsWith(suffix) }.collect(Collectors.toList())
    }.sorted()

/** Every file under the directory, at any depth, whose name ends with [suffix], by path. */
internal fun filesUnder(directory: Path, suffix: String): List<Path> =
    Files.walk(directory).use { walk ->
        walk.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(suffix) }.collect(Collectors.toList())
    }.sorted()

/** What the text file says, as UTF-8. */
internal fun readText(file: Path): String = Files.newBufferedReader(file).use { it.readText() }

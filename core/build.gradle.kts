plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.openapi.generator)
    alias(libs.plugins.animalsniffer)
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

dependencies {
    api(libs.kotlinx.serialization.json)
    api(libs.kotlinx.coroutines.core)
    api(libs.zxing.core)
    implementation(libs.bouncycastle.bcprov)
    implementation("com.google.re2j:re2j:1.8")

    signature(variantOf(libs.gummy.bears.api28) { artifactType("signature") })

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    dependsOn(tasks.named("animalsnifferMain"))
    useJUnitPlatform()
    systemProperty("junit.jupiter.execution.timeout.default", "15s")
    // Where the tests find the vendored contract package (ContractPackageTest reads every file of it).
    systemProperty("lumenbox.contract.dir", contractPackage.absolutePath)
}

// The models come from the vendored contract package (`contracts/lumenbox-contract`, INV-2335): the server's
// `clients/contract/` at a version its manifest names, made by the server's `scripts/contract-package.mjs` and
// taken over by `scripts/sync-contract.sh`. The generator is set as the server's own Kotlin check sets it
// (`clients/codegen/kotlin`), so both make the same classes from the same document: `Meta`, `Me`, `Agent`,
// `Work`, `Error`, with every open enumeration a plain string for the app's own `OpenEnum`.
val contractPackage = rootProject.file("contracts/lumenbox-contract")

openApiGenerate {
    generatorName.set("kotlin")
    inputSpec.set(contractPackage.resolve("openapi/v1.openapi.json").absolutePath)
    outputDir.set(layout.buildDirectory.dir("generated/openapi").get().asFile.absolutePath)
    packageName.set("com.lumenopen.lumenbox.generated")
    globalProperties.set(
        mapOf(
            "models" to "",
            "modelDocs" to "false",
            "modelTests" to "false",
            "supportingFiles" to "Serializer.kt,OffsetDateTimeAdapter.kt,LocalDateAdapter.kt,LocalDateTimeAdapter.kt,UUIDAdapter.kt,BigDecimalAdapter.kt,BigIntegerAdapter.kt,URIAdapter.kt,URLAdapter.kt,AtomicBooleanAdapter.kt,AtomicIntegerAdapter.kt,AtomicLongAdapter.kt,StringBuilderAdapter.kt",
        )
    )
    additionalProperties.set(
        mapOf(
            "serializationLibrary" to "kotlinx_serialization",
            "enumPropertyNaming" to "UPPERCASE",
            "dateLibrary" to "java8",
        )
    )
}

// Conformance checks shared with the instrumented tests in `:app` (`app/src/androidTest`), so the
// same vectors run on OpenJDK here and on Android's runtime there (INV-2291).
kotlin.sourceSets.named("test") {
    kotlin.srcDir("src/conformanceTest/kotlin")
}

kotlin.sourceSets.named("main") {
    kotlin.srcDir(layout.buildDirectory.dir("generated/openapi/src/main/kotlin"))
}

// Nothing of an earlier document stays behind to keep compiling: what the package does not name is gone.
tasks.named("openApiGenerate") {
    doFirst { delete(layout.buildDirectory.dir("generated/openapi")) }
}

tasks.named("compileKotlin") {
    dependsOn(tasks.named("openApiGenerate"))
}

// `:core` compiles against JDK 17 but runs on Android's java.* from minSdk 28, where JDK APIs
// such as URLDecoder.decode(String, Charset) or BigInteger.TWO do not exist (INV-2290, INV-2293).
// The Gummy Bears signature is the Android API 28 surface; any call outside it fails the build.
animalsniffer {
    sourceSets = listOf(project.sourceSets["main"])
}

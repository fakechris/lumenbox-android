import groovy.json.JsonSlurper
import org.gradle.api.tasks.PathSensitivity
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.net.URI

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

val releaseKeystorePath = System.getenv("LUMENBOX_RELEASE_STORE_FILE")?.trim()?.takeIf { it.isNotEmpty() }
val releaseStorePassword = System.getenv("LUMENBOX_RELEASE_STORE_PASSWORD")?.trim()
val releaseKeyAlias = System.getenv("LUMENBOX_RELEASE_KEY_ALIAS")?.trim()
val releaseKeyPassword = System.getenv("LUMENBOX_RELEASE_KEY_PASSWORD")?.trim()
val gms = providers.gradleProperty("lumenboxGms").orNull == "true"
val gmsPackage = "com.lumenopen.lumenbox.gms"

android {
    namespace = "com.lumenopen.lumenbox.app"
    compileSdk = 35

    defaultConfig {
        val appLink = providers.gradleProperty("lumenboxOAuthAppLink").orNull?.let { value ->
            val uri = runCatching { URI(value) }.getOrNull()
            require(
                uri?.scheme == "https" && uri.host?.matches(Regex("[a-z0-9.-]+")) == true &&
                    '.' in uri.host && uri.host.last().isLetter() && uri.rawAuthority == uri.host &&
                    uri.rawPath.matches(Regex("/[a-zA-Z0-9._~/-]+")) && uri.normalize().rawPath == uri.rawPath &&
                    uri.rawQuery == null && uri.rawFragment == null,
            ) { "lumenboxOAuthAppLink must be a canonical HTTPS URL with a DNS host and exact path, without credentials, port, query or fragment." }
            uri
        }
        manifestPlaceholders["organisationOAuthHost"] = appLink?.host ?: "unconfigured.invalid"
        manifestPlaceholders["organisationOAuthPath"] = appLink?.rawPath ?: "/oauth/callback"
        buildConfigField("String", "ORGANISATION_OAUTH_REDIRECT", "\"" + appLink?.toASCIIString().orEmpty() + "\"")
        applicationId = "com.lumenopen.lumenbox"
        minSdk = 28
        targetSdk = 35
        versionCode = providers.gradleProperty("lumenboxBuild").orNull?.toInt() ?: 1
        versionName = providers.gradleProperty("lumenboxVersionName").getOrElse("0.1.0")
        require(versionName!!.matches(Regex("""[0-9]{1,6}(\.[0-9]{1,6}){0,3}""")) && versionCode!! > 0)
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (releaseKeystorePath != null &&
            !releaseStorePassword.isNullOrEmpty() &&
            !releaseKeyAlias.isNullOrEmpty() &&
            !releaseKeyPassword.isNullOrEmpty()
        ) {
            create("releaseExternal") {
                storeFile = file(releaseKeystorePath)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            if (providers.gradleProperty("lumenboxLegacyOAuth").orNull == "true") {
                require(!providers.gradleProperty("lumenboxOAuthAppLink").isPresent) {
                    "Select either the HTTPS App Link or the debug-only legacy OAuth redirect."
                }
                buildConfigField("String", "ORGANISATION_OAUTH_REDIRECT", "\"lumenbox://oauth/callback\"")
            }
        }
        release {
            isMinifyEnabled = true
            ndk.debugSymbolLevel = "FULL"
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfigs.findByName("releaseExternal")?.let {
                signingConfig = it
            }
        }
        if (gms) {
            create("gmsRelease") {
                initWith(getByName("release"))
                applicationIdSuffix = ".gms"
                matchingFallbacks += "release"

                val gateway = providers.gradleProperty("lumenboxGmsGateway").orNull?.trim()
                    ?.let { runCatching { URI.create(it) }.getOrNull() }
                require(
                    gateway?.scheme == "https" && gateway.host != null &&
                        gateway.userInfo == null &&
                        gateway.rawQuery == null && gateway.rawFragment == null &&
                        gateway.rawPath in setOf("", "/")
                ) { "Set lumenboxGmsGateway to the approved HTTPS gateway origin." }
                resValue("string", "gms_gateway_origin", gateway.toString().trimEnd('/'))

                val configFile = providers.gradleProperty("lumenboxGmsConfig").map { file(it) }
                require(configFile.orNull?.isFile == true) { "Set lumenboxGmsConfig to the external Firebase Android config." }
                val configContents = providers.fileContents(layout.file(configFile)).asText.get()
                val config = runCatching { JsonSlurper().parseText(configContents) as? Map<*, *> }.getOrNull()
                requireNotNull(config) { "The Firebase Android config is not valid JSON." }
                val project = config["project_info"] as? Map<*, *>
                val client = (config["client"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.singleOrNull {
                    val info = it["client_info"] as? Map<*, *>
                    val androidClient = info?.get("android_client_info") as? Map<*, *>
                    androidClient?.get("package_name") == gmsPackage
                }
                requireNotNull(client) { "The Firebase config must contain exactly one app for the GMS package." }
                val values = mapOf(
                    "google_app_id" to (client["client_info"] as? Map<*, *>)?.get("mobilesdk_app_id"),
                    "google_api_key" to ((client["api_key"] as? List<*>)?.firstOrNull() as? Map<*, *>)?.get("current_key"),
                    "gcm_defaultSenderId" to project?.get("project_number"),
                    "project_id" to project?.get("project_id"),
                )
                require(values.values.all { it is String && it.matches(Regex("[A-Za-z0-9:_-]+")) }) {
                    "The Firebase config is missing required Android project or app fields."
                }
                values.forEach { (name, value) -> resValue("string", name, value as String) }
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        // A string without its translation fails the build (INV-2764); see lint.xml.
        lintConfig = file("lint.xml")
        abortOnError = true
    }

    // The crypto lives in `:core`, a plain JVM module that cannot carry an Android test source set,
    // so its on-device checks run here against the same code and the same server vectors (INV-2290).
    sourceSets.getByName("androidTest").assets.srcDir(rootProject.file("core/src/test/resources"))
    // And the vendored contract package's vectors (`contracts/lumenbox-contract/vectors`), replayed on the device too.
    sourceSets.getByName("androidTest").assets.srcDir(rootProject.file("contracts/lumenbox-contract/vectors"))
    sourceSets.getByName("androidTest").java.srcDir(rootProject.file("core/src/conformanceTest/kotlin"))
    listOf("debug", "release").forEach { sourceSets.getByName(it).java.srcDir("src/standardPush/kotlin") }
}

dependencies {
    implementation(project(":core"))
    // The AAR is self-contained; its POM also lists test runners and JitPack examples.
    implementation("com.github.gregcockroft:AndroidMath:v1.1.0") { isTransitive = false }
    implementation("org.commonmark:commonmark:0.24.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.work.runtime.ktx)
    if (gms) {
        add("gmsReleaseImplementation", libs.firebase.messaging)
        // Play services exposes a legacy Fragment version to the Activity Result API.
        add("gmsReleaseImplementation", libs.androidx.fragment)
    }

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")

    // The gates over the string resources and the sentences written into the code (INV-2764),
    // `app/src/test`: they read files, nothing of Android. The literals are read with the compiler's
    // own reader, so the gate sees what the compiler sees.
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlin.compiler.embeddable)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // The gates (`app/src/test/…/i18n`) read the sources, the resources and their own list off the repository
    // (`RepoRoot`), not off the classpath. They are inputs of the tests as well: when only those files changed,
    // Gradle would otherwise call the task up to date, and a removed translation or a retired word would not fail.
    inputs.files(
        rootProject.fileTree("app/src/main"),
        rootProject.fileTree("app/src/gmsRelease"),
        rootProject.fileTree("app/src/standardPush"),
        rootProject.fileTree("core/src/main"),
        rootProject.fileTree("app/src/test/resources"),
    ).withPathSensitivity(PathSensitivity.RELATIVE)
}

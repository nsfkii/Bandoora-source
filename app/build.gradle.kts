import java.util.Properties
import java.net.URI

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.google.services)
}

val supabaseLocalProperties = Properties().apply {
    rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use(::load)
}

fun configuredSupabaseValue(name: String): String =
    providers.gradleProperty(name)
        .orElse(supabaseLocalProperties.getProperty(name, ""))
        .get()
        .trim()

val supabaseUrl = configuredSupabaseValue("supabase.url")
val supabasePublishableKey = configuredSupabaseValue("supabase.publishableKey")

fun validSupabaseClientConfiguration(url: String, key: String): Boolean {
    if (!key.matches(Regex("^sb_publishable_[A-Za-z0-9_-]+$"))) return false
    if (key.startsWith("sb_secret_", ignoreCase = true) ||
        key.contains("service_role", ignoreCase = true) || key.startsWith("eyJ")
    ) return false
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    return uri.scheme == "https" &&
        uri.userInfo == null && uri.query == null && uri.fragment == null &&
        uri.host?.matches(Regex("^[a-z0-9-]+\\.supabase\\.co$")) == true &&
        (uri.path.isNullOrEmpty() || uri.path == "/") &&
        (uri.port == -1 || uri.port == 443)
}

fun buildConfigString(value: String): String =
    "\"${value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")}\""

val validateReleaseSupabaseConfiguration = tasks.register("validateReleaseSupabaseConfiguration") {
    val releaseConfigurationValid = validSupabaseClientConfiguration(supabaseUrl, supabasePublishableKey)
    inputs.property("configurationValid", releaseConfigurationValid)
    doLast {
        if (!releaseConfigurationValid) {
            throw GradleException(
                "Release requires a valid HTTPS Supabase project URL and sb_publishable_ client key " +
                    "in local.properties (or matching Gradle properties). Values are not shown."
            )
        }
        logger.lifecycle("Release Supabase client configuration is valid.")
    }
}

// Gate every release-variant task, including standalone Google Services processing tasks.
tasks.configureEach {
    if (name.contains("Release", ignoreCase = true) && name != "validateReleaseSupabaseConfiguration") {
        dependsOn(validateReleaseSupabaseConfiguration)
    }
}

android {
    namespace = "com.example.bandoora"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.bandoora"
        minSdk = 33
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        buildConfigField("String", "SUPABASE_URL", "\"\"")
        buildConfigField("String", "SUPABASE_PUBLISHABLE_KEY", "\"\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            buildConfigField("String", "SUPABASE_URL", buildConfigString(supabaseUrl))
            buildConfigField("String", "SUPABASE_PUBLISHABLE_KEY", buildConfigString(supabasePublishableKey))
        }
        release {
            buildConfigField("String", "SUPABASE_URL", buildConfigString(supabaseUrl))
            buildConfigField("String", "SUPABASE_PUBLISHABLE_KEY", buildConfigString(supabasePublishableKey))
            optimization {
                enable = true
                // Keep Kotlin stdlib file facades in their original package. The signed release
                // crash showed R8 repackaging a Kotlin text facade away from its mapped parent.
                packageScope = setOf("androidx.**", "kotlinx.**")
            }
        }
    }
    buildFeatures {
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(libs.maplibre.android.opengl)
    implementation(platform(libs.supabase.bom))
    implementation(libs.supabase.auth)
    implementation(libs.supabase.postgrest)
    implementation(libs.supabase.storage)
    implementation(libs.ktor.client.okhttp)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}

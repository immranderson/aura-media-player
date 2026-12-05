plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.tomdroid.auramediaplayer.spatialaudio"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig { minSdk = libs.versions.minSdk.get().toInt() }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    testImplementation(libs.junit)
    implementation(project(":core:playback")) { isTransitive = false }
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    compileOnly(libs.androidx.scenecore) { isTransitive = false }
    compileOnly(libs.androidx.runtime) { isTransitive = false }
}

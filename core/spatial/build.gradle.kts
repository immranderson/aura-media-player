plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.tomdroid.auramediaplayer.spatial"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig { minSdk = libs.versions.minSdk.get().toInt() }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    compileOnly(libs.androidx.runtime) { isTransitive = false }
    compileOnly(libs.androidx.arcore) { isTransitive = false }
    compileOnly(libs.androidx.scenecore) { isTransitive = false }
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    compileOnly("androidx.annotation:annotation:1.9.1")
}

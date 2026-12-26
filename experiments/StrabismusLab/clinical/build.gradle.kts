plugins {
    id("eyeproject.android.application")
    id("eyeproject.android.application.compose")
}

val revision = providers.exec {
    commandLine("git", "rev-parse", "HEAD")
    workingDir = rootProject.projectDir
}.standardOutput.asText.map { it.trim() }.get()

android {
    namespace = "com.zkyjss.strabismusclinical"
    buildFeatures { buildConfig = true }
    defaultConfig {
        applicationId = "com.zkyjss.strabismusclinical"
        versionCode = 30
        versionName = "1.7.0"
        ndk.abiFilters += "arm64-v8a"
        buildConfigField("String", "REVISION", "\"$revision\"")
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            ndk.abiFilters += "x86_64"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    androidResources { ignoreAssetsPattern = "hand_landmarker.task:README.txt:!.svn:!.git:.*:!CVS:!thumbs.db:!picasa.ini:!*~" }
    sourceSets.getByName("main").res.srcDirs("voice/res", "../../../shared/feedback/res")
    packaging.jniLibs.useLegacyPackaging = true
}

dependencies {
    implementation("com.zkyjss.eyeproject.shared:screening:1.0.0")
    implementation(project(":core:camera"))
    implementation(project(":core:designsystem"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    testImplementation(libs.junit)
}

configurations.configureEach {
    exclude(group = "androidx.lifecycle", module = "lifecycle-common-java8")
}

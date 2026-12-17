plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
// Standard ORT includes Vulkan/WebGPU and NNAPI. The separate Qualcomm
// runtime has the same Java API, but its arm64 library only contains QNN + CPU.
val fdroid = providers.gradleProperty("fdroid").isPresent
val classic = fdroid || providers.gradleProperty("classic").isPresent || providers.gradleProperty("universal").isPresent
val lite = fdroid || providers.gradleProperty("lite").isPresent
android {
    namespace = "dev.memegrep"
    compileSdk = 36
    defaultConfig {
        applicationId = "io.github.lita_llm.memegrep"
        if (!fdroid) applicationId = "dev.memegrep.lab"
        resValue("string", "shortcut_package", requireNotNull(applicationId))
        buildConfigField("boolean", "FDROID", fdroid.toString())
        minSdk = 29
        targetSdk = 36
        versionCode = 8
        versionName = "0.4.0-beta3"
        val issuesRepo = providers.gradleProperty("issuesRepo").orElse("Lita-LLM/memegrep").get()
        require(Regex("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+").matches(issuesRepo))
        buildConfigField("String", "ISSUES_REPO", "\"$issuesRepo\"")
        buildConfigField("boolean", "BUNDLED_MODELS", (!lite).toString())
        buildConfigField("String", "RUNTIME", if(classic) "\"Universal\"" else "\"QNN\"")
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    // Git checkouts and source archives must produce the same release APK.
    buildTypes.getByName("release").vcsInfo.include = false
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    // FastRPC needs real files for the HTP skel and stub libraries.
    packaging.jniLibs.useLegacyPackaging = true
    // An offline locale change also needs the languages not selected at install time.
    bundle.language.enableSplit = false
    androidResources.noCompress += "onnx"
}
val emulatorOrt by configurations.creating
val qnnNotices by configurations.creating
val ortVersion = "1.24.3"
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.sqlite:sqlite-bundled:2.5.2")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-video:2.7.0")
    implementation("io.coil-kt:coil-gif:2.7.0")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    val ort = "com.microsoft.onnxruntime:onnxruntime-android"
    if (classic) implementation("$ort:$ortVersion") else {
        implementation("$ort-qnn:$ortVersion")
        emulatorOrt("$ort:$ortVersion@aar")
        qnnNotices("com.qualcomm.qti:qnn-runtime:2.42.0@aar")
    }
    testImplementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
}

val bundled = layout.buildDirectory.dir("packs")
val stageModels by tasks.registering(Sync::class) {
    from(rootProject.file("licenses")) { into("licenses") }
    from(rootProject.files("LICENSE", "NOTICE.md", "THIRD_PARTY.md", "PRIVACY.md")) { into("licenses") }
    if (!lite) from(rootProject.file("models")) { include("clip/**", "ocr/**"); exclude("**/gpu.onnx", "**/*.part") }
    from(rootProject.file("tools/models.lock")) {
        // MobileCLIP2 is research-only. Do not distribute links in the product.
        filter { line: String -> if (line.startsWith("mobile/")) "" else line }
    }
    into(bundled)
    if (!lite) doFirst {
        require(rootProject.file("models/clip/vision.onnx").isFile &&
                rootProject.file("models/ocr/eslav.onnx").isFile) {
            "Run python3 server/models.py clip ocr in the project root first"
        }
    }
}
android.sourceSets["main"].assets.srcDir(bundled)
tasks.named("preBuild") { dependsOn(stageModels) }

// QNN ships the Java API and arm64 libraries only. Use the matching CPU runtime on x86_64.
if (!classic) {
    for (variant in listOf("debug", "release")) {
        android.sourceSets[variant].manifest.srcFile("src/qnn/AndroidManifest.xml")
    }
    val native = layout.buildDirectory.dir("ort")
    val stageOrt by tasks.registering(Sync::class) {
        from(zipTree(emulatorOrt.elements.map { it.single() })) { include("jni/x86_64/*.so") }
        from(zipTree(qnnNotices.elements.map { it.single() })) { include("NOTICE.txt", "LICENSE.pdf"); into("licenses/qnn") }
        into(native)
    }
    android.sourceSets["main"].apply {
        jniLibs.srcDir(native.map { it.dir("jni") })
        assets.srcDir(native.map { it.dir("licenses") })
    }
    tasks.named("preBuild") { dependsOn(stageOrt) }
}

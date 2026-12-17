plugins { kotlin("jvm") }

kotlin.sourceSets.main {
    kotlin.srcDir("../app/src/main/java")
    kotlin.include("**/Store.kt","**/Captions.kt","**/Search.kt","**/Tokens.kt","**/CustomModel.kt")
}
dependencies {
    implementation("androidx.sqlite:sqlite-bundled-jvm:2.5.2")
    implementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Phone half of the SW3 build: relays the watch's HA WebSocket over the Wear Data Layer. Same package and
// signing key as wear-legacy (the Data Layer only connects apps that share both); the HA token lives only here.
android {
    namespace = "com.mau.hub.wear.phone"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.mau.hub.wear.sw3"
        minSdk = 26
        targetSdk = 34
        versionCode = 10
        versionName = "0.10"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    androidResources { noCompress += "apk" } // the packaged watch APK must stay stored, not deflated
    sourceSets["main"].java.srcDir("../sw3common") // relay paths + chunking, shared with the watch
    // homeUrl comes from MauHomeAssist's config (same home)
    sourceSets["main"].assets.srcDir("../../ha-companion-revamped-public/watch/app/src/main/assets")
}

dependencies {
    implementation("com.google.android.gms:play-services-wearable:18.2.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // Android's org.json is a stub in JVM unit tests
}

// the SW3's phone half, released with wear-legacy (not the Fossil)
base { archivesName.set("joint-launcher-sw3-phone") }

// the SW3 APK rides inside this one (res/raw/wearable_app.apk, see res/xml/wearable_app_desc.xml): installing or
// updating the phone app makes the Wear OS app install it on the watch, so the SW3 needs no Bluetooth adb
val wearRes = layout.buildDirectory.dir("generated/wearApp/res")
val packWearApp by tasks.registering(Copy::class) {
    dependsOn(":wear-legacy:assembleRelease")
    from(project(":wear-legacy").layout.buildDirectory.file("outputs/apk/release/joint-launcher-sw3-release.apk"))
    rename { "wearable_app.apk" }
    into(wearRes.map { it.dir("raw") })
}
android.sourceSets["main"].res.srcDir(wearRes)
tasks.named("preBuild") { dependsOn(packWearApp) }

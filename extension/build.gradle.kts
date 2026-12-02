import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

// the chrome extension's popup: the clip screen, signed in to as the studio is, with the
// gateway's session cookie. bin/extension.sh packages it for the chrome web store
plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

kotlin {
    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        outputModuleName = "popup"
        browser {
            commonWebpackConfig {
                outputFileName = "popup.js"
            }
        }
        binaries.executable()
    }

    sourceSets {
        wasmJsMain.dependencies {
            implementation(project(":shared"))
            implementation(libs.compose.runtime)
            implementation(libs.compose.ui)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.js)
        }
    }
}

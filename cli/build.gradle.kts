plugins {
    kotlin("jvm")
    application
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("org.graalvm.polyglot:polyglot:24.1.2")
    runtimeOnly("org.graalvm.polyglot:js-community:24.1.2")
    testImplementation(kotlin("test-junit5"))
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine:5.11.4")
}

kotlin {
    jvmToolchain(21)
    sourceSets {
        main {
            kotlin.srcDir("../src/main/kotlin")
            kotlin.include(
                "dev/httpclientij/core/**",
                "dev/httpclientij/engine/HttpEnvironmentLoader.kt",
                "dev/httpclientij/engine/HttpGraphQlRequestAdapter.kt",
                "dev/httpclientij/engine/HttpHistoryRecord.kt",
                "dev/httpclientij/engine/HttpLiveBodies.kt",
                "dev/httpclientij/engine/HttpRequestRunner.kt",
                "dev/httpclientij/engine/HttpResponseScriptRuntime.kt",
                "dev/httpclientij/engine/HttpTransport.kt",
                "dev/httpclientij/cli/**"
            )
        }
    }
}

application {
    mainClass.set("dev.httpclientij.cli.HttpClientCli")
}

tasks.test {
    dependsOn(tasks.installDist)
    useJUnitPlatform()
}

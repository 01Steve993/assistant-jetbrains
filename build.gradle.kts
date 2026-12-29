plugins {
    kotlin("jvm") version "2.4.0"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}
group = "dev.luke"
version = "0.4.2"

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}

dependencies {
    implementation(project(":core"))
    intellijPlatform {
        val sdk = providers.environmentVariable("IDE_HOME").orNull
        if (sdk == null) intellijIdea("2026.2.3") else local(sdk)
        pluginVerifier()
    }
}
kotlin {
    jvmToolchain(25)
    compilerOptions { jvmDefault.set(org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.NO_COMPATIBILITY) }
    sourceSets.getByName("main").kotlin.srcDir("languages")
    sourceSets.getByName("test").kotlin.srcDir("tests/offline")
}

tasks.register<JavaExec>("offlineChecks") {
    dependsOn("testClasses")
    mainClass.set("dev.luke.assistant.ChecksKt")
    classpath = sourceSets["test"].runtimeClasspath + sourceSets["test"].compileClasspath
    jvmArgs("--add-modules", "jdk.httpserver")
}

intellijPlatform {
    pluginConfiguration {
        ideaVersion { sinceBuild = "262"; untilBuild = "263.*" }
    }
    pluginVerification {
        ides {
            listOf("AS_HOME", "IDEA_HOME", "PYCHARM_HOME").forEach { name ->
                providers.environmentVariable(name).orNull?.let { local(it) }
            }
        }
    }
}

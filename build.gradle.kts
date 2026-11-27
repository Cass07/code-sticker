import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    kotlin("jvm") version "2.3.21"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = providers.gradleProperty("pluginGroup").get()
version = providers.gradleProperty("pluginVersion").get()

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        // -PlocalIdeaPath=... 로 설치된 IDE를 SDK로 쓸 수 있다. 기본은 고정 버전을 내려받는다.
        val localIdea = providers.gradleProperty("localIdeaPath").orNull
        if (localIdea == null) {
            intellijIdea(providers.gradleProperty("platformVersion"))
        } else {
            local(localIdea)
        }
        bundledPlugin("intellij.webp")
        testFramework(TestFrameworkType.Platform)
    }
    testImplementation("junit:junit:${providers.gradleProperty("junitVersion").get()}")
}

kotlin {
    jvmToolchain(providers.gradleProperty("javaVersion").get().toInt())
    compilerOptions {
        // 지원 범위의 가장 낮은 플랫폼(2026.1)에 맞춘다 (plan.md 2.7, 8단계).
        // - 2026.1은 Java 21에서 돈다: 바이트코드와 JDK API를 21로 제한한다.
        // - 플러그인은 IDE에 들어 있는 Kotlin stdlib을 쓴다: 2026.1의 stdlib(2.3.20)에 없는 API를 쓰지 않게 한다.
        val minKotlin = KotlinVersion.fromVersion(providers.gradleProperty("minKotlinApiVersion").get())
        apiVersion = minKotlin
        languageVersion = minKotlin
        // 플랫폼 인터페이스(예: ToolWindowFactory)의 기본 메서드를 클래스에 다시 구현하지 않는다.
        // 그러면 쓰지도 않는 deprecated·experimental 기본 메서드가 Plugin Verifier에 "사용"으로 잡히지 않는다.
        jvmDefault = org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.NO_COMPATIBILITY
    }
}

// 툴체인(25)이 정하는 기본값을 작업 단위로 덮어쓴다.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    val minJava = providers.gradleProperty("minJavaVersion").get()
    compilerOptions {
        jvmTarget = JvmTarget.fromTarget(minJava)
        freeCompilerArgs.add("-Xjdk-release=$minJava")
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release = providers.gradleProperty("minJavaVersion").get().toInt()
}

intellijPlatform {
    pluginConfiguration {
        id = "code-sticker"
        name = "code-sticker"
        version = providers.gradleProperty("pluginVersion")
        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = providers.gradleProperty("pluginUntilBuild")
        }
    }

    // ./gradlew verifyPlugin: 지원 범위의 가장 낮은 버전(verifyIdeVersions)과 빌드 대상 플랫폼(current)에서
    // API 호환성을 확인한다.
    pluginVerification {
        ides {
            current()
            providers.gradleProperty("verifyIdeVersions").get().split(',').map(String::trim).filter(String::isNotEmpty)
                .forEach { create(IntelliJPlatformType.IntellijIdea, it) }
        }
    }
}

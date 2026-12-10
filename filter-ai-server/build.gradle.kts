plugins {
  id("org.jetbrains.kotlin.jvm") version "2.3.21"
  application
  id("com.google.cloud.tools.jib") version "3.5.5"
}

group = "biz.ganttproject"
version = "0.2.0"

repositories {
  mavenCentral()
}

val ktorVersion = "3.6.2"

dependencies {
  implementation(platform("io.ktor:ktor-bom:$ktorVersion"))
  implementation("io.ktor:ktor-server-core")
  implementation("io.ktor:ktor-server-cio")
  implementation("io.ktor:ktor-client-core")
  implementation("io.ktor:ktor-client-cio")
  implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
  runtimeOnly("ch.qos.logback:logback-classic:1.5.18")

  testImplementation(kotlin("test"))
  testImplementation("io.ktor:ktor-server-test-host")
  testImplementation("io.ktor:ktor-client-mock")
}

kotlin {
  jvmToolchain(21)
}

application {
  mainClass.set("biz.ganttproject.filterai.ApplicationKt")
}

tasks.test {
  useJUnitPlatform()
}

// Container image, built without a Dockerfile:
//   ./gradlew jibDockerBuild                  -> local Docker image filter-ai-server:<version>
//   ./gradlew jib -Djib.to.image=<registry>/filter-ai:<tag>  -> push straight to a registry
jib {
  from {
    image = "eclipse-temurin:21-jre"
    platforms {
      platform {
        architecture = "amd64"
        os = "linux"
      }
    }
  }
  to {
    image = "filter-ai-server:$version"
  }
  container {
    mainClass = "biz.ganttproject.filterai.ApplicationKt"
    ports = listOf("8080")
    user = "10001:10001"
    // Fits the 256Mi pod limit; the root file system is read-only, so no perf data files.
    jvmFlags = listOf("-XX:MaxRAMPercentage=70", "-XX:+UseSerialGC", "-XX:-UsePerfData", "-Xss512k")
  }
}

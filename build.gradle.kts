plugins {
    java
}

group = "io.github.paarthshah"
version = "1.1.0"

repositories {
    mavenCentral()
    maven("https://repo.bluecolored.de/releases")
}

dependencies {
    // everything the addon needs at runtime is part of the BlueMap CLI
    compileOnly("de.bluecolored:bluemap-common:5.31")

    testImplementation("de.bluecolored:bluemap-common:5.31")
    testImplementation("de.bluecolored:bluemap-api:2.8.4") // bluemap-common's gradle-metadata is missing this version
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "utf-8"
    options.release = 25
}

tasks.withType<AbstractArchiveTask>().configureEach {
    isReproducibleFileOrder = true
    isPreserveFileTimestamps = false
}

tasks.test {
    useJUnitPlatform()
}

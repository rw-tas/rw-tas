plugins {
    java
    jacoco
    pmd
    checkstyle
    id("com.gradleup.shadow") version "9.2.2"
    id("com.github.spotbugs") version "6.5.15"
    id("com.diffplug.spotless") version "8.12.0"
}

val asmVersion = "9.7.1"
val junitVersion = "5.11.4"

dependencies {
    implementation("org.ow2.asm:asm:$asmVersion")
    implementation("org.ow2.asm:asm-commons:$asmVersion")

    testImplementation("org.ow2.asm:asm-util:$asmVersion")
    testImplementation(platform("org.junit:junit-bom:$junitVersion"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.named<JavaCompile>("compileJava") {
    // Strictly target Java 8 bytecode + stdlib so one JAR supports BOTH:
    // - 64-bit RW bundled jvm64 (Java 13)
    // - 32-bit RW bundled jvm (Java 8)
    options.release.set(8)
    options.encoding = "UTF-8"
}

tasks.named<JavaCompile>("compileTestJava") {
    options.release.set(17)
    options.encoding = "UTF-8"
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = true
    }
}

val agentManifestAttributes = mapOf(
    "Premain-Class" to "rwtas.agent.RwTasAgent",
    "Can-Redefine-Classes" to "true",
    "Can-Retransform-Classes" to "true",
    "Implementation-Title" to "RW-TAS JVM Agent",
    "Implementation-Version" to project.version.toString()
)

tasks.jar {
    manifest {
        attributes(agentManifestAttributes)
    }
}

tasks.shadowJar {
    archiveFileName.set("rw-tas-agent.jar")
    manifest {
        attributes(agentManifestAttributes)
    }
    relocate("org.objectweb.asm", "rwtas.shaded.asm")
    mergeServiceFiles()
}

tasks.build {
    dependsOn(tasks.shadowJar)
}

jacoco {
    // Uses Gradle's bundled JaCoCo compatible with JDK 17+
}

tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
}

pmd {
    toolVersion = "7.12.0"
    isConsoleOutput = false
    isIgnoreFailures = true
    ruleSets = emptyList()
    ruleSetFiles = files(rootProject.file("config/pmd/ruleset.xml"))
}

checkstyle {
    toolVersion = "10.21.4"
    isIgnoreFailures = false
    configFile = rootProject.file("config/checkstyle/checkstyle.xml")
}

spotbugs {
    ignoreFailures.set(false)
    effort.set(com.github.spotbugs.snom.Effort.DEFAULT)
    reportLevel.set(com.github.spotbugs.snom.Confidence.MEDIUM)
    excludeFilter.set(rootProject.file("config/spotbugs/exclude.xml"))
}

tasks.withType<com.github.spotbugs.snom.SpotBugsTask>().configureEach {
    reports {
        create("html") {
            required.set(true)
        }
        create("xml") {
            required.set(true)
        }
    }
}

spotless {
    isEnforceCheck = true
    lineEndings = com.diffplug.spotless.LineEnding.UNIX
    java {
        target("src/**/*.java")
        removeUnusedImports()
        trimTrailingWhitespace()
        endWithNewline()
    }
}

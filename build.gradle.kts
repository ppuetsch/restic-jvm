import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

buildscript {
    configurations.classpath {
        resolutionStrategy.activateDependencyLocking()
    }
    dependencies {
        constraints {
            classpath(libs.floor.jackson2.bom)
            classpath(libs.floor.guava)
            classpath(libs.floor.jsoup)
            classpath(libs.floor.httpclient5)
            classpath(libs.floor.json)
        }
    }
}

plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
    `maven-publish`
    signing
    alias(libs.plugins.ktlint)
    alias(libs.plugins.dokka)
    alias(libs.plugins.dokka.javadoc)
    alias(libs.plugins.detekt)
    alias(libs.plugins.dependency.check)
    alias(libs.plugins.sonarqube)
    alias(libs.plugins.pitest)
    alias(libs.plugins.cyclonedx)
    jacoco
}

group = "io.github.ppuetsch"
version = "0.2.0"

val repositoryUrl = "https://github.com/ppuetsch/restic-jvm"

// Users need at least this Java version: Jackson 3 requires 17. The build itself runs on a newer JDK.
val minimumJavaVersion = 17
val buildJavaVersion = 25

// CI runs the tests once on the minimum version to prove the bytecode and API level really work there.
val testJavaVersion = providers.gradleProperty("testJavaVersion").map(String::toInt).orElse(buildJavaVersion)

// Just below the level on Windows, where the FUSE mount tests do not run.
val minimumLineCoverage = "0.90".toBigDecimal()
val minimumBranchCoverage = "0.70".toBigDecimal()

// 97.5 % when introduced; the survivors are equivalent mutants such as removed Kotlin null checks.
val minimumMutationScorePercent = 95

// The pure parsers and argument builders, whose tests need no slow end-to-end runs.
val mutationTargetClasses =
    listOf(
        "io.github.ppuetsch.restic.ErrorOutput*",
        "io.github.ppuetsch.restic.Json*",
        "io.github.ppuetsch.restic.PruneOutputCollector*",
        "io.github.ppuetsch.restic.PruneResultKt*",
        "io.github.ppuetsch.restic.PruneSummaryParser*",
        "io.github.ppuetsch.restic.ArgumentBuilding*",
        "io.github.ppuetsch.restic.ResticConfiguration*",
    )
val mutationTargetTests =
    listOf(
        "io.github.ppuetsch.restic.ErrorMessageTest",
        "io.github.ppuetsch.restic.CheckAndPruneOutputTest",
        "io.github.ppuetsch.restic.GlobalArgumentsTest",
        "io.github.ppuetsch.restic.JsonAndErrorLinesTest",
    )

repositories {
    mavenCentral()
}

// The tests run on this machine, so they get the binary artifact of this machine's platform (if there is one).
val testMachinePlatform: String? =
    run {
        val operatingSystem = System.getProperty("os.name").lowercase()
        val architecture = if (System.getProperty("os.arch") in setOf("aarch64", "arm64")) "aarch64" else "x86_64"
        when {
            operatingSystem.startsWith("windows") -> "windows-$architecture".takeIf { architecture == "x86_64" }
            operatingSystem.startsWith("mac") -> "macos-$architecture"
            operatingSystem.startsWith("linux") -> "linux-$architecture"
            else -> null
        }
    }

dependencies {
    implementation(libs.jackson.databind)
    testMachinePlatform?.let { testRuntimeOnly(project(":restic-jvm-binary-$it")) }

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

dependencyLocking {
    lockAllConfigurations()
}

/**
 * The tool configurations (Dokka generator, ktlint, the Kotlin plugin's BouncyCastle) can only be resolved, not declared
 * on, so constraints cannot be added there. Versions are only ever raised, and none of this ends up in the published
 * metadata.
 */
val buildToolSecurityFloors =
    listOf(
        libs.floor.jackson2.bom,
        libs.floor.jsoup,
        libs.floor.freemarker,
        libs.floor.logback.classic,
        libs.floor.logback.core,
        libs.floor.bouncycastle.prov,
        libs.floor.bouncycastle.pg,
        libs.floor.bouncycastle.pkix,
        libs.floor.bouncycastle.util,
    ).map { it.get() }

configurations.configureEach {
    resolutionStrategy.eachDependency { raiseToSecurityFloor(this) }
}

fun raiseToSecurityFloor(details: DependencyResolveDetails) {
    val floor = buildToolSecurityFloors.find { it.module == details.requested.module } ?: return
    val floorVersion = floor.version ?: return
    val requestedVersion = details.requested.version ?: return
    if (isOlderThan(requestedVersion, floorVersion)) {
        details.useVersion(floorVersion)
        details.because("versions below $floorVersion have known vulnerabilities")
    }
}

fun isOlderThan(
    version: String,
    floor: String,
): Boolean {
    val versionParts = numericVersionParts(version)
    val floorParts = numericVersionParts(floor)
    val firstDifference = versionParts.zip(floorParts).firstOrNull { (versionPart, floorPart) -> versionPart != floorPart }
    return firstDifference?.let { (versionPart, floorPart) -> versionPart < floorPart } ?: (versionParts.size < floorParts.size)
}

fun numericVersionParts(version: String): List<Int> = version.split('.', '-').mapNotNull(String::toIntOrNull)

ktlint {
    version.set(libs.versions.ktlint.engine)
}

detekt {
    buildUponDefaultConfig = true
    config.setFrom(files("config/detekt/detekt.yml"))
    parallel = true
}

jacoco {
    toolVersion = libs.versions.jacoco.get()
}

dependencyCheck {
    failBuildOnCVSS = 7.0f
    formats = listOf("HTML", "SARIF")
    scanConfigurations = listOf("runtimeClasspath")
    // NVD's official yearly feeds need no API key, so the check also works for forks and never fails on an expired key.
    nvd.datafeedUrl = "https://nvd.nist.gov/feeds/json/cve/2.0/nvdcve-2.0-{0}.json.gz"
    analyzers.ossIndex.enabled = false
}

sonar {
    properties {
        property("sonar.projectKey", "ppuetsch_restic-jvm")
        property("sonar.organization", "ppuetsch")
        property("sonar.host.url", "https://sonarcloud.io")
        property("sonar.coverage.jacoco.xmlReportPaths", "build/reports/jacoco/test/jacocoTestReport.xml")
    }
}

kotlin {
    jvmToolchain(buildJavaVersion)
    explicitApi()
    compilerOptions {
        allWarningsAsErrors.set(true)
        jvmTarget.set(JvmTarget.fromTarget(minimumJavaVersion.toString()))
        // rejects JDK APIs newer than the minimum version, not only newer bytecode
        freeCompilerArgs.add("-Xjdk-release=$minimumJavaVersion")
    }

    // Catches accidental changes of the public API; confirm intended ones with updateKotlinAbi.
    @OptIn(ExperimentalAbiValidation::class)
    abiValidation {}
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(minimumJavaVersion)
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}

tasks.cyclonedxDirectBom {
    includeConfigs.set(listOf("runtimeClasspath"))
    projectType.set(org.cyclonedx.model.Component.Type.LIBRARY)
    jsonOutput.set(layout.buildDirectory.file("reports/sbom/restic-jvm-${project.version}.cdx.json"))
    xmlOutput.unsetConvention()
}

pitest {
    pitestVersion.set(libs.versions.pitest.core)
    junit5PluginVersion.set(libs.versions.pitest.junit5)
    targetClasses.set(mutationTargetClasses)
    targetTests.set(mutationTargetTests)
    threads.set(Runtime.getRuntime().availableProcessors())
    outputFormats.set(listOf("HTML", "XML"))
    timestampedReports.set(false)
    mutationThreshold.set(minimumMutationScorePercent)
}

// Every public declaration needs KDoc: without it the documentation and thus the build fails.
dokka {
    moduleName.set("restic-jvm")
    dokkaPublications.configureEach {
        failOnWarning.set(true)
    }
    dokkaSourceSets.configureEach {
        reportUndocumented.set(true)
        includes.from("docs/module.md")
        sourceLink {
            localDirectory.set(file("src/main/kotlin"))
            remoteUrl("$repositoryUrl/blob/v$version/src/main/kotlin")
            remoteLineSuffix.set("#L")
        }
    }
}

java {
    withSourcesJar()
}

val javadocJar =
    tasks.register<Jar>("javadocJar") {
        group = "documentation"
        description = "Packages the Dokka Javadoc as the javadoc jar of the publication."
        archiveClassifier.set("javadoc")
        from(tasks.named("dokkaGeneratePublicationJavadoc"))
    }

tasks.jar {
    manifest {
        attributes("Automatic-Module-Name" to "io.github.ppuetsch.restic")
    }
}

/** The end-to-end tests mostly wait for restic processes; each test class has repositories of its own. */
val parallelTestJvms = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)

tasks.test {
    useJUnitPlatform()
    maxParallelForks = parallelTestJvms
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(testJavaVersion.map(JavaLanguageVersion::of)) })
    finalizedBy(tasks.jacocoTestReport)
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = false
    }
}

tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
}

tasks.jacocoTestCoverageVerification {
    dependsOn(tasks.test)
    violationRules {
        rule {
            limit {
                counter = "LINE"
                minimum = minimumLineCoverage
            }
            limit {
                counter = "BRANCH"
                minimum = minimumBranchCoverage
            }
        }
    }
}

// detektMain and detektTest analyse with type resolution; plain `detekt` would see less.
tasks.named("check") {
    dependsOn("detektMain", "detektTest", tasks.jacocoTestCoverageVerification)
}

tasks.register("printVersion") {
    group = "help"
    description = "Prints the project version; the release workflow compares it with the tag."
    val projectVersion = project.version.toString()
    doLast { println(projectVersion) }
}

apply(from = "gradle/publishing.gradle.kts")

publishing {
    publications {
        create<MavenPublication>("library") {
            from(components["java"])
            artifact(javadocJar)
            artifactId = "restic-jvm"
            pom {
                name.set("restic-jvm")
                description.set("Kotlin/Java library that drives the restic backup CLI")
                licenses {
                    license {
                        name.set("The Apache License, Version 2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                    }
                }
            }
        }
    }
}

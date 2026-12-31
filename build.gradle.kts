import gg.jte.gradle.GenerateJteTask
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
// Gradle's public TestFilter does not expose --tests CLI patterns.
import org.gradle.api.internal.tasks.testing.filter.DefaultTestFilter
import org.gradle.api.tasks.compile.GroovyCompile
import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestListener
import org.gradle.api.tasks.testing.TestResult
import org.gradle.api.tasks.testing.junitplatform.JUnitPlatformOptions
import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    id("groovy") 
    id("io.micronaut.application") version "5.0.2"
    id("io.micronaut.openapi") version "5.0.2"
    id("com.gradleup.shadow") version "9.4.1"
    id("io.micronaut.aot") version "5.0.2"
    id("io.micronaut.test-resources") version "5.0.2"
    id("org.sonarqube") version "7.5.0.8588"
    id("jacoco")
    id("org.asciidoctor.jvm.pdf") version "4.0.2"
    id("gg.jte.gradle") version "3.2.4"
}

version = project.properties["kaijuVersion"]!!
group = "lol.pbu"

apply(from = "gradle/diagrams.gradle.kts")



repositories {
    mavenCentral()
}

dependencies {
    annotationProcessor("io.micronaut.data:micronaut-data-processor")
    annotationProcessor("io.micronaut:micronaut-http-validation")
    annotationProcessor("io.micronaut.openapi:micronaut-openapi")
    annotationProcessor("io.micronaut.security:micronaut-security-processor")
    annotationProcessor("io.micronaut.serde:micronaut-serde-processor")
    annotationProcessor("io.micronaut.validation:micronaut-validation-processor")
    annotationProcessor("org.slf4j:slf4j-nop")
    testAnnotationProcessor("org.slf4j:slf4j-nop")

    compileOnly("io.swagger.core.v3:swagger-annotations")
    implementation("io.micronaut:micronaut-http-client")
    implementation("io.micronaut.flyway:micronaut-flyway")
    implementation("io.micronaut.data:micronaut-data-jdbc")
    implementation("io.micronaut.security:micronaut-security")
    implementation("io.micronaut.security:micronaut-security-oauth2")
    implementation("io.micronaut.security:micronaut-security-jwt")
    implementation("io.micronaut.serde:micronaut-serde-jackson")
    implementation("io.micronaut.sql:micronaut-jdbc-hikari")
    implementation("io.micronaut.validation:micronaut-validation")
    implementation("gg.jte:jte-runtime:${project.properties["jteVersion"]}")
    implementation("jakarta.validation:jakarta.validation-api")
    implementation("org.locationtech.jts:jts-core:${project.properties["jtsVersion"]}")
    implementation("org.postgresql:postgresql")
    implementation("io.micronaut:micronaut-retry")
    implementation("io.micronaut:micronaut-management")
    implementation("io.micronaut.micrometer:micronaut-micrometer-core")
    implementation("io.micronaut.micrometer:micronaut-micrometer-observation-http")
    implementation("jakarta.mail:jakarta.mail-api:${project.properties["jakartaMailVersion"]}")
    implementation("org.eclipse.angus:angus-mail:${project.properties["angusMailVersion"]}")

    runtimeOnly("ch.qos.logback:logback-classic")
    runtimeOnly("org.flywaydb:flyway-database-postgresql")
    // Needed so shadowJar and nativeCompile can read application.yml at startup (tests pull it in indirectly).
    runtimeOnly("org.yaml:snakeyaml")

    testImplementation("org.apache.commons:commons-compress:${project.properties["commonsCompressVersion"]}")
    testImplementation("org.testcontainers:testcontainers")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.testcontainers:testcontainers-spock")
    testImplementation("net.datafaker:datafaker:${project.properties["datafakerVersion"]}")
    testImplementation("com.icegreen:greenmail:${project.properties["greenmailVersion"]}")
    testImplementation("ch.qos.logback:logback-classic")
    testRuntimeOnly("ch.qos.logback:logback-classic")
    testResourcesService("ch.qos.logback:logback-classic")
}



application {
    mainClass = "lol.pbu.Application"
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

jte {
    sourceDirectory.set(file("src/main/resources/views").toPath())
    generate()
}

val generateJteReflectConfig = tasks.register("generateJteReflectConfig") {
    group = "build"
    description = "Generates GraalVM reflection metadata for precompiled JTE templates."
    val jteTask = tasks.named<GenerateJteTask>("generateJte")
    val jteGeneratedDir = jteTask.flatMap { it.targetDirectory.map { path -> path.toFile() } }
    val metadataOutputDir = layout.buildDirectory.dir("generated-resources/jte-native")

    dependsOn(jteTask)
    inputs.dir(jteGeneratedDir)
        .withPropertyName("jteGeneratedDir")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(metadataOutputDir)
        .withPropertyName("jteReflectConfigDir")

    doLast {
        val sourceDir = jteGeneratedDir.get()
        val outputDir = metadataOutputDir.get().asFile
        if (outputDir.exists() && !outputDir.deleteRecursively()) {
            throw GradleException("Failed to clean ${outputDir.absolutePath}")
        }

        val generatedClasses = sourceDir.walkTopDown()
            .filter { it.isFile && it.name.startsWith("Jte") && it.name.endsWith("Generated.java") }
            .map { file ->
                file.relativeTo(sourceDir)
                    .path
                    .replace(File.separatorChar, '.')
                    .removeSuffix(".java")
            }
            .sorted()
            .toList()

        if (generatedClasses.isEmpty()) {
            throw GradleException("No JTE generated classes found in ${sourceDir.absolutePath}")
        }

        val reflectConfigFile = outputDir.resolve("META-INF/native-image/lol.pbu/kaiju-jte/reflect-config.json")
        reflectConfigFile.parentFile.mkdirs()

        val entriesJson = generatedClasses.joinToString(",\n") { className ->
            """
            |  {
            |    "name": "$className",
            |    "allDeclaredMethods": true,
            |    "fields": [
            |      { "name": "JTE_NAME" },
            |      { "name": "JTE_LINE_INFO" }
            |    ]
            |  }
            """.trimMargin()
        }
        reflectConfigFile.writeText("[\n$entriesJson\n]\n", Charsets.UTF_8)
    }
}

graalvmNative.toolchainDetection = false
graalvmNative {
    binaries {
        all {
            buildArgs.add("-H:+SharedArenaSupport")
            buildArgs.add("--color=always")
        }
    }
}




micronaut {
    runtime("netty")
    testRuntime("spock2")
    processing {
        incremental(true)
        annotations("lol.pbu.*")
    }
    testResources {
        sharedServer.set(true)
    }
    aot {
        // Please review carefully the optimizations enabled below
        // Check https://micronaut-projects.github.io/micronaut-aot/latest/guide/ for more details
        convertYamlToJava = true
        precomputeOperations = true
        cacheEnvironment = true
        optimizeClassLoading = true
        deduceEnvironment = true
        optimizeNetty = true
        replaceLogbackXml = true
    }
    openapi {
        client(file("src/docs/openapi.yaml")) {
            clientId.set("\${kaiju.test.base-url:/}")
            apiPackageName.set("lol.pbu.kaiju.client.api")
            modelPackageName.set("lol.pbu.kaiju.client.model")
            useReactive.set(false)
            noArgsConstructor.set(true)
            generateEnumConverters.set(false)
            schemaMapping.put("Geometry", "org.locationtech.jts.geom.Geometry")
            schemaMapping.put("Point", "org.locationtech.jts.geom.Point")
        }
    }
}

sourceSets {
    main {
        java {
            exclude("**/lol/pbu/kaiju/client/**")
        }
        resources {
            srcDir(generateJteReflectConfig)
        }
    }
    // Named nativeSmokeTest to avoid colliding with GraalVM plugin's nativeImageTestCompileOnly configuration
    create("nativeSmokeTest") {
        groovy.srcDir("src/nativeImageTest/groovy")
        compileClasspath += sourceSets.test.get().compileClasspath
        runtimeClasspath += sourceSets.test.get().runtimeClasspath
    }
}

val isGeneratingClient = gradle.startParameter.taskNames.any { it.contains("generateApiClient") }
tasks.named("generateClientOpenApiApis") {
    enabled = isGeneratingClient
}
tasks.named("generateClientOpenApiModels") {
    enabled = isGeneratingClient
}

tasks.register<Copy>("generateApiClient") {
    group = "openapi"
    description = "Generates and updates test HTTP client files from src/docs/openapi.yaml into src/test/java."
    dependsOn("generateClientOpenApiApis", "generateClientOpenApiModels")
    from(layout.buildDirectory.dir("generated/openapi/generateClientOpenApiApis/src/main/java"))
    from(layout.buildDirectory.dir("generated/openapi/generateClientOpenApiModels/src/main/java"))
    into("src/test/java")
    doLast {
        val updateProjectRequest = file("src/test/java/lol/pbu/kaiju/client/model/UpdateProjectRequest.java")
        var content = updateProjectRequest.readText()
        listOf("JSON_PROPERTY_LOCATIONS", "JSON_PROPERTY_CONTRIBUTIONS").forEach { prop ->
            val target = """
                |    @JsonProperty($prop)
                |    @JsonInclude(JsonInclude.Include.USE_DEFAULTS)
            """.trimMargin()
            val replacement = """
                |    @JsonProperty($prop)
                |    @JsonInclude(JsonInclude.Include.NON_NULL)
            """.trimMargin()
            if (!content.contains(target) && !content.contains(replacement)) {
                throw GradleException("Expected @JsonInclude annotation on UpdateProjectRequest.$prop in $updateProjectRequest")
            }
            content = content.replace(target, replacement)
        }
        updateProjectRequest.writeText(content)
    }
}
sonar {
    properties {
        property("sonar.projectKey", "PeanutButter-Unicorn_kaiju")
        property("sonar.organization", "peanutbutter-unicorn")
        property("sonar.host.url", "https://sonarcloud.io")
        property(
            "sonar.coverage.exclusions",
            "**/Application.java,**/gg/jte/generated/**,**/*\$Introspection*,**/Serde*Deserializer.java,**/Serde*Serializer.java"
        )
        property("sonar.coverage.jacoco.xmlReportPath", layout.buildDirectory.file("reports/jacoco/test/jacocoTestReport.xml").get().asFile.absolutePath)
        (System.getenv("SONAR_TOKEN") ?: System.getenv("sonar_token"))?.let { token ->
            if (token.isNotBlank()) {
                property("sonar.token", token)
            }
        }
    }
}

tasks.withType<io.micronaut.gradle.docker.MicronautDockerfile>().configureEach {
    baseImage = "eclipse-temurin:25-jre"
}

tasks.withType<io.micronaut.gradle.docker.NativeImageDockerfile>().configureEach {
    jdkVersion = "25"
}

tasks.withType<JavaCompile>().configureEach {
    val specVersion = project.findProperty("kaijuVersion")?.toString() ?: "0.1.0"
    options.compilerArgs.add("-Amicronaut.openapi.filename=kaiju-$specVersion")
}

tasks.register<Copy>("generateOpenApiSpec") {
    group = "documentation"
    description = "Exports the compile-time generated OpenAPI specification to src/docs/openapi.yaml."
    dependsOn("compileJava")
    from(layout.buildDirectory.dir("classes/java/main/META-INF/swagger")) {
        include("kaiju-*.yml")
        rename { "openapi.yaml" }
    }
    into(layout.projectDirectory.dir("src/docs"))
}
tasks.named<ProcessResources>("processResources") {
    val initDir = layout.projectDirectory.dir("database/init").asFile
    doFirst {
        val sqlFiles = initDir.listFiles { file -> file.isFile && file.extension == "sql" }
        if (!initDir.isDirectory || sqlFiles.isNullOrEmpty()) {
            throw GradleException("Required Flyway migration directory missing or has no SQL files: ${initDir.absolutePath}")
        }
    }
    from("database/init") {
        into("db/migration")
    }
}

tasks.named<ProcessResources>("processTestResources") {
    from("database/seed") {
        into("db/seed")
    }
}

// https://docs.gradle.org/current/userguide/upgrading_major_version_9.html#test_task_fails_when_no_tests_are_discovered
tasks.withType<AbstractTestTask>().configureEach {
    failOnNoDiscoveredTests = false
}

tasks.withType<Test>().configureEach {
    listOf(
        "kaiju.test.base-url",
        "datasources.default.url",
        "datasources.default.driver-class-name",
        "datasources.default.username",
        "datasources.default.password"
    ).forEach { prop ->
        System.getProperty(prop)?.let { value ->
            systemProperty(prop, value)
        }
    }
}

tasks.withType<GroovyCompile>().configureEach {
    groovyOptions.forkOptions.memoryMaximumSize = "2g"
}

val verifyAuthentikAvailable by tasks.registering {
    group = "verification"
    description = "Checks that Authentik is running and healthy before live Authentik integration tests."
    doLast {
        val probeUrl = "http://localhost:9000/application/o/kaiju/.well-known/openid-configuration"
        val client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build()
        val request = HttpRequest.newBuilder()
            .uri(URI.create(probeUrl))
            .timeout(Duration.ofSeconds(2))
            .GET()
            .build()

        val isHealthy = try {
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            response.statusCode() == 200
        } catch (_: Exception) {
            false
        }

        if (!isHealthy) {
            throw GradleException(
                """
                
                ================================================================================
                [ERROR] Authentik is not reachable at $probeUrl.
                Authentik is required to run live Authentik integration tests.

                Please start the Authentik service using:
                  docker compose -f database/compose.yml up -d authentik-server authentik-worker
                ================================================================================
                """.trimIndent()
            )
        }
    }
}

fun Test.configureKaijuLogging() {
    testLogging {
        events("failed", "standardError", "standardOut")
        exceptionFormat = TestExceptionFormat.FULL
        showExceptions = true
        showCauses = true
        showStackTraces = true
    }

    addTestListener(object : TestListener {
        override fun afterSuite(desc: TestDescriptor, result: TestResult) {
            if (desc.parent == null) {
                val summary = "Test Results: ${result.resultType} (${result.testCount} tests, ${result.successfulTestCount} passed, ${result.failedTestCount} failed, ${result.skippedTestCount} skipped)"
                val border = "=".repeat(summary.length)
                logger.lifecycle("\n$border\n$summary\n$border\n")
            }
        }
    })
}

val defaultMaxParallelForks = System.getProperty("kaiju.test.max-parallel-forks")?.toIntOrNull()?.coerceAtLeast(1)
    ?: (Runtime.getRuntime().availableProcessors() * 3 / 4).coerceAtLeast(1)
val offlineTestsRaw = providers.gradleProperty("offlineTests").orNull
val offlineTests = when {
    offlineTestsRaw == null -> false
    offlineTestsRaw.isEmpty() -> true
    else -> when (offlineTestsRaw.trim().lowercase()) {
        "true" -> true
        "false" -> false
        else -> throw GradleException(
            "Invalid -PofflineTests value '$offlineTestsRaw'. Expected 'true', 'false', or no value."
        )
    }
}
// Keep in sync with specs tagged @Tag("authentik").
val authentikSpecClasses = listOf(
    "lol.pbu.kaiju.security.AuthentikOidcIntegrationSpec",
    "lol.pbu.kaiju.security.ApiAudienceSecuritySpec"
)

fun globToRegex(pattern: String): Regex {
    val regexPattern = buildString {
        append("^")
        pattern.split(Regex("\\*+")).forEachIndexed { index, part ->
            if (index > 0) {
                append(".*")
            }
            append(Regex.escape(part))
        }
        append("$")
    }
    return Regex(regexPattern)
}

fun matchesAuthentikClassOnly(rawPattern: String, fqn: String): Boolean {
    val pattern = rawPattern.trim()
    if (pattern.isEmpty()) {
        return false
    }
    val regex = globToRegex(pattern)
    return regex.matches(fqn) || regex.matches(fqn.substringAfterLast('.'))
}

fun matchesAuthentikSpec(rawPattern: String, fqn: String): Boolean {
    val pattern = rawPattern.trim()
    if (pattern.isEmpty()) {
        return false
    }
    if (fqn.startsWith("$pattern.")) {
        return true
    }
    val simpleName = fqn.substringAfterLast('.')
    if (pattern.contains('*')) {
        val literalPrefix = pattern.substringBefore('*')
        if (listOf(fqn, simpleName).any { target ->
                "$target.".startsWith(literalPrefix) || literalPrefix.startsWith("$target.")
            }
        ) {
            return true
        }
    }
    val dotPrefixes = generateSequence(pattern.indexOf('.').takeIf { it >= 0 }) { prev ->
        pattern.indexOf('.', prev + 1).takeIf { it >= 0 }
    }.map { dotIndex -> pattern.substring(0, dotIndex) }
    return (sequenceOf(pattern) + dotPrefixes).any { candidate ->
        val regex = globToRegex(candidate)
        regex.matches(fqn) || regex.matches(simpleName)
    }
}

fun Test.configureKaijuTestDefaults() {
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    configureKaijuLogging()
}

val testTask = tasks.named<Test>("test") {
    maxParallelForks = defaultMaxParallelForks
    if (offlineTests) {
        useJUnitPlatform {
            excludeTags("authentik")
        }
    } else {
        dependsOn(verifyAuthentikAvailable)
    }
    configureKaijuLogging()
}

tasks.register<Test>("offlineTest") {
    group = "verification"
    description = "Runs tests that do not require a live Authentik instance."
    configureKaijuTestDefaults()
    maxParallelForks = defaultMaxParallelForks
    useJUnitPlatform {
        excludeTags("authentik")
    }
}

tasks.register<Test>("authentikTest") {
    group = "verification"
    description = "Runs live Authentik integration tests."
    dependsOn(verifyAuthentikAvailable)
    // Run sequentially because live tests share one local Authentik instance.
    configureKaijuTestDefaults()
    useJUnitPlatform {
        includeTags("authentik")
    }
}

gradle.taskGraph.whenReady {
    val graph = this
    if (!graph.hasTask(":verifyAuthentikAvailable")) {
        return@whenReady
    }
    val explicitlyRequested = gradle.startParameter.taskNames.any {
        it == "verifyAuthentikAvailable" || it.endsWith(":verifyAuthentikAvailable")
    }
    val shouldCheck = when {
        explicitlyRequested -> true
        graph.hasTask(":authentikTest") -> true
        !graph.hasTask(":test") -> true
        offlineTests -> false
        else -> {
            val test = testTask.get()
            if ((test.options as? JUnitPlatformOptions)?.excludeTags?.contains("authentik") == true) {
                false
            } else {
                val filter = test.filter
                val cliPatterns = (filter as? DefaultTestFilter)?.commandLineIncludePatterns.orEmpty()
                val scriptIncludes = filter.includePatterns
                val scriptExcludes = filter.excludePatterns
                authentikSpecClasses.any { fqn ->
                    (cliPatterns.isEmpty() || cliPatterns.any { matchesAuthentikSpec(it, fqn) }) &&
                        (scriptIncludes.isEmpty() || scriptIncludes.any { matchesAuthentikSpec(it, fqn) }) &&
                        scriptExcludes.none { matchesAuthentikClassOnly(it, fqn) }
                }
            }
        }
    }
    if (!shouldCheck) {
        verifyAuthentikAvailable.get().enabled = false
    }
}

tasks.register<Test>("nativeImageTest") {
    group = "verification"
    description = "Compiles the GraalVM native image and runs black-box tests against the running binary."
    dependsOn(tasks.named("nativeCompile"))
    testClassesDirs = sourceSets["nativeSmokeTest"].output.classesDirs
    classpath = sourceSets["nativeSmokeTest"].runtimeClasspath
    useJUnitPlatform()
    systemProperty("kaiju.native.binary", layout.buildDirectory.file("native/nativeCompile/kaiju").get().asFile.absolutePath)
    testLogging {
        events("failed", "standardError", "standardOut")
        exceptionFormat = TestExceptionFormat.FULL
        showExceptions = true
        showCauses = true
        showStackTraces = true
    }
}

tasks.register("validateMarkdown") {
    group = "verification"
    description = "Validates Markdown syntax, block rendering, and link integrity."
    doLast {
        val rootDir = projectDir
        val ignoreDirs = setOf(".git", ".gradle", "build", "node_modules", ".idea", ".vscode", ".agent", ".gemini", ".context")
        val mdFiles = rootDir.walkTopDown()
            .onEnter { it.name !in ignoreDirs }
            .filter { it.isFile && it.extension == "md" }
            .toList()
            .sortedBy { it.relativeTo(rootDir).path }

        println("🔍 Running Markdown & Link Audit across ${mdFiles.size} files...")

        val linkPattern = Regex("""(!?)\[([^\]]*)\]\(([^)]+)\)""")
        val headingPattern = Regex("""^(#{1,6})\s+(.+)$""")
        val lineRefPattern = Regex("""^L(\d+)(?:-L?(\d+))?$""")

        fun slugify(title: String): String {
            val cleaned = title.replace(Regex("""\[([^\]]+)\]\([^)]+\)"""), "$1")
                .replace(Regex("""[*_`]"""), "")
                .lowercase()
                .replace(Regex("""[^a-z0-9\s-]"""), "")
            return cleaned.trim().replace(Regex("""\s+"""), "-").replace(Regex("""-+"""), "-")
        }

        var totalLinks = 0
        var totalAnchors = 0
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        for (file in mdFiles) {
            val relPath = file.relativeTo(rootDir).path.replace('\\', '/')
            val rawContent = file.readText(Charsets.UTF_8)
            val lines = rawContent.lines()

            // 1. Check EOF newline
            if (!rawContent.endsWith("\n")) {
                errors.add("❌ [ERROR] $relPath:${lines.size} [Formatting] File missing trailing newline character")
            } else if (rawContent.endsWith("\n\n\n")) {
                warnings.add("⚠️ [WARNING] $relPath:${lines.size} [Formatting] Multiple consecutive trailing newlines at end of file")
            }

            // 2. Check first line heading
            val firstNonEmpty = lines.firstOrNull { it.isNotBlank() }
            if (firstNonEmpty != null && !firstNonEmpty.startsWith("#")) {
                warnings.add("⚠️ [WARNING] $relPath:1 [Syntax] File does not start with a top-level heading (# Title)")
            }

            // 3. Code fence balancing and blank lines
            var inCodeBlock = false
            var codeStartLine = 0
            for ((idx, line) in lines.withIndex()) {
                val lineNo = idx + 1
                val stripped = line.trim()
                if (stripped.startsWith("```")) {
                    if (!inCodeBlock) {
                        inCodeBlock = true
                        codeStartLine = lineNo
                        if (idx > 0 && lines[idx - 1].isNotBlank() && !lines[idx - 1].trim().startsWith("#")) {
                            warnings.add("⚠️ [WARNING] $relPath:$lineNo [Syntax] Code fence missing blank line above")
                        }
                    } else {
                        inCodeBlock = false
                        if (idx + 1 < lines.size && lines[idx + 1].isNotBlank()) {
                            warnings.add("⚠️ [WARNING] $relPath:$lineNo [Syntax] Closing code fence missing blank line below")
                        }
                    }
                } else if (!inCodeBlock) {
                    val headingMatch = headingPattern.matchEntire(stripped)
                    if (headingMatch != null) {
                        val title = headingMatch.groupValues[2]
                        if (title.endsWith(":")) {
                            warnings.add("⚠️ [WARNING] $relPath:$lineNo [Syntax] Heading has trailing colon: '$stripped'")
                        }
                        if (idx + 1 < lines.size && lines[idx + 1].isNotBlank()) {
                            errors.add("❌ [ERROR] $relPath:$lineNo [Syntax] Heading '$title' not followed by a blank line before next element")
                        }
                    }
                    if (line.contains("file:///")) {
                        errors.add("❌ [ERROR] $relPath:$lineNo [Link] Contains hardcoded 'file:///' URL; use relative repo path")
                    }
                }
            }
            if (inCodeBlock) {
                errors.add("❌ [ERROR] $relPath:$codeStartLine [Syntax] Unclosed code fence block")
            }

            // 4. Link audit
            val parentDir = file.parentFile
            for ((idx, line) in lines.withIndex()) {
                val lineNo = idx + 1
                for (match in linkPattern.findAll(line)) {
                    totalLinks++
                    val target = match.groupValues[3].trim()
                    if (target.startsWith("http://") || target.startsWith("https://") || target.startsWith("mailto:")) {
                        continue
                    }
                    val parts = target.split('#', limit = 2)
                    val relFile = parts[0].trim()
                    val fragment = if (parts.size > 1) parts[1].trim() else null

                    val targetFile = if (relFile.isEmpty()) file else parentDir.resolve(relFile).normalize()
                    if (targetFile.name.startsWith(".env")) {
                        errors.add("❌ [ERROR] $relPath:$lineNo [Link] Target path '$relFile' points to a gitignored environment file which does not exist in CI checkouts")
                        continue
                    }
                    if (!targetFile.exists()) {
                        errors.add("❌ [ERROR] $relPath:$lineNo [Link] Broken target path '$relFile' (does not exist on disk)")
                        continue
                    }

                    if (fragment != null) {
                        totalAnchors++
                        val lineMatch = lineRefPattern.matchEntire(fragment)
                        if (lineMatch != null) {
                            val startL = lineMatch.groupValues[1].toInt()
                            val endL = if (lineMatch.groupValues[2].isNotEmpty()) lineMatch.groupValues[2].toInt() else startL
                            val targetLines = targetFile.readLines(Charsets.UTF_8).size
                            if (startL > targetLines || endL > targetLines) {
                                errors.add("❌ [ERROR] $relPath:$lineNo [Ref] Line reference '$fragment' out of bounds (target file has $targetLines lines)")
                            }
                        } else if (targetFile.extension == "md") {
                            val targetHeadings = targetFile.readLines(Charsets.UTF_8)
                                .filter { it.trim().startsWith("#") }
                                .map { slugify(it.trim().replace(Regex("""^#+\s*"""), "")) }
                            val fragSlug = slugify(fragment)
                            if (fragSlug !in targetHeadings && fragment.lowercase() !in targetHeadings) {
                                warnings.add("⚠️ [WARNING] $relPath:$lineNo [Ref] Anchor '#$fragment' not found in target file headings")
                            }
                        }
                    }
                }
            }
        }

        val syntaxErrors = errors.count { it.contains("[Syntax]") || it.contains("[Formatting]") }
        val linkErrors = errors.count { it.contains("[Link]") }
        val refErrors = errors.count { it.contains("[Ref]") }

        val syntaxScore = maxOf(0, 100 - (syntaxErrors * 20))
        val linkScore = maxOf(0, 100 - (linkErrors * 25))
        val refScore = maxOf(0, 100 - (refErrors * 20))
        val overallScore = (syntaxScore + linkScore + refScore) / 3

        println("\n" + "=".repeat(64))
        println("  MARKDOWN & LINK INTEGRITY REPORT")
        println("=".repeat(64))
        println("  Files Scanned:        %3d".format(mdFiles.size))
        println("  Internal Links:       %3d".format(totalLinks))
        println("  Anchors & Line Refs:  %3d".format(totalAnchors))
        println("-".repeat(64))
        println("  Syntax & Rendering:   %3d%% %s".format(syntaxScore, if (syntaxScore == 100) "🟢 PASS" else "🔴 FAIL"))
        println("  Link Integrity:       %3d%% %s".format(linkScore, if (linkScore == 100) "🟢 PASS" else "🔴 FAIL"))
        println("  Anchor & Line Refs:   %3d%% %s".format(refScore, if (refScore == 100) "🟢 PASS" else "🔴 FAIL"))
        println("-".repeat(64))
        println("  Overall Health:       %3d%% %s".format(overallScore, if (errors.isEmpty()) "🟢 ALL KOSHER" else "🔴 ISSUES FOUND"))
        println("=".repeat(64) + "\n")

        if (errors.isNotEmpty() || warnings.isNotEmpty()) {
            println("Findings:")
            (errors + warnings).forEach { println("  $it") }
            println("\n")
        } else {
            println("✨ All markdown documents are syntactically accurate and all links are kosher!\n")
        }

        if (errors.isNotEmpty()) {
            throw GradleException("Markdown audit failed with ${errors.size} error(s).")
        }
    }
}

tasks.register("validateMarkdownLinks") {
    group = "verification"
    description = "Validates Markdown syntax, block rendering, and link integrity (alias for validateMarkdown)."
    dependsOn("validateMarkdown")
}

tasks.register("lighthouse") {
    group = "verification"
    description = "Legacy alias for validateMarkdown."
    dependsOn("validateMarkdown")
}

tasks.named("check") {
    dependsOn("validateMarkdown")
    dependsOn("generateOpenApiSpec")
}

tasks.jacocoTestReport {
    reports {
        xml.required.set(true)
    }
    classDirectories.setFrom(
        files(
            classDirectories.files.map {
                fileTree(it) {
                    exclude(
                        "lol/pbu/Application.class",
                        "gg/jte/generated/**",
                        "**/*\$Introspection*",
                        "**/Serde*Deserializer*",
                        "**/Serde*Serializer*"
                    )
                }
            }
        )
    )
}
tasks.test {
    finalizedBy(tasks.jacocoTestReport)
}

tasks.asciidoctorPdf {
    dependsOn("generateDiagrams")
    baseDirFollowsSourceDir()
    setSourceDir(file("src/docs/asciidoc"))
    setOutputDir(layout.buildDirectory.dir("docs/asciidoctor-pdf").get().asFile)
    sources {
        include("*.adoc")
    }
    asciidoctorj {
        attributes(
            mapOf(
                "source-highlighter" to "coderay",
                "imagesdir" to "images"
            )
        )
    }
}

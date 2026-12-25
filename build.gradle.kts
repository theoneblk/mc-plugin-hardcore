plugins {
    id("pl.allegro.tech.build.axion-release") version "1.21.5"
    java
    `maven-publish`
}

scmVersion {
    tag {
        prefix.set("v")
        initialVersion({ _, _ -> "1.0.0" })
    }
    versionCreator("simple")
}

val paperApiVersion = providers.gradleProperty("paperApiVersion")
    .orElse("26.1.+")
    .get()

val paperApiTarget = providers.gradleProperty("paperApiTarget")
    .orElse("26.1")
    .get()

// WorldCore publishes its API once for each Paper target.
val worldCoreVersion = "1.0.0-$paperApiTarget-SNAPSHOT"

val javaVersion = providers.gradleProperty("javaVersion")
    .orElse("25")
    .get()
    .toInt()

// `make build-all` runs one Gradle build per Paper target in parallel, so each target gets
// its own build directory. Without the property, output stays in build/.
providers.gradleProperty("paperApiTarget").orNull?.let { target ->
    layout.buildDirectory.set(layout.projectDirectory.dir("build/$target"))
}

val pluginVersion = providers.gradleProperty("releaseVersion").orNull ?: scmVersion.version

// One for each Paper version, such as 1.0.0-26.4 or 1.0.0-26.4-SNAPSHOT. Maven only treats a
// version as a snapshot when -SNAPSHOT comes last.
val publishedVersion = pluginVersion.removeSuffix("-SNAPSHOT") + "-$paperApiTarget" +
    if (pluginVersion.endsWith("-SNAPSHOT")) "-SNAPSHOT" else ""

val forgejoPackages = providers.gradleProperty("forgejoUrl").get() +
    "/api/packages/${providers.gradleProperty("forgejoOwner").get()}/maven"

group = "dev.example"
version = pluginVersion

repositories {
    maven("https://repo.papermc.io/repository/maven-public/")
    mavenCentral()
    // Packages from the other plugin repositories. Reading needs a token only while the Forgejo
    // account is not public, so one is sent only when it is set.
    exclusiveContent {
        forRepository {
            maven(forgejoPackages) {
                val token = providers.environmentVariable("PACKAGES_TOKEN").orNull
                if (!token.isNullOrBlank()) {
                    credentials(HttpHeaderCredentials::class) {
                        name = "Authorization"
                        value = "token $token"
                    }
                    authentication { create<HttpHeaderAuthentication>("header") }
                }
            }
        }
        filter { includeGroupAndSubgroups("dev.example") }
    }
}

// Gradle would otherwise keep using a downloaded WorldCore snapshot for a day.
configurations.configureEach {
    resolutionStrategy.cacheChangingModulesFor(0, "seconds")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")
    // Required at runtime: WorldCore is a hard dependency. Compile-only, so not in the jar.
    compileOnly("dev.example.worldcore:worldcore-api:$worldCoreVersion")

    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
    testImplementation("dev.example.worldcore:worldcore-api:$worldCoreVersion")
    testImplementation("dev.example.worldcore:worldcore-testing:$worldCoreVersion")
    testImplementation("org.mockito:mockito-core:5.23.0")
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(javaVersion))
}

tasks.processResources {
    val properties = mapOf(
        "version" to project.version,
        "apiVersion" to paperApiTarget
    )
    inputs.properties(properties)
    filesMatching("plugin.yml") {
        expand(properties)
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(javaVersion)
}

tasks.jar {
    archiveBaseName.set("HardcoreRespawn")
    archiveClassifier.set(paperApiTarget)
}

tasks.test {
    useJUnitPlatform()
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            // The jar to install on a server. WorldCore is a separate plugin, so the package lists
            // no dependencies.
            artifact(tasks.jar) { classifier = null } // the version already names the Paper version
            artifactId = "hardcorerespawn"
            version = publishedVersion
        }
    }
    repositories {
        maven(forgejoPackages) {
            name = "Forgejo"
            credentials(HttpHeaderCredentials::class) {
                name = "Authorization"
                value = "token ${providers.environmentVariable("PACKAGES_TOKEN").orNull}"
            }
            authentication { create<HttpHeaderAuthentication>("header") }
        }
    }
}

// Forgejo refuses to replace a release, so only the build of a tag may publish one. Without
// this, a master build of a commit that is already tagged would race the build of the tag.
val mayPublish = publishedVersion.endsWith("-SNAPSHOT") ||
    providers.environmentVariable("FORGEJO_REF_TYPE").orNull == "tag"
tasks.withType<PublishToMavenRepository>().configureEach {
    onlyIf("the version is a snapshot or this is the build of a tag") { mayPublish }
}

plugins {
    id("pl.allegro.tech.build.axion-release") version "1.21.5"
    java
    `maven-publish`
    id("com.modrinth.minotaur") version "2.10.0"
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
val worldCoreVersion = "1.1.0-$paperApiTarget"

val javaVersion = providers.gradleProperty("javaVersion")
    .orElse("25")
    .get()
    .toInt()

// Not shaded: Paper downloads it at startup through `libraries` in plugin.yml, which is
// filled in with this version when the jar is built.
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

// The jar that CI already published to Forgejo, so that Modrinth gets the same file. Detached, because
// a configuration of this project would resolve these coordinates to the project itself.
val publishedJar = configurations.detachedConfiguration(
    dependencies.create("$group:hardcorerespawn:$publishedVersion@jar")
)

// Run by the CI build of a tag, which also sets MODRINTH_TOKEN.
modrinth {
    projectId.set(providers.environmentVariable("MODRINTH_PROJECT_ID"))
    versionNumber.set(publishedVersion)
    versionType.set("release")
    changelog.set("")
    uploadFile.set(provider { publishedJar.singleFile })
    autoAddDependsOn.set(false) // it would download the jar in every build
    // Every Minecraft version this jar supports, separated by commas.
    gameVersions.set(
        providers.gradleProperty("modrinthGameVersions").orElse(paperApiTarget).map { it.split(",") }
    )
    loaders.set(listOf("paper"))
    dependencies {
        required.project("ssVI9Y8n") // WorldCore
    }
}

tasks.modrinth {
    setDependsOn(emptyList<Any>()) // Minotaur adds assemble, but nothing needs to be built
}

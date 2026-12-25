plugins {
    id("com.gradleup.shadow")
}

repositories {
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.extendedclip.com/releases/")
    maven("https://maven.maxhenkel.de/repository/public")
}

configurations.named("runtimeClasspath") {
    exclude(group = "org.checkerframework", module = "checker-qual")
    exclude(group = "com.google.errorprone", module = "error_prone_annotations")
    exclude(group = "com.google.code.findbugs", module = "jsr305")
    exclude(group = "com.google.j2objc", module = "j2objc-annotations")
    exclude(group = "com.google.auto.service", module = "auto-service-annotations")
    exclude(group = "org.jetbrains", module = "annotations")
    exclude(group = "org.jspecify", module = "jspecify")
}

dependencies {
    implementation(project(":pulse-addon"))

    compileOnly("org.spigotmc:spigot-api:${project.findProperty("spigotVersion")}")
    compileOnly("me.clip:placeholderapi:${project.findProperty("placeholderapiVersion")}")
    compileOnly("de.maxhenkel.voicechat:voicechat-api:${project.findProperty("voicechatApiVersion")}")
    compileOnly("net.flectone.pulse:api:${project.findProperty("flectonePulseVersion")}")
    compileOnly("org.jetbrains:annotations:${project.findProperty("annotationsVersion")}")

    testImplementation(platform("org.junit:junit-bom:${project.findProperty("junitVersion")}"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.spigotmc:spigot-api:${project.findProperty("spigotVersion")}")
    testImplementation("me.clip:placeholderapi:${project.findProperty("placeholderapiVersion")}")
    testImplementation("de.maxhenkel.voicechat:voicechat-api:${project.findProperty("voicechatApiVersion")}")
    testImplementation("net.flectone.pulse:api:${project.findProperty("flectonePulseVersion")}")
    testRuntimeOnly("com.h2database:h2:${project.findProperty("h2Version")}")
}

tasks.test {
    useJUnitPlatform()
}

tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar") {
    archiveClassifier.set("")
    filesMatching("META-INF/services/**") {
        duplicatesStrategy = DuplicatesStrategy.INCLUDE
    }
    mergeServiceFiles()
    relocate("com.zaxxer.hikari", "org.misqzy.flectonesocial.bukkit.libs.hikari")
    relocate("org.slf4j", "org.misqzy.flectonesocial.bukkit.libs.slf4j")
    relocate("org.yaml.snakeyaml", "org.misqzy.flectonesocial.bukkit.libs.snakeyaml")
    relocate("com.alessiodp.libby", "org.misqzy.flectonesocial.bukkit.libs.libby")
    exclude("net/flectone/**")
    exclude("flectonepulse.yml")
    exclude("module-info.class", "META-INF/versions/*/module-info.class")
    exclude("META-INF/maven/**", "META-INF/gradle/**", "META-INF/proguard/**")
    exclude("META-INF/services/javax.annotation.processing.Processor")
}

tasks.named("jar") {
    enabled = false
}

tasks.assemble {
    dependsOn(tasks.named("shadowJar"))
}

tasks.named<ProcessResources>("processResources") {
    val props = mapOf("pluginVersion" to project.version.toString())
    inputs.properties(props)
    filesMatching(listOf("plugin.yml")) {
        expand(props)
    }
}

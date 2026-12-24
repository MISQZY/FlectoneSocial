plugins {
    id("java-library")
    id("com.gradleup.shadow")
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
    api(project(":core"))

    compileOnly("net.flectone.pulse:api:${project.findProperty("flectonePulseVersion")}")
    compileOnly("org.apiguardian:apiguardian-api:${project.findProperty("apiguardianVersion")}")
    annotationProcessor("net.flectone.pulse:api:${project.findProperty("flectonePulseVersion")}")

    implementation("org.slf4j:slf4j-nop:${project.findProperty("slf4jVersion")}")

    testImplementation(platform("org.junit:junit-bom:${project.findProperty("junitVersion")}"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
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
    relocate("com.zaxxer.hikari", "org.misqzy.flectonesocial.addon.libs.hikari")
    relocate("org.slf4j", "org.misqzy.flectonesocial.addon.libs.slf4j")
    relocate("org.yaml.snakeyaml", "org.misqzy.flectonesocial.addon.libs.snakeyaml")
    relocate("com.alessiodp.libby", "org.misqzy.flectonesocial.addon.libs.libby")
    exclude("net/flectone/**")
    exclude("module-info.class", "META-INF/versions/*/module-info.class")
    exclude("META-INF/maven/**", "META-INF/gradle/**", "META-INF/proguard/**")
    exclude("META-INF/services/javax.annotation.processing.Processor")
}

tasks.named<Jar>("jar") {
    archiveClassifier.set("plain")
}

tasks.assemble {
    dependsOn(tasks.named("shadowJar"))
}

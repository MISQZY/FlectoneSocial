plugins {
    id("java-library")
}

dependencies {
    api("org.yaml:snakeyaml:${project.findProperty("snakeyamlVersion")}")
    implementation("com.zaxxer:HikariCP:${project.findProperty("hikariVersion")}")
    implementation("net.flectone:libby-core:${project.findProperty("libbyVersion")}")
    compileOnly("org.jetbrains:annotations:${project.findProperty("annotationsVersion")}")

    testImplementation(platform("org.junit:junit-bom:${project.findProperty("junitVersion")}"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testRuntimeOnly("com.h2database:h2:${project.findProperty("h2Version")}")
    testRuntimeOnly("org.slf4j:slf4j-nop:${project.findProperty("slf4jVersion")}")
}

val driverVersionsDir = layout.buildDirectory.dir("generated/sources/driverVersions/java/main")
val generateDriverVersions = tasks.register("generateDriverVersions") {
    val h2 = providers.gradleProperty("h2Version").get()
    val h2Sha256 = providers.gradleProperty("h2Sha256").get()
    val mysql = providers.gradleProperty("mysqlVersion").get()
    val mysqlSha256 = providers.gradleProperty("mysqlSha256").get()
    val mariadb = providers.gradleProperty("mariadbVersion").get()
    val mariadbSha256 = providers.gradleProperty("mariadbSha256").get()
    inputs.property("h2Version", h2)
    inputs.property("h2Sha256", h2Sha256)
    inputs.property("mysqlVersion", mysql)
    inputs.property("mysqlSha256", mysqlSha256)
    inputs.property("mariadbVersion", mariadb)
    inputs.property("mariadbSha256", mariadbSha256)
    outputs.dir(driverVersionsDir)
    doLast {
        val packageDir = driverVersionsDir.get().dir("org/misqzy/flectonesocial/common/storage").asFile
        packageDir.mkdirs()
        packageDir.resolve("DriverVersions.java").writeText(
            """
            package org.misqzy.flectonesocial.common.storage;

            /** Generated from gradle.properties - do not edit by hand. */
            public final class DriverVersions {
                public static final String H2 = "$h2";
                public static final String H2_SHA256 = "$h2Sha256";
                public static final String MYSQL = "$mysql";
                public static final String MYSQL_SHA256 = "$mysqlSha256";
                public static final String MARIADB = "$mariadb";
                public static final String MARIADB_SHA256 = "$mariadbSha256";
                private DriverVersions() {}
            }
            """.trimIndent()
        )
    }
}
sourceSets["main"].java.srcDir(generateDriverVersions)

tasks.test {
    useJUnitPlatform()
}

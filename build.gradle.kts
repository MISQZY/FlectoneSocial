plugins {
    java
    id("com.gradleup.shadow") version "9.6.1" apply false
}

allprojects {
    group = "org.misqzy.flectonesocial"
    version = providers.gradleProperty("pluginVersion").get()

    repositories {
        mavenLocal()
        mavenCentral()
    }
}

subprojects {
    if (subprojects.isNotEmpty()) return@subprojects

    apply(plugin = "java")

    java {
        toolchain.languageVersion.set(JavaLanguageVersion.of(providers.gradleProperty("javaVersion").get().toInt()))
    }

    dependencies {
        "compileOnly"("org.projectlombok:lombok:${rootProject.findProperty("lombokVersion")}")
        "annotationProcessor"("org.projectlombok:lombok:${rootProject.findProperty("lombokVersion")}")
    }

    tasks.withType<JavaCompile> {
        options.encoding = "UTF-8"
        options.release.set(providers.gradleProperty("javaVersion").get().toInt())
    }

    tasks.withType<ProcessResources> {
        filteringCharset = "UTF-8"
    }

    tasks.withType<AbstractArchiveTask>().configureEach {
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }

    val buildVersionPackages = mapOf(
        "core" to "org.misqzy.flectonesocial.common",
        "pulse-addon" to "org.misqzy.flectonesocial.addon",
        "bukkit" to "org.misqzy.flectonesocial.bukkit",
    )
    buildVersionPackages[project.name]?.let { packageName ->
        val outputDir = layout.buildDirectory.dir("generated/sources/buildVersion/java/main")
        val generateBuildVersion = tasks.register("generateBuildVersion") {
            val version = project.version.toString()
            inputs.property("version", version)
            outputs.dir(outputDir)
            doLast {
                val packageDir = outputDir.get().dir(packageName.replace('.', '/')).asFile
                packageDir.mkdirs()
                packageDir.resolve("BuildVersion.java").writeText(
                    """
                    package $packageName;

                    /** Generated from the {@code pluginVersion} gradle property - do not edit by hand. */
                    public final class BuildVersion {
                        public static final String VERSION = "$version";
                        private BuildVersion() {}
                    }
                    """.trimIndent()
                )
            }
        }
        extensions.getByType<JavaPluginExtension>().sourceSets["main"].java.srcDir(generateBuildVersion)
    }

    val archiveBaseNames = mapOf(
        "pulse-addon" to "FlectoneSocial-Addon",
        "bukkit" to "FlectoneSocial-Bukkit",
    )
    archiveBaseNames[project.name]?.let { baseName ->
        extensions.configure<BasePluginExtension> {
            archivesName.set(baseName)
        }
    }
}

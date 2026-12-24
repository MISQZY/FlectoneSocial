plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "FlectoneSocial"

include("core")
include("pulse-addon")
include("minecraft:bukkit")

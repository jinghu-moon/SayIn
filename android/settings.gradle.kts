pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven {
            url = uri("D:/100_Projects/110_Daily/IconKit/build/maven/internal")
            content { includeModule("io.github.jinghu-moon", "iconkit-custom") }
        }
        maven {
            url = uri("D:/100_Projects/110_Daily/IconKit/build/maven")
            content { includeVersion("io.github.jinghu-moon", "iconkit-core", "0.1.0-SNAPSHOT") }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "SayIn"
include(":app")
include(":miuix-design")
include(":translation", ":translation-benchmark")

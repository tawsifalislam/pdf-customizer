pluginManagement {
    repositories {
        // Local repo seeded from Maven Central / Google Maven via curl
        // (the VM's egress proxy makes Gradle's own downloads time out).
        // Kept first so Gradle resolves from disk instead of the network.
        maven { url = uri("file:///home/hatch/workspace/.local-maven") }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven { url = uri("file:///home/hatch/workspace/.local-maven") }
        google()
        mavenCentral()
    }
}
rootProject.name = "PDF Customizer"
include(":app")
include(":ppocr-sdk")

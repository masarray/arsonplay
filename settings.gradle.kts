pluginManagement {
    repositories {
        google()
        val centralMirror = providers.environmentVariable("ARSONPLAY_MAVEN_CENTRAL_MIRROR").orNull
        if (centralMirror == null) mavenCentral() else maven(centralMirror)
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        val centralMirror = providers.environmentVariable("ARSONPLAY_MAVEN_CENTRAL_MIRROR").orNull
        if (centralMirror == null) mavenCentral() else maven(centralMirror)
    }
}
rootProject.name = "ArSonPlay"
include(":app")

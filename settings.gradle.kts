pluginManagement {
    repositories {
        maven { url = uri("file:///home/hatch/android-setup/maven-repo") }
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven { url = uri("file:///home/hatch/android-setup/maven-repo") }
    }
}
rootProject.name = "randomalarm"
include(":app")

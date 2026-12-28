rootProject.name = "JFlux"
include("api", "core", "cli", "agent", "examples", "benchmarks")

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
        exclusiveContent {
            forRepository {
                maven("https://repo.spongepowered.org/repository/maven-public/")
            }
            filter {
                includeModule("org.spongepowered", "mixin")
            }
        }
    }
}

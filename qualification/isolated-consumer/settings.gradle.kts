val candidateRepository = providers.gradleProperty("komustCandidateRepository").orNull
val publicVerification = providers.gradleProperty("komustPublicVerification").map(String::toBooleanStrict).getOrElse(false)
val candidateVersion = providers.gradleProperty("komustCandidateVersion").get()
val candidateGroup = providers.gradleProperty("komustCandidateGroup").get()
val candidatePluginId = providers.gradleProperty("komustCandidatePluginId").get()

require(publicVerification == (candidateRepository == null)) {
    "Set either komustCandidateRepository for staged verification or komustPublicVerification=true for public verification"
}

require(Regex("(?:0|[1-9]\\d*)\\.(?:0|[1-9]\\d*)\\.(?:0|[1-9]\\d*)(?:-[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?").matches(candidateVersion)) {
    "The isolated consumer requires a fixed SemVer candidate, got '$candidateVersion'"
}
require(!candidateVersion.endsWith("-SNAPSHOT")) {
    "The isolated consumer refuses SNAPSHOT candidates: $candidateVersion"
}

pluginManagement {
    plugins {
        kotlin("jvm") version providers.gradleProperty("komustConsumerKotlin").getOrElse("2.4.0")
    }
    repositories {
        exclusiveContent {
            val stagedRepository = providers.gradleProperty("komustCandidateRepository").orNull
            val group = providers.gradleProperty("komustCandidateGroup").get()
            forRepository {
                if (stagedRepository != null) {
                    maven {
                        name = "komustCandidatePlugins"
                        url = uri(stagedRepository)
                    }
                } else {
                    mavenCentral { name = "komustCentralPluginDependencies" }
                }
            }
            filter {
                if (stagedRepository != null) {
                    includeGroup(providers.gradleProperty("komustCandidatePluginId").get())
                    includeGroup(group)
                } else {
                    includeModule(group, "komust-scope")
                    includeModule(group, "komust-compiler-plugin")
                    includeModule(group, "komust-engine")
                }
            }
        }
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    versionCatalogs {
        create("libs") {
            plugin("komust", candidatePluginId)
                .version(providers.gradleProperty("komustCandidateVersion").get())
        }
    }
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        exclusiveContent {
            forRepository {
                if (candidateRepository != null) {
                    maven {
                        name = "komustCandidateModules"
                        url = uri(candidateRepository)
                    }
                } else {
                    gradlePluginPortal { name = "komustPublicPlugins" }
                }
            }
            filter {
                if (candidateRepository != null) {
                    includeGroup(candidateGroup)
                    includeGroup(candidatePluginId)
                } else {
                    includeModule(candidatePluginId, "$candidatePluginId.gradle.plugin")
                    includeModule(candidateGroup, "komust-gradle-plugin")
                }
            }
        }
        mavenCentral()
    }
}

rootProject.name = "komust-isolated-consumer"

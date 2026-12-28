plugins {
    java
}

description = "Standalone command-line patch compiler"

dependencies {
    implementation(project(":core"))
    testImplementation(project(":api"))
}

tasks.jar {
    manifest.attributes["Main-Class"] = "io.jflux.cli.Main"
    from(configurations.runtimeClasspath.get().map { zipTree(it) }) {
        exclude("META-INF/**")
    }
    dependsOn(configurations.runtimeClasspath)
}

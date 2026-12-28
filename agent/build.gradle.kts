plugins {
    java
}

description = "Apply a prepared patch at class load time"

tasks.jar {
    manifest.attributes["Premain-Class"] = "io.jflux.agent.Agent"
}

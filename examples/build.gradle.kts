import java.nio.file.Files
import java.security.MessageDigest
import java.util.HexFormat

plugins {
    java
}

val compiler = configurations.create("compiler") { isTransitive = false }
val startupAgent = configurations.create("startupAgent") { isTransitive = false }

dependencies {
    compileOnly(project(":api"))
    compiler(project(":cli"))
    startupAgent(project(":agent"))
}

val classes = layout.buildDirectory.dir("classes/java/main")
val original = classes.map { it.file("vendor/Combat.class") }
val template = classes.map { it.file("io/jflux/examples/Bonus.class") }
val patched = layout.buildDirectory.dir("patched")
val bundleFile = layout.buildDirectory.file("patch.zip")

fun compilePatch(command: String, destination: Provider<RegularFile>) = tasks.register<JavaExec>(command) {
    group = "examples"
    dependsOn(tasks.classes)
    classpath = compiler
    mainClass.set("io.jflux.cli.Main")
    inputs.files(original, template)
    outputs.file(destination)
    val target = original.get().asFile
    val rule = template.get().asFile
    val output = destination.get().asFile
    doFirst {
        val hash = MessageDigest.getInstance("SHA-256").digest(target.readBytes())
        output.parentFile.mkdirs()
        Files.deleteIfExists(output.toPath())
        val mode = if (command == "patch") "apply" else command
        args(mode, target, rule, output, "--expect", HexFormat.of().formatHex(hash))
    }
}

val patch = compilePatch("patch", patched.map { it.file("vendor/Combat.class") })
val bundle = compilePatch("bundle", bundleFile)

val run = tasks.register<JavaExec>("run") {
    group = "examples"
    dependsOn(patch)
    classpath = files(patched) + sourceSets.main.get().runtimeClasspath
    mainClass.set("io.jflux.examples.Demo")
    jvmArgs("-Xverify:all")
}

val runAgent = tasks.register<JavaExec>("runAgent") {
    group = "examples"
    dependsOn(bundle, startupAgent)
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("io.jflux.examples.Demo")
    jvmArgs("-Xverify:all", "-javaagent:${startupAgent.singleFile}=${bundleFile.get().asFile}")
}

tasks.check {
    dependsOn(run, runAgent)
}

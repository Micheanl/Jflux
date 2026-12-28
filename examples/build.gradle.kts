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
val runtime = sourceSets.main.get().runtimeClasspath

fun example(suffix: String, targetName: String, ruleName: String, entry: String) {
    val original = classes.get().file("vendor/$targetName.class").asFile
    val rule = classes.get().file("io/jflux/examples/$ruleName.class").asFile
    val patched = layout.buildDirectory.dir("patched$suffix")
    val archive = layout.buildDirectory.file("patch$suffix.zip").get().asFile

    fun compilePatch(name: String, mode: String, output: File) = tasks.register<JavaExec>(name + suffix) {
        group = "examples"
        dependsOn(tasks.classes)
        classpath = compiler
        mainClass.set("io.jflux.cli.Main")
        inputs.files(original, rule)
        outputs.file(output)
        doFirst {
            val hash = MessageDigest.getInstance("SHA-256").digest(original.readBytes())
            output.parentFile.mkdirs()
            Files.deleteIfExists(output.toPath())
            args(mode, original, rule, output, "--expect", HexFormat.of().formatHex(hash))
        }
    }

    val patch = compilePatch("patch", "apply", patched.get().file("vendor/$targetName.class").asFile)
    val bundle = compilePatch("bundle", "bundle", archive)

    val run = tasks.register<JavaExec>("run$suffix") {
        group = "examples"
        dependsOn(patch)
        classpath = files(patched) + runtime
        mainClass.set("io.jflux.examples.$entry")
        jvmArgs("-Xverify:all")
    }

    val agent = tasks.register<JavaExec>("run${suffix}Agent") {
        group = "examples"
        dependsOn(bundle, startupAgent)
        classpath = runtime
        mainClass.set("io.jflux.examples.$entry")
        jvmArgs("-Xverify:all", "-javaagent:${startupAgent.singleFile}=$archive")
    }

    tasks.check {
        dependsOn(run, agent)
    }
}

example("", "Combat", "Bonus", "Demo")
example("Types", "Types", "Typed", "TypeDemo")
example("Flow", "Flow", "FlowPatch", "FlowDemo")
example("Handlers", "Handlers", "HandlerPatch", "HandlerDemo")
example("Joins", "Joins", "JoinPatch", "JoinDemo")
example("Edges", "Edges", "EdgePatch", "EdgeDemo")
example("Defaults", "Defaults", "DefaultsPatch", "DefaultsDemo")

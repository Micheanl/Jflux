plugins {
    java
}

val jmh = sourceSets.create("jmh")
val manual = sourceSets.create("manual")
val edits = sourceSets.create("edits")
val mixin = sourceSets.create("mixin")

val examples = project(":examples").layout.buildDirectory
val original = files(examples.dir("classes/java/main")).builtBy(":examples:compileJava")
val patched = files(examples.dir("patched")).builtBy(":examples:patch")
val transformed = layout.buildDirectory.dir("transformed")
val sponge = "org.spongepowered:mixin:0.8.7"

dependencies {
    add(jmh.compileOnlyConfigurationName, original)
    add(jmh.implementationConfigurationName, "org.openjdk.jmh:jmh-core:1.37")
    add(jmh.annotationProcessorConfigurationName, "org.openjdk.jmh:jmh-generator-annprocess:1.37")

    add(edits.compileOnlyConfigurationName, original)
    add(edits.compileOnlyConfigurationName, sponge)
    add(mixin.implementationConfigurationName, sponge)
    add(mixin.implementationConfigurationName, "org.ow2.asm:asm-tree:9.9")
    add(mixin.runtimeOnlyConfigurationName, "org.ow2.asm:asm-util:9.9")
    add(mixin.runtimeOnlyConfigurationName, "org.ow2.asm:asm-commons:9.9")
    add(mixin.runtimeOnlyConfigurationName, "com.google.guava:guava:33.4.8-jre")
    add(mixin.runtimeOnlyConfigurationName, "com.google.code.gson:gson:2.13.1")
}

tasks.named<JavaCompile>(edits.compileJavaTaskName) {
    options.release.set(17)
}

val applyMixin = tasks.register<JavaExec>("applyMixin") {
    val input = examples.file("classes/java/main/vendor/Combat.class")
    val output = transformed.map { it.file("vendor/Combat.class") }
    classpath = mixin.runtimeClasspath + edits.output + original
    mainClass.set("io.jflux.benchmarks.mixin.Run")
    inputs.file(input)
    outputs.file(output)
    args(input.get().asFile, output.get().asFile)
}

val variants = mapOf(
    "original" to original,
    "manual" to manual.output,
    "jflux" to patched,
    "mixin" to files(transformed).builtBy(applyMixin)
)

val quick = providers.gradleProperty("quick").map { it.toBooleanStrict() }.getOrElse(false)
val runs = variants.map { (variant, roots) ->
    tasks.register<JavaExec>("measure${variant.replaceFirstChar { it.uppercase() }}") {
        group = "benchmark"
        val report = layout.buildDirectory.file("reports/jmh/$variant.json").get().asFile
        classpath = jmh.runtimeClasspath + roots
        mainClass.set("org.openjdk.jmh.Main")
        val flags = "-Djava.awt.headless=true -Xms256m -Xmx256m -Dbench.original=${variant == "original"}"
        args("-jvmArgs", flags, "-t", "1", "-foe", "true", "-prof", "gc", "-rf", "json", "-rff", report)
        if (quick) {
            args("-f", "1", "-wi", "1", "-i", "1", "-w", "100ms", "-r", "100ms")
        } else {
            args("-f", "3", "-wi", "4", "-i", "5", "-w", "300ms", "-r", "300ms")
        }
        doFirst {
            report.parentFile.mkdirs()
        }
    }
}

tasks.register("compare") {
    group = "benchmark"
    description = "Compare original, hand-edited, JFlux and SpongePowered Mixin bytecode with JMH."
    dependsOn(runs)
}

tasks.jar {
    enabled = false
}

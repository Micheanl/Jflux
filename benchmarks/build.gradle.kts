import java.nio.file.Files
import java.security.MessageDigest
import java.util.HexFormat

plugins {
    java
}

val jmh = sourceSets.create("jmh")
val manual = sourceSets.create("manual")
val edits = sourceSets.create("edits")
val mixin = sourceSets.create("mixin")
val quotes = sourceSets.create("quotes")
val typed = sourceSets.create("typed")
val batches = sourceSets.create("batches")
val flow = sourceSets.create("flow")
val divisions = sourceSets.create("divisions")
val handlers = sourceSets.create("handlers")
val choices = sourceSets.create("choices")
val joins = sourceSets.create("joins")
val tickets = sourceSets.create("tickets")
val edges = sourceSets.create("edges")
val weave = sourceSets.create("weave")
val compiler = configurations.create("compiler") { isTransitive = false }

val examples = project(":examples").layout.buildDirectory
val original = files(examples.dir("classes/java/main")).builtBy(":examples:compileJava")
val patched = files(examples.dir("patched")).builtBy(":examples:patch")
val transformed = layout.buildDirectory.dir("transformed")
val sponge = "org.spongepowered:mixin:0.8.7"

dependencies {
    compiler(project(":cli"))
    add(quotes.compileOnlyConfigurationName, project(":api"))
    add(typed.compileOnlyConfigurationName, quotes.output)
    add(batches.compileOnlyConfigurationName, project(":api"))
    add(flow.compileOnlyConfigurationName, batches.output)
    add(divisions.compileOnlyConfigurationName, project(":api"))
    add(handlers.compileOnlyConfigurationName, divisions.output)
    add(choices.compileOnlyConfigurationName, project(":api"))
    add(joins.compileOnlyConfigurationName, choices.output)
    add(tickets.compileOnlyConfigurationName, project(":api"))
    add(edges.compileOnlyConfigurationName, tickets.output)
    add(weave.implementationConfigurationName, project(":core"))
    add(jmh.compileOnlyConfigurationName, original)
    for (suite in listOf(jmh, typed, flow, handlers, joins, edges, weave)) {
        add(suite.implementationConfigurationName, "org.openjdk.jmh:jmh-core:1.37")
        add(suite.annotationProcessorConfigurationName, "org.openjdk.jmh:jmh-generator-annprocess:1.37")
    }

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

fun patchFixture(name: String, fixture: SourceSet, target: String, rules: String): FileCollection {
    val directory = layout.buildDirectory.dir("patched$name")
    val task = tasks.register<JavaExec>("patch$name") {
        val classes = layout.buildDirectory.dir("classes/java/${fixture.name}").get().asFile
        val input = classes.resolve("vendor/$target.class")
        val template = classes.resolve("io/jflux/benchmarks/$rules.class")
        val output = directory.get().file("vendor/$target.class").asFile
        dependsOn(fixture.classesTaskName)
        classpath = compiler
        mainClass.set("io.jflux.cli.Main")
        inputs.files(input, template)
        outputs.file(output)
        doFirst {
            val hash = MessageDigest.getInstance("SHA-256").digest(input.readBytes())
            output.parentFile.mkdirs()
            Files.deleteIfExists(output.toPath())
            args("apply", input, template, output, "--expect", HexFormat.of().formatHex(hash))
        }
    }
    return files(directory).builtBy(task)
}

val quick = providers.gradleProperty("quick").map { it.toBooleanStrict() }.getOrElse(false)
fun measurements(suite: SourceSet, variants: Map<String, FileCollection>, prefix: String = "") = variants.map { (variant, roots) ->
    val directory = if (prefix.isEmpty()) "" else "${prefix.lowercase()}/"
    tasks.register<JavaExec>("measure$prefix${variant.replaceFirstChar { it.uppercase() }}") {
        group = "benchmark"
        val report = layout.buildDirectory.file("reports/jmh/$directory$variant.json").get().asFile
        classpath = suite.runtimeClasspath + roots
        mainClass.set("org.openjdk.jmh.Main")
        val flags = "-Djava.awt.headless=true -Xms256m -Xmx256m -Dbench.original=${variant == "original"}"
        args("-jvmArgs", flags, "-t", "1", "-foe", "true", "-prof", "gc", "-rf", "json", "-rff", report)
        if (suite == weave) {
            description = "Measure in-memory class weaving and verification with JMH."
            providers.gradleProperty("weaveTargets").orNull?.let { args("-p", "target=$it") }
        }
        if (quick) {
            args("-f", "1", "-wi", "1", "-i", "1", "-w", "100ms", "-r", "100ms")
        } else if (suite == weave) {
            val warmup = providers.gradleProperty("weaveWarmup").getOrElse("20")
            args("-f", "2", "-wi", warmup, "-i", "5", "-w", "500ms", "-r", "500ms")
        } else {
            val duration = when (suite) {
                handlers, joins, edges -> "200ms"
                typed -> "250ms"
                else -> "300ms"
            }
            args("-f", "3", "-wi", "4", "-i", "5", "-w", duration, "-r", duration)
        }
        doFirst {
            report.parentFile.mkdirs()
        }
    }
}

measurements(weave, mapOf("weave" to original))

val runs = measurements(jmh, mapOf(
    "original" to original,
    "manual" to manual.output,
    "jflux" to patched,
    "mixin" to files(transformed).builtBy(applyMixin)
))

val typeRuns = measurements(typed, mapOf(
    "original" to quotes.output,
    "manual" to manual.output,
    "jflux" to patchFixture("Types", quotes, "Quote", "Pricing")
), "Types")

val flowRuns = measurements(flow, mapOf(
    "original" to batches.output,
    "manual" to manual.output,
    "jflux" to patchFixture("Flow", batches, "Batch", "BatchRules")
), "Flow")

val handlerRuns = measurements(handlers, mapOf(
    "original" to divisions.output,
    "manual" to manual.output,
    "jflux" to patchFixture("Handlers", divisions, "Division", "DivisionRules")
), "Handlers")

val joinRuns = measurements(joins, mapOf(
    "original" to choices.output,
    "manual" to manual.output,
    "jflux" to files(
        patchFixture("Joins", choices, "Choice", "ChoiceRules"),
        patchFixture("Recovery", choices, "Recovery", "RecoveryRules")
    )
), "Joins")

val edgeRuns = measurements(edges, mapOf(
    "original" to tickets.output,
    "manual" to manual.output,
    "jflux" to patchFixture("Edges", tickets, "Ticket", "TicketRules")
), "Edges")

tasks.register("compare") {
    group = "benchmark"
    description = "Compare original, hand-edited, JFlux and SpongePowered Mixin bytecode with JMH."
    dependsOn(runs)
}

tasks.register("compareTypes") {
    group = "benchmark"
    description = "Compare numeric and String edits with original and hand-edited code."
    dependsOn(typeRuns)
}

tasks.register("compareFlow") {
    group = "benchmark"
    description = "Compare two edits in a short-circuit guard and a loop with an exception handler."
    dependsOn(flowRuns)
}

tasks.register("compareHandlers") {
    group = "benchmark"
    description = "Compare caller-side, hand-written and injected catch and finally blocks."
    dependsOn(handlerRuns)
}

tasks.register("compareJoins") {
    group = "benchmark"
    description = "Compare branch joins and recovery with a pending long operand."
    dependsOn(joinRuns)
}

tasks.register("compareEdges") {
    group = "benchmark"
    description = "Compare a patched constructor, shared call and loop with hand edits."
    dependsOn(edgeRuns)
}

tasks.jar {
    enabled = false
}

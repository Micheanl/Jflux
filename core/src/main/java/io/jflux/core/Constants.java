package io.jflux.core;

import io.jflux.api.Inlined;
import io.jflux.api.Patch;

import java.io.IOException;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.Opcode;
import java.lang.constant.ConstantDesc;
import java.lang.reflect.AccessFlag;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.jflux.core.Weaver.require;

public final class Constants {
    private Constants() {}

    record Edit(String name, String descriptor, ConstantDesc before, ConstantDesc after, List<String> uses) {
        Object boxed() {
            return switch (descriptor) {
                case "Z" -> (int) after != 0;
                case "B" -> ((Integer) after).byteValue();
                case "C" -> (char) (int) after;
                case "S" -> ((Integer) after).shortValue();
                default -> after;
            };
        }
    }

    private record Plan(String owner, ClassModel target, List<Edit> edits) {}

    public record Candidate(String field, String site, String evidence, int line, int instruction) {}

    public static List<Candidate> scan(Map<String, byte[]> original, byte[] template) {
        var plan = plan(original, template);
        return ConstantScan.find(original, plan.owner, plan.edits);
    }

    public static Map<String, byte[]> apply(Map<String, byte[]> original, byte[] template, List<Candidate> selected) {
        var plan = plan(original, template);
        var available = new HashSet<>(ConstantScan.find(original, plan.owner, plan.edits));
        var uses = new LinkedHashMap<String, List<String>>();
        for (var candidate : selected) {
            require(!candidate.evidence.equals("string-switch"), "Rebuild string switches from source");
            require(available.remove(candidate), "Duplicate or stale selection " + candidate.site());
            uses.computeIfAbsent(candidate.field(), ignored -> new ArrayList<>()).add(candidate.site());
        }
        var edits = plan.edits.stream().map(edit -> new Edit(edit.name, edit.descriptor, edit.before, edit.after,
                uses.getOrDefault(edit.name, List.of()))).toList();
        return BinaryLinker.apply(original, plan.owner, plan.target, edits);
    }

    public static Map<String, byte[]> apply(Map<String, byte[]> original, byte[] template) {
        var plan = plan(original, template);
        return BinaryLinker.apply(original, plan.owner, plan.target, plan.edits);
    }

    public static Map<String, byte[]> rebuild(Map<String, byte[]> original, byte[] template, Path sources)
            throws IOException {
        var plan = plan(original, template);
        var values = new LinkedHashMap<String, Object>();
        for (var edit : plan.edits) values.put(edit.name, edit.boxed());
        return SourceLinker.rebuild(original, sources, plan.owner, values);
    }

    static boolean isTemplate(ClassModel rules) {
        if (rules.fields().isEmpty()) return false;
        if (rules.fields().stream().anyMatch(f -> !uses(f).isEmpty())) return true;
        return rules.methods().stream().allMatch(m -> m.methodName().equalsString("<init>") && !Constructor.isTemplate(m))
                && rules.fields().stream().allMatch(f -> f.findAttribute(Attributes.constantValue()).isPresent());
    }

    private static Plan plan(Map<String, byte[]> original, byte[] template) {
        var file = ClassFile.of();
        var rules = file.parse(template);
        var owner = owner(rules);
        for (var method : rules.methods()) {
            require(method.methodName().equalsString("<init>") && method.methodType().equalsString("()V"),
                    "Keep constant declarations in a separate template");
            var body = new Body(method);
            require(Constructor.templateStart(body) == 2 && body.ops.size() == 3
                    && body.ops.getLast().opcode() == Opcode.RETURN, "Unexpected constant template constructor");
        }
        var target = read(original, owner);
        require(!rules.fields().isEmpty(), "Expected at least one static final constant");
        var edits = new LinkedHashMap<String, Edit>();
        for (var rule : rules.fields()) {
            String name = rule.fieldName().stringValue();
            var field = target.fields().stream().filter(f -> f.fieldName().equals(rule.fieldName())
                    && f.fieldType().equals(rule.fieldType())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("No matching field " + owner + "." + name));
            var before = value(field);
            var after = value(rule);
            require(!before.equals(after), "Unchanged constant " + name);
            require(!edits.containsKey(name), "Duplicate constant " + name);
            edits.put(name, new Edit(name, field.fieldType().stringValue(), before, after, uses(rule)));
        }
        return new Plan(owner, target, List.copyOf(edits.values()));
    }

    static String owner(ClassModel rules) {
        return rules.findAttribute(Attributes.runtimeInvisibleAnnotations()).stream()
                .flatMap(attribute -> attribute.annotations().stream())
                .filter(annotation -> annotation.className().equalsString(Patch.class.descriptorString()))
                .flatMap(annotation -> annotation.elements().stream())
                .filter(element -> element.name().equalsString("value"))
                .map(element -> ((AnnotationValue.OfClass) element.value()).classSymbol().descriptorString())
                .filter(type -> type.startsWith("L"))
                .map(type -> type.substring(1, type.length() - 1).replace('/', '.'))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Expected @Patch on template"));
    }

    static ClassModel read(Map<String, byte[]> original, String name) {
        var bytes = original.get(name);
        require(bytes != null, "Missing class " + name);
        var model = ClassFile.of().parse(bytes);
        require(model.thisClass().asInternalName().replace('/', '.').equals(name), "Wrong class for " + name);
        return model;
    }

    static ConstantDesc value(FieldModel field) {
        require(field.flags().has(AccessFlag.STATIC) && field.flags().has(AccessFlag.FINAL),
                "Expected static final field " + field.fieldName());
        return field.findAttribute(Attributes.constantValue()).orElseThrow(() ->
                new IllegalArgumentException("Missing ConstantValue on " + field.fieldName())).constant().constantValue();
    }

    private static List<String> uses(FieldModel field) {
        return field.findAttribute(Attributes.runtimeInvisibleAnnotations()).stream()
                .flatMap(attribute -> attribute.annotations().stream())
                .filter(annotation -> annotation.className().equalsString(Inlined.class.descriptorString()))
                .flatMap(annotation -> annotation.elements().stream())
                .flatMap(entry -> ((AnnotationValue.OfArray) entry.value()).values().stream())
                .map(value -> ((AnnotationValue.OfString) value).stringValue()).toList();
    }
}

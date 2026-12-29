package io.jflux.core;

import io.jflux.api.Edit;
import io.jflux.api.Patch;
import io.jflux.api.Rule;

import java.lang.classfile.AnnotationValue;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.constantpool.Utf8Entry;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class Weaver {
    static final ClassDesc MARKERS = Edit.class.describeConstable().orElseThrow();

    private static final ClassFile PATCHES = ClassFile.of(ClassFile.DebugElementsOption.DROP_DEBUG,
            ClassFile.LineNumbersOption.DROP_LINE_NUMBERS);

    private Weaver() {}

    private record Signature(Utf8Entry name, Utf8Entry type) {
        static Signature of(MethodModel method) {
            return new Signature(method.methodName(), method.methodType());
        }
    }

    private record RuleMethod(Template template, Options options) {}

    private record Options(String name, boolean all, boolean incoming) {
        static Options read(MethodModel method) {
            String name = method.methodName().stringValue();
            boolean all = false;
            boolean incoming = false;
            var annotations = method.findAttribute(Attributes.runtimeInvisibleAnnotations());
            if (annotations.isPresent()) {
                for (var annotation : annotations.get().annotations()) {
                    if (!annotation.className().equalsString(Rule.class.descriptorString())) continue;
                    for (var entry : annotation.elements()) {
                        switch (entry.name().stringValue()) {
                            case "value" -> {
                                String alias = ((AnnotationValue.OfString) entry.value()).stringValue();
                                if (!alias.isEmpty()) name = alias;
                            }
                            case "all" -> all = ((AnnotationValue.OfBoolean) entry.value()).booleanValue();
                            case "incoming" -> incoming = ((AnnotationValue.OfBoolean) entry.value()).booleanValue();
                            default -> throw new IllegalArgumentException("Unknown rule option " + entry.name());
                        }
                    }
                }
            }
            return new Options(name, all, incoming);
        }
    }

    public static Map<String, byte[]> applyAll(Map<String, byte[]> classes, byte[] patch) {
        var rules = PATCHES.parse(patch);
        if (Constants.isTemplate(rules)) return Constants.apply(classes, patch);
        var name = Constants.owner(rules);
        var original = classes.get(name);
        require(original != null, "Missing target class " + name);
        var result = new HashMap<>(classes);
        result.put(name, apply(original, patch));
        return Map.copyOf(result);
    }

    public static byte[] apply(byte[] original, byte[] patch) {
        var file = ClassFile.of();
        var target = file.parse(original);
        var rules = PATCHES.parse(patch);
        var changes = plan(target, rules);
        byte[] output = file.transformClass(target, (builder, element) -> {
            if (element instanceof MethodModel method) {
                var change = changes.get(Signature.of(method));
                if (change != null) {
                    builder.transformMethod(method, MethodTransform.transformingCode(change));
                    return;
                }
            }
            builder.with(element);
        });
        if (target.majorVersion() < 50) {
            new LegacyVerifier().verify(output);
        } else {
            var errors = file.verify(output);
            if (!errors.isEmpty()) throw errors.getFirst();
        }
        return output;
    }

    private static Map<Signature, CodeTransform> plan(ClassModel target, ClassModel rules) {
        var owner = target.thisClass().asSymbol();
        boolean matches = rules.findAttribute(Attributes.runtimeInvisibleAnnotations()).stream()
                .flatMap(attribute -> attribute.annotations().stream())
                .filter(annotation -> annotation.className().equalsString(Patch.class.descriptorString()))
                .flatMap(annotation -> annotation.elements().stream())
                .anyMatch(entry -> entry.name().equalsString("value")
                        && entry.value() instanceof AnnotationValue.OfClass value
                        && value.classSymbol().equals(owner));
        require(matches, "Expected @Patch targeting " + target.thisClass().asInternalName());

        var methods = new HashMap<String, List<MethodModel>>();
        for (var method : target.methods()) {
            if (!method.flags().has(AccessFlag.BRIDGE)) {
                methods.computeIfAbsent(method.methodName().stringValue(), unused -> new ArrayList<>()).add(method);
            }
        }
        var grouped = new HashMap<Signature, List<RuleMethod>>();
        List<MethodModel> roots = null;
        for (var rule : rules.methods()) {
            boolean constructor = rule.methodName().equalsString("<init>");
            if (constructor && !Constructor.isTemplate(rule)) continue;
            var options = Options.read(rule);
            String name = options.name;
            require(!constructor || name.equals("<init>"), "A constructor template must target a constructor");
            require(!name.startsWith("<") || name.equals("<init>") || name.equals("<clinit>"), "Unknown initializer");
            boolean fieldTemplate = constructor && rule.methodType().equalsString("()V")
                    && rules.methods().stream().noneMatch(m -> m.methodName().equalsString("<init>")
                    && !m.methodType().equalsString("()V"));
            var candidates = methods.getOrDefault(name, List.of());
            for (var template : Template.read(target, rule)) {
                var definition = new RuleMethod(template, options);
                if (fieldTemplate && template.field() != null) {
                    if (roots == null) roots = candidates.stream().filter(m -> !Constructor.delegates(m)).toList();
                    require(!roots.isEmpty(), "Missing constructor for " + template.field().name());
                    for (var root : roots) {
                        grouped.computeIfAbsent(Signature.of(root), unused -> new ArrayList<>()).add(definition);
                    }
                } else {
                    MethodModel match = null;
                    for (var candidate : candidates) {
                        if (!matchesParameters(owner, candidate, rule)) continue;
                        if (match != null) throw new IllegalArgumentException("Ambiguous target for " + name + rule.methodType());
                        match = candidate;
                    }
                    if (match == null) throw new IllegalArgumentException("Missing target for " + name + rule.methodType());
                    var key = Signature.of(match);
                    grouped.computeIfAbsent(key, unused -> new ArrayList<>()).add(definition);
                }
            }
        }
        var changes = new HashMap<Signature, CodeTransform>();
        for (var method : target.methods()) {
            var key = Signature.of(method);
            var templates = grouped.get(key);
            if (templates == null) continue;
            try {
                changes.put(key, transform(target, method, templates));
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException(key.name.stringValue() + key.type.stringValue() + ": " + ex.getMessage(), ex);
            }
        }
        if (changes.isEmpty() && rules.fields().stream().anyMatch(f -> f.findAttribute(Attributes.constantValue()).isPresent())) {
            throw new IllegalArgumentException("Use a class directory or the Constants API to update inlined callers");
        }
        require(!changes.isEmpty(), "Empty patch");
        return changes;
    }

    private static boolean matchesParameters(ClassDesc owner, MethodModel method, MethodModel rule) {
        boolean targetStatic = method.flags().has(AccessFlag.STATIC);
        boolean ruleStatic = rule.flags().has(AccessFlag.STATIC);
        if (targetStatic && !ruleStatic) return false;
        var expected = method.methodTypeSymbol();
        var actual = rule.methodTypeSymbol();
        int offset = !targetStatic && ruleStatic ? 1 : 0;
        if (expected.parameterCount() + offset != actual.parameterCount()
                || offset == 1 && !owner.equals(actual.parameterType(0))) return false;
        for (int i = 0; i < expected.parameterCount(); i++) {
            if (!expected.parameterType(i).equals(actual.parameterType(i + offset))) return false;
        }
        return true;
    }

    private static CodeTransform transform(ClassModel target, MethodModel method, List<RuleMethod> rules) {
        var parameters = new HashMap<Integer, ClassDesc>();
        int next = 0;
        if (!method.flags().has(AccessFlag.STATIC)) parameters.put(next++, target.thisClass().asSymbol());
        for (var type : method.methodTypeSymbol().parameterList()) {
            parameters.put(next, type);
            next += TypeKind.from(type).slotSize();
        }
        var source = new Body(method);
        var edits = new ArrayList<Change>();
        var constructor = method.methodName().equalsString("<init>") ? new LinkedHashMap<Change, Template>() : null;
        var patch = rules.getFirst().template.body().method.parent().orElseThrow();
        var expression = new Expression(parameters, patch.thisClass().asSymbol(), target.majorVersion());
        for (var rule : rules) {
            int first = edits.size();
            planRule(source, rule, expression, edits);
            if (constructor != null) {
                for (int i = first; i < edits.size(); i++) constructor.put(edits.get(i), rule.template);
            }
        }
        if (constructor != null) Constructor.check(source, constructor);
        return Change.combine(source, edits);
    }

    private static void planRule(Body source, RuleMethod rule, Expression expression, List<Change> edits) {
        var definition = rule.options;
        var template = rule.template.body();
        int start = rule.template.start();
        int end = rule.template.end();
        int count = edits.size();
        for (int i = start; i < end; i++) {
            var op = template.ops.get(i);
            if (Counter.isIndex(op)) continue;
            if (!(op instanceof InvokeInstruction call)
                    || call.opcode() != Opcode.INVOKESTATIC || !call.owner().matches(MARKERS)) continue;
            String name = call.name().stringValue();
            if (name.equals("when") && call.type().equalsString("(ZZ)V")) {
                require(!definition.all && !definition.incoming, "all and incoming only apply to match or local");
                require(rule.template.field() == null, "Expected match in a field initializer");
                edits.add(Comparison.plan(source, template, start, i, expression));
                start = i + 1;
            } else if (name.equals("match") || name.equals("local")) {
                var wrapper = template.handlers.isEmpty() ? null
                        : new HandlerTemplate(template, start, i, template.returnType, expression);
                edits.addAll(expression.plan(source, rule.template, start, i, name.equals("local"),
                        definition.all, definition.incoming, wrapper));
                return;
            } else {
                throw new IllegalArgumentException("Unsupported marker " + name);
            }
        }
        require(template.handlers.isEmpty(), "A guarded template needs a match or local expression");
        require(edits.size() > count && (start == end || start + 1 == end && template.ops.get(start).opcode() == Opcode.RETURN),
                "Expected when statements or a final match/local expression");
    }

    static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalArgumentException(reason);
    }

    private static final class LegacyVerifier extends ClassLoader {
        void verify(byte[] output) {
            var type = defineClass(null, output, 0, output.length);
            resolveClass(type);
            type.getDeclaredMethods();
        }
    }
}

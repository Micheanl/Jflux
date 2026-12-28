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
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class Weaver {
    static final ClassDesc MARKERS = Edit.class.describeConstable().orElseThrow();

    private Weaver() {}

    private record Signature(String name, MethodTypeDesc type) {
        static Signature of(MethodModel method) {
            return new Signature(method.methodName().stringValue(), method.methodTypeSymbol());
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

    public static byte[] apply(byte[] original, byte[] patch) {
        var file = ClassFile.of();
        var target = file.parse(original);
        var rules = file.parse(patch);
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
                    var matching = candidates.stream().filter(m -> matchesParameters(owner, m, rule)).toList();
                    String signature = name + rule.methodType().stringValue();
                    require(!matching.isEmpty(), "Missing target for " + signature);
                    require(matching.size() == 1, "Ambiguous target for " + signature);
                    var key = Signature.of(matching.getFirst());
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
                throw new IllegalArgumentException(key.name + key.type.descriptorString() + ": " + ex.getMessage(), ex);
            }
        }
        require(!changes.isEmpty(), "Empty patch");
        return changes;
    }

    private static boolean matchesParameters(ClassDesc owner, MethodModel method, MethodModel rule) {
        var expected = method.methodTypeSymbol();
        if (method.flags().has(AccessFlag.STATIC)) {
            if (!rule.flags().has(AccessFlag.STATIC)) return false;
        } else if (rule.flags().has(AccessFlag.STATIC)) {
            expected = expected.insertParameterTypes(0, owner);
        }
        return expected.parameterList().equals(rule.methodTypeSymbol().parameterList());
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

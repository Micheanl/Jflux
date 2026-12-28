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
import java.lang.classfile.instruction.IncrementInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.HashMap;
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

    private record RuleMethod(MethodModel method, String name, boolean all) {
        static RuleMethod read(MethodModel method) {
            String name = method.methodName().stringValue();
            boolean all = false;
            var annotations = method.findAttribute(Attributes.runtimeInvisibleAnnotations());
            if (annotations.isPresent()) {
                for (var annotation : annotations.get().annotations()) {
                    if (!annotation.className().equalsString(Rule.class.descriptorString())) continue;
                    for (var entry : annotation.elements()) {
                        if (entry.value() instanceof AnnotationValue.OfString alias && !alias.stringValue().isEmpty()) {
                            name = alias.stringValue();
                        }
                        if (entry.value() instanceof AnnotationValue.OfBoolean flag) all = flag.booleanValue();
                    }
                }
            }
            return new RuleMethod(method, name, all);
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
        for (var rule : rules.methods()) {
            if (rule.methodName().equalsString("<init>")) continue;
            require(!rule.methodName().equalsString("<clinit>"), "Static initializers in templates are unsupported");
            var definition = RuleMethod.read(rule);
            String name = definition.name;
            require(!name.startsWith("<"), "Cannot patch initializers");
            var candidates = methods.getOrDefault(name, List.of()).stream()
                    .filter(method -> matchesParameters(owner, method, rule)).toList();
            String signature = name + rule.methodType().stringValue();
            require(!candidates.isEmpty(), "Missing target for " + signature);
            require(candidates.size() == 1, "Ambiguous target for " + signature);
            var key = Signature.of(candidates.getFirst());
            grouped.computeIfAbsent(key, unused -> new ArrayList<>()).add(definition);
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
        for (var rule : rules) {
            var expression = new Expression(parameters, rule.method.parent().orElseThrow().thisClass().asSymbol(),
                    target.majorVersion());
            planRule(source, rule.method, expression, edits, rule.all);
        }
        return Change.combine(method, edits);
    }

    private static void planRule(Body source, MethodModel rule, Expression expression, List<Change> edits, boolean all) {
        var template = new Body(rule);
        int start = 0;
        for (int i = 0; i < template.ops.size(); i++) {
            var op = template.ops.get(i);
            require(!(op instanceof StoreInstruction || op instanceof IncrementInstruction),
                    "Assignments inside templates are unsupported");
            if (Counter.isIndex(op)) continue;
            if (!(op instanceof InvokeInstruction call)
                    || call.opcode() != Opcode.INVOKESTATIC || !call.owner().matches(MARKERS)) continue;
            String name = call.name().stringValue();
            if (name.equals("when") && call.type().equalsString("(ZZ)V")) {
                require(!all, "all=true only applies to match or local");
                edits.add(Comparison.plan(source, template, start, i, expression));
                start = i + 1;
            } else if (name.equals("match") || name.equals("local")) {
                var rest = template.ops.subList(start, template.ops.size());
                var wrapper = template.handlers.isEmpty() ? null
                        : new HandlerTemplate(template, start, i, rule.methodTypeSymbol().returnType(), expression);
                edits.addAll(expression.plan(source, rest, i - start, name.equals("local"), all, wrapper));
                return;
            } else {
                throw new IllegalArgumentException("Unsupported marker " + name);
            }
        }
        require(template.handlers.isEmpty(), "A guarded template needs a match or local expression");
        require(start > 0 && start + 1 == template.ops.size() && template.ops.get(start).opcode() == Opcode.RETURN,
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

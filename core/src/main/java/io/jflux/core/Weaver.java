package io.jflux.core;

import io.jflux.api.Edit;
import io.jflux.api.Patch;

import java.lang.classfile.AnnotationValue;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.IncrementInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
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

    public static byte[] apply(byte[] original, byte[] patch) {
        var file = ClassFile.of();
        var target = file.parse(original);
        var rules = file.parse(patch);
        var changes = plan(target, rules);
        byte[] output = file.transformClass(target, (builder, element) -> {
            if (element instanceof MethodModel method) {
                var change = changes.get(Signature.of(method));
                if (change != null) {
                    builder.transformMethod(method, MethodTransform.transformingCode(change.transform()));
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

    private static Map<Signature, Change> plan(ClassModel target, ClassModel rules) {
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
        var changes = new HashMap<Signature, Change>();
        for (var rule : rules.methods()) {
            String name = rule.methodName().stringValue();
            if (name.equals("<init>")) continue;
            require(!name.equals("<clinit>"), "Static initializers in templates are unsupported");
            var candidates = methods.getOrDefault(name, List.of()).stream()
                    .filter(method -> matchesParameters(owner, method, rule)).toList();
            String signature = name + rule.methodType().stringValue();
            require(!candidates.isEmpty(), "Missing target for " + signature);
            require(candidates.size() == 1, "Ambiguous target for " + signature);
            var method = candidates.getFirst();
            var key = Signature.of(method);
            require(!changes.containsKey(key), "Conflicting rules for " + signature);
            try {
                changes.put(key, change(target, method, rule));
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException(name + key.type.descriptorString() + ": " + ex.getMessage(), ex);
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

    private static Change change(ClassModel target, MethodModel method, MethodModel rule) {
        var parameters = new HashMap<Integer, ClassDesc>();
        int next = 0;
        if (!method.flags().has(AccessFlag.STATIC)) parameters.put(next++, target.thisClass().asSymbol());
        for (var type : method.methodTypeSymbol().parameterList()) {
            parameters.put(next, type);
            next += TypeKind.from(type).slotSize();
        }
        var source = instructions(method, next);
        var template = instructions(rule, next);
        for (int i = 0; i < template.size(); i++) {
            if (!(template.get(i) instanceof InvokeInstruction call)
                    || call.opcode() != Opcode.INVOKESTATIC || !call.owner().matches(MARKERS)) continue;
            String name = call.name().stringValue();
            if (name.equals("when") && call.type().equalsString("(ZZ)V")) {
                return Comparison.plan(source, template, i, parameters);
            }
            require(name.equals("match") || name.equals("local"), "Unsupported edit marker");
            var expression = new Expression(parameters, rule.parent().orElseThrow().thisClass().asSymbol(),
                    target.majorVersion());
            return expression.plan(source, template, i, name.equals("local"));
        }
        throw new IllegalArgumentException("Missing match, local or when");
    }

    private static List<Instruction> instructions(MethodModel method, int firstLocal) {
        var body = method.code().orElseThrow(() -> new IllegalArgumentException("Missing method body"));
        require(body.exceptionHandlers().isEmpty(), "Exception handlers are unsupported");
        var seen = new HashSet<Label>();
        var ops = new ArrayList<Instruction>();
        for (var element : body) {
            if (element instanceof LabelTarget binding) seen.add(binding.label());
            if (!(element instanceof Instruction op)) continue;
            if (op instanceof BranchInstruction jump) require(!seen.contains(jump.target()), "Unsupported back edge");
            if (op instanceof StoreInstruction store) require(store.slot() >= firstLocal, "Parameter reassigned");
            if (op instanceof IncrementInstruction inc) require(inc.slot() >= firstLocal, "Parameter modified");
            require(!(op instanceof LookupSwitchInstruction || op instanceof TableSwitchInstruction),
                    "Switch expressions are unsupported");
            ops.add(op);
        }
        return ops;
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

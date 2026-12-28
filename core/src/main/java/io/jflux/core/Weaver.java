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
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.IncrementInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

public final class Weaver {
    static final String INT_METHOD = "(I)I";
    private static final String MARKER_OWNER = Edit.class.getName().replace('.', '/');

    private Weaver() {}

    public static byte[] apply(byte[] original, byte[] patch) {
        var file = ClassFile.of();
        var target = file.parse(original);
        var rules = file.parse(patch);
        var changes = plan(target, rules);
        byte[] output = file.transformClass(target, (builder, element) -> {
            if (element instanceof MethodModel method && method.methodType().equalsString(INT_METHOD)) {
                var change = changes.get(method.methodName().stringValue());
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

    private static Map<String, Change> plan(ClassModel target, ClassModel rules) {
        var owner = target.thisClass().asSymbol();
        boolean matches = rules.findAttribute(Attributes.runtimeInvisibleAnnotations()).stream()
                .flatMap(attribute -> attribute.annotations().stream())
                .filter(annotation -> annotation.className().equalsString(Patch.class.descriptorString()))
                .flatMap(annotation -> annotation.elements().stream())
                .anyMatch(entry -> entry.name().equalsString("value")
                        && entry.value() instanceof AnnotationValue.OfClass value
                        && value.classSymbol().equals(owner));
        require(matches, "Expected @Patch targeting " + target.thisClass().asInternalName());

        var methods = new HashMap<String, MethodModel>();
        for (var method : target.methods()) {
            if (method.methodType().equalsString(INT_METHOD)) {
                methods.put(method.methodName().stringValue(), method);
            }
        }
        var changes = new HashMap<String, Change>();
        for (var rule : rules.methods()) {
            String name = rule.methodName().stringValue();
            if (name.equals("<init>")) continue;
            var method = methods.get(name);
            require(method != null, "Missing target method " + name + INT_METHOD);
            require(!changes.containsKey(name), "Conflicting rules for " + name);
            try {
                changes.put(name, change(method, rule, owner.descriptorString()));
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException(name + INT_METHOD + ": " + ex.getMessage(), ex);
            }
        }
        require(!changes.isEmpty(), "Empty patch");
        return changes;
    }

    private static Change change(MethodModel target, MethodModel rule, String owner) {
        String descriptor = rule.methodType().stringValue();
        boolean explicit = descriptor.startsWith("(" + owner + "I)");
        boolean staticRule = rule.flags().has(AccessFlag.STATIC);
        boolean staticTarget = target.flags().has(AccessFlag.STATIC);
        String parameters = explicit ? "(" + owner + "I)" : "(I)";
        require(descriptor.equals(parameters + "I") || descriptor.equals(parameters + "V"),
                "Unsupported template signature " + descriptor);
        require(!explicit || staticRule, "An explicit receiver requires a static template");
        require(staticTarget == (staticRule && !explicit), "Wrong receiver");

        int argument = staticTarget ? 0 : 1;
        var source = instructions(target, argument);
        var template = instructions(rule, argument);
        for (int i = 0; i < template.size(); i++) {
            if (template.get(i) instanceof InvokeInstruction call && call.opcode() == Opcode.INVOKESTATIC
                    && call.owner().asInternalName().equals(MARKER_OWNER)) {
                return switch (call.name().stringValue() + call.type().stringValue()) {
                    case "when(ZZ)V" -> Comparison.plan(source, template, i, argument);
                    case "match(I)I" -> Expression.plan(source, template, i, argument, false);
                    case "local(I)I" -> Expression.plan(source, template, i, argument, true);
                    default -> throw new IllegalArgumentException("Unsupported edit marker");
                };
            }
        }
        throw new IllegalArgumentException("Missing match, local or when");
    }

    private static List<Instruction> instructions(MethodModel method, int argument) {
        var body = method.code().orElseThrow(() -> new IllegalArgumentException("Missing method body"));
        require(body.exceptionHandlers().isEmpty(), "Exception handlers are unsupported");
        var seen = new HashSet<Label>();
        var ops = new ArrayList<Instruction>();
        for (var element : body) {
            if (element instanceof LabelTarget binding) seen.add(binding.label());
            if (!(element instanceof Instruction op)) continue;
            if (op instanceof BranchInstruction jump) require(!seen.contains(jump.target()), "Unsupported back edge");
            if (op instanceof StoreInstruction store) require(store.slot() > argument, "Parameter reassigned");
            if (op instanceof IncrementInstruction inc) require(inc.slot() > argument, "Parameter modified");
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

package io.jflux.core;

import java.lang.classfile.Attributes;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.attribute.StackMapFrameInfo.ObjectVerificationTypeInfo;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static io.jflux.core.Weaver.require;

record Template(Body body, int start, int end, FieldInstruction field) {
    static List<Template> read(ClassModel target, MethodModel rule) {
        var body = new Body(rule);
        var ops = body.ops;
        if (!rule.methodName().equalsString("<init>") && !rule.methodName().equalsString("<clinit>")) {
            return List.of(new Template(body, 0, ops.size(), null));
        }
        require(body.handlers.isEmpty(), "Use a value-returning @Rule method for guarded initializers");
        int start = Constructor.templateStart(body);
        int last = ops.size() - 1;
        require(last >= start && ops.get(last).opcode() == Opcode.RETURN, "Expected initializer return");
        var result = new ArrayList<Template>();
        for (int i = start; i < last; i++) {
            var op = ops.get(i);
            if (op instanceof FieldInstruction field && field.owner().equals(rule.parent().orElseThrow().thisClass())) {
                var mapped = bind(target, field);
                ops.set(i, mapped);
                if (op.opcode() == Opcode.PUTFIELD || op.opcode() == Opcode.PUTSTATIC) {
                    boolean instance = op.opcode() == Opcode.PUTFIELD;
                    require(instance == rule.methodName().equalsString("<init>"), "Wrong initializer for " + field.name());
                    if (instance) {
                        require(ops.get(start).opcode() == Opcode.ALOAD_0, "Expected this as field receiver");
                        start++;
                    }
                    result.add(new Template(body, start, i + 1, mapped));
                    start = i + 1;
                }
            } else if (op.opcode() == Opcode.POP || op.opcode() == Opcode.POP2
                    || op instanceof InvokeInstruction call && call.owner().matches(Weaver.MARKERS)
                    && call.name().equalsString("when")) {
                result.add(new Template(body, start, i + 1, null));
                start = i + 1;
            }
        }
        require(start == last && !result.isEmpty(), "Expected only marked initializer expressions");
        return result;
    }

    ClassDesc allocationType(int marker) {
        var stack = StackProbe.frames(body.method, Set.of(marker)).get(marker).stack();
        int size = field.opcode() == Opcode.PUTFIELD ? 2 : 1;
        require(stack.size() == size && stack.getLast() instanceof ObjectVerificationTypeInfo,
                "Expected an initialized field value");
        return ((ObjectVerificationTypeInfo) stack.getLast()).classSymbol();
    }

    private static FieldInstruction bind(ClassModel target, FieldInstruction field) {
        boolean isStatic = field.opcode() == Opcode.GETSTATIC || field.opcode() == Opcode.PUTSTATIC;
        for (var candidate : target.fields()) {
            if (!candidate.fieldName().equals(field.name()) || !candidate.fieldType().equals(field.type())) continue;
            require(candidate.flags().has(AccessFlag.STATIC) == isStatic, "Static mismatch for " + field.name());
            if (field.opcode() == Opcode.PUTSTATIC || field.opcode() == Opcode.PUTFIELD) {
                require(candidate.findAttribute(Attributes.constantValue()).isEmpty(),
                        "Cannot edit an inlined constant: " + field.name());
            }
            return FieldInstruction.of(field.opcode(), target.thisClass(), field.name(), field.type());
        }
        throw new IllegalArgumentException("Missing field " + field.name() + " " + field.type());
    }

    boolean matches(Body source, int from, int store, Fragment selection, Counter counter) {
        if (field == null) return selection.matches(source, from, counter);
        if (!(source.ops.get(store) instanceof FieldInstruction write)
                || field.opcode() != write.opcode() || !field.field().equals(write.field())) return false;
        if (!selection.matches(source, from, counter)) return false;
        if (field.opcode() == Opcode.PUTFIELD) {
            if (from == 0 || source.ops.get(from - 1).opcode() != Opcode.ALOAD_0) return false;
            from--;
        }
        require(source.singleEntry(from, store + 1), "External branch enters initializer of " + field.name());
        return true;
    }
}

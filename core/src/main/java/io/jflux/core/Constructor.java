package io.jflux.core;

import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.attribute.StackMapFrameInfo.ObjectVerificationTypeInfo;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

import static io.jflux.core.Weaver.require;
import static java.lang.classfile.attribute.StackMapFrameInfo.SimpleVerificationTypeInfo.UNINITIALIZED_THIS;
import static java.lang.constant.ConstantDescs.CD_Object;

final class Constructor {
    private Constructor() {}

    static boolean isTemplate(MethodModel rule) {
        return rule.code().orElseThrow().elementStream()
                .anyMatch(op -> op instanceof InvokeInstruction call && call.owner().matches(Weaver.MARKERS));
    }

    static boolean delegates(MethodModel method) {
        var owner = method.parent().orElseThrow().thisClass();
        var calls = new HashMap<Integer, Integer>();
        int index = 0;
        for (var element : method.code().orElseThrow()) {
            if (element instanceof InvokeInstruction call && call.name().equalsString("<init>")
                    && call.owner().equals(owner)) calls.put(index, call.typeSymbol().parameterCount());
            if (element instanceof Instruction) index++;
        }
        if (calls.isEmpty()) return false;
        var frames = StackProbe.frames(method, calls.keySet());
        for (var call : calls.entrySet()) {
            var stack = frames.get(call.getKey()).stack();
            if (stack.get(stack.size() - call.getValue() - 1) == UNINITIALIZED_THIS) return true;
        }
        return false;
    }

    static int templateStart(Body template) {
        if (!template.method.methodName().equalsString("<init>")) return 0;
        var ops = template.ops;
        require(ops.size() > 2 && ops.getFirst().opcode() == Opcode.ALOAD_0
                && ops.get(1) instanceof InvokeInstruction init && init.opcode() == Opcode.INVOKESPECIAL
                && init.owner().matches(CD_Object) && init.name().equalsString("<init>")
                && init.type().equalsString("()V"), "Expected an implicit Object constructor in the template");
        return 2;
    }

    private static boolean initializedAfterSuper(Body source) {
        var ops = source.ops;
        if (!source.handlers.isEmpty() || ops.size() < 3 || ops.getFirst().opcode() != Opcode.ALOAD_0
                || !(ops.get(1) instanceof InvokeInstruction init) || init.opcode() != Opcode.INVOKESPECIAL
                || !init.name().equalsString("<init>") || !init.type().equalsString("()V")
                || !init.owner().equals(source.method.parent().orElseThrow().superclass().orElse(null))) return false;
        for (int i = 2; i < ops.size() - 1; i++) {
            switch (ops.get(i).opcode().kind()) {
                case STORE, INCREMENT, BRANCH, LOOKUP_SWITCH, TABLE_SWITCH, RETURN, THROW_EXCEPTION,
                     DISCONTINUED_JSR, DISCONTINUED_RET -> { return false; }
                default -> {}
            }
        }
        return ops.getLast().opcode() == Opcode.RETURN;
    }

    static void check(Body source, Map<Change, Template> templates) {
        var starts = new HashSet<Integer>();
        for (var edit : templates.keySet()) {
            starts.add(edit.start());
            if (templates.get(edit).field() != null) continue;
            for (int i = edit.start(); i < edit.end(); i++) {
                require(!(source.ops.get(i) instanceof InvokeInstruction call && call.name().equalsString("<init>")),
                        "Cannot replace a constructor invocation");
            }
        }

        if (!starts.contains(0) && !starts.contains(1) && initializedAfterSuper(source)) return;
        var owner = source.method.parent().orElseThrow().thisClass().asSymbol();
        var frames = StackProbe.frames(source.method, starts);
        templates.forEach((edit, template) -> {
            var locals = frames.get(edit.start()).locals();
            require(!locals.isEmpty(), "Missing constructor receiver");
            var receiver = locals.getFirst();
            if (receiver == UNINITIALIZED_THIS) {
                require(!edit.guarded(), "Cannot install a handler before super() or this()");
                require(template.field() == null, "Cannot initialize a field before super() or this()");
                require(template.body().ops.subList(template.start(), template.end()).stream()
                        .noneMatch(op -> op instanceof LoadInstruction load && load.slot() == 0),
                        "Cannot use this before super() or this()");
            } else {
                require(receiver instanceof ObjectVerificationTypeInfo object && object.classSymbol().equals(owner),
                        "Cannot establish initialization of this");
            }
        });
    }
}

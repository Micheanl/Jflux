package io.jflux.core;

import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.attribute.StackMapFrameInfo.ObjectVerificationTypeInfo;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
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

    static int templateStart(Body template) {
        if (!template.method.methodName().equalsString("<init>")) return 0;
        var ops = template.ops;
        require(ops.size() > 2 && ops.getFirst().opcode() == Opcode.ALOAD_0
                && ops.get(1) instanceof InvokeInstruction init && init.opcode() == Opcode.INVOKESPECIAL
                && init.owner().matches(CD_Object) && init.name().equalsString("<init>")
                && init.type().equalsString("()V"), "Expected an implicit Object constructor in the template");
        return 2;
    }

    static void check(Body source, Map<Change, Body> templates) {
        var starts = new HashSet<Integer>();
        for (var edit : templates.keySet()) {
            starts.add(edit.start());
            for (int i = edit.start(); i < edit.end(); i++) {
                require(!(source.ops.get(i) instanceof InvokeInstruction call && call.name().equalsString("<init>")),
                        "Cannot replace a constructor invocation");
            }
        }

        var owner = source.method.parent().orElseThrow().thisClass().asSymbol();
        var frames = StackProbe.frames(source.method, starts);
        templates.forEach((edit, template) -> {
            var locals = frames.get(edit.start()).locals();
            require(!locals.isEmpty(), "Missing constructor receiver");
            var receiver = locals.getFirst();
            if (receiver == UNINITIALIZED_THIS) {
                require(!edit.guarded(), "Cannot install a handler before super() or this()");
                require(template.ops.stream().skip(templateStart(template))
                        .noneMatch(op -> op instanceof LoadInstruction load && load.slot() == 0),
                        "Cannot use this before super() or this()");
            } else {
                require(receiver instanceof ObjectVerificationTypeInfo object && object.classSymbol().equals(owner),
                        "Cannot establish initialization of this");
            }
        });
    }
}

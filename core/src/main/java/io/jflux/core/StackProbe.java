package io.jflux.core;

import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.TypeKind;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.attribute.StackMapFrameInfo;
import java.lang.classfile.attribute.StackMapFrameInfo.ObjectVerificationTypeInfo;
import java.lang.classfile.attribute.StackMapFrameInfo.SimpleVerificationTypeInfo;
import java.lang.classfile.attribute.StackMapFrameInfo.UninitializedVerificationTypeInfo;
import java.lang.classfile.attribute.StackMapFrameInfo.VerificationTypeInfo;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.LabelTarget;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class StackProbe {
    private StackProbe() {}

    static Map<Integer, List<TypeKind>> stacks(MethodModel method, Set<Integer> starts) {
        if (starts.isEmpty()) return Map.of();
        if (starts.equals(Set.of(0))) return Map.of(0, List.of());
        var result = new HashMap<Integer, List<TypeKind>>();
        frames(method, starts).forEach((index, frame) ->
                result.put(index, frame.stack().stream().map(StackProbe::kind).toList()));
        return Map.copyOf(result);
    }

    static Map<Integer, StackMapFrameInfo> frames(MethodModel method, Set<Integer> starts) {
        var file = ClassFile.of(ClassFile.StackMapsOption.GENERATE_STACK_MAPS);
        var owner = method.parent().orElseThrow();
        var bytes = file.build(owner.thisClass().asSymbol(), builder -> {
            owner.superclass().ifPresent(builder::withSuperclass);
            builder.withMethodBody(method.methodName().stringValue(),
                method.methodTypeSymbol(), method.flags().flagsMask(), out -> {
                    int index = 0;
                    for (var element : method.code().orElseThrow()) {
                        if (element instanceof Instruction op) {
                            if (starts.contains(index)) {
                                var next = out.newLabel();
                                out.goto_(next).labelBinding(next).lineNumber(index + 1);
                            }
                            out.with(op);
                            index++;
                        } else if (element instanceof LabelTarget || element instanceof ExceptionCatch) {
                            out.with(element);
                        }
                    }
                });
        });
        var code = (CodeAttribute) file.parse(bytes).methods().getFirst().code().orElseThrow();
        var sites = new HashMap<Integer, Integer>();
        code.findAttribute(Attributes.lineNumberTable()).ifPresent(table ->
                table.lineNumbers().forEach(line -> sites.put(line.startPc(), line.lineNumber() - 1)));

        var result = new HashMap<Integer, StackMapFrameInfo>();
        code.findAttribute(Attributes.stackMapTable()).ifPresent(table -> {
            for (var frame : table.entries()) {
                Integer index = sites.get(code.labelToBci(frame.target()));
                if (index != null) result.put(index, frame);
            }
        });
        if (!result.keySet().equals(starts)) throw new IllegalArgumentException("Missing stack frame at patch site");
        return Map.copyOf(result);
    }

    static TypeKind kind(VerificationTypeInfo type) {
        return switch (type) {
            case SimpleVerificationTypeInfo.INTEGER -> TypeKind.INT;
            case SimpleVerificationTypeInfo.FLOAT -> TypeKind.FLOAT;
            case SimpleVerificationTypeInfo.LONG -> TypeKind.LONG;
            case SimpleVerificationTypeInfo.DOUBLE -> TypeKind.DOUBLE;
            case SimpleVerificationTypeInfo.NULL -> TypeKind.REFERENCE;
            case ObjectVerificationTypeInfo _, UninitializedVerificationTypeInfo _ -> TypeKind.REFERENCE;
            default -> throw new IllegalArgumentException("Cannot spill uninitialized operand at patch site");
        };
    }
}

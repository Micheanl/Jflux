package io.jflux.core;

import java.lang.classfile.Instruction;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.ArrayLoadInstruction;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ConvertInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.OperatorInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ClassDesc;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static io.jflux.core.Weaver.require;
import static java.lang.constant.ConstantDescs.*;

record Expression(Map<Integer, ClassDesc> parameters, ClassDesc templateClass, int majorVersion) {
    Change plan(List<Instruction> source, List<Instruction> template, int marker, boolean local) {
        var signature = ((InvokeInstruction) template.get(marker)).typeSymbol();
        var pattern = template.subList(0, marker);
        require(pattern.stream().anyMatch(op -> op instanceof LoadInstruction || op instanceof InvokeInstruction
                || op instanceof FieldInstruction), "Expected a typed parameter, field or call");
        ClassDesc value = evaluate(pattern, null);
        require(signature.parameterCount() == 1 && signature.parameterType(0).equals(signature.returnType())
                && signature.returnType().equals(value.isPrimitive() ? value : CD_Object), "Marker type mismatch");
        require(template.getLast() instanceof ReturnInstruction ret && ret.typeKind() == kind(value),
                "The edit must preserve the expression type");

        var tail = template.subList(marker + 1, template.size() - 1);
        if (!tail.isEmpty() && tail.getFirst() instanceof TypeCheckInstruction cast
                && cast.opcode() == Opcode.CHECKCAST && cast.type().matches(value)) {
            tail = tail.subList(1, tail.size());
        }
        require(!tail.isEmpty(), "Empty edit");
        if (value.equals(CD_boolean) && negation(tail)) {
            tail = List.of(ConstantInstruction.ofIntrinsic(Opcode.ICONST_1), OperatorInstruction.of(Opcode.IXOR));
        }
        var result = evaluate(tail, value);
        require(value.equals(result), "Cannot change " + value.displayName() + " to " + result.displayName());
        int site = locate(source, pattern, local, kind(value));
        return new Change(site, site, tail);
    }

    private static boolean negation(List<Instruction> tail) {
        return tail.size() == 4 && tail.get(0).opcode() == Opcode.IFNE && tail.get(1).opcode() == Opcode.ICONST_1
                && tail.get(2).opcode() == Opcode.GOTO && tail.get(3).opcode() == Opcode.ICONST_0;
    }

    private static TypeKind kind(ClassDesc type) {
        return TypeKind.from(type).asLoadable();
    }

    private static int locate(List<Instruction> source, List<Instruction> pattern, boolean local, TypeKind kind) {
        int site = -1;
        int count = 0;
        for (int i = 0; i < source.size(); i++) {
            var op = source.get(i);
            require(!(op instanceof BranchInstruction), "Expected straight-line code");
            if (local && !(op instanceof StoreInstruction store && store.typeKind() == kind)) continue;
            if (i >= pattern.size() && matches(pattern, source, i - pattern.size())) {
                site = i;
                count++;
            }
        }
        require(count == 1, "Expected 1 site, found " + count);
        return site;
    }

    private static boolean matches(List<Instruction> pattern, List<Instruction> source, int start) {
        for (int i = 0; i < pattern.size(); i++) {
            var a = pattern.get(i);
            var b = source.get(start + i);
            if (a instanceof ConstantInstruction c) {
                if (!(b instanceof ConstantInstruction d) || !c.constantValue().equals(d.constantValue())) return false;
            } else if (a instanceof LoadInstruction load) {
                if (!(b instanceof LoadInstruction other) || load.slot() != other.slot()
                        || load.typeKind() != other.typeKind()) return false;
            } else if (a.opcode() != b.opcode()) {
                return false;
            } else if (a instanceof InvokeInstruction call) {
                if (!call.method().equals(((InvokeInstruction) b).method())) return false;
            } else if (a instanceof FieldInstruction field) {
                if (!field.field().equals(((FieldInstruction) b).field())) return false;
            } else if (a instanceof TypeCheckInstruction cast) {
                if (!cast.type().equals(((TypeCheckInstruction) b).type())) return false;
            }
        }
        return true;
    }

    private ClassDesc evaluate(List<Instruction> ops, ClassDesc initial) {
        var stack = new ArrayList<ClassDesc>();
        if (initial != null) stack.add(initial);
        for (var op : ops) {
            ClassDesc type = switch (op) {
                case LoadInstruction load -> {
                    var parameter = parameters.get(load.slot());
                    require(parameter != null && kind(parameter) == load.typeKind(), "Expected a method parameter");
                    yield parameter;
                }
                case ConstantInstruction c -> switch (c.constantValue()) {
                    case Integer i -> CD_int;
                    case Long l -> CD_long;
                    case Float f -> CD_float;
                    case Double d -> CD_double;
                    case String s -> CD_String;
                    default -> throw new IllegalArgumentException("Unsupported constant");
                };
                case ConvertInstruction conversion -> {
                    pop(stack, 1);
                    yield conversion.toType().upperBound();
                }
                case FieldInstruction field -> {
                    checkReference(field.owner().asSymbol());
                    checkReference(field.typeSymbol());
                    require(op.opcode() == Opcode.GETSTATIC || op.opcode() == Opcode.GETFIELD, "Unexpected field write");
                    if (op.opcode() == Opcode.GETFIELD) pop(stack, 1);
                    yield field.typeSymbol();
                }
                case InvokeInstruction call -> {
                    checkReference(call.owner().asSymbol());
                    call.typeSymbol().parameterList().forEach(this::checkReference);
                    checkReference(call.typeSymbol().returnType());
                    require(call.opcode() != Opcode.INVOKESPECIAL, "Special calls are unsupported");
                    pop(stack, call.typeSymbol().parameterCount() + (call.opcode() == Opcode.INVOKESTATIC ? 0 : 1));
                    yield call.typeSymbol().returnType();
                }
                case InvokeDynamicInstruction dynamic -> {
                    var factory = dynamic.bootstrapMethod();
                    require(initial != null && majorVersion >= 53
                            && factory.owner().equals(ClassDesc.of("java.lang.invoke.StringConcatFactory"))
                            && dynamic.typeSymbol().returnType().equals(CD_String),
                            "Only Java 9+ string concatenation is supported here");
                    pop(stack, dynamic.typeSymbol().parameterCount());
                    yield CD_String;
                }
                case TypeCheckInstruction cast -> {
                    require(cast.opcode() == Opcode.CHECKCAST, "Expected a reference cast");
                    checkReference(cast.type().asSymbol());
                    pop(stack, 1);
                    yield cast.type().asSymbol();
                }
                case ArrayLoadInstruction load -> {
                    pop(stack, 1);
                    ClassDesc array = pop(stack, 1);
                    require(array.isArray(), "Expected an array parameter");
                    yield array.componentType();
                }
                case OperatorInstruction operator -> operator(stack, operator);
                default -> throw new IllegalArgumentException("Unsupported expression: " + op.opcode());
            };
            require(!type.equals(CD_void), "Expected an expression value");
            stack.add(type);
        }
        require(stack.size() == 1, "The marker must select one complete expression");
        return stack.getFirst();
    }

    private void checkReference(ClassDesc type) {
        while (type.isArray()) type = type.componentType();
        if (type.isPrimitive()) return;
        String nested = templateClass.descriptorString().replace(';', '$');
        require(!type.equals(templateClass) && !type.descriptorString().startsWith(nested)
                        && !type.equals(Weaver.MARKERS),
                "Edit references a template class or another marker: " + type.displayName());
    }

    private static ClassDesc pop(List<ClassDesc> stack, int count) {
        require(stack.size() >= count, "Incomplete expression");
        ClassDesc first = count == 0 ? null : stack.get(stack.size() - count);
        stack.subList(stack.size() - count, stack.size()).clear();
        return first;
    }

    private static ClassDesc operator(List<ClassDesc> stack, OperatorInstruction operator) {
        return switch (operator.opcode()) {
            case ARRAYLENGTH -> {
                pop(stack, 1);
                yield CD_int;
            }
            case INEG, LNEG, FNEG, DNEG -> {
                pop(stack, 1);
                yield operator.typeKind().upperBound();
            }
            case IAND, IOR, IXOR -> pop(stack, 2).equals(CD_boolean) ? CD_boolean : CD_int;
            case IADD, ISUB, IMUL, IDIV, IREM, ISHL, ISHR, IUSHR,
                 LADD, LSUB, LMUL, LDIV, LREM, LSHL, LSHR, LUSHR, LAND, LOR, LXOR,
                 FADD, FSUB, FMUL, FDIV, FREM, DADD, DSUB, DMUL, DDIV, DREM -> {
                pop(stack, 2);
                yield operator.typeKind().upperBound();
            }
            default -> throw new IllegalArgumentException("Unsupported operator: " + operator.opcode());
        };
    }
}

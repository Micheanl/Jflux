package io.jflux.core;

import java.lang.classfile.Instruction;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.ArrayLoadInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ConvertInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.IncrementInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.NewMultiArrayInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.NewPrimitiveArrayInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.classfile.instruction.OperatorInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ClassDesc;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static io.jflux.core.Weaver.require;
import static java.lang.constant.ConstantDescs.*;

record Expression(Map<Integer, ClassDesc> parameters, ClassDesc templateClass, int majorVersion) {
    List<Change> plan(Body source, Template statement, int offset, int marker, boolean local,
                      boolean all, boolean incoming, HandlerTemplate wrapper) {
        var rule = statement.body();
        var field = statement.field();
        require(field == null || !local, "Use match in a field initializer");
        var signature = ((InvokeInstruction) rule.ops.get(marker)).typeSymbol();
        var pattern = rule.ops.subList(offset, marker);
        require(field != null || pattern.stream().anyMatch(op -> op instanceof LoadInstruction || op instanceof InvokeInstruction
                || op instanceof FieldInstruction), "Expected a typed parameter, field or call");
        var selection = new Fragment(rule, offset, pattern);
        var loop = selection.loop(signature.returnType());
        ClassDesc value;
        if (loop != null) value = loop.result();
        else if (field != null && pattern.stream().anyMatch(op -> op instanceof NewObjectInstruction
                || op instanceof NewPrimitiveArrayInstruction || op instanceof NewReferenceArrayInstruction
                || op instanceof NewMultiArrayInstruction)) value = statement.allocationType(marker);
        else value = selection.evaluate(this, null, signature.returnType(), true);
        require(signature.parameterCount() == 1 && signature.parameterType(0).equals(signature.returnType())
                && signature.returnType().equals(value.isPrimitive() ? value : CD_Object), "Marker type mismatch");
        require(field == null || field.typeSymbol().equals(value)
                || !field.typeSymbol().isPrimitive() && !value.isPrimitive(), "Field initializer type mismatch");
        Fragment tail;
        if (wrapper == null) {
            var context = this;
            if (loop != null) {
                var slots = new HashMap<>(parameters);
                slots.putAll(loop.locals());
                context = new Expression(slots, templateClass, majorVersion);
            }
            tail = context.tail(statement, marker, value);
        } else {
            require(wrapper.result().equals(value), "Guarded rule must return the selected expression type");
            tail = null;
        }
        var sites = new ArrayList<Change>();
        if (local && wrapper == null) sites.addAll(SplitLocal.plan(source, selection, tail, kind(value)));
        for (int i = pattern.size(); i < source.ops.size(); i++) {
            if (local && !(source.ops.get(i) instanceof StoreInstruction store && store.typeKind() == kind(value))) continue;
            var counter = new Counter();
            int start = i - pattern.size();
            if (!statement.matches(source, start, i, selection, counter)) continue;
            boolean shared = field == null && !source.singleEntry(start, local ? i + 1 : i);
            if (shared) {
                require(incoming, "External branch enters a matched expression; use @Rule(incoming = true) to include it");
                for (int pos = start + 1; pos < (local ? i + 1 : i); pos++) {
                    require(!source.predecessors(pos).contains(-1), "Exception handlers cannot enter an edit");
                }
            }
            if ((loop != null || shared) && source.ops.get(i).opcode() == Opcode.IRETURN) {
                require(source.returnType.equals(CD_int) || source.returnType.equals(value),
                        "Edit must preserve the narrow return type");
            }
            boolean sharedStore = shared && local
                    && source.predecessors(i).stream().anyMatch(j -> j < start || j >= start + pattern.size());
            if (sharedStore) {
                require(source.acceptsStore(i, value), "Incompatible reference type at incoming store");
                require(!source.boundaries.contains(i), "Shared store crosses a protection boundary");
            }
            if (wrapper != null) {
                sites.add(wrapper.wrap(source, start, i, counter, loop, sharedStore));
            } else if (sharedStore) {
                sites.add(Change.beforeStore(start, i, out -> tail.emit(out, counter)));
            } else {
                sites.add(Change.append(source, start, i, out -> tail.emit(out, counter)));
            }
        }
        require(sites.size() == 1 || (all && !sites.isEmpty()), "Expected 1 site, found " + sites.size()
                + (field == null ? "" : " for field " + field.name()));
        return sites;
    }

    private Fragment tail(Template statement, int marker, ClassDesc value) {
        var rule = statement.body();
        int end = statement.end() - 1;
        var last = rule.ops.get(end);
        if (statement.field() == null) {
            var discard = kind(value).slotSize() == 2 ? Opcode.POP2 : Opcode.POP;
            require(last.opcode() == discard || last instanceof ReturnInstruction ret && ret.typeKind() == kind(value),
                    "The edit must preserve the expression type");
        }
        var tail = rule.ops.subList(marker + 1, end);
        if (!tail.isEmpty() && tail.getFirst() instanceof TypeCheckInstruction cast
                && cast.opcode() == Opcode.CHECKCAST && cast.type().matches(value)) {
            tail = tail.subList(1, tail.size());
        }
        require(!tail.isEmpty(), "Empty edit");
        if (value.equals(CD_boolean) && negation(tail)) {
            tail = List.of(ConstantInstruction.ofIntrinsic(Opcode.ICONST_1), OperatorInstruction.of(Opcode.IXOR));
        }
        var replacement = new Fragment(rule, end - tail.size(), tail);
        var expected = statement.field() == null ? value : statement.field().typeSymbol();
        var result = replacement.evaluate(this, value, expected, statement.field() != null || rule.returnType.equals(expected));
        require(expected.equals(result), "Cannot change " + expected.displayName() + " to " + result.displayName());
        return replacement;
    }

    private static boolean negation(List<Instruction> tail) {
        return tail.size() == 4 && tail.get(0).opcode() == Opcode.IFNE && tail.get(1).opcode() == Opcode.ICONST_1
                && tail.get(2).opcode() == Opcode.GOTO && tail.get(3).opcode() == Opcode.ICONST_0;
    }

    private static TypeKind kind(ClassDesc type) {
        return TypeKind.from(type).asLoadable();
    }

    static boolean matches(List<Instruction> pattern, Body source, int start, Counter counter) {
        for (int i = 0; i < pattern.size(); i++) {
            var a = pattern.get(i);
            var b = source.ops.get(start + i);
            if (Counter.isIndex(a)) {
                if (!counter.bind(source, start + i)) return false;
            } else if (a instanceof ConstantInstruction c) {
                if (!(b instanceof ConstantInstruction d) || !c.constantValue().equals(d.constantValue())) return false;
            } else if (a instanceof LoadInstruction load) {
                if (!(b instanceof LoadInstruction other) || load.slot() != other.slot()
                        || load.typeKind() != other.typeKind()) return false;
            } else if (a instanceof StoreInstruction store) {
                if (!(b instanceof StoreInstruction other) || store.slot() != other.slot()
                        || store.typeKind() != other.typeKind()) return false;
            } else if (a instanceof IncrementInstruction inc) {
                if (!(b instanceof IncrementInstruction other) || inc.slot() != other.slot()
                        || inc.constant() != other.constant()) return false;
            } else if (a.opcode() != b.opcode()) {
                return false;
            } else if (a instanceof NewObjectInstruction obj) {
                if (!obj.className().equals(((NewObjectInstruction) b).className())) return false;
            } else if (a instanceof NewPrimitiveArrayInstruction array) {
                if (array.typeKind() != ((NewPrimitiveArrayInstruction) b).typeKind()) return false;
            } else if (a instanceof NewReferenceArrayInstruction array) {
                if (!array.componentType().equals(((NewReferenceArrayInstruction) b).componentType())) return false;
            } else if (a instanceof NewMultiArrayInstruction array) {
                var other = (NewMultiArrayInstruction) b;
                if (array.dimensions() != other.dimensions() || !array.arrayType().equals(other.arrayType())) return false;
            } else if (a instanceof InvokeDynamicInstruction call) {
                if (!call.invokedynamic().equals(((InvokeDynamicInstruction) b).invokedynamic())) return false;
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

    List<ClassDesc> operands(List<Instruction> ops, ClassDesc initial) {
        var stack = new ArrayList<ClassDesc>();
        if (initial != null) stack.add(initial);
        for (var op : ops) step(stack, op, initial != null);
        return stack;
    }

    int booleanEnd(List<Instruction> ops, int start, int limit) {
        var stack = new ArrayList<ClassDesc>();
        int end = -1;
        for (int i = start; i < limit && ops.get(i).opcode().kind() != Opcode.Kind.BRANCH; i++) {
            step(stack, ops.get(i), false);
            if (stack.size() == 1 && stack.getFirst().equals(CD_boolean)) end = i + 1;
        }
        require(end > start && end < limit, "Expected two boolean arguments to when");
        return end;
    }

    void step(List<ClassDesc> stack, Instruction op, boolean replacement) {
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
                if (Counter.isIndex(call)) yield CD_int;
                checkReference(call.owner().asSymbol());
                call.typeSymbol().parameterList().forEach(this::checkReference);
                checkReference(call.typeSymbol().returnType());
                require(call.opcode() != Opcode.INVOKESPECIAL, "Special calls are unsupported");
                pop(stack, call.typeSymbol().parameterCount() + (call.opcode() == Opcode.INVOKESTATIC ? 0 : 1));
                yield call.typeSymbol().returnType();
            }
            case InvokeDynamicInstruction dynamic -> {
                var factory = dynamic.bootstrapMethod();
                require(replacement && majorVersion >= 53
                        && factory.owner().equals(ClassDesc.of("java.lang.invoke.StringConcatFactory"))
                        && dynamic.typeSymbol().returnType().equals(CD_String),
                        "Only Java 9+ string concatenation is supported here");
                pop(stack, dynamic.typeSymbol().parameterCount());
                yield CD_String;
            }
            case TypeCheckInstruction cast -> {
                checkReference(cast.type().asSymbol());
                pop(stack, 1);
                yield cast.opcode() == Opcode.INSTANCEOF ? CD_boolean : cast.type().asSymbol();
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

    void checkReference(ClassDesc type) {
        while (type.isArray()) type = type.componentType();
        if (type.isPrimitive()) return;
        String nested = templateClass.descriptorString().replace(';', '$');
        require(!type.equals(templateClass) && !type.descriptorString().startsWith(nested)
                        && !type.equals(Weaver.MARKERS),
                "Edit references a template class or another marker: " + type.displayName());
    }

    private static ClassDesc pop(List<ClassDesc> stack, int count) {
        require(stack.size() >= count, "Incomplete expression");
        ClassDesc first = null;
        for (int i = 0; i < count; i++) first = stack.removeLast();
        return first;
    }

    private static ClassDesc operator(List<ClassDesc> stack, OperatorInstruction operator) {
        return switch (operator.opcode()) {
            case LCMP, FCMPL, FCMPG, DCMPL, DCMPG -> {
                pop(stack, 2);
                yield CD_int;
            }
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

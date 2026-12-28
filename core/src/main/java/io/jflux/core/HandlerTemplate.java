package io.jflux.core;

import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.IncrementInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.NewMultiArrayInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ClassDesc;
import java.util.ArrayList;
import java.util.List;

import static io.jflux.core.Weaver.require;

record HandlerTemplate(Body code, int start, int marker, ClassDesc result, Expression expression) {
    HandlerTemplate {
        boolean protectedSite = false;
        for (var entry : code.handlers) {
            int from = code.position(entry.tryStart());
            int to = code.position(entry.tryEnd());
            require(from >= start && to > marker && code.position(entry.handler()) > marker,
                    "The try block must surround the whole selected expression");
            require(from == start || from > marker, "Partial protection in the template");
            if (from == start) protectedSite = true;
            entry.catchType().ifPresent(type -> expression.checkReference(type.asSymbol()));
        }
        require(protectedSite, "Place match or local at the start of try");
        for (int i = marker + 1; i < code.ops.size(); i++) {
            var op = code.ops.get(i);
            if (Counter.isIndex(op)) continue;
            switch (op) {
                case StoreInstruction store -> require(store.slot() >= code.firstLocal, "Template reassigns a parameter");
                case IncrementInstruction inc -> require(inc.slot() >= code.firstLocal, "Template modifies a parameter");
                case InvokeInstruction call -> {
                    expression.checkReference(call.owner().asSymbol());
                    expression.checkReference(call.typeSymbol().returnType());
                    call.typeSymbol().parameterList().forEach(expression::checkReference);
                }
                case FieldInstruction field -> {
                    expression.checkReference(field.owner().asSymbol());
                    expression.checkReference(field.typeSymbol());
                }
                case NewObjectInstruction obj -> expression.checkReference(obj.className().asSymbol());
                case NewReferenceArrayInstruction array -> expression.checkReference(array.componentType().asSymbol());
                case NewMultiArrayInstruction array -> expression.checkReference(array.arrayType().asSymbol());
                case TypeCheckInstruction cast -> expression.checkReference(cast.type().asSymbol());
                case ConstantInstruction literal -> {
                    if (literal.constantValue() instanceof ClassDesc type) expression.checkReference(type);
                }
                case BranchInstruction branch -> require(code.position(branch.target()) > i,
                        "Only forward branches are supported inside handlers");
                case TableSwitchInstruction _, LookupSwitchInstruction _ ->
                        throw new IllegalArgumentException("Switch inside a handler template is unsupported");
                case InvokeDynamicInstruction dynamic -> require(expression.majorVersion() >= 53
                                && dynamic.bootstrapMethod().owner().equals(ClassDesc.of("java.lang.invoke.StringConcatFactory")),
                        "Unsupported dynamic call in handler template");
                default -> {}
            }
        }
    }

    Change wrap(Body source, int from, int to, Counter counter, Fragment.Loop loop, boolean sharedStore) {
        boolean direct = from == 0 && to + 1 == source.ops.size() && source.handlers.isEmpty()
                && source.ops.get(to) instanceof ReturnInstruction ret
                && ret.typeKind() == TypeKind.from(result).asLoadable();
        return new Change(from, direct || sharedStore ? to + 1 : to, true,
                stack -> new Site(source, from, to, counter, stack, direct, loop, sharedStore));
    }

    private record Segment(Label start, Label end, int position) {}
    private record Cleanup(Label target, int first, int position) {}

    private final class Site implements Change.Action {
        private final Body source;
        private final int from;
        private final int to;
        private final Counter counter;
        private final List<TypeKind> stack;
        private final boolean direct;
        private final boolean sharedStore;
        private final Fragment.Exit exit;
        private final Fragment.Loop loop;
        private final List<Segment> segments = new ArrayList<>();
        private final List<Cleanup> cleanups = new ArrayList<>();
        private Label begin;
        private Label resume;
        private int localShift;
        private int[] saved;

        Site(Body source, int from, int to, Counter counter, List<TypeKind> stack, boolean direct,
             Fragment.Loop loop, boolean sharedStore) {
            this.source = source;
            this.from = from;
            this.to = to;
            this.counter = counter;
            this.stack = stack;
            this.direct = direct;
            this.sharedStore = sharedStore;
            this.loop = loop;
            this.exit = new Fragment.Exit(source, to);
        }

        @Override
        public void accept(CodeBuilder out, Instruction op, int index) {
            if (index == to) {
                if (sharedStore) {
                    complete(out);
                    out.with(op);
                }
                return;
            }
            if (index == from) {
                saved = new int[stack.size()];
                for (int i = stack.size() - 1; i >= 0; i--) {
                    saved[i] = out.allocateLocal(stack.get(i));
                }
                savePrefix(out);
                for (int i = code.firstLocal; i < code.maxLocals; i++) {
                    int slot = out.allocateLocal(TypeKind.INT);
                    if (i == code.firstLocal) localShift = slot - i;
                }
                begin = out.newBoundLabel();
                exit.header(from, begin);
                resume = out.newLabel();
            }
            exit.copy(out, op, index);
            if (index + 1 < to && source.boundaries.contains(index + 1)) {
                var boundary = out.newBoundLabel();
                segments.add(new Segment(segments.isEmpty() ? begin : segments.getLast().end, boundary, index));
            }
            if (index + 1 == to && !sharedStore) complete(out);
        }

        private void complete(CodeBuilder out) {
            if (loop != null) {
                loop.locals().forEach((number, type) -> {
                    var kind = TypeKind.from(type).asLoadable();
                    out.loadLocal(kind, number).storeLocal(kind, slot(number));
                });
            }
            copy(out, marker + 1, null);
            if (!direct) {
                out.labelBinding(resume);
                restore(out);
            }
        }

        @Override
        public void savePrefix(CodeBuilder out) {
            for (int i = saved.length - 1; i >= 0; i--) out.storeLocal(stack.get(i), saved[i]);
        }

        private void restore(CodeBuilder out) {
            if (stack.isEmpty()) return;
            var kind = TypeKind.from(result).asLoadable();
            int value = out.allocateLocal(kind);
            out.storeLocal(kind, value);
            for (int i = 0; i < saved.length; i++) out.loadLocal(stack.get(i), saved[i]);
            out.loadLocal(kind, value);
        }

        private void copy(CodeBuilder out, int first, Label entryPoint) {
            Label[] labels = new Label[code.ops.size() + 1];
            for (int i = first; i < labels.length; i++) labels[i] = out.newLabel();
            if (entryPoint != null) labels[first] = entryPoint;
            for (int i = first; i < code.ops.size(); i++) {
                out.labelBinding(labels[i]);
                var op = code.ops.get(i);
                if (Counter.isIndex(op)) {
                    out.with(counter.substitute(op));
                    continue;
                }
                if (i == marker + 1 && op instanceof TypeCheckInstruction cast
                        && op.opcode() == Opcode.CHECKCAST && cast.type().matches(result)) continue;
                switch (op) {
                    case ReturnInstruction ret -> {
                        if (direct) out.with(ret);
                        else out.goto_(resume);
                    }
                    case LoadInstruction load -> out.loadLocal(load.typeKind(), slot(load.slot()));
                    case StoreInstruction store -> out.storeLocal(store.typeKind(), slot(store.slot()));
                    case IncrementInstruction inc -> out.iinc(slot(inc.slot()), inc.constant());
                    case BranchInstruction jump -> out.branch(jump.opcode(), labels[code.position(jump.target())]);
                    default -> out.with(op);
                }
            }
            out.labelBinding(labels[code.ops.size()]);
            for (var handler : code.handlers) {
                int left = code.position(handler.tryStart());
                int right = code.position(handler.tryEnd());
                int target = code.position(handler.handler());
                if (entryPoint != null && right <= first) continue;
                require(target >= first, "Unsupported nested cleanup across protected ranges");
                boolean wrapsExpression = entryPoint == null && left == start;
                Label lower = wrapsExpression ? begin : labels[Math.max(left, first)];
                if (wrapsExpression && handler.catchType().isEmpty()) {
                    for (var segment : segments) {
                        var cleanup = new Cleanup(out.newLabel(), target, segment.position);
                        cleanups.add(cleanup);
                        out.exceptionCatchAll(segment.start, segment.end, cleanup.target);
                        lower = segment.end;
                    }
                }
                out.exceptionCatch(lower, labels[right], labels[target], handler.catchType());
            }
        }

        private int slot(int original) {
            return original < code.firstLocal ? original : original + localShift;
        }

        @Override
        public void finish(CodeBuilder out) {
            for (var cleanup : cleanups) {
                int original = out.allocateLocal(TypeKind.REFERENCE);
                out.labelBinding(cleanup.target).dup().astore(original);
                var body = out.newLabel();
                copy(out, cleanup.first, body);
                var dispatch = out.newBoundLabel();
                out.exceptionCatchAll(body, dispatch, dispatch);
                var rethrow = out.newLabel();
                out.dup().aload(original).if_acmpeq(rethrow);
                var replacement = out.newBoundLabel();
                out.athrow().labelBinding(rethrow).athrow();
                inherit(out, replacement, rethrow, to - 1);
                inherit(out, rethrow, out.newBoundLabel(), cleanup.position);
            }
        }

        private void inherit(CodeBuilder out, Label lower, Label upper, int position) {
            for (ExceptionCatch handler : source.handlers) {
                if (source.position(handler.tryStart()) <= position && position < source.position(handler.tryEnd())) {
                    out.exceptionCatch(lower, upper, handler.handler(), handler.catchType());
                }
            }
        }
    }
}

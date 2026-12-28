package io.jflux.core;

import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.TypeKind;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.jflux.core.Weaver.require;

final class Incoming {
    private final Body body;
    private final Map<Integer, Integer> owners = new HashMap<>();
    private final Map<Integer, List<TypeKind>> stacks;

    Incoming(Body body, List<Change> edits, Set<Integer> probes) {
        this.body = body;
        for (var edit : edits) {
            if (!edit.guarded()) continue;
            for (int pos = edit.start() + 1; pos < edit.end(); pos++) {
                for (int from : body.predecessors(pos)) {
                    if (from >= edit.start() && from < edit.end()) continue;
                    require(from >= 0, "Cannot enter a guarded edit from an exception handler");
                    require(edits.stream().noneMatch(e -> from >= e.start() && from < e.end()),
                            "Incoming branch belongs to a different edit");
                    probes.add(pos);
                    owners.put(pos, edit.start());
                }
            }
        }
        stacks = StackProbe.stacks(body.method, probes);
        owners.forEach((position, start) -> {
            var frame = stacks.get(position);
            var prefix = stacks.get(start);
            require(frame.size() >= prefix.size() && frame.subList(0, prefix.size()).equals(prefix),
                    "Incompatible operands on incoming branch");
        });
    }

    List<TypeKind> stack(int start) {
        return stacks.getOrDefault(start, List.of());
    }

    final class Routes {
        private final Map<Label, Label> jumps = new LinkedHashMap<>();

        void copy(CodeBuilder out, Instruction op) {
            if (owners.isEmpty()) {
                out.with(op);
                return;
            }
            out.with(Fragment.redirect(op, target -> {
                var owner = owners.get(body.position(target));
                if (owner == null || stack(owner).isEmpty()) return target;
                return jumps.computeIfAbsent(target, ignored -> out.newLabel());
            }));
        }

        void emit(CodeBuilder out, Map<Integer, Change.Action> guards) {
            jumps.forEach((target, landing) -> {
                int position = body.position(target);
                int owner = owners.get(position);
                var frame = stack(position);
                int prefix = stack(owner).size();
                int[] saved = new int[frame.size()];
                out.labelBinding(landing);
                for (int i = frame.size() - 1; i >= prefix; i--) {
                    saved[i] = out.allocateLocal(frame.get(i));
                    out.storeLocal(frame.get(i), saved[i]);
                }
                guards.get(owner).savePrefix(out);
                for (int i = prefix; i < frame.size(); i++) out.loadLocal(frame.get(i), saved[i]);
                out.goto_(target);
            });
        }
    }
}

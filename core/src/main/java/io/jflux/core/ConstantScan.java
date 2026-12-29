package io.jflux.core;

import java.lang.classfile.Attributes;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.constant.ConstantDesc;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.jflux.core.Constants.Candidate;
import static io.jflux.core.Constants.Edit;

final class ConstantScan {
    private ConstantScan() {}

    private record Hit(String field, String site, int line, int instruction, boolean blocked) {}
    private record Caller(String evidence, Set<String> references, List<Hit> hits) {}

    static List<Candidate> find(Map<String, byte[]> input, String owner, List<Edit> edits) {
        var byValue = new HashMap<ConstantDesc, List<Edit>>();
        for (var edit : edits) byValue.computeIfAbsent(edit.before(), ignored -> new ArrayList<>()).add(edit);
        var callers = new ArrayList<Caller>();
        var aliases = new HashMap<String, Set<String>>();
        String internal = owner.replace('.', '/');
        String descriptor = "L" + internal + ";";
        for (var name : input.keySet()) {
            var model = Constants.read(input, name);
            var hits = matches(model, name, byValue);
            if (name.equals(owner)) hits.removeIf(hit -> hit.instruction < 0
                    && edits.stream().anyMatch(edit -> hit.site.equals(name + "#" + edit.name() + ":" + edit.descriptor())));
            if (hits.isEmpty()) continue;
            var references = new HashSet<String>();
            boolean member = false;
            for (var item : model.constantPool()) {
                if (item instanceof ClassEntry type) references.add(type.asInternalName().replace('/', '.'));
                if (item instanceof MemberRefEntry ref && ref.owner().asInternalName().equals(internal)) member = true;
            }
            if (references.contains(owner) && !name.equals(owner)) {
                for (var hit : hits) {
                    if (hit.instruction < 0) aliases.computeIfAbsent(hit.field, ignored -> new HashSet<>()).add(name);
                }
            }
            String hint;
            if (name.equals(owner)) hint = "owner";
            else if (member) hint = "owner-member";
            else if (model.methods().stream().anyMatch(m -> m.methodType().stringValue().contains(descriptor))
                    || model.fields().stream().anyMatch(f -> f.fieldType().stringValue().contains(descriptor))) {
                hint = "signature";
            } else if (references.contains(owner)) hint = "owner-reference";
            else hint = "value-only";
            callers.add(new Caller(hint, references, hits));
        }
        var result = new ArrayList<Candidate>();
        for (var caller : callers) {
            for (var hit : caller.hits) {
                String evidence = caller.evidence;
                if (hit.blocked) evidence = "string-switch";
                else if (evidence.equals("value-only")
                        && aliases.getOrDefault(hit.field, Set.of()).stream().anyMatch(caller.references::contains)) {
                    evidence = "alias-reference";
                }
                result.add(new Candidate(hit.field, hit.site, evidence, hit.line, hit.instruction));
            }
        }
        var order = List.of("owner-reference", "owner", "alias-reference", "owner-member",
                "signature", "value-only", "string-switch");
        result.sort(Comparator.comparing(Candidate::field)
                .thenComparingInt(c -> order.indexOf(c.evidence())).thenComparing(Candidate::site));
        return List.copyOf(result);
    }

    private static List<Hit> matches(ClassModel model, String name, Map<ConstantDesc, List<Edit>> byValue) {
        var result = new ArrayList<Hit>();
        for (var field : model.fields()) {
            if (!field.flags().has(AccessFlag.STATIC) || !field.flags().has(AccessFlag.FINAL)) continue;
            var attr = field.findAttribute(Attributes.constantValue());
            if (attr.isEmpty()) continue;
            for (var edit : byValue.getOrDefault(attr.get().constant().constantValue(), List.of())) {
                if (field.fieldType().equalsString(edit.descriptor())) {
                    result.add(new Hit(edit.name(), name + "#" + field.fieldName() + ":" + edit.descriptor(),
                            -1, -1, false));
                }
            }
        }
        for (var method : model.methods()) {
            if (method.code().isEmpty()) continue;
            var uses = ConstantSite.find(method, byValue.keySet());
            for (var use : uses.hits()) {
                String site = name + "#" + BinaryLinker.key(method) + "@" + use.suffix();
                for (var edit : byValue.get(use.value())) {
                    result.add(new Hit(edit.name(), site, use.line(), use.position(), uses.stringSwitch()));
                }
            }
        }
        return result;
    }
}

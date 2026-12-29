package io.jflux.core;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.FieldModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.attribute.ConstantValueAttribute;
import java.lang.constant.ConstantDesc;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.jflux.core.Weaver.require;

final class BinaryLinker {
    private final ClassModel model;
    private final Map<String, Constants.Edit> fields = new HashMap<>();
    private final Map<String, Map<Integer, Map<ConstantDesc, ConstantDesc>>> methods = new HashMap<>();

    private BinaryLinker(ClassModel model) {
        this.model = model;
    }

    static Map<String, byte[]> apply(Map<String, byte[]> input, String owner, ClassModel model, List<Constants.Edit> edits) {
        var changes = new LinkedHashMap<String, BinaryLinker>();
        var target = new BinaryLinker(model);
        changes.put(owner, target);
        for (var edit : edits) {
            require(!edit.uses().isEmpty(), "Supply original sources or @Inlined sites for " + edit.name());
            target.changeField(edit.name(), edit);
            for (var use : edit.uses()) {
                int hash = use.indexOf('#');
                require(hash >= 0 && hash < use.length() - 1, "Expected class#member in " + use);
                String name = hash == 0 ? owner : use.substring(0, hash);
                var caller = changes.computeIfAbsent(name, key -> new BinaryLinker(Constants.read(input, key)));
                caller.select(use.substring(hash + 1), edit);
            }
        }
        var output = new LinkedHashMap<>(input);
        changes.forEach((name, caller) -> output.put(name, caller.write()));
        return Map.copyOf(output);
    }

    private void changeField(String name, Constants.Edit edit) {
        require(fields.putIfAbsent(name, edit) == null, "Overlapping constant edits for " + name);
    }

    private void select(String site, Constants.Edit edit) {
        int suffix = site.lastIndexOf('@');
        String occurrence = suffix < 0 ? null : site.substring(suffix + 1);
        String member = suffix < 0 ? site : site.substring(0, suffix);
        var candidates = model.methods().stream()
                .filter(method -> method.methodName().equalsString(member) || key(method).equals(member)).toList();
        for (var field : model.fields()) {
            if (!field.fieldName().equalsString(member)
                    && !member.equals(field.fieldName().stringValue() + ":" + field.fieldType().stringValue())) continue;
            require(candidates.isEmpty() && suffix < 0 && field.fieldType().equalsString(edit.descriptor())
                    && Constants.value(field).equals(edit.before()), "Ambiguous or incompatible field " + site);
            changeField(field.fieldName().stringValue(), edit);
            return;
        }
        require(candidates.size() == 1, "Expected one method for " + site + ", found " + candidates.size());
        var method = candidates.getFirst();
        require(method.code().isPresent(), "Missing code for " + site);
        var uses = ConstantSite.find(method, Set.of(edit.before()));
        require(!uses.stringSwitch(), "Rebuild string switches from source: " + site);
        var matches = uses.hits().stream().filter(hit -> occurrence == null
                ? Character.isDigit(hit.suffix().charAt(0)) : hit.suffix().equals(occurrence)).toList();
        require(matches.size() == 1, "Expected a unique old value in " + site + ", found " + matches.size());
        var match = matches.getFirst();
        match.checkRange(method, edit.after());
        var sites = methods.computeIfAbsent(key(method), ignored -> new HashMap<>());
        var edits = sites.computeIfAbsent(match.position(), ignored -> new HashMap<>());
        require(edits.putIfAbsent(edit.before(), edit.after()) == null, "Overlapping constant edits in " + site);
    }

    static String key(MethodModel method) {
        return method.methodName().stringValue() + method.methodType().stringValue();
    }

    private byte[] write() {
        var file = ClassFile.of();
        var output = file.transformClass(model, (builder, element) -> {
            if (element instanceof FieldModel field) {
                var edit = fields.get(field.fieldName().stringValue());
                if (edit != null && field.fieldType().equalsString(edit.descriptor())) {
                    builder.transformField(field, (out, part) -> out.with(part instanceof ConstantValueAttribute
                            ? ConstantValueAttribute.of(edit.after()) : part));
                    return;
                }
            } else if (element instanceof MethodModel method) {
                var sites = methods.get(key(method));
                if (sites != null) {
                    builder.transformMethod(method, MethodTransform.transformingCode(replace(sites)));
                    return;
                }
            }
            builder.with(element);
        });
        var errors = file.verify(output);
        if (!errors.isEmpty()) throw errors.getFirst();
        return output;
    }

    private static CodeTransform replace(Map<Integer, Map<ConstantDesc, ConstantDesc>> sites) {
        return CodeTransform.ofStateful(() -> new CodeTransform() {
            private int index;

            @Override
            public void accept(CodeBuilder out, CodeElement element) {
                var replacement = element instanceof Instruction ? sites.get(index++) : null;
                if (replacement == null) out.with(element);
                else ConstantSite.replace(out, (Instruction) element, replacement);
            }
        });
    }
}

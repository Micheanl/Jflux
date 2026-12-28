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
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.constant.ConstantDesc;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.jflux.core.Weaver.require;

final class BinaryLinker {
    private final ClassModel model;
    private final Map<String, Constants.Edit> fields = new HashMap<>();
    private final Map<String, Map<Integer, ConstantDesc>> methods = new HashMap<>();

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
        int occurrence = suffix < 0 ? 0 : Integer.parseInt(site.substring(suffix + 1));
        require(suffix < 0 || occurrence > 0, "Occurrences start at 1 in " + site);
        String member = suffix < 0 ? site : site.substring(0, suffix);
        var candidates = model.methods().stream()
                .filter(method -> method.methodName().equalsString(member) || key(method).equals(member)).toList();
        for (var field : model.fields()) {
            if (!field.fieldName().equalsString(member)) continue;
            require(candidates.isEmpty() && suffix < 0 && field.fieldType().equalsString(edit.descriptor())
                    && Constants.value(field).equals(edit.before()), "Ambiguous or incompatible field " + site);
            changeField(member, edit);
            return;
        }
        require(candidates.size() == 1, "Expected one method for " + site + ", found " + candidates.size());
        var method = candidates.getFirst();
        var code = method.code().orElseThrow(() -> new IllegalArgumentException("Missing code for " + site));
        int position = -1;
        int selected = -1;
        int count = 0;
        for (var element : code) {
            if (!(element instanceof Instruction op)) continue;
            position++;
            if (op instanceof ConstantInstruction load && edit.before().equals(load.constantValue())) {
                count++;
                if (occurrence == 0 || count == occurrence) selected = position;
            }
        }
        require(selected >= 0 && (occurrence != 0 || count == 1),
                "Expected a unique old value in " + site + ", found " + count);
        var sites = methods.computeIfAbsent(key(method), ignored -> new HashMap<>());
        require(sites.putIfAbsent(selected, edit.after()) == null, "Overlapping constant edits in " + site);
    }

    private static String key(MethodModel method) {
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

    private static CodeTransform replace(Map<Integer, ConstantDesc> sites) {
        return CodeTransform.ofStateful(() -> new CodeTransform() {
            private int index;

            @Override
            public void accept(CodeBuilder out, CodeElement element) {
                var replacement = element instanceof Instruction ? sites.get(index++) : null;
                if (replacement == null) out.with(element);
                else out.loadConstant(replacement);
            }
        });
    }
}

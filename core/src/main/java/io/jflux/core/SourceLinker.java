package io.jflux.core;

import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.Trees;

import javax.lang.model.element.Element;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.util.ElementFilter;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static io.jflux.core.Weaver.require;

final class SourceLinker {
    private SourceLinker() {}

    static Map<String, byte[]> rebuild(Map<String, byte[]> original, Path sources,
                                        String owner, Map<String, Object> replacements) throws IOException {
        var text = new LinkedHashMap<URI, String>();
        try (var files = Files.walk(sources)) {
            for (var file : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS), "Expected source file " + file);
                text.put(file.toUri(), Files.readString(file));
            }
        }
        require(!text.isEmpty() && original.containsKey(owner), "Missing sources or constant owner " + owner);
        var options = options(original, owner);
        var baseline = compile(text, options, owner, replacements);
        require(original.keySet().equals(baseline.keySet()), "Source set must reproduce the original classes");
        for (var entry : original.entrySet()) {
            require(Arrays.equals(entry.getValue(), baseline.get(entry.getKey())),
                    "Source does not reproduce " + entry.getKey());
        }
        var patched = compile(text, options, owner, Map.of());
        require(original.keySet().equals(patched.keySet()), "Edit changes the set of emitted classes");
        return patched;
    }

    private static List<String> options(Map<String, byte[]> original, String owner) {
        var format = ClassFile.of();
        var model = format.parse(original.get(owner));
        int version = model.majorVersion() - 44;
        var options = new ArrayList<>(List.of("--release", Integer.toString(version),
                "-proc:none", "-implicit:none", "-Xlint:-options"));
        boolean debug = model.findAttribute(Attributes.sourceFile()).isPresent();
        boolean variables = false;
        boolean names = false;
        for (var bytes : original.values()) {
            var type = format.parse(bytes);
            boolean record = type.findAttribute(Attributes.record()).isPresent();
            for (var method : type.methods()) {
                if (debug && !variables) {
                    variables = method.code().flatMap(c -> c.findAttribute(Attributes.localVariableTable())).isPresent();
                }
                if (names || record && method.methodName().equalsString("<init>")) continue;
                names = method.findAttribute(Attributes.methodParameters()).stream()
                        .flatMap(a -> a.parameters().stream()).anyMatch(p -> p.name().isPresent());
            }
            if (names && (!debug || variables)) break;
        }
        if (!debug) options.add("-g:none");
        else if (variables) options.add("-g");
        if (names) options.add("-parameters");
        return options;
    }

    private static Map<String, byte[]> compile(Map<URI, String> text, List<String> options, String owner,
                                               Map<String, Object> replacements) throws IOException {
        var compiler = ToolProvider.getSystemJavaCompiler();
        require(compiler != null, "Rebuilding constants requires a JDK");
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var output = new HashMap<String, ByteArrayOutputStream>();
        try (var files = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            files.setLocationFromPaths(StandardLocation.CLASS_PATH, List.of());
            files.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            var manager = new ForwardingJavaFileManager<>(files) {
                @Override
                public JavaFileObject getJavaFileForOutput(JavaFileManager.Location location, String name,
                                                           JavaFileObject.Kind kind, FileObject sibling) {
                    var bytes = new ByteArrayOutputStream();
                    output.put(name, bytes);
                    return new SimpleJavaFileObject(URI.create("mem:///" + name + kind.extension), kind) {
                        @Override public OutputStream openOutputStream() { return bytes; }
                    };
                }
            };
            var units = text.entrySet().stream().map(e -> SimpleJavaFileObject.forSource(e.getKey(), e.getValue())).toList();
            var task = (JavacTask) compiler.getTask(null, manager, diagnostics, options, null, units);
            var declarations = task.analyze();
            check(diagnostics);
            if (!replacements.isEmpty()) edit(task, text, owner(task, declarations, owner), replacements);
            task.generate();
            check(diagnostics);
        }
        var result = new HashMap<String, byte[]>();
        output.forEach((name, bytes) -> result.put(name, bytes.toByteArray()));
        return result;
    }

    private static void check(DiagnosticCollector<JavaFileObject> diagnostics) {
        for (var diagnostic : diagnostics.getDiagnostics()) {
            if (diagnostic.getKind() == Diagnostic.Kind.ERROR) {
                throw new IllegalArgumentException("Cannot rebuild sources: " + diagnostic);
            }
        }
    }

    private record Span(int start, int end, String value) {}

    private static TypeElement owner(JavacTask task, Iterable<? extends Element> declarations, String owner) {
        var pending = new ArrayDeque<>(ElementFilter.typesIn(declarations));
        while (!pending.isEmpty()) {
            var type = pending.remove();
            var binary = task.getElements().getBinaryName(type).toString();
            if (owner.equals(binary)) return type;
            if (owner.startsWith(binary + "$")) pending.addAll(ElementFilter.typesIn(type.getEnclosedElements()));
        }
        throw new IllegalArgumentException("Missing source for " + owner);
    }

    private static void edit(JavacTask task, Map<URI, String> sources, TypeElement type, Map<String, Object> replacements) {
        var elements = task.getElements();
        var trees = Trees.instance(task);
        var unit = trees.getPath(type).getCompilationUnit();
        var path = unit.getSourceFile().toUri();
        var positions = trees.getSourcePositions();
        var edits = new ArrayList<Span>();
        for (var field : ElementFilter.fieldsIn(type.getEnclosedElements())) {
            var value = replacements.get(field.getSimpleName().toString());
            if (value == null) continue;
            require(field.getModifiers().contains(Modifier.STATIC) && field.getConstantValue() != null
                    && field.getConstantValue().getClass() == value.getClass(), "Expected matching static constant " + field);
            var init = ((VariableTree) trees.getTree(field)).getInitializer();
            int start = Math.toIntExact(positions.getStartPosition(unit, init));
            int end = Math.toIntExact(positions.getEndPosition(unit, init));
            require(start >= 0 && end > start, "Missing initializer for " + field);
            edits.add(new Span(start, end, elements.getConstantExpression(value)));
        }
        require(edits.size() == replacements.size(), "Missing constant in " + type);
        var changed = new StringBuilder(sources.get(path));
        edits.sort(Comparator.comparingInt(Span::start).reversed());
        for (var edit : edits) {
            var breaks = changed.substring(edit.start, edit.end).replaceAll("[^\r\n]", "");
            changed.replace(edit.start, edit.end, edit.value + breaks);
        }
        sources.put(path, changed.toString());
    }
}

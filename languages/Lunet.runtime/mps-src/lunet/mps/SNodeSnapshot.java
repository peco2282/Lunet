package lunet.mps;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lunet.runtime.Node;
import lunet.runtime.RuntimeError;
import org.jetbrains.mps.openapi.language.SProperty;
import org.jetbrains.mps.openapi.model.SNode;
import org.jetbrains.mps.openapi.model.SReference;

/**
 * Copies editor nodes into an identity-preserving {@link Node} tree. Call inside a read action; the result
 * does not touch the model again.
 */
public final class SNodeSnapshot {
    private static final String LANGUAGE = "Lunet";
    private static final int MAX_DEPTH = 128;
    private static final int MAX_NODES = 100_000;

    private final Map<SNode, Copy> copies = new HashMap<>();
    private final Deque<SNode> roots = new ArrayDeque<>();

    private SNodeSnapshot() {}

    /** The snapshot of the File, together with every File its references reach. */
    public static Node of(SNode file) {
        SNodeSnapshot snapshot = new SNodeSnapshot();
        Copy result = snapshot.copy(file, 0);
        while (!snapshot.roots.isEmpty()) {
            SNode root = snapshot.roots.removeFirst();
            if (!snapshot.copies.containsKey(root)) snapshot.copy(root, 0);
        }
        snapshot.copies.values().forEach(node -> {
            if (node.targetSource != null) node.target = snapshot.copies.get(node.targetSource);
        });
        return result;
    }

    private Copy copy(SNode source, int depth) {
        if (depth > MAX_DEPTH) throw new RuntimeError("AST nesting limit exceeded");
        if (copies.size() >= MAX_NODES) throw new RuntimeError("AST size limit exceeded");
        String language = source.getConcept().getLanguage().getQualifiedName();
        if (!LANGUAGE.equals(language)) throw new RuntimeError("Unsupported language: " + language);
        Copy node = new Copy(source.getConcept().getName());
        copies.put(source, node);
        for (SProperty property : source.getProperties()) {
            String value = source.getProperty(property);
            if (value != null) node.properties.put(property.getName(), value);
        }
        // the same defaults as the saved-model loader
        if ("BoolLiteral".equals(node.kind)) node.properties.putIfAbsent("value", "false");
        if ("StringLiteral".equals(node.kind)) node.properties.putIfAbsent("value", "");
        for (SReference reference : source.getReferences()) {
            String role = reference.getLink().getName();
            if (!"target".equals(role)) throw new RuntimeError("Unsupported reference role: " + role);
            SNode target = reference.getTargetNode();
            if (target == null) throw new RuntimeError("Unresolved reference in " + node.kind);
            node.targetSource = target;
            roots.add(target.getContainingRoot());
        }
        for (SNode child : source.getChildren()) {
            node.children.computeIfAbsent(child.getContainmentLink().getName(), key -> new ArrayList<>())
                    .add(copy(child, depth + 1));
        }
        return node;
    }

    private static final class Copy implements Node {
        private final String kind;
        private final Map<String, String> properties = new HashMap<>();
        private final Map<String, List<Node>> children = new LinkedHashMap<>();
        private SNode targetSource;
        private Node target;

        private Copy(String kind) { this.kind = kind; }
        public String kind() { return kind; }
        public String property(String name) { return properties.get(name); }
        public List<Node> children(String role) { return List.copyOf(children.getOrDefault(role, List.of())); }
        public Node target() { return target; }
    }
}

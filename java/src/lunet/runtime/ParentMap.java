package lunet.runtime;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** The parent of every node, which also knows where each variable is assigned without looking at everything again. */
final class ParentMap extends IdentityHashMap<Node, Node> {
    private static final long serialVersionUID = 1L;
    private transient Map<Node, List<Node>> assignments;

    @Override
    public Node put(Node node, Node parent) {
        if (assignments != null && isAssignment(node)) assignments = null;
        return super.put(node, parent);
    }

    @Override
    public void clear() {
        assignments = null;
        super.clear();
    }

    List<Node> assignments(Node declaration) {
        if (assignments == null) {
            Map<Node, List<Node>> found = new IdentityHashMap<>();
            for (Node node : keySet()) {
                if (!isAssignment(node)) continue;
                Node written = node.child("target");
                if (written != null && written.target() != null) {
                    found.computeIfAbsent(written.target(), key -> new ArrayList<>()).add(node);
                }
            }
            assignments = found;
        }
        return assignments.getOrDefault(declaration, List.of());
    }

    static boolean isAssignment(Node node) {
        return "AssignmentStatement".equals(node.kind()) || "NullCoalescingAssignment".equals(node.kind());
    }
}

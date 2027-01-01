package lunet.runtime;

import java.util.List;

/** MPSのread action内で作るスナップショットにも利用できる、identityを保つAST境界。 */
public interface Node {
    String kind();
    String property(String name);
    List<Node> children(String role);
    Node target();

    /** Where a text source wrote this node, counted from 1; 0 when it was not written as text. */
    default int line() { return 0; }

    default int column() { return 0; }

    default Node child(String role) {
        List<Node> nodes = children(role);
        if (nodes.size() > 1) throw new RuntimeError("Multiple children in " + role);
        return nodes.isEmpty() ? null : nodes.get(0);
    }
}
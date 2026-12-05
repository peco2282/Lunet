package lunet.runtime;

import java.util.List;

/** MPSのread action内で作るスナップショットにも利用できる、identityを保つAST境界。 */
public interface Node {
    String kind();
    String property(String name);
    List<Node> children(String role);
    Node target();

    default Node child(String role) {
        List<Node> nodes = children(role);
        if (nodes.size() > 1) throw new RuntimeError("Multiple children in " + role);
        return nodes.isEmpty() ? null : nodes.get(0);
    }
}
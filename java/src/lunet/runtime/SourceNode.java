package lunet.runtime;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** .ln ソースから作る AST。名前解決の途中で種類と子を書き換えられます。 */
final class SourceNode implements Node {
    String kind;
    /** Where the node was written, for errors found after parsing. */
    int line;
    int column;
    Node target;
    /** The type the checker found for an expression or a lambda parameter; null when it could not tell. */
    Node type;
    final Map<String, String> properties = new HashMap<>();
    final Map<String, List<Node>> children = new LinkedHashMap<>();

    SourceNode(String kind) {
        this.kind = kind;
    }

    @Override
    public int line() {
        return line;
    }

    @Override
    public int column() {
        return column;
    }

    SourceNode at(SourceParser.Token token) {
        line = token.line();
        column = token.column();
        return this;
    }

    SourceNode with(String name, String value) {
        properties.put(name, value);
        return this;
    }

    SourceNode add(String role, Node child) {
        children.computeIfAbsent(role, key -> new ArrayList<>()).add(child);
        return this;
    }

    SourceNode set(String role, Node child) {
        children.remove(role);
        return add(role, child);
    }

    SourceNode to(Node value) {
        target = value;
        return this;
    }

    SourceNode node(String role) {
        return (SourceNode) child(role);
    }

    /** A fresh copy of a type, because every node has exactly one parent. */
    static SourceNode copy(Node type) {
        SourceNode result = new SourceNode(type.kind()).to(type.target());
        for (String role : List.of("elementType", "baseType", "typeArguments", "parameterTypes", "returnType", "left", "right")) {
            for (Node child : type.children(role)) result.add(role, copy(child));
        }
        return result;
    }

    public String kind() { return kind; }
    public String property(String name) { return properties.get(name); }
    public List<Node> children(String role) { return List.copyOf(children.getOrDefault(role, List.of())); }
    public Node target() { return target; }
}

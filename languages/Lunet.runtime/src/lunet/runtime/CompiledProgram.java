package lunet.runtime;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 型検査まで済んだプログラムを保存する独自形式（.lnc）。実行時は構文解析と型検査をしません。
 * 中身は構文木で、命令列（バイトコード）ではありません。
 *
 * <p>形式: magic "LNC"、版、文字列表、ノード表。数はすべて 4 バイトの big endian です。
 * ノードは番号で参照し、先頭がプログラムの入口の File です。
 */
public final class CompiledProgram {
    private static final int MAGIC = 'L' << 24 | 'N' << 16 | 'C' << 8;
    private static final int VERSION = 1;
    private static final long MAX_SIZE = 64L * 1024 * 1024;

    private CompiledProgram() {}

    /** Writes the program that {@link SourceParser#load} returned. */
    public static void write(Node root, Path path) {
        // every node reachable through children and references, numbered in the order found
        List<SourceNode> nodes = new ArrayList<>();
        Map<Node, Integer> numbers = new IdentityHashMap<>();
        number(root, nodes, numbers);
        for (int i = 0; i < nodes.size(); i++) {
            SourceNode node = nodes.get(i);
            if (node.target != null) number(node.target, nodes, numbers);
            for (List<Node> children : node.children.values()) {
                for (Node child : children) number(child, nodes, numbers);
            }
        }

        Map<String, Integer> strings = new LinkedHashMap<>();
        ByteArrayOutputStream table = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(table)) {
            out.writeInt(nodes.size());
            for (SourceNode node : nodes) {
                out.writeInt(string(strings, node.kind));
                out.writeInt(node.line);
                out.writeInt(node.column);
                out.writeInt(node.target == null ? -1 : numbers.get(node.target));
                out.writeInt(node.properties.size());
                for (Map.Entry<String, String> property : node.properties.entrySet()) {
                    out.writeInt(string(strings, property.getKey()));
                    out.writeInt(string(strings, property.getValue()));
                }
                out.writeInt(node.children.size());
                for (Map.Entry<String, List<Node>> role : node.children.entrySet()) {
                    out.writeInt(string(strings, role.getKey()));
                    out.writeInt(role.getValue().size());
                    for (Node child : role.getValue()) out.writeInt(numbers.get(child));
                }
            }
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }

        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(path)))) {
            out.writeInt(MAGIC | VERSION);
            out.writeInt(strings.size());
            for (String string : strings.keySet()) {
                byte[] bytes = string.getBytes(StandardCharsets.UTF_8);
                out.writeInt(bytes.length);
                out.write(bytes);
            }
            table.writeTo(out);
        } catch (IOException error) {
            throw new RuntimeError("Cannot write " + path.getFileName() + ": " + error.getMessage());
        }
    }

    /** Reads a program back. The types are not checked again, so read only files you built yourself. */
    public static Node read(Path path) {
        try {
            long size = Files.size(path);
            if (size > MAX_SIZE) throw new RuntimeError("Compiled program is too large");
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
                int header = in.readInt();
                if ((header & 0xFFFFFF00) != MAGIC) throw damaged(path);
                if ((header & 0xFF) != VERSION) {
                    throw new RuntimeError(path.getFileName() + " was built by another version of lunet; build it again");
                }
                String[] strings = new String[count(in, size)];
                for (int i = 0; i < strings.length; i++) {
                    byte[] bytes = new byte[count(in, size)];
                    in.readFully(bytes);
                    strings[i] = new String(bytes, StandardCharsets.UTF_8);
                }
                SourceNode[] nodes = new SourceNode[count(in, size)];
                if (nodes.length == 0) throw damaged(path);
                for (int i = 0; i < nodes.length; i++) nodes[i] = new SourceNode("");
                for (SourceNode node : nodes) {
                    node.kind = strings[in.readInt()];
                    node.line = in.readInt();
                    node.column = in.readInt();
                    int target = in.readInt();
                    if (target != -1) node.target = nodes[target];
                    for (int i = count(in, size); i > 0; i--) {
                        node.with(strings[in.readInt()], strings[in.readInt()]);
                    }
                    for (int i = count(in, size); i > 0; i--) {
                        String role = strings[in.readInt()];
                        for (int j = count(in, size); j > 0; j--) node.add(role, nodes[in.readInt()]);
                    }
                }
                if (in.read() != -1) throw damaged(path);
                return nodes[0];
            }
        } catch (EOFException | IndexOutOfBoundsException error) {
            throw damaged(path);
        } catch (IOException error) {
            throw new RuntimeError("Cannot read compiled program: " + error.getMessage());
        }
    }

    private static void number(Node node, List<SourceNode> nodes, Map<Node, Integer> numbers) {
        if (numbers.containsKey(node)) return;
        if (!(node instanceof SourceNode source)) throw new RuntimeError("Only .ln programs can be built");
        numbers.put(node, nodes.size());
        nodes.add(source);
    }

    private static int string(Map<String, Integer> strings, String value) {
        return strings.computeIfAbsent(value, key -> strings.size());
    }

    /** A length can never exceed the file it came from, so a damaged one cannot exhaust memory. */
    private static int count(DataInputStream in, long size) throws IOException {
        int value = in.readInt();
        if (value < 0 || value > size) throw new EOFException();
        return value;
    }

    private static RuntimeError damaged(Path path) {
        return new RuntimeError("Not a compiled Lunet program: " + path.getFileName());
    }
}

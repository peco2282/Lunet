package lunet.runtime;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;

/** persistence v9の保存済みLunetモデル専用。名前解決の代わりにnode IDの実リンクを読みます。 */
public final class SavedModel {
    private SavedModel() {}

    public static Node load(Path path, String rootName) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            Element model = factory.newDocumentBuilder().parse(path.toFile()).getDocumentElement();
            if (!"model".equals(model.getTagName()) || !"9".equals(single(model, "persistence").getAttribute("version"))) {
                throw new RuntimeError("Expected persistence v9 model");
            }
            Map<String, String> concepts = new HashMap<>();
            Map<String, String> roles = new HashMap<>();
            Element registry = single(model, "registry");
            for (Element language : elements(registry, "language")) {
                for (Element concept : elements(language, "concept")) {
                    String name = concept.getAttribute("name");
                    concepts.put(concept.getAttribute("index"), name);
                    for (Element feature : elements(concept, null)) {
                        roles.put(feature.getAttribute("index"), feature.getAttribute("name"));
                    }
                }
            }
            Map<String, SavedNode> ids = new HashMap<>();
            List<SavedNode> roots = new ArrayList<>();
            for (Element root : elements(model, "node")) roots.add(read(root, concepts, roles, ids, 0));
            for (SavedNode node : ids.values()) {
                if (node.targetId != null) node.target = ids.get(node.targetId);
            }
            List<SavedNode> matches = roots.stream().filter(n -> "File".equals(n.kind)
                    && rootName.equals(n.property("name"))).toList();
            if (matches.size() != 1) throw new RuntimeError("Expected one File named " + rootName);
            return matches.get(0);
        } catch (ParserConfigurationException | SAXException | IOException error) {
            throw new RuntimeError("Cannot read saved model: " + error.getMessage());
        }
    }

    private static SavedNode read(Element element, Map<String, String> concepts, Map<String, String> roles,
            Map<String, SavedNode> ids, int depth) {
        if (depth > 128) throw new RuntimeError("AST nesting limit exceeded");
        String concept = concepts.get(element.getAttribute("concept"));
        if (concept == null || !concept.startsWith("Lunet.structure.")) {
            throw new RuntimeError("Unsupported saved concept: " + concept);
        }
        SavedNode node = new SavedNode(concept.substring("Lunet.structure.".length()));
        String id = element.getAttribute("id");
        if (id.isEmpty() || ids.putIfAbsent(id, node) != null) throw new RuntimeError("Missing or duplicate node ID");
        for (Element child : elements(element, null)) {
            String role = roles.get(child.getAttribute("role"));
            if (role == null) throw new RuntimeError("Unknown registry role");
            switch (child.getTagName()) {
                case "property" -> node.properties.put(role, child.getAttribute("value"));
                case "node" -> node.children.computeIfAbsent(role, key -> new ArrayList<>())
                        .add(read(child, concepts, roles, ids, depth + 1));
                case "ref" -> {
                    if (!"target".equals(role)) throw new RuntimeError("Unsupported reference role: " + role);
                    if (child.hasAttribute("to")) throw new RuntimeError("Cross-model references are not supported");
                    node.targetId = child.getAttribute("node");
                }
                default -> throw new RuntimeError("Unsupported node content: " + child.getTagName());
            }
        }
        // Boolの既定値はfalse。未設定の文字列は空文字として扱います。
        if ("BoolLiteral".equals(node.kind)) node.properties.putIfAbsent("value", "false");
        if ("StringLiteral".equals(node.kind)) node.properties.putIfAbsent("value", "");
        return node;
    }

    private static Element single(Element parent, String tag) {
        List<Element> children = elements(parent, tag);
        if (children.size() != 1) throw new RuntimeError("Expected one " + tag);
        return children.get(0);
    }

    private static List<Element> elements(Element parent, String tag) {
        List<Element> result = new ArrayList<>();
        for (org.w3c.dom.Node child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element && (tag == null || tag.equals(element.getTagName()))) result.add(element);
        }
        return result;
    }

    private static final class SavedNode implements Node {
        private final String kind;
        private final Map<String, String> properties = new HashMap<>();
        private final Map<String, List<Node>> children = new LinkedHashMap<>();
        private String targetId;
        private Node target;

        private SavedNode(String kind) { this.kind = kind; }
        public String kind() { return kind; }
        public String property(String name) { return properties.get(name); }
        public List<Node> children(String role) { return List.copyOf(children.getOrDefault(role, List.of())); }
        public Node target() { return target; }
    }
}
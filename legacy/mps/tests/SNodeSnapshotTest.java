import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.*;
import javax.xml.parsers.DocumentBuilderFactory;
import lunet.mps.LunetRunner;
import lunet.runtime.*;
import org.jetbrains.mps.openapi.language.*;
import org.jetbrains.mps.openapi.model.*;
import org.w3c.dom.Element;

/** Feeds the adapter stand-in SNodes built from the Sandbox and compares with the saved-model run. */
public final class SNodeSnapshotTest {
    private static final class Fake {
        String concept, role, reference;
        Fake parent;
        final Map<String, String> properties = new LinkedHashMap<>();
        final List<Fake> children = new ArrayList<>();
        SNode proxy;
    }
    private static final Map<String, String> concepts = new HashMap<>(), names = new HashMap<>();
    private static final Map<String, Fake> ids = new HashMap<>();

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (self, method, args) -> {
            switch (method.getName()) {
                case "hashCode": return System.identityHashCode(self);
                case "equals": return self == args[0];
                default: return handler.invoke(self, method, args);
            }
        }));
    }

    private static List<Element> elements(Element parent) {
        List<Element> result = new ArrayList<>();
        for (var child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element) result.add(element);
        }
        return result;
    }

    private static Fake read(Element element, Fake parent) {
        Fake fake = new Fake();
        fake.concept = concepts.get(element.getAttribute("concept"));
        fake.role = names.get(element.getAttribute("role"));
        fake.parent = parent;
        ids.put(element.getAttribute("id"), fake);
        fake.proxy = proxy(SNode.class, (self, method, args) -> switch (method.getName()) {
            case "getConcept" -> proxy(SConcept.class, (s, m, a) -> m.getName().equals("getLanguage")
                    ? proxy(SLanguage.class, (x, y, z) -> "Lunet")
                    : fake.concept.substring("Lunet.structure.".length()));
            case "getProperties" -> fake.properties.keySet().stream()
                    .map(key -> proxy(SProperty.class, (s, m, a) -> key)).toList();
            case "getProperty" -> fake.properties.get(((SProperty) args[0]).getName());
            case "getChildren" -> fake.children.stream().map(child -> child.proxy).toList();
            case "getContainmentLink" -> proxy(SContainmentLink.class, (s, m, a) -> fake.role);
            case "getReferences" -> fake.reference == null ? List.of() : List.of(proxy(SReference.class, (s, m, a) ->
                    m.getName().equals("getLink") ? proxy(SReferenceLink.class, (x, y, z) -> "target")
                            : ids.get(fake.reference).proxy));
            case "getContainingRoot" -> {
                Fake root = fake;
                while (root.parent != null) root = root.parent;
                yield root.proxy;
            }
            default -> throw new UnsupportedOperationException(method.getName());
        });
        for (Element child : elements(element)) {
            switch (child.getTagName()) {
                case "property" -> fake.properties.put(names.get(child.getAttribute("role")), child.getAttribute("value"));
                case "ref" -> fake.reference = child.getAttribute("node");
                case "node" -> fake.children.add(read(child, fake));
                default -> throw new AssertionError(child.getTagName());
            }
        }
        return fake;
    }

    public static void main(String[] args) throws Exception {
        Element model = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(Path.of(args[0]).toFile()).getDocumentElement();
        for (Element section : elements(model)) {
            if (!section.getTagName().equals("registry")) continue;
            for (Element language : elements(section)) for (Element concept : elements(language)) {
                concepts.put(concept.getAttribute("index"), concept.getAttribute("name"));
                for (Element feature : elements(concept)) names.put(feature.getAttribute("index"), feature.getAttribute("name"));
            }
        }
        List<Fake> roots = new ArrayList<>();
        for (Element section : elements(model)) if (section.getTagName().equals("node")) roots.add(read(section, null));
        Fake main = roots.stream().filter(r -> "main".equals(r.properties.get("name"))).findFirst().orElseThrow();

        var silent = new java.io.ByteArrayOutputStream();
        var printed = new java.io.PrintStream(silent, true, "UTF-8");
        new Interpreter(printed::println).executeFile(SavedModel.load(Path.of(args[0]), "main"))
                .forEach((name, value) -> printed.println(name + " = " + Value.display(value)));
        String expected = silent.toString("UTF-8");
        // a node deep in the File runs the whole File
        String actual = LunetRunner.run(main.children.get(main.children.size() - 1).proxy);
        if (!actual.equals(expected)) throw new AssertionError("Output differs:\n" + actual);
        System.out.println("PASS: snapshot run matches the saved-model run (" + actual.lines().count() + " lines)");
    }
}

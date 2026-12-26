package lunet.mps;

import java.awt.Dimension;
import java.awt.Font;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import javax.swing.JOptionPane;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import lunet.runtime.Interpreter;
import lunet.runtime.Node;
import lunet.runtime.RuntimeError;
import lunet.runtime.Value;
import org.jetbrains.mps.openapi.model.SNode;

/** Runs the File that holds an editor node and shows what it computed. */
public final class LunetRunner {
    private LunetRunner() {}

    /** Entry point for the editor intention; the caller holds read access. */
    public static void show(SNode node) {
        String text = run(node);
        SwingUtilities.invokeLater(() -> {
            JTextArea area = new JTextArea(text);
            area.setEditable(false);
            area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, area.getFont().getSize()));
            JScrollPane pane = new JScrollPane(area);
            pane.setPreferredSize(new Dimension(640, 480));
            JOptionPane.showMessageDialog(null, pane, "Lunet", JOptionPane.PLAIN_MESSAGE);
        });
    }

    /** The program's output followed by its top-level values, or the error that stopped it. */
    public static String run(SNode node) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (PrintStream output = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
            try {
                Node file = SNodeSnapshot.of(node.getContainingRoot());
                new Interpreter(output::println).executeFile(file)
                        .forEach((name, value) -> output.println(name + " = " + Value.display(value)));
            } catch (RuntimeError error) {
                output.println("Lunet: " + error.getMessage());
            } catch (RuntimeException | StackOverflowError failure) {
                output.println("Lunet internal error: " + failure);
            }
        }
        return bytes.toString(StandardCharsets.UTF_8);
    }
}

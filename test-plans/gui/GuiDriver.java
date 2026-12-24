import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.function.Predicate;
import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.table.TableModel;
import javax.swing.text.JTextComponent;
import javax.swing.tree.TreePath;

/**
 * Drives JMeter's own window with a mouse and a keyboard, for run-docker-tests.sh's GUI scenarios (E38 to E41,
 * M-WIR-COMPATIBILITY-01). It is a Java agent inside a JMeter that was started the way a tester starts it
 * ({@code jmeter -t plan.jmx}), and only ever runs in a container with a virtual display:
 *
 * <pre>JVM_ARGS="-javaagent:/driver/gui-driver.jar=/results/steps.txt" jmeter -t /results/plan.jmx</pre>
 *
 * Every click and every key is java.awt.Robot's, so it goes through the window system to whatever has the focus, as a
 * person's does; the component tree is read only to find where to click and what the window shows. It decides nothing:
 * it writes what it saw to seen.jsonl beside the steps, one JSON line a step, and gui-run.js judges that and the files
 * the run left. A step that cannot be done is written as an error and ends the run with exit code 3.
 *
 * The steps, one a line, words separated by a tab:
 *   open-element NAME          click the element of that name in the test plan's tree
 *   type LABEL TEXT            click the field beside LABEL, select all, type TEXT
 *   tick LABEL                 click the check box
 *   panel NAME                 write down every field, check box, button and line of text of the panel shown
 *   press ACTION               click the toolbar button of a JMeter action (start, stop, save)
 *   answer TEXT                click the button of a message box whose text holds TEXT
 *   wait-end SECONDS           wait until the test has ended and its Start button is back
 *   wait-rows NUMBER           wait until the Aggregate Report has counted that many samples (needs its panel opened once)
 *   wait-text TEXT SECONDS     wait until the panel shows a line holding TEXT
 *   button TEXT                click the button of that text
 *   dialog NAME                write down the title, text and buttons of the dialog in front
 *   clipboard NAME             write down the clipboard's text
 *   table NAME                 write down the table shown (JMeter's Aggregate Report)
 *   copy FROM TO               copy a folder or file (the first run's report, before the second writes over it)
 *   screenshot NAME            NAME.png of the display
 *
 * made with love for performance testing
 */
public final class GuiDriver {
    private static final long PATIENCE = Long.getLong("gui.driver.patience", 20_000L);
    private static Path out;
    private static Robot robot;

    public static void premain(String steps) {
        // JMeter's light look, for the screenshots, as Options, Look and Feel, Darklaf - IntelliJ leaves it
        java.util.prefs.Preferences.userRoot().node("/org/apache/jmeter/gui/action")
                .put("laf.command", "com.github.weisj.darklaf.DarkLaf:com.github.weisj.darklaf.theme.IntelliJTheme");
        Thread t = new Thread(() -> run(Paths.get(steps)), "gui-driver");
        t.setDaemon(true);
        t.start();
    }

    private static void run(Path steps) {
        out = steps.getParent();
        int code = 0;
        try {
            Files.deleteIfExists(out.resolve("seen.jsonl"));
            Thread.sleep(1500);   // JMeter's own start touches the desktop classes first
            await("JMeter's window with its Start button", 90_000, () -> toolbar("start") != null);
            robot = new Robot();
            robot.setAutoDelay(4);
            robot.waitForIdle();
            for (String line : Files.readAllLines(steps, StandardCharsets.UTF_8)) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] w = line.split("\t", -1);
                try {
                    step(w);
                } catch (Exception e) {
                    Throwable cause = e instanceof java.util.concurrent.ExecutionException && e.getCause() != null ? e.getCause() : e;
                    say(w[0], "error", String.valueOf(cause.getMessage() == null ? cause.toString() : cause.getMessage()), "step", line, "windows", windows());
                    screenshot("error");
                    code = 3;
                    break;
                }
            }
        } catch (Exception e) {
            say("start", "error", String.valueOf(e));
            code = 3;
        }
        say("end", "code", String.valueOf(code));
        Runtime.getRuntime().halt(code);
    }

    private static void step(String[] w) throws Exception {
        switch (w[0]) {
            case "open-element" -> openElement(w[1]);
            case "type" -> type(w[1], w[2]);
            case "tick" -> {
                AbstractButton box = await("the check box " + w[1], PATIENCE, () -> find(JCheckBox.class, b -> w[1].equals(b.getText())));
                boolean before = edt(box::isSelected);
                click(box);
                await(w[1] + " to change", PATIENCE, () -> box.isSelected() != before ? box : null);
            }
            case "panel" -> panel(w[1]);
            case "press" -> {
                click(await("an enabled " + w[1] + " button", PATIENCE, () -> { AbstractButton b = toolbar(w[1]); return b != null && b.isEnabled() ? b : null; }));
                say("press", "action", w[1]);
            }
            case "answer", "button" -> {
                click(await("an enabled button " + w[1], PATIENCE, () -> find(JButton.class, b -> b.isEnabled() && b.getText() != null && b.getText().contains(w[1]))));
                say(w[0], "text", w[1]);
            }
            case "wait-end" -> {
                Thread.sleep(400);
                await("the test to end", Long.parseLong(w[1]) * 1000, () -> { AbstractButton b = toolbar("start"); return b != null && b.isEnabled() && !toolbar("stop").isEnabled(); });
                robot.waitForIdle();
            }
            case "wait-rows" -> await(w[1] + " samples", 60_000, () -> aggregateCount() >= Integer.parseInt(w[1]));
            case "wait-text" -> await("the text " + w[1], Long.parseLong(w[2]) * 1000, () -> find(JLabel.class, l -> l.getText() != null && l.getText().contains(w[1])));
            case "dialog" -> dialog(w[1]);
            case "clipboard" -> say("clipboard", "name", w[1], "text", (String) edt(() -> Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor)));
            case "table" -> table(w[1]);
            case "browse" -> browse(w[1]);
            // The panel looks at the files every two seconds
            case "wait-on" -> await("the button " + w[1] + " to come on", Long.parseLong(w[2]) * 1000, () -> find(JButton.class, b -> w[1].equals(b.getText()) && b.isEnabled()));
            case "copy" -> copy(out.resolve(w[1]), out.resolve(w[2]));
            case "screenshot" -> screenshot(w[1]);
            default -> throw new IllegalArgumentException("no step " + w[0]);
        }
    }

    // ------------------------------------------------------------------------------------------------- the steps
    private static void openElement(String name) throws Exception {
        JTree tree = await("the test plan's tree", PATIENCE, () -> find(JTree.class, t -> t.getRowCount() > 0));
        // The window is up before the plan of -t is in its tree
        int row = await("the element " + name + " in the tree", PATIENCE, () -> edt(() -> {
            for (int i = 0; i < tree.getRowCount(); i++) tree.expandRow(i);
            for (int i = 0; i < tree.getRowCount(); i++) {
                Object node = tree.getPathForRow(i).getLastPathComponent();
                if (name.equals(node.getClass().getMethod("getName").invoke(node))) return i;
            }
            return null;
        }));
        edt(() -> { tree.scrollRowToVisible(row); return null; });
        Rectangle r = edt(() -> tree.getRowBounds(row));
        Point at = edt(tree::getLocationOnScreen);
        clickAt(at.x + r.x + Math.min(40, r.width / 2), at.y + r.y + r.height / 2);
        await(name + " to be selected", PATIENCE, () -> { TreePath p = tree.getSelectionPath(); return p != null && p.equals(tree.getPathForRow(row)) ? p : null; });
        robot.waitForIdle();
        Thread.sleep(200);
        say("open-element", "name", name);
    }

    /** The text field on the row of a label. The listener's panel sets no labelFor, so the row is found by position. */
    private static JTextField fieldBeside(String label) {
        JLabel l = find(JLabel.class, x -> label.equals(x.getText()));
        if (l == null) return null;
        int middle = l.getLocationOnScreen().y + l.getHeight() / 2, right = l.getLocationOnScreen().x + l.getWidth();
        JTextField best = null;
        for (JTextField f : all(JTextField.class, x -> true)) {
            Point p = f.getLocationOnScreen();
            if (p.x < right || middle < p.y || middle > p.y + f.getHeight()) continue;
            if (best == null || p.x < best.getLocationOnScreen().x) best = f;
        }
        return best;
    }

    private static void type(String label, String text) throws Exception {
        JTextField f = await("the field beside " + label, PATIENCE, () -> fieldBeside(label));
        click(f);
        await(label + " to have the focus", PATIENCE, f::isFocusOwner);
        chord(KeyEvent.VK_CONTROL, KeyEvent.VK_A);
        key(KeyEvent.VK_DELETE, false);
        for (char c : text.toCharArray()) key(c);
        robot.waitForIdle();
        await(label + " to hold what was typed (it holds \"" + f.getText() + "\")", PATIENCE, () -> text.equals(f.getText()));
        say("type", "label", label, "holds", f.getText());
    }

    private static void panel(String name) throws Exception {
        Map<String, String> seen = new LinkedHashMap<>();
        edt(() -> {
            for (String label : new String[]{"Report Title:", "Report Filename:", "Output Directory:", "Annotations File:",
                    "Server Asserts File:", "Results file (JTL):", "Server data (CSV):"}) {
                JTextField f = fieldBeside(label);
                seen.put(label, f == null ? "(no field)" : f.getText());
            }
            for (JCheckBox b : all(JCheckBox.class, x -> x.getText() != null)) seen.put(b.getText(), b.isSelected() ? "ticked" : "not ticked");
            for (JButton b : all(JButton.class, x -> x.getText() != null && x.getText().toLowerCase(Locale.ROOT).contains("rebuil"))) seen.put("button " + b.getText(), b.isEnabled() ? "on" : "off");
            // The line under the Server data field: the label nearest below it
            JTextField data = fieldBeside("Server data (CSV):");
            JLabel under = null;
            if (data != null) {
                int bottom = data.getLocationOnScreen().y + data.getHeight(), left = data.getLocationOnScreen().x;
                for (JLabel l : all(JLabel.class, x -> x.getText() != null && !x.getText().isBlank())) {
                    Point p = l.getLocationOnScreen();
                    if (p.y >= bottom && Math.abs(p.x - left) < 20 && (under == null || p.y < under.getLocationOnScreen().y)) under = l;
                }
            }
            seen.put("line under Server data", under == null ? "" : under.getText());
            return null;
        });
        List<String> pairs = new ArrayList<>(List.of("name", name));
        seen.forEach((k, v) -> { pairs.add(k); pairs.add(v); });
        say("panel", pairs.toArray(new String[0]));
    }

    /** How many of the element's Browse buttons a person sees without scrolling, and the room the element has. */
    private static void browse(String name) throws Exception {
        edt(() -> {
            List<JButton> buttons = all(JButton.class, b -> b.getText() != null && b.getText().startsWith("Browse"));
            long seen = buttons.stream().filter(b -> b.getVisibleRect().width == b.getWidth()).count();
            JViewport port = buttons.isEmpty() ? null : (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, buttons.get(0));
            say("browse", "name", name, "buttons", String.valueOf(buttons.size()), "seen", String.valueOf(seen),
                    "room", port == null ? "" : String.valueOf(port.getWidth()), "needs", port == null ? "" : String.valueOf(port.getView().getPreferredSize().width),
                    "window", String.valueOf(SwingUtilities.getWindowAncestor(buttons.isEmpty() ? null : buttons.get(0)).getWidth()));
            return null;
        });
        screenshot("browse-" + name);
    }

    private static void dialog(String name) throws Exception {
        JDialog d = await("a dialog", 60_000, () -> window(JDialog.class));
        Thread.sleep(300);
        String text = edt(() -> { JTextArea a = find(d, JTextArea.class, x -> true); if (a != null) return a.getText();
            StringBuilder b = new StringBuilder(); for (JLabel l : all(d, JLabel.class, x -> x.getText() != null)) b.append(l.getText()).append('\n'); return b.toString(); });
        StringBuilder buttons = new StringBuilder();
        edt(() -> { for (JButton b : all(d, JButton.class, x -> x.getText() != null && !x.getText().isBlank())) buttons.append(b.getText()).append(b.isEnabled() ? " on" : " off")
                .append(b.getToolTipText() == null ? "" : " [" + b.getToolTipText() + "]").append('\n'); return null; });
        say("dialog", "name", name, "title", edt(d::getTitle), "text", text, "buttons", buttons.toString());
        screenshot("dialog-" + name);
    }

    private static void table(String name) throws Exception {
        JTable t = await("a table", PATIENCE, () -> find(JTable.class, x -> x.getColumnCount() > 5));
        Thread.sleep(1200);   // JMeter's Aggregate Report redraws its rows on a timer
        String text = edt(() -> {
            StringBuilder b = new StringBuilder();
            for (int c = 0; c < t.getColumnCount(); c++) b.append(c == 0 ? "" : "\t").append(t.getColumnName(c));
            for (int r = 0; r < t.getRowCount(); r++) {
                b.append('\n');
                for (int c = 0; c < t.getColumnCount(); c++) b.append(c == 0 ? "" : "\t").append(t.getValueAt(r, c));
            }
            return b.toString();
        });
        say("table", "name", name, "text", text);
        screenshot("table-" + name);
    }

    /** The samples JMeter's own Aggregate Report has counted: its table's TOTAL row, shown or not. */
    private static volatile TableModel aggregate;
    private static int aggregateCount() {
        if (aggregate == null) {
            JTable t = find(JTable.class, x -> x.getColumnCount() > 5);
            if (t != null) aggregate = t.getModel();
        }
        if (aggregate == null || aggregate.getRowCount() == 0) return 0;
        Object n = aggregate.getValueAt(aggregate.getRowCount() - 1, 1);
        return n instanceof Number c ? c.intValue() : 0;
    }

    private static void copy(Path from, Path to) throws Exception {
        try (var walk = Files.walk(from)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                Path target = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(target);
                else { Files.createDirectories(target.getParent() == null ? target : target.getParent()); Files.copy(p, target, StandardCopyOption.REPLACE_EXISTING); }
            }
        }
    }

    // ------------------------------------------------------------------------------------------------- the hands
    /** Clicks what a person sees of it: the panel is wider than the window, and so is a check box that fills its row. */
    private static void click(Component c) throws Exception {
        edt(() -> { if (c instanceof JComponent j) j.scrollRectToVisible(new Rectangle(0, 0, Math.min(j.getWidth(), 60), j.getHeight())); return null; });
        robot.waitForIdle();
        Point p = edt(c::getLocationOnScreen);
        Rectangle seen = edt(() -> c instanceof JComponent j ? j.getVisibleRect() : new Rectangle(c.getSize()));
        if (seen.isEmpty()) throw new IllegalStateException("nothing of it is in the window: " + c);
        clickAt(p.x + seen.x + Math.min(seen.width / 2, 40), p.y + seen.y + seen.height / 2);
    }

    private static void clickAt(int x, int y) throws Exception {
        robot.mouseMove(x, y);
        robot.waitForIdle();
        Thread.sleep(60);
        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
        robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
        robot.waitForIdle();
        Thread.sleep(80);
    }

    private static void chord(int modifier, int code) {
        robot.keyPress(modifier);
        robot.keyPress(code);
        robot.keyRelease(code);
        robot.keyRelease(modifier);
        robot.waitForIdle();
    }

    private static void key(int code, boolean shift) {
        if (shift) robot.keyPress(KeyEvent.VK_SHIFT);
        robot.keyPress(code);
        robot.keyRelease(code);
        if (shift) robot.keyRelease(KeyEvent.VK_SHIFT);
    }

    /** One character on the US keyboard Xvfb has. */
    private static void key(char c) {
        String shifted = "~!@#$%^&*()_+{}|:\"<>?", plain = "`1234567890-=[]\\;',./";
        if (c >= 'a' && c <= 'z') key(KeyEvent.VK_A + (c - 'a'), false);
        else if (c >= 'A' && c <= 'Z') key(KeyEvent.VK_A + (c - 'A'), true);
        else if (c == ' ') key(KeyEvent.VK_SPACE, false);
        else if (shifted.indexOf(c) >= 0) key(codeOf(plain.charAt(shifted.indexOf(c))), true);
        else if (plain.indexOf(c) >= 0) key(codeOf(c), false);
        else throw new IllegalArgumentException("no key for " + c);
    }

    private static int codeOf(char c) {
        return switch (c) {
            case '`' -> KeyEvent.VK_BACK_QUOTE;
            case '\'' -> KeyEvent.VK_QUOTE;
            default -> KeyEvent.getExtendedKeyCodeForChar(c);
        };
    }

    // -------------------------------------------------------------------------------------------------- the eyes
    private static AbstractButton toolbar(String action) {
        JToolBar bar = find(JToolBar.class, b -> true);
        return bar == null ? null : find(bar, AbstractButton.class, b -> action.equals(b.getActionCommand()));
    }

    private static <T extends Window> T window(Class<T> type) {
        for (Window w : Window.getWindows()) if (w.isShowing() && type.isInstance(w)) return type.cast(w);
        return null;
    }

    private static String windows() {
        StringBuilder b = new StringBuilder();
        for (Window w : Window.getWindows()) if (w.isShowing()) b.append(w.getClass().getSimpleName()).append(' ')
                .append(w instanceof Frame f ? f.getTitle() : w instanceof Dialog d ? d.getTitle() : "").append("; ");
        return b.toString();
    }

    private static <T extends Component> T find(Class<T> type, Predicate<T> which) {
        List<T> found = all(type, which);
        return found.isEmpty() ? null : found.get(0);
    }

    /** Showing components of a type, the front dialog's before the main window's. */
    private static <T extends Component> List<T> all(Class<T> type, Predicate<T> which) {
        List<T> found = new ArrayList<>();
        for (Window w : Window.getWindows()) if (w.isShowing() && w instanceof Dialog) collect(w, type, which, found);
        for (Window w : Window.getWindows()) if (w.isShowing() && !(w instanceof Dialog)) collect(w, type, which, found);
        return found;
    }

    private static <T extends Component> T find(Container in, Class<T> type, Predicate<T> which) {
        List<T> found = all(in, type, which);
        return found.isEmpty() ? null : found.get(0);
    }

    private static <T extends Component> List<T> all(Container in, Class<T> type, Predicate<T> which) {
        List<T> found = new ArrayList<>();
        collect(in, type, which, found);
        return found;
    }

    private static <T extends Component> void collect(Component c, Class<T> type, Predicate<T> which, List<T> found) {
        if (!c.isShowing()) return;
        if (type.isInstance(c) && which.test(type.cast(c))) found.add(type.cast(c));
        if (c instanceof Container box) for (Component child : box.getComponents()) collect(child, type, which, found);
    }

    private static <T> T edt(Callable<T> what) throws Exception {
        if (SwingUtilities.isEventDispatchThread()) return what.call();
        FutureTask<T> task = new FutureTask<>(what);
        SwingUtilities.invokeLater(task);
        return task.get(60, java.util.concurrent.TimeUnit.SECONDS);   // a window that hangs is an error, not a hang of the suite
    }

    /** Asks on the event thread until the answer is neither null nor false. */
    private static <T> T await(String what, long millis, Callable<T> question) throws Exception {
        long end = System.nanoTime() + millis * 1_000_000L;
        while (true) {
            T answer = edt(question);
            if (answer != null && !Boolean.FALSE.equals(answer)) return answer;
            if (System.nanoTime() > end) throw new IllegalStateException("waited " + millis / 1000 + " s for " + what);
            Thread.sleep(50);
        }
    }

    // ------------------------------------------------------------------------------------------------- the record
    private static void screenshot(String name) {
        try {
            if (robot != null) ImageIO.write(robot.createScreenCapture(new Rectangle(Toolkit.getDefaultToolkit().getScreenSize())), "png", new File(out.toFile(), name + ".png"));
        } catch (Exception e) {
            say("screenshot", "error", String.valueOf(e));
        }
    }

    private static void say(String step, String... pairs) {
        StringBuilder b = new StringBuilder("{\"step\":").append(quote(step));
        for (int i = 0; i + 1 < pairs.length; i += 2) b.append(',').append(quote(pairs[i])).append(':').append(quote(pairs[i + 1]));
        try {
            Files.writeString(out.resolve("seen.jsonl"), b.append("}\n"), StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static String quote(String s) {
        if (s == null) return "null";
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20) b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }
}

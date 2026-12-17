package com.jmeterwebinsightreport;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code java -jar <jmeter>/lib/ext/jmeter-web-insight-report-X.Y.Z.jar --jtl ... --csv ...}: the
 * collector, with the same text on Windows, macOS and Linux and no bash (decision 13).
 *
 * <p>{@link WirCollect} needs JMeter's own libraries (Jackson, slf4j), which the plugin JAR does not
 * shade, so it cannot be this JAR's {@code Main-Class} by itself - that was the reason for "never
 * java -jar". This class uses the JDK only: it finds JMeter from the JAR's own place in
 * {@code <JMETER_HOME>/lib/ext} (when the JAR is elsewhere, from {@code JMETER_HOME}, else from
 * {@code jmeter} on {@code PATH}, as {@code wir-collect.sh} finds it), refuses a
 * {@code lib/ext} it runs from that holds no plugin JAR or more than one, and runs {@code WirCollect}
 * in-process through a class loader over this JAR and {@code <JMETER_HOME>/lib/*.jar} - the classpath
 * {@code wir-collect.sh} builds, so nothing else in {@code lib/ext} is on it. Every refusal is one
 * {@code wir-collect:} sentence and exit 1, as the script's are.
 */
public final class WirCollectLauncher {

    private WirCollectLauncher() {
    }

    /** The first argument that starts the JMeter-free report command instead of the collector (spec 001). */
    static final String BUILD_REPORT = "build-report";

    /** The first argument that prints the asserts a runner's files declare, as JSON (spec 006, iteration 3). */
    static final String PRINT_ASSERTS = "print-asserts";

    public static void main(String[] args) {
        int code;
        try {
            code = run(args);
        } catch (Refusal r) {
            System.err.println(ConsoleText.line(refusalPrefix(args) + ": " + r.getMessage()));
            code = 1;
        }
        if (code != 0) {
            System.exit(code);
        }
    }

    /** The command the first argument names ({@link #BUILD_REPORT}, {@link #PRINT_ASSERTS}), or null for the collector. */
    static String command(String[] args) {
        if (args.length > 0 && (BUILD_REPORT.equals(args[0]) || PRINT_ASSERTS.equals(args[0]))) {
            return args[0];
        }
        return null;
    }

    /** The class whose {@code main} a command runs: the collector's when the first argument names none. */
    static String mainClassOf(String command) {
        if (BUILD_REPORT.equals(command)) {
            return "com.jmeterwebinsightreport.BuildReport";
        }
        if (PRINT_ASSERTS.equals(command)) {
            return "com.jmeterwebinsightreport.PrintAsserts";
        }
        return "com.jmeterwebinsightreport.WirCollect";
    }

    /** The word a refusal starts with: the command's own, as each command's sentences start. */
    static String refusalPrefix(String[] args) {
        String command = command(args);
        return command != null ? command : "wir-collect";
    }

    /** The launch; returns only on a refusal - every command's main exits the JVM itself. */
    static int run(String[] args) throws Refusal {
        File jar = ownJar();
        String command = command(args);
        String mainClass = mainClassOf(command);
        String[] rest = command != null ? java.util.Arrays.copyOfRange(args, 1, args.length) : args;
        List<URL> urls = new ArrayList<>();
        try {
            File bundle = inLibExt(jar) ? null : bundleLib(jar);
            if (bundle != null) {
                // The standalone bundle (spec 001, research R6): this JAR and the lib/ beside it, before JMETER_HOME or
                // a jmeter on PATH, so a wrong JMETER_HOME or another JMeter cannot refuse a machine with no JMeter
                urls.add(jar.toURI().toURL());
                for (File f : jarsIn(bundle)) {
                    urls.add(f.toURI().toURL());
                }
            } else {
                File home = jmeterHome(jar, System.getenv("JMETER_HOME"), System.getenv("PATH"));
                File plugin = onePluginJar(new File(home, "lib/ext"), jar, System.getProperty("java.class.path", ""));
                urls.add(plugin.toURI().toURL());
                File[] lib = new File(home, "lib").listFiles((d, n) -> n.endsWith(".jar"));
                if (lib == null || lib.length == 0) {
                    throw new Refusal(home + " has no lib/*.jar - is JMETER_HOME a JMeter installation?");
                }
                for (File f : lib) {
                    urls.add(f.toURI().toURL());
                }
            }
        } catch (java.net.MalformedURLException e) {
            throw new Refusal("could not build the classpath: " + e.getMessage());
        }
        ClassLoader loader = new URLClassLoader(urls.toArray(new URL[0]), ClassLoader.getPlatformClassLoader());
        Thread.currentThread().setContextClassLoader(loader);
        try {
            Method main = loader.loadClass(mainClass).getMethod("main", String[].class);
            main.invoke(null, (Object) rest);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            throw new Refusal(String.valueOf(cause));
        } catch (ReflectiveOperationException e) {
            throw new Refusal("could not start the collector: " + e);
        }
        return 0;
    }

    /**
     * The standalone bundle's {@code lib/} beside {@code jar}: a folder holding Jackson, the one library every command
     * needs. Null when there is none, and the JAR finds its libraries in a JMeter install as before.
     */
    static File bundleLib(File jar) {
        File lib = new File(jar.getAbsoluteFile().getParentFile(), "lib");
        for (File f : jarsIn(lib)) {
            if (f.getName().startsWith("jackson-databind")) {
                return lib;
            }
        }
        return null;
    }

    private static File[] jarsIn(File dir) {
        File[] jars = dir.listFiles((d, n) -> n.endsWith(".jar"));
        if (jars == null) {
            return new File[0];
        }
        java.util.Arrays.sort(jars);
        return jars;
    }

    private static File ownJar() throws Refusal {
        try {
            return new File(WirCollectLauncher.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (Exception e) {
            throw new Refusal("could not find the plugin JAR this runs from: " + e.getMessage());
        }
    }

    /**
     * JMeter's home: the JAR's {@code ../..} when it sits in a {@code lib/ext}, else {@code JMETER_HOME},
     * else the install whose {@code bin} holds the first {@code jmeter} on {@code path} - wir-collect.sh's
     * order, each candidate probed at {@code libexec} too and the PATH one's symlinks followed, so
     * Homebrew's wrapper resolves. A JMETER_HOME that is set - to anything, blanks included - and is not
     * a JMeter installation is an error, never a reason to look elsewhere - wir-collect.sh's rule.
     */
    static File jmeterHome(File jar, String env, String path) throws Refusal {
        if (inLibExt(jar)) {
            return jar.getAbsoluteFile().getParentFile().getParentFile().getParentFile();
        }
        if (env != null && !env.isEmpty()) {
            File home = env.trim().isEmpty() ? null : installAt(new File(env.trim()));
            if (home == null) {
                throw new Refusal("JMETER_HOME is set to '" + env + "', which has no lib/ext - point it at the JMeter"
                        + " installation (the folder holding bin and lib)");
            }
            return home;
        }
        File onPath = jmeterOnPath(path);
        if (onPath == null) {
            throw new Refusal("the plugin JAR is not in a JMeter lib/ext, JMETER_HOME is unset and `jmeter` is not"
                    + " on PATH - run the JAR from <JMETER_HOME>/lib/ext, set JMETER_HOME, or put JMeter's bin on PATH");
        }
        File home = homeOf(onPath);
        if (home == null) {
            throw new Refusal("JMETER_HOME is unset, and `jmeter` on PATH (" + onPath + ") is not in a JMeter"
                    + " install's bin - set JMETER_HOME to the JMeter directory (the one holding bin and lib/ext)");
        }
        return home;
    }

    /**
     * The first {@code jmeter} on {@code path} as {@code command -v jmeter} finds it, or null: on Windows
     * {@code jmeter.exe}, {@code .bat}, {@code .cmd} or the bare name, in PATHEXT's order; elsewhere an
     * executable {@code jmeter}, so a leftover without the execute bit is passed over as the shell passes
     * it over. A shim that is no JMeter's is found, and refused by {@link #homeOf}, as the script refuses it.
     */
    private static File jmeterOnPath(String path) {
        if (path == null) {
            return null;
        }
        boolean windows = File.pathSeparatorChar == ';';
        String[] names = windows
                ? new String[] {"jmeter.exe", "jmeter.bat", "jmeter.cmd", "jmeter"} : new String[] {"jmeter"};
        for (String entry : path.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            String dir = entry.trim();
            if (dir.length() > 1 && dir.startsWith("\"") && dir.endsWith("\"")) {
                dir = dir.substring(1, dir.length() - 1);
            }
            if (dir.isEmpty()) {
                continue;
            }
            for (String name : names) {
                File f = new File(dir, name);
                if (f.isFile() && (windows || f.canExecute())) {
                    return f;
                }
            }
        }
        return null;
    }

    /** The JMeter home a {@code bin/jmeter} launcher belongs to - symlinks followed, {@code libexec} probed - or null. */
    private static File homeOf(File launcher) {
        File real;
        try {
            real = launcher.toPath().toRealPath().toFile();
        } catch (java.io.IOException | RuntimeException e) {
            real = launcher.getAbsoluteFile();
        }
        File bin = real.getParentFile();
        File home = bin == null ? null : bin.getParentFile();
        return home == null ? null : installAt(home);
    }

    /** {@code home} when it holds a {@code lib/ext}, else its {@code libexec} when that does, else null - the script's normalize_jmeter_home. */
    private static File installAt(File home) {
        if (new File(home, "lib/ext").isDirectory()) {
            return home;
        }
        File libexec = new File(home, "libexec");
        return new File(libexec, "lib/ext").isDirectory() ? libexec : null;
    }

    /** Whether the file sits directly in a folder {@code lib/ext}. */
    private static boolean inLibExt(File jar) {
        File ext = jar.getAbsoluteFile().getParentFile();
        return ext != null && ext.getName().equals("ext") && ext.getParentFile() != null
                && ext.getParentFile().getName().equals("lib");
    }

    /**
     * The plugin JAR to run. A plugin JAR run from outside a lib/ext (a release folder, or beside
     * wir-collect.bat) is itself the plugin: lib/ext is then not what is running, so whatever version
     * it holds, and how many, does not matter - unless the classpath lists another plugin JAR from its
     * folder: wir-collect.bat puts that folder's {@code *} first, so the JVM ran whichever it expanded
     * first, and that is refused, naming them. {@code java -jar} names its one JAR, so a folder of
     * several releases is no ambiguity there. Otherwise the one plugin JAR in lib/ext - refusing none
     * (name the fix) and several (list them).
     *
     * <p>The folder and each classpath entry are compared as the file system names them
     * ({@link #canonical}), not as they are spelt: the JVM expands the .bat's {@code %~dp0*} in the
     * spelling the .bat was called by - a Windows 8.3 short path ({@code C:\PROGRA~1\...})
     * included - while this JAR's own location comes back long, so two JARs beside a .bat called by
     * its short path were never seen as one folder's, and whichever the JVM listed first ran.
     */
    static File onePluginJar(File ext, File self, String classPath) throws Refusal {
        if (self.isFile() && isPluginJar(self.getName()) && !inLibExt(self)) {
            File folder = canonical(self.getAbsoluteFile().getParentFile());
            List<File> listed = new ArrayList<>();
            for (String entry : classPath.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
                if (entry.isEmpty()) {
                    continue;
                }
                File f = canonical(new File(entry).getAbsoluteFile());
                if (isPluginJar(f.getName()) && f.getParentFile() != null && f.getParentFile().equals(folder)
                        && !listed.contains(f)) {
                    listed.add(f);
                }
            }
            if (listed.size() > 1) {
                throw new Refusal(folder + " holds " + listed.size() + " plugin JARs (" + names(listed.toArray(new File[0]))
                        + ") - the java command would run whichever comes first; keep exactly one beside wir-collect");
            }
            return self;
        }
        File[] found = ext.listFiles((d, n) -> isPluginJar(n));
        if (found == null || found.length == 0) {
            throw new Refusal("no jmeter-web-insight-report-*.jar in " + ext + " - copy the plugin JAR there");
        }
        if (found.length > 1) {
            throw new Refusal(ext + " holds " + found.length + " plugin JARs (" + names(found) + ") - JMeter would load"
                    + " whichever comes first; keep exactly one");
        }
        return found[0];
    }

    /** {@link #onePluginJar(File, File, String)} as {@code java -jar} runs it: the classpath is the JAR. */
    static File onePluginJar(File ext, File self) throws Refusal {
        return onePluginJar(ext, self, self.getPath());
    }

    /** The file as the file system names it - a short path expanded, {@code ..} resolved - or as given when that fails. */
    private static File canonical(File f) {
        try {
            return f.getCanonicalFile();
        } catch (java.io.IOException | SecurityException e) {
            return f;
        }
    }

    private static boolean isPluginJar(String name) {
        return name.startsWith("jmeter-web-insight-report-") && name.endsWith(".jar");
    }

    /** The files' names, sorted so the sentence is the same on every file system, comma separated. */
    private static String names(File[] files) {
        List<String> sorted = new ArrayList<>();
        for (File f : files) {
            sorted.add(f.getName());
        }
        java.util.Collections.sort(sorted);
        return String.join(", ", sorted);
    }

    /** One refusal sentence; the launcher exits 1 with it. */
    static final class Refusal extends Exception {
        private static final long serialVersionUID = 1L;

        Refusal(String message) {
            super(message);
        }
    }
}

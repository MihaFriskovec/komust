package lab;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Collections;
import java.util.Map;

public final class Trace {
    private static final ThreadLocal<ArrayDeque<String>> EVENTS = ThreadLocal.withInitial(ArrayDeque::new);
    private static final StackWalker CALLER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final String DIRECTORY = System.getProperty("komust.replay.eventDirectory");
    private static final String SITE = System.getProperty("komust.replay.reachSite", "");

    private static final Map<String, String> QUALIFIED_EDITS = Map.ofEntries(
        Map.entry("cacheSite", "2eb8997d1186b98a3ce3be5df5274860c32bf561796c524d7e9fdc83e6dd327a"),
        Map.entry("masked", "3ce9e39dcdb2d18f439f4ecf02c518d796fdf4ec7bd2d5d1959062cf38df4c71"),
        Map.entry("primeLocal", "692d6c65250f9c3a83e243e91c26dd6f2923754576e7290fe01d80c6a77710a9"),
        Map.entry("primeProcess", "82cb19d4ce52d254736f9a3e3753d7298c0c6449eda29f04afadcf9eddf7bd44"),
        Map.entry("selection", "8aebf88533898eaa23f23fde1af7c8a4abf666f7c72f393b867243d5399a8466"),
        Map.entry("slow", "89488fb57ac703621c78af3dae0975af82e2854aa32286bb87406759cd5c31f1"),
        Map.entry("victimLocal", "bc01d967e640c9bfef7dac4c15253adf4af8cde9f4d4b551c84d7c1252a3d7bb"),
        Map.entry("victimProcess", "b9aada99799da0963fc50cc5fa00ea91ddb8b88a148261d3e02a0d25f98af549")
    );
    private static final String EDIT = System.getProperty("komust.replay.reachEdit", "");

    public static void ready() { record("READY", SITE, EDIT); }
    public static void done() { record("DONE", SITE, EDIT); }
    public static void started(String id) { EVENTS.get().push(id); }
    public static void finished(String id) { EVENTS.get().removeFirstOccurrence(id); }

    public static int value(String site, int value) {
        if (DIRECTORY != null && SITE.equals(site)) {
            var origin = CALLER.getCallerClass().getProtectionDomain().getCodeSource();
            var event = EVENTS.get().peek();
            record("VISIT", site, EDIT, event == null ? "" : event, origin.getLocation().toExternalForm(), String.valueOf(value));
        }
        return value;
    }

    private static synchronized void record(String... fields) {
        if (DIRECTORY == null || !EDIT.equals(QUALIFIED_EDITS.get(SITE))) return;
        var encoded = new String[fields.length];
        for (int index = 0; index < fields.length; index++) {
            encoded[index] = Base64.getEncoder().encodeToString(fields[index].getBytes(StandardCharsets.UTF_8));
        }
        try {
            Files.write(Path.of(DIRECTORY, "reach-" + ProcessHandle.current().pid() + ".tsv"),
                Collections.singleton(String.join("\t", encoded)), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}

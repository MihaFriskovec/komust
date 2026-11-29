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
        Map.entry("aborting", "5a7888487886a03158aec011e91a67640471019493094b7e4c15f6253d6b7006"),
        Map.entry("configured", "f43f809d734b7433d3113dd5d7a26a6aeefb97fca22aaad746b2777fb7232304"),
        Map.entry("direct", "432cdbdd3ba19023ea933d5f25f3aa742bdf0e2f78043c35461d8ad6bb3b8071"),
        Map.entry("dynamic", "d7a2d2a1112e719433a7dc091193572b4bc009369468fd2f072a66bf76323756"),
        Map.entry("gated", "20a389d993ffa3cef21002352ae3b4ecd82afcb4e930b66a777dabcb476bf2c1"),
        Map.entry("integration", "1fa751c8407db45e3ef17f1c3ce1198f84b9b25e3c38e313ad242157960e81b1"),
        Map.entry("javaSite", "10eab58784f80e86aa7213ec76652197ef39a5777e5d7da9356b915951b2dd09"),
        Map.entry("resource", "d1cbfaae13f96d8339f67dfaa407bad65011a36d1d6e6dd4ada4283cd500faf4"),
        Map.entry("survivor", "74fc33ca7ce22e48d06510f7663b59dce56a1708e68f83890f2841170b3ad827"),
        Map.entry("tagged", "fabf254528b7834627de6b8602f2aa80f201897d5efb0e73ecd39cd668c87666"),
        Map.entry("teardown", "6189a84b5163ba0f74a995ac69b72f48c8a3acfd696fa266227c738c9db44deb")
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

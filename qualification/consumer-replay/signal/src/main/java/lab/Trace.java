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
    // Authored discovery records the whole comparison expression.
    private static final Map<String, String> AUTHORED_EDITS = Map.ofEntries(
        Map.entry("aborting", "467016705cbc01601ca47bbbf6d2ca82f95036c7e4638883f8f1a6a3d32ed1d7"),
        Map.entry("configured", "ab922245237242a66dd8b6174cdc714cd8773dfad890facfa8e6582d0a922c3e"),
        Map.entry("direct", "4579bcda603b462f0380758a48b3ed51e57bfc7dc520d5312b00cded48c31624"),
        Map.entry("dynamic", "573d8a64a0e4b53e8542c589660d9f647b5ae25ac465c9d329fc29a4d902d96b"),
        Map.entry("gated", "196ae247493829737bf72f9d9e1a92fe3711c7e606f6fe1f12b18fb2772cff7f"),
        Map.entry("integration", "9ef34b1802d11ecf8453179aad6f2683db559760a5ce792624def32adba634be"),
        Map.entry("javaSite", "62f83d479f5918321b16ee8bda9ef317cf8dd7f9c20aa2dd7dada5d1d500bfdb"),
        Map.entry("resource", "55b14229b8802c658685942a28b3717642b48ac2332d062c8e6691fd9d22e584"),
        Map.entry("survivor", "5c7e75a3da5271d54ffbbaa4ca037d13c5fc2f8d12bb3d49de261d9d7cce6f1c"),
        Map.entry("tagged", "d59f4a09a3c271f79d10d2f3df2bb680de833a103c41a28cc120958d5185b04f"),
        Map.entry("teardown", "9964984a10db5b597a21cad056a994fbae5eda928a2b89ef5d47865ce459a433")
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
        if (DIRECTORY == null || (!EDIT.equals(QUALIFIED_EDITS.get(SITE)) && !EDIT.equals(AUTHORED_EDITS.get(SITE)))) return;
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

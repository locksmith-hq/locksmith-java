package com.withlocksmith.sdk;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** The scenarios, canary values and mock server that all Locksmith SDKs share. */
final class Fixtures {
    private static final Path ROOT = Path.of("fixtures").toAbsolutePath();

    private Fixtures() {}

    static List<String> scenarios() throws IOException {
        try (var files = Files.list(ROOT.resolve("scenarios"))) {
            return files.map(file -> file.getFileName().toString().replace(".json", ""))
                    .sorted()
                    .toList();
        }
    }

    static Map<String, String> canary() throws IOException {
        var values = new TreeMap<String, String>();
        Json.MAPPER
                .readTree(ROOT.resolve("canary.json").toFile())
                .path("values")
                .properties()
                .forEach(entry -> values.put(entry.getKey(), entry.getValue().textValue()));
        return values;
    }

    /** {@code fixtures/mock_server.py} running one scenario. */
    static final class MockServer implements AutoCloseable {
        final String url;
        private final Process process;

        MockServer(String scenario) throws IOException {
            process =
                    new ProcessBuilder(
                                    "python3",
                                    ROOT.resolve("mock_server.py").toString(),
                                    ROOT.resolve("scenarios/" + scenario + ".json").toString())
                            .redirectError(ProcessBuilder.Redirect.INHERIT)
                            .start();
            var out =
                    new BufferedReader(
                            new InputStreamReader(
                                    process.getInputStream(), StandardCharsets.UTF_8));
            String line = out.readLine();
            if (line == null || !line.startsWith("PORT ")) {
                process.destroyForcibly();
                throw new IOException("The mock server did not print its port");
            }
            url = "http://127.0.0.1:" + line.substring(5).trim();
        }

        /** What went differently from the scenario; empty when nothing did. */
        String problems() throws Exception {
            var request = HttpRequest.newBuilder(URI.create(url + "/__mock/verify")).build();
            var answer =
                    HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode result = Json.MAPPER.readTree(answer.body());
            return result.path("ok").asBoolean() ? "" : result.path("errors").toString();
        }

        @Override
        public void close() {
            process.destroyForcibly();
        }
    }
}

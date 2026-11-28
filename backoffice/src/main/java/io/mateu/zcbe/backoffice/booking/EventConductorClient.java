package io.mateu.zcbe.backoffice.booking;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The EventConductor orchestrator's REST API ({@code /workflow/api/**}), as far as the booking needs it:
 * start a process (idempotent on its business key), deliver a message to a waiting step, and read a
 * process with its steps for the backoffice. The orchestrator runs next to the backoffice
 * ({@code deploy/local/docker-compose.yml}); its standalone app wants both basic auth and the API key.
 */
public class EventConductorClient {

    /** One step execution as the engine reports it. */
    public record Step(String stepId, String status) {
    }

    /** A process: status plus its steps in creation order. */
    public record Process(String id, String status, List<Step> steps) {
    }

    private final String base;
    private final String auth;
    private final String apiKey;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final JsonMapper json = JsonMapper.builder().build();

    public EventConductorClient(String baseUrl, String user, String password, String apiKey) {
        this.base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.auth = "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
        this.apiKey = apiKey;
    }

    public String baseUrl() {
        return base;
    }

    /** Starts {@code definitionId} with {@code businessKey}; returns the process id (the existing one if the key is taken). */
    public String start(String definitionId, String businessKey, Map<String, String> variables) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("definitionId", definitionId);
        body.put("businessKey", businessKey);
        body.put("variables", variables);
        HttpResponse<String> rs = send(request("/workflow/api/processes").POST(body(body)).build());
        if (rs.statusCode() != 200 && rs.statusCode() != 201) {
            throw new IllegalStateException("start " + definitionId + "/" + businessKey + ": HTTP " + rs.statusCode() + " " + rs.body());
        }
        return json.readTree(rs.body()).path("id").asString();
    }

    /** Delivers {@code messageName} to the processes waiting on it with {@code correlationKey}. */
    public void message(String messageName, String correlationKey, Map<String, String> variables) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("messageName", messageName);
        body.put("correlationKey", correlationKey);
        body.put("variables", variables);
        HttpResponse<String> rs = send(request("/workflow/api/messages").POST(body(body)).build());
        if (rs.statusCode() / 100 != 2) {
            throw new IllegalStateException("message " + messageName + "/" + correlationKey + ": HTTP " + rs.statusCode() + " " + rs.body());
        }
    }

    /** The process holding {@code businessKey}, or null. */
    public Process byKey(String businessKey) throws Exception {
        HttpResponse<String> rs = send(request("/workflow/api/processes/by-key?businessKey="
                + URLEncoder.encode(businessKey, StandardCharsets.UTF_8)).GET().build());
        if (rs.statusCode() == 404) {
            return null;
        }
        if (rs.statusCode() != 200) {
            throw new IllegalStateException("by-key " + businessKey + ": HTTP " + rs.statusCode());
        }
        JsonNode p = json.readTree(rs.body());
        String id = p.path("id").asString();
        HttpResponse<String> steps = send(request("/workflow/api/processes/" + id + "/steps").GET().build());
        List<Step> list = new ArrayList<>();
        if (steps.statusCode() == 200) {
            for (JsonNode s : json.readTree(steps.body())) {
                list.add(new Step(s.path("stepId").asString(), s.path("status").asString()));
            }
        }
        return new Process(id, p.path("status").asString(), list);
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10))
                .header("Authorization", auth).header("X-Api-Key", apiKey)
                .header("Content-Type", "application/json").header("Accept", "application/json");
    }

    private HttpRequest.BodyPublisher body(Object body) {
        return HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body));
    }

    private HttpResponse<String> send(HttpRequest rq) throws Exception {
        return http.send(rq, HttpResponse.BodyHandlers.ofString());
    }
}

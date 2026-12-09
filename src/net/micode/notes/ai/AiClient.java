package net.micode.notes.ai;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;

/** One call per instance. No redirects, text logging or client retries after ambiguous failures. */
public class AiClient {
    private volatile HttpsURLConnection connection;
    private volatile boolean cancelled, timedOut;
    public static final class Failure extends Exception {
        public final int status;
        public final String code;
        public Failure(int status) { this(status, ""); }
        public Failure(int status, String code) {
            super("AI request failed"); this.status = status; this.code = code;
        }
    }
    public void cancel() {
        cancelled = true;
        HttpsURLConnection active = connection;
        if (active != null) { active.disconnect(); }
    }
    public AiModels listModels(String endpoint, String token) throws Exception {
        return AiModels.parse(exchange(endpoint, token, "/v1/models", null));
    }
    public org.json.JSONObject agentStep(String endpoint, String token, org.json.JSONObject request) throws Exception {
        return new org.json.JSONObject(exchange(endpoint, token, "/v1/agent/step", request.toString().getBytes("UTF-8")));
    }
    private String exchange(String endpoint, String token, String path, byte[] input) throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        timer.schedule(() -> { timedOut = true; cancel(); }, 30, TimeUnit.SECONDS);
        try {
            if (cancelled) { throw new Failure(0); }
            URL url = new URL(endpoint + path);
            if (!"https".equals(url.getProtocol())) { throw new Failure(0); }
            HttpsURLConnection active = (HttpsURLConnection) url.openConnection(); connection = active;
            if (cancelled) { throw new Failure(0); }
            active.setInstanceFollowRedirects(false); active.setConnectTimeout(5000); active.setReadTimeout(25000);
            active.setRequestMethod(input == null ? "GET" : "POST"); active.setDoOutput(input != null);
            active.setRequestProperty("Authorization", "Bearer " + token);
            active.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            active.setRequestProperty("Accept", "application/json");
            if (input != null) {
                active.setFixedLengthStreamingMode(input.length);
                try (OutputStream output = active.getOutputStream()) { output.write(input); }
            }
            int status = active.getResponseCode();
            if (status != 200) {
                String code = "";
                try (InputStream error = active.getErrorStream()) {
                    if (error != null) {
                        ByteArrayOutputStream data = new ByteArrayOutputStream();
                        byte[] chunk = new byte[512]; int size;
                        while ((size = error.read(chunk)) != -1 && data.size() + size <= 4096)
                            data.write(chunk, 0, size);
                        code = new org.json.JSONObject(data.toString("UTF-8")).optString("code", "");
                    }
                } catch (Exception ignored) { /* Keep the HTTP status even for an HTML error page. */ }
                throw new Failure(status, code);
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream response = active.getInputStream()) {
                byte[] chunk = new byte[4096]; int size;
                while ((size = response.read(chunk)) != -1) {
                    if (cancelled || bytes.size() + size > 256 * 1024) { throw new Failure(0); }
                    bytes.write(chunk, 0, size);
                }
            }
            if (cancelled) { throw new Failure(0); }
            return bytes.toString("UTF-8");
        } catch (Exception failure) {
            if (timedOut) { throw new Failure(504); }
            throw failure;
        } finally {
            timer.shutdownNow();
            HttpsURLConnection active = connection; connection = null;
            if (active != null) { active.disconnect(); }
        }
    }
}

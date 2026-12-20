package com.example.remoterelay.agent;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** HTTP 长轮询中继客户端。与 server/index.php 协议一致。 */
final class RelayClient {
    private final String server;
    private final String id;
    private final String password;
    private String token = "";

    RelayClient(String server, String id, String password) {
        this.server = server;
        this.id = id;
        this.password = password;
    }

    String token() { return token; }

    private JSONObject post(Map<String, String> params, int readTimeoutMs) throws Exception {
        StringBuilder body = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (body.length() > 0) body.append('&');
            body.append(URLEncoder.encode(e.getKey(), "UTF-8"));
            body.append('=');
            body.append(URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), "UTF-8"));
        }
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection conn = (HttpURLConnection) new URL(server).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(readTimeoutMs);
        conn.setDoOutput(true);
        conn.setUseCaches(false);
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8");
        conn.setRequestProperty("Accept", "application/json");
        // InfinityFree 共享主机对普通浏览器 UA 会弹 JS 校验，此 UA 可直接拿到 API 响应。
        conn.setRequestProperty("User-Agent", "Googlebot/2.1");
        try (OutputStream os = conn.getOutputStream()) {
            os.write(bytes);
        }
        int code = conn.getResponseCode();
        InputStream in = code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream();
        String text = readAll(in);
        conn.disconnect();
        if (text.trim().startsWith("<")) {
            throw new RuntimeException("被主机安全校验拦截，请稍后重试");
        }
        return new JSONObject(text);
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private Map<String, String> base() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("password", password);
        return m;
    }

    JSONObject register(String version, String os) throws Exception {
        Map<String, String> m = base();
        m.put("action", "register");
        m.put("version", version);
        m.put("os", os);
        JSONObject r = post(m, 20000);
        if (!r.optBoolean("ok")) throw new RuntimeException("注册失败: " + r.optString("error"));
        token = r.optString("token", "");
        return r;
    }

    void heartbeat() throws Exception {
        Map<String, String> m = base();
        m.put("action", "heartbeat");
        m.put("token", token);
        post(m, 15000);
    }

    JSONObject poll(long afterSeq) throws Exception {
        Map<String, String> m = base();
        m.put("action", "poll");
        m.put("token", token);
        m.put("after_seq", String.valueOf(afterSeq));
        return post(m, 45000);
    }

    void result(String type, String payload) throws Exception {
        Map<String, String> m = base();
        m.put("action", "result");
        m.put("token", token);
        m.put("type", type);
        m.put("payload", payload);
        post(m, 30000);
    }

    void unregister() {
        try {
            Map<String, String> m = base();
            m.put("action", "unregister");
            m.put("token", token);
            post(m, 10000);
        } catch (Throwable ignored) {}
    }
}

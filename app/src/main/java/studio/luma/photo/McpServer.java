package studio.luma.photo;

import android.util.JsonReader;
import android.util.JsonToken;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Loopback-only Streamable HTTP. One POST per connection; no unsolicited SSE stream. */
final class McpServer implements Closeable {
    interface Handler {
        JSONArray tools() throws Exception;
        JSONObject call(String name, JSONObject args) throws Exception;
    }

    private static final int PORT = 18765;
    private static final int MAX_BODY = 512 * 1024;
    private static final int MAX_REPLY = 1024 * 1024; // Keep complete responses within 1 MiB
    private static final String MODERN = "2026-07-28";
    private static final List<String> LEGACY = Arrays.asList("2025-11-25", "2025-06-18", "2025-03-26");
    private static final String META_VERSION = "io.modelcontextprotocol/protocolVersion";
    private static final String META_SERVER = "io.modelcontextprotocol/serverInfo";

    final String runId=UUID.randomUUID().toString();
    private final byte[] token;
    private final Handler handler;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(0, 4, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), r -> new Thread(r, "Luma-MCP-worker"));
    private final ScheduledThreadPoolExecutor watchdog = new ScheduledThreadPoolExecutor(1,
            r -> new Thread(r, "Luma-MCP-timeouts"));
    private final Set<Socket> clients = new HashSet<>();
    private final Map<String, String> sessions = new LinkedHashMap<>(16, 0.75f, true);
    private ServerSocket listener;
    private volatile boolean closed;

    McpServer(String token, Handler handler) {
        if (token == null || token.length() > 1024 || !token.matches("[A-Za-z0-9._~+/-]+=*")) {
            throw new IllegalArgumentException("Invalid MCP bearer token");
        }
        this.token = token.getBytes(US_ASCII);
        this.handler = Objects.requireNonNull(handler);
        watchdog.setRemoveOnCancelPolicy(true);
    }

    synchronized void start() throws IOException {
        if (closed) throw new IOException("MCP server closed");
        if (listener != null) return;
        ServerSocket socket = new ServerSocket();
        try {
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), PORT), 8);
            listener = socket;
            new Thread(() -> accept(socket), "Luma-MCP-accept").start();
        } catch (IOException | RuntimeException e) {
            listener = null;
            closeQuietly(socket);
            throw e;
        }
    }

    private void accept(ServerSocket server) {
        try {
            while (!closed) {
                Socket socket = server.accept();
                synchronized (this) {
                    if (closed || !socket.getInetAddress().isLoopbackAddress()) {
                        closeQuietly(socket);
                        continue;
                    }
                    clients.add(socket);
                    try {
                        workers.execute(() -> serve(socket));
                        continue;
                    } catch (RejectedExecutionException busy) {
                        clients.remove(socket);
                    }
                }
                try (socket) {
                    new Reply("503 Service Unavailable").send(socket);
                } catch (IOException ignored) { }
            }
        } catch (IOException ignored) {
            // Closing the listening socket unblocks accept().
        } finally {
            close();
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        if (listener != null) closeQuietly(listener);
        for (Socket socket : clients) closeQuietly(socket);
        clients.clear();
        sessions.clear();
        workers.shutdownNow();
        watchdog.shutdownNow();
    }

    private static void closeQuietly(Closeable c) {
        try { c.close(); } catch (IOException ignored) { }
    }

    private ScheduledFuture<?> deadline(Socket socket) {
        return watchdog.schedule(() -> closeQuietly(socket), 10, TimeUnit.SECONDS);
    }

    private void serve(Socket socket) {
        try (socket) {
            socket.setSoTimeout(5000);
            // Absolute read/write deadlines also bound dribbling clients and blocked writes.
            // Do not time out a photo operation in between: it may have side effects.
            ScheduledFuture<?> readLimit = deadline(socket);
            Reply reply;
            try {
                reply = receive(socket, readLimit);
            } catch (HttpError e) {
                reply = new Reply(e.getMessage());
            } catch (SocketTimeoutException e) {
                reply = new Reply("408 Request Timeout");
            } catch (EOFException e) {
                reply = new Reply("400 Bad Request");
            } catch (JSONException | RuntimeException e) {
                reply = new Reply("500 Internal Server Error");
            } finally {
                readLimit.cancel(false);
            }
            ScheduledFuture<?> writeLimit = deadline(socket);
            try { reply.send(socket); } finally { writeLimit.cancel(false); }
        } catch (IOException | RejectedExecutionException ignored) {
            // Peer disconnected, or close() raced with this request.
        } finally {
            synchronized (this) { clients.remove(socket); }
        }
    }

    private Reply receive(Socket socket, ScheduledFuture<?> readLimit)
            throws IOException, HttpError, JSONException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        String[] request = line(in).split(" ", -1);
        if (request.length != 3 || !"HTTP/1.1".equals(request[2])) throw badRequest();
        Map<String, String> headers = new HashMap<>();
        int bytes = 0;
        for (;;) {
            String line = line(in);
            if (line.isEmpty()) break;
            bytes += line.length() + 2;
            if (bytes > 16384 || headers.size() >= 64) throw new HttpError("431 Request Header Fields Too Large");
            int colon = line.indexOf(':');
            if (colon <= 0) throw badRequest();
            String key = line.substring(0, colon).toLowerCase(Locale.ROOT);
            if (!key.matches("[!#$%&'*+.^_`|~a-z0-9-]+") || headers.put(key, line.substring(colon + 1).trim()) != null) {
                throw badRequest();
            }
        }
        String host = headers.get("host");
        String origin = headers.get("origin");
        if (!("127.0.0.1:18765".equals(host) || "localhost:18765".equalsIgnoreCase(host))
                || (origin != null && !("http://" + host).equalsIgnoreCase(origin))) {
            return new Reply("403 Forbidden");
        }
        String auth = headers.get("authorization");
        if (auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7)
                || !MessageDigest.isEqual(token, auth.substring(7).getBytes(US_ASCII))) {
            return new Reply("401 Unauthorized", "WWW-Authenticate: Bearer realm=\"LumaStudio\"\r\n", null);
        }
        if (!"/mcp".equals(request[1])) return new Reply("404 Not Found");
        if (headers.containsKey("transfer-encoding")) throw badRequest();
        String session = headers.get("mcp-session-id");
        if ("DELETE".equals(request[0])) {
            synchronized (this) {
                return new Reply(sessions.remove(session) == null ? "404 Not Found" : "200 OK");
            }
        }
        if (!"POST".equals(request[0])) return new Reply("405 Method Not Allowed", "Allow: POST, DELETE\r\n", null);
        if (!headers.getOrDefault("content-type", "").matches("(?i)application/json(?:\\s*;\\s*charset\\s*=\\s*(?:utf-8|\"utf-8\"))?")
                || headers.containsKey("content-encoding")) return new Reply("415 Unsupported Media Type");
        String length = headers.get("content-length");
        if (length == null) return new Reply("411 Length Required");
        if (!length.matches("[0-9]+")) throw badRequest();
        if (length.length() > 9 || Integer.parseInt(length) > MAX_BODY) return new Reply("413 Payload Too Large");
        if (headers.containsKey("expect")) return new Reply("417 Expectation Failed");
        byte[] body = new byte[Integer.parseInt(length)];
        in.readFully(body);
        if (!readLimit.cancel(false) || socket.isClosed()) throw new SocketTimeoutException();
        Object parsed;
        try (JsonReader reader = new JsonReader(new InputStreamReader(new ByteArrayInputStream(body), UTF_8.newDecoder()))) {
            parsed = readJson(reader, 0, new int[]{20000});
            if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException();
        } catch (IOException | JSONException | RuntimeException e) {
            return error("400 Bad Request", null, -32700, "Parse error");
        }
        if (!(parsed instanceof JSONObject message)) return error("400 Bad Request", null, -32600, "Invalid request");
        return dispatch(message, headers);
    }

    private static String line(DataInputStream in) throws IOException, HttpError {
        StringBuilder text = new StringBuilder();
        while (text.length() <= 4096) {
            int c = in.readUnsignedByte();
            if (c == '\r' && in.readUnsignedByte() == '\n') return text.toString();
            if ((c < 32 && c != '\t') || c > 126) throw badRequest();
            text.append((char) c);
        }
        throw new HttpError("431 Request Header Fields Too Large");
    }

    // Enforce limits before building a tree; Android's JSONObject(String) is lenient and recursive.
    private static Object readJson(JsonReader in, int depth, int[] budget) throws IOException, JSONException {
        if (depth > 32 || --budget[0] < 0) throw new IOException();
        switch (in.peek()) {
            case BEGIN_OBJECT:
                JSONObject object = new JSONObject();
                in.beginObject();
                while (in.hasNext()) {
                    String key = in.nextName();
                    if (object.has(key)) throw new IOException();
                    object.put(key, readJson(in, depth + 1, budget));
                }
                in.endObject();
                return object;
            case BEGIN_ARRAY:
                JSONArray array = new JSONArray();
                in.beginArray();
                while (in.hasNext()) array.put(readJson(in, depth + 1, budget));
                in.endArray();
                return array;
            case STRING: return in.nextString();
            case NUMBER:
                String n = in.nextString();
                if (n.length() > 64) throw new IOException();
                if (n.indexOf('.') < 0 && n.indexOf('e') < 0 && n.indexOf('E') < 0) return Long.parseLong(n);
                double value = Double.parseDouble(n);
                if (!Double.isFinite(value)) throw new IOException();
                return value;
            case BOOLEAN: return in.nextBoolean();
            case NULL: in.nextNull(); return JSONObject.NULL;
            default: throw new IOException();
        }
    }

    private Reply dispatch(JSONObject request, Map<String, String> headers) throws JSONException {
        Object id = request.opt("id");
        if (id != null && !(id instanceof Long) && !(id instanceof String s && s.length() <= 256)) {
            return error("400 Bad Request", null, -32600, "Invalid request id");
        }
        if (!"2.0".equals(request.opt("jsonrpc")) || !(request.opt("method") instanceof String method)
                || method.trim().isEmpty() || request.has("result") || request.has("error")) {
            return error("400 Bad Request", id, -32600, "Invalid request");
        }
        JSONObject params = request.has("params") ? request.optJSONObject("params") : new JSONObject();
        if (params == null) return error("400 Bad Request", id, -32602, "Expected an object for params");
        String version = headers.get("mcp-protocol-version");
        String session = headers.get("mcp-session-id");
        JSONObject meta = params.optJSONObject("_meta");
        Object mirrored = meta == null ? null : meta.opt(META_VERSION);
        boolean modern = MODERN.equals(version) || mirrored != null;
        if (modern && (!Objects.equals(version, mirrored) || !method.equals(headers.get("mcp-method"))
                || ("tools/call".equals(method) && !Objects.equals(params.opt("name"), decodeName(headers.get("mcp-name")))))) {
            return error("400 Bad Request", id, -32020, "MCP header mismatch");
        }
        if (modern ? !MODERN.equals(version) : version != null && !LEGACY.contains(version) && !"initialize".equals(method)) {
            return error("400 Bad Request", id, -32022, "Unsupported protocol version");
        }
        if (session != null) {
            String negotiated;
            synchronized (this) { negotiated = sessions.get(session); }
            if (negotiated == null) return error("404 Not Found", id, -32600, "Session not found");
            if (version != null && !negotiated.equals(version)) return error("400 Bad Request", id, -32600, "Session version mismatch");
        }
        // Notifications (including notifications/initialized) never execute tools or return RPC bodies.
        if (id == null) return new Reply("202 Accepted");
        JSONObject result = new JSONObject();
        String extra = "";
        try {
            switch (method) {
                case "initialize" -> {
                    String requested = params.optString("protocolVersion");
                    String negotiated = LEGACY.contains(requested) ? requested : LEGACY.get(0);
                    String key = UUID.randomUUID().toString();
                    synchronized (this) {
                        if (closed) return new Reply("503 Service Unavailable");
                        if (sessions.size() >= 32) sessions.remove(sessions.keySet().iterator().next());
                        sessions.put(key, negotiated);
                    }
                    extra = "Mcp-Session-Id: " + key + "\r\n";
                    result.put("protocolVersion", negotiated).put("serverInfo", serverInfo()).put("capabilities", capabilities());
                }
                case "ping" -> { }
                case "server/discover" -> {
                    if (!modern) return error("200 OK", id, -32601, "Method not found");
                    JSONArray versions = new JSONArray().put(MODERN);
                    for (String v : LEGACY) versions.put(v);
                    result.put("supportedVersions", versions).put("capabilities", capabilities())
                            .put("ttlMs", 300000).put("cacheScope", "private");
                }
                case "tools/list" -> {
                    result.put("tools", Objects.requireNonNull(handler.tools()));
                    if (modern) result.put("ttlMs", 30000).put("cacheScope", "private");
                }
                case "tools/call" -> {
                    JSONObject args = params.has("arguments") ? params.optJSONObject("arguments") : new JSONObject();
                    if (!(params.opt("name") instanceof String name) || name.trim().isEmpty() || args == null) {
                        return error("200 OK", id, -32602, "Expected a tool name and object arguments");
                    }
                    if (!knownTool(name)) return error("200 OK", id, -32602, "Unknown tool");
                    if (closed) return new Reply("503 Service Unavailable");
                    try {
                        result = handler.call(name, args);
                        if (result == null) return error("200 OK", id, -32602, "Unknown tool");
                    } catch (Exception failure) {
                        String message = failure.getMessage();
                        if (message == null || message.trim().isEmpty()) message = "Tool execution failed";
                        message = message.replace(new String(token, US_ASCII), "[redacted]");
                        JSONObject text = new JSONObject().put("type", "text").put("text", message.substring(0, Math.min(message.length(), 512)));
                        result = new JSONObject().put("isError", true).put("content", new JSONArray().put(text));
                    }
                }
                default -> { return error(modern ? "404 Not Found" : "200 OK", id, -32601, "Method not found"); }
            }
            if (modern) {
                // Don't modify a result or metadata object owned by the handler.
                result = copy(result);
                result.put("resultType", "complete").put("_meta", copy(result.optJSONObject("_meta")).put(META_SERVER, serverInfo()));
            }
            byte[] body = envelope(id).put("result", result).toString().getBytes(UTF_8);
            if (body.length > MAX_REPLY) return error("200 OK", id, -32603, "Response exceeds 1 MiB");
            return new Reply("200 OK", extra, body);
        } catch (Exception failure) {
            return error("200 OK", id, -32603, "Internal error");
        }
    }

    private boolean knownTool(String name) throws Exception {
        JSONArray tools = handler.tools();
        for (int i = 0; i < tools.length(); i++) {
            JSONObject tool = tools.optJSONObject(i);
            if (tool != null && name.equals(tool.opt("name"))) return true;
        }
        return false;
    }

    private static String decodeName(String value) {
        if (value == null || !value.startsWith("=?base64?") || !value.endsWith("?=")) return value;
        if (value.length() < 11) return null;
        try { return new String(Base64.getDecoder().decode(value.substring(9, value.length() - 2)), UTF_8); }
        catch (IllegalArgumentException e) { return null; }
    }

    private static JSONObject copy(JSONObject value) throws JSONException {
        if (value == null || value.length() == 0) return new JSONObject();
        JSONObject target = new JSONObject();
        for (java.util.Iterator<String> it = value.keys(); it.hasNext();) {
            String key = it.next();
            target.put(key, value.get(key));
        }
        return target;
    }

    private static JSONObject capabilities() throws JSONException {
        return new JSONObject().put("tools", new JSONObject().put("listChanged", false));
    }

    private static JSONObject serverInfo() throws JSONException {
        return new JSONObject().put("name", "LumaStudio").put("version", "1.9.0-preview11");
    }

    private static JSONObject envelope(Object id) throws JSONException {
        return new JSONObject().put("jsonrpc", "2.0").put("id", id == null ? JSONObject.NULL : id);
    }

    private static Reply error(String status, Object id, int code, String message) throws JSONException {
        JSONObject error = new JSONObject().put("code", code).put("message", message);
        return new Reply(status, "", envelope(id).put("error", error).toString().getBytes(UTF_8));
    }

    private static HttpError badRequest() { return new HttpError("400 Bad Request"); }
    private static final class HttpError extends Exception {
        private static final long serialVersionUID = 1L;
        HttpError(String status) { super(status); }
    }

    private static final class Reply {
        final String status;
        final String extra;
        final byte[] body;

        Reply(String status) { this(status, "", null); }
        Reply(String status, String extra, byte[] body) {
            this.status = status;
            this.extra = extra;
            this.body = body;
        }

        void send(Socket socket) throws IOException {
            String headers = "HTTP/1.1 " + status + "\r\nConnection: close\r\nCache-Control: no-store\r\n"
                    + "X-Content-Type-Options: nosniff\r\n" + extra
                    + (body == null ? "" : "Content-Type: application/json; charset=utf-8\r\n")
                    + "Content-Length: " + (body == null ? 0 : body.length) + "\r\n\r\n";
            OutputStream out = socket.getOutputStream();
            out.write(headers.getBytes(US_ASCII));
            if (body != null) out.write(body);
            out.flush();
        }
    }
}

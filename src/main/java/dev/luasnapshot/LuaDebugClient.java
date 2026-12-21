package dev.luasnapshot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 本机回环调试通道：与内置 runtime/debugger.lua 通过 JSON 行协议通信。 */
final class LuaDebugClient implements AutoCloseable {
    private final ServerSocket server;
    private final String token = UUID.randomUUID().toString();
    private final Path ticketFile;
    private final AtomicInteger seq = new AtomicInteger(1);
    private final ConcurrentHashMap<Integer, CompletableFuture<JsonObject>> pending = new ConcurrentHashMap<>();
    private final Object writeLock = new Object();
    private volatile Socket peer;
    private volatile OutputStream out;
    private volatile boolean closed;

    LuaDebugClient(Path directory) throws IOException {
        this.ticketFile = directory.resolve("debug-ticket");
        this.server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        try {
            server.setSoTimeout(30_000);
            Files.writeString(ticketFile, server.getLocalPort() + "\n" + token + "\n");
        } catch (IOException ex) {
            close();
            throw ex;
        }
    }

    void start(Consumer<JsonObject> onEvent, Supplier<List<Session.Breakpoint>> initialBreakpoints,
               BooleanSupplier breakOnError, Runnable onDisconnect) {
        Thread thread = new Thread(() -> runLoop(onEvent, initialBreakpoints, breakOnError, onDisconnect), "lua-snapshot-debugger");
        thread.setDaemon(true);
        thread.start();
    }

    private void runLoop(Consumer<JsonObject> onEvent, Supplier<List<Session.Breakpoint>> initialBreakpoints,
                         BooleanSupplier breakOnError, Runnable onDisconnect) {
        try (Socket socket = server.accept()) {
            peer = socket;
            if (closed) return;
            socket.setSoTimeout(5_000);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            if (!token.equals(readLine(in, 64))) throw new IOException(I18n.t("debug.err.handshake"));
            Files.deleteIfExists(ticketFile);
            socket.setSoTimeout(0);
            out = socket.getOutputStream();

            JsonObject go = new JsonObject();
            go.addProperty("cmd", "go");
            go.add("breakpoints", encodeBreakpoints(initialBreakpoints.get()));
            go.addProperty("breakOnError", breakOnError.getAsBoolean());
            send(go);

            while (!closed) {
                String line = readLine(in, 8 * 1024 * 1024);
                if (line == null) break;
                JsonObject msg = JsonParser.parseString(line).getAsJsonObject();
                if (msg.has("id") && msg.get("id").isJsonPrimitive()) {
                    CompletableFuture<JsonObject> future = pending.remove(msg.get("id").getAsInt());
                    if (future != null) future.complete(msg);
                } else if (msg.has("event")) {
                    onEvent.accept(msg);
                }
            }
        } catch (Exception ignored) {
            // 进程退出或用户停止时连接会正常关闭
        } finally {
            close();
            onDisconnect.run();
        }
    }

    void send(JsonObject msg) {
        OutputStream target = out;
        if (closed || target == null) return;
        byte[] bytes = (Session.JSON.toJson(msg) + "\n").getBytes(StandardCharsets.UTF_8);
        synchronized (writeLock) {
            try {
                target.write(bytes);
                target.flush();
            } catch (IOException ignored) {
                // 对端已断开
            }
        }
    }

    CompletableFuture<JsonObject> request(JsonObject msg) {
        if (closed || out == null) {
            return CompletableFuture.failedFuture(new IOException(I18n.t("debug.err.ended")));
        }
        int id = seq.getAndIncrement();
        msg.addProperty("id", id);
        CompletableFuture<JsonObject> future = new CompletableFuture<>();
        pending.put(id, future);
        send(msg);
        return future.orTimeout(10, TimeUnit.SECONDS).whenComplete((r, e) -> pending.remove(id));
    }

    static JsonArray encodeBreakpoints(List<Session.Breakpoint> breakpoints) {
        JsonArray arr = new JsonArray();
        for (Session.Breakpoint bp : breakpoints) {
            JsonObject o = new JsonObject();
            o.addProperty("path", bp.path());
            o.addProperty("line", bp.line());
            if (bp.condition() != null && !bp.condition().isBlank()) o.addProperty("condition", bp.condition());
            o.addProperty("suspend", bp.suspend());
            if (bp.logExpr() != null && !bp.logExpr().isBlank()) o.addProperty("logExpr", bp.logExpr());
            if (bp.logMessage()) o.addProperty("logMessage", true);
            if (bp.temporary()) o.addProperty("temporary", true);
            arr.add(o);
        }
        return arr;
    }

    private static String readLine(InputStream in, int max) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        for (int n = 0; n < max; n++) {
            int b = in.read();
            if (b < 0) return buf.size() == 0 ? null : buf.toString(StandardCharsets.UTF_8);
            if (b == 10) return buf.toString(StandardCharsets.UTF_8);
            if (b != 13) buf.write(b);
        }
        throw new IOException(I18n.t("debug.err.respLimit"));
    }

    @Override
    public void close() {
        closed = true;
        out = null;
        try { server.close(); } catch (IOException ignored) {}
        Socket s = peer;
        if (s != null) try { s.close(); } catch (IOException ignored) {}
        try { Files.deleteIfExists(ticketFile); } catch (IOException ignored) {}
        IOException cancelled = new IOException(I18n.t("debug.err.closed"));
        pending.forEach((k, f) -> f.completeExceptionally(cancelled));
        pending.clear();
    }
}

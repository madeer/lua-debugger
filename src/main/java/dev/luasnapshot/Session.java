package dev.luasnapshot;

import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

final class Session implements AutoCloseable {
    static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
    static final Gson PRETTY = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    record Source(String path,String text) {}
    record Breakpoint(String path, int line, String condition, boolean suspend, String logExpr, boolean logMessage, boolean temporary) {
        Breakpoint(String path, int line) { this(path, line, null, true, null, false, false); }
        Breakpoint(String path, int line, String condition) { this(path, line, condition, true, null, false, false); }
    }
    record Request(Schema.Input input, Map<String,Snapshots.Value> db, Map<String,Source> sources,
                   Map<String,String> modules, List<Breakpoint> breakpoints,boolean live) {}
    private static final Pattern IMPORT=Pattern.compile("\\brequire\\s*\\(?\\s*['\"]([\\w./-]+)['\"]");
    private final ServerSocket server;
    private final String token=UUID.randomUUID().toString();
    final Path directory;
    private volatile Process process;
    private volatile Socket peer;
    private volatile Runnable closer;
    private volatile boolean closed;

    Session() throws IOException {
        directory=Files.createTempDirectory("lua-snapshot-");
        server=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"));
        try {
            server.setSoTimeout(180_000);
            Files.writeString(directory.resolve("ticket"), server.getLocalPort()+"\n"+token+"\n");
        } catch(IOException ex) { close(); throw ex; }
    }

    static Request prepare(Schema s, Schema.Input input, Map<String,Snapshots.Value> db,List<Breakpoint> points) throws IOException {
        return prepare(s,input,db,points,false);
    }
    static Request prepare(Schema s, Schema.Input input, Map<String,Snapshots.Value> db,List<Breakpoint> points,boolean live) throws IOException {
        Request req = new Request(input,db,new LinkedHashMap<>(),new HashMap<>(),points,live);
        load(s.root().toRealPath(),s.root().resolve(s.script()),req);
        return req;
    }

    // 静态 require 仅收集当前项目脚本根目录内的 Lua 文本，避免本机包搜索路径介入。
    private static void load(Path root,Path file,Request req) throws IOException {
        Path real=file.toRealPath();
        if (!real.startsWith(root) || !real.toString().endsWith(".lua")) throw new IOException(I18n.t("session.err.outOfRoot"));
        String relative=root.relativize(real).toString().replace('\\','/');
        if (req.sources.containsKey(relative)) return;
        if (req.sources.size()>=64 || Files.size(real)>1024*1024) throw new IOException(I18n.t("session.err.depLimit"));
        String source=Files.readString(real).replaceFirst("^\uFEFF","");
        req.sources.put(relative,new Source(real.toString().replace('\\','/'),source));
        var matcher=IMPORT.matcher(source);
        while(matcher.find()) {
            String name=matcher.group(1);
            if (name.contains("..") || name.startsWith("/") || req.modules.containsKey(name)) continue;
            String module=name.replace('.','/');
            List<Path> paths=new ArrayList<>();
            for(Path dir=real.getParent();dir!=null && dir.startsWith(root);dir=dir.getParent()) {
                paths.add(dir.resolve(module+".lua"));
                paths.add(dir.resolve(module+"/init.lua"));
            }
            if(module.startsWith(root.getFileName()+"/")) paths.add(root.resolve(module.substring(module.indexOf('/')+1)+".lua"));
            for(Path p:paths) if(Files.isRegularFile(p)) {
                req.modules.put(name,root.relativize(p.toRealPath()).toString().replace('\\','/'));
                load(root,p,req);
                break;
            }
        }
    }

    synchronized void start(Path executable,Path launcher) throws IOException {
        if(closed) throw new IOException(I18n.t("session.err.closed"));
        ProcessBuilder pb=new ProcessBuilder(executable.toString(),launcher.toString()).directory(directory.toFile());
        pb.environment().keySet().removeIf(k->k.toUpperCase(Locale.ROOT).startsWith("LUA_"));
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        pb.redirectError(Boolean.getBoolean("snapshot.test") ? ProcessBuilder.Redirect.INHERIT : ProcessBuilder.Redirect.DISCARD);
        process=pb.start();
        process.onExit().thenRun(()->{try { server.close(); } catch(IOException ignored) {}});
    }
    JsonObject exchange(Request request, boolean debug) throws IOException {
        return exchange(request,debug,null);
    }
    JsonObject exchange(Request request, boolean debug,Snapshots.Live live) throws IOException {
        try(Socket s=server.accept()) {
            peer=s;
            if(closed) throw new IOException(I18n.t("session.err.cancelled"));
            s.setSoTimeout(5000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            if(!token.equals(readLine(in,64))) throw new IOException(I18n.t("session.err.authFailed"));
            Files.deleteIfExists(directory.resolve("ticket"));
            s.setSoTimeout(debug?3_600_000:15_000);
            OutputStream out=s.getOutputStream();
            out.write((JSON.toJson(request)+"\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            for(;;) {
                JsonObject reply=JsonParser.parseString(readLine(in,32*1024*1024)).getAsJsonObject();
                if(!reply.has("redis")) return reply;
                JsonObject answer=new JsonObject();
                try {
                    if(live==null) throw new IOException(I18n.t("session.err.remoteForbidden"));
                    var args=new ArrayList<String>();
                    for(var arg:reply.getAsJsonArray("redis")) {
                        if(!arg.isJsonPrimitive()||!arg.getAsJsonPrimitive().isString()) throw new IOException(I18n.t("session.err.argString"));
                        args.add(arg.getAsString());
                    }
                    answer.add("result",JSON.toJsonTree(live.call(args)));
                } catch(IOException|IllegalArgumentException ex) {
                    answer.addProperty("error",I18n.t("session.err.livePartial", ex.getMessage()));
                }
                out.write((JSON.toJson(answer)+"\n").getBytes(StandardCharsets.UTF_8));out.flush();
            }
        }
    }

    private static String readLine(InputStream in,int max) throws IOException {
        var buf=new ByteArrayOutputStream();
        for(int n=0;n<max;n++) {
            int b=in.read();
            if(b<0) throw new EOFException(I18n.t("session.err.luaExited"));
            if(b==10) return buf.toString(StandardCharsets.UTF_8);
            buf.write(b);
        }
        throw new IOException(I18n.t("session.err.respLimit"));
    }
    void onClose(Runnable closer) { this.closer = closer; }
    synchronized public void close() {
        closed=true;
        Runnable hook = closer;
        closer = null;
        if (hook != null) try { hook.run(); } catch(Exception ignored) {}
        try {server.close();} catch(IOException ignored) {}
        if (peer!=null) try {peer.close();} catch(IOException ignored) {}
        if (process!=null && process.isAlive()) process.destroyForcibly();
        try {
            Files.deleteIfExists(directory.resolve("ticket"));
            Files.deleteIfExists(directory.resolve("debug-ticket"));
            Files.deleteIfExists(directory);
        } catch(IOException ignored) {}
    }

    record FieldDiff(String name, String before, String after, Kind kind) {
        enum Kind { ADDED, MODIFIED, REMOVED }
    }
    record KeyDiff(String key, String type, FieldDiff.Kind kind, List<FieldDiff> changes) {}
    record Report(boolean success, boolean live, String sourceName, long elapsedMs,
                  long hits, int totalKeys, int writes, String returnValue, String error,
                  List<KeyDiff> diffs, String logsJson, int logCount, String rawText) {}

    static Report analyze(Request request, JsonObject reply, String sourceName, long elapsedMs) {
        boolean success = reply.has("success") && reply.get("success").getAsBoolean();
        long hits = request.db.values().stream().filter(v -> v.ttl() != -2).count();
        int writes = reply.has("writes") && reply.get("writes").isJsonPrimitive() ? reply.get("writes").getAsInt() : 0;
        String returnValue = success ? JSON.toJson(reply.get("result")) : "";
        String error = success ? "" : (reply.has("result") ? reply.get("result").getAsString() : I18n.t("session.err.unknown"));
        List<KeyDiff> diffs = new ArrayList<>();
        if (success && !request.live && reply.has("db") && reply.get("db").isJsonObject()) {
            JsonObject after = reply.getAsJsonObject("db");
            for (var entry : request.db.entrySet()) {
                String k = entry.getKey();
                JsonObject before = JSON.toJsonTree(entry.getValue()).getAsJsonObject();
                JsonObject next = after.getAsJsonObject(k);
                if (next == null || before.equals(next)) continue;
                List<FieldDiff> changes = new ArrayList<>();
                addDiff(changes, "TTL (ms)", before.get("ttl"), next.get("ttl"));
                addDiff(changes, "String", before.get("value"), next.get("value"));
                JsonObject a = before.getAsJsonObject("fields"), b = next.getAsJsonObject("fields");
                Set<String> fieldNames = new TreeSet<>(a.keySet());
                fieldNames.addAll(b.keySet());
                for (String name : fieldNames) addDiff(changes, name, a.get(name), b.get(name));
                if (changes.isEmpty()) continue;
                boolean existedBefore = before.has("ttl") && before.get("ttl").getAsLong() != -2;
                boolean existsAfter = next.has("ttl") && next.get("ttl").getAsLong() != -2;
                FieldDiff.Kind keyKind = !existedBefore && existsAfter ? FieldDiff.Kind.ADDED
                        : existedBefore && !existsAfter ? FieldDiff.Kind.REMOVED : FieldDiff.Kind.MODIFIED;
                String type = next.has("type") && !next.get("type").isJsonNull() && !"none".equals(next.get("type").getAsString())
                        ? next.get("type").getAsString().toUpperCase(Locale.ROOT)
                        : (!b.isEmpty() || !a.isEmpty() ? "HASH" : "STRING");
                diffs.add(new KeyDiff(k, type, keyKind, List.copyOf(changes)));
            }
        }
        String logsJson = "";
        int logCount = 0;
        if (reply.has("logs") && reply.get("logs").isJsonArray()) {
            JsonArray arr = reply.getAsJsonArray("logs");
            logCount = arr.size();
            if (logCount > 0) logsJson = PRETTY.toJson(arr);
        }
        String raw = sourceName + (request.live ? I18n.t("session.report.liveTag") : I18n.t("session.report.localTag", hits, request.db.size())) + report(request, reply);
        return new Report(success, request.live, sourceName, elapsedMs, hits, request.db.size(), writes,
                returnValue, error, List.copyOf(diffs), logsJson, logCount, raw);
    }

    private static void addDiff(List<FieldDiff> out, String field, JsonElement a, JsonElement b) {
        boolean missingA = a == null || a.isJsonNull();
        boolean missingB = b == null || b.isJsonNull();
        if ((missingA && missingB) || Objects.equals(a, b) || out.size() >= 500) return;
        FieldDiff.Kind kind = missingA ? FieldDiff.Kind.ADDED : missingB ? FieldDiff.Kind.REMOVED : FieldDiff.Kind.MODIFIED;
        out.add(new FieldDiff(field, missingA ? "∅" : a.toString(), missingB ? "∅" : b.toString(), kind));
    }

    static String report(Request request,JsonObject reply) {
        if(request.live) return I18n.t("session.report.liveHeader")+
                (reply.get("success").getAsBoolean()?I18n.t("session.report.returnValue")+"\n"+JSON.toJson(reply.get("result")):"Lua error\n"+reply.get("result").getAsString())+
                "\n\n"+I18n.t("session.report.remoteWrites")+"\n"+reply.get("writes")+"\n\n"+I18n.t("session.report.logs")+"\n"+PRETTY.toJson(reply.get("logs"));
        if(!reply.get("success").getAsBoolean()) return "Lua error\n"+reply.get("result").getAsString();
        StringBuilder out=new StringBuilder(I18n.t("session.report.returnValue")).append('\n').append(JSON.toJson(reply.get("result")))
                .append("\n\n").append(I18n.t("session.report.localWrites")).append(reply.get("writes")).append("\n");
        JsonObject after=reply.getAsJsonObject("db");
        for(var entry:request.db.entrySet()) {
            String k=entry.getKey();
            JsonObject before=JSON.toJsonTree(entry.getValue()).getAsJsonObject(), next=after.getAsJsonObject(k);
            if(next==null || before.equals(next)) continue;
            out.append("\n").append(k).append("\n");
            diff(out,"TTL (ms)",before.get("ttl"),next.get("ttl"));
            diff(out,"String",before.get("value"),next.get("value"));
            JsonObject a=before.getAsJsonObject("fields"), b=next.getAsJsonObject("fields");
            Set<String> fields=new TreeSet<>(a.keySet());fields.addAll(b.keySet());
            for(String name:fields) diff(out,name,a.get(name),b.get(name));
        }
        if(reply.get("logs").isJsonArray()) out.append("\n").append(I18n.t("session.report.logs")).append('\n').append(PRETTY.toJson(reply.get("logs")));
        return out.toString();
    }
    static void diff(StringBuilder out,String field,JsonElement a,JsonElement b) {
        if(!Objects.equals(a,b) && out.length()<200_000)
            out.append("  ").append(field).append("   ").append(a==null?"∅":a).append("  →  ").append(b==null?"∅":b).append('\n');
    }
}


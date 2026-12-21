package dev.luasnapshot;

import com.google.gson.*;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.*;
import java.util.stream.Stream;

record Schema(Path root, String script, String title, List<String> keys, List<String> args,
              List<Field> fields, boolean dynamic) {
    record Field(String name, String label, String hint, String value, int scale, Map<String,String> options) {}
    record Input(String script, List<String> keys, List<String> argv) {
        Input {
            if (keys == null || argv == null || keys.size()>32 || argv.size()>4096)
                throw new IllegalArgumentException(I18n.t("schema.err.limits"));
            keys = List.copyOf(keys);
            argv = List.copyOf(argv);
        }
        void validate() {
            if (keys.stream().anyMatch(k -> k.isBlank() || k.length()>2048))
                throw new IllegalArgumentException(I18n.t("schema.err.keyLen"));
        }
        static Input fromJson(String json,String script) {
            JsonObject raw = JsonParser.parseString(json).getAsJsonObject();
            return new Input(script,strings(raw,"keys"),strings(raw,"argv"));
        }
        static List<String> strings(JsonObject o,String key) {
            List<String> list=new ArrayList<>();
            if (!o.has(key) || !o.get(key).isJsonArray()) throw new IllegalArgumentException(I18n.t("schema.err.missingArray", key));
            for (JsonElement v : o.getAsJsonArray(key)) {
                if (!v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString())
                    throw new IllegalArgumentException(I18n.t("schema.err.stringArray", key));
                list.add(v.getAsString());
            }
            return list;
        }
    }
    private static final Pattern SLOT = Pattern.compile("\\{([\\p{L}_][\\p{L}\\d_]*)}");
    private static final Pattern DECL = Pattern.compile("(?m)^\\h*(?:--\\h*)?(KEYS|ARGV)\\[(\\d+)]\\h*[=:：]\\h*([^\\r\\n]+)");
    private static final Pattern KEY = Pattern.compile("[\\w{}./-]+:[\\w{}:./\\-\\p{L}]+");
    private static final Pattern USE = Pattern.compile("\\b(KEYS|ARGV)\\[(\\d+)]");
    private static final Pattern ASSIGN = Pattern.compile("\\blocal\\s+(\\w+)\\s*=\\s*(?:(?:tonumber|tostring)\\s*\\(\\s*)?(KEYS|ARGV)\\s*\\[\\s*(\\d+)\\s*]");
    private static final Set<String> SKIP = Set.of(".git",".gradle",".idea","node_modules","out","target","build","dist","vendor");
    private static JsonObject child(JsonObject obj,String key) {
        return obj.has(key) ? obj.getAsJsonObject(key) : new JsonObject();
    }
    private static String get(JsonObject obj,String key,String fallback) {
        return obj.has(key) ? obj.get(key).getAsString() : fallback;
    }
    private static final String SETTINGS = "lua-snapshot.json";
    private record Scope(Path root, JsonObject config, boolean discover) {}

    private static Scope configured(Path base,Path settings) throws IOException {
        if (!settings.toRealPath().startsWith(base)) throw new IOException(I18n.t("schema.err.cfgScope", settings));
        JsonObject cfg;
        try {
            cfg=JsonParser.parseString(Files.readString(settings)).getAsJsonObject();
        } catch (JsonParseException | IllegalStateException e) {
            throw new IOException(I18n.t("schema.err.cfgParse", settings),e);
        }
        Path root=base.resolve(get(cfg,"root",".")).toRealPath();
        if (!root.startsWith(base) || !Files.isDirectory(root))
            throw new IOException(I18n.t("schema.err.rootScope", base, settings));
        return new Scope(root,cfg,false);
    }

    static List<Schema> scan(Path project) throws IOException {
        Path base = project.toRealPath();
        Path privateFile = base.resolve(".idea").resolve(SETTINGS);
        Scope scope = Files.isRegularFile(privateFile) ? configured(base,privateFile)
                : new Scope(base,new JsonObject(),true);
        List<Schema> found=new ArrayList<>();
        collect(scope,scope.root(),found,0);
        found.sort(Comparator.comparing(s -> s.root().resolve(s.script())));
        return found;
    }
    private static void collect(Scope scope,Path dir,List<Schema> found,int depth) throws IOException {
        if (depth>22 || found.size()>=500 || Thread.currentThread().isInterrupted()) return;
        // 每条目录分支采用遇到的第一份配置。已配置的目录不再向下查找配置。
        Path settings=dir.resolve(SETTINGS);
        if(!Files.isRegularFile(settings,LinkOption.NOFOLLOW_LINKS)) settings=dir.resolve("config").resolve(SETTINGS);
        if (scope.discover() && Files.isRegularFile(settings,LinkOption.NOFOLLOW_LINKS)) {
            // config 子目录只存配置。root 和脚本路径仍以其上一级目录为基准。
            scope=configured(dir,settings);
            dir=scope.root();
        }
        Path root=scope.root();
        JsonObject cfg=scope.config();
        try (Stream<Path> files=Files.list(dir)) {
            for (Path p : files.toList()) {
                String name = p.getFileName().toString();
                if (Files.isSymbolicLink(p) || SKIP.contains(name) || name.startsWith(".")) continue;
                if (Files.isDirectory(p)) { collect(scope,p,found,depth+1); continue; }
                if (!name.endsWith(".lua") || !Files.isRegularFile(p) || Files.size(p)>1024*1024) continue;
                String path=root.relativize(p).toString().replace('\\','/');
                String source=Files.readString(p);
                if (!source.contains("KEYS") && !source.contains("ARGV") && !source.contains("redis.call")
                        && !child(cfg,"scripts").has(path)) continue;
                if (get(child(child(cfg,"scripts"),path),"hidden","false").equals("true")) continue;
                found.add(parse(root,path,source,cfg));
                if (found.size()>=500) break;
            }
        }
    }
    static Schema parse(Path root,String path,String source,JsonObject cfg) {
        JsonObject script=child(child(cfg,"scripts"),path);
        TreeMap<Integer,String> ks = new TreeMap<>(), av = new TreeMap<>();
        Map<String,String> hints=new HashMap<>();
        Matcher m=DECL.matcher(source);
        while (m.find()) {
            int i=Integer.parseInt(m.group(2));
            String spec=m.group(3).strip();
            if (m.group(1).equals("KEYS")) {
                Matcher key=KEY.matcher(spec);
                ks.putIfAbsent(i,key.find()?key.group():"{key"+i+"}");
                hints.put("key"+i,spec);
            } else {
                Matcher name=Pattern.compile("^([a-zA-Z_]\\w*)\\b").matcher(spec);
                String n=name.find()?name.group():"arg"+i;
                if (av.containsValue(n)) n="arg"+i;
                av.putIfAbsent(i,n);
                hints.put(n,spec.startsWith(n)?spec.substring(n.length()).strip():spec);
            }
        }
        String code=source.replaceAll("(?s)--\\[\\[.*?]]","").replaceAll("(?m)--.*$","");
        Matcher assignments=ASSIGN.matcher(code);
        while (assignments.find()) {
            String name=assignments.group(1);
            int i=Integer.parseInt(assignments.group(3));
            if(assignments.group(2).equals("KEYS")) {
                ks.putIfAbsent(i,"{key"+i+"}");
                hints.putIfAbsent("key"+i,name);
            } else if (!av.containsValue(name)) {
                av.putIfAbsent(i,name);
            }
        }
        Matcher uses=USE.matcher(code);
        while (uses.find()) {
            int i=Integer.parseInt(uses.group(2));
            if (uses.group(1).equals("KEYS")) ks.putIfAbsent(i,"{key"+i+"}");
            else av.putIfAbsent(i,"arg"+i);
        }
        boolean dynamic=Pattern.compile("(?:KEYS|ARGV)\\[\\s*[^0-9\\s]|#(?:KEYS|ARGV)\\b").matcher(code).find();
        List<String> keys=script.has("keys")?Input.strings(script,"keys"):ordered(ks,true);
        List<String> args=script.has("argv")?Input.strings(script,"argv"):ordered(av,false);
        Set<String> names = new LinkedHashSet<>();
        for (String k : keys) {
            Matcher slot=SLOT.matcher(k);
            while(slot.find()) names.add(slot.group(1));
        }
        names.addAll(args);
        List<Field> fields=new ArrayList<>();
        for(String n:names) {
            JsonObject opt=child(child(cfg,"fields"),n).deepCopy();
            child(child(script,"fields"),n).entrySet().forEach(e->opt.add(e.getKey(),e.getValue()));
            Map<String,String> choices=new LinkedHashMap<>();
            child(opt,"options").entrySet().forEach(e->choices.put(e.getKey(),e.getValue().getAsString()));
            int scale=Integer.parseInt(get(opt,"scale","0"));
            if(scale<0 || scale>12) throw new IllegalArgumentException(I18n.t("schema.err.scaleRange"));
            fields.add(new Field(n,get(opt,"label",n),get(opt,"hint",hints.getOrDefault(n,"")),
                    get(opt,"default",""),scale,choices));
        }
        Matcher title=Pattern.compile("(?m)^--\\h*@title\\h+(.+)$").matcher(source);
        return new Schema(root,path,get(script,"title",title.find()?title.group(1):""),keys,args,fields,dynamic);
    }
    static List<String> ordered(TreeMap<Integer,String> map,boolean key) {
        if (map.isEmpty()) return List.of();
        if (map.lastKey()>(key?32:256)) throw new IllegalArgumentException(I18n.t("schema.err.indexTooLarge"));
        for(int i=1;i<map.lastKey();i++) map.putIfAbsent(i,key?"{key"+i+"}":"arg"+i);
        return List.copyOf(map.values());
    }
    Input build(Map<String,String> data,boolean validate) {
        var now=ZonedDateTime.now();
        var end=now.with(LocalTime.of(23,59,59));
        Map<String,String> resolved=new HashMap<>();
        for(Field f:fields) {
            String v=data.getOrDefault(f.name,f.value);
            if (v.equals(f.value)) v=switch(v) {
                case "@secondsToMidnight" -> Long.toString(Math.max(1,end.toEpochSecond()-now.toEpochSecond()));
                case "@endOfDayMs" -> Long.toString(end.toInstant().toEpochMilli());
                case "@time" -> now.format(DateTimeFormatter.ofPattern("HH:mm:ss"));
                default -> v;
            };
            if (f.scale>0 && !v.isEmpty()) {
                if (!v.matches("-?\\d{1,30}(?:\\.\\d{1,"+f.scale+"})?")) throw new IllegalArgumentException(I18n.t("schema.err.decimalPlaces", f.label, f.scale));
                v=new BigDecimal(v).movePointRight(f.scale).toBigIntegerExact().toString();
            }
            resolved.put(f.name,v);
        }
        List<String> actualKeys=new ArrayList<>();
        for(String k:keys) actualKeys.add(SLOT.matcher(k).replaceAll(m->{
            String v=resolved.get(m.group(1));
            if (validate && v.isBlank()) throw new IllegalArgumentException(I18n.t("schema.err.required", m.group(1)));
            return Matcher.quoteReplacement(v.isEmpty()?m.group():v);
        }));
        Input input=new Input(script,actualKeys,args.stream().map(resolved::get).toList());
        if(validate) input.validate();
        return input;
    }
    @Override public String toString() { return script.substring(script.lastIndexOf('/')+1); }
}


package dev.luasnapshot;

import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

public final class Checks {
    static Path runtime;
    public static void main(String[] args) throws Exception {
        runtime=Path.of(args[0]);
        ProfilesChecks.main(new String[0]);
        List<Schema> schemas=Schema.scan(Path.of("examples"));
        assert schemas.size()==2;
        var cart=schemas.getFirst();
        assert cart.title().startsWith("Cart");
        var input=cart.build(Map.of(),true);
        assert input.keys().equals(List.of("cart:guest"));
        assert input.argv().equals(List.of("tea","2","600"));
        assert input.equals(Schema.Input.fromJson(Session.JSON.toJson(input),cart.script()));
        var req=Session.prepare(cart,input,Snapshots.empty(input.keys()),List.of());
        var reply=execute(req);
        assert reply.get("result").toString().equals("[0,2]"):reply;
        assert Session.report(req,reply).contains("tea");
        System.out.println("Offline Hash + Lua + diff OK");
        var counter=schemas.getLast();
        var ci=counter.build(Map.of(),true);
        assert execute(Session.prepare(counter,ci,Snapshots.empty(ci.keys()),List.of())).get("result").getAsInt()==1;
        JsonObject cfg=JsonParser.parseString("{\"fields\":{\"price\":{\"scale\":4}}}").getAsJsonObject();
        Schema s=Schema.parse(Path.of("."),"test.lua","-- KEYS[1] = demo:{1}:{id}\n-- ARGV[1] = price\n-- ARGV[2] = id",cfg);
        var params=s.build(Map.of("price","1.2345","id","998877665544332211"),true);
        assert params.argv().equals(List.of("12345","998877665544332211"));
        assert params.keys().getFirst().equals("demo:{1}:998877665544332211");
        try {Schema.Input.fromJson("{\"keys\":[],\"argv\":[123]}","test"); throw new AssertionError();}
        catch(IllegalArgumentException expected) {}
        System.out.println("String, template binding, price and JSON validation OK");
        checkRedis(cart,input);
        checkRedirect();
        ClusterAliasChecks.main(new String[0]);
        checkModules(runtime);
        checkConfigDiscovery();
        NestedConfigChecks.main(new String[0]);
        LiveChecks.check(runtime);
        checkI18n();
        if(args.length>1 && !args[1].isBlank()){
            var external=Schema.scan(Path.of(args[1]));
            int count=0;
            for(var schema:external) {
                Map<String,String> values=new HashMap<>();
                for(var f:schema.fields()) if(f.value().isEmpty()) values.put(f.name(),f.options().isEmpty()?"1":f.options().keySet().iterator().next());
                var in=schema.build(values,false);
                Session.prepare(schema,in,Snapshots.empty(in.keys()),List.of());
                if(!schema.title().isEmpty()) count++;
            }
            System.out.println("External project scan: "+external.size()+" scripts, "+count+" titled");
        }
    }
    static void checkConfigDiscovery() throws Exception {
        Path project=Files.createTempDirectory("lua-config-").toRealPath();
        Path a=Files.createDirectories(project.resolve("orders/src/main/resources/lua"));
        Path b=Files.createDirectories(project.resolve("billing/scripts"));
        Path idea=Files.createDirectories(project.resolve(".idea"));
        try {
            for(Path dir:List.of(a,b)) Files.writeString(dir.resolve("check.lua"),"return ARGV[1]");
            Files.writeString(a.resolve("lua-snapshot.json"),"""
                    {"scripts":{"check.lua":{"title":"Orders","argv":["qty"]}},"fields":{"qty":{"default":"20"}}}
                    """);
            Files.writeString(b.getParent().resolve("lua-snapshot.json"),"""
                    {"root":"scripts","scripts":{"check.lua":{"title":"Billing"}}}
                    """);
            Files.writeString(project.resolve("other.lua"),"return KEYS[1]");
            var all=Schema.scan(project);
            assert all.size()==3;
            var orders=all.stream().filter(s->s.root().equals(a)).findFirst().orElseThrow();
            assert orders.title().equals("Orders") && orders.script().equals("check.lua");
            assert orders.build(Map.of(),true).argv().equals(List.of("20"));
            assert Schema.scan(a).getFirst().equals(orders);
            assert all.stream().anyMatch(s->s.root().equals(b) && s.title().equals("Billing"));
            assert all.stream().anyMatch(s->s.script().equals("other.lua") && s.title().isEmpty());
            Files.writeString(project.resolve("lua-snapshot.json"),"""
                    {"root":"billing/scripts","scripts":{"check.lua":{"title":"Project"}}}
                    """);
            assert Schema.scan(project).getFirst().title().equals("Project");
            Files.writeString(idea.resolve("lua-snapshot.json"),"""
                    {"root":"billing/scripts","scripts":{"check.lua":{"title":"Private"}}}
                    """);
            assert Schema.scan(project).getFirst().title().equals("Private");
            Files.delete(idea.resolve("lua-snapshot.json"));
            Files.delete(project.resolve("lua-snapshot.json"));
            Files.writeString(a.resolve("lua-snapshot.json"),"{\"root\":\"..\"}");
            try {Schema.scan(project);throw new AssertionError("accepted root escape");}
            catch(IOException expected){assert expected.getMessage().contains("lua-snapshot.json");}
            System.out.println("Directory config discovery, sibling isolation, priority and root scope OK");
        } finally {
            try(var paths=Files.walk(project)) {
                for(Path p:paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
    }
    static void checkRedirect() throws Exception {
        try (var seed=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"));
             var other=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))) {
            var responder=CompletableFuture.runAsync(()->{
                try(Socket s=seed.accept()) {
                    s.setSoTimeout(4000);
                    var in=new BufferedReader(new InputStreamReader(s.getInputStream()));
                    assert read(in).equals("PING");
                    s.getOutputStream().write("+PONG\r\n".getBytes());
                    assert read(in).equals("TYPE example");
                    s.getOutputStream().write(("-MOVED 20 127.0.0.1:"+other.getLocalPort()+"\r\n").getBytes());
                }catch(Exception e){throw new RuntimeException(e);}
            });
            var profile=new Snapshots.Profile("127.0.0.1:"+seed.getLocalPort(),"",true,false);
            try { Snapshots.read(profile,null,List.of("example"));throw new AssertionError(); }
            catch(IOException expected){assert expected.getMessage().contains("master node") || expected.getMessage().contains("主节点"):expected.getMessage();}
            responder.get(5,TimeUnit.SECONDS);
            other.setSoTimeout(200);
            try(var unexpected=other.accept()){throw new AssertionError("connected to unlisted address");}
            catch(SocketTimeoutException expected){}
        }
        System.out.println("Unlisted cluster redirect rejected OK");
    }
    static void checkI18n() {
        assert I18n.preference() == I18n.Lang.EN : "Default language must be EN";
        assert !I18n.isChinese();
        Set<String> en = I18n.englishKeys();
        Set<String> zh = I18n.chineseKeys();
        assert !en.isEmpty() && en.equals(zh) : "EN/ZH key mismatch: enOnly=" + diffKeys(en, zh) + " zhOnly=" + diffKeys(zh, en);
        assert I18n.t("tab.params").equals("Params");
        I18n.setPreference(I18n.Lang.ZH);
        try {
            assert I18n.isChinese();
            assert I18n.t("tab.params").equals("参数");
            assert I18n.t("redis.err.redirectUnlisted", "127.0.0.1:6379").contains("主节点");
        } finally {
            I18n.setPreference(I18n.Lang.EN);
        }
        assert I18n.t("redis.err.redirectUnlisted", "127.0.0.1:6379").contains("master node");
        System.out.println("I18n default EN, ZH switch, and " + en.size() + " key parity OK");
    }
    private static Set<String> diffKeys(Set<String> a, Set<String> b) {
        Set<String> diff = new TreeSet<>(a);
        diff.removeAll(b);
        return diff;
    }
    static void checkModules(Path runtime) throws Exception {
        var dir=Files.createTempDirectory("lua-test-");
        Path unit=dir.resolve("shared.lua"), script=dir.resolve("entry.lua");
        try {
            Files.writeString(unit,"return function(k) return redis.call('HGET',k,'name') end");
            Files.writeString(script,"""
                local get = require('shared')
                local count = tonumber(ARGV[1])
                local key = KEYS[1]
                assert(io == nil and os == nil and package == nil and debug == nil)
                assert(redis.pcall('EVAL',key,'return 0').err)
                assert(redis.pcall('GET','missing').err)
                assert(redis.call('HSET',key,'name','abc','qty',count) == 2)
                assert(redis.call('HSETNX',key,'qty','8')==0)
                assert(redis.call('HINCRBY',key,'qty','-1')==1)
                assert(redis.call('EXPIRE',key,60)==1 and redis.call('TTL',key)==60)
                assert(redis.call('HSCAN',key,'0','MATCH','na*','COUNT',10)[2][2]=='abc')
                local name = get(key)
                assert(redis.call('HDEL',key,'name','qty')==2 and redis.call('EXISTS',key)==0)
                assert(redis.call('SET',key,'40','NX','PX',2000).ok=='OK')
                assert(redis.call('INCRBY',key,'2')==42 and redis.call('GET',key)=='42')
                return name
                """);
            var sc=Schema.scan(dir).stream().filter(it->it.script().equals("entry.lua")).findFirst().orElseThrow();
            var args=sc.build(Map.of("key1","k","count","2"),true);
            assert execute(Session.prepare(sc,args,Snapshots.empty(args.keys()),List.of())).get("result").getAsString().equals("abc");
            System.out.println("Module resolution, inferred args, local Redis commands, no remote fallback OK");
        } finally { Files.deleteIfExists(unit);Files.deleteIfExists(script);Files.deleteIfExists(dir); }
    }

    static JsonObject execute(Session.Request req) throws Exception {
        try(Session session=new Session()){
            session.start(runtime.resolve("lua.exe"),runtime.resolve("launch.lua"));
            JsonObject result=session.exchange(req,false);
            assert result.get("success").getAsBoolean():result;
            return result;
        }
    }
    static String read(BufferedReader in) throws Exception {
        int argc=Integer.parseInt(in.readLine().substring(1));
        List<String> parts=new ArrayList<>();
        for(int i=0;i<argc;i++){in.readLine();parts.add(in.readLine());}
        return String.join(" ",parts);
    }
    // The fake server rejects additional commands. It never has real credentials.
    static void checkRedis(Schema cart, Schema.Input input) throws Exception {
        try(ServerSocket fake=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))) {
            var server=CompletableFuture.runAsync(()->{
                try(Socket s=fake.accept()){
                    s.setSoTimeout(5000);
                    var reader=new BufferedReader(new InputStreamReader(s.getInputStream()));
                    String[][] sequence={{"PING","+PONG"},{"TYPE cart:guest","+hash"},{"HLEN cart:guest",":1"},
                            {"HGETALL cart:guest","*2\r\n$3\r\ntea\r\n$1\r\n5"},{"PTTL cart:guest",":-1"},
                            {"TYPE visits:home","+string"},{"GET visits:home","$2\r\n15"},{"PTTL visits:home",":-1"}};
                    for(var pair:sequence) {
                        String cmd=read(reader);
                        if(!cmd.equals(pair[0])) throw new AssertionError(cmd);
                        s.getOutputStream().write((pair[1]+"\r\n").getBytes());
                    }
                    assert reader.read()==-1;
                }catch(Exception ex){throw new RuntimeException(ex);}
            });
            var profile=new Snapshots.Profile("127.0.0.1:"+fake.getLocalPort(),"",false,false);
            var db=Snapshots.read(profile,null,List.of("cart:guest","visits:home"));
            server.get(8,TimeUnit.SECONDS);
            var req=Session.prepare(cart,input,db,List.of());
            assert execute(req).get("result").toString().equals("[5,7]");
            assert db.get("cart:guest").fields().get("tea").equals("5");
            assert db.get("visits:home").value().equals("15");
            System.out.println("Read-only RESP transcript, close before execution, isolated mutation OK");
        }
    }
}

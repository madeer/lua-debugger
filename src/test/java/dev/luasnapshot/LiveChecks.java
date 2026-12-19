package dev.luasnapshot;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

final class LiveChecks {
    static void check(Path runtime) throws Exception {
        Path root=Files.createTempDirectory("lua-live-check-");
        var values=new ConcurrentHashMap<String,String>();
        var sent=new CopyOnWriteArrayList<String>();
        var writes=new AtomicInteger();
        try(ServerSocket fake=new ServerSocket(0,1,InetAddress.getLoopbackAddress())) {
            var server=CompletableFuture.runAsync(()->{
                try {
                    for(int run=0;run<2;run++) try(Socket socket=fake.accept()) {
                        socket.setSoTimeout(12000);
                        var reader=new BufferedReader(new InputStreamReader(socket.getInputStream(),java.nio.charset.StandardCharsets.UTF_8));
                        for(;;) {
                            String line=reader.readLine();
                            if(line==null) break;
                            int count=Integer.parseInt(line.substring(1));
                            List<String> args=new ArrayList<>();
                            for(int i=0;i<count;i++){reader.readLine();args.add(reader.readLine());}
                            sent.add(String.join(" ",args));
                            String response=switch(args.getFirst()) {
                                case "PING" -> "+PONG\r\n";
                                case "GET" -> values.containsKey(args.get(1))?
                                        "$"+values.get(args.get(1)).length()+"\r\n"+values.get(args.get(1))+"\r\n":"$-1\r\n";
                                case "SET" -> {values.put(args.get(1),args.get(2));writes.incrementAndGet();yield "+OK\r\n";}
                                default -> throw new AssertionError(args);
                            };
                            socket.getOutputStream().write(response.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        }
                    }
                }catch(Exception e){throw new CompletionException(e);}
            });
            String text="""
                    local k=KEYS[1]
                    assert(redis.call('GET',k)==false)
                    assert(redis.call('SET',k,'hello').ok=='OK')
                    assert(redis.call('GET',k)=='hello')
                    assert(redis.pcall('GET',KEYS[2])==false)
                    assert(redis.pcall('SET','undeclared','blocked').err)
                    assert(redis.pcall('FLUSHDB',k).err)
                    return 'remote-ok'
                    """;
            Files.writeString(root.resolve("check.lua"),text);
            var profile=new Snapshots.Profile("127.0.0.1:"+fake.getLocalPort(),"",false,false);
            for(int run=0;run<2;run++) {
                if(run==1) Files.writeString(root.resolve("check.lua"),"redis.call('SET',KEYS[1],'written-before-error')\nerror('intentional')");
                var schema=Schema.parse(root,"check.lua",Files.readString(root.resolve("check.lua")),new com.google.gson.JsonObject());
                var input=new Schema.Input("check.lua",List.of("key","missing"),List.of());
                var request=Session.prepare(schema,input,Snapshots.empty(input.keys()),List.of(),true);
                try(var remote=new Snapshots.Live(profile,null,input.keys());var session=new Session()) {
                    session.start(runtime.resolve("lua.exe"),runtime.resolve("launch.lua"));
                    var reply=session.exchange(request,false,remote);
                    if(run==0) {
                        if(!reply.get("success").getAsBoolean() || !reply.get("result").getAsString().equals("remote-ok"))
                            throw new AssertionError(reply);
                    } else if(reply.get("success").getAsBoolean()) throw new AssertionError(reply);
                }
            }
            server.get(12,TimeUnit.SECONDS);
            if(writes.get()!=2||!values.get("key").equals("written-before-error")
                    ||sent.stream().anyMatch(s->s.contains("FLUSHDB")||s.contains("undeclared")))
                throw new AssertionError(sent);
            System.out.println("Real-mode RESP bridge, read-your-writes, pcall nil, declared keys and partial writes OK (fake Redis)");
        } finally {Files.deleteIfExists(root.resolve("check.lua"));Files.deleteIfExists(root);}
    }
}

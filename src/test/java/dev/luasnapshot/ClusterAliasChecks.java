package dev.luasnapshot;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

public final class ClusterAliasChecks {
    public static void main(String[] args) throws Exception {
        try(var seed=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"));
            var target=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))) {
            var server=CompletableFuture.runAsync(()->{
                try {
                    for(String command:List.of("TYPE example","HGET example field")){
                        try(Socket s=seed.accept()){
                            s.setSoTimeout(4000);
                            var in=new BufferedReader(new InputStreamReader(s.getInputStream()));
                            if(!Checks.read(in).equals("PING")) throw new AssertionError();
                            s.getOutputStream().write("+PONG\r\n".getBytes());
                            if(!Checks.read(in).equals(command)) throw new AssertionError();
                            s.getOutputStream().write(("-MOVED 20 127.0.0.1:"+target.getLocalPort()+"\r\n").getBytes());
                        }
                        try(Socket s=target.accept()){
                            s.setSoTimeout(4000);
                            var in=new BufferedReader(new InputStreamReader(s.getInputStream()));
                            if(!Checks.read(in).equals("PING")) throw new AssertionError();
                            s.getOutputStream().write("+PONG\r\n".getBytes());
                            if(!Checks.read(in).equals(command)) throw new AssertionError();
                            s.getOutputStream().write((command.startsWith("TYPE")?"+none\r\n":"$-1\r\n").getBytes());
                        }
                    }
                }catch(Exception ex){throw new CompletionException(ex);}
            });
            var p=new Snapshots.Profile("127.0.0.1:"+seed.getLocalPort()+",localhost:"+target.getLocalPort(),"",true,false);
            if(Snapshots.read(p,null,List.of("example")).get("example").ttl()!=-2) throw new AssertionError();
            try(var live=new Snapshots.Live(p,null,List.of("example"))){
                if(!Boolean.FALSE.equals(live.call(List.of("HGET","example","field")))) throw new AssertionError();
            }
            server.get(6,TimeUnit.SECONDS);
        }
        System.out.println("Snapshot and live Cluster MOVED IP matched configured hostname OK");
    }
}

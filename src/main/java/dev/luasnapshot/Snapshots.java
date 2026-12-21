package dev.luasnapshot;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.net.ssl.*;

final class Snapshots {
    record Value(long ttl, Map<String,String> fields, String value) {}
    record Profile(String nodes, String user, boolean cluster, boolean tls) {
        List<Node> endpoints() {
            if (nodes.isBlank()) throw new IllegalArgumentException(I18n.t("redis.err.noNodes"));
            List<Node> result = Arrays.stream(nodes.strip().split("[,，\\s]+")).map(Node::parse).distinct().toList();
            if (result.size()>16 || (!cluster && result.size()!=1))
                throw new IllegalArgumentException(I18n.t("redis.err.nodeCount"));
            return result;
        }
    }
    private record Node(String host, int port) {
        static Node parse(String s) {
            if (!s.matches("[\\w.-]+:\\d{1,5}")) throw new IllegalArgumentException(I18n.t("redis.err.nodeFormat"));
            int port = Integer.parseInt(s.substring(s.indexOf(':')+1));
            if (port<1 || port>65535) throw new IllegalArgumentException(I18n.t("redis.err.port"));
            return new Node(s.substring(0,s.indexOf(':')),port);
        }
    }

    static Map<String,Value> empty(List<String> keys) {
        Map<String,Value> db = new LinkedHashMap<>();
        for (String k : keys) db.put(k,new Value(-2,Map.of(),null));
        return db;
    }

    // 快照读取只使用这些命令。真实读写通过独立的 Live 入口验证命令和 Key。
    private enum Read { AUTH, PING, TYPE, GET, HLEN, HGETALL, PTTL }
    static final class Live implements AutoCloseable {
        private static final Set<String> COMMANDS=Set.of(
            "GET","SET","SETNX","INCR","DECR","INCRBY","DECRBY","HGET","HMGET","HSET","HMSET",
            "HSETNX","HINCRBY","HDEL","HGETALL","HKEYS","HVALS","HEXISTS","HLEN","HSCAN",
            "TYPE","DEL","EXISTS","TTL","PTTL","EXPIRE","PEXPIRE","EXPIREAT","PEXPIREAT","PERSIST");
        private final Profile profile;
        private final String password;
        private final Set<String> keys;
        private final Map<Node,Connection> active=new HashMap<>();
        Live(Profile profile,String password,List<String> keys) {
            this.profile=profile;this.password=password;this.keys=Set.copyOf(keys);
            profile.endpoints();
            if(this.keys.size()>32 || keys.stream().anyMatch(k->k.isBlank()||k.length()>2048))
                throw new IllegalArgumentException(I18n.t("redis.err.keyScope"));
        }
        Object call(List<String> args) throws IOException {
            if(args.size()<2 || args.size()>20002) throw new IOException(I18n.t("redis.err.argCount"));
            String cmd=args.getFirst().toUpperCase(Locale.ROOT);
            if(!COMMANDS.contains(cmd)) throw new IOException(I18n.t("redis.err.unsupportedCmd", cmd));
            int keyCount=cmd.equals("DEL")||cmd.equals("EXISTS")?args.size()-1:1;
            for(int i=1;i<=keyCount;i++) if(!keys.contains(args.get(i)))
                throw new IOException(I18n.t("redis.err.undeclaredKey"));
            var allowed=profile.endpoints();
            Node target=allowed.getFirst();
            for(int redirects=0;;redirects++) {
                Connection c=active.get(target);
                if(c==null) {
                    c=new Connection(target,profile.tls);
                    active.put(target,c);c.login(profile.user,password);
                }
                try {
                    c.budget=8*1024*1024;
                    c.sendCommand(cmd,args.subList(1,args.size()).toArray(String[]::new));
                    return c.response(0);
                } catch(Redirect move) {
                    target=redirectTarget(profile,allowed,move,redirects);
                }
                // 网络异常不重试，写入可能已被 Redis 执行。
            }
        }
        public void close() { active.values().forEach(Connection::close); active.clear(); }
    }
    private static final class Redirect extends IOException {
        final Node node;
        Redirect(Node n) {super(I18n.t("redis.err.redirectUnlisted", n.host+":"+n.port));node=n;}
    }
    private static Node redirectTarget(Profile profile,List<Node> allowed,Redirect move,int redirects) throws IOException {
        String endpoint=move.node.host+":"+move.node.port;
        if(!profile.cluster) throw new IOException(I18n.t("redis.err.clusterDisabled", endpoint),move);
        if(redirects>=2) throw new IOException(I18n.t("redis.err.redirectLimit", endpoint),move);
        for(Node node:allowed)
            if(node.port==move.node.port && node.host.equalsIgnoreCase(move.node.host)) return node;
        for(Node node:allowed) {
            if(node.port!=move.node.port) continue;
            try {
                var addresses=Set.of(InetAddress.getAllByName(node.host));
                for(var address:InetAddress.getAllByName(move.node.host))
                    if(addresses.contains(address)) return node;
            }catch(UnknownHostException ignored){}
        }
        // 即使地址别名匹配，连接仍使用已配置的域名，保留 TLS 主机名验证与认证边界。
        throw move;
    }

    static void ping(Profile p, String password) throws IOException {
        for (Node node : p.endpoints()) {
            try (Connection c = new Connection(node, p.tls)) { c.login(p.user,password); }
        }
    }
    static Map<String,Value> read(Profile p, String password, List<String> keys) throws IOException {
        List<Node> allowed = p.endpoints();
        Map<Node,Connection> active = new HashMap<>();
        Map<String,Value> result = new LinkedHashMap<>();
        Node target = allowed.getFirst();
        try {
            for (String key : keys) {
                if (result.containsKey(key)) continue;
                if (key.isBlank() || key.length()>2048 || result.size()>=32)
                    throw new IOException(I18n.t("redis.err.keyScope"));
                for (int i=0;;i++) {
                    Connection c = active.get(target);
                    if (c==null) {
                        c = new Connection(target,p.tls);
                        active.put(target,c);
                        c.login(p.user,password);
                    }
                    try {
                        result.put(key,c.snapshot(key));
                        break;
                    } catch (Redirect move) {
                        target = redirectTarget(p,allowed,move,i);
                    }
                }
            }
            return result;
        } finally {
            for (Connection c : active.values()) c.close();
        }
    }

    private static final class Connection implements AutoCloseable {
        final Socket socket;
        final InputStream input;
        final OutputStream output;
        int budget = 8*1024*1024;
        Connection(Node node, boolean tls) throws IOException {
            socket = tls ? SSLSocketFactory.getDefault().createSocket() : new Socket();
            try {
                socket.connect(new InetSocketAddress(node.host,node.port),3500);
                socket.setSoTimeout(5500);
                if (socket instanceof SSLSocket ssl) {
                    SSLParameters params = ssl.getSSLParameters();
                    params.setEndpointIdentificationAlgorithm("HTTPS");
                    ssl.setSSLParameters(params);
                    ssl.startHandshake();
                }
                input = new BufferedInputStream(socket.getInputStream());
                output = new BufferedOutputStream(socket.getOutputStream());
            } catch (IOException ex) {close();throw ex;}
        }
        void login(String user,String password) throws IOException {
            if (password!=null && !password.isEmpty()) {
                if (user.isBlank()) call(Read.AUTH,password);
                else call(Read.AUTH,user,password);
            }
            if (!"PONG".equals(call(Read.PING))) throw new IOException(I18n.t("redis.err.pingFail"));
        }
        Value snapshot(String key) throws IOException {
            String type = call(Read.TYPE,key);
            if (type.equals("none")) return new Value(-2,Map.of(),null);
            if (type.equals("string")) {
                send(Read.GET,key);
                String data = bulk();
                long ttl = Long.parseLong(call(Read.PTTL,key));
                if (ttl==-2) throw new IOException(I18n.t("redis.err.keyExpired"));
                return new Value(ttl,Map.of(),data);
            }
            if (!type.equals("hash")) throw new IOException(I18n.t("redis.err.unsupportedType", type));
            int count = Integer.parseInt(call(Read.HLEN,key));
            if (count>10000) throw new IOException(I18n.t("redis.err.hashTooLarge"));
            Map<String,String> fields = new LinkedHashMap<>();
            if (count!=0) {
                send(Read.HGETALL,key);
                String line = line();
                if (!line.equals("*"+(count*2))) throw new IOException(I18n.t("redis.err.hashChanged"));
                for (int i=0;i<count;i++) fields.put(bulk(),bulk());
            }
            long ttl = Long.parseLong(call(Read.PTTL,key));
            if ((ttl==-2) != fields.isEmpty()) throw new IOException(I18n.t("redis.err.keyChanged"));
            return new Value(ttl,fields,null);
        }
        String bulk() throws IOException {
            String line = line();
            if (!line.startsWith("$")) throw new IOException(I18n.t("redis.err.bulkExpected"));
            int n = Integer.parseInt(line.substring(1));
            if (n<0 || (budget-=n)<0) throw new IOException(I18n.t("redis.err.snapshotLimit"));
            byte[] bytes = input.readNBytes(n);
            if (bytes.length!=n || input.read()!=13 || input.read()!=10) throw new EOFException(I18n.t("redis.err.incomplete"));
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        }
        String call(Read command,String... args) throws IOException {
            send(command,args);
            String response=line();
            if (!response.startsWith("+") && !response.startsWith(":")) throw new IOException(I18n.t("redis.err.respType"));
            return response.substring(1);
        }
        void send(Read command,String... args) throws IOException {
            sendCommand(command.name(),args);
        }
        void sendCommand(String cmd,String... args) throws IOException {
            ascii("*"+(args.length+1)+"\r\n$"+cmd.length()+"\r\n"+cmd+"\r\n");
            for (String arg:args) {
                byte[] bytes = arg.getBytes(StandardCharsets.UTF_8);
                ascii("$"+bytes.length+"\r\n");
                output.write(bytes);
                ascii("\r\n");
            }
            output.flush();
        }
        Object response(int depth) throws IOException {
            if(depth>8) throw new IOException(I18n.t("redis.err.respDepth"));
            String text=line();
            return switch(text.charAt(0)) {
                case '+' -> Map.of("ok",text.substring(1));
                case ':' -> Long.parseLong(text.substring(1));
                case '$' -> {
                    int n=Integer.parseInt(text.substring(1));
                    if(n==-1) yield false;
                    if(n<0 || (budget-=n)<0) throw new IOException(I18n.t("redis.err.respLimit"));
                    byte[] bytes=input.readNBytes(n);
                    if(bytes.length!=n||input.read()!=13||input.read()!=10) throw new EOFException(I18n.t("redis.err.incomplete"));
                    yield StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                }
                case '*' -> {
                    int count=Integer.parseInt(text.substring(1));
                    if(count==-1) yield false;
                    if(count<0||count>20000) throw new IOException(I18n.t("redis.err.arrayTooLarge"));
                    var list=new ArrayList<Object>();
                    for(int i=0;i<count;i++) list.add(response(depth+1));
                    yield list;
                }
                default -> throw new IOException(I18n.t("redis.err.respType"));
            };
        }
        void ascii(String s) throws IOException {output.write(s.getBytes(StandardCharsets.US_ASCII));}
        String line() throws IOException {
            StringBuilder b = new StringBuilder();
            while (true) {
                int ch=input.read();
                if (ch<0 || b.length()>2048) throw new IOException(I18n.t("redis.err.respInvalid"));
                if (ch==13) {
                    if (input.read()!=10) throw new IOException(I18n.t("redis.err.eol"));
                    break;
                }
                b.append((char)ch);
            }
            String s=b.toString();
            if (s.startsWith("-MOVED ")) throw new Redirect(Node.parse(s.substring(s.lastIndexOf(' ')+1)));
            if (s.startsWith("-")) {
                String code=s.split(" ",2)[0];
                throw new IOException(switch(code) {
                    case "-NOAUTH","-WRONGPASS" -> I18n.t("redis.err.auth");
                    case "-NOPERM" -> I18n.t("redis.err.noperm");
                    case "-WRONGTYPE" -> I18n.t("redis.err.wrongtype");
                    default -> I18n.t("redis.err.cmdFail");
                });
            }
            return s;
        }
        public void close() {try {socket.close();} catch (IOException ignored) {}}
    }
}


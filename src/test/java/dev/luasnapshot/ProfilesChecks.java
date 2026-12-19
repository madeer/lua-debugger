package dev.luasnapshot;

import com.google.gson.JsonParser;
import java.util.*;

/** 配置格式兼容已发布版本，必须能在 EmmyLua 带入的 Gson 2.8.6 上运行。 */
public final class ProfilesChecks {
    public static void main(String[] args) {
        String stored="""
                [{"name":"测试集群","profile":{"nodes":"localhost:6379,localhost:6380","user":"reader","cluster":true,"tls":true},"id":"keep-password-reference"},
                 {"name":"local","profile":{"nodes":"localhost:6379","user":"","cluster":false,"tls":false},"id":"local-id"}]
                """;
        var all=Profiles.decode(stored);
        var named=all.get("测试集群");
        if(all.size()!=2 || !named.id().equals("keep-password-reference")
                || !named.profile().nodes().equals("localhost:6379,localhost:6380")
                || !named.profile().user().equals("reader") || !named.profile().cluster() || !named.profile().tls())
            throw new AssertionError("已保存配置读取错误");
        var copy=Profiles.decode(Profiles.encode(all));
        if(!copy.equals(all)) throw new AssertionError("保存再读取改变配置");
        var json=JsonParser.parseString(Profiles.encode(all)).getAsJsonArray();
        if(json.size()!=2 || json.get(1).getAsJsonObject().has("password"))
            throw new AssertionError("持久化结构不兼容或写入密码");
        all.put("local",new Profiles.Named("local",new Snapshots.Profile("localhost:6381","",false,false),"local-id"));
        copy=Profiles.decode(Profiles.encode(all));
        if(!copy.get("local").id().equals("local-id") || !copy.get("local").profile().nodes().equals("localhost:6381"))
            throw new AssertionError("编辑配置改变密码关联或未更新节点");
        all.remove("local");
        if(Profiles.decode(Profiles.encode(all)).size()!=1 || !Profiles.decode("[]").isEmpty())
            throw new AssertionError("删除配置或空配置读取错误");
        System.out.println("Saved Redis profiles, edit/delete and password references OK; Gson "+com.google.gson.Gson.class.getProtectionDomain().getCodeSource().getLocation());
    }
}

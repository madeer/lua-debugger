package dev.luasnapshot;

import com.intellij.credentialStore.CredentialAttributes;
import com.intellij.ide.passwordSafe.PasswordSafe;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import com.google.gson.*;
import javax.swing.*;
import java.util.*;

final class Profiles {
    static final String OFFLINE="离线 · 空快照";
    private static final String KEY="dev.luasnapshot.profiles.v1";
    record Named(String name,Snapshots.Profile profile,String id) {
        private CredentialAttributes attributes(){return new CredentialAttributes("Lua Snapshot Redis/"+id);}
        String password(){return PasswordSafe.getInstance().getPassword(attributes());}
        void password(String pw){PasswordSafe.getInstance().setPassword(attributes(),pw);}
    }
    static Map<String,Named> read() {
        String text=PropertiesComponent.getInstance().getValue(KEY,"[]");
        return decode(text);
    }
    static void write(Map<String,Named> profiles) {
        PropertiesComponent.getInstance().setValue(KEY,encode(profiles));
    }
    // Gson 2.8.6 无法反射写入 record 的 final 字段。显式构造对象，沿用 v1 字段及密码关联 ID。
    static Map<String,Named> decode(String text) {
        Map<String,Named> all=new TreeMap<>();
        try {
            for(JsonElement item:JsonParser.parseString(text).getAsJsonArray()) {
                JsonObject n=item.getAsJsonObject(),p=n.getAsJsonObject("profile");
                var profile=new Snapshots.Profile(p.get("nodes").getAsString(),p.get("user").getAsString(),
                        p.get("cluster").getAsBoolean(),p.get("tls").getAsBoolean());
                var named=new Named(n.get("name").getAsString(),profile,n.get("id").getAsString());
                all.put(named.name,named);
            }
            return all;
        }catch(RuntimeException ex) {
            throw new IllegalArgumentException("无法读取本机 Redis 配置，原配置未修改",ex);
        }
    }
    static String encode(Map<String,Named> profiles) {
        JsonArray array=new JsonArray();
        for(Named n:profiles.values()) {
            JsonObject p=new JsonObject(),item=new JsonObject();
            p.addProperty("nodes",n.profile.nodes());
            p.addProperty("user",n.profile.user());
            p.addProperty("cluster",n.profile.cluster());
            p.addProperty("tls",n.profile.tls());
            item.addProperty("name",n.name);item.add("profile",p);item.addProperty("id",n.id);
            array.add(item);
        }
        return array.toString();
    }

    static final class Editor extends DialogWrapper {
        final JBTextField name=new JBTextField(30), nodes=new JBTextField(30), user=new JBTextField();
        final JPasswordField password=new JPasswordField();
        final JCheckBox cluster=new JCheckBox("Redis Cluster"),tls=new JCheckBox("TLS · 验证服务器证书");
        final JCheckBox clear=new JCheckBox("清除已保存的密码");
        final Named previous;
        Editor(Project project,Named previous) {
            super(project);
            this.previous=previous;
            setTitle(previous==null?"添加 Redis 连接":"编辑 Redis 连接");
            if(previous!=null) {
                name.setText(previous.name);
                name.setEditable(false);
                nodes.setText(previous.profile.nodes());
                user.setText(previous.profile.user());
                cluster.setSelected(previous.profile.cluster());
                tls.setSelected(previous.profile.tls());
            }
            clear.setVisible(previous!=null);
            nodes.getEmptyText().setText("localhost:6379");
            user.getEmptyText().setText("可选");
            setOKButtonText("保存");
            init();
        }
        @Override protected JComponent createCenterPanel() {
            return FormBuilder.createFormBuilder().addLabeledComponent("名称",name)
                    .addLabeledComponent("节点",nodes)
                    .addComponent(new JLabel("集群请列出全部主节点 host:port，用逗号分隔"))
                    .addComponent(cluster).addComponent(tls)
                    .addLabeledComponent("用户名",user).addLabeledComponent("密码",password)
                    .addComponent(new JLabel("密码保存在 IDEA Password Safe。编辑时留空沿用原密码。"))
                    .addComponent(clear).addSeparator()
                    .addComponent(new JLabel("建议使用只读账号。只有测试、运行和调试会访问 Redis。")).getPanel();
        }
        Named value(){
            String n=name.getText().strip();
            if(n.isEmpty() || n.equals(OFFLINE) || previous==null && read().containsKey(n))
                throw new IllegalArgumentException("连接名称为空或已存在");
            Snapshots.Profile p=new Snapshots.Profile(nodes.getText().strip(),user.getText().strip(),cluster.isSelected(),tls.isSelected());
            p.endpoints();
            return new Named(n,p,previous==null?UUID.randomUUID().toString():previous.id);
        }
        @Override protected void doOKAction(){
            try {
                Named current=value();
                if(previous!=null && !current.profile.equals(previous.profile) && !clear.isSelected() && password.getPassword().length==0) {
                    setErrorText("目标地址或认证配置已改变，请重新输入密码或勾选清除。");
                    return;
                }
                super.doOKAction();
            } catch(IllegalArgumentException e) {setErrorText(e.getMessage());}
        }
    }
}

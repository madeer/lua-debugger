package dev.luasnapshot;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.*;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.ui.components.*;
import com.intellij.util.ui.*;
import java.awt.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Consumer;
import javax.swing.*;
import javax.swing.event.*;

final class DebugPanel extends JPanel implements Disposable {
    final Project project;
    final JComboBox<Schema> scripts=new JComboBox<>();
    final JComboBox<String> connections=new JComboBox<>();
    enum Mode {
        OFFLINE("离线 · 空快照"), SNAPSHOT("Redis 快照 · 内存读写"), LIVE("真实 Redis · 远程读写");
        final String label;
        Mode(String label){this.label=label;}
        public String toString(){return label;}
    }
    final JComboBox<Mode> modes=new JComboBox<>(Mode.values());
    final JPanel fields=new JPanel(new GridBagLayout());
    final JLabel title=new JLabel(),status=new JLabel("正在读取脚本…");
    final JTextArea raw=area(),output=area();
    final JBTabbedPane tabs=new JBTabbedPane();
    final Map<String,JComponent> controls=new LinkedHashMap<>();
    final JCheckBox custom=new JCheckBox("手动编辑 JSON");
    final JButton run=button("运行",this::run), debug=button("Debug",()->execute(true)),stop=button("取消",this::cancel);
    final JPanel header=new JPanel(new GridBagLayout());
    final JBLabel hint=new JBLabel();
    final List<JComponent> locked=new ArrayList<>();
    volatile Session active;
    volatile boolean disposed;
    private volatile int epoch;
    private boolean rendering;
    private record Choice(String value,String label){public String toString(){return label+"  ·  "+value;}}
    private record Execution(String text,boolean success){}

    DebugPanel(Project project) {
        super(new BorderLayout(0,8));
        this.project=project;
        setBorder(JBUI.Borders.empty(10));
        add(header,BorderLayout.NORTH);
        JPanel connection=new JPanel(new GridLayout(1,4,4,0));
        connection.add(button("添加",()->edit(null)));
        connection.add(button("编辑",()->edit(selected())));
        connection.add(button("测试",this::test));
        connection.add(button("移除",this::remove));
        row(header,0,"执行模式",modes);
        row(header,1,"数据源",connections);
        full(header,2,connection,0);
        row(header,3,"脚本",scripts);
        JPanel nav=new JPanel(new GridLayout(1,4,4,0));
        nav.add(button("刷新",()->refresh(null)));
        nav.add(button("源码",this::open));
        nav.add(button("载入",()->file(true)));
        nav.add(button("另存",()->file(false)));
        full(header,4,nav,0);
        full(header,5,title,0);
        scripts.setMinimumSize(JBUI.size(100,28));
        scripts.setPreferredSize(JBUI.size(235,28));
        scripts.setMaximumRowCount(18);
        scripts.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list,Object v,int index,boolean sel,boolean focus) {
                return super.getListCellRendererComponent(list,v instanceof Schema s && index>=0?projectPath(s):v,index,sel,focus);
            }
        });
        selectProfile(Profiles.OFFLINE);
        scripts.addActionListener(e->{if(!rendering) showFields();});
        connections.addActionListener(e->profileChanged());
        modes.addActionListener(e->modeHint());
        tabs.addTab("参数",new JBScrollPane(fields));
        JPanel preview=new JPanel(new BorderLayout());
        preview.add(custom,BorderLayout.NORTH);
        preview.add(new JBScrollPane(raw));
        tabs.addTab("KEYS / ARGV",preview);
        output.setEditable(false);
        tabs.addTab("结果与变化",new JBScrollPane(output));
        add(tabs,BorderLayout.CENTER);
        custom.addActionListener(e->{raw.setEditable(custom.isSelected());if(!custom.isSelected()) updatePreview();});
        JPanel bottom=new JPanel(new BorderLayout(0,5)), actions=flow();
        run.setIcon(AllIcons.Actions.Execute);
        debug.setIcon(AllIcons.Actions.StartDebugger);
        actions.add(debug);actions.add(run);actions.add(stop);
        status.setForeground(UIUtil.getContextHelpForeground());
        bottom.add(actions,BorderLayout.NORTH);
        bottom.add(status,BorderLayout.SOUTH);
        add(bottom,BorderLayout.SOUTH);
        locked.addAll(List.of(scripts,connections,modes,custom,run,debug));
        for (Component component:nav.getComponents()) locked.add((JComponent)component);
        for (Component component:connection.getComponents()) locked.add((JComponent)component);
        busy(false);
    }
    void modeHint() {
        boolean live=modes.getSelectedItem()==Mode.LIVE;
        status.setText(live?"真实读写 · 写入立即生效，停止或异常不会回滚":
                modes.getSelectedItem()==Mode.OFFLINE?"离线执行 · 不连接 Redis":"读取 Redis 快照 · 所有修改仅在内存中");
        status.setForeground(live?new com.intellij.ui.JBColor(0xBD4438,0xF28B82):UIUtil.getContextHelpForeground());
        var s=selectedScript();
        if(s!=null) hint.setText("KEYS  "+s.keys().size()+"     ARGV  "+s.args().size()+"     ·     "+
                (live?"真实远程读写":s.dynamic()?"动态参数，请核对 JSON":"仅本地写入"));
    }
    static JPanel flow(){return new JPanel(new FlowLayout(FlowLayout.LEADING,3,1));}
    static JButton button(String name,Runnable task) {
        JButton b=new JButton(name);
        b.setMargin(JBUI.insets(3,5));
        b.addActionListener(e->task.run());
        return b;
    }
    static JTextArea area(){
        JTextArea a=new JTextArea(8,24);
        a.setBorder(JBUI.Borders.empty(9));
        a.setFont(new Font(Font.MONOSPACED,Font.PLAIN,13));
        return a;
    }
    static GridBagConstraints cell(int x,int y,double weight) {
        GridBagConstraints c=new GridBagConstraints();
        c.gridx=x;c.gridy=y;c.weightx=weight;c.anchor=GridBagConstraints.WEST;
        c.fill=GridBagConstraints.HORIZONTAL;c.insets=JBUI.insets(3,3);
        return c;
    }
    static void row(JPanel panel,int y,String label,Component control){
        panel.add(new JLabel(label),cell(0,y,0));
        panel.add(control,cell(1,y,1));
    }
    static void full(JPanel panel,int y,Component comp,int stretch){
        var c=cell(0,y,1);c.gridwidth=2;c.weighty=stretch;
        panel.add(comp,c);
    }
    Schema selectedScript(){return (Schema)scripts.getSelectedItem();}
    private String projectPath(Schema s) {
        String base=project.getBasePath();
        if(base==null)return s.script();
        return Path.of(base).relativize(s.root().resolve(s.script())).toString().replace('\\','/');
    }
    private int caseIndex(String name) {
        int match=-1;
        for(int i=0;i<scripts.getItemCount();i++) {
            Schema s=scripts.getItemAt(i);
            if(projectPath(s).equals(name)) return i;
            if(s.script().equals(name)) match=match==-1?i:-2;
        }
        if(match==-2) throw new IllegalArgumentException("有多个同名脚本，请在用例中填写相对项目目录的完整路径");
        if(match==-1) throw new IllegalArgumentException("项目中未找到用例对应的脚本");
        return match;
    }
    Profiles.Named selected(){
        Object item=connections.getSelectedItem();
        if(!(item instanceof String name) || Profiles.OFFLINE.equals(name)) return null;
        return Profiles.read().get(name);
    }
    void profileChanged() {
        if(selected()==null) modes.setSelectedItem(Mode.OFFLINE);
        else if(modes.getSelectedItem()==Mode.OFFLINE) modes.setSelectedItem(Mode.SNAPSHOT);
        modeHint();
    }
    void selectProfile(String name){
        var profiles=Profiles.read();
        var model=new DefaultComboBoxModel<String>();
        model.addElement(Profiles.OFFLINE);
        profiles.keySet().forEach(model::addElement);
        model.setSelectedItem(name!=null && profiles.containsKey(name)?name:Profiles.OFFLINE);
        // 在挂到界面前设置好完整模型及选中项，避免清空旧列表触发临时空选择。
        connections.setModel(model);
        profileChanged();
    }
    void busy(boolean b) {
        locked.forEach(c->c.setEnabled(!b));
        for(Component c:controls.values()) c.setEnabled(!b && !custom.isSelected());
        raw.setEditable(!b && custom.isSelected());
        stop.setEnabled(b);
        run.setEnabled(!b && selectedScript()!=null);
        debug.setEnabled(run.isEnabled());
    }

    void edit(Profiles.Named old) {
        var dialog=new Profiles.Editor(project,old);
        if (!dialog.showAndGet()) return;
        var n=dialog.value();
        String pass=new String(dialog.password.getPassword());
        boolean clear=dialog.clear.isSelected();
        dialog.password.setText("");
        work("保存连接…",()->{
            if(clear || !pass.isEmpty()) n.password(clear?null:pass);
            return n;
        },saved->{
            var all=Profiles.read();all.put(saved.name(),saved);Profiles.write(all);
            selectProfile(saved.name());status.setText("连接已保存 · 可点击测试");
        });
    }
    void remove(){
        var n=selected();if(n==null)return;
        if(Messages.showYesNoDialog(project,"移除本机连接和密码？",n.name(),Messages.getQuestionIcon())!=Messages.YES) return;
        work("移除连接…",()->{n.password(null);return n;},old->{
            var all=Profiles.read();all.remove(old.name());Profiles.write(all);selectProfile(Profiles.OFFLINE);
        });
    }
    void test(){
        var n=selected();
        if(n==null){status.setText("离线模式不需要连接，请先添加或选择连接");return;}
        work("测试连接…",()->{Snapshots.ping(n.profile(),n.password());return n.name();},
                name->status.setText("PING 成功 · "+name));
    }

    void refresh(Path chosen){
        if(project.getBasePath()==null)return;
        if(active!=null){status.setText("请先结束当前调试再切换脚本");return;}
        Path target=chosen!=null?chosen:selectedScript()==null?null:selectedScript().root().resolve(selectedScript().script());
        work("扫描项目 Lua 文件…",()->Schema.scan(Path.of(project.getBasePath())),all->{
            rendering=true;
            scripts.removeAllItems();
            all.forEach(scripts::addItem);
            Schema selected=null;
            for(Schema s:all) if(s.root().resolve(s.script()).equals(target)) selected=s;
            if(selected!=null)scripts.setSelectedItem(selected);
            rendering=false;
            showFields();
            if(chosen!=null && selected==null) status.setText("该文件不是已识别的 Redis 入口，请检查脚本目录和参数声明");
        });
    }
    void open(){
        Schema s=selectedScript();
        if(s==null)return;
        var vf=LocalFileSystem.getInstance().findFileByNioFile(s.root().resolve(s.script()));
        if(vf!=null) FileEditorManager.getInstance(project).openFile(vf,true);
    }
    void showFields(){
        rendering=true;
        fields.removeAll();controls.clear();
        custom.setSelected(false);raw.setEditable(false);raw.setText("");output.setText("");
        Schema s=selectedScript();
        if(s==null) {
            title.setText("未发现 Redis Lua 脚本");status.setText("打开包含 KEYS、ARGV 或 redis.call 的项目后刷新");
        } else {
            String caption = s.title().isBlank()?s.script():s.title();
            title.setText(caption.length()>42?"…"+caption.substring(caption.length()-41):caption);
            title.setToolTipText(projectPath(s));
            title.setBorder(JBUI.Borders.empty(5,0,1,0));
            int i=0;
            modeHint();
            hint.setForeground(UIUtil.getContextHelpForeground());
            full(fields,i++,hint,0);
            for(var f:s.fields()){
                JComponent control;
                if(!f.options().isEmpty()){
                    JComboBox<Choice> choices=new JComboBox<>();
                    f.options().forEach((k,v)->choices.addItem(new Choice(k,v)));
                    for(int j=0;j<choices.getItemCount();j++) if(choices.getItemAt(j).value.equals(f.value())) choices.setSelectedIndex(j);
                    choices.addActionListener(e->updatePreview());
                    control=choices;
                } else {
                    JBTextField text=new JBTextField(f.value(),13);
                    text.getEmptyText().setText(f.name());
                    text.getDocument().addDocumentListener(new DocumentListener(){
                        public void insertUpdate(DocumentEvent e){updatePreview();}
                        public void removeUpdate(DocumentEvent e){updatePreview();}
                        public void changedUpdate(DocumentEvent e){updatePreview();}
                    });
                    control=text;
                }
                control.setToolTipText(f.name()+"  "+f.hint());
                controls.put(f.name(),control);
                row(fields,i++,f.label()+(f.scale()>0?" ×10^"+f.scale():""),control);
                if(!f.hint().isBlank()) {
                    var desc=new JLabel(f.hint().length()>36?f.hint().substring(0,35)+"…":f.hint());
                    desc.setFont(JBUI.Fonts.smallFont());desc.setForeground(UIUtil.getContextHelpForeground());desc.setToolTipText(f.hint());
                    desc.setMinimumSize(JBUI.size(40,17));
                    fields.add(desc,cell(1,i++,1));
                }
            }
            full(fields,i,new JLabel(" "),1);
        }
        rendering=false;
        tabs.setSelectedIndex(0);
        fields.revalidate();fields.repaint();updatePreview();busy(false);
    }
    Schema.Input input(boolean check){
        Schema s=selectedScript();
        if(s==null) throw new IllegalArgumentException("请先选择脚本");
        if(custom.isSelected()) {
            Schema.Input args=Schema.Input.fromJson(raw.getText(),s.script());
            if(check) args.validate();
            return args;
        }
        Map<String,String> map=new LinkedHashMap<>();
        controls.forEach((n,c)->map.put(n,c instanceof JTextField t?t.getText():((Choice)((JComboBox<?>)c).getSelectedItem()).value));
        return s.build(map,check);
    }
    void updatePreview(){
        if(rendering || selectedScript()==null)return;
        for(JComponent c:controls.values()) c.setEnabled(!custom.isSelected());
        if(custom.isSelected()) {
            modeHint();
            if(modes.getSelectedItem()!=Mode.LIVE) status.setText("手动模式 · 使用 JSON 数组，取消勾选后恢复表单");
            return;
        }
        try {
            raw.setText(Session.PRETTY.toJson(input(false)));raw.setCaretPosition(0);
            modeHint();
        } catch(Exception ex){status.setText(ex.getMessage());raw.setText("");}
    }
    void file(boolean read){
        try {
            var chooser=new JFileChooser();
            if(read) {
                if(chooser.showOpenDialog(this)!=JFileChooser.APPROVE_OPTION)return;
                var path=chooser.getSelectedFile().toPath();
                if(Files.size(path)>2_000_000) throw new IllegalArgumentException("用例文件过大");
                String json=Files.readString(path);
                String script=com.google.gson.JsonParser.parseString(json).getAsJsonObject().get("script").getAsString();
                int i=caseIndex(script);
                var args=Schema.Input.fromJson(json,scripts.getItemAt(i).script());
                scripts.setSelectedIndex(i);custom.setSelected(true);raw.setEditable(true);
                raw.setText(Session.PRETTY.toJson(args));raw.setCaretPosition(0);tabs.setSelectedIndex(1);updatePreview();
            } else {
                Schema.Input args=input(true);
                String payload=Session.PRETTY.toJson(new Schema.Input(projectPath(selectedScript()),args.keys(),args.argv()));
                chooser.setSelectedFile(new java.io.File("case.local.json"));
                if(chooser.showSaveDialog(this)==JFileChooser.APPROVE_OPTION)
                    Files.writeString(chooser.getSelectedFile().toPath(),payload,StandardOpenOption.CREATE_NEW);
            }
        }catch(Exception e){error(e);}
    }
    void run(){execute(false);}
    void execute(boolean debugging){
        try {
            FileDocumentManager.getInstance().saveAllDocuments();
            Schema s=selectedScript();
            Schema.Input args=input(true);
            if(!custom.isSelected()) raw.setText(Session.PRETTY.toJson(args));
            var profile=selected();
            Mode mode=(Mode)modes.getSelectedItem();
            boolean live=mode==Mode.LIVE;
            if(mode!=Mode.OFFLINE && profile==null) throw new IllegalArgumentException("请先选择 Redis 连接");
            if(live && Messages.showYesNoDialog(project,
                    "连接 "+profile.name()+"\n地址 "+profile.profile().nodes()+"\n目标 KEYS\n"+
                    String.join("\n",args.keys())+
                    "\n\nLua 的读写将直接作用于 Redis。写入立即生效，停止和异常不会回滚。"+
                    "\n断点暂停期间其他客户端可以修改数据，整段脚本不具备原子性。",
                    "执行真实 Redis 读写", "执行真实读写", "取消",Messages.getWarningIcon())!=Messages.YES) return;
            var points=debugging?IdeaDebug.lines(project):List.<Session.Breakpoint>of();
            Path runtime=IdeaDebug.runtime();
            if(!Files.isRegularFile(runtime.resolve("lua.exe")) || !System.getProperty("os.name").startsWith("Windows"))
                throw new IllegalStateException("当前安装包需要 Windows x64");
            int ticket=epoch+1;
            work(live?"准备真实 Redis 读写…":mode==Mode.OFFLINE?"准备离线快照…":"只读获取 Redis 快照…",()->{
                var db=mode==Mode.SNAPSHOT?Snapshots.read(profile.profile(),profile.password(),args.keys()):Snapshots.empty(args.keys());
                var req=Session.prepare(s,args,db,points,live);
                try(Session session=new Session();
                    Snapshots.Live remote=live?new Snapshots.Live(profile.profile(),profile.password(),args.keys()):null){
                    if(ticket!=epoch || disposed) return new Execution("",false);
                    active=session;
                    if(debugging) {
                        ApplicationManager.getApplication().invokeAndWait(()->{
                            if(ticket!=epoch || disposed)return;
                            status.setText(live?"真实 Redis 调试中 · 写入立即生效":"本地调试中 · 等待业务断点或执行结果");
                            IdeaDebug.launch(project,runtime,session,s.toString());
                        });
                    } else session.start(runtime.resolve("lua.exe"),runtime.resolve("launch.lua"));
                    long hits=db.values().stream().filter(v->v.ttl()!=-2).count();
                    var reply=session.exchange(req,debugging,remote);
                    return new Execution((mode==Mode.OFFLINE?"离线":profile.name())+
                            (live?" · 真实远程读写\n\n":"  ·  命中 "+hits+"/"+db.size()+"  ·  本地执行\n\n")+
                            Session.report(req,reply),reply.get("success").getAsBoolean());
                }
            },report->{
                output.setText(report.text());output.setCaretPosition(0);tabs.setSelectedIndex(2);
                status.setText(!report.success()?(live?"真实执行失败 · 查看错误详情":"本地执行失败 · 查看错误详情"):
                        live?"真实执行结束 · 已完成的命令已生效":"执行结束 · 没有回写 Redis");
            });
        }catch(Exception ex){error(ex);}
    }
    <T> void work(String label,Callable<T> task,Consumer<T> success){
        int id=++epoch;busy(true);status.setText(label);
        var app=ApplicationManager.getApplication();
        app.executeOnPooledThread(()->{
            try {
                T result=task.call();
                app.invokeLater(()->{if(!disposed && epoch==id){active=null;busy(false);success.accept(result);}});
            }catch(Exception e){
                app.invokeLater(()->{if(!disposed && epoch==id){active=null;busy(false);error(e);}});
            }
        });
    }
    void error(Exception e){
        String msg=e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();
        output.setText(msg);tabs.setSelectedIndex(2);status.setText("操作失败 · 详见结果页");
    }
    void cancel(){
        ++epoch;Session previous=active;active=null;
        if(previous!=null) previous.close();
        busy(false);status.setText(modes.getSelectedItem()==Mode.LIVE?
                "已取消 · 真实写入不会回滚，暂停时请停止 IDEA 调试":"已取消 · 如在断点暂停，请同时停止 IDEA 调试");
    }
    @Override public void dispose(){disposed=true;cancel();}
}

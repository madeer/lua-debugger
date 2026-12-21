package dev.luasnapshot;

import com.intellij.openapi.application.*;
import com.intellij.openapi.project.ProjectManager;
import java.util.*;
import java.nio.file.Path;
import javax.swing.*;

/** 在隔离 IDEA 实例中覆盖配置持久化和 Swing 下拉框的刷新事件。 */
public final class ProfileUiChecks implements ApplicationStarter {
    @Override public int getRequiredModality() { return NOT_IN_EDT; }
    @Override public void main(List<String> args) {
        try {
            ApplicationManager.getApplication().invokeAndWait(()->{
                var named=new Profiles.Named("test",new Snapshots.Profile("localhost:6379","",false,false),"keep-password-id");
                var saved=new TreeMap<String,Profiles.Named>();
                saved.put(named.name(),named);Profiles.write(saved);
                var panel=new DebugPanel(ProjectManager.getInstance().getDefaultProject());
                try {
                    panel.selectProfile("test");
                    if(!named.equals(panel.selected()) || panel.modes.getSelectedItem()!=DebugPanel.Mode.SNAPSHOT)
                        throw new AssertionError("保存后未选中连接");
                    panel.modes.setSelectedItem(DebugPanel.Mode.LIVE);
                    panel.selectProfile("test");
                    if(panel.modes.getSelectedItem()!=DebugPanel.Mode.LIVE) throw new AssertionError("刷新改变执行模式");
                    panel.connections.setSelectedItem(null);
                    if(panel.selected()!=null || panel.modes.getSelectedItem()!=DebugPanel.Mode.OFFLINE)
                        throw new AssertionError("空选项未按离线处理");
                    panel.selectProfile(Profiles.OFFLINE);
                    if(panel.selected()!=null) throw new AssertionError("离线选项不应读取连接");
                    panel.selectProfile(null);
                    if(panel.selected()!=null) throw new AssertionError("空目标应回到离线");
                    saved.put("test",new Profiles.Named("test",new Snapshots.Profile("localhost:6380","",false,false),named.id()));
                    Profiles.write(saved);panel.selectProfile("test");
                    if(!panel.selected().profile().nodes().equals("localhost:6380")
                            || !panel.selected().id().equals("keep-password-id")) throw new AssertionError("编辑后连接错误");
                    saved.clear();Profiles.write(saved);panel.selectProfile("test");
                    if(panel.selected()!=null || !Profiles.OFFLINE.equals(panel.connections.getSelectedItem()))
                        throw new AssertionError("移除连接后没有回到离线");
                    panel.connections.removeAllItems();
                    if(panel.selected()!=null) throw new AssertionError("空模型不应返回连接");
                    System.out.println("PROFILE UI OK: saved/edited/deleted, null selection, offline and mode retention");
                }finally{panel.dispose();}
            });
            checkScriptSearch();
            if (!java.awt.GraphicsEnvironment.isHeadless()) checkSearchPopup();
            System.exit(0);
        }catch(Throwable e){e.printStackTrace();System.exit(1);}
    }

    /** 在真实下拉框上复现输入通知重入，并跨 EDT 事件检查过滤后的文本和光标。 */
    private static void checkScriptSearch() throws Exception {
        DebugPanel[] holder = new DebugPanel[1];
        SwingUtilities.invokeAndWait(() -> {
            var panel = new DebugPanel(ProjectManager.getInstance().getDefaultProject());
            holder[0] = panel;
            try {
                var root = Path.of(System.getProperty("java.io.tmpdir"));
                var scripts = List.of(
                        new Schema(root, "cart.lua", "购物车", List.of(), List.of(), List.of(), false),
                        new Schema(root, "catalog.lua", "商品", List.of(), List.of("qty"),
                                List.of(new Schema.Field("qty", "数量", "", "1", 0, Map.of())), false),
                        new Schema(root, "order.lua", "订单", List.of(), List.of(), List.of(), false));
                var all = DebugPanel.class.getDeclaredField("allScripts");
                all.setAccessible(true);
                @SuppressWarnings("unchecked")
                List<Schema> allScripts = (List<Schema>) all.get(panel);
                allScripts.addAll(scripts);
                var setModel = DebugPanel.class.getDeclaredMethod("setScriptModel", List.class, Schema.class);
                setModel.setAccessible(true);
                setModel.invoke(panel, scripts, scripts.getFirst());
                var editor = (JTextField) panel.scripts.getEditor().getEditorComponent();
                editor.selectAll();
                editor.replaceSelection("cat");
                editor.setCaretPosition(1);
                editor.replaceSelection("x");
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        });
        try {
            SwingUtilities.invokeAndWait(() -> {
                var panel = holder[0];
                var editor = (JTextField) panel.scripts.getEditor().getEditorComponent();
                if (!"cxat".equals(editor.getText()) || editor.getCaretPosition() != 2)
                    throw new AssertionError("筛选覆盖了输入内容或移动了光标: " + editor.getText());
                if (panel.scripts.getItemCount() != 0) throw new AssertionError("无匹配时未清空候选项");
                editor.setText("商品");
            });
            SwingUtilities.invokeAndWait(() -> {
                var panel = holder[0];
                var editor = (JTextField) panel.scripts.getEditor().getEditorComponent();
                if (!"商品".equals(editor.getText()) || panel.scripts.getItemCount() != 1
                        || !"catalog.lua".equals(panel.scripts.getItemAt(0).script()))
                    throw new AssertionError("中文输入未保留或标题筛选错误");
                editor.setText("");
            });
            SwingUtilities.invokeAndWait(() -> {
                var panel = holder[0];
                var editor = (JTextField) panel.scripts.getEditor().getEditorComponent();
                if (!editor.getText().isEmpty() || panel.scripts.getItemCount() != 3)
                    throw new AssertionError("清空搜索没有恢复候选列表");
                panel.scripts.setSelectedIndex(1);
                if (!editor.getText().contains("catalog.lua") || !editor.getText().contains("商品"))
                    throw new AssertionError("选择脚本后未显示路径与标题");
                try {
                    var controls = DebugPanel.class.getDeclaredField("controls");
                    controls.setAccessible(true);
                    var input = (JTextField) ((Map<?, ?>) controls.get(panel)).get("qty");
                    input.setText("42");
                    // BasicComboBoxUI 在失焦时通过此入口提交编辑器值。
                    panel.scripts.actionPerformed(new java.awt.event.ActionEvent(editor, 0, "comboBoxEdited"));
                    var after = ((Map<?, ?>) controls.get(panel)).get("qty");
                    if (panel.selectedScript() == null || after != input || !"42".equals(input.getText()))
                        throw new AssertionError("从脚本搜索框切换到参数框后，表单或已填写参数丢失");
                } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                System.out.println("SCRIPT SEARCH UI OK: typing, caret, Chinese title, no matches, clear and selection");
            });
        } finally {
            SwingUtilities.invokeAndWait(() -> holder[0].dispose());
        }
    }

    /** 使用真实 IDEA 下拉框验证模型刷新后的展开状态，而不是仅检查候选数据。 */
    private static void checkSearchPopup() throws Exception {
        DebugPanel[] panel = new DebugPanel[1];
        JFrame[] window = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> {
            panel[0] = new DebugPanel(ProjectManager.getInstance().getDefaultProject());
            window[0] = new JFrame("Lua script search regression check");
            window[0].setContentPane(panel[0]);
            window[0].setSize(720, 640);
            window[0].setLocationRelativeTo(null);
            window[0].setVisible(true);
            try {
                var root = Path.of(System.getProperty("java.io.tmpdir"));
                var fixtures = List.of(
                        new Schema(root, "popup.lua", "弹窗", List.of(), List.of(), List.of(), false),
                        new Schema(root, "pop_order.lua", "订单", List.of(), List.of(), List.of(), false));
                var all = DebugPanel.class.getDeclaredField("allScripts");
                all.setAccessible(true);
                @SuppressWarnings("unchecked") List<Schema> scripts = (List<Schema>) all.get(panel[0]);
                scripts.addAll(fixtures);
                var method = DebugPanel.class.getDeclaredMethod("setScriptModel", List.class, Schema.class);
                method.setAccessible(true);
                method.invoke(panel[0], fixtures, fixtures.getFirst());
                panel[0].scripts.getEditor().getEditorComponent().requestFocusInWindow();
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        });
        try {
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            boolean[] focused = {false};
            while (!focused[0] && System.nanoTime() < deadline) {
                SwingUtilities.invokeAndWait(() -> focused[0] = panel[0].scripts.getEditor().getEditorComponent().hasFocus());
                if (!focused[0]) Thread.sleep(20);
            }
            if (!focused[0]) throw new AssertionError("搜索框未取得焦点");
            // 初始下拉框展开时再输入，复现奇偶字符交替关闭的问题。
            SwingUtilities.invokeAndWait(() -> panel[0].scripts.showPopup());
            for (String query : List.of("p", "po", "pop", "popu", "pop", "po", "p", "", "missing", "pop")) {
                SwingUtilities.invokeAndWait(() -> ((JTextField) panel[0].scripts.getEditor().getEditorComponent()).setText(query));
                SwingUtilities.invokeAndWait(() -> {});
                SwingUtilities.invokeAndWait(() -> {
                    var combo = panel[0].scripts;
                    var editor = (JTextField) combo.getEditor().getEditorComponent();
                    if (!query.equals(editor.getText())) throw new AssertionError("筛选覆盖搜索文字: " + query);
                    if (combo.isPopupVisible() == query.equals("missing"))
                        throw new AssertionError("输入后下拉框展开状态错误: " + query);
                });
            }
            SwingUtilities.invokeAndWait(() -> {
                var editor = (com.intellij.ui.components.JBTextField) panel[0].scripts.getEditor().getEditorComponent();
                I18n.setPreference(I18n.Lang.ZH);
                panel[0].applyLocale();
                if (!"搜索 Lua 脚本（文件名 / 路径 / 标题）".equals(editor.getEmptyText().getText()))
                    throw new AssertionError("中文占位提示缺失");
                I18n.setPreference(I18n.Lang.EN);
                panel[0].applyLocale();
                if (!"Search Lua scripts (file name / path / title)".equals(editor.getEmptyText().getText()))
                    throw new AssertionError("英文占位提示缺失");
                if (!"pop".equals(editor.getText())) throw new AssertionError("切换提示语覆盖输入文字");
            });
            System.out.println("SCRIPT POPUP UI OK: odd/even input, backspace, clear, no match and recovery");
        } finally {
            SwingUtilities.invokeAndWait(() -> { panel[0].dispose(); window[0].dispose(); });
        }
    }
}

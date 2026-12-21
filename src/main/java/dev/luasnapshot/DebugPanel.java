package dev.luasnapshot;

import com.google.gson.*;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.*;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.IconLoader;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.ui.components.*;
import com.intellij.util.ui.*;
import java.awt.*;
import java.awt.event.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import javax.swing.*;
import javax.swing.event.*;

final class DebugPanel extends JPanel implements Disposable {
    private static final Icon LUA_ICON = IconLoader.getIcon("/icons/lua.svg", DebugPanel.class);

    final Project project;
    final JComboBox<Schema> scripts = new JComboBox<>();
    final JComboBox<String> connections = new JComboBox<>();
    enum Mode {
        OFFLINE("离线 · 空快照", "离线模式"),
        SNAPSHOT("Redis 快照 · 内存读写", "快照模式"),
        LIVE("真实 Redis · 远程读写", "真实 Redis");
        final String label;
        final String shortLabel;
        Mode(String label, String shortLabel) { this.label = label; this.shortLabel = shortLabel; }
        @Override public String toString() { return label; }
    }
    final JComboBox<Mode> modes = new JComboBox<>(Mode.values());

    final JPanel fields = new JPanel(new GridBagLayout());
    final JTextArea raw = codeArea();
    final WorkbenchUi.ResultView resultView = new WorkbenchUi.ResultView();
    private final CardLayout tabCards = new CardLayout();
    private final JPanel tabContent = new JPanel(tabCards);
    final WorkbenchUi.TabBar tabBar;

    private final Map<String, JComponent> controls = new LinkedHashMap<>();
    private final Map<String, JLabel> scaleHints = new LinkedHashMap<>();
    final WorkbenchUi.ToggleSwitch custom = new WorkbenchUi.ToggleSwitch("手动编辑 JSON");

    private final WorkbenchUi.PillButton debugBtn = new WorkbenchUi.PillButton("Debug", AllIcons.Actions.StartDebugger, WorkbenchUi.PillButton.Kind.PRIMARY);
    private final WorkbenchUi.PillButton runBtn = new WorkbenchUi.PillButton("运行", AllIcons.Actions.Execute, WorkbenchUi.PillButton.Kind.OUTLINE);
    private final WorkbenchUi.PillButton openBtn = new WorkbenchUi.PillButton("源码", AllIcons.Actions.EditSource, WorkbenchUi.PillButton.Kind.GHOST);
    private final WorkbenchUi.PillButton refreshBtn = new WorkbenchUi.PillButton("刷新", AllIcons.Actions.Refresh, WorkbenchUi.PillButton.Kind.GHOST);
    private final WorkbenchUi.PillButton loadBtn = new WorkbenchUi.PillButton("载入", AllIcons.Actions.MenuOpen, WorkbenchUi.PillButton.Kind.GHOST);
    private final WorkbenchUi.PillButton saveBtn = new WorkbenchUi.PillButton("另存", AllIcons.Actions.MenuSaveall, WorkbenchUi.PillButton.Kind.GHOST);
    private final WorkbenchUi.PillBadge bpBadge = new WorkbenchUi.PillBadge("", WorkbenchUi.DANGER_BG, WorkbenchUi.DANGER_FG, WorkbenchUi.DANGER_BORDER, false, 8);

    // Slim Environment Strip + Collapsible Drawer
    private final WorkbenchUi.RoundedPanel envStrip = new WorkbenchUi.RoundedPanel(new BorderLayout(JBUI.scale(6), 0), 7, WorkbenchUi.CARD_BG, WorkbenchUi.CARD_BORDER);
    private final WorkbenchUi.PillBadge modeBadge = new WorkbenchUi.PillBadge("离线模式", WorkbenchUi.OFFLINE_BG, WorkbenchUi.OFFLINE_FG, false);
    private final JLabel envSummary = new JLabel("离线 · 不连接 Redis");
    private final JLabel pingBadge = new JLabel();
    private final WorkbenchUi.PillButton quickTestBtn = new WorkbenchUi.PillButton("", AllIcons.RunConfigurations.TestState.Run, WorkbenchUi.PillButton.Kind.GHOST);
    private final WorkbenchUi.PillButton envToggleBtn = new WorkbenchUi.PillButton("", AllIcons.General.GearPlain, WorkbenchUi.PillButton.Kind.GHOST);
    private final WorkbenchUi.RoundedPanel envDrawer = new WorkbenchUi.RoundedPanel(new GridBagLayout(), 7, WorkbenchUi.SUBTLE_BG, WorkbenchUi.CARD_BORDER);

    // Live Preview Drawer in Tab 0
    private final JLabel previewKeys = new JLabel("KEYS: []");
    private final JLabel previewArgs = new JLabel("ARGV: []");
    private final JPanel previewBody = new JPanel();
    private final JLabel previewToggle = new JLabel("实时 KEYS / ARGV 预览", AllIcons.General.ArrowDown, SwingConstants.LEFT);
    private final WorkbenchUi.PillButton copyCliBtn = new WorkbenchUi.PillButton("复制 redis-cli", AllIcons.Actions.Copy, WorkbenchUi.PillButton.Kind.GHOST);

    // JSON Tab Toolbar & Last Result Bar
    private final WorkbenchUi.PillButton formatJsonBtn = new WorkbenchUi.PillButton("格式化", null, WorkbenchUi.PillButton.Kind.OUTLINE);
    private final WorkbenchUi.PillButton resetFormBtn = new WorkbenchUi.PillButton("恢复表单", null, WorkbenchUi.PillButton.Kind.OUTLINE);
    private final WorkbenchUi.PillButton copyEvalBtn = new WorkbenchUi.PillButton("复制 EVAL", null, WorkbenchUi.PillButton.Kind.OUTLINE);
    private final JLabel jsonErrorLabel = new JLabel();
    private final WorkbenchUi.RoundedPanel lastResultBar = new WorkbenchUi.RoundedPanel(new BorderLayout(JBUI.scale(6), 0), 6, WorkbenchUi.CARD_BG, WorkbenchUi.CARD_BORDER);
    private final JLabel lastResultText = new JLabel();

    // Bottom Thin Status Strip
    private final WorkbenchUi.DotLabel statusDot = new WorkbenchUi.DotLabel(WorkbenchUi.DOT_READY, 7);
    private final JLabel status = new JLabel("正在读取脚本…");

    private final List<JComponent> locked = new ArrayList<>();
    private final Map<String, Long> pingLatencyMs = new HashMap<>();
    private volatile Session active;
    private volatile boolean disposed;
    private volatile int epoch;
    private boolean rendering;
    private boolean busyState;

    private record Choice(String value, String label) {
        @Override public String toString() { return label + "  ·  " + value; }
    }

    DebugPanel(Project project) {
        super(new BorderLayout(0, JBUI.scale(6)));
        this.project = project;
        setBorder(JBUI.Borders.empty(8, 10, 6, 10));

        tabBar = new WorkbenchUi.TabBar(index -> tabCards.show(tabContent, "tab" + index));
        tabBar.addTab("参数");
        tabBar.addTab("JSON 预览");
        tabBar.addTab("结果 Diff");

        add(buildTopWorkbench(), BorderLayout.NORTH);
        add(buildCenterTabs(), BorderLayout.CENTER);
        add(buildStatusBar(), BorderLayout.SOUTH);

        configureScriptsCombo();
        wireEvents();

        selectProfile(Profiles.OFFLINE);
        busy(false);
    }

    private JComponent buildTopWorkbench() {
        JPanel top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        top.setOpaque(false);

        // 1. Hero Action Bar: [ Script Selector ]  [ Debug ] [ ▶ ]
        JPanel hero = new JPanel(new BorderLayout(JBUI.scale(6), 0));
        hero.setOpaque(false);
        hero.setAlignmentX(Component.LEFT_ALIGNMENT);

        scripts.setMinimumSize(JBUI.size(110, 30));
        scripts.setPreferredSize(JBUI.size(200, 30));
        scripts.setMaximumRowCount(18);
        hero.add(scripts, BorderLayout.CENTER);

        JPanel primaryActions = new JPanel(new FlowLayout(FlowLayout.TRAILING, JBUI.scale(4), 0));
        primaryActions.setOpaque(false);
        debugBtn.setToolTipText("启动内置 Lua 调试器（支持断点与单步）");
        runBtn.setToolTipText("快速运行（不挂调试器）");
        runBtn.setBorder(JBUI.Borders.empty(5, 8));
        primaryActions.add(debugBtn);
        primaryActions.add(runBtn);
        hero.add(primaryActions, BorderLayout.EAST);
        top.add(hero);
        top.add(Box.createVerticalStrut(JBUI.scale(4)));

        // 2. Micro Utility Strip: 源码 · 刷新 · 载入 · 另存   [● 2 断点]
        JPanel micro = new JPanel(new BorderLayout(JBUI.scale(4), 0));
        micro.setOpaque(false);
        micro.setAlignmentX(Component.LEFT_ALIGNMENT);
        JPanel links = new JPanel(new FlowLayout(FlowLayout.LEADING, JBUI.scale(2), 0));
        links.setOpaque(false);
        openBtn.setToolTipText("在编辑器中打开脚本源码");
        refreshBtn.setToolTipText("重新扫描项目 Lua 脚本与配置");
        loadBtn.setToolTipText("载入已保存的 *.local.json 测试用例");
        saveBtn.setToolTipText("将当前参数另存为测试用例 JSON");
        links.add(openBtn);
        links.add(refreshBtn);
        links.add(loadBtn);
        links.add(saveBtn);
        micro.add(links, BorderLayout.WEST);

        bpBadge.setVisible(false);
        bpBadge.setToolTipText("当前脚本已启用的断点数量");
        JPanel rightMeta = new JPanel(new FlowLayout(FlowLayout.TRAILING, 0, JBUI.scale(2)));
        rightMeta.setOpaque(false);
        rightMeta.add(bpBadge);
        micro.add(rightMeta, BorderLayout.EAST);
        top.add(micro);
        top.add(Box.createVerticalStrut(JBUI.scale(5)));

        // 3. Slim Environment Strip (click mode badge / summary / gear)
        envStrip.setBorder(JBUI.Borders.empty(5, 8));
        envStrip.setAlignmentX(Component.LEFT_ALIGNMENT);

        modeBadge.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        modeBadge.setToolTipText("点击快速切换执行模式");
        envSummary.setFont(WorkbenchUi.uiFont(-1, false));
        envSummary.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        envSummary.setToolTipText("点击快速选择数据源或展开连接管理");

        pingBadge.setFont(WorkbenchUi.uiFont(-1, false));
        pingBadge.setForeground(WorkbenchUi.SUCCESS_FG);
        pingBadge.setVisible(false);

        JPanel envLeft = new JPanel(new BorderLayout(JBUI.scale(6), 0));
        envLeft.setOpaque(false);
        JPanel envText = new JPanel(new BorderLayout(JBUI.scale(6), 0));
        envText.setOpaque(false);
        envText.add(envSummary, BorderLayout.CENTER);
        envText.add(pingBadge, BorderLayout.EAST);
        envLeft.add(modeBadge, BorderLayout.WEST);
        envLeft.add(envText, BorderLayout.CENTER);

        JPanel envRight = new JPanel(new FlowLayout(FlowLayout.TRAILING, JBUI.scale(2), 0));
        envRight.setOpaque(false);
        quickTestBtn.setToolTipText("测试当前 Redis 连接 (PING)");
        quickTestBtn.setBorder(JBUI.Borders.empty(2, 4));
        envToggleBtn.setToolTipText("展开 / 收起环境与连接管理");
        envToggleBtn.setBorder(JBUI.Borders.empty(2, 4));
        envRight.add(quickTestBtn);
        envRight.add(envToggleBtn);

        envStrip.add(envLeft, BorderLayout.CENTER);
        envStrip.add(envRight, BorderLayout.EAST);
        top.add(envStrip);

        // 3b. Collapsible Inline Connection & Mode Drawer
        envDrawer.setBorder(JBUI.Borders.empty(8, 8, 7, 8));
        envDrawer.setAlignmentX(Component.LEFT_ALIGNMENT);
        envDrawer.setVisible(false);
        row(envDrawer, 0, "执行模式", modes);
        row(envDrawer, 1, "数据源", connections);

        JPanel connActions = new JPanel(new GridLayout(1, 4, JBUI.scale(4), 0));
        connActions.setOpaque(false);
        var addConn = outlineBtn("添加", () -> edit(null));
        var editConn = outlineBtn("编辑", () -> edit(selected()));
        var testConn = outlineBtn("测试", this::test);
        var removeConn = outlineBtn("移除", this::remove);
        connActions.add(addConn);
        connActions.add(editConn);
        connActions.add(testConn);
        connActions.add(removeConn);
        full(envDrawer, 2, connActions, 0);

        JPanel drawerWrap = new JPanel(new BorderLayout());
        drawerWrap.setOpaque(false);
        drawerWrap.setBorder(JBUI.Borders.emptyTop(5));
        drawerWrap.setAlignmentX(Component.LEFT_ALIGNMENT);
        drawerWrap.add(envDrawer, BorderLayout.CENTER);
        top.add(drawerWrap);

        locked.addAll(List.of(scripts, connections, modes, custom, runBtn, openBtn, refreshBtn, loadBtn, saveBtn,
                quickTestBtn, addConn, editConn, testConn, removeConn, formatJsonBtn, resetFormBtn));
        return top;
    }

    private JComponent buildCenterTabs() {
        JPanel center = new JPanel(new BorderLayout(0, JBUI.scale(6)));
        center.setOpaque(false);
        center.add(tabBar, BorderLayout.NORTH);

        // Tab 0: Params Table + Collapsible Live Preview Drawer
        JPanel paramsTab = new JPanel(new BorderLayout(0, JBUI.scale(6)));
        paramsTab.setOpaque(false);
        fields.setOpaque(false);
        fields.setBorder(JBUI.Borders.empty(6, 2, 6, 4));
        JBScrollPane fieldsScroll = new JBScrollPane(fields);
        fieldsScroll.setBorder(JBUI.Borders.empty());
        fieldsScroll.setOpaque(false);
        fieldsScroll.getViewport().setOpaque(false);
        fieldsScroll.getVerticalScrollBar().setUnitIncrement(JBUI.scale(16));
        paramsTab.add(fieldsScroll, BorderLayout.CENTER);
        paramsTab.add(buildLivePreviewDrawer(), BorderLayout.SOUTH);

        // Tab 1: JSON Preview / Manual Editor + Last Result Bar
        JPanel jsonTab = new JPanel(new BorderLayout(0, JBUI.scale(6)));
        jsonTab.setOpaque(false);
        JPanel jsonToolbar = new JPanel(new BorderLayout(JBUI.scale(4), 0));
        jsonToolbar.setOpaque(false);
        jsonToolbar.setBorder(JBUI.Borders.empty(4, 2, 0, 2));
        jsonToolbar.add(custom, BorderLayout.WEST);

        JPanel jsonBtns = new JPanel(new FlowLayout(FlowLayout.TRAILING, JBUI.scale(4), 0));
        jsonBtns.setOpaque(false);
        formatJsonBtn.setToolTipText("美化当前 JSON 格式");
        resetFormBtn.setToolTipText("关闭手动模式并恢复表单生成内容");
        copyEvalBtn.setToolTipText("复制为 redis-cli --eval 命令");
        jsonBtns.add(formatJsonBtn);
        jsonBtns.add(resetFormBtn);
        jsonBtns.add(copyEvalBtn);
        jsonToolbar.add(jsonBtns, BorderLayout.EAST);
        jsonTab.add(jsonToolbar, BorderLayout.NORTH);

        JBScrollPane rawScroll = new JBScrollPane(raw);
        rawScroll.setRowHeaderView(new WorkbenchUi.LineNumberGutter(raw));
        rawScroll.setBorder(BorderFactory.createLineBorder(WorkbenchUi.CARD_BORDER));

        JPanel jsonCenter = new JPanel(new BorderLayout(0, JBUI.scale(4)));
        jsonCenter.setOpaque(false);
        jsonCenter.add(rawScroll, BorderLayout.CENTER);
        jsonErrorLabel.setFont(WorkbenchUi.uiFont(-1, false));
        jsonErrorLabel.setForeground(WorkbenchUi.DANGER_FG);
        jsonErrorLabel.setBorder(JBUI.Borders.empty(2, 4));
        jsonErrorLabel.setVisible(false);
        jsonCenter.add(jsonErrorLabel, BorderLayout.SOUTH);
        jsonTab.add(jsonCenter, BorderLayout.CENTER);

        lastResultBar.setBorder(JBUI.Borders.empty(6, 10));
        lastResultBar.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        lastResultBar.setVisible(false);
        lastResultText.setFont(WorkbenchUi.uiFont(-1, false));
        JLabel jumpIcon = new JLabel(AllIcons.General.ArrowRight);
        lastResultBar.add(lastResultText, BorderLayout.CENTER);
        lastResultBar.add(jumpIcon, BorderLayout.EAST);
        lastResultBar.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) { tabBar.setSelectedIndex(2); }
        });
        jsonTab.add(lastResultBar, BorderLayout.SOUTH);

        tabContent.setOpaque(false);
        tabContent.add(paramsTab, "tab0");
        tabContent.add(jsonTab, "tab1");
        tabContent.add(resultView, "tab2");
        center.add(tabContent, BorderLayout.CENTER);
        return center;
    }

    private JComponent buildLivePreviewDrawer() {
        WorkbenchUi.RoundedPanel drawer = new WorkbenchUi.RoundedPanel(new BorderLayout(0, JBUI.scale(5)), 8, WorkbenchUi.CODE_BG, WorkbenchUi.CARD_BORDER);
        drawer.setBorder(JBUI.Borders.empty(6, 9, 7, 9));

        JPanel head = new JPanel(new BorderLayout(JBUI.scale(4), 0));
        head.setOpaque(false);
        previewToggle.setFont(WorkbenchUi.uiFont(-1, true));
        previewToggle.setForeground(UIUtil.getContextHelpForeground());
        previewToggle.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        copyCliBtn.setToolTipText("复制为 redis-cli --eval 命令");
        head.add(previewToggle, BorderLayout.WEST);
        head.add(copyCliBtn, BorderLayout.EAST);
        drawer.add(head, BorderLayout.NORTH);

        previewBody.setLayout(new BoxLayout(previewBody, BoxLayout.Y_AXIS));
        previewBody.setOpaque(false);
        previewKeys.setFont(WorkbenchUi.monoFont(-1));
        previewKeys.setForeground(WorkbenchUi.KEY_FG);
        previewArgs.setFont(WorkbenchUi.monoFont(-1));
        previewArgs.setForeground(WorkbenchUi.ARG_FG);
        previewBody.add(previewKeys);
        previewBody.add(Box.createVerticalStrut(JBUI.scale(2)));
        previewBody.add(previewArgs);
        drawer.add(previewBody, BorderLayout.CENTER);

        previewToggle.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) {
                boolean next = !previewBody.isVisible();
                previewBody.setVisible(next);
                previewToggle.setIcon(next ? AllIcons.General.ArrowDown : AllIcons.General.ArrowRight);
                drawer.revalidate();
            }
        });
        return drawer;
    }

    private JComponent buildStatusBar() {
        JPanel bar = new JPanel(new BorderLayout(JBUI.scale(6), 0));
        bar.setOpaque(false);
        bar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, WorkbenchUi.DIVIDER),
                JBUI.Borders.emptyTop(5)));
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEADING, JBUI.scale(6), 0));
        left.setOpaque(false);
        status.setFont(WorkbenchUi.uiFont(-1, false));
        status.setForeground(UIUtil.getContextHelpForeground());
        left.add(statusDot);
        left.add(status);
        bar.add(left, BorderLayout.CENTER);

        JLabel shortcut = new JLabel("F8 单步 · F9 继续");
        shortcut.setFont(WorkbenchUi.uiFont(-2, false));
        shortcut.setForeground(UIUtil.getContextHelpForeground());
        bar.add(shortcut, BorderLayout.EAST);
        return bar;
    }

    private void configureScriptsCombo() {
        scripts.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object v, int index, boolean sel, boolean focus) {
                JLabel label = (JLabel) super.getListCellRendererComponent(list, v, index, sel, focus);
                label.setIcon(LUA_ICON);
                if (v instanceof Schema s) {
                    if (index >= 0) {
                        String path = projectPath(s);
                        label.setText(s.title().isBlank() ? path : path + "  —  " + s.title());
                    } else {
                        label.setText(s.toString());
                    }
                    label.setToolTipText(projectPath(s) + (s.title().isBlank() ? "" : " · " + s.title()));
                } else {
                    label.setText("未发现 Lua 脚本");
                }
                return label;
            }
        });
    }

    private void wireEvents() {
        debugBtn.addActionListener(e -> {
            if (busyState) cancel();
            else execute(true);
        });
        runBtn.addActionListener(e -> run());
        openBtn.addActionListener(e -> open());
        refreshBtn.addActionListener(e -> refresh(null));
        loadBtn.addActionListener(e -> file(true));
        saveBtn.addActionListener(e -> file(false));
        quickTestBtn.addActionListener(e -> test());
        envToggleBtn.addActionListener(e -> toggleEnvDrawer());

        modeBadge.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) {
                if (!busyState) showModePopup(modeBadge);
            }
        });
        envSummary.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) {
                if (!busyState) showConnectionPopup(envSummary);
            }
        });

        scripts.addActionListener(e -> { if (!rendering) showFields(); });
        connections.addActionListener(e -> profileChanged());
        modes.addActionListener(e -> modeHint());

        custom.addActionListener(e -> {
            raw.setEditable(custom.isSelected());
            formatJsonBtn.setEnabled(custom.isSelected() && !busyState);
            resetFormBtn.setEnabled(custom.isSelected() && !busyState);
            if (!custom.isSelected()) {
                jsonErrorLabel.setVisible(false);
                updatePreview();
            } else {
                updatePreview();
            }
        });

        raw.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { validateManualJson(); }
            @Override public void removeUpdate(DocumentEvent e) { validateManualJson(); }
            @Override public void changedUpdate(DocumentEvent e) { validateManualJson(); }
        });

        formatJsonBtn.addActionListener(e -> formatManualJson());
        resetFormBtn.addActionListener(e -> {
            custom.setSelected(false);
            raw.setEditable(false);
            jsonErrorLabel.setVisible(false);
            updatePreview();
        });
        ActionListener copyCli = e -> copyCurrentRedisCli((JButton) e.getSource());
        copyCliBtn.addActionListener(copyCli);
        copyEvalBtn.addActionListener(copyCli);
    }

    private void toggleEnvDrawer() {
        envDrawer.setVisible(!envDrawer.isVisible());
        revalidate();
        repaint();
    }

    private void showModePopup(Component anchor) {
        JPopupMenu menu = new JPopupMenu();
        Mode current = (Mode) modes.getSelectedItem();
        for (Mode m : Mode.values()) {
            JCheckBoxMenuItem item = new JCheckBoxMenuItem(m.label, m == current);
            item.addActionListener(e -> {
                modes.setSelectedItem(m);
                if (m != Mode.OFFLINE && selected() == null) {
                    envDrawer.setVisible(true);
                    setStatus("请先在下方选择或添加 Redis 连接", WorkbenchUi.DOT_WARN, false);
                }
            });
            menu.add(item);
        }
        menu.show(anchor, 0, anchor.getHeight() + JBUI.scale(2));
    }

    private void showConnectionPopup(Component anchor) {
        JPopupMenu menu = new JPopupMenu();
        Object current = connections.getSelectedItem();
        for (int i = 0; i < connections.getItemCount(); i++) {
            String itemName = connections.getItemAt(i);
            JCheckBoxMenuItem item = new JCheckBoxMenuItem(itemName, Objects.equals(itemName, current));
            item.addActionListener(e -> connections.setSelectedItem(itemName));
            menu.add(item);
        }
        menu.addSeparator();
        JMenuItem add = new JMenuItem("添加新连接…", AllIcons.General.Add);
        add.addActionListener(e -> edit(null));
        menu.add(add);
        JMenuItem manage = new JMenuItem(envDrawer.isVisible() ? "收起连接管理" : "展开连接管理…", AllIcons.General.GearPlain);
        manage.addActionListener(e -> toggleEnvDrawer());
        menu.add(manage);
        menu.show(anchor, 0, anchor.getHeight() + JBUI.scale(2));
    }

    private void copyCurrentRedisCli(JButton source) {
        try {
            Schema s = selectedScript();
            if (s == null) return;
            Schema.Input args = input(false);
            WorkbenchUi.copyToClipboard(WorkbenchUi.formatRedisCli(s, args));
            String old = source.getText();
            source.setText("已复制");
            javax.swing.Timer t = new javax.swing.Timer(1200, ev -> source.setText(old));
            t.setRepeats(false);
            t.start();
        } catch (Exception ex) {
            setStatus(ex.getMessage(), WorkbenchUi.DOT_ERROR, true);
        }
    }

    private void formatManualJson() {
        if (!custom.isSelected()) return;
        try {
            JsonElement parsed = JsonParser.parseString(raw.getText());
            raw.setText(Session.PRETTY.toJson(parsed));
            raw.setCaretPosition(0);
            jsonErrorLabel.setVisible(false);
        } catch (Exception ex) {
            jsonErrorLabel.setText("JSON 格式错误：" + ex.getMessage());
            jsonErrorLabel.setVisible(true);
        }
    }

    private void validateManualJson() {
        if (!custom.isSelected() || selectedScript() == null) {
            jsonErrorLabel.setVisible(false);
            return;
        }
        try {
            Schema.Input parsed = Schema.Input.fromJson(raw.getText(), selectedScript().script());
            jsonErrorLabel.setVisible(false);
            updateLivePreviewLabels(parsed);
        } catch (Exception ex) {
            jsonErrorLabel.setText(ex.getMessage());
            jsonErrorLabel.setVisible(true);
        }
    }

    void modeHint() {
        Mode mode = (Mode) modes.getSelectedItem();
        if (mode == null) mode = Mode.OFFLINE;
        boolean live = mode == Mode.LIVE;
        boolean offline = mode == Mode.OFFLINE;
        Profiles.Named prof = selected();

        // Update Environment Strip appearance
        if (live) {
            envStrip.setColors(WorkbenchUi.DANGER_BG, WorkbenchUi.DANGER_BORDER);
            modeBadge.setStyle("⚠ 真实 Redis", WorkbenchUi.LIVE_BG, WorkbenchUi.LIVE_FG, WorkbenchUi.DANGER_BORDER);
            envSummary.setText((prof == null ? "未选择连接" : prof.name()) + " · 写入立即生效，不回滚");
            envSummary.setForeground(WorkbenchUi.DANGER_FG);
        } else if (offline) {
            envStrip.setColors(WorkbenchUi.CARD_BG, WorkbenchUi.CARD_BORDER);
            modeBadge.setStyle("离线模式", WorkbenchUi.OFFLINE_BG, WorkbenchUi.OFFLINE_FG, null);
            envSummary.setText("本地空快照 · 不连接 Redis");
            envSummary.setForeground(UIUtil.getContextHelpForeground());
        } else {
            envStrip.setColors(WorkbenchUi.CARD_BG, WorkbenchUi.CARD_BORDER);
            modeBadge.setStyle("快照模式", WorkbenchUi.SNAPSHOT_BG, WorkbenchUi.SNAPSHOT_FG, null);
            envSummary.setText(prof == null ? "请选择 Redis 连接" : prof.name() + (prof.profile().cluster() ? " (Cluster)" : ""));
            envSummary.setForeground(UIUtil.getLabelForeground());
        }

        // Update Ping badge & quickTestBtn visibility
        if (!offline && prof != null) {
            quickTestBtn.setVisible(true);
            Long ms = pingLatencyMs.get(prof.name());
            if (ms != null && !live) {
                pingBadge.setText("● PING " + ms + "ms");
                pingBadge.setVisible(true);
            } else {
                pingBadge.setVisible(false);
            }
        } else {
            quickTestBtn.setVisible(false);
            pingBadge.setVisible(false);
        }

        // Update Primary Debug / Run CTA styling for safety
        updatePrimaryActionStyle();

        // Update Status Bar
        if (!busyState) {
            if (live) {
                setStatus("警告 · 真实写入模式（不回滚）", WorkbenchUi.DOT_WARN, true);
            } else if (offline) {
                setStatus("就绪 · 离线执行，不连接 Redis", WorkbenchUi.DOT_READY, false);
            } else {
                setStatus("就绪 · 快照仅写入本地内存", WorkbenchUi.DOT_READY, false);
            }
        }
    }

    private void updatePrimaryActionStyle() {
        boolean live = modes.getSelectedItem() == Mode.LIVE;
        if (busyState) {
            debugBtn.setText("停止");
            debugBtn.setIcon(AllIcons.Actions.Suspend);
            debugBtn.setKind(WorkbenchUi.PillButton.Kind.DANGER);
            debugBtn.setToolTipText("取消当前执行或调试会话");
            debugBtn.setEnabled(true);
        } else if (live) {
            debugBtn.setText("真实 Debug");
            debugBtn.setIcon(AllIcons.General.Warning);
            debugBtn.setKind(WorkbenchUi.PillButton.Kind.DANGER);
            debugBtn.setToolTipText("真实 Redis 调试 · 写入立即生效且不可回滚");
            debugBtn.setEnabled(selectedScript() != null);
        } else {
            debugBtn.setText("Debug");
            debugBtn.setIcon(AllIcons.Actions.StartDebugger);
            debugBtn.setKind(WorkbenchUi.PillButton.Kind.PRIMARY);
            debugBtn.setToolTipText("启动内置 Lua 调试器（支持断点与单步）");
            debugBtn.setEnabled(selectedScript() != null);
        }
        runBtn.setToolTipText(live ? "真实运行（立即写入 Redis，不回滚）" : "快速运行（不挂调试器）");
    }

    private void setStatus(String text, Color dotColor, boolean danger) {
        status.setText(text);
        status.setForeground(danger ? WorkbenchUi.DANGER_FG : UIUtil.getContextHelpForeground());
        statusDot.setDotColor(dotColor);
    }

    private static WorkbenchUi.PillButton outlineBtn(String name, Runnable task) {
        WorkbenchUi.PillButton b = new WorkbenchUi.PillButton(name, null, WorkbenchUi.PillButton.Kind.OUTLINE);
        b.addActionListener(e -> task.run());
        return b;
    }

    private static JTextArea codeArea() {
        JTextArea a = new JTextArea(10, 24);
        a.setBorder(JBUI.Borders.empty(8, 10));
        a.setFont(WorkbenchUi.monoFont(0));
        a.setBackground(WorkbenchUi.CODE_BG);
        a.setTabSize(2);
        return a;
    }

    private static GridBagConstraints cell(int x, int y, double weight) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = x; c.gridy = y; c.weightx = weight;
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = JBUI.insets(3, 3);
        return c;
    }

    private static void row(JPanel panel, int y, String label, Component control) {
        JLabel l = new JLabel(label);
        l.setFont(WorkbenchUi.uiFont(-1, false));
        l.setForeground(UIUtil.getContextHelpForeground());
        panel.add(l, cell(0, y, 0));
        panel.add(control, cell(1, y, 1));
    }

    private static void full(JPanel panel, int y, Component comp, int stretch) {
        GridBagConstraints c = cell(0, y, 1);
        c.gridwidth = 2;
        c.weighty = stretch;
        panel.add(comp, c);
    }

    Schema selectedScript() { return (Schema) scripts.getSelectedItem(); }

    private String projectPath(Schema s) {
        String base = project.getBasePath();
        if (base == null) return s.script();
        return Path.of(base).relativize(s.root().resolve(s.script())).toString().replace('\\', '/');
    }

    private int caseIndex(String name) {
        int match = -1;
        for (int i = 0; i < scripts.getItemCount(); i++) {
            Schema s = scripts.getItemAt(i);
            if (projectPath(s).equals(name)) return i;
            if (s.script().equals(name)) match = match == -1 ? i : -2;
        }
        if (match == -2) throw new IllegalArgumentException("有多个同名脚本，请在用例中填写相对项目目录的完整路径");
        if (match == -1) throw new IllegalArgumentException("项目中未找到用例对应的脚本");
        return match;
    }

    Profiles.Named selected() {
        Object item = connections.getSelectedItem();
        if (!(item instanceof String name) || Profiles.OFFLINE.equals(name)) return null;
        return Profiles.read().get(name);
    }

    void profileChanged() {
        if (selected() == null) modes.setSelectedItem(Mode.OFFLINE);
        else if (modes.getSelectedItem() == Mode.OFFLINE) modes.setSelectedItem(Mode.SNAPSHOT);
        modeHint();
    }

    void selectProfile(String name) {
        var profiles = Profiles.read();
        var model = new DefaultComboBoxModel<String>();
        model.addElement(Profiles.OFFLINE);
        profiles.keySet().forEach(model::addElement);
        model.setSelectedItem(name != null && profiles.containsKey(name) ? name : Profiles.OFFLINE);
        // 在挂到界面前设置好完整模型及选中项，避免清空旧列表触发临时空选择。
        connections.setModel(model);
        profileChanged();
    }

    void busy(boolean b) {
        busyState = b;
        locked.forEach(c -> c.setEnabled(!b));
        for (Component c : controls.values()) c.setEnabled(!b && !custom.isSelected());
        raw.setEditable(!b && custom.isSelected());
        formatJsonBtn.setEnabled(!b && custom.isSelected());
        resetFormBtn.setEnabled(!b && custom.isSelected());
        runBtn.setEnabled(!b && selectedScript() != null);
        copyCliBtn.setEnabled(selectedScript() != null);
        copyEvalBtn.setEnabled(selectedScript() != null);
        updatePrimaryActionStyle();
    }

    void edit(Profiles.Named old) {
        var dialog = new Profiles.Editor(project, old);
        if (!dialog.showAndGet()) return;
        var n = dialog.value();
        String pass = new String(dialog.password.getPassword());
        boolean clear = dialog.clear.isSelected();
        dialog.password.setText("");
        work("保存连接…", () -> {
            if (clear || !pass.isEmpty()) n.password(clear ? null : pass);
            return n;
        }, saved -> {
            var all = Profiles.read();
            all.put(saved.name(), saved);
            Profiles.write(all);
            pingLatencyMs.remove(saved.name());
            selectProfile(saved.name());
            setStatus("连接已保存 · 可点击测试", WorkbenchUi.DOT_READY, false);
        });
    }

    void remove() {
        var n = selected();
        if (n == null) return;
        if (Messages.showYesNoDialog(project, "移除本机连接和密码？", n.name(), Messages.getQuestionIcon()) != Messages.YES) return;
        work("移除连接…", () -> { n.password(null); return n; }, old -> {
            var all = Profiles.read();
            all.remove(old.name());
            Profiles.write(all);
            pingLatencyMs.remove(old.name());
            selectProfile(Profiles.OFFLINE);
        });
    }

    void test() {
        var n = selected();
        if (n == null) {
            setStatus("离线模式不需要连接，请先添加或选择连接", WorkbenchUi.DOT_WARN, false);
            return;
        }
        long start = System.nanoTime();
        work("测试连接…", () -> {
            Snapshots.ping(n.profile(), n.password());
            return Math.max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        }, elapsed -> {
            pingLatencyMs.put(n.name(), elapsed);
            modeHint();
            setStatus("PING 成功 · " + n.name() + " (" + elapsed + "ms)", WorkbenchUi.DOT_READY, false);
        });
    }

    void refresh(Path chosen) {
        if (project.getBasePath() == null) return;
        if (active != null) {
            setStatus("请先结束当前调试再切换脚本", WorkbenchUi.DOT_WARN, false);
            return;
        }
        Path target = chosen != null ? chosen : selectedScript() == null ? null : selectedScript().root().resolve(selectedScript().script());
        work("扫描项目 Lua 文件…", () -> Schema.scan(Path.of(project.getBasePath())), all -> {
            rendering = true;
            scripts.removeAllItems();
            all.forEach(scripts::addItem);
            Schema selected = null;
            for (Schema s : all) if (s.root().resolve(s.script()).equals(target)) selected = s;
            if (selected != null) scripts.setSelectedItem(selected);
            rendering = false;
            showFields();
            if (chosen != null && selected == null) {
                setStatus("该文件不是已识别的 Redis 入口，请检查脚本目录和参数声明", WorkbenchUi.DOT_WARN, false);
            }
        });
    }

    void open() {
        Schema s = selectedScript();
        if (s == null) return;
        var vf = LocalFileSystem.getInstance().findFileByNioFile(s.root().resolve(s.script()));
        if (vf != null) FileEditorManager.getInstance(project).openFile(vf, true);
    }

    private void updateBreakpointBadge(Schema s) {
        if (s == null || project.isDefault()) {
            bpBadge.setVisible(false);
            return;
        }
        try {
            String target = s.root().resolve(s.script()).toAbsolutePath().normalize().toString().replace('\\', '/');
            long count = IdeaDebug.lines(project).stream()
                    .filter(bp -> bp.path().replace('\\', '/').equalsIgnoreCase(target))
                    .count();
            if (count > 0) {
                bpBadge.setText("● " + count + " 断点");
                bpBadge.setVisible(true);
            } else {
                bpBadge.setVisible(false);
            }
        } catch (Exception ignored) {
            bpBadge.setVisible(false);
        }
    }

    private record SlotMeta(String tag, Color bg, Color fg) {}

    private static SlotMeta slotMeta(Schema s, String fieldName) {
        List<Integer> keyIdx = new ArrayList<>();
        Pattern slotPattern = Pattern.compile("\\{" + Pattern.quote(fieldName) + "}");
        for (int i = 0; i < s.keys().size(); i++) {
            if (slotPattern.matcher(s.keys().get(i)).find()) keyIdx.add(i + 1);
        }
        List<Integer> argIdx = new ArrayList<>();
        for (int i = 0; i < s.args().size(); i++) {
            if (s.args().get(i).equals(fieldName)) argIdx.add(i + 1);
        }
        if (!keyIdx.isEmpty() && !argIdx.isEmpty()) {
            return new SlotMeta("K" + joinIdx(keyIdx) + "/A" + joinIdx(argIdx), WorkbenchUi.BOTH_BG, WorkbenchUi.BOTH_FG);
        }
        if (!keyIdx.isEmpty()) {
            return new SlotMeta("KEYS[" + joinIdx(keyIdx) + "]", WorkbenchUi.KEY_BG, WorkbenchUi.KEY_FG);
        }
        if (!argIdx.isEmpty()) {
            return new SlotMeta("ARGV[" + joinIdx(argIdx) + "]", WorkbenchUi.ARG_BG, WorkbenchUi.ARG_FG);
        }
        return new SlotMeta("PARAM", WorkbenchUi.OFFLINE_BG, WorkbenchUi.OFFLINE_FG);
    }

    private static String joinIdx(List<Integer> idx) {
        if (idx.size() == 1) return Integer.toString(idx.getFirst());
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < idx.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(idx.get(i));
        }
        return sb.toString();
    }

    void showFields() {
        rendering = true;
        fields.removeAll();
        controls.clear();
        scaleHints.clear();
        custom.setSelected(false);
        raw.setEditable(false);
        raw.setText("");
        jsonErrorLabel.setVisible(false);
        resultView.showEmpty();
        lastResultBar.setVisible(false);
        tabBar.setDot(2, null);

        Schema s = selectedScript();
        updateBreakpointBadge(s);
        if (s == null) {
            tabBar.setBadge(0, "");
            previewKeys.setText("KEYS: []");
            previewArgs.setText("ARGV: []");
            WorkbenchUi.RoundedPanel empty = new WorkbenchUi.RoundedPanel(new BorderLayout(0, JBUI.scale(4)), 8, WorkbenchUi.SUBTLE_BG, WorkbenchUi.CARD_BORDER);
            empty.setBorder(JBUI.Borders.empty(18, 12));
            JLabel t = new JLabel("未发现 Redis Lua 脚本", SwingConstants.CENTER);
            t.setFont(WorkbenchUi.uiFont(0, true));
            JLabel sub = new JLabel("打开包含 KEYS、ARGV 或 redis.call 的项目后点击「刷新」", SwingConstants.CENTER);
            sub.setFont(WorkbenchUi.uiFont(-1, false));
            sub.setForeground(UIUtil.getContextHelpForeground());
            empty.add(t, BorderLayout.NORTH);
            empty.add(sub, BorderLayout.CENTER);
            GridBagConstraints c = cell(0, 0, 1);
            c.gridwidth = 3;
            fields.add(empty, c);
            GridBagConstraints glue = cell(0, 1, 1);
            glue.gridwidth = 3; glue.weighty = 1;
            fields.add(Box.createGlue(), glue);
            setStatus("打开包含 KEYS、ARGV 或 redis.call 的项目后刷新", WorkbenchUi.DOT_WARN, false);
        } else {
            tabBar.setBadge(0, Integer.toString(s.fields().size()));
            int rowIdx = 0;

            // Optional script title / dynamic banner
            if (!s.title().isBlank() || s.dynamic()) {
                JPanel info = new JPanel(new BorderLayout(JBUI.scale(6), 0));
                info.setOpaque(false);
                info.setBorder(JBUI.Borders.empty(0, 2, 4, 2));
                String caption = s.title().isBlank() ? projectPath(s) : s.title();
                JLabel titleLbl = new JLabel(caption);
                titleLbl.setFont(WorkbenchUi.uiFont(-1, true));
                titleLbl.setForeground(UIUtil.getContextHelpForeground());
                titleLbl.setToolTipText(projectPath(s));
                info.add(titleLbl, BorderLayout.CENTER);
                if (s.dynamic()) {
                    info.add(new WorkbenchUi.PillBadge("动态参数 · 请核对 JSON", WorkbenchUi.DANGER_BG, WorkbenchUi.DANGER_FG, false), BorderLayout.EAST);
                }
                GridBagConstraints ic = cell(0, rowIdx++, 1);
                ic.gridwidth = 3;
                fields.add(info, ic);
            }

            for (var f : s.fields()) {
                SlotMeta slot = slotMeta(s, f.name());
                WorkbenchUi.PillBadge slotBadge = new WorkbenchUi.PillBadge(slot.tag(), slot.bg(), slot.fg(), true);
                slotBadge.setPreferredSize(new Dimension(JBUI.scale(66), JBUI.scale(22)));
                slotBadge.setMinimumSize(new Dimension(JBUI.scale(58), JBUI.scale(22)));

                JLabel nameLbl = new JLabel(f.label() + (f.scale() > 0 ? " ×10^" + f.scale() : ""));
                nameLbl.setFont(WorkbenchUi.uiFont(0, false));
                nameLbl.setToolTipText(f.name() + (f.hint().isBlank() ? "" : " · " + f.hint()));
                nameLbl.setPreferredSize(new Dimension(JBUI.scale(82), JBUI.scale(24)));
                nameLbl.setMinimumSize(new Dimension(JBUI.scale(60), JBUI.scale(24)));

                JComponent control;
                if (!f.options().isEmpty()) {
                    JComboBox<Choice> choices = new JComboBox<>();
                    f.options().forEach((k, v) -> choices.addItem(new Choice(k, v)));
                    for (int j = 0; j < choices.getItemCount(); j++) {
                        if (choices.getItemAt(j).value.equals(f.value())) choices.setSelectedIndex(j);
                    }
                    choices.addActionListener(e -> updatePreview());
                    control = choices;
                } else {
                    JBTextField text = new JBTextField(f.value(), 12);
                    text.getEmptyText().setText(f.hint().isBlank() ? f.name() : f.hint());
                    text.getDocument().addDocumentListener(new DocumentListener() {
                        @Override public void insertUpdate(DocumentEvent e) { updatePreview(); }
                        @Override public void removeUpdate(DocumentEvent e) { updatePreview(); }
                        @Override public void changedUpdate(DocumentEvent e) { updatePreview(); }
                    });
                    control = text;
                }
                control.setToolTipText(f.name() + (f.hint().isBlank() ? "" : "  ·  " + f.hint()));
                controls.put(f.name(), control);

                GridBagConstraints c0 = cell(0, rowIdx, 0);
                c0.fill = GridBagConstraints.NONE;
                c0.insets = JBUI.insets(4, 2, 3, 5);
                fields.add(slotBadge, c0);

                GridBagConstraints c1 = cell(1, rowIdx, 0);
                c1.insets = JBUI.insets(4, 0, 3, 6);
                fields.add(nameLbl, c1);

                GridBagConstraints c2 = cell(2, rowIdx, 1);
                c2.insets = JBUI.insets(3, 0, 3, 2);
                fields.add(control, c2);
                rowIdx++;

                if (f.scale() > 0 || !f.hint().isBlank()) {
                    JLabel sub = new JLabel(f.hint().length() > 42 ? f.hint().substring(0, 41) + "…" : f.hint());
                    sub.setFont(WorkbenchUi.uiFont(-2, false));
                    sub.setForeground(f.scale() > 0 ? WorkbenchUi.SUCCESS_FG : UIUtil.getContextHelpForeground());
                    sub.setToolTipText(f.hint());
                    if (f.scale() > 0) scaleHints.put(f.name(), sub);
                    GridBagConstraints cs = cell(2, rowIdx++, 1);
                    cs.insets = JBUI.insets(0, 2, 4, 2);
                    fields.add(sub, cs);
                }
            }

            if (s.fields().isEmpty()) {
                JLabel noFields = new JLabel("该脚本无需参数，可直接运行或调试");
                noFields.setFont(WorkbenchUi.uiFont(-1, false));
                noFields.setForeground(UIUtil.getContextHelpForeground());
                noFields.setBorder(JBUI.Borders.empty(12, 4));
                GridBagConstraints nf = cell(0, rowIdx++, 1);
                nf.gridwidth = 3;
                fields.add(noFields, nf);
            }

            GridBagConstraints glue = cell(0, rowIdx, 1);
            glue.gridwidth = 3;
            glue.weighty = 1;
            fields.add(Box.createGlue(), glue);
            modeHint();
        }
        rendering = false;
        tabBar.setSelectedIndex(0);
        fields.revalidate();
        fields.repaint();
        updatePreview();
        busy(false);
    }

    Schema.Input input(boolean check) {
        Schema s = selectedScript();
        if (s == null) throw new IllegalArgumentException("请先选择脚本");
        if (custom.isSelected()) {
            Schema.Input args = Schema.Input.fromJson(raw.getText(), s.script());
            if (check) args.validate();
            return args;
        }
        Map<String, String> map = new LinkedHashMap<>();
        controls.forEach((n, c) -> map.put(n, c instanceof JTextField t ? t.getText() : ((Choice) ((JComboBox<?>) c).getSelectedItem()).value));
        return s.build(map, check);
    }

    private void updateLivePreviewLabels(Schema.Input args) {
        String kJson = Session.JSON.toJson(args.keys());
        String aJson = Session.JSON.toJson(args.argv());
        previewKeys.setText("KEYS: " + kJson);
        previewKeys.setToolTipText(kJson);
        previewArgs.setText("ARGV: " + aJson);
        previewArgs.setToolTipText(aJson);
    }

    void updatePreview() {
        if (rendering || selectedScript() == null) return;
        for (JComponent c : controls.values()) c.setEnabled(!custom.isSelected() && !busyState);
        formatJsonBtn.setEnabled(custom.isSelected() && !busyState);
        resetFormBtn.setEnabled(custom.isSelected() && !busyState);
        if (custom.isSelected()) {
            validateManualJson();
            if (modes.getSelectedItem() != Mode.LIVE) {
                setStatus("手动 JSON 模式 · 取消开关后恢复表单生成", WorkbenchUi.DOT_BUSY, false);
            }
            return;
        }
        try {
            Schema s = selectedScript();
            Schema.Input built = input(false);
            raw.setText(Session.PRETTY.toJson(built));
            raw.setCaretPosition(0);
            updateLivePreviewLabels(built);
            updateScaleHints(s, built);
            modeHint();
        } catch (Exception ex) {
            setStatus(ex.getMessage(), WorkbenchUi.DOT_ERROR, true);
            raw.setText("");
        }
    }

    private void updateScaleHints(Schema s, Schema.Input built) {
        if (scaleHints.isEmpty()) return;
        for (var f : s.fields()) {
            JLabel lbl = scaleHints.get(f.name());
            if (lbl == null) continue;
            int argPos = s.args().indexOf(f.name());
            String actual = argPos >= 0 && argPos < built.argv().size() ? built.argv().get(argPos) : "";
            String suffix = f.hint().isBlank() ? "" : "  ·  " + f.hint();
            lbl.setText((actual.isEmpty() ? "" : "实际传入: " + actual) + suffix);
        }
    }

    void file(boolean read) {
        try {
            var chooser = new JFileChooser();
            if (read) {
                if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
                var path = chooser.getSelectedFile().toPath();
                if (Files.size(path) > 2_000_000) throw new IllegalArgumentException("用例文件过大");
                String json = Files.readString(path);
                String script = JsonParser.parseString(json).getAsJsonObject().get("script").getAsString();
                int i = caseIndex(script);
                var args = Schema.Input.fromJson(json, scripts.getItemAt(i).script());
                scripts.setSelectedIndex(i);
                custom.setSelected(true);
                raw.setEditable(true);
                raw.setText(Session.PRETTY.toJson(args));
                raw.setCaretPosition(0);
                tabBar.setSelectedIndex(1);
                updatePreview();
            } else {
                Schema.Input args = input(true);
                String payload = Session.PRETTY.toJson(new Schema.Input(projectPath(selectedScript()), args.keys(), args.argv()));
                chooser.setSelectedFile(new java.io.File("case.local.json"));
                if (chooser.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
                    Files.writeString(chooser.getSelectedFile().toPath(), payload, StandardOpenOption.CREATE_NEW);
                    setStatus("已保存用例 · " + chooser.getSelectedFile().getName(), WorkbenchUi.DOT_READY, false);
                }
            }
        } catch (Exception e) {
            error(e);
        }
    }

    void run() { execute(false); }

    void execute(boolean debugging) {
        try {
            FileDocumentManager.getInstance().saveAllDocuments();
            Schema s = selectedScript();
            Schema.Input args = input(true);
            if (!custom.isSelected()) raw.setText(Session.PRETTY.toJson(args));
            var profile = selected();
            Mode mode = (Mode) modes.getSelectedItem();
            boolean live = mode == Mode.LIVE;
            if (mode != Mode.OFFLINE && profile == null) throw new IllegalArgumentException("请先选择 Redis 连接");
            if (live && Messages.showYesNoDialog(project,
                    "连接 " + profile.name() + "\n地址 " + profile.profile().nodes() + "\n目标 KEYS\n" +
                    String.join("\n", args.keys()) +
                    "\n\nLua 的读写将直接作用于 Redis。写入立即生效，停止和异常不会回滚。" +
                    "\n断点暂停期间其他客户端可以修改数据，整段脚本不具备原子性。",
                    "执行真实 Redis 读写", "执行真实读写", "取消", Messages.getWarningIcon()) != Messages.YES) return;
            var points = debugging ? IdeaDebug.lines(project) : List.<Session.Breakpoint>of();
            updateBreakpointBadge(s);
            Path runtime = IdeaDebug.runtime();
            if (!Files.isRegularFile(runtime.resolve("lua.exe")) || !System.getProperty("os.name").startsWith("Windows")) {
                throw new IllegalStateException("当前安装包需要 Windows x64");
            }
            int ticket = epoch + 1;
            long startNs = System.nanoTime();
            String sourceName = mode == Mode.OFFLINE ? "离线" : profile.name();
            work(live ? "准备真实 Redis 读写…" : mode == Mode.OFFLINE ? "准备离线快照…" : "只读获取 Redis 快照…", () -> {
                var db = mode == Mode.SNAPSHOT ? Snapshots.read(profile.profile(), profile.password(), args.keys()) : Snapshots.empty(args.keys());
                var req = Session.prepare(s, args, db, points, live);
                try (Session session = new Session();
                     Snapshots.Live remote = live ? new Snapshots.Live(profile.profile(), profile.password(), args.keys()) : null) {
                    if (ticket != epoch || disposed) return null;
                    active = session;
                    if (debugging) {
                        ApplicationManager.getApplication().invokeAndWait(() -> {
                            if (ticket != epoch || disposed) return;
                            setStatus(live ? "真实 Redis 调试中 · 写入立即生效" : "本地调试中 · 等待业务断点或执行结果",
                                    live ? WorkbenchUi.DOT_WARN : WorkbenchUi.DOT_BUSY, live);
                            IdeaDebug.launch(project, runtime, session, s.toString());
                        });
                    } else {
                        session.start(runtime.resolve("lua.exe"), runtime.resolve("launch.lua"));
                    }
                    var reply = session.exchange(req, debugging, remote);
                    long elapsedMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs));
                    return Session.analyze(req, reply, sourceName, elapsedMs);
                }
            }, report -> {
                if (report == null) return;
                resultView.showReport(report);
                tabBar.setDot(2, !report.success() ? WorkbenchUi.DOT_ERROR : live ? WorkbenchUi.DOT_WARN : WorkbenchUi.DOT_READY);
                tabBar.setSelectedIndex(2);

                String snippet = report.success() ? report.returnValue() : "执行失败";
                if (snippet.length() > 26) snippet = snippet.substring(0, 25) + "…";
                lastResultText.setText("上次结果 · " + snippet + " · 写操作 " + report.writes() + " · " + report.elapsedMs() + "ms");
                lastResultBar.setVisible(true);

                if (!report.success()) {
                    setStatus(live ? "真实执行失败 · 查看错误详情" : "本地执行失败 · 查看错误详情", WorkbenchUi.DOT_ERROR, true);
                } else if (live) {
                    setStatus("真实执行结束 · 已完成的命令已生效 (" + report.elapsedMs() + "ms)", WorkbenchUi.DOT_WARN, true);
                } else {
                    setStatus("执行结束 · 没有回写 Redis (" + report.elapsedMs() + "ms)", WorkbenchUi.DOT_READY, false);
                }
            });
        } catch (Exception ex) {
            error(ex);
        }
    }

    <T> void work(String label, Callable<T> task, Consumer<T> success) {
        int id = ++epoch;
        busy(true);
        setStatus(label, WorkbenchUi.DOT_BUSY, false);
        var app = ApplicationManager.getApplication();
        app.executeOnPooledThread(() -> {
            try {
                T result = task.call();
                app.invokeLater(() -> {
                    if (!disposed && epoch == id) {
                        active = null;
                        busy(false);
                        success.accept(result);
                    }
                });
            } catch (Exception e) {
                app.invokeLater(() -> {
                    if (!disposed && epoch == id) {
                        active = null;
                        busy(false);
                        error(e);
                    }
                });
            }
        });
    }

    void error(Exception e) {
        String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        resultView.showError(msg);
        tabBar.setDot(2, WorkbenchUi.DOT_ERROR);
        tabBar.setSelectedIndex(2);
        setStatus("操作失败 · 详见结果页", WorkbenchUi.DOT_ERROR, true);
    }

    void cancel() {
        ++epoch;
        Session previous = active;
        active = null;
        if (previous != null) previous.close();
        busy(false);
        boolean live = modes.getSelectedItem() == Mode.LIVE;
        setStatus(live ? "已取消 · 真实写入不会回滚" : "已取消 · 调试会话已停止",
                live ? WorkbenchUi.DOT_WARN : WorkbenchUi.DOT_READY, live);
    }

    @Override public void dispose() {
        disposed = true;
        cancel();
    }
}

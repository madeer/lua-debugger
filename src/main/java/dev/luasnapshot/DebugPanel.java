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
        OFFLINE("mode.offline.label", "mode.offline.short"),
        SNAPSHOT("mode.snapshot.label", "mode.snapshot.short"),
        LIVE("mode.live.label", "mode.live.short");
        final String labelKey;
        final String shortKey;
        Mode(String labelKey, String shortKey) { this.labelKey = labelKey; this.shortKey = shortKey; }
        String label() { return I18n.t(labelKey); }
        String shortLabel() { return I18n.t(shortKey); }
        @Override public String toString() { return label(); }
    }
    final JComboBox<Mode> modes = new JComboBox<>(Mode.values());

    final JPanel fields = new JPanel(new GridBagLayout());
    final JTextArea raw = codeArea();
    final WorkbenchUi.ResultView resultView = new WorkbenchUi.ResultView();
    private final CardLayout tabCards = new CardLayout();
    private final JPanel tabContent = new JPanel(tabCards);
    final WorkbenchUi.TabBar tabBar;

    private final Map<String, JComponent> controls = new LinkedHashMap<>();
    private final List<Schema> allScripts = new ArrayList<>();
    final WorkbenchUi.ToggleSwitch custom = new WorkbenchUi.ToggleSwitch("");

    private final WorkbenchUi.PillButton debugBtn = new WorkbenchUi.PillButton("Debug", AllIcons.Actions.StartDebugger, WorkbenchUi.PillButton.Kind.PRIMARY);
    private final WorkbenchUi.PillButton runBtn = new WorkbenchUi.PillButton("", AllIcons.Actions.Execute, WorkbenchUi.PillButton.Kind.OUTLINE);
    private final WorkbenchUi.PillButton openBtn = new WorkbenchUi.PillButton("", AllIcons.Actions.EditSource, WorkbenchUi.PillButton.Kind.GHOST);
    private final WorkbenchUi.PillButton refreshBtn = new WorkbenchUi.PillButton("", AllIcons.Actions.Refresh, WorkbenchUi.PillButton.Kind.GHOST);
    private final WorkbenchUi.PillButton loadBtn = new WorkbenchUi.PillButton("", AllIcons.Actions.MenuOpen, WorkbenchUi.PillButton.Kind.GHOST);
    private final WorkbenchUi.PillButton saveBtn = new WorkbenchUi.PillButton("", AllIcons.Actions.MenuSaveall, WorkbenchUi.PillButton.Kind.GHOST);
    private final WorkbenchUi.PillBadge bpBadge = new WorkbenchUi.PillBadge("", WorkbenchUi.DANGER_BG, WorkbenchUi.DANGER_FG, WorkbenchUi.DANGER_BORDER, false, 8);

    // Slim Environment Strip + Collapsible Drawer
    private final WorkbenchUi.RoundedPanel envStrip = new WorkbenchUi.RoundedPanel(new BorderLayout(JBUI.scale(6), 0), 7, WorkbenchUi.CARD_BG, WorkbenchUi.CARD_BORDER);
    private final WorkbenchUi.PillBadge modeBadge = new WorkbenchUi.PillBadge("", WorkbenchUi.OFFLINE_BG, WorkbenchUi.OFFLINE_FG, false);
    private final JLabel envSummary = new JLabel();
    private final JLabel pingBadge = new JLabel();
    private final WorkbenchUi.PillButton quickTestBtn = new WorkbenchUi.PillButton("", AllIcons.RunConfigurations.TestState.Run, WorkbenchUi.PillButton.Kind.GHOST);
    private final WorkbenchUi.PillButton envToggleBtn = new WorkbenchUi.PillButton("", AllIcons.General.GearPlain, WorkbenchUi.PillButton.Kind.GHOST);
    private final WorkbenchUi.RoundedPanel envDrawer = new WorkbenchUi.RoundedPanel(new GridBagLayout(), 7, WorkbenchUi.SUBTLE_BG, WorkbenchUi.CARD_BORDER);
    private final JLabel modeRowLabel = new JLabel();
    private final JLabel sourceRowLabel = new JLabel();
    private WorkbenchUi.PillButton addConnBtn;
    private WorkbenchUi.PillButton editConnBtn;
    private WorkbenchUi.PillButton testConnBtn;
    private WorkbenchUi.PillButton removeConnBtn;

    // Live Preview Drawer in Tab 0
    private final JLabel previewKeys = new JLabel("KEYS: []");
    private final JLabel previewArgs = new JLabel("ARGV: []");
    private final JPanel previewBody = new JPanel();
    private final JLabel previewToggle = new JLabel("", AllIcons.General.ArrowDown, SwingConstants.LEFT);
    private final WorkbenchUi.PillButton copyCliBtn = new WorkbenchUi.PillButton("", AllIcons.Actions.Copy, WorkbenchUi.PillButton.Kind.GHOST);

    // JSON Tab Toolbar & Last Result Bar
    private final WorkbenchUi.PillButton formatJsonBtn = new WorkbenchUi.PillButton("", null, WorkbenchUi.PillButton.Kind.OUTLINE);
    private final WorkbenchUi.PillButton resetFormBtn = new WorkbenchUi.PillButton("", null, WorkbenchUi.PillButton.Kind.OUTLINE);
    private final WorkbenchUi.PillButton copyEvalBtn = new WorkbenchUi.PillButton("", null, WorkbenchUi.PillButton.Kind.OUTLINE);
    private final JLabel jsonErrorLabel = new JLabel();
    private final WorkbenchUi.RoundedPanel lastResultBar = new WorkbenchUi.RoundedPanel(new BorderLayout(JBUI.scale(6), 0), 6, WorkbenchUi.CARD_BG, WorkbenchUi.CARD_BORDER);
    private final JLabel lastResultText = new JLabel();

    // Bottom Thin Status Strip
    private final WorkbenchUi.DotLabel statusDot = new WorkbenchUi.DotLabel(WorkbenchUi.DOT_READY, 7);
    private final JLabel status = new JLabel();
    private final JLabel shortcutHint = new JLabel();

    private final List<JComponent> locked = new ArrayList<>();
    private final Map<String, Long> pingLatencyMs = new HashMap<>();
    private final Runnable localeListener = () -> SwingUtilities.invokeLater(this::applyLocale);
    private Session.Report lastReport;
    private volatile Session active;
    private volatile boolean disposed;
    private volatile int epoch;
    private boolean rendering;
    private boolean scriptFilterUpdating;
    private int scriptFilterRevision;
    private boolean busyState;
    private JTextField scriptSearchEditor;
    private Schema displayedScript;

    private record Choice(String value, String label) {
        @Override public String toString() { return label + "  ·  " + value; }
    }

    DebugPanel(Project project) {
        super(new BorderLayout(0, JBUI.scale(6)));
        this.project = project;
        setBorder(JBUI.Borders.empty(8, 10, 6, 10));

        tabBar = new WorkbenchUi.TabBar(index -> tabCards.show(tabContent, "tab" + index));
        tabBar.addTab(I18n.t("tab.params"));
        tabBar.addTab(I18n.t("tab.json"));
        tabBar.addTab(I18n.t("tab.result"));

        add(buildTopWorkbench(), BorderLayout.NORTH);
        add(buildCenterTabs(), BorderLayout.CENTER);
        add(buildStatusBar(), BorderLayout.SOUTH);

        configureCombos();
        wireEvents();

        I18n.addListener(localeListener);
        applyStaticTexts();
        selectProfile(Profiles.OFFLINE);
        setStatus(I18n.t("status.loading"), WorkbenchUi.DOT_READY, false);
        busy(false);
    }

    private JComponent buildTopWorkbench() {
        JPanel top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        top.setOpaque(false);

        // 1. Hero Action Bar: [ Script Selector ]  [ Debug ] [ Run ]
        JPanel hero = new JPanel(new BorderLayout(JBUI.scale(6), 0));
        hero.setOpaque(false);
        hero.setAlignmentX(Component.LEFT_ALIGNMENT);

        scripts.setMinimumSize(JBUI.size(110, 30));
        scripts.setPreferredSize(JBUI.size(200, 30));
        scripts.setMaximumRowCount(18);
        hero.add(scripts, BorderLayout.CENTER);

        JPanel primaryActions = new JPanel(new FlowLayout(FlowLayout.TRAILING, JBUI.scale(4), 0));
        primaryActions.setOpaque(false);
        runBtn.setBorder(JBUI.Borders.empty(5, 8));
        primaryActions.add(debugBtn);
        primaryActions.add(runBtn);
        hero.add(primaryActions, BorderLayout.EAST);
        top.add(hero);
        top.add(Box.createVerticalStrut(JBUI.scale(4)));

        // 2. Micro Utility Strip: Source · Refresh · Load · Save     [● 2 BP]
        JPanel micro = new JPanel(new BorderLayout(JBUI.scale(4), 0));
        micro.setOpaque(false);
        micro.setAlignmentX(Component.LEFT_ALIGNMENT);
        JPanel links = new JPanel(new FlowLayout(FlowLayout.LEADING, JBUI.scale(2), 0));
        links.setOpaque(false);
        links.add(openBtn);
        links.add(refreshBtn);
        links.add(loadBtn);
        links.add(saveBtn);
        micro.add(links, BorderLayout.WEST);

        bpBadge.setVisible(false);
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
        envSummary.setFont(WorkbenchUi.uiFont(-1, false));
        envSummary.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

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
        quickTestBtn.setBorder(JBUI.Borders.empty(2, 4));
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
        modeRowLabel.setFont(WorkbenchUi.uiFont(-1, false));
        modeRowLabel.setForeground(UIUtil.getContextHelpForeground());
        sourceRowLabel.setFont(WorkbenchUi.uiFont(-1, false));
        sourceRowLabel.setForeground(UIUtil.getContextHelpForeground());
        envDrawer.add(modeRowLabel, cell(0, 0, 0));
        envDrawer.add(modes, cell(1, 0, 1));
        envDrawer.add(sourceRowLabel, cell(0, 1, 0));
        envDrawer.add(connections, cell(1, 1, 1));

        JPanel connActions = new JPanel(new GridLayout(1, 4, JBUI.scale(4), 0));
        connActions.setOpaque(false);
        addConnBtn = outlineBtn("", () -> edit(null));
        editConnBtn = outlineBtn("", () -> edit(selected()));
        testConnBtn = outlineBtn("", this::test);
        removeConnBtn = outlineBtn("", this::remove);
        connActions.add(addConnBtn);
        connActions.add(editConnBtn);
        connActions.add(testConnBtn);
        connActions.add(removeConnBtn);
        full(envDrawer, 2, connActions, 0);

        JPanel drawerWrap = new JPanel(new BorderLayout());
        drawerWrap.setOpaque(false);
        drawerWrap.setBorder(JBUI.Borders.emptyTop(5));
        drawerWrap.setAlignmentX(Component.LEFT_ALIGNMENT);
        drawerWrap.add(envDrawer, BorderLayout.CENTER);
        top.add(drawerWrap);

        locked.addAll(List.of(scripts, connections, modes, custom, runBtn, openBtn, refreshBtn, loadBtn, saveBtn,
                quickTestBtn, addConnBtn, editConnBtn, testConnBtn, removeConnBtn, formatJsonBtn, resetFormBtn));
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

        shortcutHint.setFont(WorkbenchUi.uiFont(-2, false));
        shortcutHint.setForeground(UIUtil.getContextHelpForeground());
        bar.add(shortcutHint, BorderLayout.EAST);
        return bar;
    }

    private void configureCombos() {
        scripts.setEditable(true);
        ComboBoxEditor editor = new javax.swing.plaf.basic.BasicComboBoxEditor() {
            @Override protected JTextField createEditorComponent() {
                JBTextField field = new JBTextField();
                field.setBorder(JBUI.Borders.empty(0, 4));
                TextComponentEmptyText.setupPlaceholderVisibility(field);
                return field;
            }
        };
        scripts.setEditor(new ComboBoxEditor() {
            @Override public Component getEditorComponent() { return editor.getEditorComponent(); }
            @Override public void setItem(Object item) {
                // 更新候选项时禁止 Swing 回写搜索文本，以保留输入法组合文字、光标和选区。
                if (!scriptFilterUpdating) editor.setItem(item instanceof Schema s ? scriptDisplay(s) : item);
            }
            @Override public Object getItem() { return selectedScript(); }
            @Override public void selectAll() { editor.selectAll(); }
            @Override public void addActionListener(ActionListener l) { editor.addActionListener(l); }
            @Override public void removeActionListener(ActionListener l) { editor.removeActionListener(l); }
        });
        scriptSearchEditor = (JTextField) scripts.getEditor().getEditorComponent();
        scriptSearchEditor.setToolTipText(I18n.t("ui.script.search.tooltip"));
        scriptSearchEditor.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { scheduleScriptFilter(); }
            @Override public void removeUpdate(DocumentEvent e) { scheduleScriptFilter(); }
            @Override public void changedUpdate(DocumentEvent e) { scheduleScriptFilter(); }
        });
        scriptSearchEditor.addFocusListener(new FocusAdapter() {
            @Override public void focusGained(FocusEvent e) {
                SwingUtilities.invokeLater(() -> scriptSearchEditor.selectAll());
            }

            @Override public void focusLost(FocusEvent e) {
                if (!scripts.isPopupVisible() && selectedScript() != null) {
                    setScriptEditorText(scriptDisplay(selectedScript()));
                }
            }
        });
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
                    label.setText(I18n.t("ui.noScripts"));
                }
                return label;
            }
        });
        connections.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object v, int index, boolean sel, boolean focus) {
                Object display = Profiles.OFFLINE.equals(v) ? I18n.t("profile.offline") : v;
                return super.getListCellRendererComponent(list, display, index, sel, focus);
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

        scripts.addActionListener(e -> {
            if (rendering || scriptFilterUpdating) return;
            Schema selected = selectedScript();
            setScriptEditorText(selected == null ? "" : scriptDisplay(selected));
            // 失焦提交同一个脚本也会触发 ActionEvent，不能因此重建表单、清空参数。
            if (!Objects.equals(selected, displayedScript)) showFields();
        });
        connections.addActionListener(e -> profileChanged());
        modes.addActionListener(e -> modeHint());

        custom.addActionListener(e -> {
            raw.setEditable(custom.isSelected());
            formatJsonBtn.setEnabled(custom.isSelected() && !busyState);
            resetFormBtn.setEnabled(custom.isSelected() && !busyState);
            if (!custom.isSelected()) jsonErrorLabel.setVisible(false);
            updatePreview();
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

    private void applyStaticTexts() {
        if (scriptSearchEditor != null) {
            scriptSearchEditor.setToolTipText(I18n.t("ui.script.search.tooltip"));
            ((JBTextField) scriptSearchEditor).getEmptyText().setText(I18n.t("ui.script.search.placeholder"));
        }
        runBtn.setText(I18n.t("ui.run"));
        openBtn.setText(I18n.t("ui.source"));
        openBtn.setToolTipText(I18n.t("ui.source.tooltip"));
        refreshBtn.setText(I18n.t("ui.refresh"));
        refreshBtn.setToolTipText(I18n.t("ui.refresh.tooltip"));
        loadBtn.setText(I18n.t("ui.load"));
        loadBtn.setToolTipText(I18n.t("ui.load.tooltip"));
        saveBtn.setText(I18n.t("ui.save"));
        saveBtn.setToolTipText(I18n.t("ui.save.tooltip"));
        bpBadge.setToolTipText(I18n.t("ui.breakpoints.tooltip"));

        modeBadge.setToolTipText(I18n.t("env.mode.tooltip"));
        envSummary.setToolTipText(I18n.t("env.conn.tooltip"));
        quickTestBtn.setToolTipText(I18n.t("env.test.tooltip"));
        envToggleBtn.setToolTipText(I18n.t("env.drawer.tooltip"));
        modeRowLabel.setText(I18n.t("env.label.mode"));
        sourceRowLabel.setText(I18n.t("env.label.source"));
        addConnBtn.setText(I18n.t("env.btn.add"));
        editConnBtn.setText(I18n.t("env.btn.edit"));
        testConnBtn.setText(I18n.t("env.btn.test"));
        removeConnBtn.setText(I18n.t("env.btn.remove"));

        tabBar.setTitle(0, I18n.t("tab.params"));
        tabBar.setTitle(1, I18n.t("tab.json"));
        tabBar.setTitle(2, I18n.t("tab.result"));

        previewToggle.setText(I18n.t("params.preview.title"));
        copyCliBtn.setText(I18n.t("params.copyCli"));
        copyCliBtn.setToolTipText(I18n.t("params.copyCli.tooltip"));

        custom.setText(I18n.t("json.manual"));
        formatJsonBtn.setText(I18n.t("json.format"));
        formatJsonBtn.setToolTipText(I18n.t("json.format.tooltip"));
        resetFormBtn.setText(I18n.t("json.reset"));
        resetFormBtn.setToolTipText(I18n.t("json.reset.tooltip"));
        copyEvalBtn.setText(I18n.t("json.copyEval"));
        copyEvalBtn.setToolTipText(I18n.t("params.copyCli.tooltip"));

        shortcutHint.setText(I18n.t("status.shortcuts"));
    }

    /** 热切换语言：不丢失用户已填写的表单内容、选中脚本与当前结果页。 */
    void applyLocale() {
        if (disposed) return;
        int currentTab = tabBar.getSelectedIndex();
        boolean wasCustom = custom.isSelected();
        String savedRaw = raw.getText();
        Map<String, String> savedValues = captureFormValues();

        applyStaticTexts();
        modes.repaint();
        connections.repaint();
        scripts.repaint();

        if (selectedScript() == null) {
            showFields();
        } else {
            updateBreakpointBadge(selectedScript());
        }
        if (wasCustom) {
            custom.setSelected(true);
            raw.setEditable(!busyState);
            raw.setText(savedRaw);
        } else if (!savedValues.isEmpty()) {
            restoreFormValues(savedValues);
        }

        resultView.refreshLocale();
        refreshLastResultBar();
        modeHint();
        tabBar.setSelectedIndex(currentTab);
        revalidate();
        repaint();
    }

    private Map<String, String> captureFormValues() {
        Map<String, String> map = new LinkedHashMap<>();
        controls.forEach((n, c) -> {
            if (c instanceof JTextField t) map.put(n, t.getText());
            else if (c instanceof JComboBox<?> cb && cb.getSelectedItem() instanceof Choice ch) map.put(n, ch.value);
        });
        return map;
    }

    private void restoreFormValues(Map<String, String> values) {
        rendering = true;
        values.forEach((n, v) -> {
            JComponent c = controls.get(n);
            if (c instanceof JTextField t) t.setText(v);
            else if (c instanceof JComboBox<?> cb) {
                for (int i = 0; i < cb.getItemCount(); i++) {
                    if (cb.getItemAt(i) instanceof Choice ch && ch.value.equals(v)) {
                        cb.setSelectedIndex(i);
                        break;
                    }
                }
            }
        });
        rendering = false;
    }

    private void refreshLastResultBar() {
        if (lastReport == null) {
            lastResultBar.setVisible(false);
            return;
        }
        String snippet = lastReport.success() ? lastReport.returnValue() : I18n.t("json.lastResult.failed");
        if (snippet.length() > 26) snippet = snippet.substring(0, 25) + "…";
        lastResultText.setText(I18n.t("json.lastResult", snippet, lastReport.writes(), lastReport.elapsedMs()));
        lastResultBar.setVisible(true);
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
            JCheckBoxMenuItem item = new JCheckBoxMenuItem(m.label(), m == current);
            item.addActionListener(e -> {
                modes.setSelectedItem(m);
                if (m != Mode.OFFLINE && selected() == null) {
                    envDrawer.setVisible(true);
                    setStatus(I18n.t("status.selectConnPrompt"), WorkbenchUi.DOT_WARN, false);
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
            String display = Profiles.OFFLINE.equals(itemName) ? I18n.t("profile.offline") : itemName;
            JCheckBoxMenuItem item = new JCheckBoxMenuItem(display, Objects.equals(itemName, current));
            item.addActionListener(e -> connections.setSelectedItem(itemName));
            menu.add(item);
        }
        menu.addSeparator();
        JMenuItem add = new JMenuItem(I18n.t("env.menu.add"), AllIcons.General.Add);
        add.addActionListener(e -> edit(null));
        menu.add(add);
        JMenuItem manage = new JMenuItem(envDrawer.isVisible() ? I18n.t("env.menu.collapse") : I18n.t("env.menu.expand"), AllIcons.General.GearPlain);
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
            source.setText(I18n.t("params.copied"));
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
            jsonErrorLabel.setText(I18n.t("json.invalid", ex.getMessage()));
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

        if (live) {
            envStrip.setColors(WorkbenchUi.DANGER_BG, WorkbenchUi.DANGER_BORDER);
            modeBadge.setStyle(I18n.t("env.live.badge"), WorkbenchUi.LIVE_BG, WorkbenchUi.LIVE_FG, WorkbenchUi.DANGER_BORDER);
            envSummary.setText(I18n.t("env.live.summary", prof == null ? I18n.t("env.live.unselected") : prof.name()));
            envSummary.setForeground(WorkbenchUi.DANGER_FG);
        } else if (offline) {
            envStrip.setColors(WorkbenchUi.CARD_BG, WorkbenchUi.CARD_BORDER);
            modeBadge.setStyle(mode.shortLabel(), WorkbenchUi.OFFLINE_BG, WorkbenchUi.OFFLINE_FG, null);
            envSummary.setText(I18n.t("env.offline.summary"));
            envSummary.setForeground(UIUtil.getContextHelpForeground());
        } else {
            envStrip.setColors(WorkbenchUi.CARD_BG, WorkbenchUi.CARD_BORDER);
            modeBadge.setStyle(mode.shortLabel(), WorkbenchUi.SNAPSHOT_BG, WorkbenchUi.SNAPSHOT_FG, null);
            envSummary.setText(prof == null ? I18n.t("env.snapshot.empty") : prof.name() + (prof.profile().cluster() ? " (Cluster)" : ""));
            envSummary.setForeground(UIUtil.getLabelForeground());
        }

        if (!offline && prof != null) {
            quickTestBtn.setVisible(true);
            Long ms = pingLatencyMs.get(prof.name());
            if (ms != null && !live) {
                pingBadge.setText(I18n.t("env.ping.ok", ms));
                pingBadge.setVisible(true);
            } else {
                pingBadge.setVisible(false);
            }
        } else {
            quickTestBtn.setVisible(false);
            pingBadge.setVisible(false);
        }

        updatePrimaryActionStyle();

        if (!busyState) {
            if (live) {
                setStatus(I18n.t("status.ready.live"), WorkbenchUi.DOT_WARN, true);
            } else if (offline) {
                setStatus(I18n.t("status.ready.offline"), WorkbenchUi.DOT_READY, false);
            } else {
                setStatus(I18n.t("status.ready.snapshot"), WorkbenchUi.DOT_READY, false);
            }
        }
    }

    private void updatePrimaryActionStyle() {
        boolean live = modes.getSelectedItem() == Mode.LIVE;
        if (busyState) {
            debugBtn.setText(I18n.t("ui.stop"));
            debugBtn.setIcon(AllIcons.Actions.Suspend);
            debugBtn.setKind(WorkbenchUi.PillButton.Kind.DANGER);
            debugBtn.setToolTipText(I18n.t("ui.stop.tooltip"));
            debugBtn.setEnabled(true);
        } else if (live) {
            debugBtn.setText(I18n.t("ui.debug.live"));
            debugBtn.setIcon(AllIcons.General.Warning);
            debugBtn.setKind(WorkbenchUi.PillButton.Kind.DANGER);
            debugBtn.setToolTipText(I18n.t("ui.debug.live.tooltip"));
            debugBtn.setEnabled(selectedScript() != null);
        } else {
            debugBtn.setText(I18n.t("ui.debug"));
            debugBtn.setIcon(AllIcons.Actions.StartDebugger);
            debugBtn.setKind(WorkbenchUi.PillButton.Kind.PRIMARY);
            debugBtn.setToolTipText(I18n.t("ui.debug.tooltip"));
            debugBtn.setEnabled(selectedScript() != null);
        }
        runBtn.setToolTipText(live ? I18n.t("ui.run.live.tooltip") : I18n.t("ui.run.tooltip"));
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

    private static void full(JPanel panel, int y, Component comp, int stretch) {
        GridBagConstraints c = cell(0, y, 1);
        c.gridwidth = 2;
        c.weighty = stretch;
        panel.add(comp, c);
    }

    Schema selectedScript() {
        Object item = scripts.getSelectedItem();
        return item instanceof Schema s ? s : null;
    }

    private String projectPath(Schema s) {
        String base = project.getBasePath();
        if (base == null) return s.script();
        return Path.of(base).relativize(s.root().resolve(s.script())).toString().replace('\\', '/');
    }

    private String scriptDisplay(Schema s) {
        String path = projectPath(s);
        return s.title().isBlank() ? path : path + "  —  " + s.title();
    }

    private void setScriptEditorText(String text) {
        if (scriptSearchEditor == null) return;
        ++scriptFilterRevision;
        scriptFilterUpdating = true;
        try {
            scriptSearchEditor.setText(text);
            scriptSearchEditor.setCaretPosition(text.length());
        } finally {
            scriptFilterUpdating = false;
        }
    }

    private void setScriptModel(List<Schema> items, Schema selected) {
        updateScriptModel(items, selected);
        setScriptEditorText(selected == null ? "" : scriptDisplay(selected));
    }

    private void updateScriptModel(List<Schema> items, Schema selected) {
        scriptFilterUpdating = true;
        try {
            DefaultComboBoxModel<Schema> model = new DefaultComboBoxModel<>();
            items.forEach(model::addElement);
            model.setSelectedItem(selected);
            scripts.setModel(model);
        } finally {
            scriptFilterUpdating = false;
        }
    }

    private void scheduleScriptFilter() {
        if (scriptFilterUpdating || rendering || disposed) return;
        int revision = ++scriptFilterRevision;
        // DocumentListener 通知期间不能替换模型：Swing 配置编辑器时会再次写入同一文档。
        SwingUtilities.invokeLater(() -> {
            if (!disposed && revision == scriptFilterRevision) filterScripts();
        });
    }

    private void filterScripts() {
        if (scriptFilterUpdating || rendering || scriptSearchEditor == null) return;
        String typedText = scriptSearchEditor.getText();
        String query = typedText.strip().toLowerCase(Locale.ROOT);
        Schema current = selectedScript();
        List<Schema> matches = allScripts.stream()
                .filter(s -> query.isEmpty()
                        || projectPath(s).toLowerCase(Locale.ROOT).contains(query)
                        || s.script().toLowerCase(Locale.ROOT).contains(query)
                        || s.title().toLowerCase(Locale.ROOT).contains(query))
                .toList();
        Schema selected = current != null && matches.contains(current)
                ? current : matches.isEmpty() ? null : matches.getFirst();

        updateScriptModel(matches, selected);
        // 更换模型会关闭已经展开的下拉框；输入结束后按最新匹配结果恢复，不能依赖旧状态。
        if (!disposed && scriptSearchEditor.hasFocus() && !matches.isEmpty() && !scripts.isPopupVisible())
            scripts.showPopup();
        else if (matches.isEmpty()) scripts.hidePopup();
    }

    private int caseIndex(String name) {
        int match = -1;
        for (int i = 0; i < allScripts.size(); i++) {
            Schema s = allScripts.get(i);
            if (projectPath(s).equals(name)) return i;
            if (s.script().equals(name)) match = match == -1 ? i : -2;
        }
        if (match == -2) throw new IllegalArgumentException(I18n.t("panel.err.ambiguousCase"));
        if (match == -1) throw new IllegalArgumentException(I18n.t("panel.err.caseNotFound"));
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
        work(I18n.t("status.savingConn"), () -> {
            if (clear || !pass.isEmpty()) n.password(clear ? null : pass);
            return n;
        }, saved -> {
            var all = Profiles.read();
            all.put(saved.name(), saved);
            Profiles.write(all);
            pingLatencyMs.remove(saved.name());
            selectProfile(saved.name());
            setStatus(I18n.t("status.savedConn"), WorkbenchUi.DOT_READY, false);
        });
    }

    void remove() {
        var n = selected();
        if (n == null) return;
        if (Messages.showYesNoDialog(project, I18n.t("dialog.removeConn.msg"), n.name(), Messages.getQuestionIcon()) != Messages.YES) return;
        work(I18n.t("status.removingConn"), () -> { n.password(null); return n; }, old -> {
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
            setStatus(I18n.t("status.offlineNoTest"), WorkbenchUi.DOT_WARN, false);
            return;
        }
        long start = System.nanoTime();
        work(I18n.t("status.testingConn"), () -> {
            Snapshots.ping(n.profile(), n.password());
            return Math.max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        }, elapsed -> {
            pingLatencyMs.put(n.name(), elapsed);
            modeHint();
            setStatus(I18n.t("status.pingOk", n.name(), elapsed), WorkbenchUi.DOT_READY, false);
        });
    }

    void refresh(Path chosen) {
        if (project.getBasePath() == null) return;
        if (active != null) {
            setStatus(I18n.t("status.busySwitch"), WorkbenchUi.DOT_WARN, false);
            return;
        }
        Path target = chosen != null ? chosen : selectedScript() == null ? null : selectedScript().root().resolve(selectedScript().script());
        work(I18n.t("status.scanning"), () -> Schema.scan(Path.of(project.getBasePath())), all -> {
            rendering = true;
            allScripts.clear();
            allScripts.addAll(all);
            Schema selected = null;
            for (Schema s : all) if (s.root().resolve(s.script()).equals(target)) selected = s;
            setScriptModel(all, selected);
            rendering = false;
            showFields();
            if (chosen != null && selected == null) {
                setStatus(I18n.t("status.unrecognizedScript"), WorkbenchUi.DOT_WARN, false);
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
                bpBadge.setText(I18n.t("ui.breakpoints", count));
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
        custom.setSelected(false);
        raw.setEditable(false);
        raw.setText("");
        jsonErrorLabel.setVisible(false);
        lastReport = null;
        resultView.showEmpty();
        lastResultBar.setVisible(false);
        tabBar.setDot(2, null);

        Schema s = selectedScript();
        displayedScript = s;
        updateBreakpointBadge(s);
        if (s == null) {
            tabBar.setBadge(0, "");
            previewKeys.setText("KEYS: []");
            previewArgs.setText("ARGV: []");
            WorkbenchUi.RoundedPanel empty = new WorkbenchUi.RoundedPanel(new BorderLayout(0, JBUI.scale(4)), 8, WorkbenchUi.SUBTLE_BG, WorkbenchUi.CARD_BORDER).fitHeight();
            empty.setBorder(JBUI.Borders.empty(18, 12));
            JLabel t = new JLabel(I18n.t("params.empty.title"), SwingConstants.CENTER);
            t.setFont(WorkbenchUi.uiFont(0, true));
            JLabel sub = new JLabel(I18n.t("params.empty.subtitle"), SwingConstants.CENTER);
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
            setStatus(I18n.t("params.empty.subtitle"), WorkbenchUi.DOT_WARN, false);
        } else {
            tabBar.setBadge(0, Integer.toString(s.fields().size()));
            int rowIdx = 0;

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
                    info.add(new WorkbenchUi.PillBadge(I18n.t("params.dynamic.badge"), WorkbenchUi.DANGER_BG, WorkbenchUi.DANGER_FG, false), BorderLayout.EAST);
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

            }

            if (s.fields().isEmpty()) {
                JLabel noFields = new JLabel(I18n.t("params.none"));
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
        if (s == null) throw new IllegalArgumentException(I18n.t("panel.err.selectScript"));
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
                setStatus(I18n.t("status.manual"), WorkbenchUi.DOT_BUSY, false);
            }
            return;
        }
        try {
            Schema s = selectedScript();
            Schema.Input built = input(false);
            raw.setText(Session.PRETTY.toJson(built));
            raw.setCaretPosition(0);
            updateLivePreviewLabels(built);
            modeHint();
        } catch (Exception ex) {
            setStatus(ex.getMessage(), WorkbenchUi.DOT_ERROR, true);
            raw.setText("");
        }
    }

    void file(boolean read) {
        try {
            var chooser = new JFileChooser();
            if (read) {
                if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
                var path = chooser.getSelectedFile().toPath();
                if (Files.size(path) > 2_000_000) throw new IllegalArgumentException(I18n.t("panel.err.caseTooLarge"));
                String json = Files.readString(path);
                String script = JsonParser.parseString(json).getAsJsonObject().get("script").getAsString();
                int i = caseIndex(script);
                Schema target = allScripts.get(i);
                var args = Schema.Input.fromJson(json, target.script());
                rendering = true;
                setScriptModel(allScripts, target);
                rendering = false;
                showFields();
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
                    setStatus(I18n.t("status.caseSaved", chooser.getSelectedFile().getName()), WorkbenchUi.DOT_READY, false);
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
            if (mode != Mode.OFFLINE && profile == null) throw new IllegalArgumentException(I18n.t("panel.err.selectConn"));
            if (live && Messages.showYesNoDialog(project,
                    I18n.t("dialog.live.msg", profile.name(), profile.profile().nodes(), String.join("\n", args.keys())),
                    I18n.t("dialog.live.title"), I18n.t("dialog.live.ok"), I18n.t("dialog.live.cancel"),
                    Messages.getWarningIcon()) != Messages.YES) return;
            var points = debugging ? IdeaDebug.lines(project) : List.<Session.Breakpoint>of();
            updateBreakpointBadge(s);
            Path runtime = IdeaDebug.runtime();
            if (!Files.isRegularFile(runtime.resolve("lua.exe")) || !System.getProperty("os.name").startsWith("Windows")) {
                throw new IllegalStateException(I18n.t("panel.err.winOnly"));
            }
            int ticket = epoch + 1;
            long startNs = System.nanoTime();
            String sourceName = mode == Mode.OFFLINE ? I18n.t("session.source.offline") : profile.name();
            work(live ? I18n.t("status.prepLive") : mode == Mode.OFFLINE ? I18n.t("status.prepOffline") : I18n.t("status.prepSnapshot"), () -> {
                var db = mode == Mode.SNAPSHOT ? Snapshots.read(profile.profile(), profile.password(), args.keys()) : Snapshots.empty(args.keys());
                var req = Session.prepare(s, args, db, points, live);
                try (Session session = new Session();
                     Snapshots.Live remote = live ? new Snapshots.Live(profile.profile(), profile.password(), args.keys()) : null) {
                    if (ticket != epoch || disposed) return null;
                    active = session;
                    if (debugging) {
                        ApplicationManager.getApplication().invokeAndWait(() -> {
                            if (ticket != epoch || disposed) return;
                            setStatus(live ? I18n.t("status.debugLive") : I18n.t("status.debugLocal"),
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
                lastReport = report;
                resultView.showReport(report);
                tabBar.setDot(2, !report.success() ? WorkbenchUi.DOT_ERROR : live ? WorkbenchUi.DOT_WARN : WorkbenchUi.DOT_READY);
                tabBar.setSelectedIndex(2);
                refreshLastResultBar();

                if (!report.success()) {
                    setStatus(live ? I18n.t("status.doneLiveFail") : I18n.t("status.doneLocalFail"), WorkbenchUi.DOT_ERROR, true);
                } else if (live) {
                    setStatus(I18n.t("status.doneLiveOk", report.elapsedMs()), WorkbenchUi.DOT_WARN, true);
                } else {
                    setStatus(I18n.t("status.doneLocalOk", report.elapsedMs()), WorkbenchUi.DOT_READY, false);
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
        lastReport = null;
        resultView.showError(msg);
        tabBar.setDot(2, WorkbenchUi.DOT_ERROR);
        tabBar.setSelectedIndex(2);
        setStatus(I18n.t("status.errorSeeResult"), WorkbenchUi.DOT_ERROR, true);
    }

    void cancel() {
        ++epoch;
        Session previous = active;
        active = null;
        if (previous != null) previous.close();
        busy(false);
        boolean live = modes.getSelectedItem() == Mode.LIVE;
        setStatus(live ? I18n.t("status.cancelledLive") : I18n.t("status.cancelledLocal"),
                live ? WorkbenchUi.DOT_WARN : WorkbenchUi.DOT_READY, live);
    }

    @Override public void dispose() {
        disposed = true;
        I18n.removeListener(localeListener);
        cancel();
    }
}

package dev.luasnapshot;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.*;
import java.util.*;
import java.util.List;
import java.util.function.IntConsumer;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/** 方案 B（调试工作台极速流）专用 UI 组件与双主题色板。 */
final class WorkbenchUi {
    static final Color CARD_BG = new JBColor(0xFFFFFF, 0x26282E);
    static final Color CARD_BORDER = new JBColor(0xD8DCE3, 0x393B40);
    static final Color SUBTLE_BG = new JBColor(0xF3F5F8, 0x1E1F22);
    static final Color CODE_BG = new JBColor(0xF7F8FA, 0x16181C);
    static final Color ROW_HOVER = new JBColor(0xEEF2F8, 0x2F323A);
    static final Color DIVIDER = new JBColor(0xE5E8EE, 0x32353B);

    static final Color BLUE = new JBColor(0x3574F0, 0x3574F0);
    static final Color BLUE_HOVER = new JBColor(0x2B66DC, 0x4682F5);
    static final Color BLUE_TEXT = Color.WHITE;

    static final Color DANGER = new JBColor(0xD63B3B, 0xC94040);
    static final Color DANGER_HOVER = new JBColor(0xBF3030, 0xDA4C4C);
    static final Color DANGER_BG = new JBColor(0xFDECEC, 0x3A2022);
    static final Color DANGER_BORDER = new JBColor(0xF0A8A8, 0x7A3336);
    static final Color DANGER_FG = new JBColor(0xB42318, 0xF59894);

    static final Color KEY_BG = new JBColor(0xE8F0FE, 0x21324D);
    static final Color KEY_FG = new JBColor(0x1D5BD6, 0x7DB0FF);
    static final Color ARG_BG = new JBColor(0xE4F5F1, 0x1B3835);
    static final Color ARG_FG = new JBColor(0x127A66, 0x4CD4B8);
    static final Color BOTH_BG = new JBColor(0xF1ECFE, 0x2F2747);
    static final Color BOTH_FG = new JBColor(0x6D3CD6, 0xB79AFF);

    static final Color OFFLINE_BG = new JBColor(0xEBEEF3, 0x32353D);
    static final Color OFFLINE_FG = new JBColor(0x4E5663, 0xB8C0CC);
    static final Color SNAPSHOT_BG = new JBColor(0xE4F2FC, 0x1E3647);
    static final Color SNAPSHOT_FG = new JBColor(0x1668A8, 0x6EC0F5);
    static final Color LIVE_BG = new JBColor(0xFCE6E6, 0x542225);
    static final Color LIVE_FG = new JBColor(0xB82424, 0xFF938E);

    static final Color SUCCESS_BG = new JBColor(0xEAF7EE, 0x1D3326);
    static final Color SUCCESS_BORDER = new JBColor(0xA6DFB8, 0x2F5E42);
    static final Color SUCCESS_FG = new JBColor(0x18794E, 0x6DD59B);

    static final Color MOD_BG = new JBColor(0xEAF2FE, 0x1E2F47);
    static final Color MOD_FG = new JBColor(0x1D5BD6, 0x7CB1FF);
    static final Color DIFF_ADD_ROW = new JBColor(0xEEFAF1, 0x1B3024);
    static final Color DIFF_MOD_ROW = new JBColor(0xEFF5FE, 0x1D2B40);
    static final Color DIFF_DEL_ROW = new JBColor(0xFDF0F0, 0x381E20);

    static final Color DOT_READY = new JBColor(0x2DA44E, 0x57C983);
    static final Color DOT_BUSY = new JBColor(0x3574F0, 0x6BA1FF);
    static final Color DOT_WARN = new JBColor(0xD97706, 0xF5A623);
    static final Color DOT_ERROR = new JBColor(0xD63B3B, 0xF26D6D);

    private WorkbenchUi() {}

    static Font monoFont(int sizeDelta) {
        int base = Math.max(11, JBUI.Fonts.label().getSize() + sizeDelta);
        return new Font(Font.MONOSPACED, Font.PLAIN, base);
    }

    static Font uiFont(int sizeDelta, boolean bold) {
        Font f = JBUI.Fonts.label();
        return f.deriveFont(bold ? Font.BOLD : Font.PLAIN, Math.max(10f, f.getSize2D() + sizeDelta));
    }

    static void copyToClipboard(String text) {
        if (text == null) return;
        CopyPasteManager.getInstance().setContents(new StringSelection(text));
    }

    static String formatRedisCli(Schema schema, Schema.Input input) {
        StringBuilder sb = new StringBuilder("redis-cli --eval ");
        sb.append(quoteCli(schema == null ? input.script() : schema.script()));
        if (!input.keys().isEmpty()) {
            for (String k : input.keys()) sb.append(' ').append(quoteCli(k));
        }
        sb.append(" ,");
        for (String a : input.argv()) sb.append(' ').append(quoteCli(a));
        return sb.toString();
    }

    private static String quoteCli(String value) {
        if (value.isEmpty()) return "\"\"";
        boolean safe = true;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == ':' || c == '_' || c == '-' || c == '.' || c == '/')) {
                safe = false;
                break;
            }
        }
        if (safe) return value;
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** 圆角卡片容器（支持动态切换边框/背景色）。 */
    static class RoundedPanel extends JPanel {
        private final int radius;
        private Color fill;
        private Color stroke;
        private boolean fitPreferredHeight;

        RoundedPanel(LayoutManager layout, int radius, Color fill, Color stroke) {
            super(layout);
            this.radius = radius;
            this.fill = fill;
            this.stroke = stroke;
            setOpaque(false);
        }

        RoundedPanel fitHeight() {
            this.fitPreferredHeight = true;
            return this;
        }

        @Override public Dimension getMaximumSize() {
            if (fitPreferredHeight) {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
            return super.getMaximumSize();
        }

        void setColors(Color fill, Color stroke) {
            this.fill = fill;
            this.stroke = stroke;
            repaint();
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int r = JBUI.scale(radius);
                int w = getWidth();
                int h = getHeight();
                if (fill != null) {
                    g2.setColor(fill);
                    g2.fillRoundRect(0, 0, w - 1, h - 1, r, r);
                }
                if (stroke != null) {
                    g2.setColor(stroke);
                    g2.drawRoundRect(0, 0, w - 1, h - 1, r, r);
                }
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    /** 语义徽标胶囊（如 KEYS[1]、ARGV[2]、快照模式、HASH）。 */
    static final class PillBadge extends JLabel {
        private Color pillBg;
        private Color pillBorder;
        private final int radius;

        PillBadge(String text, Color bg, Color fg, boolean mono) {
            this(text, bg, fg, null, mono, 6);
        }

        PillBadge(String text, Color bg, Color fg, Color border, boolean mono, int radius) {
            super(text);
            this.pillBg = bg;
            this.pillBorder = border;
            this.radius = radius;
            setForeground(fg);
            setFont(mono ? monoFont(-1) : uiFont(-1, true));
            setOpaque(false);
            setHorizontalAlignment(SwingConstants.CENTER);
            setBorder(JBUI.Borders.empty(2, 6));
        }

        void setStyle(String text, Color bg, Color fg, Color border) {
            setText(text);
            this.pillBg = bg;
            this.pillBorder = border;
            setForeground(fg);
            revalidate();
            repaint();
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int r = JBUI.scale(radius);
                if (pillBg != null) {
                    g2.setColor(pillBg);
                    g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, r, r);
                }
                if (pillBorder != null) {
                    g2.setColor(pillBorder);
                    g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, r, r);
                }
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    /** 自定义现代按钮（支持主操作蓝色、危险态红色、幽灵图标/轻量按钮）。 */
    static final class PillButton extends JButton {
        enum Kind { PRIMARY, DANGER, OUTLINE, GHOST }
        private Kind kind;
        private boolean hovered;

        PillButton(String text, Icon icon, Kind kind) {
            super(text, icon);
            this.kind = kind;
            setOpaque(false);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setIconTextGap(JBUI.scale(5));
            applyStyle();
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hovered = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hovered = false; repaint(); }
            });
        }

        void setKind(Kind kind) {
            this.kind = kind;
            applyStyle();
            repaint();
        }

        private void applyStyle() {
            switch (kind) {
                case PRIMARY, DANGER -> {
                    setFont(uiFont(0, true));
                    setForeground(BLUE_TEXT);
                    setBorder(JBUI.Borders.empty(5, 11));
                }
                case OUTLINE -> {
                    setFont(uiFont(-1, false));
                    setForeground(UIUtil.getLabelForeground());
                    setBorder(JBUI.Borders.empty(4, 8));
                }
                case GHOST -> {
                    setFont(uiFont(-1, false));
                    setForeground(UIUtil.getContextHelpForeground());
                    setBorder(JBUI.Borders.empty(3, 6));
                }
            }
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int r = JBUI.scale(6);
                int w = getWidth();
                int h = getHeight();
                boolean enabled = isEnabled();
                if (!enabled) g2.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.48f));
                switch (kind) {
                    case PRIMARY -> {
                        g2.setColor(hovered && enabled ? BLUE_HOVER : BLUE);
                        g2.fillRoundRect(0, 0, w - 1, h - 1, r, r);
                    }
                    case DANGER -> {
                        g2.setColor(hovered && enabled ? DANGER_HOVER : DANGER);
                        g2.fillRoundRect(0, 0, w - 1, h - 1, r, r);
                    }
                    case OUTLINE -> {
                        g2.setColor(hovered && enabled ? ROW_HOVER : CARD_BG);
                        g2.fillRoundRect(0, 0, w - 1, h - 1, r, r);
                        g2.setColor(CARD_BORDER);
                        g2.drawRoundRect(0, 0, w - 1, h - 1, r, r);
                    }
                    case GHOST -> {
                        if (hovered && enabled) {
                            g2.setColor(ROW_HOVER);
                            g2.fillRoundRect(0, 0, w - 1, h - 1, r, r);
                        }
                    }
                }
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    /** 现代拨动开关（继承 JCheckBox，保持原生键盘与状态契约）。 */
    static final class ToggleSwitch extends JCheckBox {
        ToggleSwitch(String label) {
            super(label);
            setOpaque(false);
            setFocusPainted(false);
            setFont(uiFont(-1, true));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setIconTextGap(JBUI.scale(8));
            setIcon(new SwitchIcon(false));
            setSelectedIcon(new SwitchIcon(true));
            setDisabledIcon(new SwitchIcon(false));
            setDisabledSelectedIcon(new SwitchIcon(true));
        }

        private static final class SwitchIcon implements Icon {
            private final boolean on;
            SwitchIcon(boolean on) { this.on = on; }
            @Override public int getIconWidth() { return JBUI.scale(30); }
            @Override public int getIconHeight() { return JBUI.scale(16); }
            @Override public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                try {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    if (!c.isEnabled()) g2.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.45f));
                    int w = getIconWidth();
                    int h = getIconHeight();
                    g2.setColor(on ? BLUE : CARD_BORDER);
                    g2.fillRoundRect(x, y, w, h, h, h);
                    int knob = h - JBUI.scale(4);
                    int kx = on ? x + w - knob - JBUI.scale(2) : x + JBUI.scale(2);
                    g2.setColor(Color.WHITE);
                    g2.fillOval(kx, y + JBUI.scale(2), knob, knob);
                } finally {
                    g2.dispose();
                }
            }
        }
    }

    /** 细下划线 Tab 导航栏（支持数字角标与结果状态圆点）。 */
    static final class TabBar extends JPanel {
        private final List<TabItem> items = new ArrayList<>();
        private int selectedIndex;
        private final IntConsumer onSelect;

        TabBar(IntConsumer onSelect) {
            super(new FlowLayout(FlowLayout.LEADING, JBUI.scale(4), 0));
            this.onSelect = onSelect;
            setOpaque(false);
            setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, DIVIDER));
        }

        void addTab(String title) {
            int idx = items.size();
            TabItem item = new TabItem(title, idx);
            items.add(item);
            add(item);
            updateSelection();
        }

        void setSelectedIndex(int index) {
            if (index < 0 || index >= items.size()) return;
            selectedIndex = index;
            updateSelection();
            onSelect.accept(index);
        }

        int getSelectedIndex() { return selectedIndex; }

        void setBadge(int index, String count) {
            if (index >= 0 && index < items.size()) items.get(index).setCount(count);
        }

        void setTitle(int index, String title) {
            if (index >= 0 && index < items.size()) items.get(index).setTitle(title);
        }

        void setDot(int index, Color dotColor) {
            if (index >= 0 && index < items.size()) items.get(index).setDotColor(dotColor);
        }

        private void updateSelection() {
            for (int i = 0; i < items.size(); i++) items.get(i).setActive(i == selectedIndex);
            repaint();
        }

        private final class TabItem extends JPanel {
            private final JLabel titleLabel = new JLabel();
            private final PillBadge countBadge = new PillBadge("", SUBTLE_BG, UIUtil.getContextHelpForeground(), null, false, 8);
            private final DotLabel dot = new DotLabel(null, 6);
            private boolean active;
            private boolean hovered;

            TabItem(String title, int index) {
                super(new FlowLayout(FlowLayout.CENTER, JBUI.scale(5), 0));
                setOpaque(false);
                setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                setBorder(JBUI.Borders.empty(6, 8, 7, 8));
                titleLabel.setText(title);
                titleLabel.setFont(uiFont(0, false));
                countBadge.setVisible(false);
                dot.setVisible(false);
                add(titleLabel);
                add(countBadge);
                add(dot);
                addMouseListener(new MouseAdapter() {
                    @Override public void mousePressed(MouseEvent e) { setSelectedIndex(index); }
                    @Override public void mouseEntered(MouseEvent e) { hovered = true; repaint(); }
                    @Override public void mouseExited(MouseEvent e) { hovered = false; repaint(); }
                });
            }

            void setTitle(String title) {
                titleLabel.setText(title);
                revalidate();
                repaint();
            }

            void setCount(String count) {
                boolean show = count != null && !count.isEmpty();
                countBadge.setVisible(show);
                if (show) countBadge.setText(count);
                revalidate();
                repaint();
            }

            void setDotColor(Color c) {
                dot.setDotColor(c);
                dot.setVisible(c != null);
                revalidate();
                repaint();
            }

            void setActive(boolean active) {
                this.active = active;
                titleLabel.setFont(uiFont(0, active));
                titleLabel.setForeground(active ? UIUtil.getLabelForeground() : UIUtil.getContextHelpForeground());
                repaint();
            }

            @Override protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g.create();
                try {
                    if (hovered && !active) {
                        g2.setColor(ROW_HOVER);
                        g2.fillRoundRect(JBUI.scale(2), JBUI.scale(2), getWidth() - JBUI.scale(4), getHeight() - JBUI.scale(6), JBUI.scale(6), JBUI.scale(6));
                    }
                    if (active) {
                        g2.setColor(BLUE);
                        int barH = JBUI.scale(2);
                        g2.fillRect(JBUI.scale(4), getHeight() - barH, getWidth() - JBUI.scale(8), barH);
                    }
                } finally {
                    g2.dispose();
                }
            }
        }
    }

    /** 抗锯齿圆点指示器。 */
    static final class DotLabel extends JComponent {
        private Color color;
        private final int size;

        DotLabel(Color color, int size) {
            this.color = color;
            this.size = size;
            setOpaque(false);
        }

        void setDotColor(Color color) {
            this.color = color;
            repaint();
        }

        @Override public Dimension getPreferredSize() {
            int s = JBUI.scale(size);
            return new Dimension(s, s);
        }

        @Override protected void paintComponent(Graphics g) {
            if (color == null) return;
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int s = JBUI.scale(size);
                g2.setColor(color);
                g2.fillOval(0, (getHeight() - s) / 2, s, s);
            } finally {
                g2.dispose();
            }
        }
    }

    /** JSON 编辑器左侧行号槽。 */
    static final class LineNumberGutter extends JComponent {
        private final JTextArea area;

        LineNumberGutter(JTextArea area) {
            this.area = area;
            setFont(area.getFont());
            setForeground(UIUtil.getContextHelpForeground());
            setBackground(CODE_BG);
            setOpaque(true);
            setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, DIVIDER));
            area.getDocument().addDocumentListener(new DocumentListener() {
                @Override public void insertUpdate(DocumentEvent e) { refresh(); }
                @Override public void removeUpdate(DocumentEvent e) { refresh(); }
                @Override public void changedUpdate(DocumentEvent e) { refresh(); }
            });
        }

        private void refresh() {
            revalidate();
            repaint();
        }

        @Override public Dimension getPreferredSize() {
            int lines = Math.max(1, area.getLineCount());
            int digits = Math.max(2, String.valueOf(lines).length());
            FontMetrics fm = getFontMetrics(area.getFont());
            int w = fm.charWidth('9') * digits + JBUI.scale(16);
            return new Dimension(w, Math.max(area.getPreferredSize().height, JBUI.scale(120)));
        }

        @Override protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g2.setFont(area.getFont());
                g2.setColor(getForeground());
                FontMetrics fm = g2.getFontMetrics();
                Insets insets = area.getInsets();
                int lineHeight = fm.getHeight();
                int ascent = fm.getAscent();
                int lines = Math.max(1, area.getLineCount());
                int rightPad = JBUI.scale(8);
                for (int i = 1; i <= lines; i++) {
                    String num = Integer.toString(i);
                    int x = getWidth() - rightPad - fm.stringWidth(num);
                    int y = insets.top + (i - 1) * lineHeight + ascent;
                    g2.drawString(num, x, y);
                }
            } finally {
                g2.dispose();
            }
        }
    }

    /** 结构化「结果与数据变化 Diff」视图。 */
    static final class ResultView extends JPanel {
        private final JPanel body = new JPanel();
        private final JBScrollPane scroll;
        private String rawText = "";
        private Session.Report lastReport;
        private String lastError;

        ResultView() {
            super(new BorderLayout());
            setOpaque(false);
            body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
            body.setOpaque(false);
            body.setBorder(JBUI.Borders.empty(8, 2, 8, 4));
            scroll = new JBScrollPane(body);
            scroll.setBorder(JBUI.Borders.empty());
            scroll.setOpaque(false);
            scroll.getViewport().setOpaque(false);
            scroll.getVerticalScrollBar().setUnitIncrement(JBUI.scale(16));
            add(scroll, BorderLayout.CENTER);
            showEmpty();
        }

        String rawText() { return rawText; }

        void refreshLocale() {
            if (lastReport != null) showReport(lastReport);
            else if (lastError != null) showError(lastError);
            else showEmpty();
        }

        void showEmpty() {
            rawText = "";
            lastReport = null;
            lastError = null;
            body.removeAll();
            RoundedPanel empty = new RoundedPanel(new BorderLayout(0, JBUI.scale(4)), 8, SUBTLE_BG, CARD_BORDER).fitHeight();
            empty.setBorder(JBUI.Borders.empty(18, 14));
            empty.setAlignmentX(Component.LEFT_ALIGNMENT);
            JLabel title = new JLabel(I18n.t("result.empty.title"));
            title.setFont(uiFont(0, true));
            title.setHorizontalAlignment(SwingConstants.CENTER);
            JLabel sub = new JLabel(I18n.t("result.empty.subtitle"));
            sub.setFont(uiFont(-1, false));
            sub.setForeground(UIUtil.getContextHelpForeground());
            sub.setHorizontalAlignment(SwingConstants.CENTER);
            empty.add(title, BorderLayout.NORTH);
            empty.add(sub, BorderLayout.CENTER);
            body.add(empty);
            body.add(Box.createVerticalGlue());
            refresh();
        }

        void showError(String message) {
            rawText = message == null ? "" : message;
            lastReport = null;
            lastError = rawText;
            body.removeAll();
            RoundedPanel banner = new RoundedPanel(new BorderLayout(JBUI.scale(8), 0), 8, DANGER_BG, DANGER_BORDER).fitHeight();
            banner.setBorder(JBUI.Borders.empty(8, 10));
            banner.setAlignmentX(Component.LEFT_ALIGNMENT);
            JLabel title = new JLabel(I18n.t("result.error.title"), AllIcons.General.Error, SwingConstants.LEFT);
            title.setFont(uiFont(0, true));
            title.setForeground(DANGER_FG);
            banner.add(title, BorderLayout.WEST);
            banner.add(copyButton(I18n.t("result.copy"), rawText), BorderLayout.EAST);
            body.add(banner);
            body.add(Box.createVerticalStrut(JBUI.scale(8)));
            body.add(codeCard(I18n.t("result.error.details"), rawText, DANGER_FG));
            body.add(Box.createVerticalGlue());
            refresh();
        }

        void showReport(Session.Report report) {
            rawText = report.rawText();
            lastReport = report;
            lastError = null;
            body.removeAll();

            // 1. 顶部汇总条
            boolean ok = report.success();
            RoundedPanel summary = new RoundedPanel(new BorderLayout(JBUI.scale(6), 0), 8,
                    ok ? SUCCESS_BG : DANGER_BG, ok ? SUCCESS_BORDER : DANGER_BORDER).fitHeight();
            summary.setBorder(JBUI.Borders.empty(7, 10));
            summary.setAlignmentX(Component.LEFT_ALIGNMENT);
            JPanel meta = new JPanel(new FlowLayout(FlowLayout.LEADING, JBUI.scale(8), 0));
            meta.setOpaque(false);
            JLabel badge = new JLabel(ok ? I18n.t("result.success") : I18n.t("result.failed"),
                    ok ? AllIcons.General.InspectionsOK : AllIcons.General.Error, SwingConstants.LEFT);
            badge.setFont(uiFont(0, true));
            badge.setForeground(ok ? SUCCESS_FG : DANGER_FG);
            meta.add(badge);
            meta.add(metaText(report.elapsedMs() + " ms"));
            if (report.live()) {
                meta.add(metaText(I18n.t("result.liveWrites", report.writes())));
            } else {
                meta.add(metaText(I18n.t("result.hits", report.hits(), report.totalKeys())));
                meta.add(metaText(I18n.t("result.localWrites", report.writes())));
            }
            summary.add(meta, BorderLayout.CENTER);
            summary.add(copyButton(I18n.t("result.copyReport"), rawText), BorderLayout.EAST);
            body.add(summary);
            body.add(Box.createVerticalStrut(JBUI.scale(8)));

            // 2. 真实模式提醒条
            if (report.live()) {
                RoundedPanel warn = new RoundedPanel(new BorderLayout(), 6, DANGER_BG, DANGER_BORDER).fitHeight();
                warn.setBorder(JBUI.Borders.empty(6, 10));
                warn.setAlignmentX(Component.LEFT_ALIGNMENT);
                JLabel wl = new JLabel(I18n.t("result.liveWarn"), AllIcons.General.Warning, SwingConstants.LEFT);
                wl.setFont(uiFont(-1, false));
                wl.setForeground(DANGER_FG);
                warn.add(wl, BorderLayout.CENTER);
                body.add(warn);
                body.add(Box.createVerticalStrut(JBUI.scale(8)));
            }

            // 3. 返回值 / Lua 错误卡片
            if (ok) {
                body.add(codeCard(I18n.t("result.returnValue"), report.returnValue(), UIUtil.getLabelForeground()));
            } else {
                body.add(codeCard("Lua Error", report.error(), DANGER_FG));
            }
            body.add(Box.createVerticalStrut(JBUI.scale(8)));

            // 4. Key 数据变化 Diff 卡片
            if (ok && !report.live()) {
                JLabel section = new JLabel(I18n.t("result.diffSection", report.diffs().size()));
                section.setFont(uiFont(-1, true));
                section.setForeground(UIUtil.getContextHelpForeground());
                section.setBorder(JBUI.Borders.empty(2, 2, 4, 0));
                section.setAlignmentX(Component.LEFT_ALIGNMENT);
                body.add(section);
                if (report.diffs().isEmpty()) {
                    RoundedPanel none = new RoundedPanel(new BorderLayout(), 6, SUBTLE_BG, CARD_BORDER).fitHeight();
                    none.setBorder(JBUI.Borders.empty(8, 10));
                    none.setAlignmentX(Component.LEFT_ALIGNMENT);
                    JLabel nl = new JLabel(I18n.t("result.noDiff"));
                    nl.setFont(uiFont(-1, false));
                    nl.setForeground(UIUtil.getContextHelpForeground());
                    none.add(nl, BorderLayout.CENTER);
                    body.add(none);
                } else {
                    for (Session.KeyDiff kd : report.diffs()) {
                        body.add(diffCard(kd));
                        body.add(Box.createVerticalStrut(JBUI.scale(6)));
                    }
                }
                body.add(Box.createVerticalStrut(JBUI.scale(4)));
            }

            // 5. 可折叠日志卡片
            body.add(collapsibleLogs(report.logCount(), report.logsJson()));
            body.add(Box.createVerticalGlue());
            refresh();
        }

        private static JLabel metaText(String text) {
            JLabel l = new JLabel(text);
            l.setFont(uiFont(-1, false));
            l.setForeground(UIUtil.getContextHelpForeground());
            return l;
        }

        private static PillButton copyButton(String label, String text) {
            PillButton btn = new PillButton(label, AllIcons.Actions.Copy, PillButton.Kind.GHOST);
            btn.addActionListener(e -> {
                copyToClipboard(text);
                String old = btn.getText();
                btn.setText(I18n.t("params.copied"));
                javax.swing.Timer t = new javax.swing.Timer(1200, ev -> btn.setText(old));
                t.setRepeats(false);
                t.start();
            });
            return btn;
        }

        private static JComponent codeCard(String title, String content, Color fg) {
            RoundedPanel card = new RoundedPanel(new BorderLayout(0, JBUI.scale(5)), 8, CARD_BG, CARD_BORDER).fitHeight();
            card.setBorder(JBUI.Borders.empty(7, 10, 8, 10));
            card.setAlignmentX(Component.LEFT_ALIGNMENT);
            JPanel head = new JPanel(new BorderLayout());
            head.setOpaque(false);
            JLabel t = new JLabel(title);
            t.setFont(uiFont(-1, true));
            t.setForeground(UIUtil.getContextHelpForeground());
            head.add(t, BorderLayout.WEST);
            head.add(copyButton(I18n.t("result.copy"), content), BorderLayout.EAST);
            card.add(head, BorderLayout.NORTH);

            JTextArea area = new JTextArea(content);
            area.setEditable(false);
            area.setLineWrap(true);
            area.setWrapStyleWord(true);
            area.setFont(monoFont(0));
            area.setForeground(fg);
            area.setBackground(CODE_BG);
            area.setBorder(JBUI.Borders.empty(6, 8));
            RoundedPanel box = new RoundedPanel(new BorderLayout(), 6, CODE_BG, DIVIDER);
            box.add(area, BorderLayout.CENTER);
            card.add(box, BorderLayout.CENTER);
            return card;
        }

        private static JComponent diffCard(Session.KeyDiff kd) {
            RoundedPanel card = new RoundedPanel(new BorderLayout(0, JBUI.scale(6)), 8, CARD_BG, CARD_BORDER).fitHeight();
            card.setBorder(JBUI.Borders.empty(7, 10, 8, 10));
            card.setAlignmentX(Component.LEFT_ALIGNMENT);

            JPanel header = new JPanel(new BorderLayout(JBUI.scale(6), 0));
            header.setOpaque(false);
            header.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            JLabel keyLabel = new JLabel(kd.key(), AllIcons.General.ArrowDown, SwingConstants.LEFT);
            keyLabel.setFont(monoFont(0).deriveFont(Font.BOLD));
            keyLabel.setToolTipText(kd.key());
            JPanel badges = new JPanel(new FlowLayout(FlowLayout.TRAILING, JBUI.scale(4), 0));
            badges.setOpaque(false);
            badges.add(new PillBadge(kd.type(), BOTH_BG, BOTH_FG, true));
            Color kBg = kd.kind() == Session.FieldDiff.Kind.ADDED ? SUCCESS_BG
                    : kd.kind() == Session.FieldDiff.Kind.REMOVED ? DANGER_BG : MOD_BG;
            Color kFg = kd.kind() == Session.FieldDiff.Kind.ADDED ? SUCCESS_FG
                    : kd.kind() == Session.FieldDiff.Kind.REMOVED ? DANGER_FG : MOD_FG;
            badges.add(new PillBadge(kd.kind().name(), kBg, kFg, true));
            header.add(keyLabel, BorderLayout.CENTER);
            header.add(badges, BorderLayout.EAST);
            card.add(header, BorderLayout.NORTH);

            JPanel rows = new JPanel(new GridBagLayout());
            rows.setOpaque(false);
            int r = 0;
            for (Session.FieldDiff diff : kd.changes()) {
                JPanel row = new JPanel(new BorderLayout(JBUI.scale(8), 0));
                Color rowBg = diff.kind() == Session.FieldDiff.Kind.ADDED ? DIFF_ADD_ROW
                        : diff.kind() == Session.FieldDiff.Kind.REMOVED ? DIFF_DEL_ROW : DIFF_MOD_ROW;
                row.setBackground(rowBg);
                row.setOpaque(true);
                row.setBorder(JBUI.Borders.empty(4, 7));

                JLabel name = new JLabel(diff.name());
                name.setFont(monoFont(-1).deriveFont(Font.BOLD));
                name.setPreferredSize(new Dimension(JBUI.scale(88), name.getPreferredSize().height));
                name.setToolTipText(diff.name());

                JPanel values = new JPanel(new FlowLayout(FlowLayout.LEADING, JBUI.scale(5), 0));
                values.setOpaque(false);
                JLabel before = new JLabel(abbreviate(diff.before(), 28));
                before.setFont(monoFont(-1));
                before.setForeground(UIUtil.getContextHelpForeground());
                before.setToolTipText(diff.before());
                JLabel arrow = new JLabel("→");
                arrow.setForeground(UIUtil.getContextHelpForeground());
                JLabel after = new JLabel(abbreviate(diff.after(), 36));
                after.setFont(monoFont(-1).deriveFont(Font.BOLD));
                after.setForeground(diff.kind() == Session.FieldDiff.Kind.ADDED ? SUCCESS_FG
                        : diff.kind() == Session.FieldDiff.Kind.REMOVED ? DANGER_FG : MOD_FG);
                after.setToolTipText(diff.after());
                values.add(before);
                values.add(arrow);
                values.add(after);

                row.add(name, BorderLayout.WEST);
                row.add(values, BorderLayout.CENTER);

                GridBagConstraints c = new GridBagConstraints();
                c.gridx = 0; c.gridy = r++; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
                c.insets = JBUI.insets(1, 0);
                rows.add(row, c);
            }
            card.add(rows, BorderLayout.CENTER);

            header.addMouseListener(new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    boolean next = !rows.isVisible();
                    rows.setVisible(next);
                    keyLabel.setIcon(next ? AllIcons.General.ArrowDown : AllIcons.General.ArrowRight);
                    card.revalidate();
                }
            });
            return card;
        }

        private static JComponent collapsibleLogs(int count, String logsJson) {
            RoundedPanel card = new RoundedPanel(new BorderLayout(0, JBUI.scale(5)), 8, CARD_BG, CARD_BORDER).fitHeight();
            card.setBorder(JBUI.Borders.empty(6, 10));
            card.setAlignmentX(Component.LEFT_ALIGNMENT);
            JLabel head = new JLabel(I18n.t("result.logsTitle", count), AllIcons.General.ArrowRight, SwingConstants.LEFT);
            head.setFont(uiFont(-1, true));
            head.setForeground(UIUtil.getContextHelpForeground());
            head.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            card.add(head, BorderLayout.NORTH);

            JTextArea logArea = new JTextArea(count == 0 ? I18n.t("result.noLogs") : logsJson);
            logArea.setEditable(false);
            logArea.setFont(monoFont(-1));
            logArea.setBackground(CODE_BG);
            logArea.setBorder(JBUI.Borders.empty(6, 8));
            logArea.setVisible(false);
            card.add(logArea, BorderLayout.CENTER);

            head.addMouseListener(new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    boolean next = !logArea.isVisible();
                    logArea.setVisible(next);
                    head.setIcon(next ? AllIcons.General.ArrowDown : AllIcons.General.ArrowRight);
                    card.revalidate();
                }
            });
            return card;
        }

        private static String abbreviate(String s, int max) {
            return s.length() <= max ? s : s.substring(0, max - 1) + "…";
        }

        private void refresh() {
            body.revalidate();
            body.repaint();
            SwingUtilities.invokeLater(() -> scroll.getVerticalScrollBar().setValue(0));
        }
    }
}

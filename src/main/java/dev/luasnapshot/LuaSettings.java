package dev.luasnapshot;

import com.intellij.openapi.options.Configurable;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import java.awt.*;
import javax.swing.*;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.Nullable;

/** Settings -> Tools -> Lua Debugger 设置页（语言偏好即时热生效）。 */
public final class LuaSettings implements Configurable {
    private JComboBox<I18n.Lang> language;
    private JPanel root;

    @Override
    public @Nls(capitalization = Nls.Capitalization.Title) String getDisplayName() {
        return "Lua Debugger";
    }

    @Override
    public @Nullable JComponent createComponent() {
        language = new JComboBox<>(new I18n.Lang[]{I18n.Lang.EN, I18n.Lang.ZH, I18n.Lang.AUTO});
        language.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean sel, boolean focus) {
                Object display = value instanceof I18n.Lang lang ? displayName(lang) : value;
                return super.getListCellRendererComponent(list, display, index, sel, focus);
            }
        });
        language.setSelectedItem(I18n.preference());

        JLabel hint = new JLabel(I18n.t("settings.lang.hint"));
        hint.setFont(JBUI.Fonts.smallFont());
        hint.setForeground(UIUtil.getContextHelpForeground());

        root = FormBuilder.createFormBuilder()
                .addLabeledComponent(I18n.t("settings.lang.label"), language)
                .addComponentToRightColumn(hint)
                .addComponentFillVertically(new JPanel(), 0)
                .getPanel();
        return root;
    }

    private static String displayName(I18n.Lang lang) {
        return switch (lang) {
            case EN -> I18n.t("ui.lang.en");
            case ZH -> I18n.t("ui.lang.zh");
            case AUTO -> I18n.t("ui.lang.auto");
        };
    }

    @Override
    public boolean isModified() {
        return language != null && language.getSelectedItem() != I18n.preference();
    }

    @Override
    public void apply() {
        if (language != null && language.getSelectedItem() instanceof I18n.Lang chosen) {
            I18n.setPreference(chosen);
        }
    }

    @Override
    public void reset() {
        if (language != null) {
            language.setSelectedItem(I18n.preference());
        }
    }

    @Override
    public void disposeUIResources() {
        language = null;
        root = null;
    }
}

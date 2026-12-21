package dev.luasnapshot;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.*;
import com.intellij.openapi.wm.*;
import com.intellij.ui.content.ContentFactory;
import org.jetbrains.annotations.NotNull;

public final class LuaWindow implements ToolWindowFactory, DumbAware {
    static final String ID = "Lua Debugger";

    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow tool) {
        DebugPanel panel = new DebugPanel(project);
        var content = ContentFactory.getInstance().createContent(panel, "", false);
        content.setDisposer(panel);
        tool.getContentManager().addContent(content);
        tool.setAdditionalGearActions(buildGearActions(project));
        panel.refresh(null);
    }

    private static DefaultActionGroup buildGearActions(Project project) {
        DefaultActionGroup gear = new DefaultActionGroup();
        DefaultActionGroup langGroup = new DefaultActionGroup(() -> I18n.t("settings.gear.language"), true);
        langGroup.add(new LangToggleAction("ui.lang.en", I18n.Lang.EN));
        langGroup.add(new LangToggleAction("ui.lang.zh", I18n.Lang.ZH));
        langGroup.addSeparator();
        langGroup.add(new LangToggleAction("ui.lang.auto", I18n.Lang.AUTO));
        gear.add(langGroup);
        gear.add(new DumbAwareAction(() -> I18n.t("settings.gear.open"), AllIcons.General.Settings) {
            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.BGT; }

            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                ShowSettingsUtil.getInstance().showSettingsDialog(project, LuaSettings.class);
            }
        });
        return gear;
    }

    private static final class LangToggleAction extends ToggleAction implements DumbAware {
        private final String key;
        private final I18n.Lang lang;

        LangToggleAction(String key, I18n.Lang lang) {
            super(() -> I18n.t(key));
            this.key = key;
            this.lang = lang;
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.BGT; }

        @Override
        public boolean isSelected(@NotNull AnActionEvent e) {
            return I18n.preference() == lang;
        }

        @Override
        public void setSelected(@NotNull AnActionEvent e, boolean state) {
            if (state) I18n.setPreference(lang);
        }

        @Override
        public void update(@NotNull AnActionEvent e) {
            super.update(e);
            e.getPresentation().setText(I18n.t(key));
        }
    }
}

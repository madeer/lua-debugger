package dev.luasnapshot;

import com.intellij.openapi.application.*;
import com.intellij.openapi.project.ProjectManager;
import java.util.*;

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
            System.exit(0);
        }catch(Throwable e){e.printStackTrace();System.exit(1);}
    }
}

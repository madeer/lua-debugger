package dev.luasnapshot;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.*;
import com.intellij.openapi.project.*;
import com.intellij.openapi.project.ex.ProjectManagerEx;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditorManagerListener;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.xdebugger.*;
import com.tang.intellij.lua.debugger.LuaLineBreakpointType;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.*;

/** 通过隔离的 IDEA 和真实 EmmyLua 验证启动、断点、Step Over 和无断点运行。 */
public final class DebugChecks implements ApplicationStarter {
    @Override public int getRequiredModality() { return NOT_IN_EDT; }

    @Override public void main(List<String> args) {
        try {
            Path root=Path.of(args.get(1));
            Project project=ProjectManagerEx.getInstanceEx().openProject(root,OpenProjectTask.build().asNewProject());
            DumbService.getInstance(project).waitForSmartMode();
            var cart=Schema.scan(root).getFirst();
            check(project,cart,10,11);
            check(project,cart);
            var file=cart.root().resolve(cart.script());
            String original=java.nio.file.Files.readString(file);
            try {
                java.nio.file.Files.writeString(file,original.replace("local after = redis.call('HINCRBY', cart, item, amount)",
                        "local after = redis.call('HGET', 'undeclared', item)"));
                check(project,cart,false,10);
            } finally { java.nio.file.Files.writeString(file,original); }
            System.exit(0);
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static void check(Project project,Schema script,int... expected) throws Exception {
        check(project,script,true,expected);
    }
    private static void check(Project project,Schema script,boolean success,int... expected) throws Exception {
        var app=ApplicationManager.getApplication();
        var manager=XDebuggerManager.getInstance(project).getBreakpointManager();
        var events=new LinkedBlockingQueue<XDebugSession>();
        var stopped=new CountDownLatch(1);
        var launcherOpened=new java.util.concurrent.atomic.AtomicBoolean();
        var bus=project.getMessageBus().connect();
        bus.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER,new FileEditorManagerListener() {
            @Override public void fileOpened(FileEditorManager source,VirtualFile file) {
                if(file.getName().equals("launch.lua")) launcherOpened.set(true);
            }
        });
        bus.subscribe(XDebuggerManager.TOPIC,new XDebuggerManagerListener() {
            @Override public void processStarted(XDebugProcess process) {
                var debug=process.getSession();
                System.out.println("IDE debug started "+debug.getRunProfile());
                debug.addSessionListener(new XDebugSessionListener() {
                    @Override public void sessionPaused() {
                        var pos=debug.getTopFramePosition();
                        if(pos!=null && pos.getFile().getName().equals("launch.lua")) launcherOpened.set(true);
                        System.out.println("IDE debug paused "+(pos==null?"?":pos.getFile().getPath()+":"+(pos.getLine()+1)));
                        if(pos!=null && pos.getFile().getName().equals("cart.lua")) events.add(debug);
                    }
                    @Override public void sessionResumed() { System.out.println("IDE debug resumed"); }
                    @Override public void sessionStopped() {
                        System.out.println("IDE debug stopped");
                        if(debug.getConsoleView() instanceof com.intellij.execution.impl.ConsoleViewImpl console && console.getEditor()!=null)
                            System.out.println("IDE debug console "+console.getEditor().getDocument().getText().replace("\n"," / "));
                        stopped.countDown();
                    }
                });
            }
        });
        try (Session session=new Session()) {
            var input=script.build(java.util.Map.of(),true);
            var points=new java.util.ArrayList<Session.Breakpoint>();
            app.invokeAndWait(()->{
                var file=LocalFileSystem.getInstance().refreshAndFindFileByNioFile(script.root().resolve(script.script()));
                var type=XDebuggerUtil.getInstance().findBreakpointType(LuaLineBreakpointType.class);
                app.runWriteAction(()->{
                    for(var old:manager.getBreakpoints(type)) manager.removeBreakpoint(old);
                    if(expected.length>0) manager.addLineBreakpoint(type,file.getUrl(),expected[0]-1,null);
                });
                points.addAll(IdeaDebug.lines(project));
                System.out.println("IDE debug breakpoints "+points);
                IdeaDebug.launch(project,IdeaDebug.runtime(),session,script.script());
            });
            var req=Session.prepare(script,input,Snapshots.empty(input.keys()),points);
            var result=CompletableFuture.supplyAsync(()->{
                try { return session.exchange(req,true); }
                catch(Exception e) { throw new CompletionException(e); }
            });
            for(int line:expected) {
                var debug=events.poll(25,TimeUnit.SECONDS);
                if(debug==null) throw new AssertionError("Missing cart.lua pause at "+line+" result="+result.getNow(null));
                app.invokeAndWait(()->{
                    if(debug.getTopFramePosition().getLine()+1!=line) throw new AssertionError("Expected line "+line);
                    if(line==expected[0]) debug.stepOver(false);
                    else debug.resume();
                });
            }
            var reply=result.get(25,TimeUnit.SECONDS);
            if(reply.get("success").getAsBoolean()!=success
                    || success && !reply.get("result").toString().equals("[0,2]")
                    || !success && !reply.get("result").getAsString().contains("undeclared")
                    || !stopped.await(5,TimeUnit.SECONDS) || !events.isEmpty()
                    || launcherOpened.get())
                throw new AssertionError(reply);
            System.out.println("IDE debug OK, success="+success+", cart.lua pauses "+java.util.Arrays.toString(expected));
        } finally { bus.disconnect(); }
    }
}

package dev.luasnapshot;

import com.intellij.execution.process.ProcessEvent;
import com.intellij.execution.process.ProcessListener;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.*;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditorManagerListener;
import com.intellij.openapi.project.*;
import com.intellij.openapi.project.ex.ProjectManagerEx;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.ColoredTextContainer;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.xdebugger.*;
import com.intellij.xdebugger.breakpoints.SuspendPolicy;
import com.intellij.xdebugger.evaluation.EvaluationMode;
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator;
import com.intellij.xdebugger.frame.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.Icon;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** 通过隔离的纯 IDEA（不含 EmmyLua）验证内置调试器全部高级特性。 */
public final class DebugChecks implements ApplicationStarter {
    @Override public int getRequiredModality() { return NOT_IN_EDT; }

    @Override public void main(List<String> args) {
        try {
            Path root = Path.of(args.get(1));
            Project project = ProjectManagerEx.getInstanceEx().openProject(root, OpenProjectTask.build().asNewProject());
            DumbService.getInstance(project).waitForSmartMode();
            var cart = Schema.scan(root).getFirst();
            // 1. 断点 + 变量检查 + 嵌套表展开 + 表达式求值 + Step Over + Resume
            checkCart(project, cart, true, true, false, 10, 11);
            // 2. 暂停时修改局部变量（Set Value）并继续运行，结果随之变化
            checkCart(project, cart, true, false, true, 10);
            // 3. 无断点直接运行结束
            checkCart(project, cart, true, false, false);
            // 4. 异常展开时不落入 launch.lua
            var file = cart.root().resolve(cart.script());
            String original = Files.readString(file);
            try {
                Files.writeString(file, original.replace("local after = redis.call('HINCRBY', cart, item, amount)",
                        "local after = redis.call('HGET', 'undeclared', item)"));
                checkCart(project, cart, false, false, false, 10);
            } finally {
                Files.writeString(file, original);
            }
            // 5. 条件断点 + 跨 require Step Into/Out + 参数帧展示 + Upvalues/Globals 分组 + 实时 Console + 异常断点
            checkAdvancedFeatures(project, root);
            // 6. 长字符串 View、嵌套 evalPath、大表分页、Run to Cursor、Logpoint 与一次性断点
            checkPolishFeatures(project, root);
            System.exit(0);
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static void checkCart(Project project, Schema script, boolean success, boolean inspectVars,
                                  boolean modifyAmount, int... expected) throws Exception {
        var app = ApplicationManager.getApplication();
        var manager = XDebuggerManager.getInstance(project).getBreakpointManager();
        var events = new LinkedBlockingQueue<XDebugSession>();
        var stopped = new CountDownLatch(1);
        var launcherOpened = new AtomicBoolean();
        var bus = project.getMessageBus().connect();
        bus.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, new FileEditorManagerListener() {
            @Override public void fileOpened(FileEditorManager source, VirtualFile file) {
                if (file.getName().equals("launch.lua") || file.getName().equals("debugger.lua")) launcherOpened.set(true);
            }
        });
        bus.subscribe(XDebuggerManager.TOPIC, new XDebuggerManagerListener() {
            @Override public void processStarted(XDebugProcess process) {
                var debug = process.getSession();
                System.out.println("IDE debug started " + debug.getSessionName());
                debug.addSessionListener(new XDebugSessionListener() {
                    @Override public void sessionPaused() {
                        var pos = debug.getTopFramePosition();
                        if (pos != null && (pos.getFile().getName().equals("launch.lua") || pos.getFile().getName().equals("debugger.lua")))
                            launcherOpened.set(true);
                        System.out.println("IDE debug paused " + (pos == null ? "?" : pos.getFile().getPath() + ":" + (pos.getLine() + 1)));
                        if (pos != null && pos.getFile().getName().equals("cart.lua")) events.add(debug);
                    }
                    @Override public void sessionResumed() { System.out.println("IDE debug resumed"); }
                    @Override public void sessionStopped() {
                        System.out.println("IDE debug stopped");
                        stopped.countDown();
                    }
                });
            }
        });
        try (Session session = new Session()) {
            var input = script.build(Map.of(), true);
            var points = new ArrayList<Session.Breakpoint>();
            app.invokeAndWait(() -> {
                var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(script.root().resolve(script.script()));
                var type = XDebuggerUtil.getInstance().findBreakpointType(LuaBreakpointType.class);
                app.runWriteAction(() -> {
                    for (var old : manager.getBreakpoints(type)) manager.removeBreakpoint(old);
                    if (expected.length > 0) manager.addLineBreakpoint(type, file.getUrl(), expected[0] - 1, null);
                });
                points.addAll(IdeaDebug.lines(project));
                IdeaDebug.launch(project, IdeaDebug.runtime(), session, script.script());
            });
            var req = Session.prepare(script, input, Snapshots.empty(input.keys()), points);
            var result = CompletableFuture.supplyAsync(() -> {
                try { return session.exchange(req, true); }
                catch (Exception e) { throw new CompletionException(e); }
            });
            for (int line : expected) {
                var debug = events.poll(25, TimeUnit.SECONDS);
                if (debug == null) throw new AssertionError("Missing cart.lua pause at " + line + " result=" + result.getNow(null));
                if (inspectVars && line == 10) {
                    verifyVarsAndEval(debug);
                }
                if (modifyAmount && line == 10) {
                    modifyLocalAmount(debug, "5");
                }
                app.invokeAndWait(() -> {
                    if (debug.getTopFramePosition().getLine() + 1 != line) throw new AssertionError("Expected line " + line);
                    if (!modifyAmount && expected.length > 1 && line == expected[0]) debug.stepOver(false);
                    else if (!modifyAmount && !success) debug.stepOver(false);
                    else debug.resume();
                });
            }
            var reply = result.get(25, TimeUnit.SECONDS);
            String expectedResult = modifyAmount ? "[0,5]" : "[0,2]";
            if (reply.get("success").getAsBoolean() != success
                    || success && !reply.get("result").toString().equals(expectedResult)
                    || !success && !reply.get("result").getAsString().contains("undeclared")
                    || !stopped.await(5, TimeUnit.SECONDS) || !events.isEmpty()
                    || launcherOpened.get())
                throw new AssertionError("expected=" + expectedResult + " actual=" + reply);
            System.out.println("IDE debug OK, success=" + success + ", modified=" + modifyAmount + ", pauses=" + Arrays.toString(expected));
        } finally {
            bus.disconnect();
        }
    }

    private static void modifyLocalAmount(XDebugSession debug, String exprText) throws Exception {
        XStackFrame top = topFrame(debug);
        FrameData data = collectFrameData(top);
        XValue amount = data.values.get("amount");
        if (amount == null) throw new AssertionError("Missing amount local");
        XValueModifier modifier = amount.getModifier();
        if (modifier == null) throw new AssertionError("amount has no XValueModifier");
        if (!"2".equals(modifier.getInitialValueEditorText()))
            throw new AssertionError("Unexpected initial editor text: " + modifier.getInitialValueEditorText());
        var done = new CompletableFuture<Void>();
        XExpression expr = XDebuggerUtil.getInstance().createExpression(exprText, null, null, EvaluationMode.EXPRESSION);
        modifier.setValue(expr, new XValueModifier.XModificationCallback() {
            @Override public void valueModified() { done.complete(null); }
            @Override public void errorOccurred(@NotNull String errorMessage) { done.completeExceptionally(new AssertionError(errorMessage)); }
        });
        done.get(10, TimeUnit.SECONDS);
        String evalAfter = evalExpression(top, "amount");
        if (!"number:5".equals(evalAfter)) throw new AssertionError("Modified amount not reflected: " + evalAfter);
        System.out.println("Modify local variable (Set Value) OK (amount 2 -> 5)");
    }

    private static void verifyVarsAndEval(XDebugSession debug) throws Exception {
        XStackFrame top = topFrame(debug);
        FrameData data = collectFrameData(top);
        if (!data.values.containsKey("cart") || !data.values.containsKey("item") || !data.values.containsKey("amount")
                || !data.values.containsKey("before") || !data.values.containsKey("KEYS") || !data.values.containsKey("ARGV"))
            throw new AssertionError("Missing expected variables: " + data.values.keySet());
        if (!data.groups.containsKey("Globals"))
            throw new AssertionError("Missing Globals group: " + data.groups.keySet());
        String cartVal = present(data.values.get("cart"));
        if (!cartVal.contains("cart:guest")) throw new AssertionError("Unexpected cart value: " + cartVal);
        Map<String, XValue> keysChildren = collectFrameData(data.values.get("KEYS")).values;
        if (!keysChildren.containsKey("[1]") || !present(keysChildren.get("[1]")).contains("cart:guest"))
            throw new AssertionError("Unexpected KEYS children: " + keysChildren.keySet());
        String evalRes = evalExpression(top, "before + amount");
        if (!evalRes.equals("number:2")) throw new AssertionError("Unexpected eval result: " + evalRes);
        System.out.println("Variables, Globals group, table expansion, and expression eval OK (" + data.values.keySet() + ", eval=" + evalRes + ")");
    }

    private static XStackFrame topFrame(XDebugSession debug) {
        XStackFrame top = debug.getCurrentStackFrame();
        if (top == null) top = debug.getSuspendContext().getActiveExecutionStack().getTopFrame();
        if (top == null) throw new AssertionError("No top stack frame");
        return top;
    }

    private static String evalExpression(XStackFrame frame, String expr) throws Exception {
        var future = new CompletableFuture<String>();
        frame.getEvaluator().evaluate(expr, new XDebuggerEvaluator.XEvaluationCallback() {
            @Override public void evaluated(@NotNull XValue result) {
                try { future.complete(present(result)); }
                catch (Exception e) { future.completeExceptionally(e); }
            }
            @Override public void errorOccurred(@NotNull String errorMessage) {
                future.completeExceptionally(new AssertionError("Eval failed: " + errorMessage));
            }
        }, frame.getSourcePosition());
        return future.get(10, TimeUnit.SECONDS);
    }

    private record FrameData(Map<String, XValue> values, Map<String, XValueGroup> groups) {}

    private static FrameData collectFrameData(XValueContainer container) throws Exception {
        var future = new CompletableFuture<FrameData>();
        var values = new LinkedHashMap<String, XValue>();
        var groups = new LinkedHashMap<String, XValueGroup>();
        container.computeChildren(new XCompositeNode() {
            @Override public void addChildren(@NotNull XValueChildrenList children, boolean last) {
                for (int i = 0; i < children.size(); i++) values.put(children.getName(i), children.getValue(i));
                for (XValueGroup g : children.getTopGroups()) groups.put(g.getName(), g);
                for (XValueGroup g : children.getBottomGroups()) groups.put(g.getName(), g);
                if (last) future.complete(new FrameData(values, groups));
            }
            @Override public void tooManyChildren(int remaining) {}
            @Override public void setAlreadySorted(boolean alreadySorted) {}
            @Override public void setErrorMessage(@NotNull String errorMessage) { future.completeExceptionally(new AssertionError(errorMessage)); }
            @Override public void setErrorMessage(@NotNull String errorMessage, @Nullable XDebuggerTreeNodeHyperlink link) { future.completeExceptionally(new AssertionError(errorMessage)); }
            @Override public void setMessage(@NotNull String message, @Nullable Icon icon, @NotNull SimpleTextAttributes attributes, @Nullable XDebuggerTreeNodeHyperlink link) {}
            @Override public boolean isObsolete() { return false; }
        });
        return future.get(10, TimeUnit.SECONDS);
    }

    private static String present(XValue value) throws Exception {
        var future = new CompletableFuture<String>();
        value.computePresentation(new XValueNode() {
            @Override public void setPresentation(@Nullable Icon icon, @Nullable String type, @NotNull String val, boolean hasChildren) {
                future.complete(type + ":" + val);
            }
            @Override public void setPresentation(@Nullable Icon icon, @NotNull com.intellij.xdebugger.frame.presentation.XValuePresentation presentation, boolean hasChildren) {
                future.complete(presentation.getType() + ":" + presentation);
            }
            @Override public void setFullValueEvaluator(@NotNull XFullValueEvaluator fullValueEvaluator) {}
            @Override public boolean isObsolete() { return false; }
        }, XValuePlace.TREE);
        return future.get(10, TimeUnit.SECONDS);
    }

    private static String renderFrameTitle(XStackFrame frame) {
        StringBuilder sb = new StringBuilder();
        frame.customizePresentation(new ColoredTextContainer() {
            @Override public void append(@NotNull String fragment, @NotNull SimpleTextAttributes attributes) { sb.append(fragment); }
            @Override public void append(@NotNull String fragment, @NotNull SimpleTextAttributes attributes, Object tag) { sb.append(fragment); }
            @Override public void setIcon(@Nullable Icon icon) {}
            @Override public void setToolTipText(@Nullable String text) {}
        });
        return sb.toString();
    }

    private static void checkAdvancedFeatures(Project project, Path root) throws Exception {
        Path helper = root.resolve("helper_check.lua");
        Path entry = root.resolve("step_check.lua");
        Files.writeString(helper, """
                local factor = 2
                local M = {}
                function M.double(x)
                    local user = { id = 99, tags = { 'vip' } }
                    local doubled = x * factor
                    print('doubled=' .. doubled)
                    return doubled
                end
                return M
                """);
        Files.writeString(entry, """
                -- KEYS[1] = k
                -- ARGV[1] = v
                GLOBAL_FLAG = 'ok'
                local h = require('helper_check')
                local sum = 0
                for i = 1, 3 do
                    local d = h.double(i)
                    sum = sum + d
                end
                if ARGV[1] == 'boom' then
                    error('boom_test')
                end
                return sum
                """);
        var app = ApplicationManager.getApplication();
        var manager = XDebuggerManager.getInstance(project).getBreakpointManager();
        var events = new LinkedBlockingQueue<XDebugSession>();
        var consoleText = new StringBuilder();
        var stopped = new CountDownLatch(1);
        var bus = project.getMessageBus().connect();
        bus.subscribe(XDebuggerManager.TOPIC, new XDebuggerManagerListener() {
            @Override public void processStarted(XDebugProcess process) {
                process.getProcessHandler().addProcessListener(new ProcessListener() {
                    @Override public void onTextAvailable(@NotNull ProcessEvent event, @NotNull Key outputType) {
                        synchronized (consoleText) { consoleText.append(event.getText()); }
                    }
                });
                var debug = process.getSession();
                debug.addSessionListener(new XDebugSessionListener() {
                    @Override public void sessionPaused() { events.add(debug); }
                    @Override public void sessionStopped() { stopped.countDown(); }
                });
            }
        });
        try (Session session = new Session()) {
            var schema = Schema.scan(root).stream().filter(s -> s.script().equals("step_check.lua")).findFirst().orElseThrow();
            var input = schema.build(Map.of("key1", "k", "arg1", "1"), true);
            var points = new ArrayList<Session.Breakpoint>();
            app.invokeAndWait(() -> {
                LocalFileSystem.getInstance().refreshAndFindFileByNioFile(helper);
                var vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(entry);
                var type = XDebuggerUtil.getInstance().findBreakpointType(LuaBreakpointType.class);
                app.runWriteAction(() -> {
                    for (var old : manager.getBreakpoints(type)) manager.removeBreakpoint(old);
                    var bp = manager.addLineBreakpoint(type, vf.getUrl(), 6, null); // line 7: local d = h.double(i)
                    bp.setConditionExpression(XDebuggerUtil.getInstance().createExpression("i == 2", null, null, EvaluationMode.EXPRESSION));
                });
                points.addAll(IdeaDebug.lines(project));
                IdeaDebug.launch(project, IdeaDebug.runtime(), session, schema.script());
            });
            var req = Session.prepare(schema, input, Snapshots.empty(input.keys()), points);
            var result = CompletableFuture.supplyAsync(() -> {
                try { return session.exchange(req, true); }
                catch (Exception e) { throw new CompletionException(e); }
            });
            // 1) Conditional breakpoint skips i==1 and hits at i==2
            var dbg1 = events.poll(25, TimeUnit.SECONDS);
            if (dbg1 == null) throw new AssertionError("Conditional breakpoint missed");
            if (!present(collectFrameData(topFrame(dbg1)).values.get("i")).equals("number:2"))
                throw new AssertionError("Expected i==2");
            app.invokeAndWait(dbg1::stepInto);

            // 2) Step Into enters helper_check.lua:4 (local user = ...)
            var dbg2 = events.poll(25, TimeUnit.SECONDS);
            if (dbg2 == null) throw new AssertionError("Step Into missed");
            var pos2 = dbg2.getTopFramePosition();
            if (pos2 == null || !pos2.getFile().getName().equals("helper_check.lua") || pos2.getLine() + 1 != 4)
                throw new AssertionError("Expected helper_check.lua:4, got " + pos2);
            XStackFrame f2 = topFrame(dbg2);
            String title = renderFrameTitle(f2);
            if (!title.contains("double(x=2)")) throw new AssertionError("Missing param preview in frame title: " + title);
            // Step Over to line 5 so `user` is initialized
            app.invokeAndWait(() -> dbg2.stepOver(false));
            var dbg2b = events.poll(25, TimeUnit.SECONDS);
            if (dbg2b == null) throw new AssertionError("Step Over in helper missed");
            XStackFrame f2b = topFrame(dbg2b);
            FrameData fd = collectFrameData(f2b);
            // Verify Upvalues & Globals groups
            if (!fd.groups.containsKey("Upvalues") || !fd.groups.containsKey("Globals"))
                throw new AssertionError("Missing Upvalues/Globals groups: " + fd.groups.keySet());
            Map<String, XValue> upvalues = collectFrameData(fd.groups.get("Upvalues")).values;
            Map<String, XValue> globals = collectFrameData(fd.groups.get("Globals")).values;
            if (!"number:2".equals(present(upvalues.get("factor"))))
                throw new AssertionError("Missing factor upvalue: " + upvalues.keySet());
            if (!present(globals.get("GLOBAL_FLAG")).contains("ok") || !globals.containsKey("redis"))
                throw new AssertionError("Missing GLOBAL_FLAG/redis in Globals: " + globals.keySet());
            // Verify nested table eval: user.id & user.tags[1]
            if (!"number:99".equals(evalExpression(f2b, "user.id")))
                throw new AssertionError("user.id eval failed");
            if (!evalExpression(f2b, "user.tags[1]").contains("vip"))
                throw new AssertionError("user.tags[1] eval failed");
            app.invokeAndWait(dbg2b::stepOut);

            // 3) Step Out returns to step_check.lua:8 (sum = sum + d)
            var dbg3 = events.poll(25, TimeUnit.SECONDS);
            if (dbg3 == null) throw new AssertionError("Step Out missed");
            var pos3 = dbg3.getTopFramePosition();
            if (pos3 == null || !pos3.getFile().getName().equals("step_check.lua") || pos3.getLine() + 1 != 8)
                throw new AssertionError("Expected step_check.lua:8, got " + pos3);
            app.invokeAndWait(dbg3::resume);

            var reply = result.get(25, TimeUnit.SECONDS);
            if (!reply.get("success").getAsBoolean() || reply.get("result").getAsInt() != 12 || !stopped.await(5, TimeUnit.SECONDS))
                throw new AssertionError("Unexpected step_check result: " + reply);
            String out;
            synchronized (consoleText) { out = consoleText.toString(); }
            if (!out.contains("doubled=4")) throw new AssertionError("Missing live console print output: " + out);
            System.out.println("Conditional bp, Step Into/Out, frame params (" + title + "), Upvalues/Globals, nested eval, and live Console OK");

            // 4) Exception breakpoint: enable LuaExceptionBreakpointType and trigger error('boom_test')
            checkExceptionBreakpoint(project, schema, entry);
        } finally {
            bus.disconnect();
            Files.deleteIfExists(helper);
            Files.deleteIfExists(entry);
        }
    }

    private static void checkExceptionBreakpoint(Project project, Schema schema, Path entry) throws Exception {
        var app = ApplicationManager.getApplication();
        var manager = XDebuggerManager.getInstance(project).getBreakpointManager();
        var events = new LinkedBlockingQueue<XDebugSession>();
        var consoleText = new StringBuilder();
        var stopped = new CountDownLatch(1);
        var bus = project.getMessageBus().connect();
        bus.subscribe(XDebuggerManager.TOPIC, new XDebuggerManagerListener() {
            @Override public void processStarted(XDebugProcess process) {
                process.getProcessHandler().addProcessListener(new ProcessListener() {
                    @Override public void onTextAvailable(@NotNull ProcessEvent event, @NotNull Key outputType) {
                        synchronized (consoleText) { consoleText.append(event.getText()); }
                    }
                });
                var debug = process.getSession();
                debug.addSessionListener(new XDebugSessionListener() {
                    @Override public void sessionPaused() { events.add(debug); }
                    @Override public void sessionStopped() { stopped.countDown(); }
                });
            }
        });
        var exType = XDebuggerUtil.getInstance().findBreakpointType(LuaExceptionBreakpointType.class);
        var lineType = XDebuggerUtil.getInstance().findBreakpointType(LuaBreakpointType.class);
        try (Session session = new Session()) {
            var input = new Schema.Input(schema.script(), List.of("k"), List.of("boom"));
            app.invokeAndWait(() -> {
                app.runWriteAction(() -> {
                    for (var old : manager.getBreakpoints(lineType)) manager.removeBreakpoint(old);
                    var exBps = manager.getBreakpoints(exType);
                    if (exBps.isEmpty()) throw new AssertionError("No default LuaExceptionBreakpointType found");
                    for (var bp : exBps) bp.setEnabled(true);
                });
                IdeaDebug.launch(project, IdeaDebug.runtime(), session, schema.script());
            });
            var req = Session.prepare(schema, input, Snapshots.empty(input.keys()), List.of());
            var result = CompletableFuture.supplyAsync(() -> {
                try { return session.exchange(req, true); }
                catch (Exception e) { throw new CompletionException(e); }
            });
            var dbg = events.poll(25, TimeUnit.SECONDS);
            if (dbg == null) throw new AssertionError("Exception breakpoint did not pause on Lua error");
            var pos = dbg.getTopFramePosition();
            if (pos == null || !pos.getFile().getName().equals("step_check.lua") || pos.getLine() + 1 != 11)
                throw new AssertionError("Expected pause at step_check.lua:11, got " + pos);
            // Verify locals are still intact at crash site!
            if (!"number:12".equals(present(collectFrameData(topFrame(dbg)).values.get("sum"))))
                throw new AssertionError("Expected sum==12 at exception site");
            app.invokeAndWait(dbg::resume);
            var reply = result.get(25, TimeUnit.SECONDS);
            if (reply.get("success").getAsBoolean() || !reply.get("result").getAsString().contains("boom_test")
                    || !stopped.await(5, TimeUnit.SECONDS))
                throw new AssertionError("Unexpected exception run result: " + reply);
            String out;
            synchronized (consoleText) { out = consoleText.toString(); }
            if (!out.contains("boom_test") || !out.contains("step_check.lua:11"))
                throw new AssertionError("Missing error traceback in console: " + out);
            System.out.println("Exception breakpoint pause, crash-site locals, and Console error traceback OK");
        } finally {
            app.invokeAndWait(() -> app.runWriteAction(() -> {
                for (var bp : manager.getBreakpoints(exType)) bp.setEnabled(false);
            }));
            bus.disconnect();
        }
    }

    private static void checkPolishFeatures(Project project, Path root) throws Exception {
        Path script = root.resolve("polish_check.lua");
        Files.writeString(script, """
                -- KEYS[1] = k
                local user = { id = 7, tags = { 'alpha', 'beta' } }
                local bigStr = string.rep('Z', 350)
                local bigTbl = {}
                for k = 1, 150 do bigTbl[k] = k end
                local total = 0
                for i = 1, 3 do
                    total = total + i
                end
                local done = total * 10
                return done
                """);
        var app = ApplicationManager.getApplication();
        var manager = XDebuggerManager.getInstance(project).getBreakpointManager();
        var lineType = XDebuggerUtil.getInstance().findBreakpointType(LuaBreakpointType.class);
        var events = new LinkedBlockingQueue<XDebugSession>();
        var consoleText = new StringBuilder();
        var stopped = new CountDownLatch(1);
        var bus = project.getMessageBus().connect();
        bus.subscribe(XDebuggerManager.TOPIC, new XDebuggerManagerListener() {
            @Override public void processStarted(XDebugProcess process) {
                process.getProcessHandler().addProcessListener(new ProcessListener() {
                    @Override public void onTextAvailable(@NotNull ProcessEvent event, @NotNull Key outputType) {
                        synchronized (consoleText) { consoleText.append(event.getText()); }
                    }
                });
                var debug = process.getSession();
                debug.addSessionListener(new XDebugSessionListener() {
                    @Override public void sessionPaused() { events.add(debug); }
                    @Override public void sessionStopped() { stopped.countDown(); }
                });
            }
        });
        try (Session session = new Session()) {
            var schema = Schema.scan(root).stream().filter(s -> s.script().equals("polish_check.lua")).findFirst().orElseThrow();
            var input = new Schema.Input(schema.script(), List.of("k"), List.of());
            var points = new ArrayList<Session.Breakpoint>();
            var vfRef = new VirtualFile[1];
            app.invokeAndWait(() -> {
                vfRef[0] = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(script);
                app.runWriteAction(() -> {
                    for (var old : manager.getBreakpoints(lineType)) manager.removeBreakpoint(old);
                    // Temporary breakpoint on line 6 (local total = 0)
                    var tmpBp = manager.addLineBreakpoint(lineType, vfRef[0].getUrl(), 5, null);
                    tmpBp.setTemporary(true);
                    // Non-suspending Logpoint on line 8 (total = total + i)
                    var logBp = manager.addLineBreakpoint(lineType, vfRef[0].getUrl(), 7, null);
                    logBp.setSuspendPolicy(SuspendPolicy.NONE);
                    logBp.setLogExpressionObject(XDebuggerUtil.getInstance().createExpression("'lp=' .. i", null, null, EvaluationMode.EXPRESSION));
                });
                points.addAll(IdeaDebug.lines(project));
                IdeaDebug.launch(project, IdeaDebug.runtime(), session, schema.script());
            });
            var req = Session.prepare(schema, input, Snapshots.empty(input.keys()), points);
            var result = CompletableFuture.supplyAsync(() -> {
                try { return session.exchange(req, true); }
                catch (Exception e) { throw new CompletionException(e); }
            });
            // 1) Pause at temporary breakpoint on line 6
            var dbg = events.poll(25, TimeUnit.SECONDS);
            if (dbg == null) throw new AssertionError("Temporary breakpoint missed");
            XStackFrame top = topFrame(dbg);
            FrameData fd = collectFrameData(top);

            // 2) Verify evaluationExpression path on nested table: user -> tags -> [1]
            XValue userVal = fd.values.get("user");
            if (!"user".equals(userVal.getEvaluationExpression())) throw new AssertionError("Bad user evalPath");
            XValue tagsVal = collectFrameData(userVal).values.get("tags");
            if (!"user.tags".equals(tagsVal.getEvaluationExpression())) throw new AssertionError("Bad tags evalPath: " + tagsVal.getEvaluationExpression());
            XValue firstTag = collectFrameData(tagsVal).values.get("[1]");
            if (!"user.tags[1]".equals(firstTag.getEvaluationExpression())) throw new AssertionError("Bad tag[1] evalPath: " + firstTag.getEvaluationExpression());

            // 3) Verify XFullValueEvaluator on 350-byte string
            XValue bigStr = fd.values.get("bigStr");
            var fullEvalFuture = new CompletableFuture<XFullValueEvaluator>();
            bigStr.computePresentation(new XValueNode() {
                @Override public void setPresentation(@Nullable Icon icon, @Nullable String type, @NotNull String val, boolean hasChildren) {}
                @Override public void setPresentation(@Nullable Icon icon, @NotNull com.intellij.xdebugger.frame.presentation.XValuePresentation presentation, boolean hasChildren) {}
                @Override public void setFullValueEvaluator(@NotNull XFullValueEvaluator evaluator) { fullEvalFuture.complete(evaluator); }
                @Override public boolean isObsolete() { return false; }
            }, XValuePlace.TREE);
            XFullValueEvaluator fullEval = fullEvalFuture.get(10, TimeUnit.SECONDS);
            var fullTextFuture = new CompletableFuture<String>();
            fullEval.startEvaluation(new XFullValueEvaluator.XFullValueEvaluationCallback() {
                @Override public void evaluated(@NotNull String fullValue, @Nullable java.awt.Font font) { fullTextFuture.complete(fullValue); }
                @Override public void errorOccurred(@NotNull String errorMessage) { fullTextFuture.completeExceptionally(new AssertionError(errorMessage)); }
                @Override public boolean isObsolete() { return false; }
            });
            String fullText = fullTextFuture.get(10, TimeUnit.SECONDS);
            if (fullText.length() != 350 || !fullText.equals("Z".repeat(350)))
                throw new AssertionError("Unexpected full value length: " + fullText.length());

            // 4) Verify large table pagination (150 items: page 1 = 100 + remaining 50 -> loadMore -> 150)
            XValue bigTbl = fd.values.get("bigTbl");
            var page1Count = new java.util.concurrent.atomic.AtomicInteger();
            var remainingSeen = new java.util.concurrent.atomic.AtomicInteger();
            var allLoaded = new CompletableFuture<Integer>();
            bigTbl.computeChildren(new XCompositeNode() {
                @Override public void addChildren(@NotNull XValueChildrenList children, boolean last) {
                    int total = page1Count.addAndGet(children.size());
                    if (last) allLoaded.complete(total);
                }
                @Override public void tooManyChildren(int remaining) { allLoaded.completeExceptionally(new AssertionError("Missing loadMore callback")); }
                @Override public void tooManyChildren(int remaining, @NotNull Runnable addNextChildren) {
                    remainingSeen.set(remaining);
                    addNextChildren.run();
                }
                @Override public void setAlreadySorted(boolean alreadySorted) {}
                @Override public void setErrorMessage(@NotNull String errorMessage) { allLoaded.completeExceptionally(new AssertionError(errorMessage)); }
                @Override public void setErrorMessage(@NotNull String errorMessage, @Nullable XDebuggerTreeNodeHyperlink link) { allLoaded.completeExceptionally(new AssertionError(errorMessage)); }
                @Override public void setMessage(@NotNull String message, @Nullable Icon icon, @NotNull SimpleTextAttributes attributes, @Nullable XDebuggerTreeNodeHyperlink link) {}
                @Override public boolean isObsolete() { return false; }
            });
            int totalLoaded = allLoaded.get(10, TimeUnit.SECONDS);
            if (remainingSeen.get() != 50 || totalLoaded != 150)
                throw new AssertionError("Pagination mismatch: remaining=" + remainingSeen.get() + ", loaded=" + totalLoaded);

            // 5) Run to Cursor (line 10: local done = total * 10), passing through Logpoint on line 8 without pausing!
            app.invokeAndWait(() -> {
                XSourcePosition targetPos = XDebuggerUtil.getInstance().createPosition(vfRef[0], 9); // 0-based line 10
                dbg.runToPosition(targetPos, false);
            });
            var dbg2 = events.poll(25, TimeUnit.SECONDS);
            if (dbg2 == null) throw new AssertionError("Run to Cursor did not pause at line 10");
            var pos2 = dbg2.getTopFramePosition();
            if (pos2 == null || pos2.getLine() + 1 != 10) throw new AssertionError("Expected line 10, got " + pos2);
            app.invokeAndWait(dbg2::resume);

            var reply = result.get(25, TimeUnit.SECONDS);
            if (!reply.get("success").getAsBoolean() || reply.get("result").getAsInt() != 60 || !stopped.await(5, TimeUnit.SECONDS))
                throw new AssertionError("Unexpected polish_check result: " + reply);
            String out;
            synchronized (consoleText) { out = consoleText.toString(); }
            if (!out.contains("lp=1") || !out.contains("lp=2") || !out.contains("lp=3"))
                throw new AssertionError("Logpoint output missing: " + out);
            // Temporary breakpoint should have been auto-removed
            app.invokeAndWait(() -> {
                for (var bp : manager.getBreakpoints(lineType)) {
                    if (bp.isTemporary()) throw new AssertionError("Temporary breakpoint was not auto-removed");
                }
            });
            System.out.println("FullValue View (350B), nested evalPath (user.tags[1]), pagination (100+50=150), Run to Cursor, Logpoint, and temporary breakpoint OK");
        } finally {
            bus.disconnect();
            Files.deleteIfExists(script);
        }
    }
}

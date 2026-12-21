package dev.luasnapshot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.intellij.execution.filters.Filter;
import com.intellij.execution.filters.OpenFileHyperlinkInfo;
import com.intellij.execution.filters.TextConsoleBuilder;
import com.intellij.execution.filters.TextConsoleBuilderFactory;
import com.intellij.execution.process.OSProcessHandler;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.process.ProcessOutputTypes;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.execution.ui.ExecutionConsole;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.ColoredTextContainer;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.util.messages.MessageBusConnection;
import com.intellij.xdebugger.XDebugProcess;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.XDebuggerUtil;
import com.intellij.xdebugger.XExpression;
import com.intellij.xdebugger.XSourcePosition;
import com.intellij.xdebugger.breakpoints.XBreakpoint;
import com.intellij.xdebugger.breakpoints.XBreakpointHandler;
import com.intellij.xdebugger.breakpoints.XBreakpointListener;
import com.intellij.xdebugger.breakpoints.XBreakpointProperties;
import com.intellij.xdebugger.breakpoints.XLineBreakpoint;
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProvider;
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator;
import com.intellij.xdebugger.frame.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.Icon;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** 原生 IDEA XDebugProcess 实现，不依赖任何第三方 Lua 插件。 */
final class LuaDebugProcess extends XDebugProcess {
    private static final Pattern LUA_LOCATION = Pattern.compile("((?:[A-Za-z]:[/\\\\]|/)[^:\\r\\n\\t\"']+?\\.lua):(\\d+)");
    private final Session session;
    private final LuaDebugClient client;
    private final OSProcessHandler processHandler;
    private final AtomicBoolean stopped = new AtomicBoolean();
    private volatile boolean finishedNormally;
    private volatile MessageBusConnection bus;

    LuaDebugProcess(@NotNull XDebugSession debugSession, Path runtime, Session session) throws IOException {
        super(debugSession);
        this.session = session;
        this.client = new LuaDebugClient(session.directory);
        try {
            Path exe = runtime.resolve("lua.exe");
            Path launcher = runtime.resolve("launch.lua");
            ProcessBuilder pb = new ProcessBuilder(exe.toString(), launcher.toString())
                    .directory(session.directory.toFile());
            pb.environment().keySet().removeIf(k -> k.toUpperCase(Locale.ROOT).startsWith("LUA_"));
            Process process = pb.start();
            this.processHandler = new OSProcessHandler(process, exe + " " + launcher, StandardCharsets.UTF_8);
            session.onClose(this::stopFromSession);
        } catch (IOException ex) {
            client.close();
            throw ex;
        }
    }

    @Override
    protected @NotNull ProcessHandler doGetProcessHandler() {
        return processHandler;
    }

    @Override
    public @NotNull ExecutionConsole createConsole() {
        Project project = getSession().getProject();
        TextConsoleBuilder builder = TextConsoleBuilderFactory.getInstance().createBuilder(project);
        builder.addFilter(new LuaStackTraceFilter(project));
        ConsoleView console = builder.getConsole();
        console.attachToProcess(processHandler);
        return console;
    }

    @Override
    public @NotNull XDebuggerEditorsProvider getEditorsProvider() {
        return LuaBreakpointType.EDITORS;
    }

    @Override
    public XBreakpointHandler<?> @NotNull [] getBreakpointHandlers() {
        return new XBreakpointHandler<?>[]{ new LuaBreakpointHandler(), new LuaExceptionBreakpointHandler() };
    }

    @Override
    public void sessionInitialized() {
        getSession().setPauseActionSupported(true);
        MessageBusConnection conn = getSession().getProject().getMessageBus().connect();
        this.bus = conn;
        conn.subscribe(XBreakpointListener.TOPIC, new XBreakpointListener<XBreakpoint<?>>() {
            @Override public void breakpointAdded(@NotNull XBreakpoint<?> bp) { handleBreakpointChange(bp); }
            @Override public void breakpointRemoved(@NotNull XBreakpoint<?> bp) { handleBreakpointChange(bp); }
            @Override public void breakpointChanged(@NotNull XBreakpoint<?> bp) { handleBreakpointChange(bp); }
        });
        client.start(this::onEvent, this::activeBreakpoints, this::isBreakOnError, () -> {});
    }

    private void handleBreakpointChange(XBreakpoint<?> bp) {
        if (bp.getType() instanceof LuaExceptionBreakpointType) {
            syncConfig();
        } else if (isLuaLine(bp)) {
            syncBreakpoints();
        }
    }

    private static boolean isLuaLine(XBreakpoint<?> bp) {
        if (!(bp instanceof XLineBreakpoint<?> line)) return false;
        XSourcePosition pos = line.getSourcePosition();
        return pos != null && "lua".equalsIgnoreCase(pos.getFile().getExtension());
    }

    private List<Session.Breakpoint> activeBreakpoints() {
        if (getSession().areBreakpointsMuted()) return List.of();
        return ReadAction.compute(() -> IdeaDebug.lines(getSession().getProject()));
    }

    private boolean isBreakOnError() {
        if (getSession().areBreakpointsMuted()) return false;
        return ReadAction.compute(() -> {
            var type = XDebuggerUtil.getInstance().findBreakpointType(LuaExceptionBreakpointType.class);
            if (type == null) return false;
            for (var bp : XDebuggerManager.getInstance(getSession().getProject()).getBreakpointManager().getBreakpoints(type)) {
                if (bp.isEnabled()) return true;
            }
            return false;
        });
    }

    private void syncBreakpoints() {
        JsonObject msg = new JsonObject();
        msg.addProperty("cmd", "breakpoints");
        msg.add("items", LuaDebugClient.encodeBreakpoints(activeBreakpoints()));
        client.send(msg);
    }

    private void syncConfig() {
        JsonObject msg = new JsonObject();
        msg.addProperty("cmd", "config");
        msg.addProperty("breakOnError", isBreakOnError());
        client.send(msg);
    }

    private void onEvent(JsonObject event) {
        String type = event.get("event").getAsString();
        if ("stopped".equals(type)) {
            finishedNormally = true;
            return;
        }
        if ("output".equals(type)) {
            String stream = event.has("stream") ? event.get("stream").getAsString() : "stdout";
            String text = event.has("text") ? event.get("text").getAsString() : "";
            processHandler.notifyTextAvailable(text + "\n",
                    "stderr".equals(stream) ? ProcessOutputTypes.STDERR : ProcessOutputTypes.STDOUT);
            return;
        }
        if ("verified".equals(type)) {
            markBreakpointsVerified(event.get("items"));
            return;
        }
        if ("bpHitOnce".equals(type)) {
            String path = event.has("path") ? event.get("path").getAsString() : "";
            int line = event.has("line") ? event.get("line").getAsInt() : 0;
            removeTemporaryBreakpoint(path, line);
            return;
        }
        if ("paused".equals(type)) {
            List<LuaStackFrame> frames = new ArrayList<>();
            JsonElement rawFrames = event.get("frames");
            if (rawFrames != null && rawFrames.isJsonArray()) {
                for (JsonElement el : rawFrames.getAsJsonArray()) {
                    JsonObject f = el.getAsJsonObject();
                    String params = f.has("params") ? f.get("params").getAsString() : "";
                    frames.add(new LuaStackFrame(
                            f.get("id").getAsInt(),
                            f.get("name").getAsString(),
                            params,
                            f.get("file").getAsString(),
                            f.get("line").getAsInt()
                    ));
                }
            }
            if (!frames.isEmpty()) {
                String reason = event.has("reason") ? event.get("reason").getAsString() : "";
                if ("exception".equals(reason) && event.has("error")) {
                    getSession().reportError("Lua error: " + event.get("error").getAsString());
                }
                getSession().positionReached(new LuaSuspendContext(frames));
            }
        }
    }

    private static String normPath(String path) {
        String s = path.replace('\\', '/');
        return s.length() >= 2 && s.charAt(1) == ':' ? s.toLowerCase(Locale.ROOT) : s;
    }

    private void markBreakpointsVerified(@Nullable JsonElement rawItems) {
        if (rawItems == null || !rawItems.isJsonArray()) return;
        Set<String> keys = new HashSet<>();
        for (JsonElement el : rawItems.getAsJsonArray()) {
            JsonObject o = el.getAsJsonObject();
            if (o.has("path") && o.has("line")) {
                keys.add(normPath(o.get("path").getAsString()) + ":" + o.get("line").getAsInt());
            }
        }
        if (keys.isEmpty()) return;
        ReadAction.run(() -> {
            for (var bp : XDebuggerManager.getInstance(getSession().getProject()).getBreakpointManager().getAllBreakpoints()) {
                if (bp instanceof XLineBreakpoint<?> line && line.isEnabled() && line.getSourcePosition() != null) {
                    String k = normPath(line.getSourcePosition().getFile().getPath()) + ":" + (line.getLine() + 1);
                    if (keys.contains(k)) {
                        getSession().setBreakpointVerified(line);
                    }
                }
            }
        });
    }

    private void removeTemporaryBreakpoint(String path, int lineNo) {
        String target = normPath(path) + ":" + lineNo;
        ApplicationManager.getApplication().invokeLater(() -> {
            Project project = getSession().getProject();
            if (project.isDisposed()) return;
            var manager = XDebuggerManager.getInstance(project).getBreakpointManager();
            ApplicationManager.getApplication().runWriteAction(() -> {
                for (var bp : manager.getAllBreakpoints()) {
                    if (bp instanceof XLineBreakpoint<?> line && line.isTemporary() && line.getSourcePosition() != null) {
                        String k = normPath(line.getSourcePosition().getFile().getPath()) + ":" + (line.getLine() + 1);
                        if (target.equals(k)) manager.removeBreakpoint(line);
                    }
                }
            });
        });
    }

    private void sendStep(String cmd) {
        syncBreakpoints();
        syncConfig();
        JsonObject msg = new JsonObject();
        msg.addProperty("cmd", cmd);
        client.send(msg);
    }

    @Override public void resume(@Nullable XSuspendContext context) { sendStep("continue"); }
    @Override public void startStepOver(@Nullable XSuspendContext context) { sendStep("stepOver"); }
    @Override public void startStepInto(@Nullable XSuspendContext context) { sendStep("stepInto"); }
    @Override public void startStepOut(@Nullable XSuspendContext context) { sendStep("stepOut"); }

    @Override
    public void runToPosition(@NotNull XSourcePosition position, @Nullable XSuspendContext context) {
        syncBreakpoints();
        syncConfig();
        JsonObject msg = new JsonObject();
        msg.addProperty("cmd", "runTo");
        msg.addProperty("path", position.getFile().getPath());
        msg.addProperty("line", position.getLine() + 1);
        client.send(msg);
    }

    @Override
    public void startPausing() {
        JsonObject msg = new JsonObject();
        msg.addProperty("cmd", "pause");
        client.send(msg);
    }

    private void stopFromSession() {
        if (finishedNormally) {
            MessageBusConnection conn = bus;
            bus = null;
            if (conn != null) conn.disconnect();
            client.close();
            return;
        }
        if (stopped.compareAndSet(false, true)) {
            cleanup();
            getSession().stop();
        }
    }

    @Override
    public void stop() {
        if (stopped.compareAndSet(false, true)) {
            cleanup();
            session.close();
        }
    }

    private void cleanup() {
        MessageBusConnection conn = bus;
        bus = null;
        if (conn != null) conn.disconnect();
        JsonObject msg = new JsonObject();
        msg.addProperty("cmd", "stop");
        client.send(msg);
        client.close();
        if (!processHandler.isProcessTerminating() && !processHandler.isProcessTerminated()) {
            processHandler.destroyProcess();
        }
    }

    private static final class LuaStackTraceFilter implements Filter {
        private final Project project;
        LuaStackTraceFilter(Project project) { this.project = project; }

        @Override
        public @Nullable Result applyFilter(@NotNull String line, int entireLength) {
            int lineStart = entireLength - line.length();
            List<ResultItem> items = null;
            Matcher m = LUA_LOCATION.matcher(line);
            while (m.find()) {
                String path = m.group(1).replace('\\', '/');
                int lineNo;
                try { lineNo = Integer.parseInt(m.group(2)); }
                catch (NumberFormatException ignored) { continue; }
                VirtualFile vf = LocalFileSystem.getInstance().findFileByPath(path);
                if (vf == null) continue;
                if (items == null) items = new ArrayList<>();
                items.add(new ResultItem(
                        lineStart + m.start(),
                        lineStart + m.end(),
                        new OpenFileHyperlinkInfo(project, vf, Math.max(0, lineNo - 1))
                ));
            }
            return items == null ? null : new Result(items);
        }
    }

    private final class LuaBreakpointHandler extends XBreakpointHandler<XLineBreakpoint<XBreakpointProperties>> {
        LuaBreakpointHandler() { super(LuaBreakpointType.class); }
        @Override public void registerBreakpoint(@NotNull XLineBreakpoint<XBreakpointProperties> bp) { syncBreakpoints(); }
        @Override public void unregisterBreakpoint(@NotNull XLineBreakpoint<XBreakpointProperties> bp, boolean temporary) { syncBreakpoints(); }
    }

    private final class LuaExceptionBreakpointHandler extends XBreakpointHandler<XBreakpoint<XBreakpointProperties>> {
        LuaExceptionBreakpointHandler() { super(LuaExceptionBreakpointType.class); }
        @Override public void registerBreakpoint(@NotNull XBreakpoint<XBreakpointProperties> bp) { syncConfig(); }
        @Override public void unregisterBreakpoint(@NotNull XBreakpoint<XBreakpointProperties> bp, boolean temporary) { syncConfig(); }
    }

    private final class LuaSuspendContext extends XSuspendContext {
        private final LuaExecutionStack stack;
        LuaSuspendContext(List<LuaStackFrame> frames) {
            this.stack = new LuaExecutionStack(frames);
        }
        @Override public XExecutionStack getActiveExecutionStack() { return stack; }
        @Override public XExecutionStack[] getExecutionStacks() { return new XExecutionStack[]{ stack }; }
    }

    private static final class LuaExecutionStack extends XExecutionStack {
        private final List<LuaStackFrame> frames;
        LuaExecutionStack(List<LuaStackFrame> frames) {
            super("Lua Main");
            this.frames = frames;
        }
        @Override public @Nullable XStackFrame getTopFrame() { return frames.isEmpty() ? null : frames.get(0); }
        @Override
        public void computeStackFrames(int firstFrameIndex, XStackFrameContainer container) {
            if (firstFrameIndex < frames.size()) {
                container.addStackFrames(frames.subList(firstFrameIndex, frames.size()), true);
            } else {
                container.addStackFrames(List.of(), true);
            }
        }
    }

    private final class LuaStackFrame extends XStackFrame {
        private final int frameId;
        private final String name;
        private final String params;
        private final String file;
        private final int line;
        private final XSourcePosition position;

        LuaStackFrame(int frameId, String name, String params, String file, int line) {
            this.frameId = frameId;
            this.name = name;
            this.params = params;
            this.file = file;
            this.line = line;
            VirtualFile vf = LocalFileSystem.getInstance().findFileByPath(file);
            if (vf == null) vf = LocalFileSystem.getInstance().refreshAndFindFileByPath(file);
            this.position = vf == null ? null : XDebuggerUtil.getInstance().createPosition(vf, Math.max(0, line - 1));
        }

        @Override public @Nullable XSourcePosition getSourcePosition() { return position; }
        @Override public @NotNull Object getEqualityObject() { return file + ":" + name + ":" + frameId; }

        @Override
        public void customizePresentation(@NotNull ColoredTextContainer component) {
            component.setIcon(AllIcons.Debugger.Frame);
            component.append(name, SimpleTextAttributes.REGULAR_ATTRIBUTES);
            if (params != null && !params.isEmpty()) {
                component.append("(" + params + ")", SimpleTextAttributes.REGULAR_ATTRIBUTES);
            }
            String shortFile = file.contains("/") ? file.substring(file.lastIndexOf('/') + 1) : file;
            component.append(" (" + shortFile + ":" + line + ")", SimpleTextAttributes.GRAY_ATTRIBUTES);
        }

        @Override
        public void computeChildren(@NotNull XCompositeNode node) {
            JsonObject req = new JsonObject();
            req.addProperty("cmd", "vars");
            req.addProperty("frame", frameId);
            client.request(req).whenComplete((res, err) -> {
                if (node.isObsolete()) return;
                if (err != null) {
                    node.setErrorMessage(I18n.t("debug.err.vars", err.getMessage()));
                    return;
                }
                XValueChildrenList list = new XValueChildrenList();
                addValues(list, res.get("locals"));
                addValues(list, res.get("inputs"));
                List<LuaValue> upvalues = parseList(res.get("upvalues"));
                if (!upvalues.isEmpty()) {
                    list.addBottomGroup(new LuaValueGroup("Upvalues", AllIcons.Debugger.Value, upvalues, true));
                }
                List<LuaValue> globals = parseList(res.get("globals"));
                if (!globals.isEmpty()) {
                    list.addBottomGroup(new LuaValueGroup("Globals", AllIcons.Nodes.Static, globals, false));
                }
                node.addChildren(list, true);
            });
        }

        @Override
        public @NotNull XDebuggerEvaluator getEvaluator() {
            return new LuaEvaluator(frameId);
        }
    }

    private static final class LuaValueGroup extends XValueGroup {
        private final Icon icon;
        private final List<LuaValue> items;
        private final boolean autoExpand;

        LuaValueGroup(String name, Icon icon, List<LuaValue> items, boolean autoExpand) {
            super(name);
            this.icon = icon;
            this.items = items;
            this.autoExpand = autoExpand;
        }

        @Override public @Nullable Icon getIcon() { return icon; }
        @Override public boolean isAutoExpand() { return autoExpand; }

        @Override
        public void computeChildren(@NotNull XCompositeNode node) {
            XValueChildrenList list = new XValueChildrenList(items.size());
            for (LuaValue item : items) list.add(item);
            node.addChildren(list, true);
        }
    }

    private final class LuaEvaluator extends XDebuggerEvaluator {
        private final int frameId;
        LuaEvaluator(int frameId) { this.frameId = frameId; }

        @Override
        public void evaluate(@NotNull String expression, @NotNull XEvaluationCallback callback, @Nullable XSourcePosition position) {
            JsonObject req = new JsonObject();
            req.addProperty("cmd", "eval");
            req.addProperty("frame", frameId);
            req.addProperty("expr", expression);
            client.request(req).whenComplete((res, err) -> {
                if (err != null) {
                    callback.errorOccurred(I18n.t("debug.err.eval", err.getMessage()));
                    return;
                }
                if (res.has("ok") && res.get("ok").getAsBoolean() && res.has("value")) {
                    callback.evaluated(toValue(res.getAsJsonObject("value")));
                } else {
                    callback.errorOccurred(res.has("error") ? res.get("error").getAsString() : I18n.t("debug.err.evalShort"));
                }
            });
        }

        @Override
        public @Nullable TextRange getExpressionRangeAtOffset(@NotNull Project project, @NotNull Document document,
                                                              int offset, boolean sideEffectsAllowed) {
            CharSequence seq = document.getCharsSequence();
            int len = seq.length();
            if (offset < 0 || offset >= len) return null;
            int end = offset;
            while (end < len && isIdent(seq.charAt(end))) end++;
            int start = offset;
            while (start > 0 && isExprPrefix(seq.charAt(start - 1))) start--;
            while (start < end && !isIdentStart(seq.charAt(start))) start++;
            if (start >= end) return null;
            if (end < len && seq.charAt(end) == '[') {
                int close = end + 1;
                while (close < len && seq.charAt(close) != ']' && seq.charAt(close) != '\n') close++;
                if (close < len && seq.charAt(close) == ']') end = close + 1;
            }
            return new TextRange(start, end);
        }

        private static boolean isIdentStart(char c) { return Character.isLetter(c) || c == '_'; }
        private static boolean isIdent(char c) { return Character.isLetterOrDigit(c) || c == '_'; }
        private static boolean isExprPrefix(char c) { return isIdent(c) || c == '.' || c == '[' || c == ']'; }
    }

    private void addValues(XValueChildrenList list, @Nullable JsonElement element) {
        if (element != null && element.isJsonArray()) {
            for (JsonElement el : element.getAsJsonArray()) {
                list.add(toValue(el.getAsJsonObject()));
            }
        }
    }

    private List<LuaValue> parseList(@Nullable JsonElement element) {
        List<LuaValue> items = new ArrayList<>();
        if (element != null && element.isJsonArray()) {
            for (JsonElement el : element.getAsJsonArray()) {
                items.add(toValue(el.getAsJsonObject()));
            }
        }
        return items;
    }

    private XValueChildrenList parseValues(@Nullable JsonElement element) {
        XValueChildrenList list = new XValueChildrenList();
        addValues(list, element);
        return list;
    }

    private LuaValue toValue(JsonObject obj) {
        String name = obj.has("name") ? obj.get("name").getAsString() : "";
        String type = obj.has("type") ? obj.get("type").getAsString() : "";
        String value = obj.has("value") ? obj.get("value").getAsString() : "";
        boolean hasChildren = obj.has("hasChildren") && obj.get("hasChildren").getAsBoolean();
        int ref = obj.has("ref") ? obj.get("ref").getAsInt() : 0;
        int editId = obj.has("editId") ? obj.get("editId").getAsInt() : 0;
        String editText = obj.has("editText") ? obj.get("editText").getAsString() : null;
        String evalPath = obj.has("evalPath") ? obj.get("evalPath").getAsString() : null;
        int fullRef = obj.has("fullRef") ? obj.get("fullRef").getAsInt() : 0;
        int fullLen = obj.has("fullLen") ? obj.get("fullLen").getAsInt() : 0;
        return new LuaValue(name, type, value, hasChildren, ref, editId, editText, evalPath, fullRef, fullLen);
    }

    private final class LuaValue extends XNamedValue {
        private static final int PAGE_SIZE = 100;
        private final String type;
        private final String value;
        private final boolean hasChildren;
        private final int ref;
        private final int editId;
        private final @Nullable String editText;
        private final @Nullable String evalPath;
        private final int fullRef;
        private final int fullLen;

        LuaValue(String name, String type, String value, boolean hasChildren, int ref, int editId,
                 @Nullable String editText, @Nullable String evalPath, int fullRef, int fullLen) {
            super(name);
            this.type = type;
            this.value = value;
            this.hasChildren = hasChildren;
            this.ref = ref;
            this.editId = editId;
            this.editText = editText;
            this.evalPath = evalPath;
            this.fullRef = fullRef;
            this.fullLen = fullLen;
        }

        @Override
        public @Nullable String getEvaluationExpression() {
            return evalPath;
        }

        @Override
        public void computePresentation(@NotNull XValueNode node, @NotNull XValuePlace place) {
            Icon icon = switch (type) {
                case "table" -> AllIcons.Debugger.Db_array;
                case "function" -> AllIcons.Nodes.Function;
                case "number", "boolean", "nil", "string" -> AllIcons.Debugger.Db_primitive;
                default -> AllIcons.Debugger.Value;
            };
            node.setPresentation(icon, type, value, hasChildren);
            if (fullRef > 0) {
                String label = fullLen > 0 ? "... View (" + fullLen + " bytes)" : "... View";
                node.setFullValueEvaluator(new XFullValueEvaluator(label) {
                    @Override
                    public void startEvaluation(@NotNull XFullValueEvaluationCallback callback) {
                        JsonObject req = new JsonObject();
                        req.addProperty("cmd", "fullValue");
                        req.addProperty("fullRef", fullRef);
                        client.request(req).whenComplete((res, err) -> {
                            if (callback.isObsolete()) return;
                            if (err != null) {
                                callback.errorOccurred(I18n.t("debug.err.fullValue", err.getMessage()));
                            } else if (res.has("ok") && res.get("ok").getAsBoolean() && res.has("text")) {
                                callback.evaluated(res.get("text").getAsString());
                            } else {
                                callback.errorOccurred(res.has("error") ? res.get("error").getAsString() : I18n.t("debug.err.readShort"));
                            }
                        });
                    }
                });
            }
        }

        @Override
        public @Nullable XValueModifier getModifier() {
            if (editId <= 0) return null;
            return new XValueModifier() {
                @Override
                public @Nullable String getInitialValueEditorText() {
                    return editText;
                }

                @Override
                public void setValue(@NotNull XExpression expression, @NotNull XModificationCallback callback) {
                    JsonObject req = new JsonObject();
                    req.addProperty("cmd", "setVar");
                    req.addProperty("editId", editId);
                    req.addProperty("expr", expression.getExpression());
                    client.request(req).whenComplete((res, err) -> {
                        if (err != null) {
                            callback.errorOccurred(I18n.t("debug.err.setValue", err.getMessage()));
                            return;
                        }
                        if (res.has("ok") && res.get("ok").getAsBoolean()) {
                            callback.valueModified();
                        } else {
                            callback.errorOccurred(res.has("error") ? res.get("error").getAsString() : I18n.t("debug.err.setShort"));
                        }
                    });
                }
            };
        }

        @Override
        public void computeChildren(@NotNull XCompositeNode node) {
            if (!hasChildren || ref <= 0) {
                node.addChildren(XValueChildrenList.EMPTY, true);
                return;
            }
            loadChildren(node, 0);
        }

        private void loadChildren(@NotNull XCompositeNode node, int offset) {
            JsonObject req = new JsonObject();
            req.addProperty("cmd", "children");
            req.addProperty("ref", ref);
            req.addProperty("start", offset);
            req.addProperty("count", PAGE_SIZE);
            client.request(req).whenComplete((res, err) -> {
                if (node.isObsolete()) return;
                if (err != null) {
                    node.setErrorMessage(I18n.t("debug.err.expand", err.getMessage()));
                    return;
                }
                int total = res.has("total") ? res.get("total").getAsInt() : 0;
                int nextOffset = res.has("nextOffset") ? res.get("nextOffset").getAsInt() : total;
                int remaining = Math.max(0, total - nextOffset);
                node.addChildren(parseValues(res.get("children")), remaining == 0);
                if (remaining > 0) {
                    node.tooManyChildren(remaining, () -> loadChildren(node, nextOffset));
                }
            });
        }
    }
}

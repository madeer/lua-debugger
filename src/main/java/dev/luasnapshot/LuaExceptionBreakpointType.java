package dev.luasnapshot;

import com.intellij.xdebugger.breakpoints.XBreakpoint;
import com.intellij.xdebugger.breakpoints.XBreakpointProperties;
import com.intellij.xdebugger.breakpoints.XBreakpointType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** 在 IDEA 的 View Breakpoints (Ctrl+Shift+F8) 中提供「Lua 异常断点」开关，默认关闭，开启后在 Lua 报错现场暂停。 */
public final class LuaExceptionBreakpointType
        extends XBreakpointType<XBreakpoint<XBreakpointProperties>, XBreakpointProperties> {
    static final String ID = "lua-snapshot-exception";

    public LuaExceptionBreakpointType() {
        super(ID, "Lua Exception Breakpoints");
    }

    @Override
    public @NotNull String getDisplayText(XBreakpoint<XBreakpointProperties> breakpoint) {
        return "Any Lua error";
    }

    @Override
    public @Nullable XBreakpointProperties createProperties() {
        return null;
    }

    @Override
    public @Nullable XBreakpoint<XBreakpointProperties> createDefaultBreakpoint(
            @NotNull XBreakpointCreator<XBreakpointProperties> creator) {
        XBreakpoint<XBreakpointProperties> bp = creator.createBreakpoint(null);
        bp.setEnabled(false);
        return bp;
    }
}

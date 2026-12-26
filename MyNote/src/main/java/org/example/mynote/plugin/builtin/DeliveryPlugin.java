package org.example.mynote.plugin.builtin;

import lombok.RequiredArgsConstructor;
import org.example.mynote.common.BizException;
import org.example.mynote.plugin.*;
import org.springframework.stereotype.Component;
import java.util.Map;

/** Generic workflow calls use the same account and target checks as legacy XW/1. */
@Component
@RequiredArgsConstructor
public class DeliveryPlugin implements AiToolPlugin {
    private final FeishuTool sender;
    public String id() {return "delivery";}
    public String name() {return "发送到飞书群";}
    public String description() {return "核对已配置的群名及消息后发送";}
    public String renderType() {return "text";}
    public boolean requiresModel() {return false;}
    public boolean insertable() {return false;}
    public AiToolResult run(AiToolContext ctx,AiToolRequest req) {
        ctx.requireNote(req.getNoteId());
        if (!(req.getParams().get("args") instanceof Map<?,?> args) || !(args.get("text") instanceof String text) || text.isBlank())
            throw new BizException("请绑定消息正文");
        return sender.previewOrSend(ctx.userId(),req,text);
    }
}

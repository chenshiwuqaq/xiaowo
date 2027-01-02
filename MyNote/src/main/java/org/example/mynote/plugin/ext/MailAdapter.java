package org.example.mynote.plugin.ext;

import com.fasterxml.jackson.databind.*;
import lombok.RequiredArgsConstructor;
import org.example.mynote.common.BizException;
import org.example.mynote.service.QqMailbox;
import org.springframework.stereotype.Component;
import java.util.UUID;

@Component
@RequiredArgsConstructor
final class MailAdapter implements ServiceRegistry.Adapter {
    private final QqMailbox mail;
    private final ObjectMapper json;
    public String id() {return "qq-mail-reader";}
    public boolean canRemember() {return true;}
    public UUID connect(String account,String secret) {return mail.connect(account,secret).session();}
    public void close(UUID session) {mail.close(session);}
    public JsonNode call(UUID session,String tool,JsonNode args) {
        return switch (tool) {
            case "list" -> {
                var page=mail.page(session,args.get("page").asInt());
                yield json.createObjectNode().put("total",page.total()).set("messages",json.valueToTree(page.messages().stream().map(h->new QqMailbox.Header(h.uid(),h.subject(),h.from(),h.date()==null?0L:h.date(),h.unread())).toList()));
            }
            case "get" -> json.createObjectNode().put("body",mail.message(session,args.get("uid").asLong()));
            default -> throw new BizException("工具不可用");
        };
    }
}

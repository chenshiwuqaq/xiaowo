package org.example.mynote.plugin;

import lombok.RequiredArgsConstructor;
import org.example.mynote.common.*;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/ai/tools")
@RequiredArgsConstructor
public class CompositionController {
    private final PluginStore store;
    private final ToolCatalog catalog;

    public record Trial(List<PluginSpec.Step> steps,String sample) {}
    @PostMapping("/trial")
    public Result<String> trial(@RequestBody Trial trial) {
        UserContext.require();
        var spec=new PluginSpec(1,null,null,null,trial.steps(),null,null);
        spec.check(PluginSpec.FLOW,null);
        if (trial.sample()==null || trial.sample().isBlank() || trial.sample().length()>100000) throw new BizException("请提供模拟选区");
        var values=new HashMap<String,String>();
        values.put("selected",trial.sample());
        values.put("selection",trial.sample());
        values.put("markdown",trial.sample());
        values.put("title","阅读记录");
        String value="";
        for (var s:trial.steps()) {
            if (s.target()!=null || s.op().equals("ai")) throw new BizException("请保存后在笔记页选择「运行到此步」，以便核对授权与实际输入");
            value=values.get(s.bind().get("text"));
            if (value==null) throw new BizException("模拟选区无法提供此输入，请在笔记中试运行");
            if (!Set.of("source","copy","insert","preview").contains(s.op()))
                value=Workflow.transform(s.op(),s.arg(),value,null,java.time.Duration.ZERO);
            values.put("step."+s.stepId()+".text",value);
        }
        return Result.ok(value);
    }

    @GetMapping("/catalog")
    public Result<List<ToolCatalog.Tool>> tools() {
        return Result.ok(catalog.index(UserContext.require()).entries().values().stream().map(ToolCatalog.Entry::info).toList());
    }

    @GetMapping("/affected/{id}")
    public Result<List<String>> affected(@PathVariable String id) {
        return Result.ok(catalog.index(UserContext.require()).affected(id));
    }

    public record Bindings(String runtime,Map<String,PluginSpec.Ref> variables,String purpose) {}

    @GetMapping("/arguments")
    public Result<List<Bindings>> bindings() {
        return Result.ok(catalog.index(UserContext.require()).entries().values().stream()
                .filter(e->e.schema()!=null).map(e->new Bindings(e.info().runtime(),e.spec().variables(),e.spec().purpose())).toList());
    }

    @PutMapping("/arguments")
    public Result<Void> bind(@RequestBody Bindings request) {
        long user=UserContext.require();
        var index=catalog.index(user);
        var e=index.runtime(request.runtime());
        var map=request.variables();
        if (e.schema()==null || map==null || map.size()>32) throw new BizException("请检查工具参数");
        for (var kv:map.entrySet()) {
            var ref=kv.getValue();
            if (ref==null || ref.target()==null) throw new BizException("请重新绑定");
            ref.target().check();
            var source=index.require(ref.target()).info();
            if (source.target().pluginId().equals(e.info().target().pluginId())) throw new BizException("不能引用自身");
            var field=source.field(ref.outputKey());
            if (!field.type().equals(ref.type()) || e.info().inputs().stream().noneMatch(f->f.key().equals(kv.getKey()) && f.type().equals(field.type())))
                throw new BizException("输入与来源字段类型不符："+kv.getKey());
        }
        if (request.purpose()!=null && request.purpose().length()>300 || !map.isEmpty() && !e.info().outputs().isEmpty()
                && (request.purpose()==null || request.purpose().isBlank())) throw new BizException("请说明再次开放上游结果的来源和用途");
        store.arguments(user,e.info().target(),new PluginSpec(1,null,null,map,null,null,request.purpose()));
        return Result.ok();
    }

    @GetMapping("/grants")
    public Result<List<PluginStore.Grant>> grants() {
        return Result.ok(store.grants(UserContext.require()));
    }

    public record Choice(PluginStore.Grant grant,boolean allow) {}
    @PutMapping("/grants")
    public Result<Void> change(@RequestBody Choice choice) {
        long user=UserContext.require();
        var g=choice.grant();
        if (choice.allow()) {
            var index=catalog.index(user);
            var e=index.entries().values().stream().filter(a->a.info().target().pluginId().equals(g.consumer()))
                    .filter(a->a.spec().variables().values().stream().anyMatch(ref->catalog.permission(index,a,ref).equals(g)))
                    .findFirst().orElseThrow(()->new BizException("请先安装来源插件"));
            index.runtime(e.info().runtime());
        }
        store.grant(user,g,choice.allow());
        return Result.ok();
    }
}

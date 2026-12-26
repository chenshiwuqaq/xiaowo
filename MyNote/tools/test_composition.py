"""Local disposable database only. Standalone references, cache, preview and workflow tests."""
from test_extensions import account, api, BaseHTTPRequestHandler, ThreadingHTTPServer, threading, json, sys, bundle
from concurrent.futures import ThreadPoolExecutor

calls = []
started, finish = threading.Event(), threading.Event()


class Model(BaseHTTPRequestHandler):
    def do_POST(self):
        data = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        system, user = [m['content'] for m in data['messages']]
        calls.append((system, user))
        answer = '观察 {{title}}' if system == 'A' else '问题'
        if system=='A' and getattr(self.server,'fail',False):
            self.server.fail=False
            answer=' '
        if system == 'A' and self.server.slow:
            self.server.slow = False
            started.set()
            finish.wait(10)
            answer = '旧值'
        self.send_response(200)
        self.end_headers()
        self.wfile.write(json.dumps({'choices':[{'message':{'content':answer}}]}).encode())


def main():
    author, user, third = account(), account(), account()
    from pathlib import Path
    api(author,'/extensions/upload',Path('runtime/examples/reading-layout.zip').read_bytes())
    rid=api(author,'/extensions')[0]['id']
    sim=api(author,f'/extensions/{rid}/simulate',dict(tool='format',args=dict(point='甲',excerpt='乙')))
    assert sim['outputs']=={'layout':'## 核心观点\n甲\n\n## 原摘录\n乙'}
    print('PASS simulated JS package with declared public and private outputs')
    tools = '/ai/tools'
    mine = tools + '/mine'
    sample = '观察先于解释\n\n保留出处\n观察先于解释'
    data = dict(title='阅读记录', content=sample+'\n私人备注', noteType=4)
    note = api(user, '/note', data)['id']
    other = api(user, '/note', data)['id']
    out = dict(key='point', label='核心观点', type='text', source='text', open=True)
    a = dict(toolId='analysis', name='摘录分析', systemPrompt='A', userTemplate='{{selected}}',
             spec=dict(version=1, outputs=[out,dict(out, key='private',label='私人批注',open=False)]))
    source = api(author, mine, a)
    release = api(author, '/market', dict(sourceToolId=source['id'], category=0))
    install = '/market/'+str(release['id'])+'/use'
    api(user, install, method='POST')
    assert source['pluginId']==release['pluginId']
    assert '私人批注' not in json.dumps(api(user,'/market/'+str(release['id'])),ensure_ascii=False)
    api(user,'/market/'+str(release['id'])+'/rebind/'+str(source['id']),method='POST',reject=True)
    catalog = api(user, tools+'/catalog')
    t = next(x for x in catalog if x['runtime']=='user:analysis')
    assert [f['key'] for f in t['outputs']]==['point']
    ref = dict(target=t['target'],outputKey='point',type='text',label='核心观点')
    b = dict(toolId='review',name='复习问题',systemPrompt='B',userTemplate='提问 {{var.a}}',
             spec=dict(version=1,variables=dict(a=ref)))
    consumer = api(user,mine,b)
    def run(name, params=None, nid=note, selection=sample, reject=False,token=user):
        return api(token,tools+'/run',dict(id='user:'+name,noteId=nid,selection=selection,params=params or {}),reject=reject)
    def review(**kwargs):return run('review',**kwargs)
    def grant(allow=True):api(user,tools+'/grants',dict(grant=g,allow=allow),'PUT')
    api(user, '/ai/config/save',dict(providerCode='custom',baseUrl='http://127.0.0.1:19766/v1',
                                    modelName='fixture',apiKey='local-fixture',defaultConfig=True))
    assert not calls
    run('analysis')
    g=review()['data']['grant']
    grant()
    for _ in range(2):review()
    assert calls==[('A',sample),('B','提问 观察 {{title}}'),('B','提问 观察 {{title}}')],calls
    assert review(nid=other)['data']['action']=='refresh'
    assert review(selection='观察先于解释')['data']['action']=='refresh'
    review(token=author,reject=True)
    api(user,'/note/'+str(note),dict(data,content=data['content']+'改'),'PUT')
    assert review()['data']['action']=='refresh' and len(calls)==3
    run('analysis')
    review()
    assert [s for s,_ in calls]==list('ABBAB')
    grant(False)
    assert review()['data']['action']=='grant'
    grant()
    with ThreadPoolExecutor(2) as pool:
        server.slow=True
        future=pool.submit(run,'analysis')
        assert started.wait(5)
        run('analysis')
        finish.set()
        future.result()
    assert '旧值' not in review(params={'inspect':True})['data']['text']
    server.fail=True
    run('analysis',reject=True)
    assert review(params={'inspect':True})['data']['text']=='提问 观察 {{title}}'
    share=api(user,'/market',dict(sourceToolId=consumer['id'],category=0))
    assert '观察' not in json.dumps(share,ensure_ascii=False)
    api(third,'/market/'+str(share['id'])+'/use',method='POST')
    n=api(third,'/note',data)['id']
    review(token=third,nid=n,reject=True)
    api(third,install,method='POST')
    assert review(token=third,nid=n)['data']['action']=='grant'
    api(user,mine,dict(b,toolId='secret',spec=dict(version=1,variables={'a':dict(ref,outputKey='private')})))
    run('secret',reject=True)
    print('PASS two consumers, A/B call counts, grants, cross-note, selection, concurrency, private fields')
    # Transitive provenance and cycle detection. No extra source calls during lookup.
    chained=dict(b,toolId='next',name='问题卡',spec=dict(version=1,variables=dict(a=ref),outputs=[out],purpose='复习卡片'))
    second=api(user,mine,chained)
    secondTarget=next(x['target'] for x in api(user,tools+'/catalog') if x['runtime']=='user:next')
    last=dict(b,toolId='last',name='检查',spec=dict(version=1,variables=dict(a=dict(ref,target=secondTarget)),outputs=[out],purpose='检查'))
    end=api(user,mine,last)
    for plugin in ['next','last']:
        approval=run(plugin)['data']['grant']
        api(user,tools+'/grants',dict(grant=approval,allow=True),'PUT')
        run(plugin)
    before=len(calls)
    assert run('last',dict(inspect=True))['renderType']=='inspect'
    run('analysis')
    assert run('last')['data']['action']=='refresh' and len(calls)==before+1
    endTarget=next(x['target'] for x in api(user,tools+'/catalog') if x['runtime']=='user:last')
    chained['spec']['variables']['a']=dict(ref,target=endTarget)
    api(user,mine+'/'+str(second['id']),chained,'PUT')
    run('last',reject=True)
    assert len(calls)==before+1
    print('PASS failed refresh preserves success / upstream revision / dependency cycle')
    steps=[]
    path='selection'
    for i,op in enumerate(['source','trim','unique','heading','preview']):
        steps.append(dict(stepId='s'+str(i),op=op,bind=dict(text=path),arg='## 读书摘录' if op=='heading' else None))
        path='step.s'+str(i)+'.text'
    flow=dict(toolId='flow',name='整理读书摘录',systemPrompt='#!xiaowo/flow-1',spec=dict(version=1,steps=steps))
    saved=api(user,mine,flow)
    expected='## 读书摘录\n观察先于解释\n保留出处'
    assert run('flow')['data']['text']==expected
    run('flow',selection='',reject=True)
    api(user,mine,dict(flow,toolId='bad',spec=dict(version=1,steps=steps[::-1])),reject=True)
    manifest=dict(name='排版',id='layout',description='整理摘录',version='1.0.0',runtime='js',permissions=[],tools=[
        dict(name='format',description='format',inputSchema=dict(type='object',properties=dict(
            a=dict(type='string'),b=dict(type='string')),required=['a','b']))])
    api(user,'/extensions/upload',bundle(manifest,'function run(ctx){return {text:ctx.args.a+" / "+ctx.args.b}}'))
    rid=api(user,'/extensions')[0]['id']
    api(user,f'/extensions/{rid}/install',dict(permissions=[]),'PUT')
    target=next(x['target'] for x in api(user,tools+'/catalog') if x['runtime']==f'ext:{rid}:format')
    steps.extend([dict(stepId='idea',op='call',target=t['target'],bind=dict(selection=path)),
                  dict(stepId='layout',op='call',target=target,bind=dict(a='step.idea.text',b='selection'))])
    api(user,mine+'/'+str(saved['id']),flow,'PUT')
    assert run('flow')['data']['text']=='观察 {{title}} / '+sample
    assert calls[-1]==('A',expected)
    print('PASS local sample, empty selection, forward-reference, prompt -> JS exact two inputs')

    assert run('flow',dict(until='s4'))['data']['text']==expected
    # Direct binding is independent of the flow, and cannot be overridden by hand.
    runtime=f'ext:{rid}:format'
    api(user,tools+'/arguments',dict(runtime=runtime,variables=dict(a=ref)),'PUT')
    direct=dict(id=runtime,noteId=note,selection=sample,params=dict(args=dict(b='正文')))
    permission=api(user,tools+'/run',direct)['data']['grant']
    api(user,tools+'/grants',dict(grant=permission,allow=True),'PUT')
    assert api(user,tools+'/run',direct)['data']['text']=='观察 {{title}} / 正文'
    direct['params']['args']['a']='override'
    api(user,tools+'/run',direct,reject=True)
    # Source labels may change without recalculating the field.
    a['name']='新的摘录分析'
    out['label']='要点'
    api(author,mine+'/'+str(source['id']),a,'PUT')
    same=api(author,'/market',dict(category=11,sourceToolId=source['id']))
    assert same['id']==release['id']
    api(user,install,method='POST')
    assert review(params=dict(inspect=True))['data']['text']=='提问 观察 {{title}}'
    installed=next(x for x in api(user,mine) if x['pluginId']==release['pluginId'])
    local=mine+'/'+str(installed['id'])
    api(user,local+'/toggle',method='PUT')
    review(reject=True)
    api(user,local+'/toggle',method='PUT')
    assert review(params=dict(inspect=True))['renderType']=='inspect'
    api(user,local,method='DELETE')
    review(reject=True)
    api(user,install,method='POST')
    assert review()['data']['action']=='grant'
    grant()
    assert review()['data']['action']=='refresh'
    run('analysis')
    api(user,'/note/'+str(note),method='DELETE')
    review(reject=True)
    api(user,'/note/'+str(note)+'/restore',method='PUT')
    assert review()['data']['action']=='refresh'
    print('PASS direct host binding / labels / disable / uninstall / reinstall / note cleanup')
    # Two personal connections to the same portable tool, with a second local MCP service.
    from mcp.writing_server import Handler, TOOL
    class Second(Handler):
        def reply(self,status,data=None):
            if data and 'result' in data and 'structuredContent' in data['result']:
                self.server.writes+=1
                if self.server.invalid:data['result']['structuredContent']['count']='bad'
            super().reply(status,data)
    TOOL['outputSchema']=dict(type='object',properties=dict(count=dict(type='integer')))
    with ThreadingHTTPServer(('127.0.0.1',8766),Second) as remote:
        remote.writes=0
        remote.invalid=False
        threading.Thread(target=remote.serve_forever,daemon=True).start()
        url='http://127.0.0.1:8766/mcp'
        discovered=api(author,'/extensions/discover',dict(endpoint=url))
        discovered[0]['outputs']=[dict(key='count',label='次数',source='count',type='number',open=True)]
        api(author,'/extensions/mcp',dict(id='send',name='模拟服务',description='整理摘录',version='1.0.0',
                                          runtime='mcp',permissions=['network'],endpoint=url,tools=discovered))
        service=api(author,'/extensions')[0]
        assert '8766' not in str(service)
        route='/extensions/'+str(service['id'])
        api(author,route+'/publish',dict(published=True),'PUT')
        def connect(who,name):
            api(who,'/extensions/connections',dict(name=name,endpoint=url))
            return next(c['id'] for c in api(who,'/extensions/connections') if c['name']==name)
        def bind(who,key,fail=False):api(who,route+'/binding',dict(connectionId=key),'PUT',reject=fail)
        for who in [user,third]:
            api(who,route+'/install',dict(permissions=['network']),'PUT')
        one,two=connect(user,'one'),connect(third,'two')
        bind(third,one,True)
        bind(user,one)
        bind(third,two)
        target=next(x['target'] for x in api(user,tools+'/catalog') if x['target']['pluginId']==service['pluginId'])
        final=dict(stepId='send',op='call',target=target,bind=dict(text=path,term='title'))
        external=dict(flow,toolId='mail',spec=dict(version=1,steps=steps[:5]+[final],outputs=[dict(out,source=path)],purpose='保留整理结果'))
        sender=api(author,mine,external)
        shared=api(author,'/market',dict(category=15,sourceToolId=sender['id']))
        for who in [user,third]:
            api(who,'/market/'+str(shared['id'])+'/use',method='POST')
        preview=run('mail')['data']
        assert preview['previous']==expected and '私人备注' not in preview['text'] and preview['destination']==url
        ticket=dict(confirmation=preview['confirmation'])
        run('mail',ticket,selection='changed',reject=True)
        bind(user,connect(user,'replacement'))
        run('mail',ticket,reject=True)
        assert remote.writes==0
        ticket=dict(confirmation=run('mail')['data']['confirmation'])
        run('mail',ticket)
        run('mail',ticket,reject=True)
        assert remote.writes==1
        their=run('mail',nid=n,token=third)['data']
        run('mail',dict(confirmation=their['confirmation']),nid=n,token=third)
        assert remote.writes==2
        remote.invalid=True
        run('mail',dict(confirmation=run('mail')['data']['confirmation']),reject=True)
        api(third,'/extensions/connections/'+str(two),method='DELETE')
        run('mail',nid=n,token=third,reject=True)
        assert remote.writes==3
        remote.shutdown()
    print('PASS portable workflow, two accounts, private MCP, structured data, changed approval, one-shot send')


if __name__=='__main__' and sys.argv[1:]==['--test-instance']:
    with ThreadingHTTPServer(('127.0.0.1',19766),Model) as server:
        server.slow=False
        threading.Thread(target=server.serve_forever,daemon=True).start()
        main()
        server.shutdown()

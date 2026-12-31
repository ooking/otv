'use strict';

// One in-flight request per phone session. Reports stay in this page and contain no stream URLs.
const probes = (() => {
    const reports = new Map(), nodeReports = new Map();
    let running, serial=Date.now();
    const errors = {
        nodeMissing:'节点不在当前订阅中，请重新选择线路', nodeConfig:'节点参数或协议不兼容',
        nodeDns:'电视无法解析节点域名', nodeBlocked:'节点域名没有可用的公网地址',
        nodeDial:'代理连接失败，请检查节点地址、协议和认证', nodeTls:'节点证书校验失败，请检查电视时间和节点域名',
        downgrade:'已拦截从 HTTPS 跳转至 HTTP，请更换播放源',
        cleartext:'分片使用 HTTP，订阅未允许明文视频',
        bridge:'HTTP 转发不可用', proxy:'请检查代理开关和节点', timeout:'连接超时',
        dns:'域名无法解析或地址受限', tls:'证书或安全连接异常', network:'连接失败或中断',
        limit:'订阅文件过大', format:'无法解析或没有可导入的内容', empty:'没有返回数据',
        page:'返回了网页或错误信息', manifest:'未找到可读的 HLS 分片',
        encrypted:'收到加密分片，请在电视播放确认', unknown:'收到数据，媒体格式待确认', changed:'订阅已变化，请刷新', stopped:'已停止'
    };
    const ms = value => value==null?'—':value+' ms';
    const category = a => a.ok?'ok':['unknown','encrypted'].includes(a.error)?'unknown':'failed';
    const reason = a => a.error==='unexpected'?'预期 HTTP 204，收到 '+a.code:a.code ? 'HTTP '+a.code+({401:' · 需要授权',403:' · 访问被拒',404:' · 地址不存在',429:' · 请求过多'}[a.code]||'')
        : errors[a.error]||'检测未完成';
    const route = a => a.direct==null?'—':a.direct?'直连':a.node && a.node!=='proxy'?'代理 · '+a.node:'代理';
    const label = item => item.node ? item.node.name : item.channel ? item.channel.name+(item.channel.streams>1?' · 源 '+((item.answer?.source??item.source??0)+1):'')
        : item.feed.name+' · 订阅';
    const available = f => state.channels.filter(c=>c.feed===f.id && !c.hidden);
    const elapsed = a => a.ok ? ms(a.ms) : category(a)==='unknown'?'待确认':'失败';
    const notes = '通过表示电视读到了媒体数据，实际画面和声音请用「在电视播放」确认。延时包含连接和读取清单、分片的时间。';
    function plan(feeds,mode) {
        const items=[];
        for (const feed of feeds) {
            items.push({feed});
            if (feed.proxy || !feed.enabled || mode==='link') continue;
            let channels=available(feed);
            if (mode==='quick' && channels.length>3) {
                channels=[channels[0],channels[Math.floor(channels.length/2)],channels[channels.length-1]];
            }
            for (const channel of channels) items.push({feed,channel});
        }
        return items;
    }
    const nodeNote='电视通过指定节点访问 https://www.gstatic.com/generate_204，计时到收到 HTTP 204，包含节点初始化、建连和 TLS 握手。测试站点可用不代表频道可播放。';
    function nodeReport(feed) {
        const report=nodeReports.get(feed.id);
        if (report?.items[0].feed.updated===feed.updated) return report;
        // 回退读取电视持久化保存的上一次节点测速结果
        if (!feed.active) return null;
        const saved=state.nodes.filter(n=>n.latency).map(node=>({feed,node,answer:node.latency}));
        if (!saved.length) return null;
        const at=saved.reduce((max,i)=>Math.max(max,i.answer.at||0),0)||Date.now();
        return {items:saved,at};
    }
    function nodes(feed) {
        const last=nodeReport(feed);
        const answers=new Map(last?.items.map(i=>[i.node.value,i.answer]));
        const search=el('input','search');
        search.placeholder='搜索节点，点按单独测试';
        const table=list();
        const draw=()=>{
            const query=search.value.trim().toLowerCase();
            const matches=state.nodes.filter(n=>n.name.toLowerCase().includes(query));
            table.replaceChildren(...matches.map(node=>{
                const a=answers.get(node.value);
                return row(node.name,a && !a.ok?reason(a):null,()=>run([{feed,node}]),a?elapsed(a):'测试');
            }));
            if (!matches.length) table.append(row('没有匹配的节点'));
        };
        search.oninput=draw;
        draw();
        const actions=[row('测试全部节点','逐个测试，可随时停止。',()=>run(state.nodes.map(node=>({feed,node}))),String(state.nodes.length),'tint')];
        if (last) actions.push(row('查看上次结果','按延时排序，点按可设为默认线路。',()=>details(last)));
        show('节点延时测试',null,null,list(...actions),foot(nodeNote),
            foot(state.enabled?'检测不会更改播放线路。':'代理已关闭，测试仅临时使用指定节点，不会开启播放代理。'),search,table);
    }
    function menu(feeds) {
        const f=feeds.length===1 ? feeds[0] : null;
        const proxy=feeds[0].proxy;
        const controls=[];
        if (proxy && f?.active && state.nodes.length) controls.push(row('节点延时测试',null,()=>nodes(f),null,'tint'));
        if (!proxy) {
            const quick=plan(feeds,'quick');
            const count=quick.length-feeds.length;
            if (count) controls.push(row('快速检测','每个订阅抽查最多 3 个可见频道，共 '+count+' 个。',
                ()=>run(quick),null,'tint'));
            if (f && f.enabled && available(f).length>3) {
                const all=plan(feeds,'all');
                controls.push(row('检测所有可见频道','共 '+(all.length-1)+' 个，可能需要较长时间。',()=>
                    show('全量检测','开始',()=>run(all),foot('电视将逐个读取频道，每个最多等待约 8 秒。检测会消耗流量，可随时停止。'))));
            }
        }
        controls.push(row(proxy?'检测 Clash 订阅':'仅检测订阅链接',proxy?'直连读取配置并解析节点，不连接各节点。':'检查链接、响应时间和可导入的频道数。',
            ()=>run(plan(feeds,'link')),null,'tint'));
        if (f && report(f)) controls.push(row('查看上次结果',summary(f),()=>details(report(f))));
        show(f?f.name:'检测 '+feeds.length+' 个订阅',null,null,list(...controls),
            foot('仅在点击后由电视发起，逐个检测。检测不更新订阅，不更改播放线路。'),
            ...(proxy?[]:[foot('频道使用电视已加载的列表、首选播放源和首选线路。自动线路只测第一条，不尝试其他节点。'),foot(notes)]));
    }
    function selected(channels) {
        const feeds=new Map(state.feeds.map(f=>[f.id,f]));
        const items=channels.map(channel=>({channel,feed:feeds.get(channel.feed)}));
        if (items.length===1 && channels[0].streams>1) {
            const count=channels[0].streams;
            show('检测播放源',null,null,list(row('检测首选源',null,()=>run(items)),
                row('比较全部 '+count+' 个播放源','使用同一频道的首选线路，逐个检测。',()=>
                    run(Array.from({length:count},(_,source)=>({...items[0],source}))),null,'tint')),foot(notes));
        } else run(items);
    }
    function report(f) {
        const r=reports.get(f.id);
        return r && r.items[0].feed.updated===f.updated ? r : null;
    }
    function sampleStats(channels) {
        if (!channels.length) return '';
        const times=channels.filter(i=>i.answer.ok).map(i=>i.answer.ms).sort((a,b)=>a-b);
        const text='频道通过 '+times.length+'/'+channels.length;
        if (!times.length) return text;
        const mid=Math.floor(times.length/2);
        const median=Math.round((times[mid]+times[Math.floor((times.length-1)/2)])/2);
        return text+' · 中位 '+ms(median);
    }
    function summary(f) {
        const r=report(f);
        if (!r) return '';
        const a=r.items[0].answer;
        const channels=r.items.filter(i=>i.channel && i.answer);
        return [timeText(r.at),'订阅 '+(a.ok?ms(a.first):reason(a)),sampleStats(channels)].filter(Boolean).join(' · ');
    }
    function saveReports(items) {
        if (items[0]?.node) {
            const done=items.filter(i=>i.answer && i.answer.error!=='stopped' && i.answer.error!=='changed');
            if (!done.length) return;
            const now=Date.now();
            const feed=done[0].feed;
            // 按节点合并更新，保留未重测节点的上一次测速数据
            const merged=new Map((nodeReport(feed)?.items||[]).map(i=>[i.node.value,i]));
            for (const item of done) {
                const saved={...item.answer,at:now};
                item.node.latency=saved;
                merged.set(item.node.value,{...item,answer:saved});
            }
            nodeReports.set(feed.id,{items:Array.from(merged.values()),at:now});
            return;
        }
        const groups=new Map();
        for (const item of items) {
            if (!item.answer) continue;
            if (!item.channel) groups.set(item.feed.id,{items:[],at:Date.now()});
            groups.get(item.feed.id)?.items.push(item);
        }
        for (const [id,group] of groups) reports.set(id,group);
        if (!ended && (tab==='feeds'||tab==='proxy')) render();
    }
    function stop() {
        const job=running;
        if (!job) return;
        running=null;
        if (job.ticket && auth) api('cancelProbe',{ticket:job.ticket}).catch(()=>{});
        if (!ended) saveReports(job.items);
    }
    function finish(job,message) {
        if (running!==job) return;
        stop();
        const items=job.items.filter(i=>i.answer);
        if (items.length) details({items,at:Date.now()},message);
        else show('检测结束',null,null,foot(message||'暂无检测结果。'));
    }
    async function run(items, retry=false, only=null) {
        const queue=only?[only]:items.filter(i=>!retry || (i.answer && !i.answer.ok));
        if (!queue.length) return;
        const progress=meter(0,queue.length);
        const status=el('span','probe-status');
        status.setAttribute('role','status');
        const recent=list();
        const job={items};
        show('正在检测','停止',()=>finish(job,'检测已停止，保留已完成的结果。'),
            append(el('div','probe-progress'),otvLoading(status),progress),recent,
            foot('关闭面板会停止检测。请保持页面在前台。'));
        running=job;
        let passed=0;
        const changed=new Set();
        for (const [index,item] of queue.entries()) {
            if (running!==job) return;
            status.textContent=(index+1)+' / '+queue.length+' · 已通过 '+passed+' 项\n'+label(item);
            const {feed,channel,source}=item;
            if (changed.has(feed.id)) {
                item.answer={error:'changed'};
                continue;
            }
            job.ticket=++serial;
            let answer;
            try {
                answer=await api('probe',{ticket:job.ticket,feed:feed.id,updated:feed.updated,channel:channel?.id,source,
                    node:item.node?.name??item.via?.name,profile:item.profile?.id,profileUpdated:item.profile?.updated});
            } catch {
                finish(job,'检测中断，请检查手机和电视的连接并刷新。');
                return;
            }
            if (running!==job) return;
            job.ticket=null;
            if (answer.error==='changed') changed.add(feed.id);
            item.answer=answer;
            if (answer.ok) passed++;
            progress.value=index+1;
            recent.prepend(resultRow(item));
            if (recent.children.length>5) recent.lastElementChild.remove();
        }
        finish(job,changed.size?'部分订阅已变化，已跳过相关项。请从连接管理刷新。':'');
    }
    function resultRow(item,inspect,samples) {
        const a=item.answer;
        let desc=reason(a);
        if (a.ok) desc=item.node?'HTTPS · 204':item.channel ? a.media+' · '+route(a) :
            a.count+(item.feed.proxy?' 个节点':' 个频道')+' · 首次响应 '+ms(a.first);
        if (item.channel) desc=item.feed.name+' · '+(item.via && !a.ok?item.via.name+' · ':'')+desc;
        else if (samples?.length) desc+=' · '+sampleStats(samples);
        const r=row(label(item),desc,inspect?()=>inspect(item):null,elapsed(a),'probe-'+category(a));
        return r;
    }
    function details(report,message='') {
        const {items,at}=report;
        const failed=items.filter(i=>!i.answer.ok).length;
        const links=items.filter(i=>!i.channel && !i.node);
        const testingNodes=!!items[0]?.node;
        const channels=items.filter(i=>i.channel);
        const samples=new Map(links.map(i=>[i.feed.id,[]]));
        for (const i of channels) samples.get(i.feed.id)?.push(i);
        const overview=[];
        if (links.length) overview.push(row('订阅解析通过','耗时包含完整下载，点按可查看首次响应。',null,
            links.filter(i=>i.answer.ok).length+' / '+links.length));
        if (channels.length) overview.push(row('媒体数据通过','按耗时从短到长排列，未确认及失败项列在末尾。',null,
            channels.filter(i=>i.answer.ok).length+' / '+channels.length));
        if (testingNodes) overview.push(row('节点可用','按延时从低到高排列，点按查看详情。',null,(items.length-failed)+' / '+items.length));
        if (failed) overview.push(row('重测未通过项',null,()=>run(items,true),String(failed),'tint'));
        const table=el('div','probe-results');
        const sorted=(testingNodes?items:channels).slice().sort((a,b)=>(a.answer.ok?a.answer.ms:Infinity)-(b.answer.ok?b.answer.ms:Infinity));
        function draw(key) {
            const filtered=key==='all'?[...links,...sorted]:items.filter(i=>!i.answer.ok);
            const rows=list();
            let limit=0;
            function more() {
                rows.querySelector('.more-results')?.remove();
                for (const item of filtered.slice(limit,limit+40)) rows.append(resultRow(item,inspect,samples.get(item.feed.id)));
                limit+=40;
                if (limit<filtered.length) rows.append(row('查看更多',null,more,null,'more-results tint'));
            }
            more();
            table.replaceChildren();
            if (failed && items.length>1) table.append(segments({all:'全部',failed:'未通过 '+failed},key,draw));
            table.append(rows);
        }
        draw('all');
        show('检测结果 · '+timeText(at),null,null,...(message?[foot(message)]:[]),list(...overview),table,
            foot(testingNodes?nodeNote:channels.length?notes:'订阅解析通过仅代表配置可读取。'),
            foot(testingNodes?'节点测速结果已保存在电视上，下次测速时更新。':'检测结果仅保留在当前页面，刷新页面后清除。'));
        function inspect(item) {
            const {feed,channel,answer:a}=item;
            const lines=[row('检测线路',null,null,route(a)),row('首次响应',null,null,ms(a.first))];
            if (item.node) {
                if (!a.ok) lines.push(row('检测未通过',reason(a),null,ms(a.ms)));
                const actions=[row('重测此节点',null,()=>run(items,false,item),null,'tint')];
                if (state.channels.some(c=>!c.hidden && c.streams>0)) {
                    actions.push(row('用此节点检测频道','读取频道媒体数据，不更改播放线路。',()=>
                        selectChannel('选择 IPTV 频道',state.current,id=>{
                            const channel=state.channels.find(c=>c.id===id);
                            const sourceFeed=state.feeds.find(f=>f.id===channel.feed);
                            run([{feed:sourceFeed,channel,via:item.node,profile:feed}]);
                        },true)));
                }
                if (a.ok && state.enabled) actions.push(row('设为默认线路','单独指定过线路的订阅和频道仍使用原设置。',()=>
                    save('route',{route:item.node.value}),null,'tint'));
                if (!state.enabled) lines.push(row('播放代理已关闭','请先在 Clash 页面启用代理。'));
                show(label(item),'返回',()=>details(report,message),list(...lines),list(...actions),foot(nodeNote));
                return;
            }
            if (a.ok) lines.push(row(channel?'读到媒体数据':'下载完成',null,null,ms(a.ms)));
            else lines.push(row('检测未通过',reason(a),null,ms(a.ms)));
            const actions=[row('重新检测此项',null,()=>run(items,false,item),null,'tint')];
            if (channel && !item.via && channel.streams>1 && item.source==null) {
                actions.push(row('比较备用播放源',null,()=>selected([channel])));
            }
            if (a.error==='changed') {
                actions.length=0;
                actions.push(row('从电视刷新',null,()=>task(async()=>{ await read(); dismiss(); render(); },'正在刷新…'),null,'tint'));
            } else if (channel && !channel.hidden) {
                if (item.source!=null && a.ok) actions.push(row('设为首选播放源','如果当前正在播放此频道，将重新连接。',()=>
                    save('channel',{id:channel.id,source:a.source,updated:feed.updated}),null,'tint'));
                if (!item.via && item.source==null) actions.push(row('在电视播放',null,()=>remote('select',channel.id),null,'tint'));
                actions.push(row('调整频道线路',null,()=>routes({id:channel.id,channel:true},channel.route)));
            } else if (!channel) actions.push(row('管理订阅',null,()=>manage(feed)));
            show(label(item),'返回',()=>details(report,message),list(...lines),list(...actions),
                foot('首次响应为收到首个请求响应头的时间。检测不会自动切换播放源。'));
        }
    }
    document.addEventListener('visibilitychange',()=>{
        if (document.hidden && running) finish(running,'页面已进入后台，检测已停止。');
    });
    return {menu,nodes,selected,summary,stop,clear:()=>{ reports.clear(); nodeReports.clear(); }};
})();
